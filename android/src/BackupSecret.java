package cn.jingjing.ledger;

import android.content.*;
import android.security.keystore.*;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import java.util.*;

final class BackupSecret {
    private static final String ALIAS="jingjing.local.archive.v2";
    private static final String STORE="AndroidKeyStore";
    static boolean exists(Context context){
        return context.getSharedPreferences("backup_keys",0).contains("wrapped");
    }
    // Called on the DB worker. Never replace a previously stored key silently.
    static String get(Context context,boolean create)throws Exception{
        return access(context,create,null);
    }
    static void remember(Context context,String verified)throws Exception{
        if(!exists(context))access(context,true,verified);
    }
    private static synchronized String access(Context context,boolean create,String verified)throws Exception{
        SharedPreferences prefs=context.getSharedPreferences("backup_keys",0);
        String wrapped=prefs.getString("wrapped",null);
        if(wrapped==null&&!create)throw new KeyStoreException();
        KeyStore ks=KeyStore.getInstance(STORE);
        ks.load(null);
        SecretKey key=(SecretKey)ks.getKey(ALIAS,null);
        if(key==null){
            if(wrapped!=null)throw new KeyStoreException();
            KeyGenerator gen=KeyGenerator.getInstance("AES",STORE);
            gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            key=gen.generateKey();
        }
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        if(wrapped==null){
            byte[] random=new byte[16];
            if(verified==null)new SecureRandom().nextBytes(random);
            else{
                String s=verified.replace("-","").replace(" ","");
                for(int i=0;i<16;i++)random[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);
            }
            try{
                c.init(Cipher.ENCRYPT_MODE,key);
                byte[] iv=c.getIV(),encrypted=c.doFinal(random);
                if(iv.length!=12)throw new GeneralSecurityException();
                byte[] box=Arrays.copyOf(iv,iv.length+encrypted.length);
                System.arraycopy(encrypted,0,box,iv.length,encrypted.length);
                wrapped=Base64.getEncoder().encodeToString(box);
                if(!prefs.edit().putString("wrapped",wrapped).commit())throw new KeyStoreException();
            }finally{Arrays.fill(random,(byte)0);}
        }
        byte[] box=Base64.getDecoder().decode(wrapped);
        Cipher unlock=Cipher.getInstance("AES/GCM/NoPadding");
        unlock.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,box,0,12));
        byte[] secret=unlock.doFinal(box,12,box.length-12);
        try{return Archive.recoveryCode(secret);}finally{Arrays.fill(secret,(byte)0);}
    }
}
