// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Base64;
import com.fongmi.android.tv.App;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Credentials never leave this app's private prefs except the single pairing response. */
final class LumiTrust {
    static final SecureRandom RNG = new SecureRandom();
    static final String DEV = "device.", ALLOW = "source.";
    private static final String PUB="deviceKey.", GRANT="deviceGrant.";
    private static final Map<String,Long> pending=new HashMap<>();
    private static final Map<String,Map<String,Long>> challenges=new HashMap<>();
    private static final Map<String,ArrayDeque<Long>> challengeCalls=new HashMap<>();
    static final long PAIR_TTL=600000, CHALLENGE_TTL=60000;

    private static String code;
    private static long expires, proofWindow;
    private static int mistakes, proofCalls;
    static SharedPreferences prefs(){return App.get().getSharedPreferences("lumi_bridge_050", Context.MODE_PRIVATE);}
    static String enc(byte[] b){return Base64.encodeToString(b,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);}
    static byte[] hash(String x){try{return MessageDigest.getInstance("SHA-256").digest(x.getBytes(StandardCharsets.UTF_8));}catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}}
    static synchronized void refresh(){code=String.format(Locale.ROOT,"%06d",RNG.nextInt(1000000));mistakes=0;expires=SystemClock.elapsedRealtime()+600000;}
    static synchronized String display(){return code!=null && SystemClock.elapsedRealtime()<expires && mistakes<5?code:"已失效，请刷新";}
    static synchronized String pair(String input,String name){return pair(input,name,null,null);}
    static synchronized String pair(String input,String name,String key,String proof){
        if(code==null || mistakes>=5 || SystemClock.elapsedRealtime()>=expires || devices().size()>=16)return null;
        if(input==null || !MessageDigest.isEqual(code.getBytes(StandardCharsets.US_ASCII),input.getBytes(StandardCharsets.UTF_8))){mistakes++;return null;}
        // Perform the expensive elliptic-curve verification only after the correct finite-attempt code.
        boolean v2=key!=null||proof!=null;
        if(v2&&(!LumiSignatures.verifies(key,"LumiBridge-pair-v2\n"+input+"\n"+name+"\n"+key,proof)
                ||name.indexOf('\n')>=0||name.indexOf('\r')>=0)){mistakes++;return null;}
        byte[] r=new byte[24];RNG.nextBytes(r);String t=enc(r),id=enc(hash(t));
        SharedPreferences.Editor e=prefs().edit().putString(DEV+id,name);
        if(v2)e.putString(PUB+id,key).putBoolean(GRANT+id,false);
        if(!e.commit())return null;
        if(v2)pending.put(id,SystemClock.elapsedRealtime()+PAIR_TTL);
        code=null; return t;
    }
    /** Pending entries do not survive process restart and can never be silently downgraded to legacy. */
    private static Map<String,String> validDevices(){
        Map<String,String> out=new TreeMap<>();SharedPreferences p=prefs();
        SharedPreferences.Editor e=null;
        long now=SystemClock.elapsedRealtime();
        for(Map.Entry<String,?> entry:p.getAll().entrySet()){
            if(!entry.getKey().startsWith(DEV)||!(entry.getValue() instanceof String))continue;
            String id=entry.getKey().substring(DEV.length());
            if(p.contains(PUB+id)&&!p.getBoolean(GRANT+id,false)
                    && pending.getOrDefault(id,0L)<=now){
                if(e==null)e=p.edit(); e.remove(DEV+id).remove(PUB+id).remove(GRANT+id);
                pending.remove(id);challenges.remove(id);challengeCalls.remove(id);
            }else out.put(id,(String)entry.getValue());
        }
        if(e!=null)e.commit();
        return out;
    }
    static synchronized Map<String,String> devices(){return validDevices();}
    private static String deviceId(String t){
        if(t==null||!t.matches("[A-Za-z0-9_-]{32}"))return null;
        byte[] actual=hash(t);String match=null;
        for(String key:validDevices().keySet())if(MessageDigest.isEqual(Base64.decode(key,Base64.URL_SAFE),actual))match=key;
        return match;
    }
    static synchronized boolean auth(String t){return deviceId(t)!=null;}
    static synchronized String traceOwner(String t){String id=deviceId(t);return "pending".equals(grantForId(id))?null:id;}
    private static String grantForId(String id){
        if(id==null)return "missing";
        if(!prefs().contains(PUB+id))return "legacy";
        return prefs().getBoolean(GRANT+id,false)?"granted":"pending";
    }
    static synchronized String grant(String token){return grantForId(deviceId(token));}
    static synchronized String localGrant(String id){return validDevices().containsKey(id)?grantForId(id):"missing";}
    static synchronized String keyFor(String id){return prefs().getString(PUB+id,"");}
    static synchronized String fingerprint(String token){String id=deviceId(token);return id==null||!prefs().contains(PUB+id)?"":LumiSignatures.fingerprint(keyFor(id));}
    // Only called by the Android screen after the person compared the fingerprint with the client.
    static synchronized boolean grantLocal(String id,String displayedKey){
        if(!"pending".equals(localGrant(id))||!keyFor(id).equals(displayedKey))return false;
        boolean ok=prefs().edit().putBoolean(GRANT+id,true).commit();
        if(ok)pending.remove(id);
        return ok;
    }
    static synchronized void revoke(String key){
        SharedPreferences.Editor e=prefs().edit();for(String k:validDevices().keySet())if(key==null||key.equals(k)){
            e.remove(DEV+k).remove(PUB+k).remove(GRANT+k);pending.remove(k);challenges.remove(k);challengeCalls.remove(k);LumiTrace.forget(k);LumiGiteePins.revokeOwner(k);
        }
        e.commit();LumiSources.clearGrants();
    }
    static synchronized void invalidateChallenges(){challenges.clear();}
    static synchronized String challenge(String t){
        String id=deviceId(t);if(!"granted".equals(grantForId(id)))return null;
        long now=SystemClock.elapsedRealtime();
        ArrayDeque<Long> calls=challengeCalls.computeIfAbsent(id,k->new ArrayDeque<>());
        while(!calls.isEmpty()&&calls.peekFirst()<=now-60000)calls.removeFirst();
        if(calls.size()>=24)return null;
        calls.addLast(now);
        Map<String,Long> issued=challenges.computeIfAbsent(id,k->new LinkedHashMap<>());
        issued.values().removeIf(expiration->expiration<=now);
        if(issued.size()>=8)return null;
        byte[] bytes=new byte[16];RNG.nextBytes(bytes);String nonce=LumiSignatures.hex(bytes);issued.put(nonce,now+CHALLENGE_TTL);
        return nonce;
    }
    /** Authorization applies only to the exact signed switch. A failed proof cannot consume a legitimate nonce. */
    static synchronized String signedSwitch(String t,String nonce,String url,String signature){
        String id=deviceId(t);
        if(!"granted".equals(grantForId(id))||nonce==null||!nonce.matches("[0-9a-f]{32}"))return null;
        Map<String,Long> issued=challenges.get(id);
        if(issued==null)return null;
        Long expiresAt=issued.get(nonce);
        if(expiresAt==null||expiresAt<=SystemClock.elapsedRealtime()){issued.remove(nonce);return null;}
        String key=keyFor(id);
        String message="LumiBridge-switch-v2\n"+id+"\n"+nonce+"\n"+enc(hash(url));
        if(!LumiSignatures.verifies(key,message,signature))return null;
        issued.remove(nonce);return key;
    }
    /** Explicit fresh reload is distinct from automatic subscription synchronization. */
    static synchronized String signedReload(String t,String nonce,String url,String signature){
        String id=deviceId(t);
        if(!"granted".equals(grantForId(id))||nonce==null||!nonce.matches("[0-9a-f]{32}"))return null;
        Map<String,Long> issued=challenges.get(id);if(issued==null)return null;
        Long expiresAt=issued.get(nonce);if(expiresAt==null||expiresAt<=SystemClock.elapsedRealtime()){issued.remove(nonce);return null;}
        String key=keyFor(id),message="LumiBridge-reload-v2\n"+id+"\n"+nonce+"\n"+enc(hash(url));
        if(!LumiSignatures.verifies(key,message,signature))return null;
        issued.remove(nonce);return key;
    }
    /** Separate exact owner/URL signature for independent live, never a VOD switch. */
    static synchronized String signedLive(String t,String nonce,String url,String signature){
        String id=deviceId(t);
        if(!"granted".equals(grantForId(id))||nonce==null||!nonce.matches("[0-9a-f]{32}"))return null;
        Map<String,Long> issued=challenges.get(id);if(issued==null)return null;
        Long expires=issued.get(nonce);if(expires==null||expires<=SystemClock.elapsedRealtime()){issued.remove(nonce);return null;}
        String key=keyFor(id),message="LumiBridge-live-v1\n"+id+"\n"+nonce+"\n"+enc(hash(url));
        if(!LumiSignatures.verifies(key,message,signature))return null;
        issued.remove(nonce);return key;
    }
    /** The same one-use challenge pool, separate live-transaction action domain. */
    static synchronized String signedLiveTransaction(String t,String nonce,String action,String candidate,String source,String previous,String signature){
        String id=deviceId(t);
        if(!"granted".equals(grantForId(id))||nonce==null||!nonce.matches("[0-9a-f]{32}")
                ||!Arrays.asList("commit","cancel").contains(action)||candidate==null||!candidate.matches("[0-9a-f]{32}")
                ||source==null||!source.matches("[A-Za-z0-9_-]{43}")||previous==null||!previous.isEmpty()&&!previous.matches("[A-Za-z0-9_-]{43}"))return null;
        Map<String,Long> issued=challenges.get(id);if(issued==null)return null;
        Long expires=issued.get(nonce);if(expires==null||expires<=SystemClock.elapsedRealtime()){issued.remove(nonce);return null;}
        String key=keyFor(id),message="LumiBridge-live-transaction-v1\n"+id+"\n"+nonce+"\n"+action+"\n"+candidate+"\n"+source+"\n"+previous;
        if(!LumiSignatures.verifies(key,message,signature))return null;
        issued.remove(nonce);return key;
    }
    /** Separate domain and action. Nonces are one-use across switch and pin operations. */
    static synchronized String signedPin(String t,String nonce,String action,String source,String declaration,String commit,String blob,int size,String signature){
        String id=deviceId(t);
        if(!"granted".equals(grantForId(id))||nonce==null||!nonce.matches("[0-9a-f]{32}"))return null;
        if(!Arrays.asList("candidate","approve","revoke").contains(action)||!LumiGiteePins.hash(source)||!LumiGiteePins.hash(declaration))return null;
        if("candidate".equals(action)?(!commit.isEmpty()||!blob.isEmpty()||size!=0):(!LumiGiteePins.object(commit)||!LumiGiteePins.object(blob)||size<=0||size>LumiGiteeFallback.MAX_FILE))return null;
        Map<String,Long> issued=challenges.get(id);if(issued==null)return null;
        Long expiresAt=issued.get(nonce);if(expiresAt==null||expiresAt<=SystemClock.elapsedRealtime()){issued.remove(nonce);return null;}
        String message="LumiBridge-pin-v1\n"+id+"\n"+nonce+"\n"+action+"\n"+source+"\n"+declaration+"\n"+commit+"\n"+blob+"\n"+size;
        if(!LumiSignatures.verifies(keyFor(id),message,signature))return null;
        issued.remove(nonce);return id;
    }
    static synchronized boolean stillGranted(String token,String acceptedKey){
        String id=deviceId(token);
        return "granted".equals(grantForId(id))&&keyFor(id).equals(acceptedKey);
    }
    static synchronized List<String> proofs(String challenge,String endpoint)throws Exception {
        long now=SystemClock.elapsedRealtime();if(now-proofWindow>=60000){proofWindow=now;proofCalls=0;}if(++proofCalls>300)return null;
        List<String> out=new ArrayList<>();for(String key:devices().keySet()){Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(Base64.decode(key,Base64.URL_SAFE),"HmacSHA256"));out.add(enc(m.doFinal(("LumiBridge-identity-v1\n"+challenge+"\n"+endpoint).getBytes(StandardCharsets.US_ASCII))));}return out;
    }
    static synchronized String serviceName(){String id=prefs().getString("service","");if(id.isEmpty()){byte[] r=new byte[8];RNG.nextBytes(r);id="LumiBridge-"+enc(r);prefs().edit().putString("service",id).commit();}return id;}
    static synchronized boolean trusted(String url,String current){
        return url!=null&&(url.equals(current)||prefs().getBoolean(ALLOW+enc(hash(url)),false));
    }
    // Only reachable through the local Activity, never via a LAN route. Existing approved digests survive migration.
    static synchronized boolean trustLocal(String url){
        String exact=LumiSources.checkedURL(url);
        return prefs().edit().putBoolean(ALLOW+enc(hash(exact)),true).commit();
    }
    static synchronized void clearApprovals(){SharedPreferences.Editor e=prefs().edit();for(String key:prefs().getAll().keySet())if(key.startsWith(ALLOW))e.remove(key);e.commit();}
    static String ipv4(String raw){
        if(raw==null||raw.isEmpty()||raw.length()>45)return "";
        byte[] b;
        try{if(raw.indexOf(':')<0){String[] p=raw.split("\\.",-1);if(p.length!=4)return "";b=new byte[4];for(int i=0;i<4;i++){if(!p[i].matches("0|[1-9][0-9]{0,2}"))return "";int n=Integer.parseInt(p[i]);if(n>255)return "";b[i]=(byte)n;}}
            else{if(!raw.matches("[a-fA-F0-9:.]+"))return "";b=InetAddress.getByName(raw).getAddress();if(b.length!=4)return "";}}
        catch(Exception e){return "";}int a=b[0]&255,c=b[1]&255;if(!(a==10||a==172&&c>=16&&c<=31||a==192&&c==168))return "";return a+"."+c+"."+(b[2]&255)+"."+(b[3]&255);
    }
}
