package com.mashrafe.myexpense;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fires about every 15 minutes (one-shot RTC_WAKEUP alarm; each run
 * re-arms the next cycle first) for the background update check.
 * Silent when offline — the next cycle retries.
 */
public class UpdateAlarmReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c,Intent i){
        if(!UpdateChecker.autoCheckOn(c)) return;
        // Arm the next ~15-minute cycle before checking, so the
        // chain survives even if this check fails or is killed.
        try{ UpdateChecker.scheduleNextBackground(c); }catch(Exception ignored){}
        // Keep the process alive until the network check finishes;
        // otherwise Android may kill it right after onReceive returns,
        // especially when the alarm woke a dead process.
        final PendingResult result=goAsync();
        final AtomicBoolean finished=new AtomicBoolean(false);
        Runnable finish=()->{
            if(finished.compareAndSet(false,true)) result.finish();
        };
        try{
            // check() invokes its callback exactly once on every path.
            UpdateChecker.check(c,(ok,tag,url,err)->finish.run());
        }catch(Exception e){
            finish.run();
        }
    }
}
