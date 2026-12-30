package com.mashrafe.myexpense;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Home-screen widget: this month's expense total (BDT) + income,
 * with a quick-add button. Tap body = open app; tap "+ যোগ করুন" =
 * open MainActivity with extra EXTRA_QUICK_ADD ("quick_add")=true
 * (also handle it in onNewIntent). Call updateAll(ctx) after any
 * txn change.
 *
 * - Work runs on a single background thread (coalesced), never on
 *   the broadcast/main thread: accountBalance() scans transactions
 *   per account, which does not belong in onUpdate's time budget.
 * - Foreign-currency money with NO known BDT rate is never silently
 *   dropped or counted 1:1: it is excluded from the totals and the
 *   widget says so ("⚠️ USD rate নেই — হিসাবের বাইরে"), so the total
 *   is never presented as complete when it is not.
 * - onUpdate only touches widget ids that really belong to this
 *   provider (the receiver is exported for the widget host, so a
 *   faked APPWIDGET_UPDATE with foreign ids must do nothing).
 */
public class ExpenseWidget extends AppWidgetProvider {
    public static final String EXTRA_QUICK_ADD="quick_add";

    private static final ExecutorService EXEC=
            Executors.newSingleThreadExecutor(r->{
                Thread t=new Thread(r,"expense-widget");
                t.setDaemon(true);
                return t;
            });
    private static boolean queued=false;
    private static Context queuedCtx=null;

    @Override public void onUpdate(Context ctx,AppWidgetManager mgr,int[] ids){
        // Validate ids against our own provider before any DB work.
        try{
            int[] mine=mgr.getAppWidgetIds(
                    new ComponentName(ctx,ExpenseWidget.class));
            java.util.Set<Integer> own=new java.util.HashSet<>();
            for(int id:mine) own.add(id);
            boolean any=false;
            for(int id:ids) if(own.contains(id)){ any=true; break; }
            if(!any) return;
        }catch(Exception ignored){
            return;
        }
        updateAll(ctx);
    }

    public static void updateAll(Context ctx){ updateAllNow(ctx); }

    /** Queue a refresh (coalesced: bursts become one refresh). The
     *  RemoteViews are applied from the background thread, which
     *  AppWidgetManager allows; callers never block on DB sums. */
    public static void updateAllNow(Context ctx){
        if(ctx==null) return;
        final Context app=ctx.getApplicationContext();
        synchronized(ExpenseWidget.class){
            queuedCtx=app;
            if(queued) return; // pending run will use the latest ctx
            queued=true;
        }
        EXEC.execute(()->{
            Context c;
            synchronized(ExpenseWidget.class){
                c=queuedCtx; queuedCtx=null; queued=false;
            }
            if(c==null) return;
            try{
                AppWidgetManager mgr=AppWidgetManager.getInstance(c);
                int[] ids=mgr.getAppWidgetIds(
                        new ComponentName(c,ExpenseWidget.class));
                for(int id:ids){
                    try{ updateOne(c,mgr,id); }
                    catch(Exception ignored){ /* one widget must not
                        stop the others from refreshing */ }
                }
            }catch(Exception ignored){}
        });
    }

    /** BDT amount in the chosen main currency when a rate exists. */
    private static String fmtMain(Context ctx,double bdt){
        String main=Prefs.currency(ctx);
        if("BDT".equals(main)) return Prefs.fmtBdt(ctx,bdt);
        double r=CurrencyRates.rateBdt(ctx,main);
        if(r<=0) return Prefs.fmtBdt(ctx,bdt); // flagged by caller
        double v=bdt/r;
        String sym=Prefs.currencySymbol(main);
        return (v<0?"-":"")+(sym.endsWith(" ")
                ?Prefs.num(ctx,Prefs.fmtAmount(Math.abs(v)))+" "+main
                :sym+Prefs.num(ctx,Prefs.fmtAmount(Math.abs(v)))+" "+main);
    }

    private static void updateOne(Context ctx,AppWidgetManager mgr,int id){
        boolean bn=Prefs.bn(ctx);
        long now=System.currentTimeMillis();
        long from=Db.startOfMonth(now);
        double exp=0,inc=0;
        // Currencies whose money could not be converted (no rate).
        Set<String> unrated=new TreeSet<>();
        try{
            // Recompute instead of Db.sumBdt: sumBdt counts a foreign
            // txn with rate<=0 at 1:1 BDT, which is silently wrong.
            for(Db.Txn t:Db.get(ctx).listTxns(from,now)){
                boolean isExp=Db.TYPE_EXPENSE.equals(t.type);
                boolean isInc=Db.TYPE_INCOME.equals(t.type);
                if(!isExp&&!isInc) continue;
                String cur=t.currency==null?"BDT"
                        :t.currency.trim().toUpperCase(Locale.US);
                double bdt;
                if(cur.isEmpty()||"BDT".equals(cur)){
                    bdt=t.amount;
                }else if(t.rate>0){
                    bdt=t.amount*t.rate;
                }else{
                    if(t.amount!=0) unrated.add(cur);
                    continue; // excluded, and flagged below
                }
                if(isExp) exp+=bdt; else inc+=bdt;
            }
        }catch(Exception ignored){}
        String month=new SimpleDateFormat("MMMM yyyy",
                bn?new Locale("bn","BD"):Locale.ENGLISH)
                .format(Calendar.getInstance().getTime());
        RemoteViews v=new RemoteViews(ctx.getPackageName(),R.layout.widget_expense);
        String wtype=Prefs.sp(ctx).getString("widget_type","expense");
        if(!Gold.isGold(ctx)) wtype="expense"; // premium types need Gold
        double bal=0;
        try{ for(Db.Account a:Db.get(ctx).listAccounts()){
            if(a.hidden!=0) continue;
            double b=Db.get(ctx).accountBalance(a.id);
            String cur=a.currency==null?"BDT"
                    :a.currency.trim().toUpperCase(Locale.US);
            if(cur.isEmpty()||"BDT".equals(cur)) bal+=b;
            else{
                double r=CurrencyRates.rateBdt(ctx,cur);
                if(r>0) bal+=b*r;
                else if(b!=0) unrated.add(cur); // excluded, flagged
            }
        } }catch(Exception ignored){}
        // Main display currency itself unrated: amounts fall back to
        // BDT in fmtMain — say so instead of silently switching unit.
        String main=Prefs.currency(ctx);
        boolean mainUnrated=!"BDT".equals(main)
                &&CurrencyRates.rateBdt(ctx,main)<=0;
        boolean priv=Prefs.sp(ctx).getBoolean("balance_hidden",false)
                ||(Gold.isGold(ctx)&&Prefs.sp(ctx).getBoolean("privacy_mode",false));
        if(priv){ bal=0; exp=0; inc=0; unrated.clear(); mainUnrated=false; }
        String warn="";
        if(!unrated.isEmpty()){
            StringBuilder sb=new StringBuilder();
            for(String cur:unrated){
                if(sb.length()>0) sb.append(", ");
                sb.append(cur);
            }
            warn=bn?" ⚠️ "+sb+" rate নেই, হিসাবের বাইরে"
                    :" ⚠️ no "+sb+" rate, excluded";
        }else if(mainUnrated){
            warn=bn?" ⚠️ "+main+" rate নেই, ৳-তে দেখানো হচ্ছে"
                    :" ⚠️ no "+main+" rate, showing ৳";
        }
        String mask=priv?"৳••••":null;
        if("balance".equals(wtype)){
            v.setTextViewText(R.id.widget_month,bn?"মোট Balance":"Total balance");
            v.setTextViewText(R.id.widget_total,mask!=null?mask:fmtMain(ctx,bal));
            v.setTextViewText(R.id.widget_income,(bn?"এ মাসে খরচ ":"Spent ")+(mask!=null?mask:fmtMain(ctx,exp))+warn);
        }else if("both".equals(wtype)){
            v.setTextViewText(R.id.widget_month,(bn?"খরচ • Balance • ":"Expense • Balance • ")+month);
            v.setTextViewText(R.id.widget_total,(mask!=null?mask:fmtMain(ctx,exp))+" • "+(mask!=null?mask:fmtMain(ctx,bal)));
            v.setTextViewText(R.id.widget_income,(bn?"আয় ":"Income ")+(mask!=null?mask:fmtMain(ctx,inc))+warn);
        }else{
            v.setTextViewText(R.id.widget_month,
                    (bn?"এই মাসের খরচ • ":"This month • ")+month);
            v.setTextViewText(R.id.widget_total,mask!=null?mask:fmtMain(ctx,exp));
            v.setTextViewText(R.id.widget_income,
                    (bn?"আয় ":"Income ")+(mask!=null?mask:fmtMain(ctx,inc))+warn);
        }
        v.setTextViewText(R.id.widget_add,bn?"+ যোগ করুন":"+ Add");

        Intent open=new Intent(ctx,MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        v.setOnClickPendingIntent(R.id.widget_root,
                PendingIntent.getActivity(ctx,401,open,
                        PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));
        Intent add=new Intent(ctx,MainActivity.class);
        add.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        add.putExtra(EXTRA_QUICK_ADD,true);
        v.setOnClickPendingIntent(R.id.widget_add,
                PendingIntent.getActivity(ctx,402,add,
                        PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE));
        mgr.updateAppWidget(id,v);
    }
}
