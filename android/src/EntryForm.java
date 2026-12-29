package cn.jingjing.ledger;

import android.app.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import static cn.jingjing.ledger.Book.*;
import static cn.jingjing.ledger.Design.*;

final class EntryForm {
    final Ledger ui;
    final Activity a;
    final Row r;
    boolean needDate,restoring;
    boolean missingPay,missingType,waiting;
    LinearLayout form;
    TextView type,pay,cat,date,parent,commit;
    CheckBox recycleOriginal,share;
    Cleanup deferred;
    int selectedMode;
    EditText amount,clock,note;
    AlertDialog box;
    EntryForm(Ledger owner,Row edit,boolean missingDate){
        this(owner,edit,missingDate,false);
    }
    EntryForm(Ledger owner,Row edit,boolean missingDate,boolean restoring){
        ui=owner;a=ui.a;r=edit;needDate=missingDate;this.restoring=restoring;
    }
    EditText field(String hint,String value,int input,int size){
        EditText t=new EditText(a);t.setHint(hint);t.setSingleLine(true);t.setInputType(input);
        t.setFilters(new InputFilter[]{new InputFilter.LengthFilter(size)});
        t.setText(value);t.setTextColor(INK);t.setTextSize(16);form.addView(t,new LinearLayout.LayoutParams(-1,-2));return t;
    }
    TextView action(View.OnClickListener fn){return button(form,"",SEA,LIGHT,7,fn);}
    void show(){
        ScrollView scroll=new ScrollView(a);form=new LinearLayout(a);form.setOrientation(1);
        int p=dp(a,18);form.setPadding(p,0,p,p);scroll.addView(form);
        if(ui.aiDraft!=null){
            missingPay=ui.aiDraft.payMissing;missingType=ui.aiDraft.typeMissing;waiting=r.state==WAIT;
            label(form,ui.aiDraft.status,14,waiting?RED:TEAL,true,8);
            label(form,"DeepSeek · "+ui.recognitionInfo,12,SUB,false,4);
        }else label(form,ui.scope==1?"仅保存练习数据，金额来自预设示例或手填。":r.rev>0?"请核对账单信息后保存":Sync.enabled()?"手动填写 · 可按笔关闭同步":"离线手填 · 不读取图片文字",13,SUB,false,8);
        if(r.state==WAIT)label(form,"待收款不计入统计。请在确认到账后再入账。",14,RED,true,8);
        selectedMode=Cleanup.mode(a);
        recycleOriginal=Cleanup.option(ui,r,form);
        if(a instanceof Home&&ui.scope==0&&r.state==WAIT&&r.rev>0)Settlement.offer(this);
        if(ui.scope==0&&!waiting&&Sync.enabled())share=Sync.option(ui,r,form,restoring);
        label(form,"金额（元）",13,SUB,true,10);
        amount=field("人民币金额（元）",r.amount==0?"":money(r.amount),InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL,12);
        amount.setTextSize(26);
        type=action(v->ui.choice("交易类型",TYPES,i->{missingType=false;if(i!=r.type){r.type=i;r.cat=0;r.parent="";}paint();}));
        pay=action(v->ui.choice("支付平台",PAY,i->{missingPay=false;r.pay=i;paint();}));
        cat=action(v->ui.choice("分类",CATS[r.type],i->{r.cat=i;paint();}));
        parent=action(v->selectParent());
        date=action(v->ui.date(r.day,d->{r.day=d;needDate=false;paint();}));
        if(needDate){
            LinearLayout line=section(form,0,0,0,6);
            flex(button(line,"今天",SEA,BG,0,v->{r.day=today();needDate=false;paint();}),0);
            flex(button(line,"昨天",SEA,BG,0,v->{r.day=today().minusDays(1);needDate=false;paint();}),6);
        }
        clock=field("时间 HH:mm 或 1830（选填）",r.time,InputType.TYPE_CLASS_DATETIME|InputType.TYPE_DATETIME_VARIATION_TIME,5);
        note=field("商户或备注（选填，限 100 字）",r.note,InputType.TYPE_CLASS_TEXT,100);
        commit=button(form,r.state==WAIT?"已核实结算，确认入账":"确认记账",WHITE,SEA,14,v->submit(LIVE));
        if(r.state==LIVE&&r.rev>0&&!restoring){
            button(form,"撤销入账",RED,BG,7,v->ui.ask("撤销这笔账？","保留原记录并从统计中排除。","确认撤销",()->{
                for(Row original:ui.rows)if(original.id.equals(r.id)){
                    Row copy=original.copy();copy.state=VOID;ui.save(copy,false,box);break;
                }
            }));
        }
        if(waiting)commit.setVisibility(View.GONE);
        if(!waiting&&(r.rev==0||r.state==WAIT||r.state==DRAFT)){
            button(form,"保存草稿",SEA,BG,7,v->submit(DRAFT));
            button(form,"标为待结算",SEA,BG,7,v->submit(WAIT));
        }
        if(waiting)button(form,"保存为待结算",WHITE,SEA,10,v->submit(WAIT));
        if(ui.retryAi!=null)button(form,"返回预览 · 可重新识别",SEA,BG,8,v->{if(!ui.saving){box.dismiss();ui.retryAi.run();}});
        box=new AlertDialog.Builder(a).setTitle(ui.name()+" · "+(ui.aiDraft!=null?"AI 核对":r.rev>0?"编辑记录":"记一笔"))
            .setView(scroll).setNegativeButton("取消",(d,w)->ui.changed()).setOnCancelListener(d->ui.changed()).create();
        if(ui.aiDraft!=null||r.state==WAIT)box.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        paint();box.show();
        box.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }
    void paint(){
        type.setText(missingType?"请确认收支方向":"类型     "+TYPES[r.type]+"  ▾");pay.setText(missingPay?"请确认支付平台":"平台     "+PAY[r.pay]+"  ▾");
        cat.setText("分类     "+r.category()+"  ▾");date.setText(needDate?"请确认交易日期":"日期     "+r.day);
        parent.setVisibility(r.type==REFUND?View.VISIBLE:View.GONE);
        parent.setText(r.parent.isEmpty()?"关联原支出  ▾":"原支出   "+r.parent.substring(0,8)+"  ▾");
    }
    void selectParent(){
        List<Row> entries=new ArrayList<>();List<String> labels=new ArrayList<>();
        for(Row x:ui.rows)if(x.type==OUT&&x.state==LIVE&&!x.id.equals(r.id)){
            entries.add(x);labels.add(x.day+"  ¥"+money(x.amount)+" · "+PAY[x.pay]+"\n"+x.category()+" "+x.note+" · "+x.id.substring(0,8));
        }
        if(entries.isEmpty()){ui.warn("暂无可关联支出","请先录入原支出，当前退款可以先存为草稿。");return;}
        ui.choice("选择原支出",labels.toArray(new String[0]),i->{Row x=entries.get(i);r.parent=x.id;r.pay=x.pay;paint();});
    }
    void submit(int state){
        if(ui.saving)return;
        try{
            check(!needDate,"请先选择交易日期");
            check(!missingPay&&!missingType,"请确认交易类型和支付平台");
            check(!waiting||state==WAIT,"待结算交易请在到账后核实");
            r.amount=fen(amount.getText().toString());r.time=clock.getText().toString().trim();r.note=note.getText().toString().trim();
            if(r.time.matches("[0-9]{4}"))r.time=r.time.substring(0,2)+":"+r.time.substring(2);
            Row next=r.copy();next.state=state;
            Row checkRow=next.copy();checkRow.rev++;checkRow.validate(today());
            if(state==LIVE&&next.type==REFUND)check(!next.parent.isEmpty(),"请先关联已入账的原支出");
            int clean=CleanPolicy.selected(selectedMode,recycleOriginal!=null&&recycleOriginal.isChecked(),state==LIVE)?selectedMode:CleanPolicy.KEEP;
            boolean syncing=share!=null&&share.isChecked();
            Runnable write=()->ui.save(next,false,box,clean,deferred,syncing);
            if(syncing&&state==LIVE&&next.type==REFUND&&!Sync.tracked(next.parent)){
                ui.ask("原支出未同步","本笔退款将保留在手机。同步原支出后可按日期补传。","仅本机保存",()->ui.save(next,false,box,clean,deferred,false));return;
            }
            if(share!=null&&!syncing&&r.state==LIVE&&Sync.tracked(r.id)){
                ui.ask("改为仅本机？","入账后将请求清理已同步副本。","确认",write);return;
            }
            if(state==LIVE&&similar(ui.rows,next)){
                ui.ask("已有同日同额记录",next.title()+"\n请确认这是另一笔独立交易。","仍然记账",write);
            }else write.run();
        }catch(IllegalArgumentException ex){ui.warn("请核对账单",ex.getMessage());}
    }
}
