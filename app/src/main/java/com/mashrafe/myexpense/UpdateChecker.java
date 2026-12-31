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
 * - Rate-limit safety net (v4.7): the repo-root {@code update.json}
 *   (raw.githubusercontent, not API-rate-limited) mirrors the latest
 *   release's tag, APK URL/size/SHA-256 and the same MSC1 changelog
 *   block. It only enriches a tag the API/redirect already confirmed
 *   (or, if both fail, is accepted alone only when it is newer than
 *   the installed and any pending version), so a stale file can
 *   never downgrade or clear a pending update. It is updated AFTER
 *   each release is published.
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
                .compile("MSC1:([A-Za-z0-9+/=_\\-\\s]+?)(?:-->|$)",
                        java.util.regex.Pattern.MULTILINE)
                .matcher(body);
        if(!m.find()) return null;
        // Accept URL-safe alphabet and missing padding too: a
        // changelog encoded either way must not decode to empty.
        String b64=m.group(1).replaceAll("\\s+","")
                .replace('-','+').replace('_','/');
        if(b64.isEmpty()) return null;
        while(b64.length()%4!=0) b64+="=";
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
    private static int installSessionId=-1;
    private static String installVersion="";
    private static long installStartedAt=0;

    /** Guards pending_* prefs so a check writing a newer pending
     *  version cannot interleave with a download snapshot reading
     *  version+url+size+digest (the download/new-version race). */
    private static final Object PENDING_LOCK=new Object();

    /** Immutable snapshot of the pending update being downloaded. */
    static final class PendingSnapshot{
        String version="",changelog="",apkUrl="",digest="";
        long size=0;
    }
    static PendingSnapshot snapshotPending(Context ctx){
        synchronized(PENDING_LOCK){
            SharedPreferences sp=Prefs.sp(ctx);
            PendingSnapshot snap=new PendingSnapshot();
            snap.version=nz(sp.getString("pending_version",""));
            snap.changelog=nz(sp.getString("pending_changelog",""));
            snap.apkUrl=nz(sp.getString("pending_apk_url",""));
            snap.size=sp.getLong("pending_apk_size",0);
            snap.digest=normalizeDigest(
                    nz(sp.getString("pending_apk_digest","")));
            return snap;
        }
    }
    private static String nz(String v){ return v==null?"":v; }

    /** "sha256:<hex>" / bare hex -> lowercase hex, "" if not a
     *  plausible SHA-256 (empty/invalid digest must not be trusted
     *  as a hash check, nor block an otherwise signature-verified
     *  install). */
    static String normalizeDigest(String digest){
        if(digest==null) return "";
        String d=digest.trim().toLowerCase(java.util.Locale.US);
        if(d.startsWith("sha256:")) d=d.substring(7).trim();
        if(d.length()!=64) return "";
        for(int i=0;i<d.length();i++){
            char ch=d.charAt(i);
            if(!((ch>='0'&&ch<='9')||(ch>='a'&&ch<='f'))) return "";
        }
        return d;
    }

    /**
     * Recover a stuck install state. If the process died while the
     * confirmation screen / session was pending, the static flag is
     * gone but the prefs flag remains — the old code could then
     * either block Update forever or (after restart) happily start
     * a second install over a still-live confirmation. Here: a
     * recorded session that no longer exists, or any install older
     * than two hours, is reset; a young live session is adopted
     * (still blocking) so its result is honoured when it arrives.
     * Caller must hold the class lock.
     */
    private static void recoverStuckInstallLocked(Context ctx){
        SharedPreferences sp=Prefs.sp(ctx);
        long now=System.currentTimeMillis();
        if(installInProgress){
            if(installStartedAt>0&&now-installStartedAt>2L*60*60*1000){
                // Confirmation abandoned for hours: unstick Update.
                abandonSessionQuietly(ctx,installSessionId);
                clearInstallStateLocked(ctx);
            }
            return;
        }
        if(!sp.getBoolean("update_install_in_progress",false)) return;
        int sid=sp.getInt("update_install_session",-1);
        String ver=nz(sp.getString("update_install_version",""));
        long started=sp.getLong("update_install_started_at",0);
        boolean sessionAlive=false;
        if(sid>=0){
            try{
                sessionAlive=ctx.getPackageManager().getPackageInstaller()
                        .getSessionInfo(sid)!=null;
            }catch(Exception ignored){}
        }
        boolean stale=started==0||now-started>2L*60*60*1000;
        if(sessionAlive&&!stale){
            // Adopt the still-live session from the dead process.
            installInProgress=true;
            installSessionId=sid; installVersion=ver;
            installStartedAt=started;
        }else if(sid>=0&&!sessionAlive&&started>0
                &&now-started<2L*60*1000){
            // Session just committed; its result broadcast may
            // still be in flight. Adopt briefly rather than
            // starting a competing download over it.
            installInProgress=true;
            installSessionId=sid; installVersion=ver;
            installStartedAt=started;
        }else{
            if(sessionAlive) abandonSessionQuietly(ctx,sid);
            clearInstallStateLocked(ctx);
        }
    }
    private static void abandonSessionQuietly(Context ctx,int sid){
        if(sid<0) return;
        try{
            ctx.getPackageManager().getPackageInstaller().abandonSession(sid);
        }catch(Exception ignored){}
    }
    /** Caller must hold the class lock. */
    private static void clearInstallStateLocked(Context ctx){
        installInProgress=false;
        installSessionId=-1; installVersion=""; installStartedAt=0;
        Prefs.sp(ctx).edit()
                .putBoolean("update_install_in_progress",false)
                .remove("update_install_session")
                .remove("update_install_version")
                .remove("update_install_started_at").commit();
    }

    /**
     * True if an install result belongs to the live session (or
     * there is no live session/download it could disturb). A delayed
     * result for a superseded session is rejected, so it cannot
     * reset a newer download or clear a newer pending version.
     */
    public static synchronized boolean installSessionMatches(
            Context ctx,int sessionId,String version){
        return installSessionMatchesLocked(ctx,sessionId,version);
    }
    private static boolean installSessionMatchesLocked(
            Context ctx,int sessionId,String version){
        SharedPreferences sp=Prefs.sp(ctx);
        int stored=installSessionId>=0?installSessionId
                :sp.getInt("update_install_session",-1);
        if(stored>=0){
            if(sessionId>=0) return sessionId==stored;
            String storedVer=!installVersion.isEmpty()?installVersion
                    :nz(sp.getString("update_install_version",""));
            return version==null||version.isEmpty()
                    ||storedVer.isEmpty()||version.equals(storedVer);
        }
        // No session/version at all: our own internal reset (e.g.
        // installApk failed before a session existed) — always
        // honour it, or installInProgress would stick forever.
        if(sessionId<0&&(version==null||version.isEmpty())) return true;
        // No recorded session: accept only if nothing newer is
        // running that this (stale) result would reset.
        return activeDownload==0&&!installInProgress;
    }

    /**
     * On install success, clear pending_* only if the pending
     * version is the one just installed / no longer newer than the
     * installed version. A newer release discovered while this one
     * was downloading stays pending. Also clears size/digest.
     */
    public static void clearPendingIfInstalled(Context ctx,
                                               String installedVersion){
        synchronized(PENDING_LOCK){
            String pending=pendingVersion(ctx);
            if(pending.isEmpty()) return;
            boolean sameVersion=installedVersion!=null
                    &&!installedVersion.isEmpty()
                    &&compareVersions(pending,installedVersion)==0;
            if(sameVersion||!isNewer(ctx,pending)){
                Prefs.sp(ctx).edit()
                        .remove("pending_version")
                        .remove("pending_changelog")
                        .remove("pending_apk_url")
                        .remove("pending_release_url")
                        .remove("pending_apk_size")
                        .remove("pending_apk_digest").commit();
            }
        }
    }

    /** Start a download; returns its token, or 0 if one is running. */
    public static synchronized long beginDownload(Context ctx){
        recoverStuckInstallLocked(ctx);
        if(activeDownload!=0||installInProgress) return 0;
        activeDownload=++downloadGen;
        Prefs.sp(ctx).edit()
                .putBoolean("update_download_active",true)
                .putBoolean("update_install_in_progress",false)
                .putBoolean("update_download_cancelled",false).commit();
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
        if(installStartedAt==0) installStartedAt=System.currentTimeMillis();
        Prefs.sp(ctx).edit()
                .putBoolean("update_download_active",false)
                .putBoolean("update_install_in_progress",true)
                .putLong("update_install_started_at",installStartedAt)
                .commit();
        return true;
    }

    /** Install confirmation screen is up (InstallReceiver pending). */
    public static synchronized void markInstallPending(Context ctx){
        markInstallPending(ctx,-1,null);
    }
    public static synchronized void markInstallPending(
            Context ctx,int sessionId,String version){
        installInProgress=true;
        if(sessionId>=0) installSessionId=sessionId;
        if(version!=null&&!version.isEmpty()) installVersion=version;
        if(installStartedAt==0) installStartedAt=System.currentTimeMillis();
        SharedPreferences.Editor ed=Prefs.sp(ctx).edit()
                .putBoolean("update_install_in_progress",true)
                .putLong("update_install_started_at",installStartedAt);
        if(installSessionId>=0)
            ed.putInt("update_install_session",installSessionId);
        if(!installVersion.isEmpty())
            ed.putString("update_install_version",installVersion);
        ed.commit();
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
        resetAfterInstallResult(ctx,status,-1,null);
    }

    /**
     * Session-checked reset: returns false (and changes nothing) if
     * this result belongs to a superseded session while a newer
     * download/install is running — a stale result must never kill
     * the newer run and leave its UI stuck.
     */
    public static synchronized boolean resetAfterInstallResult(
            Context ctx,int status,int sessionId,String version){
        if(!installSessionMatchesLocked(ctx,sessionId,version))
            return false;
        activeDownload=0; activeDownloadCon=null;
        downloadGen++; // invalidate any token still held by old threads
        clearInstallStateLocked(ctx);
        Prefs.sp(ctx).edit()
                .putBoolean("update_download_active",false)
                .putBoolean("update_download_cancelled",false).commit();
        return true;
    }

    /** True when tapping Update can start a fresh download/install. */
    public static synchronized boolean canRetryUpdate(Context ctx){
        recoverStuckInstallLocked(ctx);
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
        try{
            if(ReminderReceiver.canExact(ctx))
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,pi);
            else
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,when,pi);
        }catch(Exception e){
            try{ am.set(AlarmManager.RTC_WAKEUP,when,pi); }
            catch(Exception ignored){ return; }
        }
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
        SharedPreferences sp=Prefs.sp(ctx);
        long next=sp.getLong("update_next_background_check",0);
        long lastCheck=sp.getLong("update_last_check",0);
        if(next>now&&next<=now+20L*60_000L){
            scheduleAt(ctx,next); // preserve the existing due time
        }else if(next<=now){
            // Missed check (phone off / alarm lost / never armed):
            // catch up in about a minute. The old code pushed it a
            // full 15 minutes further out on every such open, so a
            // missed chain could stay missed indefinitely.
            scheduleAt(ctx,now+60_000L);
        }else if(lastCheck==0||now-lastCheck>20L*60_000L){
            // Due time implausibly far out (clock change) and no
            // recent successful check: catch up soon.
            scheduleAt(ctx,now+60_000L);
        }else{
            scheduleAt(ctx,now+AlarmManager.INTERVAL_FIFTEEN_MINUTES);
        }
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
    // share one network fetch where that is safe, and every queued
    // callback still fires exactly once. A manual tap is NOT simply
    // merged into a background fetch that then fails: it gets its
    // own manual fetch (with its extra retry) afterwards. A manual
    // fetch is a superset, so background callbacks may merge into it;
    // any callback arriving during a successful fetch receives that
    // fresh result instead of refetching.
    private static final class QueuedCheck{
        final Callback cb; final boolean manual;
        QueuedCheck(Callback cb,boolean manual){
            this.cb=cb; this.manual=manual;
        }
    }
    private static boolean checkInFlight=false;
    private static final java.util.List<QueuedCheck> queuedChecks=
            new java.util.ArrayList<>();

    private static void checkInternal(Context ctx,final boolean manual,
                                      Callback cb){
        final Context app=ctx.getApplicationContext();
        refreshVersion(app);
        synchronized(UpdateChecker.class){
            queuedChecks.add(new QueuedCheck(cb,manual));
            if(checkInFlight) return;
            checkInFlight=true;
        }
        new Thread(()->runCheckLoop(app)).start();
    }

    private static void runCheckLoop(Context app){
        boolean haveResult=false,lastOk=false,lastFetchManual=false;
        String lastTag=null,lastUrl=null,lastError=null;
        try{
            while(true){
                java.util.List<QueuedCheck> batch;
                synchronized(UpdateChecker.class){
                    if(queuedChecks.isEmpty()){
                        checkInFlight=false;
                        return;
                    }
                    batch=new java.util.ArrayList<>(queuedChecks);
                    queuedChecks.clear();
                }
                // Arrived during the previous fetch: reuse its result
                // if it succeeded, or if it was already a manual
                // fetch (full retries). Only a failed background
                // fetch earns queued manual taps a fresh fetch.
                boolean anyManual=false;
                for(QueuedCheck q:batch) if(q.manual) anyManual=true;
                if(haveResult&&(lastOk||lastFetchManual||!anyManual)){
                    deliverChecks(batch,lastOk,lastTag,lastUrl,lastError);
                    continue;
                }
                boolean fetchManual=anyManual;
                boolean ok=false; String tag=null,url=null,error=null;
                try{
                    Prefs.sp(app).edit()
                            .putLong("update_last_attempt",
                                    System.currentTimeMillis())
                            .commit();
                    // Overall deadline: a background fetch must fit
                    // its job/broadcast budget even when the API
                    // attempt and the redirect fallback both stall.
                    long deadline=System.currentTimeMillis()
                            +(fetchManual?35_000L:9_000L);
                    FetchResult r=fetchLatest(app,fetchManual,deadline);
                    tag=r.tag; url=r.url;
                    boolean newer=isNewer(app,tag);
                    synchronized(PENDING_LOCK){
                        SharedPreferences sp=Prefs.sp(app);
                        SharedPreferences.Editor ed=sp.edit()
                                .putLong("update_last_check",
                                        System.currentTimeMillis())
                                .putString("update_latest",tag)
                                .putString("update_url",url)
                                .remove("update_last_error")
                                .remove("update_last_error_time");
                        if(r.etag!=null) ed.putString("update_etag",r.etag);
                        if(newer){
                            // Never overwrite a same-version changelog/
                            // size/hash with empty values from a
                            // fallback/304 response.
                            boolean sameTag=tag.equals(
                                    nz(sp.getString("pending_version","")));
                            String body=!nz(r.body).isEmpty()?r.body
                                    :sameTag?nz(sp.getString(
                                            "pending_changelog","")):"";
                            String apkUrl=!nz(r.apkUrl).isEmpty()?r.apkUrl
                                    :sameTag?nz(sp.getString(
                                            "pending_apk_url",""))
                                    :constructedApkUrl(tag);
                            long size=r.apkSize>0?r.apkSize
                                    :sameTag?sp.getLong(
                                            "pending_apk_size",0):0;
                            String digest=!normalizeDigest(r.apkDigest)
                                            .isEmpty()
                                    ?normalizeDigest(r.apkDigest)
                                    :sameTag?normalizeDigest(nz(
                                            sp.getString(
                                                    "pending_apk_digest","")))
                                    :"";
                            ed.putString("pending_version",tag)
                              .putString("pending_changelog",body)
                              .putString("pending_apk_url",apkUrl)
                              .putLong("pending_apk_size",size)
                              .putString("pending_apk_digest",digest)
                              .putString("pending_release_url",url);
                        }else{
                            ed.remove("pending_version")
                              .remove("pending_changelog")
                              .remove("pending_apk_url")
                              .remove("pending_release_url")
                              .remove("pending_apk_size")
                              .remove("pending_apk_digest");
                        }
                        // commit(): a background process may be
                        // killed right after; pending + markers must
                        // already be on disk.
                        ed.commit();
                    }
                    // One notification per version whenever auto-check
                    // is ON (manual taps included); never OFF/Stay.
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
                haveResult=true; lastOk=ok; lastTag=tag;
                lastUrl=url; lastError=error;
                lastFetchManual=fetchManual;
                if(!ok&&!fetchManual&&anyManual){
                    // Manual taps merged into this failed background
                    // fetch get their own manual fetch next loop;
                    // background callbacks are answered now.
                    java.util.List<QueuedCheck> bg=new java.util.ArrayList<>();
                    java.util.List<QueuedCheck> man=new java.util.ArrayList<>();
                    for(QueuedCheck q:batch)
                        (q.manual?man:bg).add(q);
                    synchronized(UpdateChecker.class){
                        queuedChecks.addAll(0,man);
                    }
                    deliverChecks(bg,ok,tag,url,error);
                }else{
                    deliverChecks(batch,ok,tag,url,error);
                }
            }
        }finally{
            // Never leave the gate stuck shut on an unexpected exit:
            // answer anything still queued with a failure.
            java.util.List<QueuedCheck> left;
            synchronized(UpdateChecker.class){
                checkInFlight=false;
                left=new java.util.ArrayList<>(queuedChecks);
                queuedChecks.clear();
            }
            if(!left.isEmpty())
                deliverChecks(left,false,null,null,"update check failed");
        }
    }

    private static void deliverChecks(java.util.List<QueuedCheck> batch,
            boolean ok,String tag,String url,String error){
        for(QueuedCheck q:batch){
            if(q.cb==null) continue;
            try{ q.cb.done(ok,tag,url,error); }catch(Exception ignored){}
        }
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
    private static FetchResult fetchLatest(Context app,boolean manual,
                                           long deadlineMs)
            throws Exception{
        Exception last=null;
        int attempts=manual?2:1;
        for(int attempt=1;attempt<=attempts;attempt++){
            try{
                FetchResult r=fetchViaApi(app,deadlineMs);
                enrichFromUpdateInfo(app,r,deadlineMs);
                return r;
            }catch(Exception apiError){
                last=apiError;
                // Only spend time on the fallback if the overall
                // deadline still leaves room for it.
                if(deadlineMs-System.currentTimeMillis()<1_500L) break;
                try{
                    FetchResult r=fetchViaRedirect(app,deadlineMs);
                    // Redirect proves the tag but carries no body:
                    // fill the MSC1 changelog/size/hash from
                    // update.json so a rate-limited check still
                    // shows the real "What Is New" list.
                    enrichFromUpdateInfo(app,r,deadlineMs);
                    return r;
                }catch(Exception fallbackError){
                    last=new Exception(describeError(apiError)
                            +" | fallback: "+describeError(fallbackError));
                }
            }
            if(attempt<attempts){
                if(deadlineMs-System.currentTimeMillis()<2_500L) break;
                try{ Thread.sleep(1200L); }
                catch(InterruptedException ie){
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        // Last resort: update.json alone. Accepted ONLY when it names
        // a version newer than the installed one and at least the
        // stored pending one — a stale file must never clear or
        // downgrade a pending update, nor claim "latest" wrongly.
        if(deadlineMs-System.currentTimeMillis()>=1_500L){
            try{
                FetchResult info=fetchViaUpdateInfo(app,deadlineMs);
                String pending=pendingVersion(app);
                if(isNewer(app,info.tag)
                        &&(pending.isEmpty()
                           ||compareVersions(info.tag,pending)>=0))
                    return info;
            }catch(Exception ignored){
                // Keep the original API/fallback error below.
            }
        }
        throw last==null?new Exception("update check failed"):last;
    }

    private static final String UPDATE_INFO_URL=
            "https://raw.githubusercontent.com/"+GITHUB_OWNER+"/"
            +GITHUB_REPO+"/main/update.json";

    /** Fill missing MSC1 changelog / APK size / SHA-256 of an
     *  API- or redirect-confirmed tag from update.json (same tag
     *  only). Any failure is ignored: the confirmed result stands. */
    private static void enrichFromUpdateInfo(Context app,FetchResult r,
                                             long deadlineMs){
        if(r==null||r.tag==null||r.tag.isEmpty()) return;
        boolean needBody=decodeChangelogBody(r.body)==null;
        boolean needDigest=normalizeDigest(r.apkDigest).isEmpty();
        if(!needBody&&!needDigest&&r.apkSize>0) return;
        if(deadlineMs-System.currentTimeMillis()<1_200L) return;
        try{
            FetchResult info=fetchViaUpdateInfo(app,deadlineMs);
            if(compareVersions(info.tag,r.tag)!=0) return;
            if(needBody&&decodeChangelogBody(info.body)!=null)
                r.body=info.body;
            if(r.apkUrl==null||r.apkUrl.isEmpty()) r.apkUrl=info.apkUrl;
            if(r.apkSize<=0) r.apkSize=info.apkSize;
            if(needDigest) r.apkDigest=info.apkDigest;
        }catch(Exception ignored){}
    }

    /** Repo-root update.json: {version, apk_url, apk_size, sha256,
     *  changelog (MSC1 block)}. Not API-rate-limited. */
    private static FetchResult fetchViaUpdateInfo(Context app,
                                                  long deadlineMs)
            throws Exception{
        HttpURLConnection con=null;
        try{
            con=(HttpURLConnection)new URL(UPDATE_INFO_URL).openConnection();
            int timeout=timeoutWithin(deadlineMs,5000);
            con.setConnectTimeout(timeout); con.setReadTimeout(timeout);
            con.setUseCaches(false);
            con.setRequestProperty("Accept","application/json");
            con.setRequestProperty("User-Agent",
                    "MyExpense/"+currentVersion(app));
            int code=con.getResponseCode();
            if(code!=200) throw new Exception("update.json HTTP "+code);
            StringBuilder sb=new StringBuilder();
            try(BufferedReader br=new BufferedReader(
                    new InputStreamReader(con.getInputStream(),"UTF-8"))){
                String line;
                while((line=br.readLine())!=null){
                    sb.append(line);
                    if(System.currentTimeMillis()>deadlineMs)
                        throw new Exception("update check timed out");
                    if(sb.length()>200_000)
                        throw new Exception("update.json too large");
                }
            }
            JSONObject o=new JSONObject(sb.toString());
            FetchResult r=new FetchResult();
            r.tag=o.optString("version","");
            if(r.tag.isEmpty()) r.tag=o.optString("tag_name","");
            if(r.tag.isEmpty()) r.tag=o.optString("tag","");
            if(r.tag.isEmpty()) throw new Exception("update.json has no version");
            r.url="https://github.com/"+GITHUB_OWNER+"/"+GITHUB_REPO
                    +"/releases/tag/"+Uri.encode(r.tag);
            r.body=o.optString("changelog","");
            if(r.body.isEmpty()) r.body=o.optString("body","");
            if(decodeChangelogBody(r.body)==null){
                String msc1=o.optString("msc1","");
                if(!msc1.isEmpty()) r.body="# <!--MSC1:"+msc1+"-->";
            }
            String apkUrl=o.optString("apk_url","");
            if(apkUrl.isEmpty()) apkUrl=o.optString("apkUrl","");
            // Only ever download this repo's own release asset.
            String prefix="https://github.com/"+GITHUB_OWNER+"/"+GITHUB_REPO
                    +"/releases/download/";
            r.apkUrl=apkUrl.startsWith(prefix)?apkUrl:constructedApkUrl(r.tag);
            r.apkSize=o.optLong("apk_size",o.optLong("size",0));
            String digest=o.optString("sha256","");
            if(digest.isEmpty()) digest=o.optString("digest","");
            r.apkDigest=normalizeDigest(digest);
            return r;
        }finally{
            if(con!=null) con.disconnect();
        }
    }

    /** Connect/read timeout fitting inside the overall deadline. */
    private static int timeoutWithin(long deadlineMs,int capMs)
            throws Exception{
        long remaining=deadlineMs-System.currentTimeMillis();
        if(remaining<500L) throw new Exception("update check timed out");
        return (int)Math.max(500L,Math.min(capMs,remaining));
    }

    private static FetchResult fetchViaApi(Context app,long deadlineMs)
            throws Exception{
        HttpURLConnection con=null;
        try{
            URL u=new URL("https://api.github.com/repos/"+GITHUB_OWNER
                    +"/"+GITHUB_REPO+"/releases/latest");
            con=(HttpURLConnection)u.openConnection();
            int timeout=timeoutWithin(deadlineMs,6000);
            con.setConnectTimeout(timeout); con.setReadTimeout(timeout);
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
                while((line=br.readLine())!=null){
                    sb.append(line);
                    // Slow-drip bodies must not outlive the deadline.
                    if(System.currentTimeMillis()>deadlineMs)
                        throw new Exception("update check timed out");
                    if(sb.length()>2_000_000)
                        throw new Exception("release response too large");
                }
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
                        r.apkDigest=normalizeDigest(
                                a.optString("digest",""));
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
    private static FetchResult fetchViaRedirect(Context app,long deadlineMs)
            throws Exception{
        HttpURLConnection con=null;
        try{
            URL u=new URL("https://github.com/"+GITHUB_OWNER+"/"+GITHUB_REPO
                    +"/releases/latest");
            con=(HttpURLConnection)u.openConnection();
            con.setRequestMethod("HEAD");
            con.setInstanceFollowRedirects(false);
            int timeout=timeoutWithin(deadlineMs,6000);
            con.setConnectTimeout(timeout); con.setReadTimeout(timeout);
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
        if(r.apkSize<=0)
            r.apkSize=Prefs.sp(app).getLong("pending_apk_size",0);
        if(normalizeDigest(r.apkDigest).isEmpty())
            r.apkDigest=normalizeDigest(
                    nz(Prefs.sp(app).getString("pending_apk_digest","")));
    }

    /**
     * Exactly one system notification per version, posted immediately when
     * a newer version is first seen. "notified_version" is written ONLY
     * after nm.notify() succeeds with permission granted and the channel
     * unblocked — otherwise the next background cycle retries, so granting
     * the permission later still produces the notification.
     */
    private static final Object NOTIFY_LOCK=new Object();
    private static void notifyOnce(Context ctx,String tag){
        synchronized(NOTIFY_LOCK){ notifyOnceLocked(ctx,tag); }
    }
    private static void notifyOnceLocked(Context ctx,String tag){
        if(tag==null||tag.isEmpty()) return;
        if(!autoCheckOn(ctx)) return; // auto OFF / Stay ON: no alert, not marked
        SharedPreferences sp=Prefs.sp(ctx);
        if(tag.equals(sp.getString("notified_version",""))) return;
        boolean bn=Prefs.bn(ctx);
        // In-app notification list entry: once per version, even if the
        // system notification is currently blocked (separate marker so a
        // later successful system notification does not duplicate it).
        if(!tag.equals(sp.getString("update_notif_logged_version",""))){
            // Claim first (durably): a concurrent notifyPending call
            // must not add a second in-app entry for this version.
            if(sp.edit().putString("update_notif_logged_version",tag)
                    .commit()){
                try{
                    Db.get(ctx).addNotif(
                            bn?"🆕 নতুন Version এসেছে: "+tag:"🆕 New version available: "+tag,
                            bn?"অ্যাপ খুললেই কী কী নতুন এসেছে দেখতে পাবেন।":"Open the app to see what's new.");
                }catch(Exception e){
                    sp.edit().remove("update_notif_logged_version").commit();
                }
            }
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
     * numbered lines (ALL of them — no cap; the popup scrolls),
     * legacy plain numbered/bulleted lines as fallback, else one
     * generic line. Never empty.
     */
    public static java.util.List<String> changelogItems(Context ctx){
        String body;
        synchronized(PENDING_LOCK){ body=pendingChangelog(ctx); }
        return parseChangelogItems(body,Prefs.bn(ctx));
    }

    /** Pure parser behind {@link #changelogItems(Context)} (testable). */
    static java.util.List<String> parseChangelogItems(String body,boolean bn){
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
            // No item cap: every changelog line shows, popup scrolls.
        }
        if(items.isEmpty())
            items.add(bn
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

    /** Cancel the download started by downloadAndInstall (if any).
     *  Claims the terminal callback: the download thread will not
     *  fire onDone afterwards, so a cancel + immediate retry can
     *  never have the old run reset the new run's UI. */
    public static void cancelActiveDownload(Context ctx){
        long t;
        synchronized(UpdateChecker.class){
            t=activeToken;
            activeToken=0;
        }
        if(t!=0) cancelDownload(ctx,t);
    }

    private static final class DownloadCancelled extends Exception{}

    /**
     * Download the pending APK and install it, exactly like My Step
     * Counter: per-token cache file, Range-resume (up to 6 attempts,
     * Content-Range start validated), size + SHA-256 (GitHub digest)
     * + ZIP-magic + package/version/signature verification, one fresh
     * re-download if the file arrives corrupt, then PackageInstaller
     * commit via InstallReceiver. Caller must first check
     * canRequestPackageInstalls(ctx) and pendingApkUrl non-empty.
     * A second call while busy reports onDone(false, ...) at once.
     *
     * Race fixes: version/url/size/digest are snapshotted atomically
     * at tap time, so a background check finding a newer release
     * mid-download cannot swap the expected size/hash under the
     * running download (or lose that newer pending version when
     * this install succeeds). Every terminal path fires onDone
     * exactly once for the still-current run — including cancel
     * during verify — and never for a superseded run. The APK copy
     * into the installer session happens on the download thread,
     * not the main thread. If changelog/size/hash were empty (the
     * redirect-fallback path), one API lookup for the same version
     * fills them in before downloading; an empty hash alone never
     * blocks a signature-verified install.
     */
    public static void downloadAndInstall(final Context ctx,
                                          final DownloadCallback cb){
        final Context app=ctx.getApplicationContext();
        final android.os.Handler main=new android.os.Handler(
                android.os.Looper.getMainLooper());
        final boolean bn=Prefs.bn(app);
        final PendingSnapshot snap=snapshotPending(app);
        if(snap.apkUrl.isEmpty()){
            if(cb!=null) main.post(()->cb.onDone(false,bn
                    ?"এই Release-এ APK ফাইল পাওয়া যায়নি।"
                    :"No APK file in this release."));
            return;
        }
        final long token=beginDownload(app);
        if(token==0){
            if(cb!=null) main.post(()->cb.onDone(false,
                    installInProgress()
                    ?(bn?"Install ইতিমধ্যে চলছে।":"An install is already running.")
                    :(bn?"Download ইতিমধ্যে চলছে।":"A download is already running.")));
            return;
        }
        synchronized(UpdateChecker.class){ activeToken=token; }
        Prefs.sp(app).edit()
                .putString("update_download_version",snap.version).commit();
        new Thread(()->{
            boolean installStarted=false;
            String failureMessage=null;
            try{
                enrichSnapshot(app,snap,token,cb,main,bn);
                java.io.File out=new java.io.File(app.getCacheDir(),
                        "update-"+token+".apk");
                try{
                    java.io.File[] olds=app.getCacheDir().listFiles(
                            (d,n)->n.startsWith("update-")&&n.endsWith(".apk"));
                    if(olds!=null) for(java.io.File f:olds)
                        if(!f.getName().equals(out.getName())) f.delete();
                }catch(Exception ignored){}
                String verifyError=null;
                for(int pass=0;pass<2;pass++){
                    downloadWithResume(app,snap,out,token,cb,main,bn);
                    postProgress(main,cb,token,100,out.length(),
                            out.length(),bn?"যাচাই করা হচ্ছে…":"Verifying…");
                    verifyError=verifyDownloadedApk(app,out,snap.size,
                            snap.digest,snap.version);
                    if(verifyError==null) break;
                    if(!verifyError.startsWith("CORRUPT:")||pass==1) break;
                    // Corrupt arrival: one fresh re-download. (A
                    // non-corrupt error — wrong app/version/signature
                    // — would only repeat, so it is reported at once
                    // with its real reason instead of a generic
                    // "corrupt/internet" message.)
                    out.delete();
                    postProgress(main,cb,token,0,0,-1,bn
                            ?"ফাইলটি নষ্ট এসেছে — নতুন করে download হচ্ছে…"
                            :"The file arrived corrupt — downloading fresh…");
                    if(!isDownloadCurrent(token))
                        throw new DownloadCancelled();
                }
                if(verifyError!=null){
                    out.delete();
                    String msg=verifyError.substring(
                            verifyError.indexOf(':')+1);
                    throw new Exception("❌ "+msg);
                }
                if(!beginInstall(app,token))
                    throw new DownloadCancelled();
                // Session copy + commit on this background thread.
                if(installApk(app,out,snap.version)){
                    installStarted=true;
                }else{
                    resetAfterInstallResult(app,0);
                    throw new Exception(bn
                            ?"Install শুরু করা যায়নি — আবার Update চাপুন।"
                            :"Install could not start — tap Update to retry.");
                }
            }catch(DownloadCancelled cancelled){
                failureMessage=bn?"Download বাতিল করা হয়েছে।"
                        :"Download cancelled.";
            }catch(Exception e){
                String m=e.getMessage();
                failureMessage=(m==null||m.isEmpty())
                        ?(bn?"❌ Download হয়নি। Internet দেখে আবার Update চাপুন।"
                            :"❌ Download failed. Check internet and tap Update again.")
                        :m;
            }
            final boolean started=installStarted;
            final String message=failureMessage;
            main.post(()->{
                // Claim the terminal callback exactly once, and only
                // if this run is still the current one. A cancelled
                // run claimed by cancelActiveDownload, or a run
                // superseded by a retry, stays silent.
                synchronized(UpdateChecker.class){
                    if(activeToken!=token) return;
                    activeToken=0;
                }
                if(!started) finishDownload(app,token);
                if(cb!=null) cb.onDone(started,started
                        ?(bn?"✅ যাচাই ঠিক আছে। Install হচ্ছে…"
                            :"✅ Verified. Installing…")
                        :message);
            });
        }).start();
    }

    private static void postProgress(android.os.Handler main,
            DownloadCallback cb,long token,int pct,long done,long total,
            String label){
        if(cb==null) return;
        main.post(()->{
            if(isDownloadCurrent(token)) cb.onProgress(pct,done,total,label);
        });
    }

    /**
     * Fill empty changelog/size/hash for the snapshotted version via
     * one API lookup (the redirect fallback cannot provide them).
     * A different (newer) tag from the API is deliberately NOT
     * adopted mid-tap; it stays pending for after this install.
     * Failure is non-fatal: signature+version verification remains.
     */
    private static void enrichSnapshot(Context app,PendingSnapshot snap,
            long token,DownloadCallback cb,android.os.Handler main,
            boolean bn){
        if(!snap.digest.isEmpty()&&snap.size>0
                &&!snap.changelog.isEmpty()) return;
        if(!isDownloadCurrent(token)) return;
        try{
            FetchResult r=fetchViaApi(app,
                    System.currentTimeMillis()+15_000L);
            if(!snap.version.equals(r.tag)) return;
            if(snap.size<=0&&r.apkSize>0) snap.size=r.apkSize;
            if(snap.digest.isEmpty())
                snap.digest=normalizeDigest(r.apkDigest);
            if(snap.changelog.isEmpty()&&!nz(r.body).isEmpty())
                snap.changelog=r.body;
            // Persist the filled-in values for the sheet/retry, but
            // only if this version is still the pending one.
            synchronized(PENDING_LOCK){
                if(snap.version.equals(pendingVersion(app))){
                    SharedPreferences.Editor ed=Prefs.sp(app).edit();
                    if(snap.size>0) ed.putLong("pending_apk_size",snap.size);
                    if(!snap.digest.isEmpty())
                        ed.putString("pending_apk_digest",snap.digest);
                    if(!snap.changelog.isEmpty())
                        ed.putString("pending_changelog",snap.changelog);
                    ed.commit();
                }
            }
        }catch(Exception ignored){
            // Offline/rate-limited: proceed with what we have.
        }
    }

    /** Download snap.apkUrl to out with Range-resume retries. */
    private static void downloadWithResume(Context app,PendingSnapshot snap,
            java.io.File out,long token,DownloadCallback cb,
            android.os.Handler main,boolean bn) throws Exception{
        Exception failure=null;
        for(int attempt=1;attempt<=6;attempt++){
            HttpURLConnection con=null;
            try{
                long have=out.exists()?out.length():0;
                if(snap.size>0&&have>snap.size){ out.delete(); have=0; }
                if(snap.size>0&&have==snap.size) return; // already whole
                con=(HttpURLConnection)new URL(snap.apkUrl).openConnection();
                if(!registerDownloadConnection(token,con))
                    throw new DownloadCancelled();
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
                            start=Long.parseLong(
                                    range.substring(0,dash).trim());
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
                }else{
                    throw new Exception("HTTP "+code);
                }
                if(code!=416){
                    long done=have; int lastPct=-2;
                    try(java.io.InputStream in=con.getInputStream();
                        java.io.FileOutputStream fos=
                                new java.io.FileOutputStream(out,append)){
                        byte[] buf=new byte[16384]; int n;
                        while((n=in.read(buf))!=-1){
                            if(n==0) continue;
                            if(!isDownloadCurrent(token))
                                throw new DownloadCancelled();
                            fos.write(buf,0,n); done+=n;
                            int pct=total>0
                                    ?(int)Math.min(100,done*100/total):-1;
                            if(pct!=lastPct){
                                lastPct=pct;
                                final int att=attempt;
                                postProgress(main,cb,token,pct,done,total,bn
                                    ?"Download হচ্ছে… "
                                        +(pct>=0?pct+"%":(done/1024)+" KB")
                                        +(att>1?" (আবার চেষ্টা "+att+")":"")
                                    :"Downloading… "
                                        +(pct>=0?pct+"%":(done/1024)+" KB")
                                        +(att>1?" (retry "+att+")":""));
                            }
                        }
                        fos.flush();
                        try{ fos.getFD().sync(); }catch(Exception ignored){}
                    }
                }
                if(!isDownloadCurrent(token))
                    throw new DownloadCancelled();
                if(total>0&&out.length()!=total)
                    throw new Exception("incomplete");
                if(out.length()==0) throw new Exception("empty file");
                return;
            }catch(DownloadCancelled cancelled){
                throw cancelled;
            }catch(Exception e){
                failure=e;
                if(!isDownloadCurrent(token))
                    throw new DownloadCancelled();
                if(attempt<6){
                    final int att=attempt+1;
                    postProgress(main,cb,token,-1,0,-1,bn
                            ?"Connection বিচ্ছিন্ন — আবার চেষ্টা হচ্ছে ("+att+")…"
                            :"Connection lost — retrying ("+att+")…");
                    try{ Thread.sleep(2000L*attempt); }
                    catch(InterruptedException ie){
                        Thread.currentThread().interrupt();
                        throw new DownloadCancelled();
                    }
                    if(!isDownloadCurrent(token))
                        throw new DownloadCancelled();
                }
            }finally{
                if(con!=null) con.disconnect();
            }
        }
        // Report the real reason where it is known (e.g. the asset
        // is missing) instead of always blaming the internet.
        String detail=failure==null?"":nz(failure.getMessage());
        if(detail.equals("HTTP 404"))
            throw new Exception(bn
                    ?"❌ এই Release-এ APK ফাইলটি পাওয়া যায়নি (404)। পরে আবার চেষ্টা করুন।"
                    :"❌ The APK file was not found in this release (404). Try again later.");
        throw new Exception(bn
                ?"❌ Download হয়নি। Internet দেখে আবার Update চাপুন।"
                        +(detail.isEmpty()?"":" ("+detail+")")
                :"❌ Download failed. Check internet and tap Update again."
                        +(detail.isEmpty()?"":" ("+detail+")"));
    }

    /** Full check: size, SHA-256 (when GitHub gave one), ZIP magic,
     *  package identity / newer version / same signature. Returns a
     *  kind-prefixed error ("CORRUPT:..." = fresh re-download may
     *  help, "OTHER:..." = it will not), or null if safe to install. */
    public static String verifyDownloadedApk(Context ctx,java.io.File file,
                                            long expectedSize,String expectedDigest){
        return verifyDownloadedApk(ctx,file,expectedSize,expectedDigest,null);
    }

    /** As above, plus the APK's versionName must be the expected
     *  pending version (guards the download/new-version race). */
    public static String verifyDownloadedApk(Context ctx,java.io.File file,
            long expectedSize,String expectedDigest,String expectedVersion){
        boolean bn=Prefs.bn(ctx);
        try{
            if(file==null||!file.exists()||file.length()==0)
                return "CORRUPT:"+(bn?"ফাইলটি খালি এসেছে। Install করা হবে না।"
                        :"The downloaded file is empty. Not installing.");
            if(expectedSize>0&&file.length()!=expectedSize)
                return "CORRUPT:"+(bn?"ফাইলটি অসম্পূর্ণ এসেছে ("+file.length()
                        +" / "+expectedSize+" byte)। Install করা হবে না।"
                        :"The file is incomplete ("+file.length()+" / "
                        +expectedSize+" bytes). Not installing.");
            try(java.io.FileInputStream in=new java.io.FileInputStream(file)){
                byte[] magic=new byte[4];
                int read=0;
                while(read<4){
                    int n=in.read(magic,read,4-read);
                    if(n<0) break;
                    read+=n;
                }
                if(read!=4||magic[0]!='P'||magic[1]!='K'
                        ||magic[2]!=3||magic[3]!=4)
                    return "CORRUPT:"+(bn?"Download করা ফাইলটি অ্যাপের ফাইল নয় (নষ্ট এসেছে)। Install করা হবে না।"
                            :"The downloaded file is not an app file (corrupt). Not installing.");
            }
            // Empty/invalid digest (fallback path) is treated as "no
            // hash available", never as a passed hash check; the
            // package/version/signature verification below still
            // gates the install.
            String digest=normalizeDigest(expectedDigest);
            if(!digest.isEmpty()){
                java.security.MessageDigest md=
                        java.security.MessageDigest.getInstance("SHA-256");
                try(java.io.FileInputStream in=new java.io.FileInputStream(file)){
                    byte[] buf=new byte[16384]; int n;
                    while((n=in.read(buf))!=-1) md.update(buf,0,n);
                }
                StringBuilder hex=new StringBuilder();
                for(byte b:md.digest()) hex.append(String.format("%02x",b));
                if(!hex.toString().equals(digest))
                    return "CORRUPT:"+(bn?"ফাইলটি নষ্ট এসেছে (hash মেলেনি)। Install করা হবে না।"
                            :"The file is corrupt (hash mismatch). Not installing.");
            }
            try{ file.setReadable(true,false); }catch(Exception ignored){}
            return verifyApk(ctx,file,expectedVersion);
        }catch(java.io.IOException e){
            return "CORRUPT:"+(bn?"ফাইলটি পড়া যায়নি (নষ্ট হতে পারে)। Install করা হবে না।"
                    :"The file could not be read (it may be corrupt). Not installing.");
        }catch(Exception e){
            // Not a file problem: re-downloading would not help, so
            // do not label it CORRUPT and waste a fresh download.
            return "OTHER:"+(bn?"ফাইল যাচাই করা যায়নি। Install করা হবে না।"
                    :"Could not verify the file. Not installing.");
        }
    }

    /** Package/version/signature check. Kind-prefixed error or null. */
    public static String verifyApk(Context ctx,java.io.File file){
        return verifyApk(ctx,file,null);
    }

    public static String verifyApk(Context ctx,java.io.File file,
                                   String expectedVersion){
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
            if(expectedVersion!=null&&!expectedVersion.isEmpty()
                    &&archive.versionName!=null
                    &&compareVersions(archive.versionName,expectedVersion)!=0)
                return "OTHER:"+(bn?"Download করা version ("+archive.versionName
                        +") প্রত্যাশিত version ("+expectedVersion
                        +") নয়। Install করা হবে না।"
                        :"The downloaded version ("+archive.versionName
                        +") is not the expected version ("
                        +expectedVersion+"). Not installing.");
            PackageInfo installed;
            try{
                installed=ctx.getPackageManager()
                        .getPackageInfo(ctx.getPackageName(),sigFlag);
            }catch(Exception e){
                return "OTHER:"+(bn?"বর্তমান অ্যাপের তথ্য পড়া যায়নি, তাই যাচাই হয়নি। Install করা হবে না।"
                        :"Could not read the installed app, so verification failed. Not installing.");
            }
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
            if(newSigs.isEmpty())
                return "CORRUPT:"+(bn?"ফাইলটির Signature নেই/পড়া যায়নি। Install করা হবে না।"
                        :"The file has no readable signature. Not installing.");
            if(curSigs.isEmpty()||!newSigs.equals(curSigs))
                return "OTHER:"+(bn?"ফাইলটির Signature মিলছে না — নিরাপদ নয়। Install করা হবে না।"
                        :"Signature does not match — not safe. Not installing.");
            return null;
        }catch(Exception e){
            return "OTHER:"+(bn?"ফাইল যাচাই করা যায়নি। Install করা হবে না।"
                    :"Could not verify the file. Not installing.");
        }
    }

    /** Commit a verified APK to PackageInstaller (result via
     *  InstallReceiver). Returns false if the session could not start. */
    public static boolean installApk(Context ctx,java.io.File file){
        return installApk(ctx,file,pendingVersion(ctx));
    }

    /**
     * As above, for a specific version. The session id + version are
     * recorded durably BEFORE commit, and echoed in the result
     * PendingIntent, so InstallReceiver can tell this session's
     * result from a stale one and a process death mid-install can
     * be recovered instead of sticking Update forever.
     */
    public static boolean installApk(Context ctx,java.io.File file,
                                     String version){
        int sessionId=-1;
        boolean committed=false;
        try{
            android.content.pm.PackageInstaller installer=
                    ctx.getPackageManager().getPackageInstaller();
            android.content.pm.PackageInstaller.SessionParams params=
                    new android.content.pm.PackageInstaller.SessionParams(
                            android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(ctx.getPackageName());
            try{ params.setSize(file.length()); }catch(Exception ignored){}
            sessionId=installer.createSession(params);
            // Record before commit: if the process dies after
            // commit, the next start knows which session is live.
            synchronized(UpdateChecker.class){
                installSessionId=sessionId;
                installVersion=version==null?"":version;
                if(installStartedAt==0)
                    installStartedAt=System.currentTimeMillis();
                Prefs.sp(ctx).edit()
                        .putInt("update_install_session",sessionId)
                        .putString("update_install_version",installVersion)
                        .putLong("update_install_started_at",installStartedAt)
                        .putBoolean("update_install_in_progress",true)
                        .commit();
            }
            android.content.pm.PackageInstaller.Session session=
                    installer.openSession(sessionId);
            try{
                try(java.io.InputStream in=new java.io.FileInputStream(file);
                    java.io.OutputStream out=session.openWrite("update.apk",0,file.length())){
                    byte[] buf=new byte[16384]; int n;
                    while((n=in.read(buf))>0) out.write(buf,0,n);
                    session.fsync(out);
                }
                Intent intent=new Intent(ctx,InstallReceiver.class);
                intent.putExtra(InstallReceiver.EXTRA_SESSION,sessionId);
                intent.putExtra(InstallReceiver.EXTRA_VERSION,
                        version==null?"":version);
                PendingIntent pi=PendingIntent.getBroadcast(
                        ctx,sessionId,intent,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                |PendingIntent.FLAG_MUTABLE);
                session.commit(pi.getIntentSender());
                committed=true;
                markInstallPending(ctx,sessionId,version);
                return true;
            }finally{
                try{ if(!committed) session.abandon(); }catch(Exception ignored){}
                try{ session.close(); }catch(Exception ignored){}
            }
        }catch(Exception e){
            if(!committed&&sessionId>=0){
                abandonSessionQuietly(ctx,sessionId);
                synchronized(UpdateChecker.class){
                    if(installSessionId==sessionId)
                        clearInstallStateLocked(ctx);
                }
            }
            return false;
        }
    }
}
