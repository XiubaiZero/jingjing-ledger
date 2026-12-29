package cn.jingjing.ledger;
import java.io.*;
import java.util.*;

public final class BackupCheck {
    static int count;
    static void ok(boolean b){if(!b)throw new AssertionError("case "+(count+1));count++;}
    interface Try {void run()throws Exception;}
    static void fail(Try op){
        try{op.run();}catch(Exception expected){ok(true);return;}
        throw new AssertionError("exception expected");
    }
    static class Target implements ExportPlan.Destination{
        final ByteArrayOutputStream saved=new ByteArrayOutputStream();
        int calls;
        public OutputStream open(){calls++;return saved;}
        public byte[] read(){return saved.toByteArray();}
    }
    // Independent 4G.1 payload layout, also used for authenticated trailing-byte fixtures.
    static byte[] fixture(Archive.Data d,char[] pass,int version,boolean extra)throws Exception{
        byte[] header={'J','J','B','K',(byte)version},salt=new byte[16],iv=new byte[12];
        java.security.SecureRandom rng=new java.security.SecureRandom();rng.nextBytes(salt);rng.nextBytes(iv);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(bytes);
        out.writeInt(d.scope);out.writeUTF(d.id);out.writeInt(d.rows.size());
        for(Book.Row r:d.rows)r.write(out);
        if(version>=3)out.writeBoolean(false);
        if(extra)out.writeByte(42);
        byte[] encrypted=Archive.cipher(javax.crypto.Cipher.ENCRYPT_MODE,pass,salt,iv,header).doFinal(bytes.toByteArray());
        bytes.reset();bytes.write(header);bytes.write(salt);bytes.write(iv);bytes.write(encrypted);
        return bytes.toByteArray();
    }
    public static void main(String[] args)throws Exception{
        for(String s:new String[]{"","0","001","00000","12345","12a3","123 "," 1234","12.3","０１２３","abcd","1234567890"})ok(!ExportPlan.pin(s));
        ok(ExportPlan.pin("0000"));ok(ExportPlan.pin("0123"));ok(ExportPlan.pin("9999"));
        ok(ExportPlan.match("0031","0031"));ok(!ExportPlan.match("0031","0032"));ok(!ExportPlan.match("123","123"));
        Book.Row r=Book.sample(0);r.rev=1;
        Archive.Data data=new Archive.Data(1,UUID.randomUUID().toString(),Collections.singletonList(r));
        char[] old="旧密码示例-012345".toCharArray();
        byte[] original=Archive.seal(data,old);
        ok(Archive.open(original,old).rows.get(0).amount==1850);
        Target target=new Target();
        fail(()->new ExportPlan(0,"",null));
        fail(()->new ExportPlan(1,"",new byte[0]));
        ExportPlan cancelled=new ExportPlan(1,"",original.clone());
        ok(!cancelled.finish(1,null));
        ok(!cancelled.finish(1,target));ok(target.calls==0);
        ok(!new ExportPlan(1,"",original.clone()).finish(0,target));ok(target.calls==0);
        ExportPlan success=new ExportPlan(1,"",original.clone());
        ok(success.finish(1,target));ok(Arrays.equals(original,target.read()));ok(target.calls==1);
        ok(!success.finish(1,target));ok(target.calls==1);
        Target bad=new Target(){public byte[] read(){return new byte[0];}};
        fail(()->new ExportPlan(1,"",original.clone()).finish(1,bad));
        ok(bad.calls==1);

        char[] pin="0031".toCharArray();
        byte[] entropy=new byte[16];new java.security.SecureRandom().nextBytes(entropy);
        String code=Archive.recoveryCode(entropy);
        ok(code.matches("[A-F0-9]{4}(-[A-F0-9]{4}){7}"));
        ok(!Archive.isPinFile(original));
        byte[] newer=Archive.sealPin(data,pin,code);
        ok(Archive.isPinFile(newer));
        ok(Archive.openPin(newer,pin,code).scope==1);
        ok(Archive.openPin(newer,pin,code.toLowerCase(Locale.ROOT).replace("-","")).rows.get(0).amount==1850);
        fail(()->Archive.openPin(newer,"0032".toCharArray(),code));
        ok(original[4]==3&&newer[4]==4);
        ok(Archive.openPin(newer,pin,code).balance==null);
        Archive.Data personal=new Archive.Data(0,data.id,data.rows);
        byte[] one=fixture(personal,old,1,false),two=fixture(personal,Archive.combine(code,pin),2,false);
        ok(!Archive.isPinFile(one));ok(Archive.isPinFile(two));
        for(Archive.Data legacy:Arrays.asList(Archive.open(one,old),Archive.openPin(two,pin,code))){
            ok(legacy.balance==null);ok(legacy.scope==0);ok(legacy.rows.get(0).id.equals(r.id));ok(legacy.id.equals(data.id));
        }
        for(int version:new int[]{1,3})fail(()->Archive.open(fixture(personal,old,version,true),old));
        for(int version:new int[]{2,4})fail(()->Archive.openPin(fixture(personal,Archive.combine(code,pin),version,true),pin,code));
        Book.BalanceAnchor anchor=Book.BalanceAnchor.snapshot(-50000,data.rows,Book.today());
        fail(()->new Archive.Data(1,data.id,data.rows,anchor));
        Archive.Data anchored=new Archive.Data(0,data.id,data.rows,anchor);
        for(Archive.Data decoded:Arrays.asList(Archive.open(Archive.seal(anchored,old),old),
                Archive.openPin(Archive.sealPin(anchored,pin,code),pin,code))){
            ok(decoded.balance.fen==-50000);ok(decoded.balance.day.equals(anchor.day));
            ok(decoded.balance.dayNet==-1850);ok(decoded.balance.updatedAt==anchor.updatedAt);
            ok(Book.estimateBalance(decoded.balance,decoded.rows)==-50000);
        }
        Archive.Data only=new Archive.Data(0,data.id,Collections.emptyList(),Book.BalanceAnchor.snapshot(0,Collections.emptyList(),Book.today()));
        ok(Archive.open(Archive.seal(only,old),old).balance.fen==0);
        entropy[0]^=1;
        fail(()->Archive.openPin(newer,pin,Archive.recoveryCode(entropy)));
        fail(()->Archive.openPin(newer,pin,"broken"));
        fail(()->Archive.openPin(original,pin,code));
        fail(()->Archive.open(newer,old));
        fail(()->Archive.sealPin(data,"1a23".toCharArray(),code));
        newer[newer.length-1]^=1;
        fail(()->Archive.openPin(newer,pin,code));
        System.out.println("PASS "+count+" backup checks");
    }
}
