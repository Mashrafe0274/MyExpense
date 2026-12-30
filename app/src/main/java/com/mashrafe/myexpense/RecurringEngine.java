package com.mashrafe.myexpense;

import android.content.Context;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * Turns due Recurring items into real transactions.
 * Call processDue(ctx) on app open, boot and from the daily reminder
 * alarm. Safe to call repeatedly: nextDate is advanced past "now" in
 * the same pass, so a second call creates nothing.
 */
public class RecurringEngine {
    private static final long DAY_MS=24L*60*60*1000;
    /** Safety cap per item per pass (a daily item left for a year). */
    private static final int MAX_PER_ITEM=400;

    /**
     * Create txns for every active recurring item whose nextDate has
     * arrived (catching up missed periods, each txn dated its due
     * date), advance nextDate, and log one in-app notification if any
     * were created. Amount is in the account's currency; rate comes
     * from Prefs.rateFor (1 for BDT). Items whose account was deleted
     * are advanced without creating a txn (never stuck in a loop).
     * @return number of transactions created.
     */
    /** Next due date after {@code due}. Monthly (30), quarterly (90)
     *  and yearly (365) advance by calendar months keeping the anchor
     *  day: Jan 31 -> Feb 28 -> Mar 31 (no drift). Other periods are
     *  plain day counts. */
    public static long advance(long due,int periodDays,int anchorDay){
        int months=periodDays==30?1:periodDays==90?3:periodDays==365?12:0;
        if(months==0) return due+Math.max(1,periodDays)*DAY_MS;
        Calendar c=Calendar.getInstance(); c.setTimeInMillis(due);
        int anchor=anchorDay>=1&&anchorDay<=31?anchorDay
                :c.get(Calendar.DAY_OF_MONTH);
        c.set(Calendar.DAY_OF_MONTH,1);
        c.add(Calendar.MONTH,months);
        c.set(Calendar.DAY_OF_MONTH,
                Math.min(anchor,c.getActualMaximum(Calendar.DAY_OF_MONTH)));
        return c.getTimeInMillis();
    }

    public static synchronized int processDue(Context ctx){
        Db db=Db.get(ctx);
        long now=System.currentTimeMillis();
        int[] created={0};
        // v1.9 atomic: all catch-up txns + nextDate advances + notif
        // commit together or not at all (no duplicates after a crash).
        db.inTransaction(()->{
        for(Db.Recurring r:db.listRecurring()){
            // v3.2: monthly bills are reminder-only — never auto-post;
            // the user marks them paid (expense added then).
            if(r.isBill()) continue;
            if(r.active==0||r.nextDate<=0||r.nextDate>now) continue;
            Db.Account acc=db.getAccount(r.accountId);
            if(r.anchorDay<=0){
                Calendar c=Calendar.getInstance();
                c.setTimeInMillis(r.nextDate);
                r.anchorDay=c.get(Calendar.DAY_OF_MONTH);
            }
            long due=r.nextDate;
            int guard=0;
            while(due<=now&&guard<MAX_PER_ITEM){
                if(acc!=null&&r.amount>0){
                    Db.Txn t=new Db.Txn();
                    t.type=r.type; t.amount=r.amount;
                    t.currency=acc.currency;
                    t.rate=Prefs.rateFor(ctx,acc.currency);
                    t.accountId=r.accountId; t.categoryId=r.categoryId;
                    t.date=due; t.note=r.note;
                    db.addTxn(t);
                    created[0]++;
                }
                due=advance(due,r.periodDays,r.anchorDay);
                guard++;
            }
            r.nextDate=due;
            db.updateRecurring(r);
        }
        if(created[0]>0){
            boolean bn=Prefs.bn(ctx);
            db.addNotif(bn?"🔁 নিয়মিত হিসাব যোগ হয়েছে":"🔁 Recurring entries added",
                    bn?Prefs.num(ctx,created[0])+"টি নিয়মিত আয়/খরচ নিজে থেকে যোগ হয়েছে।"
                      :created[0]+" recurring entr"+(created[0]==1?"y was":"ies were")
                            +" added automatically.");
        }
        });
        if(created[0]>0){
            try{ ExpenseWidget.updateAll(ctx); }catch(Exception ignored){}
        }
        return created[0];
    }

    /** Active recurring items due within the next {@code days} days
     *  (including overdue), soonest first — for bill reminders. */
    public static List<Db.Recurring> upcoming(Context ctx,int days){
        long limit=System.currentTimeMillis()+Math.max(0,days)*DAY_MS;
        List<Db.Recurring> out=new ArrayList<>();
        for(Db.Recurring r:Db.get(ctx).listRecurring())
            if(r.active!=0&&r.nextDate>0&&r.nextDate<=limit) out.add(r);
        return out;
    }

    /** Debts with money still owed and a due date within {@code days}. */
    public static List<Db.Debt> debtsDueSoon(Context ctx,int days){
        long limit=System.currentTimeMillis()+Math.max(0,days)*DAY_MS;
        List<Db.Debt> out=new ArrayList<>();
        for(Db.Debt d:Db.get(ctx).listDebts())
            if(d.dueDate>0&&d.dueDate<=limit&&d.paid<d.total) out.add(d);
        return out;
    }
}
