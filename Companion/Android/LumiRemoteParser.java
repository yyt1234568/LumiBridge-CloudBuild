// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.bean.Parse;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.google.gson.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.*;

/** Explicit, source-bound remote equivalent of the official ParseJob non-WebView branches.
 * It never launches WebView, starts a provider login, bypasses DRM or invokes an arbitrary caller URL.
 */
public final class LumiRemoteParser {
    private LumiRemoteParser(){}
    static final int MAX_JSON=1024*1024,MAX_CANDIDATES=12;
    static final long LIMIT_MS=15000L;
    // If a third-party reflective call ignores interruption, never start another player or switch
    // configuration underneath it. The flag is cleared only by the actual returning worker.
    private static final AtomicBoolean pluginPending=new AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicReference<Thread> ACTIVE=new java.util.concurrent.atomic.AtomicReference<>();
    static void cancelPending(){Thread thread=ACTIVE.get();if(thread!=null&&thread!=Thread.currentThread())thread.interrupt();}
    static boolean pending(){return pluginPending.get();}
    static final class Choice {
        final String id;final Parse parser;
        Choice(String id,Parse parser){this.id=id;this.parser=parser;}
    }
    static String parserId(String source,int ordinal,Parse p){
        // Include actual configuration, including private values only in the digest. Do not export these values.
        JsonObject j=new JsonObject();j.addProperty("scope",source);j.addProperty("index",ordinal);
        j.addProperty("type",p.getType());j.addProperty("name",p.getName());j.addProperty("url",p.getUrl());
        Map<String,String> h=p.getHeader();j.add("header",LumiSources.tree(h==null?Collections.emptyMap():new TreeMap<>(h)));
        j.add("flags",LumiSources.tree(p.getExt().getFlag()));
        return LumiTrust.enc(LumiTrust.hash(j.toString()));
    }
    static JsonObject capabilities(){
        JsonObject j=new JsonObject();JsonArray types=new JsonArray();for(int t:new int[]{1,2,3,4})types.add(new JsonPrimitive(t));
        j.addProperty("version",28);j.addProperty("protectedGroupFiltering",true);j.addProperty("independentLive",true);j.addProperty("liveTransactions",true);j.addProperty("stableLiveIdentity",true);j.addProperty("liveCatchup",true);j.addProperty("signedReload",true);j.addProperty("dynamicLive",true);j.add("parserTypes",types);j.addProperty("webParser",false);
        j.addProperty("multiQuality",true);j.addProperty("preparedCards",true);return j;
    }
    static JsonArray manifest(VodConfig config,String source){
        JsonArray result=new JsonArray();
        if(config==null||source.isEmpty())return result;
        int ordinal=0;for(Parse p:config.getParses()){
            int index=ordinal++;if(p==null||result.size()>=128)continue;
            JsonObject row=new JsonObject();int type=p.getType();
            row.addProperty("name",LumiMediaContract.label(p.getName(),"解析 "+(index+1),128));row.addProperty("type",type);
            row.addProperty("bridgeParserId",parserId(source,index,p));
            JsonArray flags=new JsonArray();Set<String> seen=new LinkedHashSet<>();
            for(String flag:p.getExt().getFlag())if(flags.size()<128&&flag!=null&&!flag.isEmpty()&&flag.length()<=128&&!flag.contains("://")&&!flag.chars().anyMatch(Character::isISOControl)&&seen.add(flag))
                flags.add(new JsonPrimitive(flag));
            row.add("flags",flags);
            String unavailable=unsupported(p,config);
            row.addProperty("supported",unavailable==null);
            if(unavailable!=null)row.addProperty("bridgeReason",unavailable);
            // No parser URL, script, credentials, or executable command travels to the Apple TV.
            result.add(row);
        }
        return result;
    }
    private static boolean httpsParser(Parse p){
        try{URI uri=URI.create(p.getUrl());
            return "https".equalsIgnoreCase(uri.getScheme())&&uri.getHost()!=null&&uri.getRawUserInfo()==null&&uri.getRawFragment()==null&&uri.getPort()!=0&&uri.getPort()<=65535;
        }catch(RuntimeException invalid){return false;}
    }
    private static String unsupported(Parse p,VodConfig cfg){
        int type=p.getType();
        if(type==0)return "parser_interactive_required";
        if(type==1)return httpsParser(p)?null:"parser_https_required";
        if(type==2||type==3)return p.getUrl().matches("[A-Za-z_][A-Za-z0-9_]{0,63}")?null:"parser_unavailable";
        if(type==4){for(Parse candidate:cfg.getParses())if(candidate!=null&&candidate.getType()==1&&httpsParser(candidate))return null;return "parser_interactive_required";}
        return "parser_unavailable";
    }
    static boolean requiresParse(Result result){return result.needParse()||result.isUseParse();}
    static void parseAdvice(Result result,VodConfig config,String source,JsonObject media){
        String explicit=result.getPlayUrl();
        String reason=explicit.startsWith("json:")||explicit.startsWith("parse:")?"provider_parser_required":
                result.needParse()?"provider_parse_required":"configured_flag_parse_required";
        JsonArray preferred=new JsonArray(),other=new JsonArray();int i=0,listed=0;
        for(Parse p:config.getParses()){
            int ordinal=i++;if(p==null)continue;if(++listed>128)break;if(unsupported(p,config)!=null)continue;
            if(explicit.startsWith("parse:")&&!p.getName().equals(explicit.substring(6)))continue;
            if(explicit.startsWith("json:")&&(p.getType()!=1||!p.getUrl().equals(explicit.substring(5))))continue;
            String id=parserId(source,ordinal,p);
            if(p.getExt().getFlag().contains(result.getFlag()))preferred.add(new JsonPrimitive(id));
            else other.add(new JsonPrimitive(id));
        }
        JsonArray candidates=new JsonArray();
        for(JsonElement id:preferred)if(candidates.size()<128)candidates.add(id);
        for(JsonElement id:other)if(candidates.size()<128)candidates.add(id);
        if("provider_parser_required".equals(reason)&&candidates.size()==0)reason="provider_parser_unconfigured";
        media.addProperty("parseReason",reason);media.add("parserCandidateIds",candidates);
    }
    static Choice choice(VodConfig config,String source,String id)throws IOException{
        if(id==null)return null;
        if(!id.matches("[A-Za-z0-9_-]{43}"))throw failure("parser_unknown","parser_select");
        int ordinal=0,listed=0;for(Parse p:config.getParses()){
            int index=ordinal++;if(p==null)continue;if(++listed>128)break;
            if(!id.equals(parserId(source,index,p)))continue;
            String unavailable=unsupported(p,config);
            if(unavailable!=null)throw failure(unavailable,"parser_select");
            return new Choice(id,p);
        }
        throw failure("parser_unknown","parser_select");
    }
    static IOException failure(String code,String stage){return LumiMediaContract.failure(code,stage);}
    static final class Resolved{
        final String url;
        final Map<String,String> headers;final JsonArray comments;
        Resolved(String url,Map<String,String> headers,JsonArray comments){this.url=url;this.headers=headers;this.comments=comments;}
    }
    private static URI secureParserURI(String base,String web)throws IOException{
        try{
            URI a=URI.create(base),b=URI.create(base+web);
            if(!"https".equalsIgnoreCase(a.getScheme())||!"https".equalsIgnoreCase(b.getScheme())
                ||a.getHost()==null||b.getHost()==null||a.getRawUserInfo()!=null||b.getRawUserInfo()!=null
                ||a.getRawFragment()!=null||b.getRawFragment()!=null||!sameOrigin(a,b))
                throw failure("parser_https_required","parser_select");
            if(a.getPort()==0||a.getPort()>65535||b.toASCIIString().length()>65536)throw failure("parser_unavailable","parser_select");
            return b;
        }catch(IllegalArgumentException malformed){throw failure("parser_https_required","parser_select");}
    }
    // Do not send the user's local proxy or LAN address to a public JSON parser, and
    // do not turn an external parse response into an authorized bridge loopback grant.
    static boolean publicMedia(String value){
        if(!LumiMediaContract.httpMedia(value))return false;
        try{
            String host=URI.create(value).getHost().toLowerCase(Locale.ROOT);
            if(host.equals("localhost")||host.endsWith(".localhost")||host.endsWith(".local")||host.indexOf('.')<0||host.contains(":"))return false;
            if(host.matches("[0-9.]+")){
                String[] parts=host.split("\\.",-1);if(parts.length!=4)return false;
                int first=Integer.parseInt(parts[0]),second=Integer.parseInt(parts[1]);
                if(first==0||first==10||first==127||first>=224||first==169&&second==254||first==172&&second>=16&&second<=31
                    ||first==192&&second==168||first==100&&second>=64&&second<=127)return false;
            }
            return true;
        }catch(RuntimeException bad){return false;}
    }
    private static int port(URI u){return u.getPort()==-1?443:u.getPort();}
    private static boolean sameOrigin(URI a,URI b){
        return a.getHost()!=null&&b.getHost()!=null&&a.getHost().equalsIgnoreCase(b.getHost())&&a.getScheme().equalsIgnoreCase(b.getScheme())&&port(a)==port(b);
    }
    private static Map<String,String> headerMap(Map<String,String> source,boolean credentials){
        Map<String,String> answer=new LinkedHashMap<>();if(source==null)return answer;
        for(Map.Entry<String,String> e:source.entrySet()){
            if(e.getValue()==null||e.getValue().length()>2048||e.getValue().chars().anyMatch(Character::isISOControl))continue;
            for(String key:new String[]{"User-Agent","Referer","Origin","Cookie","Accept","Accept-Language","X-Requested-With"}){
                if(!credentials&&Arrays.asList("Cookie","Referer","Origin").contains(key))continue;
                if((key.equalsIgnoreCase(e.getKey())||"User-Agent".equals(key)&&"ua".equalsIgnoreCase(e.getKey()))&&!answer.containsKey(key))answer.put(key,e.getValue());
            }
        }
        return answer;
    }
    static JsonObject checkedJson(String raw)throws IOException{
        if(raw==null||raw.length()>MAX_JSON)throw failure("parser_response_schema","parser_response");
        int nesting=0;boolean string=false,escape=false;
        for(int i=0;i<raw.length();i++){char c=raw.charAt(i);
            if(string){if(escape)escape=false;else if(c=='\\')escape=true;else if(c=='"')string=false;continue;}
            if(c=='"')string=true;else if(c=='{'||c=='['){if(++nesting>32)throw failure("parser_response_schema","parser_response");}
            else if(c=='}'||c==']'){if(--nesting<0)throw failure("parser_response_schema","parser_response");}
        }
        if(string||nesting!=0)throw failure("parser_response_schema","parser_response");
        try{return new JsonParser().parse(raw).getAsJsonObject();}
        catch(RuntimeException failed){throw failure("parser_response_schema","parser_response");}
    }
    static JsonObject request(URI target,Map<String,String> headers,long budget)throws IOException{
        // Dedicated system-trust client: upstream default client enables compatible/trust-all TLS,
        // so the equivalent remote bridge branch must not reuse that insecure transport.
        if(budget<=0)throw failure("parser_timeout","parser_fetch");
        OkHttpClient client=new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE).cookieJar(CookieJar.NO_COOKIES)
                .connectTimeout(budget,TimeUnit.MILLISECONDS).readTimeout(budget,TimeUnit.MILLISECONDS)
                .callTimeout(budget,TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build();
        Request.Builder req=new Request.Builder().url(target.toASCIIString()).header("Accept","application/json");
        for(Map.Entry<String,String> h:headers.entrySet())req.header(h.getKey(),h.getValue());
        try(Response response=client.newCall(req.get().build()).execute()){
            int status=response.code();
            if(status>=300&&status<400)throw failure("parser_redirect_required","parser_fetch");
            if(status>=400&&status<=599){
                String text=Integer.toString(status);
                IOException refused=new IOException("Parser HTTP refusal");
                throw LumiPlayerEvidence.provider(refused,text,text,"","",status==404||status==410);
            }
            if(status!=200||response.body()==null)throw failure("parser_response_schema","parser_response");
            if(response.body().contentLength()>MAX_JSON)throw failure("parser_response_schema","parser_response");
            try(InputStream in=response.body().byteStream();ByteArrayOutputStream out=new ByteArrayOutputStream(65536)){
                byte[] buffer=new byte[8192];int n;
                while((n=in.read(buffer))!=-1){if(n>MAX_JSON-out.size())throw failure("parser_response_schema","parser_response");out.write(buffer,0,n);}
                return checkedJson(new String(out.toByteArray(),StandardCharsets.UTF_8));
            }catch(RuntimeException invalid){throw failure("parser_response_schema","parser_response");}
        }catch(IOException failure){throw LumiPlayerEvidence.mark(failure,"parser_fetch","parser_failed");}
        finally{client.connectionPool().evictAll();client.dispatcher().executorService().shutdownNow();}
    }
    static Resolved jsonResult(JsonObject object,Map<String,String> source)throws IOException{
        if(object==null)throw failure("parser_response_schema","parser_response");
        String code=text(object,"code"),status=text(object,"status"),error=text(object,"error"),message=text(object,"msg");
        if(message.isEmpty())message=text(object,"message");
        if(code.matches("[45][0-9]{2}")||status.matches("[45][0-9]{2}")||"false".equalsIgnoreCase(text(object,"success"))
            ||"error".equalsIgnoreCase(status)||"failed".equalsIgnoreCase(status)||"-1".equals(code)
            ||!error.isEmpty()&&!"false".equalsIgnoreCase(error)&&!"0".equals(error))
            throw LumiPlayerEvidence.provider(new IOException("Parser provider refusal"),code,status,error,message,false);
        if("1".equals(text(object,"parse"))||"1".equals(text(object,"jx"))||object.has("drm")&&!object.get("drm").isJsonNull())
            throw failure(object.has("drm")&&!object.get("drm").isJsonNull()?"drm_required":"parser_interactive_required","parser_response");
        String url=text(object,"url");
        JsonElement data=object.get("data");JsonObject nested=data!=null&&data.isJsonObject()?data.getAsJsonObject():null;
        if(nested!=null&&(nested.has("drm")&&!nested.get("drm").isJsonNull()||"1".equals(text(nested,"parse"))||"1".equals(text(nested,"jx"))))
            throw failure(nested.has("drm")&&!nested.get("drm").isJsonNull()?"drm_required":"parser_interactive_required","parser_response");
        if(url.isEmpty()&&nested!=null)url=text(nested,"url");
        if(!publicMedia(url.trim())){
            if(!message.isEmpty())throw LumiPlayerEvidence.provider(new IOException("Parser provider refusal"),code,status,error,message,false);
            throw failure("parser_response_schema","parser_response");
        }
        Map<String,String> returned=new LinkedHashMap<>();
        // The official JSON branch recognizes User-Agent/ua, Referer and Cookie at top level.
        for(Map.Entry<String,JsonElement> e:object.entrySet()){
            if(e.getValue()!=null&&e.getValue().isJsonPrimitive()&&e.getValue().getAsJsonPrimitive().isString()
                &&Arrays.asList("user-agent","ua","referer","cookie","origin","accept","accept-language","x-requested-with").contains(e.getKey().toLowerCase(Locale.ROOT)))
                returned.put(e.getKey(),e.getValue().getAsString());
        }
        if(object.has("header")&&object.get("header").isJsonObject())for(Map.Entry<String,JsonElement> e:object.getAsJsonObject("header").entrySet())
            if(e.getValue().isJsonPrimitive()&&e.getValue().getAsJsonPrimitive().isString())returned.put(e.getKey(),e.getValue().getAsString());
        // Never treat parser request credentials as media credentials. Only explicitly returned
        // media headers may bind Cookie to the newly returned media URL.
        Map<String,String> safe=headerMap(source,false);safe.putAll(headerMap(returned,true));
        return new Resolved(url.trim(),safe,LumiMediaContract.mergeComments(LumiMediaContract.parserComments(object.get("danmaku")),nested==null?null:LumiMediaContract.parserComments(nested.get("danmaku"))));
    }
    private static String text(JsonObject object,String key){
        JsonElement e=object.get(key);return e!=null&&e.isJsonPrimitive()?e.getAsString():"";
    }
    @FunctionalInterface interface Fetcher{JsonObject fetch(URI url,Map<String,String> headers,long ms)throws IOException;}
    static Resolved json(Parse parser,String web,Map<String,String> source,long budget,Fetcher fetch)throws IOException{
        if(!publicMedia(web))throw failure("parser_unavailable","parser_select");
        URI uri=secureParserURI(parser.getUrl(),web);
        Map<String,String> headers=headerMap(parser.getHeader(),true);
        if(headers.isEmpty())headers=headerMap(source,false); // No source Cookie to a third-party parser.
        return jsonResult(fetch.fetch(uri,headers,budget),headers);
    }
    static Resolved superJson(List<Parse> candidates,String web,Map<String,String> source,Fetcher fetch)throws Exception{
        List<Parse> bounded=new ArrayList<>();
        for(Parse p:candidates)if(p!=null&&p.getType()==1&&bounded.size()<MAX_CANDIDATES)bounded.add(p);
        if(bounded.isEmpty())throw failure("parser_interactive_required","parser_select");
        ExecutorService pool=Executors.newFixedThreadPool(Math.min(4,bounded.size()));
        CompletionService<Resolved> completion=new ExecutorCompletionService<>(pool);List<Future<Resolved>> futures=new ArrayList<>();
        long end=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(LIMIT_MS);
        try{
            for(Parse p:bounded)futures.add(completion.submit(LumiUiBoundary.carry(()->json(p,web,source,Math.max(0,TimeUnit.NANOSECONDS.toMillis(end-System.nanoTime())),fetch))));
            Exception last=null;
            for(int i=0;i<futures.size();i++){
                long left=end-System.nanoTime();if(left<=0)throw failure("parser_timeout","parser_fetch");
                Future<Resolved> future=completion.poll(left,TimeUnit.NANOSECONDS);
                if(future==null)throw failure("parser_timeout","parser_fetch");
                try{return future.get();}
                catch(ExecutionException rejected){Throwable cause=rejected.getCause();if(cause instanceof Exception)last=(Exception)cause;else last=failure("parser_failed","parser_fetch");}
            }
            if(last!=null)throw last;throw failure("parser_failed","parser_fetch");
        }finally{for(Future<?> f:futures)f.cancel(true);pool.shutdownNow();}
    }
    static Resolved plugin(Parse parser,VodConfig config,Site site,String web,String flag,Map<String,String> source)throws Exception{
        if(site.getApi()==null||!site.getApi().startsWith("csp_")||site.getJar()==null||site.getJar().isEmpty()
            ||!parser.getUrl().matches("[A-Za-z_][A-Za-z0-9_]{0,63}")||!LumiGiteePins.permitted(site.getJar()))
            throw failure("parser_unavailable","parser_select");
        final BaseLoader base=BaseLoader.get();
        if(base.loadedHash(site.getJar())==null||base.loadedHash(site.getJar()).isEmpty())throw failure("parser_unavailable","parser_select");
        if(!pluginPending.compareAndSet(false,true))throw failure("busy","parser_plugin");
        CompletableFuture<Resolved> answer=new CompletableFuture<>();
        Thread worker=new Thread(LumiUiBoundary.carry((Runnable)()->{
            try{
                LumiBridgePause.requirePlugin();
                org.json.JSONObject raw;
                if(parser.getType()==2){
                    LinkedHashMap<String,String> jxs=new LinkedHashMap<>();
                    for(Parse p:config.getParses())if(p.getType()==1)jxs.put(p.getName(),p.extUrl());
                    raw=base.lumiJsonExtFor(site.getJar(),parser.getUrl(),jxs,web);
                }else{
                    LinkedHashMap<String,HashMap<String,String>> jxs=new LinkedHashMap<>();
                    for(Parse p:config.getParses())jxs.put(p.getName(),p.mixMap());
                    raw=base.lumiJsonExtMixFor(site.getJar(),flag,parser.getUrl(),parser.getName(),jxs,web);
                }
                if(raw==null||raw.toString().length()>MAX_JSON)throw failure("parser_response_schema","parser_response");
                JsonObject checked=checkedJson(raw.toString());
                String code=text(checked,"code"),status=text(checked,"status"),msg=text(checked,"msg"),err=text(checked,"error");
                if(code.matches("[45][0-9]{2}")||status.matches("[45][0-9]{2}")||"false".equalsIgnoreCase(text(checked,"success"))
                    ||"failed".equalsIgnoreCase(status)||"error".equalsIgnoreCase(status)||"-1".equals(code)
                    ||!err.isEmpty()&&!"false".equalsIgnoreCase(err)&&!"0".equals(err))
                    throw LumiPlayerEvidence.provider(new IOException("Parser provider refusal"),code,status,err,msg,false);
                // Official Result.fromObject normalizes URL shape and the provider's parse flags.
                Result value=Result.fromObject(raw);
                if(value==null||value.getDrm()!=null)throw failure(value!=null?"drm_required":"parser_response_schema","parser_response");
                if(value.needParse())throw failure("parser_interactive_required","parser_response");
                if(value.getUrl().isEmpty()||!LumiMediaContract.httpMedia(value.getUrl().v()))
                    throw failure("parser_response_schema","parser_response");
                Map<String,String> safe=headerMap(source,false);safe.putAll(headerMap(value.getHeader(),true));
                answer.complete(new Resolved(value.getUrl().v(),safe,LumiMediaContract.comments(value,"parser")));
            }catch(Throwable failure){answer.completeExceptionally(LumiPlayerEvidence.mark(failure,"parser_plugin","parser_failed"));}
            finally{ACTIVE.compareAndSet(Thread.currentThread(),null);pluginPending.set(false);}
        }),"lumi-parser");
        worker.setDaemon(true);ACTIVE.set(worker);
        try{worker.start();}catch(RuntimeException | Error failure){ACTIVE.compareAndSet(worker,null);pluginPending.set(false);throw failure;}
        try{return answer.get(LIMIT_MS,TimeUnit.MILLISECONDS);}
        catch(TimeoutException timeout){worker.interrupt();throw failure("parser_timeout","parser_plugin");}
        catch(InterruptedException interrupted){worker.interrupt();throw interrupted;}
        catch(ExecutionException rejected){
            Throwable cause=rejected.getCause();if(cause instanceof Exception)throw (Exception)cause;
            if(cause instanceof LinkageError)throw (LinkageError)cause;throw failure("parser_failed","parser_plugin");
        }
    }
    static Resolved resolve(Choice choice,VodConfig config,Site site,Result result)throws Exception{
        if(choice==null)throw failure("parser_unknown","parser_select");
        if(result.getDrm()!=null)throw failure("drm_required","parser_select");
        String web=result.getUrl().v();if(web==null||web.isEmpty())throw failure("parser_response_schema","parser_select");
        Parse parser=choice.parser;String explicit=result.getPlayUrl();
        // The official player lets a result name its own parser. Respect it only if the
        // user's selected configured parser is the exact same one; never auto-execute a new provider.
        if(explicit.startsWith("parse:")&&!parser.getName().equals(explicit.substring(6))
          ||explicit.startsWith("json:")&&(parser.getType()!=1||!parser.getUrl().equals(explicit.substring(5))))
            throw failure("parser_provider_selected","parser_select");
        switch(parser.getType()){
            case 1:return json(parser,web,result.getHeader(),LIMIT_MS,LumiRemoteParser::request);
            case 2:case 3:return plugin(parser,config,site,web,result.getFlag(),result.getHeader());
            case 4:return superJson(config.getParses(1,result.getFlag()),web,result.getHeader(),LumiRemoteParser::request);
            default:throw failure("parser_interactive_required","parser_select");
        }
    }
}
