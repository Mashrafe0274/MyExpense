package com.mashrafe.myexpense;

import java.time.LocalDate;
import java.time.chrono.HijrahDate;
import java.time.temporal.ChronoField;
import java.time.temporal.ChronoUnit;

/** Hijri (Umm al-Qura) dates for the zakat reminder. Local moon
 *  sighting can differ by a day — the UI says so honestly. */
public class HijriUtil {
    public static final String[] MONTHS_BN = {
            "মুহাররম", "সফর", "রবিউল আউয়াল", "রবিউস সানি",
            "জুমাদাল উলা", "জুমাদাস সানিয়া", "রজব", "শাবান",
            "রমজান", "শাওয়াল", "জিলকদ", "জিলহজ"};
    public static final String[] MONTHS_EN = {
            "Muharram", "Safar", "Rabi al-Awwal", "Rabi al-Thani",
            "Jumada al-Ula", "Jumada al-Akhirah", "Rajab", "Sha'ban",
            "Ramadan", "Shawwal", "Dhu al-Qa'dah", "Dhu al-Hijjah"};

    static String bnDigits(int v) {
        String s = String.valueOf(v), out = "";
        for (char ch : s.toCharArray())
            out += ch >= '0' && ch <= '9' ? (char) ('০' + ch - '0') : ch;
        return out;
    }
    public static HijrahDate today() { return HijrahDate.now(); }
    public static int year(HijrahDate d) { return d.get(ChronoField.YEAR); }
    public static int month(HijrahDate d) { return d.get(ChronoField.MONTH_OF_YEAR); }
    public static int day(HijrahDate d) { return d.get(ChronoField.DAY_OF_MONTH); }

    public static String format(HijrahDate d, boolean bn) {
        String[] months = bn ? MONTHS_BN : MONTHS_EN;
        int m = Math.max(1, Math.min(12, month(d)));
        if (bn) return bnDigits(day(d)) + " " + months[m - 1] + " "
                + bnDigits(year(d)) + " হিজরি";
        return day(d) + " " + months[m - 1] + " " + year(d) + " AH";
    }
    public static String formatToday(boolean bn) { return format(today(), bn); }

    /** Hijri date in a given Hijri year, day clamped to the month length. */
    public static HijrahDate of(int hijriYear, int month, int day) {
        int m = Math.max(1, Math.min(12, month));
        int d = Math.max(1, Math.min(30, day));
        while (d > 28) {
            try { return HijrahDate.of(hijriYear, m, d); }
            catch (Exception e) { d--; }
        }
        return HijrahDate.of(hijriYear, m, d);
    }
    /** Next occurrence of (month, day) on/after today. */
    public static HijrahDate nextOccurrence(int month, int day) {
        HijrahDate now = today();
        HijrahDate candidate = of(year(now), month, day);
        if (candidate.isBefore(now)) candidate = of(year(now) + 1, month, day);
        return candidate;
    }
    public static long daysUntil(HijrahDate target) {
        return ChronoUnit.DAYS.between(today(), target);
    }
    public static LocalDate toGregorian(HijrahDate d) { return LocalDate.from(d); }
}
