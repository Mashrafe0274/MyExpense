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
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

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
 * Auto-backup (v4.8, for every user): MainActivity offers two folder
 * choices — File Manager or Google Drive — both via
 * ACTION_OPEN_DOCUMENT_TREE, and calls setAutoBackupFolder (the
 * persistable read/write permission is taken once, here). It runs
 * every day at 9:00 pm Asia/Dhaka even when the app is closed
 * (ReminderReceiver backup alarm + BootReceiver catch-up).
 *
 * Single-file auto-backup (v5.1): the folder holds ONE backup file,
 * my-expense-backup.json, overwritten in place on every backup
 * (manual Refresh and the daily 9:00 pm run alike) — no new
 * timestamp file is created and none is deleted per backup, so a
 * Google Drive folder does not raise a fresh upload notification
 * every time. Inside that one file are two slots — the newest
 * backup and the previous good one — each with a SHA-256 checksum
 * of its exact backup JSON. The new backup is strictly validated
 * before anything is written; the write itself is verified byte
 * for byte and, on any write/verify failure, the file's previous
 * contents are written back, so the previous good backup stays
 * restorable. Restore uses the newest slot whose checksum and
 * strict validation pass, falling back to the previous slot.
 * Old timestamp backups (my-expense-backup-yyyyMMdd-HHmmss.json,
 * pre-v5.1) still restore; on the first successful single-file
 * backup the newest of them is kept as the previous slot inside
 * the one file and the old timestamp files are removed once
 * (migration), leaving exactly one backup file in the folder.
 * No notification is sent for a backup. The Gold code is never part
 * of any backup (settings whitelist only). All IO is blocking.
 */
public class BackupUtil {
    public static final String APP_ID="MyExpense";
    public static final int BACKUP_VERSION=1;
    private static final String FILE_PREFIX="my-expense-backup-";
    /** The one auto-backup file in the chosen folder (v5.1),
     *  overwritten in place every backup. Deliberately does NOT
     *  start with FILE_PREFIX, so legacy timestamp files stay
     *  distinguishable for migration/restore. */
    public static final String SINGLE_FILE_NAME="my-expense-backup.json";
    private static final String CONTAINER_FORMAT="single-file-dual-slot";
    private static final Object AUTO_LOCK=new Object();

    private static final String K_URI="auto_backup_uri";
    private static final String K_ON="auto_backup_on";
    private static final String K_DAYS="auto_backup_interval_days";
    private static final String K_LAST="auto_backup_last";
    private static final String K_FAIL="auto_backup_fail_count";
    private static final String K_ATTENTION="auto_backup_needs_attention";
    private static final String K_ERROR="auto_backup_last_error";
    private static final String K_SOURCE="auto_backup_source"; // file|drive
    private static final String K_LAST_FILE="auto_backup_last_file";
    public static final String SOURCE_FILE="file";
    public static final String SOURCE_DRIVE="drive";
    // Last folder the user actually picked for each option, so each
    // option can reopen the system picker at its own place (a real
    // document URI from a real grant — see initialUriFor).
    private static final String K_LAST_DRIVE_URI="auto_backup_last_drive_uri";
    private static final String K_LAST_FILE_URI="auto_backup_last_file_uri";
    /** Google Drive app's DocumentsProvider authorities (modern +
     *  legacy). A picked folder is on Drive iff its tree URI carries
     *  one of these — never trust which button was tapped. */
    public static final String DRIVE_AUTHORITY=
            "com.google.android.apps.docs.storage";
    private static final String DRIVE_AUTHORITY_LEGACY=
            "com.google.android.apps.docs.storage.legacy";
    public static final String LOCAL_AUTHORITY=
            "com.android.externalstorage.documents";

    private static final String[] SETTING_KEYS={
            "lang","appearance","accent","textsize","font","bgdesign",
            "currency","name","summary_hour","bill_remind_days",
            // v1.9: custom currency list must survive restore
            "user_currencies","custom_cat_count","username"}; // username identity (not the Gold code)
    private static final String[] SETTING_BOOL_KEYS={
            "notif_bills","notif_summary","rates_auto_refresh"};

    // Size limits: a backup must never exhaust memory on restore.
    static final int MAX_BACKUP_BYTES=128*1024*1024;
    private static final int MAX_RECEIPTS=1000;
    private static final long MAX_RECEIPT_BYTES=16L*1024*1024;
    private static final long MAX_RECEIPTS_TOTAL=64L*1024*1024;
    private static final Object IMPORT_LOCK=new Object();

    // ---------------- backup JSON ----------------
    public static String backupJson(Context ctx){
        // Hold the Db monitor for the whole snapshot so data, settings
        // and receipt list cannot change halfway through the export.
        synchronized(Db.get(ctx)){
        try{
            JSONObject root=new JSONObject();
            root.put("app",APP_ID); root.put("version",BACKUP_VERSION);
            root.put("exportedAt",System.currentTimeMillis());
            String data=Db.get(ctx).exportJson();
            if(data==null) return null; // never write an empty "successful" backup
            root.put("data",new JSONObject(data));
            JSONObject settings=new JSONObject();
            SharedPreferences sp=Prefs.sp(ctx);
            java.util.Map<String,?> all=sp.getAll();
            for(String k:SETTING_KEYS){
                Object v=all.get(k);
                boolean intKey="summary_hour".equals(k)
                        ||"bill_remind_days".equals(k)
                        ||"custom_cat_count".equals(k);
                if(intKey){
                    if(v instanceof Number){
                        double d=((Number)v).doubleValue();
                        boolean ok=d==Math.rint(d)
                                &&(!"summary_hour".equals(k)||(d>=0&&d<=23))
                                &&(!"bill_remind_days".equals(k)||(d>=0&&d<=30))
                                &&(!"custom_cat_count".equals(k)
                                        ||(d>=0&&d<=100000));
                        if(ok) settings.put(k,v);
                    }
                }else if(v instanceof String){
                    String str=(String)v;
                    boolean ok=str.length()<=200;
                    if("lang".equals(k))
                        ok=str.equals("bn")||str.equals("en");
                    else if("appearance".equals(k))
                        ok=str.equals("dark")||str.equals("mid")
                                ||str.equals("light")||str.equals("system");
                    else if("textsize".equals(k))
                        ok=str.equals("small")||str.equals("normal")
                                ||str.equals("large")||str.equals("xlarge");
                    else if("font".equals(k))
                        ok=str.equals("sans")||str.equals("serif")
                                ||str.equals("rounded");
                    else if("currency".equals(k))
                        ok=str.toUpperCase(Locale.US)
                                .matches("[A-Z0-9]{1,10}");
                    else if("user_currencies".equals(k))
                        ok=CurrencyRates.validateListJson(str)==null;
                    else if("username".equals(k)) ok=str.length()<=30;
                    else if("name".equals(k)) ok=str.length()<=100;
                    if(ok) settings.put(k,v);
                }
            }
            for(String k:SETTING_BOOL_KEYS){
                Object v=all.get(k);
                if(v instanceof Boolean) settings.put(k,v);
            }
            java.util.Set<String> exportedRates=new java.util.HashSet<>();
            for(java.util.Map.Entry<String,?> e:all.entrySet()){
                String k=e.getKey(); Object v=e.getValue();
                if(k.startsWith("rate_d_")&&v instanceof String){
                    try{
                        double d=Double.parseDouble((String)v);
                        if(Double.isFinite(d)&&d>0&&d<=1e15){
                            settings.put(k,v);
                            exportedRates.add(k.substring(7));
                        }
                    }catch(Exception ignored){}
                }else if(k.startsWith("rate_")
                        &&!k.startsWith("rate_time_")
                        &&!k.startsWith("rate_manual_")
                        &&v instanceof Number){
                    double d=((Number)v).doubleValue();
                    if(Double.isFinite(d)&&d>0&&d<=1e15){
                        settings.put(k,v);
                        exportedRates.add(k.substring(5));
                    }
                }
            }
            long nowMs=System.currentTimeMillis();
            for(java.util.Map.Entry<String,?> e:all.entrySet()){
                String k=e.getKey(); Object v=e.getValue();
                if(k.startsWith("rate_time_")&&v instanceof Number
                        &&exportedRates.contains(k.substring(10))){
                    double d=((Number)v).doubleValue();
                    if(d==Math.rint(d)&&d>=0
                            &&d<=nowMs+7L*24*60*60*1000)
                        settings.put(k,v);
                }else if(k.startsWith("rate_manual_")
                        &&Boolean.TRUE.equals(v)
                        &&exportedRates.contains(k.substring(12))){
                    settings.put(k,v);
                }
            }
            root.put("settings",settings);
            // Embed receipt/profile photos (base64) so restore on
            // another phone brings the images, not dead paths. Keys are
            // the ORIGINAL absolute paths: two receipts with the same
            // file name in different folders no longer overwrite each
            // other. Only app-private files are embedded (a tampered
            // DB must not exfiltrate arbitrary files into a backup),
            // with per-file / count / total caps; anything skipped is
            // counted in receiptsOmitted instead of silently lost.
            JSONObject receipts=new JSONObject();
            java.util.Set<String> wanted=new java.util.LinkedHashSet<>();
            for(Db.Txn t:Db.get(ctx).listTxns())
                if(t.receipt!=null&&!t.receipt.isEmpty()) wanted.add(t.receipt);
            String photo=Prefs.safeString(ctx,"user_photo_uri","");
            String photoPath=null;
            if(photo.startsWith("file://")){
                try{ photoPath=Uri.parse(photo).getPath(); }
                catch(Exception ignored){}
                if(photoPath!=null) wanted.add(photoPath);
            }
            long total=0; int omitted=0;
            for(String path:wanted){
                try{
                    File f=new File(path);
                    if(!isAppPrivateFile(ctx,f)||!f.isFile()
                            ||f.length()<=0||f.length()>MAX_RECEIPT_BYTES
                            ||receipts.length()>=MAX_RECEIPTS
                            ||total+f.length()>MAX_RECEIPTS_TOTAL){
                        omitted++; continue;
                    }
                    byte[] bytes=java.nio.file.Files.readAllBytes(f.toPath());
                    if(imageExtension(bytes)==null){ omitted++; continue; }
                    total+=bytes.length;
                    receipts.put(path,android.util.Base64.encodeToString(
                            bytes,android.util.Base64.NO_WRAP));
                }catch(Exception e){ omitted++; }
            }
            root.put("receipts",receipts);
            if(omitted>0) root.put("receiptsOmitted",omitted);
            // Remember for the UI: receipts that could not be embedded
            // must NEVER be dropped silently — export/auto-backup
            // screens warn with this count (v3.7).
            Prefs.sp(ctx).edit()
                    .putInt("backup_receipts_omitted",omitted)
                    .putLong("backup_receipts_omitted_at",
                            System.currentTimeMillis()).apply();
            if(photoPath!=null&&receipts.has(photoPath))
                root.put("profilePhoto",photoPath);
            return root.toString();
        }catch(Exception e){
            return null;
        }
        }
    }

    /** True if f's canonical path is inside filesDir or cacheDir. */
    private static boolean isAppPrivateFile(Context ctx,File f){
        try{
            String path=f.getCanonicalPath();
            for(File base:new File[]{ctx.getFilesDir(),ctx.getCacheDir()}){
                if(base==null) continue;
                String b=base.getCanonicalPath();
                if(path.equals(b)||path.startsWith(b+File.separator))
                    return true;
            }
        }catch(Exception ignored){}
        return false;
    }
    /** Image type from magic bytes: "jpg"/"png"/"webp"/"gif", else null.
     *  Receipts must actually be images, whatever their name claims. */
    static String imageExtension(byte[] b){
        if(b==null||b.length<12) return null;
        if((b[0]&0xFF)==0xFF&&(b[1]&0xFF)==0xD8&&(b[2]&0xFF)==0xFF)
            return "jpg";
        if((b[0]&0xFF)==0x89&&b[1]=='P'&&b[2]=='N'&&b[3]=='G')
            return "png";
        if(b[0]=='R'&&b[1]=='I'&&b[2]=='F'&&b[3]=='F'
                &&b[8]=='W'&&b[9]=='E'&&b[10]=='B'&&b[11]=='P')
            return "webp";
        if(b[0]=='G'&&b[1]=='I'&&b[2]=='F'&&b[3]=='8') return "gif";
        return null;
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
        if(text==null||text.length()>MAX_BACKUP_BYTES) return false;
        try{
            JSONObject root=new JSONObject(text);
            return APP_ID.equals(root.optString("app",""))
                    &&Boolean.TRUE.equals(root.opt("encrypted"))
                    &&root.opt("data") instanceof String
                    &&!((String)root.opt("data")).isEmpty();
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
        if(text==null||text.length()>MAX_BACKUP_BYTES) return null;
        try{
            JSONObject root=new JSONObject(text);
            if(!APP_ID.equals(root.optString("app",""))
                    ||!Boolean.TRUE.equals(root.opt("encrypted")))
                return null;
            String dataB64=root.optString("data","");
            // Base64 expands by ~4/3; cap before decoding into memory.
            if(dataB64.length()>MAX_BACKUP_BYTES) return null;
            byte[] salt=android.util.Base64.decode(
                    root.optString("salt",""),android.util.Base64.DEFAULT);
            byte[] iv=android.util.Base64.decode(
                    root.optString("iv",""),android.util.Base64.DEFAULT);
            byte[] encrypted=android.util.Base64.decode(
                    root.optString("data",""),android.util.Base64.DEFAULT);
            Object roundsObj=root.opt("iterations");
            if(roundsObj!=null&&!(roundsObj instanceof Number)) return null;
            int rounds=root.optInt("iterations",PBKDF2_ROUNDS);
            if(rounds<10000||rounds>600000||salt.length<8||salt.length>64
                    ||iv.length!=12||encrypted.length>MAX_BACKUP_BYTES)
                return null;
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
        return writeUriPreservingOld(ctx,uri,
                json.getBytes(StandardCharsets.UTF_8));
    }
    public static String suggestedEncryptedBackupName(){
        return "my-expense-encrypted-backup-"
                +new SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US)
                        .format(new Date())+".json";
    }

    public static class Summary{
        public long exportedAt; public int accounts,categories,txns,
                budgets,recurring,goals,debts,receiptsOmitted;
    }
    /** @return error key (not shown raw to the user), or null when the
     *  backup is strictly valid: data sections (Db strict rules —
     *  types, orphans, negatives, dates), settings types/ranges,
     *  rates/manual flags, and embedded receipt images. */
    public static String validateBackupJson(String text){
        if(text==null||text.trim().isEmpty()) return "empty";
        if(text.length()>MAX_BACKUP_BYTES) return "too_big";
        if(isEncryptedBackup(text)) return null; // password checked on decrypt
        if(isSingleFileContainer(text))
            // Valid iff at least one slot's checksum + strict
            // validation pass (restore falls back to that slot).
            return validContainerSlots(text).isEmpty()
                    ?"bad_container":null;
        JSONObject root;
        try{ root=new JSONObject(text); }
        catch(Exception e){ return "bad_json"; }
        if(!APP_ID.equals(root.optString("app",""))) return "wrong_app";
        Object ver=root.opt("version");
        if(ver!=null&&(!(ver instanceof Number)
                ||((Number)ver).doubleValue()<1
                ||((Number)ver).doubleValue()>2)) return "bad_version";
        String dataError=Db.validateBackupJson(text);
        if(dataError!=null) return dataError;
        // Settings (wrapper backups only; bare Db exports have none).
        Object settings=root.opt("settings");
        if(settings!=null){
            if(!(settings instanceof JSONObject)) return "bad_settings";
            String e=validateSettings((JSONObject)settings);
            if(e!=null) return e;
        }
        // Embedded receipts must be real images within caps.
        Object receipts=root.opt("receipts");
        if(receipts!=null){
            if(!(receipts instanceof JSONObject)) return "bad_receipts";
            String e=validateReceipts((JSONObject)receipts);
            if(e!=null) return e;
        }
        Object pp=root.opt("profilePhoto");
        if(pp!=null&&(!(pp instanceof String)
                ||((String)pp).length()>2000)) return "bad_receipts";
        Object omitted=root.opt("receiptsOmitted");
        if(omitted!=null&&(!(omitted instanceof Number)
                ||((Number)omitted).doubleValue()<0))
            return "bad_receipts";
        return null;
    }

    private static String validateSettings(JSONObject settings){
        for(String k:SETTING_KEYS){
            if(!settings.has(k)) continue;
            Object v=settings.opt(k);
            boolean intKey="summary_hour".equals(k)
                    ||"bill_remind_days".equals(k)
                    ||"custom_cat_count".equals(k);
            if(intKey){
                if(!(v instanceof Number)) return "bad_settings";
                double d=((Number)v).doubleValue();
                if(d!=Math.rint(d)) return "bad_settings";
                if("summary_hour".equals(k)&&(d<0||d>23))
                    return "bad_settings";
                if("bill_remind_days".equals(k)&&(d<0||d>30))
                    return "bad_settings";
                if("custom_cat_count".equals(k)&&(d<0||d>100000))
                    return "bad_settings";
            }else{
                if(!(v instanceof String)) return "bad_settings";
                String str=(String)v;
                switch(k){
                    case "lang":
                        if(!str.equals("bn")&&!str.equals("en"))
                            return "bad_settings"; break;
                    case "appearance":
                        if(!str.equals("dark")&&!str.equals("mid")
                                &&!str.equals("light")&&!str.equals("system"))
                            return "bad_settings"; break;
                    case "textsize":
                        if(!str.equals("small")&&!str.equals("normal")
                                &&!str.equals("large")&&!str.equals("xlarge"))
                            return "bad_settings"; break;
                    case "font":
                        if(!str.equals("sans")&&!str.equals("serif")
                                &&!str.equals("rounded"))
                            return "bad_settings"; break;
                    case "currency":
                        if(!str.toUpperCase(Locale.US)
                                .matches("[A-Z0-9]{1,10}"))
                            return "bad_settings"; break;
                    case "user_currencies": {
                        String e=CurrencyRates.validateListJson(str);
                        if(e!=null) return e; break;
                    }
                    case "username":
                        if(str.length()>30) return "bad_settings"; break;
                    case "name":
                        if(str.length()>100) return "bad_settings"; break;
                    default:
                        if(str.length()>200) return "bad_settings"; break;
                }
            }
        }
        for(String k:SETTING_BOOL_KEYS)
            if(settings.has(k)&&!(settings.opt(k) instanceof Boolean))
                return "bad_settings";
        // Rates + manual flags + timestamps.
        java.util.Set<String> rated=new java.util.HashSet<>();
        java.util.Iterator<String> it=settings.keys();
        long now=System.currentTimeMillis();
        while(it.hasNext()){
            String k=it.next();
            Object v=settings.opt(k);
            if(k.startsWith("rate_d_")||k.startsWith("rate_time_")
                    ||k.startsWith("rate_manual_")
                    ||k.startsWith("rate_")){
                String sym=k.substring(k.lastIndexOf('_')+1)
                        .toUpperCase(Locale.US);
                if(!sym.matches("[A-Z0-9]{1,10}")||sym.equals("BDT"))
                    return "bad_rate";
                if(k.startsWith("rate_time_")){
                    if(!(v instanceof Number)) return "bad_rate";
                    double d=((Number)v).doubleValue();
                    if(d!=Math.rint(d)||d<0||d>now+7L*24*60*60*1000)
                        return "bad_rate";
                }else if(k.startsWith("rate_manual_")){
                    if(!(v instanceof Boolean)) return "bad_rate";
                }else{
                    double d;
                    if(v instanceof Number) d=((Number)v).doubleValue();
                    else if(v instanceof String){
                        try{ d=Double.parseDouble((String)v); }
                        catch(Exception e){ return "bad_rate"; }
                    }else return "bad_rate";
                    if(!Double.isFinite(d)||d<=0||d>1e15)
                        return "bad_rate";
                    rated.add(sym);
                }
            }
        }
        // A manual flag without its rate is corrupt state.
        it=settings.keys();
        while(it.hasNext()){
            String k=it.next();
            if(k.startsWith("rate_manual_")
                    &&Boolean.TRUE.equals(settings.opt(k))){
                String sym=k.substring("rate_manual_".length())
                        .toUpperCase(Locale.US);
                if(!rated.contains(sym)) return "bad_rate";
            }
        }
        return null;
    }

    private static String validateReceipts(JSONObject receipts){
        if(receipts.length()>MAX_RECEIPTS) return "too_big";
        long total=0;
        java.util.Iterator<String> it=receipts.keys();
        while(it.hasNext()){
            String key=it.next();
            Object v=receipts.opt(key);
            if(key.length()>2000||!(v instanceof String))
                return "bad_receipts";
            String b64=(String)v;
            // ~8MB decoded cap per file, checked before decoding.
            if(b64.length()>12*1024*1024) return "too_big";
            byte[] bytes;
            try{
                bytes=android.util.Base64.decode(b64,
                        android.util.Base64.DEFAULT);
            }catch(Exception e){ return "bad_receipts"; }
            if(bytes.length==0||bytes.length>MAX_RECEIPT_BYTES)
                return "bad_receipts";
            total+=bytes.length;
            if(total>MAX_RECEIPTS_TOTAL) return "too_big";
            if(imageExtension(bytes)==null) return "bad_receipts";
        }
        return null;
    }

    public static Summary summarize(String text){
        Summary s=new Summary();
        if(isSingleFileContainer(text)){
            text=unwrapBackupText(text);
            if(text==null) return s;
        }
        if(validateBackupJson(text)!=null&&!isEncryptedBackup(text))
            return s; // never present counts from a corrupt file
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
            s.receiptsOmitted=Math.max(0,root.optInt("receiptsOmitted",0));
        }catch(Exception ignored){}
        return s;
    }

    // ---------------- single-file dual-slot container (v5.1) ----------------
    /** One backup generation inside the single auto-backup file. */
    static class Slot{
        long generation; long exportedAt; String backup;
    }
    /** True if text claims to be the single-file container (cheap
     *  shape check only; slot validity is validContainerSlots). */
    static boolean isSingleFileContainer(String text){
        if(text==null||text.length()>MAX_BACKUP_BYTES) return false;
        try{
            JSONObject root=new JSONObject(text);
            return APP_ID.equals(root.optString("app",""))
                    &&CONTAINER_FORMAT.equals(root.optString("format",""))
                    &&root.opt("slots") instanceof JSONArray;
        }catch(Exception e){ return false; }
    }
    private static String sha256Hex(String text){
        try{
            byte[] digest=java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex=new StringBuilder(digest.length*2);
            for(byte b:digest) hex.append(String.format(Locale.US,"%02x",b));
            return hex.toString();
        }catch(Exception e){ return ""; }
    }
    private static JSONObject slotJson(String backup,long generation)
            throws Exception{
        JSONObject slot=new JSONObject();
        slot.put("generation",generation);
        long exportedAt=0;
        try{ exportedAt=new JSONObject(backup).optLong("exportedAt",0); }
        catch(Exception ignored){}
        slot.put("exportedAt",exportedAt);
        slot.put("sha256",sha256Hex(backup));
        slot.put("backup",backup);
        return slot;
    }
    /** Slots whose SHA-256 matches and whose backup passes strict
     *  validation, newest generation first. A slot that is itself a
     *  container/encrypted wrapper is never accepted (no nesting). */
    static List<Slot> validContainerSlots(String text){
        List<Slot> out=new ArrayList<>();
        if(!isSingleFileContainer(text)) return out;
        try{
            JSONArray slots=new JSONObject(text).optJSONArray("slots");
            if(slots==null||slots.length()>2) return out;
            for(int i=0;i<slots.length();i++){
                JSONObject o=slots.optJSONObject(i);
                if(o==null) continue;
                Object backup=o.opt("backup");
                if(!(backup instanceof String)) continue;
                String backupText=(String)backup;
                if(backupText.isEmpty()
                        ||isSingleFileContainer(backupText)
                        ||isEncryptedBackup(backupText)) continue;
                String sha=o.optString("sha256","");
                if(sha.isEmpty()||!sha.equals(sha256Hex(backupText)))
                    continue; // corrupted/tampered slot: never restore it
                if(validateBackupJson(backupText)!=null) continue;
                Slot slot=new Slot();
                slot.generation=o.optLong("generation",0);
                slot.exportedAt=o.optLong("exportedAt",0);
                slot.backup=backupText;
                out.add(slot);
            }
        }catch(Exception ignored){}
        Collections.sort(out,(a,b)->{
            int byGen=Long.compare(b.generation,a.generation);
            return byGen!=0?byGen
                    :Long.compare(b.exportedAt,a.exportedAt);
        });
        return out;
    }
    /** Highest generation number present in a container, valid or
     *  not, so generations never go backwards after corruption. */
    private static long maxContainerGeneration(String text){
        long max=0;
        try{
            JSONArray slots=new JSONObject(text).optJSONArray("slots");
            if(slots!=null) for(int i=0;i<slots.length();i++){
                JSONObject o=slots.optJSONObject(i);
                if(o!=null) max=Math.max(max,o.optLong("generation",0));
            }
        }catch(Exception ignored){}
        return max;
    }
    /** Plain backup JSON for restore: for the single-file container
     *  the newest valid slot (previous slot if the newest is
     *  corrupt), null if no slot is valid; other text unchanged. */
    static String unwrapBackupText(String text){
        if(!isSingleFileContainer(text)) return text;
        List<Slot> slots=validContainerSlots(text);
        return slots.isEmpty()?null:slots.get(0).backup;
    }
    /** Container text holding newBackup (newest slot) plus the
     *  previous good backup when it fits the restore size cap, or
     *  null. The result is re-parsed and must unwrap back to exactly
     *  newBackup before the caller writes anything. */
    private static String buildContainer(String newBackup,
                                         long newGeneration,
                                         String previousBackup,
                                         long previousGeneration){
        try{
            JSONObject root=new JSONObject();
            root.put("app",APP_ID);
            root.put("format",CONTAINER_FORMAT);
            root.put("version",1);
            JSONArray slots=new JSONArray();
            slots.put(slotJson(newBackup,newGeneration));
            if(previousBackup!=null&&!previousBackup.isEmpty()
                    &&!previousBackup.equals(newBackup)){
                // Two full backups must stay under the restore cap;
                // with very large receipt sets the previous slot is
                // dropped rather than making the file unrestorable.
                long approx=(long)newBackup.length()
                        +previousBackup.length()+1024;
                if(approx<=MAX_BACKUP_BYTES)
                    slots.put(slotJson(previousBackup,previousGeneration));
            }
            root.put("slots",slots);
            String text=root.toString();
            if(text.length()>MAX_BACKUP_BYTES&&slots.length()>1){
                // Escaping pushed it over the cap: keep the newest
                // backup alone rather than failing the backup.
                JSONArray onlyNew=new JSONArray();
                onlyNew.put(slots.get(0));
                root.put("slots",onlyNew);
                text=root.toString();
            }
            if(text.length()>MAX_BACKUP_BYTES) return null;
            return newBackup.equals(unwrapBackupText(text))?text:null;
        }catch(Exception e){ return null; }
    }

    /**
     * Replace all data (+ whitelisted settings) from backup text,
     * atomically as far as the platform allows:
     * 1. the whole backup (data + settings + receipts) is strictly
     *    validated before anything is touched;
     * 2. receipt images are staged into a fresh unique folder with
     *    generated names (never overwriting existing files);
     * 3. the DB replace is one transaction;
     * 4. settings (incl. rates/manual flags — stale ones are cleared,
     *    not left behind) are committed synchronously;
     * 5. if any step fails, the previous DB + settings snapshot is
     *    restored and staged files are deleted.
     */
    public static boolean importJson(Context ctx,String text){
        synchronized(IMPORT_LOCK){
            if(isSingleFileContainer(text)){
                text=unwrapBackupText(text);
                if(text==null) return false; // no valid slot
            }
            if(validateBackupJson(text)!=null||isEncryptedBackup(text))
                return false;
            JSONObject root;
            try{ root=new JSONObject(text); }
            catch(Exception e){ return false; }
            boolean wrapper=root.has("settings")||root.has("receipts")
                    ||root.has("data");
            // Snapshot for rollback.
            String oldData=Db.get(ctx).exportJson();
            if(oldData==null) return false;
            java.util.Map<String,Object> oldSettings=snapshotSettings(ctx);
            StagedReceipts staged=stageReceiptFiles(ctx,root);
            if(staged==null) return false; // invalid receipt: untouched
            String rewritten=staged.rewrittenText;
            if(!Db.get(ctx).importJson(rewritten)){
                deleteTree(staged.dir);
                return false;
            }
            boolean settingsOk=applySettings(ctx,root,wrapper,
                    staged.profilePhotoPath);
            if(!settingsOk){
                // Roll back DB + settings, drop staged files.
                Db.get(ctx).restoreSnapshotJson(oldData);
                restoreSettingsSnapshot(ctx,oldSettings);
                deleteTree(staged.dir);
                return false;
            }
            // Success: old restore folders are now unreferenced.
            pruneOldRestoreDirs(ctx,staged.dir);
            try{ ExpenseWidget.updateAll(ctx); }catch(Exception ignored){}
            try{ ReminderReceiver.scheduleAll(ctx); }catch(Exception ignored){}
            return true;
        }
    }

    private static java.util.Map<String,Object> snapshotSettings(Context ctx){
        java.util.Map<String,Object> snap=new java.util.HashMap<>();
        for(java.util.Map.Entry<String,?> e:Prefs.sp(ctx).getAll().entrySet()){
            String k=e.getKey();
            if(isRestoredSettingKey(k)||k.equals("user_photo_uri"))
                snap.put(k,e.getValue());
        }
        return snap;
    }
    private static boolean isRestoredSettingKey(String k){
        for(String key:SETTING_KEYS) if(key.equals(k)) return true;
        for(String key:SETTING_BOOL_KEYS) if(key.equals(k)) return true;
        return k.startsWith("rate_");
    }
    private static void clearRestoredSettings(SharedPreferences.Editor ed,
                                              Context ctx){
        for(String k:Prefs.sp(ctx).getAll().keySet())
            if(isRestoredSettingKey(k)||k.equals("user_photo_uri"))
                ed.remove(k);
    }
    private static boolean restoreSettingsSnapshot(
            Context ctx,java.util.Map<String,Object> snap){
        SharedPreferences.Editor ed=Prefs.sp(ctx).edit();
        clearRestoredSettings(ed,ctx);
        for(java.util.Map.Entry<String,Object> e:snap.entrySet()){
            Object v=e.getValue();
            if(v instanceof String) ed.putString(e.getKey(),(String)v);
            else if(v instanceof Integer) ed.putInt(e.getKey(),(Integer)v);
            else if(v instanceof Long) ed.putLong(e.getKey(),(Long)v);
            else if(v instanceof Float) ed.putFloat(e.getKey(),(Float)v);
            else if(v instanceof Boolean) ed.putBoolean(e.getKey(),(Boolean)v);
        }
        return ed.commit();
    }

    /** Apply whitelisted settings faithfully: when the backup carries
     *  a settings object, keys absent from it are REMOVED (a restored
     *  phone must not keep the previous phone's manual rates/flags).
     *  Bare Db exports (no settings) leave settings alone. */
    private static boolean applySettings(Context ctx,JSONObject root,
                                         boolean wrapper,
                                         String profilePhotoPath){
        JSONObject settings=root.optJSONObject("settings");
        if(settings==null&&!wrapper) return true;
        if(settings==null) settings=new JSONObject();
        SharedPreferences.Editor ed=Prefs.sp(ctx).edit();
        clearRestoredSettings(ed,ctx);
        for(String k:SETTING_KEYS){
            if(!settings.has(k)) continue;
            Object v=settings.opt(k);
            boolean intKey="summary_hour".equals(k)
                    ||"bill_remind_days".equals(k)
                    ||"custom_cat_count".equals(k);
            if(intKey) ed.putInt(k,((Number)v).intValue());
            else ed.putString(k,(String)v);
        }
        for(String k:SETTING_BOOL_KEYS)
            if(settings.opt(k) instanceof Boolean)
                ed.putBoolean(k,(Boolean)settings.opt(k));
        // Rates: collect first (rate_d_ wins over legacy float rate_),
        // then write value + manual flag + time together.
        java.util.Map<String,Double> rates=new java.util.HashMap<>();
        java.util.Map<String,Boolean> manual=new java.util.HashMap<>();
        java.util.Map<String,Long> times=new java.util.HashMap<>();
        java.util.Iterator<String> it=settings.keys();
        while(it.hasNext()){
            String k=it.next(); Object v=settings.opt(k);
            if(k.startsWith("rate_time_")){
                times.put(k.substring("rate_time_".length())
                        .toUpperCase(Locale.US),((Number)v).longValue());
            }else if(k.startsWith("rate_manual_")){
                manual.put(k.substring("rate_manual_".length())
                        .toUpperCase(Locale.US),(Boolean)v);
            }else if(k.startsWith("rate_d_")){
                String sym=k.substring("rate_d_".length())
                        .toUpperCase(Locale.US);
                rates.put(sym,v instanceof Number
                        ?((Number)v).doubleValue()
                        :Double.parseDouble((String)v));
            }else if(k.startsWith("rate_")){
                String sym=k.substring("rate_".length())
                        .toUpperCase(Locale.US);
                if(!rates.containsKey(sym))
                    rates.put(sym,((Number)v).doubleValue());
            }
        }
        for(java.util.Map.Entry<String,Double> e:rates.entrySet()){
            String sym=e.getKey(); double rate=e.getValue();
            ed.putString("rate_d_"+sym,Double.toString(rate));
            ed.putFloat("rate_"+sym,(float)rate);
            if(Boolean.TRUE.equals(manual.get(sym)))
                ed.putBoolean("rate_manual_"+sym,true);
            Long at=times.get(sym);
            ed.putLong("rate_time_"+sym,at==null?0:at);
        }
        if(profilePhotoPath!=null&&!profilePhotoPath.isEmpty())
            ed.putString("user_photo_uri",
                    Uri.fromFile(new File(profilePhotoPath)).toString());
        return ed.commit();
    }

    private static class StagedReceipts{
        String rewrittenText; File dir; String profilePhotoPath="";
    }

    /** Decode embedded receipts into a fresh unique folder and rewrite
     *  txn receipt paths. Returns null (deleting anything staged) if
     *  any receipt is invalid — restore is all-or-nothing, never a
     *  partial set of images with dead paths. Old backups keyed by
     *  file name still match by basename when unambiguous. */
    private static StagedReceipts stageReceiptFiles(Context ctx,
                                                    JSONObject root){
        StagedReceipts out=new StagedReceipts();
        try{
            JSONObject receipts=root.optJSONObject("receipts");
            JSONObject data=root.optJSONObject("data");
            JSONObject body=data!=null?data:root;
            if(receipts==null||receipts.length()==0){
                // No embedded images: clear receipt paths that point
                // at files which do not exist on this phone.
                JSONArray txns=body.optJSONArray("txns");
                if(txns!=null) for(int i=0;i<txns.length();i++){
                    JSONObject t=txns.optJSONObject(i);
                    if(t==null) continue;
                    String r=t.optString("receipt","");
                    if(!r.isEmpty()&&!new File(r).isFile())
                        t.put("receipt","");
                }
                out.rewrittenText=root.toString();
                return out;
            }
            File parent=new File(ctx.getFilesDir(),"receipts");
            File dir=new File(parent,"restore-"+System.currentTimeMillis()
                    +"-"+java.util.UUID.randomUUID().toString()
                            .substring(0,8));
            if(!dir.mkdirs()&&!dir.isDirectory()) return null;
            out.dir=dir;
            java.util.Map<String,String> byKey=new java.util.HashMap<>();
            java.util.Map<String,String> byBasename=new java.util.HashMap<>();
            java.util.Set<String> ambiguous=new java.util.HashSet<>();
            java.util.Iterator<String> it=receipts.keys();
            int index=0;
            while(it.hasNext()){
                String key=it.next();
                String b64=receipts.optString(key,"");
                byte[] bytes=android.util.Base64.decode(b64,
                        android.util.Base64.DEFAULT);
                String ext=imageExtension(bytes);
                if(ext==null||bytes.length==0
                        ||bytes.length>MAX_RECEIPT_BYTES){
                    deleteTree(dir); return null;
                }
                // Generated unique name: no traversal, no overwrite of
                // an existing receipt, no basename collisions.
                File f=new File(dir,"receipt-"+(index++)+"-"
                        +Integer.toHexString(java.util.Arrays.hashCode(bytes))
                        +"."+ext);
                int n=0;
                while(f.exists())
                    f=new File(dir,"receipt-"+index+"-"+(++n)+"."+ext);
                try(FileOutputStream fos=new FileOutputStream(f)){
                    fos.write(bytes);
                    fos.getFD().sync();
                }
                byKey.put(key,f.getAbsolutePath());
                String base=new File(key).getName();
                if(byBasename.containsKey(base)) ambiguous.add(base);
                else byBasename.put(base,f.getAbsolutePath());
            }
            for(String base:ambiguous) byBasename.remove(base);
            JSONArray txns=body.optJSONArray("txns");
            if(txns!=null) for(int i=0;i<txns.length();i++){
                JSONObject t=txns.optJSONObject(i);
                if(t==null) continue;
                String r=t.optString("receipt","");
                if(r.isEmpty()) continue;
                String mapped=byKey.get(r);
                if(mapped==null) mapped=byBasename.get(new File(r).getName());
                if(mapped!=null) t.put("receipt",mapped);
                else if(!new File(r).isFile()) t.put("receipt","");
            }
            String pp=root.optString("profilePhoto","");
            if(!pp.isEmpty()){
                String mapped=byKey.get(pp);
                if(mapped==null) mapped=byBasename.get(new File(pp).getName());
                if(mapped!=null) out.profilePhotoPath=mapped;
            }
            out.rewrittenText=root.toString();
            return out;
        }catch(Exception e){
            if(out.dir!=null) deleteTree(out.dir);
            return null;
        }
    }

    private static void deleteTree(File f){
        if(f==null||!f.exists()) return;
        File[] kids=f.listFiles();
        if(kids!=null) for(File k:kids) deleteTree(k);
        try{ f.delete(); }catch(Exception ignored){}
    }
    /** Remove previous restore-* receipt folders (unreferenced after a
     *  successful restore), keeping the folder just restored into. */
    private static void pruneOldRestoreDirs(Context ctx,File keep){
        try{
            File parent=new File(ctx.getFilesDir(),"receipts");
            File[] kids=parent.listFiles();
            if(kids==null) return;
            String keepPath=keep==null?"":keep.getCanonicalPath();
            for(File k:kids){
                if(k.isDirectory()&&k.getName().startsWith("restore-")
                        &&!k.getCanonicalPath().equals(keepPath))
                    deleteTree(k);
            }
        }catch(Exception ignored){}
    }

    // ---------------- file export/import (SAF uris) ----------------
    public static String suggestedBackupName(){
        return FILE_PREFIX+new SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US)
                .format(new Date())+".json";
    }
    /**
     * Write bytes to a SAF document uri WITHOUT destroying the old
     * contents on failure. SAF has no atomic rename for a document
     * uri, and openOutputStream("wt") truncates immediately, so: read
     * the old bytes first (capped), write the new ones, verify by
     * re-reading length+hash when the provider allows it, and on any
     * failure rewrite the old bytes back. A brand-new empty document
     * (the usual ACTION_CREATE_DOCUMENT case) has nothing to preserve.
     */
    static boolean writeUriPreservingOld(Context ctx,Uri uri,byte[] bytes){
        if(uri==null||bytes==null||bytes.length>MAX_BACKUP_BYTES)
            return false;
        byte[] old=null;
        try{ old=readUriBytes(ctx,uri); }catch(Exception ignored){}
        try{
            try(OutputStream out=ctx.getContentResolver()
                    .openOutputStream(uri,"wt")){
                if(out==null) throw new java.io.IOException("no output");
                out.write(bytes);
                out.flush();
            }
            // Verify what actually landed, when readable.
            try{
                byte[] back=readUriBytes(ctx,uri);
                if(back!=null&&!java.util.Arrays.equals(back,bytes))
                    throw new java.io.IOException("verify mismatch");
            }catch(java.io.IOException e){
                if("verify mismatch".equals(e.getMessage())) throw e;
                // Unreadable-after-write providers: write itself succeeded.
            }
            return true;
        }catch(Exception e){
            if(old!=null&&old.length>0){
                try(OutputStream out=ctx.getContentResolver()
                        .openOutputStream(uri,"wt")){
                    if(out!=null){ out.write(old); out.flush(); }
                }catch(Exception ignored){}
            }
            return false;
        }
    }
    private static byte[] readUriBytes(Context ctx,Uri uri) throws Exception{
        try(InputStream in=ctx.getContentResolver().openInputStream(uri)){
            if(in==null) return null;
            java.io.ByteArrayOutputStream bos=new java.io.ByteArrayOutputStream();
            byte[] buf=new byte[8192]; int n;
            while((n=in.read(buf))!=-1){
                bos.write(buf,0,n);
                if(bos.size()>MAX_BACKUP_BYTES)
                    throw new java.io.IOException("too large");
            }
            return bos.toByteArray();
        }
    }
    /** Write backup to a SAF document uri (ACTION_CREATE_DOCUMENT). */
    public static boolean exportToUri(Context ctx,Uri uri){
        String json=backupJson(ctx);
        if(json==null||uri==null) return false;
        return writeUriPreservingOld(ctx,uri,
                json.getBytes(StandardCharsets.UTF_8));
    }
    /** Read a backup file: size-capped, strict UTF-8 (malformed bytes
     *  fail instead of being silently replaced). Null on any error. */
    public static String readUri(Context ctx,Uri uri){
        if(uri==null) return null;
        try{
            byte[] bytes=readUriBytes(ctx,uri);
            if(bytes==null) return null;
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(
                            java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        }catch(Exception e){
            return null;
        }
    }
    public static boolean importFromUri(Context ctx,Uri uri){
        String text=readUri(ctx,uri);
        return text!=null&&importJson(ctx,text);
    }
    /** Backup file in cacheDir, ready for ShareProvider sharing.
     *  Written to a temp file + renamed, so a failed export never
     *  leaves a truncated file that looks like a backup. */
    public static File exportToCacheFile(Context ctx){
        String json=backupJson(ctx);
        if(json==null) return null;
        File tmp=null;
        try{
            File dir=ctx.getCacheDir();
            tmp=File.createTempFile("my-expense-backup-",".tmp",dir);
            try(FileOutputStream out=new FileOutputStream(tmp)){
                out.write(json.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            File f=new File(dir,suggestedBackupName());
            int n=0;
            while(f.exists())
                f=new File(dir,FILE_PREFIX+System.currentTimeMillis()
                        +"-"+(++n)+".json");
            if(!tmp.renameTo(f)){
                // Same-filesystem rename should work; fall back to copy.
                java.nio.file.Files.copy(tmp.toPath(),f.toPath());
                tmp.delete();
            }
            return f;
        }catch(Exception e){
            if(tmp!=null) try{ tmp.delete(); }catch(Exception ignored){}
            return null;
        }
    }

    // ---------------- auto-backup folder ----------------
    /** True only if a persistable read+write grant for the stored
     *  folder is actually held right now (it can be revoked by the
     *  user/system at any time — stored state alone is not proof). */
    public static boolean hasAutoBackupPermission(Context ctx){
        String uriStr=autoBackupFolder(ctx);
        if(uriStr.isEmpty()) return false;
        Uri tree=Uri.parse(uriStr);
        for(android.content.UriPermission perm
                :ctx.getContentResolver().getPersistedUriPermissions()){
            if(perm.getUri().equals(tree)
                    &&perm.isReadPermission()&&perm.isWritePermission())
                return true;
        }
        return false;
    }
    /** True iff this tree/document URI belongs to Google Drive. */
    public static boolean isDriveUri(Uri uri){
        if(uri==null) return false;
        String a=uri.getAuthority();
        return DRIVE_AUTHORITY.equals(a)||DRIVE_AUTHORITY_LEGACY.equals(a);
    }
    /** SOURCE_DRIVE / SOURCE_FILE from the URI's real provider. */
    public static String sourceForUri(Uri uri){
        return isDriveUri(uri)?SOURCE_DRIVE:SOURCE_FILE;
    }
    /** True when the Google Drive provider is present on the phone.
     *  Package visibility for the Drive package is declared with
     *  <queries> in the manifest, so this is reliable on API 30+. */
    public static boolean isDriveAvailable(Context ctx){
        try{
            if(ctx.getPackageManager().resolveContentProvider(
                    DRIVE_AUTHORITY,0)!=null) return true;
        }catch(Exception ignored){}
        try{
            ctx.getPackageManager().getPackageInfo(
                    "com.google.android.apps.docs",0);
            return true;
        }catch(Exception ignored){}
        return false;
    }
    /** A tree URI the user already granted us for this source, or
     *  null. Checks the remembered folder for the option first, then
     *  the current backup folder, then any persisted grant. */
    private static Uri grantedTreeFor(Context ctx,String source){
        boolean wantDrive=SOURCE_DRIVE.equals(source);
        String[] remembered={
                Prefs.safeString(ctx,wantDrive?K_LAST_DRIVE_URI
                        :K_LAST_FILE_URI,""),
                autoBackupFolder(ctx)};
        java.util.Set<String> held=new java.util.HashSet<>();
        try{
            for(android.content.UriPermission perm
                    :ctx.getContentResolver().getPersistedUriPermissions())
                if(perm.isReadPermission())
                    held.add(perm.getUri().toString());
        }catch(Exception ignored){}
        for(String s:remembered){
            if(s==null||s.isEmpty()) continue;
            try{
                Uri u=Uri.parse(s);
                if(isDriveUri(u)==wantDrive&&held.contains(s)) return u;
            }catch(Exception ignored){}
        }
        for(String s:held){
            try{
                Uri u=Uri.parse(s);
                if(DocumentsContract.isTreeUri(u)
                        &&isDriveUri(u)==wantDrive) return u;
            }catch(Exception ignored){}
        }
        return null;
    }
    /** True when a Drive folder was picked before, so the picker can
     *  open straight inside Drive with no guidance needed. */
    public static boolean hasGrantedFolderFor(Context ctx,String source){
        return grantedTreeFor(ctx,source)!=null;
    }
    /**
     * Where the system folder picker should open for this option
     * (DocumentsContract.EXTRA_INITIAL_URI).
     *
     * Android limit, verified against AOSP DocumentsUI: the extra
     * must be a root URI or a document URI the provider can resolve;
     * anything else is ignored and the picker falls back to the last
     * used place (which is why v4.8's invented "document/root" URI
     * opened the File Manager for the Google Drive option — Drive
     * document IDs look like "acc=1;doc=1234", never plain "root").
     * Ordinary apps also cannot query Drive's roots to learn the
     * real root document ID: DocumentsProviders are protected by
     * MANAGE_DOCUMENTS, which only the system picker holds.
     *
     * So: with a previous grant for the option, return that folder's
     * real document URI — the picker then opens directly there.
     * Without one, return a best-effort URI in the provider's real
     * ID format (Drive: first account's root; local: Documents);
     * where the phone's picker cannot resolve it, MainActivity's
     * guidance + wrong-place check carry the user to Drive, and
     * from the first successful pick on, opening is direct.
     */
    public static Uri initialUriFor(Context ctx,String source){
        Uri granted=grantedTreeFor(ctx,source);
        if(granted!=null){
            try{
                return DocumentsContract.buildDocumentUriUsingTree(
                        granted,DocumentsContract.getTreeDocumentId(granted));
            }catch(Exception ignored){}
        }
        try{
            if(SOURCE_DRIVE.equals(source))
                return DocumentsContract.buildDocumentUri(
                        DRIVE_AUTHORITY,"acc=1;doc=root");
            return DocumentsContract.buildDocumentUri(
                    LOCAL_AUTHORITY,"primary:Documents");
        }catch(Exception ignored){}
        return null;
    }
    /** Store the SAF tree uri + take persistable read/write permission.
     *  @return false (storing nothing, auto-backup stays off) when the
     *  grant cannot be taken/verified — never report success for a
     *  folder we cannot actually write to. */
    public static boolean setAutoBackupFolder(Context ctx,Uri treeUri){
        return setAutoBackupFolder(ctx,treeUri,"");
    }
    /** @param source the option the user tapped (kept for callers);
     *  the stored source is ALWAYS derived from the picked folder's
     *  real provider authority, so a local folder can never be
     *  labelled "Google Drive" (the v4.8 mislabel). */
    public static boolean setAutoBackupFolder(Context ctx,Uri treeUri,
                                              String source){
        if(treeUri==null) return false;
        try{
            ctx.getContentResolver().takePersistableUriPermission(treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                            |Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        }catch(Exception e){
            recordFailure(ctx,"folder permission denied: "
                    +e.getClass().getSimpleName(),true);
            return false;
        }
        boolean held=false;
        for(android.content.UriPermission perm
                :ctx.getContentResolver().getPersistedUriPermissions()){
            if(perm.getUri().equals(treeUri)
                    &&perm.isReadPermission()&&perm.isWritePermission())
                held=true;
        }
        if(!held){
            recordFailure(ctx,"folder permission not granted",true);
            return false;
        }
        String src=sourceForUri(treeUri);
        boolean ok=Prefs.sp(ctx).edit().putString(K_URI,treeUri.toString())
                .putString(K_SOURCE,src)
                .putString(SOURCE_DRIVE.equals(src)
                        ?K_LAST_DRIVE_URI:K_LAST_FILE_URI,treeUri.toString())
                .putBoolean(K_ON,true).commit();
        // The previous folder's grant is deliberately kept: it is a
        // user-approved, folder-scoped grant, and keeping it lets
        // each option (File Manager / Google Drive) reopen the
        // picker at its own place instead of the last used one.
        if(!ok) return false;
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
        Prefs.sp(ctx).edit().remove(K_URI).remove(K_SOURCE)
                .putBoolean(K_ON,false).commit();
    }
    /** Stored tree uri string, "" when no folder chosen. */
    public static String autoBackupFolder(Context ctx){
        return Prefs.safeString(ctx,K_URI,"");
    }
    /** SOURCE_FILE / SOURCE_DRIVE for the chosen folder, "" if none.
     *  Derived from the folder URI's real provider, so folders set
     *  by v4.8 under the wrong label are shown honestly now. */
    public static String autoBackupSource(Context ctx){
        String uri=autoBackupFolder(ctx);
        if(uri.isEmpty()) return "";
        try{ return sourceForUri(Uri.parse(uri)); }
        catch(Exception ignored){}
        String s=Prefs.safeString(ctx,K_SOURCE,"");
        return SOURCE_DRIVE.equals(s)?SOURCE_DRIVE:SOURCE_FILE;
    }
    /** Chosen folder's display name, "" when unknown. */
    public static String autoBackupFolderName(Context ctx){
        String uriStr=autoBackupFolder(ctx);
        if(uriStr.isEmpty()) return "";
        try{
            Uri tree=Uri.parse(uriStr);
            Uri doc=DocumentsContract.buildDocumentUriUsingTree(tree,
                    DocumentsContract.getTreeDocumentId(tree));
            try(Cursor c=ctx.getContentResolver().query(doc,new String[]{
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null,null,null)){
                if(c!=null&&c.moveToFirst()){
                    String n=c.getString(0);
                    return n==null?"":n;
                }
            }
        }catch(Exception ignored){}
        return "";
    }
    public static String lastAutoBackupFile(Context ctx){
        return Prefs.safeString(ctx,K_LAST_FILE,"");
    }
    // Daily 9:00 pm Asia/Dhaka, whatever the phone's own timezone is.
    private static Calendar dhakaNow(){
        return Calendar.getInstance(TimeZone.getTimeZone("Asia/Dhaka"));
    }
    /** Most recent 9:00 pm Asia/Dhaka boundary at or before now. */
    public static long lastAutoBackupBoundary(){
        Calendar c=dhakaNow();
        c.set(Calendar.HOUR_OF_DAY,21); c.set(Calendar.MINUTE,0);
        c.set(Calendar.SECOND,0); c.set(Calendar.MILLISECOND,0);
        if(c.getTimeInMillis()>System.currentTimeMillis())
            c.add(Calendar.DAY_OF_YEAR,-1);
        return c.getTimeInMillis();
    }
    /** Next 9:00 pm Asia/Dhaka. */
    public static long nextAutoBackupAt(){
        Calendar c=dhakaNow();
        c.set(Calendar.HOUR_OF_DAY,21); c.set(Calendar.MINUTE,0);
        c.set(Calendar.SECOND,0); c.set(Calendar.MILLISECOND,0);
        if(c.getTimeInMillis()<=System.currentTimeMillis())
            c.add(Calendar.DAY_OF_YEAR,1);
        return c.getTimeInMillis();
    }
    /** On = enabled AND folder chosen AND permission still held. */
    public static boolean autoBackupOn(Context ctx){
        return Prefs.safeBoolean(ctx,K_ON,false)
                &&hasAutoBackupPermission(ctx);
    }
    public static void setAutoBackupOn(Context ctx,boolean on){
        if(on&&!hasAutoBackupPermission(ctx)){
            // Cannot turn on without a writable folder; say so via the
            // attention state instead of pretending it is on.
            Prefs.sp(ctx).edit().putBoolean(K_ON,false).apply();
            recordFailure(ctx,"no folder permission",true);
            return;
        }
        Prefs.sp(ctx).edit().putBoolean(K_ON,on).apply();
        if(on) clearAutoBackupFailure(ctx);
        schedule(ctx);
    }
    /** Interval in days (1 = daily default, 7 = weekly), 1..365. */
    public static int autoBackupIntervalDays(Context ctx){
        int d=Prefs.safeInt(ctx,K_DAYS,1);
        return Math.max(1,Math.min(365,d));
    }
    public static void setAutoBackupIntervalDays(Context ctx,int days){
        Prefs.sp(ctx).edit()
                .putInt(K_DAYS,Math.max(1,Math.min(365,days))).apply();
        schedule(ctx);
    }
    public static long lastAutoBackup(Context ctx){
        return Prefs.safeLong(ctx,K_LAST,0);
    }
    /** Due when today's 9:00 pm Asia/Dhaka backup has not happened
     *  yet (also catches up after the phone was off at 9:00 pm). */
    public static boolean isAutoBackupDue(Context ctx){
        if(!autoBackupOn(ctx)) return false;
        long last=lastAutoBackup(ctx);
        if(last>System.currentTimeMillis()) return true; // clock back
        return last<lastAutoBackupBoundary();
    }
    /** Receipts left out of the most recent backup build (0 = all in). */
    public static int lastReceiptsOmitted(Context ctx){
        return Math.max(0,Prefs.safeInt(ctx,"backup_receipts_omitted",0));
    }
    public static boolean autoBackupNeedsAttention(Context ctx){
        if(Prefs.safeBoolean(ctx,K_ATTENTION,false)) return true;
        // Enabled with a folder whose permission was revoked needs
        // attention even if no write has failed yet.
        return Prefs.safeBoolean(ctx,K_ON,false)
                &&!autoBackupFolder(ctx).isEmpty()
                &&!hasAutoBackupPermission(ctx);
    }
    public static int autoBackupFailCount(Context ctx){
        return Prefs.safeInt(ctx,K_FAIL,0);
    }
    public static String autoBackupLastError(Context ctx){
        return Prefs.safeString(ctx,K_ERROR,"");
    }
    public static void clearAutoBackupFailure(Context ctx){
        Prefs.sp(ctx).edit().putInt(K_FAIL,0)
                .putBoolean(K_ATTENTION,false).putString(K_ERROR,"").apply();
    }

    /** One document in the chosen backup folder. */
    private static class FolderDoc{
        String name; String documentId; long modified;
    }
    /** All documents in the folder, or null if the folder cannot be
     *  listed (caller must not write blind: it could duplicate the
     *  single file or miss the previous good backup). */
    private static List<FolderDoc> listFolderDocs(Context ctx,Uri tree,
                                                  String treeDocId){
        try{
            Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(
                    tree,treeDocId);
            List<FolderDoc> out=new ArrayList<>();
            try(Cursor c=ctx.getContentResolver().query(children,new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED},
                    null,null,null)){
                if(c==null) return null;
                while(c.moveToNext()){
                    FolderDoc d=new FolderDoc();
                    d.documentId=c.getString(0);
                    d.name=c.getString(1);
                    d.modified=c.isNull(2)?0:c.getLong(2);
                    if(d.documentId!=null&&d.name!=null) out.add(d);
                }
            }
            return out;
        }catch(Exception e){ return null; }
    }
    private static boolean isLegacyBackupName(String name){
        return name!=null&&name.startsWith(FILE_PREFIX)
                &&name.endsWith(".json");
    }

    /**
     * Write one auto-backup now (blocking) into the ONE backup file
     * (SINGLE_FILE_NAME), overwriting it in place. No timestamp file
     * is created and nothing is deleted on a normal backup, so a
     * Google Drive folder gets no fresh upload notification each
     * time. Safety, in order:
     * 1. the new backup is built and strictly validated first;
     * 2. the previous good backup is read from the existing single
     *    file (newest valid slot), or — first run after v5.0 — from
     *    the newest valid legacy timestamp backup, and is carried
     *    inside the new file as the previous slot with its SHA-256;
     * 3. the container is re-parsed and must unwrap to exactly the
     *    new backup before anything is written;
     * 4. the same document is overwritten and read back byte for
     *    byte; on any write/verify failure the file's previous
     *    contents are written back (writeUriPreservingOld), so the
     *    previous good backup stays restorable;
     * 5. only after a verified write are legacy timestamp files,
     *    duplicate single-name files and stale temp files removed
     *    (one-time migration), leaving exactly one backup file.
     * If the existing single file cannot even be read, nothing is
     * written at all — a transient Drive error must not destroy a
     * good backup. No notification is sent, ever.
     */
    public static boolean writeAutoBackup(Context ctx){
        if(!Prefs.safeBoolean(ctx,K_ON,false)) return false; // off: no failure
        synchronized(AUTO_LOCK){
            String uriStr=autoBackupFolder(ctx);
            if(uriStr.isEmpty()){
                recordFailure(ctx,"no folder chosen",true);
                return false;
            }
            if(!hasAutoBackupPermission(ctx)){
                recordFailure(ctx,"folder permission revoked",true);
                return false;
            }
            String json=backupJson(ctx);
            // Corruption guard: never write a backup that does not
            // itself pass strict validation.
            if(json==null||validateBackupJson(json)!=null){
                recordFailure(ctx,"could not build valid backup",false);
                return false;
            }
            Uri tree=Uri.parse(uriStr);
            ContentResolver cr=ctx.getContentResolver();
            String treeDocId;
            Uri parent;
            try{
                treeDocId=DocumentsContract.getTreeDocumentId(tree);
                parent=DocumentsContract.buildDocumentUriUsingTree(
                        tree,treeDocId);
            }catch(Exception e){
                recordFailure(ctx,"bad folder: "+e.getMessage(),true);
                return false;
            }
            List<FolderDoc> docs=listFolderDocs(ctx,tree,treeDocId);
            if(docs==null){
                recordFailure(ctx,"backup folder cannot be listed",false);
                return false;
            }
            FolderDoc single=null;
            List<FolderDoc> legacy=new ArrayList<>();
            List<FolderDoc> duplicates=new ArrayList<>();
            List<FolderDoc> staleTmp=new ArrayList<>();
            for(FolderDoc d:docs){
                if(SINGLE_FILE_NAME.equals(d.name)){
                    if(single==null||d.modified>single.modified){
                        if(single!=null) duplicates.add(single);
                        single=d;
                    }else duplicates.add(d);
                }else if(d.name.startsWith(".tmp-"+FILE_PREFIX)
                        &&d.name.endsWith(".json")) staleTmp.add(d);
                else if(isLegacyBackupName(d.name)) legacy.add(d);
            }
            Collections.sort(legacy,(a,b)->b.name.compareTo(a.name));
            // Previous good backup + its generation.
            String previous=null;
            long previousGeneration=0;
            long maxGeneration=0;
            if(single!=null){
                Uri singleUri=DocumentsContract.buildDocumentUriUsingTree(
                        tree,single.documentId);
                byte[] oldBytes;
                try{ oldBytes=readUriBytes(ctx,singleUri); }
                catch(Exception e){
                    // Unreadable right now: do not overwrite what may
                    // be the only good backup.
                    recordFailure(ctx,"existing backup cannot be read",
                            false);
                    return false;
                }
                if(oldBytes==null){
                    recordFailure(ctx,"existing backup cannot be read",
                            false);
                    return false;
                }
                if(oldBytes.length>0){
                    String oldText=null;
                    try{
                        oldText=StandardCharsets.UTF_8.newDecoder()
                                .onMalformedInput(java.nio.charset
                                        .CodingErrorAction.REPORT)
                                .onUnmappableCharacter(java.nio.charset
                                        .CodingErrorAction.REPORT)
                                .decode(java.nio.ByteBuffer.wrap(oldBytes))
                                .toString();
                    }catch(Exception ignored){}
                    if(oldText!=null&&isSingleFileContainer(oldText)){
                        maxGeneration=maxContainerGeneration(oldText);
                        List<Slot> slots=validContainerSlots(oldText);
                        if(!slots.isEmpty()){
                            previous=slots.get(0).backup;
                            previousGeneration=slots.get(0).generation;
                        }
                    }else if(oldText!=null
                            &&validateBackupJson(oldText)==null
                            &&!isEncryptedBackup(oldText)){
                        previous=oldText; // plain backup under the name
                    }
                    // Corrupt content holds no valid backup to keep;
                    // overwriting it loses nothing restorable.
                }
            }
            if(previous==null&&!duplicates.isEmpty()){
                // A duplicate single-name file (Drive allows them)
                // may hold the valid previous backup when the chosen
                // one is corrupt; check before migration cleanup
                // removes the duplicates.
                Collections.sort(duplicates,
                        (a,b)->Long.compare(b.modified,a.modified));
                for(FolderDoc d:duplicates){
                    String text=readUri(ctx,DocumentsContract
                            .buildDocumentUriUsingTree(tree,d.documentId));
                    if(text!=null&&validateBackupJson(text)==null
                            &&!isEncryptedBackup(text)){
                        if(isSingleFileContainer(text)){
                            maxGeneration=Math.max(maxGeneration,
                                    maxContainerGeneration(text));
                            List<Slot> slots=validContainerSlots(text);
                            if(!slots.isEmpty()){
                                previous=slots.get(0).backup;
                                previousGeneration=slots.get(0).generation;
                            }
                        }else previous=text;
                        if(previous!=null) break;
                    }
                }
            }
            if(previous==null){
                // Migration seed: newest valid legacy timestamp
                // backup becomes the previous slot, so the last
                // pre-v5.1 backup stays restorable from the one file.
                for(FolderDoc d:legacy){
                    String text=readUri(ctx,DocumentsContract
                            .buildDocumentUriUsingTree(tree,d.documentId));
                    if(text!=null&&validateBackupJson(text)==null
                            &&!isEncryptedBackup(text)){
                        previous=unwrapBackupText(text);
                        break;
                    }
                }
            }
            String container=buildContainer(json,maxGeneration+1,
                    previous,previousGeneration);
            if(container==null){
                recordFailure(ctx,"could not build valid backup",false);
                return false;
            }
            byte[] bytes=container.getBytes(StandardCharsets.UTF_8);
            Uri target;
            boolean created=false;
            if(single!=null){
                target=DocumentsContract.buildDocumentUriUsingTree(
                        tree,single.documentId);
            }else{
                try{
                    target=DocumentsContract.createDocument(cr,parent,
                            "application/json",SINGLE_FILE_NAME);
                }catch(Exception e){ target=null; }
                if(target==null){
                    recordFailure(ctx,"backup file cannot be created",
                            false);
                    return false;
                }
                created=true;
                // Some providers rename on a name collision instead
                // of reusing; a renamed file would not be found as
                // the single file next time and backups would pile
                // up again, so refuse it (nothing written yet).
                String createdName=null;
                try(Cursor c=cr.query(target,new String[]{
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                        null,null,null)){
                    if(c!=null&&c.moveToFirst()) createdName=c.getString(0);
                }catch(Exception ignored){}
                if(createdName!=null&&!SINGLE_FILE_NAME.equals(createdName)){
                    try{ DocumentsContract.deleteDocument(cr,target); }
                    catch(Exception ignored){}
                    recordFailure(ctx,"backup file name changed by folder",
                            false);
                    return false;
                }
            }
            // Overwrite the same document; verify byte for byte; on
            // failure the previous contents are written back.
            if(!writeUriPreservingOld(ctx,target,bytes)){
                if(created){
                    // Do not leave a new empty/corrupt single file
                    // behind; the legacy backups are untouched.
                    try{ DocumentsContract.deleteDocument(cr,target); }
                    catch(Exception ignored){}
                }
                recordFailure(ctx,"backup write/verify failed",false);
                return false;
            }
            // Verified in place. One-time migration cleanup so the
            // folder holds exactly one backup file; a cleanup
            // failure never undoes the successful backup.
            boolean cleaned=true;
            List<FolderDoc> remove=new ArrayList<>();
            remove.addAll(legacy); remove.addAll(duplicates);
            remove.addAll(staleTmp);
            for(FolderDoc d:remove){
                try{
                    if(!DocumentsContract.deleteDocument(cr,DocumentsContract
                            .buildDocumentUriUsingTree(tree,d.documentId)))
                        cleaned=false;
                }catch(Exception e){ cleaned=false; }
            }
            Prefs.sp(ctx).edit()
                    .putLong(K_LAST,System.currentTimeMillis())
                    .putString(K_LAST_FILE,SINGLE_FILE_NAME).commit();
            clearAutoBackupFailure(ctx);
            int omittedReceipts=lastReceiptsOmitted(ctx);
            if(omittedReceipts>0){
                // Backup written, but some receipt photos did not
                // fit — surface it instead of silently dropping.
                Prefs.sp(ctx).edit().putBoolean(K_ATTENTION,true)
                        .putString(K_ERROR,omittedReceipts
                                +" receipt photo(s) did not fit in backup")
                        .apply();
            }else if(!cleaned){
                Prefs.sp(ctx).edit().putBoolean(K_ATTENTION,true)
                        .putString(K_ERROR,
                                "old backup files could not be removed")
                        .apply();
            }
            return true;
        }
    }
    private static void recordFailure(Context ctx,String error){
        recordFailure(ctx,error,false);
    }
    private static void recordFailure(Context ctx,String error,
                                      boolean immediateAttention){
        SharedPreferences sp=Prefs.sp(ctx);
        int fails=Prefs.safeInt(ctx,K_FAIL,0)+1;
        sp.edit().putInt(K_FAIL,fails)
                .putBoolean(K_ATTENTION,immediateAttention||fails>=3)
                .putString(K_ERROR,error==null?"":error).apply();
    }

    public static class AutoBackupFile{
        public String name; public Uri uri; public long modified;
        /** Generation inside the single file, or -1 for a plain
         *  (legacy timestamp) backup file. */
        public long slotGeneration=-1;
    }
    /** Restore choices in the chosen folder, newest first: the
     *  single file's newest slot, its previous slot, then any
     *  legacy timestamp backups still present (pre-v5.1 migration —
     *  they restore exactly as before). */
    public static List<AutoBackupFile> listAutoBackups(Context ctx){
        List<AutoBackupFile> out=new ArrayList<>();
        String uriStr=autoBackupFolder(ctx);
        if(uriStr.isEmpty()||!hasAutoBackupPermission(ctx)) return out;
        Uri tree=Uri.parse(uriStr);
        List<FolderDoc> docs;
        try{
            docs=listFolderDocs(ctx,tree,
                    DocumentsContract.getTreeDocumentId(tree));
        }catch(Exception e){ docs=null; }
        if(docs==null) return out;
        FolderDoc single=null;
        List<FolderDoc> legacy=new ArrayList<>();
        for(FolderDoc d:docs){
            if(SINGLE_FILE_NAME.equals(d.name)){
                if(single==null||d.modified>single.modified) single=d;
            }else if(isLegacyBackupName(d.name)) legacy.add(d);
        }
        if(single!=null){
            Uri singleUri=DocumentsContract.buildDocumentUriUsingTree(
                    tree,single.documentId);
            String text=readUri(ctx,singleUri);
            List<Slot> slots=text==null?new ArrayList<>()
                    :validContainerSlots(text);
            if(slots.isEmpty()){
                // Unreadable/corrupt single file: still offer it, so
                // Restore reports the real problem instead of
                // claiming the folder has no backup.
                AutoBackupFile f=new AutoBackupFile();
                f.name=single.name; f.uri=singleUri;
                f.modified=single.modified;
                out.add(f);
            }else{
                for(int i=0;i<slots.size();i++){
                    Slot slot=slots.get(i);
                    AutoBackupFile f=new AutoBackupFile();
                    f.uri=singleUri;
                    f.slotGeneration=slot.generation;
                    f.modified=slot.exportedAt>0?slot.exportedAt
                            :single.modified;
                    f.name=i==0?SINGLE_FILE_NAME
                            :SINGLE_FILE_NAME+" (\u0986\u0997\u09c7\u09b0"
                            +" / Previous"
                            +(slot.exportedAt>0?" \u2022 "+new SimpleDateFormat(
                                    "d MMM, h:mm a",Locale.ENGLISH)
                                    .format(new Date(slot.exportedAt)):"")
                            +")";
                    out.add(f);
                }
            }
        }
        Collections.sort(legacy,(a,b)->b.name.compareTo(a.name));
        for(FolderDoc d:legacy){
            AutoBackupFile f=new AutoBackupFile();
            f.name=d.name;
            f.uri=DocumentsContract.buildDocumentUriUsingTree(
                    tree,d.documentId);
            f.modified=d.modified;
            out.add(f);
        }
        return out;
    }
    /** Plain backup JSON for a Restore choice: the chosen slot of
     *  the single file (checksum + strict validation checked; if
     *  that exact generation is gone/corrupt, the newest valid slot
     *  is used), or the legacy file's own contents. Null on error. */
    public static String readAutoBackupFile(Context ctx,AutoBackupFile f){
        if(f==null) return null;
        String text=readUri(ctx,f.uri);
        if(text==null) return null;
        if(f.slotGeneration<0||!isSingleFileContainer(text)) return text;
        List<Slot> slots=validContainerSlots(text);
        for(Slot slot:slots)
            if(slot.generation==f.slotGeneration) return slot.backup;
        return slots.isEmpty()?null:slots.get(0).backup;
    }

    /** Re-arm the daily 9:00 pm Asia/Dhaka alarm (ReminderReceiver). */
    public static void schedule(Context ctx){
        try{ ReminderReceiver.scheduleAll(ctx); }catch(Exception ignored){}
    }
    public static void rescheduleAfterBoot(Context ctx){ schedule(ctx); }
}
