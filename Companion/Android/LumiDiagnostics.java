// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.bean.Site;
import com.google.gson.JsonObject;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.regex.*;
import java.util.zip.ZipException;
import javax.net.ssl.SSLException;

/** Converts only typed/fixed upstream signals to public diagnostics, never plugin-controlled text. */
public final class LumiDiagnostics {
    private LumiDiagnostics() {}
    private static final Pattern HTTP = Pattern.compile("^HTTP ([1-5][0-9]{2})(?:[ \\t]|$)");
    private static String type(Throwable t) {
        if(t instanceof ZipException) return "ZipException";
        if(t instanceof FileNotFoundException) return "FileNotFoundException";
        if(t instanceof UnknownHostException) return "UnknownHostException";
        if(t instanceof SSLException) return "SSLException";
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
        Problem(String code,String detail){this.code=code;this.detail=detail;}
    }
    static Problem failure(Throwable failure) {
        String stage=null, generic=null, specific=null, root="Exception", status="";
        boolean entry=false, abi=false;
        Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        for(Throwable t=failure;t!=null && seen.size()<20 && seen.add(t);t=t.getCause()){
            root=type(t);
            String m=t.getMessage();
            if("源插件校验失败".equals(m)||"源插件校验信息获取失败".equals(m)||"Invalid plugin checksum".equals(m)) stage="jar_checksum";
            if("源插件缺少 classes.dex".equals(m)||"源插件文件不可用".equals(m)||"源插件文件未加载".equals(m)||t instanceof ZipException)stage="jar_invalid";
            if("源插件入口初始化失败".equals(m))entry=true;
            if("源插件下载失败".equals(m))generic="jar_download";
            if("源插件初始化失败".equals(m)&&generic==null)generic="plugin_init";
            if("源插件原生库与当前设备架构不兼容".equals(m)||t instanceof UnsatisfiedLinkError)abi=true;
            if(t instanceof ClassNotFoundException||t instanceof NoClassDefFoundError)specific="plugin_class";
            if(t instanceof UnknownHostException)specific="plugin_dns";
            if(t instanceof SSLException)specific="plugin_tls";
            if(t instanceof SocketTimeoutException||t instanceof TimeoutException)specific="plugin_timeout";
            if(t instanceof IOException && m!=null){
                Matcher match=HTTP.matcher(m);if(match.find())status=" (HTTP "+match.group(1)+")";
            }
        }
        String code=stage!=null?stage:entry?"jar_entry_init":abi?"plugin_native":specific!=null?specific:generic!=null?generic:"plugin_failed";
        return new Problem(code,code+": "+root+status);
    }
    // Weak keys distinguish failed/switched configurations without exporting or persisting private addresses.
    private static final Map<VodConfig,Probe> probes=new WeakHashMap<>();
    private static final class Probe {final String jar; Problem failure; Probe(String jar){this.jar=jar;}}
    public static synchronized void began(VodConfig config,String jar){probes.put(config,new Probe(jar));}
    public static synchronized void failed(VodConfig config,String jar,Throwable error){
        Probe p=probes.get(config);if(p!=null&&Objects.equals(jar,p.jar))p.failure=failure(error);
    }
    private static boolean loaded(String jar){
        if(jar==null||jar.isEmpty())return false;
        String h=BaseLoader.get().loadedHash(jar);
        return h!=null&&h.matches("(?i)[0-9a-f]{64}");
    }
    static synchronized void describe(JsonObject out,VodConfig config) {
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
        if(!ready){out.addProperty("jarError",err==null?"jar_unverified":err.code);if(err!=null)out.addProperty("detail",err.detail);}
    }
}
