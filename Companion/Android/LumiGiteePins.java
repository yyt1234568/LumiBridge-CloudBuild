// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.os.SystemClock;
import com.fongmi.android.tv.api.config.VodConfig;
import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** A separately, explicitly selected public Git object. Never an assertion of raw-URL equivalence. */
public final class LumiGiteePins {
    private LumiGiteePins(){}
    private static final String PREFIX="fixedPlugin.", VIRTUAL="lumi-fixed-git:";
    private static final long TTL=300000L;
    private static final int MAX_META=2*1024*1024, MAX_PINS=32;
    private static final Map<String,Candidate> candidates=new ConcurrentHashMap<>();
    private static final Set<String> used=Collections.newSetFromMap(new ConcurrentHashMap<String,Boolean>());
    private static final Map<String,String> failures=new ConcurrentHashMap<>();
    static String digest(String value){return LumiSignatures.hex(LumiTrust.hash(value));}
    static boolean hash(String value){return value!=null&&value.matches("[a-f0-9]{64}");}
    static boolean object(String value){return value!=null&&value.matches("[a-f0-9]{40}|[a-f0-9]{64}");}

    static final class Context {
        final VodConfig config;final String source,raw,sourceDigest,declarationDigest,owner,effective;
        final boolean targetFailed;
        Context(VodConfig c,String source,String raw,String owner,String effective,boolean failed){
            this.config=c;this.source=source;this.raw=raw;this.owner=owner;this.effective=effective;
            sourceDigest=digest(source);declarationDigest=digest(raw);targetFailed=failed;
        }
        boolean same(Context other){return other!=null&&config==other.config&&sourceDigest.equals(other.sourceDigest)
                &&declarationDigest.equals(other.declarationDigest)&&Objects.equals(owner,other.owner);}
        boolean matches(String sd,String dd){return sourceDigest.equals(sd)&&declarationDigest.equals(dd);}
    }
    static final class Manifest {
        final String commit,blob;final int size;
        Manifest(String commit,String blob,int size){
            if(!object(commit)||!object(blob)||size<=0||size>LumiGiteeFallback.MAX_FILE)throw new IllegalArgumentException();
            this.commit=commit;this.blob=blob;this.size=size;
        }
        boolean matches(String c,String b,int n){return commit.equals(c)&&blob.equals(b)&&size==n;}
    }
    private static final class Candidate {
        final Context context;final Manifest manifest;final long expires;
        Candidate(Context c,Manifest m){context=c;manifest=m;expires=SystemClock.elapsedRealtime()+TTL;}
    }
    private static final class Stored {
        final String owner,source,decl,id;final Manifest manifest;
        Stored(String owner,String source,String decl,String id,Manifest m){
            if(owner==null||!owner.matches("[A-Za-z0-9_-]{43}")||!hash(source)||!hash(decl)||!hash(id))throw new IllegalArgumentException();
            this.owner=owner;this.source=source;this.decl=decl;this.id=id;manifest=m;
        }
        String key(){return PREFIX+owner+"."+source+"."+decl;}
        String data(){return id+"\n"+manifest.commit+"\n"+manifest.blob+"\n"+manifest.size;}
    }
    public static final class Binding {
        final Stored stored;final Context context;
        public final String id,address;
        Binding(Stored s,Context c){stored=s;context=c;id=s.id;address=c.raw;}
        public String virtual(){return VIRTUAL+id;}
    }
    private static String key(String owner,Context c){return PREFIX+owner+"."+c.sourceDigest+"."+c.declarationDigest;}
    private static Stored decode(String key,Object value){
        try{
            if(!(value instanceof String)||!key.startsWith(PREFIX))return null;
            String[] k=key.substring(PREFIX.length()).split("\\.",-1),v=((String)value).split("\n",-1);
            if(k.length!=3||v.length!=4||!v[3].matches("[1-9][0-9]{0,7}"))return null;
            return new Stored(k[0],k[1],k[2],v[0],new Manifest(v[1],v[2],Integer.parseInt(v[3])));
        }catch(RuntimeException invalid){return null;}
    }
    private static Stored stored(String owner,Context c){
        if(c==null||owner==null)return null;
        String key=key(owner,c);
        return decode(key,LumiTrust.prefs().getString(key,""));
    }
    /** Only the explicit grant owner may use the pin, or a local restart with one unambiguous owner. */
    private static Stored selected(Context c){
        if(c==null)return null;
        if(c.owner!=null){
            Stored s=stored(c.owner,c);
            return s!=null&&"granted".equals(LumiTrust.localGrant(s.owner))?s:null;
        }
        Stored selected=null;
        for(Map.Entry<String,?> entry:LumiTrust.prefs().getAll().entrySet()){
            Stored s=decode(entry.getKey(),entry.getValue());
            if(s==null||!c.matches(s.source,s.decl)||!"granted".equals(LumiTrust.localGrant(s.owner)))continue;
            if(selected!=null)return null;
            selected=s;
        }
        return selected;
    }
    static String effective(Context c){
        Stored s=selected(c);
        return s==null||!eligible(c)?c.raw:VIRTUAL+s.id;
    }
    public static boolean virtual(String value){return value!=null&&value.startsWith(VIRTUAL);}
    public static Binding active(String virtual){
        if(!virtual(virtual))return null;
        Context c=LumiDiagnostics.currentPinContext();
        Stored s=selected(c);
        if(s==null||!eligible(c)||!virtual.equals(c.effective)||!virtual.equals(VIRTUAL+s.id))return null;
        return new Binding(s,c);
    }
    public static boolean permitted(String value){return !virtual(value)||active(value)!=null;}
    public static boolean still(Binding binding){
        Binding match=binding==null?null:active(binding.virtual());
        return match!=null&&binding.context.same(match.context)&&match.id.equals(binding.id);
    }
    private static boolean eligible(Context c){
        if(c==null||c.raw==null||c.raw.isEmpty()||c.raw.contains(";md5;"))return false;
        try{
            URI u=URI.create(c.source);
            return "https".equalsIgnoreCase(u.getScheme())&&u.getHost()!=null&&u.getRawUserInfo()==null
                &&u.getRawFragment()==null&&LumiGiteeFallback.plan(c.raw,true)!=null;
        }catch(RuntimeException invalid){return false;}
    }
    private static boolean mayCandidate(Context c){return eligible(c)&&c.targetFailed;}
    static JsonArray reasons(Context c){
        JsonArray a=new JsonArray();if(c==null||!c.targetFailed)return a;
        String address=c.raw.split(";md5;",-1)[0];
        try{if(URI.create(address).getRawQuery()!=null)a.add(new JsonPrimitive("query_unknown"));}
        catch(RuntimeException invalid){a.add(new JsonPrimitive("invalid_uri"));}
        if(!c.raw.contains(";md5;"))a.add(new JsonPrimitive("publisher_checksum_missing"));
        if(LumiGiteeFallback.plan(address,true)==null)a.add(new JsonPrimitive("raw_path_unsupported"));
        if(!eligible(c)&&!c.raw.contains(";md5;"))a.add(new JsonPrimitive("pin_source_unsupported"));
        return a;
    }
    static void describe(JsonObject out,Context c,String owner){
        JsonArray reasons=reasons(c);if(reasons.size()>0)out.add("artifactFallbackReasons",reasons);
        if(c==null||owner==null||!"granted".equals(LumiTrust.localGrant(owner))){out.addProperty("pinState","not_required");return;}
        Stored s=stored(owner,c);
        if(!eligible(c)||(!c.targetFailed&&s==null)){out.addProperty("pinState","not_required");return;}
        out.addProperty("pinSourceDigest",c.sourceDigest);out.addProperty("pinDeclarationDigest",c.declarationDigest);
        if(s!=null){
            String state=used.contains(s.id)&&VIRTUAL.concat(s.id).equals(c.effective)&&com.fongmi.android.tv.api.loader.BaseLoader.get().loadedHash(c.effective)!=null?"used":
                failures.containsKey(s.id)&&VIRTUAL.concat(s.id).equals(c.effective)?"failed":"approved";
            out.addProperty("pinState",state);manifest(out,s.manifest);
            if("failed".equals(state))out.addProperty("pinFailure",failures.get(s.id));
        }else{
            Candidate candidate=candidates.get(owner);
            if(candidate!=null&&candidate.expires>SystemClock.elapsedRealtime()&&candidate.context.same(c)){
                out.addProperty("pinState","candidate_ready");manifest(out,candidate.manifest);
            }else out.addProperty("pinState","unselected");
        }
    }
    private static void manifest(JsonObject out,Manifest m){
        out.addProperty("pinCommit",m.commit);out.addProperty("pinBlob",m.blob);out.addProperty("pinSize",m.size);
    }
    static boolean available(Context current,String owner){
        return mayCandidate(current)&&owner!=null&&(current.owner==null||owner.equals(current.owner));
    }
    static Manifest candidate(Context current,String owner,LumiGiteeFallback.Transport transport)throws IOException{
        if(!available(current,owner)||stored(owner,current)!=null)return null;
        Manifest m=resolve(LumiGiteeFallback.plan(current.raw,true),transport);
        if(!current.same(LumiDiagnostics.currentPinContext())||!"granted".equals(LumiTrust.localGrant(owner)))return null;
        candidates.put(owner,new Candidate(current,m));return m;
    }
    static boolean approve(Context current,String owner,String commit,String blob,int size){
        if(!available(current,owner)||stored(owner,current)!=null)return false;
        Candidate c=candidates.get(owner);
        if(c==null||c.expires<=SystemClock.elapsedRealtime()||!c.context.same(current)||!c.manifest.matches(commit,blob,size)
                ||!current.same(LumiDiagnostics.currentPinContext()))return false;
        synchronized(LumiTrust.class){
            if(!"granted".equals(LumiTrust.localGrant(owner)))return false;
            byte[] random=new byte[32];LumiTrust.RNG.nextBytes(random);
            Stored s=new Stored(owner,current.sourceDigest,current.declarationDigest,LumiSignatures.hex(random),c.manifest);
            int count=0;for(String key:LumiTrust.prefs().getAll().keySet())if(key.startsWith(PREFIX))count++;
            if(count>=MAX_PINS||!LumiTrust.prefs().edit().putString(s.key(),s.data()).commit())return false;
            candidates.remove(owner,c);return true;
        }
    }
    static boolean revoke(Context current,String owner,String commit,String blob,int size){
        Stored s=stored(owner,current);
        if(s==null||!s.manifest.matches(commit,blob,size))return false;
        synchronized(LumiTrust.class){
            if(!"granted".equals(LumiTrust.localGrant(owner))||!LumiTrust.prefs().edit().remove(s.key()).commit())return false;
        }
        candidates.remove(owner);used.remove(s.id);failures.remove(s.id);return true;
    }
    static void revokeOwner(String owner){
        // Called under LumiTrust's lock. No configuration callbacks or network requests here.
        android.content.SharedPreferences.Editor editor=LumiTrust.prefs().edit();
        for(Map.Entry<String,?> entry:LumiTrust.prefs().getAll().entrySet()){
            Stored s=decode(entry.getKey(),entry.getValue());
            if(s!=null&&(owner==null||owner.equals(s.owner))){
                editor.remove(entry.getKey());used.remove(s.id);failures.remove(s.id);
            }
        }
        editor.commit();if(owner==null)candidates.clear();else candidates.remove(owner);
    }
    public static LumiGiteeFallback.Result fetch(Binding pin,File destination,LumiGiteeFallback.Transport transport){
        if(!still(pin))return LumiGiteeFallback.Result.PIN_REQUIRED;
        Manifest m=pin.stored.manifest;
        return LumiGiteeFallback.fixedBlob(LumiGiteeFallback.plan(pin.address,true),m.blob,m.size,destination,transport);
    }
    public static boolean verified(Binding pin,File file){
        return still(pin)&&LumiGiteeFallback.verifyFixed(file,pin.stored.manifest.blob,pin.stored.manifest.size)&&still(pin);
    }
    public static void loaded(Binding pin){if(still(pin)){used.add(pin.id);failures.remove(pin.id);}}
    public static void failed(Binding pin,LumiGiteeFallback.Result reason){if(still(pin)){failures.put(pin.id,reason.code);used.remove(pin.id);}}

    // Only fixed official API metadata. Responses contain no source file body; strict duplicate detection.
    private static JsonElement json(JsonReader in,int depth,int[] nodes)throws IOException{
        if(depth>16||++nodes[0]>50000)throw new IOException("metadata limit");
        switch(in.peek()){
            case BEGIN_OBJECT:{in.beginObject();JsonObject j=new JsonObject();Set<String> names=new HashSet<>();
                while(in.hasNext()){String name=in.nextName();if(!names.add(name))throw new IOException("duplicate metadata");j.add(name,json(in,depth+1,nodes));}in.endObject();return j;}
            case BEGIN_ARRAY:{in.beginArray();JsonArray a=new JsonArray();while(in.hasNext())a.add(json(in,depth+1,nodes));in.endArray();return a;}
            case STRING:return new JsonPrimitive(in.nextString());
            case BOOLEAN:return new JsonPrimitive(in.nextBoolean());
            case NUMBER:{String n=in.nextString();if(n.length()>64)throw new IOException("number");return new JsonPrimitive(new java.math.BigDecimal(n));}
            case NULL:in.nextNull();return JsonNull.INSTANCE;
            default:throw new IOException("metadata");
        }
    }
    private static JsonObject meta(LumiGiteeFallback.Transport transport,URI address,long end)throws IOException{
        long remaining=end-SystemClock.elapsedRealtime();
        if(remaining<=0||Thread.currentThread().isInterrupted())throw new IOException("metadata timeout");
        LumiGiteeFallback.Reply r=transport.get(address,MAX_META,remaining);
        if(r==null||r.status!=200||r.body==null||r.body.length==0||r.body.length>MAX_META)throw new IOException("metadata unavailable");
        try(JsonReader reader=new JsonReader(new InputStreamReader(new ByteArrayInputStream(r.body),StandardCharsets.UTF_8))){
            reader.setLenient(false);JsonElement tree=json(reader,0,new int[]{0});
            if(!tree.isJsonObject()||reader.peek()!=JsonToken.END_DOCUMENT)throw new IOException("metadata shape");
            return tree.getAsJsonObject();
        }catch(RuntimeException invalid){throw new IOException("metadata shape");}
    }
    private static JsonObject obj(JsonObject j,String key)throws IOException{
        if(!j.has(key)||!j.get(key).isJsonObject())throw new IOException("metadata object");return j.getAsJsonObject(key);
    }
    private static String text(JsonObject j,String key)throws IOException{
        if(!j.has(key)||!j.get(key).isJsonPrimitive()||!j.getAsJsonPrimitive(key).isString())throw new IOException("metadata field");
        return j.get(key).getAsString();
    }
    private static String sha(JsonObject j,String key)throws IOException{
        String value=text(j,key);if(!object(value))throw new IOException("metadata object ID");return value;
    }
    private static boolean isFalse(JsonObject j,String key){
        return j.has(key)&&j.get(key).isJsonPrimitive()&&j.getAsJsonPrimitive(key).isBoolean()&&!j.get(key).getAsBoolean();
    }
    static Manifest resolve(LumiGiteeFallback.Plan p,LumiGiteeFallback.Transport transport)throws IOException{
        if(p==null)throw new IOException("unsupported route");
        long end=SystemClock.elapsedRealtime()+15000L;
        // Require an actually public repository, without user credentials.
        if(!isFalse(meta(transport,p.repo(),end),"private"))throw new IOException("repository not public");
        // A branch is resolved once to the immutable commit returned by the official branch API.
        // For an originally full object ID, independently confirm the exact commit. Never fetch a file
        // or ask a moving branch for the tree after that. The official tree API accepts a commit SHA.
        String commit;JsonObject revision;
        if(object(p.ref)){
            commit=p.ref;revision=meta(transport,p.commit(commit),end);
            if(!commit.equals(sha(revision,"sha")))throw new IOException("commit mismatch");
        }else{
            revision=meta(transport,p.branch(),end);commit=sha(obj(revision,"commit"),"sha");
        }
        String tree=commit;boolean rootByCommit=true;
        if(revision.has("commit")&&revision.get("commit").isJsonObject()&&revision.getAsJsonObject("commit").has("tree")){
            tree=sha(obj(obj(revision,"commit"),"tree"),"sha");rootByCommit=false;
        }else if(revision.has("tree")){tree=sha(obj(revision,"tree"),"sha");rootByCommit=false;}
        String[] parts=p.path.split("/",-1);if(parts.length>12)throw new IOException("metadata path limit");
        for(int i=0;i<parts.length;i++){
            JsonObject directory=meta(transport,p.tree(tree),end);
            if((!(i==0&&rootByCommit)&&!tree.equals(sha(directory,"sha")))||!object(sha(directory,"sha"))||!isFalse(directory,"truncated")
                    ||!directory.has("tree")||!directory.get("tree").isJsonArray())throw new IOException("directory incomplete");
            JsonObject found=null;
            for(JsonElement element:directory.getAsJsonArray("tree")){
                if(!element.isJsonObject())throw new IOException("directory entry");
                JsonObject entry=element.getAsJsonObject();
                if(parts[i].equals(text(entry,"path"))){if(found!=null)throw new IOException("ambiguous path");found=entry;}
            }
            if(found==null)throw new IOException("file missing");
            String type=text(found,"type");
            JsonElement modeValue=found.get("mode");
            if(modeValue==null||!modeValue.isJsonPrimitive()||!(modeValue.getAsJsonPrimitive().isString()||modeValue.getAsJsonPrimitive().isNumber()))throw new IOException("directory mode");
            String mode=modeValue.getAsString();
            String id=sha(found,"sha");
            if(i+1<parts.length){
                if(!"tree".equals(type)||!("040000".equals(mode)||"40000".equals(mode)))throw new IOException("directory mode");
                tree=id;
            }else{
                if(!"blob".equals(type)||!("100644".equals(mode)||"100755".equals(mode)))throw new IOException("not a regular file");
                JsonElement count=found.get("size");
                if(count==null||!count.isJsonPrimitive()||!count.getAsJsonPrimitive().isNumber()||!count.getAsString().matches("[1-9][0-9]{0,7}"))
                    throw new IOException("invalid size");
                int size=Integer.parseInt(count.getAsString());
                if(size>LumiGiteeFallback.MAX_FILE)throw new IOException("file too large");
                if(SystemClock.elapsedRealtime()>=end||Thread.currentThread().isInterrupted())throw new IOException("metadata timeout");
                return new Manifest(commit,id,size);
            }
        }
        throw new IOException("file missing");
    }
}
