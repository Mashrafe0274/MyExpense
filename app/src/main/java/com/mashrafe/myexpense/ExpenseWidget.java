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

/**
 * Home-screen widget: this month's expense total (BDT) + income,
 * with a quick-add button. Tap body = open app; tap "+ যোগ করুন" =
 * open MainActivity with extra EXTRA_QUICK_ADD ("quick_add")=true
 * (also handle it in onNewIntent). Call updateAll(ctx) after any
 * txn change; updateAllNow is the same (cheap DB sum, no throttle).
 */
public class ExpenseWidget extends AppWidgetProvider {
    public static final String EXTRA_QUICK_ADD="quick_add";

    @Override public void onUpdate(Context ctx,AppWidgetManager mgr,int[] ids){
        for(int id:ids) updateOne(ctx,mgr,id);
    }

    public static void updateAll(Context ctx){ updateAllNow(ctx); }
    public static void updateAllNow(Context ctx){
        try{
            AppWidgetManager mgr=AppWidgetManager.getInstance(ctx);
            int[] ids=mgr.getAppWidgetIds(
                    new ComponentName(ctx,ExpenseWidget.class));
            for(int id:ids) updateOne(ctx,mgr,id);
        }catch(Exception ignored){}
    }

    /** BDT amount in the chosen main currency when a rate exists. */
    private static String fmtMain(Context ctx,double bdt){
        String main=Prefs.currency(ctx);
        if("BDT".equals(main)) return Prefs.fmtBdt(ctx,bdt);
        double r=CurrencyRates.rateBdt(ctx,main);
        if(r<=0) return Prefs.fmtBdt(ctx,bdt);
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
        try{
            Db db=Db.get(ctx);
            exp=db.sumBdt(Db.TYPE_EXPENSE,from,now);
            inc=db.sumBdt(Db.TYPE_INCOME,from,now);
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
            String cur=a.currency==null?"BDT":a.currency;
            if("BDT".equals(cur)) bal+=b;
            else { double r=CurrencyRates.rateBdt(ctx,cur); if(r>0) bal+=b*r; }
        } }catch(Exception ignored){}
        boolean priv=Prefs.sp(ctx).getBoolean("balance_hidden",false)
                ||(Gold.isGold(ctx)&&Prefs.sp(ctx).getBoolean("privacy_mode",false));
        if(priv){ bal=0; exp=0; inc=0; }
        String mask=priv?"৳••••":null;
        if("balance".equals(wtype)){
            v.setTextViewText(R.id.widget_month,bn?"মোট Balance":"Total balance");
            v.setTextViewText(R.id.widget_total,mask!=null?mask:fmtMain(ctx,bal));
            v.setTextViewText(R.id.widget_income,(bn?"এ মাসে খরচ ":"Spent ")+(mask!=null?mask:fmtMain(ctx,exp)));
        }else if("both".equals(wtype)){
            v.setTextViewText(R.id.widget_month,(bn?"খরচ • Balance • ":"Expense • Balance • ")+month);
            v.setTextViewText(R.id.widget_total,(mask!=null?mask:fmtMain(ctx,exp))+" • "+(mask!=null?mask:fmtMain(ctx,bal)));
            v.setTextViewText(R.id.widget_income,(bn?"আয় ":"Income ")+(mask!=null?mask:fmtMain(ctx,inc)));
        }else{
            v.setTextViewText(R.id.widget_month,
                    (bn?"এই মাসের খরচ • ":"This month • ")+month);
            v.setTextViewText(R.id.widget_total,mask!=null?mask:fmtMain(ctx,exp));
            v.setTextViewText(R.id.widget_income,
                    (bn?"আয় ":"Income ")+(mask!=null?mask:fmtMain(ctx,inc)));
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
