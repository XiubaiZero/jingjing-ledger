package cn.jingjing.ledger;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.time.LocalDate;
import java.util.*;
import static cn.jingjing.ledger.Book.*;
import static cn.jingjing.ledger.Design.*;
import static cn.jingjing.ledger.PieChart.Slice;

final class PieChartView extends View {
    final PieChart chart;
    final java.util.function.Consumer<Slice> onSelection;
    final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    final double[] offset;
    final TextView summary;
    final Flow keys;
    int selected=-1;
    float progress=1;
    ValueAnimator expand,focus;
    float dx,dy;
    PieChartView(Context c,PieChart data,TextView summary,Flow keys,java.util.function.Consumer<Slice> onSelection){
        super(c);this.onSelection=onSelection;chart=data;this.summary=summary;this.keys=keys;
        offset=new double[data.slices.size()];
        setClickable(true);setFocusable(true);
    }
    static void card(Ledger ui,LinearLayout root,LocalDate lo,LocalDate hi){
        LinearLayout panel=section(root,1,14,WHITE,12);
        label(panel,"支出构成",17,INK,true,0);
        LinearLayout tabs=section(panel,0,3,BG,9);
        LinearLayout body=section(panel,1,0,0,0);
        TextView[] buttons=new TextView[2];
        java.util.function.Consumer<Boolean> render=animate->{
            for(int i=0;i<2;i++){
                boolean active=(i==1)==ui.chartByPay;
                buttons[i].setBackground(shape(ui.a,active?WHITE:BG,14));
                buttons[i].setSelected(active);
                buttons[i].setTextColor(active?SEA:SUB);
            }
            body.removeAllViews();
            PieChart data=new PieChart(ui.rows,lo,hi,ui.chartByPay);
            ui.pieRing=null;
            if(data.all.amount==0){
                label(body,"本期暂无已入账支出",14,SUB,false,14);return;
            }
            Flow keys=new Flow(ui.a);
            TextView summary=new TextView(ui.a);
            summary.setTextSize(14);summary.setTextColor(INK);summary.setGravity(Gravity.CENTER);
            summary.setPadding(0,dp(ui.a,6),0,dp(ui.a,4));
            summary.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            PieChartView ring=new PieChartView(ui.a,data,summary,keys,slice->{
                ui.link(slice);
                ui.refreshListOnly(lo,hi);
            });
            ui.pieRing=ring;
            body.addView(ring,new LinearLayout.LayoutParams(-1,dp(ui.a,204)));
            body.addView(keys,new LinearLayout.LayoutParams(-1,-2));
            body.addView(summary,new LinearLayout.LayoutParams(-1,-2));
            for(Slice s:data.legend){
                TextView key=new TextView(ui.a);
                key.setText(s.name+" "+data.percent(s));key.setTextSize(13);key.setGravity(Gravity.CENTER);
                key.setPadding(dp(ui.a,8),0,dp(ui.a,8),0);
                key.setMinHeight(dp(ui.a,48));key.setFocusable(true);
                key.setContentDescription(key.getText()+"，"+s.moneyText()+"，"+s.rows.size()+" 笔"+(s.color==PieChart.OTHER?"，归入其他":""));
                android.graphics.drawable.GradientDrawable dot=shape(ui.a,s.color,3);
                dot.setSize(dp(ui.a,11),dp(ui.a,11));key.setCompoundDrawablePadding(dp(ui.a,5));
                key.setCompoundDrawablesRelativeWithIntrinsicBounds(dot,null,null,null);
                key.setOnClickListener(v->ring.select(s.index));keys.addView(key,new ViewGroup.LayoutParams(-2,-2));
            }
            ring.describe();
            if(animate)ring.reveal();
        };
        for(int i=0;i<2;i++){
            boolean pay=i==1;
            buttons[i]=button(tabs,pay?"平台支出":"分类支出",SEA,BG,0,v->{
                if(ui.chartByPay!=pay){
                    ui.chartByPay=pay;
                    ui.clearSubset();
                    render.accept(false);
                    ui.refreshListOnly(lo,hi);
                }
            });
            flex(buttons[i],0);
        }
        render.accept(true);
    }
    Slice current(){return selected<0?chart.all:chart.slices.get(selected);}
    void describe(){
        Slice s=current();
        String text=s.name+" · "+s.moneyText()+" · "+chart.percent(s)+" · "+s.rows.size()+" 笔";
        summary.setText(text);summary.setVisibility(selected<0?GONE:VISIBLE);
        StringBuilder spoken=new StringBuilder(text);
        for(int i=0;i<keys.getChildCount();i++){
            Slice k=chart.legend.get(i);TextView t=(TextView)keys.getChildAt(i);
            boolean active=k.index==selected;
            t.setSelected(active);t.setTextColor(active?SEA:INK);
            t.setBackground(shape(getContext(),active?LIGHT:WHITE,12));
            if(i<3)spoken.append("，").append(t.getText());
        }
        setContentDescription(spoken+"。通过下方图例选择，再点取消。");
    }
    void reveal(){
        if(!ValueAnimator.areAnimatorsEnabled())return;
        progress=0;expand=ValueAnimator.ofFloat(0,1);expand.setDuration(360);
        expand.addUpdateListener(v->{progress=(float)v.getAnimatedValue();invalidate();});expand.start();
    }
    void select(int index){
        if(index<0&&selected<0)return;
        highlight(PieChart.toggle(selected,index));
        onSelection.accept(selected<0?null:current());
    }
    void clearSelection(){if(selected>=0)highlight(-1);}
    private void highlight(int index){
        if(expand!=null)expand.end();
        if(focus!=null)focus.cancel();
        selected=index;describe();
        double[] before=offset.clone();
        focus=ValueAnimator.ofFloat(0,1);focus.setDuration(ValueAnimator.areAnimatorsEnabled()?200:0);
        focus.addUpdateListener(v->{
            float t=(float)v.getAnimatedValue();
            for(int i=0;i<offset.length;i++)offset[i]=before[i]*(1-t)+(selected==i?dp(getContext(),7)*t:0);
            invalidate();
        });
        focus.start();
    }
    protected void onDetachedFromWindow(){
        if(expand!=null)expand.cancel();
        if(focus!=null)focus.cancel();
        super.onDetachedFromWindow();
    }
    float radius(){return Math.max(0,Math.min(getWidth(),getHeight())/2f-dp(getContext(),10));}
    public boolean onTouchEvent(MotionEvent e){
        if(e.getActionMasked()==MotionEvent.ACTION_UP){
            dx=e.getX()-getWidth()/2f;dy=e.getY()-getHeight()/2f;return performClick();
        }
        return true;
    }
    public boolean performClick(){
        super.performClick();
        float r=radius();select(chart.hit(dx,dy,r*.64,r,offset));dx=dy=0;return true;
    }
    protected void onDraw(Canvas c){
        super.onDraw(c);float r=radius();if(r<=0)return;
        c.translate(getWidth()/2f,getHeight()/2f);
        paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(.36f*r);
        float mid=r*.82f;
        for(Slice s:chart.slices){
            double end=Math.min(progress*360,s.end);
            if(end<=s.start)break;
            c.save();c.translate((float)(offset[s.index]*Math.cos(s.radians())),(float)(offset[s.index]*Math.sin(s.radians())));
            paint.setColor(s.color);paint.setAlpha(selected<0||s.index==selected?255:150);
            if(chart.slices.size()==1&&progress==1)c.drawCircle(0,0,mid,paint);
            else c.drawArc(-mid,-mid,mid,mid,(float)s.start-90,(float)(end-s.start),false,paint);
            c.restore();
        }
        paint.setStyle(Paint.Style.FILL);paint.setTextAlign(Paint.Align.CENTER);
        Slice s=current();
        line(c,s.name,selected<0?-.13f*r:-.25f*r,12,r,false);
        line(c,s.moneyText(),selected<0?.11f*r:0,18,r,true);
        if(selected>=0)line(c,chart.percent(s)+" · "+s.rows.size()+" 笔",.25f*r,12,r,false);
    }
    void line(Canvas c,String text,float y,int sp,float r,boolean bold){
        paint.setTypeface(bold?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
        paint.setTextSize(Math.min((bold?.218f:.16f)*r,sp*getResources().getDisplayMetrics().scaledDensity));
        float width=paint.measureText(text),max=(bold?1.13f:.94f)*r;
        if(width>max)paint.setTextSize(paint.getTextSize()*max/width);
        paint.setColor(bold?0xff171b21:0xff637286);
        c.drawText(text,0,y-(paint.ascent()+paint.descent())/2,paint);
    }

    /** Center each measured row of legend buttons, including after rotation/font changes. */
    static final class Flow extends ViewGroup {
        Flow(Context c){super(c);}
        protected void onMeasure(int w,int h){
            int width=MeasureSpec.getSize(w);
            for(int i=0;i<getChildCount();i++)measureChild(getChildAt(i),w,h);
            setMeasuredDimension(width,arrange(width,false));
        }
        protected void onLayout(boolean changed,int l,int t,int r,int b){arrange(r-l,true);}
        int arrange(int width,boolean place){
            int top=0;
            for(int i=0;i<getChildCount();){
                int j=i,used=0,height=0;
                while(j<getChildCount()){
                    View v=getChildAt(j);
                    if(j>i&&used+v.getMeasuredWidth()>width)break;
                    height=Math.max(height,v.getMeasuredHeight());used+=v.getMeasuredWidth();j++;
                }
                int x=(width-used)/2;
                for(;i<j;i++){
                    View v=getChildAt(i);int next=x+v.getMeasuredWidth();
                    if(place)v.layout(x,top,next,top+height);x=next;
                }
                top+=height;
            }
            return top;
        }
    }
}
