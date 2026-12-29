package cn.jingjing.ledger;
import android.app.*;
import android.app.job.*;
import android.content.*;
import android.database.*;
import android.database.sqlite.*;
import android.widget.*;
import android.view.*;
import java.time.LocalDate;
import java.util.*;
import java.io.*;
import java.net.*;
import javax.net.ssl.HttpsURLConnection;
import java.util.concurrent.*;
import org.json.*;
import static cn.jingjing.ledger.Design.*;
import static cn.jingjing.ledger.Book.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class Sync {
    static final ExecutorService net=Executors.newSingleThreadExecutor();
    static volatile HttpsURLConnection active;
    static volatile boolean running;
    static SharedPreferences p(){return Meter.app.getSharedPreferences("sync4d",0);}
    static String val(String name){return p().getString(name,"");}
    static boolean bound(){return !val("book").isEmpty()&&p().contains("key");}
    static boolean enabled(){return bound()&&p().getBoolean("on",false);}
    static SQLiteDatabase db(){return Books.db(Meter.app).getWritableDatabase();}
    static String scalar(SQLiteDatabase db,String sql,String...args){
        try(Cursor q=db.rawQuery(sql,args)){return q.moveToFirst()?q.getString(0):"";}
    }
    static String count(){return scalar(db(),"SELECT count(*) FROM queue WHERE book=?",val("book"));}
    static String mirrorOp(String id){return bound()?scalar(db(),"SELECT op FROM mirror WHERE book=? AND id=?",val("book"),id):"";}
    static boolean wasSynced(String id){return SyncLogic.wasSynced(mirrorOp(id));}
    static boolean tracked(String id){return "upsert".equals(mirrorOp(id));}
    static String status(String id){
        if(!bound())return "仅本机";
        boolean queued=!scalar(db(),"SELECT event FROM queue WHERE book=? AND id=?",val("book"),id).isEmpty();
        if(queued)return !tracked(id)?"副本清理待完成":p().getBoolean("blocked",false)?"需处理":"待同步";
        return tracked(id)?"已同步":"仅本机";
    }
    static String summary(){
        if(!bound())return SyncLogic.summaryStatus(false,false,false);
        String st=SyncLogic.summaryStatus(true,enabled(),p().getBoolean("blocked",false));
        return st+" · 待同步 "+count()+" 条\n"+val("url")+"\n账本 "+val("book").substring(0,8)
            +" · "+val("result")+"\n最近核对 "+(val("ok").isEmpty()?"暂无":val("ok"));
    }
    static SharedPreferences.Editor clearBackoff(SharedPreferences.Editor ed){
        return ed.putBoolean("blocked",false).putInt("retry",0).putLong("next",0L).putString("day","").putString("result","");
    }
    static String hash(String text)throws Exception{
        return SyncLogic.sha256(text);
    }
    static void enqueue(SQLiteDatabase db,Row r,boolean remove,boolean share){
        if(!bound())return;
        String book=val("book");
        boolean previous=remove?wasSynced(r.id):tracked(r.id);
        boolean live=!remove&&r.state==LIVE;
        if(!previous&&(!live||!share||!enabled()))return;
        if(!enabled()&&previous&&live)share=true;
        if(previous&&live&&!share&&r.type==OUT){
            try(Cursor children=db.rawQuery("SELECT id FROM entries WHERE scope=0 AND parent=? AND state=0",new String[]{r.id})){
                while(children.moveToNext())check(!tracked(children.getString(0)),"请先将关联退款改为仅本机");
            }
        }
        boolean up=live&&share;
        if(up&&r.type==REFUND&&!tracked(r.parent)){
            p().edit().putString("result","退款留在本机，请先补传原支出").apply();
            return;
        }
        try{
            String op=up?"upsert":!remove&&r.state==VOID?"void":"delete";
            String id=UUID.randomUUID().toString(), digest="-";
            JSONObject payload=new JSONObject().put("event_id",id).put("entry_id",r.id).put("operation",op).put("revision",r.rev);
            if(up){
                String pay=new String[]{"wechat","alipay","bank","cash","other"}[r.pay];
                String kind=new String[]{"expense","income","refund","transfer"}[r.type];
                payload.put("entry",new JSONObject().put("amount_fen",r.amount).put("transaction_date",r.day.toString())
                    .put("currency","CNY").put("platform",pay).put("kind",kind).put("category",r.cat)
                    .put("status","confirmed").put("parent",r.parent));
                digest=hash(pay+"|"+kind+"|"+r.amount+"|"+r.day+"|"+r.cat+"|"+r.parent);
            }else payload.put("entry",JSONObject.NULL);
            String line=r.id+"|"+r.rev+"|"+op+"|"+digest;
            if(!up)db.delete("queue","book=? AND id=?",new String[]{book,r.id});
            db.execSQL("INSERT INTO queue(book,id,rev,event,body) VALUES(?,?,?,?,?)",new Object[]{book,r.id,r.rev,id,payload.toString()});
            db.execSQL("INSERT OR REPLACE INTO mirror VALUES(?,?,?,?,?,?)",new Object[]{book,r.id,r.rev,op,line,payload.toString()});
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    static class Stop extends Exception{Stop(String s){super(s);}}
    static JSONObject call(String base,String path,String token,String body)throws Exception{
        URL u=new URL(base+"/v1/"+path);
        if(!"https".equals(u.getProtocol())||u.getUserInfo()!=null||u.getHost().isEmpty()||u.getRef()!=null||base.contains("?"))throw new Stop("请核对 HTTPS 地址");
        HttpsURLConnection c=(HttpsURLConnection)u.openConnection();active=c;
        try{
            c.setInstanceFollowRedirects(false);c.setUseCaches(false);c.setConnectTimeout(9000);c.setReadTimeout(12000);
            if(token!=null)c.setRequestProperty("Authorization","Bearer "+token);
            if(body!=null){
                c.setDoOutput(true);c.setRequestProperty("Content-Type","application/json");
                try(OutputStream out=c.getOutputStream()){out.write(body.getBytes(UTF_8));}
            }
            int code=c.getResponseCode();
            if(code>=500||code==429||code==408)throw new IOException();
            if(code!=200)throw new Stop(code==401?"授权失效，请重新配对":code==409?"版本或退款冲突，请核查":"接口异常 "+code);
            try(InputStream in=c.getInputStream()){
                byte[] b=new byte[65536];int n=0,r;
                while(n<b.length&&(r=in.read(b,n,b.length-n))>0)n+=r;
                if(n==b.length)throw new Stop("响应过大");
                return new JSONObject(new String(b,0,n,UTF_8));
            }
        }finally{active=null;c.disconnect();}
    }
    static boolean same(String book){return enabled()&&book.equals(val("book"));}
    static JSONObject request(String book,String path,String body)throws Exception{
        if(!same(book))throw new Stop("同步已暂停");
        JSONObject result=call(val("url"),path,SyncKey.key(null),body);
        if(!book.equals(result.getString("book"))||!same(book))throw new Stop("账本标识变化");
        return result;
    }
    static void drain(String book)throws Exception{
        for(int i=0;i<100;i++){
            String raw=scalar(db(),"SELECT body FROM queue WHERE book=? ORDER BY seq LIMIT 1",book);
            if(raw.isEmpty())return;
            JSONObject body=new JSONObject(raw),ack=request(book,"entries/events",raw);
            for(String k:new String[]{"event_id","entry_id","revision"})if(!body.getString(k).equals(ack.getString(k)))throw new Stop("回执不匹配");
            if(!"committed".equals(ack.getString("status")))throw new Stop("未确认提交");
            db().delete("queue","book=? AND event=?",new String[]{book,body.getString("event_id")});
        }
    }
    static int reconcile(String book)throws Exception{
        JSONObject report=request(book,"reconciliation",null);
        TreeMap<String,String> local=new TreeMap<>();
        long[] totals=new long[4];
        try(Cursor q=db().rawQuery("SELECT id,line,body FROM mirror WHERE book=?",new String[]{book})){
            while(q.moveToNext()){
                local.put(q.getString(0),q.getString(1));
                JSONObject e=new JSONObject(q.getString(2)).optJSONObject("entry");
                if(e!=null){
                    int idx=Arrays.asList("expense","income","refund").indexOf(e.getString("kind"));
                    if(idx>=0){totals[idx]+=e.getLong("amount_fen");totals[3]++;}
                }
            }
        }
        if(!count().equals("0")||!same(book))return 0;
        if(report.getInt("version")!=1)throw new Stop("统计口径不同");
        if(SyncLogic.globalDigest(local).equals(report.getString("digest"))){
            int i=0;
            for(String k:new String[]{"expense","income","refund","count"})if(report.getLong(k)!=totals[i++])throw new Stop("统计不一致");
            if(report.getLong("net")!=totals[1]+totals[2]-totals[0])throw new Stop("净额不符");
            p().edit().putString("ok",Meter.time()).putString("result","双端一致 · "+totals[3]+" 笔").apply();return 0;
        }
        ArrayList<String> remoteRows=new ArrayList<>();
        for(int off=0;off<=100000;off+=100){
            JSONObject page=request(book,"entries/manifest?offset="+off,null);
            JSONArray rows=page.getJSONArray("rows");
            for(int i=0;i<rows.length();i++)remoteRows.add(rows.getString(i));
            if(!page.getBoolean("more"))break;
            if(off==100000)throw new Stop("明细过多");
        }
        SyncLogic.ManifestDiff diff=SyncLogic.diffManifest(local,remoteRows);
        if(diff.conflict!=null)throw new Stop(diff.conflict);
        if(diff.missing.isEmpty())throw new Stop("摘要不一致");
        int queued=0;
        SQLiteDatabase db=db();db.beginTransaction();
        try{
            for(String id:ordered(diff.missing,book)){
                String body=scalar(db,"SELECT body FROM mirror WHERE book=? AND id=? AND line=?",book,id,local.get(id));
                if(body.isEmpty())continue;
                JSONObject b=new JSONObject(body);
                String event=UUID.randomUUID().toString();b.put("event_id",event);
                db.execSQL("INSERT INTO queue(book,id,rev,event,body) VALUES(?,?,?,?,?)",new Object[]{book,id,b.getInt("revision"),event,b.toString()});
                queued++;
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        return queued;
    }

    static List<String> ordered(Set<String> missing,String book)throws Exception{
        SQLiteDatabase db=db();
        Map<String,Integer> entryKinds=new HashMap<>();
        try(Cursor q=db.rawQuery("SELECT id,kind FROM entries WHERE scope=0",null)){
            while(q.moveToNext())entryKinds.put(q.getString(0),q.getInt(1));
        }
        Map<String,Long> removalSeq=new HashMap<>();
        try(Cursor q=db.rawQuery("SELECT id,MIN(rowid) FROM changes WHERE scope=0 AND action IN ('已撤销','delete') GROUP BY id",null)){
            while(q.moveToNext())removalSeq.put(q.getString(0),q.getLong(1));
        }
        ArrayList<SyncLogic.SyncItem> items=new ArrayList<>();
        try(Cursor q=db.rawQuery("SELECT id,op,body FROM mirror WHERE book=?",new String[]{book})){
            while(q.moveToNext()){
                String id=q.getString(0);
                if(!missing.contains(id))continue;
                String op=q.getString(1);
                JSONObject e=new JSONObject(q.getString(2)).optJSONObject("entry");
                boolean kindKnown,isRefund;
                if(e!=null){
                    kindKnown=true;
                    isRefund="refund".equals(e.optString("kind"));
                }else if(entryKinds.containsKey(id)){
                    kindKnown=true;
                    isRefund=entryKinds.get(id)==REFUND;
                }else{
                    kindKnown=false;
                    isRefund=false;
                }
                long seq=removalSeq.containsKey(id)?removalSeq.get(id):Long.MAX_VALUE;
                items.add(new SyncLogic.SyncItem(id,op,isRefund,kindKnown,seq));
            }
        }
        return SyncLogic.orderMissing(items);
    }
    static void kick(){if(enabled()&&!p().getBoolean("blocked",false)&&!running)net.execute(()->run(false));}
    static void kickNow(){
        if(!enabled())return;
        p().edit().putLong("next",0L).apply();
        if(!p().getBoolean("blocked",false)&&!running)net.execute(()->run(false));
    }
    static void schedule(int mins){
        try{Meter.app.getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(4204,new ComponentName(Meter.app,SyncJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(mins*60000L).build());}catch(Exception ignored){}
    }
    static void run(boolean manual){
        long now=System.currentTimeMillis(),next=p().getLong("next",0);
        if(SyncLogic.shouldSkipAutoRun(enabled(),p().getBoolean("blocked",false),manual,now,next)){
            if(enabled()&&!manual&&!p().getBoolean("blocked",false)&&now<next)
                schedule((int)Math.min(60,1+Math.max(0,next-now)/60000));
            return;
        }
        if(!manual&&"0".equals(count())&&today().toString().equals(val("day")))return;
        String book=val("book");running=true;
        p().edit().putString("result","同步中…").apply();
        try{
            drain(book);
            if("0".equals(count())&&same(book)){
                int queued=reconcile(book);
                if(queued>0&&same(book)){
                    p().edit().putString("result","补发缺失 "+queued+" 条…").apply();
                    drain(book);
                    if("0".equals(count())&&same(book))reconcile(book);
                }
            }
            if(!same(book))return;
            String left=count();
            p().edit().putInt("retry",0).putLong("next",0).putBoolean("blocked",false).putString("day",today().toString()).apply();
            if(!"0".equals(left)){
                p().edit().putString("result","待同步 "+left+" 条 · 稍后继续").apply();
                schedule(1);
            }
        }catch(Exception e){
            if(!same(book))return;
            int n=manual?0:p().getInt("retry",0);
            boolean stop=e instanceof Stop||n>=4;
            String reason=e instanceof Stop?e.getMessage():SyncLogic.describeThrowable(e);
            int delay=stop?0:new int[]{1,5,15,60}[n];
            p().edit().putLong("next",stop?0:System.currentTimeMillis()+delay*60000L).putString("result",reason+(stop?" · 需处理":" · 稍后重试")).putBoolean("blocked",stop).putInt("retry",n+1).apply();
            if(!stop)schedule(delay);
        }finally{running=false;if(enabled()&&!p().getBoolean("blocked",false)&&!count().equals("0")&&p().getInt("retry",0)==0)schedule(1);}
    }
    static CheckBox option(Ledger l,Row r,LinearLayout form){return option(l,r,form,false);}
    static CheckBox option(Ledger l,Row r,LinearLayout form,boolean restoring){
        CheckBox box=new CheckBox(l.a);box.setText("正式入账后同步 AstrBot");box.setTextColor(SEA);
        box.setButtonTintList(android.content.res.ColorStateList.valueOf(SEA));
        String op=mirrorOp(r.id);
        box.setChecked(r.hash.startsWith("wx:")?"upsert".equals(op):SyncLogic.defaultShare(r.rev,r.state,op,restoring));
        form.addView(box);return box;
    }
    static void pause(){
        p().edit().putBoolean("on",false).apply();
        Meter.app.getSystemService(JobScheduler.class).cancel(4204);
        HttpsURLConnection c=active;if(c!=null)new Thread(c::disconnect).start();
    }
    static void refresh(Home a){
        if(a.syncSummary!=null&&!summary().contentEquals(a.syncSummary.getText()))a.syncSummary.setText(summary());
    }
    static void settings(Home a,LinearLayout root){
        LinearLayout panel=section(root,1,16,WHITE,12);
        label(panel,"AstrBot 单笔同步",18,INK,true,0);
        a.syncSummary=label(panel,summary(),13,SUB,false,7);
        if(!bound()){
            button(panel,"连接与配对",SEA,LIGHT,7,v->pair(a));return;
        }
        button(panel,enabled()?"暂停同步":"启用同步",SEA,LIGHT,7,v->{
            if(enabled()){pause();a.build();return;}
            a.ledger.ask("启用单笔同步？","目标 "+val("url")+"\n账本 "+val("book")+"\n待补传 "+count()+" 条。新增个人账单默认同步。历史账单需另选。","确认启用",()->{
                clearBackoff(p().edit().putBoolean("on",true)).putString("result","正在连接…").apply();
                a.build();net.execute(()->run(true));
            });
        });
        if(enabled()){
            button(panel,"立即同步并核对",WHITE,SEA,7,v->{if(!running)net.execute(()->run(true));});
            button(panel,"一键同步本地未同步账单",WHITE,TEAL,7,v->syncAllUnsynced(a));
            button(panel,"按日期补传历史账单",SEA,LIGHT,7,v->a.ledger.date(today(),start->a.ledger.date(today(),end->history(a,start,end))));
        }
        button(panel,"连接诊断",SEA,BG,7,v->diagnose(a));
        button(panel,"解绑设备",RED,BG,7,v->a.ledger.ask("解绑设备？","暂停传输。副本仍在原插件，旧队列只在同一目标重新绑定后可用。请在服务端撤销旧令牌。","解绑",()->{
            pause();net.execute(()->{try{SyncKey.key("");}catch(Exception ignored){}p().edit().clear().commit();Meter.ui.post(()->{if(a.ledger.alive())a.build();});});
        }));
    }
    static void diagnose(Home a){
        String address=val("url");
        if(address.isEmpty()){say(a,"尚未配置同步地址");return;}
        say(a,"正在诊断连接…");
        net.execute(()->{
            String msg;
            try{
                try{call(address,"reconciliation",null,null);throw new IOException("unexpected 200 without auth");}
                catch(Stop e){if(!e.getMessage().startsWith("授权"))throw e;}
                msg="HTTPS 可达，接口要求授权（证书与路径正常）。\n目标地址："+address+"\n未发送任何账单或令牌。";
            }catch(Exception ex){
                String reason=ex instanceof Stop?ex.getMessage():SyncLogic.describeThrowable(ex);
                msg="诊断未通过："+reason+"\n目标地址："+address;
            }
            final String out=msg;
            Meter.ui.post(()->{if(a.ledger.alive())a.ledger.warn("连接诊断结果",out);});
        });
    }
    static void syncAllUnsynced(Home a){
        String book=val("book");
        a.ledger.task(()->{
            ArrayList<Row> all=Books.db(a).list(0);
            Set<String> synced=new HashSet<>();
            try(Cursor q=db().rawQuery("SELECT id FROM mirror WHERE book=? AND op='upsert'",new String[]{book})){
                while(q.moveToNext())synced.add(q.getString(0));
            }
            return SyncLogic.selectUnsynced(all,synced);
        },rows->{
            if(rows.isEmpty()){say(a,"本地正式账单已全部同步，无需补传");return;}
            LocalDate minDay=rows.get(0).day,maxDay=rows.get(0).day;
            for(Row r:rows){
                if(r.day.isBefore(minDay))minDay=r.day;
                if(r.day.isAfter(maxDay))maxDay=r.day;
            }
            a.ledger.ask("一键同步 "+rows.size()+" 笔未同步账单？",
                "日期范围："+minDay+" 至 "+maxDay+"\n共 "+rows.size()+" 笔未同步正式账单（按先原单后退款顺序入队）。\n仅发送标识、版本、日期、平台、类型、金额、币种、分类、状态及退款关联，不含备注、商户姓名、订单号或截图。",
                "立即同步",()->{
                    Books.worker.execute(()->{
                        if(!same(book))return;
                        int queued=0,skipped=0;
                        SQLiteDatabase d=db();d.beginTransaction();
                        try{
                            for(Row r:rows){
                                if(!same(book)||tracked(r.id)||!(""+r.rev).equals(scalar(d,"SELECT rev FROM entries WHERE scope=0 AND id=?",r.id))){
                                    skipped++;continue;
                                }
                                if(r.type==REFUND&&!tracked(r.parent)){skipped++;continue;}
                                enqueue(d,r,false,true);
                                if(tracked(r.id))queued++;else skipped++;
                            }
                            d.setTransactionSuccessful();
                        }catch(Exception ex){
                            Meter.ui.post(()->say(a,"一键补传排队失败"));return;
                        }finally{d.endTransaction();}
                        final int qCount=queued,sCount=skipped;
                        Meter.ui.post(()->{
                            if(a.ledger.alive())say(a,"已入队 "+qCount+" 笔"+(sCount>0?"，跳过 "+sCount+" 笔":"")+"，正在同步");
                        });
                        if(qCount>0)net.execute(()->run(true));
                    });
                });
        },e->say(a,"读取未同步账单失败"));
    }
    static void history(Home a,LocalDate start,LocalDate end){
        if(end.isBefore(start)){say(a,"结束日期早于开始日期");return;}
        String book=val("book");
        a.ledger.task(()->{
            ArrayList<Row> rows=Books.db(a).list(0);
            rows.removeIf(r->r.state!=LIVE||r.day.isBefore(start)||r.day.isAfter(end)||tracked(r.id));
            rows.sort(Comparator.comparingInt(r->r.type==REFUND?1:0));return rows;
        },rows->a.ledger.ask("补传 "+rows.size()+" 笔？",start+" 至 "+end+"\n包括仅本机记录。发送标识、版本、日期、平台、类型、金额、币种、分类、状态及退款关联，不含备注或图片。","补传",()->{
            Books.worker.execute(()->{
                if(!same(book))return;
                SQLiteDatabase d=db();d.beginTransaction();
                try{
                    for(Row r:rows)if(same(book)&&!tracked(r.id)&&(""+r.rev).equals(scalar(d,"SELECT rev FROM entries WHERE scope=0 AND id=?",r.id)))enqueue(d,r,false,true);
                    d.setTransactionSuccessful();
                }catch(Exception ex){Meter.ui.post(()->say(a,"补传排队失败"));}
                finally{d.endTransaction();}
                kickNow();
            });
        }),e->say(a,"读取失败"));
    }
    static void pair(Home a){
        LinearLayout box=new LinearLayout(a);box.setOrientation(1);int pad=dp(a,16);box.setPadding(pad,pad,pad,pad);
        box.setBackgroundColor(WHITE);
        EditText url=new EditText(a),code=new EditText(a);
        for(EditText field:new EditText[]{url,code}){field.setSingleLine();field.setTextColor(INK);field.setHintTextColor(SUB);box.addView(field);}
        url.setHint("https://你的同步地址");code.setHint("一次性配对码");code.setInputType(129);
        label(box,"仅填写自己的 HTTPS 服务。配对会替换插件的原设备授权，完成后需单独启用。",13,SUB,false,8);
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle("绑定个人插件").setView(box).setNegativeButton("取消",null)
            .setNeutralButton("测试连接",null).setPositiveButton("配对",null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
        for(int k:new int[]{-3,-1})dialog.getButton(k).setOnClickListener(v->{
            String address=url.getText().toString().trim().replaceAll("/+$",""),pin=code.getText().toString().trim();
            if(k==-1&&pin.isEmpty()){say(a,"请填写配对码");return;}
            v.setEnabled(false);
            net.execute(()->{
                String result;
                try{
                    if(k==-3){
                        try{call(address,"reconciliation",null,null);throw new IOException();}
                        catch(Stop e){if(!e.getMessage().startsWith("授权"))throw e;}
                        result="HTTPS 可达，接口要求授权";
                    }else{
                        JSONObject r=call(address,"pair",null,new JSONObject().put("code",pin).toString());
                        String book=r.getString("book"),token=r.getString("token");
                        if(!book.matches("[a-f0-9]{32}")||token.length()<32)throw new IOException();
                        SharedPreferences targets=Meter.app.getSharedPreferences("pairedHosts",0);
                        String prev=targets.getString(book,"");
                        int pending=0;
                        try{pending=Integer.parseInt(scalar(db(),"SELECT count(*) FROM queue WHERE book=?",book));}catch(Exception ignored){}
                        int decision=SyncLogic.evaluateHostSwitch(prev,address,pending);
                        if(decision==SyncLogic.BIND_BLOCKED_QUEUE)
                            throw new Stop("此账本原先绑定其他地址且仍有 "+pending+" 条待同步队列，请先回原地址完成对账后再切换");
                        if(decision==SyncLogic.BIND_CONFIRM_MIGRATE){
                            Meter.ui.post(()->{
                                if(!a.ledger.alive())return;
                                v.setEnabled(true);
                                a.ledger.ask("确认切换同步地址？",
                                    "检测到同一账本（"+book.substring(0,8)+"）更换同步地址：\n旧地址："+prev+"\n新地址："+address+"\n\n当前待同步队列为空，确认切换后将使用新地址同步。",
                                    "确认切换",()->net.execute(()->{
                                        String m;
                                        try{
                                            if(!targets.edit().putString(book,address).commit())throw new IOException();
                                            if(!clearBackoff(p().edit().putString("url",address).putString("book",book).putBoolean("on",false)).putString("result","已切换地址，待启用").commit())throw new IOException();
                                            SyncKey.key(token);
                                            m="已切换同步地址，请核对账本并启用";
                                        }catch(Exception ex){m="切换地址保存失败";}
                                        final String msg=m;
                                        Meter.ui.post(()->{if(!a.ledger.alive())return;say(a,msg);if(bound()){dialog.dismiss();a.build();}});
                                    }));
                            });
                            return;
                        }
                        if(!targets.edit().putString(book,address).commit())throw new IOException();
                        if(!clearBackoff(p().edit().putString("url",address).putString("book",book).putBoolean("on",false)).putString("result","已配对，待启用").commit())throw new IOException();
                        SyncKey.key(token);
                        result="配对成功，请核对账本并启用";
                    }
                }catch(Exception ex){result=ex instanceof Stop?ex.getMessage():SyncLogic.describeThrowable(ex);}
                String message=result;Meter.ui.post(()->{if(!a.ledger.alive())return;v.setEnabled(true);say(a,message);if(bound()){dialog.dismiss();a.build();}});
            });
        });
    }
}
