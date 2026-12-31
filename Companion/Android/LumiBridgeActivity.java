// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import android.app.*;
import android.content.*;
import android.os.*;
import android.provider.Settings;
import android.net.Uri;
import android.widget.*;
import android.graphics.Color;
import com.fongmi.android.tv.api.config.VodConfig;
import java.util.*;
/** Separate Leanback launcher; no touchscreen or Google services required. */
public final class LumiBridgeActivity extends Activity {
    private final Handler ui=new Handler(Looper.getMainLooper());private TextView status,code;private LinearLayout box;
    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private void title(String s,int sp){TextView t=new TextView(this);t.setText(s);t.setTextSize(sp);t.setTextColor(Color.WHITE);box.addView(t);}
    private TextView info(){TextView v=new TextView(this);v.setTextSize(21);v.setTextColor(Color.WHITE);box.addView(v);return v;}
    private Button btn(String s,Runnable r){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setFocusable(true);b.setOnClickListener(v->r.run());box.addView(b);return b;}
    @Override public void onCreate(Bundle b){
        super.onCreate(b);ScrollView scroll=new ScrollView(this);box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setPadding(dp(48),dp(28),dp(48),dp(28));box.setBackgroundColor(Color.rgb(19,27,38));scroll.addView(box);setContentView(scroll);
        title("LumiBridge · 电视解析节点",30);status=info();code=info();
        title("配对设备可在可信订阅之间自动切换。仅在可信家庭局域网显示配对码，陌生插件可能在本机执行。",16);
        btn("开启 / 重启转接服务",()->{LumiTrust.prefs().edit().putBoolean("enabled",true).apply();LumiBridgeService.start(this);}).requestFocus();
        btn("刷新 6 位配对码（10 分钟有效）",()->{LumiTrust.refresh();refresh();});
        btn("管理可信订阅来源",this::manageSources);
        btn("管理 / 撤销已配对设备",()->{Map<String,String> devices=LumiTrust.devices();String[] ids=devices.keySet().toArray(new String[0]),names=new String[ids.length];for(int x=0;x<ids.length;x++)names[x]=devices.get(ids[x])+" · "+ids[x].substring(0,6);
            if(names.length==0){Toast.makeText(this,"尚无配对设备",Toast.LENGTH_SHORT).show();return;}
            new AlertDialog.Builder(this).setTitle("选择要撤销的设备").setItems(names,(d,p)->confirm("撤销 "+names[p]+"？",()->LumiTrust.revoke(ids[p]))).setNegativeButton("返回",null).show();});
        btn("撤销全部配对及订阅授权",()->confirm("全部设备将需要重新配对",()->{LumiTrust.revoke(null);LumiTrust.clearApprovals();LumiTrust.refresh();}));
        btn("切换保活模式（默认关闭）",()->{boolean next=!LumiTrust.prefs().getBoolean("wake",false);LumiTrust.prefs().edit().putBoolean("wake",next).apply();refresh();});
        btn("打开系统后台 / 耗电设置",()->{try{startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}catch(RuntimeException unsupported){try{startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}catch(RuntimeException absent){Toast.makeText(this,"该系统没有对应设置，可在电视管家内设置",Toast.LENGTH_LONG).show();}}});
        btn("停止服务并关闭开机启动",()->{LumiTrust.prefs().edit().putBoolean("enabled",false).apply();stopService(new Intent(this,LumiBridgeService.class));refresh();});
        if(!LumiTrust.prefs().contains("enabled")){LumiTrust.prefs().edit().putBoolean("enabled",true).apply();LumiTrust.refresh();}
        if(LumiTrust.prefs().getBoolean("enabled",false))LumiBridgeService.start(this);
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
        String siteFailure = LumiSources.lastSiteFailure;
        if (!siteFailure.isEmpty()) status.append("\n最近片源错误：" + siteFailure);
        code.setText("配对码："+LumiTrust.display());}
    private final Runnable tick=new Runnable(){public void run(){refresh();ui.postDelayed(this,2000);}};
    @Override public void onResume(){super.onResume();ui.post(tick);}
    @Override public void onPause(){ui.removeCallbacks(tick);super.onPause();}
}
