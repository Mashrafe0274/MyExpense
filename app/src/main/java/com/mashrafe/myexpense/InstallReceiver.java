package com.mashrafe.myexpense;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

/**
 * Handles the PackageInstaller session result (user confirmation UI,
 * success, and every failure).
 *
 * Every final result (success or failure) is exposed two ways so
 * MainActivity can show the reason and re-enable its buttons:
 *  1. Stored in prefs: install_status / install_status_message /
 *     install_package / install_status_time (read via lastStatus() etc.,
 *     e.g. in onResume; clear with clearLastResult() after showing).
 *  2. Broadcast inside the app: ACTION_INSTALL_RESULT with
 *     EXTRA_STATUS / EXTRA_MESSAGE / EXTRA_PACKAGE extras
 *     (register with RECEIVER_NOT_EXPORTED on Android 13+).
 *
 * Stale/foreign results are rejected: the receiver is not exported,
 * but a delayed result for an earlier session can still arrive
 * after a newer download/install has started (e.g. process death
 * between sessions). Such a result must not reset the new
 * download's state, clear a newer pending version, or launch an
 * old confirmation screen. UpdateChecker records the live session
 * id + version at commit time; results that do not match are
 * ignored. A success only clears the pending update if that
 * pending version is no longer newer than what is now installed,
 * so a still-newer release discovered during the install survives.
 */
public class InstallReceiver extends BroadcastReceiver {
    public static final String ACTION_INSTALL_RESULT=
            "com.mashrafe.myexpense.INSTALL_RESULT";
    public static final String EXTRA_STATUS="install_status";
    public static final String EXTRA_MESSAGE="install_message";
    public static final String EXTRA_PACKAGE="install_package";
    /** Our own extras on the session PendingIntent, echoed back by
     *  the system with the result: which session/version this is. */
    public static final String EXTRA_SESSION="install_session_id";
    public static final String EXTRA_VERSION="install_version";

    /** lastStatus() value when no install result is stored. */
    public static final int STATUS_NONE=Integer.MIN_VALUE;

    private static final String KEY_STATUS="install_status";
    private static final String KEY_MESSAGE="install_status_message";
    private static final String KEY_PACKAGE="install_package";
    private static final String KEY_TIME="install_status_time";

    @Override public void onReceive(Context c,Intent i){
        if(i==null) return;
        int status=i.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        String message=i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        String pkg=i.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME);
        // Foreign package: never our install — ignore completely.
        if(pkg!=null&&!pkg.isEmpty()&&!pkg.equals(c.getPackageName()))
            return;
        int sessionId=i.getIntExtra(EXTRA_SESSION,-1);
        if(sessionId<0)
            sessionId=i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID,-1);
        String version=i.getStringExtra(EXTRA_VERSION);
        // Stale session (a newer download/install superseded it):
        // do not launch its confirmation, reset state, or clear
        // the newer pending version.
        if(!UpdateChecker.installSessionMatches(c,sessionId,version))
            return;
        if(status==PackageInstaller.STATUS_PENDING_USER_ACTION){
            Intent confirm=Build.VERSION.SDK_INT>=33
                    ?i.getParcelableExtra(Intent.EXTRA_INTENT,Intent.class)
                    :i.getParcelableExtra(Intent.EXTRA_INTENT);
            if(confirm!=null){
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try{
                    c.startActivity(confirm);
                    // Confirmation screen is up: block a second
                    // download/install until the final result resets
                    // the state in record() below.
                    UpdateChecker.markInstallPending(c,sessionId,version);
                    return; // final result arrives in a later broadcast
                }catch(Exception e){
                    message=e.getMessage();
                }
            }
            // Confirmation screen could not be opened: report as failure
            // so the UI does not stay stuck with disabled buttons.
            status=PackageInstaller.STATUS_FAILURE;
            if(message==null||message.isEmpty())
                message="Confirmation screen could not be opened";
        }
        record(c,status,message,pkg,sessionId,version);
    }

    private static void record(Context c,int status,String message,
                               String pkg,int sessionId,String version){
        android.content.SharedPreferences.Editor ed=Prefs.sp(c).edit()
                .putInt(KEY_STATUS,status)
                .putString(KEY_MESSAGE,message==null?"":message)
                .putString(KEY_PACKAGE,pkg==null?"":pkg)
                .putLong(KEY_TIME,System.currentTimeMillis());
        // commit(), not apply(): the process may be killed as soon
        // as this broadcast returns (especially on success, where
        // the package was just replaced), and the result + pending
        // cleanup must already be on disk.
        ed.commit();
        if(status==PackageInstaller.STATUS_SUCCESS){
            // Clear the pending update only if it is the version
            // just installed (or no longer newer than installed).
            // A newer release found while this one was downloading/
            // installing stays pending. Also clears size/digest,
            // which the old code left behind as stale values.
            UpdateChecker.clearPendingIfInstalled(c,version);
        }
        // Every other final result — above all the user cancelling
        // the system install screen (STATUS_FAILURE_ABORTED) — keeps
        // pending_* intact so Update can be tapped again to retry.
        // Reset the download/install state machine BEFORE the
        // broadcast, so MainActivity reacting to the result (or
        // reading it in onResume) already sees "not downloading, not
        // installing" and can re-enable its Update button for retry.
        // Session-checked: a stale result cannot reset a newer run.
        if(!UpdateChecker.resetAfterInstallResult(c,status,sessionId,version))
            return;
        Intent b=new Intent(ACTION_INSTALL_RESULT);
        b.setPackage(c.getPackageName()); // stays inside this app
        b.putExtra(EXTRA_STATUS,status);
        b.putExtra(EXTRA_MESSAGE,message==null?"":message);
        b.putExtra(EXTRA_PACKAGE,pkg==null?"":pkg);
        c.sendBroadcast(b);
    }

    /** Last final install status (PackageInstaller.STATUS_*), or STATUS_NONE. */
    public static int lastStatus(Context c){
        return Prefs.sp(c).getInt(KEY_STATUS,STATUS_NONE);
    }

    /** System message that came with the last result (may be ""). */
    public static String lastMessage(Context c){
        String m=Prefs.sp(c).getString(KEY_MESSAGE,"");
        return m==null?"":m;
    }

    /** When the last result arrived (epoch millis), or 0. */
    public static long lastTime(Context c){
        return Prefs.sp(c).getLong(KEY_TIME,0);
    }

    /** Forget the stored result (call after showing it to the user). */
    public static void clearLastResult(Context c){
        Prefs.sp(c).edit().remove(KEY_STATUS).remove(KEY_MESSAGE)
                .remove(KEY_PACKAGE).remove(KEY_TIME).commit();
    }

    /** True if the user cancelled the system install screen. */
    public static boolean isCancelled(int status){
        return status==PackageInstaller.STATUS_FAILURE_ABORTED;
    }

    /**
     * True if tapping Update again can retry after this result:
     * every final failure (including user cancellation) leaves the
     * pending version stored and the state machine reset, so retry
     * is allowed. Success/none/pending are not retries.
     */
    public static boolean canRetryAfter(int status){
        return isFailure(status);
    }

    /** True for every final failure status (not success / none / pending). */
    public static boolean isFailure(int status){
        return status!=STATUS_NONE
                &&status!=PackageInstaller.STATUS_SUCCESS
                &&status!=PackageInstaller.STATUS_PENDING_USER_ACTION;
    }

    /**
     * User-friendly reason for a result, in the app language
     * (Bangla by default), with the raw system message appended
     * when there is one.
     */
    public static String reason(Context c,int status,String message){
        boolean bn=Prefs.bn(c);
        String text;
        switch(status){
            case PackageInstaller.STATUS_SUCCESS:
                text=bn?"✅ Install হয়ে গেছে।":"✅ Installed.";
                break;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                text=bn?"আপনি Install বাতিল করেছেন। আবার চাইলে Update চাপুন।"
                        :"You cancelled the install. Tap Update to try again.";
                break;
            case PackageInstaller.STATUS_FAILURE_BLOCKED:
                text=bn?"ফোন Install আটকে দিয়েছে। Settings-এ এই অ্যাপকে Install-এর অনুমতি দিয়ে আবার চেষ্টা করুন।"
                        :"The phone blocked the install. Allow this app to install apps in Settings, then try again.";
                break;
            case PackageInstaller.STATUS_FAILURE_INVALID:
                text=bn?"Download করা ফাইলটি ঠিক নেই (নষ্ট বা অসম্পূর্ণ)। আবার Download করে চেষ্টা করুন।"
                        :"The downloaded file is invalid or incomplete. Download it again.";
                break;
            case PackageInstaller.STATUS_FAILURE_CONFLICT:
                text=bn?"আগের version-এর সঙ্গে মিলছে না, তাই Install হয়নি।"
                        :"It conflicts with the installed version, so it was not installed.";
                break;
            case PackageInstaller.STATUS_FAILURE_STORAGE:
                text=bn?"ফোনে জায়গা কম। কিছু জায়গা খালি করে আবার চেষ্টা করুন।"
                        :"Not enough storage on the phone. Free some space and try again.";
                break;
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE:
                text=bn?"এই ফোনে এই version চলবে না।"
                        :"This version is not compatible with this phone.";
                break;
            case PackageInstaller.STATUS_FAILURE_TIMEOUT:
                text=bn?"সময় শেষ হয়ে গেছে। আবার চেষ্টা করুন।"
                        :"It timed out. Please try again.";
                break;
            default:
                text=bn?"Install হয়নি। আবার চেষ্টা করুন।"
                        :"Install failed. Please try again.";
                break;
        }
        if(message!=null&&!message.trim().isEmpty()
                &&status!=PackageInstaller.STATUS_SUCCESS)
            text=text+"\n("+message.trim()+")";
        return text;
    }
}
