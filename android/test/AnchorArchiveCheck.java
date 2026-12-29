package cn.jingjing.ledger;

import java.nio.file.*;
import java.util.*;
import static cn.jingjing.ledger.Book.*;

public class AnchorArchiveCheck {
    public static void main(String[] args)throws Exception{
        Path dir=Paths.get(args[1]);
        char[] pass="synthetic-archive".toCharArray(),pin="0007".toCharArray();
        String recovery=Archive.recoveryCode(new byte[16]);
        Path a=dir.resolve("anchor3.jjbk"),b=dir.resolve("anchor4.jjbk");
        if(args[0].equals("write")){
            Row row=sample(0);row.rev=1;row.day=java.time.LocalDate.of(2024,1,2);
            BalanceAnchor anchor=new BalanceAnchor(-1250,row.day,-1850,1234);
            Archive.Data data=new Archive.Data(0,UUID.randomUUID().toString(),List.of(row),anchor);
            Files.write(a,Archive.seal(data,pass),StandardOpenOption.CREATE_NEW);
            Files.write(b,Archive.sealPin(data,pin,recovery),StandardOpenOption.CREATE_NEW);
        }else{
            byte[] three=Files.readAllBytes(a),four=Files.readAllBytes(b);
            if(three[4]!=3||four[4]!=4)throw new AssertionError("anchor format");
            for(Archive.Data data:List.of(Archive.open(three,pass),Archive.openPin(four,pin,recovery))){
                BalanceAnchor x=data.balance;
                if(data.scope!=0||data.rows.size()!=1||data.rows.get(0).amount!=1850||
                    x.fen!=-1250||x.dayNet!=-1850||x.updatedAt!=1234||!x.day.equals(data.rows.get(0).day)||
                    estimateBalance(x,data.rows)!=-1250)throw new AssertionError("anchor roundtrip");
            }
            System.out.println("PASS 2 cross-version archives (3/4) "+args[2]);
        }
    }
}
