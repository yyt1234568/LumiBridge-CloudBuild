// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.content.*;
import android.os.*;
import com.google.gson.*;
import java.util.concurrent.*;

/** Never block the independent UI on a Binder call into a stuck engine.
 * There is at most one ordinary queued request. The local emergency pause
 * marker / exact process exit has a separate execution path. */
final class LumiControlClient implements AutoCloseable {
    interface Listener {void connected();void disconnected();}
    interface Callback {void complete(JsonObject result);}
    private final Context context;
    private final Listener listener;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker=new ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(1),r->{Thread t=new Thread(r,"Lumi-local-control");t.setDaemon(true);return t;});
    private volatile IBinder engine;
    private volatile boolean closed,bound;private final java.util.concurrent.atomic.AtomicLong generation=new java.util.concurrent.atomic.AtomicLong();
    LumiControlClient(Context c,Listener listener){this.context=c;this.listener=listener;}
    boolean connected(){return !closed&&engine!=null;}
    private final ServiceConnection connection=new ServiceConnection(){
        @Override public void onServiceConnected(ComponentName name,IBinder binder){
            if(closed)return;generation.incrementAndGet();engine=binder;listener.connected();
        }
        @Override public void onServiceDisconnected(ComponentName name){generation.incrementAndGet();engine=null;if(!closed)listener.disconnected();}
        @Override public void onBindingDied(ComponentName name){engine=null;release();if(!closed)listener.disconnected();}
        @Override public void onNullBinding(ComponentName name){engine=null;release();if(!closed)listener.disconnected();}
    };
    void connect(){
        if(closed||bound)return;
        try{bound=context.bindService(new Intent(context,LumiControlService.class),connection,Context.BIND_AUTO_CREATE);}
        catch(RuntimeException failed){bound=false;}
        if(!bound)listener.disconnected();
    }
    void reconnect(){release();connect();}
    private void release(){if(bound)try{context.unbindService(connection);}catch(RuntimeException ignored){}finally{generation.incrementAndGet();bound=false;engine=null;}}
    boolean request(String operation,JsonObject args,Callback callback){
        IBinder selected=engine;long epoch=generation.get();
        if(closed||selected==null||!LumiControlProtocol.accepts(operation,args))return false;
        try{worker.execute(()->{
            JsonObject result=call(selected,operation,args);
            main.post(()->{if(!closed&&generation.get()==epoch&&engine==selected)callback.complete(result);});
        });return true;}catch(RejectedExecutionException busy){return false;}
    }
    private static JsonObject call(IBinder engine,String op,JsonObject args){
        Parcel data=Parcel.obtain(),reply=Parcel.obtain();
        try{
            data.writeInterfaceToken(LumiControlProtocol.DESCRIPTOR);data.writeString(op);data.writeString(args.toString());
            if(!engine.transact(LumiControlProtocol.CALL,data,reply,0))return LumiControlProtocol.error("control_unavailable");
            reply.readException();String encoded=reply.readString();
            if(encoded==null||encoded.length()>LumiControlProtocol.MAX_REPLY)return LumiControlProtocol.error("control_unavailable");
            return new JsonParser().parse(encoded).getAsJsonObject();
        }catch(RemoteException|RuntimeException unavailable){return LumiControlProtocol.error("control_unavailable");}
        finally{reply.recycle();data.recycle();}
    }
    /** Called only after the independent UI has persisted the pause. No ordinary
     * worker queue, main callback or engine UI is needed to request self-exit. */
    boolean signalStop(){
        IBinder selected=engine;if(closed||selected==null)return false;
        try{
            Thread exit=new Thread(()->{
                Parcel data=Parcel.obtain(),reply=Parcel.obtain();
                // Synchronous Binder transaction on this disposable background
                // thread preserves Android's real calling PID. One-way Binder
                // can report PID=0 and must not bypass the distinct-process gate.
                try{data.writeInterfaceToken(LumiControlProtocol.DESCRIPTOR);selected.transact(LumiControlProtocol.EXIT,data,reply,0);}
                catch(RemoteException|RuntimeException ignored){}finally{reply.recycle();data.recycle();}
            },"Lumi-local-safe-exit");exit.setDaemon(true);exit.start();return true;
        }catch(RuntimeException unavailable){return false;}
    }
    @Override public void close(){closed=true;release();worker.shutdownNow();}
}
