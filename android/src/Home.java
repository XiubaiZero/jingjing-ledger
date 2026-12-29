package cn.jingjing.ledger;

import android.app.*;
import android.app.StatusBarManager;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import static cn.jingjing.ledger.Design.*;

public final class Home extends Activity {
    private TextView state,test,open,stay,stop,allow,resume,report,folderStatus,unlink;
    private boolean demo;
    private int tab;
    Dashboard dashboard;
    Ledger ledger;
    TextView trashSummary,syncSummary;
    void openBook(){tab=3;build();}
    boolean foreground;
    int activeSession;
    Cleanup recycling;
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final Runnable update=new Runnable(){public void run(){refresh();timer.postDelayed(this,2000);}};
    @Override public void onCreate(Bundle saved){super.onCreate(saved);Sync.kick();
        ledger=new Ledger(this);
        if(!prefs(this).getBoolean("folderEdition",false)){
            prefs(this).edit().remove("d1").remove("d2").remove("d3").remove("preferPick")
                .remove("day").remove("pick").remove("shot").remove("fail").putBoolean("folderEdition",true).apply();
        }
        tab="android.service.quicksettings.action.QS_TILE_PREFERENCES".equals(getIntent().getAction())?2:
            (saved!=null?saved.getInt("page",0):0);
        if(saved!=null&&saved.getInt("scope",0)==1&&tab==3)tab=4;
        ledger.scope=tab==4?1:0;
        build();}
    @Override protected void onSaveInstanceState(Bundle state){state.putInt("page",tab);state.putInt("scope",ledger.scope);super.onSaveInstanceState(state);}
    @Override protected void onNewIntent(Intent i){super.onNewIntent(i);
        tab="android.service.quicksettings.action.QS_TILE_PREFERENCES".equals(i.getAction())?2:0;build();}
    @Override protected void onResume(){
        super.onResume();foreground=true;
        if(!demo&&(tab==0||tab==3||tab==4)&&ledger.drawn>=0&&(ledger.drawn!=Books.generation||!Book.today().equals(ledger.lastDay)))build();
        if(!demo&&(tab==0||tab==2))dirStatus();
        if(dashboard!=null)dashboard.resume();
        update.run();
    }
    @Override protected void onPause(){activeSession++;foreground=false;timer.removeCallbacks(update);super.onPause();}
    @Override public void onBackPressed(){if(demo)build();else if(tab!=0){tab=0;build();}else super.onBackPressed();}
    private android.window.OnBackInvokedCallback back;
    void build(){
        ledger.serial++;
        ledger.detachPage();
        if(back!=null){getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);back=null;}
        demo=false;dashboard=null;
        if(tab!=0){
            back=()->{tab=0;build();};
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0,back);
        }
        LinearLayout frame=new LinearLayout(this);frame.setOrientation(1);frame.setBackgroundColor(BG);fit(this,frame,0);
        ScrollView scroll=new ScrollView(this);frame.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout root=new LinearLayout(this);root.setOrientation(1);
        int pad=dp(this,17);root.setPadding(pad,pad,pad,2*pad);
        scroll.addView(root,new ScrollView.LayoutParams(-1,-2));
        LinearLayout nav=section(frame,0,0,WHITE,0);nav.setBackgroundColor(WHITE);
        nav.setPadding(dp(this,4),dp(this,6),dp(this,4),dp(this,6));
        String[] names={"首页","账本","练习","监测","设置"};
        int[] order={0,3,4,1,2};
        for(int i=0;i<5;i++){
            final int pageIndex=order[i];
            TextView item=button(nav,names[i],pageIndex==tab?SEA:SUB,pageIndex==tab?LIGHT:WHITE,0,
                v->{if(tab!=pageIndex){tab=pageIndex;ledger.scope=tab==4?1:0;ledger.resetFilters();build();}else scroll.smoothScrollTo(0,0);});
            item.setPadding(dp(this,2),dp(this,8),dp(this,2),dp(this,8));
            item.setSingleLine(true);item.setMaxLines(1);
            item.setEllipsize(android.text.TextUtils.TruncateAt.END);
            item.setIncludeFontPadding(false);item.setLetterSpacing(0f);
            item.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            item.setSelected(pageIndex==tab);flex(item,i==0?0:4);
        }
        setContentView(frame);
        LinearLayout header=section(root,0,0,0,0);
        ImageView icon=new ImageView(this);icon.setImageResource(R.drawable.whale);
        header.addView(icon,new LinearLayout.LayoutParams(dp(this,50),dp(this,50)));
        LinearLayout titles=section(header,1,0,0,0);flex(titles,12);
        label(titles,tab==0?NAME:tab==3?"收支账本":tab==4?"练习账本":tab==1?"运行监测中心":"快捷记账设置",22,INK,true,0);
        label(titles,"本地账本   ·   v0.2.2",13,SUB,false,2);
        if(tab==3){ledger.scope=0;ledger.page(root,true);return;}
        if(tab==4){ledger.scope=1;ledger.page(root,true);return;}
        if(tab==1){dashboard=new Dashboard(this,root);refresh();return;}
        if(tab==0){
        ledger.scope=0;
        ledger.page(root,false);
        LinearLayout card=section(root,1,20,INK,18);
        label(card,"三指截屏   /   15 秒内点磁贴",14,ICE,true,0);
        label(card,"找回刚截的那一张",23,WHITE,true,6);
        label(card,"三指截图，再点「鲸鲸记账」。可选 AI 识别、手填或练习样例。",14,0xffd6e7fa,false,7);
        LinearLayout buttons=section(card,0,0,0,16);
        flex(button(buttons,"查最近 15 秒",INK,ICE,0,v->startActivity(Sheet.launch(this,"quick"))),0);
        flex(button(buttons,"手动选图",WHITE,0xff305177,0,v->startActivity(Sheet.launch(this,"pick"))),9);
        test=label(card,"",13,ICE,false,12);
        resume=button(card,"返回本次预览",INK,WHITE,10,v->startActivity(Sheet.launch(this,"resume")));
        LinearLayout quick=section(root,1,17,WHITE,14);
        folderStatus=label(quick,"",15,TEAL,true,0);unlink=null;
        button(quick,"目录与磁贴设置",SEA,LIGHT,10,v->{tab=2;build();});
        button(quick,"打开模拟付款页",SEA,BG,8,v->sample());
        LinearLayout diag=section(root,1,17,WHITE,14);
        label(diag,"最近三次查找",17,INK,true,0);
        report=label(diag,"",14,SUB,false,7);
        label(diag,"不判断截图内容。重复图片会标记，仍可查看与裁剪。",13,SUB,false,7);
        label(root,"账本保存在本机。确认后才发送图片。快捷取图入账后可申请将原图移到回收站。",13,SUB,false,15);
        dirStatus();refresh();return;
        }
        ledger.scope=0;
        LinearLayout imports=section(root,1,16,WHITE,12);
        label(imports,"账单导入",18,INK,true,0);
        WechatUI.buttonFor(ledger,imports);
        Sync.settings(this,root);
        Cleanup.settings(this,root);
        new AiSettings(this,root);
        ledger.backup.settings(root);
        LinearLayout dir=section(root,1,17,WHITE,14);
        label(dir,"01   截图文件夹",18,INK,true,0);
        folderStatus=label(dir,"",14,TEAL,true,7);
        label(dir,"在内部存储的 DCIM 或 Pictures 中找到 Screenshots（截屏）。只读取该目录下的截图，不扫描子目录。",14,SUB,false,6);
        button(dir,"选择截图文件夹",WHITE,SEA,12,v->Folder.ask(this));
        unlink=button(dir,"撤销目录授权",RED,0xffffeee8,8,v->{Folder.unbind(this);dirStatus();});
        LinearLayout tile=section(root,1,17,WHITE,14);
        label(tile,"02   控制中心",18,INK,true,0);
        label(tile,"已有磁贴可继续使用。先在模拟付款页测试系统截图，不需要真实支付。",14,SUB,false,6);
        button(tile,"添加「鲸鲸记账」磁贴",WHITE,SEA,12,v->addTile());
        button(tile,"打开模拟付款页",SEA,LIGHT,8,v->sample());
        LinearLayout ball=section(root,1,17,WHITE,14);
        label(ball,"03   鲸鲸悬浮球",18,INK,true,0);
        state=label(ball,"",14,TEAL,true,7);
        label(ball,"首次请允许显示在其他应用上层，返回后再选择时长。可随时在这里关闭。",14,SUB,false,5);
        LinearLayout modes=section(ball,0,0,0,12);
        open=button(modes,"开启 15 分钟",WHITE,SEA,0,v->start("timed"));flex(open,0);
        stay=button(modes,"持续显示",SEA,LIGHT,0,v->start("always"));flex(stay,8);
        stop=button(ball,"关闭悬浮球",RED,0xffffeee8,9,v->{stopService(new Intent(this,Bubble.class));timer.postDelayed(this::refresh,150);});
        allow=button(ball,"允许显示服务通知（可选）",SEA,BG,8,v->requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},1));
        label(ball,"通知用于显示运行状态和关闭按钮，不读取任何消息。",12,SUB,false,6);
        LinearLayout gestures=section(root,1,17,WHITE,14);
        label(gestures,"04   手势设置",18,INK,true,0);
        label(gestures,"单击展开菜单。按住半秒后拖动可换边，原地长按松手可暂停或关闭。",14,SUB,false,7);
        option(gestures,"双击  ·  查最近 15 秒","double",true);
        option(gestures,"上滑  ·  选择截图","up",true);
        option(gestures,"下滑  ·  今日测试次数","down",true);
        button(gestures,"重置悬浮球位置",SEA,LIGHT,8,v->{
            prefs(this).edit().remove("side").remove("height").apply();Bubble.reposition();say(this,"已恢复默认位置");
        });
        label(root,"原图由相册保管，手填及模拟识别不上传。AI 用量独立统计，清理取图监测不会重置识别上限。",13,SUB,false,17);
        button(root,"清理监测数据与指纹",RED,WHITE,12,v->{
            if(Sheet.busy()){say(this,"请先结束图片任务");return;}
            new AlertDialog.Builder(this).setTitle("清理本机测试数据？")
                .setMessage("清除监测记录、取图统计、图片指纹和本轮计时，保留授权、偏好与相册原图。系统记录不会被删除。")
                .setPositiveButton("清理",(d,w)->{Meter.clear();say(this,"已清理");})
                .setNegativeButton("取消",null).show();
        });
        dirStatus();refresh();
    }
    private void option(LinearLayout parent,String title,String key,boolean initial){
        Switch sw=new Switch(this);sw.setText(title);sw.setTextColor(INK);sw.setTextSize(14);
        sw.setMinHeight(dp(this,50));sw.setSwitchPadding(dp(this,9));sw.setChecked(prefs(this).getBoolean(key,initial));
        sw.setOnCheckedChangeListener((v,on)->prefs(this).edit().putBoolean(key,on).apply());parent.addView(sw,new LinearLayout.LayoutParams(-1,-2));
    }
    private void refresh(){
        if(demo)return;
        if(tab==0&&ledger.syncInfo!=null&&Sync.bound())ledger.syncInfo.setText(Sync.summary());
        if(tab==0||tab==3||tab==4){
            if(ledger.drawn>=0&&(ledger.drawn!=Books.generation||!ledger.lastDay.equals(Book.today()))){
                ledger.drawn=-1;build();return;
            }
            if(tab==3||tab==4)return;
        }
        if(tab==1){if(dashboard!=null)dashboard.refresh();return;}
          if(tab==2){Cleanup.refresh(this);Sync.refresh(this);}
        if(tab==0){
        resume.setVisibility(Sheet.previewReady()?View.VISIBLE:View.GONE);
        test.setText(stats(this));
        String log=results(this);
        if(!report.getText().toString().equals(log))report.setText(log);
        return;
        }
        state.setText(Bubble.state(this));stop.setVisibility(Bubble.active()?View.VISIBLE:View.GONE);
        allow.setVisibility(checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED?View.GONE:View.VISIBLE);
    }
    private void dirStatus(){
        Uri tree=Folder.stored(this);
        boolean ok=Folder.granted(this,tree);
        folderStatus.setText(ok?"已授权  ·  "+prefs(this).getString("treeName","Screenshots"):
            (tree==null?"首次使用请先授权":"授权已失效，需重新选择"));
        if(unlink!=null)unlink.setVisibility(tree==null?View.GONE:View.VISIBLE);
    }
    @Override protected void onActivityResult(int req,int code,Intent data){
        super.onActivityResult(req,code,data);
        if(req==WechatUI.REQUEST){
            if(code==RESULT_OK&&data!=null&&data.getData()!=null)WechatUI.read(ledger,data.getData());
            return;
        }
        if(req==Cleanup.REQUEST){
            Cleanup target=recycling;recycling=null;
            if(target!=null&&target.gate.finish())target.record(this,code==RESULT_OK,code==RESULT_OK?"已移入系统回收站":"回收未确认，请检查相册");
            return;
        }
        if(req>=420&&req<=422){
            ledger.backup.result(req,code==RESULT_OK&&data!=null?data.getData():null);
            return;
        }
        if(req==Folder.REQUEST&&code==RESULT_OK&&data!=null){
            String issue=Folder.bind(this,data);
            if(issue==null)say(this,"已设置截图目录，可以开始测试");
            else new AlertDialog.Builder(this).setTitle("目录设置未完成").setMessage(issue)
                .setPositiveButton("重新选择",(d,w)->Folder.ask(this)).setNegativeButton("取消",null).show();
            dirStatus();
        }
    }
    private void addTile(){
        try{getSystemService(StatusBarManager.class).requestAddTileService(new ComponentName(this,QuickTile.class),
            "鲸鲸记账",Icon.createWithResource(this,R.drawable.mark),getMainExecutor(),result->say(this,
            result==StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED?"已添加到控制中心":
            result==StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED?"磁贴已经添加":"可在控制中心的编辑页手动添加鲸鲸记账"));}
        catch(RuntimeException e){say(this,"请在控制中心的编辑页手动添加");}
    }
    private void start(String mode){
        if(!Settings.canDrawOverlays(this)){
            try{startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,Uri.parse("package:"+getPackageName())));}
            catch(RuntimeException e){say(this,"请在系统设置中搜索“悬浮窗”并授权");}
            return;
        }
        try{startForegroundService(new Intent(this,Bubble.class).setAction(mode));}
        catch(RuntimeException ex){say(this,"无法启动悬浮球，请检查权限和后台限制");}
    }
    private void sample(){
        if(back!=null)getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
        demo=true;back=this::build;getOnBackInvokedDispatcher().registerOnBackInvokedCallback(0,back);
        LinearLayout base=page(this);
        LinearLayout p=section(base,1,22,WHITE,14);
        label(p,"鲸鲸练习店   /   模拟凭证",16,SEA,true,0).setGravity(Gravity.CENTER);
        label(p,"支付成功",22,TEAL,true,28).setGravity(Gravity.CENTER);
        label(p,"¥ 18.50",39,INK,true,12).setGravity(Gravity.CENTER);
        label(p,"模拟凭证 · 无真实交易",14,RED,true,10).setGravity(Gravity.CENTER);
        label(p,"商户　　海湾便利店\n商品　　蓝莓酸奶 × 1\n来源　　模拟付款页面",16,SUB,false,30);
        label(base,"现在请三指下滑截图，保存完成后在 15 秒内点控制中心的「鲸鲸记账」。也可双击小鲸鱼或点下方按钮。",15,INK,false,25);
        button(base,"查找刚才的截图",WHITE,SEA,20,v->startActivity(Sheet.launch(this,"quick")));
        button(base,tab==0?"返回首页":"返回设置",SEA,WHITE,10,v->build());
    }
}
