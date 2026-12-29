package cn.jingjing.ledger;
import android.content.Context;
import android.view.*;
import android.graphics.*;
import android.widget.TextView;
import static cn.jingjing.ledger.Design.*;

final class Crop extends View {
    Bitmap image;
    final java.util.ArrayList<Rect> masks=new java.util.ArrayList<>();
    final Rect region=new Rect();
    final RectF viewBox=new RectF(),choice=new RectF();
    final Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private float x0,y0;
    final TextView caption;
    Crop(Context c,Bitmap b,TextView hint){
        super(c);image=b;caption=hint;region.set(0,0,b.getWidth(),b.getHeight());
        setContentDescription("拖动手指选取要放大的区域");
    }
    private void layoutImage(){
        float factor=Math.min(getWidth()/(float)region.width(),getHeight()/(float)region.height());
        float w=region.width()*factor,h=region.height()*factor;
        float x=(getWidth()-w)/2,y=(getHeight()-h)/2;viewBox.set(x,y,x+w,y+h);
    }
    @Override protected void onSizeChanged(int w,int h,int ow,int oh){choice.setEmpty();layoutImage();}
    @Override protected void onDraw(Canvas canvas){
        if(image==null)return;
        brush.setStyle(Paint.Style.FILL);brush.setColor(WHITE);
        canvas.drawBitmap(image,region,viewBox,brush);
        canvas.save();canvas.clipRect(viewBox);canvas.translate(viewBox.left,viewBox.top);
        canvas.scale(viewBox.width()/region.width(),viewBox.height()/region.height());
        canvas.translate(-region.left,-region.top);brush.setColor(Color.BLACK);
        for(Rect rect:masks)canvas.drawRect(rect,brush);
        canvas.restore();
        if(choice.isEmpty())return;
        canvas.save();canvas.clipRect(viewBox);canvas.clipOutRect(choice);canvas.drawColor(0x88092543);canvas.restore();
        brush.setStyle(Paint.Style.STROKE);brush.setStrokeWidth(dp(getContext(),2));brush.setColor(0xff15b1dc);
        canvas.drawRect(choice,brush);
        brush.setStyle(Paint.Style.FILL);
        for(float cx:new float[]{choice.left,choice.centerX(),choice.right})
            for(float cy:new float[]{choice.top,choice.centerY(),choice.bottom})
                if(cx!=choice.centerX()||cy!=choice.centerY())canvas.drawCircle(cx,cy,dp(getContext(),5),brush);
    }
    int handle;
    RectF before=new RectF();
    void cancel(){choice.setEmpty();caption.setText("已取消选区 · 保留裁剪和遮挡");invalidate();}
    float limit(float x,float a,float b){return Math.max(a,Math.min(x,b));}
    @Override public boolean onTouchEvent(MotionEvent e){
        float x=e.getX(),y=e.getY(),pad=dp(getContext(),22);
        if(e.getActionMasked()==MotionEvent.ACTION_DOWN){
            before.set(choice);x0=x;y0=y;handle=0;
            if(choice.isEmpty()){if(!viewBox.contains(x,y))return false;handle=16;}
            else if(x>=choice.left-pad&&x<=choice.right+pad&&y>=choice.top-pad&&y<=choice.bottom+pad){
                float px=Math.min(choice.width()/3,pad),py=Math.min(choice.height()/3,pad);
                if(x<=choice.left+px)handle|=1;else if(x>=choice.right-px)handle|=2;
                if(y<=choice.top+py)handle|=4;else if(y>=choice.bottom-py)handle|=8;
                if(handle==0)handle=32;
            }
            return true;
        }
        if(e.getActionMasked()==MotionEvent.ACTION_CANCEL){choice.set(before);invalidate();return true;}
        if(handle==0||e.getPointerCount()!=1)return true;
        float dx=x-x0,dy=y-y0;
        if(handle==16){
            x=limit(x,viewBox.left,viewBox.right);y=limit(y,viewBox.top,viewBox.bottom);
            choice.set(Math.min(x,x0),Math.min(y,y0),Math.max(x,x0),Math.max(y,y0));
            if(Math.min(choice.width(),choice.height())<dp(getContext(),8)){
                choice.set(viewBox);choice.inset(viewBox.width()*.12f,viewBox.height()*.18f);
            }
        }else if(handle==32){
            choice.set(before);choice.offset(limit(dx,viewBox.left-before.left,viewBox.right-before.right),
                limit(dy,viewBox.top-before.top,viewBox.bottom-before.bottom));
        }else{
            float min=Math.min(dp(getContext(),24),Math.min(before.width(),before.height()));
            if((handle&1)!=0)choice.left=limit(before.left+dx,viewBox.left,before.right-min);
            if((handle&2)!=0)choice.right=limit(before.right+dx,before.left+min,viewBox.right);
            if((handle&4)!=0)choice.top=limit(before.top+dy,viewBox.top,before.bottom-min);
            if((handle&8)!=0)choice.bottom=limit(before.bottom+dy,before.top+min,viewBox.bottom);
        }
        caption.setText("选区 "+Math.round(choice.width()*region.width()/viewBox.width())+" × "+Math.round(choice.height()*region.height()/viewBox.height())+" px · 拖动边角调整");
        invalidate();return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}
    void reset(){
        masks.clear();region.set(0,0,image.getWidth(),image.getHeight());choice.setEmpty();layoutImage();invalidate();
        caption.setText("已还原原图 · 不保存到相册");
    }
    void apply(){apply(false);}
    void apply(boolean hide){
        if(choice.isEmpty()){say(getContext(),"请先在图片上拖动框选");return;}
        float sx=region.width()/viewBox.width(),sy=region.height()/viewBox.height();
        int l=region.left+Math.round((choice.left-viewBox.left)*sx);
        int t=region.top+Math.round((choice.top-viewBox.top)*sy);
        int r=region.left+Math.round((choice.right-viewBox.left)*sx);
        int b=region.top+Math.round((choice.bottom-viewBox.top)*sy);
        if(hide){
            if(r<=l||b<=t){say(getContext(),"遮挡范围太小");return;}
            if(masks.size()>=40){say(getContext(),"最多遮挡 40 处");return;}
            masks.add(new Rect(l,t,r,b));choice.setEmpty();invalidate();
            caption.setText("已遮挡 "+masks.size()+" 处 · 还原会清除所有遮挡");return;
        }
        if(!Logic.validRect(l,t,r,b,image.getWidth(),image.getHeight())){say(getContext(),"选区过小，请重新拖动");return;}
        region.set(l,t,r,b);choice.setEmpty();layoutImage();invalidate();
        caption.setText("已裁剪 "+region.width()+" × "+region.height()+"  ·  可继续框选遮挡");
    }
}
