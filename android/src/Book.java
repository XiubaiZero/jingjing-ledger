package cn.jingjing.ledger;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.io.*;

/** Shared by SQLite, the encrypted archive, offline reports and host tests. */
final class Book {
    static final int OUT=0, IN=1, REFUND=2, MOVE=3;
    static final int LIVE=0, DRAFT=1, WAIT=2, VOID=3;
    static final String[] TYPES={"支出","收入","退款","内部划转"};
    static final String[] STATES={"已入账","草稿","待结算","已撤销"};
    static final String[] PAY={"微信支付","支付宝","银行卡","现金","其他"};
    static final String[][] CATS={
        {"餐饮","交通","购物","学习","娱乐","生活缴费","医疗","数码","软件与订阅","云服务器与 API","其他支出"},
        {"工资","兼职","生活费","奖学金","红包","其他收入"},{"原单退款"},{"内部划转"}};
    static final String[] SPANS={"日","周","月"};
    static final int MAX=20000;
    static LocalDate today(){return LocalDate.now(ZoneId.of("Asia/Shanghai"));}
    static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
    static long fen(String s){
        s=s.trim();
        check(s.matches("[0-9]{1,9}(\\.[0-9]{1,2})?"),"金额需为正数，整数最多 9 位，小数最多 2 位");
        long v=new BigDecimal(s).movePointRight(2).longValueExact();
        check(v>0,"金额必须大于零");return v;
    }
    static String money(long v){return BigDecimal.valueOf(v,2).toPlainString();}
    static LocalDate start(LocalDate d,int span){
        if(span==1)return d.minusDays(d.getDayOfWeek().getValue()-1);
        return span==2?d.withDayOfMonth(1):d;
    }
    static LocalDate shift(LocalDate d,int span,int by){
        return span==1?d.plusWeeks(by):span==2?d.plusMonths(by):d.plusDays(by);
    }
    static final class Row {
        String id=UUID.randomUUID().toString(),time="",note="",parent="",hash="";
        LocalDate day=today();
        long amount;
        int type,pay,cat,rev,state;
        String category(){return CATS[type][cat];}
        String title(){return TYPES[type]+" ¥"+money(amount)+" · "+category();}
        Row copy(){
            Row r=new Row();r.id=id;r.time=time;r.note=note;r.parent=parent;r.hash=hash;
            r.day=day;r.amount=amount;r.type=type;r.pay=pay;r.cat=cat;r.rev=rev;r.state=state;
            return r;
        }
        void write(DataOutputStream o)throws IOException{
            o.writeUTF(id);o.writeInt(rev);o.writeInt(state);o.writeInt(type);
            o.writeInt(pay);o.writeInt(cat);o.writeLong(amount);o.writeLong(day.toEpochDay());
            o.writeUTF(time);o.writeUTF(note);o.writeUTF(parent);o.writeUTF(hash);
        }
        static Row read(DataInputStream in)throws IOException{
            Row r=new Row();r.id=in.readUTF();r.rev=in.readInt();r.state=in.readInt();r.type=in.readInt();
            r.pay=in.readInt();r.cat=in.readInt();r.amount=in.readLong();r.day=LocalDate.ofEpochDay(in.readLong());
            r.time=in.readUTF();r.note=in.readUTF();r.parent=in.readUTF();r.hash=in.readUTF();return r;
        }
        void validate(LocalDate now){
            check(id.equals(UUID.fromString(id).toString())&&rev>0&&rev<1000000000,"记录标识或版本不合法");
            check(state>=0&&state<STATES.length&&type>=0&&type<TYPES.length&&pay>=0&&pay<PAY.length
                &&cat>=0&&cat<CATS[type].length,"交易类型、状态或分类无效");
            check(amount>0&&amount<=99999999999L,"请检查金额");
            check(day.getYear()>=1900&&!day.isAfter(now),"请选择不晚于今天的交易日期");
            check(time.isEmpty()||time.matches("([01][0-9]|2[0-3]):[0-5][0-9]"),"时间请填 24 小时制 HH:mm，也可留空");
            check(note.length()<=100&&hash.length()<=64,"备注最多 100 字");
            check(type==REFUND||parent.isEmpty(),"请检查关联记录");
        }
    }
    static void validate(List<Row> rows){
        check(rows.size()<=MAX,"本测试版每本上限 2 万条");
        Map<String,Row> index=new HashMap<>();
        Set<String> hashes=new HashSet<>();LocalDate now=today();
        for(Row r:rows){
            r.validate(now);check(index.put(r.id,r)==null,"重复的账单编号");
            if(r.state!=VOID&&!r.hash.isEmpty())check(hashes.add(r.hash),"本图已有记录，请在账本中查看或修改");
        }
        Map<String,Long> refunded=new HashMap<>();
        for(Row r:rows){
            if(r.type!=REFUND||r.state==VOID)continue;
            if(r.state!=LIVE&&r.parent.isEmpty())continue;
            Row p=index.get(r.parent);
            check(p!=null&&p.state==LIVE&&p.type==OUT,"退款需关联已入账支出，撤销原单前请先处理退款");
            check(p.pay==r.pay&&!p.day.isAfter(r.day),"退款平台须与原单一致，日期不得早于原单");
            if(r.state==LIVE){
                long sum=refunded.getOrDefault(p.id,0L)+r.amount;
                check(sum<=p.amount,"累计退款不能超过原支出，请核对原单和退款");
                refunded.put(p.id,sum);
            }
        }
    }
    static Row changed(List<Row> rows,Row edit,boolean remove){
        int pos=-1;
        for(int i=0;i<rows.size();i++)if(rows.get(i).id.equals(edit.id)){pos=i;break;}
        check(pos<0?edit.rev==0&&!remove:rows.get(pos).rev==edit.rev,"记录已变更，请重新打开");
        Row r=edit.copy();r.rev++;
        ArrayList<Row> proposed=new ArrayList<>(rows);
        if(remove)proposed.remove(pos);else if(pos<0)proposed.add(r);else proposed.set(pos,r);
        validate(proposed);
        return r;
    }
    static boolean similar(List<Row> rows,Row r){
        for(Row x:rows)if(x.state==LIVE&&!x.id.equals(r.id)&&x.day.equals(r.day)
            &&x.amount==r.amount&&x.type==r.type&&x.pay==r.pay)return true;
        return false;
    }
    static Row duplicateOf(List<Row> rows,String hash){
        if(hash==null||hash.isEmpty())return null;
        for(Row x:rows)if(x.state!=VOID&&hash.equals(x.hash))return x;
        return null;
    }
    static Row allowDuplicateRow(Row r){
        Row copy=r.copy();copy.hash="";return copy;
    }
    static List<Row> deleteRangePlan(List<Row> rows,LocalDate lo,LocalDate hiExclusive){
        ArrayList<Row> targets=new ArrayList<>();
        Set<String> targetIds=new HashSet<>();
        for(Row r:rows)if(r.state==LIVE&&!r.day.isBefore(lo)&&r.day.isBefore(hiExclusive)){
            targets.add(r);targetIds.add(r.id);
        }
        if(targets.isEmpty())return targets;
        for(Row x:rows){
            if(x.type==REFUND&&x.state!=VOID&&!x.parent.isEmpty()
                &&targetIds.contains(x.parent)&&!targetIds.contains(x.id)){
                throw new IllegalArgumentException("存在区间外或待确认关联退款（"+x.day+" ¥"+money(x.amount)+"），请先处理关联退款后再清除本期记录");
            }
        }
        targets.sort((a,b)->{
            int ra=a.type==REFUND?0:1,rb=b.type==REFUND?0:1;
            if(ra!=rb)return Integer.compare(ra,rb);
            return a.id.compareTo(b.id);
        });
        return targets;
    }
    static final class Report {
        long out,in,refund;
        int count;
        final Map<String,Long> cats=new TreeMap<>(),platforms=new TreeMap<>();
        long net(){return in+refund-out;}
        void include(Row r){
            if(r.state!=LIVE||r.type==MOVE)return;
            count++;
            if(r.type==OUT){
                out+=r.amount;cats.merge(r.category(),r.amount,Long::sum);
                platforms.merge(PAY[r.pay],r.amount,Long::sum);
            }else if(r.type==IN)in+=r.amount;else refund+=r.amount;
        }
    }
    static Report report(List<Row> rows,LocalDate d,int span){
        LocalDate lo=start(d,span),hi=shift(lo,span,1);
        Report a=new Report();
        for(Row r:rows)if(!r.day.isBefore(lo)&&r.day.isBefore(hi))a.include(r);
        return a;
    }
    static long balanceFen(String input){
        String s=input.trim();
        check(s.matches("[+-]?[0-9]{1,9}(\\.[0-9]{1,2})?"),"请输入余额，整数最多 9 位，小数最多 2 位，可为负数或零");
        return new BigDecimal(s).movePointRight(2).longValueExact();
    }
    static final class BalanceAnchor {
        final long fen,dayNet,updatedAt;
        final LocalDate day;
        BalanceAnchor(long amount,LocalDate date,long net,long stamp){
            long limit=99999999999L;
            check(amount>=-limit&&amount<=limit&&net>=-MAX*limit&&net<=MAX*limit
                &&date.getYear()>=1900&&!date.isAfter(today())&&stamp>0,"余额校准数据无效");
            fen=amount;day=date;dayNet=net;updatedAt=stamp;
        }
        static BalanceAnchor snapshot(long fen,List<Row> personal,LocalDate day){
            return new BalanceAnchor(fen,day,report(personal,day,0).net(),System.currentTimeMillis());
        }
    }
    static long estimateBalance(BalanceAnchor anchor,List<Row> personal){
        return estimateBalanceAt(anchor,personal,today());
    }
    static Long estimateBalanceAt(BalanceAnchor anchor,List<Row> rows,LocalDate asOf){
        if(anchor==null)return null;
        boolean backward=asOf.isBefore(anchor.day);
        Report delta=new Report();
        for(Row r:rows){
            // Backward excludes both endpoints. Forward includes both, even on calibration day.
            if(backward?r.day.isAfter(asOf)&&r.day.isBefore(anchor.day)
                       :!r.day.isBefore(anchor.day)&&!r.day.isAfter(asOf))delta.include(r);
        }
        return anchor.fen-anchor.dayNet+(backward?-delta.net():delta.net());
    }
    static Row sample(int scenario){
        Row r=new Row();r.note="模拟 · 海湾便利店";r.amount=1850;
        if(scenario==1){r.pay=1;r.cat=2;r.amount=2500;r.note="模拟 · 原价 30 元，优惠 5 元";}
        if(scenario==2){r.type=IN;r.cat=1;r.amount=10000;r.note="模拟 · 兼职到账";}
        if(scenario==3){r.amount=100;r.state=WAIT;r.cat=10;r.note="模拟 · 等对方确认收款";}
        if(scenario==4){r.type=REFUND;r.amount=500;r.note="模拟 · 请关联一笔原支出";}
        return r;
    }
}
