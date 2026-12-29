package cn.jingjing.ledger;
import java.nio.file.*;
import java.util.*;

/** Compile separately with each release so old backups really come from 4G.1. */
public class LegacyCheck {
    public static void main(String[] args)throws Exception{
        Path dir=Paths.get(args[1]);
        char[] pass="synthetic-only".toCharArray(),pin="0031".toCharArray();
        String recovery=Archive.recoveryCode(new byte[16]);
        Path one=dir.resolve("old1.jjbk"),two=dir.resolve("old2.jjbk");
        if("write".equals(args[0])){
            Book.Row row=Book.sample(0);row.rev=1;row.note="合成旧版凭证";
            Archive.Data data=new Archive.Data(0,UUID.randomUUID().toString(),Collections.singletonList(row));
            Files.write(one,Archive.seal(data,pass),StandardOpenOption.CREATE_NEW);
            Files.write(two,Archive.sealPin(data,pin,recovery),StandardOpenOption.CREATE_NEW);
        }else{
            byte[] a=Files.readAllBytes(one),b=Files.readAllBytes(two);
            if(a[4]!=1||b[4]!=2)throw new AssertionError("old format");
            for(Archive.Data data:Arrays.asList(Archive.open(a,pass),Archive.openPin(b,pin,recovery))){
                if(data.scope!=0||data.rows.size()!=1||data.rows.get(0).amount!=1850||
                    !"合成旧版凭证".equals(data.rows.get(0).note)||data.getClass().getDeclaredField("balance").get(data)!=null)
                    throw new AssertionError("legacy file");
            }
            System.out.println("PASS 2 cross-version archives (4G.1 -> 0.2.2)");
        }
    }
}
