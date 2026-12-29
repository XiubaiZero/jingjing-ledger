package cn.jingjing.ledger;
import android.service.quicksettings.*;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;

public final class QuickTile extends TileService {
    @Override public void onStartListening(){
        super.onStartListening();
        Tile t=getQsTile();
        if(t!=null){t.setState(Tile.STATE_INACTIVE);t.setLabel("鲸鲸记账");t.setSubtitle(Folder.stored(this)==null?"需选择截图目录":"最近 15 秒");t.updateTile();}
    }
    @Override public void onClick(){
        super.onClick();
        long tap=System.currentTimeMillis();
        if(isLocked())unlockAndRun(()->open(tap));else open(tap);
    }
    private void open(long tap){
        Intent i=Sheet.launch(this,"quick").putExtra("tap",tap).putExtra("origin","磁贴");
        try{
            if(Build.VERSION.SDK_INT>=34)
                startActivityAndCollapse(PendingIntent.getActivity(this,4,i,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));
            else startActivityAndCollapse(i);
        }catch(RuntimeException e){Meter.log("磁贴启动失败");Design.say(this,"请解锁后重试，或从鲸鲸记账房打开");}
    }
}
