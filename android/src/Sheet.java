package cn.jingjing.ledger;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.text.SimpleDateFormat;
import static cn.jingjing.ledger.Design.*;

public final class Sheet extends Activity {
    private static Sheet owner;
    static boolean busy(){return owner!=null;}
    static boolean previewReady(){return owner!=null&&owner.shown&&!owner.done;}
    static Intent launch(Context c,String action){
        return new Intent(c,Sheet.class).setAction(action).putExtra("tap",System.currentTimeMillis())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_NO_ANIMATION);
    }
    private final Handler main=new Handler(Looper.getMainLooper());
    private Bitmap picture;
    private Crop crop;
    private boolean fromPicker,done,shown,working,retryable;
    private long tap;
    private String source="首页";
    private boolean tracking,bench,marked,previewMeasured;
    private long queryTime;
    private static long lastQuick;
    private CancellationSignal cancel;
    private final BroadcastReceiver lock=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){close();}
    };
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        if(saved!=null||locked(this)||(owner!=null&&owner!=this)||"resume".equals(getIntent().getAction())){
            finishAndRemoveTask();return;
        }
        owner=this;
        registerReceiver(lock,new IntentFilter(Intent.ACTION_SCREEN_OFF),Context.RECEIVER_NOT_EXPORTED);
        getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0,this::close);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setContentView(new View(this));Bubble.sync();
        Intent request=getIntent();
        main.post(()->route(request));
    }
    @Override public void onNewIntent(Intent i){
        super.onNewIntent(i);
        if(done||"resume".equals(i.getAction()))return;
        if(!editing&&!bench&&(shown||retryable)&&!working&&"quick".equals(i.getAction())&&!Logic.rapid(lastQuick,Meter.now())){
            endAttempt("cancel","取消上次选择");
            releasePreview();
            stopWork();shown=false;retryable=false;
            if(crop!=null)crop.image=null;
            picture=null;crop=null;
            route(i);
        }else{
            Meter.event("guard","已合并重复入口");
            say(this,"已有取图任务，请先完成或返回");
        }
    }
    Cleanup target;
    private boolean resumed;
    boolean sourceQuick(){return !fromPicker&&("磁贴".equals(source)||"悬浮球".equals(source));}
    boolean mistake(){return marked;}
    boolean matchesPreview(String hash){return target!=null&&shown&&!done&&hash!=null&&!hash.isEmpty()&&target.hash.equals(hash);}
    Bitmap originalBitmap(){return picture;}
    @Override protected void onResume(){super.onResume();resumed=true;if(locked(this))close();}
    @Override protected void onPause(){
        resumed=false;
        if(target!=null&&target.gate.verifying())skipTrash(target,"已离开前台，保留原图");
        super.onPause();
    }
    void afterCommit(Ledger ledger,Book.Row row,int chosenMode){
        Cleanup saved=target;
        if(done||saved==null)return;
        if(!saved.gate.start())return;
        if(!mayRequest(ledger,row,chosenMode)){skipTrash(saved,"清理条件变化，保留原图");return;}
        LinearLayout panel=page(this);
        label(panel,"已入账 · 正在核对原图",19,INK,true,20);
        button(panel,"保留原图并返回",SEA,WHITE,14,v->skipTrash(saved,"已保留原图"));
        main.postDelayed(()->skipTrash(saved,"核验超时，保留原图"),10000);
        new Thread(()->{
            PendingIntent ready=null;
            String failed="系统未返回回收请求";
            try{ready=saved.verify(this);}catch(Exception e){failed=Cleanup.reason(e);}
            String reason=failed;
            PendingIntent request=ready;
            main.post(()->{
                if(done||target!=saved||!saved.gate.verifying())return;
                if(request==null||!mayRequest(ledger,row,chosenMode)){
                    skipTrash(saved,"已保留 · "+(request==null?reason:"前台状态或清理设置变化"));return;
                }
                if(!saved.gate.launch())return;
                main.removeCallbacksAndMessages(null);
                try{startIntentSenderForResult(request.getIntentSender(),Cleanup.REQUEST,null,0,0,0);}
                catch(Exception ex){saved.gate.cancel();saved.record(this,false,"无法启动回收，请检查相册");close();}
            });
        },"verify-original").start();
    }
    private boolean mayRequest(Ledger l,Book.Row r,int chosen){
        return chosen==Cleanup.mode(this)&&CleanPolicy.permit(chosen,true,Cleanup.allowed(l,r),true,
            r.state==Book.LIVE,resumed&&!done&&!isFinishing()&&!locked(this));
    }
    private void skipTrash(Cleanup saved,String message){
        if(done||!saved.gate.verifying())return;
        saved.gate.cancel();saved.record(this,false,message);close();
    }
    @Override public void onBackPressed(){close();}
    private void route(Intent i){
        if(done)return;
        String action=i.getAction();
        source=i.hasExtra("origin")?i.getStringExtra("origin"):"首页";
        if("bench".equals(action)){bench=true;choose();return;}
        if("menu".equals(action))menu(false);
        else if("hold".equals(action))menu(true);
        else if("today".equals(action))info("今日取图",stats(this)+"\n\n收支统计请查看鲸鲸首页。");
        else if("pick".equals(action))choose();
        else search(i.getLongExtra("tap",System.currentTimeMillis()));
    }
    private void menu(boolean hold){
        String[] items=hold?new String[]{"暂停 15 分钟","关闭悬浮球","返回"}:
            new String[]{"查找最近 15 秒的截图","手动选择图片","查看今日测试","关闭悬浮球","取消"};
        new AlertDialog.Builder(this).setTitle(hold?"管理悬浮球":NAME).setItems(items,(d,i)->{
            if(hold){
                if(i==0)Bubble.pause();
                if(i==1)stopService(new Intent(this,Bubble.class));
                close();return;
            }
            if(i==0)search(System.currentTimeMillis());
            else if(i==1)choose();
            else if(i==2)info("今日测试",stats(this));
            else{if(i==3)stopService(new Intent(this,Bubble.class));close();}
        }).setOnCancelListener(d->close()).show();
    }
    private void info(String title,String msg){
        if(done)return;
        new AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton("知道了",(d,w)->close()).setOnCancelListener(d->close()).show();
    }
    private void stopWork(){
        working=false;
        main.removeCallbacksAndMessages(null);
        if(cancel!=null)cancel.cancel();
    }
    private void beginAttempt(){
        if(bench)return;
        endAttempt("cancel","取图重试");
        queryTime=0;tracking=true;marked=false;
        if("磁贴".equals(source))Meter.add("tile");
        if("悬浮球".equals(source))Meter.add("ballReq");
        Meter.startTask(source);
    }
    private void endAttempt(String key,String line){
        if(tracking){tracking=false;Meter.endTask(key,line);}
    }
    private void releasePreview(){
        if(previewMeasured){previewMeasured=false;Meter.released();}
    }
    private void probe(TextView button){
        if(done||editing||locked(this))return;
        Cleanup saved=target;
        if(marked||saved==null){
            say(this,marked?"已标记误触，原图保留":Cleanup.mode(this)==CleanPolicy.KEEP?
                "当前为始终保留，切换模式后重新取图":"无法核验原图大小或指纹，原图保留");return;
        }
        button.setEnabled(false);button.setText("核验中…");
        new Thread(()->{
            String note;
            try{
                saved.checkedImage(this);
                note="已定位相册图片，原图核验通过。系统能否完成回收需在正式入账后确认。";
            }catch(Exception e){note=Cleanup.reason(e)+"。本次没有申请回收。";}
            String result=note;
            main.post(()->{
                if(done||target!=saved||isFinishing())return;
                button.setText("清理自检");button.setEnabled(true);
                if(editing||!resumed||locked(this)||marked)return;
                new AlertDialog.Builder(this).setTitle("清理自检 · 只读")
                    .setMessage(result+"\n\n未上传、未记账、未修改图片。练习账本始终保留原图。")
                    .setPositiveButton("知道了",null).show();
            });
        },"check-original").start();
    }
    private void markButton(LinearLayout parent){
        TextView mark=button(parent,"标记为误触",SUB,WHITE,6,v->{
            if(marked)return;
            marked=true;Meter.event("mistake",source+" · 本人标记误触");
            ((TextView)v).setText("已标记误触");v.setEnabled(false);
        });
    }
    private boolean current(CancellationSignal token){
        return token==cancel&&!token.isCanceled()&&!done&&!isFinishing();
    }
    private CancellationSignal startWork(String title){
        stopWork();
        cancel=new CancellationSignal();working=true;retryable=false;
        LinearLayout p=page(this);
        label(p,title,21,INK,true,28);
        label(p,"正在本机处理，不会修改原图。",14,SUB,false,10);
        button(p,"取消",SEA,WHITE,18,v->close());
        CancellationSignal task=cancel;
        main.postDelayed(()->{if(current(task)&&working)failure("处理超时","请确认截图已保存，或手动选图。");},12000);
        return task;
    }
    private void search(long anchor){
        lastQuick=Meter.now();beginAttempt();
        fromPicker=false;tap=anchor;
        Uri tree=Folder.stored(this);
        if(!Folder.granted(this,tree)){
            failure("请先选择截图文件夹","请在内部存储的 DCIM 或 Pictures 中进入 Screenshots（截屏）目录，再选择使用此文件夹。");return;
        }
        CancellationSignal task=startWork("查找点击前 15 秒的截图");
        long started=Meter.now();
        new Thread(()->{
            try{
                Folder.Result res=Folder.query(this,tree,tap,task);
                if(res.items.isEmpty()&&!task.isCanceled()){
                    SystemClock.sleep(450);
                    res=Folder.query(this,tree,tap,task);
                }
                Folder.Result ready=res;
                main.post(()->{
                    if(!current(task))return;
                    queryTime=Meter.now()-started;Meter.timing("query",queryTime);
                    working=false;
                    int n=ready.items.size();
                    if(n==0)failure("没有符合条件的截图",ready.detail(tap));
                    else if(n==1)decode(ready.items.get(0).file,ready.items.get(0));
                    else if(n>15)failure("候选过多","为避免误取，请手动选择一张图片。");
                    else select(ready.items,task);
                });
            }catch(Exception ex){
                main.post(()->{if(current(task))failure("无法读取目录","请检查截图目录是否已移动，或重新选择文件夹。");});
            }
        },"query-screens").start();
    }
    private void failure(String title,String msg){
        if(done)return;
        stopWork();retryable=true;
        if(bench){info(title,msg);return;}
        endAttempt("fail",title);
        count(this,"fail");
        if(!fromPicker)record(this,title,msg);
        LinearLayout root=page(this);
        label(root,title,21,INK,true,22);
        label(root,msg,15,SUB,false,10);
        if(Folder.stored(this)!=null)
            button(root,"重新查找最近 15 秒",SEA,LIGHT,12,v->search(System.currentTimeMillis()));
        button(root,"手动选一张图",WHITE,SEA,18,v->choose());
        button(root,"选择截图文件夹",SEA,WHITE,9,v->Folder.ask(this));
        markButton(root);
        button(root,"返回",SUB,WHITE,9,v->close());
    }
    private void select(ArrayList<Folder.Item> items,CancellationSignal task){
        retryable=true;
        LinearLayout root=page(this);
        label(root,"找到 "+items.size()+" 张截图",21,INK,true,6);
        label(root,"请选择本次要预览的图片，按修改时间从新到旧排列。",14,SUB,false,7);
        button(root,"取消",SEA,WHITE,10,v->close());
        ArrayList<ImageView> previews=new ArrayList<>();
        SimpleDateFormat fmt=new SimpleDateFormat("HH:mm:ss.SSS",Locale.CHINA);
        for(Folder.Item item:items){
            LinearLayout row=section(root,0,12,WHITE,10);
            ImageView thumb=new ImageView(this);thumb.setBackgroundColor(BG);thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
            row.addView(thumb,new LinearLayout.LayoutParams(dp(this,88),dp(this,136)));previews.add(thumb);
            TextView title=label(row,fmt.format(new Date(item.time))+"\n查看这张  ›",15,SEA,true,0);flex(title,16);
            row.setFocusable(true);row.setOnClickListener(v->{if(current(task))decode(item.file,item);});
        }
        main.postDelayed(()->{if(current(task))close();},90000);
        new Thread(()->{
            for(int j=0;j<items.size()&&!task.isCanceled();j++){
                try{
                    Folder.Item item=items.get(j);ImageView cell=previews.get(j);
                    if(!Folder.unchanged(this,item,tap,task))continue;
                    Bitmap thumb=read(item.file,280);
                    main.post(()->{if(current(task))cell.setImageBitmap(thumb);else thumb.recycle();});
                }catch(Exception|OutOfMemoryError ignored){}
            }
        },"small-previews").start();
    }
    private void choose(){
        beginAttempt();
        fromPicker=true;retryable=false;
        try{startActivityForResult(new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"),20);}
        catch(RuntimeException ex){
            try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*").putExtra(Intent.EXTRA_LOCAL_ONLY,true),20);}
            catch(RuntimeException err){failure("无法选图","无法打开系统图片选择器");}
        }
    }
    @Override public void onActivityResult(int req,int code,Intent data){
        super.onActivityResult(req,code,data);
        if(done)return;
        if(req==Cleanup.REQUEST){
            if(target!=null&&target.gate.finish()){
                target.record(this,code==RESULT_OK,code==RESULT_OK?"已移入系统回收站":code==RESULT_CANCELED?"已取消回收":"结果未知，请检查相册");
                close();
            }
            return;
        }
        if(code!=RESULT_OK||data==null||locked(this)){close();return;}
        if(req==Folder.REQUEST){
            String issue=Folder.bind(this,data);
            if(issue==null)info("已设置截图目录","请重新三指下滑截图，保存后在 15 秒内点击磁贴。");
            else failure("目录设置未完成",issue);
        }else if(req==20&&data.getData()!=null){
            if(bench)benchmark(data.getData());else decode(data.getData(),null);
        }
        else close();
    }
    private Bitmap read(Uri uri,int max) throws java.io.IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(),uri),
            (decoder,info,src)->{
                int w=info.getSize().getWidth(),h=info.getSize().getHeight();
                if(w<32||h<32||(long)w*h>64000000L)throw new IllegalArgumentException();
                double f=Math.min(1,max/(double)Math.max(w,h));
                decoder.setTargetSize(Math.max(1,(int)(f*w)),Math.max(1,(int)(f*h)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });
    }
    private void benchmark(Uri uri){
        if(!"content".equals(uri.getScheme())){close();return;}
        CancellationSignal task=startWork("准备测试");
        main.removeCallbacksAndMessages(null);
        LinearLayout page=page(this);
        label(page,"连续解码测试",23,INK,true,16);
        label(page,"同一张本地图片 · 最长边 2880 像素\n不保存、不生成指纹、不计入取图统计",14,SUB,false,8);
        ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(50);page.addView(bar,new LinearLayout.LayoutParams(-1,dp(this,38)));
        TextView progress=label(page,"0 / 50",20,SEA,true,6);
        button(page,"取消测试",RED,WHITE,18,v->close());
        Meter.log("启动连续解码测试");
        main.postDelayed(()->{if(current(task)){Meter.log("连续解码测试超时");close();}},120000);
        new Thread(()->{
            long begin=Meter.now(),mem=Meter.pss(),maximum=mem,total=0,slow=0;int n=0;
            try{
                while(n<50&&!task.isCanceled()){
                    long t=Meter.now();
                    Bitmap img=read(uri,2880);
                    long cost=Meter.now()-t;
                    try{if(n%5==0||n==49)maximum=Math.max(maximum,Meter.pss());}
                    finally{img.recycle();}
                    total+=cost;slow=Math.max(cost,slow);
                    int index=++n;
                    main.post(()->{if(current(task)){bar.setProgress(index);progress.setText(index+" / 50    "+cost+" ms");}});
                    if(index<50&&!task.isCanceled())SystemClock.sleep(100);
                }
            }catch(Exception|OutOfMemoryError error){/* Report partial run without logging a URI. */}
            if(task.isCanceled())return;
            int count=n;long end=Meter.pss(),high=Math.max(maximum,end);
            String result=Meter.time()+"\n"+count+" / 50  次成功  ·  "+Logic.duration(Meter.now()-begin)+
                "\n平均 "+Logic.millis(Logic.mean(total,count))+"   最慢 "+Logic.millis(count==0?-1:slow)+
                "\nPSS 起始 "+Meter.mib(mem)+"\n采样峰值 "+Meter.mib(high)+"    结束 "+Meter.mib(end);
            main.post(()->{
                if(!current(task))return;
                main.removeCallbacksAndMessages(null);working=false;
                Meter.sample(high);Meter.sample(end);Meter.log("连续解码完成 "+count+" 次");
                Meter.m.edit().putString("bench",result).apply();
                info(count==50?"测试完成":"解码提前结束",result);
            });
        },"bench-50").start();
    }
    private VisionFlow vision;
    @Override protected void onStop(){
        super.onStop();
        if(vision!=null&&vision.busy())close();
        if(bench&&working&&!done)close();
    }
    private void decode(Uri uri,Folder.Item candidate){
        if(!"content".equals(uri.getScheme())){failure("无法读取","请选择手机中的图片");return;}
        CancellationSignal task=startWork("打开本地预览");
        target=null;
        boolean quick=sourceQuick()&&candidate!=null&&Cleanup.mode(this)!=CleanPolicy.KEEP;
        long snapshotTap=tap;
        long started=Meter.now();
        new Thread(()->{
            try{
                if(candidate!=null&&!Folder.unchanged(this,candidate,tap,task))throw new IllegalArgumentException();
                Cleanup snapshot=quick?Cleanup.capture(this,candidate,snapshotTap):null;
                long mem=Meter.pss(),startDecode=Meter.now();
                Bitmap b=read(uri,2880);
                long decodeTime=Meter.now()-startDecode;
                long peak=Meter.pss();
                String code="";
                if(!task.isCanceled()){
                    try(java.io.InputStream input=getContentResolver().openInputStream(uri)){
                        if(input!=null)code=Logic.fingerprint(input,task::isCanceled);
                    }catch(Exception ignored){}
                }
                String id=code;
                main.post(()->{
                    if(!current(task)||locked(this)){b.recycle();if(current(task))close();return;}
                    if(snapshot!=null&&!id.isEmpty()&&id.equals(snapshot.hash))target=snapshot;
                    working=false;main.removeCallbacksAndMessages(null);
                    if(candidate!=null)record(this,"已打开截图","点击前 "+String.format(Locale.CHINA,"%.1f",(tap-candidate.time)/1000.0)+" 秒");
                    long total=queryTime+Meter.now()-started;
                    Meter.timing("total",total);Meter.timing("decode",decodeTime);
                    Meter.opened(mem,peak);previewMeasured=true;
                    boolean repeat=Meter.duplicate(id);
                    endAttempt("ok",source+(repeat?" · 重复图片":" · 预览成功")+" · "+total+" ms");
                    complete(b,id.isEmpty()?"指纹不可用":repeat?"重复图片 · 此图已预览过":"首次预览 · 最近 100 张内",id);
                });
            }catch(Exception|OutOfMemoryError error){
                main.post(()->{if(current(task))failure("图片未打开","文件可能已经变化、仍在保存或格式不受支持，请手动选图。");});
            }
        },"local-image").start();
    }
    private boolean editing;
    void aiStart(){editing=true;main.removeCallbacksAndMessages(null);}
    void aiBack(){
        if(done||isFinishing())return;
        editing=false;main.removeCallbacksAndMessages(null);main.postDelayed(this::close,90000);
    }
    void endEditor(){close();}
    private void editImage(boolean sample,String hash){
        if(editing||done)return;
        editing=true;main.removeCallbacksAndMessages(null);
        new Ledger(this).openFromPicture(sample,hash);
    }
    private void complete(Bitmap b,String fingerprint,String hash){
        count(this,fromPicker?"pick":"shot");
        picture=b;shown=true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout p=new LinearLayout(this);p.setOrientation(1);p.setBackgroundColor(BG);fit(this,p,12);
        LinearLayout head=section(p,0,0,0,0);
        flex(label(head,fromPicker?"手动选图":"最近截图",19,INK,true,0),0);
        TextView pixels=label(head,b.getWidth()+" × "+b.getHeight(),13,SUB,false,0);
        pixels.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);flex(pixels,0);
        TextView hint=label(p,"轻点或拖动选区 · 预览 90 秒",13,SUB,false,4);
        label(p,fingerprint,13,fingerprint.startsWith("重复")?RED:TEAL,true,3);
        crop=new Crop(this,b,hint);
        vision=new VisionFlow(this,crop,hash);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,0,1);
        params.topMargin=params.bottomMargin=dp(this,8);p.addView(crop,params);
        LinearLayout controls=section(p,0,0,0,0);
        flex(button(controls,"取消框",SEA,WHITE,0,v->crop.cancel()),0);
        flex(button(controls,"还原",SEA,WHITE,0,v->crop.reset()),0);
        flex(button(controls,"裁剪",SEA,LIGHT,0,v->crop.apply()),6);
        flex(button(controls,"遮挡",SEA,LIGHT,0,v->crop.apply(true)),6);
        flex(button(controls,"结束",SEA,WHITE,0,v->close()),6);
        button(p,"AI 识别 · 先预览发送内容",WHITE,SEA,6,v->{if(!editing)vision.begin();});
        LinearLayout actions=section(p,0,0,0,6);
        flex(button(actions,"个人账本手填",SEA,LIGHT,0,v->editImage(false,hash)),0);
        flex(button(actions,"模拟识别 · 练习",SEA,LIGHT,0,v->editImage(true,hash)),6);
        if(sourceQuick()){
            LinearLayout checks=section(p,0,0,0,6);
            flex(button(checks,"清理自检",SEA,WHITE,0,v->probe((TextView)v)),0);
            markButton(checks);
            flex(checks.getChildAt(1),6);
        }else markButton(p);
        setContentView(p);
        main.postDelayed(()->{if(!done&&!hasWindowFocus())say(this,"已取图，90 秒内可回鲸鲸首页查看");},350);
        main.postDelayed(this::close,90000);
    }
    private void close(){
        if(done)return;
        if(vision!=null)vision.stop();
        if(bench&&working)Meter.log("连续解码已取消");
        endAttempt("cancel","取消取图");
        done=true;main.removeCallbacksAndMessages(null);
        stopWork();
        finishAndRemoveTask();
    }
    @Override public void onDestroy(){
        if(vision!=null)vision.stop();
        endAttempt("cancel","取图窗口结束");releasePreview();
        done=true;
        if(owner==this){
            owner=null;unregisterReceiver(lock);
            stopWork();
            Bubble.sync();
        }
        main.removeCallbacksAndMessages(null);
        if(crop!=null)crop.image=null;
        picture=null;
        super.onDestroy();
    }
}
