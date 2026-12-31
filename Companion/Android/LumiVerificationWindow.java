// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * A recovery prompt for this process's newly attached, exact interface-verification
 * dialog. No reading pictures, EditText values, QR codes or third-party activation.
 * Other dialogs, system overlays and activities are never inspected or modified.
 */
final class LumiVerificationWindow {
    interface Exit {void pauseAndExit();}
    private final Activity host;
    private final Exit exit;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Set<View> baseline=Collections.newSetFromMap(new WeakHashMap<View,Boolean>());
    private final Set<View> prompted=Collections.newSetFromMap(new WeakHashMap<View,Boolean>());
    private boolean resumed,closed,promptOpen;
    private long deadline;
    private AlertDialog dialog;
    LumiVerificationWindow(Activity host,Exit exit){
        this.host=host;this.exit=exit;
        if(Build.VERSION.SDK_INT>=29)Api29.capture(baseline);
    }
    void resume(){
        resumed=true;if(!host.hasWindowFocus())watch();
    }
    void pause(){
        resumed=false;ui.removeCallbacks(poll);
        if(dialog!=null){
            // Lifecycle dismissal is never user cancellation, and never causes a process exit.
            dialog.setOnCancelListener(null);dialog.dismiss();dialog=null;
        }
        promptOpen=false;
    }
    void close(){closed=true;pause();baseline.clear();prompted.clear();}
    void focus(boolean focused){
        if(Build.VERSION.SDK_INT<29||closed)return;
        if(focused){ui.removeCallbacks(poll);baseline.clear();Api29.capture(baseline);}
        else watch();
    }
    private void watch(){
        if(Build.VERSION.SDK_INT<29||!resumed||closed||promptOpen||LumiBridgePause.paused())return;
        deadline=SystemClock.elapsedRealtime()+15000L;ui.removeCallbacks(poll);ui.postDelayed(poll,120L);
    }
    private final Runnable poll=new Runnable(){
        @Override public void run(){
            if(closed||!resumed||promptOpen||host.hasWindowFocus()||host.isFinishing()||host.isDestroyed()||LumiBridgePause.paused()||SystemClock.elapsedRealtime()>=deadline)return;
            if(Build.VERSION.SDK_INT>=29){
                View match=Api29.find(host.getWindow().getDecorView(),baseline,prompted);
                if(match!=null){prompted.add(match);show();return;}
            }
            ui.postDelayed(this,200L);
        }
    };
    private void show(){
        if(!resumed||closed||host.isFinishing()||host.isDestroyed()||promptOpen)return;
        promptOpen=true;
        try{
            AlertDialog prompt=new AlertDialog.Builder(host)
                .setTitle("第三方接口需要验证")
                .setMessage("这是片源自身的验证窗口，不是 LumiBridge 的配对。你可以自行验证，也可以退出并暂停第三方插件。退出不会获得接口权限，也不会清除已有配对、订阅或固定版本。重新打开应用后，可在主界面手动恢复插件。仅明确打开独立安全退出面板并确认才会暂停；返回键只关闭此提示。")
                .setPositiveButton("打开安全退出面板",(d,w)->exit.pauseAndExit())
                .setNegativeButton("继续自行验证",(d,w)->{})
                .create();
            dialog=prompt;prompt.setCanceledOnTouchOutside(false);
            prompt.setOnCancelListener(d->{});
            prompt.setOnDismissListener(d->{if(dialog==prompt)dialog=null;promptOpen=false;});
            prompt.show();
        }catch(RuntimeException noWindow){promptOpen=false;dialog=null;}
    }

    // Pure matching contract: only the known exact title, an input control and an
    // exact activation label. No arbitrary login dialogs, captions or substring tests.
    static boolean signature(boolean appDialog,boolean newWindow,boolean title,boolean input,boolean activate){
        return appDialog&&newWindow&&title&&input&&activate;
    }
    static boolean title(CharSequence value){return value!=null&&"请您先验证接口".contentEquals(value);}
    static boolean activation(CharSequence value){return value!=null&&("激活".contentEquals(value)||"激活接口".contentEquals(value));}

    // Kept in a separately loaded class so API 24–28 never references WindowInspector.
    private static final class Api29 {
        static void capture(Set<View> out){
            if(Build.VERSION.SDK_INT<Build.VERSION_CODES.Q)return;
            try{out.addAll(android.view.inspector.WindowInspector.getGlobalWindowViews());}catch(RuntimeException ignored){}
        }
        private static boolean dialog(View root){
            if(root==null||!root.isAttachedToWindow()||!root.isShown())return false;
            if(!(root.getLayoutParams() instanceof WindowManager.LayoutParams))return false;
            WindowManager.LayoutParams p=(WindowManager.LayoutParams)root.getLayoutParams();
            return p.type!=WindowManager.LayoutParams.TYPE_BASE_APPLICATION
                    &&p.type!=WindowManager.LayoutParams.TYPE_APPLICATION_STARTING
                    &&p.type>=WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW
                    &&p.type<WindowManager.LayoutParams.FIRST_SYSTEM_WINDOW
                    &&(p.flags&WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)==0;
        }
        static View find(View own,Set<View> baseline,Set<View> prompted){
            if(Build.VERSION.SDK_INT<Build.VERSION_CODES.Q)return null;
            try{
                for(View root:android.view.inspector.WindowInspector.getGlobalWindowViews()){
                    if(root==own||baseline.contains(root)||prompted.contains(root)||!dialog(root))continue;
                    boolean[] fields=new boolean[3];scan(root,fields,0,new int[]{0});
                    if(signature(true,true,fields[0],fields[1],fields[2]))return root;
                }
            }catch(RuntimeException ignored){}
            return null;
        }
        // Presence only for editable fields. Never getText() on EditText or inspect images/WebViews.
        private static void scan(View view,boolean[] fields,int depth,int[] count){
            if(view==null||depth>24||++count[0]>512||view.getVisibility()!=View.VISIBLE)return;
            if(view instanceof EditText){fields[1]=true;return;}
            if(view instanceof android.webkit.WebView||view instanceof android.widget.ImageView)return;
            if(view instanceof TextView){
                CharSequence label=((TextView)view).getText();
                if(title(label))fields[0]=true;
                if(activation(label)&&view.isEnabled()&&view.isClickable())fields[2]=true;
            }
            if(view instanceof ViewGroup){
                ViewGroup group=(ViewGroup)view;
                for(int i=0;i<group.getChildCount()&&count[0]<=512;i++)scan(group.getChildAt(i),fields,depth+1,count);
            }
        }
    }
}
