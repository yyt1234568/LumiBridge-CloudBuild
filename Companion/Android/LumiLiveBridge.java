// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import com.fongmi.android.tv.api.LiveApi;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.api.parser.LiveParser;
import com.fongmi.android.tv.bean.*;
import com.google.gson.*;
import android.os.SystemClock;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Paired, source-scoped, on-demand dynamic live support. Never exposes plugin
 * declarations, loads an unverified package, mutates native favorites, or bypasses DRM.
 */
public final class LumiLiveBridge {
    private LumiLiveBridge(){}
    static final int MAX_TEXT=2*1024*1024,MAX_CHANNELS=10000,MAX_LINES=128;
    private static final long TTL=300000,LOAD_MS=30000;
    private static final AtomicBoolean PENDING=new AtomicBoolean();
    private static final Map<String,Snapshot> CACHE=new LinkedHashMap<>();
    static boolean pending(){return PENDING.get();}
    static synchronized void clear(){CACHE.clear();}
    /** Explicit malformed privacy declarations fail closed rather than inheriting Gson coercion. */
    public static boolean rawInline(JsonElement row){
        if(row==null||!row.isJsonObject())return false;
        JsonObject object=row.getAsJsonObject();
        // The native bean knows groups; other receivers may understand direct
        // channel(s) arrays. Never let fields lost in the native projection turn
        // an actual or malformed inline declaration into an unrestricted URL.
        for(String key:new String[]{"groups","channels","channel"})if(object.has(key)){
            JsonElement values=object.get(key);
            if(values==null||!values.isJsonArray()||values.getAsJsonArray().size()>0)return true;
        }
        return false;
    }
    public static boolean rawRestricted(JsonElement row,boolean source){
        if(row==null||!row.isJsonObject())return true;
        JsonObject o=row.getAsJsonObject();
        if(o.has("hidden")){
            JsonElement h=o.get("hidden");
            if(h==null||!h.isJsonPrimitive()||!h.getAsJsonPrimitive().isBoolean()||h.getAsBoolean())return true;
        }
        if(o.has("pass")){
            JsonElement p=o.get("pass");
            if(p==null||!p.isJsonPrimitive())return true;
            JsonPrimitive v=p.getAsJsonPrimitive();
            if(source){if(!v.isBoolean()||v.getAsBoolean())return true;}
            else if(!v.isString()||!v.getAsString().isEmpty())return true;
        }
        return false;
    }
    public static void retainRawGroups(String raw,List<Group> groups){
        JsonElement parsed=null;try{if(raw!=null)parsed=new JsonParser().parse(raw);}catch(RuntimeException ignored){}
        retainRawGroups(parsed,groups);
    }
    public static void retainRawGroups(JsonElement raw,List<Group> groups){
        if(groups==null)return;
        boolean aligned=raw!=null&&raw.isJsonArray()&&raw.getAsJsonArray().size()==groups.size();
        for(int i=0;i<groups.size();i++){
            Group group=groups.get(i);if(group!=null&&(!aligned||rawRestricted(raw.getAsJsonArray().get(i),false)))group.lumiRestrictRemote();
        }
    }
    static boolean publicGroup(Group group){return group!=null&&!group.isKeep()&&!group.lumiRemoteRestricted();}
    static boolean dynamicAllowed(Live live){
        if(live==null||live.lumiInlineDeclared()||live.lumiRemoteRestricted()||live.getApi().isEmpty())return false;
        if(live.getGroups().isEmpty())return true;
        // A previously loaded native dynamic source with only protected/empty groups
        // must not receive a fresh alias that could re-fetch that protected source.
        for(Group group:live.getGroups())if(publicGroup(group))for(Channel ch:group.getChannel())if(ch!=null&&!ch.getUrls().isEmpty())return true;
        return false;
    }
    static boolean shared(){
        String vod=VodConfig.getUrl(),live=LiveConfig.getUrl();
        return vod!=null&&!vod.isEmpty()&&vod.equals(live);
    }
    static String id(String source,int index,Live live){
        JsonObject row=new JsonObject();row.addProperty("source",source);row.addProperty("ordinal",index);
        row.addProperty("name",live.getName());row.addProperty("api",live.getApi());row.addProperty("ext",live.getExt());
        row.addProperty("jar",live.getJar());row.addProperty("url",live.getUrl());
        row.addProperty("pass",live.isPass());row.add("header",LumiSources.tree(live.getHeader()));
        return LumiTrust.enc(LumiTrust.hash(row.toString()));
    }
    static String route(String source,String live){return "s-live-v2-"+source+"-"+live;}
    static Live declared(String source,String id)throws IOException{
        if(!shared()||source==null||source.isEmpty()||!source.equals(LumiTrust.enc(LumiTrust.hash(VodConfig.getUrl()))))
            throw error("live_scope_changed");
        if(id==null||!id.matches("[A-Za-z0-9_-]{43}"))throw error("live_channel_unavailable");
        int index=0;for(Live live:LiveConfig.get().getLives()){
            int ordinal=index++;
            if(dynamicAllowed(live)&&id.equals(id(source,ordinal,live)))return live;
        }
        throw error("live_scope_changed");
    }
    static IOException error(String code){return LumiMediaContract.failure(code,"plugin_call");}
    static boolean loadedCsp(Live live){
        if(live==null||live.getApi()==null||!live.getApi().startsWith("csp_")||live.getJar()==null||live.getJar().isEmpty()
                ||!LumiGiteePins.permitted(live.getJar()))return false;
        String digest=BaseLoader.get().loadedHash(live.getJar());
        return digest!=null&&digest.matches("[0-9a-f]{64}");
    }
    public static void checkText(String value)throws IOException{
        if(value==null||value.length()>MAX_TEXT||value.trim().isEmpty()||value.getBytes(StandardCharsets.UTF_8).length>MAX_TEXT)throw error("live_channel_unavailable");
        // Prevent excessive nested untrusted JSON before invoking the exact upstream group parser.
        if(value.trim().startsWith("[")){
            int depth=0;boolean str=false,esc=false;
            for(int i=0;i<value.length();i++){char c=value.charAt(i);
                if(str){if(esc)esc=false;else if(c=='\\')esc=true;else if(c=='"')str=false;continue;}
                if(c=='"')str=true;else if(c=='{'||c=='['){if(++depth>32)throw error("live_channel_unavailable");}
                else if(c=='}'||c==']'){if(--depth<0)throw error("live_channel_unavailable");}
            }
            if(depth!=0||str)throw error("live_channel_unavailable");
        }
    }
    static JsonObject channel(Channel ch){return channel(ch,false);}
    static JsonObject channel(Channel ch,boolean dynamic){
        JsonObject row=new JsonObject();row.addProperty("name",ch.getName());row.addProperty("number",ch.getNumber());
        row.addProperty("id",ch.getTvgId());row.addProperty("epgName",ch.getTvgName());
        row.addProperty("logo",dynamic&&LumiSources.LOOP.matcher(ch.getLogo()).lookingAt()?"":ch.getLogo());
        row.addProperty("epg",dynamic&&LumiSources.LOOP.matcher(ch.getEpg()).lookingAt()?"":ch.getEpg());
        row.addProperty("ua",ch.getUa());row.addProperty("origin",ch.getOrigin());row.addProperty("referer",ch.getReferer());
        row.addProperty("format",ch.getFormat());row.addProperty("parse",ch.getParse());row.addProperty("drmRequired",ch.getDrm()!=null);
        if(!ch.getClick().isEmpty())row.addProperty("interactiveRequired",true);
        JsonArray urls=new JsonArray();
        // Do not export a protected/interactive page as an apparently playable URL.
        if(ch.getDrm()==null&&ch.getParse()==0&&ch.getClick().isEmpty()){
            Channel copy=Channel.create(ch);
            for(int i=0;i<Math.min(MAX_LINES,ch.getUrls().size());i++){
                copy.setIndex(i);String url=copy.getCurrent();
                if(url!=null&&!url.isEmpty()&&url.length()<=32768&&(!dynamic||LumiMediaContract.httpMedia(url)&&!LumiSources.LOOP.matcher(url).lookingAt()))
                    urls.add(new JsonPrimitive(url));
            }
        }
        row.add("urls",urls);
        if(!dynamic&&ch.getUrls().size()>MAX_LINES){row.addProperty("bridgeLinesTruncated",true);row.addProperty("bridgeLineCount",ch.getUrls().size());}
        if(urls.size()>0)row.add("header",LumiSources.playbackHeaders(ch.getHeader()));
        if(ch.getCatchup()!=null)row.add("catchup",LumiSources.tree(ch.getCatchup()));
        return row;
    }
    private static final class Snapshot{
        final String source,id,owner;final long expires;
        final Map<String,Channel> channels=new LinkedHashMap<>();
        final JsonObject manifest=new JsonObject();
        Snapshot(String source,String id,String owner,Live copy)throws IOException{
            this.source=source;this.id=id;this.owner=owner;expires=SystemClock.elapsedRealtime()+TTL;
            byte[] nonce=new byte[16];LumiTrust.RNG.nextBytes(nonce);String salt=LumiTrust.enc(nonce);
            manifest.addProperty("sourceId",source);manifest.addProperty("bridgeLiveId",id);manifest.addProperty("name",copy.getName());
            JsonArray groups=new JsonArray();int groupIndex=0,count=0,totalLines=0,totalBytes=1024;
            for(Group group:copy.getGroups()){
                int gi=groupIndex++;if(!publicGroup(group))continue;
                JsonArray rows=new JsonArray();int channelIndex=0;
                for(Channel ch:group.getChannel()){
                    int ci=channelIndex++;if(ch==null||ch.getUrls().isEmpty())continue;
                    if(++count>MAX_CHANNELS||ch.getUrls().size()>MAX_LINES||(totalLines+=ch.getUrls().size())>50000)throw error("live_list_too_large");
                    String key=LumiTrust.enc(LumiTrust.hash(salt+"\n"+gi+"\n"+ci));
                    channels.put(key,ch);JsonObject row=channel(ch,true);
                    row.addProperty("bridgeChannelId",key);row.addProperty("bridgeLineCount",ch.getUrls().size());
                    JsonArray lines=new JsonArray();for(int i=0;i<ch.getUrls().size();i++){
                        JsonObject line=new JsonObject();line.addProperty("index",i);line.addProperty("name","线路 "+(i+1));lines.add(line);
                    }row.add("bridgeLines",lines);
                    totalBytes+=row.toString().getBytes(StandardCharsets.UTF_8).length+1;
                    if(totalBytes>4*1024*1024)throw error("live_list_too_large");rows.add(row);
                }
                if(rows.size()>0){JsonObject item=new JsonObject();item.addProperty("group",group.getName());item.add("channels",rows);groups.add(item);}
            }
            if(channels.isEmpty())throw error("live_channel_unavailable");
            manifest.add("groups",groups);
            if(manifest.toString().getBytes(StandardCharsets.UTF_8).length>4*1024*1024)throw error("live_list_too_large");
        }
    }
    private static String cacheKey(String owner,String source,String id){return owner+" "+source+" "+id;}
    private static synchronized void remember(Snapshot snap){
        CACHE.values().removeIf(item->item.expires<=SystemClock.elapsedRealtime());
        if(CACHE.size()>=8)CACHE.remove(CACHE.keySet().iterator().next());
        CACHE.put(cacheKey(snap.owner,snap.source,snap.id),snap);
    }
    private static synchronized Snapshot previous(String owner,String source,String id)throws IOException{
        CACHE.values().removeIf(item->item.expires<=SystemClock.elapsedRealtime());
        Snapshot snap=CACHE.get(cacheKey(owner,source,id));if(snap==null)throw error("live_snapshot_expired");return snap;
    }
    static JsonObject list(String source,String id,String token)throws Exception{
        Live live=declared(source,id);if(!loadedCsp(live))throw error("live_plugin_unavailable");
        String owner=LumiTrust.enc(LumiTrust.hash(token));
        // Refresh invalidates previously issued channel IDs and exact media grants
        // for this owner/source/declaration, including if the new list fails closed.
        synchronized(LumiLiveBridge.class){CACHE.remove(cacheKey(owner,source,id));}
        LumiSources.revokeLiveGrants(owner,source,id);
        Snapshot snap=boundedWork(()->{
            LumiBridgePause.requirePlugin();
            if(!loadedCsp(live))throw error("live_plugin_unavailable");
            Live copy=Live.objectFrom(LumiSources.tree(live),live.getJar());
            if(copy==null||copy.getApi().isEmpty()||!copy.getJar().equals(live.getJar()))throw error("live_plugin_unavailable");
            copy.getGroups().clear();copy.setPass(false);
            String text=BaseLoader.get().lumiLoadedLiveSpider(copy.getName(),copy.getApi(),copy.getExt(),copy.getJar()).liveContent(copy.getUrl());
            checkText(text);LiveParser.lumiBoundedText(copy,text);
            return new Snapshot(source,id,owner,copy);
        },LOAD_MS,"lumi-live");
        declared(source,id);if(!LumiTrust.auth(token)||LumiBridgePause.paused())throw error("live_scope_changed");
        remember(snap);return new JsonParser().parse(snap.manifest.toString()).getAsJsonObject();
    }
    static int line(String value,int max)throws IOException{
        if(value==null||!value.matches("0|[1-9][0-9]{0,2}"))throw error("live_channel_unavailable");
        int index=Integer.parseInt(value);if(index>=max)throw error("live_channel_unavailable");return index;
    }
    static <T> T boundedWork(Callable<T> callable,long limit,String label)throws Exception{
        if(!PENDING.compareAndSet(false,true))throw error("busy");
        CompletableFuture<T> answer=new CompletableFuture<>();
        Thread worker=new Thread(LumiUiBoundary.carry((Runnable)()->{
            try{answer.complete(callable.call());}
            catch(Throwable failed){answer.completeExceptionally(failed);}
            finally{PENDING.set(false);}
        }),label);
        worker.setDaemon(true);
        try{worker.start();}catch(RuntimeException|Error failed){PENDING.set(false);throw failed;}
        try{return answer.get(limit,TimeUnit.MILLISECONDS);}
        catch(TimeoutException failed){worker.interrupt();throw error("live_load_timeout");}
        catch(InterruptedException failed){worker.interrupt();throw failed;}
        catch(ExecutionException failure){Throwable cause=failure.getCause();if(cause instanceof Exception)throw (Exception)cause;if(cause instanceof LinkageError)throw (LinkageError)cause;throw error("live_channel_unavailable");}
    }
    private static Result boundedPlay(Channel chosen)throws Exception{
        return boundedWork(()->{LumiBridgePause.requirePlugin();return LiveApi.getUrl(chosen);},LOAD_MS,"lumi-live-play");
    }
    /** An issued local media URL is tied to the exact live declaration and paired owner,
     * not the upstream process-global recent loader. No raw token is stored. */
    public static final class ProxyBinding {
        final String owner,source,id;final long revision,expires;volatile boolean revoked;
        boolean matches(String owner,String source,String id){return this.owner.equals(owner)&&this.source.equals(source)&&this.id.equals(id);}
        ProxyBinding(String owner,String source,String id){this.owner=owner;this.source=source;this.id=id;revision=VodConfig.getDiscoveryRevision();expires=SystemClock.elapsedRealtime()+600000;}
        boolean same(ProxyBinding other){return other!=null&&owner.equals(other.owner)&&source.equals(other.source)&&id.equals(other.id)&&revision==other.revision;}
        public Object[] proxy(Map<String,String> params)throws Exception{
            if(!LumiSources.SOURCE.readLock().tryLock(1,TimeUnit.SECONDS))throw error("busy");
            try(LumiUiBoundary.Scope ui=LumiUiBoundary.remote()){
                if(revoked||revision!=VodConfig.getDiscoveryRevision()||expires<=SystemClock.elapsedRealtime()||!LumiBridgeService.active||LumiBridgePause.paused()||LumiSources.localPlayback()
                        ||!"granted".equals(LumiTrust.localGrant(owner)))throw error("live_scope_changed");
                Live live=declared(source,id);if(!loadedCsp(live))throw error("live_plugin_unavailable");
                Object[] response=BaseLoader.get().lumiLiveProxyFor(live.getName(),live.getApi(),live.getExt(),live.getJar(),params);
                if(ui.probe().requested())throw LumiUiBoundary.interactiveFailure();
                return response;
            }finally{LumiSources.SOURCE.readLock().unlock();}
        }
        public void mediaHeaders(Map<String,String> to,Map<String,String> headers){
            for(Map.Entry<String,String> e:headers.entrySet())if(Arrays.asList("range","if-range","user-agent","referer","origin","accept","accept-language","accept-encoding","cookie").contains(e.getKey().toLowerCase(Locale.ROOT)))
                to.putIfAbsent(e.getKey(),e.getValue());
        }
    }
    static ProxyBinding binding(String token,String source,String id){return new ProxyBinding(LumiTrust.enc(LumiTrust.hash(token)),source,id);}
    static JsonObject play(VodConfig config,String source,String id,String token,Map<String,String> params)throws Exception{
        Live live=declared(source,id);
        Snapshot snap=previous(LumiTrust.enc(LumiTrust.hash(token)),source,id);
        String channel=params.get("channel");Channel original=channel==null?null:snap.channels.get(channel);
        if(original==null)throw error("live_channel_unavailable");
        if(original.getDrm()!=null)throw error("drm_required");
        if(!original.getClick().isEmpty())throw error("parser_interactive_required");
        int index=line(params.get("line"),original.getUrls().size());
        Channel chosen=Channel.create(original);chosen.setIndex(index);
        LumiRemoteParser.Choice parser=LumiRemoteParser.choice(config,source,params.get("parserId"));
        // Actual remote selected live line through upstream Source.fetch under the same global PLAY lock.
        Result result=boundedPlay(chosen);LumiMediaContract.requireUnprotected(result);
        Site descriptor=new Site();descriptor.setApi(live.getApi());descriptor.setJar(live.getJar());
        LumiRemoteParser.Resolved resolved=parser==null?null:LumiRemoteParser.resolve(parser,config,descriptor,result);
        boolean needs=resolved==null&&LumiRemoteParser.requiresParse(result);
        String url=resolved==null?result.getRealUrl():resolved.url;
        if(!needs&&!LumiMediaContract.httpMedia(url))throw error("live_protocol_unsupported");
        JsonObject item=new JsonObject();item.addProperty("url",needs?"":url);item.addProperty("parse",needs?1:0);
        if(needs)LumiRemoteParser.parseAdvice(result,config,source,item);
        item.add("header",needs?new JsonObject():LumiSources.playbackHeaders(resolved==null?result.getHeader():resolved.headers));
        item.add("danmaku",LumiMediaContract.mergeComments(LumiMediaContract.comments(result),resolved==null?null:resolved.comments));
        item.addProperty("bridgeChannelId",channel);item.addProperty("line",index);
        LumiMediaContract.mediaFields(result,item);
        declared(source,id);return item;
    }
}
