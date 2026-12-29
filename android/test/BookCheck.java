package cn.jingjing.ledger;
import java.util.*;
import java.time.*;
import static cn.jingjing.ledger.Book.*;

public class BookCheck {
    static int n;
    static void ok(boolean yes){if(!yes)throw new AssertionError("4A check "+(n+1));n++;}
    interface Op {void run()throws Exception;}
    static void rejects(Op op){
        try{op.run();}catch(Exception expected){ok(true);return;}
        throw new AssertionError("Expected failure at "+(n+1));
    }
    static LocalDate d=LocalDate.of(2024,12,31);
    static Row make(int type,long amount,int pay,int cat){
        Row r=new Row();r.day=d;r.type=type;r.amount=amount;r.pay=pay;r.cat=cat;r.rev=1;return r;
    }
    static void totals(List<Row> rows,long net,int count){
        Report r=report(rows,d,0);ok(r.net()==net);ok(r.count==count);
    }
    public static void main(String[] args)throws Exception{
        ok(fen("18.05")==1805);ok(fen(" 9.1 ")==910);ok(fen("0.01")==1);ok(fen("999999999.99")==99999999999L);
        ok(money(-5).equals("-0.05"));ok(money(0).equals("0.00"));
        for(String s:new String[]{"","0","-0.01","0.00","1.123","Infinity","1e5","10,000","1.","1000000000","1+2","¥30"})rejects(()->fen(s));
        ok(start(d,1).equals(LocalDate.of(2024,12,30)));ok(start(d,2).equals(LocalDate.of(2024,12,1)));
        ok(shift(d,0,1).getYear()==2025);ok(shift(d,1,1).getDayOfMonth()==7);ok(shift(start(d,2),2,1).getMonthValue()==1);
        ok(start(LocalDate.of(2024,2,29),2).lengthOfMonth()==29);
        Row x=make(OUT,1850,0,0),y=make(OUT,2000,0,2),z=make(OUT,1600,1,1);
        Row income=make(IN,10000,0,1),ret=make(REFUND,500,0,0);ret.parent=x.id;
        List<Row> all=new ArrayList<>(Arrays.asList(x,y,z,income,ret));validate(all);totals(all,5050,5);
        Report first=report(all,d,2);
        ok(first.in==10000);ok(first.out==5450);ok(first.refund==500);
        ok(first.platforms.get(PAY[0])==3850);ok(first.cats.get("餐饮")==1850);
        Row edit=x.copy();edit.amount=1805;
        Row updated=changed(all,edit,false);ok(updated.rev==2);ok(x.amount==1850);
        all.set(0,updated);totals(all,5095,5);rejects(()->changed(all,edit,false));
        Row cancel=z.copy();cancel.state=VOID;all.set(2,changed(all,cancel,false));totals(all,6695,4);
        rejects(()->changed(all,updated,true));Row less=updated.copy();less.amount=499;rejects(()->changed(all,less,false));
        Row more=make(REFUND,1306,0,0);more.rev=0;more.parent=x.id;rejects(()->changed(all,more,false));
        more.amount=1305;ok(changed(all,more,false).rev==1);
        more.pay=1;rejects(()->changed(all,more,false));more.pay=0;
        more.day=d.minusDays(1);rejects(()->changed(all,more,false));
        more.parent="";rejects(()->changed(all,more,false));more.state=DRAFT;ok(changed(all,more,false).rev==1);
        Row waiting=make(OUT,100,0,1);waiting.state=WAIT;all.add(waiting);
        all.add(make(MOVE,4000,0,0));Row draft=make(IN,8888,1,2);draft.state=DRAFT;all.add(draft);
        totals(all,6695,4);validate(all);
        Row next=make(OUT,22,1,2);next.day=d.plusDays(1);all.add(next);
        totals(all,6695,4);ok(report(all,d,1).net()==6673);ok(report(all,d,2).net()==6695);
        ok(report(all,next.day,2).out==22);ok(report(all,d.plusDays(6),1).count==0);
        Row same=make(OUT,2000,0,2);same.rev=0;ok(similar(all,same));ok(changed(all,same,false).rev==1);
        same.hash="image";y.hash="image";rejects(()->changed(all,same,false));
        same.hash="";same.time="25:30";rejects(()->changed(all,same,false));same.time="23:59";
        ok(changed(all,same,false).time.equals("23:59"));
        same.day=today().plusDays(1);rejects(()->changed(all,same,false));
        Row invalid=updated.copy();invalid.state=VOID;rejects(()->changed(all,invalid,false));

        ok(sample(0).amount==1850);ok(sample(1).amount==2500);ok(sample(2).type==IN);
        ok(sample(3).state==WAIT);ok(sample(4).type==REFUND);
        Archive.Data data=new Archive.Data(1,UUID.randomUUID().toString(),all);
        char[] pass="测试专用-4A-2026!".toCharArray();y.note="测试\n🍎";
        byte[] file=Archive.seal(data,pass);
        Archive.Data restored=Archive.open(file,pass);
        ok(restored.id.equals(data.id));ok(restored.scope==1);ok(restored.rows.size()==all.size());
        ok(restored.rows.get(1).note.equals(y.note));ok(restored.rows.get(4).parent.equals(x.id));totals(restored.rows,6695,4);
        rejects(()->Archive.open(file,"incorrect-password".toCharArray()));
        rejects(()->Archive.open(Arrays.copyOf(file,20),pass));file[file.length-1]^=1;rejects(()->Archive.open(file,pass));

        // 4G G-A01: Duplicate screenshot detection & allowDuplicateRow (clears hash to preserve uniqueness)
        Row h1=make(OUT,1850,0,0);h1.hash="abc123";
        Row hVoid=make(OUT,900,0,0);hVoid.hash="voidhash";hVoid.state=VOID;
        List<Row> dupList=new ArrayList<>(Arrays.asList(h1,hVoid));
        ok(duplicateOf(dupList,"abc123")==h1);
        ok(duplicateOf(dupList,"voidhash")==null);
        ok(duplicateOf(dupList,"")==null);
        Row h2=allowDuplicateRow(h1);h2.id=UUID.randomUUID().toString();h2.rev=1;
        ok(h2.hash.isEmpty());
        dupList.add(h2);validate(dupList); // allowed with empty hash!

        // 4G G-A04: deleteRangePlan orders refunds before parent expenses and blocks cross-day linked refunds
        LocalDate dayA=LocalDate.of(2026,12,25),dayB=LocalDate.of(2026,12,26);
        Row outToday=make(OUT,3000,0,0);outToday.day=dayA;
        Row refToday=make(REFUND,500,0,0);refToday.day=dayA;refToday.parent=outToday.id;
        Row incToday=make(IN,10000,0,4);incToday.day=dayA;
        Row draftToday=make(OUT,200,0,0);draftToday.day=dayA;draftToday.state=DRAFT;
        Row prevDay=make(OUT,500,0,0);prevDay.day=dayA.minusDays(1);
        List<Row> vList=new ArrayList<>(Arrays.asList(outToday,refToday,incToday,draftToday,prevDay));
        List<Row> plan=deleteRangePlan(vList,dayA,dayA.plusDays(1));
        ok(plan.size()==3);
        ok(plan.get(0).id.equals(refToday.id)); // refund MUST come first!
        // Cross-day linked refund on dayB referencing outToday MUST block deleteRangePlan
        Row crossRef=make(REFUND,400,0,0);crossRef.day=dayB;crossRef.parent=outToday.id;
        vList.add(crossRef);
        rejects(()->deleteRangePlan(vList,dayA,dayA.plusDays(1)));

        // 4G.1 FEAT-4G-03: deleteRangePlan for historical day, cross-year week, and month
        LocalDate wMon=LocalDate.of(2024,12,30),wTue=LocalDate.of(2024,12,31),wWed=LocalDate.of(2025,1,1),nextMonth=LocalDate.of(2025,1,10);
        Row wExp1=make(OUT,2000,0,0);wExp1.day=wMon;
        Row wRef1=make(REFUND,500,0,0);wRef1.day=wWed;wRef1.parent=wExp1.id; // cross-year refund inside same week!
        Row wExp2=make(OUT,1500,1,1);wExp2.day=wTue;
        Row wOut=make(OUT,900,0,0);wOut.day=nextMonth;
        List<Row> rangeRows=new ArrayList<>(Arrays.asList(wExp1,wRef1,wExp2,wOut));
        // 1. Historical day (wTue) selects only wExp2
        List<Row> histDay=deleteRangePlan(rangeRows,wTue,wTue.plusDays(1));
        ok(histDay.size()==1&&histDay.get(0).id.equals(wExp2.id));
        // 2. Historical day (wMon) blocked because wRef1 is on wWed (outside day range)
        rejects(()->deleteRangePlan(rangeRows,wMon,wMon.plusDays(1)));
        // 3. Cross-year week [2024-12-30, 2025-01-06) includes both wExp1 and wRef1 -> succeeds with wRef1 FIRST!
        List<Row> weekPlan=deleteRangePlan(rangeRows,wMon,wMon.plusWeeks(1));
        ok(weekPlan.size()==3&&weekPlan.get(0).id.equals(wRef1.id));
        // 4. Month 2024-12 [2024-12-01, 2025-01-01) blocked because wRef1 is in 2025-01 (outside month range)
        rejects(()->deleteRangePlan(rangeRows,LocalDate.of(2024,12,1),LocalDate.of(2025,1,1)));
        // 5. Month 2025-01 [2025-01-01, 2025-02-01) includes wRef1 and wOut -> succeeds with wRef1 first
        List<Row> janPlan=deleteRangePlan(rangeRows,LocalDate.of(2025,1,1),LocalDate.of(2025,2,1));
        ok(janPlan.size()==2&&janPlan.get(0).id.equals(wRef1.id));

        Row move=make(MOVE,400,0,0),expense=make(OUT,500,0,1);
        expense.hash="wx:"+"a".repeat(61);
        Row refund=make(REFUND,50,0,0);refund.parent=expense.id;
        Row wait=make(OUT,5,0,0);wait.state=WAIT;
        Row voided=make(REFUND,30,0,0);voided.state=VOID;voided.parent=expense.id;
        Row batchIncome=make(IN,77,1,0);
        List<Row> batch=new ArrayList<>(List.of(move,expense,wait,draft,voided,batchIncome,refund,next));
        validate(batch);
        List<Row> deleting=deleteRangePlan(batch,d,d.plusDays(1));
        ok(deleting.size()==4);ok(deleting.get(0)==refund);
        ok(deleting.containsAll(List.of(move,batchIncome,expense)));
        ok(!deleting.contains(wait));ok(!deleting.contains(draft));ok(!deleting.contains(voided));
        ok(!deleting.contains(next));ok(batch.size()==8&&expense.rev==1&&expense.state==LIVE);
        ok(deleteRangePlan(batch,d,d).isEmpty());
        for(int pending:new int[]{DRAFT,WAIT}){
            refund.state=pending;
            rejects(()->deleteRangePlan(batch,d,d.plusDays(1)));
            refund.day=d.plusDays(1);
            rejects(()->deleteRangePlan(batch,d,d.plusDays(1)));
            refund.parent="";refund.day=d;
            ok(deleteRangePlan(batch,d,d.plusDays(1)).size()==3);
            refund.parent=expense.id;
        }
        refund.state=LIVE;
        ok(duplicateOf(batch,expense.hash)==expense);
        batch.removeAll(deleting);validate(batch);
        ok(duplicateOf(batch,expense.hash)==null);
        Row again=expense.copy();again.id=UUID.randomUUID().toString();again.rev=0;
        ok(changed(batch,again,false).rev==1);
        ok(deleteRangePlan(batch,d,d.plusDays(1)).isEmpty());
        System.out.println("PASS "+n+" 4A checks");
    }
}
