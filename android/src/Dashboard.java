package cn.jingjing.ledger;
import android.app.*;
import android.view.*;
import android.widget.*;
import android.graphics.*;
import static cn.jingjing.ledger.Design.*;
import static cn.jingjing.ledger.Meter.*;
import static cn.jingjing.ledger.Logic.*;

final class Dashboard {
    final Home home;
    final TextView vision;
    final TextView mem,usage,live,session,history,statsView,timeView,start,events,perf,stability;
    final Trend chart;
    long lastTime,lastCpu;
    boolean sampling;
    Dashboard(Home h,LinearLayout base){
        home=h;
        LinearLayout top=section(base,1,18,INK,15);
        label(top,"进程资源   /   前台每 2 秒采样",13,ICE,true,0);
        LinearLayout row=section(top,0,0,0,6);
        mem=label(row,"—",21,WHITE,true,0);flex(mem,0);
        usage=label(row,"—",21,WHITE,true,0);flex(usage,5);
        LinearLayout tags=section(top,0,0,0,0);
        flex(label(tags,"当前内存 PSS",13,ICE,false,0),0);
        flex(label(tags,"CPU · 以单核计",13,ICE,false,0),5);
        chart=new Trend(h);top.addView(chart,new LinearLayout.LayoutParams(-1,dp(h,62)));
        live=label(top,"采样中…",13,WHITE,false,3);
        LinearLayout ai=card(base,"DeepSeek · 本机用量");
        vision=label(ai,"",14,INK,false,8);
        label(ai,"识别请求按北京时间统计。按已返回的用量估算闲时至高峰费用，缺失用量不计，实际以官方账单为准。",12,SUB,false,8);
        LinearLayout test=card(base,"对照测试");
        session=label(test,"",14,INK,false,7);
        start=button(test,"开始测试",WHITE,SEA,12,v->control());
        history=button(test,"查看最近 6 组",SEA,LIGHT,8,v->history());
        label(test,"整机电量受其他应用影响。选组只标记实验条件，请自行设置悬浮球。计时期间可离开本页。",12,SUB,false,8);
        LinearLayout stat=card(base,"取图与防误触");
        statsView=label(stat,"",14,INK,false,8);
        label(stat,"成功率只计成功与失败。指纹匹配只提示，不会过滤普通截图。误触需本人在预览中标记。",12,SUB,false,9);
        LinearLayout timing=card(base,"耗时与内存");
        label(timing,"最近一次 / 平均 / 最慢",13,SUB,false,5);
        timeView=label(timing,"",14,INK,false,7);
        label(timing,"取图按实际处理用时统计，包含查找、解码与指纹处理，排除手动挑选等待。关闭预览约 1.8 秒后再采样。",12,SUB,false,8);
        LinearLayout bench=card(base,"连续解码测试");
        perf=label(bench,"",14,INK,false,6);
        button(bench,"选择一张测试图",SEA,LIGHT,10,v->{
            if(Sheet.busy()){say(h,"请先结束取图任务");return;}
            new AlertDialog.Builder(h).setTitle("连续测试 50 次解码？")
                .setMessage("请选择本机模拟截图。每次读取同一张图并释放，测试期间请停留在页面。只测试解码，不计入正常取图与重复次数。可随时取消。")
                .setNegativeButton("返回",null).setPositiveButton("选择图片",(d,w)->h.startActivity(Sheet.launch(h,"bench"))).show();
        });
        LinearLayout box=card(base,"运行与稳定性");
        stability=label(box,"",14,INK,false,8);
        events=label(box,"",13,SUB,false,12);
        button(box,"查看事件记录",SEA,LIGHT,10,v->dialog("运行事件 · 最近 100 条",text("events")));
        label(box,"记录上限为 100 条事件、100 个原图指纹、6 组测试。可在设置中一键清理。",12,SUB,false,9);
        lastTime=now();lastCpu=cpuTime();paint();
    }
    LinearLayout card(LinearLayout base,String title){
        LinearLayout c=section(base,1,17,WHITE,13);label(c,title,17,INK,true,0);return c;
    }
    void control(){
        if(running()){finishTest();paint();return;}
        new AlertDialog.Builder(home).setTitle("为本轮选择实验条件").setItems(modes,(d,i)->{
            if((i==0&&Bubble.active())||(i==1&&!Bubble.continuous())){
                say(home,i==0?"请先在设置中关闭悬浮球":"请先在设置中开启悬浮球的持续显示");return;
            }
            begin(i);paint();
        }).setNegativeButton("返回",null).show();
    }
    void history(){
        StringBuilder b=new StringBuilder();
        for(int i=0;i<6;i++)if(!text("run"+i).isEmpty())b.append(text("run"+i)).append("\n\n");
        dialog("已完成的测试",b.toString().trim());
    }
    void dialog(String title,String body){
        new AlertDialog.Builder(home).setTitle(title).setMessage(body.isEmpty()?"暂无记录":body).setPositiveButton("关闭",null).show();
    }
    void resume(){
        lastTime=now();lastCpu=cpuTime();usage.setText("—");
    }
    void refresh(){
        if(sampling)return;
        sampling=true;
        tick(()->{
            sampling=false;
            if(home.dashboard!=this||!home.foreground||home.isFinishing()||home.isDestroyed())return;
            long t=now(),c=cpuTime();
            if(t-lastTime>=500)usage.setText(number(cpu(t-lastTime,c-lastCpu))+"%");
            lastTime=t;lastCpu=c;
            chart.add(latest);paint();
        });
    }
    void paint(){
        vision.setText(Ai.report());
        mem.setText(mib(latest));
        live.setText("采样峰值 "+mib(peak)+"   ·   CPU 累计 "+number(cpuTime()/1000.0)+" s\n内存趋势 · 最近 "+chart.count+" 次采样");
        session.setText(running()?summary():"当前整机电量 "+battery(capacity())+(charging()?" · 充电中":"")+"  ·  未计时");
        start.setText(running()?"结束并保存本轮":"开始对照测试");
        history.setVisibility(text("run0").isEmpty()?View.GONE:View.VISIBLE);
        int ok=num("ok"),f=num("fail");
        statsView.setText("请求 "+num("tasks")+" 次   ·   成功率 "+rate(ok,f)+"\n成功 "+ok+"    失败 "+f+"    取消 "+num("cancel")+
            "\n重复图片 "+num("dup")+"    未取指纹 "+num("hashSkip")+
            "\n防连点 "+num("guard")+"    忽略手势 "+num("short")+
            "\n手动标记误触 "+num("mistake")+"    拖动 "+num("move")+
            "\n磁贴请求 "+num("tile")+"    悬浮球请求 "+num("ballReq"));
        timeView.setText("目录查找   "+times("query")+"\n图片解码   "+times("decode")+"\n取图处理   "+times("total")+
            "\n\n最近一次取图 · 内存 PSS\n解码前   "+mib(before)+"\n解码后   "+mib(during)+"\n关闭后   "+mib(after));
        stability.setText("进程已运行   "+duration(delta(processStart,now()))+"\n悬浮球累计显示   "+duration(ballTime())+
            "\n启动 "+num("boot")+" 次    未完成中断 "+num("interrupted")+" 次\n"+exits);
        perf.setText(text("bench").isEmpty()?"用同一张测试图重复解码 50 次，检查处理速度与内存变化。":text("bench"));
        String[] lines=text("events").split("\n");StringBuilder e=new StringBuilder();
        for(int i=0;i<Math.min(4,lines.length);i++)e.append(lines[i]).append('\n');
        events.setText(e.toString().trim());
    }
    static final class Trend extends View{
        final long[] samples=new long[30];int count;
        final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
        Trend(Home h){super(h);}
        void add(long n){
            if(n<=0)return;
            if(count==samples.length)System.arraycopy(samples,1,samples,0,--count);
            samples[count++]=n;invalidate();
        }
        @Override protected void onDraw(Canvas c){
            float w=getWidth(),h=getHeight();pen.setStrokeWidth(dp(getContext(),1));pen.setColor(0x305ebfe5);
            for(int i=1;i<4;i++)c.drawLine(0,i*h/4,w,i*h/4,pen);
            if(count==0)return;
            long high=16384;
            for(int i=0;i<count;i++)high=Math.max(high,samples[i]);
            float x=0,y=0;pen.setColor(0xff80e6d6);pen.setStrokeWidth(dp(getContext(),2));
            for(int i=0;i<count;i++){
                float a=6+(w-12)*i/29f,b=h*(.90f-.75f*samples[i]/high);
                if(i>0)c.drawLine(x,y,a,b,pen);x=a;y=b;
            }
            c.drawCircle(x,y,dp(getContext(),3),pen);
        }
    }
}
