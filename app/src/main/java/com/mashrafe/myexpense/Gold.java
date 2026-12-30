package com.mashrafe.myexpense;

import android.content.Context;
import android.content.SharedPreferences;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Verified + Gold Member activation.
 * Code is derived per-email: HMAC-SHA256(secret, "myexpense-gold-v1:" + normalizedEmail),
 * first 12 symbols of a 32-symbol alphabet, grouped XXXX-XXXX-XXXX.
 * The secret is stored obfuscated (XOR) — not plain text. Activation stores
 * email+code and isGold() re-validates the pair every time, so flipping a
 * boolean in prefs does nothing. Wrong code never activates.
 */
public class Gold {
    private static final int[] S = {111,56,60,106,56,63,106,109,107,63,98,109,59,98,60,59,57,105,62,104,56,105,107,98,107,56,99,104,104,62,108,59,62,111,57,110,57,63,107,62,105,111,105,104,57,107,107,104,109,108,105,109,109,109,99,108,63,105,56,60,56,107,111,111};
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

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

    /** Expected code (12 chars, no dashes) for an email, or "" if invalid. */
    public static String expectedCode(String email) {
        String em = normalizeEmail(email);
        if (!em.contains("@") || em.length() < 5) return "";
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] h = mac.doFinal(("myexpense-gold-v1:" + em).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(12);
            for (int i = 0; i < 12; i++) sb.append(ALPHABET.charAt((h[i] & 0xFF) % 32));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    public static boolean codeMatches(String email, String code) {
        String exp = expectedCode(email);
        String got = normalizeCode(code);
        if (exp.isEmpty() || got.length() != 12) return false;
        int diff = 0;
        for (int i = 0; i < 12; i++) diff |= exp.charAt(i) ^ got.charAt(i);
        return diff == 0;
    }

    public static boolean isGold(Context c) {
        SharedPreferences sp = Prefs.sp(c);
        return codeMatches(sp.getString("gold_email", ""), sp.getString("gold_code", ""));
    }

    public static String goldEmail(Context c) {
        return Prefs.sp(c).getString("gold_email", "");
    }

    /** Activate only if code matches this exact email. Returns success. */
    public static boolean activate(Context c, String email, String code) {
        if (!codeMatches(email, code)) return false;
        Prefs.sp(c).edit()
                .putString("gold_email", normalizeEmail(email))
                .putString("gold_code", normalizeCode(code))
                .apply();
        return true;
    }

    public static void deactivate(Context c) {
        Prefs.sp(c).edit().remove("gold_email").remove("gold_code").apply();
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
