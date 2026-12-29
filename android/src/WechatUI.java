package cn.jingjing.ledger;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.widget.LinearLayout;
import java.io.InputStream;
import static cn.jingjing.ledger.Design.*;

final class WechatUI {
    static final int REQUEST=2101;
    static void buttonFor(Ledger ui,LinearLayout panel){
        button(panel,"导入微信账单",SEA,LIGHT,8,v->{
            if(ui.scope!=0||ui.saving)return;
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try{ui.a.startActivityForResult(i,REQUEST);}
            catch(ActivityNotFoundException e){ui.warn("无法选取文件","请启用系统文件管理器。");}
        });
    }
    static void read(Ledger ui,Uri uri){
        if(ui.scope!=0||!"content".equals(uri.getScheme()))return;
        say(ui.a,"正在本机解析微信账单…");
        ui.task(()->{
            ContentResolver resolver=ui.a.getContentResolver();
            String name="";
            try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
                if(c!=null&&c.moveToFirst()&&!c.isNull(0))name=c.getString(0);
            }catch(RuntimeException ignored){}
            try(InputStream in=resolver.openInputStream(uri)){
                return WechatImport.parse(in,name,ui.db.list(0));
            }
        },preview->{
            if(ui.scope!=0)return;
            String summary=preview.summary();
            if(preview.rows.isEmpty()){ui.warn("微信账单 · 无可导入记录",summary);return;}
            if(preview.rows.size()+preview.revisions.size()>Book.MAX){
                ui.warn("超过账本容量",summary+"\n个人账本最多 2 万条，本次未写入。");return;
            }
            ui.ask("微信账单 · 导入预览",summary,"确认导入",()->{
                if(ui.scope!=0||ui.saving)return;
                ui.saving=true;
                ui.task(()->{ui.db.importWechat(preview);return preview.rows.size();},count->{
                    ui.saving=false;
                    if(ui.scope==0){ui.resetFilters();ui.repaint();}
                    ui.warn("已导入 "+count+" 笔","仅保存在个人账本。"
                        +(preview.drafts>0?"\n请到「全部待确认」关联退款原单。":"")
                        +(Sync.bound()?"\n如需同步，请在设置中选择「一键同步本地未同步账单」或「按日期补传历史账单」。":""));
                },e->{ui.saving=false;ui.warn("导入已取消",e instanceof IllegalArgumentException?e.getMessage():"写入失败，本次未保存任何账单。");});
            });
        },e->{
            String m=e.getMessage();
            boolean safe=WechatImport.PASSWORD.equals(m)||WechatImport.PDF.equals(m)
                ||"ZIP 单项超过 16 MiB".equals(m)||"解压总量超过 32 MiB".equals(m)
                ||"文件超过 32 MiB".equals(m)||"文件超过 20000 行".equals(m);
            ui.warn("微信账单未导入",safe?m:"请选择微信「用于个人对账」导出的未加密 XLSX、CSV 或仅含单份账单的 ZIP，并检查文件是否完整。");
        });
    }
}
