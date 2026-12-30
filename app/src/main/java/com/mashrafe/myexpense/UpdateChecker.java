package com.mashrafe.myexpense;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Update system via GitHub Releases (Mashrafe0274/MyExpense).
 * - Background check about every 15 minutes (one-shot RTC_WAKEUP alarm
 *   re-armed by each receiver run; opening the app preserves the due
 *   time instead of postponing it), only while auto-check is ON.
 *   No internet = silent, retry next cycle.
 * - New version: exactly one notification per version. The version is only
 *   marked as notified after the notification is actually posted; if the
 *   notification permission is missing / notifications are blocked, nothing
 *   is marked and the next cycle tries again.
 * - Pending version + changelog + APK download URL are stored for the
 *   in-app bottom-sheet popup shown on app open.
 * - Release body must NOT show a readable changelog on GitHub (user rule
 *   2026-12-30). The body is only a title line plus an encoded block:
 *   {@code # <!--MSC1:<base64 of the numbered Bangla changelog lines>-->}
 *   The HTML comment is invisible on the rendered GitHub page and the
 *   Base64 is unreadable; the app decodes it for the popup only.
 *   See {@link #decodeChangelogBody(String)}.
 * - The current version always comes from the package manifest
 *   (PackageInfo versionName/versionCode) — the single source of truth.
 *   Never hard-code a version string here.
 */
public class UpdateChecker {
    public static final String GITHUB_OWNER="Mashrafe0274";
    public static final String GITHUB_REPO="MyExpense";

    /** Intent extra set on the notification tap intent so MainActivity can
     *  open the update sheet (also handle it in onNewIntent). */
    public static final String EXTRA_OPEN_UPDATE="open_update";

    private static final int NOTIF_ID=88;

    /** Notification channel for the one-per-version update alert. */
    public static final String CH_UPDATE="updates";

    /**
     * @deprecated Cache of the manifest versionName, kept only so existing
     * call sites keep compiling. It is filled from PackageInfo the first
     * time any Context-taking method here runs; before that it is "".
     * Prefer {@link #currentVersion(Context)} everywhere.
     */
    @Deprecated
    public static volatile String CURRENT_VERSION="";
    private static volatile long cachedVersionCode=-1;

    /** Current versionName from the package manifest (e.g. "1.4"). */
    public static String currentVersion(Context ctx){
        refreshVersion(ctx);
        return CURRENT_VERSION;
    }

    /** Current versionCode from the package manifest (e.g. 5), or -1. */
    public static long currentVersionCode(Context ctx){
        refreshVersion(ctx);
        return cachedVersionCode;
    }

    private static void refreshVersion(Context ctx){
        if(ctx==null||!CURRENT_VERSION.isEmpty()) return;
        try{
            PackageInfo pi=ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(),0);
            if(pi.versionName!=null) CURRENT_VERSION=pi.versionName;
            cachedVersionCode=Build.VERSION.SDK_INT>=28
                    ?pi.getLongVersionCode():pi.versionCode;
        }catch(Exception ignored){
            // Leave cache empty; retried on the next call.
        }
    }

    public static boolean configured(){ return true; }

    /**
     * Decode the hidden changelog block from a GitHub release body.
     * Expected body format (nothing readable on the GitHub page):
     * <pre>
     * # My Expense Version 1.5
     *
     * # &lt;!--MSC1:BASE64_OF_NUMBERED_CHANGELOG_LINES--&gt;
     * </pre>
     * Both lines start with '#': the second renders as an empty heading
     * (invisible) on GitHub, and pre-1.5 parsers skip '#' lines, so an
     * old installed version shows its generic line instead of garbage.
     * The Base64 payload is the UTF-8 numbered changelog, one item per
     * line (e.g. "1. ...\n2. ..."). A bare {@code MSC1:...} line without
     * the HTML comment wrapper is also accepted. Whitespace/newlines
     * inside the payload are ignored.
     *
     * @return the decoded changelog text, or null if there is no valid
     *         encoded block (caller then falls back to plain lines).
     */
    public static String decodeChangelogBody(String body){
        if(body==null||body.isEmpty()) return null;
        java.util.regex.Matcher m=java.util.regex.Pattern
                .compile("MSC1:([A-Za-z0-9+/=\\s]+?)(?:-->|$)",
                        java.util.regex.Pattern.MULTILINE)
                .matcher(body);
        if(!m.find()) return null;
        String b64=m.group(1).replaceAll("\\s+","");
        if(b64.isEmpty()) return null;
        try{
            byte[] raw=java.util.Base64.getDecoder().decode(b64);
            String text=new String(raw,"UTF-8").trim();
            return text.isEmpty()?null:text;
        }catch(Exception e){
            return null; // corrupt block: caller shows the generic line
        }
    }

    public interface Callback{ void done(boolean ok,String latestTag,String url,String error); }

    /**
     * Raw "look automatically" toggle, ignoring Stay. Default ON.
     * v2.7 one-time migration: installs that somehow had auto-check
     * OFF (the reported v2.4 state: no popup, no notification) are
     * switched back ON once; the user can turn it OFF again in
     * Settings and that later choice is respected.
     */
    public static boolean autoUpdateOn(Context ctx){
        SharedPreferences sp=Prefs.sp(ctx);
        if(!sp.getBoolean("update_auto_default_v27",false)){
            sp.edit().putBoolean("auto_update",true)
                    .putBoolean("update_auto_default_v27",true).commit();
            return true;
        }
        return sp.getBoolean("auto_update",true);
    }

    /** Raw "Stay on this version" toggle. */
    public static boolean stayOn(Context ctx){
        return Prefs.sp(ctx).getBoolean("stay_current",false);
    }

    public static boolean autoCheckOn(Context ctx){
        refreshVersion(ctx);
        return autoUpdateOn(ctx) && !stayOn(ctx);
    }

    /**
     * Set the auto-check toggle (checker-side flag). Turning it OFF
     * suppresses the automatic pending-update popup and background
     * notifications (see {@link #shouldShowPendingPopup(Context)}); the
     * stored pending version is kept so a manual check can still show
     * it. Prefer this over writing "auto_update" directly.
     */
    public static void setAutoUpdate(Context ctx,boolean on){
        Prefs.sp(ctx).edit().putBoolean("auto_update",on)
                .putBoolean("update_auto_default_v27",true).commit();
        if(on&&!stayOn(ctx)) scheduleBackgroundSoon(ctx,60_000L);
        else scheduleBackground(ctx); // cancels when OFF / Stay ON
    }

    /** Set the Stay toggle; reschedules/cancels the background check. */
    public static void setStay(Context ctx,boolean on){
        Prefs.sp(ctx).edit().putBoolean("stay_current",on).commit();
        if(!on&&autoUpdateOn(ctx)) scheduleBackgroundSoon(ctx,60_000L);
        else scheduleBackground(ctx); // cancels while Stay is ON
    }

    /** Stored pending (newer) version tag, or "" if none. */
    public static String pendingVersion(Context ctx){
        String v=Prefs.sp(ctx).getString("pending_version","");
        return v==null?"":v;
    }

    /**
     * Gate for the AUTOMATIC pending-update popup (app open, background
     * check, notification-tap auto-open): show it only when auto-check
     * is ON, Stay is OFF, and a newer version is actually pending.
     * Turning auto-check OFF therefore suppresses a pending popup even
     * if the pending version was stored earlier. A manual check must
     * NOT use this gate — it reports through
     * {@link #checkManual(Context,ManualCallback)} instead, so the user
     * always gets a result message.
     */
    public static boolean shouldShowPendingPopup(Context ctx){
        if(!autoCheckOn(ctx)) return false;
        String pending=pendingVersion(ctx);
        return !pending.isEmpty() && isNewer(ctx,pending);
    }

    // ---- download / install state machine ----------------------------
    // One download at a time, identified by a generation token. Cancel
    // invalidates the token, so an immediate retry gets a fresh token
    // and the cancelled thread can no longer write progress, clear the
    // new download's connection, verify, or start an install — no
    // double-download race on the shared update.apk file.
    // MainActivity must: token=beginDownload(ctx) (0 = already busy,
    // do not start); check isDownloadCurrent(token) in the read loop
    // and before verify/install; registerDownloadConnection(token,con)
    // right after opening the connection; cancel via
    // cancelDownload(ctx,token); finally finishDownload(ctx,token).
    private static long downloadGen=0;
    private static long activeDownload=0;      // token, 0 = none
    private static HttpURLConnection activeDownloadCon=null;
    private static boolean installInProgress=false;

    /** Start a download; returns its token, or 0 if one is running. */
    public static synchronized long beginDownload(Context ctx){
        if(activeDownload!=0||installInProgress) return 0;
        activeDownload=++downloadGen;
        Prefs.sp(ctx).edit()
                .putBoolean("update_download_active",true)
                .putBoolean("update_install_in_progress",false)
                .putBoolean("update_download_cancelled",false).apply();
        return activeDownload;
    }

    /** True only while {@code token} is still the live download. */
    public static synchronized boolean isDownloadCurrent(long token){
        return token!=0 && token==activeDownload;
    }

    public static synchronized boolean downloadActive(){
        return activeDownload!=0;
    }

    public static synchronized boolean installInProgress(){
        return installInProgress;
    }

    /**
     * Attach the live connection so cancel can disconnect it. Returns
     * false (and disconnects {@code con}) if the token was already
     * cancelled/superseded — the caller must abort in that case.
     */
    public static boolean registerDownloadConnection(long token,
                                                     HttpURLConnection con){
        synchronized(UpdateChecker.class){
            if(isDownloadCurrent(token)){ activeDownloadCon=con; return true; }
        }
        try{ con.disconnect(); }catch(Exception ignored){}
        return false;
    }

    /**
     * Cancel the download with this token: invalidates it at once (an
     * immediate retry via beginDownload() gets a new token) and
     * disconnects its connection. A stale token cancels nothing, so a
     * late cancel tap can never kill the retry that replaced it.
     * Returns true if this call actually cancelled the live download.
     */
    public static boolean cancelDownload(Context ctx,long token){
        HttpURLConnection con;
        synchronized(UpdateChecker.class){
            if(!isDownloadCurrent(token)) return false;
            activeDownload=0;
            con=activeDownloadCon; activeDownloadCon=null;
        }
        if(con!=null) try{ con.disconnect(); }catch(Exception ignored){}
        Prefs.sp(ctx).edit()
                .putBoolean("update_download_active",false)
                .putBoolean("update_download_cancelled",true).apply();
        return true;
    }

    /**
     * Download thread finished (success, failure or cancelled). Only
     * the live token clears the state; a superseded thread's finally
     * block must not clear the retry's state. Returns true if cleared.
     */
    public static synchronized boolean finishDownload(Context ctx,long token){
        if(!isDownloadCurrent(token)) return false;
        activeDownload=0; activeDownloadCon=null;
        Prefs.sp(ctx).edit()
                .putBoolean("update_download_active",false).apply();
        return true;
    }

    /**
     * Hand a verified download over to the installer: ends the
     * download state and marks install in progress. Returns false if
     * the token is stale (cancelled while verifying) — do not install.
     */
    public static synchronized boolean beginInstall(Context ctx,long token){
        if(!isDownloadCurrent(token)) return false;
        activeDownload=0; activeDownloadCon=null;
        installInProgress=true;
        Prefs.sp(ctx).edit()
                .putBoolean("update_download_active",false)
                .putBoolean("update_install_in_progress",true).apply();
        return true;
    }

    /** Install confirmation screen is up (InstallReceiver pending). */
    public static synchronized void markInstallPending(Context ctx){
        installInProgress=true;
        Prefs.sp(ctx).edit()
                .putBoolean("update_install_in_progress",true).apply();
    }

    /**
     * Reset download/install state after a FINAL install result, so
     * the Update button can be used again. Crucially this includes
     * user cancellation (STATUS_FAILURE_ABORTED): the pending version
     * is kept (InstallReceiver only clears it on success), so tapping
     * Update retries the same update. Called by InstallReceiver
     * before it broadcasts, so any UI reacting to the result already
     * sees the reset state.
     */
    public static synchronized void resetAfterInstallResult(Context ctx,
                                                             int status){
        activeDownload=0; activeDownloadCon=null;
        installInProgress=false;
        downloadGen++; // invalidate any token still held by old threads
        Prefs.sp(ctx).edit()
                .putBoolean("update_download_active",false)
                .putBoolean("update_install_in_progress",false)
                .putBoolean("update_download_cancelled",false).apply();
    }

    /** True when tapping Update can start a fresh download/install. */
    public static synchronized boolean canRetryUpdate(Context ctx){
        return activeDownload==0 && !installInProgress
                && !pendingVersion(ctx).isEmpty()
                && isNewer(ctx,pendingVersion(ctx));
    }

    private static PendingIntent backgroundPendingIntent(Context ctx){
        Intent i=new Intent(ctx,UpdateAlarmReceiver.class);
        return PendingIntent.getBroadcast(ctx,201,i,
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }

    private static void scheduleAt(Context ctx,long when){
        AlarmManager am=(AlarmManager)ctx.getSystemService(Context.ALARM_SERVICE);
        if(am==null) return;
        PendingIntent pi=backgroundPendingIntent(ctx);
        if(!autoCheckOn(ctx)){
            am.cancel(pi);
            Prefs.sp(ctx).edit().remove("update_next_background_check").commit();
            return;
        }
        long now=System.currentTimeMillis();
        if(when<now+5_000L) when=now+5_000L;
        // One-shot + allow-while-idle: far less likely to be deferred
        // for hours than setInexactRepeating, and each receiver run
        // re-arms the next cycle. Still inexact (no exact-alarm
        // permission needed); Android may batch it a little.
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,pi);
        Prefs.sp(ctx).edit().putLong("update_next_background_check",when).commit();
    }

    /**
     * Schedule/cancel the ~15-minute background check. If a check is
     * already due in the future, that due time is preserved and merely
     * re-armed — the old code reset the repeating alarm to now+15min
     * on every app open, so frequent opens postponed the background
     * check indefinitely.
     */
    public static void scheduleBackground(Context ctx){
        refreshVersion(ctx);
        if(!autoCheckOn(ctx)){ scheduleAt(ctx,0); return; }
        long now=System.currentTimeMillis();
        long next=Prefs.sp(ctx).getLong("update_next_background_check",0);
        if(next>now&&next<=now+20L*60_000L) scheduleAt(ctx,next);
        else scheduleAt(ctx,now+AlarmManager.INTERVAL_FIFTEEN_MINUTES);
    }

    /** Schedule the next background check after a short delay
     *  (boot / package replaced / auto-check just switched ON). */
    public static void scheduleBackgroundSoon(Context ctx,long delayMs){
        refreshVersion(ctx);
        scheduleAt(ctx,System.currentTimeMillis()+Math.max(5_000L,delayMs));
    }

    /** Receiver entry point: arm the following cycle (~15 min)
     *  before running this cycle's check, so the chain survives. */
    public static void scheduleNextBackground(Context ctx){
        refreshVersion(ctx);
        scheduleAt(ctx,System.currentTimeMillis()
                +AlarmManager.INTERVAL_FIFTEEN_MINUTES);
    }

    /** True if this app may ask the system to install packages
     *  ("Install unknown apps" permission granted for this app). */
    public static boolean canRequestPackageInstalls(Context ctx){
        try{ return ctx.getPackageManager().canRequestPackageInstalls(); }
        catch(Exception e){ return false; }
    }

    /** Settings screen where the user grants "Install unknown apps"
     *  for this app. Start it (catch ActivityNotFoundException) when
     *  {@link #canRequestPackageInstalls(Context)} is false. */
    public static Intent installPermissionIntent(Context ctx){
        Intent i=new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:"+ctx.getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    /** True if a system notification posted now would actually be shown:
     *  POST_NOTIFICATIONS granted (Android 13+) and notifications enabled. */
    public static boolean notificationsAllowed(Context ctx){
        if(Build.VERSION.SDK_INT>=33
                &&ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        !=PackageManager.PERMISSION_GRANTED)
            return false;
        NotificationManager nm=(NotificationManager)
                ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if(nm==null||!nm.areNotificationsEnabled()) return false;
        NotificationChannel ch=nm.getNotificationChannel(CH_UPDATE);
        return ch==null
                ||ch.getImportance()!=NotificationManager.IMPORTANCE_NONE;
    }

    /** Post the one-per-version notification for a stored pending
     *  update, e.g. right after the user grants notification
     *  permission. No-op when nothing newer is pending. */
    public static void notifyPendingIfNeeded(Context ctx){
        String pending=pendingVersion(ctx);
        if(!pending.isEmpty()&&isNewer(ctx,pending)) notifyOnce(ctx,pending);
    }

    /**
     * Manual ("Check for updates" tap) result. {@code message} is
     * always a non-empty, user-ready line in the app language —
     * including when Stay is ON or auto-check is OFF, where the
     * automatic popup is suppressed but a manual check must still
     * tell the user what it found. {@code newer} says whether
     * {@code latestTag} is newer than the installed version.
     */
    public interface ManualCallback{
        void done(boolean ok,boolean newer,String latestTag,String url,
                  String error,String message);
    }

    /**
     * Manual check: always reports a result/message through the
     * callback (exactly once, background thread), even with Stay ON
     * or auto-check OFF. It does not rely on the automatic popup;
     * the caller shows {@code message} (and may open the update
     * sheet itself when {@code newer}). A system notification is
     * posted only when auto-check is ON and Stay is OFF, exactly
     * once per version, so it is still there after tapping Later.
     * The pending version/changelog are still stored, so the sheet
     * and a later retry work.
     */
    public static void checkManual(final Context ctx,final ManualCallback cb){
        final Context app=ctx.getApplicationContext();
        checkInternal(app,true,(ok,tag,url,err)->{
            boolean newer=ok&&tag!=null&&isNewer(app,tag);
            String message;
            boolean bn=Prefs.bn(app);
            if(!ok){
                String detail=err==null?"":err.trim();
                if(detail.length()>140) detail=detail.substring(0,140);
                boolean limited=detail.contains("HTTP 403")
                        ||detail.contains("HTTP 429");
                if(limited)
                    message=bn?"GitHub এই মুহূর্তে Update চেক সীমিত করেছে (rate limit), বিকল্প পথেও পাওয়া যায়নি। কিছুক্ষণ পরে আবার চেষ্টা করুন।"
                            +" ("+detail+")"
                            :"GitHub is rate-limiting update checks right now and the fallback path also failed. Try again in a little while. ("+detail+")";
                else
                    message=bn?"Update চেক করা যায়নি — GitHub-এ পৌঁছানো যায়নি। Internet চালু আছে কিনা দেখে আবার চেষ্টা করুন।"
                            +(detail.isEmpty()?"":" ("+detail+")")
                            :"Could not check for updates — GitHub could not be reached. Check your internet and try again."
                            +(detail.isEmpty()?"":" ("+detail+")");
            }else if(newer&&stayOn(app)){
                message=bn?"নতুন version "+tag+" এসেছে, কিন্তু \"Stay\" চালু থাকায় Update-এর খবর দেখানো হচ্ছে না। চাইলে Stay বন্ধ করে Update করুন।"
                        :"Version "+tag+" is available, but Stay is ON so update alerts are off. Turn Stay off to update.";
            }else if(newer){
                message=bn?"নতুন version "+tag+" এসেছে।"
                        :"Version "+tag+" is available.";
            }else{
                message=bn?"আপনি সর্বশেষ version-এই আছেন (Version "
                                +currentVersion(app)+")।"
                        :"You are already on the latest version ("
                                +currentVersion(app)+").";
            }
            if(cb!=null) cb.done(ok,newer,tag,url,err,message);
        });
    }

    /**
     * Check GitHub for the latest release on a background thread.
     * The callback (if any) is invoked exactly once, on that background
     * thread — post to a Handler before touching UI. Offline / any error:
     * callback gets ok=false and nothing is shown to the user here.
     * This is the automatic/background entry point: with auto-check
     * OFF or Stay ON it posts no notification and the pending popup
     * stays suppressed ({@link #shouldShowPendingPopup(Context)}).
     * For a user-tapped check use
     * {@link #checkManual(Context,ManualCallback)}.
     */
    public static void check(Context ctx,Callback cb){
        checkInternal(ctx,false,cb);
    }

    // Concurrent checks (app-open + background alarm + manual tap)
    // are de-duplicated into one network fetch; every queued callback
    // still fires exactly once.
    private static boolean checkInFlight=false;
    private static final java.util.List<Callback> queuedCallbacks=
            new java.util.ArrayList<>();

    private static void checkInternal(Context ctx,final boolean manual,
                                      Callback cb){
        final Context app=ctx.getApplicationContext();
        refreshVersion(app);
        synchronized(UpdateChecker.class){
            if(checkInFlight){
                if(cb!=null) queuedCallbacks.add(cb);
                return;
            }
            checkInFlight=true;
            if(cb!=null) queuedCallbacks.add(cb);
        }
        new Thread(()->{
            boolean ok=false; String tag=null,url=null,error=null;
            try{
                Prefs.sp(app).edit()
                        .putLong("update_last_attempt",System.currentTimeMillis())
                        .commit();
                FetchResult r=fetchLatest(app,manual);
                tag=r.tag; url=r.url;
                boolean newer=isNewer(app,tag);
                SharedPreferences.Editor ed=Prefs.sp(app).edit()
                        .putLong("update_last_check",System.currentTimeMillis())
                        .putString("update_latest",tag)
                        .putString("update_url",url)
                        .remove("update_last_error")
                        .remove("update_last_error_time");
                if(r.etag!=null) ed.putString("update_etag",r.etag);
                if(newer){
                    ed.putString("pending_version",tag)
                      .putString("pending_changelog",r.body)
                      .putString("pending_apk_url",r.apkUrl)
                      .putLong("pending_apk_size",r.apkSize)
                      .putString("pending_apk_digest",r.apkDigest)
                      .putString("pending_release_url",url);
                }else{
                    ed.remove("pending_version").remove("pending_changelog")
                      .remove("pending_apk_url").remove("pending_release_url")
                      .remove("pending_apk_size").remove("pending_apk_digest");
                }
                // commit(), not apply(): a background process may be
                // killed right after the alarm; the pending version
                // and notification markers must already be on disk.
                ed.commit();
                // One notification per version whenever auto-check is
                // ON (manual taps included, so it survives Later);
                // never with auto-check OFF / Stay ON. Also runs on
                // an ETag-304 / fallback result, so granting the
                // notification permission later still produces it.
                if(newer&&autoCheckOn(app)) notifyOnce(app,tag);
                ok=true;
            }catch(Exception e){
                error=describeError(e);
                try{
                    Prefs.sp(app).edit()
                            .putString("update_last_error",error)
                            .putLong("update_last_error_time",
                                    System.currentTimeMillis())
                            .commit();
                }catch(Exception ignored){}
            }
            java.util.List<Callback> callbacks;
            synchronized(UpdateChecker.class){
                callbacks=new java.util.ArrayList<>(queuedCallbacks);
                queuedCallbacks.clear();
                checkInFlight=false;
            }
            for(Callback c:callbacks){
                try{ c.done(ok,tag,url,error); }catch(Exception ignored){}
            }
        }).start();
    }

    private static String describeError(Exception e){
        String m=e==null?null:e.getMessage();
        if(m!=null&&!m.trim().isEmpty()) return m.trim();
        return e==null?"unknown error":e.getClass().getSimpleName();
    }

    private static final class FetchResult{
        String tag="",url="",body="",apkUrl="",apkDigest="",etag=null;
        long apkSize=0;
    }

    /**
     * Latest release via the GitHub API, with two safety nets the old
     * code lacked (the reported failure: manual check on v2.4 said
     * "no internet" while releases existed):
     * 1. ETag conditional request — an unchanged release answers 304
     *    and does not burn the unauthenticated 60/hour API quota, so
     *    checking on every app open stays cheap.
     * 2. If the API fails anyway (403/429 rate limit on a shared
     *    mobile IP, 5xx, network error), fall back to the plain
     *    github.com "releases/latest" redirect, which is not API
     *    rate-limited, and build the APK URL from the tag.
     * Manual checks get one extra full retry.
     */
    private static FetchResult fetchLatest(Context app,boolean manual)
            throws Exception{
        Exception last=null;
        int attempts=manual?2:1;
        for(int attempt=1;attempt<=attempts;attempt++){
            try{
                return fetchViaApi(app);
            }catch(Exception apiError){
                last=apiError;
                try{
                    return fetchViaRedirect(app);
                }catch(Exception fallbackError){
                    last=new Exception(describeError(apiError)
                            +" | fallback: "+describeError(fallbackError));
                }
            }
            if(attempt<attempts){
                try{ Thread.sleep(1200L); }
                catch(InterruptedException ie){
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        throw last==null?new Exception("update check failed"):last;
    }

    private static FetchResult fetchViaApi(Context app) throws Exception{
        HttpURLConnection con=null;
        try{
            URL u=new URL("https://api.github.com/repos/"+GITHUB_OWNER
                    +"/"+GITHUB_REPO+"/releases/latest");
            con=(HttpURLConnection)u.openConnection();
            con.setConnectTimeout(6000); con.setReadTimeout(6000);
            con.setUseCaches(false);
            con.setRequestProperty("Accept","application/vnd.github+json");
            con.setRequestProperty("X-GitHub-Api-Version","2022-11-28");
            con.setRequestProperty("User-Agent",
                    "MyExpense/"+currentVersion(app));
            String etag=Prefs.sp(app).getString("update_etag","");
            if(etag!=null&&!etag.isEmpty())
                con.setRequestProperty("If-None-Match",etag);
            int code=con.getResponseCode();
            if(code==304){
                String tag=Prefs.sp(app).getString("update_latest","");
                if(tag==null||tag.isEmpty())
                    throw new Exception("HTTP 304 without a cached release");
                FetchResult r=new FetchResult();
                r.tag=tag;
                r.url=Prefs.sp(app).getString("update_url","");
                if(r.url==null||r.url.isEmpty())
                    r.url="https://github.com/"+GITHUB_OWNER+"/"+GITHUB_REPO
                            +"/releases/tag/"+Uri.encode(tag);
                fillFromPending(app,r);
                return r;
            }
            if(code!=200){
                String remaining=con.getHeaderField("X-RateLimit-Remaining");
                throw new Exception("HTTP "+code
                        +(remaining!=null?" (rate remaining "+remaining+")":""));
            }
            StringBuilder sb=new StringBuilder();
            try(BufferedReader br=new BufferedReader(
                    new InputStreamReader(con.getInputStream(),"UTF-8"))){
                String line;
                while((line=br.readLine())!=null) sb.append(line);
            }
            JSONObject o=new JSONObject(sb.toString());
            FetchResult r=new FetchResult();
            r.tag=o.optString("tag_name","");
            if(r.tag.isEmpty()) throw new Exception("release has no tag");
            r.url=o.optString("html_url","");
            r.body=o.optString("body","");
            r.etag=con.getHeaderField("ETag");
            JSONArray assets=o.optJSONArray("assets");
            if(assets!=null){
                // Prefer the exact expected APK name over any .apk.
                for(int pass=0;pass<2&&r.apkUrl.isEmpty();pass++)
                for(int i=0;i<assets.length();i++){
                    JSONObject a=assets.getJSONObject(i);
                    String assetName=a.optString("name","");
                    boolean match=pass==0
                            ? assetName.equals("MyExpense.apk")
                            : assetName.toLowerCase().endsWith(".apk");
                    if(match){
                        r.apkUrl=a.optString("browser_download_url","");
                        r.apkSize=a.optLong("size",0);
                        r.apkDigest=a.optString("digest","");
                        break;
                    }
                }
            }
            if(r.apkUrl.isEmpty()) r.apkUrl=constructedApkUrl(r.tag);
            return r;
        }finally{
            if(con!=null) con.disconnect();
        }
    }

    /** Non-API fallback: HEAD github.com/.../releases/latest and
     *  read the tag out of the redirect Location. */
    private static FetchResult fetchViaRedirect(Context app) throws Exception{
        HttpURLConnection con=null;
        try{
            URL u=new URL("https://github.com/"+GITHUB_OWNER+"/"+GITHUB_REPO
                    +"/releases/latest");
            con=(HttpURLConnection)u.openConnection();
            con.setRequestMethod("HEAD");
            con.setInstanceFollowRedirects(false);
            con.setConnectTimeout(6000); con.setReadTimeout(6000);
            con.setUseCaches(false);
            con.setRequestProperty("User-Agent",
                    "MyExpense/"+currentVersion(app));
            int code=con.getResponseCode();
            String location=con.getHeaderField("Location");
            if(location==null||location.isEmpty())
                throw new Exception("HTTP "+code+" without redirect");
            java.util.regex.Matcher m=java.util.regex.Pattern
                    .compile("/releases/tag/([^/?#]+)").matcher(location);
            if(!m.find())
                throw new Exception("HTTP "+code+" unexpected redirect");
            FetchResult r=new FetchResult();
            r.tag=java.net.URLDecoder.decode(m.group(1),"UTF-8");
            r.url="https://github.com/"+GITHUB_OWNER+"/"+GITHUB_REPO
                    +"/releases/tag/"+Uri.encode(r.tag);
            r.apkUrl=constructedApkUrl(r.tag);
            fillFromPending(app,r);
            return r;
        }finally{
            if(con!=null) con.disconnect();
        }
    }

    private static String constructedApkUrl(String tag){
        return "https://github.com/"+GITHUB_OWNER+"/"+GITHUB_REPO
                +"/releases/download/"+Uri.encode(tag)+"/MyExpense.apk";
    }

    /** For 304/fallback results: keep the changelog and APK
     *  size/digest already stored for this same pending tag. */
    private static void fillFromPending(Context app,FetchResult r){
        if(!r.tag.equals(pendingVersion(app))) return;
        if(r.body.isEmpty()) r.body=pendingChangelog(app);
        String storedUrl=pendingApkUrl(app);
        if(!storedUrl.isEmpty()) r.apkUrl=storedUrl;
        r.apkSize=Prefs.sp(app).getLong("pending_apk_size",0);
        String digest=Prefs.sp(app).getString("pending_apk_digest","");
        r.apkDigest=digest==null?"":digest;
    }

    /**
     * Exactly one system notification per version, posted immediately when
     * a newer version is first seen. "notified_version" is written ONLY
     * after nm.notify() succeeds with permission granted and the channel
     * unblocked — otherwise the next background cycle retries, so granting
     * the permission later still produces the notification.
     */
    private static void notifyOnce(Context ctx,String tag){
        if(tag==null||tag.isEmpty()) return;
        if(!autoCheckOn(ctx)) return; // auto OFF / Stay ON: no alert, not marked
        SharedPreferences sp=Prefs.sp(ctx);
        if(tag.equals(sp.getString("notified_version",""))) return;
        boolean bn=Prefs.bn(ctx);
        // In-app notification list entry: once per version, even if the
        // system notification is currently blocked (separate marker so a
        // later successful system notification does not duplicate it).
        if(!tag.equals(sp.getString("update_notif_logged_version",""))){
            try{
                Db.get(ctx).addNotif(
                        bn?"🆕 নতুন Version এসেছে: "+tag:"🆕 New version available: "+tag,
                        bn?"অ্যাপ খুললেই কী কী নতুন এসেছে দেখতে পাবেন।":"Open the app to see what's new.");
                sp.edit().putString("update_notif_logged_version",tag).commit();
            }catch(Exception ignored){}
        }
        if(!notificationsAllowed(ctx)) return; // not marked; retry next cycle
        try{
            NotificationManager nm=(NotificationManager)ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if(nm==null) return;
            // ensure channel exists even if the counting service is not running
            nm.createNotificationChannel(new NotificationChannel(
                    CH_UPDATE,"Updates",
                    NotificationManager.IMPORTANCE_DEFAULT));
            NotificationChannel ch=nm.getNotificationChannel(CH_UPDATE);
            if(ch!=null&&ch.getImportance()==NotificationManager.IMPORTANCE_NONE)
                return; // channel blocked by user; not marked, retry later
            Intent open=new Intent(ctx,MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                    |Intent.FLAG_ACTIVITY_SINGLE_TOP);
            open.putExtra(EXTRA_OPEN_UPDATE,true);
            PendingIntent pi=PendingIntent.getActivity(ctx,202,open,
                    PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            nm.notify(NOTIF_ID,new Notification.Builder(ctx,CH_UPDATE)
                    .setSmallIcon(R.drawable.ic_stat_expense)
                    .setContentTitle(bn?"🆕 My Expense "+tag+" এসেছে"
                            :"🆕 My Expense "+tag+" is available")
                    .setContentText(bn?"অ্যাপ খুলে Update করুন।":"Open the app to update.")
                    .setCategory(Notification.CATEGORY_STATUS)
                    .setVisibility(Notification.VISIBILITY_PUBLIC)
                    .setContentIntent(pi).setAutoCancel(true).build());
            // Posted successfully — only now mark this version as notified.
            sp.edit().putString("notified_version",tag).commit();
        }catch(Exception ignored){
            // Not marked; the next background cycle will try again.
        }
    }

    /** True if the release tag is newer than the installed version. */
    public static boolean isNewer(Context ctx,String tag){
        return compareVersions(tag,currentVersion(ctx))>0;
    }

    /**
     * @deprecated Uses the cached manifest version; if no Context-taking
     * method has run yet the cache is empty and any valid tag looks newer.
     * Prefer {@link #isNewer(Context,String)}.
     */
    @Deprecated
    public static boolean isNewer(String tag){
        return compareVersions(tag,CURRENT_VERSION)>0;
    }

    /**
     * Compare two version strings ("v1.4", "1.4.1", "1.10" vs "1.9",
     * "1.4-beta" &lt; "1.4"). Returns &gt;0 if a is newer than b, &lt;0 if
     * older, 0 if equal. Build metadata after '+' is ignored; missing
     * numeric parts count as 0, so "1.4" equals "1.4.0".
     */
    public static int compareVersions(String a,String b){
        String[] pa=splitVersion(a), pb=splitVersion(b);
        String[] ca=pa[0].split("\\."), cb=pb[0].split("\\.");
        for(int i=0;i<Math.max(ca.length,cb.length);i++){
            long x=i<ca.length?parseLeading(ca[i]):0;
            long y=i<cb.length?parseLeading(cb[i]):0;
            if(x!=y) return x>y?1:-1;
        }
        // Same core: a plain release is newer than any pre-release of it.
        if(pa[1].isEmpty()&&pb[1].isEmpty()) return 0;
        if(pa[1].isEmpty()) return 1;
        if(pb[1].isEmpty()) return -1;
        String[] ra=pa[1].split("\\."), rb=pb[1].split("\\.");
        for(int i=0;i<Math.max(ra.length,rb.length);i++){
            if(i>=ra.length) return -1; // shorter pre-release is older
            if(i>=rb.length) return 1;
            boolean na=isNumeric(ra[i]), nb=isNumeric(rb[i]);
            if(na&&nb){
                long x=parseLeading(ra[i]), y=parseLeading(rb[i]);
                if(x!=y) return x>y?1:-1;
            }else if(na!=nb){
                return na?-1:1; // numeric identifiers rank below alphanumeric
            }else{
                int c=ra[i].compareTo(rb[i]);
                if(c!=0) return c>0?1:-1;
            }
        }
        return 0;
    }

    /** Returns {core, prerelease}; strips a leading v/V and +metadata. */
    private static String[] splitVersion(String v){
        if(v==null) return new String[]{"",""};
        String s=v.trim();
        if(s.length()>1&&(s.charAt(0)=='v'||s.charAt(0)=='V')
                &&Character.isDigit(s.charAt(1)))
            s=s.substring(1);
        int plus=s.indexOf('+');
        if(plus>=0) s=s.substring(0,plus);
        int dash=s.indexOf('-');
        if(dash>=0) return new String[]{s.substring(0,dash),s.substring(dash+1)};
        return new String[]{s,""};
    }

    /** Leading number of a segment ("4a" -> 4, "a" -> 0). */
    private static long parseLeading(String s){
        int end=0;
        while(end<s.length()&&Character.isDigit(s.charAt(end))) end++;
        if(end==0) return 0;
        try{ return Long.parseLong(s.substring(0,Math.min(end,15))); }
        catch(Exception e){ return 0; }
    }

    private static boolean isNumeric(String s){
        if(s.isEmpty()) return false;
        for(int i=0;i<s.length();i++)
            if(!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    // ---- pending update details (for the in-app update sheet) ----
    /** Raw release body stored for the pending version ("" if none).
     *  Decode with decodeChangelogBody / changelogItems — never show raw. */
    public static String pendingChangelog(Context ctx){
        String v=Prefs.sp(ctx).getString("pending_changelog","");
        return v==null?"":v;
    }
    public static String pendingApkUrl(Context ctx){
        String v=Prefs.sp(ctx).getString("pending_apk_url","");
        return v==null?"":v;
    }
    public static String pendingReleaseUrl(Context ctx){
        String v=Prefs.sp(ctx).getString("pending_release_url","");
        return v==null?"":v;
    }
    /**
     * "What Is New In This Version" items for the popup: decoded MSC1
     * numbered lines (max 12), legacy plain numbered/bulleted lines as
     * fallback, else one generic line. Never empty.
     */
    public static java.util.List<String> changelogItems(Context ctx){
        String body=pendingChangelog(ctx);
        java.util.List<String> items=new java.util.ArrayList<>();
        String decoded=decodeChangelogBody(body);
        String[] lines=decoded!=null?decoded.split("\n")
                :(body==null?new String[0]:body.split("\n"));
        for(String raw:lines){
            String line=raw.trim();
            if(line.isEmpty()||line.startsWith("#")) continue;
            if(decoded==null&&!line.matches("^([-*•]|\\d+[.)]|[০-৯]+[.)])\\s+.*"))
                continue;
            line=line.replaceFirst("^[-*•]\\s*","")
                     .replaceFirst("^[\\d০-৯]+[.)]\\s*","");
            line=line.replace("**","").trim();
            if(!line.isEmpty()) items.add(line);
            if(items.size()>=12) break;
        }
        if(items.isEmpty())
            items.add(Prefs.bn(ctx)
                    ?"নতুন version-এ উন্নতি ও সমস্যা ঠিক করা হয়েছে।"
                    :"Improvements and fixes in the new version.");
        return items;
    }

    // ---- high-level download + verify + install ----
    /** Callbacks are delivered on the MAIN thread. */
    public interface DownloadCallback{
        /** pct 0-100, or -1 when total size is unknown. */
        void onProgress(int pct,long done,long total,String label);
        /** ok=true means the system install screen was handed the
         *  verified APK; final result arrives via InstallReceiver.
         *  ok=false: message is user-ready (app language). */
        void onDone(boolean ok,String message);
    }
    private static volatile long activeToken=0;

    /** Cancel the download started by downloadAndInstall (if any). */
    public static void cancelActiveDownload(Context ctx){
        long t=activeToken;
        if(t!=0) cancelDownload(ctx,t);
    }

    /**
     * Download the pending APK and install it, exactly like My Step
     * Counter: per-token cache file, Range-resume (up to 6 attempts,
     * Content-Range start validated), size + SHA-256 (GitHub digest)
     * + ZIP-magic + package/version/signature verification, one fresh
     * re-download if the file arrives corrupt, then PackageInstaller
     * commit via InstallReceiver. Caller must first check
     * canRequestPackageInstalls(ctx) and pendingApkUrl non-empty.
     * A second call while busy reports onDone(false, ...) at once.
     */
    public static void downloadAndInstall(final Context ctx,
                                          final DownloadCallback cb){
        final Context app=ctx.getApplicationContext();
        final android.os.Handler main=new android.os.Handler(
                android.os.Looper.getMainLooper());
        final boolean bn=Prefs.bn(app);
        final String apkUrl=pendingApkUrl(app);
        if(apkUrl.isEmpty()){
            if(cb!=null) main.post(()->cb.onDone(false,bn
                    ?"এই Release-এ APK ফাইল পাওয়া যায়নি।"
                    :"No APK file in this release."));
            return;
        }
        final long token=beginDownload(app);
        if(token==0){
            if(cb!=null) main.post(()->cb.onDone(false,bn
                    ?"Download ইতিমধ্যে চলছে।":"A download is already running."));
            return;
        }
        activeToken=token;
        new Thread(()->{
            java.io.File out=new java.io.File(app.getCacheDir(),
                    "update-"+token+".apk");
            try{
                java.io.File[] olds=app.getCacheDir().listFiles(
                        (d,n)->n.startsWith("update-")&&n.endsWith(".apk"));
                if(olds!=null) for(java.io.File f:olds)
                    if(!f.getName().equals(out.getName())) f.delete();
            }catch(Exception ignored){}
            long expectedSize=Prefs.sp(app).getLong("pending_apk_size",0);
            String expectedDigest=Prefs.sp(app).getString("pending_apk_digest","");
            if(expectedDigest==null) expectedDigest="";
            if(expectedDigest.startsWith("sha256:"))
                expectedDigest=expectedDigest.substring(7);
            String verifyError=null;
            for(int pass=0;pass<2;pass++){
                Exception failure=null;
                for(int attempt=1;attempt<=6;attempt++){
                    HttpURLConnection con=null;
                    try{
                        long have=out.exists()?out.length():0;
                        if(expectedSize>0&&have>expectedSize){ out.delete(); have=0; }
                        con=(HttpURLConnection)new URL(apkUrl).openConnection();
                        if(!registerDownloadConnection(token,con)) return;
                        con.setConnectTimeout(15000); con.setReadTimeout(15000);
                        con.setUseCaches(false);
                        con.setRequestProperty("User-Agent",
                                "MyExpense/"+currentVersion(app));
                        con.setRequestProperty("Accept-Encoding","identity");
                        con.setInstanceFollowRedirects(true);
                        if(have>0) con.setRequestProperty("Range","bytes="+have+"-");
                        int code=con.getResponseCode();
                        long total=-1; boolean append=false;
                        if(code==206){
                            String cr=con.getHeaderField("Content-Range");
                            long start=-1;
                            if(cr!=null){
                                try{
                                    String range=cr.trim();
                                    int sp=range.indexOf(' ');
                                    if(sp>=0) range=range.substring(sp+1);
                                    int dash=range.indexOf('-');
                                    int slash=range.lastIndexOf('/');
                                    start=Long.parseLong(range.substring(0,dash).trim());
                                    String tot=range.substring(slash+1).trim();
                                    if(!tot.equals("*")) total=Long.parseLong(tot);
                                }catch(Exception ignored){ start=-1; }
                            }
                            if(start!=have){
                                out.delete();
                                throw new Exception("range mismatch");
                            }
                            append=true;
                            if(total<0&&con.getContentLengthLong()>0)
                                total=have+con.getContentLengthLong();
                        }else if(code==200){
                            have=0; total=con.getContentLengthLong();
                        }else if(code==416){
                            total=have;
                        }else throw new Exception("HTTP "+code);
                        if(code!=416){
                            long done=have; int lastPct=-2;
                            try(java.io.InputStream in=con.getInputStream();
                                java.io.FileOutputStream fos=
                                        new java.io.FileOutputStream(out,append)){
                                byte[] buf=new byte[16384]; int n;
                                while((n=in.read(buf))!=-1){
                                    if(n==0) continue;
                                    if(!isDownloadCurrent(token))
                                        throw new Exception("cancelled");
                                    fos.write(buf,0,n); done+=n;
                                    int pct=total>0?(int)Math.min(100,done*100/total):-1;
                                    if(pct!=lastPct){
                                        lastPct=pct;
                                        final long d=done,tot=total; final int pc=pct;
                                        final int att=attempt;
                                        main.post(()->{
                                            if(cb!=null&&isDownloadCurrent(token))
                                                cb.onProgress(pc,d,tot,bn
                                                    ?"Download হচ্ছে… "+(pc>=0?pc+"%":(d/1024)+" KB")
                                                            +(att>1?" (আবার চেষ্টা "+att+")":"")
                                                    :"Downloading… "+(pc>=0?pc+"%":(d/1024)+" KB")
                                                            +(att>1?" (retry "+att+")":""));
                                        });
                                    }
                                }
                                fos.flush();
                                try{ fos.getFD().sync(); }catch(Exception ignored){}
                            }
                        }
                        if(!isDownloadCurrent(token)) return;
                        if(total>0&&out.length()!=total)
                            throw new Exception("incomplete");
                        if(out.length()==0) throw new Exception("empty file");
                        failure=null;
                        break;
                    }catch(Exception e){
                        failure=e;
                        if(!isDownloadCurrent(token)) return;
                        if(attempt<6){
                            final int att=attempt+1;
                            main.post(()->{
                                if(cb!=null&&isDownloadCurrent(token))
                                    cb.onProgress(-1,0,-1,bn
                                        ?"Connection বিচ্ছিন্ন — আবার চেষ্টা হচ্ছে ("+att+")…"
                                        :"Connection lost — retrying ("+att+")…");
                            });
                            try{ Thread.sleep(2000L*attempt); }
                            catch(InterruptedException ie){ return; }
                            if(!isDownloadCurrent(token)) return;
                        }
                    }finally{
                        if(con!=null) con.disconnect();
                    }
                }
                if(failure!=null){
                    main.post(()->{
                        if(!isDownloadCurrent(token)) return;
                        finishDownload(app,token);
                        if(activeToken==token) activeToken=0;
                        if(cb!=null) cb.onDone(false,bn
                            ?"❌ Download হয়নি। Internet দেখে আবার Update চাপুন।"
                            :"❌ Download failed. Check internet and tap Update again.");
                    });
                    return;
                }
                main.post(()->{
                    if(cb!=null&&isDownloadCurrent(token))
                        cb.onProgress(100,out.length(),out.length(),
                                bn?"যাচাই করা হচ্ছে…":"Verifying…");
                });
                verifyError=verifyDownloadedApk(app,out,expectedSize,expectedDigest);
                if(verifyError==null) break;
                if(!verifyError.startsWith("CORRUPT:")||pass==1) break;
                out.delete();
                main.post(()->{
                    if(cb!=null&&isDownloadCurrent(token))
                        cb.onProgress(0,0,-1,bn
                            ?"ফাইলটি নষ্ট এসেছে — নতুন করে download হচ্ছে…"
                            :"The file arrived corrupt — downloading fresh…");
                });
                if(!isDownloadCurrent(token)) return;
            }
            final String error=verifyError;
            main.post(()->{
                if(!isDownloadCurrent(token)) return;
                if(error!=null){
                    finishDownload(app,token);
                    if(activeToken==token) activeToken=0;
                    out.delete();
                    String msg=error.substring(error.indexOf(':')+1);
                    if(cb!=null) cb.onDone(false,"❌ "+msg);
                    return;
                }
                if(!beginInstall(app,token)) return;
                if(activeToken==token) activeToken=0;
                if(installApk(app,out)){
                    if(cb!=null) cb.onDone(true,bn
                        ?"✅ যাচাই ঠিক আছে। Install হচ্ছে…"
                        :"✅ Verified. Installing…");
                }else{
                    resetAfterInstallResult(app,0);
                    if(cb!=null) cb.onDone(false,bn
                        ?"Install শুরু করা যায়নি — আবার Update চাপুন।"
                        :"Install could not start — tap Update to retry.");
                }
            });
        }).start();
    }

    /** Full check: size, SHA-256 (when GitHub gave one), ZIP magic,
     *  package identity / newer version / same signature. Returns a
     *  kind-prefixed error ("CORRUPT:..." = fresh re-download may
     *  help, "OTHER:..." = it will not), or null if safe to install. */
    public static String verifyDownloadedApk(Context ctx,java.io.File file,
                                            long expectedSize,String expectedDigest){
        boolean bn=Prefs.bn(ctx);
        try{
            if(!file.exists()||file.length()==0)
                return "CORRUPT:"+(bn?"ফাইলটি খালি এসেছে। Install করা হবে না।"
                        :"The downloaded file is empty. Not installing.");
            if(expectedSize>0&&file.length()!=expectedSize)
                return "CORRUPT:"+(bn?"ফাইলটি অসম্পূর্ণ এসেছে ("+file.length()
                        +" / "+expectedSize+" byte)। Install করা হবে না।"
                        :"The file is incomplete ("+file.length()+" / "
                        +expectedSize+" bytes). Not installing.");
            try(java.io.FileInputStream in=new java.io.FileInputStream(file)){
                byte[] magic=new byte[4];
                if(in.read(magic)!=4||magic[0]!='P'||magic[1]!='K'
                        ||magic[2]!=3||magic[3]!=4)
                    return "CORRUPT:"+(bn?"Download করা ফাইলটি অ্যাপের ফাইল নয় (নষ্ট এসেছে)। Install করা হবে না।"
                            :"The downloaded file is not an app file (corrupt). Not installing.");
            }
            if(expectedDigest!=null&&!expectedDigest.isEmpty()){
                java.security.MessageDigest md=
                        java.security.MessageDigest.getInstance("SHA-256");
                try(java.io.FileInputStream in=new java.io.FileInputStream(file)){
                    byte[] buf=new byte[16384]; int n;
                    while((n=in.read(buf))!=-1) md.update(buf,0,n);
                }
                StringBuilder hex=new StringBuilder();
                for(byte b:md.digest()) hex.append(String.format("%02x",b));
                if(!hex.toString().equalsIgnoreCase(expectedDigest))
                    return "CORRUPT:"+(bn?"ফাইলটি নষ্ট এসেছে (hash মেলেনি)। Install করা হবে না।"
                            :"The file is corrupt (hash mismatch). Not installing.");
            }
            try{ file.setReadable(true,false); }catch(Exception ignored){}
            return verifyApk(ctx,file);
        }catch(Exception e){
            return "CORRUPT:"+(bn?"ফাইল যাচাই করা যায়নি। Install করা হবে না।"
                    :"Could not verify the file. Not installing.");
        }
    }

    /** Package/version/signature check. Kind-prefixed error or null. */
    public static String verifyApk(Context ctx,java.io.File file){
        boolean bn=Prefs.bn(ctx);
        try{
            int sigFlag=Build.VERSION.SDK_INT>=28
                    ?PackageManager.GET_SIGNING_CERTIFICATES
                    :PackageManager.GET_SIGNATURES;
            PackageInfo archive=null;
            if(Build.VERSION.SDK_INT>=33){
                try{
                    archive=ctx.getPackageManager().getPackageArchiveInfo(
                            file.getAbsolutePath(),
                            PackageManager.PackageInfoFlags.of(sigFlag));
                }catch(Exception ignored){}
            }
            if(archive==null){
                try{
                    archive=ctx.getPackageManager()
                            .getPackageArchiveInfo(file.getAbsolutePath(),sigFlag);
                }catch(Exception ignored){}
            }
            boolean parsedWithoutSig=false;
            if(archive==null){
                try{
                    archive=ctx.getPackageManager()
                            .getPackageArchiveInfo(file.getAbsolutePath(),0);
                    parsedWithoutSig=archive!=null;
                }catch(Exception ignored){}
            }
            if(archive==null)
                return "CORRUPT:"+(bn?"ফাইলটি ঠিক নেই (নষ্ট বা অসম্পূর্ণ)। Install করা হবে না।"
                        :"The file is invalid/corrupt. Not installing.");
            if(!ctx.getPackageName().equals(archive.packageName))
                return "OTHER:"+(bn?"এটি অন্য অ্যাপের ফাইল। Install করা হবে না।"
                        :"This file is for a different app. Not installing.");
            PackageInfo installed=ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(),sigFlag);
            long newCode=Build.VERSION.SDK_INT>=28?archive.getLongVersionCode():archive.versionCode;
            long curCode=Build.VERSION.SDK_INT>=28?installed.getLongVersionCode():installed.versionCode;
            if(newCode<=curCode)
                return "OTHER:"+(bn?"এই version নতুন নয়। Install করা হবে না।"
                        :"This version is not newer. Not installing.");
            if(parsedWithoutSig)
                return "CORRUPT:"+(bn?"ফাইলটির Signature পড়া যায়নি। Install করা হবে না।"
                        :"Could not read the file signature. Not installing.");
            java.security.MessageDigest md=java.security.MessageDigest.getInstance("SHA-256");
            java.util.Set<String> newSigs=new java.util.HashSet<>();
            java.util.Set<String> curSigs=new java.util.HashSet<>();
            if(Build.VERSION.SDK_INT>=28){
                if(archive.signingInfo!=null)
                    for(android.content.pm.Signature sig:archive.signingInfo.getApkContentsSigners())
                        newSigs.add(android.util.Base64.encodeToString(
                                md.digest(sig.toByteArray()),android.util.Base64.NO_WRAP));
                if(installed.signingInfo!=null)
                    for(android.content.pm.Signature sig:installed.signingInfo.getApkContentsSigners())
                        curSigs.add(android.util.Base64.encodeToString(
                                md.digest(sig.toByteArray()),android.util.Base64.NO_WRAP));
            }else{
                if(archive.signatures!=null)
                    for(android.content.pm.Signature sig:archive.signatures)
                        newSigs.add(android.util.Base64.encodeToString(
                                md.digest(sig.toByteArray()),android.util.Base64.NO_WRAP));
                if(installed.signatures!=null)
                    for(android.content.pm.Signature sig:installed.signatures)
                        curSigs.add(android.util.Base64.encodeToString(
                                md.digest(sig.toByteArray()),android.util.Base64.NO_WRAP));
            }
            if(newSigs.isEmpty()||!newSigs.equals(curSigs))
                return "OTHER:"+(bn?"ফাইলটির Signature মিলছে না — নিরাপদ নয়। Install করা হবে না।"
                        :"Signature does not match — not safe. Not installing.");
            return null;
        }catch(Exception e){
            return "CORRUPT:"+(bn?"ফাইল যাচাই করা যায়নি। Install করা হবে না।"
                    :"Could not verify the file. Not installing.");
        }
    }

    /** Commit a verified APK to PackageInstaller (result via
     *  InstallReceiver). Returns false if the session could not start. */
    public static boolean installApk(Context ctx,java.io.File file){
        try{
            android.content.pm.PackageInstaller installer=
                    ctx.getPackageManager().getPackageInstaller();
            android.content.pm.PackageInstaller.SessionParams params=
                    new android.content.pm.PackageInstaller.SessionParams(
                            android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(ctx.getPackageName());
            int sessionId=installer.createSession(params);
            android.content.pm.PackageInstaller.Session session=
                    installer.openSession(sessionId);
            boolean committed=false;
            try{
                try(java.io.InputStream in=new java.io.FileInputStream(file);
                    java.io.OutputStream out=session.openWrite("update.apk",0,file.length())){
                    byte[] buf=new byte[16384]; int n;
                    while((n=in.read(buf))>0) out.write(buf,0,n);
                    session.fsync(out);
                }
                Intent intent=new Intent(ctx,InstallReceiver.class);
                PendingIntent pi=PendingIntent.getBroadcast(
                        ctx,sessionId,intent,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                |PendingIntent.FLAG_MUTABLE);
                session.commit(pi.getIntentSender());
                committed=true;
                markInstallPending(ctx);
                return true;
            }finally{
                try{ if(!committed) session.abandon(); }catch(Exception ignored){}
                try{ session.close(); }catch(Exception ignored){}
            }
        }catch(Exception e){
            return false;
        }
    }
}
