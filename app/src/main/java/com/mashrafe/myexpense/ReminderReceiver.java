package com.mashrafe.myexpense;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.PersistableBundle;

import java.util.Calendar;

/**
 * Daily alarms:
 * - 9:00 am "bills": process due recurring entries, remind about
 *   upcoming bills/debts and exceeded budgets, run auto-backup if due.
 *   Always scheduled (recurring must post even if notifications off);
 *   the notifications themselves respect Prefs.notifBills.
 * - summary hour (default 9:00 pm) "summary": that day's
 *   expense/income, only while Prefs.notifSummary is on.
 * - 9:00 pm Asia/Dhaka "backup": daily auto-backup to the chosen
 *   File Manager / Google Drive folder, app closed or not. Silent —
 *   a backup never posts a notification.
 * Each reminder is sent once per due date (dedupe keys claimed with
 * commit() BEFORE notifying, under a lock, so a crash or a second
 * concurrent run cannot duplicate it) and also written to the
 * in-app notification list (Db.addNotif).
 * Tap opens MainActivity with extra EXTRA_OPEN_NOTIFICATIONS.
 *
 * Scheduling fixes:
 * - One-shot setAndAllowWhileIdle alarms re-armed after every run,
 *   instead of setInexactRepeating which Doze can defer for hours.
 * - Missed runs catch up: if today's 9:00 am / summary hour already
 *   passed and that run has not happened today (phone off, Doze,
 *   force-stop, summary just enabled), scheduleAll arms a run in
 *   about a minute instead of silently waiting until tomorrow.
 * - The alarm carries its intended day; a summary delivered after
 *   midnight still reports the intended day (bounded sums, dated
 *   title), never the new day's near-zero totals as "today".
 * - Work runs in a JobService, not a goAsync broadcast thread that
 *   Android kills after ~10 seconds (auto-backup alone can exceed
 *   that). goAsync remains only as a fallback if scheduling fails.
 * - One bad bill/debt/budget cannot abort the rest: every item is
 *   isolated in its own try/catch, as is every stage of the run.
 */
public class ReminderReceiver extends BroadcastReceiver {
    public static final String EXTRA_KIND="kind";
    public static final String KIND_BILLS="bills";
    public static final String KIND_SUMMARY="summary";
    public static final String KIND_BACKUP="backup";
    public static final String EXTRA_OPEN_NOTIFICATIONS="open_notifications";
    public static final String EXTRA_OPEN_RECURRING="open_recurring";
    public static final String CH_REMINDERS="reminders";

    private static final String EXTRA_FOR_DAY="for_day";
    private static final int REQ_BILLS=301,REQ_SUMMARY=302,REQ_BACKUP=303;
    private static final int JOB_BILLS=4101,JOB_SUMMARY=4102,JOB_BACKUP=4104;
    private static final String KEY_LAST_BILLS_DAY="last_bills_run_day";
    private static final String KEY_LAST_SUMMARY_DAY="last_summary_day";
    private static final long CATCH_UP_MS=60_000L;

    /** Serializes reminder runs so alarm + catch-up + job fallback
     *  can never send the same reminder twice concurrently. */
    private static final Object LOCK=new Object();

    /** (Re)schedule both daily alarms. Call on app open, boot, and
     *  whenever reminder settings change. */
    public static void scheduleAll(Context ctx){
        AlarmManager am=(AlarmManager)ctx.getSystemService(Context.ALARM_SERVICE);
        if(am==null) return;
        long now=System.currentTimeMillis();
        long today=Db.startOfDay(now);
        SharedPreferences sp=Prefs.sp(ctx);
        // Bills: today 9:00 am, catch-up soon if missed, else tomorrow.
        long billsAt,billsDay;
        if(sp.getLong(KEY_LAST_BILLS_DAY,0)==today){
            billsAt=atHour(today,9,1); billsDay=Db.startOfDay(billsAt);
        }else if(now<atHour(today,9,0)){
            billsAt=atHour(today,9,0); billsDay=today;
        }else{
            billsAt=now+CATCH_UP_MS; billsDay=today; // missed: soon
        }
        arm(am,ctx,REQ_BILLS,KIND_BILLS,billsAt,billsDay);
        // Auto-backup: daily 9:00 pm Asia/Dhaka; missed while the
        // phone was off -> catch up in about a minute.
        if(BackupUtil.autoBackupOn(ctx)){
            long at=BackupUtil.isAutoBackupDue(ctx)
                    ?now+CATCH_UP_MS:BackupUtil.nextAutoBackupAt();
            arm(am,ctx,REQ_BACKUP,KIND_BACKUP,at,Db.startOfDay(at));
        }else{
            am.cancel(pending(ctx,REQ_BACKUP,KIND_BACKUP,today));
        }
        // Summary: same shape, only while enabled.
        PendingIntent summary=pending(ctx,REQ_SUMMARY,KIND_SUMMARY,today);
        if(!Prefs.notifSummary(ctx)){
            am.cancel(summary);
            return;
        }
        int hour=Prefs.summaryHour(ctx);
        long summaryAt,summaryDay;
        long lastSummary=sp.getLong(KEY_LAST_SUMMARY_DAY,0);
        Calendar yc=Calendar.getInstance();
        yc.setTimeInMillis(today);
        yc.add(Calendar.DAY_OF_YEAR,-1);
        long yesterday=yc.getTimeInMillis();
        if(lastSummary==today){
            summaryAt=atHour(today,hour,1);
            summaryDay=Db.startOfDay(summaryAt);
        }else if(now>=atHour(today,hour,0)){
            summaryAt=now+CATCH_UP_MS; summaryDay=today; // missed: soon
        }else if(lastSummary!=0&&lastSummary<yesterday
                &&lastSummary>=yesterday-36L*60*60*1000
                &&now<today+12L*60*60*1000){
            // Yesterday's summary was missed (phone off overnight)
            // and is still fresh enough to report, dated yesterday.
            // Only when summaries were running the day before —
            // never invent one on first enable / after a long off.
            summaryAt=now+CATCH_UP_MS; summaryDay=yesterday;
        }else{
            summaryAt=atHour(today,hour,0); summaryDay=today;
        }
        arm(am,ctx,REQ_SUMMARY,KIND_SUMMARY,summaryAt,summaryDay);
    }

    /** Wall-clock hour:00 on (dayStart + addDays). */
    private static long atHour(long dayStart,int hour,int addDays){
        Calendar c=Calendar.getInstance();
        c.setTimeInMillis(dayStart);
        c.add(Calendar.DAY_OF_YEAR,addDays);
        c.set(Calendar.HOUR_OF_DAY,hour);
        c.set(Calendar.MINUTE,0);
        c.set(Calendar.SECOND,0);
        c.set(Calendar.MILLISECOND,0);
        return c.getTimeInMillis();
    }

    /** True when exact alarms are allowed (always pre-Android 12). */
    public static boolean canExact(Context ctx){
        if(Build.VERSION.SDK_INT<31) return true;
        try{
            AlarmManager am=(AlarmManager)ctx.getSystemService(Context.ALARM_SERVICE);
            return am!=null&&am.canScheduleExactAlarms();
        }catch(Exception e){ return false; }
    }
    private static void arm(AlarmManager am,Context ctx,int req,
                            String kind,long when,long forDay){
        PendingIntent pi=pending(ctx,req,kind,forDay);
        // Exact when the user granted SCHEDULE_EXACT_ALARM (bill and
        // summary reminders then fire on the minute, even in Doze);
        // otherwise the previous Doze-exempt inexact alarm, which may
        // batch a few minutes. Either way the reminder still comes.
        try{
            if(canExact(ctx))
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,pi);
            else
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,pi);
        }catch(Exception e){
            try{ am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,pi); }
            catch(Exception e2){
                try{ am.set(AlarmManager.RTC_WAKEUP,when,pi); }
                catch(Exception ignored){}
            }
        }
    }

    private static PendingIntent pending(Context ctx,int req,String kind,
                                         long forDay){
        Intent i=new Intent(ctx,ReminderReceiver.class);
        i.putExtra(EXTRA_KIND,kind);
        i.putExtra(EXTRA_FOR_DAY,forDay);
        return PendingIntent.getBroadcast(ctx,req,i,
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }

    /** Next local wall-clock time at hour:minute (today or tomorrow). */
    static long nextAt(int hour,int minute){
        Calendar c=Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY,hour); c.set(Calendar.MINUTE,minute);
        c.set(Calendar.SECOND,0); c.set(Calendar.MILLISECOND,0);
        if(c.getTimeInMillis()<=System.currentTimeMillis())
            c.add(Calendar.DAY_OF_YEAR,1);
        return c.getTimeInMillis();
    }

    @Override public void onReceive(Context ctx,Intent intent){
        String kind=intent==null?KIND_BILLS:intent.getStringExtra(EXTRA_KIND);
        if(!KIND_SUMMARY.equals(kind)&&!KIND_BACKUP.equals(kind))
            kind=KIND_BILLS;
        long forDay=intent==null?0:intent.getLongExtra(EXTRA_FOR_DAY,0);
        if(forDay<=0) forDay=Db.startOfDay(System.currentTimeMillis());
        final Context app=ctx.getApplicationContext();
        // Arm tomorrow's occurrence first, so the daily chain
        // survives even if this run's job is lost/deferred; the run
        // itself re-arms precisely via scheduleAll() when it ends.
        try{
            AlarmManager am=(AlarmManager)
                    app.getSystemService(Context.ALARM_SERVICE);
            if(am!=null){
                boolean summary=KIND_SUMMARY.equals(kind);
                boolean backup=KIND_BACKUP.equals(kind);
                if(backup){
                    if(BackupUtil.autoBackupOn(app)){
                        long next=BackupUtil.nextAutoBackupAt();
                        arm(am,app,REQ_BACKUP,kind,next,Db.startOfDay(next));
                    }
                }else if(!summary||Prefs.notifSummary(app)){
                    long next=atHour(forDay,
                            summary?Prefs.summaryHour(app):9,1);
                    // Clock moved backwards: never arm in the past.
                    if(next<=System.currentTimeMillis())
                        next=nextAt(summary?Prefs.summaryHour(app):9,0);
                    arm(am,app,summary?REQ_SUMMARY:REQ_BILLS,kind,
                            next,Db.startOfDay(next));
                }
            }
        }catch(Exception ignored){}
        if(scheduleJob(app,kind,forDay)) return;
        // Fallback only: bounded goAsync thread.
        final PendingResult result=goAsync();
        final String k=kind; final long day=forDay;
        new Thread(()->{
            try{ run(app,k,day); }
            catch(Exception ignored){}
            finally{ result.finish(); }
        }).start();
    }

    /** Hand the run to JobScheduler (no broadcast time limit). */
    private static boolean scheduleJob(Context ctx,String kind,long forDay){
        PersistableBundle extras=new PersistableBundle();
        extras.putString(EXTRA_KIND,kind);
        extras.putLong(EXTRA_FOR_DAY,forDay);
        return scheduleJobService(ctx,ReminderJobService.class,
                KIND_SUMMARY.equals(kind)?JOB_SUMMARY
                        :KIND_BACKUP.equals(kind)?JOB_BACKUP:JOB_BILLS,
                extras,false);
    }

    /**
     * Shared JobScheduler hand-off for the background receivers:
     * expedited on Android 12+ (prompt even from background), else /
     * on quota failure a regular job with a short override deadline.
     * Returns false only if scheduling itself failed, so callers can
     * fall back to a bounded goAsync thread.
     */
    static boolean scheduleJobService(Context ctx,
            Class<? extends JobService> service,int jobId,
            PersistableBundle extras,boolean needNetwork){
        try{
            JobScheduler js=(JobScheduler)
                    ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if(js==null) return false;
            ComponentName comp=new ComponentName(ctx,service);
            if(Build.VERSION.SDK_INT>=31){
                // Expedited jobs may not carry a deadline, latency
                // or persisted flag; extras are fine.
                JobInfo job=new JobInfo.Builder(jobId,comp)
                        .setExpedited(true)
                        .setExtras(extras)
                        .build();
                if(js.schedule(job)==JobScheduler.RESULT_SUCCESS)
                    return true;
                // Expedited quota exhausted: regular job below.
            }
            JobInfo.Builder b=new JobInfo.Builder(jobId,comp)
                    .setOverrideDeadline(needNetwork
                            ?10L*60*1000:5L*60*1000)
                    .setExtras(extras);
            if(needNetwork)
                b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
            return js.schedule(b.build())==JobScheduler.RESULT_SUCCESS;
        }catch(Exception e){
            return false;
        }
    }

    /** JobService entry point (declared in the manifest). */
    public static class ReminderJobService extends JobService {
        @Override public boolean onStartJob(JobParameters params){
            PersistableBundle extras=params.getExtras();
            String kind=extras==null?KIND_BILLS
                    :extras.getString(EXTRA_KIND,KIND_BILLS);
            long forDay=extras==null?0:extras.getLong(EXTRA_FOR_DAY,0);
            if(forDay<=0) forDay=Db.startOfDay(System.currentTimeMillis());
            final Context app=getApplicationContext();
            final String k=KIND_SUMMARY.equals(kind)?KIND_SUMMARY
                    :KIND_BACKUP.equals(kind)?KIND_BACKUP:KIND_BILLS;
            final long day=forDay;
            new Thread(()->{
                try{ run(app,k,day); }
                catch(Exception ignored){}
                finally{ jobFinished(params,false); }
            }).start();
            return true; // work continues on the thread
        }
        @Override public boolean onStopJob(JobParameters params){
            return true; // ask to be rescheduled; run() is idempotent
        }
    }

    /** One reminder run. Every stage isolated; always re-arms. */
    static void run(Context app,String kind,long forDay){
        synchronized(LOCK){
            try{
                if(KIND_BACKUP.equals(kind)){
                    // Silent: no notification for a backup, ever.
                    try{
                        if(BackupUtil.isAutoBackupDue(app))
                            BackupUtil.writeAutoBackup(app);
                    }catch(Exception ignored){}
                }else if(KIND_SUMMARY.equals(kind)){
                    try{ sendSummary(app,forDay); }
                    catch(Exception ignored){}
                }else{
                    try{ RecurringEngine.processDue(app); }
                    catch(Exception ignored){}
                    if(Prefs.notifBills(app)){
                        try{ checkBills(app); }catch(Exception ignored){}
                    }
                    try{ checkZakat(app); }catch(Exception ignored){}
                    try{
                        if(BackupUtil.isAutoBackupDue(app))
                            BackupUtil.writeAutoBackup(app);
                    }catch(Exception ignored){}
                    try{ ExpenseWidget.updateAll(app); }
                    catch(Exception ignored){}
                    // Mark only after the run: if the process died
                    // mid-run, the next scheduleAll catch-up re-runs
                    // and dedupe keys prevent duplicate reminders.
                    Prefs.sp(app).edit()
                            .putLong(KEY_LAST_BILLS_DAY,
                                    Db.startOfDay(System.currentTimeMillis()))
                            .commit();
                }
            }finally{
                try{ scheduleAll(app); }catch(Exception ignored){}
            }
        }
    }

    /**
     * Stable, collision-resistant notification id per kind+entity.
     * (The old 1000+id%500 made bill 1 and bill 501 overwrite each
     * other's notification and PendingIntent.)
     */
    private static int notifId(int kindBase,long entityId){
        int h=(int)(entityId^(entityId>>>32));
        h*=0x9E3779B1;
        h^=h>>>16;
        return kindBase+(h&0xFFFFF); // 1M-wide band per kind
    }

    /** Claim a dedupe key durably BEFORE notifying. */
    private static boolean claim(SharedPreferences sp,String key){
        if(sp.getBoolean(key,false)) return false;
        return sp.edit().putBoolean(key,true).commit();
    }
    private static void unclaim(SharedPreferences sp,String key){
        sp.edit().remove(key).commit();
    }

    private static void checkBills(Context ctx){
        Db db=Db.get(ctx);
        boolean bn=Prefs.bn(ctx);
        SharedPreferences sp=Prefs.sp(ctx);
        int days=Prefs.billRemindDays(ctx);
        long now=System.currentTimeMillis();

        // Monthly bills (v3.2) use their own remindDays (up to 7);
        // plain recurring uses the global setting.
        java.util.List<Db.Recurring> upcoming;
        try{ upcoming=RecurringEngine.upcoming(ctx,Math.max(days,7)); }
        catch(Exception e){ upcoming=java.util.Collections.emptyList(); }
        for(Db.Recurring r:upcoming){
            try{ checkOneBill(ctx,db,bn,sp,days,now,r); }
            catch(Exception ignored){ /* one bad bill stops nothing */ }
        }
        java.util.List<Db.Debt> debts;
        try{ debts=RecurringEngine.debtsDueSoon(ctx,days); }
        catch(Exception e){ debts=java.util.Collections.emptyList(); }
        for(Db.Debt d:debts){
            try{
                String key="debt_notified_"+d.id+"_"+d.dueDate;
                if(sp.getBoolean(key,false)) continue;
                double left=Math.max(0,d.total-d.paid);
                String title=bn?"💳 ঋণের তারিখ কাছাকাছি":"💳 Debt due soon";
                String body=(d.name==null?"":d.name)+" — "
                        +(bn?"বাকি ":"left ")+Prefs.fmtBdt(ctx,left);
                if(!claim(sp,key)) continue;
                try{ db.addNotif(title,body); }
                catch(Exception e){ unclaim(sp,key); continue; }
                notify(ctx,notifId(2_000_000,d.id),title,body);
            }catch(Exception ignored){}
        }
        // Budget exceeded this month (once per budget per month).
        String month=Db.monthKey(now);
        long from=Db.startOfMonth(now),to=Db.endOfMonth(now);
        java.util.List<Db.Budget> budgets;
        try{ budgets=db.listBudgets(month); }
        catch(Exception e){ budgets=java.util.Collections.emptyList(); }
        for(Db.Budget b:budgets){
            try{
                if(b.amount<=0) continue;
                double spent=db.sumCategoryBdt(b.categoryId,from,to);
                if(spent<b.amount) continue;
                String key="budget_notified_"+b.id+"_"+month;
                if(sp.getBoolean(key,false)) continue;
                Db.Category cat=db.getCategory(b.categoryId);
                String title=bn?"⚠️ Budget শেষ হয়ে গেছে":"⚠️ Budget exceeded";
                String body=(cat!=null?nz(cat.icon)+" "+nz(cat.name):"Budget")
                        +" — "+Prefs.fmtBdt(ctx,spent)
                        +" / "+Prefs.fmtBdt(ctx,b.amount);
                if(!claim(sp,key)) continue;
                try{ db.addNotif(title,body); }
                catch(Exception e){ unclaim(sp,key); continue; }
                notify(ctx,notifId(3_000_000,b.id),title,body);
            }catch(Exception ignored){}
        }
        pruneDedupeKeys(sp,now);
    }

    private static String nz(String s){ return s==null?"":s; }

    private static void checkOneBill(Context ctx,Db db,boolean bn,
            SharedPreferences sp,int days,long now,Db.Recurring r){
        long signedDays=(Db.startOfDay(r.nextDate)-Db.startOfDay(now))
                /(24L*60*60*1000);
        if(r.isBill()){
            if(signedDays>Math.max(0,r.remindDays)) return;
        }else if(signedDays>days) return;
        // Before due: once per due date. Due/overdue bill: every
        // morning until marked paid (key includes today).
        String key="bill_notified_"+r.id+"_"+r.nextDate
                +(r.isBill()&&signedDays<=0?"_"+Db.startOfDay(now):"");
        if(sp.getBoolean(key,false)) return;
        Db.Category cat=r.categoryId>0?db.getCategory(r.categoryId):null;
        String what=!nz(r.note).isEmpty()?r.note
                :(cat!=null?nz(cat.icon)+" "+nz(cat.name)
                :(bn?"নিয়মিত বিল":"Recurring bill"));
        Db.Account acc=db.getAccount(r.accountId);
        String money=Prefs.fmtMoney(ctx,r.amount,
                acc!=null&&acc.currency!=null?acc.currency:"BDT");
        String when=signedDays<0
                ?(bn?"মেয়াদ পেরিয়ে গেছে, আজই পরিশোধ করুন"
                    :"overdue — please pay today")
                :signedDays==0?(bn?"আজকেই পরিশোধের তারিখ":"due today")
                :signedDays==1?(bn?"আগামীকাল পরিশোধের তারিখ":"due tomorrow")
                :(bn?Prefs.num(ctx,signedDays)+" দিন পর পরিশোধের তারিখ"
                    :"due in "+signedDays+" days");
        String title=r.isBill()
                ?(bn?"🧾 মাসিক বিলের Reminder":"🧾 Monthly bill reminder")
                :(bn?"🧾 বিলের সময় কাছাকাছি":"🧾 Bill coming up");
        String body=what+" — "+money+" ("+when+")"
                +(r.isBill()?(bn?"। পরিশোধ হলে অ্যাপে \"পরিশোধ হয়েছে\" চাপুন।"
                    :". Tap Mark Paid in the app once paid."):"");
        if(!claim(sp,key)) return;
        try{ db.addNotif(title,body); }
        catch(Exception e){ unclaim(sp,key); return; }
        notify(ctx,notifId(1_000_000,r.id),title,body,r.isBill());
    }

    /** Drop dedupe keys for long-past due dates (prefs hygiene). */
    private static void pruneDedupeKeys(SharedPreferences sp,long now){
        try{
            long cutoff=now-120L*24*60*60*1000;
            SharedPreferences.Editor ed=null;
            for(String key:sp.getAll().keySet()){
                if(!key.startsWith("bill_notified_")
                        &&!key.startsWith("debt_notified_")) continue;
                String[] parts=key.split("_");
                // bill_notified_<id>_<due>[_<day>] / debt_notified_<id>_<due>
                if(parts.length<4) continue;
                try{
                    long due=Long.parseLong(parts[3]);
                    if(due<cutoff){
                        if(ed==null) ed=sp.edit();
                        ed.remove(key);
                    }
                }catch(NumberFormatException ignored){}
            }
            if(ed!=null) ed.apply();
        }catch(Exception ignored){}
    }

    /** Hijri zakat reminder (v2.5): once per Hijri year, on the
     *  chosen reminder day (or catch-up before the zakat date). */
    private static void checkZakat(Context ctx){
        SharedPreferences sp=Prefs.sp(ctx);
        if(!sp.getBoolean("zakat_reminder_on",false)) return;
        if(!Gold.isGold(ctx)) return;
        int month=sp.getInt("zakat_reminder_month",9);
        int day=sp.getInt("zakat_reminder_day",1);
        int before=sp.getInt("zakat_reminder_before",7);
        java.time.chrono.HijrahDate target=
                HijriUtil.nextOccurrence(month,day);
        long days=HijriUtil.daysUntil(target);
        // Catch-up: phone off through the window -> still remind
        // within 7 days after the zakat date.
        java.time.chrono.HijrahDate thisYear=HijriUtil.of(
                HijriUtil.year(HijriUtil.today()),month,day);
        long thisYearDays=HijriUtil.daysUntil(thisYear);
        if(thisYearDays<0&&thisYearDays>=-7
                &&sp.getInt("zakat_reminder_last_year",0)
                        !=HijriUtil.year(thisYear)){
            target=thisYear; days=thisYearDays;
        }
        int targetYear=HijriUtil.year(target);
        if(days>before) return;
        if(sp.getInt("zakat_reminder_last_year",0)==targetYear) return;
        boolean bn=Prefs.bn(ctx);
        String title=bn?"🕌 যাকাতের সময় কাছাকাছি":"🕌 Zakat date is near";
        String body=(bn?"আপনার যাকাতের তারিখ: ":"Your zakat date: ")
                +HijriUtil.format(target,bn)
                +" ("+HijriUtil.toGregorian(target)+")"
                +(days==0?(bn?" — আজকেই।":" — today.")
                        :days<0?(bn?" — তারিখ পার হয়ে গেছে।"
                            :" — the date has passed.")
                        :(bn?" — আর "+Prefs.num(ctx,days)+" দিন বাকি।"
                            :" — "+days+" days left."))
                +(bn?" যাকাত হিসাব পেজে গিয়ে হিসাবটা দেখে নিন।"
                    :" Open the Zakat Calculator to check your amount.");
        // Claim the year durably before notifying (no duplicates).
        if(!sp.edit().putInt("zakat_reminder_last_year",targetYear).commit())
            return;
        try{ Db.get(ctx).addNotif(title,body); }
        catch(Exception e){
            sp.edit().remove("zakat_reminder_last_year").commit();
            return;
        }
        notify(ctx,3_950_000,title,body);
    }

    /**
     * Daily summary for the alarm's intended day. Once per day
     * (claimed before notifying), sums bounded to that day even if
     * delivery slipped past midnight, stale (>12h past day end) or
     * future-dated deliveries skipped.
     */
    private static void sendSummary(Context ctx,long forDay){
        if(!Prefs.notifSummary(ctx)) return;
        long now=System.currentTimeMillis();
        long dayStart=Db.startOfDay(forDay);
        Calendar c=Calendar.getInstance();
        c.setTimeInMillis(dayStart);
        c.add(Calendar.DAY_OF_YEAR,1);
        long dayEnd=c.getTimeInMillis()-1;
        if(dayStart>Db.startOfDay(now)) return; // clock moved back
        if(now>dayEnd+12L*60*60*1000) return;   // too stale to report
        SharedPreferences sp=Prefs.sp(ctx);
        if(sp.getLong(KEY_LAST_SUMMARY_DAY,0)==dayStart) return;
        Db db=Db.get(ctx);
        boolean bn=Prefs.bn(ctx);
        long to=Math.min(now,dayEnd);
        double exp=db.sumBdt(Db.TYPE_EXPENSE,dayStart,to);
        double inc=db.sumBdt(Db.TYPE_INCOME,dayStart,to);
        double monthExp=db.sumBdt(Db.TYPE_EXPENSE,
                Db.startOfMonth(dayStart),
                Math.min(to,Db.endOfMonth(dayStart)));
        boolean isToday=dayStart==Db.startOfDay(now);
        String dateLabel=new java.text.SimpleDateFormat("d MMMM",
                bn?new java.util.Locale("bn","BD"):java.util.Locale.ENGLISH)
                .format(new java.util.Date(dayStart));
        String title=isToday
                ?(bn?"📊 আজকের হিসাব":"📊 Today's summary")
                :(bn?"📊 "+dateLabel+"-এর হিসাব"
                    :"📊 Summary for "+dateLabel);
        String body=(bn?(isToday?"আজ খরচ ":"খরচ "):"Spent ")
                +Prefs.fmtBdt(ctx,exp)
                +(inc>0?(bn?", আয় ":", income ")+Prefs.fmtBdt(ctx,inc):"")
                +(bn?"। এই মাসে মোট খরচ " :". This month: ")
                +Prefs.fmtBdt(ctx,monthExp);
        // Claim the day durably before notifying (no duplicates
        // from alarm + catch-up + hour-change re-arm).
        if(!sp.edit().putLong(KEY_LAST_SUMMARY_DAY,dayStart).commit())
            return;
        try{ db.addNotif(title,body); }
        catch(Exception e){
            sp.edit().remove(KEY_LAST_SUMMARY_DAY).commit();
            return;
        }
        notify(ctx,3_900_000,title,body);
    }

    /** System notification (in-app entry is added by callers). Silent
     *  when permission is missing — the in-app list still has it. */
    static void notify(Context ctx,int id,String title,String body){
        notify(ctx,id,title,body,false);
    }
    /** openRecurring: tap goes to the Monthly Bills screen (mark paid)
     *  instead of the notification list. */
    static void notify(Context ctx,int id,String title,String body,
                       boolean openRecurring){
        try{
            if(Build.VERSION.SDK_INT>=33
                    &&ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                            !=PackageManager.PERMISSION_GRANTED)
                return;
            NotificationManager nm=(NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if(nm==null||!nm.areNotificationsEnabled()) return;
            nm.createNotificationChannel(new NotificationChannel(
                    CH_REMINDERS,"Reminders",NotificationManager.IMPORTANCE_DEFAULT));
            NotificationChannel ch=nm.getNotificationChannel(CH_REMINDERS);
            if(ch!=null&&ch.getImportance()==NotificationManager.IMPORTANCE_NONE)
                return;
            Intent open=new Intent(ctx,MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
            if(openRecurring) open.putExtra(EXTRA_OPEN_RECURRING,true);
            else open.putExtra(EXTRA_OPEN_NOTIFICATIONS,true);
            PendingIntent pi=PendingIntent.getActivity(ctx,id,open,
                    PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            nm.notify(id,new Notification.Builder(ctx,CH_REMINDERS)
                    .setSmallIcon(R.drawable.ic_stat_expense)
                    .setContentTitle(title).setContentText(body)
                    .setStyle(new Notification.BigTextStyle().bigText(body))
                    .setContentIntent(pi).setAutoCancel(true).build());
        }catch(Exception ignored){}
    }
}
