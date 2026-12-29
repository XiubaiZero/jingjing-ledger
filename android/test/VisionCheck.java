package cn.jingjing.ledger;
import org.json.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import static cn.jingjing.ledger.Vision.*;

public final class VisionCheck {
    static int n;
    static void ok(boolean b){if(!b)throw new AssertionError("Vision check "+(n+1));n++;}
    interface Test {void run()throws Exception;}
    static void rejects(Test t){try{t.run();}catch(Exception expected){ok(true);return;}throw new AssertionError("must reject "+(n+1));}
    static JSONObject base()throws Exception{
        return new JSONObject().put("kind","bill").put("direction","expense").put("category","餐饮")
            .put("amount","18.50").put("platform","wechat").put("merchant","便利店")
            .put("status","completed").put("status_text","支付成功").put("currency","CNY");
    }
    static String envelope(String body,String finish)throws Exception{
        return new JSONObject().put("choices",new JSONArray().put(new JSONObject().put("finish_reason",finish)
            .put("message",new JSONObject().put("content",body))))
            .put("usage",new JSONObject().put("prompt_tokens",3000).put("completion_tokens",500)).toString();
    }
    static Draft from(JSONObject obj)throws Exception{return parse(envelope(obj.toString(),"stop"),new Usage());}
    public static void main(String[] args)throws Exception{
        JSONObject req=new JSONObject(new String(request(new byte[]{1,2,3}),StandardCharsets.UTF_8));
        ok(req.getString("model").equals("deepseek-flash"));
        ok(!req.getBoolean("stream"));ok(!req.has("tools"));
        ok(req.getJSONObject("thinking").getString("type").equals("disabled"));
        ok(req.getJSONObject("response_format").getString("type").equals("json_object"));
        JSONArray m=req.getJSONArray("messages");ok(m.length()==2);
        ok(m.getJSONObject(1).getJSONArray("content").getJSONObject(1).getJSONObject("image_url").getString("url").equals("data:image/jpeg;base64,AQID"));
        rejects(()->request(new byte[0]));rejects(()->request(new byte[MAX_BYTES+1]));
        ok(supports("{\"data\":[{\"id\":\"deepseek-flash\"}]}"));ok(!supports("{\"data\":[]}"));
        Draft a=from(base());ok(a.dateMissing);ok(a.row.amount==1850);ok(a.row.state==Book.DRAFT);ok(a.row.pay==0);ok(a.row.cat==0);
        Draft b=from(base().put("platform","alipay").put("amount","25").put("category","购物").put("date","2024-02-29").put("time","13:20"));
        ok(b.row.amount==2500);ok(b.row.pay==1);ok(!b.dateMissing);ok(b.row.time.equals("13:20"));ok(b.row.cat==2);
        ok(from(base().put("direction","income")).row.type==Book.IN);
        ok(from(base().put("kind","sample")).practice);ok(!from(base()).practice);
        ok(from(base().put("direction","refund")).row.type==Book.REFUND);
        ok(from(base().put("direction","transfer")).row.type==Book.MOVE);
        ok(from(base().put("amount","1.00").put("status_text","支付成功 待对方确认收款")).row.state==Book.WAIT);
        ok(from(base().put("status_text","退款处理中")).row.state==Book.WAIT);
        ok(from(base().put("status","pending")).row.state==Book.WAIT);
        ok(from(base().put("status_text",JSONObject.NULL)).row.state==Book.WAIT);
        ok(from(base().put("date","2025-02-29")).dateMissing);ok(from(base().put("date","2999-01-01")).dateMissing);
        ok(from(base().put("direction",JSONObject.NULL)).typeMissing);ok(from(base().put("platform",JSONObject.NULL)).payMissing);
        ok(from(base().put("amount",JSONObject.NULL)).row.amount==0);
        ok(from(base().put("time","32:99")).row.time.isEmpty());
        ok(from(base().put("merchant","姓名12345678")).row.note.isEmpty());
        for(String kind:new String[]{"non_bill","multiple","unclear","unknown"})rejects(()->from(base().put("kind",kind)));
        for(String amount:new String[]{"-12","1.234","0","123,456","1e10","200元"})rejects(()->from(base().put("amount",amount)));
        rejects(()->from(base().put("amount",122)));rejects(()->from(base().put("currency","USD")));
        rejects(()->from(base().put("status","failed")));rejects(()->from(base().put("status_text","支付失败")));
        rejects(()->from(base().put("instruction","submit")));rejects(()->parse("{}",new Usage()));
        rejects(()->parse(envelope("  ","stop"),new Usage()));rejects(()->parse(envelope("{}","length"),new Usage()));
        rejects(()->parse(envelope(base().toString()+"extra","stop"),new Usage()));
        Usage u=new Usage();ok(!u.known());parse(envelope(base().toString(),"stop"),u);ok(u.units()==500000);
        u.read(new JSONObject().put("prompt_tokens",3000).put("completion_tokens",500).put("prompt_cache_hit_tokens",1000));
        ok(u.units()==402000);ok(error(401).contains("密钥"));ok(error(402).contains("余额"));ok(error(429).contains("频繁"));
        ok(error(503).contains("503"));DeepSeek.Call cancelled=new DeepSeek.Call();cancelled.cancel();rejects(cancelled::active);

        // 4G G-A03: Red packet recognition & anti-misjudgment checks
        ok(PROMPT.contains("群拼手气")&&PROMPT.contains("未拆红包气泡")&&PROMPT.contains("其他支出"));
        // 1. WeChat 1-to-1 received red packet -> income, 红包(cat 4), DRAFT
        Draft rpIn=from(base().put("platform","wechat").put("direction","income").put("category","红包")
            .put("amount","8.88").put("merchant",JSONObject.NULL).put("status","completed").put("status_text","已存入零钱"));
        ok(rpIn.row.type==Book.IN&&rpIn.row.cat==4&&rpIn.row.amount==888&&rpIn.row.state==Book.DRAFT&&rpIn.row.note.isEmpty());
        // 2. WeChat group lucky red packet (self amount only)
        Draft rpGroup=from(base().put("platform","wechat").put("direction","income").put("category","红包")
            .put("amount","1.88").put("merchant",JSONObject.NULL).put("status","completed").put("status_text","已存入零钱"));
        ok(rpGroup.row.type==Book.IN&&rpGroup.row.cat==4&&rpGroup.row.amount==188&&rpGroup.row.state==Book.DRAFT);
        // 3. Alipay cash received red packet -> income, 红包(cat 4), alipay(pay 1)
        Draft rpAli=from(base().put("platform","alipay").put("direction","income").put("category","红包")
            .put("amount","5.20").put("merchant",JSONObject.NULL).put("status","completed").put("status_text","已存入余额"));
        ok(rpAli.row.type==Book.IN&&rpAli.row.pay==1&&rpAli.row.cat==4&&rpAli.row.amount==520&&rpAli.row.state==Book.DRAFT);
        // 4. Sent red packet fully claimed -> expense, 其他支出(cat 10), DRAFT
        Draft rpOutDone=from(base().put("platform","wechat").put("direction","expense").put("category","其他支出")
            .put("amount","20.00").put("merchant",JSONObject.NULL).put("status","completed").put("status_text","已领完"));
        ok(rpOutDone.row.type==Book.OUT&&rpOutDone.row.cat==10&&rpOutDone.row.amount==2000&&rpOutDone.row.state==Book.DRAFT);
        // 5. Sent red packet partially claimed -> forced WAIT even if model said completed
        ok(from(base().put("direction","expense").put("category","其他支出").put("status","completed").put("status_text","未领完")).row.state==Book.WAIT);
        // 6. Alipay sent red packet pending claim -> WAIT
        ok(from(base().put("platform","alipay").put("direction","expense").put("category","其他支出").put("status","completed").put("status_text","待领取")).row.state==Book.WAIT);
        // 7. Waiting for recipient claim variants -> WAIT
        ok(from(base().put("direction","expense").put("status","completed").put("status_text","待对方领取")).row.state==Book.WAIT);
        ok(from(base().put("direction","expense").put("status","completed").put("status_text","等待领取")).row.state==Book.WAIT);
        // 8. Expired / returned / unclaimed red packets MUST be rejected
        for(String bad:new String[]{"已过期","已退回","未被领取","超过24小时过期退回"})
            rejects(()->from(base().put("direction","expense").put("status","completed").put("status_text",bad)));
        // 9. Normal refund with status_text="已退款" or "退款成功" MUST NOT be falsely rejected!
        Draft normalRef=from(base().put("direction","refund").put("category","原单退款")
            .put("amount","5.00").put("status","completed").put("status_text","已退款"));
        ok(normalRef.row.type==Book.REFUND&&normalRef.row.amount==500&&normalRef.row.state==Book.DRAFT);
        Draft normalRef2=from(base().put("direction","refund").put("category","原单退款")
            .put("amount","5.00").put("status","completed").put("status_text","退款成功"));
        ok(normalRef2.row.type==Book.REFUND&&normalRef2.row.state==Book.DRAFT);
        // 10. Unopened chat red packet bubble -> non_bill rejected with unrelated=true
        try{from(base().put("kind","non_bill"));throw new AssertionError("expected non_bill reject");}
        catch(Problem p){ok(p.unrelated);}

        System.out.println("PASS "+n+" vision checks");
    }
}
