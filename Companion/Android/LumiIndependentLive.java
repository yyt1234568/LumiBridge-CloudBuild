// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.os.SystemClock;
import com.fongmi.android.tv.api.Decoder;
import com.fongmi.android.tv.api.parser.LiveParser;
import com.fongmi.android.tv.bean.Live;
import com.google.gson.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

/** A deliberately independent, signed, owner-scoped live selection.
 * No Android native source, global headers/proxy, VOD sites or credentials are mutated.
 * A plugin declaration is usable only if its exact verified package is already loaded.
 */
final class LumiIndependentLive {
    private LumiIndependentLive(){}
    static final String PREFIX="s-ilive-v1-";
    private static final long TTL=60*60*1000L, FETCH_MS=18000, CANDIDATE_TTL=120000;
    private static final int MAX=2*1024*1024;
    private static final Map<String,Session> SESSIONS=new LinkedHashMap<>();
    private static final Map<String,Candidate> CANDIDATES=new LinkedHashMap<>();
    static final class Session {
        final String owner,url,id;
        final List<Live> lives;
        final long expires;
        Session(String owner,String url,List<Live> lives){
            this.owner=owner;this.url=url;id=sourceID(url);this.lives=Collections.unmodifiableList(new ArrayList<>(lives));
            expires=SystemClock.elapsedRealtime()+TTL;
        }
        boolean current(){return session(owner)==this&&"granted".equals(LumiTrust.localGrant(owner));}
        JsonArray rows(){
            JsonArray rows=LumiSources.liveRows(lives,id,true),dynamic=new JsonArray();
            for(JsonElement element:rows){JsonObject row=element.getAsJsonObject();
                if(row.has("bridgeDynamic")&&row.get("bridgeDynamic").getAsBoolean()
                    &&row.has("bridgeLiveAvailable")&&row.get("bridgeLiveAvailable").getAsBoolean())dynamic.add(row);}
            return dynamic;
        }
        JsonObject manifest(){
            JsonObject j=new JsonObject();j.addProperty("ok",true);j.addProperty("sourceId",id);j.addProperty("sourceKind","independent_live");
            j.add("bridgeCapabilities",LumiRemoteParser.capabilities());j.add("sites",new JsonArray());j.add("parses",new JsonArray());
            j.add("rules",new JsonArray());j.add("lives",rows());return j;
        }
        Live declared(String declaration)throws IOException{
            if(!current()||declaration==null||!declaration.matches("[A-Za-z0-9_-]{43}"))throw LumiLiveBridge.error("live_scope_changed");
            int index=0;for(Live live:lives){int ordinal=index++;if(LumiLiveBridge.dynamicAllowed(live)&&LumiLiveBridge.loadedCsp(live)&&declaration.equals(LumiLiveBridge.id(id,ordinal,live)))return live;}
            throw LumiLiveBridge.error("live_scope_changed");
        }
    }
    static final class Candidate {
        final Session session,previous;
        final String id,key,previousId,configuration;
        volatile String state="pending";
        volatile long expires=SystemClock.elapsedRealtime()+CANDIDATE_TTL;
        Candidate(Session next,Session previous,String key,String configuration){
            this.session=next;this.previous=previous;this.key=key;this.configuration=configuration;
            this.previousId=previous==null?"":previous.id;
            byte[] r=new byte[16];LumiTrust.RNG.nextBytes(r);id=LumiSignatures.hex(r);
        }
        JsonObject response(){
            JsonObject j=new JsonObject();j.addProperty("candidateId",id);j.addProperty("sourceId",session.id);j.addProperty("sourceKind","independent_live");
            String current=state;j.addProperty("previousSourceId",previousId);j.addProperty("state",current);j.addProperty("committed","committed".equals(current));j.addProperty("ttlSeconds",120);
            JsonObject manifest=new JsonParser().parse(configuration).getAsJsonObject();
            j.addProperty("liveCount",manifest.getAsJsonArray("lives").size());j.addProperty("liveReady",true);j.add("configuration",manifest);return j;
        }
    }
    static String sourceID(String url){return LumiTrust.enc(LumiTrust.hash("LumiBridge-independent-live-v1\n"+url));}
    static String owner(String token){return LumiTrust.enc(LumiTrust.hash(token));}
    static synchronized void clear(){SESSIONS.clear();CANDIDATES.clear();}
    private static void purge(){
        long now=SystemClock.elapsedRealtime();SESSIONS.values().removeIf(s->s.expires<=now);
        CANDIDATES.values().removeIf(c->c.expires<=now);
    }
    static synchronized Session session(String owner){purge();return SESSIONS.get(owner);}
    static Session require(String owner,String source)throws IOException{
        Session s=session(owner);
        if(s==null||(source!=null&&!s.id.equals(source))||!s.current())throw LumiLiveBridge.error("live_scope_changed");
        return s;
    }
    /** A native text-derived Live model may have already merged password groups.
     * Always reparse only the user's explicit signed raw configuration instead.
     * Never copy native getLives() into this independent owner scope. */
    static Candidate prepare(String token,String key,String url)throws Exception{
        if(!LumiTrust.stillGranted(token,key))throw LumiMediaContract.failure("subscription_grant_required","plugin_call");
        final long epoch=LumiSources.operationEpoch();LumiRequestLifecycle.require(epoch);
        final String owner=owner(token);Session previous=session(owner);
        List<Live> parsed=LumiLiveBridge.boundedWork(()->{
            LumiRequestLifecycle.require(epoch);
            String raw=fetch(url,epoch);
            LumiRequestLifecycle.require(epoch);return parse(url,raw);
        },FETCH_MS+1000,"lumi-independent-live");
        LumiRequestLifecycle.require(epoch);Session candidate=new Session(owner,url,parsed);
        // A pure direct playlist belongs to the native tvOS route, not to a bridge
        // transaction. Loaded dynamic declarations alone qualify; no new plugin load.
        boolean dynamic=false;for(Live live:parsed)if(LumiLiveBridge.dynamicAllowed(live)){dynamic=true;break;}
        if(!dynamic)throw LumiLiveBridge.error("live_protocol_unsupported");
        JsonObject manifest=candidate.manifest();if(manifest.getAsJsonArray("lives").size()==0)throw LumiLiveBridge.error("live_plugin_unavailable");
        String configuration=manifest.toString();
        if(configuration.getBytes(StandardCharsets.UTF_8).length>4*1024*1024-4096)throw LumiLiveBridge.error("live_list_too_large");
        Candidate prepared=new Candidate(candidate,previous,key,configuration);
        // The parse never commits, even if its network response is lost.
        synchronized(LumiTrust.class){
            if(!LumiTrust.stillGranted(token,key)||LumiBridgePause.paused()||LumiSources.localPlayback()||!LumiBridgeService.active)
                throw LumiLiveBridge.error("live_scope_changed");
            synchronized(LumiIndependentLive.class){
                purge();if(!LumiRequestLifecycle.valid(epoch)||SESSIONS.get(owner)!=previous)throw LumiLiveBridge.error("live_scope_changed");
                if(CANDIDATES.size()>=16&&!CANDIDATES.containsKey(owner))throw LumiLiveBridge.error("busy");
                CANDIDATES.put(owner,prepared);
            }
        }
        return prepared;
    }
    private static Candidate lookup(String owner,String id)throws IOException{
        if(id==null||!id.matches("[0-9a-f]{32}"))throw LumiLiveBridge.error("live_candidate_expired");
        synchronized(LumiIndependentLive.class){
            purge();Candidate candidate=CANDIDATES.get(owner);
            if(candidate==null||!id.equals(candidate.id))throw LumiLiveBridge.error("live_candidate_expired");
            if("committed".equals(candidate.state)&&SESSIONS.get(owner)!=candidate.session)
                throw LumiLiveBridge.error("live_scope_changed");
            if("pending".equals(candidate.state)&&SESSIONS.get(owner)!=candidate.previous)
                throw LumiLiveBridge.error("live_scope_changed");
            return candidate;
        }
    }
    /** Read-only receipt. Bound to current owner/key, never another owner's
     * candidate even with a copied opaque ID. Does not extend expiration. */
    static Candidate receipt(String token,String id)throws IOException{
        Candidate candidate=lookup(owner(token),id);
        if(!LumiTrust.stillGranted(token,candidate.key))throw LumiLiveBridge.error("live_scope_changed");
        return candidate;
    }
    static Candidate confirm(String token,String key,String action,String id,String source,String previous)throws IOException{
        final long epoch=LumiSources.operationEpoch();LumiRequestLifecycle.require(epoch);
        final String owner=owner(token);Candidate candidate=lookup(owner,id);
        if(!candidate.key.equals(key)||!candidate.session.id.equals(source)||!candidate.previousId.equals(previous))
            throw LumiLiveBridge.error("live_scope_changed");
        boolean commit="commit".equals(action);
        String wanted=commit?"committed":"cancelled";
        if(wanted.equals(candidate.state))return candidate; // Fresh signed repeat: receipt, never second mutation.
        if(!"pending".equals(candidate.state))throw LumiLiveBridge.error("live_candidate_expired");
        if(commit){
            JsonObject reread=candidate.session.manifest();
            if(reread.getAsJsonArray("lives").size()==0)throw LumiLiveBridge.error("live_plugin_unavailable");
            // No mutable native objects and no changed availability between verified offer and commit.
            if(!reread.equals(new JsonParser().parse(candidate.configuration)))throw LumiLiveBridge.error("live_scope_changed");
        }
        synchronized(LumiTrust.class){
            if(!LumiTrust.stillGranted(token,key)||!LumiBridgeService.active||commit&&(LumiBridgePause.paused()||LumiSources.localPlayback()))
                throw LumiLiveBridge.error("live_scope_changed");
            synchronized(LumiIndependentLive.class){
                purge();
                if(!LumiRequestLifecycle.valid(epoch)||CANDIDATES.get(owner)!=candidate||!"pending".equals(candidate.state)||SESSIONS.get(owner)!=candidate.previous)
                    throw LumiLiveBridge.error("live_candidate_expired");
                if(commit){
                    if(candidate.previous==null&&SESSIONS.size()>=8)throw LumiLiveBridge.error("busy");
                    // Capacity never evicts somebody else's active session.
                    SESSIONS.put(owner,candidate.session);
                }
                candidate.state=wanted;candidate.expires=SystemClock.elapsedRealtime()+CANDIDATE_TTL;
            }
        }
        // Only after atomic successful commit, revoke this owner's prior source.
        // No nested registry/Trust monitor here (revoke locks in the opposite layer).
        if(commit&&candidate.previous!=null){
            LumiLiveBridge.forgetSource(owner,candidate.previous.id);LumiSources.revokeLiveSourceGrants(owner,candidate.previous.id);
        }
        return candidate;
    }
    static String fetch(String url,long epoch)throws IOException{
        LumiRequestLifecycle.require(epoch);
        // An explicit selected configuration only; no recursive child URL request,
        // no shared auth/cookies, no redirect, default platform certificate+hostname checks.
        if(!LumiRemoteParser.publicMedia(url))throw LumiLiveBridge.error("live_source_unavailable");
        URI address=URI.create(LumiSources.checkedURL(url));
        OkHttpClient client=new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE).cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(FETCH_MS,TimeUnit.MILLISECONDS).readTimeout(FETCH_MS,TimeUnit.MILLISECONDS)
            .callTimeout(FETCH_MS,TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build();
        try{
            // Transport creation may have been queued while the previous service
            // generation was live. Check again before constructing and executing
            // the actual network call, not merely after receiving its result.
            LumiRequestLifecycle.require(epoch);
            Request request=new Request.Builder().url(address.toASCIIString()).header("User-Agent","okhttp/4.12.0").get().build();
            Call call=client.newCall(request);
            LumiRequestLifecycle.require(epoch);
            try(Response response=call.execute()){
            if(response.code()!=200)throw LumiLiveBridge.error("live_source_unavailable");
            ResponseBody body=response.body();if(body==null||body.contentLength()>MAX)throw LumiLiveBridge.error("live_list_too_large");
            try(InputStream in=body.byteStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buffer=new byte[8192];int count;
                while((count=in.read(buffer))!=-1){if(count>MAX-out.size())throw LumiLiveBridge.error("live_list_too_large");out.write(buffer,0,count);}
                return new String(out.toByteArray(),StandardCharsets.UTF_8);
            }
            }
        }finally{client.connectionPool().evictAll();client.dispatcher().executorService().shutdown();}
    }
    static List<Live> parse(String url,String raw)throws Exception{
        String text=Decoder.decodeConfig(url,raw);LumiLiveBridge.checkText(text);
        List<Live> result=new ArrayList<>();String trimmed=text.trim();
        if(trimmed.startsWith("{")){
            JsonObject root=LumiRemoteParser.checkedJson(text);
            if(root.has("msg")||root.has("sites")&&(!root.get("sites").isJsonArray()||root.getAsJsonArray("sites").size()>0))
                throw LumiLiveBridge.error("live_source_unavailable");
            String spider=root.has("spider")&&root.get("spider").isJsonPrimitive()&&root.getAsJsonPrimitive("spider").isString()?root.get("spider").getAsString():"";
            if(root.has("lives")){
                JsonElement rows=root.get("lives");
                if(!rows.isJsonArray()||rows.getAsJsonArray().size()>128)throw LumiLiveBridge.error("live_source_unavailable");
                for(JsonElement e:rows.getAsJsonArray()){
                    if(e==null||!e.isJsonObject())continue;
                    // Use official Live.objectFrom incl. raw group protection hooks. No native preferences.
                    Live live=Live.objectFrom(e,spider);
                    if(live!=null&&!live.lumiRemoteRestricted())result.add(live);
                }
            }else if(LumiLiveBridge.rawInline(root)){
                Live live=Live.objectFrom(root,spider);if(live!=null&&!live.lumiRemoteRestricted())result.add(live);
            }else throw LumiLiveBridge.error("live_source_unavailable");
        }else if((trimmed.startsWith("#EXTM3U")&&!trimmed.contains("#EXT-X-"))||trimmed.contains("#genre#")){
            Live live=new Live("直播",url);
            LiveParser.lumiBoundedText(live,text);result.add(live);
        }else throw LumiLiveBridge.error("live_source_unavailable");
        return result;
    }
}
