// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.os.SystemClock;
import android.util.Base64;
import com.github.catvod.net.LumiTransportEvidence;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.*;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.net.ssl.SSLException;
import java.security.cert.CertificateException;
import java.security.cert.CertPathValidatorException;

/**
 * Conditional alternate representation of the same publicly accessible Gitee repository
 * file. Not a TLS exception, mirror selector, credential provider, or general URL rewriter.
 */
public final class LumiGiteeFallback {
    private LumiGiteeFallback(){}
    static final int MAX_FILE=8*1024*1024;
    private static final int MAX_JSON=((MAX_FILE+2)/3)*4+262144;
    private static final long TIMEOUT=15000L;
    static final String CDN_DIGEST="aa40359ab0724e5927427564f53091b522b92202072bf7d5776ca11f0d6c0f42";
    public enum Result{
        OK("gitee_api_ok"), NOT_APPLICABLE("gitee_api_not_applicable"), NO_CHECKSUM("gitee_api_no_checksum"),
        DENIED("gitee_api_denied"), HTTP("gitee_api_http"), TLS("gitee_api_tls"), TIMEOUT("gitee_api_timeout"),
        MALFORMED("gitee_api_malformed"), TOO_LARGE("gitee_api_too_large"), MISMATCH("gitee_api_mismatch"),
        IO("gitee_api_io"), ARCHIVE_INVALID("gitee_api_archive_invalid"), PIN_REQUIRED("pin_required"), PIN_FAILED("pin_failed"), PIN_USED("pin_used");
        public final String code;Result(String code){this.code=code;}
    }
    public static final class Reply{
        final int status;final byte[] body;
        public Reply(int status,byte[] body){this.status=status;this.body=body;}
    }
    public interface Transport{Reply get(URI address,int maxBytes,long timeoutMs)throws IOException;}
    public static final class BoundExceeded extends IOException{}
    private static final class Rejected extends Exception{
        final Result result;Rejected(Result r){result=r;}
    }
    private static final class Outcome extends Exception{
        final Result result;Outcome(Result r){super(null,null,false,false);result=r;}
    }
    public static void attach(IOException original,Result result){if(original!=null&&result!=null)original.addSuppressed(new Outcome(result));}
    static Result outcome(Throwable error){
        Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        for(Throwable t=error;t!=null&&seen.size()<20&&seen.add(t);t=t.getCause()){
            Throwable[] notes=t.getSuppressed();for(int i=notes.length-1,n=0;i>=0&&n<16;i--,n++)
                if(notes[i] instanceof Outcome)return ((Outcome)notes[i]).result;
        }return null;
    }
    private static boolean tls(Throwable error){
        Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        for(Throwable t=error;t!=null&&seen.size()<20&&seen.add(t);t=t.getCause())
            if(t instanceof SSLException||t instanceof CertificateException||t instanceof CertPathValidatorException)return true;
        return false;
    }
    private static boolean expired(Throwable error){
        Set<Throwable> seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        for(Throwable t=error;t!=null&&seen.size()<20&&seen.add(t);t=t.getCause())
            if(t instanceof java.net.SocketTimeoutException||t instanceof java.util.concurrent.TimeoutException
                    ||t instanceof java.io.InterruptedIOException)return true;
        return false;
    }
    private static boolean https(String text){
        if(text==null)return false;
        try{
            URI u=URI.create(text);return "https".equalsIgnoreCase(u.getScheme())&&u.getHost()!=null
                    &&u.getRawUserInfo()==null&&u.getRawFragment()==null&&u.getPort()!=0&&u.getPort()<=65535;
        }catch(RuntimeException invalid){return false;}
    }
    static boolean eligibleChecksum(String source,String declared,String expected){
        if(!https(source)||expected==null||!expected.matches("(?i)[a-f0-9]{32}")||declared==null)return false;
        String text=declared.trim();
        return (text.matches("(?i)[a-f0-9]{32}")&&text.equalsIgnoreCase(expected))||https(text);
    }
    private static String segment(String raw,boolean identifier){
        if(raw.isEmpty())throw new IllegalArgumentException();
        String value;
        try{value=URLDecoder.decode(raw.replace("+","%2B"),"UTF-8");}
        catch(Exception invalid){throw new IllegalArgumentException();}
        if(value.isEmpty()||value.length()>256||!value.trim().equals(value)||value.equals(".")||value.equals("..")
                ||value.indexOf('\uFFFD')>=0||value.indexOf('%')>=0||value.indexOf('/')>=0||value.indexOf('\\')>=0
                ||value.indexOf('?')>=0||value.indexOf('#')>=0||value.indexOf('@')>=0||value.indexOf(';')>=0
                ||value.indexOf(':')>=0||value.chars().anyMatch(ch->Character.isISOControl(ch)||Character.getType(ch)==Character.FORMAT))
            throw new IllegalArgumentException();
        if(identifier&&(!value.matches("[A-Za-z0-9._-]{1,128}")||value.startsWith("-")))throw new IllegalArgumentException();
        return value;
    }
    private static String encode(String value){
        StringBuilder out=new StringBuilder();
        for(byte b:value.getBytes(StandardCharsets.UTF_8)){
            int c=b&255;
            if(c>='a'&&c<='z'||c>='A'&&c<='Z'||c>='0'&&c<='9'||c=='-'||c=='_'||c=='.'||c=='~')out.append((char)c);
            else out.append('%').append("0123456789ABCDEF".charAt(c>>4)).append("0123456789ABCDEF".charAt(c&15));
        }return out.toString();
    }
    static final class Plan{
        final String owner,repo,ref,path,encodedPath;
        Plan(String owner,String repo,String ref,String path,String encodedPath){this.owner=owner;this.repo=repo;this.ref=ref;this.path=path;this.encodedPath=encodedPath;}
        private String root(){return "https://gitee.com/api/v5/repos/"+encode(owner)+"/"+encode(repo);}
        URI contents(){return URI.create(root()+"/contents/"+encodedPath+"?ref="+encode(ref));}
        URI blob(String sha){return URI.create(root()+"/git/blobs/"+sha);}
        URI repo(){return URI.create(root());}
        URI branch(){return URI.create(root()+"/branches/"+encode(ref));}
        URI commit(String sha){return URI.create(root()+"/commits/"+sha);}
        URI tree(String sha){return URI.create(root()+"/git/trees/"+sha);}
    }
    private static String join(List<String> segments){StringBuilder out=new StringBuilder();for(String s:segments){if(out.length()>0)out.append('/');out.append(s);}return out.toString();}
    static Plan plan(String address){return plan(address,false);}
    // Metadata for an explicitly selected new official object; the original query is never forwarded.
    static Plan plan(String address,boolean candidate){
        try{
            if(address==null||address.length()>4096||!https(address))return null;
            URI u=URI.create(address);
            if(!"gitee.com".equalsIgnoreCase(u.getHost())||(u.getPort()!=-1&&u.getPort()!=443)||(!candidate&&u.getRawQuery()!=null))return null;
            String[] parts=u.getRawPath().split("/",-1);
            if(parts.length<6||!parts[0].isEmpty()||!"raw".equals(parts[3]))return null;
            String owner=segment(parts[1],true),repo=segment(parts[2],true),ref=segment(parts[4],true);
            List<String> path=new ArrayList<>(),enc=new ArrayList<>();
            for(int i=5;i<parts.length;i++){String value=segment(parts[i],false);path.add(value);enc.add(encode(value));}
            return new Plan(owner,repo,ref,join(path),join(enc));
        }catch(RuntimeException invalid){return null;}
    }
    private static final class Metadata{
        String type,path,encoding,content,sha;int size=-1;
    }
    private static Metadata object(JsonReader in)throws IOException,Rejected{
        if(in.peek()!=JsonToken.BEGIN_OBJECT)throw new Rejected(Result.MALFORMED);
        in.beginObject();Metadata m=new Metadata();Set<String> fields=new HashSet<>();
        while(in.hasNext()){
            String name=in.nextName();
            switch(name){
                case "type":case "path":case "encoding":case "content":case "sha":case "size":
                    if(!fields.add(name))throw new Rejected(Result.MALFORMED);
                    if("size".equals(name)){
                        if(in.peek()!=JsonToken.NUMBER)throw new Rejected(Result.MALFORMED);
                        String size=in.nextString();if(!size.matches("[0-9]{1,10}"))throw new Rejected(Result.MALFORMED);
                        long amount=Long.parseLong(size);if(amount>MAX_FILE)throw new Rejected(Result.TOO_LARGE);m.size=(int)amount;
                    }else{
                        if("content".equals(name)&&in.peek()==JsonToken.NULL){in.nextNull();break;}
                        if(in.peek()!=JsonToken.STRING)throw new Rejected(Result.MALFORMED);
                        String value=in.nextString();
                        switch(name){case "type":m.type=value;break;case "path":m.path=value;break;case "encoding":m.encoding=value;break;case "content":m.content=value;break;case "sha":m.sha=value;break;}
                    }
                    break;
                default:in.skipValue(); // download_url, html_url and unknown metadata are never followed.
            }
        }in.endObject();return m;
    }
    private static Metadata parse(byte[] json)throws Rejected{
        if(json==null||json.length==0)throw new Rejected(Result.MALFORMED);
        if(json.length>MAX_JSON)throw new Rejected(Result.TOO_LARGE);
        try(JsonReader in=new JsonReader(new InputStreamReader(new ByteArrayInputStream(json),StandardCharsets.UTF_8))){
            in.setLenient(false);Metadata m;
            if(in.peek()==JsonToken.BEGIN_ARRAY){in.beginArray();m=object(in);if(in.hasNext())throw new Rejected(Result.MALFORMED);in.endArray();}
            else m=object(in);
            if(in.peek()!=JsonToken.END_DOCUMENT||m.size<=0||m.sha==null||!m.sha.matches("(?i)[a-f0-9]{40}|[a-f0-9]{64}"))throw new Rejected(Result.MALFORMED);
            m.sha=m.sha.toLowerCase(Locale.ROOT);return m;
        }catch(IOException|RuntimeException bad){throw new Rejected(Result.MALFORMED);}
    }
    private static Metadata get(Transport transport,URI uri,long deadline)throws IOException,Rejected{
        long remain=deadline-SystemClock.elapsedRealtime();
        if(remain<=0||Thread.currentThread().isInterrupted())throw new Rejected(Result.TIMEOUT);
        Reply response=transport.get(uri,MAX_JSON,remain);
        if(response==null)throw new Rejected(Result.IO);
        if(response.status==401||response.status==403||response.status==404||response.status==429)throw new Rejected(Result.DENIED);
        if(response.status!=200)throw new Rejected(Result.HTTP);
        return parse(response.body);
    }
    private static byte[] bytes(Metadata m)throws Rejected{
        if(!"base64".equalsIgnoreCase(m.encoding)||m.content==null||m.content.isEmpty())throw new Rejected(Result.MALFORMED);
        int wanted=((m.size+2)/3)*4;
        StringBuilder chars=new StringBuilder(Math.min(wanted,m.content.length()));
        for(int i=0;i<m.content.length();i++){
            char ch=m.content.charAt(i);if(ch=='\r'||ch=='\n')continue;
            if(!(ch>='A'&&ch<='Z'||ch>='a'&&ch<='z'||ch>='0'&&ch<='9'||ch=='+'||ch=='/'||ch=='='))throw new Rejected(Result.MALFORMED);
            if(chars.length()>=wanted)throw new Rejected(Result.MISMATCH);chars.append(ch);
        }
        if(chars.length()!=wanted)throw new Rejected(Result.MISMATCH);
        String text=chars.toString();byte[] bytes;
        try{bytes=Base64.decode(text,Base64.DEFAULT);}
        catch(RuntimeException invalid){throw new Rejected(Result.MALFORMED);}
        if(bytes.length!=m.size||!Base64.encodeToString(bytes,Base64.NO_WRAP).equals(text))throw new Rejected(Result.MISMATCH);
        return bytes;
    }
    private static String digest(String algorithm,byte[] prefix,byte[] bytes)throws Exception{
        MessageDigest d=MessageDigest.getInstance(algorithm);if(prefix!=null)d.update(prefix);return LumiSignatures.hex(d.digest(bytes));
    }
    /** Read an already selected immutable object, not the raw URL or a guessed replacement. */
    static Result fixedBlob(Plan plan,String sha,int size,File target,Transport transport){
        try{
            if(plan==null||size<=0||size>MAX_FILE||!sha.matches("[a-f0-9]{40}|[a-f0-9]{64}"))return Result.MALFORMED;
            long deadline=SystemClock.elapsedRealtime()+TIMEOUT;
            Metadata m=get(transport,plan.blob(sha),deadline);
            if(!sha.equals(m.sha)||m.size!=size)return Result.MISMATCH;
            byte[] data=bytes(m);
            String computed=digest(sha.length()==64?"SHA-256":"SHA-1",("blob "+size+"\0").getBytes(StandardCharsets.US_ASCII),data);
            if(!sha.equals(computed))return Result.MISMATCH;
            if(Thread.currentThread().isInterrupted()||SystemClock.elapsedRealtime()>=deadline)return Result.TIMEOUT;
            try(OutputStream out=new FileOutputStream(target)){out.write(data);}
            return Result.OK;
        }catch(Rejected rejected){return rejected.result;}
        catch(BoundExceeded big){return Result.TOO_LARGE;}
        catch(IOException network){return tls(network)?Result.TLS:expired(network)?Result.TIMEOUT:Result.IO;}
        catch(Exception invalid){return Result.IO;}
    }
    static boolean verifyFixed(File file,String sha,int size){
        if(file==null||!file.isFile()||file.length()!=size||size<=0||size>MAX_FILE)return false;
        try(InputStream in=new FileInputStream(file)){
            MessageDigest md=MessageDigest.getInstance(sha.length()==64?"SHA-256":"SHA-1");
            md.update(("blob "+size+"\0").getBytes(StandardCharsets.US_ASCII));
            byte[] buffer=new byte[8192];int count,total=0;
            while((count=in.read(buffer))!=-1){
                if(Thread.currentThread().isInterrupted()||count>size-total)return false;
                total+=count;md.update(buffer,0,count);
            }
            return total==size&&sha.equals(LumiSignatures.hex(md.digest()));
        }catch(Exception invalid){return false;}
    }
    public static boolean targetFailure(IOException failure){LumiTransportEvidence e=LumiTransportEvidence.find(failure);return e!=null&&CDN_DIGEST.equals(e.hostDigest)&&e.port==443&&tls(failure);}
    public static Result recover(String source,String original,String declared,String expected,IOException failure,File target,Transport transport){
        // Both the original declaration and the actual verified TLS failure must agree: never infer from HTTP status alone.
        Plan p=plan(original);
        if(p==null||!targetFailure(failure))return Result.NOT_APPLICABLE;
        if(!eligibleChecksum(source,declared,expected))return Result.NO_CHECKSUM;
        if(Thread.currentThread().isInterrupted())return Result.TIMEOUT;
        long deadline=SystemClock.elapsedRealtime()+TIMEOUT;
        try{
            Metadata m=get(transport,p.contents(),deadline);
            if(!"file".equals(m.type)||!p.path.equals(m.path))throw new Rejected(Result.MISMATCH);
            if(m.content==null||m.content.isEmpty()){
                Metadata blob=get(transport,p.blob(m.sha),deadline);
                if(!m.sha.equals(blob.sha)||m.size!=blob.size)throw new Rejected(Result.MISMATCH);
                m=blob;
            }
            byte[] bytes=bytes(m);
            byte[] prefix=("blob "+bytes.length+"\0").getBytes(StandardCharsets.US_ASCII);
            String object=digest(m.sha.length()==64?"SHA-256":"SHA-1",prefix,bytes);
            if(!m.sha.equals(object)||!expected.equalsIgnoreCase(digest("MD5",null,bytes)))throw new Rejected(Result.MISMATCH);
            if(Thread.currentThread().isInterrupted()||SystemClock.elapsedRealtime()>=deadline)return Result.TIMEOUT;
            // This is the upstream private staged file, and its regular JarArtifact archive/digest checks
            // and atomic installation/rollback still run before any plugin byte is loaded.
            try(OutputStream out=new FileOutputStream(target)){out.write(bytes);}
            return Result.OK;
        }catch(Rejected invalid){return invalid.result;}
        catch(BoundExceeded big){return Result.TOO_LARGE;}
        catch(IOException network){return tls(network)?Result.TLS:expired(network)?Result.TIMEOUT:Result.IO;}
        catch(Exception unavailable){return Result.IO;}
    }
}
