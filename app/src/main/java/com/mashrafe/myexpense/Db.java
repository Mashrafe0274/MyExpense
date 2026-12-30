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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
        @Override public void onUpgrade(SQLiteDatabase d,int oldV,int newV){
            if(oldV<4){
                for(String sql:new String[]{
                        "ALTER TABLE recurring ADD COLUMN bill_type TEXT",
                        "ALTER TABLE recurring ADD COLUMN auto_post INTEGER DEFAULT 1",
                        "ALTER TABLE recurring ADD COLUMN remind_days INTEGER DEFAULT 3",
                        "ALTER TABLE recurring ADD COLUMN last_paid_date INTEGER DEFAULT 0"})
                    try{ d.execSQL(sql); }catch(Exception ignored){}
            }
            if(oldV<3){
                for(String sql:new String[]{
                        "ALTER TABLE txns ADD COLUMN to_amount REAL DEFAULT 0",
                        "ALTER TABLE txns ADD COLUMN to_currency TEXT",
                        "ALTER TABLE recurring ADD COLUMN anchor_day INTEGER DEFAULT 0"})
                    try{ d.execSQL(sql); }catch(Exception ignored){}
            }
            if(oldV<2){
                String[] cols={"card_type TEXT","branch TEXT","color INTEGER DEFAULT 0",
                        "pinned INTEGER DEFAULT 0","hidden INTEGER DEFAULT 0"};
                for(String col:cols){
                    try{ d.execSQL("ALTER TABLE accounts ADD COLUMN "+col); }
                    catch(Exception ignored){}
                }
            }
        }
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
    private static double rateOr1(double r){ return r>0?r:1.0; }
    /** BDT value of a txn (amount * rate, rate<=0 counts as 1). */
    public static double bdtValue(Txn t){ return t.amount*rateOr1(t.rate); }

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

    // ---------------- accounts ----------------
    private static ContentValues values(Account a){
        ContentValues v=new ContentValues();
        v.put("name",nz(a.name)); v.put("type",nz(a.type,"cash"));
        v.put("currency",nz(a.currency,"BDT").toUpperCase(java.util.Locale.US));
        v.put("opening",a.opening);
        v.put("card_type",nz(a.cardType)); v.put("branch",nz(a.branch));
        v.put("color",a.color); v.put("pinned",a.pinned); v.put("hidden",a.hidden);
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
        a.id=db().insert("accounts",null,values(a)); return a.id;
    }
    public synchronized boolean updateAccount(Account a){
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
        a.id=db().insert("categories",null,values(a)); return a.id;
    }
    public synchronized boolean updateCategory(Category a){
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
        v.put("type",nz(t.type,TYPE_EXPENSE)); v.put("amount",t.amount);
        v.put("rate",rateOr1(t.rate));
        v.put("currency",nz(t.currency,"BDT").toUpperCase(java.util.Locale.US));
        v.put("account_id",t.accountId); v.put("to_account_id",t.toAccountId);
        v.put("category_id",t.categoryId); v.put("date",t.date);
        v.put("note",nz(t.note)); v.put("member",nz(t.member));
        v.put("receipt",nz(t.receipt));
        v.put("to_amount",t.toAmount);
        v.put("to_currency",nz(t.toCurrency).toUpperCase(java.util.Locale.US));
        return v;
    }
    private static Txn readTxn(Cursor c){
        Txn t=new Txn();
        t.id=c.getLong(0); t.type=nz(c.getString(1),TYPE_EXPENSE);
        t.amount=c.getDouble(2); t.rate=rateOr1(c.getDouble(3));
        t.currency=nz(c.getString(4),"BDT"); t.accountId=c.getLong(5);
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
        if(t.date<=0) t.date=System.currentTimeMillis();
        t.id=db().insert("txns",null,values(t)); return t.id;
    }
    public synchronized boolean updateTxn(Txn t){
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
        String like="%"+(q==null?"":q.trim())+"%";
        String cols="t.id,t.type,t.amount,t.rate,t.currency,t.account_id,"
                +"t.to_account_id,t.category_id,t.date,t.note,t.member,t.receipt,"
                +"t.to_amount,t.to_currency";
        try(Cursor c=db().rawQuery("SELECT "+cols+" FROM txns t"
                +" LEFT JOIN categories cat ON cat.id=t.category_id"
                +" LEFT JOIN accounts acc ON acc.id=t.account_id"
                +" WHERE t.note LIKE ? OR t.member LIKE ? OR t.currency LIKE ?"
                +" OR t.type LIKE ? OR cat.name LIKE ? OR acc.name LIKE ?"
                +" ORDER BY t.date DESC,t.id DESC",
                new String[]{like,like,like,like,like,like})){
            while(c.moveToNext()) out.add(readTxn(c));
        }
        return out;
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
        try(Cursor c=db().rawQuery("SELECT COALESCE(SUM(amount*"
                +"CASE WHEN rate>0 THEN rate ELSE 1 END),0) FROM txns WHERE "+where,args)){
            return c.moveToFirst()?c.getDouble(0):0;
        }
    }
    /** Sum in BDT for one category in [from,to] (any type). */
    public synchronized double sumCategoryBdt(long categoryId,long from,long to){
        try(Cursor c=db().rawQuery("SELECT COALESCE(SUM(amount*"
                +"CASE WHEN rate>0 THEN rate ELSE 1 END),0) FROM txns"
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
        v.put("category_id",b.categoryId); v.put("amount",b.amount);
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
        b.id=db().insert("budgets",null,values(b)); return b.id;
    }
    public synchronized boolean updateBudget(Budget b){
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
        v.put("type",nz(r.type,TYPE_EXPENSE)); v.put("amount",r.amount);
        v.put("account_id",r.accountId); v.put("category_id",r.categoryId);
        v.put("note",nz(r.note)); v.put("period_days",Math.max(1,r.periodDays));
        v.put("next_date",r.nextDate); v.put("active",r.active!=0?1:0);
        v.put("anchor_day",r.anchorDay);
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
        r.id=db().insert("recurring",null,values(r)); return r.id;
    }
    public synchronized boolean updateRecurring(Recurring r){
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
        v.put("name",nz(g.name)); v.put("target",g.target);
        v.put("saved",g.saved); v.put("deadline",g.deadline);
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
        g.id=db().insert("goals",null,values(g)); return g.id;
    }
    public synchronized boolean updateGoal(Goal g){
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
        v.put("note",nz(d.note)); v.put("total",d.total); v.put("paid",d.paid);
        v.put("emi",d.emi); v.put("months",d.months); v.put("due_date",d.dueDate);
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
        d.id=db().insert("debts",null,values(d)); return d.id;
    }
    public synchronized boolean updateDebt(Debt d){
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
        return a!=null&&restoreRow("accounts",a.id,values(a)); }
    public synchronized boolean restoreCategory(Category a){
        return a!=null&&restoreRow("categories",a.id,values(a)); }
    public synchronized boolean restoreTxn(Txn t){
        return t!=null&&restoreRow("txns",t.id,values(t)); }
    public synchronized boolean restoreBudget(Budget b){
        return b!=null&&restoreRow("budgets",b.id,values(b)); }
    public synchronized boolean restoreRecurring(Recurring r){
        return r!=null&&restoreRow("recurring",r.id,values(r)); }
    public synchronized boolean restoreGoal(Goal g){
        return g!=null&&restoreRow("goals",g.id,values(g)); }
    public synchronized boolean restoreDebt(Debt d){
        return d!=null&&restoreRow("debts",d.id,values(d)); }
    public synchronized boolean restoreNotif(Notif n){
        if(n==null) return false;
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

    /**
     * Replace ALL data with a backup from exportJson() (ids preserved).
     * Accepts the raw export object, or a BackupUtil wrapper with a
     * "data" object inside. Returns false (changing nothing) on any
     * parse/validation error. Empty categories -> defaults re-seeded.
     */
    public synchronized boolean importJson(String json){
        if(json==null||json.trim().isEmpty()) return false;
        JSONObject root;
        try{
            root=new JSONObject(json);
            if(root.has("data")&&root.optJSONObject("data")!=null)
                root=root.getJSONObject("data");
            if(!"MyExpense".equals(root.optString("app",""))) return false;
            for(String key:new String[]{"accounts","categories","txns"})
                if(!(root.opt(key) instanceof JSONArray)) return false;
            for(String key:new String[]{"budgets","recurring","goals",
                    "debts","notifs"})
                if(root.has(key)&&!(root.opt(key) instanceof JSONArray))
                    return false;
        }catch(Exception e){ return false; }
        SQLiteDatabase d=db();
        d.beginTransaction();
        try{
            for(String t:new String[]{"txns","budgets","recurring","goals",
                    "debts","notifs","accounts","categories"})
                d.delete(t,null,null);
            JSONArray arr=root.optJSONArray("accounts");
            if(arr!=null) for(int i=0;i<arr.length();i++){
                JSONObject o=arr.getJSONObject(i); Account a=new Account();
                a.name=o.optString("name",""); a.type=o.optString("type","cash");
                a.currency=o.optString("currency","BDT");
                a.opening=o.optDouble("opening",0);
                a.cardType=o.optString("cardType",""); a.branch=o.optString("branch","");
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
                a.type=o.optString("type",TYPE_EXPENSE); a.color=o.optInt("color",0);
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
                t.member=o.optString("member",""); t.receipt=o.optString("receipt","");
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
                b.amount=o.optDouble("amount",0); b.month=o.optString("month","");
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
                r.nextDate=o.optLong("nextDate",0); r.active=o.optInt("active",1);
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
                g.name=o.optString("name",""); g.target=o.optDouble("target",0);
                g.saved=o.optDouble("saved",0); g.deadline=o.optLong("deadline",0);
                ContentValues v=values(g);
                if(o.optLong("id",0)>0) v.put("id",o.optLong("id"));
                d.insertOrThrow("goals",null,v);
            }
            arr=root.optJSONArray("debts");
            if(arr!=null) for(int i=0;i<arr.length();i++){
                JSONObject o=arr.getJSONObject(i); Debt dbt=new Debt();
                dbt.name=o.optString("name",""); dbt.kind=o.optString("kind","borrowed");
                dbt.note=o.optString("note",""); dbt.total=o.optDouble("total",0);
                dbt.paid=o.optDouble("paid",0); dbt.emi=o.optDouble("emi",0);
                dbt.months=o.optInt("months",0); dbt.dueDate=o.optLong("dueDate",0);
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
            // A backup with no categories must not leave the app unusable.
            try(Cursor c=d.rawQuery("SELECT COUNT(*) FROM categories",null)){
                if(c.moveToFirst()&&c.getInt(0)==0) seedCategories(d);
            }
            d.setTransactionSuccessful();
            return true;
        }catch(Exception e){
            return false; // transaction rolled back: old data untouched
        }finally{
            d.endTransaction();
        }
    }

    // ---------------- compatibility / date-string helpers ----------------
    /** Alias for upsertBudget (name used by some UI code). */
    public synchronized long setBudget(long categoryId,String month,double amount){
        return upsertBudget(categoryId,month,amount);
    }
    /** Parse "yyyy-MM-dd" to start-of-day millis (0 if unparseable). */
    public static long parseDay(String yyyyMmDd){
        if(yyyyMmDd==null) return 0;
        try{
            java.util.Date d=new java.text.SimpleDateFormat("yyyy-MM-dd",
                    java.util.Locale.US).parse(yyyyMmDd.trim());
            return d==null?0:startOfDay(d.getTime());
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
