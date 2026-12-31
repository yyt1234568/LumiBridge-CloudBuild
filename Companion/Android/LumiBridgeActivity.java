// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.os.*;
import android.provider.Settings;
import android.net.Uri;
import android.widget.*;
import android.graphics.Color;
import com.fongmi.android.tv.api.config.VodConfig;
import java.util.*;
/** Separate Leanback launcher; no touchscreen or Google services required. */
public final class LumiBridgeActivity extends Activity {
    private static final int LOCAL_PLAYBACK=2401;
    private final Handler ui=new Handler(Looper.getMainLooper());private TextView status,code;private Button approveDevice,diagnosticSwitch,diagnosticOpen,pausePlugins,orientation,localExit;private LinearLayout box;private ScrollView scroll;private LumiVerificationWindow verification;
    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private void title(String s,int sp){TextView t=new TextView(this);t.setText(s);t.setTextSize(sp);t.setTextColor(Color.WHITE);box.addView(t);}
    private TextView info(){TextView v=new TextView(this);v.setTextSize(21);v.setTextColor(Color.WHITE);box.addView(v);return v;}
    private Button btn(String s,Runnable r){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setFocusable(true);b.setOnClickListener(v->r.run());box.addView(b);return b;}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);scroll=new ScrollView(this);scroll.setFillViewport(true);box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setBackgroundColor(Color.rgb(19,27,38));scroll.addView(box);setContentView(scroll);layoutFor(getResources().getConfiguration());
        verification=new LumiVerificationWindow(this,this::openRecovery);
        title("LumiBridge · 电视解析节点 0.7.0 (25)",30);status=info();code=info();
        title("新设备配对时只核对一次设备指纹并确认订阅控制权限；之后由该设备自动选择订阅。第三方插件可能在本机运行。仅限可信设备及家庭网。",16);
        btn("开启 / 重启转接服务",()->{LumiTrust.prefs().edit().putBoolean("enabled",true).apply();LumiBridgeService.start(this);}).requestFocus();
        pausePlugins=btn("暂停插件并安全退出",this::pauseOrResume);
        btn("允许安全退出通知（可选）",this::notificationPermission);
        btn("在本机打开官方影视仓界面（手动登录 / 验证 / 播放）",this::openLocalPlayback);
        localExit=btn("确认已关闭本机官方界面，恢复远程解析",this::recoverLocalPlayback);
        orientation=btn("屏幕方向：自动",this::chooseOrientation);
        btn("关闭管理页面（转接服务继续运行）",this::finish);
        btn("刷新 6 位配对码（10 分钟有效）",()->{LumiTrust.refresh();refresh();});
        approveDevice=btn("确认新配对设备的订阅控制权限",this::approveDevice);
        btn("管理旧版设备的可信订阅来源",this::manageSources);
        diagnosticSwitch=btn("详细日志：关闭",()->{
            boolean next=!LumiTrust.prefs().getBoolean("displayDiagnostics",false);
            LumiTrust.prefs().edit().putBoolean("displayDiagnostics",next).apply();refresh();
        });
        diagnosticOpen=btn("查看脱敏诊断报告",()->{
            if(!LumiTrust.prefs().getBoolean("displayDiagnostics",false))return;
            ScrollView sc=new ScrollView(this);TextView report=new TextView(this);report.setTextSize(16);
            report.setText(LumiTrace.localReport());report.setTextIsSelectable(true);sc.addView(report);
            new AlertDialog.Builder(this).setTitle("本机诊断报告（仅临时数据）").setView(sc).setPositiveButton("关闭",null).show();
        });

        btn("管理 / 撤销已配对设备",()->{Map<String,String> devices=LumiTrust.devices();String[] ids=devices.keySet().toArray(new String[0]),names=new String[ids.length];for(int x=0;x<ids.length;x++)names[x]=devices.get(ids[x])+" · "+grantLabel(ids[x]);
            if(names.length==0){Toast.makeText(this,"尚无配对设备",Toast.LENGTH_SHORT).show();return;}
            new AlertDialog.Builder(this).setTitle("选择要撤销的设备").setItems(names,(d,p)->confirm("撤销 "+names[p]+"？",()->LumiTrust.revoke(ids[p]))).setNegativeButton("返回",null).show();});
        btn("撤销全部配对及订阅授权",()->confirm("全部设备将需要重新配对",()->{LumiTrust.revoke(null);LumiTrust.clearApprovals();LumiTrust.refresh();}));
        btn("切换保活模式（默认关闭）",()->{boolean next=!LumiTrust.prefs().getBoolean("wake",false);LumiTrust.prefs().edit().putBoolean("wake",next).apply();refresh();});
        btn("打开系统后台 / 耗电设置",()->{try{startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}catch(RuntimeException unsupported){try{startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}catch(RuntimeException absent){Toast.makeText(this,"该系统没有对应设置，可在电视管家内设置",Toast.LENGTH_LONG).show();}}});
        btn("停止服务并关闭开机启动",()->{LumiTrust.prefs().edit().putBoolean("enabled",false).apply();stopService(new Intent(this,LumiBridgeService.class));refresh();});
        if(!LumiTrust.prefs().contains("enabled")){LumiTrust.prefs().edit().putBoolean("enabled",true).apply();LumiTrust.refresh();}
        if(LumiTrust.prefs().getBoolean("enabled",false))LumiBridgeService.start(this);
        applyOrientation();
    }
    private void openLocalPlayback(){
        if(LumiBridgePause.paused()){Toast.makeText(this,"插件已暂停，请确认安全后手动恢复",Toast.LENGTH_LONG).show();return;}
        new AlertDialog.Builder(this).setTitle("打开本机官方播放界面")
            .setMessage("仅在安卓本机按片源要求完成登录、验证码或播放操作。进入时暂时停止 Apple TV 远程解析与切源；本机可手动改变站点及订阅，电视端旧请求会拒绝或刷新。返回本页后恢复。不会把需要网页交互或 DRM 的结果自动转为电视可播放地址。")
            .setPositiveButton("在本机打开",(d,w)->{
                if(!LumiSources.beginLocalPlayback()){Toast.makeText(this,"还有解析或切源任务，完成后再打开",Toast.LENGTH_LONG).show();return;}
                try{
                    // Both pinned upstream flavors expose this exact same-package activity.
                    Intent nativeUI=new Intent();nativeUI.setClassName(getPackageName(),"com.fongmi.android.tv.ui.activity.HomeActivity");
                    startActivityForResult(nativeUI,LOCAL_PLAYBACK);
                }catch(RuntimeException unavailable){LumiSources.endLocalPlayback();Toast.makeText(this,"当前安卓版本没有可打开的本机播放界面",Toast.LENGTH_LONG).show();}
                refresh();
            }).setNegativeButton("取消",null).show();
    }
    private void recoverLocalPlayback(){
        if(!LumiSources.localPlayback())return;
        new AlertDialog.Builder(this).setTitle("恢复远程解析")
            .setMessage("仅在已完全退出官方影视仓播放/验证界面后确认。若仍在使用，请先返回并关闭该界面。不会主动改变本机订阅或重新执行验证。")
            .setPositiveButton("本机已关闭，恢复",(d,w)->{LumiSources.endLocalPlayback();refresh();})
            .setNegativeButton("取消",null).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==LOCAL_PLAYBACK){LumiSources.endLocalPlayback();refresh();}
    }
    private boolean television(){
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK)==Configuration.UI_MODE_TYPE_TELEVISION;
    }
    private void layoutFor(Configuration c){
        if(box==null)return;
        boolean landscape=c.orientation==Configuration.ORIENTATION_LANDSCAPE;
        // The same scrollable, focusable controls stay attached during rotation.
        int horizontal=c.screenWidthDp>=720?48:landscape?28:20;
        box.setPadding(dp(horizontal),dp(landscape?16:24),dp(horizontal),dp(landscape?16:24));
    }
    private void applyOrientation(){
        int wanted=LumiBridgeOrientation.requested(LumiBridgeOrientation.selected(),television());
        if(getRequestedOrientation()!=wanted)try{setRequestedOrientation(wanted);}catch(RuntimeException unsupported){Toast.makeText(this,"系统未允许强制旋转，可改用自动方向",Toast.LENGTH_SHORT).show();}
    }
    private static String orientationLabel(String mode){
        return "landscape".equals(mode)?"横屏":"portrait".equals(mode)?"竖屏":"自动（跟随系统）";
    }
    private void chooseOrientation(){
        String[] modes={"auto","landscape","portrait"},labels={"自动（跟随系统）","横屏","竖屏"};
        int selected=Arrays.asList(modes).indexOf(LumiBridgeOrientation.selected());
        AlertDialog choose=new AlertDialog.Builder(this).setTitle("屏幕方向")
            .setSingleChoiceItems(labels,selected,(d,i)->{
                if(LumiBridgeOrientation.save(modes[i])){d.dismiss();applyOrientation();refresh();}
                else Toast.makeText(this,"方向设置未保存",Toast.LENGTH_SHORT).show();
            }).setNegativeButton("取消",null).create();
        choose.show();
    }
    private void openRecovery(){
        try{startActivity(new Intent(this,LumiRecoveryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
        catch(RuntimeException blocked){Toast.makeText(this,"请从系统应用列表打开 LumiBridge 安全退出",Toast.LENGTH_LONG).show();}
    }
    private void notificationPermission(){
        // API33+ permission is requested only after the user explicitly taps.
        String permission="android.permission.POST_NOTIFICATIONS";
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{permission},5207);
        else Toast.makeText(this,"通知权限已允许或系统不需额外授权。也可直接打开独立安全退出入口。",Toast.LENGTH_LONG).show();
    }
    private void pauseOrResume(){
        if(LumiBridgePause.paused()){
            confirm("恢复第三方插件？此操作不会直接启动上次片源；下一次由 LumiBox 主动同步订阅后才可能请求插件。",()->{
                boolean saved=LumiBridgePause.resumeLocal();if(saved&&LumiBridgeService.active)LumiBridgeService.start(this);Toast.makeText(this,saved?"已恢复，请在 LumiBox 重新同步":"恢复失败，保持暂停",Toast.LENGTH_LONG).show();
            });
        }else{
            openRecovery();
        }
    }
    @Override public void onConfigurationChanged(Configuration newConfig){super.onConfigurationChanged(newConfig);layoutFor(newConfig);}
    @Override public void onWindowFocusChanged(boolean focused){super.onWindowFocusChanged(focused);if(verification!=null)verification.focus(focused);}
    private static String grantLabel(String id){
        String grant=LumiTrust.localGrant(id);
        return "granted".equals(grant)?"已授予订阅控制":"pending".equals(grant)?"待确认设备":"旧版配对";
    }
    private void approveDevice(){
        Map<String,String> devices=LumiTrust.devices();
        List<String> ids=new ArrayList<>(),labels=new ArrayList<>();
        for(String id:devices.keySet())if("pending".equals(LumiTrust.localGrant(id))){
            ids.add(id);labels.add(devices.get(id)+" · "+LumiSignatures.fingerprint(LumiTrust.keyFor(id)));
        }
        if(ids.isEmpty()){Toast.makeText(this,"暂无待确认设备，请在 LumiBox 发起配对",Toast.LENGTH_SHORT).show();return;}
        new AlertDialog.Builder(this).setTitle("选择新配对设备（只需一次）").setItems(labels.toArray(new String[0]),(d,i)->{
            final String id=ids.get(i),key=LumiTrust.keyFor(id);
            if(!"pending".equals(LumiTrust.localGrant(id))||key.isEmpty()){refresh();return;}
            String fingerprint=LumiSignatures.fingerprint(key);
            new AlertDialog.Builder(this).setTitle("核对 LumiBox 设备指纹")
                .setMessage(devices.get(id)+"\n"+fingerprint+
                    "\n\n请同时查看 LumiBox 配对页，确认 16 位设备指纹完全一致。确认一次后，此设备可自动同步它选择的订阅，包括其发来的第三方插件；插件可能在安卓本机运行。只信任你控制的设备。可随时撤销。")
                .setPositiveButton("指纹一致，信任此设备",(dialog,w)->{
                    boolean ok=LumiTrust.grantLocal(id,key);Toast.makeText(this,ok?"已授权设备":"授权请求已失效，请重新配对",Toast.LENGTH_SHORT).show();refresh();
                }).setNegativeButton("拒绝并撤销",(dialog,w)->{LumiTrust.revoke(id);refresh();})
                .setNeutralButton("稍后确认",null).show();
        }).setNegativeButton("关闭",null).show();
    }
    private void manageSources(){
        EditText input=new EditText(this);input.setSingleLine(true);input.setHint("输入或粘贴你信任的完整订阅地址");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("预先登记可信来源").setMessage("仅登记你信任的来源。该来源的插件可能在本机运行；已配对设备切换到此地址不再询问。")
            .setView(input).setPositiveButton("核对来源",(d,w)->{
                try{
                    String url=LumiSources.checkedURL(input.getText().toString());
                    confirm(LumiSources.subscriptionApprovalMessage(url),()->{
                        boolean saved=LumiTrust.trustLocal(url);Toast.makeText(this,saved?"已登记":"保存失败",Toast.LENGTH_SHORT).show();
                    });
                }catch(IllegalArgumentException invalid){Toast.makeText(this,"请输入有效的 HTTP 或 HTTPS 地址",Toast.LENGTH_LONG).show();}
            }).setNeutralButton("清除已登记来源",(d,w)->confirm("清除所有已登记来源？当前正在使用的订阅不受影响。",LumiTrust::clearApprovals))
            .setNegativeButton("返回",null).show();
    }
    private void confirm(String label,Runnable yes){new AlertDialog.Builder(this).setTitle(label).setPositiveButton("确定",(d,w)->{yes.run();refresh();}).setNegativeButton("取消",null).show();}
    private void refresh(){String current="";try{current=LumiSources.pendingHost(VodConfig.getUrl());}catch(RuntimeException ignored){}
        status.setText("状态："+LumiBridgeService.state+"    地址："+LumiSources.lan()+"\n设备："+LumiBridgeService.deviceName()+"    已配对："+LumiTrust.devices().size()+"    保活："+(LumiTrust.prefs().getBoolean("wake",false)?"开启":"关闭")+"\n当前已同步订阅域名："+(current==null||current.isEmpty()?"无":current));
        boolean paused=LumiBridgePause.paused();
        pausePlugins.setText(paused?"恢复第三方插件（手动）":"暂停插件并安全退出");
        orientation.setText("屏幕方向："+orientationLabel(LumiBridgeOrientation.selected()));
        if(paused)status.append("\n第三方插件已安全暂停，配对和固定备用授权均保留；请手动恢复。");
        localExit.setVisibility(LumiSources.localPlayback()?android.view.View.VISIBLE:android.view.View.GONE);
        if(LumiSources.localPlayback())status.append("\n本机官方播放界面使用中，返回后恢复远程解析。");
        String siteFailure = LumiSources.lastSiteFailure;
        if (!siteFailure.isEmpty()) status.append("\n最近片源错误：" + siteFailure);
        boolean diagnostics=LumiTrust.prefs().getBoolean("displayDiagnostics",false);
        diagnosticSwitch.setText("详细日志："+(diagnostics?"开启":"关闭"));
        diagnosticOpen.setVisibility(diagnostics?android.view.View.VISIBLE:android.view.View.GONE);
        if(diagnostics)status.append("\n最近诊断："+LumiTrace.localSummary());
        code.setText("配对码："+LumiTrust.display());
        int count=0;StringBuilder pending=new StringBuilder();
        for(Map.Entry<String,String> device:LumiTrust.devices().entrySet())if("pending".equals(LumiTrust.localGrant(device.getKey()))){
            count++;pending.append("\n待确认设备：").append(device.getValue()).append(" · ").append(LumiSignatures.fingerprint(LumiTrust.keyFor(device.getKey())));
        }
        if(count>0)code.append(pending.toString());
        approveDevice.setText(count==0?"确认配对设备权限（暂无）":"确认配对设备权限（"+count+" 台）");
        approveDevice.setEnabled(count>0);
    }
    private final Runnable tick=new Runnable(){public void run(){refresh();ui.postDelayed(this,2000);}};
    @Override public void onResume(){super.onResume();if(verification!=null)verification.resume();ui.post(tick);}
    @Override public void onPause(){ui.removeCallbacks(tick);if(verification!=null)verification.pause();super.onPause();}
    @Override public void onDestroy(){if(verification!=null)verification.close();super.onDestroy();}
}
