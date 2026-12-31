// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** In-memory worker-service generation. The durable pause file is independent of
 * this process; stale callbacks can never become valid after a stop/restart. */
final class LumiRequestLifecycle {
    private static final AtomicLong GENERATION=new AtomicLong(1);
    private static final Map<Thread,Registration> ACTIVE=new IdentityHashMap<>();
    private LumiRequestLifecycle(){}
    static long generation(){return GENERATION.get();}
    static String failure(long epoch){
        if(LumiBridgePause.paused())return LumiBridgePause.reason();
        return epoch!=generation()||!LumiBridgeService.active?"not_available":"";
    }
    static boolean valid(long epoch){return failure(epoch).isEmpty();}
    static void require(long epoch)throws IOException{
        String reason=failure(epoch);if(!reason.isEmpty())throw new IOException(reason);
    }
    static final class Registration implements AutoCloseable{
        final Thread thread=Thread.currentThread();final long epoch;final Registration prior;
        Registration(long epoch){this.epoch=epoch;synchronized(ACTIVE){prior=ACTIVE.put(thread,this);}}
        @Override public void close(){synchronized(ACTIVE){if(ACTIVE.get(thread)==this){if(prior==null)ACTIVE.remove(thread);else ACTIVE.put(thread,prior);}}}
    }
    static Registration track(long epoch){return new Registration(epoch);}
    static long revokeGeneration(){return GENERATION.incrementAndGet();}
    static void invalidate(){
        long next=revokeGeneration();
        // Interrupt only currently registered bridge work, never unrelated
        // application threads or future reused pool tasks.
        synchronized(ACTIVE){for(Registration r:ACTIVE.values())if(r.epoch!=next&&r.thread!=Thread.currentThread())r.thread.interrupt();}
        LumiUiBoundary.cancelRemoteQueued();
        LumiLiveBridge.cancelPending();LumiRemoteParser.cancelPending();
        LumiSources.clearGrants();
    }
}
