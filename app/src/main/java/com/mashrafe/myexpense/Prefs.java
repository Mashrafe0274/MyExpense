package com.mashrafe.myexpense;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/**
 * SharedPreferences ("settings") + language/theme/money formatting helpers.
 * Same conventions as My Step Counter: Bangla by default, appearance
 * dark/mid/light/system (default dark, dark-green), accent colours,
 * text size small/normal/large/xlarge. Nothing personal is pre-filled:
 * name() is "" and currency defaults to BDT only as a unit choice.
 */
public class Prefs {
    public static SharedPreferences sp(Context c){
        return c.getSharedPreferences("settings",Context.MODE_PRIVATE);
    }

    // ---------- language ----------
    /** True = Bangla (default). Stored as "lang" = "bn" | "en". */
    public static boolean bn(Context c){ return !"en".equals(sp(c).getString("lang","bn")); }
    public static void setBn(Context c,boolean bangla){
        sp(c).edit().putString("lang",bangla?"bn":"en").apply();
    }
    /** Pick Bangla/English text by current language. */
    public static String t(Context c,String bangla,String english){
        return bn(c)?bangla:english;
    }
    private static final String BN_DIGITS="০১২৩৪৫৬৭৮৯";
    /** Convert ASCII digits in s to Bangla digits (always). */
    public static String toBnDigits(String s){
        if(s==null) return "";
        StringBuilder b=new StringBuilder(s.length());
        for(int i=0;i<s.length();i++){
            char ch=s.charAt(i);
            b.append(ch>='0'&&ch<='9'?BN_DIGITS.charAt(ch-'0'):ch);
        }
        return b.toString();
    }
    /** Digits in the app language (Bangla digits in Bangla mode). */
    public static String num(Context c,String s){ return bn(c)?toBnDigits(s):s; }
    public static String num(Context c,long v){ return num(c,String.valueOf(v)); }

    // ---------- theme ----------
    /** Raw appearance setting: "dark" (default) | "mid" | "light" | "system". */
    public static String appearance(Context c){
        String a=sp(c).getString("appearance","dark");
        return a==null?"dark":a;
    }
    public static void setAppearance(Context c,String a){
        sp(c).edit().putString("appearance",a==null?"dark":a).apply();
    }
    /** Resolved theme: "dark" | "mid" | "light" (system resolved). */
    public static String theme(Context c){
        String a=appearance(c);
        if("system".equals(a)){
            boolean sysDark=(c.getResources().getConfiguration().uiMode
                    &Configuration.UI_MODE_NIGHT_MASK)
                    ==Configuration.UI_MODE_NIGHT_YES;
            return sysDark?"dark":"light";
        }
        return ("mid".equals(a)||"light".equals(a))?a:"dark";
    }
    /** True for dark AND mid (both need light text / dark dialogs). */
    public static boolean isDark(Context c){ return !"light".equals(theme(c)); }
    /** Legacy-style helper (Step Counter Prefs.dark). */
    public static boolean dark(Context c){ return isDark(c); }

    public static int bgColor(Context c){
        switch(theme(c)){
            case "mid":   return Color.parseColor("#0A2418");
            case "light": return Color.parseColor("#FAF3E1");
            default:      return Color.parseColor("#02140C");
        }
    }
    public static int cardColor(Context c){
        switch(theme(c)){
            case "mid":   return Color.parseColor("#113A28");
            case "light": return Color.parseColor("#FFFFFF");
            default:      return Color.parseColor("#07301E");
        }
    }
    public static int borderColor(Context c){
        if("plain".equals(sp(c).getString("bgdesign","classic"))) return cardColor(c);
        switch(theme(c)){
            case "mid":   return Color.parseColor("#B9973F");
            case "light": return Color.parseColor("#D9B45B");
            default:      return Color.parseColor("#A8842C");
        }
    }
    public static int textColor(Context c){
        switch(theme(c)){
            case "mid":   return Color.parseColor("#FFF8E7");
            case "light": return Color.parseColor("#123524");
            default:      return Color.parseColor("#FFF8E7");
        }
    }
    public static int mutedColor(Context c){
        switch(theme(c)){
            case "mid":   return Color.parseColor("#CFC09E");
            case "light": return Color.parseColor("#5C5A3A");
            default:      return Color.parseColor("#C9BFA3");
        }
    }
    /** Raw accent setting: green (default) | blue | purple | orange | pink. */
    public static String accent(Context c){
        String a=sp(c).getString("accent","gold");
        return a==null?"gold":a;
    }
    public static void setAccent(Context c,String a){
        sp(c).edit().putString("accent",a==null?"gold":a).apply();
    }
    public static int accentColor(Context c){
        String a=accent(c);
        if(a.startsWith("custom:")){
            try{ return Color.parseColor(a.substring(7)); }catch(Exception ignored){}
        }
        switch(a){
            case "blue":   return Color.parseColor("#0EA5E9");
            case "purple": return Color.parseColor("#8B5CF6");
            case "orange": return Color.parseColor("#F97316");
            case "pink":   return Color.parseColor("#EC4899");
            case "green":  return Color.parseColor("#22C55E");
            default:       return Color.parseColor("#D4AF37");
        }
    }
    /** Brighter accent for text/icons on the current background. */
    public static int accent2Color(Context c){
        boolean dark=isDark(c);
        String a=accent(c);
        if(a.startsWith("custom:")){
            try{ return Color.parseColor(a.substring(7)); }catch(Exception ignored){}
        }
        switch(a){
            case "blue":   return Color.parseColor(dark?"#38BDF8":"#0369A1");
            case "purple": return Color.parseColor(dark?"#A78BFA":"#6D28D9");
            case "orange": return Color.parseColor(dark?"#FB923C":"#C2410C");
            case "pink":   return Color.parseColor(dark?"#F472B6":"#BE185D");
            case "green":  return Color.parseColor(dark?"#4ADE80":"#16A34A");
            default:       return Color.parseColor(dark?"#E8C766":"#9A7B12");
        }
    }
    /** Text colour on a filled accent surface. */
    public static int onAccentColor(Context c){ return Color.WHITE; }
    /** Income green / expense red, readable in every theme. */
    public static int incomeColor(Context c){
        return Color.parseColor(isDark(c)?"#4ADE80":"#15803D");
    }
    public static int expenseColor(Context c){
        return Color.parseColor(isDark(c)?"#F87171":"#DC2626");
    }

    /** Text-size multiplier: small .88 / normal 1 / large 1.16 / xlarge 1.30. */
    public static float textScale(Context c){
        String t=sp(c).getString("textsize","normal");
        return "small".equals(t)?0.88f:("large".equals(t)?1.16f:("xlarge".equals(t)?1.30f:1.0f));
    }
    /** Font setting: "sans" (default) | "serif" | "rounded" (UI maps to Typeface). */
    public static String font(Context c){
        String f=sp(c).getString("font","sans");
        return f==null?"sans":f;
    }

    // ---------- profile / money ----------
    /** User's own name, "" until they enter it (never pre-filled). */
    public static String name(Context c){
        String n=sp(c).getString("name","");
        return n==null?"":n.trim();
    }
    public static boolean isNameSet(Context c){ return !name(c).isEmpty(); }
    /** Home/reporting currency code, default "BDT". */
    public static String currency(Context c){
        String cur=sp(c).getString("currency","BDT");
        return cur==null||cur.trim().isEmpty()?"BDT":cur.trim().toUpperCase(Locale.US);
    }
    /**
     * Stored BDT-per-1-unit rate for a foreign currency (1 for BDT, and 1
     * while the user has not entered a rate — callers that convert should
     * prompt for a rate instead of silently trusting 1 for non-BDT).
     */
    public static double rateFor(Context c,String currency){
        if(currency==null||"BDT".equalsIgnoreCase(currency.trim())) return 1.0;
        float r=sp(c).getFloat("rate_"+currency.trim().toUpperCase(Locale.US),0f);
        return r>0?r:1.0;
    }
    public static boolean hasRate(Context c,String currency){
        if(currency==null||"BDT".equalsIgnoreCase(currency.trim())) return true;
        return sp(c).getFloat("rate_"+currency.trim().toUpperCase(Locale.US),0f)>0;
    }
    public static void setRate(Context c,String currency,double rate){
        if(currency==null||rate<=0) return;
        sp(c).edit().putFloat("rate_"+currency.trim().toUpperCase(Locale.US),(float)rate).apply();
    }
    public static String currencySymbol(String currency){
        if(currency==null) return "৳";
        switch(currency.trim().toUpperCase(Locale.US)){
            case "BDT": return "৳";
            case "USD": return "$";
            case "EUR": return "€";
            case "GBP": return "£";
            case "INR": return "₹";
            case "JPY": return "¥";
            default:    return currency.trim().toUpperCase(Locale.US)+" ";
        }
    }
    /** "1,250" / "1,250.50" (2 decimals only when there are paisa/cents). */
    public static String fmtAmount(double amount){
        DecimalFormatSymbols sym=new DecimalFormatSymbols(Locale.US);
        boolean whole=Math.abs(amount-Math.rint(amount))<0.005;
        DecimalFormat df=new DecimalFormat(whole?"#,##0":"#,##0.00",sym);
        return df.format(amount);
    }
    /** e.g. "৳১,২৫০" in Bangla mode, "৳1,250" in English. Negative: "-৳500". */
    public static String fmtMoney(Context c,double amount,String currency){
        String sign=amount<0?"-":"";
        return sign+currencySymbol(currency)+num(c,fmtAmount(Math.abs(amount)));
    }
    public static String fmtBdt(Context c,double amount){
        return fmtMoney(c,amount,"BDT");
    }

    // ---------- lock / notifications ----------
    /** Optional biometric/PIN app lock (off by default; UI enforces it). */
    public static boolean lockEnabled(Context c){
        return sp(c).getBoolean("lock_enabled",false);
    }
    public static void setLockEnabled(Context c,boolean on){
        sp(c).edit().putBoolean("lock_enabled",on).apply();
    }
    /** Bill / recurring / debt-due reminders (default ON). */
    public static boolean notifBills(Context c){
        return sp(c).getBoolean("notif_bills",true);
    }
    /** Daily expense summary notification (default OFF). */
    public static boolean notifSummary(Context c){
        return sp(c).getBoolean("notif_summary",false);
    }
    /** Hour (0-23) of the daily summary, default 21 (9:00 pm). */
    public static int summaryHour(Context c){
        int h=sp(c).getInt("summary_hour",21);
        return h>=0&&h<=23?h:21;
    }
    /** Days before a bill/debt due date to remind, default 3. */
    public static int billRemindDays(Context c){
        int d=sp(c).getInt("bill_remind_days",3);
        return d>=0&&d<=30?d:3;
    }
}
