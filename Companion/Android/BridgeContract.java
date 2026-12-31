// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import com.google.gson.*;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Group;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.source.SourceManager;
import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoHTTPD.*;
import java.io.*;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.security.*;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.math.BigInteger;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;
public final class BridgeContract{
    int tests;String peer="192.168.1.9",host="192.168.1.4:9978",rawQuery="file=safe";Map<String,String> headers=new HashMap<>(),params=new HashMap<>();int status;boolean responseClosed;
    void expect(boolean ok,String name){if(!ok)throw new AssertionError(name);tests++;}
    IHTTPSession session(Method method,String body){byte[] bytes=body.getBytes(StandardCharsets.UTF_8);Map<String,String> h=new HashMap<>(headers);h.put("host",host);h.put("content-type","application/json");h.put("content-length",""+bytes.length);InputStream in=new ByteArrayInputStream(bytes);return (IHTTPSession)Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{IHTTPSession.class},(p,m,a)->{switch(m.getName()){
        case "getHeaders":return h;case "getInputStream":return in;case "getRemoteIpAddress":return peer;case "getMethod":return method;case "getParms":return params;case "getQueryParameterString":return rawQuery;default:throw new AssertionError(m);}});}
    JsonObject request(Method m,String path,String body)throws Exception{Response r=new LumiSources().doResponse(session(m,body),path,null);status=r.getStatus().getRequestStatus();responseClosed=r.isCloseConnection();InputStream in=r.getData();ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[128];int n;while((n=in.read(buf))>=0)out.write(buf,0,n);r.close();return new JsonParser().parse(out.toString("UTF-8")).getAsJsonObject();}
    String pair(String c)throws Exception{return request(Method.POST,"/lumi/pair","{\"code\":\""+c+"\",\"deviceName\":\"QA TV\"}").get("token").getAsString();}
    private static KeyPair keyPair()throws Exception{
        KeyPairGenerator g=KeyPairGenerator.getInstance("EC");g.initialize(new ECGenParameterSpec("secp256r1"));return g.generateKeyPair();
    }
    private static void coordinate(BigInteger n,byte[] out,int offset){byte[] b=n.toByteArray();System.arraycopy(b,Math.max(0,b.length-32),out,offset+32-Math.min(32,b.length),Math.min(32,b.length));}
    private static String rawPoint(KeyPair pair){ECPublicKey p=(ECPublicKey)pair.getPublic();byte[] raw=new byte[65];raw[0]=4;coordinate(p.getW().getAffineX(),raw,1);coordinate(p.getW().getAffineY(),raw,33);return LumiTrust.enc(raw);}
    private static String sign(KeyPair pair,String payload)throws Exception{
        Signature sig=Signature.getInstance("SHA256withECDSA");sig.initSign(pair.getPrivate());sig.update(payload.getBytes(StandardCharsets.UTF_8));return LumiTrust.enc(sig.sign());
    }
    JsonObject pairing(KeyPair key,String code,String name)throws Exception{
        String pk=rawPoint(key);JsonObject body=new JsonObject();body.addProperty("code",code);body.addProperty("deviceName",name);
        body.addProperty("publicKey",pk);body.addProperty("proof",sign(key,"LumiBridge-pair-v2\n"+code+"\n"+name+"\n"+pk));return body;
    }
    String nonce(String t)throws Exception{
        JsonObject out=request(Method.POST,"/lumi/"+t+"/switchChallenge","{}");expect(status==200&&out.get("ttlSeconds").getAsInt()==60,"signed challenge TTL");
        String n=out.get("nonce").getAsString();expect(n.matches("[0-9a-f]{32}"),"128-bit hex nonce");return n;
    }
    JsonObject signed(KeyPair key,String t,String n,String url)throws Exception{
        JsonObject out=new JsonObject();out.addProperty("url",url);out.addProperty("nonce",n);
        out.addProperty("signature",sign(key,"LumiBridge-switch-v2\n"+LumiTrust.enc(LumiTrust.hash(t))+"\n"+n+"\n"+LumiTrust.enc(LumiTrust.hash(url))));return out;
    }
    void signedGrant(String legacyToken)throws Exception{
        // Static interoperability vector generated with CryptoKit, a publicly known test-only 01...01 private scalar.
        String swiftKey="BG_wO5SSQc4drdQ1GeaWDgqFtBppoFwygQOqK84VlMoWPE91OlW_AdxT9sCwx-7ni0DG_30lqW4igrmJzvccFEo";
        String swiftPair="MEYCIQDhwKTpX2HDGZf2QLXZs1uJASoY2BU2MnYJbpGo0_e7xwIhALE9ZWscvk304WcLEe4PUblr4e0vGzJYVeCJdo4CLfM9";
        String swiftSwitch="MEQCIBlN_2XX6wn3xNwI5X3mPl4EMTZYii8lvLIVV7q5dwHnAiBXhzNgzQGd9sBa8GC8-q-O-Th94b06FODv9qKHXCym3Q";
        String vectorToken="xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx",vectorNonce="11111111111111111111111111111111",vectorURL="https://example.invalid/cfg?fixture=%E7%BD%91";
        expect(LumiSignatures.fingerprint(swiftKey).equals("1992d0bda44f37e7"),"CryptoKit and JDK fingerprint match");
        expect(LumiSignatures.verifies(swiftKey,"LumiBridge-pair-v2\n123456\nFixture TV\n"+swiftKey,swiftPair),"CryptoKit pairing DER/X9.63 interoperability");
        expect(LumiSignatures.verifies(swiftKey,"LumiBridge-switch-v2\n"+LumiTrust.enc(LumiTrust.hash(vectorToken))+"\n"+vectorNonce+"\n"+LumiTrust.enc(LumiTrust.hash(vectorURL)),swiftSwitch),"CryptoKit signed URL SHA-256 and canonical payload interoperability");
        KeyPair key=keyPair(),untrusted=keyPair();
        final int baseline=SourceManager.changes;
        final String name="Fixture trusted TV";
        LumiTrust.refresh();String pin=LumiTrust.display();
        JsonObject req=pairing(key,pin,name);req.addProperty("publicKey",rawPoint(untrusted));
        request(Method.POST,"/lumi/pair",req.toString());expect(status==403,"substituted key cannot pass possession proof");
        req=pairing(key,pin,name);
        JsonObject pairing=request(Method.POST,"/lumi/pair",req.toString());
        expect(status==200&&pairing.get("subscriptionGrant").getAsString().equals("pending"),"new key requires one local device confirmation");
        String token=pairing.get("token").getAsString(),id=LumiTrust.enc(LumiTrust.hash(token)),path="/lumi/"+token+"/";
        String pk=rawPoint(key),fp=LumiSignatures.fingerprint(pk);
        expect(fp.matches("[0-9a-f]{16}")&&pairing.get("fingerprint").getAsString().equals(fp),"role-bound device fingerprint");
        expect(request(Method.GET,path+"status","").get("subscriptionGrant").getAsString().equals("pending"),"pending status readable");
        request(Method.GET,path+"config","");expect(status==403,"pending token cannot fetch plugin config");
        request(Method.GET,path+"s-"+LumiSources.label("fixture"),"");expect(status==403,"pending token cannot invoke a plugin");
        request(Method.POST,path+"switchChallenge","{}");expect(status==403&&responseClosed,"pending challenge refused and early POST closes connection");
        request(Method.POST,path+"switch","{\"url\":\"https://fixtures.example/private\"}");expect(status==403&&SourceManager.changes==baseline,"pending cannot switch");
        expect(!LumiTrust.grantLocal(id,rawPoint(untrusted)),"stale/incorrect confirmation key refused");
        expect(LumiTrust.grantLocal(id,pk)&&!LumiTrust.grantLocal(id,pk),"device grant only local, one time");
        expect(request(Method.GET,path+"status","").get("subscriptionGrant").getAsString().equals("granted"),"approved status");
        expect(!LumiTrust.prefs().getAll().toString().contains(token),"only token digest is persisted");
        String u="https://fixtures.example/new-subscription?fixture=1",u2="http://another.example/new-source?q=two";
        expect(!LumiTrust.trusted(u,VodConfig.getUrl()),"v2 fixture is not registered per-source");
        request(Method.POST,path+"switch","{\"url\":\""+u+"\"}");expect(status==403&&SourceManager.changes==baseline,"stolen granted bearer cannot switch without signature");
        String n=nonce(token),leg="/lumi/"+legacyToken+"/";
        JsonObject legitimate=signed(key,token,n,u),tampered=signed(key,token,n,u);
        tampered.addProperty("url",u2);
        request(Method.POST,path+"switch",tampered.toString());expect(status==403&&SourceManager.changes==baseline,"URL tampering refused");
        request(Method.POST,path+"switch",signed(untrusted,token,n,u).toString());expect(status==403&&SourceManager.changes==baseline,"wrong signing key refused");
        request(Method.POST,leg+"switch",legitimate.toString());expect(status==403,"signature cannot upgrade legacy token");
        request(Method.POST,path+"switch",legitimate.toString());expect(status==200&&SourceManager.changes==baseline+1&&u.equals(SourceManager.lastSavedURL),"first new source automatically switches after device grant");
        request(Method.POST,path+"switch",legitimate.toString());expect(status==403&&SourceManager.changes==baseline+1,"one-use nonce rejects replay");
        n=nonce(token);JsonObject second=signed(key,token,n,u2);
        request(Method.POST,path+"switch",second.toString());expect(status==200&&SourceManager.changes==baseline+2&&u2.equals(SourceManager.lastSavedURL),"second unrelated source automatically switches, no local per-source approval");
        n=nonce(token);String invalid="file:///private/example";
        request(Method.POST,path+"switch",signed(key,token,n,invalid).toString());expect(status==400&&SourceManager.changes==baseline+2,"signed request cannot bypass URL checks");
        JsonObject expiring=signed(key,token,n,u);
        java.lang.reflect.Field clock=android.os.SystemClock.class.getField("offset");
        long old=clock.getLong(null);clock.setLong(null,old+60001);
        request(Method.POST,path+"switch",expiring.toString());expect(status==403&&SourceManager.changes==baseline+2,"signed challenge expires");
        // Explicit reload is a separate signed domain, current source only, never an automatic switch.
        String current=VodConfig.getUrl(),reloadNonce=nonce(token);int beforeReload=SourceManager.reloads;
        JsonObject reload=signed(key,token,reloadNonce,current);
        request(Method.POST,path+"reload",reload.toString());expect(status==403&&SourceManager.reloads==beforeReload,"switch signature cannot authorize fresh reload");
        reload.addProperty("signature",sign(key,"LumiBridge-reload-v2\n"+LumiTrust.enc(LumiTrust.hash(token))+"\n"+reloadNonce+"\n"+LumiTrust.enc(LumiTrust.hash(current))));
        request(Method.POST,path+"switch",reload.toString());expect(status==403&&SourceManager.reloads==beforeReload,"reload signature cannot authorize switch");
        request(Method.POST,path+"reload",reload.toString());expect(status==200&&SourceManager.reloads==beforeReload+1&&current.equals(SourceManager.lastSavedURL),"manual fresh reload invokes actual official reload path");
        request(Method.POST,path+"reload",reload.toString());expect(status==403&&SourceManager.reloads==beforeReload+1,"reload replay refused");
        request(Method.POST,path+"reload",signed(key,token,nonce(token),u2).toString());expect(status==409&&SourceManager.reloads==beforeReload+1,"fresh reload cannot switch configuration");
        String failNonce=nonce(token);JsonObject failing=signed(key,token,failNonce,current);
        failing.addProperty("signature",sign(key,"LumiBridge-reload-v2\n"+LumiTrust.enc(LumiTrust.hash(token))+"\n"+failNonce+"\n"+LumiTrust.enc(LumiTrust.hash(current))));
        SourceManager.failReload=true;
        try{request(Method.POST,path+"reload",failing.toString());expect(status==409&&current.equals(VodConfig.getUrl())&&LumiTrust.auth(token),"failed reload preserves existing active source and pairing");}
        finally{SourceManager.failReload=false;}
        protectedGroups(token);
        dynamicLive(token,legacyToken);
        JsonObject signedBeforeRevoke=signed(key,token,nonce(token),u);
        LumiTrust.revoke(id);
        request(Method.POST,path+"switch",signedBeforeRevoke.toString());expect(status==404&&SourceManager.changes==baseline+3,"revocation denies issued challenge");
        expect(!LumiTrust.auth(token)&&!LumiTrust.grantLocal(id,pk),"revocation removes permission");
        LumiTrust.refresh();req=pairing(key,LumiTrust.display(),name);
        pairing=request(Method.POST,"/lumi/pair",req.toString());String pendingToken=pairing.get("token").getAsString();
        String pendingId=LumiTrust.enc(LumiTrust.hash(pendingToken));
        LumiTrust.refresh(); // Refreshing a PIN does not retarget the pending local approval.
        expect("pending".equals(LumiTrust.grant(pendingToken)),"new PIN leaves pending identity intact");
        clock.setLong(null,old+660002);
        request(Method.GET,"/lumi/"+pendingToken+"/status","");expect(status==404&&!LumiTrust.grantLocal(pendingId,pk),"expired pending cannot be confirmed or downgraded to legacy");
        // Test-only simulated process restart while awaiting local approval.
        LumiTrust.refresh();pairing=request(Method.POST,"/lumi/pair",pairing(key,LumiTrust.display(),name).toString());
        String unfinished=pairing.get("token").getAsString();
        java.lang.reflect.Field map=LumiTrust.class.getDeclaredField("pending");map.setAccessible(true);((Map<?,?>)map.get(null)).clear();
        expect(!LumiTrust.auth(unfinished),"unfinished pairing cannot survive restart as legacy");
        clock.setLong(null,old);
    }
    private static JsonElement liveJson(String raw){return new JsonParser().parse(raw);}
    private JsonArray protectedFixture(String raw)throws Exception{
        com.fongmi.android.tv.api.config.LiveConfig.fixtureLives=Collections.singletonList(Live.objectFrom(liveJson(raw),"fixture.jar"));
        return LumiSources.lives(com.fongmi.android.tv.api.config.LiveConfig.get());
    }
    private void protectedGroups(String token)throws Exception{
        String path="/lumi/"+token+"/";
        JsonObject caps=request(Method.GET,path+"config","").getAsJsonObject("bridgeCapabilities");
        expect(caps.get("version").getAsInt()==28&&caps.get("protectedGroupFiltering").isJsonPrimitive()&&caps.get("protectedGroupFiltering").getAsBoolean(),"authenticated 28 preserves explicit effective protectedGroupFiltering");
        expect(!LumiLiveBridge.rawRestricted(liveJson("{}"),false)&&!LumiLiveBridge.rawRestricted(liveJson("{\"hidden\":false,\"pass\":\"\"}"),false),"explicit public raw group and absent flags");
        for(String raw:Arrays.asList("{\"hidden\":true}","{\"hidden\":0}","{\"hidden\":\"false\"}","{\"hidden\":null}","{\"hidden\":[]}","{\"pass\":0}","{\"pass\":false}","{\"pass\":null}","{\"pass\":{}}","{\"pass\":\"private-password\"}","null","[]"))
            expect(LumiLiveBridge.rawRestricted(liveJson(raw),false),"malformed/nonempty raw hidden/pass fails closed");
        expect(!LumiLiveBridge.rawInline(liveJson("{\"groups\":[]}"))&&LumiLiveBridge.rawInline(liveJson("{\"groups\":null}"))&&LumiLiveBridge.rawInline(liveJson("{\"groups\":[null]}")),"actual inline declaration distinct from legitimate empty placeholder");
        Group misplaced=new Group(false);LumiLiveBridge.retainRawGroups(liveJson("[]"),Collections.singletonList(misplaced));expect(misplaced.lumiRemoteRestricted(),"raw-to-model mismatch never grants public groups");
        String open="{\"name\":\"public\",\"hidden\":false,\"pass\":\"\",\"channel\":[{}]}";
        String hidden="{\"name\":\"private-hidden-label\",\"hidden\":true,\"channel\":[{}]}";
        String locked="{\"name\":\"private-pass-label\",\"pass\":\"private-password\",\"channel\":[{}]}";
        String fallback="https://fixture.invalid/fallback";
        try{
            String prefix="{\"name\":\"inline\",\"url\":\""+fallback+"\",\"groups\":";
            expect(protectedFixture(prefix+"["+hidden+"]}").size()==0,"all raw hidden groups cannot export fallback URL");
            expect(protectedFixture(prefix+"["+locked+"]}").size()==0,"all password groups cannot export fallback URL");
            expect(protectedFixture(prefix+"[null]}").size()==0&&protectedFixture(prefix+"null}").size()==0&&protectedFixture(prefix+"{}}").size()==0,"null/malformed array cannot export fallback URL");
            expect(protectedFixture(prefix+"[1]}").size()==0,"non-object raw group cannot export fallback URL");
            JsonArray mixed=protectedFixture(prefix+"["+hidden+","+open+","+locked+"]}");
            JsonObject m=mixed.get(0).getAsJsonObject();
            expect(mixed.size()==1&&m.getAsJsonArray("groups").size()==1&&!m.has("url")&&!m.has("bridgeLiveId")&&!m.toString().contains("private-")&&!m.toString().contains(fallback),"mixed groups export only genuinely public entries and no raw fallback/password");
            JsonObject allPublic=protectedFixture(prefix+"["+open+"]}").get(0).getAsJsonObject();
            expect(allPublic.getAsJsonArray("groups").size()==1&&!allPublic.has("url"),"ordinary public inline group remains playable through its channel");
            JsonObject urlOnly=protectedFixture("{\"name\":\"direct\",\"url\":\""+fallback+"\"}").get(0).getAsJsonObject();
            expect(fallback.equals(urlOnly.get("url").getAsString())&&!urlOnly.has("groups"),"pure legitimate direct URL preserved exactly");
            expect(fallback.equals(protectedFixture(prefix+"[]}").get(0).getAsJsonObject().get("url").getAsString()),"valid empty groups placeholder remains a pure direct source");
            expect(protectedFixture("{\"url\":\""+fallback+"\",\"channels\":[{\"hidden\":true}]}").size()==0&&protectedFixture("{\"url\":\""+fallback+"\",\"channel\":null}").size()==0,"non-native inline channel aliases cannot become unrestricted fallback URLs");
            expect(fallback.equals(protectedFixture("{\"url\":\""+fallback+"\",\"channels\":[]}").get(0).getAsJsonObject().get("url").getAsString()),"valid empty direct channel placeholder retains legitimate URL");
            expect(protectedFixture("{\"url\":\""+fallback+"\",\"hidden\":true}").size()==0&&protectedFixture("{\"url\":\""+fallback+"\",\"pass\":true}").size()==0,"raw hidden source or native pass override cannot expose direct URL");
            String dynamic="{\"api\":\"csp_fixture\",\"url\":\""+fallback+"\",\"groups\":";
            expect(protectedFixture(dynamic+"["+hidden+"]}").size()==0,"all-hidden inline dynamic source not advertised as alias");
            Live blocked=com.fongmi.android.tv.api.config.LiveConfig.fixtureLives.get(0);String source=LumiTrust.enc(LumiTrust.hash(VodConfig.getUrl())),id=LumiLiveBridge.id(source,0,blocked);
            try{LumiLiveBridge.declared(source,id);throw new AssertionError("forged hidden dynamic alias accepted");}catch(IOException denied){expect("live_scope_changed".equals(LumiSources.pluginError(denied)),"guessed alias for hidden declaration is rejected");}
            JsonObject dynamicMixed=protectedFixture(dynamic+"["+locked+","+open+"]}").get(0).getAsJsonObject();
            expect(dynamicMixed.getAsJsonArray("groups").size()==1&&!dynamicMixed.has("bridgeLiveId")&&!dynamicMixed.has("url"),"mixed inline plugin exports only public embedded group, never dynamic fallback");
            JsonObject dynamicOnly=protectedFixture("{\"api\":\"csp_fixture\",\"url\":\""+fallback+"\"}").get(0).getAsJsonObject();
            expect(dynamicOnly.get("bridgeDynamic").getAsBoolean()&&dynamicOnly.has("bridgeLiveId")&&dynamicOnly.get("url").getAsString().startsWith("./s-live-v2-"),"legitimate on-demand dynamic source without inline groups preserved");
        }finally{com.fongmi.android.tv.api.config.LiveConfig.fixtureLives=null;}
    }
    private void dynamicLive(String token,String legacy)throws Exception{
        java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        try{
            try{LumiLiveBridge.boundedWork(()->{entered.countDown();for(;;)try{release.await();break;}catch(InterruptedException ignored){}return "fixture";},500,"fixture-ignores-interrupt");throw new AssertionError("live timeout ignored");}
            catch(IOException timeout){expect("live_load_timeout".equals(LumiSources.pluginError(timeout))&&entered.getCount()==0&&LumiLiveBridge.pending(),"live timeout returns but still gates source mutation while actual worker holds plugin");}
            try{LumiLiveBridge.boundedWork(()->"should-not-enter",100,"fixture-busy");throw new AssertionError("second live call");}
            catch(IOException busy){expect("busy".equals(LumiSources.pluginError(busy)),"timed-out actual worker prevents overlapping plugin operation");}
        }finally{release.countDown();}
        long stop=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
        while(LumiLiveBridge.pending()&&System.nanoTime()<stop)Thread.sleep(5);
        expect(!LumiLiveBridge.pending(),"live worker gate clears only after actual exit");
        String path="/lumi/"+token+"/";String priorHash=com.fongmi.android.tv.api.loader.BaseLoader.hash;
        com.fongmi.android.tv.api.config.LiveConfig.override="https://unrelated.invalid/other";
        expect(request(Method.GET,path+"config","").getAsJsonArray("lives").size()==0,"independent Android live configuration never exported in another subscription");
        com.fongmi.android.tv.api.config.LiveConfig.override=null;com.fongmi.android.tv.api.config.LiveConfig.dynamic=true;
        try{
            com.fongmi.android.tv.api.loader.BaseLoader.hash=null;
            JsonObject cfg=request(Method.GET,path+"config","");String source=cfg.get("sourceId").getAsString();
            JsonObject row=cfg.getAsJsonArray("lives").get(1).getAsJsonObject();String id=row.get("bridgeLiveId").getAsString();
            String route=path+row.get("url").getAsString().substring(2);
            expect(row.get("bridgeDynamic").getAsBoolean()&&!row.get("bridgeLiveAvailable").getAsBoolean()&&id.matches("[A-Za-z0-9_-]{43}")&&!row.toString().contains("private-fixture-ext")&&!row.toString().contains("fixture.jar")&&!row.toString().contains("live-input"),"dynamic manifest contains only scoped alias/capability, not plugin declarations");
            request(Method.GET,route,"");expect(status==409&&com.github.catvod.crawler.Spider.lastLive==null,"unloaded plugin never downloaded or invoked");
            com.fongmi.android.tv.api.loader.BaseLoader.hash=String.join("",Collections.nCopies(64,"a"));
            request(Method.GET,"/lumi/"+legacy+"/"+route.substring(path.length()),"");expect(status==403,"legacy paired bearer lacks explicit dynamic-live control grant");
            params.clear();params.put("source","mismatch");request(Method.GET,route,"");expect(status==409,"wrong source cannot invoke dynamic live");
            params.clear();JsonObject result=request(Method.GET,route,"");
            JsonArray groups=result.getAsJsonArray("groups");
            expect(status==200&&groups.size()==1&&groups.get(0).getAsJsonObject().getAsJsonArray("channels").size()==3&&"https://fixture.invalid/live-input".equals(com.github.catvod.crawler.Spider.lastLive),"explicit loaded plugin official live text parsing; protected/favorite groups omitted");
            JsonArray channels=groups.get(0).getAsJsonObject().getAsJsonArray("channels");
            JsonObject normal=channels.get(0).getAsJsonObject(),drm=channels.get(1).getAsJsonObject(),interaction=channels.get(2).getAsJsonObject();
            expect(normal.get("bridgeLineCount").getAsInt()==2&&normal.getAsJsonArray("bridgeLines").size()==2&&normal.getAsJsonArray("urls").size()==1,"actual line indexes and no unscoped loopback playlist URL");
            expect(drm.get("drmRequired").getAsBoolean()&&drm.getAsJsonArray("urls").size()==0&&interaction.get("interactiveRequired").getAsBoolean(),"protected media and interactive scripts not exported as playable URL");
            params.put("channel",normal.get("bridgeChannelId").getAsString());params.put("line","0");
            JsonObject line0=request(Method.GET,route,"");
            expect(status==200&&line0.get("url").getAsString().equals("https://media.invalid/live0.m3u8")&&com.fongmi.android.tv.api.LiveApi.lastLine==0,"actual official Channel selected index and Source.fetch route");
            params.put("line","1");JsonObject line1=request(Method.GET,route,"");
            expect(status==200&&line1.get("url").getAsString().equals("http://"+host+"/proxy?file=scoped-live")&&com.fongmi.android.tv.api.LiveApi.lastLine==1,"selected official loopback line rewritten as authorized source-bound media grant");
            String oldQuery=rawQuery;rawQuery="file=scoped-live";
            try{
                expect(LumiSources.upstreamAllowed(session(Method.GET,""),"/proxy")&&LumiSources.boundLiveProxy()!=null,"local proxy context bound to exact dynamic source");
                LumiLiveBridge.ProxyBinding binding=LumiSources.boundLiveProxy();Map<String,String> merged=new HashMap<>();merged.put("do","fixture");
                Map<String,String> injected=new HashMap<>();injected.put("do","wrong");injected.put("Range","bytes=0-9");binding.mediaHeaders(merged,injected);
                expect("fixture".equals(merged.get("do"))&&"bytes=0-9".equals(merged.get("Range")),"bound proxy only accepts media header whitelist and no query override");
                expect("fixture-live-proxy".equals(binding.proxy(merged)[0])&&"fixture.jar".equals(com.fongmi.android.tv.api.loader.BaseLoader.lastJar),"exact static/dynamic live package route rather than global recent");
                LumiSources.clearProxyContext();expect(LumiSources.boundLiveProxy()==null,"request-local proxy context cleared");
                rawQuery="file=other";expect(!LumiSources.upstreamAllowed(session(Method.GET,""),"/proxy"),"unissued live proxy query denied");
            }finally{rawQuery=oldQuery;LumiSources.clearProxyContext();}
            params.put("channel",drm.get("bridgeChannelId").getAsString());params.put("line","0");request(Method.GET,route,"");
            expect(status==409&&com.fongmi.android.tv.api.LiveApi.lastLine==1,"DRM refused before actual extractor");
            params.put("channel",interaction.get("bridgeChannelId").getAsString());request(Method.GET,route,"");expect(status==409,"interactive live requires Android user operation");
            params.put("channel",normal.get("bridgeChannelId").getAsString());params.put("line","2");request(Method.GET,route,"");expect(status==409,"unknown live line refused");
            params.clear();
            com.github.catvod.crawler.Spider.payload="[{\"name\":\"private-hidden-fixture\",\"hidden\":true,\"channel\":[{}]}]";
            JsonObject hiddenResult=request(Method.GET,route,"");
            expect(status==409&&!hiddenResult.has("groups")&&!hiddenResult.toString().contains("private-hidden-fixture"),"all raw hidden dynamic JSON groups fail closed without manifest");
            String priorQuery=rawQuery;rawQuery="file=scoped-live";
            try{expect(!LumiSources.upstreamAllowed(session(Method.GET,""),"/proxy"),"failed protected refresh revokes old exact proxy grant");}finally{rawQuery=priorQuery;LumiSources.clearProxyContext();}
            params.put("channel",normal.get("bridgeChannelId").getAsString());params.put("line","0");
            request(Method.GET,route,"");expect(status==409,"failed protected refresh invalidates old channel IDs");
            params.clear();com.github.catvod.crawler.Spider.payload="[{\"name\":\"public-fixture\",\"hidden\":false,\"channel\":[{}]},{\"name\":\"private-fixture\",\"pass\":\"password-fixture\",\"channel\":[{}]},{\"name\":\"hidden-bool-fixture\",\"hidden\":true,\"channel\":[{}]}]";
            JsonObject filtered=request(Method.GET,route,"");
            expect(status==200&&filtered.getAsJsonArray("groups").size()==1&&!filtered.toString().contains("private-fixture")&&!filtered.toString().contains("password-fixture")&&!filtered.toString().contains("hidden-bool-fixture"),"mixed dynamic JSON uses the same raw pass/hidden policy");
            params.put("line","0");params.put("channel",normal.get("bridgeChannelId").getAsString());LumiSources.clearGrants();request(Method.GET,route,"");expect(status==409,"stale snapshot cannot play after source/grant reset");
        }finally{params.clear();com.github.catvod.crawler.Spider.payload="# synthetic";com.fongmi.android.tv.api.config.LiveConfig.override=null;com.fongmi.android.tv.api.config.LiveConfig.dynamic=false;com.fongmi.android.tv.api.loader.BaseLoader.hash=priorHash;LumiSources.clearGrants();}
    }
    private void transportEvidence()throws Exception{
        // Public synthetic certificate generated offline. No network and no corresponding private key in the package.
        String der="MIIDFTCCAf2gAwIBAgIUBX3ZVL3vRDFZ2wZa9kvf6HdHEPwwDQYJKoZIhvcNAQELBQAwGjEYMBYGA1UEAwwPZml4dHVyZS5pbnZhbGlkMB4XDTI2MTIzMTA3MDQwMFoXDTI3MTIzMTA3MDQwMFowGjEYMBYGA1UEAwwPZml4dHVyZS5pbnZhbGlkMIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAvDAy87pesXWq+rgQpWDvDE5Pawpey3n3wFxCdX7B/VvSrCBu9xPxhifmGatKJt0EWX8Kr210tK2dB0twi2wIQBKs5rjXwO5yyfApO/EqOUVQqKbuGz0qk0IofecGYmrGYVAWQKWjbK5f5nlam08tVU79Xiqlmf4+Qd6uZ8KynZOll3F2VsXJ0rS+mtSNpBaSW5pJmyziDX5wEfe+wIwQdWQPjbfNa83hYPb1snBAAEfKjsveneT5fg5LgRI1O6UPC+yEigpK6v55OIeFtJws9sXhCFJI3GqWQDn1A3N7I25edCDmt94zl/PP6sTYGIF4BTqUBlZ/j05xRcKBnCL8VwIDAQABo1MwUTAdBgNVHQ4EFgQUhkRXTt0I0jzBx038CN96pch0ucswHwYDVR0jBBgwFoAUhkRXTt0I0jzBx038CN96pch0ucswDwYDVR0TAQH/BAUwAwEB/zANBgkqhkiG9w0BAQsFAAOCAQEAOgmQigJ7qiekyPKWwz4WPgMHUqT4E3zLAP2sUGtQIM1ZsQaA2Hv01SDjo0M+aQPNcwQ+I7bbdRcQJRrKmt43q7bqBewBdsaFjYtbQw0cnykGi7elFUhCPd37cFPNVCDb5v0cRaqxVqwom+KrPcBxcHRYyLVOR957vvJO/YKoOvVHDrF7CK7e6ry5HnUyaTzs19AZglElZe/mYfIXE8CNNc6WZ/R9lp5noNZNLJLMEvc34/tu1PMS39PKeTJ44pSGS6rehIy34GoolkBBdTy50FwdtCVGRgaGWb2MzyBWnHYDVkUELFG+wo9kg/r2ZZXLZD/Abf0Naz/e9UnsheFHFw==";
        java.security.cert.CertificateFactory factory=java.security.cert.CertificateFactory.getInstance("X.509");
        java.security.cert.Certificate cert=factory.generateCertificate(new ByteArrayInputStream(java.util.Base64.getDecoder().decode(der)));
        java.security.cert.CertPath cp=factory.generateCertPath(Collections.singletonList(cert));
        String sensitive="https://secret.example/api/token?Cookie=private";
        java.security.cert.CertPathValidatorException path=new java.security.cert.CertPathValidatorException(sensitive,null,cp,0,java.security.cert.PKIXReason.NO_TRUST_ANCHOR);
        javax.net.ssl.SSLHandshakeException failed=new javax.net.ssl.SSLHandshakeException(sensitive);failed.initCause(path);
        Class<?> ev=com.github.catvod.net.LumiTransportEvidence.class;
        java.lang.reflect.Method route=ev.getDeclaredMethod("route",IOException.class,java.net.Proxy.class);route.setAccessible(true);
        java.lang.reflect.Method hop=ev.getDeclaredMethod("hop",IOException.class,String.class,int.class,java.net.Proxy.class);hop.setAccessible(true);
        route.invoke(null,failed,new java.net.Proxy(java.net.Proxy.Type.HTTP,java.net.InetSocketAddress.createUnresolved("proxy-private.invalid",8080)));
        hop.invoke(null,failed,"actual-redirect.invalid",443,null);
        LumiDiagnostics.Problem p=LumiDiagnostics.failure(new IllegalStateException("源插件校验信息获取失败",failed));
        JsonObject t=p.tls;
        expect(t.get("stage").getAsString().equals("jar_checksum")&&t.get("reason").getAsString().equals("NO_TRUST_ANCHOR"),"actual typed reason and checksum stage");
        expect(t.get("hostDigest").getAsString().equals(LumiSignatures.hex(LumiTrust.hash("actual-redirect.invalid")))&&t.get("port").getAsInt()==443&&t.get("proxy").getAsString().equals("http"),"redirect-hop and actual proxy type evidence");
        expect(t.get("certIndex").getAsInt()==0&&t.get("chainLength").getAsInt()==1&&t.getAsJsonArray("certs").size()==1,"reported actual certificate path count");
        JsonObject one=t.getAsJsonArray("certs").get(0).getAsJsonObject();
        expect(one.get("sha256").getAsString().equals("82b21da8b284f958e90bd0fccaa62714f15e9b802750b22fcd5242dee7d8b6ba")
                &&one.get("notAfter").getAsLong()>one.get("notBefore").getAsLong(),"certificate fingerprint and validity");
        expect(t.has("deviceTime")&&t.get("api").getAsInt()==30&&!t.toString().contains("actual-redirect")&&!t.toString().contains("proxy-private")&&!t.toString().contains("secret")&&!t.toString().contains("fixture.invalid"),"privacy and device clock context");
        javax.net.ssl.SSLHandshakeException malformed=new javax.net.ssl.SSLHandshakeException(sensitive);
        hop.invoke(null,malformed,sensitive,443,null);
        expect(!LumiDiagnostics.failure(malformed).tls.has("hostDigest")&&!LumiDiagnostics.failure(malformed).tls.has("chainLength"),"malformed host and unavailable chain omitted");
    }
    private void diagnosticJournal(String token,String site)throws Exception{
        String route="/lumi/"+token+"/";String sensitive="https://private.invalid/secret?Cookie=secret";
        JsonObject old=request(Method.GET,route+"status","");
        expect(old.getAsJsonArray("diagnosticJournal").size()>0,"authenticated journal accessible before later failures");
        LumiTrust.refresh();String other=pair(LumiTrust.display());
        JsonObject otherStatus=request(Method.GET,"/lumi/"+other+"/status","");
        expect(otherStatus.getAsJsonArray("diagnosticJournal").size()==0&&!otherStatus.has("tlsDiagnostic"),"journal is not shared across paired devices");
        params.clear();params.put("t","plugin-tls");
        JsonObject failure=request(Method.GET,site,"");
        expect(status==500&&failure.getAsJsonObject("tlsDiagnostic").get("stage").getAsString().equals("plugin"),"site failure returns TLS metadata");
        JsonObject mine=request(Method.GET,route+"status","");
        expect(mine.has("tlsDiagnostic")&&mine.get("lastSiteFailure").getAsString().startsWith("plugin_tls"),"owner status includes last site TLS");
        otherStatus=request(Method.GET,"/lumi/"+other+"/status","");
        expect(otherStatus.get("lastSiteFailure").getAsString().isEmpty()&&!otherStatus.has("tlsDiagnostic"),"site diagnostic isolated by paired device");
        try(LumiTrace.Scope scope=LumiTrace.request(token,sensitive)){LumiTrace.error(sensitive);LumiTrace.failure(new IllegalStateException(sensitive));}
        for(int i=0;i<40;i++)request(Method.GET,site,"");
        JsonArray journal=request(Method.GET,route+"status","").getAsJsonArray("diagnosticJournal");
        String json=journal.toString();expect(journal.size()<=64&&json.getBytes(StandardCharsets.UTF_8).length<=24576,"bounded diagnostic ring and payload");
        expect(!json.contains(token)&&!json.contains(sensitive)&&!json.contains("private")&&!json.contains("Cookie")&&!json.contains("secret"),"journal schema never exports raw exception messages/credentials");
        boolean correlated=false;String previous=null;for(JsonElement item:journal){
            JsonObject row=item.getAsJsonObject();String id=row.get("id").getAsString();
            expect(id.matches("[0-9a-f]{16}")&&row.has("at"),"non-secret correlation id and timestamp");
            if(id.equals(previous)&&row.get("event").getAsString().equals("failure"))correlated=true;
            previous=id;
        }
        expect(correlated,"request start and failure retain correlation");
        LumiTrust.revoke(LumiTrust.enc(LumiTrust.hash(other)));
        expect(LumiTrace.journal(other).size()==0,"revoked journal discarded");
        params.clear();
    }
    private static IOException cdnTls(String host,int port)throws Exception{
        javax.net.ssl.SSLHandshakeException error=new javax.net.ssl.SSLHandshakeException("fixture only");
        java.lang.reflect.Method hop=com.github.catvod.net.LumiTransportEvidence.class.getDeclaredMethod("hop",IOException.class,String.class,int.class,java.net.Proxy.class);
        hop.setAccessible(true);hop.invoke(null,error,host,port,java.net.Proxy.NO_PROXY);return error;
    }
    private static String hash(String algorithm,byte[] data)throws Exception{return LumiSignatures.hex(java.security.MessageDigest.getInstance(algorithm).digest(data));}
    private static String blobSHA(byte[] data)throws Exception{
        java.security.MessageDigest sha=java.security.MessageDigest.getInstance("SHA-1");sha.update(("blob "+data.length+"\0").getBytes(StandardCharsets.US_ASCII));return LumiSignatures.hex(sha.digest(data));
    }
    private static JsonObject metadata(String path,byte[] data)throws Exception{
        JsonObject j=new JsonObject();j.addProperty("type","file");j.addProperty("path",path);j.addProperty("size",data.length);
        j.addProperty("sha",blobSHA(data));j.addProperty("encoding","base64");j.addProperty("content",java.util.Base64.getEncoder().encodeToString(data));
        j.addProperty("download_url","https://must-not-follow.invalid/private?token=fixture");return j;
    }
    private static LumiGiteeFallback.Reply api(JsonObject j){return new LumiGiteeFallback.Reply(200,j.toString().getBytes(StandardCharsets.UTF_8));}
    private void officialGitee()throws Exception{
        String source="https://subscription.invalid/config",raw="https://gitee.com/fixture/project/raw/main/dir/%E6%B5%8B%E8%AF%95.jar",path="dir/测试.jar";
        byte[] data;
        // Synthetic ZIP marker; not executable, never used by a real plugin loader.
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(buffer)){
            zip.putNextEntry(new java.util.zip.ZipEntry("classes.dex"));zip.write("synthetic fixture marker".getBytes(StandardCharsets.UTF_8));zip.closeEntry();
        }data=buffer.toByteArray();
        String expected=hash("MD5",data),sha=blobSHA(data);
        LumiDiagnostics.began(VodConfig.get(),raw+";md5;"+expected);
        expect(VodConfig.getUrl().equals(LumiDiagnostics.giteePublisher(raw,expected)),"only active selected subscription primary declaration bound");
        expect(LumiDiagnostics.giteePublisher(raw+"x",expected)==null&&LumiDiagnostics.giteePublisher(raw,"00000000000000000000000000000000")==null,"other site or changed expected digest not bound");
        String priorSource=VodConfig.url;VodConfig.url="https://another.invalid/config";
        expect(LumiDiagnostics.giteePublisher(raw,expected)==null,"stale subscription metadata cannot authorize fallback");VodConfig.url=priorSource;
        IOException tls=cdnTls("raw.giteeusercontent.com",443);
        java.nio.file.Path target=java.nio.file.Files.createTempFile("fixture-gitee-",".tmp");
        File file=target.toFile();
        final int[] hits={0};
        LumiGiteeFallback.Transport direct=(uri,limit,time)->{
            hits[0]++;expect(uri.toASCIIString().equals("https://gitee.com/api/v5/repos/fixture/project/contents/dir/%E6%B5%8B%E8%AF%95.jar?ref=main"),"only exact official contents request");
            expect(limit>0&&limit<12*1024*1024&&time>0&&time<=15000,"bounded API body and timeout budget");
            try{return api(metadata(path,data));}catch(Exception e){throw new IOException(e);}
        };
        try{
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,direct)==LumiGiteeFallback.Result.OK
                &&Arrays.equals(java.nio.file.Files.readAllBytes(target),data)&&hits[0]==1,"same public file recovered with declared checksum");
            int first=hits[0];
            for(String invalid:new String[]{"http://gitee.com/fixture/project/raw/main/dir/x.jar","https://other.invalid/fixture/project/raw/main/dir/x.jar","https://gitee.com.evil.invalid/fixture/project/raw/main/dir/x.jar","https://user:secret@gitee.com/fixture/project/raw/main/dir/x.jar","https://gitee.com:444/fixture/project/raw/main/dir/x.jar","https://gitee.com/fixture/project/raw/main/dir/x.jar?token=fixture","https://gitee.com/fixture/project/raw/main/dir/x.jar#frag","https://gitee.com/fixture/project/raw/main%2Fbranch/x.jar","https://gitee.com/fixture/project/raw/main/../x.jar","https://gitee.com/fixture/project/raw/main/%2e%2e/x.jar","https://gitee.com/fixture/project/raw/main/dir%2Fhidden/x.jar","https://gitee.com/fixture/project/raw/main/%255c/x.jar","https://gitee.com/fixture/project/raw/main//x.jar","https://gitee.com/fixture/project/blob/main/x.jar"}){
                expect(LumiGiteeFallback.recover(source,invalid,expected,expected,tls,file,direct)==LumiGiteeFallback.Result.NOT_APPLICABLE,"invalid/mis-scoped raw path rejected before API");
            }
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,cdnTls("other.invalid",443),file,direct)==LumiGiteeFallback.Result.NOT_APPLICABLE,"wrong TLS hop no fallback");
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,cdnTls("raw.giteeusercontent.com",8443),file,direct)==LumiGiteeFallback.Result.NOT_APPLICABLE,"unexpected port no fallback");
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,new IOException("HTTP 403"),file,direct)==LumiGiteeFallback.Result.NOT_APPLICABLE,"HTTP access denial no fallback");
            expect(LumiGiteeFallback.recover(source,raw,"","",tls,file,direct)==LumiGiteeFallback.Result.NO_CHECKSUM,"no expected artifact digest no fallback");
            expect(LumiGiteeFallback.recover("http://subscription.invalid/config",raw,expected,expected,tls,file,direct)==LumiGiteeFallback.Result.NO_CHECKSUM,"cleartext publisher metadata insufficient");
            expect(LumiGiteeFallback.recover(source,raw,"http://checksum.invalid/fixture",expected,tls,file,direct)==LumiGiteeFallback.Result.NO_CHECKSUM,"cleartext checksum not accepted");
            expect(LumiGiteeFallback.recover(source,raw,"00000000000000000000000000000000",expected,tls,file,direct)==LumiGiteeFallback.Result.NO_CHECKSUM,"literal mismatch does not qualify");
            expect(hits[0]==first,"rejected plans never contact API");
            // Contents can omit content for larger objects; use exactly the official Blob SHA from same file.
            final List<String> calls=new ArrayList<>();
            LumiGiteeFallback.Transport split=(uri,limit,time)->{
                calls.add(uri.toASCIIString());
                try{JsonObject m=metadata(path,data);
                    if(calls.size()==1){m.remove("content");return api(m);}
                    m.remove("path");m.remove("type");return api(m);
                }catch(Exception e){throw new IOException(e);}
            };
            expect(LumiGiteeFallback.recover(source,raw,"https://checksum.invalid/verified",expected,tls,file,split)==LumiGiteeFallback.Result.OK&&calls.size()==2
                   &&calls.get(1).equals("https://gitee.com/api/v5/repos/fixture/project/git/blobs/"+sha),"official blob fallback anchored to same contents metadata");
            byte[] original="staged partial original".getBytes(StandardCharsets.UTF_8);java.nio.file.Files.write(target,original);
            JsonObject wrong=metadata(path,data);wrong.addProperty("path","another.jar");
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,(u,l,t)->api(wrong))==LumiGiteeFallback.Result.MISMATCH,"path mismatch fail closed");
            for(int status:new int[]{401,403,404,429,302,307,500}){
                LumiGiteeFallback.Result want=status==401||status==403||status==404||status==429?LumiGiteeFallback.Result.DENIED:LumiGiteeFallback.Result.HTTP;
                expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,(u,l,t)->new LumiGiteeFallback.Reply(status,new byte[0]))==want,"no access bypass or redirect follow");
            }
            JsonObject tamper=metadata(path,data);byte[] changed=data.clone();changed[0]^=1;tamper.addProperty("content",java.util.Base64.getEncoder().encodeToString(changed));tamper.addProperty("sha",blobSHA(changed));
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,(u,l,t)->api(tamper))==LumiGiteeFallback.Result.MISMATCH,"matching alternate blob hash alone cannot override publisher MD5");
            JsonObject invalidBlob=metadata(path,data);invalidBlob.addProperty("sha",blobSHA(changed));
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,(u,l,t)->api(invalidBlob))==LumiGiteeFallback.Result.MISMATCH,"expected MD5 alone cannot override official blob hash");
            JsonObject tooLarge=metadata(path,data);tooLarge.addProperty("size",LumiGiteeFallback.MAX_FILE+1);
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,(u,l,t)->api(tooLarge))==LumiGiteeFallback.Result.TOO_LARGE,"file size upper bound");
            JsonObject notFile=metadata(path,data);notFile.addProperty("type","symlink");
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,(u,l,t)->api(notFile))==LumiGiteeFallback.Result.MISMATCH,"symlink/directory rejected");
            String duplicate="{\"size\":1,"+metadata(path,data).toString().substring(1);
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,(u,l,t)->new LumiGiteeFallback.Reply(200,duplicate.getBytes(StandardCharsets.UTF_8)))==LumiGiteeFallback.Result.MALFORMED,"duplicate core metadata rejected");
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,(u,l,t)->{throw new LumiGiteeFallback.BoundExceeded();})==LumiGiteeFallback.Result.TOO_LARGE,"decoded HTTP response bound");
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,(u,l,t)->{throw new javax.net.ssl.SSLHandshakeException("fixture");})==LumiGiteeFallback.Result.TLS,"official API certificate failure not bypassed");
            expect(LumiGiteeFallback.recover(source,raw,expected,expected,tls,file,(u,l,t)->{throw new java.net.SocketTimeoutException("fixture");})==LumiGiteeFallback.Result.TIMEOUT,"official API timeout fails closed");
            expect(Arrays.equals(original,java.nio.file.Files.readAllBytes(target)),"every rejected fallback leaves original staged file untouched");
            LumiGiteeFallback.attach(tls,LumiGiteeFallback.Result.DENIED);
            JsonObject diagnostic=new JsonObject();LumiDiagnostics.failure(tls).addTo(diagnostic);
            expect(diagnostic.get("artifactFallback").getAsString().equals("gitee_api_denied"),"safe fallback outcome is visible on root TLS diagnosis");
        }finally{java.nio.file.Files.deleteIfExists(target);}
    }
    private static String fixedHex(String token,int n){return String.join("",Collections.nCopies(n,token));}
    private JsonObject pinRequest(KeyPair pair,String token,String nonce,String action,String sd,String dd,String commit,String blob,int size)throws Exception{
        JsonObject j=new JsonObject();j.addProperty("sourceDigest",sd);j.addProperty("declarationDigest",dd);
        j.addProperty("commit",commit);j.addProperty("blob",blob);j.addProperty("size",size);j.addProperty("nonce",nonce);
        j.addProperty("signature",sign(pair,"LumiBridge-pin-v1\n"+LumiTrust.enc(LumiTrust.hash(token))+"\n"+nonce+"\n"+action+"\n"+sd+"\n"+dd+"\n"+commit+"\n"+blob+"\n"+size));return j;
    }
    private void rejectedMeta(LumiGiteeFallback.Plan plan,Map<String,String> replies,String endpoint,String response,String message)throws Exception{
        Map<String,String> altered=new HashMap<>(replies);altered.put(endpoint,response);
        try{LumiGiteePins.resolve(plan,(uri,limit,time)->new LumiGiteeFallback.Reply(200,altered.getOrDefault(uri.getRawPath(),"{}").getBytes(StandardCharsets.UTF_8)));throw new AssertionError("accepted "+message);}
        catch(IOException expected){expect(true,message);}
    }
    private void fixedGitee(String legacy)throws Exception{
        String initial=VodConfig.url,source="https://fixtures.example/fixed-source?opaque=private-source-fixture";
        String raw="https://gitee.com/fixture/project/raw/main/dir/test.jar?unknown=private-raw-fixture";
        String base="/api/v5/repos/fixture/project",commit=fixedHex("1",40),tree=fixedHex("2",40),dir=fixedHex("3",40);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(bytes)){
            zip.putNextEntry(new java.util.zip.ZipEntry("classes.dex"));zip.write("not executable fixed fixture".getBytes(StandardCharsets.UTF_8));zip.closeEntry();
        }
        byte[] data=bytes.toByteArray();String blob=blobSHA(data);
        Map<String,String> replies=new HashMap<>();replies.put(base,"{\"private\":false}");
        replies.put(base+"/branches/main","{\"commit\":{\"sha\":\""+commit+"\",\"tree\":{\"sha\":\""+tree+"\"}}}");
        replies.put(base+"/commits/"+commit,"{\"sha\":\""+commit+"\",\"commit\":{\"tree\":{\"sha\":\""+tree+"\"}}}");
        replies.put(base+"/git/trees/"+tree,"{\"sha\":\""+tree+"\",\"truncated\":false,\"tree\":[{\"path\":\"dir\",\"mode\":\"040000\",\"type\":\"tree\",\"sha\":\""+dir+"\"}]}");
        replies.put(base+"/git/trees/"+dir,"{\"sha\":\""+dir+"\",\"truncated\":false,\"tree\":[{\"path\":\"test.jar\",\"mode\":\"100644\",\"type\":\"blob\",\"sha\":\""+blob+"\",\"size\":"+data.length+"}]}");
        List<String> visited=new ArrayList<>();
        LumiGiteeFallback.Transport fake=(uri,max,timeout)->{
            expect(uri.getHost().equals("gitee.com")&&"https".equals(uri.getScheme())&&uri.getRawQuery()==null&&max==2*1024*1024&&timeout>0&&timeout<=15000,"metadata only official bounded path without original query");
            String p=uri.getRawPath();visited.add(p);expect(replies.containsKey(p),"known metadata endpoint, no file body");
            return new LumiGiteeFallback.Reply(200,replies.get(p).getBytes(StandardCharsets.UTF_8));
        };
        LumiGiteeFallback.Plan plan=LumiGiteeFallback.plan(raw,true);
        expect(plan!=null&&LumiGiteeFallback.plan(raw)==null,"candidate deliberately not ordinary raw equivalent");
        LumiGiteePins.Manifest resolved=LumiGiteePins.resolve(plan,fake);
        expect(resolved.matches(commit,blob,data.length)&&visited.size()==4,"fixed public repo commit tree exact regular blob");
        String root=replies.get(base+"/git/trees/"+tree),leaf=replies.get(base+"/git/trees/"+dir);
        rejectedMeta(plan,replies,base,"{\"private\":true}","private repo never accepted");
        rejectedMeta(plan,replies,base,"{\"private\":true,\"private\":false}","duplicate metadata rejected");
        rejectedMeta(LumiGiteeFallback.plan(raw.replace("/main/","/"+commit+"/"),true),replies,base+"/commits/"+commit,replies.get(base+"/commits/"+commit).replace(commit,fixedHex("4",40)),"fixed commit mismatch");
        rejectedMeta(plan,replies,base+"/git/trees/"+tree,root.replace("false","true"),"truncated root tree rejected");
        rejectedMeta(plan,replies,base+"/git/trees/"+dir,leaf.replace("100644","120000"),"symlink not alternate executable");
        rejectedMeta(plan,replies,base+"/git/trees/"+dir,leaf.replace("\"size\":"+data.length,"\"size\":"+(LumiGiteeFallback.MAX_FILE+1)),"oversize regular blob not selectable");
        rejectedMeta(plan,replies,base+"/git/trees/"+dir,leaf.replace("\"test.jar\"","\"other.jar\""),"path must occur exactly");
        String duplicate=leaf.substring(0,leaf.length()-2)+","+leaf.substring(leaf.indexOf("[")+1,leaf.length()-2)+"]}";
        rejectedMeta(plan,replies,base+"/git/trees/"+dir,duplicate,"duplicate exact path refused");
        Map<String,String> rootByCommit=new HashMap<>(replies);rootByCommit.put(base+"/branches/main","{\"commit\":{\"sha\":\""+commit+"\"}}");
        rootByCommit.put(base+"/git/trees/"+commit,root.replace("040000","40000"));
        expect(LumiGiteePins.resolve(plan,(uri,max,time)->new LumiGiteeFallback.Reply(200,rootByCommit.get(uri.getRawPath()).getBytes(StandardCharsets.UTF_8))).matches(commit,blob,data.length),"official tree-by-fixed-commit response supported without moving ref");
        KeyPair key=keyPair(),other=keyPair();LumiTrust.refresh();
        String token=request(Method.POST,"/lumi/pair",pairing(key,LumiTrust.display(),"Fixed fixture TV").toString()).get("token").getAsString();
        String owner=LumiTrust.enc(LumiTrust.hash(token)),path="/lumi/"+token+"/";
        expect(LumiTrust.grantLocal(owner,rawPoint(key)),"fixture fixed owner one-time paired grant");
        VodConfig.url=source;
        IOException tls=cdnTls("raw.giteeusercontent.com",443);LumiGiteeFallback.attach(tls,LumiGiteeFallback.Result.NOT_APPLICABLE);
        expect(raw.equals(LumiDiagnostics.began(VodConfig.get(),raw)),"unapproved declaration stays raw");
        LumiDiagnostics.failed(VodConfig.get(),raw,tls);
        LumiGiteePins.Context current=LumiDiagnostics.currentPinContext();
        String sd=current.sourceDigest,dd=current.declarationDigest;
        JsonObject statusJson=request(Method.GET,path+"status","");
        expect("unselected".equals(statusJson.get("pinState").getAsString())&&statusJson.getAsJsonArray("artifactFallbackReasons").size()==2
            &&statusJson.get("pinSourceDigest").getAsString().equals(sd)&&statusJson.get("pinDeclarationDigest").getAsString().equals(dd),"both reasons in authenticated status");
        expect(!statusJson.toString().contains("private-raw-fixture")&&!statusJson.toString().contains("private-source-fixture"),"raw query/source not exposed");
        request(Method.POST,"/lumi/"+legacy+"/pinCandidate","{}");expect(status==403,"legacy cannot select new executable");
        String n=nonce(token);
        JsonObject valid=pinRequest(key,token,n,"candidate",sd,dd,"","",0);
        request(Method.POST,path+"pinCandidate",pinRequest(other,token,n,"candidate",sd,dd,"","",0).toString());expect(status==403,"wrong signing key denied");
        request(Method.POST,path+"pinApprove",valid.toString());expect(status==403,"candidate signature cannot approve");
        expect(owner.equals(LumiTrust.signedPin(token,n,"candidate",sd,dd,"","",0,valid.get("signature").getAsString())),"valid domain-separated candidate proof");
        expect(LumiTrust.signedPin(token,n,"candidate",sd,dd,"","",0,valid.get("signature").getAsString())==null,"candidate nonce one-use");
        request(Method.POST,path+"switch",signed(key,token,n,source).toString());expect(status==403,"nonce shared across actions cannot be reused as switch");
        expect(LumiGiteePins.candidate(current,owner,fake).matches(commit,blob,data.length),"metadata selection does not load blob");
        expect("candidate_ready".equals(request(Method.GET,path+"status","").get("pinState").getAsString()),"candidate available to matching identity");
        expect(raw.equals(LumiDiagnostics.began(VodConfig.get(),raw)),"candidate not approved cannot create virtual source");
        LumiDiagnostics.failed(VodConfig.get(),raw,tls);current=LumiDiagnostics.currentPinContext();
        String wrongBlob=fixedHex("7",40);
        request(Method.POST,path+"pinApprove",pinRequest(key,token,nonce(token),"approve",sd,dd,commit,wrongBlob,data.length).toString());expect(status==409,"explicit approved object must equal verified candidate");
        java.lang.reflect.Field clock=android.os.SystemClock.class.getField("offset");long old=clock.getLong(null);
        clock.setLong(null,old+300001);
        request(Method.POST,path+"pinApprove",pinRequest(key,token,nonce(token),"approve",sd,dd,commit,blob,data.length).toString());expect(status==409,"expired candidate refused");
        clock.setLong(null,old);
        expect(LumiGiteePins.candidate(current,owner,fake)!=null,"new candidate after expiry");
        String oldSource=VodConfig.url;VodConfig.url="https://fixtures.example/different";
        request(Method.POST,path+"pinApprove",pinRequest(key,token,nonce(token),"approve",sd,dd,commit,blob,data.length).toString());expect(status==409,"switched source cannot approve stale candidate");
        VodConfig.url=oldSource;
        expect(LumiGiteePins.candidate(current,owner,fake)!=null,"candidate tied to original full declaration");
        JsonObject approved=pinRequest(key,token,nonce(token),"approve",sd,dd,commit,blob,data.length);
        JsonObject grant=request(Method.POST,path+"pinApprove",approved.toString());
        expect(status==200&&"approved".equals(grant.get("pinState").getAsString())&&grant.get("pinBlob").getAsString().equals(blob),"one explicit fixed version approval, no load");
        expect(!LumiTrust.prefs().getAll().toString().contains("private-raw-fixture")&&!LumiTrust.prefs().getAll().toString().contains("private-source-fixture"),"pin stores digests and fixed object only");
        request(Method.POST,path+"pinApprove",approved.toString());expect(status==403,"approval cannot replay");
        Map<String,?> approvedBeforePause=LumiTrust.prefs().getAll();
        expect(LumiBridgePause.pauseLocal(true)&&LumiBridgePause.paused()&&"verification_required".equals(LumiBridgePause.reason()),"local verification pause persists");
        expect("granted".equals(LumiTrust.grant(token))&&LumiTrust.auth(token),"pause is not pairing revocation");
        String heldPinKey=null;for(String k:approvedBeforePause.keySet())if(k.startsWith("fixedPlugin.")){heldPinKey=k;break;}
        expect(heldPinKey!=null&&approvedBeforePause.get(heldPinKey).equals(LumiTrust.prefs().getAll().get(heldPinKey)),"fixed version approval retained during pause");
        expect(LumiBridgePause.resumeLocal()&&!LumiBridgePause.paused(),"only local resume clears gate");
        expect(approvedBeforePause.get(heldPinKey).equals(LumiTrust.prefs().getAll().get(heldPinKey)),"resume does not remove pin");
        String virtual=LumiDiagnostics.began(VodConfig.get(),raw);
        expect(LumiGiteePins.virtual(virtual)&&!virtual.contains(raw)&&!virtual.contains(blob),"distinct random loader namespace");
        LumiGiteePins.Binding binding=LumiGiteePins.active(virtual);expect(binding!=null&&LumiGiteePins.still(binding),"approved exact binding active");
        expect(virtual.equals(LumiDiagnostics.sharedLiveJar(raw)),"shared VOD/Live declaration uses the exact approved plugin");
        expect((raw+"-other").equals(LumiDiagnostics.sharedLiveJar(raw+"-other")),"different independent live declaration not rewritten");
        File target=File.createTempFile("fixture-fixed-",".jar");
        try{
            LumiGiteeFallback.Transport body=(uri,max,time)->{
                expect(uri.toASCIIString().equals("https://gitee.com"+base+"/git/blobs/"+blob)&&uri.getRawQuery()==null,"only approved immutable blob endpoint");
                try{return api(metadata("unused",data));}catch(Exception e){throw new IOException(e);}
            };
            expect(LumiGiteePins.fetch(binding,target,body)==LumiGiteeFallback.Result.OK&&LumiGiteePins.verified(binding,target),"approved fixed object bytes independently recomputed");
            byte[] corrupted=data.clone();corrupted[0]^=1;
            JsonObject wrong=metadata("unused",corrupted);wrong.addProperty("sha",blob);
            expect(LumiGiteePins.fetch(binding,target,(uri,m,t)->api(wrong))==LumiGiteeFallback.Result.MISMATCH
                &&Arrays.equals(java.nio.file.Files.readAllBytes(target.toPath()),data),"tamper does not overwrite cache");
            expect(LumiGiteePins.fetch(binding,target,(uri,m,t)->new LumiGiteeFallback.Reply(403,new byte[0]))==LumiGiteeFallback.Result.DENIED,"official access restrictions retained");
            expect(LumiGiteePins.fetch(binding,target,(uri,m,t)->new LumiGiteeFallback.Reply(302,new byte[0]))==LumiGiteeFallback.Result.HTTP,"no alternate redirect");
            java.nio.file.Files.write(target.toPath(),corrupted);expect(!LumiGiteePins.verified(binding,target),"cached byte mutation rejected");
            java.nio.file.Files.write(target.toPath(),data);
            com.fongmi.android.tv.api.loader.BaseLoader.hash=fixedHex("a",64);LumiGiteePins.loaded(binding);
            expect("used".equals(request(Method.GET,path+"status","").get("pinState").getAsString()),"used is distinct from merely approved");
            String changed=raw+"-changed";
            expect(changed.equals(LumiDiagnostics.began(VodConfig.get(),changed))&&!LumiGiteePins.permitted(virtual),"query changes revoke applicability and old virtual execution");
            expect(virtual.equals(LumiDiagnostics.began(VodConfig.get(),raw)),"same approved digest reuses pin, no renewed approval");
            request(Method.POST,path+"pinRevoke",pinRequest(other,token,nonce(token),"revoke",sd,dd,commit,blob,data.length).toString());expect(status==403,"wrong key cannot revoke grant");
            JsonObject revoked=request(Method.POST,path+"pinRevoke",pinRequest(key,token,nonce(token),"revoke",sd,dd,commit,blob,data.length).toString());
            expect(status==200&&"unselected".equals(revoked.get("pinState").getAsString())&&sd.equals(revoked.get("pinSourceDigest").getAsString()),"signed revoke returns exact scope");
            expect(!LumiGiteePins.permitted(virtual)&&!LumiGiteePins.verified(binding,target)
                &&LumiGiteePins.fetch(binding,target,(u,m,t)->{throw new AssertionError("revoked pin network");})==LumiGiteeFallback.Result.PIN_REQUIRED,"revoked object/cache cannot be reused");
            expect(raw.equals(LumiDiagnostics.began(VodConfig.get(),raw)),"revoke restores original request, no implicit fallback");
            expect(raw.equals(LumiDiagnostics.sharedLiveJar(raw)),"revoked pin not reused by shared live");
        }finally{
            target.delete();LumiTrust.revoke(owner);VodConfig.url=initial;LumiDiagnostics.began(VodConfig.get(),"");
        }
    }
    private void recoveryProcessContract()throws Exception{
        final String name="com.lumi.bridge.tv",pkg=name;int uid=12001,self=340;
        LumiRecoveryState.OwnProcess correct=new LumiRecoveryState.OwnProcess(410,uid,name,new String[]{pkg});
        List<LumiRecoveryState.OwnProcess> candidates=Arrays.asList(correct,
            new LumiRecoveryState.OwnProcess(411,uid,name+":recovery",new String[]{pkg}),
            new LumiRecoveryState.OwnProcess(412,uid+1,name,new String[]{pkg}),
            new LumiRecoveryState.OwnProcess(413,uid,"com.other",new String[]{"com.other"}),
            new LumiRecoveryState.OwnProcess(414,uid,name,new String[]{"com.other"}),
            new LumiRecoveryState.OwnProcess(self,uid,name,new String[]{pkg}),
            new LumiRecoveryState.OwnProcess(-1,uid,name,new String[]{pkg}));
        expect(LumiRecoveryState.candidate(candidates,uid,self,name,pkg)==410,"recovery accepts exact own UID, package, process name and distinct positive PID only");
        expect(LumiRecoveryState.candidate(candidates.subList(1,candidates.size()),uid,self,name,pkg)==-1,"foreign/recovery/invalid processes never selected");
        expect(LumiRecoveryState.candidate(Arrays.asList(correct,new LumiRecoveryState.OwnProcess(415,uid,name,new String[]{pkg})),uid,self,name,pkg)==-1,"ambiguous main process identity fails closed");
        expect(LumiRecoveryState.candidate(null,uid,self,name,pkg)==-1&&LumiRecoveryState.candidate(Collections.singletonList(correct),uid,self,name,"other.package")==-1,"missing or different OS process evidence fails closed");
        expect(LumiRecoveryState.isRecoveryName(name+":recovery",name)&&!LumiRecoveryState.isRecoveryName(name,name)&&!LumiRecoveryState.isRecoveryName(name+":recovery-fake",name),"only exact recovery process identity takes startup fast path");
        java.io.File temp=java.nio.file.Files.createTempDirectory("lumi-recovery-contract-").toFile();
        try{
            expect(!LumiRecoveryState.paused(temp),"fresh pause marker absent");
            expect(LumiRecoveryState.paused(null)&&!LumiRecoveryState.clear(null),"unavailable private directory fails closed");
            expect(LumiRecoveryState.writePause(temp,false)&&LumiRecoveryState.paused(temp)&&!LumiRecoveryState.verification(temp),"atomic manual marker on actual filesystem");
            expect(LumiRecoveryState.writePause(temp,true)&&LumiRecoveryState.verification(temp),"verification pause upgraded atomically");
            expect(LumiRecoveryState.writePause(temp,false)&&LumiRecoveryState.verification(temp),"existing verification pause not downgraded");
            expect(!LumiRecoveryState.writePause(LumiRecoveryState.marker(temp),true),"invalid directory fails before mutation");
            expect(LumiRecoveryState.clear(temp)&&!LumiRecoveryState.paused(temp),"only explicit marker clearance resumes");
            java.nio.file.Files.write(LumiRecoveryState.marker(temp).toPath(),"truncated".getBytes(StandardCharsets.UTF_8));
            expect(LumiRecoveryState.paused(temp)&&!LumiRecoveryState.verification(temp),"malformed pre-existing marker still pauses safely");
            expect(LumiRecoveryState.clear(temp),"clear corrupted marker only on intentional resume");
        } finally {
            LumiRecoveryState.clear(temp);temp.delete();
        }
        Map<String,?> prefs=new HashMap<>(LumiTrust.prefs().getAll());
        expect(LumiRecoveryState.writePause(true)&&LumiBridgePause.paused()&&"verification_required".equals(LumiBridgePause.reason()),"independent marker-only write activates main plugin gate");
        expect(prefs.equals(LumiTrust.prefs().getAll()),"recovery process marker does not modify pairing/approval/subscription/shared preferences");
        try{LumiBridgePause.requirePlugin();throw new AssertionError("marker-only gate escaped");}
        catch(IllegalStateException refused){expect(refused.getCause() instanceof IOException,"marker-only pause blocks official plugin entry");}
        expect(LumiBridgePause.resumeLocal()&&!LumiRecoveryState.paused()&&!LumiBridgePause.paused(),"only local resume clears durable marker and old prefs");
    }
    private void recoveryAndRotation(String legacy)throws Exception{
        expect(!LumiBridgePause.paused(),"recovery begins unpaused");
        KeyPair key=keyPair();LumiTrust.refresh();
        String token=request(Method.POST,"/lumi/pair",pairing(key,LumiTrust.display(),"Recovery fixture").toString()).get("token").getAsString();
        String owner=LumiTrust.enc(LumiTrust.hash(token)),path="/lumi/"+token+"/";
        expect(LumiTrust.grantLocal(owner,rawPoint(key)),"existing recovery device grant");
        String url="https://fixtures.invalid/authorized";
        JsonObject queued=signed(key,token,nonce(token),url);
        String oldURL=VodConfig.getUrl();Map<String,?> before=LumiTrust.prefs().getAll();int changes=SourceManager.changes,restores=VodConfig.restores;
        expect(LumiBridgePause.pauseLocal(true)&&LumiBridgePause.paused(),"safe local exit persists pause before process termination");
        java.lang.reflect.Field memory=LumiBridgePause.class.getDeclaredField("volatilePause");memory.setAccessible(true);memory.setBoolean(null,false);
        expect(LumiBridgePause.paused(),"restart does not clear persistent pause");
        expect(LumiTrust.auth(token)&&LumiTrust.auth(legacy)&&"granted".equals(LumiTrust.grant(token))&&oldURL.equals(VodConfig.getUrl()),"pause preserves old pairing and subscription");
        for(Map.Entry<String,?> entry:before.entrySet())if(!Arrays.asList("pluginsPaused","pluginsPausedForVerification").contains(entry.getKey()))expect(Objects.equals(entry.getValue(),LumiTrust.prefs().getAll().get(entry.getKey())),"pause does not clear prior private state");
        try{LumiBridgePause.requirePlugin();throw new AssertionError("paused plugin allowed");}catch(IllegalStateException blocked){expect(blocked.getCause() instanceof IOException,"upstream gate has safe typed refusal");}
        JsonObject st=request(Method.GET,path+"status","");
        expect(st.get("pluginPaused").getAsBoolean()&&!st.get("jarReady").getAsBoolean()&&"verification_required".equals(st.get("jarError").getAsString()),"paused status explicit verification failure never ready");
        request(Method.POST,path+"switch",queued.toString());expect(status==409&&SourceManager.changes==changes,"queued signed switch cannot resume");
        request(Method.POST,path+"switch",signed(key,token,nonce(token),url).toString());expect(status==409&&SourceManager.changes==changes,"new signed switch cannot resume");
        request(Method.GET,path+"s-"+LumiSources.label("fixture"),"");expect(status==409,"paused crawler route blocked");
        request(Method.POST,path+"pinCandidate","{}");expect(status==409,"paused fixed-plugin candidate cannot start");
        request(Method.POST,path+"pinApprove","{}");expect(status==409,"paused plugin approval cannot start");
        request(Method.POST,path+"resume","{}");expect(status==405||status==404,"no remote resume route");
        VodConfig.empty=true;LumiSources.restoreIfEmpty();expect(VodConfig.restores==restores,"paused restart skips automatic plugin warmup");VodConfig.empty=false;
        expect(LumiBridgePause.resumeLocal()&&!LumiBridgePause.paused()&&VodConfig.restores==restores&&SourceManager.changes==changes,"local resume does not trigger old source");
        request(Method.POST,path+"switch",queued.toString());expect(status==403,"pre-pause challenge invalidated");
        request(Method.POST,path+"switch",signed(key,token,nonce(token),url).toString());expect(status==200&&SourceManager.changes==changes+1,"fresh explicit signed sync after local resume");
        expect(!request(Method.GET,path+"status","").get("pluginPaused").getAsBoolean(),"status confirms actual local resume");
        expect(LumiBridgePause.pauseLocal(false)&&"plugin_paused".equals(LumiBridgePause.reason()),"manual pause not falsely labelled provider verification");
        expect(LumiBridgePause.resumeLocal(),"resume from manual pause");
        expect(LumiBridgeOrientation.requested("auto",false)==android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,"phone honors system rotation");
        expect(LumiBridgeOrientation.requested("auto",true)==android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,"TV default sensor landscape");
        expect(LumiBridgeOrientation.requested("landscape",false)==android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,"explicit landscape on phone");
        expect(LumiBridgeOrientation.requested("portrait",true)==android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,"explicit portrait available");
        int beforeOrientation=SourceManager.changes;
        expect(LumiBridgeOrientation.save("landscape")&&"landscape".equals(LumiBridgeOrientation.selected()),"landscape local preference persisted");
        expect(!LumiBridgeOrientation.save("invalid")&&"landscape".equals(LumiBridgeOrientation.selected()),"invalid orientation rejected");
        expect(LumiBridgeOrientation.save("portrait")&&LumiBridgeOrientation.save("auto")&&LumiTrust.auth(token)&&SourceManager.changes==beforeOrientation,"rotation choice does not re-pair or switch source");
        expect(LumiVerificationWindow.title("请您先验证接口")&&!LumiVerificationWindow.title("请您先验证接口其它")&&!LumiVerificationWindow.title("扫码登录"),"exact known verification title, no broad login interception");
        expect(LumiVerificationWindow.activation("激活")&&LumiVerificationWindow.activation("激活接口")&&!LumiVerificationWindow.activation("扫码")&&!LumiVerificationWindow.activation("确定"),"only exact activation label shapes");
        for(int mask=0;mask<32;mask++){
            boolean match=LumiVerificationWindow.signature((mask&1)!=0,(mask&2)!=0,(mask&4)!=0,(mask&8)!=0,(mask&16)!=0);
            expect(match==(mask==31),"strict dialogue shape requires every condition");
        }
        LumiTrust.revoke(owner);
    }
    void run()throws Exception{
        LumiBridgeService.active=true;
        VodConfig.empty=true;LumiSources.restoreIfEmpty();LumiSources.restoreIfEmpty();expect(VodConfig.restores==1,"restore saved once when empty");

        for(String p:new String[]{"10.0.0.1","192.168.1.9","172.16.0.3","172.31.0.3","::ffff:192.168.1.9","::ffff:c0a8:0109","0:0:0:0:0:ffff:c0a8:0109"})expect(!LumiTrust.ipv4(p).isEmpty(),"private "+p);
        for(String p:new String[]{null,"127.0.0.1","localhost","::1","192.168.1.999","192.168.01.1","172.32.1.1","169.254.1.2","8.8.8.8","fe80::aa","::c0a8:0109"})expect(LumiTrust.ipv4(p).isEmpty(),"reject "+p);
        LumiTrust.refresh();String code=LumiTrust.display(),wrong=code.equals("111111")?"222222":"111111";
        request(Method.GET,"/lumi/pair","");expect(status==200&&LumiTrust.devices().isEmpty(),"nonmutating GET pair");
        headers.put("OrIgIn","");request(Method.POST,"/lumi/pair","{}");expect(status==403,"Origin present even empty");headers.clear();
        peer="8.8.8.8";request(Method.GET,"/lumi/pair","");expect(status==403,"external");peer="::ffff:192.168.1.9";
        host="public.example";request(Method.GET,"/lumi/pair","");expect(status==403,"foreign host");host="192.168.1.4:9978";
        for(int i=0;i<5;i++){request(Method.POST,"/lumi/pair","{\"code\":\""+wrong+"\",\"deviceName\":\"unit\"}");expect(status==403,"bad code");}
        request(Method.POST,"/lumi/pair","{\"code\":\""+code+"\",\"deviceName\":\"unit\"}");expect(status==403,"locked on fifth");
        LumiTrust.refresh();code=LumiTrust.display();String t=pair(code),path="/lumi/"+t+"/";expect(t.matches("[A-Za-z0-9_-]{32}"),"32 char token");
        expect(!LumiTrust.prefs().getAll().toString().contains(t)&&LumiTrust.devices().size()==1,"digest only persistent");
        request(Method.POST,"/lumi/pair","{\"code\":\""+code+"\",\"deviceName\":\"QA TV\"}");expect(status==403,"one-time code");
        String challenge="0123456789abcdef0123456789abcdef",endpoint=host;
        JsonObject id=request(Method.POST,"/lumi/identity","{\"challenge\":\""+challenge+"\",\"endpoint\":\""+endpoint+"\"}");Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(LumiTrust.hash(t),"HmacSHA256"));
        expect(id.getAsJsonArray("proofs").get(0).getAsString().equals(LumiTrust.enc(mac.doFinal(("LumiBridge-identity-v1\n"+challenge+"\n"+endpoint).getBytes(StandardCharsets.US_ASCII)))),"identity proof binding");
        request(Method.POST,"/lumi/identity","{\"challenge\":\""+challenge+"\",\"endpoint\":\"10.0.0.2:1\"}");expect(status==400,"identity wrong endpoint");
        expect(request(Method.GET,path+"status","").get("siteCount").getAsInt()==1,"status and skip null site");
        JsonObject cfg=request(Method.GET,path+"config","");expect(cfg.has("lives")&&cfg.has("rules")&&cfg.has("parses"),"config fields");
        JsonArray liveGroups=cfg.getAsJsonArray("lives").get(0).getAsJsonObject().getAsJsonArray("groups");expect(liveGroups.size()==1,"protected and local favorites groups not published");expect(liveGroups.get(0).getAsJsonObject().getAsJsonArray("channels").get(0).getAsJsonObject().getAsJsonArray("urls").size()==1,"inline playable channel");
        JsonObject row=cfg.getAsJsonArray("sites").get(0).getAsJsonObject();expect(row.get("type").getAsInt()==4,"type 3 -> 4");
        expect(row.get("danmaku").getAsInt()==1&&row.getAsJsonObject("style").get("type").getAsString().equals("rect"),"official site danmaku and style capability");
        expect(row.get("quickSearch").getAsInt()==0&&row.get("changeable").getAsInt()==0&&row.get("indexs").getAsInt()==1&&row.get("timeout").getAsInt()==13,"actual bridge site capabilities and millis to seconds");
        JsonArray cats=row.getAsJsonArray("categories");
        expect(cats.size()==2&&cats.get(0).getAsString().equals("电影")&&cats.get(1).getAsString().equals("电视剧"),"ordered site categories sanitized and duplicates removed");
        expect(!row.has("ext")&&!row.has("header")&&!row.has("jar")&&!row.get("api").getAsString().contains("csp_"),"no original crawler metadata or credentials exposed");
        String site=path+row.get("api").getAsString().substring(2);
        LumiSources.SLOTS.acquire(5);
        try {
            expect(request(Method.GET,path+"status","").get("online").getAsBoolean(),"status stays responsive while plugins occupy all site slots");
        } finally {
            LumiSources.SLOTS.release(5);
        }
        expect(LumiSources.pluginError(new IllegalStateException("private", new UnsatisfiedLinkError("hidden"))).equals("plugin_native"),"sanitize native plugin failure");
        expect(LumiSources.pluginError(new IllegalStateException("private", new java.net.UnknownHostException("hidden"))).equals("plugin_dns"),"sanitize DNS plugin failure");
        params.put("t","1");
        params.put("ext","!");
        expect(request(Method.GET,site,"").get("error").getAsString().equals("invalid_filters") && status==400,"bad filter payload distinguished from plugin failure");
        params.remove("ext");
        expect(request(Method.GET,site,"").get("filters").getAsInt()==0,"missing ext uses empty filters");
        params.put("t","plugin-failure");
        JsonObject pluginFailure=request(Method.GET,site,"");
        expect(status==500 && pluginFailure.get("error").getAsString().equals("plugin_class")
                && !pluginFailure.toString().contains("private address"),"valid request reports sanitized plugin failure");
        params.put("t","1");params.put("ext","e30=");
        expect(request(Method.GET,site,"").get("filters").getAsInt()==0,"legacy padded empty filter accepted");
        params.put("ext","");expect(request(Method.GET,site,"").get("filters").getAsInt()==0,"empty ext");
        params.put("ext","bnVsbA");expect(request(Method.GET,site,"").get("filters").getAsInt()==0,"decoded null map");
        params.clear();params.put("play","fixture");JsonObject play=request(Method.GET,site,"");
        expect(play.get("url").getAsString().equals("http://"+host+"/proxy?file=safe"),"localhost media rewritten");expect(play.getAsJsonObject("header").get("User-Agent").getAsString().equals("Fixture"),"media header");
        JsonObject mediaHeaders=play.getAsJsonObject("header");
        expect(mediaHeaders.get("Referer").getAsString().equals("https://origin.invalid/video")&&mediaHeaders.get("Origin").getAsString().equals("https://origin.invalid")&&mediaHeaders.get("Cookie").getAsString().equals("media=fixture"),"existing vetted playback headers preserved");
        expect(mediaHeaders.get("Accept").getAsString().equals("video/*")&&mediaHeaders.get("Accept-Language").getAsString().equals("zh-CN")&&mediaHeaders.get("X-Requested-With").getAsString().equals("Fixture"),"bridge does not strip non-sensitive playback headers");
        expect(!mediaHeaders.has("Authorization")&&!mediaHeaders.has("X-Private"),"arbitrary auth headers not forwarded");
        Map<String,String> injected=new LinkedHashMap<>();injected.put("Accept","video/*\r\nCookie: injected");injected.put("Accept-Language","fr");injected.put("accept-language","en");injected.put("User-Agent",String.join("",Collections.nCopies(2049,"a")));
        JsonObject cleaned=LumiSources.playbackHeaders(injected);expect(cleaned.entrySet().size()==1&&cleaned.get("Accept-Language").getAsString().equals("fr"),"injected oversized duplicate header inputs fail safely");
        // v24 parser manifest, quality selection, actual card metadata and explicit refusal boundaries.
        JsonObject capability=cfg.getAsJsonObject("bridgeCapabilities");
        expect(capability.get("version").getAsInt()==28&&capability.get("protectedGroupFiltering").getAsBoolean()&&capability.get("multiQuality").getAsBoolean()&&!capability.get("webParser").getAsBoolean(),"truthful parser/media capability contract");
        JsonArray parsers=cfg.getAsJsonArray("parses");expect(parsers.size()==5,"all official parser types represented");
        for(JsonElement e:parsers){JsonObject parser=e.getAsJsonObject();expect(parser.get("bridgeParserId").getAsString().matches("[A-Za-z0-9_-]{43}")&&!parser.has("url")&&!parser.has("header"),"source-bound parser id without address or authentication");}
        String webParser=parsers.get(0).getAsJsonObject().get("bridgeParserId").getAsString();
        String extParser=parsers.get(2).getAsJsonObject().get("bridgeParserId").getAsString();
        String mixParser=parsers.get(3).getAsJsonObject().get("bridgeParserId").getAsString();
        params.clear();params.put("play","fixture");params.put("parserId",webParser);
        int beforeUnsupported=com.fongmi.android.tv.api.SiteApi.lastPlayCount;
        JsonObject unsupported=request(Method.GET,site,"");
        expect(status==409&&"parser_interactive_required".equals(unsupported.get("error").getAsString())&&com.fongmi.android.tv.api.SiteApi.lastPlayCount==beforeUnsupported,"type0 unsupported without invoking plugin or WebView");
        params.put("parserId",String.join("",Collections.nCopies(43,"a")));JsonObject staleParser=request(Method.GET,site,"");
        expect(status==409&&"parser_unknown".equals(staleParser.get("error").getAsString()),"non-configured parser rejected");
        params.remove("parserId");params.put("quality","1");JsonObject alternate=request(Method.GET,site,"");
        expect(status==200&&alternate.get("qualityIndex").getAsInt()==1&&alternate.getAsJsonArray("qualities").size()==2&&alternate.get("url").getAsString().equals("https://media.invalid/other.mp4"),"explicit original quality selected before extraction");
        expect(!alternate.getAsJsonArray("qualities").toString().contains("https")&&!alternate.getAsJsonArray("qualities").toString().contains("proxy"),"only quality labels and indexes exported");
        expect(alternate.getAsJsonArray("danmaku").size()==2&&!alternate.getAsJsonArray("danmaku").toString().contains("private.invalid")&&!alternate.getAsJsonArray("danmaku").toString().contains("file:"),"actual authorized danmaku URL candidates ordered/deduplicated, no URL-as-name or illegal scheme");
        expect(alternate.get("position").getAsLong()==1234L&&alternate.get("format").getAsString().equals("video/mp4")&&alternate.getAsJsonArray("subs").get(0).getAsJsonObject().get("flag").getAsInt()==2,"official start position, format and subtitle flags");
        params.put("quality","2");JsonObject missingQuality=request(Method.GET,site,"");
        expect(status==409&&"quality_unavailable".equals(missingQuality.get("error").getAsString()),"unavailable quality explicitly refused");
        params.remove("quality");params.put("play","fixture");params.put("flag","fixture-vip");
        List<String> flags=VodConfig.flags;
        com.fongmi.android.tv.bean.Parse preferred=VodConfig.get().getParses().get(2);
        flags.add("fixture-vip");preferred.getExt().flags.add("fixture-vip");
        try{
            JsonObject hints=request(Method.GET,path+"config","");String preferredId=hints.getAsJsonArray("parses").get(2).getAsJsonObject().get("bridgeParserId").getAsString();
            JsonObject match=request(Method.GET,site,"");
            expect(status==200&&match.get("parse").getAsInt()==1&&match.get("url").getAsString().isEmpty()&&"configured_flag_parse_required".equals(match.get("parseReason").getAsString())&&preferredId.equals(match.getAsJsonArray("parserCandidateIds").get(0).getAsString()),"official isUseParse flag match: no URL before explicit parser selection, prioritized exact config ID");
            params.put("flag","other");JsonObject unmatched=request(Method.GET,site,"");
            expect(unmatched.get("parse").getAsInt()==0&&!unmatched.get("url").getAsString().isEmpty(),"unmatched flag stays direct");
            params.put("flag","fixture-vip");params.put("play","fixture-play-prefix");JsonObject prefixed=request(Method.GET,site,"");
            expect(prefixed.get("parse").getAsInt()==0,"nonempty playUrl does not trigger config flag parse alone");
            params.put("flag","other");params.put("play","fixture-jx");JsonObject jx=request(Method.GET,site,"");
            expect(jx.get("parse").getAsInt()==1&&"provider_parse_required".equals(jx.get("parseReason").getAsString())&&jx.get("url").getAsString().isEmpty(),"jx1 remains explicit parse requirement");
            params.put("play","fixture-named-parser");JsonObject named=request(Method.GET,site,"");
            expect(named.getAsJsonArray("parserCandidateIds").size()==1&&"provider_parser_required".equals(named.get("parseReason").getAsString()),"provider explicit parse:name constrains valid user choices");
            params.put("parserId",preferredId);JsonObject wrongParser=request(Method.GET,site,"");
            expect(status==409&&"parser_provider_selected".equals(wrongParser.get("error").getAsString()),"wrong configured parser cannot override provider explicit selection");
            params.remove("parserId");params.put("play","fixture-unknown-parser");JsonObject unknown=request(Method.GET,site,"");
            expect(unknown.getAsJsonArray("parserCandidateIds").size()==0&&"provider_parser_unconfigured".equals(unknown.get("parseReason").getAsString())&&!unknown.toString().contains("private.invalid"),"undeclared inline parser is not exposed/executed");
            params.put("play","fixture");params.put("flag","fixture-vip");params.put("parserId",preferredId);
            String prior=com.fongmi.android.tv.api.loader.BaseLoader.hash;
            try{com.fongmi.android.tv.api.loader.BaseLoader.hash="fixture-verified";
                JsonObject resolved=request(Method.GET,site,"");JsonArray comments=resolved.getAsJsonArray("danmaku");
                expect(status==200&&resolved.get("parse").getAsInt()==0&&!resolved.get("url").getAsString().isEmpty(),"actual explicit parser resolves required flag");
                expect(comments.size()==3&&comments.get(0).getAsJsonObject().getAsJsonArray("origins").size()==2&&"parser".equals(comments.get(2).getAsJsonObject().get("origin").getAsString())&&!comments.toString().contains("127.0.0.1"),"parser and source candidates merge, provenance retained, no local parser URL leakage");
            }finally{com.fongmi.android.tv.api.loader.BaseLoader.hash=prior;}
        }finally{flags.remove("fixture-vip");preferred.getExt().flags.remove("fixture-vip");params.clear();}
        params.remove("quality");params.put("play","fixture-drm");JsonObject drm=request(Method.GET,site,"");
        expect(status==409&&drm.get("drmRequired").getAsBoolean()&&!drm.has("url"),"DRM not bypassed or misreported as direct media");
        params.clear();params.put("ids","fixture-folder");JsonObject folder=request(Method.GET,site,"").getAsJsonArray("list").get(0).getAsJsonObject();
        expect(folder.getAsJsonObject("bridge_card").get("kind").getAsString().equals("folder")&&folder.get("vod_id").getAsString().equals(com.fongmi.android.tv.api.SiteApi.DETAIL_VOD_ID),"official folder kind and opaque category id");
        params.put("ids","fixture-action");JsonObject action=request(Method.GET,site,"").getAsJsonArray("list").get(0).getAsJsonObject();
        expect("action".equals(action.getAsJsonObject("bridge_card").get("kind").getAsString())&&!action.has("action")&&!action.has("vod_play_url")&&action.getAsJsonArray("bridge_lines").size()==0,"action metadata only, executable command removed");
        String prevHash=com.fongmi.android.tv.api.loader.BaseLoader.hash;
        try{
            com.fongmi.android.tv.api.loader.BaseLoader.hash="fixture-verified-package";
            params.clear();params.put("play","fixture");params.put("flag","fixture+%&=汉");params.put("parserId",extParser);
            JsonObject extended=request(Method.GET,site,"");
            expect(status==200&&extended.get("url").getAsString().equals("https://media.invalid/parser.mp4")&&extended.get("parse").getAsInt()==0&&"fixture.jar".equals(com.fongmi.android.tv.api.loader.BaseLoader.lastJar),"selected type2 uses exact approved site package");
            params.put("parserId",mixParser);JsonObject mixed=request(Method.GET,site,"");
            expect(status==200&&mixed.get("url").getAsString().equals("https://media.invalid/mix.mp4")&&"fixture+%&=汉".equals(com.fongmi.android.tv.api.loader.BaseLoader.lastFlag),"type3 uses exact source flag and package");
        }finally{com.fongmi.android.tv.api.loader.BaseLoader.hash=prevHash;}
        com.fongmi.android.tv.bean.Parse jsonParser=VodConfig.get().getParses().get(1);
        Map<String,String> sourceHeaders=new LinkedHashMap<>();sourceHeaders.put("Cookie","private-source");sourceHeaders.put("Authorization","private-auth");sourceHeaders.put("User-Agent","Fixture");
        final int[] hits={0};
        LumiRemoteParser.Fetcher fake=(target,headers,ms)->{
            hits[0]++;expect(target.toString().equals("https://parser.invalid/jx?url=https://video.invalid/p")&&ms>0&&ms<=15000,"official JSON URL composition with bounded strict fetch interface");
            expect(!headers.containsKey("Cookie")&&!headers.containsKey("Authorization")&&headers.get("User-Agent").equals("Fixture"),"source credentials never sent to parser");
            JsonObject rr=new JsonObject();JsonObject nested=new JsonObject();nested.addProperty("url","https://media.invalid/parsed.mp4");nested.addProperty("danmaku","https://comments.invalid/parser-one");rr.add("data",nested);rr.addProperty("Cookie","explicit-media");return rr;
        };
        LumiRemoteParser.Resolved json=LumiRemoteParser.json(jsonParser,"https://video.invalid/p",sourceHeaders,15000,fake);
        expect(json.url.equals("https://media.invalid/parsed.mp4")&&json.headers.get("Cookie").equals("explicit-media")&&json.comments.size()==1&&"parser".equals(json.comments.get(0).getAsJsonObject().get("origin").getAsString()),"type1 nested data URL and explicit media header");
        LumiRemoteParser.Resolved raced=LumiRemoteParser.superJson(Arrays.asList(VodConfig.get().getParses().get(0),jsonParser),"https://video.invalid/p",sourceHeaders,fake);
        expect(raced.url.equals(json.url)&&hits[0]==2,"type4 only evaluates official JSON candidate; no WebView");
        try{LumiRemoteParser.json(new com.fongmi.android.tv.bean.Parse(1,"insecure","http://parser.invalid/?url="),"https://video.invalid/p",sourceHeaders,15000,fake);throw new AssertionError("plaintext parser");}
        catch(IOException bad){expect("parser_https_required".equals(LumiSources.pluginError(bad))&&hits[0]==2,"insecure parser fails before fetch");}
        try{LumiRemoteParser.json(jsonParser,"http://127.0.0.1/private",sourceHeaders,15000,fake);throw new AssertionError("local URL leak");}
        catch(IOException bad){expect("parser_unavailable".equals(LumiSources.pluginError(bad))&&hits[0]==2,"local source address never sent to public parser");}
        JsonObject loop=new JsonObject();loop.addProperty("url","http://127.0.0.1:9978/proxy?private=1");
        try{LumiRemoteParser.jsonResult(loop,sourceHeaders);throw new AssertionError("external loopback grant");}
        catch(IOException bad){expect("parser_response_schema".equals(LumiSources.pluginError(bad)),"external JSON cannot mint loopback proxy permission");}
        JsonObject protectedResult=new JsonObject(),nestedDrm=new JsonObject();nestedDrm.addProperty("url","https://media.invalid/v.mp4");nestedDrm.add("drm",new JsonObject());protectedResult.add("data",nestedDrm);
        try{LumiRemoteParser.jsonResult(protectedResult,sourceHeaders);throw new AssertionError("DRM accepted");}
        catch(IOException bad){expect("drm_required".equals(LumiSources.pluginError(bad)),"nested DRM is not treated as playable direct media");}
        try{LumiRemoteParser.checkedJson(String.join("",Collections.nCopies(40,"["))+String.join("",Collections.nCopies(40,"]")));throw new AssertionError("unbounded nesting");}
        catch(IOException bad){expect("parser_response_schema".equals(LumiSources.pluginError(bad)),"parser nested JSON bounded before parse");}
        params.clear();
        boolean localStarted=LumiSources.beginLocalPlayback();
        expect(localStarted&&LumiSources.localPlayback()&&LumiTrust.prefs().getBoolean("localPlaybackActive",false),"explicit local official playback enters persistent remote exclusion");
        expect(request(Method.GET,path+"status","").get("localPlaybackActive").getAsBoolean(),"paired status explains local interaction without losing pairing");
        params.put("play","fixture");JsonObject localBlocked=request(Method.GET,site,"");
        expect(status==409&&"local_playback_active".equals(localBlocked.get("error").getAsString()),"remote bridge plugin paused during local official workflow");
        request(Method.GET,path+"config","");expect(status==409,"remote configuration blocked while local official UI is active");
        expect(!LumiSources.beginLocalPlayback(),"duplicate official local session rejected");
        LumiSources.endLocalPlayback();
        expect(!LumiTrust.prefs().getBoolean("localPlaybackActive",false),"local return clears only local-session flag");
        expect(request(Method.GET,site,"").has("url")&&status==200,"remote workflow restored after local UI returns");
        params.clear();
        // Official prepared detail, versus the raw legacy playlist: exact opaque round trip.
        params.clear();params.put("ids","fixture");JsonObject detail=request(Method.GET,site,"");
        JsonObject suppliedVod=detail.getAsJsonArray("list").get(0).getAsJsonObject();
        JsonObject line=suppliedVod.getAsJsonArray("bridge_lines").get(0).getAsJsonObject();
        JsonObject episode=line.getAsJsonArray("episodes").get(0).getAsJsonObject();
        expect(line.get("flag").getAsString().equals(com.fongmi.android.tv.api.SiteApi.DETAIL_FLAG)&&line.get("name").getAsString().equals("线路展示名"),"actual provider flag separate from display name");
        expect(episode.get("id").getAsString().equals(com.fongmi.android.tv.api.SiteApi.DETAIL_ID),"opaque exact episode ID including local-like string and surrounding spaces");
        expect(suppliedVod.get("vod_id").getAsString().equals(com.fongmi.android.tv.api.SiteApi.DETAIL_VOD_ID)&&suppliedVod.get("vod_play_url").getAsString().contains("127.0.0.1:9978"),"original opaque IDs and legacy playlist never rewritten");
        expect(suppliedVod.get("vod_pic").getAsString().equals("http://"+host+"/proxy?file=poster"),"actual poster URL rewritten");
        expect(!episode.has("desc"),"empty official episode description omitted");
        params.put("ids","fixture-desc");
        JsonArray described=request(Method.GET,site,"").getAsJsonArray("list").get(0).getAsJsonObject().getAsJsonArray("bridge_lines").get(0).getAsJsonObject().getAsJsonArray("episodes");
        expect(status==200&&described.size()==8,"official description fixtures remain distinct episodes");
        JsonObject firstDescription=described.get(0).getAsJsonObject();
        expect("1080p · 42分钟".equals(firstDescription.get("desc").getAsString())&&"第1集".equals(firstDescription.get("name").getAsString())&&com.fongmi.android.tv.api.SiteApi.DETAIL_ID.equals(firstDescription.get("id").getAsString()),"actual independent episode description retains exact name and opaque ID");
        expect(!described.get(1).getAsJsonObject().has("desc")&&" fixture-empty-desc ".equals(described.get(1).getAsJsonObject().get("id").getAsString()),"empty description cannot remove or modify the episode");
        expect(!described.get(2).getAsJsonObject().has("desc")&&!described.get(6).getAsJsonObject().has("desc"),"URL/query/hostname descriptions withheld");
        expect(!described.get(3).getAsJsonObject().has("desc")&&!described.get(4).getAsJsonObject().has("desc")&&!described.get(7).getAsJsonObject().has("desc"),"format, control and line separator descriptions withheld");
        expect(!described.get(5).getAsJsonObject().has("desc")&&" fixture-long-desc ".equals(described.get(5).getAsJsonObject().get("id").getAsString()),"oversize description withheld without changing ID");
        params.put("ids","fixture-empty");expect(request(Method.GET,site,"").getAsJsonArray("list").get(0).getAsJsonObject().getAsJsonArray("bridge_lines").size()==0,"actual empty prepared lines authoritative");
        String source=cfg.get("sourceId").getAsString(),bare=path+"s-"+LumiSources.label("fixture");
        params.clear();params.put("play",episode.get("id").getAsString());params.put("flag",line.get("flag").getAsString());params.put("source",source);
        request(Method.GET,site,"");
        expect(status==200&&com.fongmi.android.tv.api.SiteApi.DETAIL_FLAG.equals(com.fongmi.android.tv.api.SiteApi.lastPlayFlag)&&com.fongmi.android.tv.api.SiteApi.DETAIL_ID.equals(com.fongmi.android.tv.api.SiteApi.lastPlayId),"actual play uses exact authoritative flag and ID");
        request(Method.GET,bare,"");expect(status==200,"old bare route with explicit matching source scope safe");
        params.remove("source");request(Method.GET,bare,"");expect(status==409,"bare stale legacy route refused");
        int playCount=com.fongmi.android.tv.api.SiteApi.lastPlayCount;params.put("source","mismatch");
        request(Method.GET,site,"");expect(status==409&&com.fongmi.android.tv.api.SiteApi.lastPlayCount==playCount,"mismatching explicit source stops plugin dispatch");
        params.remove("source");String previous=VodConfig.url;VodConfig.url="https://fixture.invalid/other";
        try{request(Method.GET,site,"");expect(status==409&&com.fongmi.android.tv.api.SiteApi.lastPlayCount==playCount,"previous config alias cannot dispatch same-key plugin in new source");}finally{VodConfig.url=previous;}
        params.put("play","fixture-revision");request(Method.GET,site,"");expect(status==409,"local config revision changed while playing: no old result released");
        params.put("play","fixture");LumiSources.PLAY.acquire();
        try{request(Method.GET,site,"");expect(status==503,"concurrent global player resolves serialize");}finally{LumiSources.PLAY.release();}
        // Separate the provider's structured numeric code from the bridge's actual HTTP response.
        params.put("play","fixture-refusal");JsonObject refusal=request(Method.GET,site,"");
        expect(status==500&&"provider_verification_required".equals(refusal.get("error").getAsString())&&"provider_response".equals(refusal.get("playStage").getAsString())&&refusal.get("providerStatus").getAsInt()==403&&!refusal.toString().contains("private.invalid"),"fixed provider verification reason and status no private response");
        params.put("play","fixture-extract");JsonObject extraction=request(Method.GET,site,"");
        expect(status==500&&"plugin_extract_failed".equals(extraction.get("error").getAsString())&&"source_extract".equals(extraction.get("playStage").getAsString()),"extraction phase distinguished");
        params.put("play","fixture-schema");JsonObject schema=request(Method.GET,site,"");
        expect(status==500&&"plugin_response_schema".equals(schema.get("error").getAsString())&&"provider_response".equals(schema.get("playStage").getAsString()),"provider schema phase distinguished");
        params.clear();params.put("play","fixture");request(Method.GET,site,"");
        JsonObject subOut=new JsonObject();
        LumiSources.exportSubs(new JsonParser().parse("{\"subs\":[{},null,{\"url\":\"/cn.vtt\",\"name\":\"Chinese\",\"Cookie\":\"private\"}]}"),subOut);
        JsonArray tracks=subOut.getAsJsonArray("subs");
        expect(tracks.size()==1&&tracks.get(0).getAsJsonObject().get("url").getAsString().equals("/cn.vtt")&&!tracks.get(0).getAsJsonObject().has("Cookie"),"optional subtitle fields and allowlist");
        expect(LumiSources.upstreamAllowed(session(Method.GET,""),"/proxy"),"only minted upstream URL");
        expect(!LumiSources.upstreamAllowed(session(Method.GET,""),"/action"),"upstream management stays private");peer="10.0.0.9";expect(!LumiSources.upstreamAllowed(session(Method.GET,""),"/proxy"),"proxy peer isolation");peer="192.168.1.9";
        JsonElement escaped=new JsonParser().parse("{\"u\":\"http:\\/\\/localhost:6234\\/proxy?x=1\"}");expect(LumiSources.networkURL(escaped.getAsJsonObject().get("u"),"http://"+host,peer).getAsString().equals("http://"+host+"/proxy?x=1"),"escaped JSON");
        request(Method.GET,path+"switch","");expect(status==200&&SourceManager.changes==0,"GET switch no changes");
        String url="https://fixtures.example/new";request(Method.POST,path+"switch","{\"url\":\""+url+"\"}");expect(status==403&&SourceManager.changes==0,"unknown code source cannot be activated with old bearer");
        expect(LumiTrust.trustLocal(url),"enroll trusted source through local control");
        LumiSources.SOURCE.readLock().lock();
        try{request(Method.POST,path+"switch","{\"url\":\""+url+"\"}");expect(status==409&&SourceManager.changes==0,"switch cannot mutate while source is in use");}finally{LumiSources.SOURCE.readLock().unlock();}
        JsonObject sw=request(Method.POST,path+"switch","{\"url\":\""+url+"\"}");expect(status==200&&SourceManager.changes==1&&sw.get("config").getAsString().equals(path+"config"),"known source directly activated on UI scheduler");
        expect(!sw.get("jarReady").getAsBoolean()&&sw.get("jarState").getAsString().equals("deferred"),"site-level JAR is lazy, not reported ready because sites exist");
        String httpURL="http://fixtures.example:8080/path-token?secret=fixture-secret";
        JsonObject httpInput=new JsonObject();httpInput.addProperty("url",httpURL);String httpBody=httpInput.toString();
        request(Method.POST,"/lumi/invalid-token/switch",httpBody);expect(status==404&&SourceManager.changes==1,"HTTP requires paired token");
        request(Method.POST,path+"switch",httpBody);expect(status==403&&SourceManager.changes==1,"unknown HTTP authority refused");
        String approval=LumiSources.subscriptionApprovalMessage(httpURL);
        expect(approval.contains("明文 HTTP")&&approval.contains("fixtures.example:8080"),"local trust warning");
        expect(!approval.contains("path-token")&&!approval.contains("fixture-secret"),"local confirmation hides secrets");
        for(String invalid:new String[]{"file:///etc/example","ftp://fixtures.example/new","javascript:alert(1)","http://user:pw@fixtures.example/new","https://user@fixtures.example/","http://fixtures.example/new#secret","https://fixtures.example#","http:///missing-host","http:opaque","https://fixtures.example:0/","http://fixtures.example:65536/","http://fixtures.example:/","http://fixtures.example:abc/","http://fixtures.example/non valid","http://fixtures.example/%bad%"," http://fixtures.example/","http://fixtures.example/\n"}){
            JsonObject body=new JsonObject();body.addProperty("url",invalid);
            request(Method.POST,path+"switch",body.toString());
            expect(status==400&&SourceManager.changes==1,"invalid URL rejected without mutation");
        }
        expect(LumiTrust.trustLocal(httpURL),"enroll HTTP exact URL");
        JsonObject httpSwitch=request(Method.POST,path+"switch",httpBody);
        expect(status==200&&SourceManager.changes==2&&httpSwitch.get("config").getAsString().equals(path+"config"),"HTTP callback switch");
        expect(httpURL.equals(SourceManager.lastSavedURL),"HTTP URL forwarded unchanged after approval");
        expect(!LumiTrust.prefs().getAll().toString().contains("fixture-secret"),"HTTP approval persisted as digest only");
        expect("HTTP://fixtures.example:65535/new".equals(LumiSources.checkedURL("HTTP://fixtures.example:65535/new")),"HTTP scheme case insensitive and port boundary");
        expect("https://fixtures.example/one".equals(LumiSources.checkedURL("https://fixtures.example/one")),"HTTPS remains allowed");
        final String secret="https://hidden.example/private?token=secret; Cookie=SECRET";
        Throwable[] problems={new IllegalStateException("源插件下载失败",new IOException("HTTP 403 "+secret)),
            new IllegalStateException("源插件下载失败",new IOException("源插件校验失败")),
            new IllegalStateException("源插件下载失败",new IOException("源插件缺少 classes.dex")),
            new IllegalStateException("源插件入口初始化失败",new ReflectiveOperationException(secret)),
            new UnsatisfiedLinkError(secret),new NoClassDefFoundError(secret),new javax.net.ssl.SSLException(secret),
            new java.net.UnknownHostException(secret),new java.net.SocketTimeoutException(secret),new IllegalStateException("源插件初始化失败"),
            new IllegalStateException(secret)};
        String[] expected={"jar_download","jar_checksum","jar_invalid","jar_entry_init","plugin_native","plugin_class","plugin_tls","plugin_dns","plugin_timeout","plugin_init","plugin_failed"};
        for(int i=0;i<expected.length;i++){
            LumiDiagnostics.Problem f=LumiDiagnostics.failure(problems[i]);
            expect(f.code.equals(expected[i])&&!f.detail.contains("hidden")&&!f.detail.contains("secret")&&!f.detail.contains("Cookie"),"safe typed stage "+expected[i]);
        }
        expect(LumiDiagnostics.failure(problems[0]).detail.equals("jar_download: IOException (HTTP 403)"),"download status alone retained");
        expect(pluginFailure.get("detail").getAsString().equals("plugin_class: NoClassDefFoundError"),"site error uses typed root class");
        javax.net.ssl.SSLHandshakeException handshake=new javax.net.ssl.SSLHandshakeException(secret);
        handshake.initCause(new java.security.cert.CertPathValidatorException(secret,new java.security.cert.CertificateExpiredException(secret)));
        expect(LumiDiagnostics.failure(new IllegalStateException("源插件下载失败",handshake)).detail.equals("plugin_tls: CertificateExpiredException (TLS certificate_expired)"),"TLS nested certificate expiry");
        javax.net.ssl.SSLHandshakeException early=new javax.net.ssl.SSLHandshakeException(secret);
        early.initCause(new java.security.cert.CertificateNotYetValidException(secret));
        expect(LumiDiagnostics.failure(early).detail.equals("plugin_tls: CertificateNotYetValidException (TLS certificate_not_yet_valid)"),"TLS certificate not yet valid");
        javax.net.ssl.SSLHandshakeException trust=new javax.net.ssl.SSLHandshakeException(secret);
        trust.initCause(new java.security.cert.CertPathValidatorException("Trust anchor for certification path not found.",new Exception(secret)));
        expect(LumiDiagnostics.failure(trust).detail.equals("plugin_tls: CertPathValidatorException (TLS certificate_trust)"),"TLS cert validation root class retained despite opaque inner cause");
        javax.net.ssl.SSLHandshakeException opaque=new javax.net.ssl.SSLHandshakeException(secret);opaque.initCause(new Exception(secret));
        expect(LumiDiagnostics.failure(opaque).detail.equals("plugin_tls: SSLHandshakeException (TLS unknown)"),"TLS unknown cause retains known SSL class");
        expect(LumiDiagnostics.failure(new javax.net.ssl.SSLPeerUnverifiedException("Hostname "+secret+" not verified")).detail.equals("plugin_tls: SSLPeerUnverifiedException (TLS hostname)"),"TLS hostname mismatch redacts domain");
        expect(LumiDiagnostics.failure(new javax.net.ssl.SSLPeerUnverifiedException("HTTPS downgrade refused")).detail.equals("plugin_tls: SSLPeerUnverifiedException (TLS https_downgrade)"),"TLS downgrade exact upstream marker");
        expect(LumiDiagnostics.failure(new javax.net.ssl.SSLProtocolException(secret)).detail.equals("plugin_tls: SSLProtocolException (TLS protocol)"),"TLS explicit protocol failure");
        javax.net.ssl.SSLHandshakeException proxy=new javax.net.ssl.SSLHandshakeException(secret);proxy.initCause(new IOException("HTTP 407 "+secret));
        expect(LumiDiagnostics.failure(proxy).detail.equals("plugin_tls: SSLHandshakeException (TLS proxy)"),"TLS numeric proxy signal");
        LumiDiagnostics.began(VodConfig.get(),"fixture.jar");LumiDiagnostics.failed(VodConfig.get(),"fixture.jar",problems[0]);
        JsonObject statusJson=request(Method.GET,path+"status","");
        expect(statusJson.get("lastSiteFailure").getAsString().equals(schema.get("detail").getAsString()),"status records last site error safely");
        expect(!statusJson.get("jarReady").getAsBoolean()&&statusJson.get("jarState").getAsString().equals("failed")&&statusJson.get("detail").getAsString().equals("jar_download: IOException (HTTP 403)"),"swallowed warmup error observable without rerunning loader");
        com.fongmi.android.tv.api.loader.BaseLoader.hash=String.join("",Collections.nCopies(64,"a"));
        JsonObject recovered=request(Method.POST,path+"switch",httpBody);expect(recovered.get("jarReady").getAsBoolean()&&!recovered.has("jarError"),"loaded exact artifact clears warmup diagnostic");
        LumiDiagnostics.began(VodConfig.get(),"");VodConfig.empty=true;
        expect(request(Method.GET,path+"status","").get("jarState").getAsString().equals("not_required"),"no JAR needed differs from failure");VodConfig.empty=false;
        peer="::ffff:127.0.0.1";expect(LumiSources.upstreamAllowed(session(Method.GET,""),"/proxy"),"mapped IPv6 loopback");
        peer="::ffff:127.0.0.2";expect(!LumiSources.upstreamAllowed(session(Method.GET,""),"/proxy"),"other mapped address not allowlisted");
        peer="8.8.8.8";request(Method.POST,path+"switch",httpBody);expect(status==403,"paired non-private switch refused");
        peer="192.168.1.9";headers.put("Origin","null");request(Method.POST,path+"switch",httpBody);expect(status==403,"origin switch refused");headers.clear();
        host="not-local";request(Method.POST,path+"switch",httpBody);expect(status==403,"foreign Host switch refused");host="192.168.1.4:9978";
        LumiSources.SWITCH.acquire();try{request(Method.POST,path+"switch",httpBody);expect(status==409,"switch mutex");}finally{LumiSources.SWITCH.release();}
        officialGitee();
        fixedGitee(t);
        // Build25: no user UI is inspected. Pure boundary/publisher tests plus production HTTP route.
        expect(!LumiUiBoundary.eligible(false,false,false)&&!LumiUiBoundary.eligible(true,true,false)&&!LumiUiBoundary.eligible(true,false,true)&&LumiUiBoundary.eligible(true,false,false),"only explicit native non-bridge session can access actual official Activity");
        expect(!LumiUiBoundary.allowsForegroundAction(),"background bridge never queues a foreground UI action");
        LumiUiBoundary.Probe recorded;
        android.os.Handler callbacks=new android.os.Handler();
        final int[] ran={0};Runnable optional=()->{ran[0]++;expect(LumiUiBoundary.remoteThread(),"remote main callback retains exact request scope");LumiUiBoundary.actionDenied();};
        try(LumiUiBoundary.Scope remote=LumiUiBoundary.remote()){
            recorded=remote.probe();LumiUiBoundary.activityDenied();
            expect(recorded.lookedUp()&&!recorded.requested(),"plain context query does not mean authentication needed");
            LumiUiBoundary.post(callbacks,optional,0);LumiUiBoundary.remove(callbacks,optional);callbacks.drain();
            expect(ran[0]==0&&!recorded.requested(),"removing original remote callback cancels wrapped callback");
            LumiUiBoundary.post(callbacks,optional,100);
        }
        expect(!LumiUiBoundary.remoteThread(),"remote request thread scope restored");
        callbacks.drain();
        expect(ran[0]==1&&recorded.requested()&&!LumiUiBoundary.remoteThread(),"deferred callback kept exact closed-request identity, no leak to subsequent work");
        Runnable localCallback=()->{expect(!LumiUiBoundary.remoteThread(),"normal local main-thread callback unchanged");ran[0]++;};
        LumiUiBoundary.post(callbacks,localCallback,0);callbacks.drain();expect(ran[0]==2,"ordinary callbacks still execute");
        long gen=LumiUiBoundary.generation();expect(LumiSources.beginLocalPlayback()&&LumiUiBoundary.generation()!=gen&&LumiUiBoundary.allowsForegroundAction(),"explicit local mode allows official UI after new session");
        try(LumiUiBoundary.Scope oldRemote=LumiUiBoundary.remote()){expect(!LumiUiBoundary.allowsForegroundAction(),"remote scope cannot access official UI even during later local session");}
        LumiSources.endLocalPlayback();
        expect(!LumiUiBoundary.allowsForegroundAction()&&LumiUiBoundary.generation()>gen,"local exit invalidates prior foreground queue generation");
        params.clear();params.put("play","fixture-activity-query");JsonObject queryOnly=request(Method.GET,site,"");
        expect(status==200&&queryOnly.has("url"),"mere context lookup does not falsely fail an otherwise playable provider");
        params.put("play","fixture-interface");JsonObject interaction=request(Method.GET,site,"");
        expect(status==409&&"parser_interactive_required".equals(interaction.get("error").getAsString())&&!interaction.has("url"),"explicit remote UI request returns TV24 known interaction code rather than fake playback");
        params.put("play","fixture-async-interface");JsonObject deferred=request(Method.GET,site,"");
        expect(status==409&&"parser_interactive_required".equals(deferred.get("error").getAsString()),"actual worker scope preserves explicit UI denial");
        params.clear();params.put("play","fixture");expect(request(Method.GET,site,"").has("url")&&status==200,"new normal playback unaffected by previous denied UI callback");
        params.clear();
        recoveryProcessContract();
        recoveryAndRotation(t);
        params.clear();params.put("wd","fixture");params.put("quick","true");
        com.fongmi.android.tv.bean.Site.quickEnabled=false;
        request(Method.GET,site,"");expect(status==200&&!com.fongmi.android.tv.api.SiteApi.lastQuick,"quick search refused when site capability is off");
        com.fongmi.android.tv.bean.Site.quickEnabled=true;
        request(Method.GET,site,"");expect(status==200&&com.fongmi.android.tv.api.SiteApi.lastQuick,"explicit quick=true and capability enabled");
        params.put("quick","TRUE");request(Method.GET,site,"");expect(!com.fongmi.android.tv.api.SiteApi.lastQuick,"only exact quick=true");
        params.remove("quick");request(Method.GET,site,"");expect(!com.fongmi.android.tv.api.SiteApi.lastQuick,"ordinary search unchanged");
        com.fongmi.android.tv.bean.Site.quickEnabled=false;params.clear();
        transportEvidence();
        diagnosticJournal(t,site);
        signedGrant(t);
        android.os.SystemClock.class.getField("offset").setLong(null,61000);
        boolean full=true;for(int i=0;i<300;i++)full &= LumiTrust.proofs(challenge,endpoint)!=null;
        expect(full && LumiTrust.proofs(challenge,endpoint)==null,"300 identity checks per window then busy");
        android.os.SystemClock.class.getField("offset").setLong(null,122000);
        expect(LumiTrust.proofs(challenge,endpoint)!=null,"identity window resets");
        expect(LumiSources.SLOTS.tryAcquire(5),"all slots available");
        Thread release=new Thread(()->{try{Thread.sleep(150);}catch(InterruptedException ignored){}LumiSources.SLOTS.release();});
        release.start();try{request(Method.GET,path+"status","");expect(status==200,"busy slot waits and recovers");}finally{release.join();LumiSources.SLOTS.release(4);}
        LumiTrust.refresh();String second=pair(LumiTrust.display());LumiTrust.revoke(LumiTrust.enc(LumiTrust.hash(t)));request(Method.GET,path+"status","");expect(status==404&&LumiTrust.auth(second),"single revocation");
        LumiTrust.revoke(null);expect(!LumiTrust.auth(second)&&LumiTrust.devices().isEmpty(),"revoke all");
        LumiTrust.refresh();String exp=LumiTrust.display();android.os.SystemClock.class.getField("offset").setLong(null,122000+600001);expect(LumiTrust.pair(exp,"timed-out")==null,"code expires in 10 minutes");
        LumiBridgeService.active=false;request(Method.GET,"/lumi/pair","");expect(status==403,"service stopped");
        System.out.println("PASS: "+tests+" JVM bridge assertions (private IP, pairing, 5-failure lock, identity, routes, switching, rewriting, revoke).");
    }
    private String grantFor28(KeyPair key,String name)throws Exception{
        LumiTrust.refresh();JsonObject response=request(Method.POST,"/lumi/pair",pairing(key,LumiTrust.display(),name).toString());
        String token=response.get("token").getAsString(),owner=LumiTrust.enc(LumiTrust.hash(token));
        expect(status==200&&LumiTrust.grantLocal(owner,rawPoint(key)),"focused explicit physical device grant");
        return token;
    }
    private JsonObject signedLive28(KeyPair key,String token,String nonce,String url)throws Exception{
        JsonObject req=new JsonObject();req.addProperty("url",url);req.addProperty("nonce",nonce);
        req.addProperty("signature",sign(key,"LumiBridge-live-v1\n"+LumiTrust.enc(LumiTrust.hash(token))+"\n"+nonce+"\n"+LumiTrust.enc(LumiTrust.hash(url))));return req;
    }
    private JsonObject signedLiveAction28(KeyPair key,String token,String nonce,String action,JsonObject offer)throws Exception{
        JsonObject req=new JsonObject();
        String id=offer.get("candidateId").getAsString(),src=offer.get("sourceId").getAsString(),previous=offer.get("previousSourceId").getAsString();
        req.addProperty("candidateId",id);req.addProperty("sourceId",src);req.addProperty("previousSourceId",previous);req.addProperty("nonce",nonce);
        req.addProperty("signature",sign(key,"LumiBridge-live-transaction-v1\n"+LumiTrust.enc(LumiTrust.hash(token))+"\n"+nonce+"\n"+action+"\n"+id+"\n"+src+"\n"+previous));return req;
    }
    private JsonObject receipt28(String path,JsonObject offer)throws Exception{
        params.clear();params.put("candidate",offer.get("candidateId").getAsString());
        try{return request(Method.GET,path+"liveCandidate","");}finally{params.clear();}
    }
    private void nativeTextProvenance28(String token)throws Exception{
        String path="/lumi/"+token+"/",fallback="https://fixture.invalid/native-playlist",source=LumiTrust.enc(LumiTrust.hash(VodConfig.getUrl()));
        for(boolean reverse:new boolean[]{false,true})for(boolean sameName:new boolean[]{false,true}){
            String open="#EXTINF:-1 group-title=\"news\",same\nhttps://fixture.invalid/public\n";
            String restricted="#EXTINF:-1 group-title=\"news_fixture-private\","+(sameName?"same":"other")+"\nhttps://fixture.invalid/restricted\n";
            // This reproduces the exact official native name-based group/channel merge
            // (in independent JVM stub). The real pinned prepare verifies its marker hook.
            Live live=new Live(true);live.overrideUrl=fallback;
            com.fongmi.android.tv.api.parser.LiveParser.text(live,"#EXTM3U\n"+(reverse?restricted+open:open+restricted));
            expect(live.getGroups().size()==1&&live.getGroups().get(0).getChannel().size()==(sameName?1:2)
                &&!live.lumiRemoteProjectionSafe(),"native group merge cannot prove original raw protection, both orders/channel cases");
            com.fongmi.android.tv.api.config.LiveConfig.fixtureLives=Collections.singletonList(live);
            JsonObject config=request(Method.GET,path+"config","");
            expect(status==200&&config.getAsJsonArray("lives").size()==0,"native merged group neither exports channels nor fallback nor dynamic alias");
            String guessed=path+LumiLiveBridge.route(source,LumiLiveBridge.id(source,0,live));request(Method.GET,guessed,"");
            expect(status==409,"pre-existing native text-derived guessed alias cannot re-enable protected channels");
        }
        com.fongmi.android.tv.api.config.LiveConfig.fixtureLives=null;
    }
    private JsonObject channelNamed(JsonArray channels,String label){
        for(JsonElement e:channels)if(label.equals(e.getAsJsonObject().get("id").getAsString()))return e.getAsJsonObject();
        throw new AssertionError("fixture channel missing");
    }
    private void focusedLive28()throws Exception{
        Live textLive=new Live("text","https://fixture.invalid/live");
        Group open=LumiLiveBridge.textGroup(textLive,Group.create("news",false)),locked=LumiLiveBridge.textGroup(textLive,Group.create("news_fixture-secret",false));
        expect(textLive.getGroups().size()==2&&open!=locked&&LumiLiveBridge.publicGroup(open)&&!LumiLiveBridge.publicGroup(locked),"remote M3U cannot merge stripped protected and public group names");
        expect(LumiLiveBridge.textGroup(textLive,Group.create("news_fixture-secret",false))==locked&&LumiLiveBridge.textGroup(textLive,Group.create("news_other-secret",false))!=locked,"protected groups only merge same actual protection state; no password exposure");
        com.fongmi.android.tv.bean.Channel aText=LumiLiveBridge.textChannel(open,"same","provider-a"),bText=LumiLiveBridge.textChannel(open,"same","provider-b");
        expect(aText!=bText&&LumiLiveBridge.textChannel(open,"same","provider-a")==aText,"M3U real provider ID and exact name, not equal display name, controls merging");
        expect(LumiLiveBridge.textChannel(open,"different name","provider-a")!=aText,"duplicate provider ID with distinct name remains separate for collision detection");
        com.fongmi.android.tv.bean.Channel txt=LumiLiveBridge.textChannel(open,"same","");txt.getUrls().add("https://fixture.invalid/line-a");txt.getUrls().add("https://fixture.invalid/line-b");
        expect(LumiLiveBridge.textChannel(open,"same","")!=txt&&txt.getUrls().size()==2,"TXT original rows separate, same-row multiple lines retained");
        LumiBridgeService.active=true;KeyPair k1=keyPair(),k2=keyPair();String t1=grantFor28(k1,"live-only fixture 1"),t2=grantFor28(k2,"live-only fixture 2");
        String path="/lumi/"+t1+"/",other="/lumi/"+t2+"/",url="https://fixture.invalid/independent-live",bad="https://fixture.invalid/not-live";
        String oldVod=VodConfig.getUrl(),oldNative=com.fongmi.android.tv.api.config.LiveConfig.getUrl(),oldHash=com.fongmi.android.tv.api.loader.BaseLoader.hash;
        int oldChanges=SourceManager.changes,oldCalls=okhttp3.OkHttpClient.calls;
        String guide="https://epg.invalid/epg.xml";
        String rule="{\"type\":\"append\",\"days\":\"3\",\"source\":\"?from=${(b)yyyyMMddHHmmss}&to=${(e)yyyyMMddHHmmss}\"}";
        String declaration="{\"lives\":[{\"name\":\"Independent fixture\",\"api\":\"csp_Fixture\",\"url\":\"https://fixture.invalid/live-input\",\"jar\":\"fixture.jar\",\"epg\":\""+guide+"\",\"timeZone\":\"Asia/Tokyo\",\"catchup\":"+rule+"}]}";
        String a="{\"name\":\"same name\",\"tvgId\":\"station-a\",\"urls\":[\"https://media.invalid/live?line=one\",\"https://media.invalid/live?line=two\"]}";
        String aReordered="{\"name\":\"same name\",\"tvgId\":\"station-a\",\"urls\":[\"https://media.invalid/live?line=two\",\"https://media.invalid/live?line=one\"]}";
        String b="{\"name\":\"same name\",\"tvgId\":\"station-b\",\"urls\":[\"https://media.invalid/live-b\"]}";
        String dup="{\"name\":\"duplicate\",\"tvgId\":\"station-dupe\",\"urls\":[\"https://media.invalid/live-dup\"]}";
        try{
            JsonObject pre=request(Method.GET,path+"liveConfig","");
            expect(status==200&&"independent_live".equals(pre.get("sourceKind").getAsString())&&!pre.has("sourceId")&&pre.getAsJsonArray("lives").size()==0
                &&pre.getAsJsonObject("bridgeCapabilities").get("independentLive").getAsBoolean()&&okhttp3.OkHttpClient.calls==oldCalls,"authenticated empty capability preflight cannot fetch");
            okhttp3.OkHttpClient.fixtures.put(url,declaration);okhttp3.OkHttpClient.fixtures.put(bad,"{\"sites\":[{}]}");
            String nonce=nonce(t1);
            request(Method.POST,path+"switchLive",signed(k1,t1,nonce,url).toString());expect(status==403&&okhttp3.OkHttpClient.calls==oldCalls,"VOD domain cannot select live");
            JsonObject signed=signedLive28(k1,t1,nonce,url);
            request(Method.POST,other+"switchLive",signed.toString());expect(status==403,"other-owner signature rejected");
            com.fongmi.android.tv.api.loader.BaseLoader.hash=null;
            JsonObject unloaded=request(Method.POST,path+"switchLive",signed.toString());
            expect(status==409&&"live_plugin_unavailable".equals(unloaded.get("error").getAsString()),"unloaded plugin cannot create candidate or replace owner session");
            expect(!request(Method.GET,path+"liveConfig","").has("sourceId"),"initial unloaded selection creates no independent session");
            int calls=okhttp3.OkHttpClient.calls;request(Method.POST,path+"switchLive",signed.toString());expect(status==403&&okhttp3.OkHttpClient.calls==calls,"one-use challenge replay never fetches");
            com.fongmi.android.tv.api.loader.BaseLoader.hash=String.join("",Collections.nCopies(64,"a"));
            JsonObject selected=request(Method.POST,path+"switchLive",signedLive28(k1,t1,nonce(t1),url).toString());
            expect(status==200&&selected.get("state").getAsString().equals("pending")&&!selected.get("committed").getAsBoolean()&&selected.get("liveReady").getAsBoolean()&&selected.get("liveCount").getAsInt()==1&&selected.get("previousSourceId").getAsString().isEmpty(),"strict loaded dynamic independently prepared without committing");
            String source=selected.get("sourceId").getAsString();
            expect(source.equals(LumiIndependentLive.sourceID(url))&&"independent_live".equals(selected.get("sourceKind").getAsString())&&oldChanges==SourceManager.changes&&oldVod.equals(VodConfig.getUrl())&&oldNative.equals(com.fongmi.android.tv.api.config.LiveConfig.getUrl()),"separate scope does not activate or mutate Android native source");
            expect("pending".equals(receipt28(path,selected).get("state").getAsString()),"pending read-only receipt");
            receipt28(other,selected);expect(status==409,"another paired owner cannot read candidate");
            JsonObject pendingConfig=request(Method.GET,path+"liveConfig","");
            expect(!pendingConfig.has("sourceId")&&pendingConfig.getAsJsonArray("lives").size()==0&&pendingConfig.getAsJsonObject("bridgeCapabilities").get("liveTransactions").getAsBoolean(),"candidate does not create active session");
            JsonObject tentative=selected.getAsJsonObject("configuration");
            JsonObject live=tentative.getAsJsonArray("lives").get(0).getAsJsonObject();String alias=path+live.get("url").getAsString().substring(2);
            expect(alias.contains("s-ilive-v1-"+source+"-")&&live.get("bridgeLiveAvailable").getAsBoolean()&&live.has("bridgeStableLiveId"),"separate typed alias, truthful loaded capability, durable declaration ID");
            params.put("source",source);request(Method.GET,alias,"");expect(status==409,"uncommitted candidate alias cannot invoke plugin");params.clear();
            request(Method.POST,other+"commitLive",signedLiveAction28(k2,t2,nonce(t2),"commit",selected).toString());expect(status==409,"cross-owner signed commit denied");
            JsonObject confirm=signedLiveAction28(k1,t1,nonce(t1),"commit",selected);
            request(Method.POST,path+"cancelLive",confirm.toString());expect(status==403,"commit signature cannot cancel");
            JsonObject committed=request(Method.POST,path+"commitLive",confirm.toString());
            expect(status==200&&committed.get("committed").getAsBoolean()&&"committed".equals(committed.get("state").getAsString())&&tentative.equals(committed.getAsJsonObject("configuration")),"exact validated configuration commits once");
            request(Method.POST,path+"commitLive",confirm.toString());expect(status==403,"commit signature nonce replay denied");
            JsonObject receipt=receipt28(path,selected);expect(status==200&&receipt.get("committed").getAsBoolean()&&tentative.equals(receipt.getAsJsonObject("configuration")),"lost commit response recovered by exact read-only receipt");
            JsonObject config=request(Method.GET,path+"liveConfig","");
            expect(status==200&&tentative.equals(config)&&config.getAsJsonArray("sites").size()==0&&config.getAsJsonArray("parses").size()==0&&config.get("sourceId").getAsString().equals(source),"independent active config exactly equals validated candidate; no VOD site/parser");
            String aliasOther=other+alias.substring(path.length());params.put("source",source);request(Method.GET,aliasOther,"");expect(status==409,"another paired owner cannot invoke independent alias");
            params.clear();expect(request(Method.GET,other+"liveConfig","").getAsJsonArray("lives").size()==0,"other owner still no independent selection");
            com.github.catvod.crawler.Spider.payload="[{\"name\":\"public\",\"channel\":["+a+","+b+","+dup+","+dup+"]},{\"name\":\"hidden-fixture\",\"hidden\":true,\"channel\":["+a+"]}]";
            params.put("source",source);JsonObject manifest=request(Method.GET,alias,"");
            expect(status==200&&"independent_live".equals(manifest.get("sourceKind").getAsString())&&guide.equals(manifest.get("epg").getAsString())&&"Asia/Tokyo".equals(manifest.get("timeZone").getAsString())&&manifest.has("catchup"),"actual parent EPG, timezone, catchup exported without unrelated source");
            expect(!manifest.toString().contains("hidden-fixture")&&manifest.getAsJsonArray("groups").size()==1,"independent dynamic protected groups still absent");
            JsonArray channels=manifest.getAsJsonArray("groups").get(0).getAsJsonObject().getAsJsonArray("channels");
            JsonObject ca=channelNamed(channels,"station-a"),cb=channelNamed(channels,"station-b"),cd=channelNamed(channels,"station-dupe");
            String stableA=ca.get("bridgeStableChannelId").getAsString(),stableB=cb.get("bridgeStableChannelId").getAsString();
            String priorChannel=ca.get("bridgeChannelId").getAsString();JsonObject line=ca.getAsJsonArray("bridgeLines").get(0).getAsJsonObject();
            String stableLine=line.get("bridgeStableLineId").getAsString();
            expect(!stableA.equals(stableB)&&!cd.has("bridgeStableChannelId")&&line.get("catchupAvailable").getAsBoolean()&&line.get("catchupDays").getAsInt()==3,"raw unique IDs not same-name guesses; collision omitted; declared per-line replay");
            params.put("channel",priorChannel);params.put("line","0");long now=System.currentTimeMillis()/1000,start=now-7200,end=now-3600;
            params.put("catchupStart",String.valueOf(start));params.put("catchupEnd",String.valueOf(end));
            JsonObject replay=request(Method.GET,alias,"");
            String wanted=java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss").format(java.time.Instant.ofEpochSecond(start).atZone(java.time.ZoneId.of("Asia/Tokyo")));
            expect(status==200&&replay.get("catchupStart").getAsLong()==start&&replay.get("catchupEnd").getAsLong()==end&&replay.get("sourceId").getAsString().equals(source)
               &&replay.get("url").getAsString().contains("from="+wanted)&&replay.get("url").getAsString().contains("line=one"),"actual clicked line, exact replay time and provider timezone, scoped URL");
            params.put("catchupEnd",String.valueOf(now+10));request(Method.GET,alias,"");expect(status==409,"future replay rejected");
            params.clear();params.put("source",source);
            com.github.catvod.crawler.Spider.payload="[{\"name\":\"public\",\"channel\":["+b+","+aReordered+"]}]";
            JsonObject refreshed=request(Method.GET,alias,"");JsonObject again=channelNamed(refreshed.getAsJsonArray("groups").get(0).getAsJsonObject().getAsJsonArray("channels"),"station-a");
            expect(status==200&&stableA.equals(again.get("bridgeStableChannelId").getAsString())&&!priorChannel.equals(again.get("bridgeChannelId").getAsString())
                &&stableLine.equals(again.getAsJsonArray("bridgeLines").get(1).getAsJsonObject().get("bridgeStableLineId").getAsString()),"true new snapshot and reordered stable line; no ordinal/same-name guessing");
            params.put("channel",priorChannel);params.put("line","0");request(Method.GET,alias,"");expect(status==409,"prior random snapshot channel ID invalidated");
            params.clear();JsonObject reject=request(Method.POST,path+"switchLive",signedLive28(k1,t1,nonce(t1),bad).toString());
            expect(status==409&&"live_source_unavailable".equals(reject.get("error").getAsString()),"VOD config not accepted as independent live");
            expect(source.equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"failed selection retains previous owner source");
            String unavailable="https://fixture.invalid/live-unloaded";
            okhttp3.OkHttpClient.fixtures.put(unavailable,declaration.replace("fixture.jar","unloaded-future.jar"));
            com.fongmi.android.tv.api.loader.BaseLoader.unavailableJar="unloaded-future.jar";
            JsonObject blocked=request(Method.POST,path+"switchLive",signedLive28(k1,t1,nonce(t1),unavailable).toString());
            expect(status==409&&"live_plugin_unavailable".equals(blocked.get("error").getAsString())&&source.equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"candidate with no available plugin cannot replace a still usable owner session");
            com.fongmi.android.tv.api.loader.BaseLoader.unavailableJar=null;
            String newURL="https://fixture.invalid/next-independent-live",staticURL="https://fixture.invalid/static-only";
            okhttp3.OkHttpClient.fixtures.put(newURL,declaration.replace("Independent fixture","Other declaration"));
            okhttp3.OkHttpClient.fixtures.put(staticURL,"{\"lives\":[{\"name\":\"static\",\"url\":\"https://fixture.invalid/static-playlist\"}]}");
            request(Method.POST,path+"switchLive",signedLive28(k1,t1,nonce(t1),staticURL).toString());
            expect(status==409&&source.equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"static candidate rejected, A retained");
            JsonObject offered=request(Method.POST,path+"switchLive",signedLive28(k1,t1,nonce(t1),newURL).toString());
            expect(status==200&&offered.get("previousSourceId").getAsString().equals(source)&&source.equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"B prepare leaves A active before client validation");
            JsonObject wrong=new JsonParser().parse(offered.toString()).getAsJsonObject();wrong.addProperty("previousSourceId","");
            request(Method.POST,path+"commitLive",signedLiveAction28(k1,t1,nonce(t1),"commit",wrong).toString());
            expect(status==409&&source.equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"wrong previous source cannot replace A");
            JsonObject cancelled=request(Method.POST,path+"cancelLive",signedLiveAction28(k1,t1,nonce(t1),"cancel",offered).toString());
            expect(status==200&&"cancelled".equals(cancelled.get("state").getAsString())&&source.equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"cancel preserves A");
            request(Method.POST,path+"commitLive",signedLiveAction28(k1,t1,nonce(t1),"commit",offered).toString());expect(status==409,"cancelled candidate cannot later commit");
            JsonObject expiring=request(Method.POST,path+"switchLive",signedLive28(k1,t1,nonce(t1),newURL).toString());
            java.lang.reflect.Field clock=android.os.SystemClock.class.getField("offset");long oldOffset=clock.getLong(null);
            try{clock.setLong(null,oldOffset+120001);receipt28(path,expiring);expect(status==409,"expired candidate receipt rejects");
                request(Method.POST,path+"commitLive",signedLiveAction28(k1,t1,nonce(t1),"commit",expiring).toString());
                expect(status==409&&source.equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"expired signed candidate cannot revoke A");}finally{clock.setLong(null,oldOffset);}
            JsonObject unavailableOffer=request(Method.POST,path+"switchLive",signedLive28(k1,t1,nonce(t1),newURL).toString());
            com.fongmi.android.tv.api.loader.BaseLoader.unavailableJar="fixture.jar";
            request(Method.POST,path+"commitLive",signedLiveAction28(k1,t1,nonce(t1),"commit",unavailableOffer).toString());
            expect(status==409&&"pending".equals(receipt28(path,unavailableOffer).get("state").getAsString()),"availability changed after candidate validation rejects commit");
            com.fongmi.android.tv.api.loader.BaseLoader.unavailableJar=null;
            expect(source.equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"failed commit retains A");
            String nativeURL="https://fixture.invalid/explicit-native-live";
            com.fongmi.android.tv.api.config.LiveConfig.override=nativeURL;
            com.fongmi.android.tv.api.config.LiveConfig.fixtureLives=Arrays.asList(new Live(true));
            int beforeNative=okhttp3.OkHttpClient.calls;
            okhttp3.OkHttpClient.fixtures.put(nativeURL,declaration);
            JsonObject nativeSelected=request(Method.POST,other+"switchLive",signedLive28(k2,t2,nonce(t2),nativeURL).toString());
            expect(status==200&&nativeSelected.get("liveReady").getAsBoolean()&&!nativeSelected.get("committed").getAsBoolean()&&okhttp3.OkHttpClient.calls==beforeNative+1&&oldVod.equals(VodConfig.getUrl()),"explicit exact URL re-fetched and independently raw parsed; never copies already merged native objects");
            JsonObject nativeCommitted=request(Method.POST,other+"commitLive",signedLiveAction28(k2,t2,nonce(t2),"commit",nativeSelected).toString());
            expect(status==200&&nativeCommitted.get("committed").getAsBoolean(),"other owner's candidate committed independently");
            expect(source.equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"other owner commit does not replace A");
            params.clear();com.fongmi.android.tv.api.config.LiveConfig.override=null;com.fongmi.android.tv.api.config.LiveConfig.fixtureLives=null;
            nativeTextProvenance28(t1);
            // One more real commit verifies that A remains until valid signed acknowledgement, then only A is removed.
            JsonObject finalOffer=request(Method.POST,path+"switchLive",signedLive28(k1,t1,nonce(t1),newURL).toString());
            expect(status==200&&source.equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"final offer still leaves A active");
            JsonObject replacement=request(Method.POST,path+"commitLive",signedLiveAction28(k1,t1,nonce(t1),"commit",finalOffer).toString());
            expect(status==200&&replacement.get("committed").getAsBoolean()&&LumiIndependentLive.sourceID(newURL).equals(request(Method.GET,path+"liveConfig","").get("sourceId").getAsString()),"B committed only after actual signed second phase");
            params.put("source",source);request(Method.GET,alias,"");expect(status==409,"committed B invalidates A aliases only");params.clear();
            expect(nativeCommitted.get("sourceId").equals(request(Method.GET,other+"liveConfig","").get("sourceId")),"B commit leaves other owner intact");
            headers.put("Origin","null");request(Method.GET,path+"liveConfig","");expect(status==403,"Origin still rejected for independent route");headers.clear();
            expect(!LumiLiveBridge.sameMediaOrigin("https://media.invalid/x","https://other.invalid/y")&&!LumiLiveBridge.sameMediaOrigin("https://media.invalid/x","http://media.invalid/x"),"replay output cannot change origin");
            protectedGroups(t1); // Re-check all Build27 protected/inline safety paths in the new capability.
        }finally{
            params.clear();headers.clear();okhttp3.OkHttpClient.fixtures.clear();LumiTrust.revoke(null);
            com.fongmi.android.tv.api.config.LiveConfig.override=null;com.fongmi.android.tv.api.config.LiveConfig.fixtureLives=null;com.fongmi.android.tv.api.loader.BaseLoader.unavailableJar=null;
            com.fongmi.android.tv.api.loader.BaseLoader.hash=oldHash;com.github.catvod.crawler.Spider.payload="# synthetic";
        }
        System.out.println("PASS: "+tests+" focused live28 JVM assertions.");
    }
    private void queuedIndependentFetch29(KeyPair key,String token,String path)throws Exception{
        String url="https://fixture.invalid/queued-independent-r11";
        String declaration="{\"lives\":[{\"name\":\"Synthetic queued live\",\"api\":\"csp_Fixture\",\"url\":\"https://fixture.invalid/live-input\",\"jar\":\"fixture.jar\"}]}";
        okhttp3.OkHttpClient.fixtures.put(url,declaration);
        String oldHash=com.fongmi.android.tv.api.loader.BaseLoader.hash;
        com.fongmi.android.tv.api.loader.BaseLoader.hash=String.join("",Collections.nCopies(64,"a"));
        int before=okhttp3.OkHttpClient.calls;
        final java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
        okhttp3.OkHttpClient.builderEntered=entered;okhttp3.OkHttpClient.builderRelease=release;
        final BridgeContract waiting=new BridgeContract();
        final JsonObject signed=signedLive28(key,token,nonce(token),url);
        java.util.concurrent.atomic.AtomicReference<JsonObject> answer=new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<Throwable> failed=new java.util.concurrent.atomic.AtomicReference<>();
        Thread task=new Thread(()->{
            try{answer.set(waiting.request(Method.POST,path+"switchLive",signed.toString()));}catch(Throwable e){failed.set(e);}
        },"fixture-config-awaiting-transport");
        try{
            task.start();
            expect(entered.await(4,java.util.concurrent.TimeUnit.SECONDS)&&okhttp3.OkHttpClient.calls==before,
                "real signed independent source request reaches controlled transport-construction barrier before HTTP");
            expect(LumiRecoveryState.writePause(false),"explicit durable pause while independent config worker queued");
            LumiBridgeService.active=false;LumiRequestLifecycle.invalidate();release.countDown();task.join(5000);
            long stop=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(4);
            while(LumiLiveBridge.pending()&&System.nanoTime()<stop)Thread.sleep(5);
            expect(!task.isAlive()&&failed.get()==null&&waiting.status==409&&"plugin_paused".equals(answer.get().get("error").getAsString()),
                "actual signed request cancelled while waiting for config transport");
            expect(!LumiLiveBridge.pending()&&okhttp3.OkHttpClient.calls==before,"paused independent worker executes zero HTTP fetches, releases pending gate");
            expect(LumiTrust.auth(token),"paused config operation preserves pairing");
            // JVM-only model of a manually confirmed new, paused process.
            expect(LumiBridgePause.resumeLocal(),"fixture models fresh process resume");
            LumiBridgeService.active=true;
            okhttp3.OkHttpClient.builderEntered=null;okhttp3.OkHttpClient.builderRelease=null;
            JsonObject fresh=request(Method.POST,path+"switchLive",signedLive28(key,token,nonce(token),url).toString());
            expect(status==200&&okhttp3.OkHttpClient.calls==before+1&&"pending".equals(fresh.get("state").getAsString()),
                "new signed request after manual resume executes exactly one fixture HTTP fetch");
            request(Method.POST,path+"cancelLive",signedLiveAction28(key,token,nonce(token),"cancel",fresh).toString());
        }finally{
            release.countDown();task.join(5000);okhttp3.OkHttpClient.builderEntered=null;okhttp3.OkHttpClient.builderRelease=null;
            okhttp3.OkHttpClient.fixtures.remove(url);com.fongmi.android.tv.api.loader.BaseLoader.hash=oldHash;
            LumiRecoveryState.clear();
        }
    }
    private void focusedControl29()throws Exception{
        expect(LumiControlProtocol.caller(123,900,123,901),"same UID distinct process Binder accepted");
        expect(!LumiControlProtocol.caller(124,900,123,901)&&!LumiControlProtocol.caller(123,901,123,901)&&!LumiControlProtocol.caller(123,0,123,901),"foreign UID, same engine process, unknown PID rejected");
        expect(LumiRecoveryState.isAuxiliaryName("com.fixture:control","com.fixture")&&LumiRecoveryState.isAuxiliaryName("com.fixture:recovery","com.fixture")
            &&!LumiRecoveryState.isAuxiliaryName("com.fixture","com.fixture")&&!LumiRecoveryState.isAuxiliaryName("com.fixture:control-fake","com.fixture"),"exact independent process identity only");
        expect(LumiControlProtocol.accepts("snapshot",new JsonObject())&&!LumiControlProtocol.accepts("kill",new JsonObject())
            &&!LumiControlProtocol.accepts("resume",new JsonParser().parse("{\"pid\":1}").getAsJsonObject()),"no arbitrary local executable or PID command");
        expect(LumiControlProtocol.address("https://fixture.invalid/x")!=null&&LumiControlProtocol.address("file:///tmp/x")==null&&LumiControlProtocol.address("https://user@fixture.invalid/x")==null,"legacy source registration URL boundary");
        expect(LumiControlProtocol.resumeAllowed(true,true,false,false)&&!LumiControlProtocol.resumeAllowed(false,true,false,false)
            &&!LumiControlProtocol.resumeAllowed(true,true,true,false)&&!LumiControlProtocol.resumeAllowed(true,true,false,true),"resume needs new paused engine, no ongoing worker or listener");
        expect(LumiControlProtocol.lateResult(true,true,true,"plugin_paused").equals("plugin_paused")&&LumiControlProtocol.lateResult(false,true,false,"plugin_paused").isEmpty(),"late plugin result distinct from control/identity");
        LumiBridgeService.active=true;KeyPair key=keyPair();String token=grantFor28(key,"control29 fixture");
        String path="/lumi/"+token+"/",source=LumiTrust.enc(LumiTrust.hash(VodConfig.getUrl())),site=path+LumiSources.siteRoute(source,"fixture");
        try{
            params.put("play","fixture-ok");params.put("flag","fixture");
            JsonObject success=request(Method.GET,site,"");expect(status==200&&success.has("url"),"ordinary fixture plugin route succeeds before pause");
            rawQuery="file=safe";expect(LumiSources.upstreamAllowed(session(Method.GET,""),"/proxy"),"actual prior media grant");
            Response data=NanoHTTPD.newFixedLengthResponse(Response.Status.OK,"text/plain","fixture bytes");
            LumiSources.guardProxy(data);InputStream guarded=data.getData();
            expect(guarded.read()>=0,"authorized stream readable before pause");LumiSources.clearProxyContext();
            final Map<String,?> prefs=new HashMap<>(LumiTrust.prefs().getAll());
            final long epoch=LumiRequestLifecycle.generation();
            BridgeContract running=new BridgeContract();running.params.put("play","fixture-stuck29");running.params.put("flag","fixture");
            java.util.concurrent.atomic.AtomicReference<JsonObject> result=new java.util.concurrent.atomic.AtomicReference<>();
            java.util.concurrent.atomic.AtomicReference<Throwable> failed=new java.util.concurrent.atomic.AtomicReference<>();
            com.fongmi.android.tv.api.SiteApi.entered29=new java.util.concurrent.CountDownLatch(1);
            com.fongmi.android.tv.api.SiteApi.release29=new java.util.concurrent.CountDownLatch(1);
            final BridgeContract firstRunning=running;
            Thread task=new Thread(()->{try{result.set(firstRunning.request(Method.GET,site,""));}catch(Throwable error){failed.set(error);}},"fixture-inflight");
            task.start();expect(com.fongmi.android.tv.api.SiteApi.entered29.await(3,java.util.concurrent.TimeUnit.SECONDS),"actual in-flight provider callback entered");
            // Simulate explicit local confirmation from another process: shared marker first.
            expect(LumiRecoveryState.writePause(false)&&LumiBridgePause.paused(),"durable pause visible to existing worker before termination");
            LumiBridgeService.active=false;LumiRequestLifecycle.invalidate();
            try{guarded.read();throw new AssertionError("prior streaming grant continued");}catch(IOException cancelled){expect(cancelled.getMessage().equals("plugin_paused"),"in-flight granted stream refuses further bytes");}finally{data.close();}
            com.fongmi.android.tv.api.SiteApi.release29.countDown();task.join(5000);
            expect(!task.isAlive()&&failed.get()==null&&running.status==409&&"plugin_paused".equals(result.get().get("error").getAsString()),"provider ignores interrupt and returns success: paused request still never emits success");
            expect(!LumiRequestLifecycle.valid(epoch)&&LumiTrust.auth(token)&&new HashMap<>(LumiTrust.prefs().getAll()).equals(prefs),"generation invalidated, pairing and persisted source settings unchanged");
            expect(!LumiSources.upstreamAllowed(session(Method.GET,""),"/proxy"),"old media grant denied while paused");
            // Pure JVM fixture cannot start another Android process. Explicitly reset
            // marker here to model the newly born paused engine after user confirmation.
            expect(LumiBridgePause.resumeLocal(),"fixture simulates explicit fresh process resume");LumiBridgeService.active=true;
            expect(!LumiRequestLifecycle.valid(epoch)&&!LumiSources.upstreamAllowed(session(Method.GET,""),"/proxy"),"old media grant not restored by restart");
            params.put("play","fixture-ordinary-io29");JsonObject io=request(Method.GET,site,"");
            expect(status==500&&!"plugin_paused".equals(io.get("error").getAsString())&&!"verification_required".equals(io.get("error").getAsString()),"ordinary transport failure never invented as verification");
            // Start another deliberately uninterruptible callback, but normal stop/start
            // without a paused marker: its generation must still be rejected.
            running=new BridgeContract();running.params.put("play","fixture-stuck29");running.params.put("flag","fixture");
            final BridgeContract stale=running;final java.util.concurrent.atomic.AtomicReference<JsonObject> old=new java.util.concurrent.atomic.AtomicReference<>();
            com.fongmi.android.tv.api.SiteApi.entered29=new java.util.concurrent.CountDownLatch(1);com.fongmi.android.tv.api.SiteApi.release29=new java.util.concurrent.CountDownLatch(1);
            Thread beforeRestart=new Thread(()->{try{old.set(stale.request(Method.GET,site,""));}catch(Throwable error){failed.set(error);}});
            beforeRestart.start();expect(com.fongmi.android.tv.api.SiteApi.entered29.await(3,java.util.concurrent.TimeUnit.SECONDS),"second in-flight request before ordinary restart");
            LumiBridgeService.active=false;LumiRequestLifecycle.invalidate();LumiBridgeService.active=true;
            com.fongmi.android.tv.api.SiteApi.release29.countDown();beforeRestart.join(5000);
            expect(!beforeRestart.isAlive()&&failed.get()==null&&stale.status==503&&"not_available".equals(old.get().get("error").getAsString()),"same-process listener restart cannot revalidate former request");
            // A real Handler queue is represented by the test stub only. The
            // production carry/post/remove scheduler and generation are executed.
            android.os.Handler handler=new android.os.Handler();int[] ran={0};
            java.lang.reflect.Field field=LumiSources.class.getDeclaredField("STOP_SENSITIVE");field.setAccessible(true);
            @SuppressWarnings("unchecked") ThreadLocal<Long> context=(ThreadLocal<Long>)field.get(null);
            context.set(LumiRequestLifecycle.generation());
            try(LumiUiBoundary.Scope scope=LumiUiBoundary.remote()){LumiUiBoundary.post(handler,()->ran[0]+=10,0);}finally{context.remove();}
            LumiUiBoundary.post(handler,()->ran[0]++,0);LumiRequestLifecycle.invalidate();handler.drain();
            expect(ran[0]==1,"cancel only queued remote callbacks; preserve unrelated/native callback");
            queuedIndependentFetch29(key,token,path);
        }finally{
            params.clear();LumiSources.clearProxyContext();LumiRecoveryState.clear();LumiTrust.revoke(null);LumiBridgeService.active=false;
        }
        System.out.println("PASS: "+tests+" focused control29 JVM assertions.");
    }
    public static void main(String[] a)throws Exception{
        if(a.length>0&&"live28".equals(a[0]))new BridgeContract().focusedLive28();
        else if(a.length>0&&"control29".equals(a[0]))new BridgeContract().focusedControl29();
        else{new BridgeContract().run();new BridgeContract().focusedLive28();new BridgeContract().focusedControl29();}
    }
}
