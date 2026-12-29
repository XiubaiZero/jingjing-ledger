package cn.jingjing.ledger;

import android.app.*;
import android.content.*;
import android.graphics.Typeface;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import static cn.jingjing.ledger.Design.*;
import static cn.jingjing.ledger.Book.*;

final class Ledger extends PieChart.Filters {
    final Activity a;
    final Books db;
    int scope,span=2;
    ScrollView scroll;
    LinearLayout filterBar,listContainer;
    TextView viewButton,platformButton,categoryButton;
    PieChartView pieRing;
    static final String[] VIEWS={"本期明细","全部待确认","全部撤销"};
    LocalDate anchor=today(),lastDay=today();
    BalanceAnchor balance;
    boolean chartByPay;
    long drawn=-1;
    int serial;
    boolean saving,duplicateOriginal;
    ArrayList<Row> rows=new ArrayList<>();
    final BackupUI backup;
    TextView syncInfo;
    Vision.Draft aiDraft;
    String recognitionInfo;
    Runnable retryAi;
    Ledger(Activity host){a=host;db=Books.db(a);backup=new BackupUI(this);}
    boolean alive(){return !a.isDestroyed()&&!a.isFinishing();}
    String name(){return scope==1?"练习账本":"个人账本";}
    void repaint(){if(a instanceof Home)((Home)a).build();}
    void switchTo(int which){scope=which;rows=new ArrayList<>();anchor=today();resetFilters();repaint();}
    void changed(){
        if(a instanceof Sheet){((Sheet)a).endEditor();return;}
        repaint();
    }
    <T> void task(Callable<T> call,Consumer<T> success,Consumer<Exception> failure){
        Books.worker.execute(()->{
            try{
                T result=call.call();
                Meter.ui.post(()->{if(alive())success.accept(result);});
            }catch(Exception e){Meter.ui.post(()->{if(alive())failure.accept(e);});}
        });
    }
    void warn(String title,String body){
        new AlertDialog.Builder(a).setTitle(title).setMessage(body).setPositiveButton("知道了",null).show();
    }
    void ask(String title,String msg,String action,Runnable ok){
        new AlertDialog.Builder(a).setTitle(title).setMessage(msg).setNegativeButton("取消",null)
            .setPositiveButton(action,(d,w)->ok.run()).show();
    }
    void choice(String title,String[] items,java.util.function.IntConsumer pick){
        new AlertDialog.Builder(a).setTitle(title).setItems(items,(d,k)->pick.accept(k)).setNegativeButton("取消",null).show();
    }
    void date(LocalDate d,Consumer<LocalDate> set){
        DatePickerDialog picker=new DatePickerDialog(a,(p,y,m,day)->{
            LocalDate chosen=LocalDate.of(y,m+1,day);
            if(chosen.isAfter(today())){say(a,"不能选择未来日期");return;}set.accept(chosen);
        },d.getYear(),d.getMonthValue()-1,d.getDayOfMonth());
        picker.show();
    }
    void save(Row row,boolean remove,AlertDialog editor){
        save(row,remove,editor,CleanPolicy.KEEP,null,false);
    }
    void save(Row row,boolean remove,AlertDialog editor,int clean,Cleanup deferred,boolean share){
        if(saving)return;
        saving=true;int target=scope;
        Cleanup source=Settlement.capture(this,row);
        int session=a instanceof Home?((Home)a).activeSession:-1;
        task(()->{db.save(target,row,remove,source,share);return true;},x->{
            if(target==0)Sync.kickNow();
            if(!remove&&row.state==LIVE&&clean!=CleanPolicy.KEEP&&deferred!=null&&a instanceof Home)
                Settlement.request((Home)a,deferred,clean,session);
            saving=false;if(editor!=null)editor.dismiss();
            if(aiDraft!=null)Ai.edits(aiDraft.row,row,aiDraft.dateMissing);
            if(!remove&&clean!=CleanPolicy.KEEP&&Cleanup.allowed(this,row)){
                ((Sheet)a).afterCommit(this,row,clean);return;
            }
            String status=remove?"已删除":STATES[row.state];
            if(!remove)Cleanup.kept(this,row);
            say(a,(target==1?"练习账本 · ":"个人账本 · ")+status+(remove?"":"  ¥"+money(row.amount)));
            if(!remove){anchor=row.day;resetFilters();if(row.state==DRAFT||row.state==WAIT)view=1;if(row.state==VOID)view=2;}
            changed();
        },e->{saving=false;warn("未保存",e instanceof IllegalArgumentException?e.getMessage():"本地写入失败，请检查可用空间。原账本未覆盖。");});
    }
    void mock(String hash){
        if(scope!=1){say(a,"模拟结果仅可在练习账本打开");return;}
        String[] items={"微信 · 海湾便利店  ¥18.50","支付宝 · 优惠后实付  ¥25.00","微信 · 兼职收入  ¥100.00",
            "微信 · 等待对方收款  ¥1.00","微信 · 退款到账  ¥5.00","缺少交易日期","普通图片或识别失败"};
        AlertDialog menu=new AlertDialog.Builder(a).setTitle("选择模拟结果 · 仅练习账本")
            .setItems(items,(d,k)->{
                if(k==6){say(a,"模拟未识别到单笔账单，未入账");changed();return;}
                Row row=sample(k);row.hash=hash;
                new EntryForm(this,row,k==5).show();
            }).setNegativeButton("返回",(d,w)->changed()).setOnCancelListener(d->changed()).create();
        menu.show();
    }

    void openFromPicture(boolean simulate,String hash){
        scope=simulate?1:0;int target=scope;duplicateOriginal=false;
        task(()->db.list(target),list->{
            rows=list;
            Row dup=duplicateOf(list,hash);
            if(dup!=null){
                new AlertDialog.Builder(a).setTitle("这张图已有记录")
                    .setMessage(name()+" · "+dup.day+"\n"+dup.title()+" · "+STATES[dup.state]+"\n\n点击「仍记录」将作为独立新账单录入，且不会清理相册原图。")
                    .setNegativeButton("取消",(d,w)->changed())
                    .setPositiveButton("仍记录",(d,w)->{
                        duplicateOriginal=true;
                        if(simulate)mock("");
                        else{Row r=new Row();r.hash="";new EntryForm(this,r,true).show();}
                    })
                    .setOnCancelListener(d->changed()).show();return;
            }
            if(simulate)mock(hash);
            else{Row r=new Row();r.hash=hash;new EntryForm(this,r,true).show();}
        },e->{say(a,"无法读取账本");changed();});
    }
    void clearToday(){
        LocalDate d=today();
        clearRange(d,d.plusDays(1),"今日 "+d,"今日");
    }
    void clearRange(LocalDate lo,LocalDate hiExclusive,String periodLabel,String shortName){
        if(saving||scope!=0)return;
        int count=0,moves=0;
        Report rep=new Report();
        for(Row x:rows)if(x.state==LIVE&&!x.day.isBefore(lo)&&x.day.isBefore(hiExclusive)){
            count++;rep.include(x);
            if(x.type==MOVE)moves++;
        }
        if(count==0){say(a,shortName+"暂无已入账记录");return;}
        final long snapshot=drawn;
        String total="共 "+count+" 笔";
        String risk="此操作将永久删除所选周期内的账单记录，删除后无法恢复（不会进入「全部撤销」，也不会删除手机相册原图）。";
        SpannableStringBuilder msg=new SpannableStringBuilder(total+"已入账记录"+(moves>0?"（含内部划转 "+moves+" 笔）":"")
            +"\n支出 ¥"+money(rep.out)+" · 收入 ¥"+money(rep.in)+" · 到账退款 ¥"+money(rep.refund)+"\n\n");
        msg.append(risk,new android.text.style.ForegroundColorSpan(0xffc62828),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if(balance!=null&&hiExclusive.isAfter(balance.day))msg.append("\n当前推算余额将同步变动。");
        if(Sync.bound())msg.append("\n若已启用同步，大肥鱼服务端对应副本也将被永久删除。");
        danger("永久清除 "+periodLabel+" 全部记账？",msg,"取消","继续删除",()->
            danger("最后确认：无法恢复","确定永久删除 "+periodLabel+" "+total+"账单吗？操作完成后无法找回。","我再想想","确认永久删除",()->{
                if(saving||scope!=0)return;
                saving=true;
                task(()->{
                    // All ledger writes use Books.worker. Reject changes since the displayed summary.
                    check(snapshot==Books.generation,"账本已变更，请核对最新记录后重新确认。");
                    return db.deleteRange(0,lo,hiExclusive);
                },n->{
                    saving=false;Sync.kickNow();
                    say(a,"已永久删除 "+periodLabel+" 共 "+n+" 笔记录");
                    repaint();
                },e->{
                    saving=false;
                    if(snapshot!=Books.generation)repaint();
                    warn("未能清除本期记录",e instanceof IllegalArgumentException?e.getMessage():"本地删除失败，原账本未改动。");
                });
            }));
    }
    void danger(String title,CharSequence msg,String cancel,String action,Runnable confirm){
        AlertDialog dialog=new AlertDialog.Builder(a).setIcon(R.drawable.ic_warn_red).setTitle(title)
            .setMessage(msg).setNegativeButton(cancel,null).setPositiveButton(action,(d,w)->confirm.run()).show();
        Button button=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        button.setTextColor(0xffc62828);button.setTypeface(Typeface.DEFAULT_BOLD);
    }
    void page(LinearLayout parent,boolean full){
        scroll=(ScrollView)parent.getParent();
        drawn=-1;long requested=Books.generation;
        int id=++serial,target=scope;
        LinearLayout root=section(parent,1,0,0,0);
        label(root,"正在读取"+name()+"…",14,SUB,false,16);
        task(()->new Archive.Data(target,db.bookId(target),db.list(target),target==0?db.balance():null),data->{
            if(id!=serial||target!=scope)return;
            rows=new ArrayList<>(data.rows);balance=data.balance;drawn=requested;lastDay=today();root.removeAllViews();
            render(root,full);
        },e->{if(id==serial){root.removeAllViews();button(root,"账本读取失败 · 点击重试",RED,WHITE,10,v->repaint());}});
    }
    void render(LinearLayout root,boolean full){
        boolean practice=scope==1;
        if(practice)label(root,"练习数据独立保存，不计入个人收支，不触发原图清理或同步",13,0xff81541a,true,7);
        LocalDate d=full?anchor:today();int mode=full?span:0;
        LocalDate lo=start(d,mode),hi=shift(lo,mode,1);
        if(full){
            LinearLayout tabs=section(root,0,0,0,10);
            for(int i=0;i<3;i++){
                final int s=i;
                flex(button(tabs,"按"+SPANS[i],span==i?SEA:SUB,span==i?LIGHT:WHITE,0,
                    v->{span=s;limit=20;repaint();}),i==0?0:6);
            }
            LinearLayout nav=section(root,0,0,0,8);
            TextView prev=button(nav,"‹",SEA,WHITE,0,v->{anchor=shift(lo,span,-1);limit=20;repaint();});
            String when=mode==0?d.toString():mode==2?YearMonth.from(d).toString():lo+" 至 "+hi.minusDays(1);
            flex(button(nav,when,INK,WHITE,0,v->date(anchor,x->{anchor=x;limit=20;repaint();})),6);
            TextView next=button(nav,"›",SEA,WHITE,0,v->{anchor=hi;limit=20;repaint();});
            for(TextView arrow:new TextView[]{prev,next})arrow.setLayoutParams(new LinearLayout.LayoutParams(dp(a,48),-2));
            ((LinearLayout.LayoutParams)next.getLayoutParams()).leftMargin=dp(a,6);
            if(hi.isAfter(today())){next.setEnabled(false);next.setAlpha(.4f);}
        }
        Report r=report(rows,d,mode);
        LinearLayout card=section(root,1,18,INK,12);
        label(card,(full?"本期":"今日")+"净流入   /   "+r.count+" 笔    ·    本地统计",13,ICE,true,0);
        label(card,(r.net()<0?"−¥":"¥")+money(Math.abs(r.net())),32,WHITE,true,6);
        LinearLayout summary=section(card,0,0,0,12);
        metric(summary,"支出",money(r.out),false);
        metric(summary,"收入",money(r.in),false);
        if(practice)metric(summary,"到账退款",money(r.refund),false);
        else{
            LocalDate now=today(),asOf=hi.isAfter(now)?now:hi.minusDays(1);
            Long fen=estimateBalanceAt(balance,rows,asOf);
            LinearLayout bottom=section(card,0,0,0,8);
            metric(bottom,"到账退款",money(r.refund),false);
            metric(bottom,asOf.isBefore(now)?"期末余额 ›":"当前余额 ›",fen==null?"未设置 ›":balanceText(fen),true);
        }
        LinearLayout tools=section(root,0,0,0,10);
        flex(button(tools,"＋ 手动记账",WHITE,SEA,0,v->{Row x=new Row();x.day=full?anchor:today();new EntryForm(this,x,false).show();}),0);
        if(practice){
            flex(button(tools,"模拟识别",SEA,LIGHT,0,v->mock("")),8);
        }else if(!full){
            flex(button(tools,"清除今日全部记账",RED,0xffffeee8,0,v->clearToday()),8);
        }else{
            String btnLabel=mode==0?"清除本日全部记账":mode==1?"清除本周全部记账":"清除本月全部记账";
            String periodLabel=mode==0?d.toString():mode==2?YearMonth.from(d).toString():lo+" 至 "+hi.minusDays(1);
            String shortName=mode==0?"本日":mode==1?"本周":"本月";
            flex(button(tools,btnLabel,RED,0xffffeee8,0,v->clearRange(lo,hi,periodLabel,shortName)),8);
        }
        if(full&&!practice)WechatUI.buttonFor(this,root);
        int pending=0;for(Row x:rows)if(x.state==DRAFT||x.state==WAIT)pending++;
        syncInfo=null;if(!full&&scope==0&&Sync.bound())syncInfo=label(root,Sync.summary(),13,SUB,false,6);
        if(!full){
            final int n=pending;
            button(root,"待确认 "+pending+" 笔      ·      查看账本  ›",SEA,WHITE,10,v->{resetFilters();view=n==0?0:1;anchor=today();((Home)a).openBook();});
            LinearLayout recent=section(root,1,15,WHITE,10);
            label(recent,"最近入账",16,INK,true,0);
            int count=0;for(Row x:rows)if(x.state==LIVE){item(recent,x);if(++count==3)break;}
            if(count==0)label(recent,"暂无记录，可手填或切换到练习账本。",14,SUB,false,10);
            return;
        }
        filterBar=section(root,0,0,0,10);
        viewButton=button(filterBar,"",SEA,WHITE,0,v->choice("查看范围",VIEWS,k->{
            view=k;filtersChanged(lo,hi);
        }));
        platformButton=button(filterBar,"",SEA,WHITE,0,v->selectFilter(true,lo,hi));
        categoryButton=button(filterBar,"",SEA,WHITE,0,v->selectFilter(false,lo,hi));
        flex(viewButton,0);flex(platformButton,5);flex(categoryButton,5);
        button(root,"回到今天并清除筛选",SUB,LIGHT,6,v->{
            anchor=today();resetFilters();
            if(!start(anchor,mode).equals(lo)||!lastDay.equals(anchor))repaint();
            else filtersChanged(lo,hi);
        });
        label(root,"统计按北京时间，周一开始。内部划转、待确认及已撤销项目不计。筛选只影响明细。",12,SUB,false,10);
        PieChartView.card(this,root,lo,hi);
        listContainer=section(root,1,14,WHITE,10);
        refreshListOnly(lo,hi);
    }
    void detachPage(){
        scroll=null;filterBar=listContainer=null;viewButton=platformButton=categoryButton=null;pieRing=null;
        if(chartSubset!=null)clearSubset();
    }
    void filtersChanged(LocalDate lo,LocalDate hi){
        clearSubset();
        if(pieRing!=null)pieRing.clearSelection();
        refreshListOnly(lo,hi);
    }
    void refreshListOnly(LocalDate lo,LocalDate hi){
        ScrollView viewport=scroll;
        LinearLayout data=listContainer;
        if(viewport==null||data==null)return;
        int savedY=viewport.getScrollY();
        String selected=category<0?null:categoryNames().get(category);
        viewButton.setText(VIEWS[view]+" ▾");
        platformButton.setText(platform<0?"平台 ▾":PAY[platform]);
        categoryButton.setText(selected==null?"分类 ▾":selected);
        data.removeAllViews();
        if(chartSubset!=null){
            LinearLayout hint=section(data,0,0,0,0);
            flex(label(hint,"已筛选："+chartSubsetLabel+"（共 "+chartSubset.size()+" 笔）",14,SEA,true,0),0);
            TextView show=button(hint,"显示全部",SEA,LIGHT,0,v->filtersChanged(lo,hi));
            show.getLayoutParams().width=ViewGroup.LayoutParams.WRAP_CONTENT;
        }
        int found=0;
        for(Row x:chartSubset!=null?chartSubset:rows){
            if(view==0?(x.state!=LIVE||x.day.isBefore(lo)||!x.day.isBefore(hi)):view==1?(x.state!=DRAFT&&x.state!=WAIT):x.state!=VOID)continue;
            if(platform>=0&&x.pay!=platform||selected!=null&&!x.category().equals(selected))continue;
            if(++found<=limit)item(data,x);
        }
        if(found==0)label(data,"这个范围没有账单",14,SUB,false,0);
        if(found>limit)button(data,"继续查看 · 共 "+found+" 笔",SEA,WHITE,10,v->{limit+=20;refreshListOnly(lo,hi);});
        viewport.post(()->{
            if(viewport!=scroll||data!=listContainer)return;
            int maxScroll=Math.max(0,viewport.getChildAt(0).getHeight()-viewport.getHeight());
            viewport.scrollTo(0,Math.min(savedY,maxScroll));
        });
    }
    String balanceText(long fen){
        return (fen<0?"−¥":"¥")+String.format(Locale.ROOT,"%,.2f",java.math.BigDecimal.valueOf(Math.abs(fen),2));
    }
    void balanceDialog(){
        EditText value=new EditText(a);
        value.setHint("元，可输入 0 或负值");
        value.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL|InputType.TYPE_NUMBER_FLAG_SIGNED);
        String current=balance==null?"请输入当前总余额。":"当前推算余额 "+balanceText(estimateBalance(balance,rows))+"（"+balance.day+" 校准）";
        AlertDialog.Builder builder=new AlertDialog.Builder(a).setTitle(balance==null?"设置当前余额":"校准当前余额")
            .setMessage(current+"\n今天新增或更改的收支将实时调整当前余额；历史日/周/月的期末余额按已录入收支反推，补录历史账单会更新更早时期余额。仅本机保存，不同步至大肥鱼。")
            .setView(value).setPositiveButton("保存",null).setNegativeButton("取消",null);
        if(balance!=null)builder.setNeutralButton("清除余额设置",(d,w)->
            ask("清除余额设置？","保留所有账单。","清除",()->setBalance(null)));
        AlertDialog dialog=builder.show();
        dialog.getButton(-1).setOnClickListener(v->{
            try{long fen=balanceFen(value.getText().toString());dialog.dismiss();setBalance(fen);}
            catch(IllegalArgumentException e){value.setError(e.getMessage());}
        });
    }
    void setBalance(Long fen){
        task(()->{db.calibrate(fen);return true;},x->repaint(),e->warn("余额未更新","本地写入失败，原设置已保留。"));
    }
    void metric(LinearLayout line,String title,String value,boolean interactive){
        LinearLayout box=section(line,1,interactive?8:0,0,0);
        flex(box,scope==0&&line.getChildCount()>1?12:0);
        label(box,title,12,ICE,false,0);
        TextView number=label(box,value,16,WHITE,true,4);
        number.setSingleLine(true);number.setMaxLines(1);
        // Single-line TextViews otherwise measure against an unbounded scrolling width.
        number.setHorizontallyScrolling(false);
        number.setAutoSizeTextTypeUniformWithConfiguration(11,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        if(interactive){
            box.setMinimumHeight(dp(a,48));
            box.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x44ffffff),shape(a,0x22FFFFFF,12),null));
            box.setFocusable(true);box.setOnClickListener(v->balanceDialog());
        }
    }
    ArrayList<String> categoryNames(){
        ArrayList<String> names=new ArrayList<>();for(String[] c:CATS)Collections.addAll(names,c);return names;
    }
    void selectFilter(boolean pay,LocalDate lo,LocalDate hi){
        ArrayList<String> names=pay?new ArrayList<>(Arrays.asList(PAY)):categoryNames();
        names.add(0,"全部");choice(pay?"平台":"分类",names.toArray(new String[0]),i->{if(pay)platform=i-1;else category=i-1;filtersChanged(lo,hi);});
    }
    void item(LinearLayout parent,Row row){
        LinearLayout cell=section(parent,1,10,BG,9);
        LinearLayout line=section(cell,0,0,0,0);
        flex(label(line,row.category(),15,INK,true,0),0);
        String sign=row.type==OUT?"−":row.type==MOVE?"":"+";
        TextView amount=label(line,sign+"¥"+money(row.amount),16,row.type==OUT?INK:TEAL,true,0);
        amount.getLayoutParams().width=ViewGroup.LayoutParams.WRAP_CONTENT;
        label(cell,row.day+" "+row.time+"  ·  "+PAY[row.pay]+"  ·  "+STATES[row.state]+"  ›",12,SUB,false,6);
        if(!row.note.isEmpty())label(cell,row.note,13,SUB,false,4);
        cell.setFocusable(true);cell.setOnClickListener(v->details(row));
    }
    void details(Row row){
        String msg=row.day+" "+row.time+"\n"+PAY[row.pay]+" · "+STATES[row.state]+" · 版本 "+row.rev+"\n编号 "+row.id.substring(0,8);
        if(!row.parent.isEmpty())msg+="\n原单 "+row.parent.substring(0,8);
        if(!row.note.isEmpty())msg+="\n"+row.note;
        AlertDialog.Builder dialog=new AlertDialog.Builder(a).setTitle(row.title()).setMessage(msg+(scope==0?"\n"+Sync.status(row.id):""))
            .setNegativeButton("删除",(d,w)->ask("永久删除此条记录？",name()+" · "+row.title()+"\n不会删除相册原图。","删除",()->save(row,true,null)));
        if(row.state!=VOID)dialog.setPositiveButton(row.state==LIVE?"编辑":"核对",(d,w)->new EntryForm(this,row.copy(),false).show());
        if(row.state==LIVE)dialog.setNeutralButton("撤销入账",(d,w)->ask("撤销这笔账？","保留记录并从统计中排除。","确认撤销",()->{Row x=row.copy();x.state=VOID;save(x,false,null);}));
        if(row.state==VOID)dialog.setPositiveButton("恢复",(d,w)->{
            Row x=row.copy();x.state=LIVE;new EntryForm(this,x,false,true).show();
        });
        dialog.show();
    }
}
