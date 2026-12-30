package com.mashrafe.myexpense;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * After boot / app update / clock change: re-arm the update check,
 * daily reminders and auto-backup, post any due recurring entries,
 * and refresh the widget. Nothing here needs the app to be opened.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx,Intent intent){
        String action=intent==null?null:intent.getAction();
        if(action==null) return;
        boolean boot=Intent.ACTION_BOOT_COMPLETED.equals(action)
                ||"android.intent.action.QUICKBOOT_POWERON".equals(action);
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
            if(boot||replaced) UpdateChecker.scheduleBackgroundSoon(app,60_000L);
            else UpdateChecker.scheduleBackground(app);
        }catch(Exception ignored){}
        try{ ReminderReceiver.scheduleAll(app); }catch(Exception ignored){}
        try{ BackupUtil.rescheduleAfterBoot(app); }catch(Exception ignored){}
        try{ ExpenseWidget.updateAllNow(app); }catch(Exception ignored){}
        if(boot||replaced){
            // DB work off the broadcast thread; goAsync keeps us alive.
            final PendingResult result=goAsync();
            new Thread(()->{
                try{
                    RecurringEngine.processDue(app);
                    if(BackupUtil.isAutoBackupDue(app))
                        BackupUtil.writeAutoBackup(app);
                    ExpenseWidget.updateAll(app);
                }catch(Exception ignored){
                }finally{
                    result.finish();
                }
            }).start();
        }
    }
}
