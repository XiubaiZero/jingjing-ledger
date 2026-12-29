package cn.jingjing.ledger;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import static cn.jingjing.ledger.Book.*;

final class Books extends SQLiteOpenHelper {
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    static volatile long generation;
    private static Books instance;
    static synchronized Books db(Context c){
        if(instance==null)instance=new Books(c.getApplicationContext());return instance;
    }
    private Books(Context c){super(c,"whale_4a.db",null,3);}
    public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE entries(scope INTEGER NOT NULL,id TEXT NOT NULL,rev INTEGER NOT NULL,state INTEGER NOT NULL,kind INTEGER NOT NULL,pay INTEGER NOT NULL,cat INTEGER NOT NULL,fen INTEGER NOT NULL CHECK(fen>0),day INTEGER NOT NULL,clock TEXT NOT NULL,note TEXT NOT NULL,parent TEXT NOT NULL,hash TEXT NOT NULL,PRIMARY KEY(scope,id))");
        db.execSQL("CREATE INDEX by_date ON entries(scope,day DESC)");
        db.execSQL("CREATE TABLE changes(scope INTEGER NOT NULL,id TEXT NOT NULL,rev INTEGER NOT NULL,action TEXT NOT NULL,stamp INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE identity(scope INTEGER PRIMARY KEY,book TEXT NOT NULL)");
        onUpgrade(db,1,3);
        for(int i=0;i<2;i++)db.execSQL("INSERT INTO identity VALUES(?,?)",new Object[]{i,UUID.randomUUID().toString()});
    }
    public void onUpgrade(SQLiteDatabase db,int from,int to){
        if(from<2)migrate(db);
        if(from<3)db.execSQL("CREATE TABLE IF NOT EXISTS balance_anchor(scope INTEGER PRIMARY KEY CHECK(scope=0),anchor_fen INTEGER NOT NULL,anchor_day INTEGER NOT NULL,anchor_day_net_fen INTEGER NOT NULL,updated_at INTEGER NOT NULL)");
    }
    void migrate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE sources(id TEXT PRIMARY KEY,uri TEXT,media TEXT,stamp INTEGER,size INTEGER,tap INTEGER)");
        db.execSQL("CREATE TABLE queue(seq INTEGER PRIMARY KEY AUTOINCREMENT,book TEXT,id TEXT,rev INTEGER,event TEXT UNIQUE,body TEXT)");
        db.execSQL("CREATE TABLE mirror(book TEXT,id TEXT,rev INTEGER,op TEXT,line TEXT,body TEXT,PRIMARY KEY(book,id))");
    }
    ArrayList<Row> list(int scope){
        ArrayList<Row> rows=new ArrayList<>();
        try(Cursor q=getReadableDatabase().rawQuery("SELECT id,rev,state,kind,pay,cat,fen,day,clock,note,parent,hash FROM entries WHERE scope=? ORDER BY day DESC,clock DESC,rowid DESC",new String[]{""+scope})){
            while(q.moveToNext()){
                Row r=new Row();r.id=q.getString(0);r.rev=q.getInt(1);r.state=q.getInt(2);r.type=q.getInt(3);
                r.pay=q.getInt(4);r.cat=q.getInt(5);r.amount=q.getLong(6);r.day=LocalDate.ofEpochDay(q.getLong(7));
                r.time=q.getString(8);r.note=q.getString(9);r.parent=q.getString(10);r.hash=q.getString(11);rows.add(r);
            }
        }
        return rows;
    }
    String bookId(int scope){
        try(Cursor q=getReadableDatabase().rawQuery("SELECT book FROM identity WHERE scope=?",new String[]{""+scope})){
            if(!q.moveToFirst())throw new IllegalStateException();return q.getString(0);
        }
    }
    private void put(SQLiteDatabase db,int scope,Row r,boolean remove,boolean fresh){
        ContentValues v=new ContentValues();
        v.put("scope",scope);v.put("id",r.id);v.put("rev",r.rev);v.put("state",r.state);
        v.put("kind",r.type);v.put("pay",r.pay);v.put("cat",r.cat);v.put("fen",r.amount);
        v.put("day",r.day.toEpochDay());v.put("clock",r.time);v.put("note",r.note);
        v.put("parent",r.parent);v.put("hash",r.hash);
        String where="scope=? AND id=? AND rev=?";
        String[] args={""+scope,r.id,""+(r.rev-1)};
        if(remove)check(db.delete("entries",where,args)==1,"删除未完成");
        else if(fresh)db.insertOrThrow("entries",null,v);
        else check(db.update("entries",v,where,args)==1,"保存未完成");
        db.execSQL("INSERT INTO changes VALUES(?,?,?,?,?)",new Object[]{scope,r.id,r.rev,remove?"delete":STATES[r.state],System.currentTimeMillis()});
    }
    void save(int scope,Row edit,boolean remove,Cleanup source,boolean share){
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try{
            Row updated=changed(list(scope),edit,remove);
            put(db,scope,updated,remove,edit.rev==0);
            if(scope==0){
                if(updated.state!=WAIT||remove)db.delete("sources","id=?",new String[]{edit.id});
                else if(source!=null&&edit.rev==0)
                    db.execSQL("INSERT INTO sources VALUES(?,?,?,?,?,?)",new Object[]{edit.id,source.item.file.toString(),source.media==null?null:source.media.toString(),source.item.time,source.item.bytes,source.tap});
                Sync.enqueue(db,updated,remove,share);
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        generation++;
    }
    BalanceAnchor balance(){
        try(Cursor q=getReadableDatabase().rawQuery("SELECT anchor_fen,anchor_day,anchor_day_net_fen,updated_at FROM balance_anchor WHERE scope=0",null)){
            return q.moveToFirst()?new BalanceAnchor(q.getLong(0),LocalDate.ofEpochDay(q.getLong(1)),q.getLong(2),q.getLong(3)):null;
        }
    }
    private void setBalance(SQLiteDatabase db,BalanceAnchor b){
        if(b==null)db.delete("balance_anchor","scope=0",null);
        else db.execSQL("INSERT OR REPLACE INTO balance_anchor VALUES(0,?,?,?,?)",
            new Object[]{b.fen,b.day.toEpochDay(),b.dayNet,b.updatedAt});
    }
    void calibrate(Long fen){
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try{
            setBalance(db,fen==null?null:BalanceAnchor.snapshot(fen,list(0),today()));
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        generation++;
    }
    void importWechat(WechatImport.Preview preview){
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try{
            ArrayList<Row> current=list(0);
            preview.verify(current);
            current.addAll(preview.rows);
            validate(current);
            for(Row r:preview.rows)put(db,0,r,false,true);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        generation++;
    }
    void restore(Archive.Data data){
        validate(data.rows);
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try{
            if(data.scope==0)check(!Sync.bound(),"请先解绑同步再恢复");
            check(list(data.scope).isEmpty(),"目标账本非空，禁止覆盖");
            if(data.scope==0)setBalance(db,data.balance);
            db.execSQL("UPDATE identity SET book=? WHERE scope=?",new Object[]{data.id,data.scope});
            for(int i=data.rows.size()-1;i>=0;i--)put(db,data.scope,data.rows.get(i),false,true);
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        generation++;
    }
    void clearPractice(){
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        try{
            db.delete("entries","scope=1",null);db.delete("changes","scope=1",null);
            db.execSQL("UPDATE identity SET book=? WHERE scope=1",new Object[]{UUID.randomUUID().toString()});
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        generation++;
    }
    int deleteRange(int scope,LocalDate lo,LocalDate hiExclusive){
        SQLiteDatabase db=getWritableDatabase();db.beginTransaction();
        int count;
        try{
            ArrayList<Row> all=list(scope);
            List<Row> plan=deleteRangePlan(all,lo,hiExclusive);
            // The plan holds the same row objects returned by list(). Validate the survivors once.
            Set<Row> deleting=new HashSet<>(plan);
            ArrayList<Row> proposed=new ArrayList<>();
            for(Row row:all)if(!deleting.contains(row))proposed.add(row);
            validate(proposed);
            for(Row updated:plan){
                updated.rev++;
                put(db,scope,updated,true,false);
                if(scope==0){
                    db.delete("sources","id=?",new String[]{updated.id});
                    Sync.enqueue(db,updated,true,false);
                }
            }
            count=plan.size();
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
        if(count>0)generation++;
        return count;
    }
}
