"""Offline JVM contract verification; no Android process, external source or plugin is run."""
import argparse, os, subprocess, tempfile, shutil, sys
from pathlib import Path

HERE=Path(__file__).resolve().parent
TV="com.fongmi.android.tv."
PROC=TV+"server.process."
def first(paths, descr):
    for p in paths:
        if p and Path(p).is_file():return Path(p).resolve()
    raise SystemExit("缺少 "+descr)
def write(base,key,code):
    p=base/(key.replace(".","/")+".java");p.parent.mkdir(parents=True,exist_ok=True);p.write_text("package "+key.rsplit(".",1)[0]+";\n"+code);return str(p)
def jar_arg(a,var,defaults):return first([a,os.environ.get(var)]+list(defaults),var)
def main():
    ap=argparse.ArgumentParser();ap.add_argument("--gson");ap.add_argument("--nano");ap.add_argument("--android");ap.add_argument("--jdk");ap.add_argument("--focused-live28",action="store_true");ap.add_argument("--focused-control29",action="store_true");a=ap.parse_args()
    home=Path.home();sdk=Path(os.getenv("ANDROID_HOME",os.getenv("ANDROID_SDK_ROOT",str(home/"Library/Android/sdk"))))
    candidates=[a.jdk,os.getenv("JAVA_HOME"),"/Library/Java/JavaVirtualMachines/jdk-17.jdk/Contents/Home"]
    if shutil.which("javac"):candidates.append(str(Path(shutil.which("javac")).resolve().parent.parent))
    jdk=None
    for c in candidates:
        if c and (Path(c)/"bin/javac").exists() and "17." in subprocess.run([str(Path(c)/"bin/javac"),"-version"],stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True).stdout:
            jdk=Path(c);break
    if jdk is None:raise SystemExit("缺少 JDK17（--jdk）")
    android=jar_arg(a.android,"ANDROID_JAR",[sdk/"platforms/android-30/android.jar",home/"Android/Sdk/platforms/android-30/android.jar"])
    gson=jar_arg(a.gson,"GSON_JAR",list((sdk/"tools/lib").glob("gson*.jar"))+list((home/".gradle/caches/modules-2/files-2.1/com.google.code.gson/gson").glob("*/*/*.jar"))+list((home/".m2/repository/com/google/code/gson/gson").glob("*/*.jar")))
    npaths=[a.nano,os.environ.get("NANOHTTPD_JAR")]+list((home/".gradle/caches/modules-2/files-2.1/org.nanohttpd/nanohttpd").glob("*/*/*.jar"))+list((home/".m2/repository/org/nanohttpd/nanohttpd").glob("*/*.jar"))
    # Existing offline fixture jar on the development Mac; only accept its known digest.
    import hashlib
    for candidate in Path("/tmp").glob("lumiprobe-*/nano.jar"):
        if candidate.is_file() and hashlib.sha256(candidate.read_bytes()).hexdigest()=="de864c47818157141a24c9acb36df0c47d7bf15b7ff48c90610f3eb4e5df0e58":npaths.append(candidate)
    nano=first(npaths,"NanoHTTPD 2.3.1 (NANOHTTPD_JAR or --nano)")
    with tempfile.TemporaryDirectory(prefix="lumibridge-verify-") as work:
        w=Path(work);out=w/"classes";shim=w/"shim";out.mkdir();shim.mkdir();src=w/"src";fake=w/"fake"
        stubs={}
        stubs[TV+"App"]='''import android.content.SharedPreferences; public class App { static App instance=new App();public static App get(){return instance;}public static final java.lang.ThreadLocal<Boolean> onMain=new java.lang.ThreadLocal<>();public static void post(Runnable r){onMain.set(true);try{r.run();}finally{onMain.remove();}}public SharedPreferences getSharedPreferences(String name,int mode){return Memory.prefs();}private static final java.io.File TEST_DIR=markerDir();private static java.io.File markerDir(){try{java.io.File dir=java.nio.file.Files.createTempDirectory("lumi-jvm-marker-").toFile();dir.deleteOnExit();return dir;}catch(java.io.IOException failed){throw new AssertionError(failed);}}public java.io.File getNoBackupFilesDir(){return TEST_DIR;}}'''
        stubs[TV+"Memory"]='''import android.content.SharedPreferences;import java.lang.reflect.*;import java.util.*;
public class Memory{static final Map<String,Object> map=new HashMap<>();static SharedPreferences prefs(){
return (SharedPreferences)Proxy.newProxyInstance(Memory.class.getClassLoader(),new Class[]{SharedPreferences.class},(p,m,a)->{switch(m.getName()){
case "getAll":return new HashMap<>(map);case "contains":return map.containsKey(a[0]);case "getString":case "getBoolean":return map.getOrDefault(a[0],a[1]);case "edit":Map<String,Object> set=new HashMap<>();return Proxy.newProxyInstance(Memory.class.getClassLoader(),new Class[]{SharedPreferences.Editor.class},(e,f,x)->{switch(f.getName()){case "putString":case "putBoolean":set.put((String)x[0],x[1]);return e;case "remove":set.put((String)x[0],null);return e;case "apply":case "commit":for(Map.Entry<String,Object> v:set.entrySet())if(v.getValue()==null)map.remove(v.getKey());else map.put(v.getKey(),v.getValue());return f.getName().equals("commit")?Boolean.TRUE:null;}throw new AssertionError(f);});}throw new AssertionError(m);});}}'''
        stubs[TV+"impl.Callback"]='public class Callback{public void start(){}public void success(){}public void error(){}public void error(String msg){}}'
        stubs[TV+"bean.Site"]='import java.util.*;public class Site{String api="csp_Test",jar="fixture.jar";public String getApi(){return api;}public String getJar(){return jar;}public void setApi(String a){api=a;}public void setJar(String j){jar=j;}public Integer getDanmaku(){return 1;}public Style getStyle(){return new Style("rect",0.75f);}public String getName(){return "fixture";}public String getKey(){return "fixture";}public boolean isSearchable(){return true;}public static boolean quickEnabled=false;public boolean isQuickSearch(){return quickEnabled;}public boolean isChangeable(){return false;}public boolean isIndex(){return true;}public long getTimeout(){return 12501L;}public List<String> getCategories(){return Arrays.asList("电影","电视剧","电影","bad\\ncategory",null,"  ");}public Integer getType(){return 3;}public boolean isHide(){return false;}}'
        stubs[TV+"bean.Result"]=r'''import java.util.*;public class Result{
String json;List<Vod> list=Collections.emptyList();public Url url=new Url();public String flag="fixture",playUrl="";public Drm drm;public boolean parse;public int jx;public List<Danmaku> commentOverrides;
public Result(String data){json=data;}public Result(String data,List<Vod> vods){json=data;list=vods;}
public static Result fromObject(org.json.JSONObject data){Result r=new Result(data.toString());com.google.gson.JsonObject j=new com.google.gson.JsonParser().parse(data.toString()).getAsJsonObject();r.url.values=new ArrayList<>();r.url.values.add(new Value("fixture",j.get("url").getAsString()));r.parse=j.has("parse")&&j.get("parse").getAsInt()==1;if(j.has("danmaku")){r.commentOverrides=new ArrayList<>();for(com.google.gson.JsonElement item:j.getAsJsonArray("danmaku")){com.google.gson.JsonObject x=item.getAsJsonObject();r.commentOverrides.add(new Danmaku(x.get("name").getAsString(),x.get("url").getAsString()));}}return r;}
public List<Vod> getList(){return list;}public List<Vod> getSearchRawList(){return list;}public Integer getPageCount(){return 0;}public boolean isAiTopicsPartial(){return false;}public Url getUrl(){return url;}public String getRealUrl(){return playUrl+url.v();}public String getPlayUrl(){return playUrl;}public String getFlag(){return flag;}
public String getFormat(){return "video/mp4";}public Long getPosition(){return 1234L;}public String getArtwork(){return "https://media.invalid/art.png";}public Drm getDrm(){return drm;}
public List<Sub> getSubs(){return Collections.singletonList(new Sub());}public boolean needParse(){return parse||jx==1;}public boolean isUseParse(){return !com.fongmi.android.tv.api.config.VodConfig.parsers.isEmpty()&&(playUrl.isEmpty()&&com.fongmi.android.tv.api.config.VodConfig.flags.contains(flag)||jx==1);}
public Map<String,String> getHeader(){Map<String,String> h=new LinkedHashMap<>();h.put("User-Agent","Fixture");h.put("rEfErEr","https://origin.invalid/video");h.put("Origin","https://origin.invalid");h.put("Cookie","media=fixture");h.put("Accept","video/*");h.put("Accept-Language","zh-CN");h.put("X-Requested-With","Fixture");h.put("Authorization","private");h.put("X-Private","private");return h;}
public List<Danmaku> getDanmaku(){return commentOverrides!=null?commentOverrides:Arrays.asList(new Danmaku("fixture comment","https://comments.invalid/a"),new Danmaku("duplicate","https://comments.invalid/a"),new Danmaku("https://private.invalid/token","https://comments.invalid/b"),new Danmaku("illegal","file:///private"));}public String toString(){return json;}}'''
        stubs[TV+"bean.Vod"]=r'''import java.util.*;public class Vod{List<Flag> flags;boolean folder,action;public Vod(List<Flag> f){this(f,false,false);}public Vod(List<Flag> f,boolean folder,boolean action){flags=f;this.folder=folder;this.action=action;}public List<Flag> getFlags(){return flags;}public boolean isFolder(){return folder;}public boolean isAction(){return action;}public Style getStyle(){return folder?new Style("list",1):new Style("rect",0.75f);}}'''
        stubs[TV+"bean.Value"]='public class Value {String n,v;public Value(String n,String v){this.n=n;this.v=v;}}'
        stubs[TV+"bean.Url"]='import java.util.*;public class Url{public List<Value> values=new ArrayList<>(Arrays.asList(new Value("720p","http://127.0.0.1:9978/proxy?file=safe"),new Value("1080p","https://media.invalid/other.mp4")));public int position;public List<Value> getValues(){return values;}public int getPosition(){return position;}public String v(){return v(position);}public String v(int i){return i<values.size()?values.get(i).v:"";}public String n(int i){return i<values.size()?values.get(i).n:"";}public boolean isEmpty(){return values.isEmpty()||v().isEmpty();}public Url set(int i){position=i;return this;}}'
        stubs[TV+"bean.Style"]='public class Style{String type;float ratio;public Style(String t,float r){type=t;ratio=r;}public String getType(){return type;}public float getRatio(){return ratio;}}'
        stubs[TV+"bean.Sub"]='public class Sub{public String getUrl(){return "https://subtitle.invalid/test.vtt";}public String getName(){return "简中";}public String getLang(){return "zh";}public String getFormat(){return "vtt";}public int getFlag(){return 2;}}'
        stubs[TV+"bean.Drm"]='public class Drm{}'
        stubs["org.json.JSONObject"]='public class JSONObject{String value;public JSONObject(String x){value=x;}public String toString(){return value;}}'
        stubs[TV+"bean.Flag"]='import java.util.*;public class Flag{String flag,show;List<Episode> episodes;public Flag(String f,String n,List<Episode> e){flag=f;show=n;episodes=e;}public String getFlag(){return flag;}public String getShow(){return show;}public List<Episode> getEpisodes(){return episodes;}}'
        stubs[TV+"bean.Episode"]='public class Episode{String name,desc,url;public Episode(String n,String u){this(n,"",u);}public Episode(String n,String d,String u){name=n;desc=d;url=u;}public String getName(){return name;}public String getDesc(){return desc==null?"":desc;}public String getUrl(){return url;}}'
        stubs[TV+"bean.Config"]="public class Config{}"
        stubs[TV+"bean.EpgData"]='public class EpgData{long start,end;public void setStartTime(long v){start=v;}public void setEndTime(long v){end=v;}public long getStartTime(){return start;}public long getEndTime(){return end;}}'
        stubs[TV+"bean.Catchup"]=r'''import java.time.*;import java.time.format.*;public class Catchup{
public String type="",days="",regex="",replace="",source="";
public static Catchup PLTV(){Catchup c=new Catchup();c.type="append";c.days="7";c.regex="/PLTV/";c.replace="/PLTV/,/TVOD/";c.source="?playseek=${(b)yyyyMMddHHmmss}-${(e)yyyyMMddHHmmss}";return c;}
public String getType(){return type;}public String getDays(){return days;}public String getRegex(){return regex;}public String getReplace(){return replace;}public String getSource(){return source;}public boolean isEmpty(){return source.isEmpty();}
public String lumiFormat(String url,EpgData d,ZoneId zone){String s=source.replace("{utc:}",String.valueOf(d.start/1000)).replace("{utcend:}",String.valueOf(d.end/1000));java.util.regex.Matcher m=java.util.regex.Pattern.compile("\\$?\\{(.*?)\\}").matcher(s);while(m.find()){String t=m.group(1);if(t.startsWith("(b)")||t.startsWith("(e)")){long n=t.startsWith("(b)")?d.start:d.end;String f=t.substring(3);s=s.replace(m.group(),f.equals("timestamp")?String.valueOf(n/1000):DateTimeFormatter.ofPattern(f).format(Instant.ofEpochMilli(n).atZone(zone)));}}if(type.equals("default"))return s;if(!replace.isEmpty()){String[] p=replace.split(",",2);url=url.replaceAll(p[0],p[1]);}return url+(url.contains("?")?s.replace("?","&"):s);}
}'''
        stubs[TV+"api.Decoder"]='public class Decoder{public static String decodeConfig(String url,String raw){return raw;}}'
        stubs[TV+"bean.Danmaku"]='public class Danmaku{String name,url;public Danmaku(String n,String u){name=n;url=u;}public String getName(){return name;}public String getUrl(){return url;}public boolean isNamed(){return !name.contains("://");}}'
        stubs[TV+"bean.Rule"]='import java.util.*;public class Rule{public String getName(){return "ad";}'+''.join('public List<String> get'+x+'(){return Collections.emptyList();}' for x in ['Hosts','Regex','Exclude','Script'])+'}'
        stubs[TV+"bean.Parse"]=r'''import java.util.*;public class Parse{
final int type;final String name,url;final Ext ext=new Ext();
public Parse(){this(1,"fixture","https://parser.invalid/jx?url=");}public Parse(int t,String n,String u){type=t;name=n;url=u;}
public String getName(){return name;}public String getUrl(){return url;}public Integer getType(){return type;}public Map<String,String> getHeader(){return ext.header;}public Ext getExt(){return ext;}
public String extUrl(){return url;}public HashMap<String,String> mixMap(){HashMap<String,String> m=new HashMap<>();m.put("url",url);return m;}
public static class Ext{public List<String> flags=new ArrayList<>();public Map<String,String> header=new LinkedHashMap<>();public List<String> getFlag(){return flags;}}}'''
        stubs[TV+"bean.Live"]=r'''import java.util.*;public class Live{
public boolean dynamic,pass;public transient boolean rawInline,rawRestricted,projectionProven=true;public String overrideUrl,overrideName,overrideEpg,overrideZone,overrideJar;public Catchup rule=new Catchup();public List<Group> groups=new ArrayList<>();public Live(){this(false);}public Live(String n,String u){this(false);groups.clear();overrideName=n;overrideUrl=u;}public Live(boolean d){dynamic=d;if(!dynamic)groups.addAll(Arrays.asList(new Group(false),new Group(true),new Group(false,true)));}
public static Live objectFrom(com.google.gson.JsonElement data,String jar){
 boolean inline=com.fongmi.android.tv.server.process.LumiLiveBridge.rawInline(data);
 try{
  com.google.gson.JsonObject row=data.getAsJsonObject();
  boolean d=row.has("dynamic")?row.get("dynamic").getAsBoolean():row.has("api")&&!row.get("api").getAsString().isEmpty();
  Live live=new Live(d);live.groups.clear();live.rawInline=inline;live.rawRestricted=com.fongmi.android.tv.server.process.LumiLiveBridge.rawRestricted(data,true);
  if(row.has("url"))live.overrideUrl=row.get("url").getAsString();else if(row.has("overrideUrl"))live.overrideUrl=row.get("overrideUrl").getAsString();
  if(row.has("name"))live.overrideName=row.get("name").getAsString();else if(row.has("overrideName"))live.overrideName=row.get("overrideName").getAsString();
  if(row.has("jar"))live.overrideJar=row.get("jar").getAsString();else if(row.has("overrideJar"))live.overrideJar=row.get("overrideJar").getAsString();
  if(row.has("epg"))live.overrideEpg=row.get("epg").getAsString();else if(row.has("overrideEpg"))live.overrideEpg=row.get("overrideEpg").getAsString();
  if(row.has("timeZone"))live.overrideZone=row.get("timeZone").getAsString();else if(row.has("overrideZone"))live.overrideZone=row.get("overrideZone").getAsString();
  if(row.has("catchup"))live.rule=new com.google.gson.Gson().fromJson(row.get("catchup"),Catchup.class);else if(row.has("rule"))live.rule=new com.google.gson.Gson().fromJson(row.get("rule"),Catchup.class);
  if(row.has("groups")&&!row.get("groups").isJsonNull())live.groups=Group.arrayFrom(row.get("groups").toString());
  if(inline)com.fongmi.android.tv.server.process.LumiLiveBridge.retainRawGroups(row.get("groups"),live.groups);
  return live;
 }catch(RuntimeException failed){Live live=new Live(false);live.groups.clear();live.rawInline=inline;live.rawRestricted=true;return live;}
}
public boolean lumiInlineDeclared(){return rawInline;}public boolean lumiRemoteRestricted(){return rawRestricted||isPass();}public boolean lumiRemoteProjectionSafe(){return projectionProven;}public void lumiRemoteProjection(boolean b){projectionProven=b;}
public String getName(){return overrideName!=null?overrideName:dynamic?"动态直播":"公开直播";}public String getUrl(){return overrideUrl!=null?overrideUrl:dynamic?"https://fixture.invalid/live-input":"";}public String getApi(){return dynamic?"csp_LiveFixture":"";}public String getExt(){return dynamic?"private-fixture-ext":"";}public String getJar(){return overrideJar==null?(dynamic?"fixture.jar":""):overrideJar;}public String getUa(){return "";}public String getReferer(){return "";}public String getOrigin(){return "";}public String getEpg(){return overrideEpg==null?"":overrideEpg;}public String getTimeZone(){return overrideZone==null?"Asia/Shanghai":overrideZone;}public java.time.ZoneId getZoneId(){return java.time.ZoneId.of(getTimeZone());}
public Map<String,String> getHeader(){return null;}public Catchup getCatchup(){return rule;}public List<Group> getGroups(){return groups;}public boolean isPass(){return pass;}public void setPass(boolean b){pass=b;}
}'''
        stubs[TV+"bean.Group"]=r'''import java.util.*;public class Group{
boolean locked,keep;transient boolean rawRestricted;List<Channel> channels;String name="local",password="protected";
public static Group create(String name,boolean pass){String[] pieces=name.split("_",2);Group group=new Group(!pass&&pieces.length>1,false,new ArrayList<>());group.name=pieces[0];if(pieces.length>1)group.password=pieces[1];return group;}
public Group(boolean b){this(b,false);}public Group(boolean b,boolean k){this(b,k,Collections.singletonList(new Channel()));}
public Group(boolean b,boolean k,List<Channel> c){locked=b;keep=k;channels=c;}
public boolean isKeep(){return keep;}public boolean isHidden(){return locked;}
public void lumiRestrictRemote(){rawRestricted=true;}public boolean lumiRemoteRestricted(){return rawRestricted||isHidden()||!getPass().isEmpty();}
public static List<Group> arrayFrom(String text){
 com.google.gson.JsonArray raw=new com.google.gson.JsonParser().parse(text).getAsJsonArray();List<Group> out=new ArrayList<>();
 for(com.google.gson.JsonElement e:raw){
  if(e.isJsonNull()){out.add(null);continue;}
  com.google.gson.JsonObject o=e.getAsJsonObject();
  com.google.gson.JsonElement pass=o.get("pass");boolean locked=pass!=null&&pass.isJsonPrimitive()&&!pass.getAsString().isEmpty();
  Group group=new Group(locked,false,new ArrayList<>());
  if(o.has("name"))group.name=o.get("name").getAsString();
  if(o.has("channel")&&!o.get("channel").isJsonNull())for(com.google.gson.JsonElement c:o.getAsJsonArray("channel"))if(c.isJsonObject()){
    Channel ch=new Channel();com.google.gson.JsonObject v=c.getAsJsonObject();
    if(v.has("tvgId"))ch.rawId=v.get("tvgId").getAsString();
    if(v.has("name"))ch.name=v.get("name").getAsString();
    if(v.has("epg"))ch.epg=v.get("epg").getAsString();
    if(v.has("catchup"))ch.rule=new com.google.gson.Gson().fromJson(v.get("catchup"),Catchup.class);
    if(v.has("urls")){ch.urls=new ArrayList<>();for(com.google.gson.JsonElement u:v.getAsJsonArray("urls"))ch.urls.add(u.getAsString());}
    group.channels.add(ch);
  }
  out.add(group);
 }
 com.fongmi.android.tv.server.process.LumiLiveBridge.retainRawGroups(text,out);return out;
}
public List<Channel> getChannel(){return channels;}public String getName(){return name;}public String getPass(){return locked?password:"";}
}'''
        stubs[TV+"bean.Channel"]=r'''import java.util.*;public class Channel{
public boolean dynamic,drm,interactive;public int index;public String rawId="",name="fixture channel",epg="";public Catchup rule=new Catchup();public List<String> urls;
public Channel(){this(false,false,false);}public Channel(boolean d,boolean p,boolean i){dynamic=d;drm=p;interactive=i;urls=d?new ArrayList<>(Arrays.asList("https://media.invalid/live0.m3u8","http://127.0.0.1:9978/proxy?file=scoped-live")):new ArrayList<>(Collections.singletonList("https://media.example/own.m3u8"));}
public static Channel create(String n){Channel c=new Channel();c.name=n;c.urls.clear();return c;}public void setTvgId(String id){rawId=id;}
public static Channel create(Channel o){Channel c=new Channel(o.dynamic,o.drm,o.interactive);c.index=o.index;c.rawId=o.rawId;c.name=o.name;c.epg=o.epg;c.rule=o.rule;c.urls=new ArrayList<>(o.urls);return c;}
public String getName(){return name;}public String getNumber(){return "1";}public String getFormat(){return "application/x-mpegURL";}public Integer getParse(){return 0;}public String getClick(){return interactive?"private action":"";}
public Drm getDrm(){return drm?new Drm():null;}public String lumiDeclaredTvgId(){return rawId;}public String getTvgId(){return rawId.isEmpty()?getTvgName():rawId;}public String getTvgName(){return name;}public String getLogo(){return "fixture";}public String getEpg(){return epg;}public String getUa(){return "fixture";}public String getOrigin(){return "fixture";}public String getReferer(){return "fixture";}
public Map<String,String> getHeader(){return null;}public Catchup getCatchup(){return rule;}
public List<String> getUrls(){return urls;}public void setUrls(List<String> value){urls=value;}
public String getCurrent(){return urls.get(index);}public void setIndex(int i){index=i;}public String getLine(){return "线路 "+(index+1);}
}'''
        stubs[TV+"api.config.VodConfig"]='''import java.util.*;import com.fongmi.android.tv.bean.*;public class VodConfig{static VodConfig v=new VodConfig();public static VodConfig get(){return v;}public static boolean empty=false;public static int restores;public static long revision=0;public static long getDiscoveryRevision(){return revision;}public static String url="https://fixtures.example/one";public VodConfig init(){return this;}public VodConfig preferSaved(){return this;}public void load(com.fongmi.android.tv.impl.Callback c){restores++;empty=false;c.success();}public static String getUrl(){return url;}public List<Site> getSites(){return empty?Collections.emptyList():Arrays.asList(null,new Site());}public static List<String> flags=new ArrayList<>();public static List<Parse> parsers=new ArrayList<>(Arrays.asList(new Parse(0,"网页解析","https://web.invalid/?url="),new Parse(1,"JSON解析","https://parser.invalid/jx?url="),new Parse(2,"扩展解析","Fixture"),new Parse(3,"混合解析","Fixture"),new Parse(4,"神解析","")));public List<Parse> getParses(){return parsers;}public List<Parse> getParses(int type,String flag){List<Parse> result=new ArrayList<>();for(Parse p:parsers)if(p.getType()==type)result.add(p);return result;}public List<Rule> getRules(){return Collections.emptyList();}}'''
        stubs[TV+"api.loader.BaseLoader"]=r'''import java.util.*;public class BaseLoader{public static String hash,lastJar,lastParser,lastFlag,unavailableJar;public static int liveProxyCalls;public Object[] lumiLiveProxyFor(String name,String api,String ext,String jar,Map<String,String> params){lastJar=jar;liveProxyCalls++;return new Object[]{"fixture-live-proxy"};}static final BaseLoader b=new BaseLoader();public static BaseLoader get(){return b;}public String loadedHash(String j){return j.equals(unavailableJar)?null:hash;}public com.github.catvod.crawler.Spider lumiLoadedLiveSpider(String name,String api,String ext,String jar){lastJar=jar;if(hash==null)throw new AssertionError("unloaded");return new com.github.catvod.crawler.Spider();}public org.json.JSONObject lumiJsonExtFor(String jar,String parser,LinkedHashMap<String,String> jxs,String web){lastJar=jar;lastParser=parser;return new org.json.JSONObject("{\"url\":\"https://media.invalid/parser.mp4\",\"danmaku\":[{\"name\":\"parser candidate\",\"url\":\"https://comments.invalid/c\"},{\"name\":\"duplicate\",\"url\":\"https://comments.invalid/a\"},{\"name\":\"private\",\"url\":\"http://127.0.0.1/proxy\"}]}");}public org.json.JSONObject lumiJsonExtMixFor(String jar,String flag,String parser,String name,LinkedHashMap<String,HashMap<String,String>> jxs,String web){lastJar=jar;lastParser=parser;lastFlag=flag;return new org.json.JSONObject("{\"url\":\"https://media.invalid/mix.mp4\"}");}}'''
        stubs[TV+"api.config.LiveConfig"]=r'''import java.util.*;import com.fongmi.android.tv.bean.Live;public class LiveConfig{public static String override;public static boolean dynamic;public static List<Live> fixtureLives;static final LiveConfig instance=new LiveConfig();public static LiveConfig get(){return instance;}public int getLoad(){return 1;}public boolean lumiRemoteIdle(){return true;}public static String getUrl(){return override==null?VodConfig.getUrl():override;}public List<Live> getLives(){return fixtureLives!=null?fixtureLives:dynamic?Arrays.asList(new Live(),new Live(true)):Collections.singletonList(new Live());}}'''
        stubs["com.github.catvod.crawler.Spider"]='public class Spider{public static String lastLive,payload="# synthetic";public String liveContent(String url){lastLive=url;return payload;}}'
        stubs[TV+"api.parser.LiveParser"]=r'''import java.util.*;import com.fongmi.android.tv.bean.*;public class LiveParser{
public static void lumiBoundedText(Live live,String txt)throws Exception{com.fongmi.android.tv.server.process.LumiLiveBridge.checkText(txt);live.lumiRemoteProjection(false);if(txt.trim().startsWith("[")||txt.trim().startsWith("{")){live.getGroups().addAll(Group.arrayFrom(txt));for(Group g:live.getGroups())if(g!=null)for(Channel c:g.getChannel())if(c.rule.isEmpty())c.rule=live.rule;live.lumiRemoteProjection(true);return;}live.getGroups().add(new Group(false,false,Arrays.asList(new Channel(true,false,false),new Channel(true,true,false),new Channel(true,false,true))));live.getGroups().add(new Group(true));live.getGroups().add(new Group(false,true));live.lumiRemoteProjection(true);}
public static void text(Live live,String txt){
 if(!live.getGroups().isEmpty())return;live.lumiRemoteProjection(false);Channel channel=null;
 for(String line:txt.split("\n")){
  if(line.startsWith("#EXTINF:")){
   int i=line.indexOf("group-title=\"");if(i<0)continue;int begin=i+13,end=line.indexOf('"',begin);String groupName=line.substring(begin,end);
   Group wanted=Group.create(groupName,live.isPass()),group=null;
   for(Group g:live.getGroups())if(g.getName().equals(wanted.getName())){group=g;break;}
   if(group==null){group=wanted;live.getGroups().add(group);}
   String name=line.substring(line.lastIndexOf(',')+1);channel=null;
   for(Channel c:group.getChannel())if(c.getName().equals(name)){channel=c;break;}
   if(channel==null){channel=Channel.create(name);group.getChannel().add(channel);}
  }else if(!line.startsWith("#")&&channel!=null&&line.contains("://"))channel.getUrls().add(line);
 }
}
}'''
        stubs[TV+"api.LiveApi"]='import java.util.*;import com.fongmi.android.tv.bean.*;public class LiveApi{public static int lastLine=-1;public static Result getUrl(Channel ch){lastLine=ch.index;Result r=new Result("{}");r.url.values=new ArrayList<>();r.url.values.add(new Value("line",ch.getCurrent()));return r;}}'
        stubs[TV+"source.SourceManager"]='''import com.fongmi.android.tv.bean.Config;import com.fongmi.android.tv.impl.Callback;public class SourceManager {public static int changes=0,reloads=0;public static boolean failReload;public static String lastSavedURL;public static boolean busy(){return false;}public static Config save(String name,String url){lastSavedURL=url;return new Config();}public static void reload(Config conf,Callback c){reloads++;if(failReload){c.error("fixture-failed");return;}activate(conf,c);}public static void activate(Config conf,Callback c){if(!Boolean.TRUE.equals(com.fongmi.android.tv.App.onMain.get()))throw new AssertionError("not main");changes++;com.fongmi.android.tv.server.process.LumiTrace.associate(com.fongmi.android.tv.api.config.VodConfig.get());c.start();
try(com.fongmi.android.tv.server.process.LumiTrace.Scope sc=com.fongmi.android.tv.server.process.LumiTrace.config(com.fongmi.android.tv.api.config.VodConfig.get())){
com.fongmi.android.tv.server.process.LumiTrace.phase("fetch");
try(com.fongmi.android.tv.server.process.LumiTrace.Span span=com.fongmi.android.tv.server.process.LumiTrace.span("jar_download")){span.success();}
com.fongmi.android.tv.server.process.LumiTrace.cache("artifact_validated",true);sc.success();}c.success();}}'''
        stubs[TV+"server.Server"]='''public class Server {public static Server get(){return new Server();}public String getLanAddress(){return "http://192.168.1.4:9978";}public boolean ensureRunning(){return false;}}'''
        stubs[TV+"server.impl.Process"]='''import java.util.Map;import fi.iki.elonen.NanoHTTPD.*;public interface Process{boolean isRequest(IHTTPSession s,String uri);Response doResponse(IHTTPSession s,String uri,Map<String,String> files);}'''
        stubs[TV+"api.SiteApi"]=r'''import java.util.*;import java.io.IOException;import com.fongmi.android.tv.bean.*;import com.fongmi.android.tv.server.process.LumiPlayerEvidence;public class SiteApi{
public static boolean lastQuick;
public static volatile String lastPlayFlag,lastPlayId;
public static volatile int lastPlayCount;
public static volatile boolean playInProgress;public static volatile Integer lastQuality;
public static volatile java.util.concurrent.CountDownLatch entered29,release29;
public static Result lumiPlayerContent(String k,String f,String p,Integer quality)throws Exception{lastQuality=quality;Result value=playerContent(k,f,p);value.flag=f;com.fongmi.android.tv.server.process.LumiMediaContract.chooseQuality(value,quality);if(p.equals("fixture-drm"))value.drm=new Drm();if(p.equals("fixture-jx"))value.jx=1;if(p.equals("fixture-parse"))value.parse=true;if(p.equals("fixture-play-prefix"))value.playUrl="https://prefix.invalid/";if(p.equals("fixture-named-parser")){value.parse=true;value.playUrl="parse:JSON解析";}if(p.equals("fixture-unknown-parser")){value.parse=true;value.playUrl="json:https://private.invalid/token?url=";}return value;}
public static final String DETAIL_FLAG="fixture+%&=汉";
public static final String DETAIL_ID="  http://127.0.0.1:9978/proxy?file=a+b%25&v=#x$汉  ";
public static final String DETAIL_VOD_ID="  http://127.0.0.1:9978/provider?id=vod+%25  ";
public static Result playerContent(String k,String f,String p)throws Exception{
lastPlayFlag=f;lastPlayId=p;lastPlayCount++;
if(p.equals("fixture-refusal"))throw LumiPlayerEvidence.provider(new IOException("Source response unavailable",new IOException("https://private.invalid/x?secret=token")), "403","403","","请您先验证接口",false);
if(p.equals("fixture-extract"))throw LumiPlayerEvidence.mark(new IOException("hidden source"),"source_extract","plugin_extract_failed");
if(p.equals("fixture-schema"))throw LumiPlayerEvidence.mark(new IOException("hidden provider"),"provider_response","plugin_response_schema");
if(p.equals("fixture-activity-query"))com.fongmi.android.tv.server.process.LumiUiBoundary.activityDenied();
if(p.equals("fixture-interface"))com.fongmi.android.tv.server.process.LumiUiBoundary.actionDenied();
if(p.equals("fixture-async-interface")){
    java.util.concurrent.Callable<String> inherited=com.fongmi.android.tv.server.process.LumiUiBoundary.carry(()->{com.fongmi.android.tv.server.process.LumiUiBoundary.actionDenied();return "no UI";});
    java.util.concurrent.FutureTask<String> async=new java.util.concurrent.FutureTask<>(inherited);new Thread(async).start();async.get();
}
if(p.equals("fixture-revision"))com.fongmi.android.tv.api.config.VodConfig.revision++;
if(p.equals("fixture-slow")){playInProgress=true;try{Thread.sleep(1500);}finally{playInProgress=false;}}
if(p.equals("fixture-stuck29")){entered29.countDown();for(;;)try{release29.await();break;}catch(InterruptedException ignored){}}
if(p.equals("fixture-ordinary-io29"))throw new IOException("ordinary synthetic transport failure");
return new Result("{}");}
public static Result homeContent(Site s){return new Result("{}");}
public static Result categoryContent(String k,String t,String p,boolean f,HashMap<String,String> x){if(x==null)throw new AssertionError();if(t.equals("plugin-tls"))throw new IllegalStateException("private https://opaque.invalid/secret?token=fixture",new javax.net.ssl.SSLHandshakeException("secret cookie"));if(t.equals("plugin-failure"))throw new IllegalStateException("private address",new NoClassDefFoundError("fixture"));return new Result("{\"filters\":"+x.size()+"}");}
public static Result detailContent(String k,String id){
com.google.gson.JsonObject row=new com.google.gson.JsonObject();
row.addProperty("vod_id",DETAIL_VOD_ID);row.addProperty("vod_name","Fixture VOD");row.addProperty("vod_pic","http://127.0.0.1:9978/proxy?file=poster");row.addProperty("vod_play_from","  old  ");row.addProperty("vod_play_url","旧$http://127.0.0.1:9978/different");
com.google.gson.JsonArray array=new com.google.gson.JsonArray();array.add(row);com.google.gson.JsonObject item=new com.google.gson.JsonObject();item.add("list",array);
List<Episode> episodes=id.equals("fixture-desc")?Arrays.asList(new Episode("第1集","1080p · 42分钟",DETAIL_ID),new Episode("第2集","", " fixture-empty-desc "),new Episode("第3集","https://private.invalid/path?token=fixture"," fixture-url-desc "),new Episode("第4集","desc"+(char)0x202e," fixture-format-desc "),new Episode("第5集","desc"+(char)1," fixture-control-desc "),new Episode("第6集",String.join("",Collections.nCopies(257,"x"))," fixture-long-desc "),new Episode("第7集","www.private.invalid"," fixture-host-desc "),new Episode("第8集","desc"+(char)0x2028," fixture-line-desc ")):Collections.singletonList(new Episode("第1集",DETAIL_ID));
List<Flag> flags=id.equals("fixture-empty")?Collections.emptyList():Collections.singletonList(new Flag(DETAIL_FLAG,"线路展示名",episodes));
if(id.equals("fixture-action"))row.addProperty("action","<private executable fixture>");
return new Result(item.toString(),Collections.singletonList(new Vod(flags,id.equals("fixture-folder"),id.equals("fixture-action"))));}
public static Result searchContent(Site s,String term,boolean quick,String page){lastQuick=quick;return new Result("{}");}}'''
        # Compile the dedicated HTTP client's call surface against strict JVM-only upstream API stubs.
        # No test may perform a real HTTP call. The independent APK build compiles actual OkHttp.
        stubs["okhttp3.Authenticator"]='public interface Authenticator {Authenticator NONE=new Authenticator(){};}'
        stubs["okhttp3.CookieJar"]='public interface CookieJar {CookieJar NO_COOKIES=new CookieJar(){};}'
        stubs["okhttp3.Request"]='public class Request {final String url;Request(String u){url=u;}public static class Builder{String u;public Builder url(String u){this.u=u;return this;}public Builder header(String k,String v){return this;}public Builder get(){return this;}public Request build(){return new Request(u);}}}'
        stubs["okhttp3.ResponseBody"]='public class ResponseBody{final byte[] bytes;ResponseBody(String s){bytes=s.getBytes(java.nio.charset.StandardCharsets.UTF_8);}public long contentLength(){return bytes.length;}public java.io.InputStream byteStream(){return new java.io.ByteArrayInputStream(bytes);}}'
        stubs["okhttp3.Response"]='public class Response implements java.io.Closeable{final String value;Response(String v){value=v;}public int code(){return value==null?503:200;}public ResponseBody body(){return value==null?null:new ResponseBody(value);}public void close(){}}'
        stubs["okhttp3.Call"]='public interface Call {Response execute() throws java.io.IOException;}'
        stubs["okhttp3.ConnectionPool"]='public class ConnectionPool {public void evictAll(){}}'
        stubs["okhttp3.Dispatcher"]='public class Dispatcher {public java.util.concurrent.ExecutorService executorService(){return java.util.concurrent.Executors.newSingleThreadExecutor();}}'
        stubs["okhttp3.OkHttpClient"]='public class OkHttpClient {public static class Builder{public Builder followRedirects(boolean b){return this;}public Builder followSslRedirects(boolean b){return this;}public Builder authenticator(Authenticator a){return this;}public Builder proxyAuthenticator(Authenticator a){return this;}public Builder cookieJar(CookieJar c){return this;}public Builder connectTimeout(long t,java.util.concurrent.TimeUnit u){return this;}public Builder readTimeout(long t,java.util.concurrent.TimeUnit u){return this;}public Builder callTimeout(long t,java.util.concurrent.TimeUnit u){return this;}public Builder retryOnConnectionFailure(boolean b){return this;}public OkHttpClient build(){awaitBuildFixture();return new OkHttpClient();}}public static final java.util.Map<String,String> fixtures=new java.util.HashMap<>();public static volatile int calls;public static volatile java.util.concurrent.CountDownLatch builderEntered,builderRelease;static void awaitBuildFixture(){java.util.concurrent.CountDownLatch entered=builderEntered,release=builderRelease;if(entered!=null&&release!=null){entered.countDown();for(;;)try{release.await();break;}catch(InterruptedException ignored){}}}public Call newCall(Request r){if(!fixtures.containsKey(r.url))throw new AssertionError("network disabled");return ()->{calls++;return new Response(fixtures.get(r.url));};}public ConnectionPool connectionPool(){return new ConnectionPool();}public Dispatcher dispatcher(){return new Dispatcher();}}'
        classpath=os.pathsep.join(map(str,[android,gson,nano]));javac=str(jdk/"bin/javac")
        sources=[write(src,k,v) for k,v in stubs.items()]+[str(p) for p in sorted(HERE.glob("Lumi*.java"))]
        subprocess.run([javac,"--release","8","-encoding","UTF-8","-cp",classpath,"-d",str(out)]+sources,check=True)
        print("PASS: all production Lumi*.java compiled with JDK 17 + real API 30 android.jar + Gson + NanoHTTPD.",flush=True)
        fakes={"android.util.Base64":'''public class Base64{public static final int DEFAULT=0,URL_SAFE=8,NO_WRAP=2,NO_PADDING=1;public static byte[] decode(String s,int f){return ((f&URL_SAFE)!=0?java.util.Base64.getUrlDecoder():java.util.Base64.getDecoder()).decode(s);}public static String encodeToString(byte[] d,int f){java.util.Base64.Encoder e=(f&URL_SAFE)!=0?java.util.Base64.getUrlEncoder():java.util.Base64.getEncoder();return ((f&NO_PADDING)!=0?e.withoutPadding():e).encodeToString(d);}}''',
               "android.os.Handler":'import java.util.*; public class Handler{public final List<Runnable> queue=new ArrayList<>();public Handler(){}public Handler(Looper l){}public boolean post(Runnable r){queue.add(r);return true;}public boolean postDelayed(Runnable r,long ms){queue.add(r);return true;}public void removeCallbacks(Runnable r){queue.removeIf(x->x==r);}public void drain(){while(!queue.isEmpty())queue.remove(0).run();}}',
               "android.os.Build":'public class Build {public static String MODEL="TV fixture";public static class VERSION{public static int SDK_INT=30;}}',"android.os.SystemClock":'public class SystemClock {public static long offset=0;public static long elapsedRealtime(){return offset+java.lang.System.nanoTime()/1000000L;}}'}
        fsrc=[write(fake,k,v) for k,v in fakes.items()];cptest=os.pathsep.join(map(str,[out,gson,nano,android]))
        subprocess.run([javac,"--release","8","-encoding","UTF-8","-d",str(shim),"-cp",cptest]+fsrc+[str(HERE/"BridgeContract.java")],check=True)
        subprocess.run([str(jdk/"bin/java"),"-cp",str(shim)+os.pathsep+cptest,PROC+"BridgeContract"]+(["control29"] if a.focused_control29 else ["live28"] if a.focused_live28 else []),check=True)
if __name__=="__main__":main()

