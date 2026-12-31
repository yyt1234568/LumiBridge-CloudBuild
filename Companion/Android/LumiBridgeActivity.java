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
import com.google.gson.*;
import java.net.URI;
import java.util.*;

/** The ordinary launcher is now a separate process AND task from native/plugin
 * execution. No engine singleton, plugin, provider, or cached engine preference
 * is accessed in this Activity. All ordinary engine controls are asynchronous. */
public final class LumiBridgeActivity extends Activity {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private TextView status,code;private Button approveDevice,diagnosticSwitch,diagnosticOpen,resume,orientation,localExit,safetyExit;
    private LinearLayout box;private LumiControlClient control;
    private JsonObject state=new JsonObject();
    private boolean requesting,resumed,closing;
    private String localMessage="";
    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private void title(String s,int sp){TextView t=new TextView(this);t.setText(s);t.setTextSize(sp);t.setTextColor(Color.WHITE);box.addView(t);}
    private TextView info(){TextView v=new TextView(this);v.setTextSize(21);v.setTextColor(Color.WHITE);box.addView(v);return v;}
    private Button btn(String s,Runnable r){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setFocusable(true);b.setFilterTouchesWhenObscured(true);b.setOnClickListener(v->r.run());box.addView(b);return b;}
    private static String text(JsonObject o,String key){JsonElement e=o.get(key);return e!=null&&e.isJsonPrimitive()&&e.getAsJsonPrimitive().isString()?e.getAsString():"";}
    private static boolean yes(JsonObject o,String key){JsonElement e=o.get(key);return e!=null&&e.isJsonPrimitive()&&e.getAsJsonPrimitive().isBoolean()&&e.getAsBoolean();}
    private static JsonArray pairs(JsonObject o){JsonElement e=o.get("devices");return e!=null&&e.isJsonArray()?e.getAsJsonArray():new JsonArray();}
    private static JsonObject argument(String key,String value){JsonObject j=new JsonObject();j.addProperty(key,value);return j;}
    private boolean paused(){return LumiRecoveryState.paused(getNoBackupFilesDir())||yes(state,"paused");}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.rgb(19,27,38));scroll.addView(box);setContentView(scroll);layoutFor(getResources().getConfiguration());
        title("LumiBridge · 电视解析节点 0.7.3 (29)",30);
        title("独立控制面：片源验证或登录窗口卡住时，按系统主页键后重新打开 LumiBridge，即可回到这里。",18);
        safetyExit=btn("退出卡住的片源窗口并暂停插件",this::confirmSafetyExit);safetyExit.requestFocus();
        resume=btn("恢复第三方插件（手动）",this::confirmResume);
        status=info();code=info();
        btn("重新连接控制面",()->{if(control!=null)control.reconnect();});
        btn("开启 / 重启转接服务（等待 LumiBox 同步）",()->action("start"));
        btn("恢复上次订阅（可能触发第三方插件）",()->confirm("仅在你愿意重新加载上次来源时恢复。若片源再次要求验证，可回到独立管理页退出。",()->action("restoreSaved")));
        btn("允许安全退出通知（可选）",this::notificationPermission);
        btn("在本机打开官方影视仓界面（手动登录 / 验证 / 播放）",this::openLocalPlayback);
        localExit=btn("确认已关闭本机官方界面，恢复远程解析",this::recoverLocalPlayback);
        orientation=btn("屏幕方向：自动",this::chooseOrientation);
        btn("关闭管理页面（转接服务继续运行）",this::finish);
        title("配对只需一次核对设备指纹。仅信任你自己控制的设备；配对不会替代第三方片源验证。",16);
        btn("刷新 6 位配对码（10 分钟有效）",()->action("pairRefresh"));
        approveDevice=btn("确认新配对设备的订阅控制权限",this::approveDevice);
        btn("管理旧版设备的可信订阅来源",this::manageSources);
        diagnosticSwitch=btn("详细日志：关闭",()->action("toggleDiagnostics"));
        diagnosticOpen=btn("查看脱敏诊断报告",()->send("report",new JsonObject(),reply->{
            ScrollView sc=new ScrollView(this);TextView report=new TextView(this);report.setTextSize(16);report.setText(text(reply,"report"));report.setTextIsSelectable(true);sc.addView(report);
            new AlertDialog.Builder(this).setTitle("本机诊断报告（仅临时数据）").setView(sc).setPositiveButton("关闭",null).show();
        }));
        btn("管理 / 撤销已配对设备",this::manageDevices);
        btn("撤销全部配对及订阅授权",()->confirm("全部设备将需要重新配对",()->action("revokeAll")));
        btn("切换保活模式（默认关闭）",()->action("toggleWake"));
        btn("打开系统后台 / 耗电设置",()->{try{startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}catch(RuntimeException unsupported){
            try{startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}catch(RuntimeException absent){toast("该系统没有对应设置，可在电视管家内设置");}}});
        btn("停止服务并关闭开机启动",()->confirm("停止局域网解析服务，不删除配对。",()->action("stop")));
        applyOrientation();paint();
        control=new LumiControlClient(this,new LumiControlClient.Listener(){
            @Override public void connected(){requesting=false;send("ensure",new JsonObject(),LumiBridgeActivity.this::received);}
            @Override public void disconnected(){requesting=false;paint();}
        });
        control.connect();
    }
    private void received(JsonObject result){
        if(!result.has("devices"))return;
        state=result;
        if(!getSharedPreferences("lumi_control_ui_29",MODE_PRIVATE).contains("displayOrientation")){
            String old=text(result,"orientation");
            if(!old.isEmpty())getSharedPreferences("lumi_control_ui_29",MODE_PRIVATE).edit().putString("displayOrientation",LumiBridgeOrientation.normalize(old)).apply();
            applyOrientation();
        }
        paint();
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void send(String operation,JsonObject args,LumiControlClient.Callback success){
        if(control==null||!control.connected()){toast("解析控制连接尚未就绪，安全退出按钮始终可用。");return;}
        if(requesting){toast("上个控制操作仍在等待；若片源卡住，请使用安全退出。");return;}
        requesting=true;
        if(!control.request(operation,args,result->{
            requesting=false;
            if(!yes(result,"ok")){
                String err=text(result,"error");
                if("worker_restart_required".equals(err))toast("旧解析进程尚未确认结束，请先使用安全退出；不会在旧进程继续插件。");
                else toast("busy".equals(err)?"解析任务仍在运行，或当前状态不允许操作。":"控制操作未确认，请重新连接或安全退出。");
                paint();return;
            }
            success.complete(result);
        })){requesting=false;toast("控制连接暂不可用；安全退出不依赖它。");}
    }
    private void action(String operation){send(operation,new JsonObject(),this::received);}
    private void confirm(String label,Runnable yes){
        AlertDialog dialog=new AlertDialog.Builder(this).setMessage(label).setPositiveButton("确定",(d,w)->yes.run()).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->{dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();});
        dialog.show();
    }
    private void confirmSafetyExit(){
        if(closing)return;
        confirm("确认退出卡住的片源界面并暂停插件？\n\n只结束本应用的解析进程，管理界面仍可使用；停止后续远程请求，保留配对、订阅、固定备用版本和设置。不会提交验证码、取得访问授权或模拟验证成功。",()->{
            closing=true;safetyExit.setEnabled(false);localMessage="正在保存安全暂停并结束解析进程…";paint();
            new Thread(()->{
                LumiRecoveryState.Outcome result=LumiRecoveryState.confirmedExit(this,control);
                ui.post(()->{
                    if(isDestroyed())return;
                    closing=false;safetyExit.setEnabled(true);
                    if(result==LumiRecoveryState.Outcome.PERSIST_FAILED){localMessage="安全暂停未保存，未请求结束任何进程。请重试。";paint();return;}
                    state=new JsonObject();requesting=false;
                    localMessage=result==LumiRecoveryState.Outcome.STOPPED?"暂停已保存：已请求结束可核对的本应用解析进程。":
                       result==LumiRecoveryState.Outcome.REQUESTED?"暂停已保存：已发送本应用解析器自退出请求，等待确认新进程。":
                       "暂停已保存；系统未提供可核对的解析进程。如果原窗口仍在，请从系统应用信息停止 LumiBridge 再重开。本页不依赖该解析进程。";
                    paint();
                    // Never resume implicitly. Binding the control-only service into a
                    // fresh paused process does not launch its LAN/plugin worker.
                    ui.postDelayed(()->{if(!isDestroyed()&&control!=null)control.reconnect();},900);
                });
            },"Lumi-management-emergency").start();
        });
    }
    private void confirmResume(){
        if(!paused()){toast("插件目前没有暂停。");return;}
        confirm("仅确认旧验证/片源窗口已退出后手动恢复。旧解析进程必须已经结束；不会自动重放被取消的请求或恢复上次插件。之后由 LumiBox 重新同步订阅。",()->send("resume",new JsonObject(),reply->{localMessage="已恢复控制；请在 LumiBox 重新同步。";received(reply);}));
    }
    private void openLocalPlayback(){
        if(paused()){toast("先手动恢复已暂停的插件。");return;}
        confirm("在安卓本机按片源要求合法登录、验证或播放。进入时停止 Apple TV 远程解析；本机可手动改变站点及订阅。请返回管理页后确认已完全关闭本机官方界面。",()->send("beginLocal",new JsonObject(),reply->{
            received(reply);
            try{Intent nativeUI=new Intent();nativeUI.setClassName(getPackageName(),"com.fongmi.android.tv.ui.activity.HomeActivity");nativeUI.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);startActivity(nativeUI);}
            catch(RuntimeException unavailable){toast("本机官方界面不可用，请关闭本机模式。");}
        }));
    }
    private void recoverLocalPlayback(){confirm("已完全退出官方影视仓播放、登录或验证界面后确认。不会主动改变订阅或再次验证。",()->action("endLocal"));}
    private void manageDevices(){
        List<JsonObject> devices=new ArrayList<>();List<String> names=new ArrayList<>();
        for(JsonElement e:pairs(state))if(e.isJsonObject()){JsonObject d=e.getAsJsonObject();devices.add(d);names.add(text(d,"name")+" · "+grantLabel(text(d,"grant")));}
        if(devices.isEmpty()){toast("尚无可核对配对设备，或控制面暂未连接。");return;}
        new AlertDialog.Builder(this).setTitle("选择要撤销的设备").setItems(names.toArray(new String[0]),(d,p)->confirm("撤销该设备授权？",()->send("revoke",argument("id",text(devices.get(p),"id")),this::received))).setNegativeButton("返回",null).show();
    }
    private static String grantLabel(String grant){return "granted".equals(grant)?"已授予订阅控制":"pending".equals(grant)?"待确认设备":"旧版配对";}
    private void approveDevice(){
        List<JsonObject> devices=new ArrayList<>();List<String> labels=new ArrayList<>();
        for(JsonElement e:pairs(state))if(e.isJsonObject()){
            JsonObject d=e.getAsJsonObject();if("pending".equals(text(d,"grant"))&&LumiControlProtocol.fingerprint(text(d,"fingerprint"))){
                devices.add(d);labels.add(text(d,"name")+" · "+text(d,"fingerprint"));
            }
        }
        if(devices.isEmpty()){toast("暂无待确认设备，请在 LumiBox 发起配对。");return;}
        new AlertDialog.Builder(this).setTitle("核对新设备指纹").setItems(labels.toArray(new String[0]),(d,i)->{
            JsonObject selected=devices.get(i);String fingerprint=text(selected,"fingerprint"),id=text(selected,"id");
            confirm(labels.get(i)+"\n\n请同时查看 LumiBox 配对页，确认16位指纹完全一致。确认后此设备可同步订阅，包括第三方插件。只信任你控制的设备。",()->{
                JsonObject args=argument("id",id);args.addProperty("fingerprint",fingerprint);send("grant",args,this::received);
            });
        }).setNegativeButton("关闭",null).show();
    }
    private void manageSources(){
        EditText input=new EditText(this);input.setSingleLine(true);input.setHint("输入或粘贴你信任的完整订阅地址");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        new AlertDialog.Builder(this).setTitle("预先登记旧版设备的可信来源").setMessage("只登记你信任的来源。").setView(input)
          .setPositiveButton("核对来源",(d,w)->{
              String url=input.getText().toString();URI u=LumiControlProtocol.address(url);
              if(u==null){toast("请输入有效 HTTP 或 HTTPS 地址");return;}
              confirm("来源："+u.getScheme()+"://"+u.getHost()+(u.getPort()<0?"":":"+u.getPort())+
                  ("http".equalsIgnoreCase(u.getScheme())?"\n明文HTTP，可能被窃听或篡改。":"")+"\n登记后旧版已配对设备可使用此可信来源。",()->send("trust",argument("url",url),this::received));
          }).setNeutralButton("清除已登记来源",(d,w)->confirm("清除所有旧版登记来源？",()->action("clearApprovals"))).setNegativeButton("取消",null).show();
    }
    private boolean television(){return (getResources().getConfiguration().uiMode&Configuration.UI_MODE_TYPE_MASK)==Configuration.UI_MODE_TYPE_TELEVISION;}
    private void layoutFor(Configuration c){if(box==null)return;boolean landscape=c.orientation==Configuration.ORIENTATION_LANDSCAPE;int horizontal=c.screenWidthDp>=720?48:landscape?28:20;box.setPadding(dp(horizontal),dp(landscape?16:24),dp(horizontal),dp(landscape?16:24));}
    private String selectedOrientation(){return LumiBridgeOrientation.normalize(getSharedPreferences("lumi_control_ui_29",MODE_PRIVATE).getString("displayOrientation","auto"));}
    private void applyOrientation(){int wanted=LumiBridgeOrientation.requested(selectedOrientation(),television());if(getRequestedOrientation()!=wanted)try{setRequestedOrientation(wanted);}catch(RuntimeException unsupported){toast("系统未允许强制旋转，可改用自动方向");}}
    private void chooseOrientation(){String[] modes={"auto","landscape","portrait"},labels={"自动（跟随系统）","横屏","竖屏"};
        new AlertDialog.Builder(this).setTitle("屏幕方向").setSingleChoiceItems(labels,Arrays.asList(modes).indexOf(selectedOrientation()),(d,i)->{
            if(getSharedPreferences("lumi_control_ui_29",MODE_PRIVATE).edit().putString("displayOrientation",modes[i]).commit()){d.dismiss();applyOrientation();paint();}else toast("方向设置未保存");
        }).setNegativeButton("取消",null).show();}
    private void notificationPermission(){String permission="android.permission.POST_NOTIFICATIONS";if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
        requestPermissions(new String[]{permission},5207);else toast("通知可选；未允许也不影响主界面安全退出。");}
    private void paint(){
        boolean connected=control!=null&&control.connected(),pause=paused();
        StringBuilder out=new StringBuilder(connected?"状态："+text(state,"state")+"    地址："+text(state,"lan"):"控制连接未就绪（独立管理页仍可操作安全退出）");
        out.append("\n设备：").append(text(state,"device")).append("    已配对：").append(pairs(state).size()).append("    保活：").append(yes(state,"wake")?"开启":"关闭");
        out.append("\n当前已同步订阅域名：").append(text(state,"currentHost").isEmpty()?"等待同步":text(state,"currentHost"));
        if(pause)out.append("\n第三方插件已安全暂停。配对、订阅和固定备用授权保留。").append(yes(state,"resumeReady")?" 已确认新的暂停解析进程，可手动恢复。":" 请先核实旧进程完全结束。");
        if(yes(state,"localPlayback"))out.append("\n本机官方界面使用中，远程解析停止。");
        if(!text(state,"siteFailure").isEmpty())out.append("\n最近片源错误：").append(text(state,"siteFailure"));
        if(yes(state,"diagnostics"))out.append("\n最近诊断：").append(text(state,"summary"));
        if(!localMessage.isEmpty())out.append("\n").append(localMessage);
        status.setText(out);resume.setEnabled(pause&&!closing);
        localExit.setVisibility(yes(state,"localPlayback")?android.view.View.VISIBLE:android.view.View.GONE);
        diagnosticSwitch.setText("详细日志："+(yes(state,"diagnostics")?"开启":"关闭"));
        diagnosticOpen.setVisibility(yes(state,"diagnostics")?android.view.View.VISIBLE:android.view.View.GONE);
        String mode=selectedOrientation();orientation.setText("屏幕方向："+("landscape".equals(mode)?"横屏":"portrait".equals(mode)?"竖屏":"自动"));
        StringBuilder codes=new StringBuilder("配对码：").append(text(state,"code"));int pending=0;
        for(JsonElement e:pairs(state))if(e.isJsonObject()){JsonObject d=e.getAsJsonObject();if("pending".equals(text(d,"grant"))){pending++;codes.append("\n待确认设备：").append(text(d,"name")).append(" · ").append(text(d,"fingerprint"));}}
        code.setText(codes);approveDevice.setEnabled(pending>0&&connected);
        approveDevice.setText("确认配对设备权限（"+pending+" 台）");
    }
    private final Runnable tick=new Runnable(){public void run(){
        if(!resumed)return;
        if(control!=null&&control.connected()&&!requesting&&!closing){
            requesting=true;if(!control.request("snapshot",new JsonObject(),reply->{requesting=false;if(yes(reply,"ok"))received(reply);else paint();}))requesting=false;
        }else paint();
        ui.postDelayed(this,2000);
    }};
    @Override public void onConfigurationChanged(Configuration c){super.onConfigurationChanged(c);layoutFor(c);}
    @Override public void onResume(){super.onResume();resumed=true;ui.removeCallbacks(tick);ui.post(tick);}
    @Override public void onPause(){resumed=false;ui.removeCallbacks(tick);super.onPause();}
    @Override public void onDestroy(){ui.removeCallbacks(tick);if(control!=null)control.close();super.onDestroy();}
}
