// SPDX-License-Identifier: GPL-3.0-only
package com.github.catvod.net;

import java.io.IOException;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.net.ssl.SSLException;
import java.security.cert.CertificateException;
import java.security.cert.CertPathValidatorException;

/**
 * Attaches structured metadata to the existing verified transport exception; never opens a
 * second connection, accepts a certificate, retains a URL, or alters trust decisions.
 */
public final class LumiTransportEvidence extends Exception {
    public final String hostDigest,proxy;
    public final int port;
    private LumiTransportEvidence(String hostDigest,int port,String proxy){
        super(null,null,false,false);this.hostDigest=hostDigest;this.port=port;this.proxy=proxy;
    }
    private static boolean tls(Throwable t){
        for(int i=0;t!=null&&i<20;i++,t=t.getCause())
            if(t instanceof SSLException||t instanceof CertificateException||t instanceof CertPathValidatorException)return true;
        return false;
    }
    private static String digest(String host){
        if(host==null||host.isEmpty()||host.length()>253||!host.matches("[a-zA-Z0-9._:-]+"))return "";
        try{byte[] value=MessageDigest.getInstance("SHA-256").digest(host.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            StringBuilder out=new StringBuilder();for(byte b:value)out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();
        }catch(Exception unavailable){return "";}
    }
    private static String kind(Proxy proxy){
        if(proxy==null)return "unknown";
        switch(proxy.type()){case DIRECT:return "direct";case HTTP:return "http";case SOCKS:return "socks";default:return "unknown";}
    }
    // connectFailed provides the actual attempted proxy, not the configured proxy address.
    static void route(IOException error,Proxy proxy){
        if(tls(error))error.addSuppressed(new LumiTransportEvidence("",-1,kind(proxy)));
    }
    // The manually-followed redirect's actual HttpUrl is available here, not Call.request's original address.
    static IOException hop(IOException error,String host,int port,Proxy explicit){
        if(tls(error)){
            LumiTransportEvidence observed=find(error);
            String proxy=observed!=null&&!"unknown".equals(observed.proxy)?observed.proxy:kind(explicit);
            String digest=digest(host);
            if(!digest.isEmpty()&&port>=1&&port<=65535)error.addSuppressed(new LumiTransportEvidence(digest,port,proxy));
        }return error;
    }
    public static LumiTransportEvidence find(Throwable error){
        // Prefer the outermost hop annotation (actual redirect request); a route-only annotation is fallback.
        LumiTransportEvidence route=null;
        Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        for(Throwable t=error;t!=null&&seen.size()<20&&seen.add(t);t=t.getCause()){
            Throwable[] entries=t.getSuppressed();
            for(int i=entries.length-1,n=0;i>=0&&n<16;i--,n++){
                if(entries[i] instanceof LumiTransportEvidence){
                    LumiTransportEvidence e=(LumiTransportEvidence)entries[i];
                    if(!e.hostDigest.isEmpty())return e;
                    if(route==null)route=e;
                }
            }
        }
        return route;
    }
    // Tests access package-private capture methods through a same-package fixture, not by real network.
}
