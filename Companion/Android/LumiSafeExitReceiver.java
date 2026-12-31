// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Nonexported receiver usable only by this application's immutable notification action. */
public final class LumiSafeExitReceiver extends BroadcastReceiver {
    static final String ACTION="com.lumi.bridge.PAUSE_AND_EXIT";
    @Override public void onReceive(Context context,Intent intent){
        if(intent!=null&&ACTION.equals(intent.getAction())){
            // A legacy immutable notification only opens the confirmation UI.
            try{context.startActivity(new Intent(context,LumiRecoveryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));}
            catch(RuntimeException ignored){}
        }
    }
}
