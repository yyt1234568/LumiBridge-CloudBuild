// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import java.io.*;
import java.net.URI;
import java.util.concurrent.TimeUnit;
import okhttp3.*;

/** Dedicated anonymous official API client: platform CA+hostname validation, system networking only. */
public final class LumiGiteeHttp {
    private LumiGiteeHttp(){}
    public static LumiGiteeFallback.Reply get(URI address,int maxBytes,long timeoutMs)throws IOException{
        if(address==null||!"https".equalsIgnoreCase(address.getScheme())||!"gitee.com".equalsIgnoreCase(address.getHost())
                ||address.getRawUserInfo()!=null||address.getRawFragment()!=null||address.getPort()!=-1
                ||!address.getRawPath().startsWith("/api/v5/repos/")||maxBytes<=0||timeoutMs<=0)
            throw new IOException("official API route refused");
        // Do NOT clone the upstream client's shared auth/query/header interceptors or compatibility TLS.
        // OkHttp defaults to the platform trust manager, normal hostname verification, system ProxySelector.
        OkHttpClient client=new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE).cookieJar(CookieJar.NO_COOKIES)
                .connectTimeout(timeoutMs,TimeUnit.MILLISECONDS).readTimeout(timeoutMs,TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs,TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build();
        Request request=new Request.Builder().url(address.toASCIIString()).header("Accept","application/json").get().build();
        try(Response response=client.newCall(request).execute()){
            if(response.code()!=200)return new LumiGiteeFallback.Reply(response.code(),new byte[0]);
            ResponseBody body=response.body();if(body==null)throw new IOException("empty API response");
            if(body.contentLength()>maxBytes)throw new LumiGiteeFallback.BoundExceeded();
            try(InputStream in=body.byteStream();ByteArrayOutputStream out=new ByteArrayOutputStream(Math.min(maxBytes,65536))){
                byte[] buffer=new byte[8192];int count;
                while((count=in.read(buffer))!=-1){if(count>maxBytes-out.size())throw new LumiGiteeFallback.BoundExceeded();out.write(buffer,0,count);}
                return new LumiGiteeFallback.Reply(response.code(),out.toByteArray());
            }
        }finally{client.connectionPool().evictAll();client.dispatcher().executorService().shutdown();}
    }
}
