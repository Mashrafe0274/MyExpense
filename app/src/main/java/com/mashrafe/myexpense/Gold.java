package com.mashrafe.myexpense;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.os.SystemClock;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Verified + Gold Member activation (v2.0: by unique username, with
 * expiry encoded in the code).
 * Username code = 16 symbols XXXX-XXXX-XXXX-XXXX:
 *   first 4  = expiry date (epoch day, base-32, big-endian),
 *   last 12  = first 12 symbols of
 *              HMAC-SHA256(secret, "myexpense-gold-username-v3:"
 *                          + normalizedUsername + ":" + expiryEpochDay).
 * So the end date is inside the code and cannot be changed without
 * breaking the MAC. Gold works up to and including the expiry date;
 * after that isGold() is false (auto-expire to free member, data kept)
 * and a fresh code renews it.
 * Legacy v1 codes were derived per-email ("myexpense-gold-v1:" + email);
 * already-activated email Gold keeps working (migration path in the UI
 * also accepts an old email code). The secret is stored obfuscated (XOR)
 * — not plain text. Activation stores username/email+code and isGold()
 * re-validates every time, so flipping a boolean in prefs does nothing.
 * Wrong code never activates.
 *
 * Known limits (offline design, cannot be fully fixed on-device):
 * the secret ships inside the APK (obfuscated only) and codes are
 * verified locally, so a determined attacker with the APK can forge
 * codes; real enforcement needs a server. The expiry clock guard
 * (effectiveToday) stops casual clock rollback but not data clearing.
 *
 * REVOCATION (owner): to cancel someone's Gold, add their normalized
 * username (lowercase) to REVOKED_USERNAMES below and ship a new
 * release. Once they update, isGold() is false for that username and
 * the code cannot be re-activated. Data is not deleted.
 */
public class Gold {
    private static final int[] S = {111,56,60,106,56,63,106,109,107,63,98,109,59,98,60,59,57,105,62,104,56,105,107,98,107,56,99,104,104,62,108,59,62,111,57,110,57,63,107,62,105,111,105,104,57,107,107,104,109,108,105,109,109,109,99,108,63,105,56,60,56,107,111,111};
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    /** Usernames whose Gold the owner has revoked (normalized, lowercase).
     *  Owner flow: tell Muse "revoke username X" -> X is added here ->
     *  next release blocks it. Empty = nobody revoked. */
    private static final String[] REVOKED_USERNAMES = {
            // e.g. "baduser123",
    };

    /** Legacy email activations the owner has revoked (normalized,
     *  lowercase). Same owner flow as REVOKED_USERNAMES. Legacy codes
     *  have no expiry, so revocation is the only way to end one. */
    private static final String[] REVOKED_EMAILS = {
            // e.g. "bad@example.com",
    };

    public static boolean isRevokedEmail(String email) {
        String e = normalizeEmail(email);
        if (e.isEmpty()) return false;
        for (String r : REVOKED_EMAILS) if (r.equals(e)) return true;
        return false;
    }

    private static String secret() {
        byte[] b = new byte[S.length];
        for (int i = 0; i < S.length; i++) b[i] = (byte) (S[i] ^ 0x5A);
        return new String(b, StandardCharsets.UTF_8);
    }

    public static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.US);
    }

    public static String normalizeCode(String code) {
        return code == null ? "" : code.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.US);
    }

    /** Username: trim, drop a leading @, lowercase. */
    public static String normalizeUsername(String username) {
        if (username == null) return "";
        String u = username.trim();
        if (u.startsWith("@")) u = u.substring(1).trim();
        return u.toLowerCase(Locale.US);
    }

    /** 3-20 chars: a-z 0-9 . _ ; starts/ends alphanumeric; no "..". */
    public static boolean validUsername(String username) {
        String u = normalizeUsername(username);
        return u.matches("[a-z0-9]([a-z0-9._]{1,18}[a-z0-9])?") && !u.contains("..")
                && u.length() >= 3;
    }

    public static boolean isRevoked(String username) {
        String u = normalizeUsername(username);
        if (u.isEmpty()) return false;
        for (String r : REVOKED_USERNAMES) if (r.equals(u)) return true;
        return false;
    }

    private static String derive(String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(12);
            for (int i = 0; i < 12; i++) sb.append(ALPHABET.charAt((h[i] & 0xFF) % 32));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    private static boolean matches(String expected, String code) {
        String got = normalizeCode(code);
        if (expected.isEmpty() || got.length() != 12) return false;
        int diff = 0;
        for (int i = 0; i < 12; i++) diff |= expected.charAt(i) ^ got.charAt(i);
        return diff == 0;
    }

    public static long todayEpochDay() {
        return java.time.LocalDate.now().toEpochDay();
    }

    /**
     * Expiry clock guard. The device clock is user-controlled: setting
     * it back would otherwise extend Gold forever. We remember the
     * latest epoch-day ever seen (gold_max_seen_day) and never let
     * "today" go below it. Limits (offline, no server): clearing app
     * data / reinstalling resets the memory, and a clock set far into
     * the FUTURE is not persisted (jump > 400 days past last seen) so
     * an accidental future date does not permanently poison expiry —
     * it only makes Gold look expired until the clock is corrected.
     */
    static long effectiveToday(Context c) {
        long today = todayEpochDay();
        long seen = Prefs.safeLong(c, "gold_max_seen_day", 0);
        if (today > seen && (seen == 0 || today - seen <= 400)) {
            Prefs.sp(c).edit().putLong("gold_max_seen_day", today).apply();
            seen = today;
        }
        return Math.max(today, seen);
    }

    private static long decodeExpiry(String normalizedCode) {
        if (normalizedCode.length() != 16) return -1;
        long v = 0;
        for (int i = 0; i < 4; i++) {
            int idx = ALPHABET.indexOf(normalizedCode.charAt(i));
            if (idx < 0) return -1;
            v = v * 32 + idx;
        }
        return v;
    }

    /** Expiry epoch-day if this is an authentic code for the username
     *  (MAC verifies), else -1. Authentic-but-expired returns its date. */
    public static long codeExpiryDays(String username, String code) {
        String u = normalizeUsername(username);
        String got = normalizeCode(code);
        if (!validUsername(u) || got.length() != 16) return -1;
        long expiry = decodeExpiry(got);
        if (expiry < 0) return -1;
        String mac = derive("myexpense-gold-username-v3:" + u + ":" + expiry);
        return matches(mac, got.substring(4)) ? expiry : -1;
    }

    /** Authentic username code (expiry may already have passed). */
    public static boolean codeMatchesUsername(String username, String code) {
        return codeExpiryDays(username, code) >= 0;
    }

    /** Expected code (12 chars, no dashes) for an email, or "" if invalid. */
    public static String expectedCode(String email) {
        String em = normalizeEmail(email);
        if (em.length() < 5 || em.length() > 254
                || !em.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) return "";
        return derive("myexpense-gold-v1:" + em);
    }

    public static boolean codeMatches(String email, String code) {
        return matches(expectedCode(email), code);
    }

    /** Hash of this device's Android ID (never the raw ID). Gold
     *  activation is bound to the device it was activated on, so a
     *  copied prefs file does not carry Gold to another phone; the
     *  owner can simply re-enter the same code on the new phone. */
    private static String deviceTag(Context c){
        try{
            String id=Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ANDROID_ID);
            if(id==null||id.isEmpty()) return "";
            java.security.MessageDigest md=
                    java.security.MessageDigest.getInstance("SHA-256");
            byte[] h=md.digest(("myexpense-device:"+id)
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb=new StringBuilder();
            for(int i=0;i<8;i++) sb.append(String.format("%02x",h[i]));
            return sb.toString();
        }catch(Exception e){ return ""; }
    }
    /** True if stored activation belongs to this device. Activations
     *  from before v3.7 have no tag: bind them to this device once
     *  (so existing Gold keeps working) and enforce from then on. */
    private static boolean deviceOk(Context c){
        String tag=deviceTag(c);
        if(tag.isEmpty()) return true; // cannot identify: do not punish
        String stored=Prefs.safeString(c,"gold_device","");
        if(stored.isEmpty()){
            Prefs.sp(c).edit().putString("gold_device",tag).apply();
            return true;
        }
        return stored.equals(tag);
    }
    /** Wrong-code lockout: 5 failures -> 30s, doubling to 15 min.
     *  Persisted with elapsed-realtime anchor so clock changes do
     *  not shorten it within the same boot. */
    public static long activationLockMillis(Context c){
        long until=Prefs.safeLong(c,"gold_lock_until_elapsed",0);
        long boot=Prefs.safeLong(c,"gold_lock_boot",-1);
        long curBoot=-1;
        try{ curBoot=Settings.Global.getLong(c.getContentResolver(),
                Settings.Global.BOOT_COUNT,-1); }catch(Exception ignored){}
        if(boot>=0&&curBoot>=0&&boot!=curBoot){
            // Rebooted: fall back to wall-clock lock end.
            long wallUntil=Prefs.safeLong(c,"gold_lock_until_wall",0);
            return Math.max(0,wallUntil-System.currentTimeMillis());
        }
        return Math.max(0,until-SystemClock.elapsedRealtime());
    }
    private static void noteActivationFailure(Context c){
        int fails=(int)Prefs.safeLong(c,"gold_fail_count",0)+1;
        SharedPreferences.Editor ed=Prefs.sp(c).edit()
                .putLong("gold_fail_count",fails);
        if(fails>=5){
            long lockMs=Math.min(15L*60*1000,
                    30_000L<<(Math.min(5,fails-5)));
            long curBoot=-1;
            try{ curBoot=Settings.Global.getLong(c.getContentResolver(),
                    Settings.Global.BOOT_COUNT,-1); }catch(Exception ignored){}
            ed.putLong("gold_lock_until_elapsed",
                    SystemClock.elapsedRealtime()+lockMs)
              .putLong("gold_lock_until_wall",
                    System.currentTimeMillis()+lockMs)
              .putLong("gold_lock_boot",curBoot);
        }
        ed.commit();
    }
    private static void noteActivationSuccess(Context c){
        Prefs.sp(c).edit().remove("gold_fail_count")
                .remove("gold_lock_until_elapsed")
                .remove("gold_lock_until_wall")
                .remove("gold_lock_boot").commit();
    }

    public static boolean isGold(Context c) {
        if(!deviceOk(c)) return false;
        SharedPreferences sp = Prefs.sp(c);
        String gu = normalizeUsername(Prefs.safeString(c, "gold_username", ""));
        String code = Prefs.safeString(c, "gold_code", "");
        if (!gu.isEmpty()) {
            // Username activation is authoritative: a revoked username
            // cannot fall back to a legacy email code. Expired codes
            // auto-expire to free member.
            long expiry = codeExpiryDays(gu, code);
            return !isRevoked(gu) && expiry >= effectiveToday(c);
        }
        // Legacy email activation (pre-v2.0) keeps working, unless the
        // username/email has been revoked. A revoked username stays
        // revoked even after deactivate()/username change (tombstone),
        // so it cannot fall back to a never-expiring legacy code.
        if (isRevoked(Prefs.safeString(c, "username", ""))) return false;
        if (isRevoked(Prefs.safeString(c, "gold_revoked_username", "")))
            return false;
        String email = Prefs.safeString(c, "gold_email", "");
        if (isRevokedEmail(email)) return false;
        return codeMatches(email, code);
    }

    public static String goldEmail(Context c) {
        return Prefs.safeString(c, "gold_email", "");
    }

    /** The account username: Gold-bound one if activated, else chosen one. */
    public static String username(Context c) {
        SharedPreferences sp = Prefs.sp(c);
        String gu = normalizeUsername(Prefs.safeString(c, "gold_username", ""));
        return !gu.isEmpty() ? gu : normalizeUsername(Prefs.safeString(c, "username", ""));
    }

    /** Expiry epoch-day of the stored username code, -1 = none/legacy
     *  (legacy email Gold has no expiry). Derived from the code itself,
     *  MAC-verified — not from a trusted pref. */
    public static long expiryDays(Context c) {
        SharedPreferences sp = Prefs.sp(c);
        return codeExpiryDays(Prefs.safeString(c, "gold_username", ""),
                Prefs.safeString(c, "gold_code", ""));
    }

    /** Days left including... expiry minus today: 0 = today is last day,
     *  negative = already expired. Long.MIN_VALUE if no expiry. */
    public static long remainingDays(Context c) {
        long e = expiryDays(c);
        return e < 0 ? Long.MIN_VALUE : e - effectiveToday(c);
    }

    public static String expiryIso(Context c) {
        long e = expiryDays(c);
        return e < 0 ? "" : java.time.LocalDate.ofEpochDay(e).toString();
    }

    /** Stored username code is authentic but its date has passed. */
    public static boolean isExpired(Context c) {
        long e = expiryDays(c);
        return e >= 0 && e < effectiveToday(c) && revokedUsername(c).isEmpty();
    }

    /** Non-empty if this device's username has been revoked by the owner. */
    public static String revokedUsername(Context c) {
        String u = username(c);
        return isRevoked(u) ? u : "";
    }

    /** Activate only if code matches this exact username (and not revoked). */
    public static boolean activateUsername(Context c, String username, String code) {
        if (activationLockMillis(c) > 0) return false;
        String u = normalizeUsername(username);
        if (!validUsername(u) || isRevoked(u)) { noteActivationFailure(c); return false; }
        if (codeExpiryDays(u, code) < effectiveToday(c)) { noteActivationFailure(c); return false; } // wrong or expired
        noteActivationSuccess(c);
        // commit(), not apply(): activation must survive an immediate
        // process death, and failure must be reported, not hidden.
        return Prefs.sp(c).edit()
                .putString("gold_username", u)
                .putString("username", u)
                .putString("gold_code", normalizeCode(code))
                .putString("gold_device", deviceTag(c))
                .remove("gold_email")
                .commit();
    }

    /** Legacy: activate only if code matches this exact email. */
    public static boolean activate(Context c, String email, String code) {
        if (activationLockMillis(c) > 0) return false;
        if (isRevoked(Prefs.safeString(c, "username", ""))) { noteActivationFailure(c); return false; }
        if (isRevoked(Prefs.safeString(c, "gold_revoked_username", "")))
            { noteActivationFailure(c); return false; }
        if (isRevokedEmail(email)) { noteActivationFailure(c); return false; }
        if (!codeMatches(email, code)) { noteActivationFailure(c); return false; }
        noteActivationSuccess(c);
        return Prefs.sp(c).edit()
                .putString("gold_email", normalizeEmail(email))
                .putString("gold_code", normalizeCode(code))
                .putString("gold_device", deviceTag(c))
                .commit();
    }

    public static void deactivate(Context c) {
        // Username identity is kept so re-requesting is easy; Gold turns
        // off. If the username was revoked, keep a tombstone so the
        // legacy-email path cannot resurrect Gold afterwards.
        SharedPreferences.Editor ed = Prefs.sp(c).edit()
                .remove("gold_email").remove("gold_username")
                .remove("gold_code").remove("gold_device");
        String u = username(c);
        if (isRevoked(u)) ed.putString("gold_revoked_username", u);
        ed.commit();
    }

    /** Free-tier currencies; everything else needs Gold. */
    public static boolean freeCurrency(String symbol) {
        if (symbol == null) return false;
        switch (symbol.trim().toUpperCase(Locale.US)) {
            case "BDT": case "USD": case "EUR": case "GBP": case "INR":
            case "USDT": case "BTC": case "ETH":
                return true;
            default: return false;
        }
    }
}
