package cn.jingjing.ledger;
import android.app.job.*;
public final class SyncJob extends JobService {
    public boolean onStartJob(JobParameters p){
        Sync.net.execute(()->{try{Sync.run(false);}finally{jobFinished(p,false);}});return true;
    }
    public boolean onStopJob(JobParameters p){return Sync.enabled();}
}
