// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import com.fongmi.android.tv.App;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Private pause marker shared by recovery and main processes, not a cached
 * multi-process preference. No source, plugin, webpage or credential is loaded. */
public final class LumiRecoveryState {
    private LumiRecoveryState(){}
    private static final String FILE="lumi-plugin-paused-v1";
    private static final byte[] MANUAL="manual\n".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] VERIFICATION="verification\n".getBytes(StandardCharsets.US_ASCII);
    static File directory(){return App.get().getNoBackupFilesDir();}
    static File marker(File directory){return new File(directory,FILE);}
    static boolean paused(File directory){return directory==null||!directory.isDirectory()||marker(directory).exists();}
    static boolean verification(File directory){
        if(directory==null||!directory.isDirectory())return false;
        File f=marker(directory);if(!f.isFile())return false;
        try(InputStream in=new FileInputStream(f)){
            byte[] raw=new byte[VERIFICATION.length];int at=0,n;
            while(at<raw.length&&(n=in.read(raw,at,raw.length-at))>0)at+=n;
            return at==raw.length&&in.read()==-1&&Arrays.equals(raw,VERIFICATION);
        }catch(IOException unavailable){return false;}
    }
    static boolean writePause(File directory,boolean verification){
        if(directory==null||!directory.isDirectory())return false;
        File target=marker(directory),temp=null;
        boolean why=verification||verification(directory);
        try{
            // Same filesystem: sync content, then atomic POSIX rename on Android.
            // Never remove the old marker before the replacement is committed.
            temp=File.createTempFile(".lumi-pause-",".tmp",directory);
            try(FileOutputStream out=new FileOutputStream(temp)){out.write(why?VERIFICATION:MANUAL);out.flush();out.getFD().sync();}
            if(!temp.renameTo(target))return false;
            return target.isFile();
        }catch(IOException|SecurityException unavailable){return false;}
        finally{if(temp!=null&&temp.exists())temp.delete();}
    }
    static boolean clear(File directory){
        if(directory==null||!directory.isDirectory())return false;
        File f=marker(directory);
        try{return !f.exists()||f.delete();}catch(SecurityException denied){return false;}
    }
    static boolean paused(){return paused(directory());}
    static boolean verification(){return verification(directory());}
    static boolean writePause(boolean verification){return writePause(directory(),verification);}
    static boolean clear(){return clear(directory());}
    private static String processName(Context context){
        String name="";
        try{
            if(Build.VERSION.SDK_INT>=28)name=Application.getProcessName();
            else try(InputStream in=new FileInputStream("/proc/self/cmdline")){
                byte[] b=new byte[256];int n=in.read(b);if(n>0){int i=0;while(i<n&&b[i]!=0)i++;name=new String(b,0,i,StandardCharsets.UTF_8);}
            }
        }catch(IOException|RuntimeException ignored){}
        return name;
    }
    public static boolean isRecoveryProcess(Context context){return isRecoveryName(processName(context),context.getApplicationInfo().processName);}
    public static boolean isEngineProcess(Context context){return context.getApplicationInfo().processName.equals(processName(context));}
    public static boolean isAuxiliaryProcess(Context context){return isAuxiliaryName(processName(context),context.getApplicationInfo().processName);}
    static boolean isAuxiliaryName(String process,String main){return isRecoveryName(process,main)||main!=null&&!main.isEmpty()&&(main+":control").equals(process);}
    private static volatile boolean freshPausedEngine;
    /** Called at the actual default process Application startup, before native/plugin initialization. */
    public static void engineStarted(Context context){
        if(isEngineProcess(context))freshPausedEngine=paused(context.getNoBackupFilesDir())||context.getSharedPreferences("lumi_bridge_050",Context.MODE_PRIVATE).getBoolean("pluginsPaused",false);
    }
    static boolean resumeReady(){return LumiControlProtocol.resumeAllowed(freshPausedEngine,LumiBridgePause.paused(),LumiBridgeService.active,
        LumiSources.restoreBusy()||LumiLiveBridge.pending()||LumiRemoteParser.pending()||com.fongmi.android.tv.source.SourceManager.busy()||LumiSources.SWITCH.availablePermits()==0);}
    static void resumed(){freshPausedEngine=false;}

    static boolean isRecoveryName(String process,String main){return main!=null&&!main.isEmpty()&&(main+":recovery").equals(process);}
    static final class OwnProcess {
        final int pid,uid;final String name;final String[] packages;
        OwnProcess(int pid,int uid,String name,String[] packages){this.pid=pid;this.uid=uid;this.name=name;this.packages=packages;}
    }
    // Pure matching contract; no user-supplied PID/name/package or Intent parameters.
    static int candidate(List<OwnProcess> processes,int ownUid,int self,String main,String ownPackage){
        if(processes==null||ownUid<0||self<=0||main==null||main.isEmpty()||ownPackage==null||ownPackage.isEmpty())return -1;
        int selected=-1;
        for(OwnProcess p:processes){
            if(p==null||p.uid!=ownUid||p.pid<=0||p.pid==self||!main.equals(p.name)||p.packages==null
                    ||!Arrays.asList(p.packages).contains(ownPackage))continue;
            if(selected>0)return -1; // Ambiguous identity: never kill multiple candidates.
            selected=p.pid;
        }
        return selected;
    }
    private static int observed(Context context,ActivityManager manager){
        if(manager==null)return -1;
        int uid=android.os.Process.myUid(),self=android.os.Process.myPid();
        if(context.getApplicationInfo().uid!=uid)return -1;
        String main=context.getApplicationInfo().processName,pkg=context.getPackageName();
        try{
            List<ActivityManager.RunningAppProcessInfo> running=manager.getRunningAppProcesses();if(running==null)return -1;
            List<OwnProcess> own=new ArrayList<>();
            for(ActivityManager.RunningAppProcessInfo p:running)if(p!=null&&p.uid==uid&&main.equals(p.processName))
                own.add(new OwnProcess(p.pid,p.uid,p.processName,p.pkgList));
            return candidate(own,uid,self,main,pkg);
        }catch(RuntimeException unsupported){return -1;}
    }
    enum Outcome{PERSIST_FAILED,PAUSED,REQUESTED,STOPPED}
    /** Only called from RecoveryActivity's explicit local confirmation click. */
    static Outcome confirmedExit(Context context){return confirmedExit(context,null);}
    static Outcome confirmedExit(Context context,LumiControlClient control){
        if(!isAuxiliaryProcess(context))return Outcome.PERSIST_FAILED;
        // Generic safety exit is a manual pause, not proof a provider requested verification.
        if(!writePause(context.getNoBackupFilesDir(),false))return Outcome.PERSIST_FAILED;
        // If Android/hardware hides the worker from process enumeration, its
        // already-connected local Binder may terminate itself independently of
        // the engine's main/UI thread. This is only a dispatch, not proof of death.
        // Recovery process never writes pairing, subscription, fixed object or other preferences.
        ActivityManager manager;try{manager=(ActivityManager)context.getSystemService(Context.ACTIVITY_SERVICE);}catch(RuntimeException unsupported){return control!=null&&control.signalStop()?Outcome.REQUESTED:Outcome.PAUSED;}
        int pid=observed(context,manager);
        boolean requested=control!=null&&control.signalStop();
        try{context.stopService(new Intent(context,LumiBridgeService.class));}catch(RuntimeException ignored){}
        if(pid<=0||observed(context,manager)!=pid)return requested?Outcome.REQUESTED:Outcome.PAUSED;
        try{
            android.os.Process.killProcess(pid); // Exact same app UID/name/PID; explicit local user action only.
            return Outcome.STOPPED;
        }catch(RuntimeException denied){return requested?Outcome.REQUESTED:Outcome.PAUSED;}
    }
}
