"""Install LumiBridge in a *separate* LuckyWDGS/YingShiCang source checkout."""
import argparse
import re
from pathlib import Path
import xml.etree.ElementTree as ET
from tempfile import NamedTemporaryFile
import os

HERE = Path(__file__).resolve().parent
PACKAGE = "com.fongmi.android.tv.server.process"
NAMES = ["LumiRequestLifecycle","LumiControlProtocol","LumiControlService","LumiControlClient","LumiIndependentLive","LumiLiveBridge","LumiUiBoundary","LumiRecoveryState","LumiRecoveryActivity","LumiMediaContract","LumiRemoteParser","LumiPlayerEvidence","LumiBridgePause","LumiSafeExitReceiver","LumiBridgeOrientation","LumiVerificationWindow","LumiGiteePins", "LumiGiteeFallback", "LumiGiteeHttp", "LumiTrace", "LumiSignatures", "LumiDiagnostics", "LumiSources", "LumiTrust", "LumiBridgeService", "LumiBootReceiver", "LumiBridgeActivity"]

def edit_once(text, old, new):
    if text.count(new) == 1: return text
    if text.count(old) != 1: raise ValueError("上游布局不匹配，未覆盖："+old[:70])
    return text.replace(old, new, 1)

def prepare(root, check=False):
    root=Path(root).resolve(strict=True)
    def file(rel):
        f=root/rel
        if f.resolve()!=f or root not in f.parents: raise ValueError("拒绝符号链接："+str(f))
        return f
    gradle=file("app/build.gradle")
    nano=file("app/src/main/java/com/fongmi/android/tv/server/Nano.java")
    manifest=file("app/src/main/AndroidManifest.xml")
    lean=file("app/src/leanback/AndroidManifest.xml")
    mobile=file("app/src/mobile/AndroidManifest.xml")
    planned={}
    g=edit_once(gradle.read_text(), 'applicationId "com.yingshicang.player"', 'applicationId "com.lumi.bridge.tv"')
    planned[gradle]=g # No ABI filter changes: upstream dual ARM split policy remains intact.
    # Recovery must not initialize plugin/library/diagnostic-upload machinery.
    application=file("app/src/main/java/com/fongmi/android/tv/App.java")
    ap=application.read_text();recover=PACKAGE+".LumiRecoveryState"
    ap=edit_once(ap,"public void onCreate() {\n        super.onCreate();","public void onCreate() {\n        super.onCreate();\n        if ("+recover+".isAuxiliaryProcess(this)) return;\n        "+recover+".engineStarted(this);")
    ap=edit_once(ap,"super.attachBaseContext(base);\n        Init.set(base);","super.attachBaseContext(base);\n        if ("+recover+".isAuxiliaryProcess(base)) return;\n        Init.set(base);")
    ap=edit_once(ap,"super.onTrimMemory(level);\n        MemorySignal.trim(this, level);","super.onTrimMemory(level);\n        if ("+recover+".isAuxiliaryProcess(this)) return;\n        MemorySignal.trim(this, level);")
    ap=edit_once(ap,"super.onLowMemory();\n        MemorySignal.low(this);","super.onLowMemory();\n        if ("+recover+".isAuxiliaryProcess(this)) return;\n        MemorySignal.low(this);")
    boundary=PACKAGE+".LumiUiBoundary"
    ap=edit_once(ap,"private final List<Consumer<Activity>> waiting = new ArrayList<>();",
        "private final List<Consumer<Activity>> waiting = new ArrayList<>();\n    private long lumiWaitingSession=-1L;\n    private void lumiQueueSession(){long now="+boundary+".generation();if(lumiWaitingSession!=now){waiting.clear();lumiWaitingSession=now;}}")
    ap=edit_once(ap,"public static Activity activity() {\n        return get().activity;\n    }",
        "public static Activity activity() {\n        Activity front=get().activity;\n        if(!"+boundary+".allowsActivity(front)){"+boundary+".activityDenied();return null;}\n        return front;\n    }")
    ap=edit_once(ap,"public static void whenInFront(Consumer<Activity> action) {\n        Activity front = activity();",
        "public static void whenInFront(Consumer<Activity> action) {\n        if(!"+boundary+".allowsForegroundAction()){"+boundary+".actionDenied();return;}\n        get().lumiQueueSession();\n        Activity front = activity();")
    # The normal main-thread work is still scheduled. Carry only a remote probe, while
    # removing wrapped callbacks by the original Runnable identity as upstream did.
    ap=edit_once(ap,"get().handler.post(runnable);",boundary+".post(get().handler,runnable,0L);")
    ap=edit_once(ap,"get().handler.removeCallbacks(runnable);\n        if (delayMillis >= 0) get().handler.postDelayed(runnable, delayMillis);",
        boundary+".remove(get().handler,runnable);\n        if(delayMillis>=0)"+boundary+".post(get().handler,runnable,delayMillis);")
    ap=edit_once(ap,"get().handler.removeCallbacks(runnable);",boundary+".remove(get().handler,runnable);")
    ap=edit_once(ap,"for (Runnable r : runnable) get().handler.removeCallbacks(r);","for(Runnable r:runnable)"+boundary+".remove(get().handler,r);")
    ap=edit_once(ap,"if (activity != activity()) this.activity = activity;",
        "if(!"+boundary+".allowsActivity(activity)){this.activity=null;return;}\n        lumiQueueSession();\n        this.activity=activity;")
    ap=edit_once(ap,"if (activity == activity()) this.activity = null;","if(activity==this.activity)this.activity=null;")
    # A previously scheduled native queue may run only within its original explicit
    # local session, never after returning to the management interface.
    ap=edit_once(ap,"post(() -> due.forEach(App::whenInFront));",
        "long session="+boundary+".generation();\n        post(()->{if(session=="+boundary+".generation()&&"+boundary+".allowsForegroundAction())due.forEach(App::whenInFront);});")
    planned[application]=ap

    n=nano.read_text()
    anchor='process.add(new com.fongmi.android.tv.server.process.Sources());'
    n=edit_once(n,anchor,'process.add(new '+PACKAGE+'.LumiSources());\n        '+anchor)
    anchor='Map<String, String> files = new HashMap<>();'
    # Must run before NanoHTTPD.parseBody(), so untrusted inputs cannot allocate/spool an
    # unbounded body and origin/token guards precede any upstream configuration operations.
    n=edit_once(n,anchor,'if (url.startsWith("/lumi/")) return new '+PACKAGE+'.LumiSources().doResponse(session, url, java.util.Collections.emptyMap());\n        if (!'+PACKAGE+'.LumiSources.upstreamAllowed(session, url)) return error(Response.Status.FORBIDDEN, "Denied");\n        '+anchor)
    # Bind authorized local live proxy grants to this exact request before dispatch;
    # clear even on exceptional exits, because NanoHTTPD may reuse worker threads.
    serve='public Response serve(IHTTPSession session) {'
    n=edit_once(n,serve,serve+"\n        try{return "+PACKAGE+".LumiSources.guardProxy(lumiServe(session));}finally{"+PACKAGE+".LumiSources.clearProxyContext();}\n    }\n    private Response lumiServe(IHTTPSession session){")
    planned[nano]=n
    proxyProcess=file("app/src/main/java/com/fongmi/android/tv/server/process/Proxy.java")
    pp=proxyProcess.read_text()
    pp=edit_once(pp,"Map<String, String> params = new java.util.HashMap<>(session.getParms());\n            params.putAll(session.getHeaders());\n            params.putAll(files);",
        "Map<String,String> params=new java.util.HashMap<>(session.getParms());\n            "+PACKAGE+".LumiLiveBridge.ProxyBinding live="+PACKAGE+".LumiSources.boundLiveProxy();\n            if(live==null){params.putAll(session.getHeaders());params.putAll(files);}else live.mediaHeaders(params,session.getHeaders());")
    pp=edit_once(pp,"return createResponse(BaseLoader.get().proxy(params));",""+PACKAGE+".LumiSources.requireProxy(epoch);return createResponse(live==null?BaseLoader.get().proxy(params):live.proxy(params));")
    pp=edit_once(pp,'String name = "proxy." + lane;','String name = "proxy." + lane;\n            final Long epoch='+PACKAGE+'.LumiSources.proxyEpoch();')
    # Never repeat raw third-party exception messages in bridge-created media errors.
    pp=edit_once(pp,"} catch (Throwable e) {\n            e.printStackTrace();\n            return Nano.error(Objects.toString(e.getMessage(), e.toString()));",
        "} catch (Throwable e) {\n            if("+PACKAGE+".LumiSources.boundLiveProxy()!=null)return Nano.error(Objects.toString(\"Live source proxy unavailable\"));\n            e.printStackTrace();\n            return Nano.error(Objects.toString(e.getMessage(), e.toString()));")
    planned[proxyProcess]=pp

    # Observe exactly the production warmup exception before upstream intentionally swallows it.
    vod=file("app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java")
    v=vod.read_text()
    begin='String spider = this.spider = Json.safeString(object, "spider");'
    v=edit_once(v,begin,'String originalSpider = Json.safeString(object, "spider");\n        String spider = this.spider = '+PACKAGE+'.LumiDiagnostics.began(this, originalSpider);')
    site='setSites(Json.safeListElement(object, "sites").stream().map(e -> Site.objectFrom(e, spider)).distinct().collect(Collectors.toCollection(ArrayList::new)));'
    v=edit_once(v,site,site+'\n        if (!spider.equals(originalSpider)) getSites().forEach(item -> { if (originalSpider.equals(item.getJar())) item.setJar(spider); });')
    caught='} catch (RuntimeException e) {\n            part("jar");'
    v=edit_once(v,caught,caught+'\n            '+PACKAGE+'.LumiDiagnostics.failed(this, spider, e);')
    trace=PACKAGE+".LumiTrace"
    create='VodConfig next = new VodConfig().config(config);'
    v=edit_once(v,create,create+'\n        '+trace+'.associate(next);')
    step='private void step(String name) {\n        stage = name;'
    v=edit_once(v,step,step+'\n        '+trace+'.phase(name);')
    # Keep the original load logic, but carry the request context into its actual worker thread.
    load='protected void load(Config config) throws Throwable {'
    v=edit_once(v,load,load+f"""
        try ({trace}.Scope lumiScope={trace}.config(this)) {{
            try {{ lumiLoad(config); lumiScope.success(); }}
            catch(Throwable failure) {{ lumiScope.fail(failure); throw failure; }}
        }}
    }}
    private void lumiLoad(Config config) throws Throwable {{""")
    planned[vod]=v

    # VodConfig tells the shared LiveConfig today using the original parsed object.
    # Mirror an already-approved fixed global package only in that shared load, never
    # in an independently selected live subscription.
    live=file("app/src/main/java/com/fongmi/android/tv/api/config/LiveConfig.java")
    lv=live.read_text()
    anchor='private void initLive(Config config, JsonObject object, boolean loadPlugin) {\n        String spider = Json.safeString(object, "spider");'
    lv=edit_once(lv,anchor,'private void initLive(Config config, JsonObject object, boolean loadPlugin) {\n        String originalSpider = Json.safeString(object, "spider");\n        String spider = loadPlugin ? originalSpider : '+PACKAGE+'.LumiDiagnostics.sharedLiveJar(originalSpider);')
    liveSites='setLives(Json.safeListElement(object, "lives").stream().map(e -> Live.objectFrom(e, spider)).distinct().collect(Collectors.toCollection(ArrayList::new)));'
    lv=edit_once(lv,liveSites,liveSites+'\n        if (!loadPlugin && !spider.equals(originalSpider)) getLives().forEach(item -> { if (originalSpider.equals(item.getJar())) item.setJar(spider); });')
    lv=edit_once(lv,"public List<Live> getLives() {","public boolean lumiRemoteIdle(){return !isLoading();}\n    public List<Live> getLives() {")
    planned[live]=lv
    # Preserve raw inline declaration and remote-specific privacy without changing
    # official local UI password state or persisting/serializing any password.
    groupBean=file("app/src/main/java/com/fongmi/android/tv/bean/Group.java")
    gb=groupBean.read_text()
    gb=edit_once(gb,"private String pass;",
        "private String pass;\n    private transient boolean lumiRawRemoteRestricted;\n    public void lumiRestrictRemote(){lumiRawRemoteRestricted=true;}\n    public boolean lumiRemoteRestricted(){return lumiRawRemoteRestricted||isHidden()||!getPass().isEmpty();}")
    gb=edit_once(gb,"List<Group> items = App.gson().fromJson(str, listType);",
        "List<Group> items = App.gson().fromJson(str, listType);\n        "+PACKAGE+".LumiLiveBridge.retainRawGroups(str,items);")
    planned[groupBean]=gb
    liveBean=file("app/src/main/java/com/fongmi/android/tv/bean/Live.java")
    lb=liveBean.read_text()
    lb=edit_once(lb,"private List<Group> groups;",
        "private List<Group> groups;\n    @Ignore private transient boolean lumiRawInline,lumiRawRemoteRestricted;\n    @Ignore private transient volatile boolean lumiRemoteProjectionProven;\n    public boolean lumiInlineDeclared(){return lumiRawInline;}\n    public boolean lumiRemoteRestricted(){return lumiRawRemoteRestricted||isPass();}\n    public boolean lumiRemoteProjectionSafe(){return lumiRemoteProjectionProven;}\n    public void lumiRemoteProjection(boolean value){lumiRemoteProjectionProven=value;}")
    lb=edit_once(lb,"public static Live objectFrom(JsonElement element, String spider) {\n        try {",
        "public static Live objectFrom(JsonElement element, String spider) {\n        boolean lumiInline="+PACKAGE+".LumiLiveBridge.rawInline(element);\n        try {")
    lb=edit_once(lb,"Live live = App.gson().fromJson(element, Live.class);",
        "Live live = App.gson().fromJson(element, Live.class);\n            live.lumiRawInline=lumiInline;\n            live.lumiRemoteProjectionProven=true;\n            live.lumiRawRemoteRestricted="+PACKAGE+".LumiLiveBridge.rawRestricted(element,true);\n            if(lumiInline)"+PACKAGE+".LumiLiveBridge.retainRawGroups(element.getAsJsonObject().get(\"groups\"),live.getGroups());")
    lb=edit_once(lb,"return live.trans();\n        } catch (Exception e) {\n            return new Live();",
        "return live.trans();\n        } catch (Exception e) {\n            Live failed=new Live();failed.lumiRawInline=lumiInline;failed.lumiRawRemoteRestricted=true;return failed;")
    planned[liveBean]=lb
    # Remote dynamic live uses only text already returned by an approved loaded
    # plugin and parsed on a clone; no separate HTTP retrieval or favorite injection.
    parser=file("app/src/main/java/com/fongmi/android/tv/api/parser/LiveParser.java")
    lp=parser.read_text()
    marker="    private static String getText(Live live) throws Exception {"
    lp=edit_once(lp,marker,"""    public static void lumiBoundedText(Live live,String value) throws Exception {
        """+PACKAGE+""".LumiLiveBridge.checkText(value);
        if(!live.getGroups().isEmpty())throw new IllegalArgumentException("Live clone not empty");
        if(value.trim().startsWith("[")||value.trim().startsWith("{")){
            if(!Json.isArray(value))throw new IllegalArgumentException("Invalid live group array");
            json(live,value);
        }else lumiText(live,value,true);
    }
"""+marker)
    lp=edit_once(lp,"public static void text(Live live, String text) {\n        if (!live.getGroups().isEmpty()) return;\n        if (M3U.matcher(text).find()) m3u(live, text);\n        else txt(live, text);",
        "public static void text(Live live,String text){lumiText(live,text,false);}\n    private static void lumiText(Live live,String text,boolean remote){\n        if(!live.getGroups().isEmpty())return;\n        // A native text parser can merge stripped password-group names. Never export that model.\n        live.lumiRemoteProjection(false);\n        if(M3U.matcher(text).find())m3u(live,text,remote);else txt(live,text,remote);")
    lp=edit_once(lp,"private static void m3u(Live live, String text) {","private static void m3u(Live live,String text,boolean remote){")
    lp=edit_once(lp,"private static void txt(Live live, String text) {","private static void txt(Live live,String text,boolean remote){")
    lp=edit_once(lp,"Group group = live.find(Group.create(extract(line, GROUP), live.isPass()));\n                channel = group.find(Channel.create(extract(line, NAME)));",
        "Group wanted=Group.create(extract(line,GROUP),live.isPass());\n                Group group=remote?"+PACKAGE+".LumiLiveBridge.textGroup(live,wanted):live.find(wanted);\n                channel=remote?"+PACKAGE+".LumiLiveBridge.textChannel(group,extract(line,NAME),extract(line,TVG_ID)):group.find(Channel.create(extract(line,NAME)));")
    lp=edit_once(lp,"Channel channel = group.find(Channel.create(split[0]));",
        "Channel channel=remote?"+PACKAGE+".LumiLiveBridge.textChannel(group,split[0],\"\"):group.find(Channel.create(split[0]));")
    lp=edit_once(lp,"else txt(live,text,remote);\n        apply(live);",
        "else txt(live,text,remote);\n        apply(live);\n        if(remote)live.lumiRemoteProjection(true);")
    lp=edit_once(lp,"private static void json(Live live, String text) {\n        live.getGroups().addAll(Group.arrayFrom(text));\n        apply(live);",
        "private static void json(Live live, String text) {\n        live.lumiRemoteProjection(false);\n        live.getGroups().addAll(Group.arrayFrom(text));\n        apply(live);\n        live.lumiRemoteProjection(true);")
    planned[parser]=lp
    channelBean=file("app/src/main/java/com/fongmi/android/tv/bean/Channel.java")
    cb=channelBean.read_text()
    cb=edit_once(cb,"public String getTvgId() {",
        "public String lumiDeclaredTvgId(){return tvgId==null?\"\":tvgId;}\n    public String getTvgId() {")
    planned[channelBean]=cb
    # Match the actual official Catchup formatter/append logic, with the selected
    # live source's actual ZoneId rather than the Android system timezone for bridge replay.
    catchupBean=file("app/src/main/java/com/fongmi/android/tv/bean/Catchup.java")
    cc=catchupBean.read_text()
    cc=edit_once(cc,"public String format(String url, EpgData data) {\n        String result = getSource();",
        "public String format(String url, EpgData data) {return lumiFormat(url,data,ZoneId.systemDefault());}\n    public String lumiFormat(String url,EpgData data,ZoneId zone){\n        String result = getSource();")
    cc=edit_once(cc,"format(matcher.group(1), data.getStartTime(), data.getEndTime())","format(matcher.group(1), data.getStartTime(), data.getEndTime(),zone)")
    cc=edit_once(cc,"private String formatTime(long millis, String fmt) {","private String formatTime(long millis,String fmt,ZoneId zone) {")
    cc=edit_once(cc,"Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())","Instant.ofEpochMilli(millis).atZone(zone)")
    cc=edit_once(cc,"private String format(String group, long start, long end) {","private String format(String group,long start,long end,ZoneId zone) {")
    cc=edit_once(cc,"formatTime(start, tag.substring(paren + 1))","formatTime(start, tag.substring(paren + 1),zone)")
    cc=edit_once(cc,"formatTime(end, tag.substring(paren + 1))","formatTime(end, tag.substring(paren + 1),zone)")
    planned[catchupBean]=cc


    # Recovery pause protects real upstream dynamic plugin entry points, including cached
    # Python/JS/JAR spiders and local proxy/parser invocation, without changing authentication.
    baseLoader=file("app/src/main/java/com/fongmi/android/tv/api/loader/BaseLoader.java")
    bl=baseLoader.read_text();pause=PACKAGE+".LumiBridgePause"
    for anchor,guard in [
        ('public Spider getSpider(String key, String api, String ext, String jar) {',f'if (isPy(api)||isJs(api)||isCsp(api)) {pause}.requirePlugin();'),
        ('public Spider cachedSpider(String key, String api, String ext, String jar) {',f'if ({pause}.paused()) return null;'),
        ('public Object[] proxy(Map<String, String> params) throws Exception {',f'{pause}.requirePlugin();'),
        ('public DexClassLoader dex(String jar) {',f'if ({pause}.paused()) return null;'),
        ('public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) throws Throwable {',f'{pause}.requirePlugin();'),
        ('public JSONObject jsonExtMix(String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) throws Throwable {',f'{pause}.requirePlugin();'),
        ('public void parseJar(String jar, BooleanSupplier recent, boolean preferCached) {\n        if (TextUtils.isEmpty(jar)) return;',f'{pause}.requirePlugin();')
    ]: bl=edit_once(bl,anchor,anchor+'\n        '+guard)
    boundMarker='    public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) throws Throwable {'
    bl=edit_once(bl,boundMarker,f"""    public JSONObject lumiJsonExtFor(String jar,String key,LinkedHashMap<String,String> jxs,String url) throws Throwable {{
        {pause}.requirePlugin();
        if(!{PACKAGE}.LumiGiteePins.permitted(jar)) throw new IllegalStateException("Approved plugin required");
        return jarLoader.lumiJsonExtFor(Crypto.md5(jar),key,jxs,url);
    }}
    public JSONObject lumiJsonExtMixFor(String jar,String flag,String key,String name,LinkedHashMap<String,HashMap<String,String>> jxs,String url) throws Throwable {{
        {pause}.requirePlugin();
        if(!{PACKAGE}.LumiGiteePins.permitted(jar)) throw new IllegalStateException("Approved plugin required");
        return jarLoader.lumiJsonExtMixFor(Crypto.md5(jar),flag,key,name,jxs,url);
    }}
"""+boundMarker)
    loadedMarker="    public Spider getSpider(String key) {"
    bl=edit_once(bl,loadedMarker,f"""    public Spider lumiLoadedLiveSpider(String key,String api,String ext,String jar) {{
        {pause}.requirePlugin();
        if(!isCsp(api)||!{PACKAGE}.LumiGiteePins.permitted(jar))throw new IllegalStateException("Approved loaded live package required");
        return jarLoader.lumiGetLoadedSpider(key,api,ext,jar);
    }}
    public Object[] lumiLiveProxyFor(String key,String api,String ext,String jar,Map<String,String> params) throws Exception {{
        {pause}.requirePlugin();
        if(!isCsp(api)||!{PACKAGE}.LumiGiteePins.permitted(jar))throw new IllegalStateException("Approved loaded live proxy required");
        if(params.containsKey("siteKey")){{
            if(!key.equals(params.get("siteKey")))throw new IllegalArgumentException("Live proxy source mismatch");
            return jarLoader.lumiGetLoadedSpider(key,api,ext,jar).proxy(params);
        }}
        if("js".equals(params.get("do"))||"py".equals(params.get("do")))throw new IllegalArgumentException("Live proxy type mismatch");
        return jarLoader.lumiProxyFor(Crypto.md5(jar),params);
    }}
"""+loadedMarker)
    planned[baseLoader]=bl

    # Record the real official playback phases without changing provider decisions,
    # validation or exception causes. ResourceResponseSchema is the authoritative
    # structured provider rejection point, unlike a bridge HTTP500.
    schema=file("app/src/main/java/com/fongmi/android/tv/api/ResourceResponseSchema.java")
    sc=schema.read_text();evidence=PACKAGE+".LumiPlayerEvidence"
    rejected='throw new IOException(missing ? "Resource not found" : "Source response unavailable", provider);'
    sc=edit_once(sc,rejected,'if (!detail) throw '+evidence+'.provider(new IOException(missing ? "Resource not found" : "Source response unavailable", provider), code, status, error, message, missing);\n                '+rejected)
    planned[schema]=sc
    siteApi=file("app/src/main/java/com/fongmi/android/tv/api/SiteApi.java")
    sa=siteApi.read_text()
    caught="""timing("source_player", key, start, failure(error) + " drive=" + drive(flag) + spiderMs() + " " + net.end());
            com.fongmi.android.tv.cloudlogin.DriveLogins.failed(flag, error, asked, sites);
            throw error;"""
    sa=edit_once(sa,caught,caught.replace("com.fongmi.android.tv.cloudlogin.DriveLogins.failed(","if(nativeInteractive)com.fongmi.android.tv.cloudlogin.DriveLogins.failed(").replace("throw error;","throw "+evidence+'.mark(error,"plugin_call","plugin_call_failed");'))
    # Only the two actual JSON playback paths use this exact anchor.
    def every(text,old,new,count):
        if text.count(new)==count:return text
        if text.count(old)!=count:raise ValueError("上游布局不匹配："+old[:80])
        return text.replace(old,new)
    sa=every(sa,'Result result = App.gson().fromJson(ResourceResponseSchema.json(playerContent, false), Result.class).trans();',
        'Result result = lumiDecodePlayer(playerContent);',2)
    sa=every(sa,'result.setUrl(Source.get().fetch(result));','result.setUrl(lumiExtractPlayer(result));',4)
    marker='    @NonNull\n    public static Result searchContent(@NonNull Site site, @NonNull String keyword, boolean quick, @NonNull String page) throws Exception {'
    sa=edit_once(sa,marker,f"""    // Remote quality is request-local; the original app's defaults remain unchanged.
    private static final ThreadLocal<Integer> LUMI_QUALITY=new ThreadLocal<>();
    private static final ThreadLocal<Boolean> LUMI_BRIDGE=new ThreadLocal<>();
    public static Result lumiPlayerContent(String key,String flag,String id,Integer quality) throws Exception {{
        LUMI_QUALITY.set(quality);LUMI_BRIDGE.set(true);
        try{{return playerContent(key,flag,id);}}finally{{LUMI_QUALITY.remove();LUMI_BRIDGE.remove();}}
    }}
    private static Result lumiDecodePlayer(String payload) throws Exception {{
        try {{
            Result result=App.gson().fromJson(ResourceResponseSchema.json(payload,false),Result.class).trans();
            if(result.getUrl().isEmpty())throw new IOException("Player URL unavailable");
            if(Boolean.TRUE.equals(LUMI_BRIDGE.get())){{
                {PACKAGE}.LumiMediaContract.requireUnprotected(result);
                {PACKAGE}.LumiMediaContract.chooseQuality(result,LUMI_QUALITY.get());
            }}
            return result;
        }}catch(Exception failure){{throw {evidence}.mark(failure,"provider_response","plugin_response_schema");}}
    }}
    private static String lumiExtractPlayer(Result result) throws Exception {{
        try {{
            String value=Source.get().fetch(result);
            if(value==null||value.isEmpty())throw new IOException("Player address unavailable");
            return value;
        }}catch(Exception failure){{throw {evidence}.mark(failure,"source_extract","plugin_extract_failed");}}
    }}
"""+marker)
    # The official player scans windows and may choose a cloud drive. This must be
    # reserved for the user-opened native activity, never a remote bridge request.
    sa=edit_once(sa,"CloudLoginChooser.watch(true);",
        "boolean nativeInteractive=!Boolean.TRUE.equals(LUMI_BRIDGE.get())&&"+boundary+".localInteractive();\n        if(nativeInteractive)CloudLoginChooser.watch(true);")
    sa=edit_once(sa,"CloudLoginChooser.watch(false);","if(nativeInteractive)CloudLoginChooser.watch(false);")
    for call in [
        "com.fongmi.android.tv.cloudlogin.DriveLogins.played(flag, !result.getUrl().isEmpty(), asked, sites);",
        "com.fongmi.android.tv.cloudlogin.DriveLogins.note();"
    ]:sa=edit_once(sa,call,"if(nativeInteractive)"+call)
    sa=edit_once(sa,"playerContent = loginAwareCall(spider, \"player\", Constant.TIMEOUT_VOD,\n                        () -> spider.playerContent(flag, id, VodConfig.get().getFlags()));",
        "Callable<String> playerCall=() -> spider.playerContent(flag,id,VodConfig.get().getFlags());\n                playerContent=Boolean.TRUE.equals(LUMI_BRIDGE.get())||!"+boundary+".localInteractive()?spiderCall(spider,\"player\",Constant.TIMEOUT_VOD,playerCall):loginAwareCall(spider,\"player\",Constant.TIMEOUT_VOD,playerCall);")
    # Carry the same explicit remote probe into the actual bounded spider worker.
    sa=edit_once(sa,"return crawlerCall(spider, op, () -> WoggAddressCompatibility.call(spider, budgetMillis, () -> {}, operation));",
        "Callable<T> lumen="+boundary+".carry(operation);\n        return crawlerCall(spider,op,()->WoggAddressCompatibility.call(spider,budgetMillis,"+boundary+"::requireCurrent,lumen));")
    sa=edit_once(sa,"return crawlerCall(spider, op, () -> WoggAddressCompatibility.call(spider, remaining, paused, () -> {}, operation));",
        "Callable<T> lumen="+boundary+".carry(operation);\n        return crawlerCall(spider,op,()->WoggAddressCompatibility.call(spider,remaining,paused,"+boundary+"::requireCurrent,lumen));")
    sa=edit_once(sa,"return gatedCall(spider, scope, bounded(api, operation));",
        "return gatedCall(spider,scope,bounded(api,"+boundary+".carry(operation)));")
    sa=edit_once(sa,"() -> spiderCall(spider, \"homeVideo\", left, spider::homeVideoContent));",
        boundary+".carry(()->spiderCall(spider,\"homeVideo\",left,spider::homeVideoContent)));")
    planned[siteApi]=sa
    # Benign "show on the preceding page" notifications are not evidence a source
    # demands authentication; suppress that optional UI in bridge mode without
    # marking an interactive request.
    notify=file("app/src/main/java/com/fongmi/android/tv/utils/Notify.java")
    no=notify.read_text()
    no=edit_once(no,"public static void showBehind(String text) {","public static void showBehind(String text) {\n        if(!"+boundary+".allowsForegroundAction())return;")
    planned[notify]=no
    # Official push extractor explicitly requests another native playback activity.
    # This is not a remotely resolved playable address.
    push=file("app/src/main/java/com/fongmi/android/tv/player/extractor/Push.java")
    pu=push.read_text()
    pu=edit_once(pu,"public String fetch(String url) throws Exception {","public String fetch(String url) throws Exception {\n        if(!"+boundary+".allowsForegroundAction()){"+boundary+".actionDenied();throw new java.io.IOException(\"Android interaction required\");}")
    planned[push]=pu
    # Old native UI frame watchers may have been posted just before the user exits.
    # Every watcher checks the same explicit local session before any inspection.
    chooser=file("app/src/main/java/com/fongmi/android/tv/cloudlogin/CloudLoginChooser.java")
    cl=chooser.read_text()
    cl=edit_once(cl,"private static boolean watching;","private static boolean watching;\n    private static long lumiWatcherSession;")
    cl=edit_once(cl,"public static void watch(boolean active) {\n        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;\n        App.post(() -> {",
        "public static void watch(boolean active) {\n        if(Build.VERSION.SDK_INT<Build.VERSION_CODES.Q||!"+boundary+".allowsForegroundAction())return;\n        long requestedSession="+boundary+".generation();\n        App.post(()->{\n            if(requestedSession!="+boundary+".generation()||!"+boundary+".allowsForegroundAction())return;\n            if(lumiWatcherSession!=requestedSession){requests=0;watching=false;existing.clear();checked.clear();LoginWait.update(false);Choreographer.getInstance().removeFrameCallback(FRAME);}\n            lumiWatcherSession=requestedSession;")
    cl=edit_once(cl,"public void doFrame(long frameTimeNanos) {\n            if (requests == 0",
        "public void doFrame(long frameTimeNanos) {\n            if(lumiWatcherSession!="+boundary+".generation()||!"+boundary+".allowsForegroundAction()){requests=0;LoginWait.update(false);watching=false;existing.clear();checked.clear();return;}\n            if (requests == 0")
    cl=edit_once(cl,"public static void onFocusLost(Activity activity) {\n        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;",
        "public static void onFocusLost(Activity activity) {\n        if(Build.VERSION.SDK_INT<Build.VERSION_CODES.Q||!"+boundary+".allowsActivity(activity))return;\n        long requestedSession="+boundary+".generation();")
    cl=edit_once(cl,"if (activity.isFinishing() || activity.isDestroyed() || activity.hasWindowFocus() || SystemClock.elapsedRealtime() > until)",
        "if(requestedSession!="+boundary+".generation()||!"+boundary+".allowsActivity(activity)||activity.isFinishing()||activity.isDestroyed()||activity.hasWindowFocus()||SystemClock.elapsedRealtime()>until)")
    planned[chooser]=cl
    drive=file("app/src/main/java/com/fongmi/android/tv/cloudlogin/DriveLoginWindow.java")
    dl=drive.read_text()
    dl=edit_once(dl,"private static boolean watching;","private static boolean watching;\n    private static long lumiWatcherSession;")
    dl=edit_once(dl,"public static void expect() {\n        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return;\n        App.post(() -> watch(WATCH_MS));",
        "public static void expect() {\n        if(Build.VERSION.SDK_INT<Build.VERSION_CODES.Q||!"+boundary+".allowsForegroundAction())return;\n        long requestedSession="+boundary+".generation();\n        App.post(()->{if(requestedSession=="+boundary+".generation()&&"+boundary+".allowsForegroundAction())watch(WATCH_MS);});")
    dl=edit_once(dl,"private static void watch(long ms) {","private static void watch(long ms) {\n        if(!"+boundary+".allowsForegroundAction())return;\n        long session="+boundary+".generation();if(lumiWatcherSession!=session){watching=false;codeFor=null;before.clear();Choreographer.getInstance().removeFrameCallback(FRAME);until=0L;}\n        lumiWatcherSession=session;")
    dl=edit_once(dl,"if (SystemClock.uptimeMillis() > until) {","if(lumiWatcherSession!="+boundary+".generation()||!"+boundary+".allowsForegroundAction()||SystemClock.uptimeMillis()>until){")
    dl=edit_once(dl,"private static void expectCode(String label) {","private static void expectCode(String label) {\n        if(!"+boundary+".allowsForegroundAction())return;")
    planned[drive]=dl


    # Existing source remains the authority; these wrappers only emit bounded metadata.
    jar=file("app/src/main/java/com/fongmi/android/tv/api/loader/JarLoader.java")
    j=jar.read_text()
    fallback=PACKAGE+".LumiGiteeFallback"
    api=PACKAGE+".LumiGiteeHttp"
    j=edit_once(j,'fetch(key, jar, checksum(declared), (file, sha) -> load(key, file, sha));','fetch(key, jar, checksum(declared), declared, (file, sha) -> load(key, file, sha));')
    j=edit_once(j,'fetch(key, address, checksum(declared), (fetched, sha) -> now[0] = sha);','fetch(key, address, checksum(declared), declared, (fetched, sha) -> now[0] = sha);')

    for signature,wrapper in [
        ('private static String checksum(String declared) {',f"""private static String checksum(String declared) {{
        try ({trace}.Span span={trace}.span("jar_checksum")) {{
            try {{ String value=lumiChecksum(declared);span.success();return value; }}
            catch(RuntimeException | Error failure) {{ span.fail(failure);throw failure; }}
        }}
    }}
    private static String lumiChecksum(String declared) {{"""),
        ('private void fetch(String key, String address, String md5, JarArtifact.Loader loader) {',f"""private void fetch(String key, String address, String md5, String declared, JarArtifact.Loader loader) {{
        try ({trace}.Span span={trace}.span("jar_download")) {{
            try {{ lumiFetch(key,address,md5,declared,loader);span.success(); }}
            catch(RuntimeException | Error failure) {{ span.fail(failure);throw failure; }}
        }}
    }}
    private void lumiFetch(String key, String address, String md5, String declared, JarArtifact.Loader loader) {{"""),
        ('private void invokeInit(DexClassLoader loader, String pack) {',f"""private void invokeInit(DexClassLoader loader, String pack) {{
        try ({trace}.Span span={trace}.span("jar_init")) {{
            try {{ lumiInvokeInit(loader,pack);span.success(); }}
            catch(RuntimeException | Error failure) {{ span.fail(failure);throw failure; }}
        }}
    }}
    private void lumiInvokeInit(DexClassLoader loader, String pack) {{""")]:
        j=edit_once(j,signature,wrapper)
    original='        try {\n            JarArtifact.load(Path.jar(address), key, md5, System.currentTimeMillis(), destination -> {'
    j=edit_once(j,original,f'        final java.util.concurrent.atomic.AtomicReference<{fallback}.Result> alternate = new java.util.concurrent.atomic.AtomicReference<>();\n'+original)
    old='if (e.getCause() instanceof IOException io) throw io;'
    j=edit_once(j,old,f"""if (e.getCause() instanceof IOException io) {{
                        {fallback}.Result remembered=alternate.get();
                        if(remembered==null) {{
                            if(!{fallback}.targetFailure(io))throw io;
                            long fallbackAt=android.os.SystemClock.elapsedRealtime();
                            remembered={fallback}.recover({PACKAGE}.LumiDiagnostics.giteePublisher(address,declared),address,declared,md5,io,destination,{api}::get);
                            alternate.set(remembered);
                            {trace}.fallback(remembered.code,fallbackAt);
                            if(remembered=={fallback}.Result.OK)return;
                        }} else if(remembered=={fallback}.Result.OK) {{
                            remembered={fallback}.Result.ARCHIVE_INVALID;
                            alternate.set(remembered);{trace}.fallback(remembered.code,android.os.SystemClock.elapsedRealtime());
                        }}
                        {fallback}.attach(io,remembered);
                        throw io;
                    }}""")
    cached='if (sha != null) {\n                load(key, target, sha);'
    j=edit_once(j,cached,cached+'\n                '+trace+'.cache("cache_preferred_verified",true);')
    # The approved *new* object receives its own virtual loader identity and isolated disk paths.
    # Neither successful fallback bytes nor their marker can enter the original raw-URL cache.
    pin=PACKAGE+".LumiGiteePins"
    parse='public void parseJar(String key, String jar, boolean preferCached) {\n        checkCancellation();'
    j=edit_once(j,parse,parse+f"""
        if ({pin}.virtual(jar)) {{
            {pin}.Binding hold={pin}.active(jar);
            if(hold==null)throw new IllegalStateException("固定备用插件未获授权",new IOException("pin_required"));
            Object fixedLock=locks.computeIfAbsent(key,k -> new Object());
            synchronized(fixedLock) {{
                checkCancellation();
                if(!{pin}.still(hold))throw new IllegalStateException("固定备用插件未获授权",new IOException("pin_required"));
                if(loaders.containsKey(key))return;
                long now=android.os.SystemClock.elapsedRealtime();
                RuntimeException recent=jarFailures.recent(key,now);
                if(recent!=null)throw new RecentJarFailure(recent);
                lumiFixedKeys.put(key,jar);
                try {{ lumiFixed(key,hold); }}
                catch(IllegalStateException error) {{
                    if(downloadFailed(error))logAnswered(jarFailures.failed(key,now,error),"failed");
                    throw error;
                }}
                logAnswered(jarFailures.loaded(key),"loaded");
                return;
            }}
        }}""")
    method='    private static final long REFRESH_DELAY_MS = 10_000;'
    j=edit_once(j,method,f"""    private void lumiFixed(String key,{pin}.Binding hold) {{
        try ({trace}.Span span={trace}.span("jar_download")) {{
            try {{
                // Preserve original HTTPS request, including its original query. Its cache is separate too.
                JarArtifact.load(Path.jar("lumi-fixed-primary:"+hold.id),key+"-primary","",System.currentTimeMillis(),destination -> {{
                    if(!{pin}.still(hold))throw new IOException("pin_required");
                    try {{ Download.create(hold.address,destination).verifiedTransport().timeout(15_000).maxBytes(32*1024*1024).get(); }}
                    catch(RuntimeException e) {{preserveCancellation(e);checkCancellation();if(e.getCause() instanceof IOException io)throw io;throw e;}}
                }},(file,sha) -> {{
                    if(!{pin}.still(hold))throw new IllegalStateException("固定备用插件未获授权",new IOException("pin_required"));
                    load(key,file,sha);
                }});
                span.success();return;
            }} catch(IOException original) {{
                checkCancellation();
                if(!{fallback}.targetFailure(original)) {{
                    IllegalStateException failure=new IllegalStateException("源插件下载失败",original);span.fail(failure);throw failure;
                }}
                long started=android.os.SystemClock.elapsedRealtime();
                java.util.concurrent.atomic.AtomicReference<{fallback}.Result> result=new java.util.concurrent.atomic.AtomicReference<>();
                try {{
                    JarArtifact.load(Path.jar("lumi-fixed-blob:"+hold.id),key+"-blob","",System.currentTimeMillis(),destination -> {{
                        {fallback}.Result previous=result.get();
                        if(previous!=null)throw new IOException("fixed object retry bounded");
                        {fallback}.Result fixed={pin}.fetch(hold,destination,{api}::get);
                        result.set(fixed);
                        if(fixed!={fallback}.Result.OK)throw new IOException("fixed object unavailable");
                    }},(file,sha)->{{
                        if(!{pin}.verified(hold,file))throw new IllegalStateException("固定备用插件校验失败",new IOException("pin_required"));
                        load(key,file,sha);
                        {pin}.loaded(hold);
                    }});
                    {trace}.fallback("pin_used",started);span.success();return;
                }} catch(IOException failed) {{
                    checkCancellation();
                    {fallback}.Result reason=result.get();
                    if(reason==null)reason={fallback}.Result.PIN_FAILED;
                    else if(reason=={fallback}.Result.OK)reason={fallback}.Result.ARCHIVE_INVALID;
                    {pin}.failed(hold,reason);{trace}.fallback(reason.code,started);
                    {fallback}.attach(original,reason);
                    IllegalStateException failure=new IllegalStateException("源插件下载失败",original);span.fail(failure);throw failure;
                }} catch(RuntimeException | Error failure) {{
                    {pin}.failed(hold,{fallback}.Result.PIN_FAILED);{trace}.fallback("pin_failed",started);span.fail(failure);throw failure;
                }}
            }} catch(RuntimeException | Error failure) {{span.fail(failure);throw failure;}}
        }}
    }}

"""+method)
    # Access to existing cached instances must not survive cancellation of this grant.
    spider='public Spider getSpider(String key, String api, String ext, String jar) {\n        checkCancellation();'
    j=edit_once(j,spider,f"""public Spider getSpider(String key,String api,String ext,String jar) {{
        return lumiSpider(key,api,ext,jar,false);
    }}
    public Spider lumiGetLoadedSpider(String key,String api,String ext,String jar) {{
        return lumiSpider(key,api,ext,jar,true);
    }}
    private Spider lumiSpider(String key,String api,String ext,String jar,boolean loadedOnly) {{
        checkCancellation();
        if(!{pin}.permitted(jar))throw new IllegalStateException("固定备用插件未获授权",new IOException("pin_required"));""")
    loadedKey='String spKey = jaKey + key + Crypto.md5(api + "\\0" + ext);\n        String cachedFailure'
    j=edit_once(j,loadedKey,'String spKey = jaKey + key + Crypto.md5(api + "\\0" + ext);\n        if(loadedOnly&&(!loaders.containsKey(jaKey)||!hashes.containsKey(jaKey)))throw new IllegalStateException("Approved loaded live package required");\n        String cachedFailure')
    j=edit_once(j,"parseJar(jaKey, jar);\n                // The name first: clear() empties the loaders before the names.",
        "if(!loadedOnly)parseJar(jaKey,jar);\n                else if(!loaders.containsKey(jaKey)||!hashes.containsKey(jaKey))throw new IllegalStateException(\"Approved loaded live package required\");\n                // The name first: clear() empties the loaders before the names.")
    cache='public Spider cachedSpider(String key, String api, String ext, String jar) {'
    j=edit_once(j,cache,cache+f'\n        if(!{pin}.permitted(jar))return null;')
    hashed='public String loadedHash(String jar) {'
    j=edit_once(j,hashed,hashed+f'\n        if(!{pin}.permitted(jar))return null;')
    # The proxy fallback normally tries *all* previously loaded packages. A fixed package must
    # not answer after its source/grant changed even if a loader was retained by upstream.
    member='private final ConcurrentHashMap<String, Method> methods;'
    j=edit_once(j,member,member+'\n    private final ConcurrentHashMap<String,String> lumiFixedKeys=new ConcurrentHashMap<>();')
    j=edit_once(j,'methods.clear();','methods.clear();\n        lumiFixedKeys.clear();')
    recentLoader='private DexClassLoader requireRecentLoader() {'
    j=edit_once(j,recentLoader,recentLoader+f'\n        if(recent!=null&&!{pin}.permitted(lumiFixedKeys.get(recent)))throw new IllegalStateException("固定备用插件未获授权");')
    proxy='Method method = recent != null ? methods.get(recent) : null;'
    j=edit_once(j,proxy,f'Method method = recent != null && {pin}.permitted(lumiFixedKeys.get(recent)) ? methods.get(recent) : null;')
    other='filter(e -> !e.getKey().equals(recent)).map(e -> proxyInvoke'
    j=edit_once(j,other,f'filter(e -> !e.getKey().equals(recent)&&{pin}.permitted(lumiFixedKeys.get(e.getKey()))).map(e -> proxyInvoke')
    j=edit_once(j,'private static void checkCancellation() {','private static void checkCancellation() {\n        '+pause+'.requirePlugin();')
    beforeExecute='private void load(String key, File file, String sha) {'
    j=edit_once(j,beforeExecute,beforeExecute+'\n        '+PACKAGE+'.LumiBridgePause.requirePlugin();')
    marker="    private DexClassLoader requireRecentLoader() {"
    j=edit_once(j,marker,"""    private DexClassLoader lumiBoundLoader(String key) {
        DexClassLoader loader=loaders.get(key);
        if(loader==null)throw new IllegalStateException("Assigned parser package unavailable");
        return loader;
    }
    public JSONObject lumiJsonExtFor(String jarKey,String key,LinkedHashMap<String,String> jxs,String url) throws Throwable {
        if(!key.matches("[A-Za-z_][A-Za-z0-9_]{0,63}"))throw new IllegalArgumentException("Parser class invalid");
        Class<?> clz=lumiBoundLoader(jarKey).loadClass("com.github.catvod.parser.Json"+key);
        Method method=clz.getMethod("parse",LinkedHashMap.class,String.class);
        return (JSONObject)method.invoke(null,jxs,url);
    }
    public JSONObject lumiJsonExtMixFor(String jarKey,String flag,String key,String name,LinkedHashMap<String,HashMap<String,String>> jxs,String url) throws Throwable {
        if(!key.matches("[A-Za-z_][A-Za-z0-9_]{0,63}"))throw new IllegalArgumentException("Parser class invalid");
        Class<?> clz=lumiBoundLoader(jarKey).loadClass("com.github.catvod.parser.Mix"+key);
        Method method=clz.getMethod("parse",LinkedHashMap.class,String.class,String.class,String.class);
        return (JSONObject)method.invoke(null,jxs,name,flag,url);
    }
"""+marker)
    proxyMarker='    private Object[] proxyInvoke(Method method, Map<String, String> params) {'
    j=edit_once(j,proxyMarker,"""    public Object[] lumiProxyFor(String jarKey,Map<String,String> params) throws Exception {
        Method method=methods.get(jarKey);
        if(method==null||!loaders.containsKey(jarKey)||!hashes.containsKey(jarKey))throw new IOException("Assigned live proxy unavailable");
        try{return (Object[])method.invoke(null,params);}
        catch(ReflectiveOperationException | RuntimeException error){throw new IOException("Assigned live proxy failed");}
    }
"""+proxyMarker)
    planned[jar]=j
    artifact=file("app/src/main/java/com/fongmi/android/tv/api/loader/JarArtifact.java")
    art=artifact.read_text()
    for old,extra in [
        ('loader.load(target, sha);\n            mark(marker, sha, identity, now);','loader.load(target, sha);\n            checkCanceled();'+trace+'.cache("cache_matching_md5",true);\n            mark(marker, sha, identity, now);'),
        ('validate(staged, expectedMd5);\n                    downloaded = true;','validate(staged, expectedMd5);\n                    '+trace+'.cache("artifact_validated",!expectedMd5.isEmpty());\n                    downloaded = true;'),
        ('loader.load(target, sha);\n                    return; // A fallback never renews its own age.','loader.load(target, sha);\n                    '+trace+'.cache("cache_fallback_verified",true);\n                    return; // A fallback never renews its own age.')]:
        art=edit_once(art,old,extra)
    art=edit_once(art,'failure = e;','failure = e;\n                    '+trace+'.markFailure("jar_download",e);')
    art=edit_once(art,"private static void checkCanceled() {","private static void checkCanceled() {\n        "+pause+".requirePlugin();")
    art=edit_once(art,"loader.load(target, sha);\n                mark(marker, sha, identity, now);","loader.load(target, sha);\n                checkCanceled();mark(marker, sha, identity, now);")
    planned[artifact]=art

    # Verified clients alone attach safe route evidence to the existing thrown exception.
    # The actual redirect hop is available here; the initial Call.request URL may differ.
    netbase="catvod/src/main/java/com/github/catvod/net/"
    http=file(netbase+"OkHttp.java");h=http.read_text()
    h=edit_once(h,'get().verified = builder.build();','get().verified = builder.eventListenerFactory(NetTrace.VERIFIED_FACTORY).build();')
    h=edit_once(h,'private static final class VerifiedHttps {','static final class VerifiedHttps {\n        // Package-local marker only; certificate verification remains unchanged.')
    planned[http]=h
    nt=file(netbase+"NetTrace.java");ntr=nt.read_text()
    factory='public static final EventListener.Factory FACTORY = call -> ACTIVE.isEmpty() ? EventListener.NONE : new NetTrace(call, new ArrayList<>(ACTIVE));'
    ntr=edit_once(ntr,factory,factory+'\n    public static final EventListener.Factory VERIFIED_FACTORY = call -> { NetTrace trace=new NetTrace(call,new ArrayList<>(ACTIVE));trace.lumiVerified=true;return trace; };\n    private boolean lumiVerified;')
    anchor='public void connectFailed(Call call, InetSocketAddress address, Proxy proxy, Protocol protocol, IOException ioe) {'
    ntr=edit_once(ntr,anchor,anchor+'\n        if(lumiVerified) LumiTransportEvidence.route(ioe,proxy);')
    ntr=edit_once(ntr,'finish(reason(ioe), true);','if(!recordings.isEmpty()) finish(reason(ioe), true);')
    planned[nt]=ntr
    redirect=file(netbase+"ProxyRedirectInterceptor.java");rd=redirect.read_text()
    anchor='Response response = restoreLocation(routed.proceed(request));'
    rd=edit_once(rd,anchor,'''Response response;
            try { response = restoreLocation(routed.proceed(request)); }
            catch(IOException failure) {
                if(request.tag(OkHttp.VerifiedHttps.class)!=null && request.url().isHttps())
                    LumiTransportEvidence.hop(failure,request.url().host(),request.url().port(),routed.getProxy());
                throw failure;
            }''')
    anchor='if (!chain.getFollowRedirects()) return chain.proceed(chain.request());'
    rd=edit_once(rd,anchor,'''if (!chain.getFollowRedirects()) {
            Request direct=chain.request();
            try { return chain.proceed(direct); }
            catch(IOException failure) {
                if(direct.tag(OkHttp.VerifiedHttps.class)!=null && direct.url().isHttps())
                    LumiTransportEvidence.hop(failure,direct.url().host(),direct.url().port(),chain.getProxy());
                throw failure;
            }
        }''')
    planned[redirect]=rd
    transport=file(netbase+"LumiTransportEvidence.java")
    value=(HERE/"LumiTransportEvidence.java").read_text()
    if transport.exists() and transport.read_text()!=value:raise ValueError("目标已有不同版本："+transport.name)
    planned[transport]=value


    m=manifest.read_text();permissions=['FOREGROUND_SERVICE','FOREGROUND_SERVICE_CONNECTED_DEVICE','CHANGE_WIFI_MULTICAST_STATE','RECEIVE_BOOT_COMPLETED','WAKE_LOCK','POST_NOTIFICATIONS']
    for p in permissions:
        if not re.search(r'<uses-permission\b[^>]*android:name="android\.permission\.'+p+r'"',m):
            m=edit_once(m,'    <application','    <uses-permission android:name="android.permission.'+p+'" />\n\n    <application')
    if 'android:label="@string/app_name"' in m:
        m=edit_once(m,'android:label="@string/app_name"','android:label="LumiBridge"')
    elif not re.search(r'<application\b[^>]*android:label="LumiBridge"',m,re.S):raise ValueError("无法确认现有应用名称")
    permission='    <permission android:name="${applicationId}.permission.LOCAL_CONTROL" android:protectionLevel="signature" />\n    <uses-permission android:name="${applicationId}.permission.LOCAL_CONTROL" />\n\n'
    m=edit_once(m,'    <application',permission+'    <application')
    # Preserve the cloud repository's manifest-merge fix.
    m=edit_once(m, 'tools:replace="android:allowBackup"', 'tools:replace="android:allowBackup,android:label"')
    block=f'''        <!-- LumiBridge 0.5 · runtime LAN pairing; no exported service. -->
        <activity android:name="{PACKAGE}.LumiBridgeActivity" android:exported="true" android:process=":control" android:taskAffinity="com.lumi.bridge.tv.control" android:launchMode="singleTask" android:excludeFromRecents="false" android:label="LumiBridge" android:screenOrientation="unspecified" android:configChanges="orientation|screenSize|keyboardHidden|screenLayout|smallestScreenSize">
            <intent-filter><action android:name="android.intent.action.MAIN" /><category android:name="android.intent.category.LAUNCHER" /><category android:name="android.intent.category.LEANBACK_LAUNCHER" /></intent-filter>
        </activity>
        <!-- Separate launcher opens a local confirmation page only; no command/PID Intent extras. -->
        <activity android:name="{PACKAGE}.LumiRecoveryActivity" android:exported="true" android:process=":recovery" android:taskAffinity="com.lumi.bridge.tv.recovery" android:label="LumiBridge 安全退出" android:excludeFromRecents="false">
            <intent-filter><action android:name="android.intent.action.MAIN" /><category android:name="android.intent.category.LAUNCHER" /><category android:name="android.intent.category.LEANBACK_LAUNCHER" /></intent-filter>
        </activity>
        <service android:name="{PACKAGE}.LumiControlService" android:exported="false" android:permission="${{applicationId}}.permission.LOCAL_CONTROL" />
        <service android:name="{PACKAGE}.LumiBridgeService" android:exported="false" android:foregroundServiceType="connectedDevice" />
        <receiver android:name="{PACKAGE}.LumiSafeExitReceiver" android:exported="false" />
        <receiver android:name="{PACKAGE}.LumiBootReceiver" android:exported="false">
            <intent-filter><action android:name="android.intent.action.BOOT_COMPLETED" /><action android:name="android.intent.action.MY_PACKAGE_REPLACED" /></intent-filter>
        </receiver>
'''
    m=edit_once(m,'    </application>',block+'    </application>');ET.fromstring(m);planned[manifest]=m
    leantext=lean.read_text()
    if '<!-- LumiBridge launcher in main manifest. -->' not in leantext:
        pat=r'<intent-filter>\s*<action android:name="android.intent.action.MAIN"\s*/>\s*<category android:name="android.intent.category.LAUNCHER"\s*/>\s*<category android:name="android.intent.category.LEANBACK_LAUNCHER"\s*/>\s*</intent-filter>'
        leantext,count=re.subn(pat,'<!-- LumiBridge launcher in main manifest. -->',leantext)
        if count!=1:raise ValueError("上游电视启动器结构不匹配")
    def private_native_launcher(value):
        pattern=r'(<activity\b(?:(?!>).)*android:name="\.ui\.activity\.HomeActivity"(?:(?!>).)*android:exported=")true(")'
        value,changed=re.subn(pattern,r'\g<1>false\2',value,count=1,flags=re.S)
        if changed!=1 and not re.search(r'<activity\b(?:(?!>).)*android:name="\.ui\.activity\.HomeActivity"(?:(?!>).)*android:exported="false"',value,re.S):
            raise ValueError("No exact native HomeActivity declaration")
        return value
    leantext=private_native_launcher(leantext);ET.fromstring(leantext);planned[lean]=leantext
    mobiletext=mobile.read_text()
    if '<!-- LumiBridge launcher in main manifest. -->' not in mobiletext:
        pat=r'<intent-filter>\s*<action android:name="android.intent.action.MAIN"\s*/>\s*<category android:name="android.intent.category.LAUNCHER"\s*/>\s*</intent-filter>'
        mobiletext,count=re.subn(pat,'<!-- LumiBridge launcher in main manifest. -->',mobiletext)
        if count!=1:raise ValueError("Unexpected native mobile launcher")
    mobiletext=private_native_launcher(mobiletext);ET.fromstring(mobiletext);planned[mobile]=mobiletext
    for name in NAMES:
        dest=file("app/src/main/java/com/fongmi/android/tv/server/process/"+name+".java")
        value=(HERE/(name+".java")).read_text()
        if dest.exists() and dest.read_text()!=value:raise ValueError("目标已有不同版本："+dest.name+"；请使用独立干净副本")
        planned[dest]=value
    changes=[(p,v) for p,v in planned.items() if not p.exists() or p.read_text()!=v]
    if not check:
        for dest,value in changes:
            with NamedTemporaryFile(mode="w",dir=dest.parent,encoding="utf-8",delete=False) as out:
                out.write(value)
            os.chmod(out.name,dest.stat().st_mode&0o777 if dest.exists() else 0o644);os.replace(out.name,dest)
    return [str(p.relative_to(root)) for p,_ in changes]

if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("checkout",type=Path);p.add_argument("--check",action="store_true");args=p.parse_args()
    files=prepare(args.checkout,args.check);print(("干跑，未写入" if args.check else "已应用")+" · "+str(len(files))+" 项");print("\n".join(files))

