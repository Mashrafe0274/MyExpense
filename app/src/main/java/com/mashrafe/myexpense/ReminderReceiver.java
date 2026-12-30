package com.mashrafe.myexpense;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.Calendar;
import java.util.List;

/**
 * Daily alarms (inexact, battery-friendly):
 * - 9:00 am "bills": process due recurring entries, remind about
 *   upcoming bills/debts and exceeded budgets, run auto-backup if due.
 *   Always scheduled (recurring must post even if notifications off);
 *   the notifications themselves respect Prefs.notifBills.
 * - summary hour (default 9:00 pm) "summary": today's expense/income,
 *   only while Prefs.notifSummary is on.
 * Each reminder is sent once per due date (dedupe keys in prefs) and
 * also written to the in-app notification list (Db.addNotif).
 * Tap opens MainActivity with extra EXTRA_OPEN_NOTIFICATIONS.
 */
public class ReminderReceiver extends BroadcastReceiver {
    public static final String EXTRA_KIND="kind";
    public static final String KIND_BILLS="bills";
    public static final String KIND_SUMMARY="summary";
    public static final String EXTRA_OPEN_NOTIFICATIONS="open_notifications";
    public static final String EXTRA_OPEN_RECURRING="open_recurring";
    public static final String CH_REMINDERS="reminders";

    private static final int REQ_BILLS=301,REQ_SUMMARY=302;

    /** (Re)schedule both daily alarms. Call on app open, boot, and
     *  whenever reminder settings change. */
    public static void scheduleAll(Context ctx){
        AlarmManager am=(AlarmManager)ctx.getSystemService(Context.ALARM_SERVICE);
        if(am==null) return;
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP,nextAt(9,0),
                AlarmManager.INTERVAL_DAY,pending(ctx,REQ_BILLS,KIND_BILLS));
        PendingIntent summary=pending(ctx,REQ_SUMMARY,KIND_SUMMARY);
        if(Prefs.notifSummary(ctx)){
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP,
                    nextAt(Prefs.summaryHour(ctx),0),
                    AlarmManager.INTERVAL_DAY,summary);
        }else{
            am.cancel(summary);
        }
    }
    private static PendingIntent pending(Context ctx,int req,String kind){
        Intent i=new Intent(ctx,ReminderReceiver.class);
        i.putExtra(EXTRA_KIND,kind);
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
        final Context app=ctx.getApplicationContext();
        final PendingResult result=goAsync();
        new Thread(()->{
            try{
                if(KIND_SUMMARY.equals(kind)) sendSummary(app);
                else{
                    try{ RecurringEngine.processDue(app); }catch(Exception ignored){}
                    if(Prefs.notifBills(app)) checkBills(app);
                    try{ checkZakat(app); }catch(Exception ignored){}
                    try{
                        if(BackupUtil.isAutoBackupDue(app)) BackupUtil.writeAutoBackup(app);
                    }catch(Exception ignored){}
                    try{ ExpenseWidget.updateAll(app); }catch(Exception ignored){}
                }
            }catch(Exception ignored){
            }finally{
                result.finish();
            }
        }).start();
    }

    private void checkBills(Context ctx){
        Db db=Db.get(ctx);
        boolean bn=Prefs.bn(ctx);
        SharedPreferences sp=Prefs.sp(ctx);
        int days=Prefs.billRemindDays(ctx);
        long now=System.currentTimeMillis();

        // Monthly bills (v3.2) use their own remindDays (up to 7);
        // plain recurring uses the global setting.
        for(Db.Recurring r:RecurringEngine.upcoming(ctx,Math.max(days,7))){
            long signedDays=(Db.startOfDay(r.nextDate)-Db.startOfDay(now))
                    /(24L*60*60*1000);
            if(r.isBill()){
                if(signedDays>Math.max(0,r.remindDays)) continue;
            }else if(signedDays>days) continue;
            // Before due: once per due date. Due/overdue bill: every
            // morning until marked paid (key includes today).
            String key="bill_notified_"+r.id+"_"+r.nextDate
                    +(r.isBill()&&signedDays<=0?"_"+Db.startOfDay(now):"");
            if(sp.getBoolean(key,false)) continue;
            Db.Category cat=r.categoryId>0?db.getCategory(r.categoryId):null;
            String what=!r.note.isEmpty()?r.note
                    :(cat!=null?cat.icon+" "+cat.name
                    :(bn?"নিয়মিত বিল":"Recurring bill"));
            Db.Account acc=db.getAccount(r.accountId);
            String money=Prefs.fmtMoney(ctx,r.amount,acc!=null?acc.currency:"BDT");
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
            db.addNotif(title,body);
            notify(ctx,1000+(int)(r.id%500),title,body,r.isBill());
            sp.edit().putBoolean(key,true).apply();
        }
        for(Db.Debt d:RecurringEngine.debtsDueSoon(ctx,days)){
            String key="debt_notified_"+d.id+"_"+d.dueDate;
            if(sp.getBoolean(key,false)) continue;
            double left=Math.max(0,d.total-d.paid);
            String title=bn?"💳 ঋণের তারিখ কাছাকাছি":"💳 Debt due soon";
            String body=d.name+" — "+(bn?"বাকি ":"left ")+Prefs.fmtBdt(ctx,left);
            db.addNotif(title,body);
            notify(ctx,2000+(int)(d.id%500),title,body);
            sp.edit().putBoolean(key,true).apply();
        }
        // Budget exceeded this month (once per budget per month).
        String month=Db.monthKey(now);
        long from=Db.startOfMonth(now),to=Db.endOfMonth(now);
        for(Db.Budget b:db.listBudgets(month)){
            if(b.amount<=0) continue;
            double spent=db.sumCategoryBdt(b.categoryId,from,to);
            if(spent<b.amount) continue;
            String key="budget_notified_"+b.id+"_"+month;
            if(sp.getBoolean(key,false)) continue;
            Db.Category cat=db.getCategory(b.categoryId);
            String title=bn?"⚠️ Budget শেষ হয়ে গেছে":"⚠️ Budget exceeded";
            String body=(cat!=null?cat.icon+" "+cat.name:"Budget")+" — "
                    +Prefs.fmtBdt(ctx,spent)+" / "+Prefs.fmtBdt(ctx,b.amount);
            db.addNotif(title,body);
            notify(ctx,3000+(int)(b.id%500),title,body);
            sp.edit().putBoolean(key,true).apply();
        }
    }

    /** Hijri zakat reminder (v2.5): once per Hijri year, on the
     *  chosen reminder day (or catch-up before the zakat date). */
    private void checkZakat(Context ctx){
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
        Db.get(ctx).addNotif(title,body);
        notify(ctx,3950,title,body);
        sp.edit().putInt("zakat_reminder_last_year",targetYear).apply();
    }

    private void sendSummary(Context ctx){
        if(!Prefs.notifSummary(ctx)) return;
        Db db=Db.get(ctx);
        boolean bn=Prefs.bn(ctx);
        long now=System.currentTimeMillis();
        long dayFrom=Db.startOfDay(now);
        double exp=db.sumBdt(Db.TYPE_EXPENSE,dayFrom,now);
        double inc=db.sumBdt(Db.TYPE_INCOME,dayFrom,now);
        double monthExp=db.sumBdt(Db.TYPE_EXPENSE,Db.startOfMonth(now),now);
        String title=bn?"📊 আজকের হিসাব":"📊 Today's summary";
        String body=(bn?"আজ খরচ ":"Spent today ")+Prefs.fmtBdt(ctx,exp)
                +(inc>0?(bn?", আয় ":", income ")+Prefs.fmtBdt(ctx,inc):"")
                +(bn?"। এই মাসে মোট খরচ " :". This month: ")
                +Prefs.fmtBdt(ctx,monthExp);
        db.addNotif(title,body);
        notify(ctx,3900,title,body);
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
