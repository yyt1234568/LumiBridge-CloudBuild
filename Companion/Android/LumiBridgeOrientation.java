// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.content.pm.ActivityInfo;

/** Local layout preference; rotation never changes the current subscription or device grants. */
final class LumiBridgeOrientation {
    private LumiBridgeOrientation(){}
    static String normalize(String mode){
        return "landscape".equals(mode)||"portrait".equals(mode)?mode:"auto";
    }
    static String selected(){return normalize(LumiTrust.prefs().getString("displayOrientation","auto"));}
    static boolean save(String mode){
        return mode!=null&&mode.equals(normalize(mode))&&LumiTrust.prefs().edit().putString("displayOrientation",mode).commit();
    }
    static int requested(String mode,boolean television){
        switch(normalize(mode)){
            case "landscape":return ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
            case "portrait":return ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
            default:return television?ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE:ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        }
    }
}
