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

final class Ai {
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    static final AtomicBoolean running=new AtomicBoolean();
    static final String ALIAS="jingjing.deepseek.key.1";
    static SharedPreferences pref(){return Meter.app.getSharedPreferences("vision_4b",0);}
    static boolean configured(){return pref().contains("key");}
    static boolean enabled(){return configured()&&pref().getBoolean("on",false);}
    static int limit(){return pref().getInt("limit",30);}
    static String day(){return Book.today().toString();}
    static String month(){return day().substring(0,7);}
    static int used(){return day().equals(pref().getString("day",""))?pref().getInt("used",0):0;}
    static synchronized boolean reserve(){
        if(!enabled()||used()>=limit())return false;
        return pref().edit().putString("day",day()).putInt("used",used()+1).commit();
    }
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
                if(!pref().edit().putString("key",Base64.getEncoder().encodeToString(block)).putBoolean("on",true).commit())throw new GeneralSecurityException();
                return "";
            }finally{Arrays.fill(plain,(byte)0);}
        }
        byte[] block=Base64.getDecoder().decode(pref().getString("key",""));
        cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,block,0,12));
        byte[] plain=cipher.doFinal(block,12,block.length-12);
        try{return new String(plain,StandardCharsets.UTF_8);}finally{Arrays.fill(plain,(byte)0);}
    }
    static long stat(String key){return pref().getLong(key,0);}
    static long current(String period,String field){
        return period.equals(pref().getString(period.length()==7?"m":"d",""))?stat((period.length()==7?"m":"d")+field):0;
    }
    static synchronized void record(String date,Vision.Usage usage,String result,String hash){
        SharedPreferences.Editor e=pref().edit();
        for(String period:new String[]{date,date.substring(0,7)}){
            String p=period.length()==7?"m":"d";
            e.putString(p,period);
            for(String field:new String[]{"calls","ok","other","fail","input","output","cost","unknown","ms","slow"}){
                long n=current(period,field);
                if(field.equals(result)||field.equals("calls"))n++;
                if(field.equals("ms"))n+=usage.ms;
                if(field.equals("slow"))n=Math.max(n,usage.ms);
                if(usage.known()){
                    if(field.equals("input"))n+=usage.input;
                    if(field.equals("output"))n+=usage.output;
                    if(field.equals("cost"))n+=usage.units();
                }else if(field.equals("unknown"))n++;
                e.putLong(p+field,n);
            }
        }
        e.putString("sent",Logic.prepend(hash,pref().getString("sent",""),100,true)).apply();
    }
    static synchronized void edits(Book.Row before,Book.Row after,boolean missing){
        SharedPreferences.Editor e=pref().edit().putLong("review",stat("review")+1);
        if(before.amount!=after.amount)e.putLong("amount",stat("amount")+1);
        if(missing||!before.day.equals(after.day))e.putLong("date",stat("date")+1);
        if(before.type!=after.type)e.putLong("type",stat("type")+1);
        if(!before.category().equals(after.category()))e.putLong("category",stat("category")+1);
        e.apply();
    }
    static String report(){
        String m=month();long n=current(m,"calls");
        return "今日请求 "+used()+" / "+limit()+"    本月完成 "+n+
          "\n生成草稿 "+current(m,"ok")+"    非账单 "+current(m,"other")+"    失败或待核 "+current(m,"fail")+
          "\n平均耗时 "+Logic.millis(Logic.mean(current(m,"ms"),(int)n))+"    最慢 "+Logic.millis(n==0?-1:current(m,"slow"))+
          "\n输入 "+current(m,"input")+"    输出 "+current(m,"output")+" tokens"+
          "\n今日估算 "+Vision.Usage.cost(current(day(),"cost"))+"\n本月估算 "+Vision.Usage.cost(current(m,"cost"))+
          "\n本月另有 "+current(m,"unknown")+" 次用量未知"+
          "\n\n累计保存 AI 记录 "+stat("review")+" 笔 · 修改或补充"+
          "\n金额 "+stat("amount")+"    日期 "+stat("date")+"    方向 "+stat("type")+"    分类 "+stat("category");
    }
}
