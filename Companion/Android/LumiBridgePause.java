// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;
import java.io.IOException;

/** Local recovery switch. This is not an interface entitlement or verification result. */
public final class LumiBridgePause {
    private LumiBridgePause(){}
    private static final String KEY="pluginsPaused",WHY="pluginsPausedForVerification";
    private static volatile boolean volatilePause;
    private static volatile boolean volatileVerification;

    public static boolean paused(){
        return volatilePause||LumiTrust.prefs().getBoolean(KEY,false);
    }
    static String reason(){
        return (volatilePause&&volatileVerification||LumiTrust.prefs().getBoolean(WHY,false))?"verification_required":"plugin_paused";
    }
    static synchronized boolean pauseLocal(boolean verification){
        volatilePause=true;volatileVerification=verification||LumiTrust.prefs().getBoolean(WHY,false);
        LumiTrust.invalidateChallenges();
        // Do not clear device grants, fixed object approvals, source settings or the enabled service preference.
        return LumiTrust.prefs().edit().putBoolean(KEY,true).putBoolean(WHY,volatileVerification).commit();
    }
    static synchronized boolean resumeLocal(){
        if(!LumiTrust.prefs().edit().putBoolean(KEY,false).putBoolean(WHY,false).commit())return false;
        volatileVerification=false;volatilePause=false;return true;
    }
    public static void requirePlugin(){
        if(paused())throw new IllegalStateException("第三方插件已由用户暂停",new IOException(reason()));
    }
    /**
     * Called only by an explicit local button or the nonexported notification action.
     * A plugin can own a noncancelable Dialog and its own threads; stopping only the
     * request is not enough. Persist recovery before stopping this app's process.
     */
    static void exitLocal(Context context,boolean verification){
        if(!pauseLocal(verification)){
            Toast.makeText(context,"无法保存安全暂停，请从系统设置停止 LumiBridge；没有重新启动插件。",Toast.LENGTH_LONG).show();
            return;
        }
        LumiSources.clearGrants(); // Temporary media proxy grants only, NOT pairing.
        try{context.stopService(new Intent(context,LumiBridgeService.class));}catch(RuntimeException ignored){}
        if(context instanceof Activity){
            Activity activity=(Activity)context;
            try{activity.finishAndRemoveTask();}catch(RuntimeException ignored){}
        }
        android.os.Process.killProcess(android.os.Process.myPid()); // Only this app, after explicit user choice.
    }
}
