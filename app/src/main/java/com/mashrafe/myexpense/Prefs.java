package com.mashrafe.myexpense;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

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

    // ---------- corruption-safe preference reads ----------
    // A wrong-typed value (bad restore, old bug) must never crash the
    // app with ClassCastException; fall back to the default instead.
    public static String safeString(Context c,String key,String def){
        try{ String v=sp(c).getString(key,def); return v==null?def:v; }
        catch(Exception e){ return def; }
    }
    public static int safeInt(Context c,String key,int def){
        try{ return sp(c).getInt(key,def); }catch(Exception e){ return def; }
    }
    public static long safeLong(Context c,String key,long def){
        try{ return sp(c).getLong(key,def); }catch(Exception e){ return def; }
    }
    public static boolean safeBoolean(Context c,String key,boolean def){
        try{ return sp(c).getBoolean(key,def); }catch(Exception e){ return def; }
    }
    public static float safeFloat(Context c,String key,float def){
        try{ return sp(c).getFloat(key,def); }catch(Exception e){ return def; }
    }

    // ---------- language ----------
    /** True = Bangla (default). Stored as "lang" = "bn" | "en". */
    public static boolean bn(Context c){ return !"en".equals(safeString(c,"lang","bn")); }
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
        String a=safeString(c,"appearance","dark");
        return ("dark".equals(a)||"mid".equals(a)||"light".equals(a)
                ||"system".equals(a))?a:"dark";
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
        if("plain".equals(safeString(c,"bgdesign","classic"))) return cardColor(c);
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
        String a=safeString(c,"accent","gold");
        if(a.startsWith("custom:")) return a;
        switch(a){
            case "gold": case "blue": case "purple": case "orange":
            case "pink": case "green": return a;
            default: return "gold";
        }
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
        String t=safeString(c,"textsize","normal");
        return "small".equals(t)?0.88f:("large".equals(t)?1.16f:("xlarge".equals(t)?1.30f:1.0f));
    }
    /** Font setting: "sans" (default) | "serif" | "rounded" (UI maps to Typeface). */
    public static String font(Context c){
        String f=safeString(c,"font","sans");
        return ("serif".equals(f)||"rounded".equals(f))?f:"sans";
    }

    // ---------- profile / money ----------
    /** User's own name, "" until they enter it (never pre-filled). */
    public static String name(Context c){
        return safeString(c,"name","").trim();
    }
    public static boolean isNameSet(Context c){ return !name(c).isEmpty(); }
    /** Home/reporting currency code, default "BDT". */
    public static String currency(Context c){
        String cur=safeString(c,"currency","BDT").trim()
                .toUpperCase(Locale.US);
        return cur.matches("[A-Z0-9]{1,10}")?cur:"BDT";
    }
    /** Normalized currency symbol, or "" if not a plausible symbol. */
    public static String normCurrency(String currency){
        if(currency==null) return "";
        String cur=currency.trim().toUpperCase(Locale.US);
        return cur.matches("[A-Z0-9]{1,10}")?cur:"";
    }
    /**
     * Stored BDT-per-1-unit rate for a foreign currency: 1 for BDT,
     * 0 when NO rate is known. A missing rate must never silently
     * count as 1 (that invents money); callers must handle 0.
     * Stored as a decimal string (rate_d_<SYM>) because float loses
     * whole taka on large crypto rates; the legacy float key
     * (rate_<SYM>) is still written/read for backup compatibility.
     */
    public static double rateFor(Context c,String currency){
        String cur=normCurrency(currency);
        if(cur.isEmpty()) return 0;
        if("BDT".equals(cur)) return 1.0;
        String d=safeString(c,"rate_d_"+cur,"");
        if(!d.isEmpty()){
            try{
                double v=Double.parseDouble(d);
                if(Double.isFinite(v)&&v>0) return v;
            }catch(Exception ignored){}
        }
        float r=safeFloat(c,"rate_"+cur,0f);
        return (Float.isFinite(r)&&r>0)?r:0;
    }
    public static boolean hasRate(Context c,String currency){
        String cur=normCurrency(currency);
        if(cur.isEmpty()) return false;
        if("BDT".equals(cur)) return true;
        return rateFor(c,cur)>0;
    }
    /** @return false for an invalid symbol/rate (nothing stored). */
    public static boolean setRate(Context c,String currency,double rate){
        String cur=normCurrency(currency);
        if(cur.isEmpty()||"BDT".equals(cur)) return false;
        if(!Double.isFinite(rate)||rate<=0||rate>1e15) return false;
        sp(c).edit()
                .putString("rate_d_"+cur,Double.toString(rate))
                .putFloat("rate_"+cur,(float)rate).apply();
        return true;
    }
    public static void removeRate(Context c,String currency){
        String cur=normCurrency(currency);
        if(cur.isEmpty()) return;
        sp(c).edit().remove("rate_"+cur).remove("rate_d_"+cur)
                .remove("rate_time_"+cur).remove("rate_manual_"+cur).apply();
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
    // ---------- money rounding (HALF_UP, the money convention) ----------
    /** Round to {@code scale} decimals, HALF_UP; non-finite -> 0.
     *  Uses the decimal string form so 2.675 rounds to 2.68, not the
     *  binary-double 2.67. */
    public static double roundAmount(double amount,int scale){
        if(!Double.isFinite(amount)) return 0;
        int sc=Math.max(0,Math.min(12,scale));
        try{
            return new BigDecimal(Double.toString(amount))
                    .setScale(sc,RoundingMode.HALF_UP).doubleValue();
        }catch(Exception e){ return 0; }
    }
    /** Round to paisa/cents (2 decimals). */
    public static double roundMoney(double amount){ return roundAmount(amount,2); }
    /** Decimal places kept for a currency: 8 for known crypto, else 2. */
    public static int moneyScale(String currency){
        switch(normCurrency(currency)){
            case "BTC": case "ETH": case "SOL": case "USDT": case "USDC":
            case "BNB": case "XRP": case "DOGE": case "ADA": case "TRX":
            case "TON": case "DOT": case "LTC": case "BCH": case "LINK":
            case "XLM": case "NEAR": case "ARB": case "OP": case "SUI":
            case "PEPE": case "SHIB": case "DAI": case "MATIC":
            case "AVAX": case "ATOM": return 8;
            default: return 2;
        }
    }
    public static double roundForCurrency(double amount,String currency){
        return roundAmount(amount,moneyScale(currency));
    }
    public static boolean isValidMoney(double amount){
        return Double.isFinite(amount)&&Math.abs(amount)<=1e15;
    }
    /** "1,250" / "1,250.50" (2 decimals only when there are paisa/cents). */
    public static String fmtAmount(double amount){
        if(!Double.isFinite(amount)) amount=0;
        amount=roundMoney(amount);
        if(amount==0) amount=0; // never show "-0"
        DecimalFormatSymbols sym=new DecimalFormatSymbols(Locale.US);
        boolean whole=Math.abs(amount-Math.rint(amount))<0.005;
        DecimalFormat df=new DecimalFormat(whole?"#,##0":"#,##0.00",sym);
        df.setRoundingMode(RoundingMode.HALF_UP);
        return df.format(amount);
    }
    /** e.g. "৳১,২৫০" in Bangla mode, "৳1,250" in English. Negative: "-৳500". */
    public static String fmtMoney(Context c,double amount,String currency){
        if(!Double.isFinite(amount)) amount=0;
        String sign=roundMoney(amount)<0?"-":"";
        return sign+currencySymbol(currency)+num(c,fmtAmount(Math.abs(amount)));
    }
    public static String fmtBdt(Context c,double amount){
        return fmtMoney(c,amount,"BDT");
    }

    // ---------- lock / notifications ----------
    /** Optional biometric/PIN app lock (off by default; UI enforces it). */
    public static boolean lockEnabled(Context c){
        return safeBoolean(c,"lock_enabled",false);
    }
    public static void setLockEnabled(Context c,boolean on){
        sp(c).edit().putBoolean("lock_enabled",on).apply();
    }
    /** Bill / recurring / debt-due reminders (default ON). */
    public static boolean notifBills(Context c){
        return safeBoolean(c,"notif_bills",true);
    }
    /** Daily expense summary notification (default OFF). */
    public static boolean notifSummary(Context c){
        return safeBoolean(c,"notif_summary",false);
    }
    /** Hour (0-23) of the daily summary, default 21 (9:00 pm). */
    public static int summaryHour(Context c){
        int h=safeInt(c,"summary_hour",21);
        return h>=0&&h<=23?h:21;
    }
    // ---------- app-lock password hashing (v2: PBKDF2) ----------
    // Legacy installs store pin_hash = hex SHA-256(salt + ":" + pin)
    // with pin_salt — one fast round, cheap to brute-force offline.
    // v2 stores pin_hash = "pbkdf2$<rounds>$<saltB64>$<hashB64>"
    // (PBKDF2-HmacSHA256, 120k rounds) and drops pin_salt.
    // NOTE: MainActivity still verifies with the legacy scheme, so
    // verifyAndMigratePin must only be called once MainActivity uses
    // it for BOTH save and verify — migrating earlier would lock the
    // user out. Until then this is ready-to-adopt, not active.
    public static final int PIN_PBKDF2_ROUNDS=120000;
    public static boolean pinNeedsMigration(Context c){
        String h=safeString(c,"pin_hash","");
        return !h.isEmpty()&&!h.startsWith("pbkdf2$");
    }
    private static byte[] pbkdf2(String pin,byte[] salt,int rounds)
            throws Exception{
        PBEKeySpec spec=new PBEKeySpec(pin.toCharArray(),salt,rounds,256);
        try{
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec).getEncoded();
        }finally{ spec.clearPassword(); }
    }
    /** Store the lock password in v2 form. @return success. */
    public static boolean setPinV2(Context c,String pin){
        if(pin==null||pin.isEmpty()) return false;
        try{
            byte[] salt=new byte[16];
            new SecureRandom().nextBytes(salt);
            String stored="pbkdf2$"+PIN_PBKDF2_ROUNDS+"$"
                    +android.util.Base64.encodeToString(salt,
                            android.util.Base64.NO_WRAP)+"$"
                    +android.util.Base64.encodeToString(
                            pbkdf2(pin,salt,PIN_PBKDF2_ROUNDS),
                            android.util.Base64.NO_WRAP);
            return sp(c).edit().putString("pin_hash",stored)
                    .remove("pin_salt").commit();
        }catch(Exception e){ return false; }
    }
    /** Verify against v2 or legacy hash; on a legacy match, upgrade
     *  the stored hash to v2 in place. Constant-time comparison. */
    public static boolean verifyAndMigratePin(Context c,String pin){
        if(pin==null) return false;
        String stored=safeString(c,"pin_hash","");
        if(stored.isEmpty()) return false;
        try{
            if(stored.startsWith("pbkdf2$")){
                String[] parts=stored.split("\\$");
                if(parts.length!=4) return false;
                int rounds=Integer.parseInt(parts[1]);
                if(rounds<10000||rounds>600000) return false;
                byte[] salt=android.util.Base64.decode(parts[2],
                        android.util.Base64.DEFAULT);
                byte[] want=android.util.Base64.decode(parts[3],
                        android.util.Base64.DEFAULT);
                if(salt.length<8||salt.length>64||want.length!=32)
                    return false;
                return MessageDigest.isEqual(want,pbkdf2(pin,salt,rounds));
            }
            // Legacy: hex SHA-256(salt + ":" + pin)
            String salt=safeString(c,"pin_salt","");
            byte[] out=MessageDigest.getInstance("SHA-256").digest(
                    (salt+":"+pin).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb=new StringBuilder();
            for(byte b:out) sb.append(String.format(Locale.US,"%02x",b));
            boolean ok=MessageDigest.isEqual(
                    stored.getBytes(StandardCharsets.UTF_8),
                    sb.toString().getBytes(StandardCharsets.UTF_8));
            if(ok) setPinV2(c,pin); // transparent upgrade on login
            return ok;
        }catch(Exception e){ return false; }
    }

    /** Days before a bill/debt due date to remind, default 3. */
    public static int billRemindDays(Context c){
        int d=safeInt(c,"bill_remind_days",3);
        return d>=0&&d<=30?d:3;
    }
}
