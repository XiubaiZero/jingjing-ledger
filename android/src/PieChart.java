package cn.jingjing.ledger;

import java.time.LocalDate;
import java.util.*;
import static cn.jingjing.ledger.Book.*;

/** Geometry is clockwise in degrees, starting at twelve o'clock. */
final class PieChart {
    static final int[] COLORS={0xff3b82f6,0xff06b6d4,0xff22c55e,0xfff59e0b,0xff8b5cf6,0xffec4899,0xff14b8a6,0xffef4444};
    static final int OTHER=0xff94a3b8;
    static class Slice {
        final String name;
        final List<Row> rows=new ArrayList<>();
        long amount;
        int color,index;
        double start,end;
        Slice(String name){this.name=name;}
        void add(Row r){rows.add(r);amount+=r.amount;}
        double radians(){return Math.toRadians((start+end)/2-90);}
        String moneyText(){return String.format(Locale.ROOT,"¥%,.2f",java.math.BigDecimal.valueOf(amount,2));}
    }
    /** The ledger owns this state. A grey slice can represent several legend keys. */
    static class Filters {
        int platform=-1,category=-1,view,limit=20;
        ArrayList<Row> chartSubset;
        String chartSubsetLabel="";
        void clearSubset(){
            chartSubset=null;chartSubsetLabel="";limit=20;
        }
        void resetFilters(){
            view=0;platform=category=-1;clearSubset();
        }
        void link(Slice slice){
            resetFilters();
            if(slice!=null){
                chartSubset=new ArrayList<>(slice.rows);
                chartSubsetLabel=slice.name;
            }
        }
    }
    static int toggle(int current,int hit){return current==hit?-1:hit;}
    final List<Slice> slices=new ArrayList<>(),legend=new ArrayList<>();
    final Slice all=new Slice("总支出");
    PieChart(List<Row> source,LocalDate lo,LocalDate hi,boolean platform){
        Map<String,Slice> groups=new TreeMap<>();
        for(Row r:source)if(r.type==OUT&&r.state==LIVE&&!r.day.isBefore(lo)&&r.day.isBefore(hi))all.add(r);
        all.rows.sort(Comparator.comparing((Row r)->r.day).thenComparing(r->r.time).reversed());
        for(Row r:all.rows)groups.computeIfAbsent(platform?PAY[r.pay]:r.category(),Slice::new).add(r);
        legend.addAll(groups.values());
        legend.sort(Comparator.comparingLong((Slice s)->s.amount).reversed());
        Slice other=new Slice("其他");
        for(Slice s:legend){
            s.index=slices.size();
            if(s.index>=8||s.amount*100<all.amount*3){
                s.color=OTHER;other.color=OTHER;other.index=s.index;
                other.rows.addAll(s.rows);other.amount+=s.amount;
            }else{s.color=COLORS[s.index];slices.add(s);}
        }
        if(other.amount>0){
            other.rows.sort(Comparator.comparing((Row r)->r.day).thenComparing(r->r.time).reversed());
            slices.add(other);
        }
        long sum=0;
        for(Slice s:slices){
            s.start=sum*360.0/all.amount;sum+=s.amount;
            s.end=sum==all.amount?360:sum*360.0/all.amount;
        }
    }
    String percent(Slice s){return String.format(Locale.ROOT,"%.1f%%",all.amount==0?0:100.0*s.amount/all.amount);}
    int hit(double x,double y,double inner,double outer,double[] offsets){
        for(Slice s:slices){
            double dx=x-offsets[s.index]*Math.cos(s.radians()),dy=y-offsets[s.index]*Math.sin(s.radians());
            double radius=Math.hypot(dx,dy);
            if(radius<inner||radius>outer)continue;
            double angle=(Math.toDegrees(Math.atan2(dy,dx))+450)%360;
            if(angle>=s.start&&angle<s.end)return s.index;
        }
        return -1;
    }
}
