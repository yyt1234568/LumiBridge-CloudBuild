// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import android.content.*;
public final class LumiBootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c,Intent i){
        String a=i==null?null:i.getAction();
        if((Intent.ACTION_BOOT_COMPLETED.equals(a)||Intent.ACTION_MY_PACKAGE_REPLACED.equals(a))&&LumiTrust.prefs().getBoolean("enabled",false)&&!LumiBridgePause.paused())LumiBridgeService.start(c);
    }
}
