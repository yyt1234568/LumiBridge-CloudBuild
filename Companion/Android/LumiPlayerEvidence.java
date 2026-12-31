// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import java.io.IOException;
import java.util.*;

/** Fixed, typed playback-stage evidence. Never carries an arbitrary provider string. */
public final class LumiPlayerEvidence {
    private LumiPlayerEvidence(){}
    static final Set<String> STAGES=new HashSet<>(Arrays.asList("plugin_call","provider_response","source_extract","bridge_encode","parser_select","parser_fetch","parser_response","parser_plugin"));
    static final Set<String> CODES=new HashSet<>(Arrays.asList("plugin_call_failed","plugin_response_schema","plugin_extract_failed","bridge_encode_failed","provider_refused","provider_verification_required","provider_login_required","provider_resource_missing","parser_unknown","parser_interactive_required","parser_https_required","parser_unavailable","parser_failed","parser_timeout","parser_provider_selected","parser_response_schema","parser_redirect_required","quality_unavailable","drm_required","busy","live_scope_changed","live_plugin_unavailable","live_snapshot_expired","live_channel_unavailable","live_protocol_unsupported","live_list_too_large","live_load_timeout","live_source_unavailable","live_candidate_expired","live_catchup_unavailable"));
    public static final class Signal extends Exception {
        final String stage,code;final Integer providerStatus;
        private Signal(String stage,String code,Integer status){
            super(null,null,false,false);this.stage=stage;this.code=code;providerStatus=status;
        }
    }
    static Signal find(Throwable root){
        Signal found=null;Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        for(Throwable t=root;t!=null&&seen.size()<20&&seen.add(t);t=t.getCause()){
            Throwable[] notes=t.getSuppressed();
            for(int i=notes.length-1,n=0;i>=0&&n<16;i--,n++){
                if(notes[i] instanceof Signal){
                    Signal s=(Signal)notes[i];
                    if(s.code.startsWith("provider_"))return s;
                    if(found==null)found=s;
                }
            }
        }return found;
    }
    public static <T extends Throwable> T mark(T error,String stage,String code){
        if(error!=null&&STAGES.contains(stage)&&CODES.contains(code)&&find(error)==null)error.addSuppressed(new Signal(stage,code,null));
        return error;
    }
    private static Integer status(String v){
        return v!=null&&v.matches("[1-5][0-9]{2}")?Integer.valueOf(v):null;
    }
    private static boolean has(String value,String... patterns){
        for(String p:patterns)if(value.contains(p))return true;return false;
    }
    /** Called by the real upstream response-schema rejection branch, not by guessing a Java exception message. */
    public static IOException provider(IOException error,String code,String status,String errorText,String message,boolean missing){
        Integer a=status(code),b=status(status);
        Integer number=a!=null&&b!=null&&!a.equals(b)?null:a!=null?a:b;
        String safe=bounded(errorText)+" "+bounded(message);
        String kind;
        if(has(safe,"请您先验证接口","验证码","人机验证","验证失败","captcha","challenge","verification required"))kind="provider_verification_required";
        else if(has(safe,"未登录","尚未登录","登录后","请登录","扫码登录","未扫码授权","login required","sign in required","unauthorized")||Integer.valueOf(401).equals(number))kind="provider_login_required";
        else if(missing)kind="provider_resource_missing";
        else kind="provider_refused";
        if(error!=null)error.addSuppressed(new Signal("provider_response",kind,number));
        return error;
    }
    private static String bounded(String x){return x==null?"":x.substring(0,Math.min(x.length(),4096)).toLowerCase(Locale.ROOT);}
}
