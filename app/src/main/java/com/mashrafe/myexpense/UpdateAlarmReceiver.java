package com.mashrafe.myexpense;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PersistableBundle;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fires about every 15 minutes (one-shot RTC_WAKEUP alarm; each run
 * re-arms the next cycle first) for the background update check.
 * Silent when offline — the next cycle retries.
 *
 * The check itself runs in a JobService: a goAsync broadcast thread
 * is killed by Android after ~10 seconds, while a slow GitHub
 * response (API attempt + redirect fallback) can legitimately take
 * longer, which used to lose the check entirely. UpdateChecker
 * additionally bounds a background fetch with an overall deadline.
 * goAsync remains only as a fallback if job scheduling fails, and
 * even then the callback wait is capped.
 */
public class UpdateAlarmReceiver extends BroadcastReceiver {
    private static final int JOB_UPDATE=4104;

    @Override public void onReceive(Context c,Intent i){
        if(!UpdateChecker.autoCheckOn(c)){
            // Still re-arm/cancel through the scheduler so a stale
            // alarm cannot keep waking the app while checks are off.
            try{ UpdateChecker.scheduleBackground(c); }
            catch(Exception ignored){}
            return;
        }
        // Arm the next ~15-minute cycle before checking, so the
        // chain survives even if this check fails or is killed.
        try{ UpdateChecker.scheduleNextBackground(c); }
        catch(Exception ignored){}
        final Context app=c.getApplicationContext();
        if(ReminderReceiver.scheduleJobService(app,
                UpdateJobService.class,JOB_UPDATE,
                new PersistableBundle(),true))
            return;
        // Fallback only: goAsync, with the wait capped below the
        // broadcast time limit (the fetch has its own deadline).
        final PendingResult result=goAsync();
        final AtomicBoolean finished=new AtomicBoolean(false);
        Runnable finish=()->{
            if(finished.compareAndSet(false,true)) result.finish();
        };
        new Thread(()->{
            try{
                CountDownLatch done=new CountDownLatch(1);
                UpdateChecker.check(app,(ok,tag,url,err)->done.countDown());
                done.await(8,TimeUnit.SECONDS);
            }catch(Exception ignored){
            }finally{
                finish.run();
            }
        }).start();
    }

    /** JobService entry point (declared in the manifest). */
    public static class UpdateJobService extends JobService {
        @Override public boolean onStartJob(JobParameters params){
            final Context app=getApplicationContext();
            new Thread(()->{
                try{
                    if(UpdateChecker.autoCheckOn(app)){
                        CountDownLatch done=new CountDownLatch(1);
                        // Callback fires exactly once on every path;
                        // the latch cap is only belt-and-braces so
                        // the job can never hang forever.
                        UpdateChecker.check(app,
                                (ok,tag,url,err)->done.countDown());
                        done.await(60,TimeUnit.SECONDS);
                    }
                }catch(Exception ignored){
                }finally{
                    jobFinished(params,false);
                }
            }).start();
            return true;
        }
        @Override public boolean onStopJob(JobParameters params){
            return true; // reschedule; the check is idempotent
        }
    }
}
