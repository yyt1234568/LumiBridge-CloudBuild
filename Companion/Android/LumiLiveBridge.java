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
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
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
    private static final java.util.concurrent.atomic.AtomicReference<Thread> ACTIVE=new java.util.concurrent.atomic.AtomicReference<>();
    static void cancelPending(){Thread thread=ACTIVE.get();if(thread!=null&&thread!=Thread.currentThread())thread.interrupt();}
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
    /** Native text parsing normally merges by display name. That can mix stripped
     * password-group names or distinct provider channels. This exact stricter branch
     * is used only by lumiBoundedText; native local UI keeps its original behavior. */
    public static Group textGroup(Live live,Group wanted){
        for(Group g:live.getGroups())if(g!=null&&g.getName().equals(wanted.getName())
                &&g.lumiRemoteRestricted()==wanted.lumiRemoteRestricted()&&g.isKeep()==wanted.isKeep()
                &&g.getPass().equals(wanted.getPass()))return g;
        live.getGroups().add(wanted);return wanted;
    }
    public static Channel textChannel(Group group,String name,String declaredTvgId){
        boolean known=declaredTvgId!=null&&!declaredTvgId.trim().isEmpty()&&declaredTvgId.length()<=4096
            &&!declaredTvgId.chars().anyMatch(Character::isISOControl);
        if(known)for(Channel ch:group.getChannel())if(ch!=null&&name.equals(ch.getName())&&declaredTvgId.equals(ch.lumiDeclaredTvgId()))return ch;
        // Without the actual provider identifier, keep one row and its multiple
        // declared lines intact; never guess that another same-name row is equal.
        Channel ch=Channel.create(name);if(known)ch.setTvgId(declaredTvgId);group.getChannel().add(ch);return ch;
    }
    static boolean dynamicAllowed(Live live){
        if(live==null||!live.lumiRemoteProjectionSafe()||live.lumiInlineDeclared()||live.lumiRemoteRestricted()||live.getApi().isEmpty())return false;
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
    static String stableLive(String source,Live live){
        JsonObject j=new JsonObject();j.addProperty("domain","live-stable-v1");j.addProperty("source",source);
        j.addProperty("name",live.getName());j.addProperty("api",live.getApi());j.addProperty("ext",live.getExt());
        j.addProperty("jar",live.getJar());j.addProperty("url",live.getUrl());
        j.add("header",LumiSources.tree(live.getHeader()==null?Collections.emptyMap():new TreeMap<>(live.getHeader())));
        return LumiTrust.enc(LumiTrust.hash(j.toString()));
    }
    static String uniqueStableLive(String source,Live selected,List<Live> lives){
        String hash=stableLive(source,selected);int count=0;
        for(Live live:lives)if(live!=null&&hash.equals(stableLive(source,live)))count++;
        return count==1?hash:"";
    }
    static String stableChannel(String stableLive,Channel ch){
        if(stableLive.isEmpty()||ch.getDrm()!=null||!ch.getClick().isEmpty())return "";
        JsonObject key=new JsonObject();key.addProperty("scope",stableLive);
        String rawTvgId=ch.lumiDeclaredTvgId(); // NOT getTvgId(), which falls back to getName().
        if(rawTvgId!=null&&!rawTvgId.isEmpty()&&rawTvgId.length()<=4096&&!rawTvgId.chars().anyMatch(Character::isISOControl)){
            key.addProperty("providerTvgId",rawTvgId);
        }else{
            if(ch.getUrls().size()>MAX_LINES)return "";
            List<String> exact=new ArrayList<>();
            for(String u:ch.getUrls())if(u==null||u.isEmpty()||u.length()>32768)return "";else exact.add(u);
            if(exact.isEmpty()||exact.size()>MAX_LINES)return "";
            Collections.sort(exact);key.add("exactLineSet",LumiSources.tree(exact));
        }
        return LumiTrust.enc(LumiTrust.hash("live-channel-stable-v1\n"+key));
    }
    static String stableLine(String channel,String raw,List<String> urls){
        if(channel.isEmpty()||raw==null||raw.isEmpty()||raw.length()>32768||Collections.frequency(urls,raw)!=1)return "";
        return LumiTrust.enc(LumiTrust.hash("live-line-stable-v1\n"+channel+"\n"+raw));
    }
    static String guideURL(String value){
        if(value==null||value.isEmpty()||value.length()>8192||value.chars().anyMatch(Character::isISOControl))return "";
        List<String> accepted=new ArrayList<>();
        for(String part:value.split(",",-1)){
            if(accepted.size()>=8)break;
            String text=part.trim(),test=text.replace("{date}","2000-01-01").replace("{id}","x").replace("{name}","x").replace("{epg}","x");
            if(LumiRemoteParser.publicMedia(test)&&!test.contains("{")&&!test.contains("}"))accepted.add(text);
        }
        StringBuilder result=new StringBuilder();for(String a:accepted){if(result.length()>0)result.append(',');result.append(a);}return result.toString();
    }
    static void parentGuide(JsonObject row,Live live){
        String epg=guideURL(live.getEpg());if(!epg.isEmpty())row.addProperty("epg",epg);
        row.addProperty("timeZone",live.getZoneId().getId());
        Catchup catchup=live.getCatchup();if(catchup!=null&&!catchup.isEmpty()&&safeRuleShape(catchup))row.add("catchup",LumiSources.tree(catchup));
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
        row.addProperty("epg",dynamic?guideURL(ch.getEpg()):ch.getEpg());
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
        if(urls.size()>0){
            JsonObject headers=LumiSources.playbackHeaders(ch.getHeader());
            if(dynamic){List<String> remove=new ArrayList<>();for(Map.Entry<String,JsonElement> h:headers.entrySet())if(h.getKey().equalsIgnoreCase("Cookie"))remove.add(h.getKey());for(String k:remove)headers.remove(k);}
            row.add("header",headers);
        }
        if(ch.getCatchup()!=null&&(!dynamic||safeRuleShape(ch.getCatchup())))row.add("catchup",LumiSources.tree(ch.getCatchup()));
        return row;
    }
    private static final class Snapshot{
        final String source,id,owner;final long expires,epoch;
        final Map<String,Channel> channels=new LinkedHashMap<>();
        final JsonObject manifest=new JsonObject();
        Snapshot(String source,String id,String owner,String stableLive,Live copy,long epoch)throws IOException{
            this.epoch=epoch;this.source=source;this.id=id;this.owner=owner;expires=SystemClock.elapsedRealtime()+TTL;
            byte[] nonce=new byte[16];LumiTrust.RNG.nextBytes(nonce);String salt=LumiTrust.enc(nonce);
            manifest.addProperty("sourceId",source);manifest.addProperty("bridgeLiveId",id);manifest.addProperty("name",copy.getName());
            if(!stableLive.isEmpty())manifest.addProperty("bridgeStableLiveId",stableLive);
            parentGuide(manifest,copy);
            Map<Channel,String> identities=new IdentityHashMap<>();Map<String,Integer> occurrences=new HashMap<>();
            int verifiedChannels=0,verifiedLines=0;
            for(Group g:copy.getGroups())if(publicGroup(g))for(Channel ch:g.getChannel())if(ch!=null&&!ch.getUrls().isEmpty()){
                if(++verifiedChannels>MAX_CHANNELS||ch.getUrls().size()>MAX_LINES||(verifiedLines+=ch.getUrls().size())>50000)throw error("live_list_too_large");
                String stable=stableChannel(stableLive,ch);identities.put(ch,stable);
                if(!stable.isEmpty())occurrences.put(stable,occurrences.getOrDefault(stable,0)+1);
            }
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
                    String stable=identities.getOrDefault(ch,"");
                    if(!stable.isEmpty()&&occurrences.getOrDefault(stable,0)==1)row.addProperty("bridgeStableChannelId",stable);else stable="";
                    row.addProperty("timeZone",copy.getZoneId().getId());
                    if(row.get("epg").getAsString().isEmpty()&&manifest.has("epg"))row.add("epg",manifest.get("epg"));
                    JsonArray lines=new JsonArray();for(int i=0;i<ch.getUrls().size();i++){
                        JsonObject line=new JsonObject();line.addProperty("index",i);
                        Channel selected=Channel.create(ch);selected.setIndex(i);
                        line.addProperty("name",LumiMediaContract.label(selected.getLine(),"线路 "+(i+1),128));
                        String lineID=stableLine(stable,ch.getUrls().get(i),ch.getUrls());
                        if(!lineID.isEmpty())line.addProperty("bridgeStableLineId",lineID);
                        Catchup replay=replayRule(selected,copy);
                        line.addProperty("catchupAvailable",replay!=null);
                        if(replay!=null){int days=declaredDays(replay);if(days>0)line.addProperty("catchupDays",days);}
                        lines.add(line);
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
    private static synchronized void remember(Snapshot snap)throws IOException{
        LumiRequestLifecycle.require(snap.epoch);
        CACHE.values().removeIf(item->item.expires<=SystemClock.elapsedRealtime());
        if(CACHE.size()>=8)CACHE.remove(CACHE.keySet().iterator().next());
        CACHE.put(cacheKey(snap.owner,snap.source,snap.id),snap);
    }
    private static synchronized Snapshot previous(String owner,String source,String id)throws IOException{
        CACHE.values().removeIf(item->item.expires<=SystemClock.elapsedRealtime());
        Snapshot snap=CACHE.get(cacheKey(owner,source,id));if(snap==null||!LumiRequestLifecycle.valid(snap.epoch))throw error("live_snapshot_expired");return snap;
    }
    static synchronized void forgetSource(String owner,String source){CACHE.values().removeIf(s->s.owner.equals(owner)&&s.source.equals(source));}
    private interface LiveGuard{Live declared()throws IOException;}
    static JsonObject list(String source,String id,String token)throws Exception{return listScoped(source,id,token,()->declared(source,id),LiveConfig.get().getLives());}
    static JsonObject listIndependent(LumiIndependentLive.Session session,String id,String token)throws Exception{return listScoped(session.id,id,token,()->session.declared(id),session.lives);}
    private static JsonObject listScoped(String source,String id,String token,LiveGuard guard,List<Live> declarations)throws Exception{
        final long epoch=LumiSources.operationEpoch();LumiRequestLifecycle.require(epoch);
        Live live=guard.declared();if(!loadedCsp(live))throw error("live_plugin_unavailable");
        String persistent=uniqueStableLive(source,live,declarations);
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
            LumiRequestLifecycle.require(epoch);return new Snapshot(source,id,owner,persistent,copy,epoch);
        },LOAD_MS,"lumi-live");
        LumiRequestLifecycle.require(epoch);guard.declared();if(!LumiTrust.auth(token)||LumiBridgePause.paused())throw error("live_scope_changed");
        remember(snap);return new JsonParser().parse(snap.manifest.toString()).getAsJsonObject();
    }
    static int line(String value,int max)throws IOException{
        if(value==null||!value.matches("0|[1-9][0-9]{0,2}"))throw error("live_channel_unavailable");
        int index=Integer.parseInt(value);if(index>=max)throw error("live_channel_unavailable");return index;
    }
    static <T> T boundedWork(Callable<T> callable,long limit,String label)throws Exception{
        if(!PENDING.compareAndSet(false,true))throw error("busy");
        CompletableFuture<T> answer=new CompletableFuture<>();
        final Long issued=LumiSources.requestEpoch();
        Thread worker=new Thread(LumiUiBoundary.carry((Runnable)()->{
            try{
                // Keep cancellation inside this try/finally: a dropped Runnable
                // would leave PENDING set and its caller without a result.
                if(issued!=null)LumiRequestLifecycle.require(issued);
                T value=callable.call();
                if(issued!=null)LumiRequestLifecycle.require(issued);
                answer.complete(value);
            }
            catch(Throwable failed){answer.completeExceptionally(failed);}
            finally{ACTIVE.compareAndSet(Thread.currentThread(),null);PENDING.set(false);}
        }),label);
        worker.setDaemon(true);ACTIVE.set(worker);
        try{worker.start();}catch(RuntimeException|Error failed){ACTIVE.compareAndSet(worker,null);PENDING.set(false);throw failed;}
        try{return answer.get(limit,TimeUnit.MILLISECONDS);}
        catch(TimeoutException failed){worker.interrupt();throw error("live_load_timeout");}
        catch(InterruptedException failed){worker.interrupt();throw failed;}
        catch(ExecutionException failure){Throwable cause=failure.getCause();if(cause instanceof Exception)throw (Exception)cause;if(cause instanceof LinkageError)throw (LinkageError)cause;throw error("live_channel_unavailable");}
    }
    private static final Pattern REPLAY_TAG=Pattern.compile("\\$?\\{([^}]+)\\}");
    private static final Set<String> DATE_FORMATS=new HashSet<>(Arrays.asList("timestamp","yyyyMMddHHmmss","yyyy-MM-dd HH:mm:ss","yyyy-MM-dd'T'HH:mm:ss","yyyyMMddHHmm","yyyy-MM-dd"));
    static int declaredDays(Catchup c){
        String v=c.getDays();if(v.isEmpty())return 0;
        if(!v.matches("[1-9][0-9]?"))return -1;
        int n=Integer.parseInt(v);return n<=30?n:-1;
    }
    static boolean safeRuleShape(Catchup c){
        if(c==null||c.isEmpty()||declaredDays(c)<0||!Arrays.asList("","append","default").contains(c.getType()))return false;
        String src=c.getSource(),rx=c.getRegex(),rep=c.getReplace();
        if(src.length()>8192||src.chars().anyMatch(Character::isISOControl))return false;
        // Only the official known PLTV replacement or literal contained regex is supported.
        if(!rep.isEmpty()&&(!"/PLTV/".equals(rx)||!"/PLTV/,/TVOD/".equals(rep)))return false;
        if(!rx.isEmpty()&&!rx.matches("[A-Za-z0-9/_-]{1,128}"))return false;
        Matcher tags=REPLAY_TAG.matcher(src);int n=0;
        while(tags.find()){
            String tag=tags.group(1);
            if(++n>16)return false;
            if(!("utc:".equals(tag)||"utcend:".equals(tag)||((tag.startsWith("(b)")||tag.startsWith("(e)"))&&DATE_FORMATS.contains(tag.substring(3)))))return false;
        }
        if(n==0||REPLAY_TAG.matcher(src).replaceAll("").contains("{")||REPLAY_TAG.matcher(src).replaceAll("").contains("}"))return false;
        if("default".equals(c.getType()))return LumiRemoteParser.publicMedia(REPLAY_TAG.matcher(src).replaceAll("946684800"));
        return !src.startsWith("//")&&!src.contains("://");
    }
    static boolean sameMediaOrigin(String a,String b){
        try{
            URI x=URI.create(a),y=URI.create(b);int xp=x.getPort()<0?("https".equalsIgnoreCase(x.getScheme())?443:80):x.getPort(),yp=y.getPort()<0?("https".equalsIgnoreCase(y.getScheme())?443:80):y.getPort();
            return x.getHost()!=null&&y.getHost()!=null&&x.getHost().equalsIgnoreCase(y.getHost())&&x.getScheme().equalsIgnoreCase(y.getScheme())&&xp==yp;
        }catch(RuntimeException bad){return false;}
    }
    private static String formatReplay(Catchup rule,String original,long start,long end,Live live)throws IOException{
        EpgData data=new EpgData();data.setStartTime(start*1000);data.setEndTime(end*1000);
        String generated;
        try{generated=rule.lumiFormat(original,data,live.getZoneId()).replace(" ","%20");}
        catch(RuntimeException malformed){throw error("live_catchup_unavailable");}
        if(!LumiRemoteParser.publicMedia(generated)||!sameMediaOrigin(original,generated))throw error("live_catchup_unavailable");
        return generated;
    }
    static Catchup replayRule(Channel selected,Live live){
        String original=selected.getCurrent();
        if(selected.getDrm()!=null||!selected.getClick().isEmpty()||selected.getParse()!=0||!LumiRemoteParser.publicMedia(original))return null;
        Catchup rule=selected.getCatchup();
        if(rule==null||rule.isEmpty()){if(!original.contains("/PLTV/"))return null;rule=Catchup.PLTV();}
        if(!safeRuleShape(rule)||!rule.getRegex().isEmpty()&&!original.contains(rule.getRegex()))return null;
        // Validate sample output origin/format, NOT contact the provider or invent a replay.
        try{formatReplay(rule,original,946684800L,946688400L,live);return rule;}
        catch(IOException unavailable){return null;}
    }
    private static long replayTime(String s)throws IOException{
        if(s==null||!s.matches("[1-9][0-9]{8,10}"))throw error("live_catchup_unavailable");
        try{return Long.parseLong(s);}catch(NumberFormatException bad){throw error("live_catchup_unavailable");}
    }
    private static Result boundedPlay(Channel chosen)throws Exception{
        return boundedWork(()->{LumiBridgePause.requirePlugin();return LiveApi.getUrl(chosen);},LOAD_MS,"lumi-live-play");
    }
    /** An issued local media URL is tied to the exact live declaration and paired owner,
     * not the upstream process-global recent loader. No raw token is stored. */
    public static final class ProxyBinding {
        final String owner,source,id;final long revision,expires,epoch;final boolean independent;volatile boolean revoked;
        boolean matches(String owner,String source,String id){return this.owner.equals(owner)&&this.source.equals(source)&&this.id.equals(id);}
        ProxyBinding(String owner,String source,String id,boolean independent){this.owner=owner;this.source=source;this.id=id;this.independent=independent;epoch=LumiSources.operationEpoch();revision=VodConfig.getDiscoveryRevision();expires=SystemClock.elapsedRealtime()+600000;}
        boolean same(ProxyBinding other){return other!=null&&owner.equals(other.owner)&&source.equals(other.source)&&id.equals(other.id)&&independent==other.independent&&revision==other.revision&&epoch==other.epoch;}
        public Object[] proxy(Map<String,String> params)throws Exception{
            if(!LumiSources.SOURCE.readLock().tryLock(1,TimeUnit.SECONDS))throw error("busy");
            try(LumiUiBoundary.Scope ui=LumiUiBoundary.remote()){
                if(revoked||!LumiRequestLifecycle.valid(epoch)||revision!=VodConfig.getDiscoveryRevision()||expires<=SystemClock.elapsedRealtime()||!LumiBridgeService.active||LumiBridgePause.paused()||LumiSources.localPlayback()
                        ||!"granted".equals(LumiTrust.localGrant(owner)))throw error("live_scope_changed");
                Live live=independent?LumiIndependentLive.require(owner,source).declared(id):declared(source,id);if(!loadedCsp(live))throw error("live_plugin_unavailable");
                Object[] response=BaseLoader.get().lumiLiveProxyFor(live.getName(),live.getApi(),live.getExt(),live.getJar(),params);
                LumiRequestLifecycle.require(epoch);if(revoked)throw error("live_scope_changed");
                if(ui.probe().requested())throw LumiUiBoundary.interactiveFailure();
                return response;
            }finally{LumiSources.SOURCE.readLock().unlock();}
        }
        public void mediaHeaders(Map<String,String> to,Map<String,String> headers){
            for(Map.Entry<String,String> e:headers.entrySet())if(Arrays.asList("range","if-range","user-agent","referer","origin","accept","accept-language","accept-encoding","cookie").contains(e.getKey().toLowerCase(Locale.ROOT)))
                to.putIfAbsent(e.getKey(),e.getValue());
        }
    }
    static ProxyBinding binding(String token,String source,String id){return new ProxyBinding(LumiTrust.enc(LumiTrust.hash(token)),source,id,false);}
    static ProxyBinding bindingIndependent(String token,String source,String id){return new ProxyBinding(LumiTrust.enc(LumiTrust.hash(token)),source,id,true);}
    static JsonObject play(VodConfig config,String source,String id,String token,Map<String,String> params)throws Exception{
        return playScoped(config,source,id,token,params,()->declared(source,id));
    }
    static JsonObject playIndependent(LumiIndependentLive.Session session,String id,String token,Map<String,String> params)throws Exception{
        if(params.containsKey("parserId")||params.containsKey("quality"))throw error("parser_unavailable");
        return playScoped(null,session.id,id,token,params,()->session.declared(id));
    }
    private static JsonObject playScoped(VodConfig config,String source,String id,String token,Map<String,String> params,LiveGuard guard)throws Exception{
        final long epoch=LumiSources.operationEpoch();LumiRequestLifecycle.require(epoch);
        Live live=guard.declared();
        Snapshot snap=previous(LumiTrust.enc(LumiTrust.hash(token)),source,id);
        String channel=params.get("channel");Channel original=channel==null?null:snap.channels.get(channel);
        if(original==null)throw error("live_channel_unavailable");
        if(original.getDrm()!=null)throw error("drm_required");
        if(!original.getClick().isEmpty())throw error("parser_interactive_required");
        int index=line(params.get("line"),original.getUrls().size());
        Channel chosen=Channel.create(original);chosen.setIndex(index);
        boolean replay=params.containsKey("catchupStart")||params.containsKey("catchupEnd");
        long start=0,end=0;String replayURL="";
        if(replay){
            if(params.containsKey("parserId")||params.containsKey("quality"))throw error("live_catchup_unavailable");
            start=replayTime(params.get("catchupStart"));end=replayTime(params.get("catchupEnd"));
            Catchup rule=replayRule(chosen,live);if(rule==null)throw error("live_catchup_unavailable");
            long now=System.currentTimeMillis()/1000;int days=declaredDays(rule);
            if(start>=end||end>now||end-start>24*60*60||now-start>(days>0?days:1)*86400L)throw error("live_catchup_unavailable");
            replayURL=formatReplay(rule,chosen.getCurrent(),start,end,live);
            chosen.setUrls(new ArrayList<>(Collections.singletonList(replayURL)));chosen.setIndex(0);
        }
        LumiRemoteParser.Choice parser=config==null?null:LumiRemoteParser.choice(config,source,params.get("parserId"));
        // Actual remote selected live line through upstream Source.fetch under the same global PLAY lock.
        Result result=boundedPlay(chosen);LumiRequestLifecycle.require(epoch);LumiMediaContract.requireUnprotected(result);
        Site descriptor=new Site();descriptor.setApi(live.getApi());descriptor.setJar(live.getJar());
        LumiRemoteParser.Resolved resolved=parser==null?null:LumiRemoteParser.resolve(parser,config,descriptor,result);
        boolean needs=resolved==null&&LumiRemoteParser.requiresParse(result);
        String url=resolved==null?result.getRealUrl():resolved.url;
        if(replay&&(needs||!LumiRemoteParser.publicMedia(url)||!sameMediaOrigin(replayURL,url)))throw error("live_catchup_unavailable");
        if(!needs&&!LumiMediaContract.httpMedia(url))throw error("live_protocol_unsupported");
        JsonObject item=new JsonObject();item.addProperty("url",needs?"":url);item.addProperty("parse",needs?1:0);
        if(needs){if(config!=null)LumiRemoteParser.parseAdvice(result,config,source,item);else{item.addProperty("parseReason","provider_parser_unconfigured");item.add("parserCandidateIds",new JsonArray());}}
        item.add("header",needs?new JsonObject():LumiSources.playbackHeaders(resolved==null?result.getHeader():resolved.headers));
        item.add("danmaku",LumiMediaContract.mergeComments(LumiMediaContract.comments(result),resolved==null?null:resolved.comments));
        item.addProperty("sourceId",source);item.addProperty("bridgeChannelId",channel);item.addProperty("line",index);
        if(replay){item.addProperty("catchupStart",start);item.addProperty("catchupEnd",end);}
        LumiMediaContract.mediaFields(result,item);
        LumiRequestLifecycle.require(epoch);guard.declared();return item;
    }
}
