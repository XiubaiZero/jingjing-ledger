package cn.jingjing.ledger;

import java.io.*;
import java.util.*;
import java.time.*;
import java.util.zip.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static cn.jingjing.ledger.Book.*;
import static cn.jingjing.ledger.WechatImport.*;

public class WechatImportCheck {
    static int n;
    static final String HEAD="交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号,商户单号,备注\n";
    static void ok(boolean b){if(!b)throw new AssertionError("wechat "+(n+1));n++;}
    static Preview parse(byte[] bytes,List<Row> history)throws Exception{
        Preview p=WechatImport.parse(new ByteArrayInputStream(bytes),"bill",history);
        List<Row> all=new ArrayList<>(history);all.addAll(p.rows);validate(all);
        return p;
    }
    static Preview csv(String body)throws Exception{return parse((HEAD+body).getBytes(UTF_8),List.of());}
    static void reject(byte[] bytes,String message)throws Exception{
        try{parse(bytes,List.of());throw new AssertionError("accepted "+message);}
        catch(IllegalArgumentException expected){ok(expected.getMessage().contains(message));}
    }
    static byte[] zip(Object... files)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(ZipOutputStream z=new ZipOutputStream(bytes)){
            for(int i=0;i<files.length;i+=2){
                z.putNextEntry(new ZipEntry((String)files[i]));z.write((byte[])files[i+1]);z.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
    static String tx(String time,String type,String peer,String dir,String amount,String status,String id){
        return "2024-01-02 "+time+","+type+","+peer+",/,"+dir+","+amount+",模拟渠道,"+status+",'\t"+id+",/,/\r\n";
    }
    static String out(String peer,String status,String id){return tx("10:00:12","商户消费",peer,"支出","100",status,id);}
    static String refund(String peer,String value,String id){return tx("10:01:00","商户-退款",peer,"收入",value,"已退款",id);}
    public static void main(String[] args)throws Exception{
        String example=tx("08:00:01","商户消费","模拟餐馆","支出","\"¥1,200.05\"","支付成功","synth-a");
        for(String enc:List.of("UTF-8","GB18030")){
            String text=(enc.equals("UTF-8")?"\ufeff":"")+"合成表说明\n\n"+HEAD+example+example;
            Preview p=parse(text.getBytes(enc),List.of());Row r=p.rows.get(0);
            ok(p.rows.size()==1);ok(p.total==2);ok(p.duplicates==1);ok(r.amount==120005);
            ok(r.day.equals(LocalDate.of(2024,1,2)));ok(r.time.equals("08:00"));ok(r.note.equals("模拟餐馆"));
            ok(r.hash.equals("wx:"+SyncLogic.sha256("wxid|synth-a").substring(0,61)));
            ok(r.cat==0);ok(r.hash.length()==64);ok(r.pay==0);ok(r.rev==1);
            ok(parse(text.getBytes(enc),p.rows).rows.isEmpty());
            try{p.verify(p.rows);throw new AssertionError();}catch(IllegalArgumentException e){ok(true);}
        }
        StringBuilder xml=new StringBuilder("<worksheet><sheetData>");
        for(int i=1;i<18;i++)xml.append("<row/>");
        xml.append("<row>");
        StringBuilder strings=new StringBuilder("<sst>");
        String[] names=HEAD.trim().split(",");
        for(int i=0;i<names.length;i++){
            strings.append("<si><t>").append(names[i]).append("</t></si>");
            xml.append("<c t=\"s\"><v>").append(i).append("</v></c>");
        }
        strings.append("<si><r><t>模拟</t></r><r><t>地铁</t></r></si></sst>");
        xml.append("</row><row><c r=\"A19\"><v>45293.5</v></c><c t=\"str\"><v>商户消费</v></c>")
           .append("<c t=\"s\"><v>11</v></c><c r=\"E19\" t=\"inlineStr\"><is><t>支出</t></is></c>")
           .append("<c><v>12.34</v></c><c r=\"I19\" t=\"str\"><v>'synth-a</v></c>")
           .append("<c r=\"K19\" t=\"str\"><v>忽略</v></c></row></sheetData></worksheet>");
        byte[] xlsx=zip("xl/worksheets/sheet1.xml",xml.toString().getBytes(UTF_8),"xl/sharedStrings.xml",strings.toString().getBytes(UTF_8));
        for(byte[] file:List.of(xlsx,zip("合成.xlsx",xlsx))){
            Preview p=parse(file,List.of());Row r=p.rows.get(0);
            ok(r.day.toString().equals("2024-01-02"));ok(r.time.equals("12:00"));ok(r.amount==1234);
            ok(r.note.equals("模拟地铁"));ok(r.cat==1);ok(r.hash.equals(csv(example).rows.get(0).hash));
        }
        byte[] wrapped=zip("example.csv",(HEAD+example).getBytes(UTF_8));
        ok(parse(wrapped,List.of()).rows.size()==1);wrapped[6]|=1;reject(wrapped,"6 位密码");
        reject("%PDF-1".getBytes(UTF_8),"用于个人对账");
        reject(zip("a.csv",xlsx,"b.csv",xlsx),"一份");
        reject(zip("a.csv",new byte[ENTRY+1]),"16 MiB");
        byte[] big=new byte[ENTRY];reject(zip("a",big,"b",big,"c",xlsx),"32 MiB");
        reject((HEAD+"\n".repeat(MAX)).getBytes(UTF_8),"20000");
        reject("交易时间,交易类型\n".getBytes(UTF_8),"表头");
        reject((HEAD+"\"bad").getBytes(UTF_8),"引号");
        for(String bad:List.of("-1","0","1234567890","0.001","abc","\"1,2\"")){
            Preview p=csv(tx("10:00:00","测试","模拟","支出",bad,"支付成功","x"));ok(p.invalid==1);ok(p.rows.isEmpty());
        }
        for(String status:List.of("交易关闭","已取消","支付失败","未支付"))ok(csv(out("模拟",status,"a")).invalid==1);
        ok(csv(example.replace("2024-01-02",today().plusDays(1).toString())).future==1);
        ok(csv(example.replace("2024-01-02","2024-02-31")).invalid==1);
        ok(csv(example.replace("2024-01-02 08:00:01","2024/01/02 08:00")).rows.get(0).time.equals("08:00"));
        for(String neutral:List.of("零钱充值","零钱提现","零钱通存取","信用卡还款","理财通申购","理财通赎回")){
            Row r=csv(tx("12:00:00",neutral,"/","/","￥1","成功","x")).rows.get(0);
            ok(r.type==MOVE);ok(r.state==LIVE);ok(r.pay==0);ok(r.note.isEmpty());
        }
        ok(csv(tx("10:00:00","微信红包","/","收入","1","成功","a")).rows.get(0).cat==4);
        ok(csv(tx("10:00:00","收款","/","收入","1","成功","a")).rows.get(0).cat==5);
        String fallback=out("模拟购物","支付成功","/");
        ok(csv(fallback+fallback).duplicates==1);ok(csv(fallback+fallback.replace("10:00:12","10:00:14")).rows.size()==2);
        String[] cats={"食堂","公交","商城","书店","电影","电费","药店","耳机","软件","云服务器","模拟"};
        for(int i=0;i<cats.length;i++)ok(category(cats[i])==i);
        ok(csv(out("模".repeat(110),"成功","x")).rows.get(0).note.length()==100);
        ok(csv(out("模拟商品 订单号：TESTORDER0123456789","成功","x")).rows.get(0).note.equals("模拟商品"));
        String full=out("美团","已全额退款","a"),back=refund("美团平台商户","100","r");
        Preview combined=csv(back+full);
        Row parent=combined.rows.get(0),child=combined.rows.get(1);
        ok(parent.type==OUT);ok(child.type==REFUND);ok(child.parent.equals(parent.id));ok(child.state==LIVE);
        ok(combined.counts[OUT]==1&&combined.counts[REFUND]==1);ok(report(combined.rows,parent.day,0).net()==0);
        ok(parse((HEAD+back).getBytes(UTF_8),List.of(parent)).rows.get(0).parent.equals(parent.id));
        ok(parse((HEAD+refund("美团","1","r2")).getBytes(UTF_8),combined.rows).drafts==1);
        ok(csv(full+refund("无关平台","100","r")).drafts==1);
        ok(csv(full+out("另一商户","已全额退款","o").replace("10:00:12","09:33:00")+refund("/","100","r")).drafts==1);
        Preview missing=csv(back);ok(missing.drafts==1);ok(missing.rows.get(0).parent.isEmpty());ok(missing.rows.get(0).type==REFUND);
        ok(csv(full+out("美团","已全额退款","b")+back).drafts==1);
        ok(csv(full.replace("10:00:12","11:00:00")+back).drafts==1);
        String partial=out("淘宝平台商户","已退款(¥30.00)","p");
        Preview parts=csv(partial+out("淘宝平台","已退款(¥20)","q")+refund("淘宝平台","30","r"));
        ok(parts.rows.get(2).parent.equals(parts.rows.get(0).id));
        ok(csv(partial+refund("淘宝平台","30","1")+refund("淘宝平台","80","2")).drafts==1);
        for(String status:List.of("已全额退款","对方已退还")){
            String send=tx("09:59:01","转账","模拟对方","支出","88",status,"f");
            String ret=tx("10:00:01","转账-退款","模拟对方","收入","88","已退还","g");
            Preview p=csv(ret+send+send.replace("09:59:01","09:59:02").replace("\tf,","\th,"));
            ok(p.drafts==0);ok(p.rows.get(2).parent.equals(p.rows.get(1).id));
            ok(csv(ret.replace(",88,",",80,")+send).drafts==1);
        }
        StringBuilder large=new StringBuilder(HEAD);
        for(int i=1;i<MAX;i++)large.append(out("模拟餐馆","支付成功","test-"+i));
        Preview bulk=parse(large.toString().getBytes(UTF_8),List.of());
        ok(bulk.rows.size()==MAX-1);
        bulk.verify(List.of());
        Preview atLimit=csv(example);
        atLimit.revisions.put(parent.id,parent.rev);
        atLimit.verify(List.of(parent));
        Row changed=parent.copy();changed.rev++;
        try{atLimit.verify(List.of(changed));throw new AssertionError();}catch(IllegalArgumentException expected){ok(true);}
        atLimit.rows.addAll(bulk.rows);
        try{atLimit.verify(List.of(parent));throw new AssertionError();}catch(IllegalArgumentException expected){ok(true);}
        System.out.println("PASS "+n+" Wechat import checks");
    }
}
