// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import java.io.IOException;

/** Local recovery switch. This is not an interface entitlement or verification result. */
public final class LumiBridgePause {
    private LumiBridgePause(){}
    private static final String KEY="pluginsPaused",WHY="pluginsPausedForVerification";
    private static volatile boolean volatilePause;
    private static volatile boolean volatileVerification;

    public static boolean paused(){
        return volatilePause||LumiRecoveryState.paused()||LumiTrust.prefs().getBoolean(KEY,false);
    }
    static String reason(){
        return (volatilePause&&volatileVerification||LumiRecoveryState.verification()||LumiTrust.prefs().getBoolean(WHY,false))?"verification_required":"plugin_paused";
    }
    static synchronized boolean pauseLocal(boolean verification){
        LumiUiBoundary.sessionChanged();volatilePause=true;volatileVerification=verification||LumiRecoveryState.verification()||LumiTrust.prefs().getBoolean(WHY,false);
        LumiTrust.invalidateChallenges();LumiRequestLifecycle.invalidate();
        // Do not clear device grants, fixed object approvals, source settings or the enabled service preference.
        if(!LumiRecoveryState.writePause(volatileVerification))return false;
        LumiTrust.prefs().edit().putBoolean(KEY,true).putBoolean(WHY,volatileVerification).commit();
        return true;
    }
    static synchronized boolean resumeLocal(){
        LumiTrust.invalidateChallenges();
        if(!LumiTrust.prefs().edit().putBoolean(KEY,false).putBoolean(WHY,false).commit())return false;
        if(!LumiRecoveryState.clear())return false;
        LumiUiBoundary.sessionChanged();LumiRequestLifecycle.invalidate();volatileVerification=false;volatilePause=false;return true;
    }
    public static void requirePlugin(){
        if(paused())throw new IllegalStateException("第三方插件已由用户暂停",new IOException(reason()));
        Long epoch=LumiUiBoundary.remoteEpoch();
        if(epoch!=null){String fail=LumiRequestLifecycle.failure(epoch);if(!fail.isEmpty())throw new IllegalStateException("转接请求已取消",new IOException(fail));}
    }
}
