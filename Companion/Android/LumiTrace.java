// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import android.os.SystemClock;
import com.fongmi.android.tv.api.config.VodConfig;
import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Bounded, in-memory, schema-only journal. No URI, credentials, arbitrary message or body is stored. */
public final class LumiTrace {
    private LumiTrace(){}
    private static final Set<String> STAGES=new HashSet<>(Arrays.asList("switch","reload","switch_challenge","pin_candidate","pin_approve","pin_revoke","config","copy","fetch","catalog","lists","jar","sites","rest","jar_checksum","jar_download","jar_fallback","jar_init","jar_cache","plugin","home","category","search","detail","play","unknown"));
    private static final Set<String> RESULTS=new HashSet<>(Arrays.asList("ok","failed","unknown","busy","timeout","load_timeout","load_failed","interrupted","invalid_request","invalid_filters","not_available","not_found","method","unavailable","plugin_paused","verification_required","source_trust_required","subscription_grant_required","switch_signature_invalid","reload_signature_invalid","jar_download","jar_checksum","jar_invalid","jar_entry_init","plugin_native","plugin_class","plugin_tls","plugin_dns","plugin_timeout","plugin_init","plugin_failed","plugin_call_failed","plugin_response_schema","plugin_extract_failed","bridge_encode_failed","provider_refused","provider_verification_required","provider_login_required","provider_resource_missing","source_changed","local_playback_active","parser_unknown","parser_interactive_required","parser_https_required","parser_unavailable","parser_failed","parser_timeout","parser_provider_selected","parser_response_schema","parser_redirect_required","quality_unavailable","drm_required","live_scope_changed","live_plugin_unavailable","live_snapshot_expired","live_channel_unavailable","live_protocol_unsupported","live_list_too_large","live_load_timeout","live_source_unavailable","live_catchup_unavailable","live_signature_invalid","live_candidate_expired","jar_unverified","gitee_api_ok","gitee_api_not_applicable","gitee_api_no_checksum","gitee_api_denied","gitee_api_http","gitee_api_tls","gitee_api_timeout","gitee_api_malformed","gitee_api_too_large","gitee_api_mismatch","gitee_api_io","gitee_api_archive_invalid","pin_required","pin_failed","pin_used","pin_unavailable","pin_candidate_failed","pin_mismatch","pin_signature_invalid","cache_matching_md5","cache_preferred_verified","cache_fallback_verified","artifact_validated","ready","deferred","unverified","not_required"));
    private static final int ROWS=64, BYTES=24576;
    static final class Box {boolean active=true;final ArrayDeque<JsonObject> events=new ArrayDeque<>();}
    public static final class Context{
        private final String id,owner;private final Box box;
        private Context(Box box,String owner){this.owner=owner;byte[] bytes=new byte[8];LumiTrust.RNG.nextBytes(bytes);id=LumiSignatures.hex(bytes);this.box=box;}
    }
    private static final Map<String,Box> boxes=new LinkedHashMap<>();
    private static final Box local=new Box();
    private static final Map<VodConfig,Context> loads=new WeakHashMap<>();
    private static final ThreadLocal<Scope> current=new ThreadLocal<>();
    private static String stage(String raw){return STAGES.contains(raw)?raw:"unknown";}
    private static String result(String raw){return RESULTS.contains(raw)?raw:"unknown";}
    private static long duration(long begin){return Math.min(600000L,Math.max(0L,SystemClock.elapsedRealtime()-begin));}
    private static JsonObject event(Context context,String stage,String event,String outcome,long begin,Integer http,Throwable failure){
        JsonObject j=new JsonObject();j.addProperty("id",context.id);j.addProperty("at",System.currentTimeMillis()/1000L);
        j.addProperty("stage",stage(stage));j.addProperty("event",event);
        if(!"start".equals(event)){j.addProperty("ms",duration(begin));j.addProperty("result",result(outcome));}
        if(http!=null&&http>=100&&http<=599){j.addProperty("http",http);j.addProperty("bridgeStatus",http);}
        if(failure!=null){
            j.add("causes",LumiDiagnostics.causes(failure));
            LumiDiagnostics.Problem problem=LumiDiagnostics.failure(failure,Arrays.asList("home","category","search","detail","play").contains(stage)?"plugin":stage);
            if(problem.tls!=null)j.add("tlsDiagnostic",problem.tls);if(problem.fallback!=null)j.addProperty("artifactFallback",problem.fallback.code);
            if(problem.playback!=null){j.addProperty("playStage",problem.playback.stage);if(problem.playback.providerStatus!=null)j.addProperty("providerStatus",problem.playback.providerStatus);}
            if(problem.reportedStatus!=null)j.addProperty("reportedStatus",problem.reportedStatus);
        }
        return j;
    }
    private static synchronized void emit(Context context,JsonObject j){
        if(context==null||!context.box.active)return;
        ArrayDeque<JsonObject> queue=context.box.events;if(queue.size()==ROWS)queue.removeFirst();queue.addLast(j);
    }
    private static synchronized Context create(String owner){
        if(owner==null)return null;
        if(!boxes.containsKey(owner)&&boxes.size()>=16){Iterator<Box> values=boxes.values().iterator();Box old=values.next();old.active=false;values.remove();}
        return new Context(boxes.computeIfAbsent(owner,k->new Box()),owner);
    }
    static synchronized void forget(String owner){
        if(owner==null){for(Box b:boxes.values())b.active=false;boxes.clear();}
        else{Box b=boxes.remove(owner);if(b!=null)b.active=false;}
    }
    public static Context capture(){Scope s=current.get();return s==null?null:s.context;}
    static String owner(){Context c=capture();return c==null?null:c.owner;}
    public static synchronized void associate(VodConfig v){Context c=capture();if(c!=null)loads.put(v,c);}
    public static synchronized boolean owns(VodConfig v,String token){
        Context c=loads.get(v);return c!=null&&c.box.active&&c.box==boxes.get(LumiTrust.enc(LumiTrust.hash(token)));
    }
    public static synchronized Scope config(VodConfig v){Context c=loads.get(v);return new Scope(c==null?new Context(local,null):c,"config");}
    public static Scope request(String token,String stage){return new Scope(create(LumiTrust.traceOwner(token)),stage);}
    public static Scope carry(Context c){return new Scope(c,null);}
    public static final class Scope implements AutoCloseable{
        private final Scope previous;private final Context context;private final String stage;private final long began=SystemClock.elapsedRealtime();
        private String outcome="unknown",phase;private long phaseAt;private Integer http;private Throwable failure;
        Scope(Context c,String stage){previous=current.get();context=c;this.stage=stage;current.set(this);if(c!=null&&stage!=null)emit(c,event(c,stage,"start",null,began,null,null));}
        public void success(){outcome="ok";}
        public void fail(Throwable t){failure=t;outcome=LumiDiagnostics.failure(t).code;}
        public void phase(String s){
            if(context==null)return;
            if(phase!=null)emit(context,event(context,phase,"end","ok",phaseAt,null,null));
            phase=stage(s);phaseAt=SystemClock.elapsedRealtime();emit(context,event(context,phase,"start",null,phaseAt,null,null));
        }
        public void close(){
            if(context!=null){
                String type=failure!=null||(!"ok".equals(outcome)&&!"unknown".equals(outcome))?"failure":"end";
                if(phase!=null)emit(context,event(context,phase,type,outcome,phaseAt,http,failure));
                if(stage!=null)emit(context,event(context,stage,type,outcome,began,http,failure));
            }
            if(previous==null)current.remove();else current.set(previous);
        }
    }
    public static void phase(String stage){Scope s=current.get();if(s!=null)s.phase(stage);}
    static void http(int status){Scope s=current.get();if(s!=null){s.http=status;if("unknown".equals(s.outcome))s.outcome=status<400?"ok":"failed";}}
    static void error(String code){Scope s=current.get();if(s!=null)s.outcome=result(code);}
    static void failure(Throwable t){Scope s=current.get();if(s!=null)s.fail(t);}
    public static final class Span implements AutoCloseable{
        private final Context c=capture();private final String stage;private final long began=SystemClock.elapsedRealtime();
        private String outcome="unknown";private Throwable failure;
        Span(String stage){this.stage=stage;if(c!=null)emit(c,event(c,stage,"start",null,began,null,null));}
        public void success(){outcome="ok";}
        public void fail(Throwable t){outcome=LumiDiagnostics.failure(t).code;failure=t;}
        public void close(){if(c!=null)emit(c,event(c,stage,failure==null?"end":"failure",outcome,began,null,failure));}
    }
    public static Span span(String stage){return new Span(stage);}
    public static void markFailure(String stage,Throwable t){Context c=capture();if(c!=null)emit(c,event(c,stage,"failure",LumiDiagnostics.failure(t).code,SystemClock.elapsedRealtime(),null,t));}
    public static void fallback(String code,long started){Context c=capture();if(c!=null)emit(c,event(c,"jar_fallback","end",code,started,null,null));}
    public static void cache(String state,boolean digestMatch){
        Context c=capture();if(c==null)return;JsonObject j=event(c,"jar_cache","end",state,SystemClock.elapsedRealtime(),null,null);
        if(digestMatch)j.addProperty("digestMatch",true);emit(c,j);
    }
    static void readiness(JsonObject status){
        Context c=capture();if(c==null||!status.has("jarState"))return;
        String state=status.get("jarState").getAsString();
        JsonObject j=event(c,"jar","end",state,SystemClock.elapsedRealtime(),null,null);
        j.addProperty("jarState",result(state));if(status.has("jarReady"))j.addProperty("jarReady",status.get("jarReady").getAsBoolean());emit(c,j);
    }
    static synchronized JsonArray journal(String token){
        JsonArray out=new JsonArray();Box b=boxes.get(LumiTrust.enc(LumiTrust.hash(token)));
        if(b==null||!b.active)return out;
        List<JsonObject> selected=new ArrayList<>();int bytes=2;
        Iterator<JsonObject> it=b.events.descendingIterator();while(it.hasNext()){
            JsonObject event=it.next();int n=event.toString().getBytes(StandardCharsets.UTF_8).length+1;
            if(bytes+n>BYTES)break;selected.add(event);bytes+=n;
        }
        Collections.reverse(selected);for(JsonObject j:selected)out.add(j);return out;
    }
    static synchronized String localSummary(){
        JsonObject last=local.events.peekLast();
        for(Box box:boxes.values())if(box.active&&!box.events.isEmpty()){
            JsonObject e=box.events.peekLast();if(last==null||e.get("at").getAsLong()>=last.get("at").getAsLong())last=e;
        }
        return last==null?"尚无诊断事件":last.toString();
    }
    static synchronized String localReport(){
        List<JsonObject> all=new ArrayList<>(local.events);for(Box b:boxes.values())if(b.active)all.addAll(b.events);
        all.sort(Comparator.comparingLong(j->j.get("at").getAsLong()));
        StringBuilder result=new StringBuilder();for(int i=all.size()-1,n=0;i>=0&&n<ROWS;i--,n++){
            String event=all.get(i).toString();if(result.length()+event.length()+1>BYTES)break;result.append(event).append('\n');
        }
        return result.length()==0?"尚无诊断事件":result.toString();
    }
}
