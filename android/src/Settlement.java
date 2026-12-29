package cn.jingjing.ledger;
import android.app.*;
import android.database.Cursor;
import android.net.Uri;
import android.widget.*;
import android.view.WindowManager;
import static cn.jingjing.ledger.Design.*;
import static cn.jingjing.ledger.Book.*;

final class Settlement {
    static Cleanup capture(Ledger l,Row r){
        if(l.scope!=0||l.duplicateOriginal||r.hash.isEmpty()||r.rev!=0||l.aiDraft==null||l.aiDraft.practice||!(l.a instanceof Sheet))return null;
        Sheet s=(Sheet)l.a;
        return s.sourceQuick()&&!s.mistake()&&s.matchesPreview(r.hash)?s.target:null;
    }
    static Cleanup load(Ledger l,Row r){
        try(Cursor q=l.db.getReadableDatabase().rawQuery("SELECT uri,media,stamp,size,tap FROM sources WHERE id=?",new String[]{r.id})){
            if(q.moveToFirst()&&!r.hash.isEmpty())return new Cleanup(new Folder.Item(Uri.parse(q.getString(0)),q.getLong(2),q.getLong(3)),
                r.hash,q.isNull(1)?null:Uri.parse(q.getString(1)),q.getLong(4));
        }catch(Exception ignored){}
        return null;
    }
    static void offer(EntryForm f){
        Home a=(Home)f.a;
        if(f.selectedMode==CleanPolicy.KEEP){label(f.form,"截图保留 · 始终保留",13,SUB,false,6);return;}
        TextView note=label(f.form,"正在核对待结算原图…",13,SUB,false,6);
        LinearLayout slot=section(f.form,0,0,BG,6);
        f.ui.task(()->{
            Cleanup c=load(f.ui,f.r);
            if(c==null)throw new Exception();
            c.checkedImage(a);
            android.graphics.Bitmap b=android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(a.getContentResolver(),c.item.file),
                (dec,info,src)->dec.setTargetSampleSize(Math.max(1,Math.max(info.getSize().getWidth(),info.getSize().getHeight())/240)));
            return new Object[]{c,b};
        },pair->{
            if(!f.box.isShowing()||locked(a)||f.ui.saving)return;
            note.setText("核实并入账后处理原始截图");
            ImageView image=new ImageView(a);image.setImageBitmap((android.graphics.Bitmap)pair[1]);
            slot.addView(image,new LinearLayout.LayoutParams(dp(a,52),dp(a,78)));
            CheckBox cb=new CheckBox(a);cb.setText("入账后申请回收整张原始截图");cb.setTextColor(INK);
            cb.setButtonTintList(android.content.res.ColorStateList.valueOf(SEA));slot.addView(cb);flex(cb,4);
            cb.setChecked(f.selectedMode==CleanPolicy.AUTO);
            f.deferred=(Cleanup)pair[0];f.recycleOriginal=cb;
        },ex->note.setText("保留原图 · 缺少关联或原图核验失败"));
    }
    static void request(Home a,Cleanup c,int mode,int session){
        if(a.recycling!=null||!c.gate.start())return;
        a.ledger.task(()->c.verify(a),req->{
            if(!a.foreground||a.activeSession!=session||locked(a)||a.recycling!=null||mode!=Cleanup.mode(a)||!c.gate.launch()){
                c.record(a,false,"已保留 · 前台或设置变化");return;}
            try{a.recycling=c;a.startIntentSenderForResult(req.getIntentSender(),Cleanup.REQUEST,null,0,0,0);}
            catch(Exception e){a.recycling=null;c.record(a,false,"未能请求回收");}
        },e->c.record(a,false,"已保留 · "+Cleanup.reason(e)));
    }
}
