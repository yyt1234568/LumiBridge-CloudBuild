// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;
import android.app.*;
import android.content.*;
import android.os.*;
import android.net.nsd.*;
import com.fongmi.android.tv.server.Server;
import java.net.URI;

/** Explicitly started, visible LAN service; never attempts to defeat OS background restrictions. */
public class LumiBridgeService extends Service {
    private static final String CHANNEL="lumi_bridge_lan";
    static volatile boolean active;
    static volatile String advertisedName="", state="未启动";
    private HandlerThread worker; private Handler queue;
    private PowerManager.WakeLock lock; private NsdManager nsd;
    private NsdManager.RegistrationListener listener; private String lastAddress="";
    static String deviceName(){String model=Build.MODEL;return model==null||model.trim().isEmpty()?"安卓电视":model;}
    static String serviceName(){return advertisedName.isEmpty()?LumiTrust.serviceName():advertisedName;}
    static void start(Context c){Intent i=new Intent(c,LumiBridgeService.class);try{if(Build.VERSION.SDK_INT>=26)c.startForegroundService(i);else c.startService(i);}catch(RuntimeException blocked){state="系统限制后台启动，请从电视打开 LumiBridge";}}
    @Override public void onCreate(){super.onCreate();worker=new HandlerThread("LumiBridge");worker.start();queue=new Handler(worker.getLooper());nsd=(NsdManager)getSystemService(NSD_SERVICE);}
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(!LumiTrust.prefs().getBoolean("enabled",false)||LumiBridgePause.paused()){active=false;LumiRequestLifecycle.invalidate();stopSelf();return START_NOT_STICKY;}
        try{
            Notification.Builder b;if(Build.VERSION.SDK_INT>=26){NotificationManager m=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);if(m==null)throw new IllegalStateException();m.createNotificationChannel(new NotificationChannel(CHANNEL,"LumiBridge 局域网转接",NotificationManager.IMPORTANCE_LOW));b=new Notification.Builder(this,CHANNEL);}else b=new Notification.Builder(this);
            PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,LumiBridgeActivity.class),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            Intent pauseIntent=new Intent(this,LumiRecoveryActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pause=PendingIntent.getActivity(this,5206,pauseIntent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            Notification n=b.setContentTitle("LumiBridge 正在运行").setContentText(LumiBridgePause.paused()?"插件已暂停，配对保留；打开管理页面恢复":"已配对的电视可以使用局域网转接").setSmallIcon(android.R.drawable.stat_notify_sync).setOngoing(true).setContentIntent(open)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"安全退出面板",pause).build()).build();
            if(Build.VERSION.SDK_INT>=34)startForeground(5205,n,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);else startForeground(5205,n);
        }catch(RuntimeException blocked){state="前台服务受限，请检查系统设置后重试";stopSelf();return START_NOT_STICKY;}
        if(!active){LumiRequestLifecycle.invalidate();active=true;}queue.removeCallbacks(health);queue.post(health);return START_STICKY;
    }
    private final Runnable health=new Runnable(){public void run(){if(!active)return;try{
        Server.get().ensureRunning();String lan=LumiSources.lan();if(!lan.equals(lastAddress)||listener==null){unregister();lastAddress=lan;if(!lan.isEmpty())register(lan);}
        state=lan.isEmpty()?"等待私有局域网地址":(advertisedName.isEmpty()?"手动IP可用，等待局域网发现":"已就绪");
        boolean keep=LumiTrust.prefs().getBoolean("wake",false);
        if(keep){if(lock==null){PowerManager p=(PowerManager)getSystemService(POWER_SERVICE);if(p!=null){lock=p.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"LumiBridge:transfer");lock.setReferenceCounted(false);}}if(lock!=null)lock.acquire(90000);}else releaseLock();
    }catch(RuntimeException e){state="局域网服务暂不可用，将重试";}if(active)queue.postDelayed(this,30000);}};
    private void releaseLock(){if(lock!=null&&lock.isHeld())try{lock.release();}catch(RuntimeException ignored){}}
    private void register(String lan){
        if(nsd==null)return;
        NsdServiceInfo info=new NsdServiceInfo();info.setServiceName(LumiTrust.serviceName());info.setServiceType("_lumibridge._tcp.");info.setPort(URI.create(lan).getPort());
        NsdManager.RegistrationListener callback=new NsdManager.RegistrationListener(){
            public void onRegistrationFailed(NsdServiceInfo i,int e){queue.post(()->{if(listener==this){listener=null;advertisedName="";}});}
            public void onUnregistrationFailed(NsdServiceInfo i,int e){}
            public void onServiceRegistered(NsdServiceInfo i){queue.post(()->{if( active && listener==this)advertisedName=i.getServiceName();});}
            public void onServiceUnregistered(NsdServiceInfo i){}
        };listener=callback;try{nsd.registerService(info,NsdManager.PROTOCOL_DNS_SD,callback);}catch(RuntimeException e){listener=null;}
    }
    private void unregister(){NsdManager.RegistrationListener old=listener;listener=null;advertisedName="";if(old!=null&&nsd!=null)try{nsd.unregisterService(old);}catch(RuntimeException ignored){}}
    @Override public void onDestroy(){active=false;LumiRequestLifecycle.invalidate();queue.removeCallbacks(health);queue.post(()->{unregister();releaseLock();worker.quitSafely();});LumiSources.clearGrants();if(state.equals("已就绪"))state="已停止";super.onDestroy();}
    @Override public IBinder onBind(Intent i){return null;}
}
