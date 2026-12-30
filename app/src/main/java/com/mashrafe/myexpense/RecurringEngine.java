package com.mashrafe.myexpense;

import android.content.Context;

import java.util.ArrayList;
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
    public static synchronized int processDue(Context ctx){
        Db db=Db.get(ctx);
        long now=System.currentTimeMillis();
        int created=0;
        for(Db.Recurring r:db.listRecurring()){
            if(r.active==0||r.nextDate<=0||r.nextDate>now) continue;
            Db.Account acc=db.getAccount(r.accountId);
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
                    created++;
                }
                due+=Math.max(1,r.periodDays)*DAY_MS;
                guard++;
            }
            r.nextDate=due;
            db.updateRecurring(r);
        }
        if(created>0){
            boolean bn=Prefs.bn(ctx);
            db.addNotif(bn?"🔁 নিয়মিত হিসাব যোগ হয়েছে":"🔁 Recurring entries added",
                    bn?Prefs.num(ctx,created)+"টি নিয়মিত আয়/খরচ নিজে থেকে যোগ হয়েছে।"
                      :created+" recurring entr"+(created==1?"y was":"ies were")
                            +" added automatically.");
            try{ ExpenseWidget.updateAll(ctx); }catch(Exception ignored){}
        }
        return created;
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
