// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.source.SourceManager;
import com.google.gson.*;
import java.util.*;

/** Nonexported, signature-permission, same-UID process-local control Binder.
 * Never handles subscription execution or media; the worker process is the sole
 * writer of pairing and legacy engine preferences. */
public final class LumiControlService extends Service {
    private final Binder binder=new Binder(){
        @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags)throws RemoteException{
            if(code==IBinder.INTERFACE_TRANSACTION){if(reply!=null)reply.writeString(LumiControlProtocol.DESCRIPTOR);return true;}
            if(code!=LumiControlProtocol.CALL&&code!=LumiControlProtocol.EXIT)return super.onTransact(code,data,reply,flags);
            if(!LumiControlProtocol.caller(Binder.getCallingUid(),Binder.getCallingPid(),android.os.Process.myUid(),android.os.Process.myPid()))return false;
            data.enforceInterface(LumiControlProtocol.DESCRIPTOR);
            if(code==LumiControlProtocol.EXIT){
                // Explicit control UI has already durably written the private pause
                // marker. A late/stale command may not stop a resumed process.
                if(data.dataAvail()==0&&LumiRecoveryState.paused(getNoBackupFilesDir())){
                    LumiBridgeService.active=false;LumiRequestLifecycle.revokeGeneration();
                    // Request exit even when a third-party callback has locked a
                    // bridge registry. The durable pause and epoch already reject
                    // all late results; process exit closes its sockets/queues.
                    try{stopService(new Intent(LumiControlService.this,LumiBridgeService.class));}catch(RuntimeException ignored){}
                    // Binder worker, not a main-Looper callback that a modal/JAR can block.
                    android.os.Process.killProcess(android.os.Process.myPid());
                }
                return true;
            }
            if(reply==null)return false;
            JsonObject result;
            try{
                String operation=data.readString(),encoded=data.readString();
                if(data.dataAvail()!=0||operation==null||operation.length()>32)throw new IllegalArgumentException();
                JsonObject args=LumiControlProtocol.args(encoded);
                result=LumiControlProtocol.accepts(operation,args)?execute(operation,args):LumiControlProtocol.error("invalid_request");
            }catch(RuntimeException|LinkageError failed){result=LumiControlProtocol.error("control_unavailable");}
            String encoded=result.toString();
            if(encoded.length()>LumiControlProtocol.MAX_REPLY)encoded=LumiControlProtocol.error("control_unavailable").toString();
            reply.writeNoException();reply.writeString(encoded);
            return true;
        }
    };
    @Override public IBinder onBind(Intent request){
        return LumiRecoveryState.isEngineProcess(this)?binder:null;
    }
    private JsonObject snapshot(){
        JsonObject result=LumiControlProtocol.success();
        result.addProperty("active",LumiBridgeService.active);result.addProperty("state",LumiBridgeService.state);
        result.addProperty("lan",LumiBridgeService.active?LumiSources.lan():"");
        result.addProperty("device",LumiBridgeService.deviceName());
        result.addProperty("paused",LumiBridgePause.paused());result.addProperty("resumeReady",LumiRecoveryState.resumeReady());
        result.addProperty("localPlayback",LumiSources.localPlayback());result.addProperty("code",LumiTrust.display());
        result.addProperty("enabled",LumiTrust.prefs().getBoolean("enabled",false));
        result.addProperty("wake",LumiTrust.prefs().getBoolean("wake",false));
        result.addProperty("diagnostics",LumiTrust.prefs().getBoolean("displayDiagnostics",false));
        result.addProperty("orientation",LumiBridgeOrientation.selected());
        String host="";try{host=LumiSources.pendingHost(VodConfig.getUrl());}catch(RuntimeException ignored){}
        result.addProperty("currentHost",host);result.addProperty("siteFailure",LumiSources.lastSiteFailure);
        if(LumiTrust.prefs().getBoolean("displayDiagnostics",false))result.addProperty("summary",LumiTrace.localSummary());
        JsonArray pairs=new JsonArray();
        for(Map.Entry<String,String> device:LumiTrust.devices().entrySet()){
            JsonObject pair=new JsonObject();String id=device.getKey(),key=LumiTrust.keyFor(id);
            pair.addProperty("id",id);pair.addProperty("name",device.getValue());pair.addProperty("grant",LumiTrust.localGrant(id));
            pair.addProperty("fingerprint",key.isEmpty()?"":LumiSignatures.fingerprint(key).replace(" ",""));
            pairs.add(pair);
        }
        result.add("devices",pairs);return result;
    }
    private synchronized JsonObject execute(String operation,JsonObject args){
        if("snapshot".equals(operation))return snapshot();
        switch(operation){
            case "ensure":
                if(!LumiTrust.prefs().contains("enabled")){
                    if(!LumiTrust.prefs().edit().putBoolean("enabled",true).commit())return fail();
                    LumiTrust.refresh();
                }
                // Opening the independent management launcher never restores old
                // sources or executes a plugin. A listener is control-only until sync.
                if(LumiTrust.prefs().getBoolean("enabled",false)&&!LumiBridgePause.paused()&&!LumiBridgeService.active)LumiBridgeService.start(this);
                break;
            case "start":
                if(LumiBridgePause.paused())return LumiControlProtocol.error("plugin_paused");
                if(!LumiTrust.prefs().edit().putBoolean("enabled",true).commit())return fail();
                LumiBridgeService.start(this);break;
            case "stop":
                if(!LumiTrust.prefs().edit().putBoolean("enabled",false).commit())return fail();
                LumiBridgeService.active=false;LumiRequestLifecycle.invalidate();stopService(new Intent(this,LumiBridgeService.class));break;
            case "pairRefresh":LumiTrust.refresh();break;
            case "grant":{
                String id=LumiControlProtocol.value(args,"id"),key=LumiTrust.keyFor(id);
                String expected=key.isEmpty()?"":LumiSignatures.fingerprint(key).replace(" ","");
                if(!expected.equalsIgnoreCase(LumiControlProtocol.value(args,"fingerprint"))||!LumiTrust.grantLocal(id,key))return LumiControlProtocol.error("pair_expired");
                break;}
            case "revoke":LumiTrust.revoke(LumiControlProtocol.value(args,"id"));break;
            case "revokeAll":LumiTrust.revoke(null);LumiTrust.clearApprovals();LumiTrust.refresh();break;
            case "clearApprovals":LumiTrust.clearApprovals();break;
            case "trust":
                if(!LumiTrust.trustLocal(LumiSources.checkedURL(LumiControlProtocol.value(args,"url"))))return fail();
                break;
            case "toggleWake":
                if(!LumiTrust.prefs().edit().putBoolean("wake",!LumiTrust.prefs().getBoolean("wake",false)).commit())return fail();break;
            case "toggleDiagnostics":
                if(!LumiTrust.prefs().edit().putBoolean("displayDiagnostics",!LumiTrust.prefs().getBoolean("displayDiagnostics",false)).commit())return fail();break;
            case "report":{
                if(!LumiTrust.prefs().getBoolean("displayDiagnostics",false))return LumiControlProtocol.error("diagnostics_off");
                JsonObject out=LumiControlProtocol.success();out.addProperty("report",LumiTrace.localReport());return out;}
            case "beginLocal":
                if(!LumiSources.beginLocalPlayback())return LumiControlProtocol.error("busy");break;
            case "endLocal":
                LumiSources.endLocalPlayback();if(LumiSources.localPlayback())return fail();break;
            case "resume":
                if(!LumiRecoveryState.resumeReady())return LumiControlProtocol.error("worker_restart_required");
                // A killed local official task cannot still be running in this new
                // process. Clear only its stale local-session gate, not any grants.
                LumiSources.endLocalPlayback();
                if(LumiSources.localPlayback()||!LumiBridgePause.resumeLocal())return fail();
                LumiRecoveryState.resumed();
                if(LumiTrust.prefs().getBoolean("enabled",false))LumiBridgeService.start(this);
                break;
            case "restoreSaved":
                if(LumiBridgePause.paused()||!LumiBridgeService.active||LumiSources.localPlayback()||SourceManager.busy())return LumiControlProtocol.error("busy");
                final long epoch=LumiRequestLifecycle.generation();
                App.post(()->LumiSources.restoreIfEmpty(epoch));break;
            default:return LumiControlProtocol.error("invalid_request");
        }
        return snapshot();
    }
    private static JsonObject fail(){return LumiControlProtocol.error("control_unavailable");}
}
