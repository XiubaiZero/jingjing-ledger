package cn.jingjing.ledger;

import android.content.*;
import android.security.keystore.*;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class SyncKey {
    static final String ALIAS="jingjing.sync.1";
    static SharedPreferences pref(){return Sync.p();}
    static synchronized String key(String replacement)throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(replacement!=null&&replacement.isEmpty()){
            if(!pref().edit().remove("key").putBoolean("on",false).commit())throw new GeneralSecurityException();
            if(ks.containsAlias(ALIAS))ks.deleteEntry(ALIAS);return "";
        }
        SecretKey key=(SecretKey)ks.getKey(ALIAS,null);
        if(key==null){
            if(replacement==null)throw new GeneralSecurityException();
            KeyGenerator generator=KeyGenerator.getInstance("AES","AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            key=generator.generateKey();
        }
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        if(replacement!=null){
            cipher.init(Cipher.ENCRYPT_MODE,key);
            byte[] iv=cipher.getIV(),plain=replacement.getBytes(StandardCharsets.UTF_8);
            try{
                byte[] encoded=cipher.doFinal(plain);
                if(iv.length!=12)throw new GeneralSecurityException();
                byte[] block=Arrays.copyOf(iv,iv.length+encoded.length);
                System.arraycopy(encoded,0,block,iv.length,encoded.length);
                if(!pref().edit().putString("key",Base64.getEncoder().encodeToString(block)).commit())throw new GeneralSecurityException();
                return "";
            }finally{Arrays.fill(plain,(byte)0);}
        }
        byte[] block=Base64.getDecoder().decode(pref().getString("key",""));
        cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,block,0,12));
        byte[] plain=cipher.doFinal(block,12,block.length-12);
        try{return new String(plain,StandardCharsets.UTF_8);}finally{Arrays.fill(plain,(byte)0);}
    }
}
