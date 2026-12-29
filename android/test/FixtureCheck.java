package cn.jingjing.ledger;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static cn.jingjing.ledger.Book.*;

public final class FixtureCheck {
    public static void main(String[] args)throws Exception{
        List<Row> prior=new ArrayList<>();
        for(String file:new String[]{"bill.xlsx","utf-8-sig.csv","gb18030.csv","bill.zip"}){
            Path input=Paths.get(args[0],file);
            try(InputStream in=Files.newInputStream(input)){
                WechatImport.Preview p=WechatImport.parse(in,file,List.of());
                validate(p.rows);
                if(p.total!=10||p.rows.size()!=8||p.invalid!=1||p.duplicates!=1||p.drafts!=1||
                    !Arrays.equals(p.counts,new int[]{4,1,2,1})||report(p.rows,p.rows.get(0).day,0).net()!=-7400)
                    throw new AssertionError(file+": "+p.summary());
                if(prior.isEmpty())prior=p.rows;
            }
            try(InputStream in=Files.newInputStream(input)){
                WechatImport.Preview again=WechatImport.parse(in,file,prior);
                if(again.duplicates!=9||again.invalid!=1||!again.rows.isEmpty())throw new AssertionError(file);
            }
            List<Row> kept=new ArrayList<>(prior);
            java.time.LocalDate day=prior.get(0).day;
            List<Row> plan=deleteRangePlan(kept,day,day.plusDays(1));
            kept.removeAll(plan);validate(kept);
            if(plan.size()!=7||plan.get(0).type!=REFUND||kept.size()!=1||kept.get(0).state==LIVE)
                throw new AssertionError("delete plan "+file);
            try(InputStream in=Files.newInputStream(input)){
                WechatImport.Preview reimport=WechatImport.parse(in,file,kept);
                reimport.verify(kept);
                if(reimport.rows.size()!=7||reimport.duplicates!=2||reimport.drafts!=0)
                    throw new AssertionError("reimport "+file+": "+reimport.summary());
                for(Row restored:reimport.rows){
                    Row old=duplicateOf(plan,restored.hash);
                    if(old==null||old.id.equals(restored.id))throw new AssertionError("fingerprint "+file);
                }
                kept.addAll(reimport.rows);validate(kept);
                if(report(kept,day,0).net()!=-7400)throw new AssertionError("net "+file);
            }
        }
        System.out.println("PASS 4 synthetic fixtures + 4 overlapping imports + 4 reimports after deletion");
    }
}
