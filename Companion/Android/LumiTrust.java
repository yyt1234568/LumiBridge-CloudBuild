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
    private static String code, pending;
    private static long expires, proofWindow, pendingAt;
    private static int mistakes, proofCalls;
    static SharedPreferences prefs(){return App.get().getSharedPreferences("lumi_bridge_050", Context.MODE_PRIVATE);}
    static String enc(byte[] b){return Base64.encodeToString(b,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);}
    static byte[] hash(String x){try{return MessageDigest.getInstance("SHA-256").digest(x.getBytes(StandardCharsets.UTF_8));}catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}}
    static synchronized void refresh(){code=String.format(Locale.ROOT,"%06d",RNG.nextInt(1000000));mistakes=0;expires=SystemClock.elapsedRealtime()+600000;}
    static synchronized String display(){return code!=null && SystemClock.elapsedRealtime()<expires && mistakes<5?code:"已失效，请刷新";}
    static synchronized String pair(String input,String name){
        if(code==null || mistakes>=5 || SystemClock.elapsedRealtime()>=expires || devices().size()>=16)return null;
        if(input==null || !MessageDigest.isEqual(code.getBytes(StandardCharsets.US_ASCII),input.getBytes(StandardCharsets.UTF_8))){mistakes++;return null;}
        byte[] r=new byte[24]; RNG.nextBytes(r);String t=enc(r);if(!prefs().edit().putString(DEV+enc(hash(t)),name).commit())return null;
        code=null; return t;
    }
    static synchronized Map<String,String> devices(){Map<String,String> out=new TreeMap<>();for(Map.Entry<String,?> e:prefs().getAll().entrySet())if(e.getKey().startsWith(DEV) && e.getValue() instanceof String)out.put(e.getKey().substring(DEV.length()),(String)e.getValue());return out;}
    static synchronized boolean auth(String t){if(t==null || !t.matches("[A-Za-z0-9_-]{32}"))return false;byte[] actual=hash(t);boolean match=false;for(String key:devices().keySet())match |= MessageDigest.isEqual(Base64.decode(key,Base64.URL_SAFE),actual);return match;}
    static synchronized void revoke(String key){SharedPreferences.Editor e=prefs().edit();for(String k:devices().keySet())if(key==null||key.equals(k))e.remove(DEV+k);e.commit();pending=null;LumiSources.clearGrants();}
    static synchronized List<String> proofs(String challenge,String endpoint)throws Exception {
        long now=SystemClock.elapsedRealtime();if(now-proofWindow>=60000){proofWindow=now;proofCalls=0;}if(++proofCalls>300)return null;
        List<String> out=new ArrayList<>();for(String key:devices().keySet()){Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(Base64.decode(key,Base64.URL_SAFE),"HmacSHA256"));out.add(enc(m.doFinal(("LumiBridge-identity-v1\n"+challenge+"\n"+endpoint).getBytes(StandardCharsets.US_ASCII))));}return out;
    }
    static synchronized String serviceName(){String id=prefs().getString("service","");if(id.isEmpty()){byte[] r=new byte[8];RNG.nextBytes(r);id="LumiBridge-"+enc(r);prefs().edit().putString("service",id).commit();}return id;}
    static synchronized boolean allowed(String url,String current){if(url.equals(current)||prefs().getBoolean(ALLOW+enc(hash(url)),false))return true;pending=url;pendingAt=SystemClock.elapsedRealtime();return false;}
    static synchronized String pending(){if(SystemClock.elapsedRealtime()-pendingAt>300000)pending=null;return pending;}
    static synchronized boolean approve(String expected){if(expected==null||!expected.equals(pending()))return false;boolean ok=prefs().edit().putBoolean(ALLOW+enc(hash(expected)),true).commit();if(ok)pending=null;return ok;}
    static synchronized void clearApprovals(){SharedPreferences.Editor e=prefs().edit();for(String key:prefs().getAll().keySet())if(key.startsWith(ALLOW))e.remove(key);e.commit();pending=null;}
    static String ipv4(String raw){
        if(raw==null||raw.isEmpty()||raw.length()>45)return "";
        byte[] b;
        try{if(raw.indexOf(':')<0){String[] p=raw.split("\\.",-1);if(p.length!=4)return "";b=new byte[4];for(int i=0;i<4;i++){if(!p[i].matches("0|[1-9][0-9]{0,2}"))return "";int n=Integer.parseInt(p[i]);if(n>255)return "";b[i]=(byte)n;}}
            else{if(!raw.matches("[a-fA-F0-9:.]+"))return "";b=InetAddress.getByName(raw).getAddress();if(b.length!=4)return "";}}
        catch(Exception e){return "";}int a=b[0]&255,c=b[1]&255;if(!(a==10||a==172&&c>=16&&c<=31||a==192&&c==168))return "";return a+"."+c+"."+(b[2]&255)+"."+(b[3]&255);
    }
}
