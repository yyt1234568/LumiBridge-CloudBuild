// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.app.Activity;
import android.os.Handler;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Only the explicitly chosen Android-native session may obtain official activity
 * context or schedule official foreground actions. Remote work remains headless.
 * This is a boundary on the actual upstream App APIs, not a sandbox for arbitrary JAR code.
 */
public final class LumiUiBoundary {
    private LumiUiBoundary(){}
    private static final ThreadLocal<Probe> CURRENT=new ThreadLocal<>();
    private static final AtomicLong SESSION=new AtomicLong();
    public static final class Probe {
        private final Long epoch=LumiSources.requestEpoch();
        private final AtomicBoolean requested=new AtomicBoolean(),lookedUp=new AtomicBoolean();
        public boolean requested(){return requested.get();}
        public boolean lookedUp(){return lookedUp.get();}
        boolean requiresInteraction(Throwable failure){
            if(requested())return true;
            if(!lookedUp())return false;
            Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
            for(Throwable t=failure;t!=null&&seen.size()<12&&seen.add(t);t=t.getCause())
                if("android.view.WindowManager$BadTokenException".equals(t.getClass().getName()))return true;
            return false;
        }
    }
    public static final class Scope implements AutoCloseable {
        private final Probe prior,probe;
        private boolean closed;
        private Scope(Probe value){prior=CURRENT.get();probe=value;if(value==null)CURRENT.remove();else CURRENT.set(value);}
        public Probe probe(){return probe;}
        @Override public void close(){if(!closed){closed=true;if(prior==null)CURRENT.remove();else CURRENT.set(prior);}}
    }
    public static Scope remote(){return new Scope(new Probe());}
    public static boolean remoteThread(){return CURRENT.get()!=null;}
    static Long remoteEpoch(){Probe p=CURRENT.get();return p==null?null:p.epoch;}
    public static void requireCurrent() throws IOException {Long epoch=remoteEpoch();if(epoch!=null)LumiRequestLifecycle.require(epoch);}
    public static boolean localInteractive(){return LumiSources.localPlayback()&&!LumiBridgePause.paused();}
    public static long generation(){return SESSION.get();}
    static void sessionChanged(){SESSION.incrementAndGet();}
    static boolean eligible(boolean local,boolean remote,boolean management){return local&&!remote&&!management;}
    public static boolean allowsActivity(Activity a){
        return a!=null&&eligible(localInteractive(),remoteThread(),a instanceof LumiBridgeActivity||a instanceof LumiRecoveryActivity);
    }
    public static boolean allowsForegroundAction(){return eligible(localInteractive(),remoteThread(),false);}
    public static void activityDenied(){Probe p=CURRENT.get();if(p!=null)p.lookedUp.set(true);}
    public static void actionDenied(){Probe p=CURRENT.get();if(p!=null)p.requested.set(true);}
    // Stable TV24 known error: explicit need for Android-side interaction, not proof of CAPTCHA/login.
    static IOException interactiveFailure(){return LumiPlayerEvidence.mark(new IOException("Android interactive operation required"),"plugin_call","parser_interactive_required");}
    public static <T> Callable<T> carry(Callable<T> task){
        Probe p=CURRENT.get();if(p==null)return task;
        return ()->{try(Scope ignored=new Scope(p);LumiRequestLifecycle.Registration active=p.epoch==null?null:LumiRequestLifecycle.track(p.epoch)){
            requireCurrent();T value=task.call();requireCurrent();return value;}};
    }
    public static Runnable carry(Runnable task){
        Probe p=CURRENT.get();if(p==null)return task;
        return ()->{try(Scope ignored=new Scope(p);LumiRequestLifecycle.Registration active=p.epoch==null?null:LumiRequestLifecycle.track(p.epoch)){task.run();}};
    }
    // Keep the exact App.post/removeCallbacks cancellation semantics even when a
    // remote diagnostic scope is attached. Nonremote callbacks remain untouched.
    private static final Map<Runnable,List<Posted>> PENDING=new IdentityHashMap<>();
    private static final class Posted implements Runnable{
        final Handler handler;final Runnable original;final Probe owner;
        Posted(Handler handler,Runnable original,Probe owner){this.handler=handler;this.original=original;this.owner=owner;}
        @Override public void run(){untrack(this);if(owner.epoch!=null&&!LumiRequestLifecycle.valid(owner.epoch))return;
            try(Scope ignored=new Scope(owner);LumiRequestLifecycle.Registration active=owner.epoch==null?null:LumiRequestLifecycle.track(owner.epoch)){original.run();}}
    }
    private static synchronized void track(Posted task){PENDING.computeIfAbsent(task.original,k->new ArrayList<>()).add(task);}
    private static synchronized void untrack(Posted task){
        List<Posted> list=PENDING.get(task.original);if(list!=null){list.remove(task);if(list.isEmpty())PENDING.remove(task.original);}
    }
    public static void post(Handler handler,Runnable runnable,long delay){
        Probe p=CURRENT.get();
        if(p==null){if(delay==0)handler.post(runnable);else handler.postDelayed(runnable,delay);return;}
        Posted task=new Posted(handler,runnable,p);track(task);
        try{boolean accepted=delay==0?handler.post(task):handler.postDelayed(task,delay);if(!accepted)untrack(task);}
        catch(RuntimeException failed){untrack(task);throw failed;}
    }
    static void cancelRemoteQueued(){
        List<Posted> cancel=new ArrayList<>();
        synchronized(LumiUiBoundary.class){for(List<Posted> tasks:PENDING.values())cancel.addAll(tasks);PENDING.clear();}
        for(Posted task:cancel)task.handler.removeCallbacks(task);
    }
    public static void remove(Handler handler,Runnable runnable){
        handler.removeCallbacks(runnable);
        List<Posted> removed=new ArrayList<>();
        synchronized(LumiUiBoundary.class){
            List<Posted> list=PENDING.get(runnable);
            if(list!=null){Iterator<Posted> each=list.iterator();while(each.hasNext()){Posted task=each.next();if(task.handler==handler){removed.add(task);each.remove();}}
                if(list.isEmpty())PENDING.remove(runnable);}
        }
        for(Posted task:removed)handler.removeCallbacks(task);
    }
}
