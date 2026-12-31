"""Install LumiBridge in a *separate* LuckyWDGS/YingShiCang source checkout."""
import argparse
import re
from pathlib import Path
import xml.etree.ElementTree as ET
from tempfile import NamedTemporaryFile
import os

HERE = Path(__file__).resolve().parent
PACKAGE = "com.fongmi.android.tv.server.process"
NAMES = ["LumiSignatures", "LumiDiagnostics", "LumiSources", "LumiTrust", "LumiBridgeService", "LumiBootReceiver", "LumiBridgeActivity"]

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
    planned={}
    g=edit_once(gradle.read_text(), 'applicationId "com.yingshicang.player"', 'applicationId "com.lumi.bridge.tv"')
    planned[gradle]=g # No ABI filter changes: upstream dual ARM split policy remains intact.
    n=nano.read_text()
    anchor='process.add(new com.fongmi.android.tv.server.process.Sources());'
    n=edit_once(n,anchor,'process.add(new '+PACKAGE+'.LumiSources());\n        '+anchor)
    anchor='Map<String, String> files = new HashMap<>();'
    # Must run before NanoHTTPD.parseBody(), so untrusted inputs cannot allocate/spool an
    # unbounded body and origin/token guards precede any upstream configuration operations.
    n=edit_once(n,anchor,'if (url.startsWith("/lumi/")) return new '+PACKAGE+'.LumiSources().doResponse(session, url, java.util.Collections.emptyMap());\n        if (!'+PACKAGE+'.LumiSources.upstreamAllowed(session, url)) return error(Response.Status.FORBIDDEN, "Denied");\n        '+anchor)
    planned[nano]=n
    # Observe exactly the production warmup exception before upstream intentionally swallows it.
    vod=file("app/src/main/java/com/fongmi/android/tv/api/config/VodConfig.java")
    v=vod.read_text()
    begin='String spider = this.spider = Json.safeString(object, "spider");'
    v=edit_once(v,begin,begin+'\n        '+PACKAGE+'.LumiDiagnostics.began(this, spider);')
    caught='} catch (RuntimeException e) {\n            part("jar");'
    v=edit_once(v,caught,caught+'\n            '+PACKAGE+'.LumiDiagnostics.failed(this, spider, e);')
    planned[vod]=v

    m=manifest.read_text();permissions=['FOREGROUND_SERVICE','FOREGROUND_SERVICE_CONNECTED_DEVICE','CHANGE_WIFI_MULTICAST_STATE','RECEIVE_BOOT_COMPLETED','WAKE_LOCK','POST_NOTIFICATIONS']
    for p in permissions:
        if not re.search(r'<uses-permission\b[^>]*android:name="android\.permission\.'+p+r'"',m):
            m=edit_once(m,'    <application','    <uses-permission android:name="android.permission.'+p+'" />\n\n    <application')
    if 'android:label="@string/app_name"' in m:
        m=edit_once(m,'android:label="@string/app_name"','android:label="LumiBridge"')
    elif not re.search(r'<application\b[^>]*android:label="LumiBridge"',m,re.S):raise ValueError("无法确认现有应用名称")
    # Preserve the cloud repository's manifest-merge fix.
    m=edit_once(m, 'tools:replace="android:allowBackup"', 'tools:replace="android:allowBackup,android:label"')
    block=f'''        <!-- LumiBridge 0.5 · runtime LAN pairing; no exported service. -->
        <activity android:name="{PACKAGE}.LumiBridgeActivity" android:exported="true" android:label="LumiBridge">
            <intent-filter><action android:name="android.intent.action.MAIN" /><category android:name="android.intent.category.LAUNCHER" /><category android:name="android.intent.category.LEANBACK_LAUNCHER" /></intent-filter>
        </activity>
        <service android:name="{PACKAGE}.LumiBridgeService" android:exported="false" android:foregroundServiceType="connectedDevice" />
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
    ET.fromstring(leantext);planned[lean]=leantext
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

