package com.mashrafe.myexpense;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Backup export/import + auto-backup to a user-chosen folder (SAF).
 *
 * File format (JSON): {app:"MyExpense",version:1,exportedAt,
 * data:{...Db.exportJson()...},settings:{whitelisted prefs}}.
 * Import also accepts a bare Db.exportJson() object.
 * Settings restored: lang, appearance, accent, textsize, font,
 * bgdesign, currency, name, notif toggles, summary_hour,
 * bill_remind_days, rate_* — never lock/biometric, update or
 * auto-backup folder state (device-specific / security).
 *
 * Auto-backup: MainActivity picks a folder with
 * ACTION_OPEN_DOCUMENT_TREE and calls setAutoBackupFolder(ctx,uri)
 * (persistable permission is taken here). writeAutoBackup() writes
 * my-expense-backup-yyyyMMdd-HHmmss.json into it and keeps the newest
 * 10. The daily ReminderReceiver alarm + BootReceiver run it when
 * due; schedule(ctx) just re-arms that alarm (Step-Counter-style API).
 * All IO methods are blocking — call off the UI thread.
 */
public class BackupUtil {
    public static final String APP_ID="MyExpense";
    public static final int BACKUP_VERSION=1;
    private static final String FILE_PREFIX="my-expense-backup-";
    private static final int KEEP_AUTO_BACKUPS=10;
    private static final Object AUTO_LOCK=new Object();

    private static final String K_URI="auto_backup_uri";
    private static final String K_ON="auto_backup_on";
    private static final String K_DAYS="auto_backup_interval_days";
    private static final String K_LAST="auto_backup_last";
    private static final String K_FAIL="auto_backup_fail_count";
    private static final String K_ATTENTION="auto_backup_needs_attention";
    private static final String K_ERROR="auto_backup_last_error";

    private static final String[] SETTING_KEYS={
            "lang","appearance","accent","textsize","font","bgdesign",
            "currency","name","summary_hour","bill_remind_days",
            // v1.9: custom currency list must survive restore
            "user_currencies","custom_cat_count","username"}; // username identity (not the Gold code)
    private static final String[] SETTING_BOOL_KEYS={
            "notif_bills","notif_summary"};

    // ---------------- backup JSON ----------------
    public static String backupJson(Context ctx){
        try{
            JSONObject root=new JSONObject();
            root.put("app",APP_ID); root.put("version",BACKUP_VERSION);
            root.put("exportedAt",System.currentTimeMillis());
            String data=Db.get(ctx).exportJson();
            if(data==null) return null; // never write an empty "successful" backup
            root.put("data",new JSONObject(data));
            JSONObject settings=new JSONObject();
            SharedPreferences sp=Prefs.sp(ctx);
            for(String k:SETTING_KEYS)
                if(sp.contains(k)) settings.put(k,sp.getAll().get(k));
            for(String k:SETTING_BOOL_KEYS)
                if(sp.contains(k)) settings.put(k,sp.getBoolean(k,false));
            for(String k:sp.getAll().keySet())
                if(k.startsWith("rate_")) settings.put(k,sp.getAll().get(k));
            root.put("settings",settings);
            // v1.9: embed receipt/profile photos (base64) so restore
            // on another phone brings the images, not dead paths.
            JSONObject receipts=new JSONObject();
            java.util.Set<String> wanted=new java.util.HashSet<>();
            for(Db.Txn t:Db.get(ctx).listTxns())
                if(t.receipt!=null&&!t.receipt.isEmpty()) wanted.add(t.receipt);
            String photo=sp.getString("user_photo_uri","");
            if(photo!=null&&photo.startsWith("file://"))
                wanted.add(Uri.parse(photo).getPath());
            for(String path:wanted){
                try{
                    File f=new File(path);
                    if(!f.isFile()||f.length()>8L*1024*1024) continue;
                    byte[] bytes=java.nio.file.Files.readAllBytes(f.toPath());
                    receipts.put(f.getName(),android.util.Base64.encodeToString(
                            bytes,android.util.Base64.NO_WRAP));
                }catch(Exception ignored){}
            }
            root.put("receipts",receipts);
            if(photo!=null&&photo.startsWith("file://"))
                root.put("profilePhoto",new File(Uri.parse(photo).getPath()).getName());
            return root.toString();
        }catch(Exception e){
            return null;
        }
    }

    // ---------------- encrypted backup (v2.5) ----------------
    // AES-256-GCM, key from the user's backup password via
    // PBKDF2-HmacSHA256 (120k rounds, random 16-byte salt, 12-byte IV).
    // Wrapper JSON carries only salt/iv/ciphertext — no readable data.
    private static final int PBKDF2_ROUNDS=120000;
    private static javax.crypto.SecretKey deriveKey(String password,byte[] salt)
            throws Exception{
        return deriveKey(password,salt,PBKDF2_ROUNDS);
    }
    private static javax.crypto.SecretKey deriveKey(String password,byte[] salt,
                                                    int rounds)
            throws Exception{
        PBEKeySpec spec=new PBEKeySpec(password.toCharArray(),salt,
                rounds,256);
        byte[] key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec).getEncoded();
        spec.clearPassword();
        return new SecretKeySpec(key,"AES");
    }
    public static boolean isEncryptedBackup(String text){
        try{
            JSONObject root=new JSONObject(text);
            return APP_ID.equals(root.optString("app",""))
                    &&root.optBoolean("encrypted",false)
                    &&!root.optString("data","").isEmpty();
        }catch(Exception e){ return false; }
    }
    /** Encrypted wrapper JSON, or null. Password is never stored. */
    public static String encryptedBackupJson(Context ctx,String password){
        if(password==null||password.length()<6) return null;
        String plain=backupJson(ctx);
        if(plain==null) return null;
        try{
            java.security.SecureRandom rnd=new java.security.SecureRandom();
            byte[] salt=new byte[16],iv=new byte[12];
            rnd.nextBytes(salt); rnd.nextBytes(iv);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,deriveKey(password,salt),
                    new GCMParameterSpec(128,iv));
            byte[] encrypted=cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            JSONObject root=new JSONObject();
            root.put("app",APP_ID); root.put("version",2);
            root.put("encrypted",true);
            root.put("kdf","PBKDF2-HmacSHA256");
            root.put("iterations",PBKDF2_ROUNDS);
            root.put("exportedAt",System.currentTimeMillis());
            root.put("salt",android.util.Base64.encodeToString(
                    salt,android.util.Base64.NO_WRAP));
            root.put("iv",android.util.Base64.encodeToString(
                    iv,android.util.Base64.NO_WRAP));
            root.put("data",android.util.Base64.encodeToString(
                    encrypted,android.util.Base64.NO_WRAP));
            return root.toString();
        }catch(Exception e){ return null; }
    }
    /** Plain backup JSON, or null when the password is wrong/corrupt. */
    public static String decryptBackupJson(String text,String password){
        if(password==null||password.isEmpty()) return null;
        try{
            JSONObject root=new JSONObject(text);
            byte[] salt=android.util.Base64.decode(
                    root.optString("salt",""),android.util.Base64.DEFAULT);
            byte[] iv=android.util.Base64.decode(
                    root.optString("iv",""),android.util.Base64.DEFAULT);
            byte[] encrypted=android.util.Base64.decode(
                    root.optString("data",""),android.util.Base64.DEFAULT);
            int rounds=root.optInt("iterations",PBKDF2_ROUNDS);
            if(rounds<10000||rounds>600000||salt.length<8||salt.length>64
                    ||iv.length!=12) return null;
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,deriveKey(password,salt,rounds),
                    new GCMParameterSpec(128,iv));
            String plain=new String(cipher.doFinal(encrypted),
                    StandardCharsets.UTF_8);
            return validateBackupJson(plain)==null?plain:null;
        }catch(Exception e){ return null; }
    }
    public static boolean exportEncryptedToUri(Context ctx,Uri uri,
                                               String password){
        String json=encryptedBackupJson(ctx,password);
        if(json==null||uri==null) return false;
        try(OutputStream out=ctx.getContentResolver().openOutputStream(uri,"wt")){
            if(out==null) return false;
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.flush();
            return true;
        }catch(Exception e){ return false; }
    }
    public static String suggestedEncryptedBackupName(){
        return "my-expense-encrypted-backup-"
                +new SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US)
                        .format(new Date())+".json";
    }

    public static class Summary{
        public long exportedAt; public int accounts,categories,txns,
                budgets,recurring,goals,debts;
    }
    /** @return error message (app language needs ctx, so English key
     *  text is NOT shown raw — see validateBackupJson(ctx,...)), or
     *  null when the backup looks valid. */
    public static String validateBackupJson(String text){
        if(text==null||text.trim().isEmpty()) return "empty";
        if(isEncryptedBackup(text)) return null; // password checked on decrypt
        try{
            JSONObject root=new JSONObject(text);
            JSONObject data=root.optJSONObject("data");
            JSONObject body=data!=null?data:root;
            if(!APP_ID.equals(body.optString("app",root.optString("app",""))))
                return "wrong_app";
            int version=body.optInt("version",root.optInt("version",1));
            if(version<1||version>2) return "bad_version";
            // All core sections must be present as arrays of objects —
            // a malformed file must never wipe existing data.
            for(String key:new String[]{"accounts","categories","txns",
                    "budgets","recurring","goals","debts","notifs"}){
                Object v=body.opt(key);
                boolean core=key.equals("accounts")||key.equals("categories")
                        ||key.equals("txns");
                if(v==null){ if(core) return "no_data"; continue; }
                if(!(v instanceof JSONArray)) return "bad_json";
                JSONArray arr=(JSONArray)v;
                if(arr.length()>200000) return "too_big";
                for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.optJSONObject(i);
                    if(o==null) return "bad_json";
                    java.util.Iterator<String> keys=o.keys();
                    while(keys.hasNext()){
                        Object val=o.opt(keys.next());
                        if(val instanceof Number){
                            double d=((Number)val).doubleValue();
                            if(!Double.isFinite(d)||Math.abs(d)>1e15)
                                return "bad_number";
                        }
                    }
                }
            }
            return null;
        }catch(Exception e){
            return "bad_json";
        }
    }
    public static Summary summarize(String text){
        Summary s=new Summary();
        try{
            JSONObject root=new JSONObject(text);
            s.exportedAt=root.optLong("exportedAt",0);
            JSONObject body=root.optJSONObject("data");
            if(body==null) body=root;
            if(s.exportedAt==0) s.exportedAt=body.optLong("exportedAt",0);
            s.accounts=body.optJSONArray("accounts")==null?0:body.optJSONArray("accounts").length();
            s.categories=body.optJSONArray("categories")==null?0:body.optJSONArray("categories").length();
            s.txns=body.optJSONArray("txns")==null?0:body.optJSONArray("txns").length();
            s.budgets=body.optJSONArray("budgets")==null?0:body.optJSONArray("budgets").length();
            s.recurring=body.optJSONArray("recurring")==null?0:body.optJSONArray("recurring").length();
            s.goals=body.optJSONArray("goals")==null?0:body.optJSONArray("goals").length();
            s.debts=body.optJSONArray("debts")==null?0:body.optJSONArray("debts").length();
        }catch(Exception ignored){}
        return s;
    }

    /** Replace all data (+ whitelisted settings) from backup text. */
    private static String pendingProfilePhoto="";
    public static boolean importJson(Context ctx,String text){
        if(validateBackupJson(text)!=null) return false;
        pendingProfilePhoto="";
        text=restoreReceiptFiles(ctx,text);
        if(!Db.get(ctx).importJson(text)){ pendingProfilePhoto=""; return false; }
        if(!pendingProfilePhoto.isEmpty()){
            Prefs.sp(ctx).edit().putString("user_photo_uri",
                    Uri.fromFile(new File(pendingProfilePhoto)).toString()).apply();
            pendingProfilePhoto="";
        }
        try{
            JSONObject root=new JSONObject(text);
            JSONObject settings=root.optJSONObject("settings");
            if(settings!=null){
                SharedPreferences.Editor ed=Prefs.sp(ctx).edit();
                for(String k:SETTING_KEYS){
                    if(!settings.has(k)) continue;
                    Object v=settings.get(k);
                    boolean intKey="summary_hour".equals(k)
                            ||"bill_remind_days".equals(k)
                            ||"custom_cat_count".equals(k);
                    if(intKey){
                        if(v instanceof Number)
                            ed.putInt(k,((Number)v).intValue());
                        // wrong type: skip, never store a String for getInt
                    }else if(v instanceof String){
                        ed.putString(k,(String)v);
                    }
                }
                for(String k:SETTING_BOOL_KEYS)
                    if(settings.opt(k) instanceof Boolean)
                        ed.putBoolean(k,settings.optBoolean(k,false));
                java.util.Iterator<String> it=settings.keys();
                while(it.hasNext()){
                    String k=it.next();
                    if(k.startsWith("rate_time_"))
                        ed.putLong(k,settings.optLong(k,0));
                    else if(k.startsWith("rate_manual_"))
                        ed.putBoolean(k,settings.optBoolean(k,false));
                    else if(k.startsWith("rate_"))
                        ed.putFloat(k,(float)settings.optDouble(k,0));
                }
                ed.apply();
            }
        }catch(Exception ignored){
            // Data already restored; settings are best-effort.
        }
        try{ ExpenseWidget.updateAll(ctx); }catch(Exception ignored){}
        try{ ReminderReceiver.scheduleAll(ctx); }catch(Exception ignored){}
        return true;
    }

    /** Write embedded receipt images into private storage and rewrite
     *  txn receipt paths (and profile photo) to the new locations.
     *  Old backups without images pass through unchanged. */
    private static String restoreReceiptFiles(Context ctx,String text){
        try{
            JSONObject root=new JSONObject(text);
            JSONObject receipts=root.optJSONObject("receipts");
            if(receipts==null||receipts.length()==0) return text;
            // Unique folder: never overwrite existing receipt files.
            File dir=new File(new File(ctx.getFilesDir(),"receipts"),
                    "restore-"+System.currentTimeMillis());
            if(!dir.exists()) dir.mkdirs();
            java.util.Map<String,String> byName=new java.util.HashMap<>();
            java.util.Iterator<String> it=receipts.keys();
            long totalBytes=0; int fileCount=0;
            while(it.hasNext()){
                String name=it.next();
                String safe=new File(name).getName(); // no path traversal
                if(safe.isEmpty()||++fileCount>200) continue;
                try{
                    String b64=receipts.optString(name,"");
                    if(b64.length()>12*1024*1024) continue; // ~8MB decoded cap
                    byte[] bytes=android.util.Base64.decode(
                            b64,android.util.Base64.DEFAULT);
                    totalBytes+=bytes.length;
                    if(bytes.length>8L*1024*1024||totalBytes>64L*1024*1024)
                        continue;
                    File out=new File(dir,safe);
                    try(FileOutputStream fos=new FileOutputStream(out)){
                        fos.write(bytes);
                    }
                    byName.put(safe,out.getAbsolutePath());
                }catch(Exception ignored){}
            }
            JSONObject data=root.optJSONObject("data");
            JSONObject body=data!=null?data:root;
            JSONArray txns=body.optJSONArray("txns");
            if(txns!=null) for(int i=0;i<txns.length();i++){
                JSONObject t=txns.optJSONObject(i);
                if(t==null) continue;
                String r=t.optString("receipt","");
                String base=r.isEmpty()?"":new File(r).getName();
                if(byName.containsKey(base)) t.put("receipt",byName.get(base));
                else if(!r.isEmpty()&&!new File(r).exists())
                    t.put("receipt",""); // dead path from another phone
            }
            String pp=root.optString("profilePhoto","");
            if(byName.containsKey(pp)) pendingProfilePhoto=byName.get(pp);
            return root.toString();
        }catch(Exception e){
            return text;
        }
    }

    // ---------------- file export/import (SAF uris) ----------------
    public static String suggestedBackupName(){
        return FILE_PREFIX+new SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US)
                .format(new Date())+".json";
    }
    /** Write backup to a SAF document uri (ACTION_CREATE_DOCUMENT). */
    public static boolean exportToUri(Context ctx,Uri uri){
        String json=backupJson(ctx);
        if(json==null||uri==null) return false;
        try(OutputStream out=ctx.getContentResolver().openOutputStream(uri,"wt")){
            if(out==null) return false;
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.flush();
            return true;
        }catch(Exception e){
            return false;
        }
    }
    public static String readUri(Context ctx,Uri uri){
        if(uri==null) return null;
        try(InputStream in=ctx.getContentResolver().openInputStream(uri);
            BufferedReader br=new BufferedReader(
                    new InputStreamReader(in,StandardCharsets.UTF_8))){
            StringBuilder sb=new StringBuilder();
            char[] buf=new char[8192]; int n;
            while((n=br.read(buf))!=-1) sb.append(buf,0,n);
            return sb.toString();
        }catch(Exception e){
            return null;
        }
    }
    public static boolean importFromUri(Context ctx,Uri uri){
        String text=readUri(ctx,uri);
        return text!=null&&importJson(ctx,text);
    }
    /** Backup file in cacheDir, ready for ShareProvider sharing. */
    public static File exportToCacheFile(Context ctx){
        String json=backupJson(ctx);
        if(json==null) return null;
        try{
            File f=new File(ctx.getCacheDir(),suggestedBackupName());
            try(FileOutputStream out=new FileOutputStream(f)){
                out.write(json.getBytes(StandardCharsets.UTF_8));
            }
            return f;
        }catch(Exception e){
            return null;
        }
    }

    // ---------------- auto-backup folder ----------------
    /** Store the SAF tree uri + take persistable read/write permission. */
    public static boolean setAutoBackupFolder(Context ctx,Uri treeUri){
        if(treeUri==null) return false;
        try{
            ctx.getContentResolver().takePersistableUriPermission(treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                            |Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        }catch(Exception ignored){
            // Some providers grant write-only; writeAutoBackup will tell.
        }
        Prefs.sp(ctx).edit().putString(K_URI,treeUri.toString())
                .putBoolean(K_ON,true).apply();
        clearAutoBackupFailure(ctx);
        schedule(ctx);
        return true;
    }
    public static void clearAutoBackupFolder(Context ctx){
        String uri=autoBackupFolder(ctx);
        if(!uri.isEmpty()){
            try{
                ctx.getContentResolver().releasePersistableUriPermission(
                        Uri.parse(uri),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                                |Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            }catch(Exception ignored){}
        }
        Prefs.sp(ctx).edit().remove(K_URI).putBoolean(K_ON,false).apply();
    }
    /** Stored tree uri string, "" when no folder chosen. */
    public static String autoBackupFolder(Context ctx){
        String u=Prefs.sp(ctx).getString(K_URI,"");
        return u==null?"":u;
    }
    public static boolean autoBackupOn(Context ctx){
        return Prefs.sp(ctx).getBoolean(K_ON,false)
                &&!autoBackupFolder(ctx).isEmpty();
    }
    public static void setAutoBackupOn(Context ctx,boolean on){
        Prefs.sp(ctx).edit().putBoolean(K_ON,on).apply();
        schedule(ctx);
    }
    /** Interval in days (1 = daily default, 7 = weekly). */
    public static int autoBackupIntervalDays(Context ctx){
        int d=Prefs.sp(ctx).getInt(K_DAYS,1);
        return d>=1?d:1;
    }
    public static void setAutoBackupIntervalDays(Context ctx,int days){
        Prefs.sp(ctx).edit().putInt(K_DAYS,Math.max(1,days)).apply();
        schedule(ctx);
    }
    public static long lastAutoBackup(Context ctx){
        return Prefs.sp(ctx).getLong(K_LAST,0);
    }
    public static boolean isAutoBackupDue(Context ctx){
        if(!Gold.isGold(ctx)) return false; // premium, even if set up earlier
        if(!autoBackupOn(ctx)) return false;
        long last=lastAutoBackup(ctx);
        if(last<=0) return true;
        return System.currentTimeMillis()-last
                >=autoBackupIntervalDays(ctx)*24L*60*60*1000;
    }
    public static boolean autoBackupNeedsAttention(Context ctx){
        return Prefs.sp(ctx).getBoolean(K_ATTENTION,false);
    }
    public static int autoBackupFailCount(Context ctx){
        return Prefs.sp(ctx).getInt(K_FAIL,0);
    }
    public static String autoBackupLastError(Context ctx){
        String e=Prefs.sp(ctx).getString(K_ERROR,"");
        return e==null?"":e;
    }
    public static void clearAutoBackupFailure(Context ctx){
        Prefs.sp(ctx).edit().putInt(K_FAIL,0)
                .putBoolean(K_ATTENTION,false).putString(K_ERROR,"").apply();
    }

    /** Write one auto-backup now (blocking). Keeps newest 10. */
    public static boolean writeAutoBackup(Context ctx){
        if(!Gold.isGold(ctx)) return false;
        synchronized(AUTO_LOCK){
            String uriStr=autoBackupFolder(ctx);
            if(uriStr.isEmpty()){
                recordFailure(ctx,"no folder chosen");
                return false;
            }
            String json=backupJson(ctx);
            if(json==null){
                recordFailure(ctx,"could not build backup");
                return false;
            }
            try{
                Uri tree=Uri.parse(uriStr);
                ContentResolver cr=ctx.getContentResolver();
                String treeDocId=DocumentsContract.getTreeDocumentId(tree);
                Uri parent=DocumentsContract.buildDocumentUriUsingTree(tree,treeDocId);
                Uri doc=DocumentsContract.createDocument(cr,parent,
                        "application/json",suggestedBackupName());
                if(doc==null) throw new Exception("createDocument returned null");
                try(OutputStream out=cr.openOutputStream(doc,"wt")){
                    if(out==null) throw new Exception("cannot open output");
                    out.write(json.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
                pruneAutoBackups(ctx,tree,treeDocId);
                Prefs.sp(ctx).edit()
                        .putLong(K_LAST,System.currentTimeMillis()).apply();
                clearAutoBackupFailure(ctx);
                return true;
            }catch(Exception e){
                recordFailure(ctx,e.getMessage());
                return false;
            }
        }
    }
    private static void recordFailure(Context ctx,String error){
        SharedPreferences sp=Prefs.sp(ctx);
        int fails=sp.getInt(K_FAIL,0)+1;
        sp.edit().putInt(K_FAIL,fails)
                .putBoolean(K_ATTENTION,fails>=3)
                .putString(K_ERROR,error==null?"":error).apply();
    }
    private static void pruneAutoBackups(Context ctx,Uri tree,String treeDocId){
        try{
            ContentResolver cr=ctx.getContentResolver();
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(
                    tree,treeDocId);
            List<String[]> files=new ArrayList<>(); // {name, documentId}
            try(Cursor c=cr.query(children,new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME},null,null,null)){
                if(c!=null) while(c.moveToNext()){
                    String name=c.getString(1);
                    if(name!=null&&name.startsWith(FILE_PREFIX)&&name.endsWith(".json"))
                        files.add(new String[]{name,c.getString(0)});
                }
            }
            Collections.sort(files,(a,b)->b[0].compareTo(a[0])); // newest first
            for(int i=KEEP_AUTO_BACKUPS;i<files.size();i++){
                try{
                    DocumentsContract.deleteDocument(cr,
                            DocumentsContract.buildDocumentUriUsingTree(
                                    tree,files.get(i)[1]));
                }catch(Exception ignored){}
            }
        }catch(Exception ignored){
            // Pruning is housekeeping; never fail the backup for it.
        }
    }

    /** Re-arm the daily alarm that runs auto-backup (ReminderReceiver). */
    public static void schedule(Context ctx){
        try{ ReminderReceiver.scheduleAll(ctx); }catch(Exception ignored){}
    }
    public static void rescheduleAfterBoot(Context ctx){ schedule(ctx); }
}
