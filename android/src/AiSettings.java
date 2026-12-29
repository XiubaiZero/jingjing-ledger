package cn.jingjing.ledger;

import android.app.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import static cn.jingjing.ledger.Design.*;

final class AiSettings {
    final Home a;
    final TextView status,set,test,clear,quota;
    final Switch toggle;
    boolean updating;
    AiSettings(Home h,LinearLayout base){
        a=h;
        LinearLayout c=section(base,1,17,WHITE,12);
        label(c,"DeepSeek 视觉识别",18,INK,true,0);
        label(c,"官方直连   /   "+Vision.MODEL,13,TEAL,true,4);
        toggle=new Switch(a);toggle.setText("允许主动发图识别");toggle.setTextColor(INK);
        c.addView(toggle,new LinearLayout.LayoutParams(-1,dp(a,50)));
        toggle.setOnCheckedChangeListener((v,on)->{
            if(updating)return;
            if(Ai.running.get()){say(a,"请等待当前请求结束");refresh();return;}
            Ai.pref().edit().putBoolean("on",on).apply();refresh();
        });
        status=label(c,"",14,SUB,false,3);
        LinearLayout line=section(c,0,0,0,10);
        set=button(line,"配置密钥",WHITE,SEA,0,v->edit(false));flex(set,0);
        test=button(line,"测试连接",SEA,LIGHT,0,v->connect());flex(test,6);
        quota=button(c,"每日请求上限",SEA,BG,8,v->edit(true));
        clear=button(c,"清除本机 API Key",RED,WHITE,6,v->a.ledger.ask("清除本机密钥？","会关闭 AI 识别。不会删除账单或撤销官方平台上的密钥。","清除",()->update("")));
        label(c,"密钥仅在本机加密保存，不随账本备份。测试连接只查询模型列表。确认发送后，所选图片和固定提示会发往 DeepSeek，按个人账户计费。",13,SUB,false,8);
        refresh();
    }
    void refresh(){
        updating=true;
        boolean has=Ai.configured();toggle.setEnabled(has);toggle.setChecked(Ai.enabled());
        set.setText(has?"更换密钥":"配置密钥");clear.setVisibility(has?0:8);test.setEnabled(has);
        status.setText(has?(Ai.enabled()?"密钥已保存 · 仅在预览确认后发图":"识别已关闭 · 可随时启用"):"未配置 · 手填和模拟识别仍可使用");
        quota.setText("今日已请求 "+Ai.used()+" 次   /   上限 "+Ai.limit()+"  ›");updating=false;
    }
    void edit(boolean count){
        LinearLayout root=new LinearLayout(a);root.setOrientation(1);int pad=dp(a,18);root.setPadding(pad,0,pad,pad);
        label(root,count?"北京时间零点重置。手动重试也计次。":"仅填写个人官方 API Key。保存后启用，密钥不回显。",14,SUB,false,8);
        EditText input=new EditText(a);input.setSingleLine();input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setInputType(count?InputType.TYPE_CLASS_NUMBER:InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(count?"1 至 500":"粘贴 API Key");
        if(count)input.setText(""+Ai.limit());root.addView(input);
        AlertDialog d=new AlertDialog.Builder(a).setTitle(count?"每日识别请求上限":"DeepSeek 密钥").setView(root)
            .setNegativeButton("取消",null).setPositiveButton(count?"保存":"保存并启用",null).create();
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);d.setOnDismissListener(x->input.setText(""));d.show();
        d.getButton(-1).setOnClickListener(v->{
            String text=input.getText().toString().trim();
            if(count){
                if(!text.matches("[1-9][0-9]{0,2}")||Integer.parseInt(text)>500){input.setError("请输入 1 至 500");return;}
                Ai.pref().edit().putInt("limit",Integer.parseInt(text)).apply();refresh();
            }else{
                if(!text.matches("[!-~]{12,512}")){input.setError("请检查密钥是否完整，不包含空格或换行");return;}
                update(text);
            }
            d.dismiss();
        });
    }
    void update(String next){
        if(!Ai.running.compareAndSet(false,true)){say(a,"正在处理，请稍后再试");return;}
        Ai.worker.execute(()->{
            boolean success;
            try{Ai.key(next);success=true;}catch(Exception e){success=false;}
            finally{Ai.running.set(false);}
            boolean ok=success;
            Meter.ui.post(()->{if(a.ledger.alive()){refresh();say(a,ok?(next.isEmpty()?"已清除":"密钥已保存，可测试连接"):"设备密钥存储操作失败");}});
        });
    }
    void connect(){
        if(!Ai.running.compareAndSet(false,true)){say(a,"已有请求正在处理");return;}
        status.setText("正在查询官方模型列表…");
        Ai.worker.execute(()->{
            DeepSeek.Call call=new DeepSeek.Call();String result;
            try{result=Vision.supports(call.send(Ai.key(null),null))?"连接成功 · 已找到 deepseek-flash，尚未测试发图":"连接成功，但未找到 deepseek-flash";}
            catch(Exception e){result=DeepSeek.message(e,call);}
            finally{Ai.running.set(false);}
            String message=result;
            Meter.ui.post(()->{if(a.ledger.alive())status.setText(message);});
        });
    }
}
