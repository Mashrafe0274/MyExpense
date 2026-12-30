package com.mashrafe.myexpense;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SQLite store for My Expense (singleton: Db.get(ctx)).
 *
 * Conventions (MainActivity must follow these):
 * - Txn.type / Category.type / Recurring.type: "expense" | "income"
 *   (Txn also "transfer"). Debt.kind: "borrowed" (আমি ধার নিয়েছি) |
 *   "lent" (আমি ধার দিয়েছি) — free text, those two recommended.
 * - Dates are epoch millis. Budget.month is "yyyy-MM".
 * - Txn.amount is in Txn.currency; Txn.rate = BDT per 1 unit of that
 *   currency (BDT itself: rate=1). BDT value = amount * rate.
 *   Normally currency = the account's currency.
 * - Transfer: amount leaves accountId (in currency); toAccountId is
 *   credited toAmount in toCurrency (v1.9, converted/editable at entry
 *   time). Legacy rows (toAmount<=0): same amount when currencies
 *   match, otherwise the BDT value amount*rate.
 * - accountBalance(id) is in the account's own currency:
 *   opening + income - expense - transfers-out + transfers-in.
 *   Income/expense in a different currency than the account counts at
 *   its BDT value (account assumed BDT in that case).
 * - First create seeds default Bangla categories ONLY: no accounts,
 *   no sample transactions (user rule: nothing personal pre-filled).
 * All methods are synchronized; safe from widget/receivers/UI.
 */
public class Db {
    public static final String TYPE_EXPENSE="expense";
    public static final String TYPE_INCOME="income";
    public static final String TYPE_TRANSFER="transfer";

    // ---------------- models (public fields, plain data) ----------------
    public static class Account{
        public long id; public String name="",type="cash",currency="BDT";
        public double opening;
        public String cardType="",branch="";
        public int color,pinned,hidden;
    }
    public static class Category{
        public long id; public String name="",icon="📦",type=TYPE_EXPENSE;
        public int color;
    }
    public static class Txn{
        public long id; public String type=TYPE_EXPENSE;
        public double amount,rate=1; public String currency="BDT";
        public long accountId,toAccountId,categoryId,date;
        public double toAmount; public String toCurrency="";
        public String note="",member="",receipt="";
    }
    public static class Budget{
        public long id,categoryId; public double amount; public String month="";
    }
    public static class Recurring{
        public long id; public String type=TYPE_EXPENSE; public double amount;
        public long accountId,categoryId; public String note="";
        public int periodDays=30; public long nextDate; public int active=1;
        /** Day-of-month anchor for monthly/quarterly/yearly (31 -> Feb 28
         *  -> Mar 31, no drift). 0 = derive from nextDate. */
        public int anchorDay;
        /** v3.2 monthly bill reminder: billType key ("internet",
         *  "electricity", ... "other"; "" = plain recurring),
         *  autoPost 0 = reminder-only bill (never auto-posted; the
         *  user taps Mark Paid), remindDays = notify this many days
         *  before the due date, lastPaidDate = when last marked paid. */
        public String billType=""; public int autoPost=1;
        public int remindDays=3; public long lastPaidDate;
        public boolean isBill(){ return autoPost==0; }
    }
    public static class Goal{
        public long id; public String name=""; public double target,saved;
        public long deadline;
    }
    public static class Debt{
        public long id; public String name="",kind="borrowed",note="";
        public double total,paid,emi; public int months; public long dueDate;
    }
    public static class Notif{
        public long id,date; public String title="",body=""; public int read;
    }

    // ---------------- singleton / schema ----------------
    private static Db instance;
    public static synchronized Db get(Context ctx){
        if(instance==null) instance=new Db(ctx.getApplicationContext());
        return instance;
    }
    private final Helper helper;
    private Db(Context ctx){ helper=new Helper(ctx); }
    private SQLiteDatabase db(){ return helper.getWritableDatabase(); }

    private static class Helper extends SQLiteOpenHelper{
        Helper(Context c){ super(c,"myexpense.db",null,4); }
        @Override public void onCreate(SQLiteDatabase d){
            d.execSQL("CREATE TABLE accounts(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    +"name TEXT,type TEXT,currency TEXT,opening REAL,"
                    +"card_type TEXT,branch TEXT,color INTEGER,pinned INTEGER,hidden INTEGER)");
            d.execSQL("CREATE TABLE categories(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    +"name TEXT,icon TEXT,type TEXT,color INTEGER)");
            d.execSQL("CREATE TABLE txns(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    +"type TEXT,amount REAL,rate REAL,currency TEXT,"
                    +"account_id INTEGER,to_account_id INTEGER,category_id INTEGER,"
                    +"date INTEGER,note TEXT,member TEXT,receipt TEXT,"
                    +"to_amount REAL DEFAULT 0,to_currency TEXT)");
            d.execSQL("CREATE INDEX idx_txns_date ON txns(date)");
            d.execSQL("CREATE INDEX idx_txns_cat ON txns(category_id)");
            d.execSQL("CREATE TABLE budgets(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    +"category_id INTEGER,amount REAL,month TEXT)");
            d.execSQL("CREATE TABLE recurring(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    +"type TEXT,amount REAL,account_id INTEGER,category_id INTEGER,"
                    +"note TEXT,period_days INTEGER,next_date INTEGER,active INTEGER,"
                    +"anchor_day INTEGER DEFAULT 0,bill_type TEXT,"
                    +"auto_post INTEGER DEFAULT 1,remind_days INTEGER DEFAULT 3,"
                    +"last_paid_date INTEGER DEFAULT 0)");
            d.execSQL("CREATE TABLE goals(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    +"name TEXT,target REAL,saved REAL,deadline INTEGER)");
            d.execSQL("CREATE TABLE debts(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    +"name TEXT,kind TEXT,note TEXT,total REAL,paid REAL,emi REAL,"
                    +"months INTEGER,due_date INTEGER)");
            d.execSQL("CREATE TABLE notifs(id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    +"date INTEGER,title TEXT,body TEXT,is_read INTEGER)");
            seedCategories(d);
        }
        /** Add a column only if missing. Failures THROW: SQLiteOpenHelper
         *  runs onUpgrade in a transaction and only bumps the stored
         *  version on success, so a failed upgrade is retried next open
         *  instead of being marked done with columns missing. */
        private void addColumnIfMissing(SQLiteDatabase d,String table,
                                        String column,String decl){
            Set<String> cols=new HashSet<>();
            try(Cursor c=d.rawQuery("PRAGMA table_info("+table+")",null)){
                while(c.moveToNext()) cols.add(c.getString(1));
            }
            if(cols.isEmpty())
                throw new IllegalStateException("missing table "+table);
            if(!cols.contains(column))
                d.execSQL("ALTER TABLE "+table+" ADD COLUMN "+column+" "+decl);
        }
        @Override public void onUpgrade(SQLiteDatabase d,int oldV,int newV){
            if(oldV<2){
                addColumnIfMissing(d,"accounts","card_type","TEXT");
                addColumnIfMissing(d,"accounts","branch","TEXT");
                addColumnIfMissing(d,"accounts","color","INTEGER DEFAULT 0");
                addColumnIfMissing(d,"accounts","pinned","INTEGER DEFAULT 0");
                addColumnIfMissing(d,"accounts","hidden","INTEGER DEFAULT 0");
            }
            if(oldV<3){
                addColumnIfMissing(d,"txns","to_amount","REAL DEFAULT 0");
                addColumnIfMissing(d,"txns","to_currency","TEXT");
                addColumnIfMissing(d,"recurring","anchor_day","INTEGER DEFAULT 0");
            }
            if(oldV<4){
                addColumnIfMissing(d,"recurring","bill_type","TEXT");
                addColumnIfMissing(d,"recurring","auto_post","INTEGER DEFAULT 1");
                addColumnIfMissing(d,"recurring","remind_days","INTEGER DEFAULT 3");
                addColumnIfMissing(d,"recurring","last_paid_date","INTEGER DEFAULT 0");
            }
        }
        // onDowngrade intentionally not overridden: the default throws
        // instead of silently opening a newer schema with old code.
    }

    /** Default categories (Bangla name + emoji). No accounts/sample data. */
    static void seedCategories(SQLiteDatabase d){
        Object[][] exp={
            {"খাবার","🍚",0xFFF59E0B},{"বাজার","🛒",0xFF22C55E},
            {"যাতায়াত","🚌",0xFF0EA5E9},{"বাসা ভাড়া","🏠",0xFF8B5CF6},
            {"বিল","💡",0xFFF97316},{"মোবাইল ও ইন্টারনেট","📱",0xFF06B6D4},
            {"চিকিৎসা","🏥",0xFFEF4444},{"শিক্ষা","📚",0xFF6366F1},
            {"পোশাক","👕",0xFFEC4899},{"কেনাকাটা","🛍️",0xFFA855F7},
            {"বিনোদন","🎬",0xFFF43F5E},{"পরিবার","👨‍👩‍👧",0xFF14B8A6},
            {"দান ও যাকাত","🤲",0xFF10B981},{"ঋণ পরিশোধ","💳",0xFF64748B},
            {"অন্যান্য","📦",0xFF78716C},
        };
        Object[][] inc={
            {"বেতন","💼",0xFF22C55E},{"ব্যবসা","🏪",0xFF0EA5E9},
            {"ফ্রিল্যান্স","💻",0xFF8B5CF6},{"ভাড়া আয়","🏘️",0xFFF59E0B},
            {"বিনিয়োগ লাভ","📈",0xFF10B981},{"উপহার","🎁",0xFFEC4899},
            {"অন্যান্য আয়","💰",0xFF64748B},
        };
        for(Object[] r:exp) insertCategory(d,(String)r[0],(String)r[1],TYPE_EXPENSE,(Integer)r[2]);
        for(Object[] r:inc) insertCategory(d,(String)r[0],(String)r[1],TYPE_INCOME,(Integer)r[2]);
    }
    private static void insertCategory(SQLiteDatabase d,String name,String icon,
                                       String type,int color){
        ContentValues v=new ContentValues();
        v.put("name",name); v.put("icon",icon); v.put("type",type); v.put("color",color);
        d.insert("categories",null,v);
    }

    // ---------------- small helpers ----------------
    private static String nz(String s){ return s==null?"":s; }
    private static String nz(String s,String def){ return s==null||s.trim().isEmpty()?def:s.trim(); }
    /** Plausible date window: 2000-01-01 .. 2100-01-01 (epoch millis). */
    public static final long MIN_DATE=946684800000L;
    public static final long MAX_DATE=4102444800000L;
    public static boolean validDate(long millis){
        return millis>=MIN_DATE&&millis<=MAX_DATE;
    }
    static boolean finite(double v){ return Double.isFinite(v)&&Math.abs(v)<=1e15; }
    static boolean validCurrency(String cur){
        return cur!=null&&cur.trim().toUpperCase(java.util.Locale.US)
                .matches("[A-Z0-9]{1,10}");
    }
    static String normCur(String cur){
        return nz(cur,"BDT").toUpperCase(java.util.Locale.US);
    }
    /**
     * BDT value of a txn. BDT itself is 1:1; a foreign txn with no
     * stored rate (rate<=0) counts as 0, NEVER as rate=1 — inventing
     * a 1:1 conversion silently fabricates money.
     */
    public static double bdtValue(Txn t){
        if(t==null||!finite(t.amount)) return 0;
        if("BDT".equalsIgnoreCase(nz(t.currency,"BDT"))) return t.amount;
        return (Double.isFinite(t.rate)&&t.rate>0)?t.amount*t.rate:0;
    }
    /** SQL form of bdtValue's rate rule, for SUM() queries. */
    private static final String RATE_SQL=
            "CASE WHEN UPPER(COALESCE(currency,'BDT'))='BDT' THEN 1"
            +" WHEN rate>0 THEN rate ELSE 0 END";

    public static long startOfDay(long millis){
        Calendar c=Calendar.getInstance(); c.setTimeInMillis(millis);
        c.set(Calendar.HOUR_OF_DAY,0); c.set(Calendar.MINUTE,0);
        c.set(Calendar.SECOND,0); c.set(Calendar.MILLISECOND,0);
        return c.getTimeInMillis();
    }
    public static long startOfMonth(long millis){
        Calendar c=Calendar.getInstance(); c.setTimeInMillis(millis);
        c.set(Calendar.DAY_OF_MONTH,1);
        return startOfDay(c.getTimeInMillis());
    }
    /** Last millisecond of the month containing millis. */
    public static long endOfMonth(long millis){
        Calendar c=Calendar.getInstance(); c.setTimeInMillis(startOfMonth(millis));
        c.add(Calendar.MONTH,1); c.add(Calendar.MILLISECOND,-1);
        return c.getTimeInMillis();
    }
    /** "yyyy-MM" budget key for a date. */
    public static String monthKey(long millis){
        Calendar c=Calendar.getInstance(); c.setTimeInMillis(millis);
        return String.format(java.util.Locale.US,"%04d-%02d",
                c.get(Calendar.YEAR),c.get(Calendar.MONTH)+1);
    }

    // ---------------- write validation ----------------
    // Every add/update/restore/import path goes through these, so a
    // negative amount, invalid type/date or nonsense currency can
    // never enter the DB from any caller. Invalid add -> -1,
    // invalid update/restore -> false (nothing written).
    static boolean validAccount(Account a){
        return a!=null&&!nz(a.name).trim().isEmpty()&&a.name.length()<=100
                &&!nz(a.type).trim().isEmpty()&&a.type.length()<=30
                &&validCurrency(a.currency)&&finite(a.opening)
                &&nz(a.cardType).length()<=100&&nz(a.branch).length()<=100;
    }
    static boolean validCategory(Category a){
        return a!=null&&!nz(a.name).trim().isEmpty()&&a.name.length()<=100
                &&nz(a.icon).length()<=32
                &&(TYPE_EXPENSE.equals(a.type)||TYPE_INCOME.equals(a.type));
    }
    static boolean validTxn(Txn t){
        if(t==null) return false;
        if(!TYPE_EXPENSE.equals(t.type)&&!TYPE_INCOME.equals(t.type)
                &&!TYPE_TRANSFER.equals(t.type)) return false;
        if(!finite(t.amount)||t.amount<=0
                ||Prefs.roundForCurrency(t.amount,t.currency)<=0) return false;
        if(!validCurrency(t.currency)) return false;
        boolean bdt="BDT".equalsIgnoreCase(t.currency.trim());
        if(!bdt&&(!Double.isFinite(t.rate)||t.rate<=0||t.rate>1e15))
            return false;
        if(t.accountId<=0||!validDate(t.date)) return false;
        if(nz(t.note).length()>5000||nz(t.member).length()>200
                ||nz(t.receipt).length()>2000) return false;
        if(TYPE_TRANSFER.equals(t.type)){
            if(t.toAccountId<=0||t.toAccountId==t.accountId) return false;
            if(!finite(t.toAmount)||t.toAmount<0) return false;
            if(!nz(t.toCurrency).isEmpty()&&!validCurrency(t.toCurrency))
                return false;
        }
        return true;
    }
    static boolean validMonth(String month){
        if(month==null||!month.matches("\\d{4}-\\d{2}")) return false;
        int y=Integer.parseInt(month.substring(0,4));
        int m=Integer.parseInt(month.substring(5,7));
        return y>=2000&&y<=2100&&m>=1&&m<=12;
    }
    static boolean validBudget(Budget b){
        // categoryId 0 is the total monthly budget, not an orphan.
        return b!=null&&b.categoryId>=0&&finite(b.amount)&&b.amount>=0
                &&validMonth(b.month);
    }
    static boolean validRecurring(Recurring r){
        if(r==null) return false;
        if(!TYPE_EXPENSE.equals(r.type)&&!TYPE_INCOME.equals(r.type))
            return false;
        if(!finite(r.amount)||r.amount<=0) return false;
        if(r.accountId<=0||r.categoryId<0) return false;
        if(r.periodDays<1||r.periodDays>3660) return false;
        if(r.nextDate!=0&&!validDate(r.nextDate)) return false;
        if(r.active!=0&&r.nextDate==0) return false;
        if(r.anchorDay<0||r.anchorDay>31) return false;
        if(r.remindDays<0||r.remindDays>30) return false;
        if(nz(r.note).length()>5000||nz(r.billType).length()>30) return false;
        return r.lastPaidDate==0||validDate(r.lastPaidDate);
    }
    static boolean validGoal(Goal g){
        return g!=null&&!nz(g.name).trim().isEmpty()&&g.name.length()<=100
                &&finite(g.target)&&g.target>=0
                &&finite(g.saved)&&g.saved>=0
                &&(g.deadline==0||validDate(g.deadline));
    }
    static boolean validDebt(Debt d){
        return d!=null&&!nz(d.name).trim().isEmpty()&&d.name.length()<=100
                &&!nz(d.kind).trim().isEmpty()&&d.kind.length()<=30
                &&nz(d.note).length()<=5000
                &&finite(d.total)&&d.total>=0&&finite(d.paid)&&d.paid>=0
                &&finite(d.emi)&&d.emi>=0
                &&d.months>=0&&d.months<=1200
                &&(d.dueDate==0||validDate(d.dueDate));
    }
    static boolean validNotif(Notif n){
        return n!=null&&nz(n.title).length()<=500&&nz(n.body).length()<=5000
                &&(n.date==0||validDate(n.date));
    }

    // ---------------- accounts ----------------
    private static ContentValues values(Account a){
        ContentValues v=new ContentValues();
        v.put("name",nz(a.name)); v.put("type",nz(a.type,"cash"));
        v.put("currency",nz(a.currency,"BDT").toUpperCase(java.util.Locale.US));
        v.put("opening",Prefs.roundForCurrency(a.opening,a.currency));
        v.put("card_type",nz(a.cardType)); v.put("branch",nz(a.branch));
        v.put("color",a.color); v.put("pinned",a.pinned!=0?1:0);
        v.put("hidden",a.hidden!=0?1:0);
        return v;
    }
    private static Account readAccount(Cursor c){
        Account a=new Account();
        a.id=c.getLong(0); a.name=nz(c.getString(1)); a.type=nz(c.getString(2),"cash");
        a.currency=nz(c.getString(3),"BDT"); a.opening=c.getDouble(4);
        if(c.getColumnCount()>5){
            a.cardType=nz(c.getString(5)); a.branch=nz(c.getString(6));
            a.color=c.getInt(7); a.pinned=c.getInt(8); a.hidden=c.getInt(9);
        }
        return a;
    }
    private static final String ACCT_COLS="id,name,type,currency,opening,card_type,branch,color,pinned,hidden";
    public synchronized long addAccount(Account a){
        if(!validAccount(a)) return -1;
        a.id=db().insert("accounts",null,values(a)); return a.id;
    }
    public synchronized boolean updateAccount(Account a){
        if(!validAccount(a)||a.id<=0) return false;
        return db().update("accounts",values(a),"id=?",
                new String[]{String.valueOf(a.id)})>0;
    }
    /** Deletes the account only; its txns stay (history is not erased). */
    public synchronized boolean deleteAccount(long id){
        return db().delete("accounts","id=?",new String[]{String.valueOf(id)})>0;
    }
    public synchronized Account getAccount(long id){
        try(Cursor c=db().rawQuery("SELECT "+ACCT_COLS+" FROM accounts WHERE id=?",
                new String[]{String.valueOf(id)})){
            return c.moveToFirst()?readAccount(c):null;
        }
    }
    public synchronized List<Account> listAccounts(){
        List<Account> out=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT "+ACCT_COLS+" FROM accounts ORDER BY pinned DESC,id",null)){
            while(c.moveToNext()) out.add(readAccount(c));
        }
        return out;
    }

    // ---------------- categories ----------------
    private static ContentValues values(Category a){
        ContentValues v=new ContentValues();
        v.put("name",nz(a.name)); v.put("icon",nz(a.icon,"📦"));
        v.put("type",nz(a.type,TYPE_EXPENSE)); v.put("color",a.color);
        return v;
    }
    private static Category readCategory(Cursor c){
        Category a=new Category();
        a.id=c.getLong(0); a.name=nz(c.getString(1)); a.icon=nz(c.getString(2),"📦");
        a.type=nz(c.getString(3),TYPE_EXPENSE); a.color=c.getInt(4);
        return a;
    }
    private static final String CAT_COLS="id,name,icon,type,color";
    public synchronized long addCategory(Category a){
        if(!validCategory(a)) return -1;
        a.id=db().insert("categories",null,values(a)); return a.id;
    }
    public synchronized boolean updateCategory(Category a){
        if(!validCategory(a)||a.id<=0) return false;
        return db().update("categories",values(a),"id=?",
                new String[]{String.valueOf(a.id)})>0;
    }
    public synchronized boolean deleteCategory(long id){
        return db().delete("categories","id=?",new String[]{String.valueOf(id)})>0;
    }
    public synchronized Category getCategory(long id){
        try(Cursor c=db().rawQuery("SELECT "+CAT_COLS+" FROM categories WHERE id=?",
                new String[]{String.valueOf(id)})){
            return c.moveToFirst()?readCategory(c):null;
        }
    }
    /** type "expense"/"income", or null/"" for all. */
    public synchronized List<Category> listCategories(String type){
        List<Category> out=new ArrayList<>();
        String sql="SELECT "+CAT_COLS+" FROM categories"
                +(type==null||type.isEmpty()?"":" WHERE type=?")+" ORDER BY id";
        String[] args=type==null||type.isEmpty()?null:new String[]{type};
        try(Cursor c=db().rawQuery(sql,args)){
            while(c.moveToNext()) out.add(readCategory(c));
        }
        return out;
    }

    // ---------------- transactions ----------------
    private static ContentValues values(Txn t){
        ContentValues v=new ContentValues();
        String cur=normCur(t.currency);
        boolean transfer=TYPE_TRANSFER.equals(t.type);
        v.put("type",nz(t.type,TYPE_EXPENSE));
        v.put("amount",Prefs.roundForCurrency(t.amount,cur));
        // BDT is always 1:1; foreign rate stored as given (0 = unknown,
        // never silently rewritten to 1).
        v.put("rate","BDT".equals(cur)?1.0
                :(Double.isFinite(t.rate)&&t.rate>0?t.rate:0.0));
        v.put("currency",cur);
        v.put("account_id",t.accountId);
        v.put("to_account_id",transfer?t.toAccountId:0);
        v.put("category_id",t.categoryId); v.put("date",t.date);
        v.put("note",nz(t.note)); v.put("member",nz(t.member));
        v.put("receipt",nz(t.receipt));
        String toCur=transfer?nz(t.toCurrency).toUpperCase(java.util.Locale.US):"";
        v.put("to_amount",transfer
                ?Prefs.roundForCurrency(t.toAmount,
                        toCur.isEmpty()?cur:toCur):0.0);
        v.put("to_currency",toCur);
        return v;
    }
    private static Txn readTxn(Cursor c){
        Txn t=new Txn();
        t.id=c.getLong(0); t.type=nz(c.getString(1),TYPE_EXPENSE);
        t.amount=c.getDouble(2);
        t.currency=nz(c.getString(4),"BDT");
        double rawRate=c.getDouble(3);
        t.rate="BDT".equalsIgnoreCase(t.currency)?1.0
                :(rawRate>0?rawRate:0.0); t.accountId=c.getLong(5);
        t.toAccountId=c.getLong(6); t.categoryId=c.getLong(7);
        t.date=c.getLong(8); t.note=nz(c.getString(9));
        t.member=nz(c.getString(10)); t.receipt=nz(c.getString(11));
        if(c.getColumnCount()>13){ t.toAmount=c.getDouble(12);
            t.toCurrency=nz(c.getString(13)); }
        return t;
    }
    private static final String TXN_COLS="id,type,amount,rate,currency,account_id,"
            +"to_account_id,category_id,date,note,member,receipt,to_amount,to_currency";
    public synchronized long addTxn(Txn t){
        if(t==null) return -1;
        if(t.date<=0) t.date=System.currentTimeMillis();
        if(!validTxn(t)) return -1;
        t.id=db().insert("txns",null,values(t)); return t.id;
    }
    public synchronized boolean updateTxn(Txn t){
        if(!validTxn(t)||t.id<=0) return false;
        return db().update("txns",values(t),"id=?",
                new String[]{String.valueOf(t.id)})>0;
    }
    public synchronized boolean deleteTxn(long id){
        return db().delete("txns","id=?",new String[]{String.valueOf(id)})>0;
    }
    public synchronized Txn getTxn(long id){
        try(Cursor c=db().rawQuery("SELECT "+TXN_COLS+" FROM txns WHERE id=?",
                new String[]{String.valueOf(id)})){
            return c.moveToFirst()?readTxn(c):null;
        }
    }
    /** Newest first, date in [from,to] inclusive (millis). */
    public synchronized List<Txn> listTxns(long from,long to){
        List<Txn> out=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT "+TXN_COLS+" FROM txns"
                +" WHERE date>=? AND date<=? ORDER BY date DESC,id DESC",
                new String[]{String.valueOf(from),String.valueOf(to)})){
            while(c.moveToNext()) out.add(readTxn(c));
        }
        return out;
    }
    public synchronized List<Txn> listTxns(){
        return listTxns(0,Long.MAX_VALUE);
    }
    /** Latest entries only (newest date first, then newest id), without
     *  loading the whole history for a small Wallet preview. */
    public synchronized List<Txn> recentTxns(int limit){
        List<Txn> out=new ArrayList<>();
        int n=Math.max(0,limit);
        if(n==0) return out;
        try(Cursor c=db().rawQuery("SELECT "+TXN_COLS+" FROM txns"
                +" ORDER BY date DESC,id DESC LIMIT ?",
                new String[]{String.valueOf(n)})){
            while(c.moveToNext()) out.add(readTxn(c));
        }
        return out;
    }
    /** Txns touching an account (as source or transfer destination). */
    public synchronized List<Txn> listTxnsByAccount(long accountId,long from,long to){
        List<Txn> out=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT "+TXN_COLS+" FROM txns"
                +" WHERE (account_id=? OR to_account_id=?) AND date>=? AND date<=?"
                +" ORDER BY date DESC,id DESC",
                new String[]{String.valueOf(accountId),String.valueOf(accountId),
                        String.valueOf(from),String.valueOf(to)})){
            while(c.moveToNext()) out.add(readTxn(c));
        }
        return out;
    }
    public synchronized List<Txn> listTxnsByCategory(long categoryId,long from,long to){
        List<Txn> out=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT "+TXN_COLS+" FROM txns"
                +" WHERE category_id=? AND date>=? AND date<=?"
                +" ORDER BY date DESC,id DESC",
                new String[]{String.valueOf(categoryId),
                        String.valueOf(from),String.valueOf(to)})){
            while(c.moveToNext()) out.add(readTxn(c));
        }
        return out;
    }
    /** Search note/member/currency/type + category & account names. Newest first. */
    public synchronized List<Txn> searchTxns(String q){
        List<Txn> out=new ArrayList<>();
        String raw=q==null?"":q.trim();
        String like="%"+raw.replace("\\","\\\\")
                .replace("%","\\%").replace("_","\\_")+"%";
        String cols="t.id,t.type,t.amount,t.rate,t.currency,t.account_id,"
                +"t.to_account_id,t.category_id,t.date,t.note,t.member,t.receipt,"
                +"t.to_amount,t.to_currency";
        try(Cursor c=db().rawQuery("SELECT "+cols+" FROM txns t"
                +" LEFT JOIN categories cat ON cat.id=t.category_id"
                +" LEFT JOIN accounts acc ON acc.id=t.account_id"
                + " WHERE t.note LIKE ? ESCAPE '\\' OR t.member LIKE ? ESCAPE '\\'"
                +" OR t.currency LIKE ? ESCAPE '\\' OR t.type LIKE ? ESCAPE '\\'"
                +" OR cat.name LIKE ? ESCAPE '\\' OR acc.name LIKE ? ESCAPE '\\'"
                +" ORDER BY t.date DESC,t.id DESC",
                new String[]{like,like,like,like,like,like})){
            while(c.moveToNext()) out.add(readTxn(c));
        }
        return out;
    }


    // ---------------- history pagination (v3.7) ----------------
    private String[] historyWhere(String q,String type,String fromDay,
            String toDay,List<String> args){
        StringBuilder w=new StringBuilder(" WHERE 1=1");
        if(fromDay!=null&&!fromDay.isEmpty()){
            w.append(" AND t.date>=?"); args.add(String.valueOf(parseDay(fromDay)));
        }
        if(toDay!=null&&!toDay.isEmpty()){
            long to=parseDay(toDay);
            w.append(" AND t.date<=?");
            args.add(String.valueOf(to<=0?Long.MAX_VALUE:to+24L*60*60*1000-1));
        }
        if(type!=null&&!type.isEmpty()&&!"all".equals(type)){
            w.append(" AND t.type=?"); args.add(type);
        }
        String raw=q==null?"":q.trim();
        if(!raw.isEmpty()){
            String like="%"+raw.replace("\\","\\\\")
                    .replace("%","\\%").replace("_","\\_")+"%";
            w.append(" AND (t.note LIKE ? ESCAPE '\\' OR t.member LIKE ? ESCAPE '\\'"
                    +" OR t.currency LIKE ? ESCAPE '\\' OR t.type LIKE ? ESCAPE '\\'"
                    +" OR cat.name LIKE ? ESCAPE '\\' OR acc.name LIKE ? ESCAPE '\\')");
            for(int i=0;i<6;i++) args.add(like);
        }
        return new String[]{w.toString()};
    }
    /** One page of History (newest first) without loading all entries. */
    public synchronized List<Txn> historyPage(String q,String type,
            String fromDay,String toDay,int limit,int offset){
        List<Txn> out=new ArrayList<>();
        List<String> args=new ArrayList<>();
        String where=historyWhere(q,type,fromDay,toDay,args)[0];
        args.add(String.valueOf(Math.max(1,limit)));
        args.add(String.valueOf(Math.max(0,offset)));
        String cols="t.id,t.type,t.amount,t.rate,t.currency,t.account_id,"
                +"t.to_account_id,t.category_id,t.date,t.note,t.member,t.receipt,"
                +"t.to_amount,t.to_currency";
        try(Cursor c=db().rawQuery("SELECT "+cols+" FROM txns t"
                +" LEFT JOIN categories cat ON cat.id=t.category_id"
                +" LEFT JOIN accounts acc ON acc.id=t.account_id"+where
                +" ORDER BY t.date DESC,t.id DESC LIMIT ? OFFSET ?",
                args.toArray(new String[0]))){
            while(c.moveToNext()) out.add(readTxn(c));
        }
        return out;
    }
    /** {count, incomeBdt, expenseBdt} for the whole filtered History,
     *  computed in SQL so pagination never changes the totals. */
    public synchronized double[] historyStats(String q,String type,
            String fromDay,String toDay){
        List<String> args=new ArrayList<>();
        String where=historyWhere(q,type,fromDay,toDay,args)[0];
        String sql="SELECT COUNT(*),"
                +"COALESCE(SUM(CASE WHEN t.type='income' THEN t.amount*("+RATE_SQL+") ELSE 0 END),0),"
                +"COALESCE(SUM(CASE WHEN t.type='expense' THEN t.amount*("+RATE_SQL+") ELSE 0 END),0)"
                +" FROM txns t"
                +" LEFT JOIN categories cat ON cat.id=t.category_id"
                +" LEFT JOIN accounts acc ON acc.id=t.account_id"+where;
        try(Cursor c=db().rawQuery(sql,args.toArray(new String[0]))){
            if(c.moveToFirst()) return new double[]{c.getDouble(0),c.getDouble(1),c.getDouble(2)};
        }
        return new double[]{0,0,0};
    }

    // ---------------- balances & sums ----------------
    /** Amount of txn t expressed in acctCurrency (see class doc). */
    private static double inAccountCurrency(Txn t,String acctCurrency){
        if(t.currency.equalsIgnoreCase(nz(acctCurrency,"BDT"))) return t.amount;
        return bdtValue(t); // foreign txn into (assumed) BDT account
    }
    /** Balance in the account's own currency. Unknown account -> 0. */
    public synchronized double accountBalance(long accountId){
        Account a=getAccount(accountId);
        if(a==null) return 0;
        double bal=a.opening;
        try(Cursor c=db().rawQuery("SELECT "+TXN_COLS+" FROM txns"
                +" WHERE account_id=? OR to_account_id=?",
                new String[]{String.valueOf(accountId),String.valueOf(accountId)})){
            while(c.moveToNext()){
                Txn t=readTxn(c);
                if(TYPE_TRANSFER.equals(t.type)){
                    if(t.accountId==accountId) bal-=inAccountCurrency(t,a.currency);
                    if(t.toAccountId==accountId)
                        bal+=t.toAmount>0?t.toAmount:inAccountCurrency(t,a.currency);
                }else if(t.accountId==accountId){
                    if(TYPE_INCOME.equals(t.type)) bal+=inAccountCurrency(t,a.currency);
                    else bal-=inAccountCurrency(t,a.currency);
                }
            }
        }
        return bal;
    }
    /**
     * Sum in BDT of txns of type in [from,to]. type null/""/"all" =
     * expense+income (transfers excluded — they are not income/expense).
     */
    public synchronized double sumBdt(String type,long from,long to){
        String where; String[] args;
        if(type==null||type.isEmpty()||"all".equals(type)){
            where="type IN (?,?) AND date>=? AND date<=?";
            args=new String[]{TYPE_EXPENSE,TYPE_INCOME,
                    String.valueOf(from),String.valueOf(to)};
        }else{
            where="type=? AND date>=? AND date<=?";
            args=new String[]{type,String.valueOf(from),String.valueOf(to)};
        }
        try(Cursor c=db().rawQuery("SELECT COALESCE(SUM(amount*("+RATE_SQL+")),0) FROM txns WHERE "+where,args)){
            return c.moveToFirst()?c.getDouble(0):0;
        }
    }
    /** Sum in BDT for one category in [from,to] (any type). */
    public synchronized double sumCategoryBdt(long categoryId,long from,long to){
        try(Cursor c=db().rawQuery("SELECT COALESCE(SUM(amount*("+RATE_SQL+")),0) FROM txns"
                +" WHERE category_id=? AND date>=? AND date<=?",
                new String[]{String.valueOf(categoryId),
                        String.valueOf(from),String.valueOf(to)})){
            return c.moveToFirst()?c.getDouble(0):0;
        }
    }
    /**
     * Per-day totals in BDT: key = start-of-day millis (local), value =
     * total. Only days with txns are present. dailyTotals(from,to) =
     * expense; overload takes a type ("income" etc.).
     */
    public synchronized Map<Long,Double> dailyTotals(long from,long to){
        return dailyTotals(TYPE_EXPENSE,from,to);
    }
    public synchronized Map<Long,Double> dailyTotals(String type,long from,long to){
        Map<Long,Double> out=new LinkedHashMap<>();
        for(Txn t:listTxns(from,to)){
            if(type!=null&&!type.isEmpty()&&!"all".equals(type)&&!type.equals(t.type))
                continue;
            if("all".equals(type)&&TYPE_TRANSFER.equals(t.type)) continue;
            long day=startOfDay(t.date);
            Double cur=out.get(day);
            out.put(day,(cur==null?0:cur)+bdtValue(t));
        }
        return out;
    }

    // ---------------- budgets ----------------
    private static ContentValues values(Budget b){
        ContentValues v=new ContentValues();
        v.put("category_id",b.categoryId);
        v.put("amount",Prefs.roundMoney(b.amount));
        v.put("month",nz(b.month));
        return v;
    }
    private static Budget readBudget(Cursor c){
        Budget b=new Budget();
        b.id=c.getLong(0); b.categoryId=c.getLong(1);
        b.amount=c.getDouble(2); b.month=nz(c.getString(3));
        return b;
    }
    private static final String BUDGET_COLS="id,category_id,amount,month";
    public synchronized long addBudget(Budget b){
        if(!validBudget(b)) return -1;
        b.id=db().insert("budgets",null,values(b)); return b.id;
    }
    public synchronized boolean updateBudget(Budget b){
        if(!validBudget(b)||b.id<=0) return false;
        return db().update("budgets",values(b),"id=?",
                new String[]{String.valueOf(b.id)})>0;
    }
    public synchronized boolean deleteBudget(long id){
        return db().delete("budgets","id=?",new String[]{String.valueOf(id)})>0;
    }
    /** month "yyyy-MM"; null/"" = all months. */
    public synchronized List<Budget> listBudgets(String month){
        List<Budget> out=new ArrayList<>();
        String sql="SELECT "+BUDGET_COLS+" FROM budgets"
                +(month==null||month.isEmpty()?"":" WHERE month=?")+" ORDER BY id";
        String[] args=month==null||month.isEmpty()?null:new String[]{month};
        try(Cursor c=db().rawQuery(sql,args)){
            while(c.moveToNext()) out.add(readBudget(c));
        }
        return out;
    }
    public synchronized Budget getBudget(long categoryId,String month){
        try(Cursor c=db().rawQuery("SELECT "+BUDGET_COLS+" FROM budgets"
                +" WHERE category_id=? AND month=?",
                new String[]{String.valueOf(categoryId),nz(month)})){
            return c.moveToFirst()?readBudget(c):null;
        }
    }
    /** Insert or update the budget for (category, month); returns its id. */
    public synchronized long upsertBudget(long categoryId,String month,double amount){
        Budget probe=new Budget();
        probe.categoryId=categoryId; probe.month=month; probe.amount=amount;
        if(!validBudget(probe)) return -1;
        Budget b=getBudget(categoryId,month);
        if(b==null){
            b=new Budget(); b.categoryId=categoryId; b.month=month; b.amount=amount;
            return addBudget(b);
        }
        b.amount=amount; updateBudget(b); return b.id;
    }

    // ---------------- recurring ----------------
    private static ContentValues values(Recurring r){
        ContentValues v=new ContentValues();
        v.put("type",nz(r.type,TYPE_EXPENSE));
        v.put("amount",Prefs.roundAmount(r.amount,8));
        v.put("account_id",r.accountId); v.put("category_id",r.categoryId);
        v.put("note",nz(r.note)); v.put("period_days",Math.max(1,r.periodDays));
        v.put("next_date",r.nextDate); v.put("active",r.active!=0?1:0);
        v.put("anchor_day",Math.max(0,Math.min(31,r.anchorDay)));
        v.put("bill_type",nz(r.billType));
        v.put("auto_post",r.autoPost!=0?1:0);
        v.put("remind_days",Math.max(0,Math.min(30,r.remindDays)));
        v.put("last_paid_date",r.lastPaidDate);
        return v;
    }
    private static Recurring readRecurring(Cursor c){
        Recurring r=new Recurring();
        r.id=c.getLong(0); r.type=nz(c.getString(1),TYPE_EXPENSE);
        r.amount=c.getDouble(2); r.accountId=c.getLong(3); r.categoryId=c.getLong(4);
        r.note=nz(c.getString(5)); r.periodDays=Math.max(1,c.getInt(6));
        r.nextDate=c.getLong(7); r.active=c.getInt(8);
        if(c.getColumnCount()>9) r.anchorDay=c.getInt(9);
        if(c.getColumnCount()>13){
            r.billType=nz(c.getString(10));
            r.autoPost=c.isNull(11)?1:c.getInt(11);
            r.remindDays=c.isNull(12)?3:c.getInt(12);
            r.lastPaidDate=c.getLong(13);
        }
        return r;
    }
    private static final String REC_COLS="id,type,amount,account_id,category_id,"
            +"note,period_days,next_date,active,anchor_day,bill_type,auto_post,"
            +"remind_days,last_paid_date";
    public synchronized long addRecurring(Recurring r){
        if(!validRecurring(r)) return -1;
        r.id=db().insert("recurring",null,values(r)); return r.id;
    }
    public synchronized boolean updateRecurring(Recurring r){
        if(!validRecurring(r)||r.id<=0) return false;
        return db().update("recurring",values(r),"id=?",
                new String[]{String.valueOf(r.id)})>0;
    }
    public synchronized boolean deleteRecurring(long id){
        return db().delete("recurring","id=?",new String[]{String.valueOf(id)})>0;
    }
    public synchronized Recurring getRecurring(long id){
        try(Cursor c=db().rawQuery("SELECT "+REC_COLS+" FROM recurring WHERE id=?",
                new String[]{String.valueOf(id)})){
            return c.moveToFirst()?readRecurring(c):null;
        }
    }
    /** All recurring items, soonest nextDate first. */
    public synchronized List<Recurring> listRecurring(){
        List<Recurring> out=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT "+REC_COLS
                +" FROM recurring ORDER BY next_date,id",null)){
            while(c.moveToNext()) out.add(readRecurring(c));
        }
        return out;
    }

    // ---------------- goals ----------------
    private static ContentValues values(Goal g){
        ContentValues v=new ContentValues();
        v.put("name",nz(g.name)); v.put("target",Prefs.roundMoney(g.target));
        v.put("saved",Prefs.roundMoney(g.saved)); v.put("deadline",g.deadline);
        return v;
    }
    private static Goal readGoal(Cursor c){
        Goal g=new Goal();
        g.id=c.getLong(0); g.name=nz(c.getString(1)); g.target=c.getDouble(2);
        g.saved=c.getDouble(3); g.deadline=c.getLong(4);
        return g;
    }
    private static final String GOAL_COLS="id,name,target,saved,deadline";
    public synchronized long addGoal(Goal g){
        if(!validGoal(g)) return -1;
        g.id=db().insert("goals",null,values(g)); return g.id;
    }
    public synchronized boolean updateGoal(Goal g){
        if(!validGoal(g)||g.id<=0) return false;
        return db().update("goals",values(g),"id=?",
                new String[]{String.valueOf(g.id)})>0;
    }
    public synchronized boolean deleteGoal(long id){
        return db().delete("goals","id=?",new String[]{String.valueOf(id)})>0;
    }
    public synchronized Goal getGoal(long id){
        try(Cursor c=db().rawQuery("SELECT "+GOAL_COLS+" FROM goals WHERE id=?",
                new String[]{String.valueOf(id)})){
            return c.moveToFirst()?readGoal(c):null;
        }
    }
    public synchronized List<Goal> listGoals(){
        List<Goal> out=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT "+GOAL_COLS+" FROM goals ORDER BY id",null)){
            while(c.moveToNext()) out.add(readGoal(c));
        }
        return out;
    }

    // ---------------- debts ----------------
    private static ContentValues values(Debt d){
        ContentValues v=new ContentValues();
        v.put("name",nz(d.name)); v.put("kind",nz(d.kind,"borrowed"));
        v.put("note",nz(d.note)); v.put("total",Prefs.roundMoney(d.total));
        v.put("paid",Prefs.roundMoney(d.paid));
        v.put("emi",Prefs.roundMoney(d.emi)); v.put("months",d.months); v.put("due_date",d.dueDate);
        return v;
    }
    private static Debt readDebt(Cursor c){
        Debt d=new Debt();
        d.id=c.getLong(0); d.name=nz(c.getString(1)); d.kind=nz(c.getString(2),"borrowed");
        d.note=nz(c.getString(3)); d.total=c.getDouble(4); d.paid=c.getDouble(5);
        d.emi=c.getDouble(6); d.months=c.getInt(7); d.dueDate=c.getLong(8);
        return d;
    }
    private static final String DEBT_COLS="id,name,kind,note,total,paid,emi,months,due_date";
    public synchronized long addDebt(Debt d){
        if(!validDebt(d)) return -1;
        d.id=db().insert("debts",null,values(d)); return d.id;
    }
    public synchronized boolean updateDebt(Debt d){
        if(!validDebt(d)||d.id<=0) return false;
        return db().update("debts",values(d),"id=?",
                new String[]{String.valueOf(d.id)})>0;
    }
    public synchronized boolean deleteDebt(long id){
        return db().delete("debts","id=?",new String[]{String.valueOf(id)})>0;
    }
    public synchronized Debt getDebt(long id){
        try(Cursor c=db().rawQuery("SELECT "+DEBT_COLS+" FROM debts WHERE id=?",
                new String[]{String.valueOf(id)})){
            return c.moveToFirst()?readDebt(c):null;
        }
    }
    /** Soonest due date first (no due date = last). */
    public synchronized List<Debt> listDebts(){
        List<Debt> out=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT "+DEBT_COLS+" FROM debts"
                +" ORDER BY CASE WHEN due_date>0 THEN 0 ELSE 1 END,due_date,id",null)){
            while(c.moveToNext()) out.add(readDebt(c));
        }
        return out;
    }

    // ---------------- notifications (in-app list) ----------------
    private static Notif readNotif(Cursor c){
        Notif n=new Notif();
        n.id=c.getLong(0); n.date=c.getLong(1); n.title=nz(c.getString(2));
        n.body=nz(c.getString(3)); n.read=c.getInt(4);
        return n;
    }
    private static final String NOTIF_COLS="id,date,title,body,is_read";
    public synchronized long addNotif(String title,String body){
        ContentValues v=new ContentValues();
        v.put("date",System.currentTimeMillis());
        v.put("title",nz(title)); v.put("body",nz(body)); v.put("is_read",0);
        return db().insert("notifs",null,v);
    }
    public synchronized long addNotif(Notif n){
        if(!validNotif(n)) return -1;
        ContentValues v=new ContentValues();
        v.put("date",n.date>0?n.date:System.currentTimeMillis());
        v.put("title",nz(n.title)); v.put("body",nz(n.body));
        v.put("is_read",n.read!=0?1:0);
        n.id=db().insert("notifs",null,v); return n.id;
    }
    /** Newest first. */
    public synchronized List<Notif> listNotifs(){
        List<Notif> out=new ArrayList<>();
        try(Cursor c=db().rawQuery("SELECT "+NOTIF_COLS
                +" FROM notifs ORDER BY date DESC,id DESC",null)){
            while(c.moveToNext()) out.add(readNotif(c));
        }
        return out;
    }
    public synchronized int unreadNotifs(){
        try(Cursor c=db().rawQuery(
                "SELECT COUNT(*) FROM notifs WHERE is_read=0",null)){
            return c.moveToFirst()?c.getInt(0):0;
        }
    }
    public synchronized void markNotifsRead(){
        ContentValues v=new ContentValues(); v.put("is_read",1);
        db().update("notifs",v,"is_read=0",null);
    }
    public synchronized boolean markNotifRead(long id){
        ContentValues v=new ContentValues(); v.put("is_read",1);
        return db().update("notifs",v,"id=?",new String[]{String.valueOf(id)})>0;
    }
    public synchronized boolean deleteNotif(long id){
        return db().delete("notifs","id=?",new String[]{String.valueOf(id)})>0;
    }
    public synchronized int deleteReadNotifs(){
        return db().delete("notifs","is_read!=0",null);
    }
    public synchronized int deleteAllNotifs(){
        return db().delete("notifs",null,null);
    }

    // ---------------- undo restore (v2.5, same id) ----------------
    private boolean restoreRow(String table,long id,ContentValues v){
        if(id<=0) return false;
        v.put("id",id);
        return db().insertWithOnConflict(table,null,v,
                SQLiteDatabase.CONFLICT_IGNORE)>0;
    }
    public synchronized boolean restoreAccount(Account a){
        return validAccount(a)&&restoreRow("accounts",a.id,values(a)); }
    public synchronized boolean restoreCategory(Category a){
        return validCategory(a)&&restoreRow("categories",a.id,values(a)); }
    public synchronized boolean restoreTxn(Txn t){
        return validTxn(t)&&restoreRow("txns",t.id,values(t)); }
    public synchronized boolean restoreBudget(Budget b){
        return validBudget(b)&&restoreRow("budgets",b.id,values(b)); }
    public synchronized boolean restoreRecurring(Recurring r){
        return validRecurring(r)&&restoreRow("recurring",r.id,values(r)); }
    public synchronized boolean restoreGoal(Goal g){
        return validGoal(g)&&restoreRow("goals",g.id,values(g)); }
    public synchronized boolean restoreDebt(Debt d){
        return validDebt(d)&&restoreRow("debts",d.id,values(d)); }
    public synchronized boolean restoreNotif(Notif n){
        if(!validNotif(n)) return false;
        ContentValues v=new ContentValues();
        v.put("date",n.date); v.put("title",nz(n.title));
        v.put("body",nz(n.body)); v.put("is_read",n.read!=0?1:0);
        return restoreRow("notifs",n.id,v);
    }
    public synchronized Budget getBudgetById(long id){
        try(Cursor c=db().rawQuery("SELECT "+BUDGET_COLS
                +" FROM budgets WHERE id=?",new String[]{String.valueOf(id)})){
            return c.moveToFirst()?readBudget(c):null;
        }
    }

    // ---------------- counts / reset ----------------
    public synchronized int countTxns(){
        try(Cursor c=db().rawQuery("SELECT COUNT(*) FROM txns",null)){
            return c.moveToFirst()?c.getInt(0):0;
        }
    }
    /** Delete ALL data and re-seed default categories (Settings reset). */
    public synchronized void resetAll(){
        SQLiteDatabase d=db();
        d.beginTransaction();
        try{
            for(String t:new String[]{"txns","budgets","recurring","goals",
                    "debts","notifs","accounts","categories"})
                d.delete(t,null,null);
            try{ d.execSQL("DELETE FROM sqlite_sequence"); }
            catch(Exception ignored){}
            seedCategories(d);
            d.setTransactionSuccessful();
        }finally{ d.endTransaction(); }
    }

    /** Run r inside one SQLite transaction (all-or-nothing). */
    public synchronized void inTransaction(Runnable r){
        if(r==null) return;
        SQLiteDatabase d=db();
        d.beginTransaction();
        try{ r.run(); d.setTransactionSuccessful(); }
        finally{ d.endTransaction(); }
    }

    // ---------------- JSON backup ----------------
    /**
     * Full backup JSON: {app:"MyExpense",version:1,exportedAt,
     * accounts[],categories[],txns[],budgets[],recurring[],goals[],
     * debts[],notifs[]} — ids preserved so references stay valid.
     */
    public synchronized String exportJson(){
        try{
            JSONObject root=new JSONObject();
            root.put("app","MyExpense"); root.put("version",1);
            root.put("exportedAt",System.currentTimeMillis());
            JSONArray arr=new JSONArray();
            for(Account a:listAccounts()){
                JSONObject o=new JSONObject();
                o.put("id",a.id); o.put("name",a.name); o.put("type",a.type);
                o.put("currency",a.currency); o.put("opening",a.opening);
                o.put("cardType",a.cardType); o.put("branch",a.branch);
                o.put("color",a.color); o.put("pinned",a.pinned); o.put("hidden",a.hidden);
                arr.put(o);
            }
            root.put("accounts",arr);
            arr=new JSONArray();
            for(Category a:listCategories(null)){
                JSONObject o=new JSONObject();
                o.put("id",a.id); o.put("name",a.name); o.put("icon",a.icon);
                o.put("type",a.type); o.put("color",a.color);
                arr.put(o);
            }
            root.put("categories",arr);
            arr=new JSONArray();
            for(Txn t:listTxns()){
                JSONObject o=new JSONObject();
                o.put("id",t.id); o.put("type",t.type); o.put("amount",t.amount);
                o.put("rate",t.rate); o.put("currency",t.currency);
                o.put("accountId",t.accountId); o.put("toAccountId",t.toAccountId);
                o.put("categoryId",t.categoryId); o.put("date",t.date);
                o.put("note",t.note); o.put("member",t.member);
                o.put("receipt",t.receipt);
                o.put("toAmount",t.toAmount); o.put("toCurrency",t.toCurrency);
                arr.put(o);
            }
            root.put("txns",arr);
            arr=new JSONArray();
            for(Budget b:listBudgets(null)){
                JSONObject o=new JSONObject();
                o.put("id",b.id); o.put("categoryId",b.categoryId);
                o.put("amount",b.amount); o.put("month",b.month);
                arr.put(o);
            }
            root.put("budgets",arr);
            arr=new JSONArray();
            for(Recurring r:listRecurring()){
                JSONObject o=new JSONObject();
                o.put("id",r.id); o.put("type",r.type); o.put("amount",r.amount);
                o.put("accountId",r.accountId); o.put("categoryId",r.categoryId);
                o.put("note",r.note); o.put("periodDays",r.periodDays);
                o.put("nextDate",r.nextDate); o.put("active",r.active);
                o.put("anchorDay",r.anchorDay);
                o.put("billType",r.billType); o.put("autoPost",r.autoPost);
                o.put("remindDays",r.remindDays);
                o.put("lastPaidDate",r.lastPaidDate);
                arr.put(o);
            }
            root.put("recurring",arr);
            arr=new JSONArray();
            for(Goal g:listGoals()){
                JSONObject o=new JSONObject();
                o.put("id",g.id); o.put("name",g.name); o.put("target",g.target);
                o.put("saved",g.saved); o.put("deadline",g.deadline);
                arr.put(o);
            }
            root.put("goals",arr);
            arr=new JSONArray();
            for(Debt d:listDebts()){
                JSONObject o=new JSONObject();
                o.put("id",d.id); o.put("name",d.name); o.put("kind",d.kind);
                o.put("note",d.note); o.put("total",d.total); o.put("paid",d.paid);
                o.put("emi",d.emi); o.put("months",d.months); o.put("dueDate",d.dueDate);
                arr.put(o);
            }
            root.put("debts",arr);
            arr=new JSONArray();
            for(Notif n:listNotifs()){
                JSONObject o=new JSONObject();
                o.put("id",n.id); o.put("date",n.date); o.put("title",n.title);
                o.put("body",n.body); o.put("read",n.read);
                arr.put(o);
            }
            root.put("notifs",arr);
            return root.toString();
        }catch(Exception e){
            return null;
        }
    }

    // ---------------- strict backup validation ----------------
    /** Max backup JSON size accepted (chars). Receipts are capped far
     *  below this in BackupUtil; this stops memory exhaustion. */
    public static final int MAX_BACKUP_CHARS=128*1024*1024;
    private static class ParsedBackup{
        List<Account> accounts=new ArrayList<>();
        List<Category> categories=new ArrayList<>();
        List<Txn> txns=new ArrayList<>();
        List<Budget> budgets=new ArrayList<>();
        List<Recurring> recurring=new ArrayList<>();
        List<Goal> goals=new ArrayList<>();
        List<Debt> debts=new ArrayList<>();
        List<Notif> notifs=new ArrayList<>();
    }
    private static IllegalArgumentException bad(String err){
        return new IllegalArgumentException(err);
    }
    private static JSONArray reqArray(JSONObject body,String key,
                                      boolean required,int max){
        Object v=body.opt(key);
        if(v==null){
            if(required) throw bad("no_data");
            return new JSONArray();
        }
        if(!(v instanceof JSONArray)) throw bad("bad_json");
        JSONArray a=(JSONArray)v;
        if(a.length()>max) throw bad("too_big");
        return a;
    }
    private static JSONObject reqObj(JSONArray a,int i){
        JSONObject o=a.optJSONObject(i);
        if(o==null) throw bad("bad_json");
        return o;
    }
    private static long reqId(JSONObject o,Set<Long> seen){
        Object v=o.opt("id");
        if(!(v instanceof Number)) throw bad("bad_id");
        double d=((Number)v).doubleValue();
        long id=((Number)v).longValue();
        if(d!=id||id<=0||id>9000000000000000L||!seen.add(id))
            throw bad("bad_id");
        return id;
    }
    private static String strField(JSONObject o,String key,String def,int max){
        Object v=o.opt(key);
        if(v==null) return def;
        if(!(v instanceof String)) throw bad("bad_type");
        String s=(String)v;
        if(s.length()>max||s.indexOf(0)>=0) throw bad("bad_type");
        return s;
    }
    private static String reqStr(JSONObject o,String key,int max){
        if(!o.has(key)) throw bad("bad_type");
        return strField(o,key,"",max);
    }
    private static double numField(JSONObject o,String key,double def){
        Object v=o.opt(key);
        if(v==null) return def;
        if(!(v instanceof Number)) throw bad("bad_type");
        double d=((Number)v).doubleValue();
        if(!Double.isFinite(d)||Math.abs(d)>1e15) throw bad("bad_number");
        return d;
    }
    private static double reqNum(JSONObject o,String key){
        if(!o.has(key)) throw bad("bad_type");
        return numField(o,key,0);
    }
    private static long longField(JSONObject o,String key,long def){
        Object v=o.opt(key);
        if(v==null) return def;
        if(!(v instanceof Number)) throw bad("bad_type");
        double d=((Number)v).doubleValue();
        long l=((Number)v).longValue();
        if(d!=l) throw bad("bad_number");
        return l;
    }
    private static long reqLong(JSONObject o,String key){
        if(!o.has(key)) throw bad("bad_type");
        return longField(o,key,0);
    }
    private static int intField(JSONObject o,String key,int def){
        long l=longField(o,key,def);
        if(l<Integer.MIN_VALUE||l>Integer.MAX_VALUE) throw bad("bad_number");
        return (int)l;
    }
    private static int bool01Field(JSONObject o,String key,int def){
        Object v=o.opt(key);
        if(v==null) return def;
        if(v instanceof Boolean) return (Boolean)v?1:0;
        int i=intField(o,key,def);
        if(i!=0&&i!=1) throw bad("bad_type");
        return i;
    }

    /**
     * Parse + STRICTLY validate a backup data object. Rejects (throws
     * IllegalArgumentException with an error key): wrong app/version,
     * missing/non-array sections, non-object rows, duplicate or
     * non-positive ids, wrong JSON types (e.g. amount as a string),
     * negative/zero amounts where money must be positive, invalid
     * types, invalid dates/months, orphan references (txn/recurring/
     * budget pointing at a missing account/category, transfer to a
     * missing/same account), category-type mismatches and duplicate
     * budgets. Nothing is written here.
     */
    private static ParsedBackup parseBackup(JSONObject body){
        if(body==null) throw bad("bad_json");
        if(!"MyExpense".equals(body.optString("app","")))
            throw bad("wrong_app");
        Object ver=body.opt("version");
        if(ver!=null){
            if(!(ver instanceof Number)) throw bad("bad_version");
            double v=((Number)ver).doubleValue();
            if(v!=Math.rint(v)||v<1||v>2) throw bad("bad_version");
        }
        if(body.has("exportedAt")){
            double e=numField(body,"exportedAt",0);
            if(e<0) throw bad("bad_number");
        }
        ParsedBackup out=new ParsedBackup();
        JSONArray arr=reqArray(body,"accounts",true,10000);
        Set<Long> seen=new HashSet<>();
        Map<Long,Account> accById=new HashMap<>();
        for(int i=0;i<arr.length();i++){
            JSONObject o=reqObj(arr,i); Account a=new Account();
            a.id=reqId(o,seen);
            a.name=reqStr(o,"name",100);
            a.type=strField(o,"type","cash",30);
            a.currency=strField(o,"currency","BDT",10);
            a.opening=numField(o,"opening",0);
            a.cardType=strField(o,"cardType","",100);
            a.branch=strField(o,"branch","",100);
            a.color=intField(o,"color",0);
            a.pinned=bool01Field(o,"pinned",0);
            a.hidden=bool01Field(o,"hidden",0);
            if(!validAccount(a)) throw bad("bad_account");
            out.accounts.add(a); accById.put(a.id,a);
        }
        arr=reqArray(body,"categories",true,10000);
        seen=new HashSet<>();
        Map<Long,Category> catById=new HashMap<>();
        for(int i=0;i<arr.length();i++){
            JSONObject o=reqObj(arr,i); Category a=new Category();
            a.id=reqId(o,seen);
            a.name=reqStr(o,"name",100);
            a.icon=strField(o,"icon","📦",32);
            a.type=reqStr(o,"type",30);
            a.color=intField(o,"color",0);
            if(!validCategory(a)) throw bad("bad_category");
            out.categories.add(a); catById.put(a.id,a);
        }
        arr=reqArray(body,"txns",true,200000);
        seen=new HashSet<>();
        for(int i=0;i<arr.length();i++){
            JSONObject o=reqObj(arr,i); Txn t=new Txn();
            t.id=reqId(o,seen);
            t.type=reqStr(o,"type",30);
            t.amount=reqNum(o,"amount");
            t.currency=strField(o,"currency","BDT",10);
            boolean bdt="BDT".equalsIgnoreCase(t.currency.trim());
            t.rate=bdt?numField(o,"rate",1):reqNum(o,"rate");
            t.accountId=reqLong(o,"accountId");
            t.toAccountId=longField(o,"toAccountId",0);
            t.categoryId=longField(o,"categoryId",0);
            t.date=reqLong(o,"date");
            t.note=strField(o,"note","",5000);
            t.member=strField(o,"member","",200);
            t.receipt=strField(o,"receipt","",2000);
            t.toAmount=numField(o,"toAmount",0);
            t.toCurrency=strField(o,"toCurrency","",10);
            if(!validTxn(t)) throw bad("bad_txn");
            if(!accById.containsKey(t.accountId)) throw bad("orphan");
            if(TYPE_TRANSFER.equals(t.type)){
                if(!accById.containsKey(t.toAccountId)) throw bad("orphan");
                if(t.categoryId!=0&&!catById.containsKey(t.categoryId))
                    throw bad("orphan");
            }else if(t.categoryId!=0){
                Category cat=catById.get(t.categoryId);
                if(cat==null) throw bad("orphan");
                if(!cat.type.equals(t.type)) throw bad("bad_txn");
            }
            out.txns.add(t);
        }
        arr=reqArray(body,"budgets",false,10000);
        seen=new HashSet<>();
        Set<String> budgetKeys=new HashSet<>();
        for(int i=0;i<arr.length();i++){
            JSONObject o=reqObj(arr,i); Budget b=new Budget();
            b.id=reqId(o,seen);
            b.categoryId=reqLong(o,"categoryId");
            b.amount=reqNum(o,"amount");
            b.month=reqStr(o,"month",7);
            if(!validBudget(b)) throw bad("bad_budget");
            if(b.categoryId!=0&&!catById.containsKey(b.categoryId))
                throw bad("orphan");
            if(!budgetKeys.add(b.categoryId+"|"+b.month))
                throw bad("bad_budget");
            out.budgets.add(b);
        }
        arr=reqArray(body,"recurring",false,10000);
        seen=new HashSet<>();
        for(int i=0;i<arr.length();i++){
            JSONObject o=reqObj(arr,i); Recurring r=new Recurring();
            r.id=reqId(o,seen);
            r.type=reqStr(o,"type",30);
            r.amount=reqNum(o,"amount");
            r.accountId=reqLong(o,"accountId");
            r.categoryId=reqLong(o,"categoryId");
            r.note=strField(o,"note","",5000);
            r.periodDays=intField(o,"periodDays",30);
            r.nextDate=longField(o,"nextDate",0);
            r.active=bool01Field(o,"active",1);
            r.anchorDay=intField(o,"anchorDay",0);
            r.billType=strField(o,"billType","",30);
            r.autoPost=bool01Field(o,"autoPost",1);
            r.remindDays=intField(o,"remindDays",3);
            r.lastPaidDate=longField(o,"lastPaidDate",0);
            if(!validRecurring(r)) throw bad("bad_recurring");
            if(!accById.containsKey(r.accountId)) throw bad("orphan");
            if(r.categoryId!=0){
                Category cat=catById.get(r.categoryId);
                if(cat==null) throw bad("orphan");
                if(!cat.type.equals(r.type)) throw bad("bad_recurring");
            }
            out.recurring.add(r);
        }
        arr=reqArray(body,"goals",false,10000);
        seen=new HashSet<>();
        for(int i=0;i<arr.length();i++){
            JSONObject o=reqObj(arr,i); Goal g=new Goal();
            g.id=reqId(o,seen);
            g.name=reqStr(o,"name",100);
            g.target=numField(o,"target",0);
            g.saved=numField(o,"saved",0);
            g.deadline=longField(o,"deadline",0);
            if(!validGoal(g)) throw bad("bad_goal");
            out.goals.add(g);
        }
        arr=reqArray(body,"debts",false,10000);
        seen=new HashSet<>();
        for(int i=0;i<arr.length();i++){
            JSONObject o=reqObj(arr,i); Debt d=new Debt();
            d.id=reqId(o,seen);
            d.name=reqStr(o,"name",100);
            d.kind=strField(o,"kind","borrowed",30);
            d.note=strField(o,"note","",5000);
            d.total=numField(o,"total",0);
            d.paid=numField(o,"paid",0);
            d.emi=numField(o,"emi",0);
            d.months=intField(o,"months",0);
            d.dueDate=longField(o,"dueDate",0);
            if(!validDebt(d)) throw bad("bad_debt");
            out.debts.add(d);
        }
        arr=reqArray(body,"notifs",false,200000);
        seen=new HashSet<>();
        for(int i=0;i<arr.length();i++){
            JSONObject o=reqObj(arr,i); Notif n=new Notif();
            n.id=reqId(o,seen);
            n.date=reqLong(o,"date");
            n.title=strField(o,"title","",500);
            n.body=strField(o,"body","",5000);
            n.read=bool01Field(o,"read",0);
            if(!validNotif(n)||n.date==0) throw bad("bad_notif");
            out.notifs.add(n);
        }
        int total=out.accounts.size()+out.categories.size()+out.txns.size()
                +out.budgets.size()+out.recurring.size()+out.goals.size()
                +out.debts.size()+out.notifs.size();
        if(total>250000) throw bad("too_big");
        return out;
    }

    /** Unwrap a BackupUtil wrapper ({"data":{...}}) or bare export. */
    private static JSONObject unwrapBackup(String json){
        if(json==null||json.trim().isEmpty()
                ||json.length()>MAX_BACKUP_CHARS) throw bad("empty");
        JSONObject root;
        try{ root=new JSONObject(json); }
        catch(Exception e){ throw bad("bad_json"); }
        if(root.has("data")){
            JSONObject data=root.optJSONObject("data");
            if(data==null) throw bad("bad_json");
            return data;
        }
        return root;
    }

    /** @return null if the backup data is strictly valid, else an
     *  error key. Writes nothing. */
    public static String validateBackupJson(String json){
        try{
            parseBackup(unwrapBackup(json));
            return null;
        }catch(IllegalArgumentException e){
            return e.getMessage();
        }catch(Exception e){
            return "bad_json";
        }
    }

    /**
     * Replace ALL data with a backup from exportJson() (ids preserved).
     * Accepts the raw export object, or a BackupUtil wrapper with a
     * "data" object inside. The backup is fully validated BEFORE any
     * row is touched and the replace runs in one transaction, so a
     * bad backup changes nothing (atomic restore). Empty categories
     * -> defaults re-seeded.
     */
    public synchronized boolean importJson(String json){
        ParsedBackup parsed;
        try{
            parsed=parseBackup(unwrapBackup(json));
        }catch(Exception e){
            return false; // invalid: old data untouched
        }
        SQLiteDatabase d=db();
        d.beginTransaction();
        try{
            for(String t:new String[]{"txns","budgets","recurring","goals",
                    "debts","notifs","accounts","categories"})
                d.delete(t,null,null);
            for(Account a:parsed.accounts){
                ContentValues v=values(a); v.put("id",a.id);
                d.insertOrThrow("accounts",null,v);
            }
            for(Category a:parsed.categories){
                ContentValues v=values(a); v.put("id",a.id);
                d.insertOrThrow("categories",null,v);
            }
            for(Txn t:parsed.txns){
                ContentValues v=values(t); v.put("id",t.id);
                d.insertOrThrow("txns",null,v);
            }
            for(Budget b:parsed.budgets){
                ContentValues v=values(b); v.put("id",b.id);
                d.insertOrThrow("budgets",null,v);
            }
            for(Recurring r:parsed.recurring){
                ContentValues v=values(r); v.put("id",r.id);
                d.insertOrThrow("recurring",null,v);
            }
            for(Goal g:parsed.goals){
                ContentValues v=values(g); v.put("id",g.id);
                d.insertOrThrow("goals",null,v);
            }
            for(Debt dbt:parsed.debts){
                ContentValues v=values(dbt); v.put("id",dbt.id);
                d.insertOrThrow("debts",null,v);
            }
            for(Notif n:parsed.notifs){
                ContentValues v=new ContentValues();
                v.put("id",n.id); v.put("date",n.date);
                v.put("title",nz(n.title)); v.put("body",nz(n.body));
                v.put("is_read",n.read!=0?1:0);
                d.insertOrThrow("notifs",null,v);
            }
            // A backup with no categories must not leave the app unusable.
            if(parsed.categories.isEmpty()) seedCategories(d);
            d.setTransactionSuccessful();
            return true;
        }catch(Exception e){
            return false; // transaction rolled back: old data untouched
        }finally{
            d.endTransaction();
        }
    }

    /**
     * Rollback-only restore of THIS app's own exportJson() snapshot
     * (BackupUtil atomic import). Lenient on purpose: the snapshot may
     * contain legacy rows (e.g. a txn whose category was deleted)
     * that strict backup validation would reject, and rollback must
     * never fail for that reason. Package-private: never expose to
     * user-supplied backup files.
     */
    synchronized boolean restoreSnapshotJson(String json){
        try{
            JSONObject root=new JSONObject(json);
            SQLiteDatabase d=db();
            d.beginTransaction();
            try{
                for(String t:new String[]{"txns","budgets","recurring",
                        "goals","debts","notifs","accounts","categories"})
                    d.delete(t,null,null);
                JSONArray arr=root.optJSONArray("accounts");
                if(arr!=null) for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.getJSONObject(i); Account a=new Account();
                    a.name=o.optString("name",""); a.type=o.optString("type","cash");
                    a.currency=o.optString("currency","BDT");
                    a.opening=o.optDouble("opening",0);
                    a.cardType=o.optString("cardType","");
                    a.branch=o.optString("branch","");
                    a.color=o.optInt("color",0); a.pinned=o.optInt("pinned",0);
                    a.hidden=o.optInt("hidden",0);
                    ContentValues v=values(a);
                    if(o.optLong("id",0)>0) v.put("id",o.optLong("id"));
                    d.insertOrThrow("accounts",null,v);
                }
                arr=root.optJSONArray("categories");
                if(arr!=null) for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.getJSONObject(i); Category a=new Category();
                    a.name=o.optString("name",""); a.icon=o.optString("icon","📦");
                    a.type=o.optString("type",TYPE_EXPENSE);
                    a.color=o.optInt("color",0);
                    ContentValues v=values(a);
                    if(o.optLong("id",0)>0) v.put("id",o.optLong("id"));
                    d.insertOrThrow("categories",null,v);
                }
                arr=root.optJSONArray("txns");
                if(arr!=null) for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.getJSONObject(i); Txn t=new Txn();
                    t.type=o.optString("type",TYPE_EXPENSE);
                    t.amount=o.optDouble("amount",0); t.rate=o.optDouble("rate",1);
                    t.currency=o.optString("currency","BDT");
                    t.accountId=o.optLong("accountId",0);
                    t.toAccountId=o.optLong("toAccountId",0);
                    t.categoryId=o.optLong("categoryId",0);
                    t.date=o.optLong("date",0); t.note=o.optString("note","");
                    t.member=o.optString("member","");
                    t.receipt=o.optString("receipt","");
                    t.toAmount=o.optDouble("toAmount",0);
                    t.toCurrency=o.optString("toCurrency","");
                    ContentValues v=values(t);
                    if(o.optLong("id",0)>0) v.put("id",o.optLong("id"));
                    d.insertOrThrow("txns",null,v);
                }
                arr=root.optJSONArray("budgets");
                if(arr!=null) for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.getJSONObject(i); Budget b=new Budget();
                    b.categoryId=o.optLong("categoryId",0);
                    b.amount=o.optDouble("amount",0);
                    b.month=o.optString("month","");
                    ContentValues v=values(b);
                    if(o.optLong("id",0)>0) v.put("id",o.optLong("id"));
                    d.insertOrThrow("budgets",null,v);
                }
                arr=root.optJSONArray("recurring");
                if(arr!=null) for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.getJSONObject(i); Recurring r=new Recurring();
                    r.type=o.optString("type",TYPE_EXPENSE);
                    r.amount=o.optDouble("amount",0);
                    r.accountId=o.optLong("accountId",0);
                    r.categoryId=o.optLong("categoryId",0);
                    r.note=o.optString("note","");
                    r.periodDays=o.optInt("periodDays",30);
                    r.nextDate=o.optLong("nextDate",0);
                    r.active=o.optInt("active",1);
                    r.anchorDay=o.optInt("anchorDay",0);
                    r.billType=o.optString("billType","");
                    r.autoPost=o.optInt("autoPost",1);
                    r.remindDays=o.optInt("remindDays",3);
                    r.lastPaidDate=o.optLong("lastPaidDate",0);
                    ContentValues v=values(r);
                    if(o.optLong("id",0)>0) v.put("id",o.optLong("id"));
                    d.insertOrThrow("recurring",null,v);
                }
                arr=root.optJSONArray("goals");
                if(arr!=null) for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.getJSONObject(i); Goal g=new Goal();
                    g.name=o.optString("name","");
                    g.target=o.optDouble("target",0);
                    g.saved=o.optDouble("saved",0);
                    g.deadline=o.optLong("deadline",0);
                    ContentValues v=values(g);
                    if(o.optLong("id",0)>0) v.put("id",o.optLong("id"));
                    d.insertOrThrow("goals",null,v);
                }
                arr=root.optJSONArray("debts");
                if(arr!=null) for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.getJSONObject(i); Debt dbt=new Debt();
                    dbt.name=o.optString("name","");
                    dbt.kind=o.optString("kind","borrowed");
                    dbt.note=o.optString("note","");
                    dbt.total=o.optDouble("total",0);
                    dbt.paid=o.optDouble("paid",0);
                    dbt.emi=o.optDouble("emi",0);
                    dbt.months=o.optInt("months",0);
                    dbt.dueDate=o.optLong("dueDate",0);
                    ContentValues v=values(dbt);
                    if(o.optLong("id",0)>0) v.put("id",o.optLong("id"));
                    d.insertOrThrow("debts",null,v);
                }
                arr=root.optJSONArray("notifs");
                if(arr!=null) for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.getJSONObject(i);
                    ContentValues v=new ContentValues();
                    if(o.optLong("id",0)>0) v.put("id",o.optLong("id"));
                    v.put("date",o.optLong("date",0));
                    v.put("title",o.optString("title",""));
                    v.put("body",o.optString("body",""));
                    v.put("is_read",o.optInt("read",0)!=0?1:0);
                    d.insertOrThrow("notifs",null,v);
                }
                d.setTransactionSuccessful();
                return true;
            }finally{ d.endTransaction(); }
        }catch(Exception e){ return false; }
    }

    // ---------------- compatibility / date-string helpers ----------------
    /** Alias for upsertBudget (name used by some UI code). */
    public synchronized long setBudget(long categoryId,String month,double amount){
        return upsertBudget(categoryId,month,amount);
    }
    /** Parse "yyyy-MM-dd" to start-of-day millis (0 if unparseable). */
    public static long parseDay(String yyyyMmDd){
        if(yyyyMmDd==null) return 0;
        String v=yyyyMmDd.trim();
        // Strict: "2026-02-31" must fail, not roll into March, and
        // trailing junk must not parse as a valid prefix.
        if(!v.matches("\\d{4}-\\d{2}-\\d{2}")) return 0;
        try{
            java.text.SimpleDateFormat f=new java.text.SimpleDateFormat(
                    "yyyy-MM-dd",java.util.Locale.US);
            f.setLenient(false);
            java.util.Date d=f.parse(v);
            if(d==null||!v.equals(f.format(d))) return 0;
            return startOfDay(d.getTime());
        }catch(Exception e){ return 0; }
    }
    /** Format millis as "yyyy-MM-dd". */
    public static String fmtDay(long millis){
        return new java.text.SimpleDateFormat("yyyy-MM-dd",
                java.util.Locale.US).format(new java.util.Date(millis));
    }
    /** listTxns with "yyyy-MM-dd" bounds (whole days, inclusive). */
    public synchronized List<Txn> listTxns(String fromDay,String toDay){
        long to=parseDay(toDay);
        return listTxns(parseDay(fromDay),to<=0?Long.MAX_VALUE:to+24L*60*60*1000-1);
    }
    public synchronized double sumBdt(String type,String fromDay,String toDay){
        long to=parseDay(toDay);
        return sumBdt(type,parseDay(fromDay),to<=0?Long.MAX_VALUE:to+24L*60*60*1000-1);
    }
    public synchronized double sumCategoryBdt(long categoryId,String fromDay,String toDay){
        long to=parseDay(toDay);
        return sumCategoryBdt(categoryId,parseDay(fromDay),
                to<=0?Long.MAX_VALUE:to+24L*60*60*1000-1);
    }
}
