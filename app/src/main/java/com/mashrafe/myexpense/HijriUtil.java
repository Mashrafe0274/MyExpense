package com.mashrafe.myexpense;

import java.time.LocalDate;
import java.time.ZoneId;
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
    /** Today in an explicit zone (device zone may not be Bangladesh). */
    public static HijrahDate today(ZoneId zone) {
        return zone == null ? today() : HijrahDate.now(zone);
    }
    public static int year(HijrahDate d) {
        return d == null ? 0 : d.get(ChronoField.YEAR);
    }
    public static int month(HijrahDate d) {
        return d == null ? 0 : d.get(ChronoField.MONTH_OF_YEAR);
    }
    public static int day(HijrahDate d) {
        return d == null ? 0 : d.get(ChronoField.DAY_OF_MONTH);
    }
    /** Days in a Hijri month (29 or 30); 0 for an invalid year/month. */
    public static int monthLength(int hijriYear, int month) {
        // Umm al-Qura data covers 1300..1600 AH; outside it
        // HijrahDate.of throws, so treat those years as invalid.
        if (hijriYear < 1300 || hijriYear > 1600
                || month < 1 || month > 12) return 0;
        try {
            return HijrahDate.of(hijriYear, month, 1)
                    .lengthOfMonth();
        } catch (Exception e) { return 0; }
    }
    public static boolean isValid(int hijriYear, int month, int day) {
        int len = monthLength(hijriYear, month);
        return len > 0 && day >= 1 && day <= len;
    }

    public static String format(HijrahDate d, boolean bn) {
        if (d == null) return "";
        String[] months = bn ? MONTHS_BN : MONTHS_EN;
        int m = Math.max(1, Math.min(12, month(d)));
        if (bn) return bnDigits(day(d)) + " " + months[m - 1] + " "
                + bnDigits(year(d)) + " হিজরি";
        return day(d) + " " + months[m - 1] + " " + year(d) + " AH";
    }
    public static String formatToday(boolean bn) { return format(today(), bn); }

    /** Hijri date in a given Hijri year, day clamped to the month length.
     *  Year is clamped into the supported range instead of throwing on
     *  a corrupt stored preference. */
    public static HijrahDate of(int hijriYear, int month, int day) {
        int y = Math.max(1300, Math.min(1600, hijriYear));
        int m = Math.max(1, Math.min(12, month));
        int len = monthLength(y, m);
        int d = Math.max(1, Math.min(len > 0 ? len : 29, day));
        return HijrahDate.of(y, m, d);
    }
    /** Next occurrence of (month, day) on/after today. A day-30 date in
     *  a 29-day month falls on the 29th (last day), never skipping a
     *  whole year. */
    public static HijrahDate nextOccurrence(int month, int day) {
        HijrahDate now = today();
        HijrahDate candidate = of(year(now), month, day);
        if (candidate.isBefore(now)) candidate = of(year(now) + 1, month, day);
        return candidate;
    }
    public static long daysUntil(HijrahDate target) {
        return target == null ? 0 : ChronoUnit.DAYS.between(today(), target);
    }
    public static LocalDate toGregorian(HijrahDate d) {
        return d == null ? null : LocalDate.from(d);
    }
}
