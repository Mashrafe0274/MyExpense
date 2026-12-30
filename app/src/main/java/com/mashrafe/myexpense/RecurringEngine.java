package com.mashrafe.myexpense;

import android.content.Context;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;

/**
 * Turns due Recurring items into real transactions.
 * Call processDue(ctx) on app open, boot and from the daily reminder
 * alarm. Safe to call repeatedly: nextDate is advanced past "now" in
 * the same pass, so a second call creates nothing.
 *
 * Blocked items are never silently dropped:
 * - deleted account / deleted or type-mismatched category / invalid
 *   amount or type: the item is deactivated (nextDate kept) and the
 *   user is notified once, so they can fix or delete it themselves;
 * - foreign-currency account with NO known rate: the item stays due
 *   and active (nothing posted at a fake rate of 1, no periods
 *   skipped) and posts once a rate is fetched/entered.
 * Catch-up is not capped at a lossy limit: up to MAX_PER_ITEM periods
 * post per pass and any remainder stays due for the next pass —
 * periods are never skipped.
 */
public class RecurringEngine {
    private static final long DAY_MS = 24L * 60 * 60 * 1000;
    /** Per item per pass. A daily item abandoned for ~27 years still
     *  finishes in one pass; anything beyond stays due (not skipped)
     *  for the next pass instead of being silently dropped. */
    private static final int MAX_PER_ITEM = 10000;
    /** Plausible date window for a due date (2000-01-01 .. 2100-01-01). */
    private static final long MIN_DATE = 946684800000L;
    private static final long MAX_DATE = 4102444800000L;

    /** Next due date after {@code due}. Monthly (30), quarterly (90)
     *  and yearly (365) advance by calendar months keeping the anchor
     *  day: Jan 31 -> Feb 28 -> Mar 31 (no drift). Other periods are
     *  plain calendar-day counts (DST-safe: wall-clock time is kept,
     *  unlike adding fixed 24h blocks). */
    public static long advance(long due, int periodDays, int anchorDay) {
        int period = Math.max(1, Math.min(3660, periodDays));
        int months = period == 30 ? 1 : period == 90 ? 3 : period == 365 ? 12 : 0;
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(due);
        if (months == 0) {
            c.add(Calendar.DAY_OF_YEAR, period);
            return c.getTimeInMillis();
        }
        int anchor = anchorDay >= 1 && anchorDay <= 31 ? anchorDay
                : c.get(Calendar.DAY_OF_MONTH);
        c.set(Calendar.DAY_OF_MONTH, 1);
        c.add(Calendar.MONTH, months);
        c.set(Calendar.DAY_OF_MONTH,
                Math.min(anchor, c.getActualMaximum(Calendar.DAY_OF_MONTH)));
        return c.getTimeInMillis();
    }

    public static synchronized int processDue(Context ctx) {
        Db db = Db.get(ctx);
        long now = System.currentTimeMillis();
        int[] created = {0};
        List<String> blocked = new ArrayList<>();
        boolean[] rateBlocked = {false};
        try {
            // Atomic: all catch-up txns + nextDate advances + notif
            // commit together or not at all (no duplicates after a
            // crash). Any insert failure throws and rolls back.
            db.inTransaction(() -> {
                for (Db.Recurring r : db.listRecurring()) {
                    // Monthly bills are reminder-only — never auto-post;
                    // the user marks them paid (expense added then).
                    if (r.isBill()) continue;
                    if (r.active == 0 || r.nextDate <= 0 || r.nextDate > now)
                        continue;
                    String why = null;
                    Db.Account acc = db.getAccount(r.accountId);
                    Db.Category cat = r.categoryId > 0
                            ? db.getCategory(r.categoryId) : null;
                    if (acc == null) why = "account";
                    else if (r.categoryId > 0 && cat == null) why = "category";
                    else if (!Db.TYPE_EXPENSE.equals(r.type)
                            && !Db.TYPE_INCOME.equals(r.type)) why = "type";
                    else if (cat != null && !cat.type.equals(r.type))
                        why = "category";
                    else if (!Double.isFinite(r.amount) || r.amount <= 0)
                        why = "amount";
                    else if (r.nextDate < MIN_DATE || r.nextDate > MAX_DATE)
                        why = "date";
                    if (why != null) {
                        // Deactivate, keep nextDate: visible and fixable
                        // in the UI, never a silent skip or a loop.
                        r.active = 0;
                        if (!db.updateRecurring(r))
                            throw new IllegalStateException("update recurring");
                        blocked.add(why);
                        continue;
                    }
                    String cur = acc.currency == null ? "BDT" : acc.currency;
                    double rate = "BDT".equalsIgnoreCase(cur) ? 1.0
                            : CurrencyRates.rateBdt(ctx, cur);
                    // Missing rate, or a fetched rate older than 30 days
                    // (manual rates exempt — the user chose them): stay
                    // due and post nothing at a fake/stale rate. Once a
                    // fresh rate arrives, catch-up posts every period.
                    boolean staleRate = !"BDT".equalsIgnoreCase(cur)
                            && !CurrencyRates.isManual(ctx, cur)
                            && (CurrencyRates.lastUpdated(ctx, cur) <= 0
                                || CurrencyRates.lastUpdated(ctx, cur)
                                        > now + 60000
                                || now - CurrencyRates.lastUpdated(ctx, cur)
                                        > 30L * DAY_MS);
                    if (rate <= 0 || staleRate) {
                        rateBlocked[0] = true;
                        continue;
                    }
                    if (r.anchorDay <= 0) {
                        Calendar c = Calendar.getInstance();
                        c.setTimeInMillis(r.nextDate);
                        r.anchorDay = c.get(Calendar.DAY_OF_MONTH);
                    }
                    long due = r.nextDate;
                    int guard = 0;
                    while (due <= now && guard < MAX_PER_ITEM) {
                        Db.Txn t = new Db.Txn();
                        t.type = r.type;
                        t.amount = r.amount;
                        t.currency = cur;
                        t.rate = rate;
                        t.accountId = r.accountId;
                        t.categoryId = r.categoryId;
                        t.date = due;
                        t.note = r.note;
                        if (db.addTxn(t) <= 0)
                            throw new IllegalStateException("insert txn");
                        created[0]++;
                        long next = advance(due, r.periodDays, r.anchorDay);
                        if (next <= due) // cannot happen; never loop forever
                            throw new IllegalStateException("advance stuck");
                        due = next;
                        guard++;
                    }
                    // If guard hit the cap, due is still <= now and is
                    // stored as-is: the next pass continues catch-up.
                    r.nextDate = due;
                    if (!db.updateRecurring(r))
                        throw new IllegalStateException("update recurring");
                }
                if (created[0] > 0) {
                    boolean bn = Prefs.bn(ctx);
                    db.addNotif(bn ? "🔁 নিয়মিত হিসাব যোগ হয়েছে"
                                    : "🔁 Recurring entries added",
                            bn ? Prefs.num(ctx, created[0])
                                    + "টি নিয়মিত আয়/খরচ নিজে থেকে যোগ হয়েছে।"
                               : created[0] + " recurring entr"
                                    + (created[0] == 1 ? "y was" : "ies were")
                                    + " added automatically.");
                }
                if (!blocked.isEmpty()) {
                    boolean bn = Prefs.bn(ctx);
                    db.addNotif(bn ? "⚠️ নিয়মিত হিসাব বন্ধ হয়েছে"
                                    : "⚠️ Recurring entry paused",
                            bn ? "অ্যাকাউন্ট/ক্যাটাগরি মুছে যাওয়া বা ভুল তথ্যের কারণে "
                                    + Prefs.num(ctx, blocked.size())
                                    + "টি নিয়মিত হিসাব বন্ধ (inactive) করা হয়েছে। ঠিক করে আবার চালু করুন।"
                               : blocked.size()
                                    + " recurring entr"
                                    + (blocked.size() == 1 ? "y was" : "ies were")
                                    + " paused (deleted account/category or invalid data). Fix and re-enable it.");
                }
            });
        } catch (Exception e) {
            // Rolled back: nothing half-posted. Report 0; the items are
            // still due and the next pass retries.
            return 0;
        }
        if (rateBlocked[0]) notifyRateBlockedOncePerDay(ctx, db, now);
        if (created[0] > 0) {
            try { ExpenseWidget.updateAll(ctx); } catch (Exception ignored) {}
        }
        return created[0];
    }

    /** One "rate missing" notification per day at most — processDue
     *  runs on every app open and must not spam the notif list. */
    private static void notifyRateBlockedOncePerDay(Context ctx, Db db, long now) {
        try {
            long day = Db.startOfDay(now);
            if (Prefs.safeLong(ctx, "recurring_rate_blocked_day", 0) == day)
                return;
            Prefs.sp(ctx).edit()
                    .putLong("recurring_rate_blocked_day", day).apply();
            boolean bn = Prefs.bn(ctx);
            db.addNotif(bn ? "⚠️ Currency-র দাম জানা নেই"
                            : "⚠️ Currency rate missing",
                    bn ? "একটি নিয়মিত হিসাবের currency-র BDT দাম জানা না থাকায় সেটি এখনো যোগ হয়নি। Currency screen থেকে দাম আনুন বা নিজে বসান — তারপর নিজে থেকে যোগ হবে।"
                       : "A recurring entry was not posted because its currency's BDT rate is unknown. Fetch or set the rate on the Currency screen and it will post automatically.");
        } catch (Exception ignored) {}
    }

    /** Active recurring items due within the next {@code days} days
     *  (including overdue), soonest first — for bill reminders. */
    public static List<Db.Recurring> upcoming(Context ctx, int days) {
        long span = Math.max(0, Math.min(3660, days)) * DAY_MS;
        long limit = System.currentTimeMillis() + span;
        List<Db.Recurring> out = new ArrayList<>();
        for (Db.Recurring r : Db.get(ctx).listRecurring())
            if (r.active != 0 && r.nextDate > 0 && r.nextDate <= limit)
                out.add(r);
        return out;
    }

    /** Debts with money still owed and a due date within {@code days}. */
    public static List<Db.Debt> debtsDueSoon(Context ctx, int days) {
        long span = Math.max(0, Math.min(3660, days)) * DAY_MS;
        long limit = System.currentTimeMillis() + span;
        List<Db.Debt> out = new ArrayList<>();
        for (Db.Debt d : Db.get(ctx).listDebts())
            if (d.dueDate > 0 && d.dueDate <= limit
                    && Double.isFinite(d.total) && Double.isFinite(d.paid)
                    && d.paid < d.total)
                out.add(d);
        return out;
    }
}
