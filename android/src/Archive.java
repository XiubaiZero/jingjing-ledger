package cn.jingjing.ledger;

import java.util.*;
import java.io.*;
import java.security.SecureRandom;
import javax.crypto.*;
import javax.crypto.spec.*;
import static cn.jingjing.ledger.Book.*;

final class Archive {
    static final int LIMIT=16*1024*1024;
    static final byte[] MAGIC={'J','J','B','K',1};
    static final byte[] PIN_MAGIC={'J','J','B','K',2};
    static final byte[] V3={'J','J','B','K',3},V3_PIN={'J','J','B','K',4};
    static boolean isPinFile(byte[] file){
        check(file.length>49&&file.length<=LIMIT,"文件大小无效");
        byte[] tag=Arrays.copyOf(file,5);
        if(Arrays.equals(tag,PIN_MAGIC)||Arrays.equals(tag,V3_PIN))return true;
        check(Arrays.equals(tag,MAGIC)||Arrays.equals(tag,V3),"无法识别备份格式");return false;
    }
    static String recoveryCode(byte[] key){
        check(key.length==16,"恢复码格式错误");
        StringBuilder b=new StringBuilder();
        for(int i=0;i<16;i++){
            if(i>0&&i%2==0)b.append('-');
            b.append(String.format(Locale.ROOT,"%02X",key[i]&255));
        }
        return b.toString();
    }
    static char[] combine(String recovery,char[] pin){
        String s=recovery.replace("-","").replace(" ","").toUpperCase(Locale.ROOT);
        check(s.matches("[A-F0-9]{32}"),"请输入原设备的恢复码");
        check(ExportPlan.pin(java.nio.CharBuffer.wrap(pin)),"请输入 4 位数字");
        char[] pass=new char[36];s.getChars(0,32,pass,0);
        System.arraycopy(pin,0,pass,32,4);return pass;
    }
    static final class Data {
        final int scope;final String id;final List<Row> rows;
        final BalanceAnchor balance;
        Data(int s,String i,List<Row> r){this(s,i,r,null);}
        Data(int s,String i,List<Row> r,BalanceAnchor b){
            check(s==0||b==null,"练习账本不包含余额");
            scope=s;id=i;rows=r;balance=b;
        }
    }
    static Cipher cipher(int mode,char[] password,byte[] salt,byte[] iv,byte[] header)throws Exception{
        PBEKeySpec spec=new PBEKeySpec(password,salt,600000,256);
        byte[] raw=null;
        try{
            raw=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode,new SecretKeySpec(raw,"AES"),new GCMParameterSpec(128,iv));
            cipher.updateAAD(header);return cipher;
        }finally{spec.clearPassword();if(raw!=null)Arrays.fill(raw,(byte)0);}
    }
    static byte[] seal(Data data,char[] pass)throws Exception{
        return seal(data,pass,V3);
    }
    static byte[] sealPin(Data data,char[] pin,String recovery)throws Exception{
        char[] key=combine(recovery,pin);
        try{return seal(data,key,V3_PIN);}finally{Arrays.fill(key,'\0');}
    }
    private static byte[] seal(Data data,char[] pass,byte[] header)throws Exception{
        validate(data.rows);
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(buf);
        out.writeInt(data.scope);out.writeUTF(data.id);out.writeInt(data.rows.size());
        for(Row r:data.rows)r.write(out);
        BalanceAnchor b=data.balance;
        out.writeBoolean(b!=null);
        if(b!=null){
            out.writeLong(b.fen);out.writeLong(b.day.toEpochDay());out.writeLong(b.dayNet);out.writeLong(b.updatedAt);
        }
        byte[] salt=new byte[16],iv=new byte[12];
        SecureRandom random=new SecureRandom();random.nextBytes(salt);random.nextBytes(iv);
        byte[] crypt=cipher(Cipher.ENCRYPT_MODE,pass,salt,iv,header).doFinal(buf.toByteArray());
        buf.reset();buf.write(header);buf.write(salt);buf.write(iv);buf.write(crypt);
        check(buf.size()<=LIMIT,"备份文件过大");return buf.toByteArray();
    }
    static Data open(byte[] file,char[] pass)throws Exception{
        check(!isPinFile(file),"请选择旧版备份");return decode(file,pass,Arrays.copyOf(file,5));
    }
    static Data openPin(byte[] file,char[] pin,String recovery)throws Exception{
        check(isPinFile(file),"请选择新版备份");
        char[] key=combine(recovery,pin);
        try{return decode(file,key,Arrays.copyOf(file,5));}finally{Arrays.fill(key,'\0');}
    }
    private static Data decode(byte[] file,char[] pass,byte[] header)throws Exception{
        byte[] raw=cipher(Cipher.DECRYPT_MODE,pass,Arrays.copyOfRange(file,5,21),Arrays.copyOfRange(file,21,33),header)
            .doFinal(file,33,file.length-33);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            int scope=in.readInt();String id=in.readUTF();int n=in.readInt();
            check((scope==0||scope==1)&&UUID.fromString(id).toString().equals(id)&&n>=0&&n<=MAX,"备份内容无效");
            List<Row> rows=new ArrayList<>();
            for(int i=0;i<n;i++)rows.add(Row.read(in));
            BalanceAnchor balance=null;
            if(header[4]>=3){
                int flag=in.readUnsignedByte();
                check(flag<=1,"余额标记无效");
                if(flag==1)balance=new BalanceAnchor(in.readLong(),java.time.LocalDate.ofEpochDay(in.readLong()),in.readLong(),in.readLong());
            }
            check(in.read()==-1,"备份含额外数据");validate(rows);
            return new Data(scope,id,rows,balance);
        }finally{Arrays.fill(raw,(byte)0);}
    }
}
