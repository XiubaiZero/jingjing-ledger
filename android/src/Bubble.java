package cn.jingjing.ledger;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.*;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.ImageView;
import static cn.jingjing.ledger.Design.*;

public final class Bubble extends Service {
    private static final long PERIOD=900000;
    private static Bubble instance;
    static boolean active(){return instance!=null;}
    static boolean continuous(){return active()&&instance.until==0&&instance.pauseEnd<=SystemClock.elapsedRealtime()&&instance.added;}
    static void reposition(){if(active())instance.position();}
    static void sync(){if(active())instance.render();}
    static void pause(){
        if(!active())return;
        Bubble b=instance;
        b.pauseEnd=SystemClock.elapsedRealtime()+PERIOD;
        Meter.log("悬浮球暂停 15 分钟");
        if(b.until!=0)b.until+=PERIOD;
        b.render();
    }
    static String state(Context c){
        if(!Settings.canDrawOverlays(c))return "尚未授权 · 磁贴可以独立使用";
        if(!active())return "已关闭";
        long now=SystemClock.elapsedRealtime();
        if(instance.pauseEnd>now)return "已暂停 · "+((instance.pauseEnd-now+59999)/60000)+" 分钟后恢复";
        return instance.until==0?"持续模式已开启":"限时模式 · 剩余 "+Math.max(0,(instance.until-now+59999)/60000)+" 分钟";
    }
    private final Handler h=new Handler(Looper.getMainLooper());
    private long until,pauseEnd;
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private ImageView icon;
    private int width,height,size,margin,lower,upper;
    private boolean added;
    private final Runnable tick=this::render;
    private final BroadcastReceiver lock=new BroadcastReceiver(){
        public void onReceive(Context c,Intent i){render();}
    };
    @Override public IBinder onBind(Intent i){return null;}
    @Override public void onCreate(){
        super.onCreate();instance=this;
        Context displayContext=createDisplayContext(getSystemService(android.hardware.display.DisplayManager.class)
            .getDisplay(Display.DEFAULT_DISPLAY));
        Context windowContext=displayContext.createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,null);
        wm=windowContext.getSystemService(WindowManager.class);
        size=dp(this,48);margin=dp(this,26);
        lp=new WindowManager.LayoutParams(size,size,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity=Gravity.TOP|Gravity.LEFT;lp.setTitle("鲸鲸记账快捷球");
        lp.setFitInsetsTypes(0);
        icon=new ImageView(windowContext);icon.setImageResource(R.drawable.whale);icon.setContentDescription("鲸鲸快捷菜单");
        int p=dp(this,3);icon.setPadding(p,p,p,p);icon.setAlpha(.94f);
        icon.setOnClickListener(v->fire("menu"));icon.setOnTouchListener(this::touch);
        position();
        IntentFilter filter=new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(lock,filter,Context.RECEIVER_NOT_EXPORTED);
    }
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i==null || "stop".equals(i.getAction())){stopSelf();return START_NOT_STICKY;}
        try{
            PendingIntent end=PendingIntent.getService(this,7,new Intent(this,Bubble.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
            Notification n=notice(this,"悬浮球","鲸鲸悬浮球已开启","点此管理手势或关闭，仅在球内识别动作")
                .addAction(new Notification.Action.Builder(null,"关闭悬浮球",end).build()).build();
            if(Build.VERSION.SDK_INT>=34)startForeground(31,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(31,n);
            until="timed".equals(i.getAction())?SystemClock.elapsedRealtime()+PERIOD:0;
            pauseEnd=0;render();
        }catch(RuntimeException ex){say(this,"悬浮球启动失败，请检查系统授权");stopSelf();}
        return START_NOT_STICKY;
    }
    private void position(){
        WindowMetrics metrics=wm.getMaximumWindowMetrics();
        Rect area=metrics.getBounds();width=area.width();height=area.height();
        Insets in=metrics.getWindowInsets().getInsetsIgnoringVisibility(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
        upper=in.top+dp(this,24);lower=Math.max(upper,height-in.bottom-size-dp(this,38));
        lp.x=prefs(this).getBoolean("side",true)?width-margin-size:margin;
        lp.y=upper+Math.round(prefs(this).getFloat("height",.57f)*(lower-upper));move();
    }
    @Override public void onConfigurationChanged(Configuration config){super.onConfigurationChanged(config);cancelGesture();position();}
    private void move(){
        if(added)try{wm.updateViewLayout(icon,lp);}catch(RuntimeException ex){stopSelf();}
    }
    private void remove(){
        cancelGesture();
        if(added){added=false;Meter.ball(false);try{wm.removeViewImmediate(icon);}catch(RuntimeException ignored){}}
    }
    private void render(){
        h.removeCallbacks(tick);long now=SystemClock.elapsedRealtime();
        if(!Settings.canDrawOverlays(this)||!Logic.alive(until,now)){remove();stopSelf();return;}
        if(locked(this)||pauseEnd>now||Sheet.busy())remove();
        else if(!added){
            try{position();wm.addView(icon,lp);added=true;Meter.ball(true);}
            catch(RuntimeException e){say(this,"系统未允许显示悬浮球");stopSelf();return;}
        }
        long next=pauseEnd>now?pauseEnd:until;
        if(next>now)h.postDelayed(tick,next-now);
    }
    private void fire(String action){
        if(!added||locked(this)||Sheet.busy())return;
        icon.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        try{startActivity(Sheet.launch(this,action).putExtra("origin","悬浮球"));}
        catch(RuntimeException ex){Meter.log("悬浮球启动失败");say(this,"系统未允许打开页面，请使用磁贴");}
    }
    private float x0,y0;
    private int ax,ay;
    private long press,last;
    private boolean moved,dragged,valid,second;
    private final Runnable single=()->{last=0;if(added)icon.performClick();};
    private final Runnable hold=()->{if(valid&&!moved)icon.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);};
    private void cancelGesture(){
        h.removeCallbacks(hold);h.removeCallbacks(single);last=0;valid=false;
        if(icon!=null)icon.setAlpha(.94f);
    }
    private boolean touch(View v,MotionEvent e){
        int a=e.getActionMasked();
        if(a==MotionEvent.ACTION_CANCEL||a==MotionEvent.ACTION_POINTER_DOWN){cancelGesture();position();return true;}
        if(a==MotionEvent.ACTION_DOWN){
            h.removeCallbacks(single);second=Logic.two(last,e.getEventTime());last=0;
            valid=true;moved=false;dragged=false;press=e.getEventTime();
            x0=e.getRawX();y0=e.getRawY();ax=lp.x;ay=lp.y;
            h.postDelayed(hold,Logic.LONG);icon.setAlpha(1f);return true;
        }
        if(!valid)return true;
        long ms=e.getEventTime()-press;
        float dx=e.getRawX()-x0,dy=e.getRawY()-y0;
        if(!moved&&Math.hypot(dx,dy)>dp(this,10)){moved=true;dragged=ms>=Logic.LONG;h.removeCallbacks(hold);}
        if(dragged){
            lp.x=Logic.clamp(ax+Math.round(dx),margin,width-size-margin);
            lp.y=Logic.clamp(ay+Math.round(dy),upper,lower);move();
        }
        if(a!=MotionEvent.ACTION_UP)return true;
        h.removeCallbacks(hold);valid=false;icon.setAlpha(.94f);
        float scale=getResources().getDisplayMetrics().density;
        switch(Logic.action(dx/scale,dy/scale,ms,moved,dragged)){
            case Logic.TAP:
                if(!prefs(this).getBoolean("double",true))v.performClick();
                else if(second)fire("quick");
                else{last=e.getEventTime();h.postDelayed(single,Logic.WAIT);}
                break;
            case Logic.HOLD: fire("hold");break;
            case Logic.UP: if(prefs(this).getBoolean("up",true))fire("pick");break;
            case Logic.DOWN: if(prefs(this).getBoolean("down",true))fire("today");break;
            case Logic.DRAG:
                Meter.add("move");
                lp.x=Logic.edge(lp.x,width,size,margin);move();
                prefs(this).edit().putBoolean("side",lp.x>margin)
                    .putFloat("height",(lp.y-upper)/(float)Math.max(1,lower-upper)).apply();break;
            case Logic.IGNORE: Meter.add("short");break;
        }
        return true;
    }
    @Override public void onDestroy(){
        instance=null;h.removeCallbacksAndMessages(null);remove();unregisterReceiver(lock);
        stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();
    }
}
