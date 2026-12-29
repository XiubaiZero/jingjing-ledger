package cn.jingjing.ledger;

import android.app.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import static cn.jingjing.ledger.Design.*;

final class VisionFlow {
    final Sheet sheet;
    final Crop crop;
    final String original;
    final Ledger ledger;
    AlertDialog dialog;
    DeepSeek.Call current;
    volatile boolean stopped;
    boolean pending,allowDuplicate;
    int ticket;
    VisionFlow(Sheet s,Crop c,String id){sheet=s;crop=c;original=id;ledger=new Ledger(s);}
    boolean busy(){return pending;}
    boolean valid(int token){return !stopped&&token==ticket&&ledger.alive()&&!locked(sheet);}
    void dismiss(){if(dialog!=null){dialog.dismiss();dialog=null;}}
    void stop(){
        stopped=true;ticket++;pending=false;
        if(current!=null)current.cancel();
        dismiss();
    }
    void back(){
        ticket++;pending=false;
        if(current!=null){current.cancel();current=null;}
        dismiss();sheet.aiBack();
    }
    void show(AlertDialog.Builder b){
        dismiss();dialog=b.setOnCancelListener(d->back()).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
    }
    long elapsed,started;
    ProgressBar bar; TextView phase;
    void step(int n,String name){
        if(bar==null||stopped)return;
        bar.setProgress(Math.max(bar.getProgress(),n));
        phase.setText(name+" · "+bar.getProgress()+"% · "+((elapsed+Meter.now()-started)/1000)+" 秒");
    }
    void tick(ProgressBar currentBar){
        if(dialog==null||currentBar!=bar||!pending||stopped||!dialog.isShowing())return;
        long t=Meter.now()-started;
        if(bar.getProgress()>=85)return;
        if(current==null)step((int)Math.min(19,t/80),"准备图片");
        else if(!current.uploaded)step((int)Math.min(49,20+t/150),"编码与发送（估算）");
        else step((int)Math.min(84,50+34*t/(t+6000)),"等待模型（估算）");
        Meter.ui.postDelayed(()->tick(currentBar),300);
    }
    void progress(String title,String details){
        started=Meter.now();
        LinearLayout box=new LinearLayout(sheet);box.setOrientation(1);int p=dp(sheet,20);box.setPadding(p,p,p,p);
        box.setBackgroundColor(WHITE);
        bar=new ProgressBar(sheet,null,android.R.attr.progressBarStyleHorizontal);bar.setMax(100);box.addView(bar);
        phase=label(box,"",15,INK,true,8);label(box,details,13,SUB,false,6);
        show(new AlertDialog.Builder(sheet).setTitle(title).setView(box).setNegativeButton("取消",(d,w)->back()));
        step(current==null?0:20,current==null?"准备图片":"编码与发送");
        ProgressBar attached=bar;Meter.ui.postDelayed(()->tick(attached),300);
    }
    void begin(){
        if(stopped||pending)return;
        if(!Ai.enabled()){ledger.warn("请先配置 AI","在鲸鲸首页 → 设置 → DeepSeek 视觉识别，填写你的 API Key 并启用。手填和模拟识别无需配置。");return;}
        if(!crop.choice.isEmpty()){say(sheet,"请先点裁剪或遮挡，或点取消框");return;}
        if(Ai.running.get()){say(sheet,"已有请求正在处理");return;}
        if(Ai.used()>=Ai.limit()){say(sheet,"已达到今日上限，可改用手填");return;}
        if(original.isEmpty()){ledger.warn("无法核对原图","请重新选择已保存在手机上的图片，或手动记账。");return;}
        elapsed=0;allowDuplicate=false;ledger.duplicateOriginal=false;sheet.aiStart();pending=true;
        final int id=++ticket;
        Bitmap image=crop.image;
        Rect region=new Rect(crop.region);ArrayList<Rect> masks=new ArrayList<>(crop.masks);
        progress("正在制作发送预览","本机处理 · 此时尚未上传");
        ledger.task(()->{
            try{
                ArrayList<Book.Row> rows=ledger.db.list(0);
                Book.Row dup=Book.duplicateOf(rows,original);
                byte[] jpeg=encode(image,region,masks);
                String hash=Logic.fingerprint(new ByteArrayInputStream(jpeg),()->false);
                Bitmap display=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
                if(display==null)throw new IOException();
                return new Preview(jpeg,hash,display,rows,dup);
            }catch(OutOfMemoryError error){throw new IOException();}
        },p->{
            if(!valid(id)){p.image.recycle();return;}
            step(20,"图片已准备");
            ledger.rows=p.rows;
            if(p.duplicate!=null){
                bar=null;
                show(new AlertDialog.Builder(sheet).setTitle("这张原图已有记录")
                    .setMessage("个人账本 · "+p.duplicate.day+"\n"+p.duplicate.title()+" · "+Book.STATES[p.duplicate.state]+"\n\n点击「仍记录」将作为独立新账单继续识别，且不会清理相册原图。")
                    .setNegativeButton("取消",(d,w)->{p.image.recycle();back();})
                    .setPositiveButton("仍记录",(d,w)->{
                        if(!valid(id)){p.image.recycle();return;}
                        allowDuplicate=true;ledger.duplicateOriginal=true;confirm(p,id);
                    }));
                dialog.setOnCancelListener(d->{p.image.recycle();back();});
            }else confirm(p,id);
        },e->{if(valid(id))failure(e instanceof Vision.Problem?e.getMessage():"无法生成预览，请裁剪小一些再试。");});
    }
    static final class Preview {
        final byte[] bytes;final String digest;final Bitmap image;final ArrayList<Book.Row> rows;final Book.Row duplicate;
        Preview(byte[] b,String d,Bitmap i,ArrayList<Book.Row> list,Book.Row dup){bytes=b;digest=d;image=i;rows=list;duplicate=dup;}
    }
    static byte[] encode(Bitmap image,Rect rect,List<Rect> masks)throws Exception{
        if(rect.width()<32||rect.height()<32||(long)rect.width()*rect.height()>16000000)
            throw new Vision.Problem("图片尺寸不合适，请重新裁剪",false);
        Bitmap out=Bitmap.createBitmap(rect.width(),rect.height(),Bitmap.Config.ARGB_8888);
        try{
            Canvas canvas=new Canvas(out);canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(image,rect,new Rect(0,0,rect.width(),rect.height()),null);
            Paint p=new Paint();p.setColor(Color.BLACK);
            canvas.translate(-rect.left,-rect.top);
            for(Rect r:masks)canvas.drawRect(r,p);
            ByteArrayOutputStream buf=new ByteArrayOutputStream();
            if(!out.compress(Bitmap.CompressFormat.JPEG,94,buf))throw new IOException();
            if(buf.size()>Vision.MAX_BYTES)throw new Vision.Problem("发送图片超过 5 MiB，请裁剪后重试",false);
            return buf.toByteArray();
        }finally{out.recycle();}
    }
    void confirm(Preview p,int id){
        boolean repeated=Logic.seen(Ai.pref().getString("sent",""),p.digest);
        ScrollView scroll=new ScrollView(sheet);
        LinearLayout body=new LinearLayout(sheet);body.setOrientation(1);int pad=dp(sheet,16);body.setPadding(pad,0,pad,pad);scroll.addView(body);
        if(repeated)label(body,"此图近期已发起过请求，再次发送可能重复计费。",14,RED,true,6);
        label(body,"下图将直传 DeepSeek 官方并按个人账户计费。请遮挡姓名、卡号和验证码，不要发送付款码。",14,INK,false,8);
        ImageView picture=new ImageView(sheet);
        picture.setScaleType(ImageView.ScaleType.FIT_CENTER);picture.setImageBitmap(p.image);
        body.addView(picture,new LinearLayout.LayoutParams(-1,(int)(sheet.getResources().getDisplayMetrics().heightPixels*.37)));
        label(body,"仅发送此图和提取要求 · "+(p.bytes.length+1023)/1024+" KiB\n识别后需再次确认入账。模拟凭证请选练习。",13,SUB,false,6);
        elapsed+=Meter.now()-started;bar=null;
        CheckBox practice=new CheckBox(sheet);practice.setText("本次使用练习账本（仍会调用 API）");
        practice.setTextColor(INK);body.addView(practice);
        show(new AlertDialog.Builder(sheet).setTitle("发送这张图片？").setView(scroll)
            .setNegativeButton("返回调整",(d,w)->back())
            .setPositiveButton(repeated?"再次发送":"发送给 DeepSeek",(d,w)->{
                if(valid(id))send(id,p.bytes,p.digest,practice.isChecked());
            }));
        dialog.setOnDismissListener(d->{picture.setImageDrawable(null);});
    }
    void send(int id,byte[] bytes,String hash,boolean practice){
        if(!Ai.enabled()||!Ai.running.compareAndSet(false,true)){failure("识别已关闭或正忙，请稍后再试");return;}
        DeepSeek.Call call=new DeepSeek.Call();current=call;
        progress("DeepSeek 正在识别","请保持此页打开。请求发出后取消可能仍会计费，不会自动重发。");
        Ai.worker.execute(()->{
            Vision.Usage usage=new Vision.Usage();Vision.Draft draft=null;String error=null;
            long start=Meter.now();String status="fail",date=Ai.day();boolean counted=false;
            try{
                call.active();String key=Ai.key(null);byte[] body=Vision.request(bytes);
                call.active();
                if(locked(sheet)||!Ai.reserve())throw new Vision.Problem("已锁屏、识别已关闭或达到今日上限",false);
                counted=true;
                String raw=call.send(key,body);
                Meter.ui.post(()->{if(valid(id))step(88,"解析账单");});draft=Vision.parse(raw,usage);status="ok";
            }catch(Exception ex){
                if(ex instanceof Vision.Problem&&((Vision.Problem)ex).unrelated)status="other";
                error=DeepSeek.message(ex,call);
            }catch(OutOfMemoryError e){error="可用内存不足，请进一步裁剪图片";}
            finally{
                usage.ms=Meter.now()-start;
                try{if(counted)Ai.record(date,usage,status,hash);}finally{Ai.running.set(false);}
            }
            Vision.Draft result=draft;String reason=error;
            Meter.ui.post(()->{
                if(!valid(id))return;
                current=null;
                if(result==null){failure(reason);return;}
                step(94,"检查重复记录");
                ledger.aiDraft=result;ledger.recognitionInfo=usage.summary();ledger.retryAi=this::back;
                Book.Row row=result.row.copy();
                row.hash=allowDuplicate?"":original;
                ledger.duplicateOriginal=allowDuplicate;
                ledger.scope=practice||result.practice?1:0;
                ledger.task(()->ledger.db.list(ledger.scope),rows->{
                    if(!valid(id))return;
                    ledger.rows=rows;
                    Book.Row dup=allowDuplicate?null:Book.duplicateOf(rows,original);
                    if(dup!=null){
                        bar=null;
                        show(new AlertDialog.Builder(sheet).setTitle("这张图已有记录")
                            .setMessage(ledger.name()+" · "+dup.day+"\n"+dup.title()+" · "+Book.STATES[dup.state]+"\n\n点击「仍记录」将作为独立新账单核对入账，且不会清理相册原图。")
                            .setNegativeButton("取消",(d,w)->back())
                            .setPositiveButton("仍记录",(d,w)->{
                                if(!valid(id))return;
                                allowDuplicate=true;ledger.duplicateOriginal=true;
                                Book.Row cleanRow=Book.allowDuplicateRow(row);
                                dismiss();pending=false;new EntryForm(ledger,cleanRow,result.dateMissing).show();
                            }));
                        return;
                    }
                    step(100,"识别完成，请核对");Meter.ui.postDelayed(()->{if(valid(id)){dismiss();pending=false;new EntryForm(ledger,row,result.dateMissing).show();}},350);
                },e->{if(valid(id))failure("账本读取失败");});
            });
        });
    }
    void failure(String reason){
        bar=null;
        show(new AlertDialog.Builder(sheet).setTitle("未入账").setMessage(reason+"\n\n可返回预览重新裁剪或选择手填。已发送的请求可能计费。")
            .setPositiveButton("返回预览",(d,w)->back()));
    }
}
