// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import android.util.Base64;
import android.os.SystemClock;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.SiteApi;
import com.fongmi.android.tv.api.config.*;
import com.fongmi.android.tv.bean.*;
import com.fongmi.android.tv.impl.Callback;
import com.fongmi.android.tv.source.SourceManager;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.server.impl.Process;
import com.google.gson.*;
import com.google.gson.reflect.TypeToken;
import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;
import fi.iki.elonen.NanoHTTPD.Response.Status;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.*;

public final class LumiSources implements Process {
    static final Gson JSON=new Gson();
    static final Semaphore SLOTS = new Semaphore(5);
    private static final ThreadLocal<Long> STOP_SENSITIVE=new ThreadLocal<>();
    static Long requestEpoch(){return STOP_SENSITIVE.get();}
    static long operationEpoch(){Long e=requestEpoch();return e==null?LumiRequestLifecycle.generation():e;}
    private static final Semaphore CONTROL = new Semaphore(3);
    static final Semaphore SWITCH = new Semaphore(1);
    // Fair read/write exclusion: concurrent catalog calls remain supported, but a
    // subscription mutation never runs alongside a plugin callback. Player calls
    // also serialize because the upstream extractor has process-global state.
    static final ReentrantReadWriteLock SOURCE = new ReentrantReadWriteLock(true);
    static final Semaphore PLAY = new Semaphore(1,true);
    // Explicit local Android playback/verification session. No remote command can enter or leave it.
    private static volatile boolean localPlayback;
    static boolean localPlayback(){return localPlayback||LumiTrust.prefs().getBoolean("localPlaybackActive",false);}
    static boolean beginLocalPlayback(){
        if(!SOURCE.writeLock().tryLock())return false;
        try{
            if(localPlayback()||LumiBridgePause.paused()||(LumiRemoteParser.pending()||LumiLiveBridge.pending())||SWITCH.availablePermits()==0
                    ||SourceManager.busy()||restoreBusy())return false;
            if(!LumiTrust.prefs().edit().putBoolean("localPlaybackActive",true).commit())return false;
            clearGrants();localPlayback=true;LumiUiBoundary.sessionChanged();return true;
        }finally{SOURCE.writeLock().unlock();}
    }
    static void endLocalPlayback(){
        clearGrants();
        if(LumiTrust.prefs().edit().remove("localPlaybackActive").commit()){localPlayback=false;LumiUiBoundary.sessionChanged();}
    }

    private static String sourceId(){String url=VodConfig.getUrl();return url==null||url.isEmpty()?"":LumiTrust.enc(LumiTrust.hash(url));}
    static String siteRoute(String scope,String key){return "s-v2-"+scope+"-"+label(key);}
    private static final class SourceScope {
        final VodConfig config=VodConfig.get();
        final String id=sourceId();
        final long revision=VodConfig.getDiscoveryRevision(),epoch=operationEpoch();
        boolean current(){return LumiRequestLifecycle.valid(epoch)&&config!=null&&VodConfig.get()==config&&revision==VodConfig.getDiscoveryRevision()&&id.equals(sourceId())&&!SourceManager.busy()&&!restoreBusy()&&!localPlayback();}
    }
    static volatile String lastSiteFailure = "";
    private static volatile SiteDiagnostic latestSite;
    private static final class SiteDiagnostic{
        final VodConfig config;final String owner;final LumiDiagnostics.Problem problem;
        SiteDiagnostic(VodConfig config,String token,LumiDiagnostics.Problem problem){this.config=config;this.owner=LumiTrust.enc(LumiTrust.hash(token));this.problem=problem;}
    }
    static final Pattern LOOP=Pattern.compile("(?i)http://(?:127\\.0\\.0\\.1|localhost):[0-9]{1,5}/");
    private static final class Grant{
        final long expiry,epoch;final LumiLiveBridge.ProxyBinding bound;final boolean ambiguous;
        Grant(long expiry,LumiLiveBridge.ProxyBinding bound,boolean ambiguous){this.expiry=expiry;this.epoch=operationEpoch();this.bound=bound;this.ambiguous=ambiguous;}
    }
    private static final Map<String,Grant> grants=new LinkedHashMap<>();
    private static final ThreadLocal<LumiLiveBridge.ProxyBinding> BOUND_PROXY=new ThreadLocal<>();
    private static final ThreadLocal<Long> PROXY_EPOCH=new ThreadLocal<>();
    public static void clearProxyContext(){BOUND_PROXY.remove();PROXY_EPOCH.remove();}
    public static Long proxyEpoch(){return PROXY_EPOCH.get();}
    public static void requireProxy(Long epoch)throws IOException{if(epoch!=null)LumiRequestLifecycle.require(epoch);}
    public static Response guardProxy(Response response){
        final Long epoch=proxyEpoch();if(epoch==null||response==null)return response;
        if(!LumiRequestLifecycle.valid(epoch)){try{response.close();}catch(IOException ignored){}return reply(Status.SERVICE_UNAVAILABLE,"{\"ok\":false,\"error\":\""+LumiRequestLifecycle.failure(epoch)+"\"}");}
        final InputStream input=response.getData();
        if(input!=null)response.setData(new java.io.FilterInputStream(input){
            @Override public int read()throws IOException{requireProxy(epoch);int n=super.read();requireProxy(epoch);return n;}
            @Override public int read(byte[] bytes,int offset,int length)throws IOException{requireProxy(epoch);int n=super.read(bytes,offset,length);requireProxy(epoch);return n;}
            @Override public long skip(long n)throws IOException{requireProxy(epoch);long skipped=super.skip(n);requireProxy(epoch);return skipped;}
        });
        return response;
    }
    public static LumiLiveBridge.ProxyBinding boundLiveProxy(){return BOUND_PROXY.get();}
    static synchronized void clearGrants(){for(Grant g:grants.values())if(g.bound!=null)g.bound.revoked=true;grants.clear();LumiLiveBridge.clear();LumiIndependentLive.clear();}
    static synchronized void revokeLiveGrants(String owner,String source,String id){
        grants.entrySet().removeIf(e->{LumiLiveBridge.ProxyBinding bound=e.getValue().bound;
            if(bound==null||!bound.matches(owner,source,id))return false;
            bound.revoked=true;return true;});
    }
    static synchronized void revokeLiveSourceGrants(String owner,String source){
        grants.entrySet().removeIf(e->{LumiLiveBridge.ProxyBinding bound=e.getValue().bound;
            if(bound==null||!bound.owner.equals(owner)||!bound.source.equals(source))return false;
            bound.revoked=true;return true;});
    }
    private static synchronized void grant(String peer,String url,LumiLiveBridge.ProxyBinding bound){
        if(!LumiRequestLifecycle.valid(operationEpoch()))return;
        try{URI u=new URI(url);if(!"/proxy".equals(u.getRawPath())&&!u.getRawPath().startsWith("/proxy/"))return;
            String key=peer+" "+u.getRawPath()+"?"+(u.getRawQuery()==null?"":u.getRawQuery());
            long now=SystemClock.elapsedRealtime();Grant previous=grants.get(key);
            boolean clash=previous!=null&&previous.expiry>now&&(previous.ambiguous||previous.bound==null&&bound!=null||previous.bound!=null&&!previous.bound.same(bound));
            if(grants.size()>=256&&!grants.containsKey(key))grants.remove(grants.keySet().iterator().next());
            grants.put(key,new Grant(now+600000,bound,clash));}
        catch(Exception ignored){}
    }
    public static synchronized boolean upstreamAllowed(IHTTPSession s,String path){
        clearProxyContext();
        String raw=s.getRemoteIpAddress();if("127.0.0.1".equals(raw)||"::1".equals(raw)||"0:0:0:0:0:0:0:1".equals(raw)||"::ffff:127.0.0.1".equalsIgnoreCase(raw))return true;
        if(LumiBridgePause.paused()||localPlayback()||!LumiBridgeService.active||s.getMethod()!=NanoHTTPD.Method.GET||hasOrigin(s))return false;
        String peer=LumiTrust.ipv4(raw);if(peer.isEmpty())return false;
        String key=peer+" "+path+"?"+(s.getQueryParameterString()==null?"":s.getQueryParameterString());
        Grant allowed=grants.get(key);if(allowed==null||allowed.ambiguous||!LumiRequestLifecycle.valid(allowed.epoch)||SystemClock.elapsedRealtime()>=allowed.expiry)return false;
        PROXY_EPOCH.set(allowed.epoch);if(allowed.bound!=null)BOUND_PROXY.set(allowed.bound);return true;
    }
    public boolean isRequest(IHTTPSession s,String p){return p.startsWith("/lumi/");}
    static boolean hasOrigin(IHTTPSession s){for(String key:s.getHeaders().keySet())if("origin".equalsIgnoreCase(key))return true;return false;}
    static String header(IHTTPSession s,String key){for(Map.Entry<String,String> v:s.getHeaders().entrySet())if(key.equalsIgnoreCase(v.getKey()))return v.getValue();return "";}
    static Response reply(Status status,String body){
        Long epoch=STOP_SENSITIVE.get();
        if(epoch!=null){
            String stopped=LumiRequestLifecycle.failure(epoch);
            if(!stopped.isEmpty()){
                status="not_available".equals(stopped)?Status.SERVICE_UNAVAILABLE:Status.CONFLICT;
                body="{\"ok\":false,\"error\":\""+stopped+"\"}";LumiTrace.error(stopped);
            }
        }
        LumiTrace.http(status.getRequestStatus());
        Response r=NanoHTTPD.newFixedLengthResponse(status,"application/json; charset=utf-8",body);
        r.addHeader("Cache-Control","no-store");r.addHeader("Referrer-Policy","no-referrer");r.addHeader("X-Content-Type-Options","nosniff");
        // Early rejection intentionally does not parse an untrusted POST body.
        // Close the socket so NanoHTTPD never mistakes unread JSON bytes for the
        // next keep-alive request (e.g. pending challenge -> identity polling).
        if(status!=Status.OK)r.closeConnection(true);
        return r;
    }
    static Response error(Status status,String id){LumiTrace.error(id);return reply(status,"{\"ok\":false,\"error\":\""+id+"\"}");}
    static Response ok(JsonObject j){j.addProperty("ok",true);return reply(Status.OK,j.toString());}
    static String lan(){String u=Server.get().getLanAddress();if(u==null||u.isEmpty())return "";try{URI v=URI.create(u);return "http".equals(v.getScheme())&&!LumiTrust.ipv4(v.getHost()).isEmpty()&&v.getPort()>0&&v.getPort()<=65535&&v.getRawUserInfo()==null?"http://"+v.getHost()+":"+v.getPort():"";}catch(Exception e){return "";}}
    static String label(String x){return LumiTrust.enc(x.getBytes(StandardCharsets.UTF_8));}
    static JsonObject body(IHTTPSession s)throws Exception {
        if(!header(s,"content-type").split(";",2)[0].trim().equalsIgnoreCase("application/json")||!header(s,"transfer-encoding").isEmpty())throw new IllegalArgumentException();
        String len=header(s,"content-length");if(len==null||!len.matches("[1-9][0-9]{0,3}"))throw new IllegalArgumentException();int n=Integer.parseInt(len);if(n>8192)throw new IllegalArgumentException();
        byte[] b=new byte[n];InputStream in=s.getInputStream();for(int p=0;p<n;){int count=in.read(b,p,n-p);if(count<1)throw new IllegalArgumentException();p+=count;}
        return new JsonParser().parse(new String(b,StandardCharsets.UTF_8)).getAsJsonObject();
    }
    static String field(JsonObject j,String key){if(!j.has(key)||!j.get(key).isJsonPrimitive()||!j.getAsJsonPrimitive(key).isString())throw new IllegalArgumentException();return j.get(key).getAsString();}
    static String text(String value,int max){if(value==null||value.trim().isEmpty()||value.length()>max||value.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException();return value.trim();}
    // Only actual media/config URL roles may be rewritten. Opaque identifiers,
    // route flags, filter values, credentials, raw play strings and provider
    // payloads are not URL fields even if they contain a localhost substring.
    static JsonElement networkURL(JsonElement e,String lan,String peer){return networkURL(e,lan,peer,null);}
    static JsonElement networkURL(JsonElement e,String lan,String peer,LumiLiveBridge.ProxyBinding bound){
        if(e==null||!e.isJsonPrimitive()||!e.getAsJsonPrimitive().isString()||lan.isEmpty())return e;
        String old=e.getAsString();Matcher m=LOOP.matcher(old);
        if(!m.lookingAt())return e;
        String value=lan+"/"+old.substring(m.end());
        grant(peer,value,bound);return new JsonPrimitive(value);
    }
    private static void urlField(JsonObject item,String key,String lan,String peer){
        if(item.has(key))item.add(key,networkURL(item.get(key),lan,peer));
    }
    private static void urlFields(JsonObject item,String lan,String peer,String...keys){
        for(String key:keys)urlField(item,key,lan,peer);
    }
    private static List<JsonObject> rows(JsonObject obj,String key){
        List<JsonObject> result=new ArrayList<>();JsonElement e=obj.get(key);
        if(e!=null&&e.isJsonArray())for(JsonElement row:e.getAsJsonArray())if(row.isJsonObject())result.add(row.getAsJsonObject());
        return result;
    }
    static void rewriteSite(JsonObject result,boolean play,String lan,String peer){
        if(play){
            urlFields(result,lan,peer,"url","artwork");
            for(String key:new String[]{"subs","danmaku"})for(JsonObject row:rows(result,key))urlField(row,"url",lan,peer);
        }else{
            for(JsonObject row:rows(result,"list"))urlFields(row,lan,peer,"vod_pic","vod_pic_thumb","vod_pic_slide");
            for(JsonObject row:rows(result,"class"))urlField(row,"type_pic",lan,peer);
        }
    }
    private static void catchupURL(JsonObject row,String lan,String peer){
        JsonElement e=row.get("catchup");if(e!=null&&e.isJsonObject())urlField(e.getAsJsonObject(),"source",lan,peer);
    }
    static void rewriteConfig(JsonObject result,String lan,String peer){
        for(JsonObject row:rows(result,"parses"))urlField(row,"url",lan,peer);
        for(JsonObject live:rows(result,"lives")){
            urlFields(live,lan,peer,"url","logo","epg");catchupURL(live,lan,peer);
            for(JsonObject group:rows(live,"groups"))for(JsonObject ch:rows(group,"channels")){
                urlFields(ch,lan,peer,"logo","epg");catchupURL(ch,lan,peer);
                JsonElement urls=ch.get("urls");
                if(urls!=null&&urls.isJsonArray()){
                    JsonArray converted=new JsonArray();for(JsonElement u:urls.getAsJsonArray())converted.add(networkURL(u,lan,peer));
                    ch.add("urls",converted);
                }
            }
        }
    }
    private static final int MAX_JSON_BYTES=4*1024*1024;
    private static void bounded(String value,int max)throws IOException{
        if(value==null||value.getBytes(StandardCharsets.UTF_8).length>max)throw new IOException("Bridge response bound");
    }
    static JsonObject catalogResult(Result result)throws IOException{
        String raw=result.toString();bounded(raw,MAX_JSON_BYTES);
        JsonObject item=new JsonParser().parse(raw).getAsJsonObject();
        // Result's raw control and provider-message fields are not a catalog contract. 
        for(String field:new String[]{"msg","header","click","drm","playUrl"})item.remove(field);
        LumiMediaContract.cards(result,item);
        item.addProperty("bridgeResultCount",Math.min(10000,result.getList().size()));
        item.addProperty("bridgeRawCount",Math.min(10000,result.getSearchRawList().size()));
        if(result.getPageCount()>0)item.addProperty("bridgePageCount",Math.min(100000,result.getPageCount()));
        if(result.isAiTopicsPartial())item.addProperty("bridgeAiTopicsPartial",true);
        return item;
    }
    static JsonObject detailResult(Result result)throws IOException{
        JsonObject item=catalogResult(result);List<Vod> vods=result.getList();
        JsonElement e=item.get("list");
        if(vods.isEmpty()&&(e==null||e.isJsonNull())){item.add("list",new JsonArray());return item;}
        if(e==null||!e.isJsonArray()||e.getAsJsonArray().size()!=vods.size())throw new IOException("Bridge detail schema");
        int total=0;
        for(int i=0;i<vods.size();i++){
            JsonArray lines=new JsonArray();
            if(vods.get(i).isAction()){e.getAsJsonArray().get(i).getAsJsonObject().add("bridge_lines",lines);continue;}
            List<Flag> actual=vods.get(i).getFlags();
            if(actual.size()>128)throw new IOException("Bridge detail bound");
            for(Flag flag:actual){
                if(flag==null)throw new IOException("Bridge detail flag");
                String key=flag.getFlag(),name=flag.getShow();bounded(key,8192);bounded(name,8192);
                JsonObject line=new JsonObject();line.addProperty("flag",key);line.addProperty("name",name);
                JsonArray episodes=new JsonArray();
                if(flag.getEpisodes()!=null)for(Episode episode:flag.getEpisodes()){
                    if(episode==null||++total>8192)throw new IOException("Bridge detail bound");
                    String title=episode.getName(),id=episode.getUrl();bounded(title,8192);bounded(id,32768);
                    JsonObject entry=new JsonObject();entry.addProperty("name",title);entry.addProperty("id",id);
                    // The official EpisodeAdapter presents the provider description independently of its name.
                    // Treat it as optional display text only; never alter the playback name or opaque URL/ID.
                    String desc=LumiMediaContract.label(episode.getDesc(),"",256);
                    if(!desc.isEmpty()&&!desc.codePoints().anyMatch(cp->Character.getType(cp)==Character.FORMAT
                            ||Character.getType(cp)==Character.LINE_SEPARATOR||Character.getType(cp)==Character.PARAGRAPH_SEPARATOR)
                            &&!desc.toLowerCase(Locale.ROOT).contains("www."))entry.addProperty("desc",desc);
                    episodes.add(entry);
                }
                line.add("episodes",episodes);lines.add(line);
            }
            e.getAsJsonArray().get(i).getAsJsonObject().add("bridge_lines",lines);
        }
        return item;
    }
    /** Export only safe Site capabilities needed by a remote television, never crawler URL/ext/headers. */
    static JsonArray siteList(VodConfig v){
        JsonArray a=new JsonArray();if(v==null||v.getSites()==null)return a;
        for(Site site:v.getSites()){
            if(!visible(site))continue;JsonObject row=new JsonObject();
            row.addProperty("name",site.getName());row.addProperty("key",site.getKey());
            row.addProperty("api","./"+siteRoute(sourceId(),site.getKey()));row.addProperty("type",4);
            row.addProperty("searchable",site.isSearchable()?1:0);
            row.addProperty("quickSearch",site.isQuickSearch()?1:0);
            row.addProperty("changeable",site.isChangeable()?1:0);
            row.addProperty("indexs",site.isIndex()?1:0);
            row.addProperty("danmaku",Integer.valueOf(1).equals(site.getDanmaku())?1:0);
            if(site.getStyle()!=null)row.add("style",LumiMediaContract.style(site.getStyle()));
            // Upstream Site.getTimeout() is milliseconds. TVBox configuration fields use seconds.
            // The bridge's independent hard ceilings remain unchanged.
            long timeout=site.getTimeout();
            row.addProperty("timeout",Math.max(1,Math.min(120,timeout<=0?1:1+(timeout-1)/1000)));
            JsonArray categories=new JsonArray();Set<String> seen=new LinkedHashSet<>();
            if(site.getCategories()!=null)for(String name:site.getCategories()){
                if(categories.size()>=128)break;
                if(name==null||name.length()>256||name.chars().anyMatch(Character::isISOControl))continue;
                String clean=name.trim();if(!clean.isEmpty()&&seen.add(clean))categories.add(new JsonPrimitive(clean));
            }
            row.add("categories",categories);a.add(row);
        }return a;
    }
    static boolean visible(Site site){return site!=null&&Integer.valueOf(3).equals(site.getType())&&!site.isHide()&&site.getKey()!=null&&!site.getKey().isEmpty();}
    static JsonElement tree(Object value){if(value instanceof Collection)return JSON.toJsonTree(new ArrayList<>((Collection<?>)value));if(value instanceof Map)return JSON.toJsonTree(new LinkedHashMap<>((Map<?,?>)value));return JSON.toJsonTree(value);}
    static JsonArray parses(VodConfig v){return LumiRemoteParser.manifest(v,sourceId());}
    static JsonArray rules(VodConfig v){JsonArray a=new JsonArray();if(v!=null&&v.getRules()!=null)for(Rule r:v.getRules()){if(r==null)continue;JsonObject j=new JsonObject();j.addProperty("name",r.getName());j.add("hosts",tree(r.getHosts()));j.add("regex",tree(r.getRegex()));j.add("exclude",tree(r.getExclude()));a.add(j);}return a;}
    static JsonArray groups(Live live){return groups(live,false);}
    static JsonArray groups(Live live,boolean independent){
        JsonArray groups=new JsonArray();
        // A native pass override can discard the original password during group parsing.
        // Never project that private local override into a remote view.
        if(!live.lumiRemoteProjectionSafe()||live.lumiRemoteRestricted())return groups;
        if(live.getGroups()!=null)for(Group group:live.getGroups()){
            if(!LumiLiveBridge.publicGroup(group))continue;
            JsonArray channels=new JsonArray();
            if(group.getChannel()!=null)for(Channel ch:group.getChannel()){
                if(ch==null||ch.getUrls()==null||ch.getUrls().isEmpty())continue;
                JsonObject channel=LumiLiveBridge.channel(ch,independent||!live.getApi().isEmpty());
                if(independent){JsonArray safe=new JsonArray();for(JsonElement u:channel.getAsJsonArray("urls"))if(LumiRemoteParser.publicMedia(u.getAsString()))safe.add(u);channel.add("urls",safe);}
                channels.add(channel);
            }
            if(channels.size()>0){JsonObject item=new JsonObject();item.addProperty("group",group.getName());item.add("channels",channels);groups.add(item);}
        }return groups;
    }
    static JsonArray lives(LiveConfig l){
        if(l==null||l.getLives()==null||!LumiLiveBridge.shared())return new JsonArray();
        return liveRows(l.getLives(),sourceId(),false);
    }
    static JsonArray liveRows(List<Live> lives,String source,boolean independent){
        JsonArray a=new JsonArray();int ordinal=0;
        for(Live live:lives){
            int index=ordinal++;if(live==null||a.size()>=128||!live.lumiRemoteProjectionSafe()||live.lumiRemoteRestricted())continue;
            JsonObject j=new JsonObject();j.addProperty("name",live.getName());j.addProperty("timeZone",live.getZoneId().getId());
            String persistent=LumiLiveBridge.uniqueStableLive(source,live,lives);if(!persistent.isEmpty())j.addProperty("bridgeStableLiveId",persistent);
            if(!live.getApi().isEmpty()&&!live.lumiInlineDeclared()){
                if(!LumiLiveBridge.dynamicAllowed(live))continue;
                String liveID=LumiLiveBridge.id(source,index,live);
                j.addProperty("bridgeLiveId",liveID);j.addProperty("bridgeDynamic",true);
                j.addProperty("bridgeLiveAvailable",LumiLiveBridge.loadedCsp(live));
                j.addProperty("url","./"+(independent?LumiIndependentLive.PREFIX+source+"-"+liveID:LumiLiveBridge.route(source,liveID)));
                LumiLiveBridge.parentGuide(j,live);
                // No dynamic package/crawler/API/extension/address/headers in the manifest.
            }else{
                JsonArray groups=groups(live,independent);
                // Inline declaration or already parsed groups are authoritative, including an
                // empty/malformed/all-protected list. A fallback URL/alias would let the
                // consumer re-fetch the discarded protected group as an ordinary playlist.
                if(live.lumiInlineDeclared()||!live.getGroups().isEmpty()){
                    if(groups.size()==0)continue;
                    j.add("groups",groups);
                }else{
                    if(!LumiMediaContract.httpMedia(live.getUrl())||independent&&!LumiRemoteParser.publicMedia(live.getUrl()))continue;
                    j.addProperty("url",live.getUrl());
                }
                j.addProperty("ua",live.getUa());j.addProperty("referer",live.getReferer());j.addProperty("origin",live.getOrigin());
                if(independent)LumiLiveBridge.parentGuide(j,live);else j.addProperty("epg",live.getEpg());
                if(live.getHeader()!=null){
                    JsonObject h=playbackHeaders(live.getHeader());
                    if(independent){List<String> remove=new ArrayList<>();for(Map.Entry<String,JsonElement> e:h.entrySet())if(e.getKey().equalsIgnoreCase("Cookie"))remove.add(e.getKey());for(String k:remove)h.remove(k);}
                    j.add("header",h);
                }
                if(!independent&&live.getCatchup()!=null)j.add("catchup",JSON.toJsonTree(live.getCatchup()));
            }
            // A native parser may start after the first read; never publish its newly mutated group model.
            if(live.lumiRemoteProjectionSafe()&&!live.lumiRemoteRestricted())a.add(j);
        }return a;
    }
    static String pendingHost(String url){try{return new URI(url).getHost();}catch(Exception e){return "";}}
    static String checkedURL(String url){
        if(!text(url,4096).equals(url))throw new IllegalArgumentException();
        URI u=URI.create(url);
        String scheme=u.getScheme();
        if((!"https".equalsIgnoreCase(scheme)&&!"http".equalsIgnoreCase(scheme))
                ||u.getRawUserInfo()!=null||u.getRawFragment()!=null||u.getHost()==null
                ||u.getRawAuthority().endsWith(":")||u.getPort()==0||u.getPort()>65535)
            throw new IllegalArgumentException();
        return url;
    }
    static String subscriptionApprovalMessage(String url){
        URI u=URI.create(checkedURL(url));
        boolean cleartext="http".equalsIgnoreCase(u.getScheme());
        String host=u.getHost()+(u.getPort()<0?"":":"+u.getPort());
        // Neither the path nor the query is displayed: either can carry subscription secrets.
        return "来源："+(cleartext?"http://":"https://")+host
                +"\n协议："+(cleartext?"明文 HTTP（未加密，可能被窃听或篡改）":"HTTPS")
                +"\n指纹："+LumiTrust.enc(LumiTrust.hash(url)).substring(0,12)
                +"\n批准后此地址的安卓插件可能在本机运行。请确认来源与电视端一致。";
    }
    static Response change(String url,String token,String signedKey)throws Exception{return change(url,token,signedKey,false);}
    static Response change(String url,String token,String signedKey,boolean reload)throws Exception{
        if(reload&&(signedKey==null||!url.equals(VodConfig.getUrl())))return error(Status.CONFLICT,"source_changed");
        if(LumiBridgePause.paused())return error(Status.CONFLICT,LumiBridgePause.reason());
        if(signedKey==null?!"legacy".equals(LumiTrust.grant(token))||!LumiTrust.trusted(url,VodConfig.getUrl()):!LumiTrust.stillGranted(token,signedKey))
            return error(Status.FORBIDDEN,signedKey==null?"source_trust_required":"subscription_grant_required");
        if(!SWITCH.tryAcquire())return error(Status.CONFLICT,"busy");
        boolean locked=false;
        try{
            if(!(locked=SOURCE.writeLock().tryLock(1,TimeUnit.SECONDS)))return error(Status.CONFLICT,"busy");
            if(localPlayback())return error(Status.CONFLICT,"local_playback_active");
            if(reload&&!url.equals(VodConfig.getUrl()))return error(Status.CONFLICT,"source_changed");
            if(SourceManager.busy()||restoreBusy()||(LumiRemoteParser.pending()||LumiLiveBridge.pending()))return error(Status.CONFLICT,"busy");
            clearGrants();
            CompletableFuture<String> result=new CompletableFuture<>();
            java.util.concurrent.atomic.AtomicReference<VodConfig> attempt=new java.util.concurrent.atomic.AtomicReference<>();
            Config saved=SourceManager.save(pendingHost(url),url); // Database work stays on the request thread.
            final long deadline=SystemClock.elapsedRealtime()+60000,epoch=operationEpoch();
            final LumiTrace.Context correlation=LumiTrace.capture();
            try(LumiUiBoundary.Scope remote=LumiUiBoundary.remote()){
            App.post(()->{
                try(LumiTrace.Scope carried=LumiTrace.carry(correlation)){
                    String interrupted=LumiRequestLifecycle.failure(epoch);if(!interrupted.isEmpty()){result.complete(interrupted);return;}
                    if(SystemClock.elapsedRealtime()>=deadline){result.complete("load_timeout");return;}
                    if(!LumiBridgeService.active||!LumiTrust.auth(token)){result.complete("not_available");return;}
                    if(signedKey!=null&&!LumiTrust.stillGranted(token,signedKey)){result.complete("subscription_grant_required");return;}
                    if(signedKey==null&&(!"legacy".equals(LumiTrust.grant(token))||!LumiTrust.trusted(url,VodConfig.getUrl()))){result.complete("source_trust_required");return;}
                    if(SourceManager.busy()||restoreBusy()){result.complete("busy");return;}
                    if(reload&&!url.equals(VodConfig.getUrl())){result.complete("source_changed");return;}
                    Callback callback=new Callback(){
                        @Override public void start(){attempt.set(VodConfig.get());}
                        @Override public void success(){String stopped=LumiRequestLifecycle.failure(epoch);result.complete(stopped.isEmpty()?"ok":stopped);}
                        @Override public void error(){result.complete("load_failed");}
                        @Override public void error(String ignored){result.complete("load_failed");}
                    };
                    if(reload)SourceManager.reload(saved,callback);else SourceManager.activate(saved,callback);
                }catch(RuntimeException | LinkageError failed){result.complete("load_failed");}
            });}
            String outcome=result.get(60,TimeUnit.SECONDS);
            String stopped=LumiRequestLifecycle.failure(epoch);if(!stopped.isEmpty())return error(Status.CONFLICT,stopped);
            if(!"ok".equals(outcome)){
                if("load_failed".equals(outcome)&&attempt.get()!=null){
                    JsonObject report=new JsonObject();LumiDiagnostics.describe(report,attempt.get());LumiDiagnostics.describePin(report,token);
                    if("failed".equals(report.get("jarState").getAsString())){
                        report.addProperty("ok",false);report.addProperty("error",report.get("jarError").getAsString());LumiTrace.error(report.get("jarError").getAsString());LumiTrace.readiness(report);
                        return reply(Status.CONFLICT,report.toString());
                    }
                }
                return error("load_timeout".equals(outcome)?Status.REQUEST_TIMEOUT:
                    ("not_available".equals(outcome)||"source_trust_required".equals(outcome)||"subscription_grant_required".equals(outcome))?Status.FORBIDDEN:Status.CONFLICT,outcome);
            }
            JsonObject out=new JsonObject();VodConfig active=VodConfig.get();out.addProperty("siteCount",siteList(active).size());
            out.addProperty("config","/lumi/"+token+"/config"); LumiDiagnostics.describe(out,active);LumiDiagnostics.describePin(out,token);LumiTrace.readiness(out);return ok(out);
        }catch(TimeoutException e){return error(Status.REQUEST_TIMEOUT,"load_timeout");}finally{if(locked)SOURCE.writeLock().unlock();SWITCH.release();}
    }
    private static int pinSize(JsonObject input){
        JsonElement e=input.get("size");
        if(e==null||!e.isJsonPrimitive()||!(e.getAsJsonPrimitive().isNumber()||e.getAsJsonPrimitive().isString())
                ||!e.getAsString().matches("0|[1-9][0-9]{0,7}"))throw new IllegalArgumentException();
        int n=Integer.parseInt(e.getAsString());if(n>LumiGiteeFallback.MAX_FILE)throw new IllegalArgumentException();return n;
    }
    private static Response pinAction(String token,String route,JsonObject input)throws InterruptedException{
        String action=route.equals("pinCandidate")?"candidate":route.equals("pinApprove")?"approve":"revoke";
        String sd=field(input,"sourceDigest"),dd=field(input,"declarationDigest"),commit=field(input,"commit"),blob=field(input,"blob");
        int size=pinSize(input);
        String owner=LumiTrust.signedPin(token,field(input,"nonce"),action,sd,dd,commit,blob,size,field(input,"signature"));
        if(owner==null)return error(Status.FORBIDDEN,"pin_signature_invalid");
        if(!SWITCH.tryAcquire())return error(Status.CONFLICT,"busy");
        boolean locked=false;java.util.concurrent.locks.Lock sourceLock="candidate".equals(action)?SOURCE.readLock():SOURCE.writeLock();
        try{
            if(!(locked=sourceLock.tryLock(1,TimeUnit.SECONDS)))return error(Status.CONFLICT,"busy");
            if(localPlayback())return error(Status.CONFLICT,"local_playback_active");
            if(SourceManager.busy()||restoreBusy()||(LumiRemoteParser.pending()||LumiLiveBridge.pending()))return error(Status.CONFLICT,"busy");
            SourceScope scope=new SourceScope();
            LumiGiteePins.Context current=LumiDiagnostics.currentPinContext();
            if(current==null||!current.matches(sd,dd))return error(Status.CONFLICT,"pin_mismatch");
            if(!"granted".equals(LumiTrust.grant(token)))return error(Status.FORBIDDEN,"subscription_grant_required");
            if("candidate".equals(action)){
                if(!LumiGiteePins.available(current,owner))return error(Status.CONFLICT,"pin_unavailable");
                try{if(LumiGiteePins.candidate(current,owner,LumiGiteeHttp::get)==null)return error(Status.CONFLICT,"pin_mismatch");}
                catch(IOException failed){return error(Status.CONFLICT,"pin_candidate_failed");}
            }else if("approve".equals(action)){
                if(!LumiGiteePins.approve(current,owner,commit,blob,size))return error(Status.CONFLICT,"pin_mismatch");
            }else{
                if(!LumiGiteePins.revoke(current,owner,commit,blob,size))return error(Status.CONFLICT,"pin_mismatch");
                clearGrants();
            }
            if(!scope.current())return error(Status.CONFLICT,"source_changed");
            JsonObject reply=new JsonObject();LumiDiagnostics.describePin(reply,token);
            if("revoke".equals(action)){reply.addProperty("pinState","unselected");
                reply.addProperty("pinSourceDigest",sd);reply.addProperty("pinDeclarationDigest",dd);}
            return ok(reply);
        }finally{if(locked)sourceLock.unlock();SWITCH.release();}
    }
    private static volatile long restoreUntil;
    static boolean restoreBusy(){return restoreUntil>SystemClock.elapsedRealtime();}
    // Invoked from the service main thread just once per service lifetime. Upstream's own crash guard remains active.
    static void restoreIfEmpty(){restoreIfEmpty(LumiRequestLifecycle.generation());}
    static void restoreIfEmpty(long epoch){
        if(!LumiRequestLifecycle.valid(epoch)||!SOURCE.writeLock().tryLock())return;
        try {
        VodConfig config=VodConfig.get();
        if(!LumiRequestLifecycle.valid(epoch)||LumiBridgePause.paused()||!LumiBridgeService.active||SourceManager.busy()||SWITCH.availablePermits()==0||restoreBusy()||(LumiRemoteParser.pending()||LumiLiveBridge.pending())||localPlayback()
                ||config==null||config.getSites()!=null&&!config.getSites().isEmpty())return;
        restoreUntil=SystemClock.elapsedRealtime()+60000;
        final long owner=restoreUntil;
        try{config.init().preferSaved().load(new Callback(){
            private void finish(){if(restoreUntil==owner)restoreUntil=0;}
            @Override public void success(){finish();}
            @Override public void error(){finish();}
            @Override public void error(String ignored){finish();}
        });}catch(RuntimeException | LinkageError unavailable){if(restoreUntil==owner)restoreUntil=0;}
        }finally{SOURCE.writeLock().unlock();}
    }
    @Override public Response doResponse(IHTTPSession s,String path,Map<String,String> files){
        final long entryEpoch=LumiRequestLifecycle.generation();
        String peer=LumiTrust.ipv4(s.getRemoteIpAddress()),lan=lan();
        if(!LumiBridgeService.active||peer.isEmpty()||hasOrigin(s)||lan.isEmpty()||!lan.substring(7).equalsIgnoreCase(header(s,"host")))return error(Status.FORBIDDEN,"not_available");
        String[] parts = path.split("/", -1);
        // A slow plugin must leave room for an identity check, status poll or pairing.
        boolean siteCall = parts.length == 4 && parts[3].startsWith("s-");
        Semaphore permits = siteCall ? SLOTS : CONTROL;
        try {
            if (!permits.tryAcquire(siteCall ? 5 : 1, TimeUnit.SECONDS)) {
                return error(Status.SERVICE_UNAVAILABLE, "busy");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return error(Status.SERVICE_UNAVAILABLE, "interrupted");
        }
        LumiTrace.Scope requestTrace=null;LumiRequestLifecycle.Registration work=null;
        try{boolean get=s.getMethod()==NanoHTTPD.Method.GET,post=s.getMethod()==NanoHTTPD.Method.POST;
            if(parts.length==3&&parts[2].equals("pair")){
                if(get){JsonObject j=new JsonObject();j.addProperty("method","POST");return ok(j);}if(!post)return error(Status.METHOD_NOT_ALLOWED,"method");
                JsonObject p=body(s);String name=text(field(p,"deviceName"),80);
                boolean v2=p.has("publicKey")||p.has("proof");
                String t=v2?LumiTrust.pair(field(p,"code"),name,field(p,"publicKey"),field(p,"proof")):LumiTrust.pair(field(p,"code"),name);
                if(t==null)return error(Status.FORBIDDEN,"pair_failed");
                JsonObject j=new JsonObject();j.addProperty("deviceName",LumiBridgeService.deviceName());j.addProperty("serviceName",LumiBridgeService.serviceName());j.addProperty("token",t);
                j.addProperty("subscriptionGrant",LumiTrust.grant(t));
                if(v2)j.addProperty("fingerprint",LumiTrust.fingerprint(t));
                return ok(j);
            }
            if(parts.length==3&&parts[2].equals("identity")){
                if(!post)return error(Status.METHOD_NOT_ALLOWED,"method");JsonObject p=body(s);String c=field(p,"challenge"),ep=field(p,"endpoint");
                if(!c.matches("[0-9a-f]{32}")||!ep.equals(lan.substring(7)))return error(Status.BAD_REQUEST,"identity_invalid");
                List<String> proofs=LumiTrust.proofs(c,ep);if(proofs==null)return error(Status.TOO_MANY_REQUESTS,"busy");JsonObject j=new JsonObject();j.add("proofs",JSON.toJsonTree(proofs));return ok(j);
            }
            if(parts.length!=4||!LumiTrust.auth(parts[2]))return error(Status.NOT_FOUND,"not_found");
            String route=parts[3],token=parts[2],cap=LumiTrust.grant(token);VodConfig v=VodConfig.get();
            if("missing".equals(cap))return error(Status.NOT_FOUND,"not_found");
            if(siteCall||Arrays.asList("config","switch","reload","switchLive","commitLive","liveConfig","pinCandidate","pinApprove").contains(route)){
                STOP_SENSITIVE.set(entryEpoch);work=LumiRequestLifecycle.track(entryEpoch);
                String stale=LumiRequestLifecycle.failure(entryEpoch);if(!stale.isEmpty())return error("not_available".equals(stale)?Status.SERVICE_UNAVAILABLE:Status.CONFLICT,stale);
            }
            // A v2 pairing code alone is insufficient even to fetch or invoke a plugin route.
            if("pending".equals(cap)&&!"status".equals(route))return error(Status.FORBIDDEN,"subscription_grant_required");
            // Local safety pause cannot be cleared by a paired remote device, even a valid signed switch.
            // Status, identity/pairing and permission revocation remain accessible.
            if(LumiBridgePause.paused()&&(siteCall||route.equals("switch")||route.equals("reload")||route.equals("switchLive")||route.equals("commitLive")||route.equals("liveConfig")||route.equals("pinCandidate")||route.equals("pinApprove")))
                return error(Status.CONFLICT,LumiBridgePause.reason());
            if(localPlayback()&&(siteCall||route.equals("config")||route.equals("switch")||route.equals("reload")||route.equals("switchLive")||route.equals("commitLive")||route.equals("liveConfig")||route.equals("pinCandidate")||route.equals("pinApprove")||route.equals("pinRevoke")))
                return error(Status.CONFLICT,"local_playback_active");
            if(post&&("switch".equals(route)||"reload".equals(route)))requestTrace=LumiTrace.request(token,route);
            else if(post&&"switchChallenge".equals(route))requestTrace=LumiTrace.request(token,"switch_challenge");
            else if(post&&Arrays.asList("pinCandidate","pinApprove","pinRevoke").contains(route))
                requestTrace=LumiTrace.request(token,"pinCandidate".equals(route)?"pin_candidate":"pinApprove".equals(route)?"pin_approve":"pin_revoke");
            else if(get&&"config".equals(route))requestTrace=LumiTrace.request(token,"config");
            else if(get&&siteCall){Map<String,String> params=s.getParms();requestTrace=LumiTrace.request(token,params.containsKey("play")||params.containsKey("channel")?"play":route.startsWith("s-live-v2-")||params.containsKey("ids")?"detail":params.containsKey("wd")?"search":params.containsKey("t")?"category":"home");}
            if(route.equals("switchChallenge")){
                if(!post)return error(Status.METHOD_NOT_ALLOWED,"method");
                if(!"granted".equals(cap))return error(Status.FORBIDDEN,"subscription_grant_required");
                if(body(s).entrySet().size()!=0)return error(Status.BAD_REQUEST,"invalid_request");
                String nonce=LumiTrust.challenge(token);if(nonce==null)return error(Status.TOO_MANY_REQUESTS,"busy");
                JsonObject out=new JsonObject();out.addProperty("nonce",nonce);out.addProperty("ttlSeconds",LumiTrust.CHALLENGE_TTL/1000);return ok(out);
            }
            if(Arrays.asList("pinCandidate","pinApprove","pinRevoke").contains(route)){
                if(!post)return error(Status.METHOD_NOT_ALLOWED,"method");
                if(!"granted".equals(cap))return error(Status.FORBIDDEN,"subscription_grant_required");
                return pinAction(token,route,body(s));
            }
            if(route.equals("switchLive")){
                if(!post)return error(Status.METHOD_NOT_ALLOWED,"method");
                if(!"granted".equals(cap))return error(Status.FORBIDDEN,"subscription_grant_required");
                JsonObject input=body(s);String url=checkedURL(field(input,"url"));
                String key=LumiTrust.signedLive(token,field(input,"nonce"),url,field(input,"signature"));
                if(key==null)return error(Status.FORBIDDEN,"live_signature_invalid");
                return switchLive(url,token,key);
            }
            if(route.equals("commitLive")||route.equals("cancelLive")){
                if(!post)return error(Status.METHOD_NOT_ALLOWED,"method");
                if(!"granted".equals(cap))return error(Status.FORBIDDEN,"subscription_grant_required");
                JsonObject input=body(s);
                if(input.entrySet().size()!=5)return error(Status.BAD_REQUEST,"invalid_request");
                String action=route.equals("commitLive")?"commit":"cancel";
                String candidate=field(input,"candidateId"),source=field(input,"sourceId"),previous=field(input,"previousSourceId");
                String key=LumiTrust.signedLiveTransaction(token,field(input,"nonce"),action,candidate,source,previous,field(input,"signature"));
                if(key==null)return error(Status.FORBIDDEN,"live_signature_invalid");
                return confirmLive(token,key,action,candidate,source,previous);
            }
            if(route.equals("liveCandidate")){
                if(!get)return error(Status.METHOD_NOT_ALLOWED,"method");
                if(!"granted".equals(cap))return error(Status.FORBIDDEN,"subscription_grant_required");
                if(s.getParms().size()!=1)return error(Status.BAD_REQUEST,"invalid_request");
                boolean locked=false;
                try{
                    if(!(locked=SOURCE.readLock().tryLock(1,TimeUnit.SECONDS)))return error(Status.CONFLICT,"busy");
                    return ok(LumiIndependentLive.receipt(token,s.getParms().get("candidate")).response());
                }catch(InterruptedException stop){throw stop;}
                catch(Exception failure){return independentLiveFailure(failure);}
                finally{if(locked)SOURCE.readLock().unlock();}
            }
            if(route.equals("liveConfig")||route.startsWith(LumiIndependentLive.PREFIX)){
                if(!get)return error(Status.METHOD_NOT_ALLOWED,"method");
                if(!"granted".equals(cap))return error(Status.FORBIDDEN,"subscription_grant_required");
                return independentLiveResponse(route,token,s.getParms(),lan,peer);
            }
            if(route.equals("reload")){
                if(!post)return error(Status.METHOD_NOT_ALLOWED,"method");
                if(!"granted".equals(cap))return error(Status.FORBIDDEN,"subscription_grant_required");
                JsonObject input=body(s);String url=checkedURL(field(input,"url"));
                if(!url.equals(VodConfig.getUrl()))return error(Status.CONFLICT,"source_changed");
                String key=LumiTrust.signedReload(token,field(input,"nonce"),url,field(input,"signature"));
                if(key==null)return error(Status.FORBIDDEN,"reload_signature_invalid");
                return change(url,token,key,true);
            }
            if(route.equals("switch")){
                if(get){JsonObject j=new JsonObject();j.addProperty("method","POST");return ok(j);}
                if(!post)return error(Status.METHOD_NOT_ALLOWED,"method");
                JsonObject input=body(s);String url=checkedURL(field(input,"url"));String acceptedKey=null;
                if("granted".equals(cap)){
                    if(!input.has("signature")||!input.has("nonce"))return error(Status.FORBIDDEN,"switch_signature_invalid");
                    acceptedKey=LumiTrust.signedSwitch(token,field(input,"nonce"),url,field(input,"signature"));
                    if(acceptedKey==null)return error(Status.FORBIDDEN,"switch_signature_invalid");
                }else if(input.has("signature")||input.has("nonce"))return error(Status.FORBIDDEN,"subscription_grant_required");
                return change(url,token,acceptedKey);
            }
            if(!get)return error(Status.METHOD_NOT_ALLOWED,"method");
            if(route.equals("status")){
                JsonObject j=new JsonObject();j.addProperty("online",true);j.addProperty("deviceName",LumiBridgeService.deviceName());j.addProperty("serviceName",LumiBridgeService.serviceName());j.addProperty("siteCount",siteList(v).size());j.addProperty("version","0.7.3");j.addProperty("build",28);if("granted".equals(cap))j.add("bridgeCapabilities",LumiRemoteParser.capabilities());j.addProperty("subscriptionGrant",cap);
                SiteDiagnostic site=latestSite;
                j.addProperty("lastSiteFailure","pending".equals(cap)||site==null||site.config!=v||!site.owner.equals(LumiTrust.enc(LumiTrust.hash(token)))?"":site.problem.detail);
                if(!"pending".equals(cap)){
                    LumiDiagnostics.describe(j,v,LumiTrace.owns(v,token));LumiDiagnostics.describePin(j,token);
                    if(!j.has("tlsDiagnostic")&&site!=null&&site.config==v&&site.owner.equals(LumiTrust.enc(LumiTrust.hash(token)))&&site.problem.tls!=null)j.add("tlsDiagnostic",site.problem.tls);
                    if(!j.has("artifactFallback")&&site!=null&&site.config==v&&site.owner.equals(LumiTrust.enc(LumiTrust.hash(token)))&&site.problem.fallback!=null)j.addProperty("artifactFallback",site.problem.fallback.code);
                    j.add("diagnosticJournal",LumiTrace.journal(token));j.add("diagnosticContext",LumiDiagnostics.deviceContext());
                    j.addProperty("pluginPaused",LumiBridgePause.paused());j.addProperty("localPlaybackActive",localPlayback());
                    if(LumiBridgePause.paused()){
                        j.addProperty("jarReady",false);j.addProperty("jarState","failed");
                        j.addProperty("jarError",LumiBridgePause.reason());j.addProperty("pauseReason",LumiBridgePause.reason());
                    }
                }
                return ok(j);
            }
            if(route.equals("config")||siteCall){
                Map<String,String> params=s.getParms();boolean dynamic=route.startsWith("s-live-v2-"),player=siteCall&&(params.containsKey("play")||dynamic&&params.containsKey("channel")),playing=false,locked=false;
                try{
                    if(player&&!(playing=PLAY.tryAcquire(100,TimeUnit.MILLISECONDS)))return error(Status.SERVICE_UNAVAILABLE,"busy");
                    if(player&&(LumiRemoteParser.pending()||LumiLiveBridge.pending()))return error(Status.SERVICE_UNAVAILABLE,"busy");
                    if(!(locked=SOURCE.readLock().tryLock(1,TimeUnit.SECONDS)))return error(Status.SERVICE_UNAVAILABLE,"busy");
                    if(localPlayback())return error(Status.CONFLICT,"local_playback_active");
                    SourceScope scope=new SourceScope();
                    if(!scope.current())return error(Status.CONFLICT,"source_changed");
                    if(route.equals("config")){
                        JsonObject j=new JsonObject();if(!scope.id.isEmpty())j.addProperty("sourceId",scope.id);
                        j.add("bridgeCapabilities",LumiRemoteParser.capabilities());
                        j.add("sites",siteList(scope.config));j.add("parses",parses(scope.config));j.add("rules",rules(scope.config));j.add("lives",lives(LiveConfig.get()));
                        if(!scope.current())return error(Status.CONFLICT,"source_changed");
                        rewriteConfig(j,lan,peer);if(!scope.current()){clearGrants();return error(Status.CONFLICT,"source_changed");}
                        String encoded=j.toString();bounded(encoded,MAX_JSON_BYTES);return reply(Status.OK,encoded);
                    }
                    if(dynamic)return liveResponse(scope,route,params,lan,peer,token);
                    String supplied=params.get("source");boolean scoped=route.startsWith("s-v2-");
                    if(scope.id.isEmpty()||supplied!=null&&!scope.id.equals(supplied)
                        ||scoped&&!route.startsWith("s-v2-"+scope.id+"-")
                        ||!scoped&&!scope.id.equals(supplied))return error(Status.CONFLICT,"source_changed");
                    if(scope.config.getSites()!=null)for(Site site:scope.config.getSites()){
                        if(visible(site)&&route.equals(scoped?siteRoute(scope.id,site.getKey()):"s-"+label(site.getKey())))
                            return siteResponse(scope,site,params,lan,peer,token);
                    }
                }finally{if(locked)SOURCE.readLock().unlock();if(playing)PLAY.release();}
            }
            return error(Status.NOT_FOUND,"not_found");
        }catch(IllegalArgumentException|IllegalStateException|JsonParseException e){LumiTrace.failure(e);return error(Status.BAD_REQUEST,"invalid_request");}catch(InterruptedException e){Thread.currentThread().interrupt();return error(Status.SERVICE_UNAVAILABLE,"interrupted");}catch(Exception e){LumiTrace.failure(e);return error(Status.INTERNAL_ERROR,"unavailable");}finally{if(work!=null)work.close();STOP_SENSITIVE.remove();if(requestTrace!=null)requestTrace.close();permits.release();}
    }
    private Response switchLive(String url,String token,String key)throws InterruptedException{
        if(!SWITCH.tryAcquire())return error(Status.CONFLICT,"busy");
        boolean locked=false;
        try(LumiUiBoundary.Scope ui=LumiUiBoundary.remote()){
            if(!(locked=SOURCE.writeLock().tryLock(1,TimeUnit.SECONDS)))return error(Status.CONFLICT,"busy");
            if(LumiBridgePause.paused())return error(Status.CONFLICT,LumiBridgePause.reason());
            if(localPlayback())return error(Status.CONFLICT,"local_playback_active");
            if(SourceManager.busy()||restoreBusy()||LumiRemoteParser.pending()||LumiLiveBridge.pending())return error(Status.CONFLICT,"busy");
            if(!LumiTrust.stillGranted(token,key))return error(Status.FORBIDDEN,"subscription_grant_required");
            LumiIndependentLive.Candidate candidate=LumiIndependentLive.prepare(token,key,url);
            if(ui.probe().requested())return error(Status.CONFLICT,"live_scope_changed");
            return ok(candidate.response());
        }catch(InterruptedException interrupted){throw interrupted;}
        catch(Exception|LinkageError failure){return independentLiveFailure(failure);}
        finally{if(locked)SOURCE.writeLock().unlock();SWITCH.release();}
    }
    private Response confirmLive(String token,String key,String action,String candidate,String source,String previous)throws InterruptedException{
        if(!SWITCH.tryAcquire())return error(Status.CONFLICT,"busy");
        boolean locked=false;
        try{
            if(!(locked=SOURCE.writeLock().tryLock(1,TimeUnit.SECONDS)))return error(Status.CONFLICT,"busy");
            if("commit".equals(action)&&(LumiBridgePause.paused()||localPlayback()||SourceManager.busy()||restoreBusy()||LumiLiveBridge.pending()||LumiRemoteParser.pending()))
                return error(Status.CONFLICT,"busy");
            return ok(LumiIndependentLive.confirm(token,key,action,candidate,source,previous).response());
        }catch(InterruptedException stop){throw stop;}
        catch(Exception|LinkageError failure){return independentLiveFailure(failure);}
        finally{if(locked)SOURCE.writeLock().unlock();SWITCH.release();}
    }
    private Response independentLiveFailure(Throwable failure){
        LumiDiagnostics.Problem problem=LumiDiagnostics.failure(failure,"plugin");LumiTrace.failure(failure);
        JsonObject body=new JsonObject();body.addProperty("ok",false);body.addProperty("error",problem.code);problem.addTo(body);
        Status status="busy".equals(problem.code)?Status.SERVICE_UNAVAILABLE:"live_load_timeout".equals(problem.code)?Status.REQUEST_TIMEOUT:
            problem.code.startsWith("live_")||"drm_required".equals(problem.code)||"parser_interactive_required".equals(problem.code)||"parser_unavailable".equals(problem.code)?Status.CONFLICT:Status.INTERNAL_ERROR;
        return reply(status,body.toString());
    }
    private Response independentLiveResponse(String route,String token,Map<String,String> params,String lan,String peer)throws InterruptedException{
        boolean play=params.containsKey("channel"),playing=false,locked=false;
        try(LumiUiBoundary.Scope ui=LumiUiBoundary.remote()){
            if(play&&!(playing=PLAY.tryAcquire(1,TimeUnit.SECONDS)))return error(Status.SERVICE_UNAVAILABLE,"busy");
            if(!(locked=SOURCE.readLock().tryLock(1,TimeUnit.SECONDS)))return error(Status.CONFLICT,"busy");
            if(LumiBridgePause.paused()||localPlayback()||SourceManager.busy()||restoreBusy()||LumiLiveBridge.pending()||LumiRemoteParser.pending())return error(Status.CONFLICT,"busy");
            String owner=LumiIndependentLive.owner(token),provided=params.get("source");
            if(route.equals("liveConfig")&&provided==null&&LumiIndependentLive.session(owner)==null){
                JsonObject empty=new JsonObject();empty.addProperty("sourceKind","independent_live");empty.add("bridgeCapabilities",LumiRemoteParser.capabilities());
                for(String key:new String[]{"sites","parses","rules","lives"})empty.add(key,new JsonArray());
                return ok(empty);
            }
            LumiIndependentLive.Session session=LumiIndependentLive.require(owner,provided);
            if(route.equals("liveConfig")){
                JsonObject manifest=session.manifest();rewriteConfig(manifest,lan,peer);bounded(manifest.toString(),MAX_JSON_BYTES);return ok(manifest);
            }
            String prefix=LumiIndependentLive.PREFIX+session.id+"-";
            if(!route.startsWith(prefix)||provided==null||!provided.equals(session.id))return error(Status.CONFLICT,"live_scope_changed");
            String id=route.substring(prefix.length());
            JsonObject item=play?LumiLiveBridge.playIndependent(session,id,token,params):LumiLiveBridge.listIndependent(session,id,token);
            if(ui.probe().requested())throw LumiUiBoundary.interactiveFailure();
            if(!session.current())return error(Status.CONFLICT,"live_scope_changed");
            item.addProperty("sourceKind","independent_live");
            if(play){
                LumiLiveBridge.ProxyBinding bound=LumiLiveBridge.bindingIndependent(token,session.id,id);
                for(String k:new String[]{"url","artwork"})if(item.has(k))item.add(k,networkURL(item.get(k),lan,peer,bound));
                for(String k:new String[]{"subs","danmaku"})for(JsonObject row:rows(item,k))
                    if(row.has("url"))row.add("url",networkURL(row.get("url"),lan,peer,bound));
            }else{
                JsonArray rows=new JsonArray();rows.add(item);JsonObject wrapper=new JsonObject();wrapper.add("lives",rows);rewriteConfig(wrapper,lan,peer);
            }
            String encoded=item.toString();bounded(encoded,MAX_JSON_BYTES);return reply(Status.OK,encoded);
        }catch(InterruptedException stop){throw stop;}
        catch(Exception|LinkageError failure){return independentLiveFailure(failure);}
        finally{if(locked)SOURCE.readLock().unlock();if(playing)PLAY.release();}
    }
    private Response liveResponse(SourceScope scope,String route,Map<String,String> params,String lan,String peer,String token)throws InterruptedException{
        if(!"granted".equals(LumiTrust.grant(token)))return error(Status.FORBIDDEN,"subscription_grant_required");
        String prefix="s-live-v2-"+scope.id+"-",provided=params.get("source");
        if(scope.id.isEmpty()||!route.startsWith(prefix)||provided!=null&&!scope.id.equals(provided)||!LumiLiveBridge.shared())
            return error(Status.CONFLICT,"live_scope_changed");
        String id=route.substring(prefix.length());boolean play=params.containsKey("channel");
        LumiUiBoundary.Scope ui=LumiUiBoundary.remote();LumiUiBoundary.Probe probe=ui.probe();
        try(LumiUiBoundary.Scope carried=ui){
            JsonObject item=play?LumiLiveBridge.play(scope.config,scope.id,id,token,params):LumiLiveBridge.list(scope.id,id,token);
            if(probe.requested())throw LumiUiBoundary.interactiveFailure();
            if(!scope.current()||!LumiLiveBridge.shared()||!"granted".equals(LumiTrust.grant(token))){clearGrants();return error(Status.CONFLICT,"live_scope_changed");}
            if(play){
                LumiLiveBridge.ProxyBinding bound=LumiLiveBridge.binding(token,scope.id,id);
                for(String key:new String[]{"url","artwork"})if(item.has(key))item.add(key,networkURL(item.get(key),lan,peer,bound));
                for(String key:new String[]{"subs","danmaku"})for(JsonObject row:rows(item,key))
                    if(row.has("url"))row.add("url",networkURL(row.get("url"),lan,peer,bound));
            }
            else{JsonArray rows=new JsonArray();rows.add(item);JsonObject wrapper=new JsonObject();wrapper.add("lives",rows);rewriteConfig(wrapper,lan,peer);}
            String encoded=item.toString();bounded(encoded,MAX_JSON_BYTES);
            return reply(Status.OK,encoded);
        }catch(InterruptedException stop){throw stop;}
        catch(Exception|LinkageError failure){
            if(!scope.current()){clearGrants();return error(Status.CONFLICT,"live_scope_changed");}
            Throwable diagnosed=probe.requiresInteraction(failure)?LumiUiBoundary.interactiveFailure():failure;
            LumiDiagnostics.Problem problem=LumiDiagnostics.failure(diagnosed,"plugin");LumiTrace.failure(diagnosed);
            JsonObject body=new JsonObject();body.addProperty("ok",false);body.addProperty("error",problem.code);
            problem.addTo(body);
            if("drm_required".equals(problem.code))body.addProperty("drmRequired",true);
            Status http="busy".equals(problem.code)?Status.SERVICE_UNAVAILABLE:"live_load_timeout".equals(problem.code)?Status.REQUEST_TIMEOUT:
                Arrays.asList("live_scope_changed","live_plugin_unavailable","live_snapshot_expired","live_channel_unavailable","live_protocol_unsupported","live_list_too_large","live_catchup_unavailable","drm_required","parser_interactive_required","parser_unknown","parser_unavailable").contains(problem.code)?Status.CONFLICT:Status.INTERNAL_ERROR;
            return reply(http,body.toString());
        }
    }
    private Response siteResponse(SourceScope scope, Site site, Map<String, String> params, String lan, String peer,String token)
            throws InterruptedException {
        LumiUiBoundary.Scope ui=LumiUiBoundary.remote();
        LumiUiBoundary.Probe probe=ui.probe();
        try (LumiUiBoundary.Scope carried=ui) {
            if(LumiBridgePause.paused())return error(Status.CONFLICT,LumiBridgePause.reason());
            if(!LumiGiteePins.permitted(site.getJar()))return error(Status.CONFLICT,"pin_required");
            String raw=query(scope,site,params);boolean player=params.containsKey("play");
            if(probe.requested())throw LumiUiBoundary.interactiveFailure();
            if(!scope.current())return error(Status.CONFLICT,"source_changed");
            try{
                bounded(raw,MAX_JSON_BYTES);
                JsonObject result=new JsonParser().parse(raw).getAsJsonObject();
                rewriteSite(result,player,lan,peer);
                String encoded=result.toString();bounded(encoded,MAX_JSON_BYTES);
                if(!scope.current()){clearGrants();return error(Status.CONFLICT,"source_changed");}
                return reply(Status.OK,encoded);
            }catch(Exception failed){if(player)throw LumiPlayerEvidence.mark(failed,"bridge_encode","bridge_encode_failed");throw failed;}
        } catch (InvalidFilters invalid) {
            return error(Status.BAD_REQUEST, "invalid_filters");
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception | LinkageError failure) {
            if(!scope.current()){clearGrants();return error(Status.CONFLICT,"source_changed");}
            LumiPlayerEvidence.Signal observed=LumiPlayerEvidence.find(failure);
            Throwable diagnosed=probe.requiresInteraction(failure)&&(observed==null||!observed.code.startsWith("provider_"))
                ?LumiUiBoundary.interactiveFailure():failure;
            LumiDiagnostics.Problem f=LumiDiagnostics.failure(diagnosed,"plugin");LumiTrace.failure(diagnosed);
            lastSiteFailure=f.detail;latestSite=new SiteDiagnostic(scope.config,token,f);
            JsonObject reply=new JsonObject();reply.addProperty("ok",false);reply.addProperty("error",f.code);
            f.addTo(reply);LumiDiagnostics.describePin(reply,token);
            if("drm_required".equals(f.code))reply.addProperty("drmRequired",true);
            Status outcome=Arrays.asList("parser_unknown","parser_interactive_required","parser_https_required","parser_unavailable","parser_provider_selected","parser_redirect_required","quality_unavailable","drm_required").contains(f.code)?Status.CONFLICT:"parser_timeout".equals(f.code)?Status.REQUEST_TIMEOUT:Status.INTERNAL_ERROR;
            return reply(outcome,reply.toString());
        }
    }
    static String pluginError(Throwable failure){return LumiDiagnostics.failure(failure).code;}
    private static final class InvalidFilters extends IllegalArgumentException {}
    static void exportSubs(JsonElement raw,JsonObject item){
        if(raw==null||!raw.isJsonObject())return;
        JsonElement src=raw.getAsJsonObject().get("subs");
        if(src==null||!src.isJsonArray())return;
        JsonArray tracks=new JsonArray();int scanned=0;
        for(JsonElement tr:src.getAsJsonArray()){
            if(++scanned>128||tracks.size()>=96)break;
            if(tr==null||!tr.isJsonObject())continue;
            JsonObject row=tr.getAsJsonObject();JsonElement url=row.get("url");
            if(url==null||!url.isJsonPrimitive()||!url.getAsJsonPrimitive().isString())continue;
            String target=url.getAsString();if(target.isEmpty()||target.length()>8192)continue;
            JsonObject clean=new JsonObject();clean.addProperty("url",target);
            for(String k:new String[]{"name","label","lang","format"}){
                JsonElement field=row.get(k);if(field==null||!field.isJsonPrimitive()||!field.getAsJsonPrimitive().isString())continue;
                String v=field.getAsString();if(!v.isEmpty()&&v.length()<=128)clean.addProperty(k,v);
            }
            tracks.add(clean);
        }
        item.add("subs",tracks);
    }
    static JsonObject playbackHeaders(Map<String,String> source){
        JsonObject headers=new JsonObject();if(source==null)return headers;
        // Headers are limited to the playback target returned by SiteApi. The tvOS client still
        // scopes Cookie to that target, strips it at cross-origin redirects, and never forwards auth.
        for(Map.Entry<String,String> h:source.entrySet()){
            String value=h.getValue();if(value==null||value.length()>2048||value.chars().anyMatch(Character::isISOControl))continue;
            for(String key:new String[]{"User-Agent","Referer","Origin","Cookie","Accept","Accept-Language","X-Requested-With"}){
                if(key.equalsIgnoreCase(h.getKey())&&!headers.has(key)){headers.addProperty(key,value);break;}
            }
        }return headers;
    }
    private String query(SourceScope scope,Site site, Map<String,String> p) throws Exception {
        String key = site.getKey();
        String page = p.containsKey("pg") ? p.get("pg") : "1";
        if (p.containsKey("play")) {
            LumiRemoteParser.Choice parser=LumiRemoteParser.choice(scope.config,scope.id,p.get("parserId"));
            Integer quality=LumiMediaContract.quality(p);
            Result result;
            try{result=SiteApi.lumiPlayerContent(key,p.containsKey("flag")?p.get("flag"):"",p.get("play"),quality);}
            catch(Exception failed){throw LumiPlayerEvidence.mark(failed,"plugin_call","plugin_call_failed");}
            catch(LinkageError failed){throw LumiPlayerEvidence.mark(failed,"plugin_call","plugin_call_failed");}
            LumiRequestLifecycle.require(scope.epoch);
            if(result!=null&&result.getDrm()!=null)throw LumiRemoteParser.failure("drm_required","parser_select");
            if(parser!=null&&!scope.current())throw LumiRemoteParser.failure("source_changed","parser_select");
            LumiRemoteParser.Resolved parsed=parser==null?null:LumiRemoteParser.resolve(parser,scope.config,site,result);
            LumiRequestLifecycle.require(scope.epoch);
            try {
            JsonObject item = new JsonObject();
            if(result==null||result.getRealUrl()==null||result.getRealUrl().isEmpty())throw new IOException("Player address unavailable");
            boolean needs=parsed==null&&LumiRemoteParser.requiresParse(result);
            item.addProperty("url",needs?"":parsed==null?result.getRealUrl():parsed.url);
            item.addProperty("parse",needs?1:0);
            if(needs)LumiRemoteParser.parseAdvice(result,scope.config,scope.id,item);
            item.add("header",needs?new JsonObject():playbackHeaders(parsed==null?result.getHeader():parsed.headers));
            if(parsed!=null)item.addProperty("parserId",parser.id);
            item.add("danmaku",LumiMediaContract.mergeComments(LumiMediaContract.comments(result),parsed==null?null:parsed.comments));
            LumiMediaContract.mediaFields(result,item);
            JsonArray subtitles=new JsonArray();for(Sub sub:result.getSubs()){
                if(sub==null||subtitles.size()>=96||sub.getUrl().isEmpty()||sub.getUrl().length()>8192)continue;
                JsonObject track=new JsonObject();track.addProperty("url",sub.getUrl());
                track.addProperty("name",LumiMediaContract.label(sub.getName(),"字幕",128));track.addProperty("lang",LumiMediaContract.label(sub.getLang(),"",128));
                track.addProperty("format",LumiMediaContract.label(sub.getFormat(),"",128));track.addProperty("flag",sub.getFlag());subtitles.add(track);
            }item.add("subs",subtitles);
            return item.toString();
            }catch(Exception failed){throw LumiPlayerEvidence.mark(failed,"bridge_encode","bridge_encode_failed");}
        }
        if (p.containsKey("ids")) return detailResult(SiteApi.detailContent(key,p.get("ids"))).toString();
        if (p.containsKey("wd")) {
            if (!site.isSearchable()) return "{\"list\":[]}";
            return catalogResult(SiteApi.searchContent(site,p.get("wd"),"true".equals(p.get("quick"))&&site.isQuickSearch(),page)).toString();
        }
        if (p.containsKey("t")) {
            HashMap<String,String> filters = new HashMap<>();
            String ext = p.get("ext");
            if (ext != null && !ext.trim().isEmpty()) {
                try {
                    String data = new String(Base64.decode(ext.trim(), Base64.URL_SAFE), StandardCharsets.UTF_8);
                    HashMap<String,String> parsed = JSON.fromJson(data,new TypeToken<HashMap<String,String>>(){}.getType());
                    if (parsed != null) filters = parsed;
                } catch (IllegalArgumentException | JsonParseException malformed) {
                    throw new InvalidFilters();
                }
            }
            return catalogResult(SiteApi.categoryContent(key,p.get("t"),page,true,filters)).toString();
        }
        return catalogResult(SiteApi.homeContent(site)).toString();
    }
}

