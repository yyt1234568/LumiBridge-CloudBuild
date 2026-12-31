// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import com.google.gson.*;
import java.net.URI;
import java.util.*;

/** Fixed local-control contract. It is not an HTTP route and takes no arbitrary Intent,
 * process ID, file, method name or executable action from a caller. */
final class LumiControlProtocol {
    static final String DESCRIPTOR="com.lumi.bridge.LOCAL_CONTROL_V1";
    static final int CALL=android.os.IBinder.FIRST_CALL_TRANSACTION, EXIT=CALL+1;
    static final int MAX_ARGS=8192, MAX_REPLY=256*1024;
    static final Set<String> NO_ARGS=new HashSet<>(Arrays.asList("snapshot","ensure","start","stop","pairRefresh","revokeAll",
        "clearApprovals","toggleWake","toggleDiagnostics","report","beginLocal","endLocal","resume","restoreSaved"));
    private LumiControlProtocol(){}
    static boolean caller(int uid,int pid,int ownUid,int ownPid){return uid>=0&&uid==ownUid&&pid>0&&pid!=ownPid;}
    static boolean accepts(String operation,JsonObject args){
        if(operation==null||args==null)return false;
        if(NO_ARGS.contains(operation))return args.entrySet().isEmpty();
        if("grant".equals(operation))return args.entrySet().size()==2&&id(value(args,"id"))&&fingerprint(value(args,"fingerprint"));
        if("revoke".equals(operation))return args.entrySet().size()==1&&id(value(args,"id"));
        if("trust".equals(operation))return args.entrySet().size()==1&&address(value(args,"url"))!=null;
        return false;
    }
    static boolean id(String value){return value!=null&&value.matches("[A-Za-z0-9_-]{43}");}
    static boolean fingerprint(String value){return value!=null&&value.matches("[0-9a-fA-F]{16}");}
    static String value(JsonObject args,String key){
        JsonElement v=args.get(key);
        return v!=null&&v.isJsonPrimitive()&&v.getAsJsonPrimitive().isString()?v.getAsString():null;
    }
    static URI address(String url){
        try{
            if(url==null||url.length()>4096||url.isEmpty()||url.chars().anyMatch(c->Character.isWhitespace(c)||Character.isISOControl(c)))return null;
            URI u=URI.create(url);
            if(!"https".equalsIgnoreCase(u.getScheme())&&!"http".equalsIgnoreCase(u.getScheme())||u.getHost()==null||
                u.getRawUserInfo()!=null||u.getRawFragment()!=null||u.getPort()==0||u.getPort()>65535||u.getRawAuthority().endsWith(":"))return null;
            return u;
        }catch(RuntimeException invalid){return null;}
    }
    static JsonObject args(String encoded){
        if(encoded==null||encoded.length()>MAX_ARGS)throw new IllegalArgumentException();
        JsonElement e=new JsonParser().parse(encoded);
        if(!e.isJsonObject())throw new IllegalArgumentException();
        return e.getAsJsonObject();
    }
    static JsonObject error(String code){JsonObject result=new JsonObject();result.addProperty("ok",false);result.addProperty("error",code);return result;}
    static JsonObject success(){JsonObject result=new JsonObject();result.addProperty("ok",true);return result;}
    // A process that already ran plugins when pause was recorded must die before
    // a manual resume. Explicit user authorization is not enough to reuse it.
    static boolean resumeAllowed(boolean freshPausedProcess,boolean paused,boolean active,boolean busy){
        return freshPausedProcess&&paused&&!active&&!busy;
    }
    static String lateResult(boolean scoped,boolean paused,boolean active,String pauseReason){
        return !scoped?"":paused?("verification_required".equals(pauseReason)?"verification_required":"plugin_paused"):!active?"not_available":"";
    }
}
