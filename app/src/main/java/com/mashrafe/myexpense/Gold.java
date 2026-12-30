package com.mashrafe.myexpense;

import android.content.Context;
import android.content.SharedPreferences;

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
        if (!em.contains("@") || em.length() < 5) return "";
        return derive("myexpense-gold-v1:" + em);
    }

    public static boolean codeMatches(String email, String code) {
        return matches(expectedCode(email), code);
    }

    public static boolean isGold(Context c) {
        SharedPreferences sp = Prefs.sp(c);
        String gu = normalizeUsername(sp.getString("gold_username", ""));
        String code = sp.getString("gold_code", "");
        if (!gu.isEmpty()) {
            // Username activation is authoritative: a revoked username
            // cannot fall back to a legacy email code. Expired codes
            // auto-expire to free member.
            long expiry = codeExpiryDays(gu, code);
            return !isRevoked(gu) && expiry >= todayEpochDay();
        }
        // Legacy email activation (pre-v2.0) keeps working, unless the
        // username this person set has been revoked.
        if (isRevoked(sp.getString("username", ""))) return false;
        return codeMatches(sp.getString("gold_email", ""), code);
    }

    public static String goldEmail(Context c) {
        return Prefs.sp(c).getString("gold_email", "");
    }

    /** The account username: Gold-bound one if activated, else chosen one. */
    public static String username(Context c) {
        SharedPreferences sp = Prefs.sp(c);
        String gu = normalizeUsername(sp.getString("gold_username", ""));
        return !gu.isEmpty() ? gu : normalizeUsername(sp.getString("username", ""));
    }

    /** Expiry epoch-day of the stored username code, -1 = none/legacy
     *  (legacy email Gold has no expiry). Derived from the code itself,
     *  MAC-verified — not from a trusted pref. */
    public static long expiryDays(Context c) {
        SharedPreferences sp = Prefs.sp(c);
        return codeExpiryDays(sp.getString("gold_username", ""),
                sp.getString("gold_code", ""));
    }

    /** Days left including... expiry minus today: 0 = today is last day,
     *  negative = already expired. Long.MIN_VALUE if no expiry. */
    public static long remainingDays(Context c) {
        long e = expiryDays(c);
        return e < 0 ? Long.MIN_VALUE : e - todayEpochDay();
    }

    public static String expiryIso(Context c) {
        long e = expiryDays(c);
        return e < 0 ? "" : java.time.LocalDate.ofEpochDay(e).toString();
    }

    /** Stored username code is authentic but its date has passed. */
    public static boolean isExpired(Context c) {
        long e = expiryDays(c);
        return e >= 0 && e < todayEpochDay() && revokedUsername(c).isEmpty();
    }

    /** Non-empty if this device's username has been revoked by the owner. */
    public static String revokedUsername(Context c) {
        String u = username(c);
        return isRevoked(u) ? u : "";
    }

    /** Activate only if code matches this exact username (and not revoked). */
    public static boolean activateUsername(Context c, String username, String code) {
        String u = normalizeUsername(username);
        if (!validUsername(u) || isRevoked(u)) return false;
        if (codeExpiryDays(u, code) < todayEpochDay()) return false; // wrong or expired
        Prefs.sp(c).edit()
                .putString("gold_username", u)
                .putString("username", u)
                .putString("gold_code", normalizeCode(code))
                .remove("gold_email")
                .apply();
        return true;
    }

    /** Legacy: activate only if code matches this exact email. */
    public static boolean activate(Context c, String email, String code) {
        if (isRevoked(Prefs.sp(c).getString("username", ""))) return false;
        if (!codeMatches(email, code)) return false;
        Prefs.sp(c).edit()
                .putString("gold_email", normalizeEmail(email))
                .putString("gold_code", normalizeCode(code))
                .apply();
        return true;
    }

    public static void deactivate(Context c) {
        // Username identity is kept so re-requesting is easy; Gold turns off.
        Prefs.sp(c).edit().remove("gold_email").remove("gold_username")
                .remove("gold_code").apply();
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
