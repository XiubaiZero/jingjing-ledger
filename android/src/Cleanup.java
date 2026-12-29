package cn.jingjing.ledger;
import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.provider.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import static android.provider.DocumentsContract.Document.*;
import static cn.jingjing.ledger.Design.*;

final class Cleanup {
    static final int REQUEST=605;
    static final String[] modes={"始终保留","每次询问","自动申请移入回收站"};
    static int mode(Context a){
        int m=prefs(a).getInt("trashMode",CleanPolicy.ASK);
        return m>=0&&m<modes.length?m:CleanPolicy.KEEP;
    }
    static void settings(Home a,LinearLayout parent){
        LinearLayout p=section(parent,1,17,WHITE,12);
        label(p,"入账后截图管理",18,INK,true,0);
        label(p,"磁贴或悬浮球取图 → AI 识别 → 个人账本核对。清理选项在金额上方。练习、手填、待结算和草稿均保留原图。系统可能再次确认。",13,SUB,false,8);
        button(p,modes[mode(a)]+"  ▾",SEA,LIGHT,8,v->a.ledger.choice("原始截图处理",modes,i->{
            Runnable apply=()->{prefs(a).edit().putInt("trashMode",i).apply();a.build();};
            if(i==CleanPolicy.AUTO)a.ledger.ask("自动发起系统回收申请？","记账页将默认勾选清理整张原图，可按笔取消。回收站中的图片可能被系统定期清除。","启用",apply);
            else apply.run();
        }));
        a.trashSummary=label(p,"",13,SUB,false,9);
        refresh(a);
    }
    static void refresh(Home a){
        if(a.trashSummary==null)return;
        String text="已移入回收站 "+prefs(a).getInt("trashed",0)+" 张 · 原图 "+
            String.format(Locale.ROOT,"%.2f MiB",prefs(a).getLong("trashBytes",0)/1048576.0)+
            "\n"+prefs(a).getString("trashLast","尚无清理记录")+"。回收站仍可能占用空间。";
        if(!text.contentEquals(a.trashSummary.getText()))a.trashSummary.setText(text);
    }
    static boolean allowed(Ledger l,Book.Row r){
        if(!(l.a instanceof Sheet)||l.duplicateOriginal)return false;
        Sheet s=(Sheet)l.a;
        return CleanPolicy.eligible(l.scope,l.aiDraft!=null,l.aiDraft==null||l.aiDraft.practice,
            l.aiDraft==null||l.aiDraft.row.state==Book.WAIT,s.sourceQuick(),s.matchesPreview(r.hash),s.mistake(),r.rev==0);
    }
    static CheckBox option(Ledger l,Book.Row row,LinearLayout form){
        if(!(l.a instanceof Sheet)||row.rev!=0)return null;
        Sheet s=(Sheet)l.a;
        String why=blockingReason(l,row);
        if(why!=null){
            label(form,"截图保留 · "+why,14,SUB,true,8);return null;
        }
        label(form,"入账后截图管理 · "+modes[mode(s)],14,SEA,true,8);
        LinearLayout line=section(form,0,8,BG,10);
        ImageView thumb=new ImageView(s);thumb.setImageBitmap(s.originalBitmap());
        thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
        line.addView(thumb,new LinearLayout.LayoutParams(dp(s,52),dp(s,78)));
        CheckBox c=new CheckBox(s);c.setText("入账后申请回收整张原始截图");
        c.setButtonTintList(android.content.res.ColorStateList.valueOf(SEA));
        c.setMinHeight(dp(s,48));c.setTextSize(15);
        c.setTextColor(INK);c.setChecked(mode(l.a)==CleanPolicy.AUTO);line.addView(c);flex(c,4);
        thumb.setOnClickListener(v->c.toggle());
        label(form,(s.target.media==null?"相册尚未定位，入账后再核验。":"")+"包含裁剪和遮挡前的内容。草稿与待结算保留原图。",12,SUB,false,4);
        return c;
    }
    static String blockingReason(Ledger l,Book.Row row){
        Sheet s=(Sheet)l.a;
        if(l.duplicateOriginal)return "重复截图二次记录不清理原图";
        if(l.scope!=0||(l.aiDraft!=null&&l.aiDraft.practice))return "模拟识别和练习账本不清理图片";
        if(l.aiDraft==null)return "手动记账不清理图片";
        if(l.aiDraft.row.state==Book.WAIT)return "待结算交易不清理图片";
        if(mode(s)==CleanPolicy.KEEP)return "当前设置为始终保留";
        if(!s.sourceQuick())return "仅磁贴或悬浮球查找的截图可清理";
        if(s.mistake())return "本图已标记误触";
        if(!allowed(l,row))return "无法核验原图大小或指纹，请重新取图";
        return null;
    }
    static void kept(Ledger l,Book.Row row){
        if(!(l.a instanceof Sheet)||row.rev!=0||l.scope!=0||l.aiDraft==null)return;
        String why=blockingReason(l,row);
        if(row.state!=Book.LIVE)why="草稿或待结算";
        if(why==null)why="本笔未勾选清理";
        prefs(l.a).edit().putString("trashLast",Meter.time()+" · 已保留 · "+why).apply();
    }
    final Folder.Item item;
    final String hash;
    final Uri media;
    final long tap;
    final CleanPolicy gate=new CleanPolicy();
    Cleanup(Folder.Item item,String hash,Uri media,long tap){
        this.item=item;this.hash=hash;this.media=media;this.tap=tap;
    }
    static String digest(Context a,Uri uri)throws Exception{
        try(InputStream in=a.getContentResolver().openInputStream(uri)){
            return in==null?"":Logic.fingerprint(in,()->Thread.currentThread().isInterrupted());
        }
    }
    static Uri map(Context a,Uri file){
        try{
            Uri m=MediaStore.getMediaUri(a,file);
            if(m==null||!"content".equals(m.getScheme())||!MediaStore.AUTHORITY.equals(m.getAuthority())
                    ||m.getEncodedQuery()!=null||m.getEncodedFragment()!=null)return null;
            String volume=MediaStore.getVolumeName(m);
            long id=ContentUris.parseId(m);
            String expected=CleanPolicy.imagePath(m.getEncodedPath(),volume,id);
            if(expected==null)return null;
            Uri image=ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(volume),id);
            return expected.equals(image.getEncodedPath())?image:null;
        }catch(RuntimeException ex){return null;}
    }
    static Cleanup capture(Sheet a,Folder.Item item,long tap){
        if(item==null||item.bytes>32L*1024*1024)return null;
        try{
            if(item.bytes<=0){
                try(Cursor q=a.getContentResolver().query(item.file,new String[]{COLUMN_SIZE},null,null,null)){
                    if(q==null||!q.moveToFirst()||q.getLong(0)<=0||q.getLong(0)>32L*1024*1024)return null;
                    item=new Folder.Item(item.file,item.time,q.getLong(0));
                }
            }
            return new Cleanup(item,digest(a,item.file),map(a,item.file),tap);
        }
        catch(Exception e){return null;}
    }
    static final class Failure extends Exception {
        Failure(String reason){super(reason);}
    }
    static String reason(Exception error){
        if(error instanceof Failure)return error.getMessage();
        if(error instanceof SecurityException)return "系统拒绝访问，请检查截图目录授权";
        if(error instanceof FileNotFoundException)return "原图已移动或不存在";
        return "无法读取原图或相册信息";
    }
    Uri checkedImage(Context a)throws Exception{
        Uri tree=Folder.stored(a);
        if(!Folder.granted(a,tree)||!DocumentsContract.buildDocumentUriUsingTree(tree,
            DocumentsContract.getDocumentId(item.file)).equals(item.file))throw new Failure("截图目录或授权变化");
        if(!Folder.unchanged(a,item,tap,null))throw new Failure("原图时间或文件信息变化");
        Uri first=map(a,item.file);
        if(first==null)throw new Failure("系统无法将此截图映射到本机相册");
        if(media!=null&&!media.equals(first))throw new Failure("相册记录已变化");
        String id=DocumentsContract.getDocumentId(item.file);
        String check=digest(a,item.file);
        try(Cursor q=a.getContentResolver().query(item.file,new String[]{COLUMN_DOCUMENT_ID,COLUMN_SIZE,COLUMN_LAST_MODIFIED,COLUMN_MIME_TYPE},null,null,null)){
            if(q==null||q.getCount()!=1||!q.moveToFirst()||
                q.isNull(3)||!q.getString(3).startsWith("image/")||
                !CleanPolicy.matches(id,q.getString(0),item.bytes,q.getLong(1),item.time,q.getLong(2),hash,check))
                throw new Failure("原图标识、类型、大小或指纹不符");
        }
        Uri last=map(a,item.file);
        if(!CleanPolicy.sameMedia(media==null?null:media.toString(),first.toString(),last==null?null:last.toString()))
            throw new Failure("相册记录不稳定，无法确认同一张图");
        return first;
    }
    PendingIntent verify(Context a)throws Exception{
        Uri image=checkedImage(a);
        try{return MediaStore.createTrashRequest(a.getContentResolver(),Collections.singletonList(image),true);}
        catch(SecurityException e){throw new Failure("系统未允许申请回收该图片");}
        catch(RuntimeException e){throw new Failure("系统不支持此图片的回收请求");}
    }
    void record(Context a,boolean ok,String text){
        SharedPreferences p=prefs(a);
        SharedPreferences.Editor e=p.edit().putString("trashLast",Meter.time()+" · "+text);
        if(ok)e.putInt("trashed",p.getInt("trashed",0)+1).putLong("trashBytes",p.getLong("trashBytes",0)+item.bytes);
        e.apply();say(a,"已入账 · "+text);
    }
}
