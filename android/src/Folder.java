package cn.jingjing.ledger;

import android.content.*;
import android.app.Activity;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;
import static android.provider.DocumentsContract.Document.*;
import java.util.*;
import static cn.jingjing.ledger.Design.*;

final class Folder {
    static final int REQUEST=41;
    static final String KEY="screensTree";
    static final int READ=Intent.FLAG_GRANT_READ_URI_PERMISSION;
    static Uri stored(Context c){
        String uri=prefs(c).getString(KEY,null);
        return uri==null?null:Uri.parse(uri);
    }
    static boolean granted(Context c,Uri tree){
        if(tree==null)return false;
        for(UriPermission grant:c.getContentResolver().getPersistedUriPermissions()){
            if(grant.isReadPermission() && tree.equals(grant.getUri()))return true;
        }
        return false;
    }
    static void ask(Activity a){
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .putExtra(Intent.EXTRA_LOCAL_ONLY,true)
            .addFlags(READ|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION|Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        Uri previous=stored(a);
        if(previous!=null)intent.putExtra(DocumentsContract.EXTRA_INITIAL_URI,
            DocumentsContract.buildDocumentUriUsingTree(previous,DocumentsContract.getTreeDocumentId(previous)));
        try{a.startActivityForResult(intent,REQUEST);}
        catch(RuntimeException ex){say(a,"系统未提供目录选择器，可使用手动选图");}
    }
    private static String label(Context c,Uri tree){
        String id=DocumentsContract.getTreeDocumentId(tree);
        if(id.endsWith(":"))return "";
        int slash=Math.max(id.lastIndexOf('/'),id.lastIndexOf(':'));
        String last=id.substring(slash+1);
        if(Logic.folder(last))return last;
        Uri root=DocumentsContract.buildDocumentUriUsingTree(tree,id);
        try(Cursor cur=c.getContentResolver().query(root,new String[]{COLUMN_DISPLAY_NAME},null,null,null)){
            if(cur!=null && cur.moveToFirst() && Logic.folder(cur.getString(0)))return cur.getString(0);
        }
        return "";
    }
    static String bind(Activity a,Intent result){
        Uri tree=result.getData();
        if(tree==null||!"content".equals(tree.getScheme())||!DocumentsContract.isTreeUri(tree))return "请选择本机截图文件夹";
        ContentResolver resolver=a.getContentResolver();
        Uri old=stored(a);
        try{
            String name=label(a,tree);
            if(name.isEmpty())return "请选择最内层的 Screenshots 或截屏文件夹，不要选整个 DCIM 或 Pictures";
            resolver.takePersistableUriPermission(tree,READ);
            if(!granted(a,tree))throw new SecurityException();
            if(old!=null&&!old.equals(tree))release(a,old);
            prefs(a).edit().putString(KEY,tree.toString()).putString("treeName",name).apply();
            return null;
        }catch(RuntimeException ex){return "无法保留目录读取授权，请重新选择本机截图文件夹，或手动选图";}
    }
    private static void release(Context c,Uri tree){
        if(tree!=null && granted(c,tree))c.getContentResolver().releasePersistableUriPermission(tree,READ);
    }
    static void unbind(Activity a){
        try{
            release(a,stored(a));prefs(a).edit().remove(KEY).remove("treeName").apply();
            say(a,"已取消目录授权，不影响原图");
        }catch(RuntimeException ex){say(a,"系统未能撤销授权，请在应用设置中检查");}
    }
    static final class Item {
        final Uri file;
        final long time;
        final long bytes;
        Item(Uri f,long t,long size){file=f;time=t;bytes=size;}
    }
    static final class Result {
        final ArrayList<Item> items=new ArrayList<>();
        int missing,other,screens;
        long latest;
        String detail(long tap){
            if(other>0)return "发现近期图片，但文件名不符合常见截图格式，可手动选图。";
            if(missing>0&&screens==0)return "文件时间不可用，无法核对 15 秒范围。请手动选图。";
            if(latest>0 && latest<tap)return "最近的截图已超过 15 秒。请重新三指截图后再点磁贴。";
            if(latest>tap)return "文件时间晚于本次点击。请等截图保存完成后重新点磁贴。";
            return "未找到匹配的截图。请检查文件夹与系统截图保存位置是否一致。";
        }
    }
    static Result query(Context c,Uri tree,long tap,CancellationSignal signal){
        Result result=new Result();
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
        String[] cols={COLUMN_DOCUMENT_ID,COLUMN_DISPLAY_NAME,COLUMN_LAST_MODIFIED,COLUMN_MIME_TYPE,COLUMN_SIZE};
        try(Cursor cur=c.getContentResolver().query(children,cols,null,null,null,signal)){
            if(cur==null)throw new IllegalStateException();
            int id=cur.getColumnIndexOrThrow(cols[0]),name=cur.getColumnIndexOrThrow(cols[1]);
            int time=cur.getColumnIndexOrThrow(cols[2]),mime=cur.getColumnIndexOrThrow(cols[3]);
            int size=cur.getColumnIndex(cols[4]);
            while(cur.moveToNext()){
                signal.throwIfCanceled();
                if(cur.isNull(id))continue;
                long ms=cur.isNull(time)?0:cur.getLong(time);
                long bytes=size<0||cur.isNull(size)?-1:cur.getLong(size);
                String filename=cur.getString(name),type=cur.getString(mime);
                if(Logic.matches(tap,ms,filename,type,bytes)){
                    result.items.add(new Item(DocumentsContract.buildDocumentUriUsingTree(tree,cur.getString(id)),ms,bytes));
                }else if(Logic.recent(tap,ms)&&type!=null&&type.startsWith("image/"))result.other++;
                if(ms<=0){result.missing++;continue;}
                if(ms>result.latest && Logic.image(filename,type,bytes)){
                    result.latest=ms;result.screens++;
                }
            }
        }
        result.items.sort((a,b)->Long.compare(b.time,a.time));
        return result;
    }
    static boolean unchanged(Context c,Item item,long tap,CancellationSignal signal){
        try(Cursor r=c.getContentResolver().query(item.file,new String[]{COLUMN_LAST_MODIFIED,COLUMN_DISPLAY_NAME,COLUMN_MIME_TYPE,COLUMN_SIZE},null,null,null,signal)){
            return r!=null && r.moveToFirst() && r.getLong(0)==item.time
                && Logic.matches(tap,item.time,r.getString(1),r.getString(2),r.isNull(3)?-1:r.getLong(3));
        }
    }
}
