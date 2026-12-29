package cn.jingjing.ledger;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.time.LocalDate;

final class Design {
    static void record(Context c,String status,String summary){
        SharedPreferences p=prefs(c);
        String line=java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
            +"   "+status+(summary==null?"":"\n"+summary);
        p.edit().putString("d3",p.getString("d2","")).putString("d2",p.getString("d1",""))
            .putString("d1",line).apply();
    }
    static String results(Context c){
        SharedPreferences p=prefs(c);StringBuilder text=new StringBuilder();
        for(String key:new String[]{"d1","d2","d3"}){
            String item=p.getString(key,"");
            if(!item.isEmpty()){if(text.length()>0)text.append("\n\n");text.append(item);}
        }
        return text.length()==0?"还没有查找记录":text.toString();
    }
    static final int BG=0xfff1f6fa,INK=0xff112e4e,SUB=0xff50667c,SEA=0xff175fb4,
        LIGHT=0xffe5f1ff,ICE=0xffbdeafa,WHITE=Color.WHITE,TEAL=0xff036d63,RED=0xffa04332;
    static final String NAME="鲸鲸记账房";
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("prefs",0);}
    static int dp(Context c,int x){return Math.round(x*c.getResources().getDisplayMetrics().density);}
    static GradientDrawable shape(Context c,int color,int r){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(c,r));return d;
    }
    static LinearLayout section(LinearLayout parent,int orientation,int pad,int bg,int gap){
        Context c=parent.getContext();LinearLayout v=new LinearLayout(c);v.setOrientation(orientation);
        int p=dp(c,pad);v.setPadding(p,p,p,p);v.setGravity(Gravity.CENTER_VERTICAL);
        if(bg!=0)v.setBackground(shape(c,bg,21));
        LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-1,-2);l.topMargin=dp(c,gap);parent.addView(v,l);return v;
    }
    static TextView label(LinearLayout parent,String title,int sp,int color,boolean bold,int gap){
        Context c=parent.getContext();TextView t=new TextView(c);t.setText(title);t.setTextSize(sp);
        t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);t.setLineSpacing(dp(c,2),1);
        if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(-1,-2);l.topMargin=dp(c,gap);parent.addView(t,l);
        return t;
    }
    static TextView button(LinearLayout p,String name,int color,int bg,int gap,View.OnClickListener tap){
        Context c=p.getContext(); Button v=new Button(c,null,android.R.attr.borderlessButtonStyle);
        v.setText(name);v.setTextSize(15);v.setTypeface(Typeface.DEFAULT,Typeface.BOLD);v.setTextColor(color);
        v.setMinWidth(0);v.setGravity(Gravity.CENTER);v.setPadding(dp(c,6),dp(c,10),dp(c,6),dp(c,10));
        v.setMinHeight(dp(c,48));v.setFocusable(true);v.setOnClickListener(tap);
        v.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x24006ac5),shape(c,bg,14),null));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(c,gap);p.addView(v,lp);return v;
    }
    static void flex(View v,int margin){
        LinearLayout.LayoutParams l=new LinearLayout.LayoutParams(0,-2,1);l.leftMargin=dp(v.getContext(),margin);v.setLayoutParams(l);
    }
    static void fit(Activity a,View v,int pad) {
        a.getWindow().setDecorFitsSystemWindows(false);
        v.setOnApplyWindowInsetsListener((w,i)->{
            Insets n=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            int m=dp(a,pad);w.setPadding(n.left+m,n.top+m,n.right+m,n.bottom+m);return i;
        });
    }
    static LinearLayout page(Activity a){
        ScrollView scroll=new ScrollView(a);scroll.setBackgroundColor(BG);fit(a,scroll,0);
        LinearLayout stack=new LinearLayout(a);stack.setOrientation(1);int m=dp(a,18);
        stack.setPadding(m,m,m,m*2);scroll.addView(stack,new ScrollView.LayoutParams(-1,-2));a.setContentView(scroll);return stack;
    }
    static void say(Context c,String t){Toast.makeText(c,t,Toast.LENGTH_SHORT).show();}
    static boolean locked(Context c){return c.getSystemService(KeyguardManager.class).isKeyguardLocked()||!c.getSystemService(PowerManager.class).isInteractive();}
    static Notification.Builder notice(Context c,String id,String title,String body){
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(id,id,NotificationManager.IMPORTANCE_LOW));
        return new Notification.Builder(c,id).setSmallIcon(R.drawable.mark).setContentTitle(title).setContentText(body)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(c,2,new Intent(c,Home.class),PendingIntent.FLAG_IMMUTABLE));
    }
    static void count(Context c,String name){
        SharedPreferences s=prefs(c);String date=LocalDate.now().toString();
        SharedPreferences.Editor e=s.edit();
        boolean same=s.getString("day","").equals(date);
        if(!same)e.putString("day",date).remove("shot").remove("pick").remove("fail");
        e.putInt(name,1+(same?s.getInt(name,0):0)).apply();
    }
    static String stats(Context c){
        SharedPreferences s=prefs(c);
        if(!s.getString("day","").equals(LocalDate.now().toString()))return "今天还没有取图记录";
        return "取图 "+s.getInt("shot",0)+" 次    选图 "+s.getInt("pick",0)+" 次    未完成 "+s.getInt("fail",0)+" 次";
    }
}
