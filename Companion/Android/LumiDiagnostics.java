// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.bean.Site;
import com.google.gson.*;
import com.github.catvod.net.LumiTransportEvidence;
import android.os.Build;
import java.security.MessageDigest;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.regex.*;
import java.util.zip.ZipException;
import javax.net.ssl.*;
import java.security.cert.*;

/** Converts only typed/fixed upstream signals to public diagnostics, never plugin-controlled text. */
public final class LumiDiagnostics {
    private LumiDiagnostics() {}
    private static final Pattern HTTP = Pattern.compile("^HTTP ([1-5][0-9]{2})(?:[ \\t]|$)");
    private static String type(Throwable t) {
        if(t instanceof ZipException) return "ZipException";
        if(t instanceof FileNotFoundException) return "FileNotFoundException";
        if(t instanceof UnknownHostException) return "UnknownHostException";
        if(t instanceof SSLHandshakeException) return "SSLHandshakeException";
        if(t instanceof SSLPeerUnverifiedException) return "SSLPeerUnverifiedException";
        if(t instanceof SSLProtocolException) return "SSLProtocolException";
        if(t instanceof SSLKeyException) return "SSLKeyException";
        if(t instanceof SSLException) return "SSLException";
        if(t instanceof CertificateExpiredException) return "CertificateExpiredException";
        if(t instanceof CertificateNotYetValidException) return "CertificateNotYetValidException";
        if(t instanceof CertPathValidatorException) return "CertPathValidatorException";
        if(t instanceof CertificateException) return "CertificateException";
        if(t instanceof SocketTimeoutException) return "SocketTimeoutException";
        if(t instanceof TimeoutException) return "TimeoutException";
        if(t instanceof IOException) return "IOException";
        if(t instanceof ClassNotFoundException) return "ClassNotFoundException";
        if(t instanceof NoClassDefFoundError) return "NoClassDefFoundError";
        if(t instanceof UnsatisfiedLinkError) return "UnsatisfiedLinkError";
        if(t instanceof SecurityException) return "SecurityException";
        if(t instanceof IllegalStateException) return "IllegalStateException";
        if(t instanceof IllegalArgumentException) return "IllegalArgumentException";
        if(t instanceof ReflectiveOperationException) return "ReflectiveOperationException";
        if(t instanceof RuntimeException) return "RuntimeException";
        return t instanceof Error ? "Error" : "Exception";
    }
    static final class Problem {
        final String code, detail;
        final JsonObject tls;
        LumiGiteeFallback.Result fallback;
        LumiPlayerEvidence.Signal playback;Integer reportedStatus;
        Problem(String code,String detail){this(code,detail,null);}
        Problem(String code,String detail,JsonObject tls){this.code=code;this.detail=detail;this.tls=tls;}
        void addTo(JsonObject json){json.addProperty("detail",detail);if(tls!=null)json.add("tlsDiagnostic",tls);if(fallback!=null)json.addProperty("artifactFallback",fallback.code);if(playback!=null){json.addProperty("playStage",playback.stage);if(playback.providerStatus!=null)json.addProperty("providerStatus",playback.providerStatus);}if(reportedStatus!=null)json.addProperty("reportedStatus",reportedStatus);}

    }
    static JsonArray causes(Throwable failure){
        JsonArray out=new JsonArray();Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        for(Throwable t=failure;t!=null&&seen.size()<8&&seen.add(t);t=t.getCause())out.add(new JsonPrimitive(type(t)));
        return out;
    }
    private static final Set<String> REASONS=new HashSet<>(Arrays.asList("EXPIRED","NOT_YET_VALID","REVOKED","UNDETERMINED_REVOCATION_STATUS","INVALID_SIGNATURE","ALGORITHM_CONSTRAINED","UNSPECIFIED","NO_TRUST_ANCHOR","NAME_CHAINING","INVALID_KEY_USAGE","INVALID_POLICY","UNRECOGNIZED_CRIT_EXT","NOT_CA_CERT","PATH_TOO_LONG","INVALID_NAME","UNKNOWN"));
    private static String reason(CertPathValidatorException e){
        CertPathValidatorException.Reason r=e.getReason();
        if(r instanceof CertPathValidatorException.BasicReason||r instanceof PKIXReason){
            String name=((Enum<?>)r).name();return REASONS.contains(name)?name:"UNKNOWN";
        }
        return "UNKNOWN";
    }
    private static long seconds(Date date){return date==null?0:date.getTime()/1000L;}
    private static boolean date(long seconds){return seconds>=-2208988800L&&seconds<=7258118400L;}
    static JsonObject deviceContext(){
        JsonObject j=new JsonObject();long now=System.currentTimeMillis()/1000L;if(date(now))j.addProperty("deviceTime",now);
        int api=Build.VERSION.SDK_INT;if(api>=1&&api<=100)j.addProperty("api",api);
        j.addProperty("build",23);return j;
    }
    static Integer httpStatus(Throwable t){
        Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        Integer code=null;while(t!=null&&seen.size()<20&&seen.add(t)){
            String m=t instanceof IOException?t.getMessage():null;
            if(m!=null){Matcher matcher=HTTP.matcher(m.length()>32?m.substring(0,32):m);if(matcher.find())code=Integer.parseInt(matcher.group(1));}
            t=t.getCause();
        }return code;
    }
    private static JsonObject tlsMetadata(Throwable failure,CertPathValidatorException path,String stage,String kind){
        JsonObject j=new JsonObject();j.addProperty("stage",stage);
        String reason=path!=null?reason(path):"certificate_expired".equals(kind)?"EXPIRED":"certificate_not_yet_valid".equals(kind)?"NOT_YET_VALID":"UNKNOWN";
        j.addProperty("reason",reason);
        j.addProperty("proxy","unknown");
        LumiTransportEvidence transport=LumiTransportEvidence.find(failure);
        if(transport!=null){
            if(transport.hostDigest.matches("[a-f0-9]{64}"))j.addProperty("hostDigest",transport.hostDigest);
            if(transport.port>=1&&transport.port<=65535)j.addProperty("port",transport.port);
            if(Arrays.asList("direct","http","socks","unknown").contains(transport.proxy))j.addProperty("proxy",transport.proxy);
        }
        if(path!=null){
            int index=path.getIndex();if(index>=-1&&index<=15)j.addProperty("certIndex",index);
            try{
                CertPath cp=path.getCertPath();
                if(cp!=null){
                    List<? extends java.security.cert.Certificate> chain=cp.getCertificates();
                    if(chain.size()<=16)j.addProperty("chainLength",chain.size());
                    JsonArray certs=new JsonArray();
                    for(int i=0;i<Math.min(8,chain.size());i++){
                        java.security.cert.Certificate cert=chain.get(i);if(!(cert instanceof X509Certificate))continue;
                        X509Certificate x=(X509Certificate)cert;
                        long notBefore=seconds(x.getNotBefore()),notAfter=seconds(x.getNotAfter());
                        if(!date(notBefore)||!date(notAfter)||notAfter<notBefore)continue;
                        byte[] encoded=x.getEncoded();if(encoded.length>65536)continue;
                        String digest=LumiSignatures.hex(MessageDigest.getInstance("SHA-256").digest(encoded));
                        JsonObject item=new JsonObject();item.addProperty("sha256",digest);item.addProperty("notBefore",notBefore);item.addProperty("notAfter",notAfter);certs.add(item);
                    }if(certs.size()>0)j.add("certs",certs);
                }
            }catch(Exception unavailable){/* Failed certificate path may legitimately be unavailable. */}
        }
        long now=System.currentTimeMillis()/1000L;if(date(now))j.addProperty("deviceTime",now);
        int api=Build.VERSION.SDK_INT;if(api>=1&&api<=100)j.addProperty("api",api);
        return j;
    }
    private static final class TLS {
        String cause="",kind="unknown";int rank=-1;
        void mark(Throwable t,String reason,int priority){
            if(priority>rank){cause=type(t);kind=reason;rank=priority;}
        }
        void inspect(Throwable t,String message){
            if(t instanceof CertificateExpiredException){mark(t,"certificate_expired",9);return;}
            if(t instanceof CertificateNotYetValidException){mark(t,"certificate_not_yet_valid",9);return;}
            if(t instanceof CertPathValidatorException){
                CertPathValidatorException.Reason reason=((CertPathValidatorException)t).getReason();
                if(reason==CertPathValidatorException.BasicReason.EXPIRED)mark(t,"certificate_expired",8);
                else if(reason==CertPathValidatorException.BasicReason.NOT_YET_VALID)mark(t,"certificate_not_yet_valid",8);
                else mark(t,"certificate_trust",6);
                return;
            }
            if(t instanceof SSLPeerUnverifiedException){
                if("HTTPS downgrade refused".equals(message)){mark(t,"https_downgrade",8);return;}
                // Recognize known markers but never echo hostnames or certificate metadata.
                if(message!=null&&message.startsWith("Hostname ")&&message.contains(" not verified"))mark(t,"hostname",8);
                else if(message!=null&&message.startsWith("Certificate pinning failure"))mark(t,"certificate_trust",6);
                else mark(t,"unknown",3);
                return;
            }
            if(t instanceof SSLProtocolException){mark(t,"protocol",7);return;}
            if(t instanceof CertificateException){mark(t,"certificate_trust",5);return;}
            if(t instanceof SSLHandshakeException){
                String fixed=message==null?"":message;
                if(fixed.equals("Trust anchor for certification path not found.")||fixed.equals("Trust anchor for certification path not found"))mark(t,"certificate_trust",5);
                else if(fixed.contains("protocol_version")||fixed.contains("PROTOCOL_VERSION")||fixed.contains("no protocols available"))mark(t,"protocol",5);
                else mark(t,"unknown",3);
                return;
            }
            if(t instanceof SSLKeyException){mark(t,"unknown",3);return;}
            if(t instanceof SSLException)mark(t,"unknown",1);
        }
    }
    static Problem failure(Throwable failure){return failure(failure,"unknown");}
    static Problem failure(Throwable failure,String defaultStage) {
        // A local safety pause cannot be misreported as a valid plugin or decoded provider response.
        if(LumiBridgePause.paused())return new Problem(LumiBridgePause.reason(),LumiBridgePause.reason());

        String stage=null, generic=null, specific=null, root="Exception", status="";
        boolean entry=false, abi=false;
        TLS tls=new TLS();CertPathValidatorException certPath=null;
        Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        for(Throwable t=failure;t!=null && seen.size()<20 && seen.add(t);t=t.getCause()){
            root=type(t);if(t instanceof CertPathValidatorException)certPath=(CertPathValidatorException)t;
            String m=t.getMessage();
            if(m!=null&&m.length()>4096)m=m.substring(0,4096);
            if("源插件校验失败".equals(m)||"源插件校验信息获取失败".equals(m)||"Invalid plugin checksum".equals(m)) stage="jar_checksum";
            if("源插件缺少 classes.dex".equals(m)||"源插件文件不可用".equals(m)||"源插件文件未加载".equals(m)||t instanceof ZipException)stage="jar_invalid";
            if("源插件入口初始化失败".equals(m))entry=true;
            if("源插件下载失败".equals(m))generic="jar_download";
            if("源插件初始化失败".equals(m)&&generic==null)generic="plugin_init";
            if("源插件原生库与当前设备架构不兼容".equals(m)||t instanceof UnsatisfiedLinkError)abi=true;
            if(t instanceof ClassNotFoundException||t instanceof NoClassDefFoundError)specific="plugin_class";
            if(t instanceof UnknownHostException)specific="plugin_dns";
            if(t instanceof SocketTimeoutException||t instanceof TimeoutException)specific="plugin_timeout";
            if(t instanceof IOException && m!=null){
                Matcher match=HTTP.matcher(m);if(match.find())status=" (HTTP "+match.group(1)+")";
            }
            tls.inspect(t,m);
        }
        if(!tls.cause.isEmpty()){
            String why="unknown".equals(tls.kind)&&" (HTTP 407)".equals(status)?"proxy":tls.kind;
            String sourceStage="jar_checksum".equals(stage)?"jar_checksum":"jar_download".equals(generic)?"jar_download":defaultStage;
            if(!Arrays.asList("jar_checksum","jar_download","plugin","unknown").contains(sourceStage))sourceStage="unknown";
            Problem answer=new Problem("plugin_tls","plugin_tls: "+tls.cause+" (TLS "+why+")",tlsMetadata(failure,certPath,sourceStage,why));
            answer.fallback=LumiGiteeFallback.outcome(failure);answer.playback=LumiPlayerEvidence.find(failure);answer.reportedStatus=httpStatus(failure);return answer;
        }
        LumiPlayerEvidence.Signal playback=LumiPlayerEvidence.find(failure);
        String code=stage!=null?stage:entry?"jar_entry_init":abi?"plugin_native":specific!=null?specific:generic!=null?generic:playback!=null?playback.code:"plugin_failed";
        Problem answer=new Problem(code,code+": "+root+(playback==null?status:""));
        answer.playback=playback;answer.reportedStatus=httpStatus(failure);return answer;
    }
    // Weak keys distinguish failed/switched configurations without exporting or persisting private addresses.
    private static final Map<VodConfig,Probe> probes=new WeakHashMap<>();
    private static final class Probe {
        final String declaration,sourceDigest,owner;String jar;Problem failure;
        Probe(VodConfig config,String raw){
            this.declaration=raw;this.jar=raw;this.owner=LumiTrace.owner();
            String source=VodConfig.get()==config?VodConfig.getUrl():null;
            this.sourceDigest=source==null?"":LumiGiteePins.digest(source);
            if(source!=null&&raw!=null)
                this.jar=LumiGiteePins.effective(new LumiGiteePins.Context(config,source,raw,owner,raw,false));
        }
        LumiGiteePins.Context context(VodConfig config,String source){
            if(source==null||declaration==null||!sourceDigest.equals(LumiGiteePins.digest(source)))return null;
            boolean failed=failure!=null&&failure.fallback!=null&&failure.tls!=null
                &&failure.tls.has("hostDigest")&&LumiGiteeFallback.CDN_DIGEST.equals(failure.tls.get("hostDigest").getAsString());
            return new LumiGiteePins.Context(config,source,declaration,owner,jar,failed);
        }
    }
    /** The fallback may use only the active configuration's exact primary spider declaration. */
    public static synchronized String giteePublisher(String address,String declared){
        VodConfig active=VodConfig.get();Probe p=probes.get(active);String source=VodConfig.getUrl();
        if(p==null||p.declaration==null||source==null||!p.sourceDigest.equals(LumiSignatures.hex(LumiTrust.hash(source))))return null;
        String[] parts=p.declaration.split(";md5;",-1);
        if(parts.length!=2||!parts[0].equals(address)||!parts[1].trim().equals(declared))return null;
        return source;
    }
    public static synchronized String began(VodConfig config,String jar){
        Probe p=new Probe(config,jar);probes.put(config,p);return p.jar;
    }
    static synchronized LumiGiteePins.Context currentPinContext(){
        VodConfig config=VodConfig.get();Probe p=probes.get(config);
        return p==null?null:p.context(config,VodConfig.getUrl());
    }
    /**
     * LiveConfig.parse(object), invoked only by current VodConfig for the shared
     * subscription, must see the exact same explicitly selected fixed plugin.
     * Independent live subscriptions call initLive(...,true) and never use this.
     * A changed declaration, switched source or revoked grant keeps the raw value.
     */
    public static String sharedLiveJar(String raw){
        LumiGiteePins.Context current=currentPinContext();
        if(raw==null||current==null||!raw.equals(current.raw)||!LumiGiteePins.virtual(current.effective))return raw;
        return LumiGiteePins.permitted(current.effective)?current.effective:raw;
    }
    static void describePin(JsonObject out,String token){
        String owner="granted".equals(LumiTrust.grant(token))?LumiTrust.traceOwner(token):null;
        LumiGiteePins.describe(out,currentPinContext(),owner);
    }
    public static synchronized void failed(VodConfig config,String jar,Throwable error){
        Probe p=probes.get(config);if(p!=null&&Objects.equals(jar,p.jar)){p.failure=failure(error,"unknown");LumiTrace.markFailure("jar",error);}
    }
    private static boolean loaded(String jar){
        if(jar==null||jar.isEmpty())return false;
        String h=BaseLoader.get().loadedHash(jar);
        return h!=null&&h.matches("(?i)[0-9a-f]{64}");
    }
    static synchronized void describe(JsonObject out,VodConfig config){describe(out,config,true);}
    static synchronized void describe(JsonObject out,VodConfig config,boolean includeTLS) {
        Probe p=probes.get(config);
        Problem err=null; String state;
        if(p!=null&&p.jar!=null&&!p.jar.isEmpty()){
            if(loaded(p.jar))state="ready";
            else if(p.failure!=null){state="failed";err=p.failure;}
            else state="unverified";
        }else {
            boolean any=false,all=true,unknown=false;
            if(config!=null&&config.getSites()!=null)for(Site site:config.getSites()){
                if(!LumiSources.visible(site)||site.getApi()==null||!site.getApi().startsWith("csp_"))continue;
                any=true; String jar=site.getJar();
                if(jar==null||jar.isEmpty())unknown=true;
                if(!loaded(jar))all=false;
            }
            if(!any)state=p==null?"unverified":"not_required";
            else state=all?"ready":unknown?"unverified":"deferred";
        }
        boolean ready="ready".equals(state)||"not_required".equals(state);
        out.addProperty("jarReady",ready);out.addProperty("jarState",state);
        if(!ready){out.addProperty("jarError",err==null?"jar_unverified":err.code);if(err!=null){out.addProperty("detail",err.detail);if(includeTLS&&err.tls!=null)out.add("tlsDiagnostic",err.tls);if(err.fallback!=null)out.addProperty("artifactFallback",err.fallback.code);}}
    }
}
