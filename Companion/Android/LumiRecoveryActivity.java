// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Color;
import android.widget.*;

/** Separate process/task: launch and Intent data are inert. Only local confirmation
 * can persist a pause or request termination of this application's main process. */
public final class LumiRecoveryActivity extends Activity {
    private LumiControlClient control;
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);box.setBackgroundColor(Color.rgb(19,27,38));
        int padding=Math.round(24*getResources().getDisplayMetrics().density);box.setPadding(padding,padding,padding,padding);
        scroll.addView(box);setContentView(scroll);
        TextView title=new TextView(this);title.setTextSize(30);title.setTextColor(Color.WHITE);title.setText("LumiBridge 安全退出");box.addView(title);
        TextView note=new TextView(this);note.setTextSize(20);note.setTextColor(Color.WHITE);
        note.setText("如果片源的验证、登录或激活窗口关不掉，在这里确认退出。会暂停第三方插件及转接服务，并仅结束 LumiBridge 自己的解析主进程。不会通过验证，不会读取验证码，不会清除配对、订阅、固定备用源或其他设置。重新打开 LumiBridge 管理页后，可手动恢复。");box.addView(note);
        TextView result=new TextView(this);result.setTextSize(18);result.setTextColor(Color.WHITE);box.addView(result);
        Button stop=new Button(this);stop.setText("确认退出并暂停插件");stop.setAllCaps(false);stop.setFocusable(true);stop.setFilterTouchesWhenObscured(true);box.addView(stop);
        Button cancel=new Button(this);cancel.setText("取消 / 返回");cancel.setAllCaps(false);cancel.setFilterTouchesWhenObscured(true);box.addView(cancel);
        control=new LumiControlClient(this,new LumiControlClient.Listener(){public void connected(){}public void disconnected(){}});
        control.connect();
        stop.setOnClickListener(v->{
            stop.setEnabled(false);result.setText("正在保存暂停并结束本应用解析器…");
            new Thread(()->{
                LumiRecoveryState.Outcome out=LumiRecoveryState.confirmedExit(this,control);
                runOnUiThread(()->{
                    if(isDestroyed())return;
                    if(out==LumiRecoveryState.Outcome.PERSIST_FAILED){result.setText("安全暂停未保存，未结束任何进程。请重试。");stop.setEnabled(true);return;}
                    if(out==LumiRecoveryState.Outcome.STOPPED)result.setText("安全暂停已保存，已向本应用解析主进程请求结束。配对和设置保留。");
                    else if(out==LumiRecoveryState.Outcome.REQUESTED)result.setText("安全暂停已保存，已向本应用解析主进程发送自退出请求。请在管理页面核对新进程。");
                    else result.setText("安全暂停已保存；系统没有提供可核对的解析主进程，未强行结束进程。如原窗口仍在，可从系统应用信息停止本应用后重开独立管理页。");
                    cancel.setText("关闭安全退出面板");
                });
            },"Lumi-recovery-emergency").start();
        });
        cancel.setOnClickListener(v->finish());cancel.requestFocus();
    }
    @Override public void onDestroy(){if(control!=null)control.close();super.onDestroy();}
}
