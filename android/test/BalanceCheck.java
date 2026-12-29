package cn.jingjing.ledger;
import java.util.*;
import java.time.LocalDate;
import static cn.jingjing.ledger.Book.*;

public class BalanceCheck {
    static int n;
    static void ok(boolean value){if(!value)throw new AssertionError("balance "+(n+1));n++;}
    static Row row(int type,int state,long amount,LocalDate day){
        Row r=new Row();r.rev=1;r.type=type;r.state=state;r.amount=amount;r.day=day;return r;
    }
    public static void main(String[] args){
        ok(balanceFen("-500.00")==-50000);ok(balanceFen("+0.01")==1);ok(balanceFen("0")==0);
        for(String s:new String[]{"","0.001","--1","1000000000","1E3","3,400","-","1."}){
            try{balanceFen(s);throw new AssertionError(s);}catch(IllegalArgumentException expected){ok(true);}
        }
        LocalDate d=today().minusDays(5);
        for(long initial:new long[]{-99999999999L,-50000,0,1,99999999999L}){
            List<Row> rows=new ArrayList<>();
            Row original=row(OUT,LIVE,250,d);rows.add(original);
            rows.add(row(IN,LIVE,300,d));
            BalanceAnchor a=BalanceAnchor.snapshot(initial,rows,d);
            ok(a.dayNet==50);ok(estimateBalance(a,rows)==initial);
            rows.add(row(OUT,LIVE,100000,d.minusDays(1)));
            ok(estimateBalance(a,rows)==initial);
            for(int type=0;type<4;type++)for(int state=1;state<=3;state++){
                rows.add(row(type,state,100,d.plusDays(2)));
                ok(estimateBalance(a,rows)==initial);
            }
            rows.add(row(MOVE,LIVE,800,d));ok(estimateBalance(a,rows)==initial);
            Row extra=row(OUT,LIVE,500,d);rows.add(extra);ok(estimateBalance(a,rows)==initial-500);
            extra.state=VOID;ok(estimateBalance(a,rows)==initial);
            extra.state=LIVE;original.state=VOID;ok(estimateBalance(a,rows)==initial-250);
            original.state=LIVE;original.amount=200;ok(estimateBalance(a,rows)==initial-450);
            rows.add(row(IN,LIVE,1000,d.plusDays(1)));
            Row refund=row(REFUND,LIVE,100,d.plusDays(3));refund.parent=extra.id;rows.add(refund);
            ok(estimateBalance(a,rows)==initial+650);
            refund.state=VOID;ok(estimateBalance(a,rows)==initial+550);
            ok(estimateBalance(BalanceAnchor.snapshot(0,rows,today()),rows)==0);
        }
        LocalDate wed=LocalDate.of(2024,1,3);
        ok(estimateBalanceAt(null,List.of(),wed)==null);
        for(long base:new long[]{-50000,0,8000}){
            List<Row> ledger=new ArrayList<>();
            Row morning=row(OUT,LIVE,2000,wed);ledger.add(morning);
            BalanceAnchor a=BalanceAnchor.snapshot(base,ledger,wed);
            ok(estimateBalanceAt(a,ledger,wed)==base);
            ok(estimateBalanceAt(a,ledger,wed.minusDays(1))==base+2000);
            ledger.add(row(OUT,LIVE,1000,wed));
            ok(estimateBalanceAt(a,ledger,wed)==base-1000);
            morning.amount=1500;ok(estimateBalanceAt(a,ledger,wed)==base-500);
            ledger.remove(morning);ok(estimateBalanceAt(a,ledger,wed)==base+1000);
            ledger.add(row(IN,LIVE,700,wed.plusDays(2)));
            ledger.add(row(OUT,LIVE,150,wed.plusDays(5)));
            ok(estimateBalanceAt(a,ledger,wed.plusDays(1))==base+1000);
            LocalDate sunday=shift(start(wed,1),1,1).minusDays(1);
            ok(estimateBalanceAt(a,ledger,sunday)==base+1700);
            ok(estimateBalanceAt(a,ledger,today())==base+1550);
            Row wx=row(OUT,LIVE,5000,wed.minusDays(2));wx.hash="wx:"+"b".repeat(61);ledger.add(wx);
            Row back=row(REFUND,LIVE,200,wed.minusDays(1));back.parent=wx.id;ledger.add(back);
            ledger.add(row(MOVE,LIVE,900,wed.minusDays(1)));
            for(int st:new int[]{DRAFT,WAIT,VOID})ledger.add(row(IN,st,900,wed.minusDays(1)));
            ok(estimateBalanceAt(a,ledger,wed.minusDays(1))==base+2000);
            ok(estimateBalanceAt(a,ledger,wx.day)==base+1800);
            ok(estimateBalanceAt(a,ledger,start(wed,1).minusDays(1))==base+6800);
            ok(estimateBalanceAt(a,ledger,start(wed,2).minusDays(1))==base+6800);
            ok(estimateBalanceAt(a,ledger,today())==base+1550);
            ledger.removeAll(deleteRangePlan(ledger,wx.day,wed));
            ok(estimateBalanceAt(a,ledger,wx.day.minusDays(1))==base+2000);
            ok(estimateBalanceAt(a,ledger,today())==base+1550);
            ledger.removeAll(deleteRangePlan(ledger,wed,wed.plusDays(1)));
            ok(estimateBalanceAt(a,ledger,wed)==base+2000);
            ok(estimateBalanceAt(a,ledger,today())==base+2550);
        }
        System.out.println("PASS "+n+" balance checks");
    }
}
