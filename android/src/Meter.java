package cn.jingjing.ledger;

import android.app.*;
import android.content.*;
import android.os.*;
import android.os.Process;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import static cn.jingjing.ledger.Logic.*;

/** Uses only this process's counters. Disk-backed updates are serialized on the main thread. */
public final class Meter extends Application {
    static SharedPreferences m;
    static Meter app;
    static final Handler ui=new Handler(Looper.getMainLooper());
    static final ExecutorService work=Executors.newSingleThreadExecutor();
    static final String[] modes={"仅磁贴","悬浮球常驻","连续取图","自定义"};
    static final long processStart=Process.getStartElapsedRealtime();
    static long ballFrom,peak,latest;
    static int generation,previewSerial;
    static long before=-1,during=-1,after=-1;
    static String exits="正在读取系统退出记录";
    static long now(){return SystemClock.elapsedRealtime();}
    static long cpuTime(){return Process.getElapsedCpuTime();}
    static String time(){return LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss",Locale.CHINA));}
    static String number(double n){return String.format(Locale.ROOT,"%.2f",n);}
    static int num(String key){return m.getInt(key,0);}
    static long val(String key){return m.getLong(key,0);}
    static String text(String key){return m.getString(key,"");}
    static void add(String key){m.edit().putInt(key,num(key)+1).apply();}
    static void log(String row){
        m.edit().putString("events",prepend(time()+"  "+row,text("events"),100,false)).apply();
    }
    static void event(String key,String line){add(key);log(line);}
    static long ballTime(){return val("ball")+(ballFrom==0?0:delta(ballFrom,now()));}
    static void ball(boolean enabled){
        if(enabled==(ballFrom!=0))return;
        if(enabled){ballFrom=now();log("悬浮球开始显示");}
        else{m.edit().putLong("ball",ballTime()).apply();ballFrom=0;log("悬浮球停止显示");}
    }
    @Override public void onCreate(){
        super.onCreate();app=this;m=getSharedPreferences("meter_013",MODE_PRIVATE);
        add("boot");log("进程启动");
        if(m.getBoolean("pending",false)){
            m.edit().remove("pending").apply();
            event("interrupted","上次取图未正常结束");
        }
        inspectExits();
    }
    static void inspectExits(){
        int epoch=generation;long from=val("exitFrom");
        work.execute(()->{
            String result;
            try{
                List<ApplicationExitInfo> all=app.getSystemService(ActivityManager.class)
                    .getHistoricalProcessExitReasons(app.getPackageName(),0,20);
                int crashes=0,anr=0,low=0,n=0;
                for(ApplicationExitInfo info:all){
                    if(info.getTimestamp()<=from)continue;
                    n++;
                    switch(info.getReason()){
                        case ApplicationExitInfo.REASON_CRASH:
                        case ApplicationExitInfo.REASON_CRASH_NATIVE:crashes++;break;
                        case ApplicationExitInfo.REASON_ANR:anr++;break;
                        case ApplicationExitInfo.REASON_LOW_MEMORY:low++;break;
                    }
                }
                result="系统近 "+n+" 次退出中，崩溃 "+crashes+" 次，未响应 "+anr+" 次，低内存 "+low+" 次";
            }catch(RuntimeException e){result="系统未提供退出记录";}
            String msg=result;
            ui.post(()->{if(epoch==generation)exits=msg;});
        });
    }
    static long pss(){
        try{return Debug.getPss();}catch(RuntimeException e){return -1;}
    }
    static String mib(long x){return x<=0?"—":String.format(Locale.ROOT,"%.1f MiB",x/1024.0);}
    static void sample(long n){
        if(n<=0)return;
        latest=n;peak=Math.max(n,peak);
        if(running()&&n>val("sessionPeak"))m.edit().putLong("sessionPeak",n).apply();
    }
    static void tick(Runnable done){
        int epoch=generation;
        work.execute(()->{
            long n=pss();ui.post(()->{if(epoch==generation){sample(n);done.run();}});
        });
    }
    static void opened(long pre,long showing){
        ++previewSerial;before=pre;during=showing;after=-1;sample(pre);sample(showing);
    }
    static void released(){
        int seq=previewSerial;
        ui.postDelayed(()->{
            if(seq==previewSerial)tick(()->{if(seq==previewSerial)after=latest;});
        },1800);
    }
    static void startTask(String source){
        m.edit().putBoolean("pending",true).apply();event("tasks",source+" · 开始取图");
    }
    static void endTask(String status,String info){
        m.edit().remove("pending").apply();event(status,info);
    }
    static void timing(String key,long ms){
        if(ms<0)return;
        m.edit().putInt(key+"N",num(key+"N")+1).putLong(key+"Sum",val(key+"Sum")+ms)
            .putLong(key+"Max",Math.max(ms,val(key+"Max"))).putLong(key+"Last",ms).apply();
    }
    static String times(String k){
        if(num(k+"N")==0)return "—";
        return val(k+"Last")+" / "+mean(val(k+"Sum"),num(k+"N"))+" / "+val(k+"Max")+" ms";
    }
    static boolean duplicate(String code){
        if(code.isEmpty()){add("hashSkip");return false;}
        String old=text("fingerprints");
        boolean repeat=seen(old,code);
        m.edit().putString("fingerprints",prepend(code,old,100,true)).apply();
        if(repeat)add("dup");return repeat;
    }
    static int capacity(){
        try{return app.getSystemService(BatteryManager.class).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);}
        catch(RuntimeException e){return -1;}
    }
    static boolean charging(){return app.getSystemService(BatteryManager.class).isCharging();}
    static boolean running(){return val("sessionStart")!=0;}
    static void begin(int i){
        if(running())return;
        m.edit().putLong("sessionStart",now()).putLong("wall",System.currentTimeMillis())
            .putString("mode",modes[i]).putInt("energy",capacity()).putBoolean("charge",charging())
            .putInt("epoch",num("boot")).putLong("sessionCPU",cpuTime()).putLong("sessionPeak",0)
            .putLong("startBall",ballTime())
            .putInt("startOK",num("ok")).putInt("startFail",num("fail")).putInt("startDup",num("dup"))
            .putInt("startGuard",num("guard")).putInt("startCancel",num("cancel"))
            .putInt("startMistake",num("mistake")).putString("stamp",time()).apply();
        log("开始测试 · "+modes[i]);tick(()->{});
    }
    static String summary(){
        if(!running())return "未开始计时";
        boolean same=num("epoch")==num("boot");
        long elapsed=same?delta(val("sessionStart"),now()):delta(val("wall"),System.currentTimeMillis());
        long used=cpuTime()-val("sessionCPU");
        boolean power=charging()||m.getBoolean("charge",false);
        int ok=num("ok")-num("startOK"),fail=num("fail")-num("startFail");
        String cpu=same?number(used/1000.0)+" s · 均值 "+(elapsed<1000?"采样中":number(cpu(elapsed,used))+"%"):"进程已重启，CPU 不可比较";
        return text("stamp")+"  "+text("mode")+"\n持续 "+duration(elapsed)+"   整机 "+battery(m.getInt("energy",-1))+" → "+battery(capacity())+
            (power?"（端点充电）":"")+"\n进程 CPU "+cpu+"\n采样峰值 "+mib(val("sessionPeak"))+
            "\n悬浮球显示 "+(same?duration(delta(val("startBall"),ballTime())):"进程已重启，时长不完整")+
            "\n成功 "+ok+"    失败 "+fail+"    取消 "+(num("cancel")-num("startCancel"))+
            "\n重复图 "+(num("dup")-num("startDup"))+"    防连点 "+(num("guard")-num("startGuard"))+
            "    误触 "+(num("mistake")-num("startMistake"));
    }
    static void finishTest(){
        if(!running())return;
        String report=summary();
        SharedPreferences.Editor e=m.edit().remove("sessionStart");
        for(int i=5;i>=1;i--)e.putString("run"+i,text("run"+(i-1)));
        e.putString("run0",report).apply();log("结束测试 · "+text("mode"));
    }
    static void clear(){
        Ai.pref().edit().remove("sent").apply();
        generation++;previewSerial++;
        m.edit().clear().putLong("exitFrom",System.currentTimeMillis()).apply();
        if(ballFrom!=0)ballFrom=now();
        peak=latest=0;before=during=after=-1;
        exits="系统记录已在本页重置";
        Design.prefs(app).edit().remove("day").remove("shot").remove("fail").remove("pick")
            .remove("d1").remove("d2").remove("d3").apply();
    }
}
