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
        double bal=0;
        try{ for(Db.Account a:Db.get(ctx).listAccounts()){
            if(a.hidden!=0) continue;
            double b=Db.get(ctx).accountBalance(a.id);
            String cur=a.currency==null?"BDT":a.currency;
            if("BDT".equals(cur)) bal+=b;
            else { double r=CurrencyRates.rateBdt(ctx,cur); if(r>0) bal+=b*r; }
        } }catch(Exception ignored){}
        if(Prefs.sp(ctx).getBoolean("privacy_mode",false)){ bal=0; exp=0; inc=0; }
        String mask=Prefs.sp(ctx).getBoolean("privacy_mode",false)?"৳••••":null;
        if("balance".equals(wtype)){
            v.setTextViewText(R.id.widget_month,bn?"মোট Balance":"Total balance");
            v.setTextViewText(R.id.widget_total,mask!=null?mask:Prefs.fmtBdt(ctx,bal));
            v.setTextViewText(R.id.widget_income,(bn?"এ মাসে খরচ ":"Spent ")+mask!=null?mask:Prefs.fmtBdt(ctx,exp));
        }else if("both".equals(wtype)){
            v.setTextViewText(R.id.widget_month,(bn?"খরচ • Balance • ":"Expense • Balance • ")+month);
            v.setTextViewText(R.id.widget_total,mask!=null?mask:Prefs.fmtBdt(ctx,exp)+" • "+mask!=null?mask:Prefs.fmtBdt(ctx,bal));
            v.setTextViewText(R.id.widget_income,(bn?"আয় ":"Income ")+mask!=null?mask:Prefs.fmtBdt(ctx,inc));
        }else{
            v.setTextViewText(R.id.widget_month,
                    (bn?"এই মাসের খরচ • ":"This month • ")+month);
            v.setTextViewText(R.id.widget_total,mask!=null?mask:Prefs.fmtBdt(ctx,exp));
            v.setTextViewText(R.id.widget_income,
                    (bn?"আয় ":"Income ")+mask!=null?mask:Prefs.fmtBdt(ctx,inc));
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
