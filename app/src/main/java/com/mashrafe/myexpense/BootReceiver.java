package com.mashrafe.myexpense;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PersistableBundle;

/**
 * After boot / app update / clock change: re-arm the update check,
 * daily reminders and auto-backup, post any due recurring entries,
 * and refresh the widget. Nothing here needs the app to be opened.
 *
 * Only protected system actions are handled (BOOT_COMPLETED,
 * MY_PACKAGE_REPLACED, TIME_SET, TIMEZONE_CHANGED, DATE_CHANGED —
 * other apps cannot fake those). The old QUICKBOOT_POWERON action
 * was removed from the manifest and here: it is not protected, so
 * any app could fake it to trigger recurring posting/auto-backup.
 *
 * DB/backup work runs in a JobService, not a goAsync broadcast
 * thread Android kills after ~10 seconds; goAsync is only the
 * fallback if job scheduling itself fails. Each stage is isolated
 * so one failure cannot skip the rest, and a clock change also
 * re-checks for a missed update check / missed daily reminders
 * (scheduleAll catch-up) instead of waiting for tomorrow.
 */
public class BootReceiver extends BroadcastReceiver {
    private static final int JOB_BOOT=4103;

    @Override public void onReceive(Context ctx,Intent intent){
        String action=intent==null?null:intent.getAction();
        if(action==null) return;
        boolean boot=Intent.ACTION_BOOT_COMPLETED.equals(action);
        boolean replaced=Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        boolean clock=Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                ||Intent.ACTION_TIME_CHANGED.equals(action)
                ||Intent.ACTION_DATE_CHANGED.equals(action);
        if(!boot&&!replaced&&!clock) return;
        final Context app=ctx.getApplicationContext();
        try{
            // Alarms do not survive boot / package replacement, and a
            // stored future due-time would be stale: check soon
            // (1 minute), then the receiver chains every ~15 minutes.
            // On a clock change, scheduleBackground itself catches
            // up soon if the stored due time is already past.
            if(boot||replaced) UpdateChecker.scheduleBackgroundSoon(app,60_000L);
            else UpdateChecker.scheduleBackground(app);
        }catch(Exception ignored){}
        // scheduleAll catch-up: a 9:00 am bills run / summary missed
        // while the phone was off (or the clock jumped past it) is
        // armed for about a minute from now, not tomorrow.
        try{ ReminderReceiver.scheduleAll(app); }catch(Exception ignored){}
        try{ BackupUtil.rescheduleAfterBoot(app); }catch(Exception ignored){}
        try{ ExpenseWidget.updateAllNow(app); }catch(Exception ignored){}
        if(boot||replaced||clock){
            if(ReminderReceiver.scheduleJobService(app,
                    BootJobService.class,JOB_BOOT,
                    new PersistableBundle(),false))
                return;
            // Fallback only: bounded goAsync thread.
            final PendingResult result=goAsync();
            new Thread(()->{
                try{ runBootWork(app); }
                catch(Exception ignored){}
                finally{ result.finish(); }
            }).start();
        }
    }

    /** Due recurring + due auto-backup + widget, stage-isolated. */
    static void runBootWork(Context app){
        try{ RecurringEngine.processDue(app); }catch(Exception ignored){}
        try{
            if(BackupUtil.isAutoBackupDue(app))
                BackupUtil.writeAutoBackup(app);
        }catch(Exception ignored){}
        try{ ExpenseWidget.updateAll(app); }catch(Exception ignored){}
        // A missed daily reminder may have become due while off.
        try{ ReminderReceiver.scheduleAll(app); }catch(Exception ignored){}
    }

    /** JobService entry point (declared in the manifest). */
    public static class BootJobService extends JobService {
        @Override public boolean onStartJob(JobParameters params){
            final Context app=getApplicationContext();
            new Thread(()->{
                try{ runBootWork(app); }
                catch(Exception ignored){}
                finally{ jobFinished(params,false); }
            }).start();
            return true;
        }
        @Override public boolean onStopJob(JobParameters params){
            return true; // reschedule; the work is idempotent
        }
    }
}
