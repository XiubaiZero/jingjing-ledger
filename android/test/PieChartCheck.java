package cn.jingjing.ledger;
import java.util.*;
import java.time.LocalDate;
import static cn.jingjing.ledger.Book.*;
import static cn.jingjing.ledger.PieChart.*;

public class PieChartCheck {
    static int n;
    static LocalDate lo=today().minusDays(4),hi=today();
    static void ok(boolean value){if(!value)throw new AssertionError("pie "+(n+1));n++;}
    static Row expense(int cat,long amount){
        Row r=new Row();r.day=lo;r.amount=amount;r.cat=cat;r.pay=cat%5;r.rev=1;return r;
    }
    public static void main(String[] args){
        List<Row> rows=new ArrayList<>();
        for(int i=1;i<4;i++){
            Row x=expense(0,12);x.type=i;rows.add(x);
            Row y=expense(0,15);y.state=i;rows.add(y);
        }
        Row old=expense(0,100);old.day=lo.minusDays(1);rows.add(old);
        Row late=expense(0,100);late.day=hi;rows.add(late);
        PieChart empty=new PieChart(rows,lo,hi,false);
        ok(empty.all.amount==0);ok(empty.slices.isEmpty());ok(empty.hit(0,0,64,100,new double[0])==-1);
        rows.add(expense(0,71));PieChart one=new PieChart(rows,lo,hi,false);
        ok(one.slices.size()==1);ok(one.slices.get(0).end==360);ok(one.percent(one.all).equals("100.0%"));
        rows.add(expense(1,18));rows.add(expense(4,11));
        PieChart sample=new PieChart(rows,lo,hi,false);
        ok(sample.slices.size()==3);ok(sample.slices.get(0).amount==71);ok(sample.slices.get(2).name.equals("娱乐"));
        double[] offsets=new double[3];
        ok(sample.hit(0,0,64,100,offsets)==-1);ok(sample.hit(0,101,64,100,offsets)==-1);
        for(int deg=0;deg<360;deg+=3){
            double rad=Math.toRadians(deg-90);
            ok(sample.hit(Math.cos(rad)*85,Math.sin(rad)*85,64,100,offsets)==(deg<255.6?0:deg<320.4?1:2));
        }
        for(Slice s:sample.slices){
            offsets[s.index]=7;
            ok(sample.hit(Math.cos(s.radians())*106,Math.sin(s.radians())*106,64,100,offsets)==s.index);
            offsets[s.index]=0;
        }
        rows.clear();
        for(int i=0;i<11;i++)rows.add(expense(i,i==10?1:200-i));
        Row extra=expense(10,1);extra.time="23:59";rows.add(extra);
        PieChart grouped=new PieChart(rows,lo,hi,false);
        ok(grouped.slices.size()==9);ok(grouped.legend.size()==11);
        Slice other=grouped.slices.get(8);
        ok(other.color==OTHER);ok(other.rows.size()==4);ok(other.rows.get(0)==extra);
        ok(other.amount==385);ok(other.end==360);
        for(Row r:rows)ok(other.rows.contains(r)==(r.cat>=8));
        for(Slice item:grouped.legend)ok(grouped.slices.get(item.index).rows.containsAll(item.rows));
        PieChart pay=new PieChart(rows,lo,hi,true);
        ok(pay.slices.size()==5);ok(pay.all.amount==grouped.all.amount);
        for(Slice item:pay.slices)for(Row r:item.rows)ok(item.name.equals(PAY[r.pay]));
        PieChart threshold=new PieChart(Arrays.asList(expense(0,95),expense(1,3),expense(2,2)),lo,hi,false);
        ok(threshold.slices.get(1).color==COLORS[1]);ok(threshold.slices.get(2).color==OTHER);
        Filters state=new Filters();
        for(Slice key:grouped.legend){
            state.platform=2;state.category=3;state.view=1;state.limit=60;
            int selected=toggle(-1,key.index);
            Slice target=grouped.slices.get(selected);
            state.link(target);
            ok(state.chartSubset!=target.rows&&state.chartSubset.equals(target.rows));
            ok(state.chartSubsetLabel.equals(target.name));
            ok(state.platform==-1&&state.category==-1&&state.view==0&&state.limit==20);
            if(key.color==OTHER)ok(state.chartSubset.size()==4&&state.chartSubset.contains(extra));
            ok(toggle(selected,key.index)==-1&&toggle(selected,-1)==-1);
            state.link(null);
            ok(state.chartSubset==null&&state.chartSubsetLabel.isEmpty());
        }
        PieChart platforms=new PieChart(List.of(expense(0,97),expense(1,2),expense(2,1)),lo,hi,true);
        state.link(platforms.slices.get(1));
        ok(state.chartSubset.size()==2&&state.chartSubsetLabel.equals("其他"));
        state.limit+=20;state.platform=2;state.clearSubset();
        ok(state.limit==20&&state.chartSubset==null&&state.platform==2);
        state.link(other);state.category=4;state.clearSubset();
        ok(state.chartSubsetLabel.isEmpty()&&state.category==4);
        state.link(other);state.view=2;state.clearSubset();
        ok(state.chartSubset==null&&state.view==2);
        state.resetFilters();ok(state.view==0&&state.limit==20);
        System.out.println("PASS "+n+" pie chart checks");
    }
}
