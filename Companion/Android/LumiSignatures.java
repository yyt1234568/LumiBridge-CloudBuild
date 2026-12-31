// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.server.process;

import android.util.Base64;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.Arrays;
import java.util.Locale;

/** Standard P-256 ECDSA-SHA256. No private device keys are held by Android. */
final class LumiSignatures {
    private LumiSignatures(){}
    static byte[] canonicalDecode(String v,int max) {
        if(v==null||v.length()>max||!v.matches("[A-Za-z0-9_-]+"))throw new IllegalArgumentException();
        byte[] bytes=Base64.decode(v,Base64.URL_SAFE|Base64.NO_PADDING|Base64.NO_WRAP);
        if(!LumiTrust.enc(bytes).equals(v))throw new IllegalArgumentException();
        return bytes;
    }
    private static PublicKey publicKey(String value)throws GeneralSecurityException{
        byte[] b=canonicalDecode(value,87);
        if(b.length!=65||b[0]!=4)throw new IllegalArgumentException();
        AlgorithmParameters parameters=AlgorithmParameters.getInstance("EC");
        parameters.init(new ECGenParameterSpec("secp256r1"));
        ECParameterSpec spec=parameters.getParameterSpec(ECParameterSpec.class);
        BigInteger x=new BigInteger(1,Arrays.copyOfRange(b,1,33)),y=new BigInteger(1,Arrays.copyOfRange(b,33,65));
        BigInteger p=((ECFieldFp)spec.getCurve().getField()).getP();
        if(x.compareTo(p)>=0||y.compareTo(p)>=0||!y.modPow(BigInteger.valueOf(2),p).equals(
                x.modPow(BigInteger.valueOf(3),p).add(spec.getCurve().getA().multiply(x)).add(spec.getCurve().getB()).mod(p)))
            throw new IllegalArgumentException();
        return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x,y),spec));
    }
    static boolean verifies(String key,String message,String proof){
        try{
            byte[] sig=canonicalDecode(proof,100);
            if(sig.length<8||sig.length>72)return false;
            Signature s=Signature.getInstance("SHA256withECDSA");
            s.initVerify(publicKey(key));s.update(message.getBytes(StandardCharsets.UTF_8));return s.verify(sig);
        }catch(GeneralSecurityException|RuntimeException invalid){return false;}
    }
    static String fingerprint(String key){
        byte[] digest=LumiTrust.hash("LumiBridge-device-key-v2\n"+key);
        return hex(Arrays.copyOf(digest,8));
    }
    static String hex(byte[] bytes){
        StringBuilder b=new StringBuilder();
        for(byte x:bytes)b.append(String.format(Locale.ROOT,"%02x",x&255));
        return b.toString();
    }
}
