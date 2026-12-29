package cn.jingjing.ledger;
import android.app.*;
import android.content.*;
import android.net.Uri;
import android.text.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import static cn.jingjing.ledger.Book.*;
import static cn.jingjing.ledger.Design.*;

final class BackupUI {
    final Ledger ui;
    final Activity a;
    static final int IMPORT=420;
    boolean busy;
    BackupUI(Ledger u){ui=u;a=u.a;}
    void settings(LinearLayout base){
        LinearLayout card=section(base,1,17,WHITE,12);
        label(card,"离线账本与备份",18,INK,true,0);
        label(card,"个人和练习账本分开备份。文件含账单和备注，不含原图。卸载会丢失本机账本。新备份使用 4 位数字，首次导出请另存恢复码。",13,SUB,false,8);
        button(card,"导出加密备份",WHITE,SEA,10,v->ui.choice("选择要导出的账本",new String[]{"个人账本","练习账本"},this::begin));
        button(card,"查看或恢复备份",SEA,LIGHT,8,v->pick(IMPORT));
        button(card,"清空练习账本",RED,BG,9,v->ui.ask("仅清空练习账本？","此操作不可撤销，个人账本和相册不受影响。","清空练习数据",()->{
            if(busy||ui.saving)return;
            ui.task(()->{ui.db.clearPractice();return true;},x->say(a,"已清空练习账本"),e->say(a,"清空失败"));
        }));
    }
    private ExportPlan pending;
    private SharedPreferences pref(){return a.getSharedPreferences("backup_keys",0);}
    void begin(int scope){
        if(busy||ui.saving){say(a,"正在处理，请稍候");return;}
        prompt(scope,null,false);
    }
    void pick(int code){
        if(busy)return;
        boolean read=code==IMPORT;
        if(!read&&(pending==null||pending.scope!=code-IMPORT-1))return;
        Intent i=new Intent(read?Intent.ACTION_OPEN_DOCUMENT:Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(read?"*/*":"application/octet-stream")
            .putExtra(Intent.EXTRA_LOCAL_ONLY,true);
        if(!read)i.putExtra(Intent.EXTRA_TITLE,"Whale-"+(code==IMPORT+1?"personal":"practice")+"-"+today()+".jjbk");
        busy=true;
        try{a.startActivityForResult(i,code);}
        catch(RuntimeException e){reset();say(a,"无法打开本机文件选择器");}
    }
    void reset(){
        if(pending!=null)pending.discard();
        pending=null;busy=false;
    }
    private EditText input(LinearLayout panel,String hint,boolean pin){
        EditText p=new EditText(a);p.setHint(hint);p.setTextSize(pin?19:15);p.setSingleLine(true);
        p.setInputType(pin?InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD:
            InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if(pin){
            p.setLetterSpacing(.12f);
            p.setFilters(new InputFilter[]{(s,start,end,d,left,right)->{
                if(d.length()-(right-left)+end-start>4)return d.subSequence(left,right);
                for(int i=start;i<end;i++)if(s.charAt(i)<'0'||s.charAt(i)>'9')return d.subSequence(left,right);
                return null;
            }});
        }
        p.setSaveEnabled(false);p.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO);
        panel.addView(p);return p;
    }
    void prompt(int scope,byte[] file,boolean legacy){
        boolean read=file!=null;
        LinearLayout panel=new LinearLayout(a);panel.setOrientation(1);int pad=dp(a,18);panel.setPadding(pad,0,pad,pad);
        ScrollView scroll=new ScrollView(a);scroll.addView(panel);
        label(panel,legacy?"旧版文件请使用导出时设置的原密码。":read?"输入这份备份的 4 位数字。":
            (scope==0?"个人账本":"练习账本")+" · 设置 4 位数字，确认后再选择保存位置。",14,SUB,false,12);
        EditText first=input(panel,legacy?"原备份密码":"4 位数字",!legacy);
        EditText second=read?null:input(panel,"再次输入 4 位数字",true);
        boolean local=BackupSecret.exists(a);
        boolean needRecovery=read&&!legacy;
        CheckBox other=new CheckBox(a);
        EditText recovery=null;
        if(needRecovery){
            other.setText("换机或重装，使用原设备恢复码");
            other.setChecked(!local);other.setEnabled(local);panel.addView(other);
            recovery=input(panel,"恢复码（可包含连字符）",false);
            label(panel,local?"原设备备份只需输入 4 位数字。":"验证成功后会在本机安全保存恢复码，之后只需输入 4 位数字。",13,SUB,false,5);
        }else if(!read){
            label(panel,"同一安装共用一份恢复码。换机、重装或清除数据后需凭恢复码和这份备份的 4 位数字打开。",13,SUB,false,8);
        }
        EditText code=recovery;
        if(code!=null){
            code.setVisibility(local?8:0);
            other.setOnCheckedChangeListener((b,yes)->code.setVisibility(yes?0:8));
        }
        AlertDialog dialog=new AlertDialog.Builder(a).setTitle(read?"验证并预览备份":"设置备份密码").setView(scroll)
            .setNegativeButton("取消",null).setPositiveButton(read?"验证":"下一步",null).create();
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setOnDismissListener(d->{first.setText("");if(second!=null)second.setText("");if(code!=null)code.setText("");});
        dialog.show();
        dialog.getButton(-1).setOnClickListener(v->{
            if(busy)return;
            if(legacy?first.length()==0:!ExportPlan.pin(first.getText())){
                first.setError(legacy?"请输入原密码":"请输入 4 位数字");return;}
            if(!read&&!ExportPlan.match(first.getText(),second.getText())){second.setError("两次输入不一致");return;}
            String manual=needRecovery&&other.isChecked()?code.getText().toString().replaceAll("\\s",""):null;
            if(manual!=null&&!manual.replace("-","").replace(" ","").matches("[a-fA-F0-9]{32}")){
                code.setError("请核对原设备的 8 组恢复码");return;
            }
            char[] key=new char[first.length()];first.getText().getChars(0,key.length,key,0);dialog.dismiss();
            busy=true;say(a,read?"正在验证…":"正在加密，尚未创建文档");
            if(read)verify(file,key,manual,legacy);
            else prepare(scope,key);
        });
    }
    void prepare(int scope,char[] pin){
        ui.task(()->{
            try{
                String secret=BackupSecret.get(a,true);
                Archive.Data data=new Archive.Data(scope,ui.db.bookId(scope),ui.db.list(scope),scope==0?ui.db.balance():null);
                return new ExportPlan(scope,summary(data),Archive.sealPin(data,pin,secret));
            }finally{Arrays.fill(pin,'\0');}
        },plan->{
            pending=plan;busy=false;
            if(pref().getBoolean("noted",false))pick(IMPORT+1+scope);
            else showRecovery(true);
        },e->{reset();ui.warn("备份准备失败","没有创建文档。请检查本机安全存储和账本数据。");});
    }
    void showRecovery(boolean exporting){
        if(busy)return;
        busy=true;
        ui.task(()->BackupSecret.get(a,false),secret->{
            busy=false;
            LinearLayout panel=new LinearLayout(a);panel.setOrientation(1);
            int pad=dp(a,18);panel.setPadding(pad,0,pad,pad);
            label(panel,"个人与练习账本共用。请将恢复码另存到安全位置，勿与备份文件一起存放。换机或重装时还要输入原来的 4 位数字。",14,SUB,false,10);
            TextView value=label(panel,secret,17,INK,true,16);
            value.setTypeface(android.graphics.Typeface.MONOSPACE);value.setTextIsSelectable(true);

            ScrollView scroll=new ScrollView(a);scroll.addView(panel);
            AlertDialog.Builder builder=new AlertDialog.Builder(a).setTitle("本机备份恢复码").setView(scroll);
            if(exporting)builder.setNegativeButton("取消",(d,w)->reset()).setOnCancelListener(d->reset())
                .setPositiveButton("已另存，选择位置",(d,w)->{
                    if(pending!=null)pick(IMPORT+1+pending.scope);
                });
            else builder.setPositiveButton("关闭",null);
            AlertDialog dialog=builder.create();
            dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
            dialog.show();
        },e->{reset();ui.warn("恢复码不可用","安全存储不可用。请保留原有备份及已另存的恢复码。");});
    }
    void verify(byte[] file,char[] pin,String entered,boolean legacy){
        ui.task(()->{
            try{
                if(legacy)return Archive.open(file,pin);
                String secret=entered!=null?entered:BackupSecret.get(a,false);
                Archive.Data data=Archive.openPin(file,pin,secret);
                if(entered!=null&&!BackupSecret.exists(a)){
                    BackupSecret.remember(a,entered);
                    pref().edit().putBoolean("noted",true).apply();
                }
                return data;
            }finally{Arrays.fill(pin,'\0');}
        },data->{busy=false;preview(data,!legacy&&entered==null);},e->{
            busy=false;ui.warn("无法验证备份",legacy?"请核对原备份密码或文件完整性。原账本未修改。":
                "请核对 4 位数字、文件和恢复码。换机或重装后请使用原设备恢复码。原账本未修改。");
        });
    }
    void result(int code,Uri uri){
        if(uri==null||!"content".equals(uri.getScheme())){reset();return;}
        if(code==IMPORT){
            busy=true;
            ui.task(()->{
                byte[] file=bytes(uri);Archive.isPinFile(file);return file;
            },file->{busy=false;prompt(-1,file,!Archive.isPinFile(file));},
            e->{busy=false;ui.warn("文件不可用","请选择完整的鲸鲸记账房备份。");});
            return;
        }
        ExportPlan plan=pending;pending=null;
        if(plan==null||plan.scope!=code-IMPORT-1){
            if(plan!=null)plan.discard();busy=false;say(a,"导出会话已结束，请重新导出");return;
        }
        busy=true;
        ui.task(()->plan.finish(code-IMPORT-1,new ExportPlan.Destination(){
            public OutputStream open()throws IOException{return a.getContentResolver().openOutputStream(uri,"wt");}
            public byte[] read()throws IOException{return bytes(uri);}
        }),ok->{
            busy=false;
            if(ok){
                pref().edit().putBoolean("noted",true).apply();
                ui.warn("加密备份已写入并回读核对",plan.report);
            }
        },e->{busy=false;ui.warn("文件未通过验证","请检查存储空间与文档权限，勿使用本次未验证的文件。");});
    }
    byte[] bytes(Uri uri)throws IOException{
        try(InputStream in=a.getContentResolver().openInputStream(uri)){
            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[16384];int n;
            while((n=in.read(buf))>0){if(n>Archive.LIMIT-out.size())throw new IOException();out.write(buf,0,n);}
            return out.toByteArray();
        }
    }
    String summary(Archive.Data data){
        String title=data.scope==0?"个人账本":"练习账本";
        Report totals=new Report();String first="",last="";
        for(Row r:data.rows){
            String d=r.day.toString();if(first.isEmpty()||d.compareTo(first)<0)first=d;if(d.compareTo(last)>0)last=d;
            totals.include(r);
        }
        return title+" · "+data.rows.size()+" 条记录，计入 "+totals.count+" 笔\n"+(first.isEmpty()?"":first+" 至 "+last+"\n")+
            "收入 ¥"+money(totals.in)+"\n支出 ¥"+money(totals.out)+"\n退款 ¥"+money(totals.refund)+"\n净额 ¥"+money(totals.net())+(data.balance==null?"":"\n含个人余额校准 · "+data.balance.day);
    }
    void preview(Archive.Data data,boolean local){
        ui.task(()->ui.db.list(data.scope).isEmpty(),empty->{
            boolean possible=empty&&(!data.rows.isEmpty()||data.balance!=null);
            String note=possible?"\n\n仅恢复到对应空账本。"+(data.scope==0?"将替换本机余额设置，无余额的备份会清除设置。":""):data.rows.isEmpty()&&data.balance==null?"\n\n这是空备份。":"\n\n目标账本非空，禁止覆盖。";
            AlertDialog.Builder dlg=new AlertDialog.Builder(a).setTitle("备份验证通过").setMessage(summary(data)+note)
                .setNegativeButton("关闭",null);
            if(local)dlg.setNeutralButton("查看恢复码",(d,w)->showRecovery(false));
            if(possible)dlg.setPositiveButton("确认恢复",(d,w)->ui.task(()->{ui.db.restore(data);return true;},x->{
                ui.switchTo(data.scope);say(a,"已恢复，请打开账本查看");
            },e->ui.warn("恢复未完成","请确认目标账本为空，且文件内容有效。")));
            dlg.show();
        },e->say(a,"读取失败，未导入"));
    }
}
