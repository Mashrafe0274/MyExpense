package com.mashrafe.myexpense;

/*
 * My Expense — pure Java, programmatic UI, no dependencies.
 * minSdk 26 / targetSdk 34. Package com.mashrafe.myexpense.
 *
 * Backend (real API, read from the backend files):
 *   Prefs: sp/bn/t, appearance colours, textScale, name/isNameSet,
 *     rateFor/hasRate/setRate, fmtBdt/fmtMoney, lockEnabled, notifBills/Summary.
 *   Db: models with long epoch-millis dates (Txn.date, Recurring.nextDate,
 *     Goal.deadline, Debt.dueDate, Notif.date), Category.color int,
 *     Recurring.active int, Notif.read int, Debt.kind "borrowed"|"lent";
 *     list/add/update/delete per entity, getAccount/getCategory/getTxn,
 *     listTxns/searchTxns (String-day overloads), sumBdt/sumCategoryBdt,
 *     dailyTotals, accountBalance, setBudget/upsertBudget, notif methods,
 *     exportJson/importJson, parseDay/fmtDay/monthKey.
 *   UpdateChecker: same API as My Step Counter + pendingApkUrl,
 *     changelogItems(ctx), downloadAndInstall(ctx, DownloadCallback),
 *     cancelActiveDownload(ctx).
 *   BackupUtil: exportToUri/readUri/importJson/summarize/validateBackupJson,
 *     suggestedBackupName, setAutoBackupFolder/autoBackupFolder/
 *     writeAutoBackup/lastAutoBackup/autoBackupOn/setAutoBackupOn/
 *     autoBackupIntervalDays/isAutoBackupDue/autoBackupNeedsAttention/schedule.
 *   ShareProvider authority com.mashrafe.myexpense.fileprovider,
 *     uriFor/shareFileIntent. ReminderReceiver.scheduleAll(ctx),
 *     RecurringEngine.processDue(ctx), ExpenseWidget.updateAll(ctx).
 *   CurrencyRates (same package): user currencies + live BDT prices.
 *   Logo: R.drawable.ic_logo_bright (approved golden M shield), app-icon /
 *     monogram fallback. Nothing personal is pre-filled anywhere.
 */

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    // ---------- theme ----------
    int BG, CARD, BORDER, TEXT, MUTED, ACCENT, ACCENT2, ONACCENT, RED, AMBER, GOLD, GOLD2, INCOME;
    boolean themeDark = true;
    float cachedDensity = 0, cachedTextScale = 1f;
    Typeface fontNormal = null, fontBold = null;
    String uiCacheKey = "";

    // ---------- navigation ----------
    String screen = "home", param = "";
    final ArrayList<String[]> stack = new ArrayList<>();
    final HashMap<String, Integer> tabScroll = new HashMap<>();
    ScrollView currentSv = null;
    String currentKey = null;
    int pendingScroll = -1;
    boolean pendingAnim = true, animatingNow = false;
    int cardAnimIndex = 0;
    boolean drawerOpen = false;
    View rootView = null, drawerOverlay = null;
    // One persistent host for the whole session; screens swap INSIDE it in a
    // single frame (setContentView per navigation flashes the near-black
    // window background — My Step Counter user bug 2026-12-30).
    FrameLayout contentHost = null;
    View splashOverlay = null;
    final Handler handler = new Handler(Looper.getMainLooper());
    boolean resumed = false, splashDone = false, unlocked = false;
    long stoppedAt = 0;
    boolean wentBackground = false;
    String updateDismissedVersion = ""; // Later: show again next open
    boolean externalIntent = false;
    boolean balanceRevealed = false;
    String pendingBackupPassword = ""; // memory only, never saved
    String pendingBackupSource = ""; // file|drive while folder picker open
    View undoBar = null;
    Runnable undoDismiss = null;
    java.util.function.BooleanSupplier undoRestore = null;
    String undoMessage = "";
    long undoDeadline = 0;
    final java.util.List<Dialog> openDialogs = new ArrayList<>();
    boolean bioPromptShowing = false, bioAutoTried = false;
    HashMap<Long, Double> balanceCache = null;
    final HashMap<String, Double> monthSavingsCache = new HashMap<>();
    Bitmap avatarCacheBmp = null; String avatarCacheUri = "";
    String curTab = "fiat"; // photo picker / share / voice: no re-lock
    boolean pendingQuickAdd = false, pendingOpenUpdate = false, pendingOpenNotifs = false;
    boolean pendingOpenRecurring = false;
    boolean expandPrivacy = false, expandAbout = false;

    // ---------- per-screen state ----------
    String histQuery = "", histFilter = "all", histMonth = "";
    int histShown = 100; // history page size (v3.7 pagination)
    String analysisTab = "month";            // week | month | year
    String budgetMonth = "", calMonth = "", reportMonth = "";
    // Add/Edit transaction draft
    long editTxnId = 0;
    String fType = "expense", fExpr = "", fDate = "", fNote = "", fMember = "";
    String fCurrency = "BDT", fRate = "", fReceipt = "", fCustomCategory = "";
    String fToExpr = ""; boolean fToEdited = false; // transfer destination amount
    long fCategoryId = 0, fAccountId = 0, fToAccountId = 0;
    boolean fLoaded = false;

    SharedPreferences sp() { return Prefs.sp(this); }
    boolean bn() { return Prefs.bn(this); }
    boolean isGold() { return Gold.isGold(this); }
    /** Gold is a free gift from the admin — never sold for money. */
    String goldFreeNotice() {
        return t("🎁 সম্পূর্ণ ফ্রি: Gold Member code-এর জন্য কোনো টাকা লাগবে না। Admin কোনো টাকা নেন না এবং এর পেছনে লাভ বা ব্যবসার কোনো উদ্দেশ্য নেই। কেউ code-এর জন্য টাকা চাইলে দেবেন না।",
                "🎁 Completely free: the Gold Member code costs no money. The admin takes no payment and has no profit or business purpose behind it. If anyone asks for money for a code, do not pay.");
    }
    TextView goldFreeNoticeView(float size) {
        TextView notice = tv(goldFreeNotice(), size, true, ACCENT2);
        notice.setBackground(roundBg(iconBg(), GOLD2, 14));
        notice.setPadding(dp(12), dp(10), dp(12), dp(10));
        return notice;
    }

    /**
     * v4.2: Premium (Gold) vs Normal (Free), clearly organised —
     * the My Gaming App v5.9 style. Used wherever features are
     * described (All Features page, Gold page, benefits/lock
     * dialogs, intro, About, locked-feature cards). A "সহজ কথায়"
     * summary (full size only), a legend saying who is who, then
     * features grouped by category; each row is
     * {feature, normal, premium} with short cells, so the
     * differences are obvious at a glance. "✅" alone means
     * "included, same as the other side", "👑" in the Premium cell
     * means a Premium-only extra (gold-highlighted), "—" means not
     * included. Text always wraps (never single-line/ellipsised)
     * and colours are blended from the current theme, so
     * Dark/Mid/Light (+ any accent) all stay readable.
     */
    String[][][] featureSections() {
        String yes = "✅", no = "—";
        return new String[][][]{
            {{t("👛  খাতা ও হিসাব", "👛  Accounts & Entries")},
             {t("খাতা (Accounts)", "Accounts"),
              t("৫টি পর্যন্ত", "Up to 5"),
              t("👑 সীমাহীন খাতা", "👑 Unlimited accounts")},
             {t("নিজের খাত (Custom Categories)", "Custom categories"),
              t("১০টি পর্যন্ত", "Up to 10"),
              t("👑 সীমাহীন নিজের খাত", "👑 Unlimited custom categories")},
             {t("আয়-খরচ-Transfer", "Income, expense & transfer"),
              t("Calculator keypad, বেতন/ATM/ধার preset",
                "Calculator keypad, salary/ATM/loan presets"), yes},
             {t("ব্যাংক, মোবাইল ব্যাংকিং ও এক্সচেঞ্জ তালিকা",
                "Bank, mobile banking & exchange lists"),
              t("৫৯ ব্যাংক, ১০ মোবাইল ব্যাংকিং, ১০ এক্সচেঞ্জ — logo ও search",
                "59 banks, 10 mobile banking, 10 exchanges — logos & search"), yes},
             {t("পরিবারের সদস্য অনুযায়ী হিসাব", "Family member tracking"), no,
              t("👑 কার জন্য খরচ, আলাদা করে দেখুন",
                "👑 See spending per family member")},
             {t("রসিদের ছবি", "Receipt photo"), no,
              t("👑 হিসাবের সঙ্গে রসিদের ছবি", "👑 Receipt photo with the entry")},
             {t("Voice দিয়ে হিসাব লেখা", "Voice entry"), no,
              t("👑 কথা বললেই পরিমাণ বসে যাবে", "👑 Speak and the amount is filled in")}},
            {{t("💱  মুদ্রা ও লাইভ দাম", "💱  Currencies & Live Prices")},
             {t("Currency ও crypto", "Currencies & crypto"),
              t("BDT, USD, EUR, GBP, INR, USDT, BTC, ETH — লাইভ দামসহ",
                "BDT, USD, EUR, GBP, INR, USDT, BTC, ETH with live prices"),
              t("👑 সব currency ও crypto, লাইভ দামসহ",
                "👑 All currencies & crypto, with live prices")},
             {t("নিজের বানানো currency/crypto", "Custom currencies/crypto"), no,
              t("👑 নিজের মতো বানিয়ে নিন", "👑 Create your own")}},
            {{t("🎯  Budget, বিল ও সঞ্চয়", "🎯  Budget, Bills & Savings")},
             {t("Budget ও দৈনিক খরচের সীমা", "Budget & daily spend limit"),
              t("মোট ও খাত অনুযায়ী, ৮০%/১০০% সতর্কতা",
                "Total & per-category, 80%/100% warnings"), yes},
             {t("মাসিক বিল Reminder ও নিয়মিত বিল",
                "Monthly bill reminders & recurring"),
              t("ভাড়া, বিল, বেতন নিজে থেকে যোগ, মেয়াদ পারের সতর্কতা",
                "Rent, bills & salary auto-added, overdue alerts"), yes},
             {t("সঞ্চয়ের লক্ষ্য, streak ও badge", "Savings goals, streaks & badges"),
              t("মাসিক লক্ষ্য, graph, সেরা মাস, জরুরি তহবিল",
                "Monthly goal, graph, best month, emergency fund"), yes},
             {t("পাওনা-দেনা ও EMI", "Debts, loans & EMI"),
              t("অংশে অংশে শোধ, ফেরতের তারিখ",
                "Partial repayment, due dates"), yes}},
            {{t("🕌  যাকাত, ঈদ ও রমজান", "🕌  Zakat, Eid & Ramadan")},
             {t("যাকাত হিসাব", "Zakat calculator"), no,
              t("👑 নিসাবসহ ২.৫% হিসাব, হিজরি তারিখে Reminder",
                "👑 2.5% with nisab check, Hijri-date reminder")},
             {t("ঈদ ও রমজান বাজেট", "Eid & Ramadan budget"), no,
              t("👑 ঈদ/রমজানের আলাদা বাজেট পরিকল্পনা",
                "👑 Separate Eid/Ramadan budget planning")}},
            {{t("📊  Analysis, History ও রিপোর্ট", "📊  Analysis, History & Reports")},
             {t("সাপ্তাহিক-মাসিক Analysis ও Calendar",
                "Weekly & monthly analysis and calendar"),
              t("Graph, পূর্বাভাস, অস্বাভাবিক খরচের সতর্কতা",
                "Graphs, forecast, unusual-spending alert"), yes},
             {t("বাৎসরিক Analysis আর তুলনা", "Yearly analysis & comparison"), no,
              t("👑 পুরো বছরের graph ও তুলনা",
                "👑 Full-year graphs & comparison")},
             {t("Transaction History, Search ও Undo",
                "Transaction history, search & undo"),
              t("বাংলা/English খোঁজা, মুছলে ৮ সেকেন্ডে ফিরিয়ে আনা",
                "Bangla/English search, restore deletes within 8 seconds"), yes},
             {t("ছবির রিপোর্ট কার্ড", "Image report card"),
              t("সুন্দর কার্ড বানিয়ে শেয়ার", "Make a beautiful card and share"), yes},
             {t("PDF আর Excel/CSV রিপোর্ট", "PDF & Excel/CSV reports"), no,
              t("👑 বিস্তারিত রিপোর্ট শেয়ার", "👑 Share detailed reports")}},
            {{t("👤  Profile ও Verified Badge", "👤  Profile & Verified Badge")},
             {t("Profile ও Member Card", "Profile & member card"),
              t("নাম, ছবি, Member Card (Verified badge ছাড়া)",
                "Name, photo, member card (without Verified badge)"),
              t("👑 Verified ✔ badge + Gold Member পরিচয়",
                "👑 Verified ✔ badge + Gold Member identity")},
             {t("Verified tick-এর রঙ", "Verified tick colour"), no,
              t("👑 নীল, সোনালি, লালসহ ৮টি সুন্দর রঙ",
                "👑 8 beautiful colours incl. blue, gold & red")}},
            {{t("🎨  Theme, Widget ও ভাষা", "🎨  Themes, Widget & Language")},
             {t("Theme ও Accent Color", "Themes & accent colours"),
              t("Dark • Mid • Light • System + অন্য Accent রঙ",
                "Dark • Mid • Light • System + other accent colours"),
              t("👑 বাড়তি: সোনালি theme/icon রঙ",
                "👑 Extra: gold theme/icon accents")},
             {t("Home-screen Widget", "Home-screen widget"),
              t("মূল Widget — মাসের খরচ ও দ্রুত হিসাব যোগ",
                "Basic widget — month spending & quick add"),
              t("👑 সব ধরন (Balance-সহ)", "👑 All types (incl. balance)")},
             {t("ভাষা", "Language"), t("বাংলা ও English", "Bangla & English"), yes}},
            {{t("🔒  নিরাপত্তা, Backup ও App-এর সুবিধা",
                "🔒  Security, Backup & App Benefits")},
             {t("Welcome Splash ও Intro", "Welcome splash & intro"),
              t("Logo, নাম ও Welcome — ৪.৫ সেকেন্ডের progress line, চাপ দিলে skip",
                "Logo, name & Welcome — 4.5s progress line, tap to skip"), yes},
             {t("Password Lock ও Auto-lock", "Password lock & auto-lock"),
              t("ঠিক বেছে নেওয়া সেকেন্ডে Lock",
                "Locks at exactly the chosen seconds"), yes},
             {t("Fingerprint ও গোপন Mode", "Fingerprint & privacy mode"), no,
              t("👑 Fingerprint দিয়ে খোলা, Balance লুকানো",
                "👑 Fingerprint unlock, hide balances")},
             {t("Backup", "Backup"),
              t("Export/Import, Encrypted Backup, File Manager/Google Drive Folder-এ প্রতিদিন রাত ৯টায় Auto Backup — সবার জন্য",
                "Export/import, encrypted backup, daily 9:00 pm auto backup to a File Manager/Google Drive folder — for everyone"), yes},
             {t("Notification, Update ও Help", "Notifications, updates & help"),
              t("বিল-Budget-সারাংশের খবর, অ্যাপের ভেতরেই Update download",
                "Bill, budget & summary alerts, in-app update download"), yes},
             {t("Back বোতাম", "Back button"),
              t("আগের পেজে ফেরে; আগের পেজ না থাকলে Home, অ্যাপ থেকে বের শুধু Home থেকে",
                "Returns to the previous page; Home if none, exit only from Home"), yes},
             {t("তথ্য ও Ads", "Your data & ads"),
              t("সব হিসাব শুধু ফোনেই, কোনো Ads/tracking নেই",
                "Everything stays on your phone, no ads or tracking"), yes}},
            {{t("👑  Membership", "👑  Membership")},
             {t("Code / টাকা লাগবে?", "Code or money needed?"),
              t("কিছুই লাগবে না — সরাসরি ব্যবহার করুন",
                "Nothing — just use the app"),
              t("👑 Code সম্পূর্ণ ফ্রি\nকোনো টাকা নয়, Admin-এর লাভ নেই; Username দিয়ে Email-এ Code",
                "👑 Code completely free\nNo money, no admin profit; code by email with your username")},
             {t("মেয়াদ", "Duration"), no,
              t("Code-এ মেয়াদ থাকে (যেমন ৩ মাস) — শেষ হলে Gold নিজে বন্ধ, হিসাবের তথ্য মুছবে না",
                "Codes have an expiry (e.g. 3 months) — Gold then turns off by itself, your data stays")}},
        };
    }
    /** "সহজ কথায়" summary shown above the full-size comparison. */
    LinearLayout featureSummaryBox() {
        LinearLayout sum = col();
        sum.setBackground(roundBg(BG, BORDER, 16));
        pad(sum, 12, 11, 12, 11);
        sum.addView(tv(t("📌 সহজ কথায়", "📌 In short"), 15, true, TEXT), lpW());
        gap(sum, 6);
        sum.addView(tv(t("🆓 Normal/Free-তে মূল হিসাবের সবই আছে — ৫টি খাতা, ১০টি নিজের খাত, ৮টি currency/crypto লাইভ দামসহ, আয়-খরচ-Transfer, Budget, বিল Reminder, সঞ্চয়ের লক্ষ্য, পাওনা-দেনা আর সাপ্তাহিক-মাসিক Analysis।",
                "🆓 Normal/Free covers everyday tracking — 5 accounts, 10 custom categories, 8 currencies/crypto with live prices, income/expense/transfer, budget, bill reminders, savings goals, debts and weekly-monthly analysis."),
                13, false, MUTED), lpW());
        gap(sum, 6);
        sum.addView(tv(t("👑 Premium/Gold-এ Normal-এর সবকিছুর ওপর বাড়তি — সীমাহীন খাতা ও খাত, সব currency/crypto, Verified badge (৮ রঙের tick), PDF-Excel রিপোর্ট, যাকাত, ঈদ-রমজান বাজেট, পরিবারের হিসাব, রসিদের ছবি, Voice, বাৎসরিক Analysis, গোপন Mode ও Fingerprint, সব Widget আর সোনালি theme।",
                "👑 Premium/Gold adds on top of everything in Normal — unlimited accounts & categories, all currencies/crypto, Verified badge (8 tick colours), PDF-Excel reports, zakat, Eid-Ramadan budget, family tracking, receipt photos, voice, yearly analysis, privacy mode & fingerprint, all widgets and the gold theme."),
                13, false, MUTED), lpW());
        gap(sum, 6);
        sum.addView(tv(t("Gold Code সম্পূর্ণ ফ্রি — কোনো টাকা লাগবে না, Admin-এর কোনো লাভ নেই। নিচে Category অনুযায়ী সব Feature সাজিয়ে দেওয়া হলো।",
                "The Gold code is completely free — no money, admin makes no profit. Every feature is organised by category below."),
                13, true, ACCENT2), lpW());
        return sum;
    }
    TextView compareText(String s, float size, boolean bold, int color,
                         int gravity) {
        TextView v = tv(s, size, bold, color);
        v.setGravity(gravity);
        v.setSingleLine(false);
        v.setEllipsize(null);
        v.setLineSpacing(0, 1.18f);
        return v;
    }
    LinearLayout featureCompareColumns(boolean compact) {
        float headSize = compact ? 13 : 14, secSize = compact ? 13 : 14.5f,
                featSize = compact ? 11.5f : 12.5f, cellSize = compact ? 11 : 12;
        int goldInk = themeDark ? Color.parseColor("#E8C766")
                : Color.parseColor("#8A6D00");
        LinearLayout box = col();
        box.setContentDescription(t(
                "Category অনুযায়ী Feature — প্রতিটি সারিতে সাধারণ Free আর Premium Gold পাশাপাশি",
                "Features by category — Normal Free and Premium Gold side by side in each row"));
        if (!compact) {
            box.addView(featureSummaryBox(), lpW());
            gap(box, 12);
        }
        // Legend header: who is who, and how to read the table.
        LinearLayout legend = row();
        legend.setGravity(Gravity.TOP);
        legend.setBaselineAligned(false);
        LinearLayout freeHead = col();
        freeHead.setGravity(Gravity.CENTER_HORIZONTAL);
        pad(freeHead, 7, 8, 7, 8);
        freeHead.setBackground(roundBg(BG, BORDER, 14));
        freeHead.addView(compareText(t("🆓 Normal / Free", "🆓 Normal / Free"),
                headSize, true, TEXT, Gravity.CENTER), lpW());
        freeHead.addView(compareText(
                t("সবার জন্য — Code ছাড়াই", "For everyone — no code"),
                10.5f, true, MUTED, Gravity.CENTER), lpW());
        legend.addView(freeHead, new LinearLayout.LayoutParams(0, -2, 1f));
        gapH(legend, 8);
        LinearLayout goldHead = col();
        goldHead.setGravity(Gravity.CENTER_HORIZONTAL);
        pad(goldHead, 7, 8, 7, 8);
        goldHead.setBackground(gradBg(Color.parseColor("#2A1E05"),
                Color.parseColor("#120B02"), Color.parseColor("#FFD700"), 14));
        goldHead.addView(compareText(t("👑 Premium / Gold", "👑 Premium / Gold"),
                headSize, true, Color.parseColor("#FFF8E7"), Gravity.CENTER), lpW());
        goldHead.addView(compareText(isGold()
                        ? t("✔ আপনার জন্য চালু", "✔ Active for you")
                        : t("Normal-এর সব + বাড়তি সুবিধা",
                            "All of Normal + extra benefits"),
                10.5f, true, Color.parseColor("#FFD700"), Gravity.CENTER), lpW());
        legend.addView(goldHead, new LinearLayout.LayoutParams(0, -2, 1f));
        box.addView(legend, lpW());
        gap(box, 8);
        TextView how = compareText(t(
                "✅ মানে Feature-টি আছে  •  👑 মানে শুধু Premium-এ বাড়তি সুবিধা  •  — মানে নেই",
                "✅ means the feature is included  •  👑 means an extra Premium-only benefit  •  — means not included"),
                compact ? 11 : 11.5f, true, MUTED, Gravity.CENTER);
        how.setBackground(roundBg(BG, BORDER, 12));
        pad(how, 8, 6, 8, 6);
        box.addView(how, lpW());
        for (String[][] section : featureSections()) {
            gap(box, compact ? 10 : 12);
            LinearLayout cardBox = col();
            cardBox.setBackground(gradBg(
                    blend(ACCENT, CARD, themeDark ? 0.08f : 0.04f),
                    CARD, BORDER, 18));
            cardBox.setElevation(dp(3));
            pad(cardBox, 8, 8, 8, 6);
            // section title band
            TextView sec = compareText(section[0][0], secSize, true, TEXT,
                    Gravity.START);
            sec.setBackground(roundBg(blend(ACCENT, CARD, 0.20f), 0, 12));
            pad(sec, 10, 8, 10, 8);
            cardBox.addView(sec, lpW());
            // column labels
            LinearLayout labels = row();
            labels.setGravity(Gravity.TOP);
            labels.setBaselineAligned(false);
            pad(labels, 8, 7, 8, 2);
            labels.addView(compareText("Feature", 10.5f, true, MUTED,
                    Gravity.START), new LinearLayout.LayoutParams(0, -2, 1.15f));
            gapH(labels, 6);
            labels.addView(compareText(t("🆓 Normal", "🆓 Normal"), 10.5f, true,
                    MUTED, Gravity.CENTER),
                    new LinearLayout.LayoutParams(0, -2, 1f));
            gapH(labels, 6);
            labels.addView(compareText(t("👑 Premium", "👑 Premium"), 10.5f,
                    true, goldInk, Gravity.CENTER),
                    new LinearLayout.LayoutParams(0, -2, 1f));
            cardBox.addView(labels, lpW());
            for (int i = 1; i < section.length; i++) {
                String[] r = section[i];
                View line = new View(this);
                line.setBackgroundColor(BORDER);
                LinearLayout.LayoutParams lineLp =
                        new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
                lineLp.setMargins(dp(8), dp(5), dp(8), 0);
                line.setLayoutParams(lineLp);
                cardBox.addView(line);
                boolean premiumExtra = r[2].contains("👑");
                LinearLayout rowL = row();
                rowL.setGravity(Gravity.TOP);
                rowL.setBaselineAligned(false);
                pad(rowL, 8, 7, 8, 7);
                if (i % 2 == 0)
                    rowL.setBackgroundColor(blend(CARD, BG, 0.45f));
                rowL.addView(compareText(r[0], featSize, true, TEXT,
                        Gravity.START),
                        new LinearLayout.LayoutParams(0, -2, 1.15f));
                gapH(rowL, 6);
                boolean sameNormal = r[1].equals("✅");
                rowL.addView(compareText(r[1],
                        sameNormal ? cellSize + 3 : cellSize, sameNormal,
                        sameNormal ? ACCENT2 : MUTED, Gravity.CENTER),
                        new LinearLayout.LayoutParams(0, -2, 1f));
                gapH(rowL, 6);
                boolean samePremium = r[2].equals("✅");
                TextView prem = compareText(r[2],
                        samePremium ? cellSize + 3 : cellSize,
                        samePremium || premiumExtra,
                        samePremium ? ACCENT2 : premiumExtra ? TEXT : MUTED,
                        Gravity.CENTER);
                if (premiumExtra) {
                    prem.setBackground(roundBg(
                            blend(Color.parseColor("#D4AF37"), CARD,
                                    themeDark ? 0.22f : 0.18f),
                            blend(Color.parseColor("#B8912A"), BORDER, 0.6f),
                            10));
                    pad(prem, 5, 5, 5, 5);
                }
                rowL.addView(prem, new LinearLayout.LayoutParams(0, -2, 1f));
                cardBox.addView(rowL, lpW());
            }
            box.addView(cardBox, lpW());
        }
        return box;
    }
    /** Gate a Gold-only feature. Free users see lock dialog + Gold page. */
    boolean requireGold(String featureBn, String featureEn) {
        if (isGold()) return true;
        LinearLayout box = col(); pad(box, 2, 2, 2, 0);
        TextView msg = tv(t("🔒 ", "🔒 ") + t(featureBn, featureEn)
                + t(" শুধু Verified Gold Member-দের জন্য। Gold পেতে নিজের Username দিয়ে Email-এ অনুরোধ পাঠান — অনুমতি পেলে শুধু আপনার Username-এর জন্য আলাদা code দেওয়া হবে।",
                     " is for Verified Gold Members only. Request by email with your username — if approved you get a code made only for your username."),
                13.5f, false, TEXT);
        msg.setLineSpacing(0, 1.25f);
        box.addView(msg, lpW());
        gap(box, 12);
        box.addView(featureCompareColumns(true), lpW());
        gap(box, 12);
        box.addView(goldFreeNoticeView(12.5f), lpW());
        appDialog(t("👑 Gold Member feature", "👑 Gold Member feature"),
                box,
                t("👑 Gold Member দেখুন", "👑 See Gold Member"),
                () -> go("gold"), t("পরে", "Later"), null, null, null);
        return false;
    }
    String goldLock() { return isGold() ? "" : " 🔒👑"; }
    /** Tapping the Verified seal / Gold badge shows every premium
     *  benefit, with a button through to the Gold Member page. */

    // ---- Verified tick colour (Gold/premium only, saved) ----
    // key, Bangla name, English name, light, mid, dark, tick
    // v3.3: every colour vivid and clearly distinct from the next
    // (bright sky blue, pure gold, hot ruby, vivid green, violet,
    // hot pink, diamond silver, onyx) — no dark/dull stops, so the
    // seal shines on Dark, Mid and Light themes alike.
    static final String[][] VERIFIED_COLORS = {
        {"blue", "নীল", "Sapphire Blue", "#A5E3FF", "#00A3FF", "#0066FF", "#FFFFFF"},
        {"gold", "সোনালি", "Royal Gold", "#FFF7AE", "#FFC400", "#FF8A00", "#4A2600"},
        {"red", "লাল", "Ruby Red", "#FDA4AF", "#F43F5E", "#E11D48", "#FFFFFF"},
        {"emerald", "সবুজ", "Emerald", "#86EFAC", "#00C853", "#00A152", "#FFFFFF"},
        {"purple", "বেগুনি", "Amethyst", "#D8B4FE", "#8B5CF6", "#7C3AED", "#FFFFFF"},
        {"pink", "গোলাপি", "Rose Pink", "#FBCFE8", "#FF4FA3", "#EC4899", "#FFFFFF"},
        {"silver", "হীরা", "Diamond", "#FFFFFF", "#E5E7EB", "#94A3B8", "#1E293B"},
        {"black", "কালো", "Onyx Black", "#9CA3AF", "#1F2937", "#000000", "#FFD94D"},
    };
    String verifiedColorKey() {
        String k = sp().getString("verified_color", "blue");
        for (String[] c : VERIFIED_COLORS) if (c[0].equals(k)) return k;
        return "blue";
    }
    String[] verifiedPalette(String key) {
        for (String[] c : VERIFIED_COLORS) if (c[0].equals(key)) return c;
        return VERIFIED_COLORS[0];
    }
    class SealPreviewView extends View {
        final String key;
        SealPreviewView(String key) { super(MainActivity.this); this.key = key; }
        @Override protected void onMeasure(int w, int h) {
            setMeasuredDimension(dp(46), dp(46));
        }
        @Override protected void onDraw(Canvas c) {
            drawVerifiedSeal(c, getWidth() / 2f, getHeight() / 2f,
                    Math.min(getWidth(), getHeight()) / 2f - dp(3), key);
            if (animOn() && resumed && isShown()) postInvalidateDelayed(140);
        }
    }
    /** Colour picker for the Verified tick/seal. Premium only: free
     *  users see the options locked; Gold users tap to save instantly. */
    void addVerifiedColorPicker(LinearLayout parent) {
        parent.addView(tv(t("✔ Verified tick-এর রঙ 👑", "✔ Verified tick colour 👑"),
                14.5f, true, GOLD2));
        gap(parent, 3);
        parent.addView(tv(isGold()
                ? t("পছন্দের রঙে চাপ দিন — Profile আর Member Card-এ সঙ্গে সঙ্গে বদলে যাবে, save থাকবে।",
                    "Tap a colour — Profile & Member Card change at once and it stays saved.")
                : t("🔒 এই রঙ বদলানো শুধু Gold Member-দের জন্য।",
                    "🔒 Changing this colour is for Gold Members only."),
                12, false, MUTED));
        gap(parent, 8);
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout rowBox = row();
        hsv.addView(rowBox);
        parent.addView(hsv, lpW());
        buildVerifiedColorCells(rowBox);
    }
    void buildVerifiedColorCells(LinearLayout rowBox) {
        rowBox.removeAllViews();
        String sel = verifiedColorKey();
        for (String[] col : VERIFIED_COLORS) {
            LinearLayout cell = col();
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            boolean selected = col[0].equals(sel) && isGold();
            cell.setBackground(roundBg(selected ? BG : android.graphics.Color.TRANSPARENT,
                    selected ? GOLD2 : android.graphics.Color.TRANSPARENT, 16));
            pad(cell, 7, 7, 7, 7);
            cell.addView(new SealPreviewView(col[0]));
            TextView name = tv(t(col[1], col[2]), 11, selected, selected ? GOLD2 : TEXT);
            name.setGravity(Gravity.CENTER);
            cell.addView(name);
            cell.addView(tv(selected ? "✔" : (isGold() ? "" : "🔒"),
                    11, true, GOLD2));
            cell.setContentDescription(t(col[1], col[2]));
            cell.setClickable(true);
            cell.setOnClickListener(v -> {
                if (!requireGold("Verified tick-এর রঙ", "Verified tick colour")) return;
                sp().edit().putString("verified_color", col[0]).apply();
                buildVerifiedColorCells(rowBox);
                toast(t("✔ Verified রঙ: ", "✔ Verified colour: ") + t(col[1], col[2]));
                render();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(6);
            rowBox.addView(cell, lp);
        }
    }
    void goldBenefitsDialog() {
        LinearLayout box = col(); pad(box, 20, 8, 20, 0);
        LinearLayout badgeRow = row();
        badgeRow.setGravity(Gravity.CENTER);
        GoldBadgeView headBadge = new GoldBadgeView("Gold Member", 44);
        headBadge.setClickable(false);
        headBadge.setOnClickListener(null);
        badgeRow.addView(headBadge);
        box.addView(badgeRow, lpW());
        gap(box, 8);
        TextView status = tv(isGold()
                ? t("✔ Verified — আপনার সব premium feature চালু আছে।",
                        "✔ Verified — all your premium features are on.")
                    + (Gold.expiryIso(this).isEmpty() ? ""
                       : t(" মেয়াদ শেষ: ", " Expires: ")
                               + dateShort(Gold.expiryIso(this)))
                : t("Verified ✔ badge আর নিচের সব premium feature Gold Member-দের জন্য।",
                        "The Verified ✔ badge and every premium feature below are for Gold Members."),
                13, true, GOLD2);
        status.setGravity(Gravity.CENTER);
        box.addView(status, lpW());
        gap(box, 10);
        box.addView(goldFreeNoticeView(12.5f), lpW());
        gap(box, 10);
        ScrollView sv = new ScrollView(this);
        LinearLayout list = col();
        sv.addView(list);
        LinearLayout colorCard = col();
        colorCard.setBackground(roundBg(BG, BORDER, 14));
        pad(colorCard, 12, 10, 12, 10);
        addVerifiedColorPicker(colorCard);
        list.addView(colorCard, lpW());
        gap(list, 8);
        box.addView(sv, new LinearLayout.LayoutParams(-1, dp(420)));
        list.addView(featureCompareColumns(false), lpW());
        gap(box, 8);
        box.addView(tv(t("আগের সব হিসাব যেমন আছে তেমনই থাকবে — Gold না হলেও কোনো তথ্য মুছবে না।",
                "All your existing data stays as it is — nothing is deleted without Gold."),
                11.5f, false, MUTED));
        appDialog(t("👑 Gold Member-এর সুবিধা", "👑 Gold Member benefits"),
                box,
                t("👑 Gold Member page", "👑 Gold Member page"),
                () -> go("gold"),
                t("বন্ধ করুন", "Close"), null, null, null);
    }
    String t(String bn, String en) { return bn() ? bn : en; }
    Db db() { return Db.get(this); }
    int dp(float v) {
        if (cachedDensity == 0) cachedDensity = getResources().getDisplayMetrics().density;
        return Math.round(v * cachedDensity);
    }
    float ts(float v) { return v * cachedTextScale; }
    boolean animOn() { return sp().getBoolean("animation_on", true); }
    int dialogStyle() {
        return themeDark ? R.style.DialogPro : R.style.DialogProLight;
    }
    String lockAfterLabel() {
        if (!sp().contains("lock_after_sec"))
            return t("বসানো নেই — Lock হবে না", "Not set — no auto-lock");
        int sec = sp().getInt("lock_after_sec", 60);
        if (sec == 0) return t("সঙ্গে সঙ্গে", "Immediately");
        if (sec < 60) return bnNum(String.valueOf(sec)) + t(" সেকেন্ড", " sec");
        if (sec % 60 == 0) return bnNum(String.valueOf(sec / 60)) + t(" মিনিট", " min");
        return bnNum(String.valueOf(sec / 60)) + t(" মিনিট ", " min ")
                + bnNum(String.valueOf(sec % 60)) + t(" সেকেন্ড", " sec");
    }
    int iconBg() {
        // Accent-tinted icon background so accent changes show everywhere.
        return blend(ACCENT, themeDark ? Color.parseColor("#06231A")
                : Color.WHITE, themeDark ? 0.22f : 0.16f);
    }
    static int blend(int fg, int bg, float fgAmount) {
        float a = Math.max(0f, Math.min(1f, fgAmount));
        return Color.rgb(
                Math.round(Color.red(fg) * a + Color.red(bg) * (1 - a)),
                Math.round(Color.green(fg) * a + Color.green(bg) * (1 - a)),
                Math.round(Color.blue(fg) * a + Color.blue(bg) * (1 - a)));
    }

    void refreshUiCache() {
        String key = Prefs.textScale(this) + "|" + Prefs.font(this);
        if (key.equals(uiCacheKey) && fontNormal != null) return;
        uiCacheKey = key;
        cachedDensity = getResources().getDisplayMetrics().density;
        cachedTextScale = Prefs.textScale(this);
        String fam = Prefs.font(this);
        String family = fam.equals("serif") ? "serif"
                : fam.equals("rounded") ? "sans-serif-rounded" : "sans-serif";
        fontNormal = Typeface.create(family, Typeface.NORMAL);
        fontBold = Typeface.create(family, Typeface.BOLD);
    }

    void applyThemeColors() {
        themeDark = Prefs.isDark(this);
        BG = Prefs.bgColor(this);
        CARD = Prefs.cardColor(this);
        BORDER = Prefs.borderColor(this);
        TEXT = Prefs.textColor(this);
        MUTED = Prefs.mutedColor(this);
        ACCENT = Prefs.accentColor(this);
        ACCENT2 = Prefs.accent2Color(this);
        double lum = (0.299 * Color.red(ACCENT) + 0.587 * Color.green(ACCENT)
                + 0.114 * Color.blue(ACCENT)) / 255.0;
        ONACCENT = lum > 0.62 ? Color.parseColor("#1F1600") : Color.WHITE;
        RED = Prefs.expenseColor(this);
        AMBER = Color.parseColor(themeDark ? "#FBBF24" : "#D97706");
        // v2.5: GOLD/GOLD2 are the app-wide accent slots (legacy names).
        // They must follow the chosen accent everywhere — buttons,
        // icons, borders, charts, highlights — not stay gold.
        GOLD = ACCENT;
        GOLD2 = ACCENT2;
        INCOME = Prefs.incomeColor(this);
        try {
            android.view.Window win = getWindow();
            win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(BG));
            win.setStatusBarColor(BG);
            win.setNavigationBarColor(BG);
            int flags = win.getDecorView().getSystemUiVisibility();
            if (themeDark) flags &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            else flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            win.getDecorView().setSystemUiVisibility(flags);
        } catch (Exception ignored) {}
    }

    void setScreenView(View v) {
        if (contentHost == null) {
            contentHost = new FrameLayout(this);
            contentHost.setBackgroundColor(BG);
            setContentView(contentHost);
        }
        contentHost.setBackgroundColor(BG);
        if (v.getParent() instanceof ViewGroup)
            ((ViewGroup) v.getParent()).removeView(v);
        contentHost.removeAllViews();
        contentHost.addView(v, new FrameLayout.LayoutParams(-1, -1));
        if (splashOverlay != null && splashOverlay != v) {
            View ov = splashOverlay; splashOverlay = null;
            if (ov.getParent() instanceof ViewGroup)
                ((ViewGroup) ov.getParent()).removeView(ov);
            contentHost.addView(ov, new FrameLayout.LayoutParams(-1, -1));
            ov.animate().alpha(0f).translationY(-dp(28)).setDuration(450)
                    .setInterpolator(
                            new android.view.animation.DecelerateInterpolator())
                    .withEndAction(() -> contentHost.removeView(ov)).start();
        }
    }

    // ---------- lifecycle ----------
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        // Predictive/gesture Back (Android 13+): route through the
        // same onBackPressed() history logic instead of exiting.
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    0, () -> onBackPressed());
        }
        refreshUiCache();
        applyThemeColors();
        Intent in = getIntent();
        if (in != null) {
            pendingQuickAdd = in.getBooleanExtra("quick_add", false);
            pendingOpenUpdate = in.getBooleanExtra(UpdateChecker.EXTRA_OPEN_UPDATE, false)
                    || in.getBooleanExtra("open_update", false);
            pendingOpenNotifs = in.getBooleanExtra(
                    ReminderReceiver.EXTRA_OPEN_NOTIFICATIONS, false);
            pendingOpenRecurring = in.getBooleanExtra(
                    ReminderReceiver.EXTRA_OPEN_RECURRING, false);
            String dest0 = in.getStringExtra("open_screen");
            if (dest0 == null) dest0 = in.getStringExtra("screen");
            if ("recurring".equals(dest0)) pendingOpenRecurring = true;
            else if ("notifs".equals(dest0)) pendingOpenNotifs = true;
            else if ("add".equals(dest0)) pendingQuickAdd = true;
            else if ("update".equals(dest0)) pendingOpenUpdate = true;
        }
        showSplash();
    }
    @Override protected void onResume() {
        super.onResume(); resumed = true;
        boolean returning = wentBackground && !externalIntent;
        wentBackground = false;
        // Re-lock after >1 minute in background (not for picker/share/voice).
        // Auto-lock only when lock is ON and a time is set; exactly the
        // seconds chosen (0 = as soon as you return). No time set = never.
        long lockAfterMs = sp().getInt("lock_after_sec", 0) * 1000L;
        // Picker/share/voice gets a short grace only — returning hours
        // later still re-locks (audit fix).
        long threshold = externalIntent ? Math.max(lockAfterMs, 120_000L)
                : lockAfterMs;
        if (splashDone && unlocked && lockOn() && stoppedAt > 0
                && sp().contains("lock_after_sec")
                && System.currentTimeMillis() - stoppedAt >= threshold) {
            unlocked = false;
            // Re-lock ends the session (see returning-clear below):
            // popup shows again after unlock, never above the lock.
            updateDismissedVersion = "";
            showLock("unlock");
        }
        stoppedAt = 0;
        externalIntent = false;
        // Returning from the background counts as opening the app
        // again: a Later/Cancel-dismissed popup may show again, and a
        // release published while the app sat in the background is
        // checked for now (the old code only checked once per
        // process, so it was missed until the app was killed).
        // v4.7 audit fix: clear the session dismissal on return
        // REGARDLESS of lock/intro state. The old code only cleared
        // it when already unlocked, so Later -> background -> auto
        // re-lock -> unlock kept the popup suppressed for the whole
        // process. When locked, enterApp() shows it after unlock;
        // during intro, finishIntro() shows it (explicit
        // notification taps are preserved separately below).
        if (returning && splashDone) updateDismissedVersion = "";
        if (returning && splashDone && unlocked && !introShowing) {
            handler.postDelayed(() -> maybeShowUpdateSheet(false), 350);
            maybeAutoUpdateCheck();
        }
    }
    @Override protected void onPause() { super.onPause(); resumed = false; }
    @Override protected void onStop() {
        super.onStop();
        wentBackground = true;
        if (unlocked) stoppedAt = System.currentTimeMillis();
    }
    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (bioCancel != null) { try { bioCancel.cancel(); } catch (Exception ignored) {} }
        for (Dialog d : new ArrayList<>(openDialogs)) {
            try { d.dismiss(); } catch (Exception ignored) {}
        }
        openDialogs.clear();
        super.onDestroy();
    }
    boolean canShowDialog() {
        return !isFinishing() && !isDestroyed() && splashDone && unlocked
                && !introShowing;
    }
    void dismissOpenDialogs() {
        for (Dialog d : new ArrayList<>(openDialogs)) {
            try { d.dismiss(); } catch (Exception ignored) {}
        }
        openDialogs.clear();
        updateSheetShowing = false;
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        if (splashDone && unlocked) render();
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent == null) return;
        boolean qa = intent.getBooleanExtra("quick_add", false);
        boolean ou = intent.getBooleanExtra(UpdateChecker.EXTRA_OPEN_UPDATE, false)
                || intent.getBooleanExtra("open_update", false);
        boolean on = intent.getBooleanExtra(
                ReminderReceiver.EXTRA_OPEN_NOTIFICATIONS, false);
        boolean orc = intent.getBooleanExtra(
                ReminderReceiver.EXTRA_OPEN_RECURRING, false);
        String dest = intent.getStringExtra("open_screen");
        if (dest == null) dest = intent.getStringExtra("screen");
        // v4.7 audit fix: a notification tap arriving while locked,
        // on the splash, or DURING the first-install intro must be
        // preserved, not acted on/lost. The old code only preserved
        // it while locked; during intro maybeShowUpdateSheet()
        // returned early and the explicit open was forgotten.
        // enterApp()/finishIntro() consume these flags afterwards.
        if (!unlocked || !splashDone || introShowing) {
            pendingQuickAdd |= qa; pendingOpenUpdate |= ou; pendingOpenNotifs |= on;
            pendingOpenRecurring |= orc;
            if ("recurring".equals(dest)) pendingOpenRecurring = true;
            else if ("notifs".equals(dest)) pendingOpenNotifs = true;
            else if ("add".equals(dest)) pendingQuickAdd = true;
            else if ("update".equals(dest)) pendingOpenUpdate = true;
            return;
        }
        if (dest != null && !dest.isEmpty()) go(dest);
        else if (qa) openAdd("expense", 0);
        else if (orc) go("recurring");
        else if (on) go("notifs");
        if (ou) {
            updateDismissedVersion = "";
            handler.postDelayed(() -> maybeShowUpdateSheet(true), 300);
        }
    }
    /**
     * v4.6 back navigation, one rule everywhere: Back goes to the
     * PREVIOUS page; with no previous page it goes Home; the app
     * exits ONLY from Home. Drawer closes first, the first-install
     * intro steps back a page, and the lock/splash screens only
     * background the app (never exit, never skip the lock).
     */
    @Override public void onBackPressed() {
        if (drawerOpen) { hideDrawer(); return; }
        if (introShowing) {
            if (introPage > 0) showIntro(introPage - 1);
            else moveTaskToBack(true);
            return;
        }
        if (!unlocked) { moveTaskToBack(true); return; }
        // Drop stale duplicate entries for the screen we are on.
        while (!stack.isEmpty()) {
            String[] top = stack.get(stack.size() - 1);
            if (top[0].equals(screen) && top[1].equals(param))
                stack.remove(stack.size() - 1);
            else break;
        }
        if (!stack.isEmpty()) {
            String[] prev = stack.remove(stack.size() - 1);
            screen = prev[0]; param = prev[1];
            // Exactly the previous page, even if it is Home: keep
            // whatever history sits below it untouched.
            pendingAnim = true;
            pendingScroll = prev.length > 2 ? parseIntSafe(prev[2], 0) : 0;
            render();
        } else if (!screen.equals("home")) {
            // No previous page: go Home directly WITHOUT pushing,
            // so the next Back from Home exits.
            drawerOpen = false; drawerOverlay = null;
            screen = "home"; param = ""; pendingAnim = true;
            pendingScroll = 0; render();
        } else super.onBackPressed(); // exit only from Home
    }
    int parseIntSafe(String v, int d) { try { return Integer.parseInt(v); } catch (Exception e) { return d; } }
    double parseD(String v) {
        if (v == null) return 0;
        try {
            String bnDigits = "০১২৩৪৫৬৭৮৯";
            StringBuilder sb = new StringBuilder();
            for (char c : v.trim().toCharArray()) {
                int i = bnDigits.indexOf(c);
                sb.append(i >= 0 ? (char) ('0' + i) : c);
            }
            double d = Double.parseDouble(sb.toString().replace(",", "")
                    .replace(" ", ""));
            return Double.isFinite(d) ? d : 0; // "NaN"/"Infinity" typed text must not poison sums
        } catch (Exception e) { return 0; }
    }

    void go(String s) { go(s, ""); }
    void go(String s, String p) {
        if (s == null || s.isEmpty()) s = "home";
        if (p == null) p = "";
        if (screen.equals(s) && param.equals(p)) { render(); return; }
        drawerOpen = false; drawerOverlay = null;
        pushHistory(s, p);
        screen = s; param = p; pendingAnim = true; pendingScroll = 0; render();
    }
    /**
     * Remember the page we are leaving so Back returns to it.
     * Older entries for the destination are dropped first, so the
     * chain never holds duplicates or cycles (A -> B -> A -> B).
     */
    void pushHistory(String dest, String destParam) {
        for (int i = stack.size() - 1; i >= 0; i--) {
            String[] e = stack.get(i);
            if (e[0].equals(dest) && e[1].equals(destParam)) stack.remove(i);
        }
        stack.add(new String[]{screen, param, String.valueOf(curScroll())});
        while (stack.size() > 30) stack.remove(0);
    }
    /**
     * Root pages (bottom tabs, drawer roots, avatar Profile, History
     * and Settings shortcuts, search results) and Home itself:
     * always remember the exact previous page for Back (deduped,
     * capped). Nothing clears the history — Back retraces the
     * pages in reverse and exits only from Home with empty history.
     */
    void goRoot(String s) {
        if (s == null || s.isEmpty()) s = "home";
        drawerOpen = false; drawerOverlay = null;
        tabScroll.put(screen + "|" + param, curScroll());
        if (screen.equals(s) && param.isEmpty()) { render(); return; }
        pushHistory(s, "");
        screen = s; param = ""; pendingAnim = true;
        Integer y = tabScroll.get(s + "|");
        pendingScroll = y != null ? y : 0;
        render();
    }
    /** Redirect after finishing a form: replace ONLY the current
     *  page so Back never returns to the form, but keep the history
     *  below it (dropping older entries for the destination). */
    void goReplace(String s) {
        if (s == null || s.isEmpty()) s = "home";
        drawerOpen = false; drawerOverlay = null;
        for (int i = stack.size() - 1; i >= 0; i--) {
            String[] e = stack.get(i);
            if (e[0].equals(s) && e[1].isEmpty()) stack.remove(i);
        }
        screen = s; param = ""; pendingAnim = true;
        pendingScroll = 0;
        render();
    }
    int curScroll() { return currentSv != null ? currentSv.getScrollY() : 0; }

    // ---------- UI helpers ----------
    GradientDrawable roundBg(int fill, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill); g.setCornerRadius(dp(radius));
        if (stroke != 0) g.setStroke(dp(1.2f), stroke);
        return g;
    }
    /** v1.3 premium emerald+gold design system (mockup-approved). */
    GradientDrawable gradBg(int c1, int c2, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{c1, c2});
        g.setCornerRadius(dp(radius));
        if (stroke != 0) g.setStroke(Math.max(1, dp(1)), stroke);
        return g;
    }
    GradientDrawable cardBg(float radius) {
        // Follow the chosen theme/accent instead of a fixed green.
        return gradBg(blend(ACCENT, CARD, themeDark ? 0.10f : 0.05f),
                CARD, BORDER, radius);
    }
    GradientDrawable goldBg(float radius) {
        // Primary-button gradient in the chosen accent colour.
        return gradBg(blend(ACCENT, Color.WHITE, 0.38f),
                blend(ACCENT, Color.BLACK, 0.78f),
                blend(ACCENT, Color.WHITE, 0.55f), radius);
    }
    TextView tv(String s, float size, boolean bold, int color) {
        TextView v = new TextView(this);
        v.setText(s); v.setTextSize(ts(size)); v.setTextColor(color);
        if (fontNormal == null) refreshUiCache();
        v.setTypeface(bold ? fontBold : fontNormal);
        v.setLineSpacing(0, 1.12f);
        return v;
    }
    LinearLayout col() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL); l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    void pad(View v, int l, int t, int r, int b) { v.setPadding(dp(l), dp(t), dp(r), dp(b)); }
    LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }
    LinearLayout.LayoutParams lpW() { return new LinearLayout.LayoutParams(-1, -2); }
    LinearLayout.LayoutParams lpWeight() { return new LinearLayout.LayoutParams(0, -2, 1f); }
    void gap(LinearLayout parent, int h) { View v = new View(this); v.setLayoutParams(lp(1, dp(h))); parent.addView(v); }
    void gapH(LinearLayout parent, int w) { View v = new View(this); v.setLayoutParams(lp(dp(w), 1)); parent.addView(v); }
    void divider(LinearLayout parent) {
        View v = new View(this); v.setLayoutParams(lp(-1, dp(1)));
        v.setBackgroundColor(BORDER); parent.addView(v);
    }
    LinearLayout card(LinearLayout parent) {
        LinearLayout c = col();
        c.setBackground(cardBg(22));
        c.setElevation(dp(3));
        pad(c, 15, 14, 15, 14);
        LinearLayout.LayoutParams p = lpW(); p.bottomMargin = dp(11);
        parent.addView(c, p);
        if (animOn() && animatingNow && cardAnimIndex < 6) {
            // Slide only — never alpha 0 (invisible cards over the dark
            // background look like a black-screen flash).
            int delay = cardAnimIndex * 18;
            c.setTranslationY(dp(8));
            c.animate().translationY(0f).setStartDelay(delay).setDuration(170).start();
        }
        cardAnimIndex++;
        return c;
    }
    TextView pill(String s) {
        TextView v = tv(s, 11, true, GOLD2);
        v.setBackground(roundBg(iconBg(), GOLD, 999));
        pad(v, 9, 4, 9, 4);
        return v;
    }
    Button btn(String s, boolean primary) {
        Button b = new Button(this);
        b.setText(s); b.setTextSize(ts(15)); if (fontNormal == null) refreshUiCache();
        b.setTypeface(fontBold);
        b.setTextColor(primary ? ONACCENT : TEXT);
        b.setBackground(primary ? goldBg(14) : cardBg(14));
        b.setAllCaps(false);
        pad(b, 14, 8, 14, 8);
        return b;
    }
    View iconBtn(String emoji, int badge, Runnable onClick) {
        FrameLayout f = new FrameLayout(this);
        int box = Math.max(36, Math.round(36 * cachedTextScale));
        f.setLayoutParams(lp(dp(box), dp(box)));
        TextView v = tv(emoji, 15, false, TEXT);
        v.setIncludeFontPadding(false); v.setSingleLine(true);
        v.setGravity(Gravity.CENTER);
        v.setBackground(cardBg(999));
        f.addView(v, new FrameLayout.LayoutParams(-1, -1));
        if (badge > 0) {
            TextView bd = tv(badge > 99 ? "99+" : String.valueOf(badge), 9, true, Color.WHITE);
            bd.setGravity(Gravity.CENTER);
            bd.setBackground(roundBg(Color.parseColor("#EF4444"), 0, 999));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(
                    dp(badge > 9 ? 20 : 16), dp(16), Gravity.TOP | Gravity.END);
            f.addView(bd, p);
        }
        f.setOnClickListener(x -> onClick.run());
        return f;
    }
    EditText input(String hint, String value, boolean numeric) {
        EditText et = new EditText(this);
        et.setText(value == null ? "" : value);
        et.setHint(hint); et.setSingleLine(true);
        et.setTextColor(TEXT); et.setHintTextColor(MUTED); et.setTextSize(ts(15));
        et.setBackground(roundBg(BG, BORDER, 12));
        if (numeric) et.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        et.setPadding(dp(14), dp(11), dp(14), dp(11));
        return et;
    }
    TextView fieldLabel(LinearLayout parent, String label) {
        TextView tv = tv(label, 13, true, MUTED);
        parent.addView(tv);
        gap(parent, 4);
        return tv;
    }

    // ---------- app-style dialogs (v2.9) ----------
    // EVERY dialog/picker in the app uses this: rounded gradient
    // card, gold border, icon header, themed buttons — never a
    // plain system AlertDialog / DatePickerDialog.
    class AppDialog extends Dialog {
        Button positiveButton, negativeButton, neutralButton;
        AppDialog() { super(MainActivity.this, dialogStyle()); }
    }
    class MaxHeightScrollView extends ScrollView {
        final int maxH;
        MaxHeightScrollView(int maxH) { super(MainActivity.this); this.maxH = maxH; }
        @Override protected void onMeasure(int wSpec, int hSpec) {
            int capped = MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST);
            super.onMeasure(wSpec, capped);
        }
    }
    class MaxHeightFrameLayout extends FrameLayout {
        final int maxH;
        MaxHeightFrameLayout(int maxH) { super(MainActivity.this); this.maxH = maxH; }
        @Override protected void onMeasure(int wSpec, int hSpec) {
            int capped = MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST);
            super.onMeasure(wSpec, capped);
        }
    }
    String[] splitLeadingIcon(String text, String fallbackIcon) {
        String tx = text == null ? "" : text.trim();
        int sp = tx.indexOf(' ');
        if (sp > 0 && sp <= 6) {
            String head = tx.substring(0, sp);
            int cp = head.codePointAt(0);
            if (cp >= 0x2190 || cp == 0x2B50 || cp == 0x2764)
                return new String[]{head, tx.substring(sp + 1).trim()};
        }
        return new String[]{fallbackIcon, tx};
    }
    Button dangerBtn(String label) {
        Button b = btn(label, false);
        b.setTextColor(RED);
        // Red-tinted, never the (possibly green) accent tint.
        b.setBackground(roundBg(blend(RED, BG, themeDark ? 0.18f : 0.10f),
                RED, 14));
        return b;
    }
    AppDialog appDialog(String title, View content,
                        String posLabel, Runnable posAction,
                        String negLabel, Runnable negAction,
                        String neuLabel, Runnable neuAction) {
        AppDialog dlg = new AppDialog();
        LinearLayout cardBox = col();
        GradientDrawable bg = themeDark
                ? gradBg(blend(ACCENT, CARD, 0.12f), CARD, GOLD, 26)
                : gradBg(Color.parseColor("#FFFFFF"),
                        Color.parseColor("#FFF6DC"), GOLD, 26);
        bg.setStroke(dp(1.6f), GOLD);
        cardBox.setBackground(bg);
        cardBox.setElevation(dp(10));
        pad(cardBox, 18, 16, 18, 16);
        // header: gold icon circle + title + close
        String[] parts = splitLeadingIcon(title, "✨");
        LinearLayout head = row();
        head.addView(goldCircle(parts[0], 44));
        gapH(head, 11);
        TextView titleTv = tv(parts[1], 17.5f, true, TEXT);
        head.addView(titleTv, lpWeight());
        TextView close = tv("✕", 15, true, MUTED);
        close.setGravity(Gravity.CENTER);
        close.setLayoutParams(lp(dp(34), dp(34)));
        close.setBackground(roundBg(iconBg(), BORDER, 999));
        close.setContentDescription(t("বন্ধ করুন", "Close"));
        close.setOnClickListener(v -> dlg.dismiss());
        head.addView(close);
        cardBox.addView(head, lpW());
        gap(cardBox, 10);
        divider(cardBox);
        gap(cardBox, 12);
        if (content != null) {
            int maxH = (int) (getResources().getDisplayMetrics().heightPixels
                    * 0.62f);
            if (content instanceof ScrollView) {
                // Cap tall form/picker scroll areas inside the card
                // (the inner ScrollView keeps its own scrolling).
                MaxHeightFrameLayout wrap = new MaxHeightFrameLayout(maxH);
                if (content.getParent() instanceof ViewGroup)
                    ((ViewGroup) content.getParent()).removeView(content);
                wrap.addView(content);
                cardBox.addView(wrap, lpW());
            } else {
                MaxHeightScrollView wrap = new MaxHeightScrollView(maxH);
                wrap.addView(content);
                cardBox.addView(wrap, lpW());
            }
        }
        boolean danger = isDangerLabel(posLabel) || isDangerLabel(title);
        if (neuLabel != null && !neuLabel.isEmpty()) {
            gap(cardBox, 12);
            Button neu = isDangerLabel(neuLabel)
                    ? dangerBtn(neuLabel) : btn(neuLabel, false);
            neu.setOnClickListener(v -> {
                dlg.dismiss();
                if (neuAction != null) neuAction.run();
            });
            dlg.neutralButton = neu;
            cardBox.addView(neu, lpW());
        }
        if ((posLabel != null && !posLabel.isEmpty())
                || (negLabel != null && !negLabel.isEmpty())) {
            gap(cardBox, 12);
            LinearLayout btnRow = row();
            if (negLabel != null && !negLabel.isEmpty()) {
                Button neg = btn(negLabel, false);
                neg.setOnClickListener(v -> {
                    dlg.dismiss();
                    if (negAction != null) negAction.run();
                });
                dlg.negativeButton = neg;
                btnRow.addView(neg, lpWeight());
                if (posLabel != null && !posLabel.isEmpty()) gapH(btnRow, 9);
            }
            if (posLabel != null && !posLabel.isEmpty()) {
                Button pos = danger ? dangerBtn(posLabel) : btn(posLabel, true);
                pos.setOnClickListener(v -> {
                    dlg.dismiss();
                    if (posAction != null) posAction.run();
                });
                dlg.positiveButton = pos;
                btnRow.addView(pos, lpWeight());
            }
            cardBox.addView(btnRow, lpW());
        }
        dlg.setContentView(cardBox);
        dlg.setOnDismissListener(d -> openDialogs.remove(dlg));
        android.view.Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                    Color.TRANSPARENT));
            int w = Math.min(dp(560),
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.94f));
            win.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
            win.setGravity(Gravity.CENTER);
            win.setSoftInputMode(android.view.WindowManager.LayoutParams
                    .SOFT_INPUT_ADJUST_RESIZE);
        }
        // Late/above-lock guard: a dialog requested after locking,
        // during intro, or while finishing must not appear (and
        // must not crash with a bad window token). Callers still
        // get a dialog object with its buttons wired.
        if (canShowDialog()) {
            try {
                dlg.show();
                openDialogs.add(dlg);
            } catch (Exception ignored) {}
        }
        return dlg;
    }
    boolean isDangerLabel(String label) {
        if (label == null) return false;
        String l = label.toLowerCase(Locale.US);
        // NOTE: "বন্ধ করুন" means Close, not danger — it must not
        // turn every Close button red.
        return l.contains("delete") || l.contains("deactivate")
                || l.contains("remove") || l.contains("wipe")
                || label.contains("মুছ") || label.contains("সরিয়ে")
                || label.contains("সরান");
    }
    AppDialog messageDialog(String title, String body,
                            String posLabel, Runnable posAction,
                            String negLabel) {
        return messageDialog(title, body, posLabel, posAction, negLabel, null);
    }
    AppDialog messageDialog(String title, String body,
                            String posLabel, Runnable posAction,
                            String negLabel, Runnable negAction) {
        TextView msg = tv(body, 14.5f, false, TEXT);
        msg.setLineSpacing(0, 1.25f);
        return appDialog(title, msg, posLabel, posAction, negLabel, negAction,
                null, null);
    }
    /** Custom radio/checkbox picker row: icon, label, gold radio. */
    LinearLayout pickerChoiceRow(String icon, String label,
                                 boolean selected, boolean checkbox) {
        LinearLayout line = row();
        LinearLayout.LayoutParams lp2 = lpW();
        lp2.topMargin = dp(4); lp2.bottomMargin = dp(4);
        line.setLayoutParams(lp2);
        line.setBackground(roundBg(selected ? iconBg() : BG,
                selected ? GOLD : BORDER, 15));
        pad(line, 10, 9, 12, 9);
        line.addView(goldCircle(icon, 40));
        gapH(line, 11);
        TextView lb = tv(label, 14.5f, selected, TEXT);
        line.addView(lb, lpWeight());
        TextView radio = tv(selected ? "✓" : "", 14, true,
                selected ? ONACCENT : MUTED);
        radio.setGravity(Gravity.CENTER);
        radio.setIncludeFontPadding(false);
        radio.setLayoutParams(lp(dp(27), dp(27)));
        radio.setBackground(roundBg(selected ? ACCENT : BG, GOLD,
                checkbox ? 8 : 999));
        line.addView(radio);
        return line;
    }
    void toast(String s) { if (!isFinishing() && !isDestroyed()) Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
    void toastLong(String s) { if (!isFinishing() && !isDestroyed()) Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    /** Undo bar after a delete (v2.5): 8 seconds to bring it back. */
    void showUndo(String message, java.util.function.BooleanSupplier restore) {
        dismissUndo();
        undoMessage = message;
        undoRestore = restore;
        undoDeadline = System.currentTimeMillis() + 8000;
        if (contentHost == null || !unlocked) { toast(message); return; }
        attachUndoBar();
    }
    /** (Re-)attach the undo bar; render() swaps the whole screen, so
     *  the bar is re-added there until its deadline instead of
     *  vanishing on the first navigation/re-render. */
    void attachUndoBar() {
        if (undoRestore == null || contentHost == null || !unlocked
                || System.currentTimeMillis() > undoDeadline) return;
        if (undoBar != null && undoBar.getParent() == contentHost) return;
        String message = undoMessage;
        java.util.function.BooleanSupplier restore = undoRestore;
        LinearLayout bar = row();
        bar.setBackground(roundBg(Color.parseColor(themeDark ? "#1F2937" : "#111827"),
                GOLD, 16));
        pad(bar, 14, 10, 8, 10);
        bar.setElevation(dp(8));
        TextView msg = tv(message, 13, true, Color.WHITE);
        bar.addView(msg, lpWeight());
        Button undo = btn(t("↩ ফিরিয়ে আনুন", "↩ Undo"), true);
        undo.setOnClickListener(v -> {
            dismissUndo();
            boolean ok = restore.getAsBoolean();
            toast(ok ? t("✅ ফিরিয়ে আনা হয়েছে।", "✅ Restored.")
                    : t("ফিরিয়ে আনা যায়নি।", "Could not restore."));
            render();
        });
        bar.addView(undo);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2);
        lp.gravity = Gravity.BOTTOM;
        lp.leftMargin = dp(12); lp.rightMargin = dp(12);
        lp.bottomMargin = dp(86);
        undoBar = bar;
        contentHost.addView(bar, lp);
        if (undoDismiss != null) handler.removeCallbacks(undoDismiss);
        undoDismiss = this::dismissUndo;
        handler.postDelayed(undoDismiss,
                Math.max(0, undoDeadline - System.currentTimeMillis()));
    }
    void detachUndoBar() {
        if (undoBar != null && undoBar.getParent() instanceof ViewGroup)
            ((ViewGroup) undoBar.getParent()).removeView(undoBar);
        undoBar = null;
    }
    void dismissUndo() {
        if (undoDismiss != null) handler.removeCallbacks(undoDismiss);
        undoDismiss = null;
        detachUndoBar();
        undoRestore = null; undoMessage = ""; undoDeadline = 0;
    }
    void infoDialog(String title, String body) {
        messageDialog(title, body, t("ঠিক আছে", "OK"), null, null);
    }
    void confirmDialog(String title, String body, Runnable yes) {
        confirmDialog(title, body, yes, null);
    }
    /** Cancel runs {@code onCancel} — used to reopen the edit dialog
     *  the delete was started from, instead of losing the form. */
    void confirmDialog(String title, String body, Runnable yes,
                       Runnable onCancel) {
        messageDialog(title, body, t("হ্যাঁ, করুন", "Yes"), yes,
                t("বাতিল", "Cancel"), onCancel);
    }
    interface InputCb { void done(String v); }
    /** Return an error message to keep the dialog open (typed text
     *  preserved), or null when the value was accepted. */
    interface ValidInputCb { String done(String v); }
    void inputDialog(String title, String initial, boolean numeric, InputCb cb) {
        inputDialogChecked(title, initial, numeric, v -> { cb.done(v); return null; });
    }
    void inputDialogChecked(String title, String initial, boolean numeric,
                            ValidInputCb cb) {
        LinearLayout box = col();
        // Hint must not repeat the dialog title above it.
        EditText et = input(t("এখানে লিখুন", "Type here"), initial, numeric);
        box.addView(et, lpW());
        TextView err = tv("", 12.5f, true, RED);
        err.setVisibility(View.GONE);
        gap(box, 8);
        box.addView(err, lpW());
        AppDialog dlg = appDialog(title, box,
                t("Save করুন", "Save"), null,
                t("বাতিল", "Cancel"), null, null, null);
        dlg.positiveButton.setOnClickListener(v -> {
            String error = cb.done(et.getText().toString().trim());
            if (error != null) {
                err.setText("⚠️ " + error);
                err.setVisibility(View.VISIBLE);
                et.setError(error);
                et.requestFocus();
                return; // dialog stays open, typed value kept
            }
            dlg.dismiss();
        });
    }
    /** Form dialog: Save runs {@code save}; a non-null return is an
     *  error shown while the dialog (and all typed values) stays. */
    void wireSaveButton(AppDialog dlg,
                java.util.function.Supplier<String> save) {
        dlg.positiveButton.setOnClickListener(v -> {
            String error = save.get();
            if (error != null) { toastLong(error); return; }
            dlg.dismiss();
        });
    }
    interface PickCb { void picked(int idx); }
    void showPicker(String title, String[] items, int selected, PickCb cb) {
        LinearLayout list = col();
        ScrollView sv = new ScrollView(this);
        sv.setScrollbarFadingEnabled(false);
        sv.addView(list);
        int listH = Math.min(dp(460),
                Math.max(dp(120), items.length * dp(68)));
        sv.setLayoutParams(new LinearLayout.LayoutParams(-1, listH));
        AppDialog dlg = appDialog(title, sv, null, null,
                t("বাতিল", "Cancel"), null, null, null);
        for (int i = 0; i < items.length; i++) {
            String[] parts = splitLeadingIcon(items[i], "✨");
            LinearLayout line = pickerChoiceRow(parts[0], parts[1],
                    i == selected, false);
            final int idx = i;
            line.setOnClickListener(v -> { dlg.dismiss(); cb.picked(idx); });
            list.addView(line);
        }
        if (selected > 2)
            sv.post(() -> sv.scrollTo(0, (selected - 2) * dp(68)));
    }
    /** Action menu (long-press etc.): icon rows with chevron. */
    void menuDialog(String title, String[] items, PickCb cb) {
        LinearLayout list = col();
        AppDialog dlg = appDialog(title, list, null, null,
                t("বাতিল", "Cancel"), null, null, null);
        for (int i = 0; i < items.length; i++) {
            String[] parts = splitLeadingIcon(items[i], "✨");
            LinearLayout line = pickerAccountRow(goldCircle(parts[0], 42),
                    parts[1], "", "›",
                    isDangerLabel(items[i]) ? RED : 0);
            final int idx = i;
            line.setOnClickListener(v -> { dlg.dismiss(); cb.picked(idx); });
            list.addView(line);
        }
    }
    /** Settings-style row: icon, title, subtitle, value, chevron. */
    void settingRow(LinearLayout parent, String icon, String title, String sub,
                    String value, Runnable onClick) {
        LinearLayout line = row();
        LinearLayout.LayoutParams p = lpW(); p.topMargin = dp(7); p.bottomMargin = dp(7);
        line.setLayoutParams(p);
        TextView ic = goldCircle(icon, 44);
        line.addView(ic);
        gapH(line, 11);
        LinearLayout mid = col();
        mid.addView(tv(title, 14.5f, true, TEXT));
        if (sub != null && !sub.isEmpty()) mid.addView(tv(sub, 11.5f, false, MUTED));
        line.addView(mid, lpWeight());
        if (value != null && !value.isEmpty()) {
            TextView v = tv(value, 12.5f, true, GOLD2); v.setGravity(Gravity.END);
            line.addView(v);
            gapH(line, 4);
        }
        line.addView(tv("›", 20, true, GOLD2));
        if (onClick != null) line.setOnClickListener(v -> onClick.run());
        parent.addView(line);
    }
    TextView toggleRow(LinearLayout parent, String icon, String title, String sub,
                   boolean on, Runnable onClick) {
        LinearLayout line = row();
        LinearLayout.LayoutParams p = lpW(); p.topMargin = dp(7); p.bottomMargin = dp(7);
        line.setLayoutParams(p);
        TextView ic = goldCircle(icon, 44);
        line.addView(ic);
        gapH(line, 11);
        LinearLayout mid = col();
        mid.addView(tv(title, 14.5f, true, TEXT));
        if (sub != null && !sub.isEmpty()) mid.addView(tv(sub, 11.5f, false, MUTED));
        line.addView(mid, lpWeight());
        TextView sw = tv(on ? "● ON" : "○ OFF", 12.5f, true, on ? INCOME : MUTED);
        sw.setBackground(roundBg(on ? iconBg() : BG, on ? GOLD : BORDER, 999));
        pad(sw, 10, 5, 10, 5);
        line.addView(sw);
        line.setOnClickListener(v -> onClick.run());
        parent.addView(line);
        return sw;
    }
    void refreshToggle(TextView sw, boolean on) {
        if (sw == null) return;
        sw.setText(on ? "● ON" : "○ OFF");
        sw.setTextColor(on ? INCOME : MUTED);
        sw.setBackground(roundBg(on ? iconBg() : BG, on ? GOLD : BORDER, 999));
    }
    void emptyState(LinearLayout parent, String icon, String title, String sub,
                    String btnLabel, Runnable onClick) {
        LinearLayout c = card(parent);
        TextView ic = tv(icon, 34, false, TEXT); ic.setGravity(Gravity.CENTER);
        c.addView(ic);
        gap(c, 6);
        TextView ti = tv(title, 16, true, TEXT); ti.setGravity(Gravity.CENTER);
        c.addView(ti);
        gap(c, 4);
        TextView su = tv(sub, 12.5f, false, MUTED); su.setGravity(Gravity.CENTER);
        c.addView(su);
        if (btnLabel != null && onClick != null) {
            gap(c, 12);
            Button b = btn(btnLabel, true);
            b.setOnClickListener(v -> onClick.run());
            c.addView(b, lpW());
        }
    }
    /** Horizontal progress bar with warning colour at 80% / 100%. */
    void progressBar(LinearLayout parent, double frac) {
        FrameLayout track = new FrameLayout(this);
        LinearLayout.LayoutParams p = lpW(); p.height = dp(9);
        track.setLayoutParams(p);
        track.setBackground(roundBg(themeDark ? Color.parseColor("#123524")
                : Color.parseColor("#EFE3C2"), 0, 999));
        View fill = new View(this);
        fill.setBackground(frac >= 1.0 ? roundBg(RED, 0, 999)
                : frac >= 0.8 ? roundBg(AMBER, 0, 999) : goldBg(999));
        track.addView(fill, new FrameLayout.LayoutParams(0, -1));
        final double f = Math.max(0, Math.min(1, frac));
        track.post(() -> {
            ViewGroup.LayoutParams fp = fill.getLayoutParams();
            fp.width = f <= 0 ? 0 : Math.max(dp(9), (int) (track.getWidth() * f));
            fill.setLayoutParams(fp);
        });
        parent.addView(track);
    }
    void sourceLine(LinearLayout parent, String text) {
        gap(parent, 10);
        divider(parent);
        gap(parent, 7);
        LinearLayout r = row(); r.setGravity(Gravity.TOP);
        r.addView(tv("📚 ", 12, false, MUTED));
        r.addView(tv("Source: ", 11.5f, true, ACCENT2));
        TextView body = tv(text, 11.5f, false, MUTED);
        body.setTypeface(Typeface.create(fontNormal, Typeface.ITALIC));
        r.addView(body, lpWeight());
        parent.addView(r);
    }

    // ---------- formatting / dates ----------
    String bnNum(String s) {
        if (!bn() || sp().getBoolean("digits_en", false)) return s;
        String digits = "০১২৩৪৫৬৭৮৯";
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) sb.append(c >= '0' && c <= '9' ? digits.charAt(c - '0') : c);
        return sb.toString();
    }
    /** Changelog serial: always Bangla numerals (১, ২, ৩, …). */
    static String bnSerial(int n) {
        String digits = "০১২৩৪৫৬৭৮৯";
        String s = String.valueOf(n);
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray())
            sb.append(c >= '0' && c <= '9' ? digits.charAt(c - '0') : c);
        return sb.toString();
    }
    String num(double v) {
        String s;
        if (v == Math.floor(v) && Math.abs(v) < 1e15) s = String.format(Locale.US, "%,.0f", v);
        else s = String.format(Locale.US, "%,.2f", v);
        return bnNum(s);
    }
    /** Privacy mode is Gold: a stored ON from a Gold period must not
     *  keep working after deactivation. */
    boolean privacyOn() { return isGold() && sp().getBoolean("privacy_mode", false); }
    /** v2.3 eye toggle: balances hidden by the 👁️/🙈 icon beside any
     *  balance (remembered in balance_hidden, synced everywhere) or by
     *  Gold Privacy Mode until revealed. One state for the whole app. */
    boolean balancesHidden() {
        return sp().getBoolean("balance_hidden", false)
                || (privacyOn() && !balanceRevealed);
    }
    void toggleBalances() {
        if (balancesHidden()) {
            sp().edit().putBoolean("balance_hidden", false).apply();
            balanceRevealed = true;
        } else {
            sp().edit().putBoolean("balance_hidden", true).apply();
            balanceRevealed = false;
        }
        render();
    }
    /** Small simple line-eye (not emoji): 36dp easy tap target, ~18dp icon.
     *  This eye is the ONLY tap target that hides/shows balances. */
    View eyeBtn() { return eyeBtn(GOLD2); }
    View eyeBtn(final int eyeColor) {
        View e = new View(this) {
            @Override protected void onDraw(Canvas c) {
                super.onDraw(c);
                float cx = getWidth() / 2f, cy = getHeight() / 2f;
                float w = dp(18), h = dp(11);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dp(1.6f));
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(eyeColor);
                android.graphics.Path eye = new android.graphics.Path();
                eye.moveTo(cx - w / 2, cy);
                eye.quadTo(cx, cy - h, cx + w / 2, cy);
                eye.quadTo(cx, cy + h, cx - w / 2, cy);
                c.drawPath(eye, p);
                p.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy, dp(2.6f), p);
                if (balancesHidden()) {
                    p.setStyle(Paint.Style.STROKE);
                    c.drawLine(cx - w / 2, cy + h * 0.75f,
                            cx + w / 2, cy - h * 0.75f, p);
                }
            }
        };
        e.setLayoutParams(lp(dp(36), dp(36)));
        e.setContentDescription(balancesHidden()
                ? t("Balance দেখান", "Show balance")
                : t("Balance লুকান", "Hide balance"));
        e.setOnClickListener(v -> toggleBalances());
        return e;
    }
    /** Balance amount with an optional eye. Tapping the amount does
     *  nothing; only the eye hides/shows balances (user correction
     *  2026-12-30, reference-style total-value card). */
    LinearLayout balanceRow(String amount, float size, int color, boolean withEye) {
        LinearLayout r = row();
        r.addView(tv(amount, size, true, color));
        if (withEye) {
            gapH(r, 6); r.addView(eyeBtn());
        }
        return r;
    }
    String money(double v) {
        if (balancesHidden()) return "৳••••";
        return Prefs.fmtBdt(this, v);
    }
    /** v1.9 Main Currency: a BDT total shown in the chosen main
     *  currency (converted at the live/cached rate). BDT main = money().
     *  Falls back to BDT when that currency has no rate yet. */
    String moneyMain(double bdt) {
        String main = Prefs.currency(this);
        if ("BDT".equals(main)) return money(bdt);
        if (balancesHidden()) return "•••• " + main;
        double r = rateFor(main);
        // No silent fallback: mark that BDT is shown because the
        // chosen currency has no price yet (never pretend 1:1).
        if (r <= 0) return "⚠️" + money(bdt);
        return moneyCur(bdt / r, main);
    }
    String moneySigned(double v, String type) {
        if (balancesHidden())
            return ("income".equals(type) ? "+" : "expense".equals(type) ? "-" : "") + "৳••••";
        if ("income".equals(type)) return "+৳" + num(Math.abs(v));
        if ("expense".equals(type)) return "-৳" + num(Math.abs(v));
        return "৳" + num(Math.abs(v));
    }
    String curSymbol(String cur) {
        if ("USD".equals(cur)) return "$";
        if ("USDT".equals(cur)) return "₮";
        return "৳";
    }
    /** Amount in its own currency/crypto, up to 8 decimals (BTC 0.00125
     *  must not collapse to 0.00). Privacy mode masks it too. */
    String moneyCur(double v, String cur) {
        if (cur == null || "BDT".equals(cur)) return money(v);
        if (balancesHidden())
            return "•••• " + cur;
        java.text.DecimalFormat df = new java.text.DecimalFormat("#,##0.########",
                new java.text.DecimalFormatSymbols(Locale.US));
        String amt = bnNum(df.format(Math.abs(v)));
        String sign = v < 0 ? "-" : "";
        if ("USDT".equals(cur)) return sign + "₮" + amt + " USDT";
        String sym = Prefs.currencySymbol(cur);
        return sign + (sym.endsWith(" ") ? amt + " " + cur : sym + amt + " " + cur);
    }
    /** "(≈ ৳X)" BDT equivalent at the live/cached rate, "" for BDT,
     *  null when no rate yet. */
    String bdtBracket(double v, String cur) {
        if (cur == null || "BDT".equals(cur)) return "";
        double r = rateFor(cur);
        if (r <= 0) return null;
        return "(≈ " + money(v * r) + ")";
    }
    String today() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }
    String monthOf(String date) { return date != null && date.length() >= 7 ? date.substring(0, 7) : ""; }
    int monthStartDay() { int d = sp().getInt("month_start_day", 1); return d < 1 ? 1 : Math.min(d, 28); }
    /** Week start day (Calendar constant 1=Sunday..7=Saturday),
     *  chosen in Settings beside month start date. Default Sunday
     *  (the previous behaviour); Bangladesh users often pick Saturday. */
    int weekStartDay() {
        int d = sp().getInt("week_start_day", Calendar.SUNDAY);
        return d < 1 || d > 7 ? Calendar.SUNDAY : d;
    }
    /** Weekly holidays: multiple days selectable (Calendar 1=Sun..7=Sat).
     *  Default Friday+Saturday (Bangladesh weekend). Stored as CSV. */
    java.util.Set<Integer> weeklyHolidays() {
        java.util.Set<Integer> out = new java.util.HashSet<>();
        String raw = sp().getString("weekly_holidays", "6,7");
        if (raw != null) for (String part : raw.split(",")) {
            int d = parseIntSafe(part.trim(), 0);
            if (d >= 1 && d <= 7) out.add(d);
        }
        return out;
    }
    boolean isHoliday(String iso) {
        return weeklyHolidays().contains(calOf(iso).get(Calendar.DAY_OF_WEEK));
    }
    String weeklyHolidaysLabel() {
        java.util.Set<Integer> days = weeklyHolidays();
        if (days.isEmpty()) return t("নেই", "None");
        StringBuilder sb = new StringBuilder();
        for (int d = 1; d <= 7; d++) if (days.contains(d)) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(weekDayName(d, false));
        }
        return sb.toString();
    }
    void pickWeeklyHolidays() {
        String[] days = new String[7];
        boolean[] checked = new boolean[7];
        java.util.Set<Integer> current = weeklyHolidays();
        for (int i = 0; i < 7; i++) {
            days[i] = weekDayName(i + 1, true);
            checked[i] = current.contains(i + 1);
        }
        LinearLayout list = col();
        AppDialog dlg = appDialog(
                t("🏖️ সাপ্তাহিক ছুটি — যেকোনো কয়েকদিন বেছে নিন",
                        "🏖️ Weekly holidays — pick any days"),
                list,
                t("Save করুন", "Save"), () -> {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < 7; i++) if (checked[i]) {
                        if (sb.length() > 0) sb.append(",");
                        sb.append(i + 1);
                    }
                    sp().edit().putString("weekly_holidays", sb.toString()).apply();
                    render();
                },
                t("বাতিল", "Cancel"), null, null, null);
        Runnable[] build = {null};
        build[0] = () -> {
            list.removeAllViews();
            for (int i = 0; i < 7; i++) {
                LinearLayout line = pickerChoiceRow("🏖️", days[i],
                        checked[i], true);
                final int idx = i;
                line.setOnClickListener(v -> {
                    checked[idx] = !checked[idx];
                    build[0].run();
                });
                list.addView(line);
            }
        };
        build[0].run();
    }
    String weekDayName(int dow, boolean full) {
        String[] bnF = {"রবিবার", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার"};
        String[] bnS = {"রবি", "সোম", "মঙ্গল", "বুধ", "বৃহঃ", "শুক্র", "শনি"};
        String[] enF = {"Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"};
        String[] enS = {"Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"};
        int i = Math.max(0, Math.min(6, dow - 1));
        return bn() ? (full ? bnF[i] : bnS[i]) : (full ? enF[i] : enS[i]);
    }
    /** First date of the week containing iso, per weekStartDay(). */
    String weekStartDate(String iso) {
        int dow = calOf(iso).get(Calendar.DAY_OF_WEEK);
        int offset = (dow - weekStartDay() + 7) % 7;
        return addDays(iso, -offset);
    }
    String thisMonth() {
        // With a salary-day month start (e.g. 25th), days before that day
        // still belong to the previous month's period.
        String m = monthOf(today());
        return dayOfMonth(today()) < monthStartDay() ? shiftMonth(m, -1) : m;
    }
    String monthStart(String month) {
        return month + "-" + String.format(Locale.US, "%02d", monthStartDay());
    }
    String monthEnd(String month) {
        if (monthStartDay() == 1) {
            Calendar c = calOf(month + "-01");
            c.set(Calendar.DAY_OF_MONTH, c.getActualMaximum(Calendar.DAY_OF_MONTH));
            return fmtDate(c);
        }
        return addDays(monthStart(shiftMonth(month, 1)), -1);
    }
    boolean isValidIsoDate(String iso) {
        if (iso == null || !iso.matches("\\d{4}-\\d{2}-\\d{2}")) return false;
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            f.setLenient(false); // 2026-02-31 is invalid, not 3 Mar
            Date d = f.parse(iso);
            return d != null && iso.equals(f.format(d));
        } catch (Exception e) { return false; }
    }
    Calendar calOf(String iso) {
        Calendar c = Calendar.getInstance();
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            f.setLenient(false);
            Date d = f.parse(iso);
            if (d != null) c.setTime(d);
        } catch (Exception ignored) {}
        return c;
    }
    String fmtDate(Calendar c) {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.getTime());
    }
    String shiftMonthDate(String isoDate, int months) {
        Calendar c = calOf(isoDate);
        c.add(Calendar.MONTH, months);
        return fmtDate(c);
    }
    String addDays(String iso, int days) {
        Calendar c = calOf(iso); c.add(Calendar.DAY_OF_MONTH, days); return fmtDate(c);
    }
    String shiftMonth(String month, int delta) {
        Calendar c = calOf(month + "-01"); c.add(Calendar.MONTH, delta);
        return new SimpleDateFormat("yyyy-MM", Locale.US).format(c.getTime());
    }
    int daysInMonth(String month) { return calOf(month + "-01").getActualMaximum(Calendar.DAY_OF_MONTH); }
    int dayOfMonth(String iso) { return calOf(iso).get(Calendar.DAY_OF_MONTH); }
    long daysBetween(String from, String to) {
        // Calendar-field difference (DST days are 23/25h, not 24h).
        Calendar a = calOf(from), b = calOf(to);
        long da = java.time.LocalDate.of(a.get(Calendar.YEAR),
                a.get(Calendar.MONTH) + 1, a.get(Calendar.DAY_OF_MONTH))
                .toEpochDay();
        long db = java.time.LocalDate.of(b.get(Calendar.YEAR),
                b.get(Calendar.MONTH) + 1, b.get(Calendar.DAY_OF_MONTH))
                .toEpochDay();
        return db - da;
    }
    String dateLabel(String iso) {
        if (!isValidIsoDate(iso)) return iso == null ? "" : iso;
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso);
            if (d == null) return iso;
            if (bn()) {
                String[] wd = {"রবিবার", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার"};
                String[] mo = {"জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন", "জুলাই",
                        "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"};
                Calendar c = Calendar.getInstance(); c.setTime(d);
                return wd[c.get(Calendar.DAY_OF_WEEK) - 1] + ", "
                        + bnNum(String.valueOf(c.get(Calendar.DAY_OF_MONTH))) + " "
                        + mo[c.get(Calendar.MONTH)] + " " + bnNum(String.valueOf(c.get(Calendar.YEAR)));
            }
            return new SimpleDateFormat("EEEE, d MMMM yyyy", Locale.ENGLISH).format(d);
        } catch (Exception e) { return iso; }
    }
    String dateShort(String iso) {
        if (iso == null || iso.isEmpty()) return "—";
        if (!isValidIsoDate(iso)) return iso;
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso);
            if (d == null) return iso;
            if (bn() && !sp().getBoolean("date_en", false)) {
                String[] mo = {"জানু", "ফেব্রু", "মার্চ", "এপ্রিল", "মে", "জুন", "জুলাই",
                        "আগস্ট", "সেপ্টে", "অক্টো", "নভে", "ডিসে"};
                Calendar c = Calendar.getInstance(); c.setTime(d);
                return bnNum(String.valueOf(c.get(Calendar.DAY_OF_MONTH))) + " "
                        + mo[c.get(Calendar.MONTH)] + " " + bnNum(String.valueOf(c.get(Calendar.YEAR)));
            }
            return new SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).format(d);
        } catch (Exception e) { return iso; }
    }
    String monthLabel(String month) {
        if (month == null || !month.matches("\\d{4}-(0[1-9]|1[0-2])"))
            return month == null ? "" : month;
        try {
            Date d = new SimpleDateFormat("yyyy-MM", Locale.US).parse(month);
            if (d == null) return month;
            if (bn()) {
                String[] mo = {"জানুয়ারি", "ফেব্রুয়ারি", "মার্চ", "এপ্রিল", "মে", "জুন", "জুলাই",
                        "আগস্ট", "সেপ্টেম্বর", "অক্টোবর", "নভেম্বর", "ডিসেম্বর"};
                Calendar c = Calendar.getInstance(); c.setTime(d);
                return mo[c.get(Calendar.MONTH)] + " " + bnNum(String.valueOf(c.get(Calendar.YEAR)));
            }
            return new SimpleDateFormat("MMMM yyyy", Locale.ENGLISH).format(d);
        } catch (Exception e) { return month; }
    }
    String greeting() {
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String name = Prefs.isNameSet(this) ? ", " + Prefs.name(this) : "";
        if (bn()) return (h < 5 ? "শুভ রাত" : h < 12 ? "শুভ সকাল" : h < 16 ? "শুভ দুপুর"
                : h < 19 ? "শুভ বিকাল" : "শুভ সন্ধ্যা") + name + " 👋";
        return (h < 12 ? "Good morning" : h < 17 ? "Good afternoon" : "Good evening")
                + name + " 👋";
    }
    String appVersion() {
        try {
            String v = UpdateChecker.currentVersion(this);
            if (v != null && !v.isEmpty()) return v;
        } catch (Exception ignored) {}
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return v == null ? "1.0" : v;
        } catch (Exception e) { return "1.0"; }
    }
    double rateFor(String cur) {
        if (cur == null || "BDT".equals(cur)) return 1;
        return CurrencyRates.rateBdt(this, cur);
    }

    // ---------- logo (approved app icon via PackageManager, monogram fallback) ----------
    View logoView(int sizeDp) {
        try {
            Drawable icon = null;
            try { icon = getResources().getDrawable(R.drawable.ic_logo_plaque, getTheme()); }
            catch (Exception ignored) {}
            int resId = icon == null ? getApplicationInfo().icon : 0;
            if (resId != 0) icon = getResources().getDrawable(resId, getTheme());
            if (icon == null) icon = getPackageManager().getApplicationIcon(getPackageName());
            if (icon != null) {
                // v1.6: the logo artwork itself is dark emerald, so on the
                // app's dark-green surfaces it blended in and was hard to
                // see. Always present it on a contrasting light-cream/gold
                // rounded plaque with a strong gold border, in every theme.
                FrameLayout plaque = new FrameLayout(this);
                plaque.setLayoutParams(lp(dp(sizeDp), dp(sizeDp)));
                GradientDrawable plaqueBg = new GradientDrawable(
                        GradientDrawable.Orientation.TL_BR,
                        new int[]{Color.parseColor("#FFFFFF"),
                                Color.parseColor("#FFFDF4"),
                                Color.parseColor("#FFF3D6")});
                plaqueBg.setCornerRadius(dp(sizeDp * 0.28f));
                plaqueBg.setStroke(Math.max(dp(3f), dp(sizeDp * 0.085f)),
                        Color.parseColor("#B8912A"));
                plaque.setBackground(plaqueBg);
                plaque.setElevation(dp(3f));
                ImageView iv = new ImageView(this);
                iv.setImageDrawable(icon);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                final float innerRadius = dp(sizeDp * 0.20f);
                iv.setOutlineProvider(new android.view.ViewOutlineProvider() {
                    @Override public void getOutline(View v,
                            android.graphics.Outline outline) {
                        outline.setRoundRect(0, 0, v.getWidth(),
                                v.getHeight(), innerRadius);
                    }
                });
                iv.setClipToOutline(true);
                int m = Math.max(dp(1.5f), dp(sizeDp * 0.035f));
                FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(-1, -1);
                ip.setMargins(m, m, m, m);
                plaque.addView(iv, ip);
                return plaque;
            }
        } catch (Exception ignored) {}
        return new MonogramView(sizeDp);
    }
    /** Emoji-free canvas monogram: golden M + coin circle on dark green. */
    class MonogramView extends View {
        MonogramView(int sizeDp) {
            super(MainActivity.this);
            setLayoutParams(lp(dp(sizeDp), dp(sizeDp)));
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float w = getWidth(), h = getHeight();
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            // v1.6: light plaque so the mark contrasts on dark surfaces.
            p.setColor(Color.parseColor("#FFF6DC"));
            c.drawRoundRect(new RectF(0, 0, w, h), w * 0.28f, w * 0.28f, p);
            p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(w * 0.045f);
            p.setColor(Color.parseColor("#B8912A"));
            c.drawRoundRect(new RectF(w * 0.05f, h * 0.05f, w * 0.95f, h * 0.95f),
                    w * 0.2f, w * 0.2f, p);
            // shield-ish M strokes
            p.setStrokeWidth(w * 0.085f); p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            android.graphics.Path m = new android.graphics.Path();
            m.moveTo(w * 0.26f, h * 0.70f);
            m.lineTo(w * 0.26f, h * 0.34f);
            m.lineTo(w * 0.50f, h * 0.56f);
            m.lineTo(w * 0.74f, h * 0.34f);
            m.lineTo(w * 0.74f, h * 0.70f);
            c.drawPath(m, p);
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(w * 0.50f, h * 0.82f, w * 0.045f, p);
        }
    }

    // ---------- Welcome splash (every cold open: logo + app name +
    // Welcome text, 4.5s progress line, tap skips, then lock/app) ----------
    View splashRoot = null, splashLogo = null, splashLine = null;
    android.animation.ValueAnimator splashAnim = null;
    void showSplash() {
        applyThemeColors();
        LinearLayout root = col();
        root.setBackgroundColor(BG);
        root.setGravity(Gravity.CENTER);
        pad(root, 28, 28, 28, 28);
        FrameLayout logoWrap = new FrameLayout(this);
        logoWrap.setLayoutParams(lp(dp(132), dp(132)));
        logoWrap.setClipChildren(false);
        logoWrap.setClipToPadding(false);
        View logo = logoView(132);
        logoWrap.addView(logo, new FrameLayout.LayoutParams(-1, -1));
        root.addView(logoWrap);
        if (animOn()) {
            logoWrap.setScaleX(0.7f); logoWrap.setScaleY(0.7f);
            logoWrap.animate().scaleX(1f).scaleY(1f).setDuration(700).start();
        }
        gap(root, 22);
        TextView name = tv("My Expense", 30, true, TEXT);
        name.setGravity(Gravity.CENTER);
        root.addView(name);
        gap(root, 10);
        TextView welcome = tv(t("👋 স্বাগতম — Welcome", "👋 Welcome"),
                19, true, ACCENT2);
        welcome.setGravity(Gravity.CENTER);
        root.addView(welcome);
        gap(root, 8);
        TextView tag = tv(t("হিসাব রাখুন সহজে, খরচ থাকুক নিয়ন্ত্রণে",
                "Track easily, spend wisely"), 15, false, ACCENT2);
        tag.setGravity(Gravity.CENTER);
        root.addView(tag);
        gap(root, 26);
        FrameLayout track = new FrameLayout(this);
        track.setLayoutParams(lp(dp(160), dp(4)));
        track.setBackground(roundBg(BORDER, 0, 999));
        View line = new View(this);
        line.setLayoutParams(new FrameLayout.LayoutParams(dp(160), dp(4)));
        line.setBackground(roundBg(ACCENT, 0, 999));
        track.addView(line);
        root.addView(track);
        gap(root, 12);
        TextView skipHint = tv(t("চাপ দিলে এড়িয়ে যাবেন • Tap to skip",
                "Tap to skip"), 11.5f, false, MUTED);
        skipHint.setGravity(Gravity.CENTER);
        root.addView(skipHint);
        if (animOn()) {
            // Staggered fade-and-rise entrance for name/Welcome/tagline.
            View[] rise = {name, welcome, tag, track, skipHint};
            for (int i = 0; i < rise.length; i++) {
                rise[i].setAlpha(0f);
                rise[i].setTranslationY(dp(16));
                rise[i].animate().alpha(1f).translationY(0f)
                        .setStartDelay(120L + i * 110L).setDuration(500)
                        .setInterpolator(new android.view.animation
                                .DecelerateInterpolator())
                        .start();
            }
        }
        line.setPivotX(0f);
        line.setScaleX(0f);
        splashLine = line;
        LinearLayout bottom = col();
        LinearLayout.LayoutParams bp = lpW(); bp.topMargin = dp(90);
        bottom.setLayoutParams(bp);
        TextView ver = tv("Version " + appVersion(), 12, false, MUTED);
        ver.setGravity(Gravity.CENTER);
        bottom.addView(ver);
        gap(bottom, 4);
        TextView dev = tv("Md. Mashrafe Fardoush", 13, true, MUTED);
        dev.setGravity(Gravity.CENTER);
        bottom.addView(dev);
        root.addView(bottom);
        root.setOnClickListener(v -> finishSplash());
        splashRoot = root;
        splashLogo = logoWrap;
        setScreenView(root);
        // One animator drives the line AND ends the splash, started on the
        // first drawn frame so startup time never eats into the 4.5s.
        root.post(() -> {
            if (splashDone || splashLine == null) return;
            splashAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
            splashAnim.setDuration(4500);
            splashAnim.setInterpolator(new android.view.animation.LinearInterpolator());
            splashAnim.addUpdateListener(a ->
                    splashLine.setScaleX((Float) a.getAnimatedValue()));
            splashAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator a) {
                    if (splashLine != null) splashLine.setScaleX(1f); // fully full first
                    finishSplash();
                }
            });
            splashAnim.start();
        });
    }
    void finishSplash() {
        if (splashDone) return;
        splashDone = true;
        if (splashAnim != null) {
            splashAnim.removeAllListeners(); splashAnim.cancel(); splashAnim = null;
        }
        splashOverlay = splashRoot; // fade out over the next screen, no black gap
        if (splashLogo != null)
            splashLogo.animate().scaleX(1.15f).scaleY(1.15f).setDuration(450).start();
        if (lockOn()) showLock("unlock");
        else if (!pinSet() && !sp().contains("lock_enabled")) showLock("set1");
        else enterApp(); // No lock / No password: open straight away
    }

    // ---------- password lock ----------
    boolean pinSet() { return !sp().getString("pin_hash", "").isEmpty(); }
    /** Lock truly on only if enabled AND a password exists. Old installs
     *  with a password but no flag count as on. */
    boolean lockOn() {
        if (!pinSet()) return false;
        if (!sp().contains("lock_enabled")) return true;
        return Prefs.lockEnabled(this);
    }
    void verifyPasswordThen(String title, Runnable ok) {
        LinearLayout box = col(); pad(box, 20, 8, 20, 0);
        EditText et = input(t("Password লিখুন", "Enter password"), "", false);
        et.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(et, lpW());
        TextView err = tv("", 12.5f, true, RED);
        err.setVisibility(View.GONE);
        gap(box, 8); box.addView(err, lpW());
        AppDialog dlg = appDialog(title, box,
                t("ঠিক আছে", "OK"), null,
                t("বাতিল", "Cancel"), null, null, null);
        dlg.positiveButton.setOnClickListener(v -> {
            long wait = lockoutRemainingMs();
            String error;
            if (wait > 0) {
                error = t("অনেকবার ভুল হয়েছে — ", "Too many wrong tries — wait ")
                        + bnNum(String.valueOf((wait + 999) / 1000))
                        + t(" সেকেন্ড অপেক্ষা করুন।", " seconds.");
            } else if (!pinMatches(et.getText().toString())) {
                recordLockFailure();
                error = t("Password ভুল হয়েছে।", "Wrong password.");
            } else {
                clearLockFailures();
                dlg.dismiss();
                ok.run();
                return;
            }
            err.setText("⚠️ " + error);
            err.setVisibility(View.VISIBLE);
        });
    }
    void lockToggleRow(LinearLayout sec) {
        toggleRow(sec, "🔐", t("Password Lock", "Password Lock"),
                lockOn() ? t("চালু — অ্যাপ খুললে Password লাগবে",
                                "On — password required on open")
                         : t("বন্ধ — Password ছাড়াই অ্যাপ খুলবে",
                                "Off — app opens without a password"),
                lockOn(), () -> {
                    if (lockOn()) {
                        verifyPasswordThen(
                            t("Lock বন্ধ করতে Password দিন",
                              "Enter password to turn lock off"), () -> {
                                Prefs.setLockEnabled(this, false);
                                toast(t("✅ Lock বন্ধ — এখন Password ছাড়াই খুলবে।",
                                        "✅ Lock off — opens without a password."));
                                render();
                            });
                    } else if (pinSet()) {
                        Prefs.setLockEnabled(this, true);
                        toast(t("✅ Lock চালু হয়েছে।", "✅ Lock is on."));
                        render();
                    } else {
                        unlocked = false;
                        showLock("set1");
                    }
                });
        if (pinSet()) settingRow(sec, "🚫",
                t("Password সরিয়ে ফেলুন (No password)", "Remove password (No password)"),
                t("Password মুছে যাবে, Lock-ও বন্ধ হয়ে যাবে",
                        "Password is deleted and lock turns off"), "",
                () -> verifyPasswordThen(
                    t("Password সরাতে বর্তমান Password দিন",
                      "Enter current password to remove it"), () -> {
                        sp().edit().remove("pin_hash").remove("pin_salt")
                                .putBoolean("fingerprint_on", false).apply();
                        Prefs.setLockEnabled(this, false);
                        clearLockFailures();
                        toast(t("✅ Password সরানো হয়েছে — এখন No lock।",
                                "✅ Password removed — no lock now."));
                        render();
                    }));
    }
    String hashPin(String pin, String salt) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] out = md.digest((salt + ":" + pin).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : out) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }
    void savePin(String pin) {
        // v3.6: PBKDF2 (120k rounds); legacy hash upgraded on verify.
        if (!Prefs.setPinV2(this, pin)) {
            toast(t("Password save হয়নি, আবার চেষ্টা করুন",
                    "Password could not be saved, try again"));
            return;
        }
        Prefs.setLockEnabled(this, true);
    }
    boolean pinMatches(String pin) {
        return Prefs.verifyAndMigratePin(this, pin);
    }
    // v1.9 brute-force guard: persisted fail count + lockout deadline.
    // 5 wrong tries -> 30s wait, then doubling (60s, 120s, ... 15 min cap).
    long lockoutRemainingMs() {
        return Math.max(0, sp().getLong("lock_locked_until", 0)
                - System.currentTimeMillis());
    }
    void recordLockFailure() {
        int fails = sp().getInt("lock_fail_count", 0) + 1;
        long wait = 0;
        if (fails >= 5) {
            int shift = Math.min(fails - 5, 5);
            wait = Math.min(30_000L << shift, 15L * 60 * 1000);
        }
        sp().edit().putInt("lock_fail_count", fails)
                .putLong("lock_locked_until",
                        wait > 0 ? System.currentTimeMillis() + wait : 0)
                .apply();
    }
    void clearLockFailures() {
        sp().edit().remove("lock_fail_count").remove("lock_locked_until").apply();
    }
    String lockStage = "unlock", lockFirstPin = "";
    CancellationSignal bioCancel = null;
    /** stage: set1 | set2 | unlock | change_old | change_new1 | change_new2 */
    void showLock(String stage) {
        lockStage = stage;
        bioAutoTried = false;
        dismissOpenDialogs();
        detachUndoBar(); // never above the lock screen
        applyThemeColors();
        LinearLayout root = col();
        root.setBackgroundColor(BG);
        root.setGravity(Gravity.CENTER);
        pad(root, 30, 30, 30, 30);
        root.addView(logoView(96));
        gap(root, 18);
        TextView name = tv("My Expense", 24, true, TEXT);
        name.setGravity(Gravity.CENTER);
        root.addView(name);
        gap(root, 6);
        String title, sub;
        switch (stage) {
            case "set1":
                title = t("🔐 প্রথমে Password বসান", "🔐 Set your password first");
                sub = t("আপনার হিসাব সুরক্ষিত রাখতে একটি PIN/Password বসান। প্রতিবার অ্যাপ খুললে এটি লাগবে।",
                        "Set a PIN/password to protect your data. It will be asked on every open.");
                break;
            case "set2":
                title = t("🔐 আবার একই Password দিন", "🔐 Repeat the same password");
                sub = t("নিশ্চিত হতে আবার একই Password লিখুন।",
                        "Type the same password again to confirm.");
                break;
            case "change_old":
                title = t("🔐 পুরোনো Password দিন", "🔐 Enter current password");
                sub = t("Password বদলাতে আগে বর্তমান Password দিতে হবে।",
                        "Enter your current password to change it.");
                break;
            case "change_new1":
                title = t("🔐 নতুন Password বসান", "🔐 Set a new password");
                sub = t("নতুন PIN/Password লিখুন।", "Type your new PIN/password.");
                break;
            case "change_new2":
                title = t("🔐 নতুন Password আবার দিন", "🔐 Repeat the new password");
                sub = t("নিশ্চিত হতে আবার একই নতুন Password লিখুন।",
                        "Type the same new password again to confirm.");
                break;
            default:
                title = t("🔐 Password দিন", "🔐 Enter password");
                sub = t("আপনার হিসাব দেখতে Password দিন।",
                        "Enter your password to see your data.");
        }
        TextView ti = tv(title, 18, true, TEXT); ti.setGravity(Gravity.CENTER);
        root.addView(ti);
        gap(root, 6);
        TextView su = tv(sub, 13, false, MUTED); su.setGravity(Gravity.CENTER);
        root.addView(su);
        if (stage.equals("set1")) {
            gap(root, 12);
            LinearLayout warn = row();
            warn.setBackground(roundBg(Color.parseColor(themeDark ? "#3B2F0B" : "#FEF3C7"),
                    AMBER, 14));
            pad(warn, 13, 11, 13, 11);
            warn.addView(tv(t("⚠️ সাবধান: Password ভুলে গেলে তা ফিরে পাওয়ার কোনো উপায় নেই — হিসাব আর খোলা যাবে না। এমন Password বসান যা মনে থাকবে, আর কোথাও লিখে রাখুন।",
                    "⚠️ Warning: if you forget this password there is NO way to recover it — your data cannot be opened. Choose one you will remember and write it down somewhere safe."),
                    12.5f, true, TEXT), lpWeight());
            root.addView(warn, lpW());
        }
        gap(root, 18);
        EditText pin = new EditText(this);
        pin.setHint(t("PIN / Password", "PIN / Password"));
        pin.setSingleLine(true);
        pin.setTextColor(TEXT); pin.setHintTextColor(MUTED); pin.setTextSize(ts(17));
        pin.setGravity(Gravity.CENTER);
        pin.setBackground(roundBg(CARD, BORDER, 14));
        pin.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pin.setPadding(dp(16), dp(14), dp(16), dp(14));
        pin.setImeOptions(EditorInfo.IME_ACTION_DONE);
        root.addView(pin, lpW());
        TextView err = tv("", 13, true, RED);
        err.setGravity(Gravity.CENTER);
        gap(root, 8);
        root.addView(err);
        gap(root, 8);
        Button go = btn(stage.equals("unlock") ? t("🔓 খুলুন", "🔓 Unlock")
                : t("➡️ পরের ধাপ", "➡️ Continue"), true);
        root.addView(go, lpW());
        Runnable submit = () -> {
            if ((lockStage.equals("unlock") || lockStage.equals("change_old"))
                    && lockoutRemainingMs() > 0) {
                long sec = (lockoutRemainingMs() + 999) / 1000;
                lockError(pin, err, t("⏳ অনেকবার ভুল হয়েছে। " + bnNum(String.valueOf(sec))
                                + " সেকেন্ড পর আবার চেষ্টা করুন।",
                        "⏳ Too many wrong tries. Try again in " + sec + " seconds."));
                return;
            }
            String v = pin.getText().toString();
            switch (lockStage) {
                case "set1":
                case "change_new1":
                    if (v.length() < 4) {
                        lockError(pin, err, t("কমপক্ষে ৪ অক্ষরের Password বসান।",
                                "Use at least 4 characters."));
                        return;
                    }
                    lockFirstPin = v;
                    showLock(lockStage.equals("set1") ? "set2" : "change_new2");
                    break;
                case "set2":
                case "change_new2":
                    if (!v.equals(lockFirstPin)) {
                        lockFirstPin = "";
                        lockError(pin, err, t("দুইবারের Password মেলেনি। আবার প্রথম থেকে বসান।",
                                "Passwords did not match. Start again."));
                        handler.postDelayed(() -> showLock(
                                lockStage.equals("set2") ? "set1" : "change_new1"), 900);
                        return;
                    }
                    savePin(v);
                    lockFirstPin = "";
                    toast(t("✅ Password বসানো হয়েছে।", "✅ Password set."));
                    enterApp();
                    break;
                case "change_old":
                    if (!pinMatches(v)) {
                        recordLockFailure();
                        lockError(pin, err, t("পুরোনো Password ভুল হয়েছে।",
                                "Current password is wrong."));
                        pin.setText("");
                        return;
                    }
                    clearLockFailures();
                    showLock("change_new1");
                    break;
                default: // unlock
                    if (!pinMatches(v)) {
                        recordLockFailure();
                        int fails = sp().getInt("lock_fail_count", 0);
                        long waitSec = (lockoutRemainingMs() + 999) / 1000;
                        lockError(pin, err, waitSec > 0
                                ? t("⏳ অনেকবার ভুল হয়েছে। " + bnNum(String.valueOf(waitSec))
                                        + " সেকেন্ড অপেক্ষা করুন।",
                                    "⏳ Too many wrong tries. Wait " + waitSec + " seconds.")
                                : t("Password ভুল হয়েছে। আবার চেষ্টা করুন।",
                                    "Wrong password. Try again.")
                                        + (fails >= 3
                                            ? t(" (" + bnNum(String.valueOf(5 - fails))
                                                    + " বার ভুল হলে অপেক্ষা করতে হবে)",
                                                " (" + (5 - fails)
                                                    + " more wrong tries will lock entry)")
                                            : ""));
                        pin.setText("");
                        return;
                    }
                    clearLockFailures();
                    enterApp();
            }
        };
        go.setOnClickListener(v -> submit.run());
        pin.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) { submit.run(); return true; }
            return false;
        });
        if (stage.equals("unlock") && isGold() && sp().getBoolean("fingerprint_on", false)) {
            gap(root, 12);
            Button fp = btn(t("👆 Fingerprint দিয়ে খুলুন", "👆 Unlock with fingerprint"), false);
            fp.setOnClickListener(v -> tryFingerprint(err));
            root.addView(fp, lpW());
            handler.postDelayed(() -> {
                if (!unlocked && resumed && !bioAutoTried
                        && "unlock".equals(lockStage)) {
                    bioAutoTried = true;
                    tryFingerprint(err);
                }
            }, 500);
        }
        if (stage.equals("set1")) {
            gap(root, 10);
            Button noPw = btn(t("🚫 Password ছাড়া ব্যবহার করুন (No lock)",
                    "🚫 Use without a password (No lock)"), false);
            noPw.setOnClickListener(v -> {
                Prefs.setLockEnabled(this, false);
                toast(t("✅ No lock — Password ছাড়াই অ্যাপ খুলবে। পরে Security থেকে চালু করা যাবে।",
                        "✅ No lock — the app opens without a password. Turn it on later in Security."));
                enterApp();
            });
            root.addView(noPw, lpW());
        }
        if (stage.startsWith("change") || (stage.equals("set1") && appEnteredOnce)) {
            gap(root, 10);
            TextView cancel = tv(t("বাতিল করে ফিরে যান", "Cancel and go back"), 13, true, ACCENT2);
            cancel.setGravity(Gravity.CENTER);
            cancel.setPadding(dp(8), dp(8), dp(8), dp(8));
            cancel.setOnClickListener(v -> { unlocked = true; render(); });
            root.addView(cancel);
        }
        gap(root, 26);
        TextView dev = tv("Md. Mashrafe Fardoush • Version " + appVersion(), 11, false, MUTED);
        dev.setGravity(Gravity.CENTER);
        root.addView(dev);
        // Scrollable: large text / small screens must not clip the
        // password field or buttons off-screen.
        ScrollView lockSv = new ScrollView(this);
        lockSv.setFillViewport(true);
        lockSv.setBackgroundColor(BG);
        root.setLayoutParams(new ScrollView.LayoutParams(-1, -2));
        lockSv.addView(root);
        setScreenView(lockSv);
        pin.requestFocus();
        if ((stage.equals("unlock") || stage.equals("change_old"))
                && lockoutRemainingMs() > 0) {
            long sec = (lockoutRemainingMs() + 999) / 1000;
            err.setText(t("⏳ অনেকবার ভুল হয়েছে। " + bnNum(String.valueOf(sec))
                            + " সেকেন্ড পর আবার চেষ্টা করুন।",
                    "⏳ Too many wrong tries. Try again in " + sec + " seconds."));
        }
    }
    void lockError(View field, TextView err, String msg) {
        err.setText(msg);
        // Shake (slide only, no alpha).
        field.animate().translationX(dp(10)).setDuration(55)
                .withEndAction(() -> field.animate().translationX(-dp(10)).setDuration(55)
                        .withEndAction(() -> field.animate().translationX(dp(6)).setDuration(55)
                                .withEndAction(() -> field.animate().translationX(0).setDuration(55).start())
                                .start()).start()).start();
        try {
            android.os.Vibrator vib = (android.os.Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (vib != null) vib.vibrate(android.os.VibrationEffect.createOneShot(
                    90, android.os.VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) {}
    }
    void tryFingerprint(TextView err) {
        if (bioPromptShowing || unlocked || !resumed) return;
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.hardware.biometrics.BiometricManager bm =
                        getSystemService(android.hardware.biometrics.BiometricManager.class);
                int can = bm == null ? -1 : bm.canAuthenticate(
                        android.hardware.biometrics.BiometricManager
                                .Authenticators.BIOMETRIC_WEAK);
                if (can != android.hardware.biometrics.BiometricManager
                        .BIOMETRIC_SUCCESS) {
                    err.setText(t("Fingerprint বসানো নেই বা চালু নেই — Password দিয়ে খুলুন।",
                            "No fingerprint is enrolled/enabled — unlock with your password."));
                    return;
                }
            } catch (Exception ignored) {}
        }
        if (Build.VERSION.SDK_INT < 28) {
            err.setText(t("এই ফোনে Fingerprint সুবিধা নেই — Password দিন।",
                    "Fingerprint is not available on this phone — use your password."));
            return;
        }
        try {
            android.hardware.biometrics.BiometricPrompt prompt =
                    new android.hardware.biometrics.BiometricPrompt.Builder(this)
                            .setTitle(t("My Expense খুলুন", "Unlock My Expense"))
                            .setSubtitle(t("Fingerprint দিন, অথবা Password ব্যবহার করুন",
                                    "Use your fingerprint, or your password"))
                            .setNegativeButton(t("Password দেবো", "Use password"),
                                    getMainExecutor(), (d, w) -> {})
                            .build();
            bioCancel = new CancellationSignal();
            bioPromptShowing = true;
            prompt.authenticate(bioCancel, getMainExecutor(),
                    new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(
                                android.hardware.biometrics.BiometricPrompt.AuthenticationResult r) {
                            bioPromptShowing = false;
                            if (unlocked) return;
                            clearLockFailures();
                            enterApp();
                        }
                        @Override public void onAuthenticationError(int code, CharSequence msg) {
                            bioPromptShowing = false;
                            // User chose password / cancelled: not an error.
                            if (code == 13 // BIOMETRIC_ERROR_NEGATIVE_BUTTON
                                    || code == android.hardware.biometrics.BiometricPrompt
                                        .BIOMETRIC_ERROR_USER_CANCELED
                                    || code == android.hardware.biometrics.BiometricPrompt
                                        .BIOMETRIC_ERROR_CANCELED) return;
                            err.setText(code == android.hardware.biometrics.BiometricPrompt
                                        .BIOMETRIC_ERROR_LOCKOUT
                                    || code == android.hardware.biometrics.BiometricPrompt
                                        .BIOMETRIC_ERROR_LOCKOUT_PERMANENT
                                    ? t("অনেকবার ভুল Fingerprint — কিছুক্ষণ পর চেষ্টা করুন, অথবা Password দিন।",
                                        "Too many fingerprint tries — wait a while, or use your password.")
                                    : t("Fingerprint হয়নি — Password দিয়ে খুলুন।",
                                        "Fingerprint did not work — unlock with your password."));
                        }
                        @Override public void onAuthenticationFailed() {
                            err.setText(t("Fingerprint মেলেনি, আবার চেষ্টা করুন অথবা Password দিন।",
                                    "Fingerprint not recognised. Try again or use your password."));
                        }
                    });
        } catch (Exception e) {
            bioPromptShowing = false;
            err.setText(t("Fingerprint চালু করা যায়নি — Password দিয়ে খুলুন।",
                    "Fingerprint could not start — unlock with your password."));
        }
    }
    boolean appEnteredOnce = false;
    void enterApp() {
        unlocked = true;
        stoppedAt = 0;
        if (bioCancel != null) { try { bioCancel.cancel(); } catch (Exception ignored) {} bioCancel = null; }
        if (budgetMonth.isEmpty()) budgetMonth = thisMonth();
        if (calMonth.isEmpty()) calMonth = thisMonth();
        if (reportMonth.isEmpty()) reportMonth = thisMonth();
        // First install only: short intro after welcome/password.
        if (!sp().getBoolean("intro_seen", false)) {
            boolean fresh = db().listAccounts().isEmpty() && db().listTxns().isEmpty();
            if (fresh) { showIntro(0); }
            else sp().edit().putBoolean("intro_seen", true).apply();
        }
        if (introShowing) {
            if (!appEnteredOnce) {
                appEnteredOnce = true;
                try { BackupUtil.schedule(this); } catch (Exception ignored) {}
                try { UpdateChecker.scheduleBackground(this); }
                catch (Exception ignored) {}
            }
            return;
        }
        render();
        // Update check on EVERY entry (unlock / return), not only
        // the first one in this process.
        maybeAutoUpdateCheck();
        if (!appEnteredOnce) {
            appEnteredOnce = true;
            try { BackupUtil.schedule(this); } catch (Exception ignored) {}
            checkDueReminders();
            checkAutoBackup();
            if (CurrencyRates.autoRefreshOn(this) && CurrencyRates.isStale(this))
                handler.postDelayed(() -> refreshRates(false), 1200);
        }
        // One tap = one destination (notification taps must not stack
        // quick-add + notifs + recurring on top of each other).
        if (pendingQuickAdd) {
            pendingQuickAdd = false; pendingOpenNotifs = false;
            pendingOpenRecurring = false;
            handler.postDelayed(() -> { if (unlocked) openAdd("expense", 0); }, 250);
        } else if (pendingOpenRecurring) {
            pendingOpenRecurring = false; pendingOpenNotifs = false;
            handler.postDelayed(() -> { if (unlocked) go("recurring"); }, 250);
        } else if (pendingOpenNotifs) {
            pendingOpenNotifs = false;
            handler.postDelayed(() -> { if (unlocked) go("notifs"); }, 250);
        }
        if (pendingOpenUpdate) {
            pendingOpenUpdate = false;
            updateDismissedVersion = "";
            handler.postDelayed(() -> maybeShowUpdateSheet(true), 450);
        } else {
            handler.postDelayed(() -> maybeShowUpdateSheet(false), 600);
        }
        handler.postDelayed(this::maybeAskUpdateNotifPermissionOnce, 1600);
    }
    boolean introShowing = false;
    int introPage = 0;
    void finishIntro() {
        introShowing = false;
        sp().edit().putBoolean("intro_seen", true).apply();
        stack.clear(); screen = "home"; param = "";
        render();
        // Notification tap that arrived before/during intro.
        if (pendingQuickAdd) {
            pendingQuickAdd = false; pendingOpenNotifs = false;
            pendingOpenRecurring = false;
            handler.postDelayed(() -> { if (unlocked) openAdd("expense", 0); }, 300);
        } else if (pendingOpenRecurring) {
            pendingOpenRecurring = false; pendingOpenNotifs = false;
            handler.postDelayed(() -> { if (unlocked) go("recurring"); }, 300);
        } else if (pendingOpenNotifs) {
            pendingOpenNotifs = false;
            handler.postDelayed(() -> { if (unlocked) go("notifs"); }, 300);
        }
        if (pendingOpenUpdate) {
            pendingOpenUpdate = false;
            updateDismissedVersion = "";
            handler.postDelayed(() -> maybeShowUpdateSheet(true), 500);
        }
        maybeAutoUpdateCheck();
        handler.postDelayed(() -> maybeShowUpdateSheet(false), 600);
        handler.postDelayed(this::maybeAskUpdateNotifPermissionOnce, 1600);
    }
    void showIntro(int page) {
        introShowing = true;
        introPage = page;
        applyThemeColors();
        String[][] pages = {
            {"👋", t("My Expense-এ স্বাগতম", "Welcome to My Expense"),
             t("আয়, খরচ, সঞ্চয় আর পাওনা-দেনার পুরো হিসাব এক জায়গায়। সব তথ্য শুধু আপনার ফোনেই থাকে, Password দিয়ে সুরক্ষিত।",
               "Income, expenses, savings and debts — all in one place. Everything stays on your phone, protected by your password.")},
            {"👛", t("খাতা আর হিসাব", "Accounts & entries"),
             t("নগদ, ব্যাংক, বিকাশ-নগদ, ডিজিটাল এক্সচেঞ্জ (Binance, Coinbase…) — logo-সহ তালিকা থেকে বেছে খাতা বানান। তারপর ➕ চাপ দিয়ে আয়-খরচ যোগ করুন।",
               "Cash, bank, bKash-Nagad, digital exchanges (Binance, Coinbase…) — pick accounts with logos from lists, then tap ➕ to add income or expenses.")},
            {"📊", t("Budget, সঞ্চয় আর Analysis", "Budget, savings & analysis"),
             t("মাসিক Budget আর সতর্কতা, সঞ্চয়ের লক্ষ্য ও streak, সাপ্তাহিক-মাসিক graph, বিলের Reminder, Dollar-USDT-BTC-র লাইভ টাকার দাম।",
               "Monthly budget with warnings, savings goals and streaks, weekly-monthly graphs, bill reminders, live BDT prices for USD, USDT, BTC and more.")},
            {"👑", t("Gold Member", "Gold Member"),
             t("সাধারণভাবে ৫টি খাতা পর্যন্ত ফ্রি। Gold Member হলে সীমাহীন খাতা, সব currency/crypto, PDF-Excel রিপোর্ট, যাকাত, রসিদের ছবি, Voiceসহ সব premium feature আর Verified ✔ badge। প্রত্যেকের আলাদা Username থাকে — Profile-এর উপরে Gold Member থেকে Username দিয়ে Email-এ অনুরোধ পাঠাতে পারবেন, code শুধু ওই Username-এর জন্যই কাজ করবে। Gold code সম্পূর্ণ ফ্রি — কোনো টাকা লাগবে না, Admin-এর লাভ বা ব্যবসার উদ্দেশ্য নেই।",
               "Free includes up to 5 accounts. Gold Members get unlimited accounts, all currencies/crypto, PDF-Excel reports, zakat, receipt photos, voice, every premium feature and the Verified ✔ badge. Everyone has their own username — request by email with your username from Gold Member at the top of Profile; the code works only for that username. The Gold code is completely free — no money is needed, and the admin has no profit or business purpose.")},
        };
        LinearLayout root = col();
        root.setBackgroundColor(BG);
        pad(root, 26, 30, 26, 26);
        LinearLayout top = row();
        top.addView(logoView(44));
        gapH(top, 10);
        top.addView(tv("My Expense", 17, true, TEXT), lpWeight());
        TextView skip = tv(t("Skip ›", "Skip ›"), 14, true, GOLD2);
        skip.setPadding(dp(8), dp(8), dp(8), dp(8));
        skip.setOnClickListener(v -> finishIntro());
        top.addView(skip);
        root.addView(top, lpW());
        gap(root, 40);
        TextView icon = tv(pages[page][0], 64, false, TEXT);
        icon.setGravity(Gravity.CENTER);
        root.addView(icon, lpW());
        gap(root, 22);
        TextView title = tv(pages[page][1], 24, true, TEXT);
        title.setGravity(Gravity.CENTER);
        root.addView(title, lpW());
        gap(root, 14);
        TextView body = tv(pages[page][2], 15, false, MUTED);
        body.setGravity(Gravity.CENTER);
        body.setLineSpacing(0, 1.25f);
        root.addView(body, lpW());
        if (page == pages.length - 1) {
            // Gold page of the intro: categorised Premium vs Free rows.
            gap(root, 18);
            root.addView(featureCompareColumns(true), lpW());
            gap(root, 20);
        } else {
            gap(root, 36);
        }
        LinearLayout dots = row();
        dots.setGravity(Gravity.CENTER);
        for (int i = 0; i < pages.length; i++) {
            TextView d = tv(i == page ? "●" : "○", 13, true, i == page ? GOLD : MUTED);
            d.setPadding(dp(3), 0, dp(3), 0);
            dots.addView(d);
        }
        root.addView(dots, lpW());
        gap(root, 26);
        boolean last = page >= pages.length - 1;
        Button next = btn(last ? t("🚀 শুরু করুন", "🚀 Get Started")
                : t("পরেরটা ›", "Next ›"), true);
        next.setOnClickListener(v -> { if (last) finishIntro(); else showIntro(page + 1); });
        root.addView(next, lpW());
        if (page > 0) {
            gap(root, 10);
            TextView back = tv(t("‹ আগেরটা", "‹ Back"), 13.5f, true, ACCENT2);
            back.setGravity(Gravity.CENTER);
            back.setPadding(dp(8), dp(8), dp(8), dp(8));
            back.setOnClickListener(v -> showIntro(page - 1));
            root.addView(back, lpW());
        }
        ScrollView introSv = new ScrollView(this);
        introSv.setFillViewport(true);
        introSv.setBackgroundColor(BG);
        root.setLayoutParams(new ScrollView.LayoutParams(-1, -2));
        introSv.addView(root);
        setScreenView(introSv);
    }
    void lockNow() {
        if (!lockOn()) {
            toast(t("Lock বন্ধ আছে — আগে Security থেকে Password Lock চালু করুন।",
                    "Lock is off — turn on Password Lock in Security first."));
            return;
        }
        unlocked = false;
        drawerOpen = false;
        // Locking ends the foreground session: a Later/Cancel-
        // dismissed update popup may show again after unlock.
        updateDismissedVersion = "";
        if (bioCancel != null) { try { bioCancel.cancel(); } catch (Exception ignored) {} bioCancel = null; }
        showLock("unlock");
    }

    // ---------- render root (pinned top/bottom, middle scrolls) ----------
    void render() {
        if (!unlocked) return;
        balanceCache = null;
        monthSavingsCache.clear();
        refreshUiCache();
        animatingNow = pendingAnim; pendingAnim = false;
        cardAnimIndex = 0;
        final String key = screen + "|" + param;
        final int restoreY;
        if (pendingScroll >= 0) restoreY = pendingScroll;
        else if (key.equals(currentKey)) restoreY = curScroll();
        else restoreY = 0;
        pendingScroll = -1;
        applyThemeColors();
        LinearLayout root = col();
        root.setBackgroundColor(BG);
        root.addView(topBar());
        divider(root);
        ScrollView sv = new ScrollView(this);
        LinearLayout content = col();
        pad(content, 13, 10, 13, 16);
        sv.addView(content);
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        divider(root);
        root.addView(bottomNav());
        switch (screen) {
            case "history": screenHistory(content); break;
            case "add": screenAdd(content); break;
            case "analysis": screenAnalysis(content); break;
            case "settings": screenSettings(content); break;
            case "accounts": screenAccounts(content); break;
            case "categories": screenCategories(content); break;
            case "budgets": screenBudgets(content); break;
            case "recurring": screenRecurring(content); break;
            case "goals": screenGoals(content); break;
            case "savings": screenSavings(content); break;
            case "debts": screenDebts(content); break;
            case "zakat": screenZakat(content); break;
            case "reports": screenReports(content); break;
            case "notifs": screenNotifs(content); break;
            case "calendar": screenCalendar(content); break;
            case "daytxns": screenDayTxns(content, param.isEmpty() ? today() : param); break;
            case "currencies": screenCurrencies(content); break;
            case "profile": screenProfile(content); break;
            case "profiledetails": screenProfileDetails(content); break;
            case "profileedit": screenProfileEdit(content); break;
            case "security": screenSecurity(content); break;
            case "help": screenHelp(content); break;
            case "gold": screenGold(content); break;
            case "search": screenSearch(content); break;
            case "features": screenFeatures(content); break;
            case "privacy": screenPrivacy(content); break;
            case "developer": screenDeveloper(content); break;
            case "about": screenAbout(content); break;
            default: screenHome(content);
        }
        rootView = root;
        if (drawerOpen) {
            FrameLayout frame = new FrameLayout(this);
            frame.addView(root);
            View dim = new View(this);
            dim.setBackgroundColor(Color.parseColor("#99000000"));
            dim.setOnClickListener(v -> hideDrawer());
            frame.addView(dim, new FrameLayout.LayoutParams(-1, -1));
            View drawer = drawerPanel();
            frame.addView(drawer);
            drawerOverlay = frame;
            setScreenView(frame);
            if (animOn() && animatingNow) {
                drawer.setTranslationX(-getResources().getDisplayMetrics().widthPixels * 0.84f);
                drawer.animate().translationX(0f).setDuration(260).start();
            }
        } else {
            drawerOverlay = null;
            setScreenView(root);
        }
        currentSv = sv; currentKey = key;
        attachUndoBar();
        if (restoreY > 0) {
            sv.getViewTreeObserver().addOnGlobalLayoutListener(
                    new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                        @Override public void onGlobalLayout() {
                            sv.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                            sv.scrollTo(0, restoreY);
                        }
                    });
            sv.post(() -> sv.scrollTo(0, restoreY));
        }
    }

    View topBar() {
        LinearLayout bar = row();
        pad(bar, 12, 10, 12, 6);
        bar.addView(iconBtn("☰", 0, this::showDrawer));
        gapH(bar, 6);
        if (screen.equals("home")) {
            View logo = logoView(46);
            logo.setOnClickListener(v -> go("about"));
            bar.addView(logo);
            LinearLayout names = col();
            LinearLayout.LayoutParams np = lp(0, -2); np.weight = 1; np.leftMargin = dp(8);
            TextView name = tv("My Expense", 16, true, TEXT);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView tag = tv(t("হিসাব রাখুন সহজে, খরচ থাকুক নিয়ন্ত্রণে",
                    "Track easily, spend wisely"), 11, false, MUTED);
            tag.setSingleLine(true);
            tag.setEllipsize(android.text.TextUtils.TruncateAt.END);
            names.addView(name); names.addView(tag);
            names.setOnClickListener(v -> go("about"));
            bar.addView(names, np);
        } else {
            bar.addView(iconBtn("←", 0, this::onBackPressed));
            gapH(bar, 6);
            LinearLayout names = col();
            TextView titleTv = tv(screenTitle(), 19, true, TEXT);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            names.addView(titleTv);
            TextView subTv = tv(screenSubtitle(), 12, false, MUTED);
            subTv.setSingleLine(true);
            subTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            names.addView(subTv);
            bar.addView(names, lpWeight());
        }
        bar.addView(iconBtn("🔍", 0, () -> go("search")));
        gapH(bar, 6);
        int unread = 0;
        try { unread = db().unreadNotifs(); } catch (Exception ignored) {}
        bar.addView(iconBtn("🔔", unread, () -> go("notifs")));
        gapH(bar, 6);
        View avatar = avatarView(38);
        avatar.setContentDescription("Profile");
        avatar.setOnClickListener(v -> goRoot("profile"));
        bar.addView(avatar);
        return bar;
    }
    String screenTitle() {
        switch (screen) {
            case "history": return "Transaction History";
            case "add": return editTxnId > 0 ? t("হিসাব বদলান", "Edit Entry")
                    : t("নতুন হিসাব", "Add Entry");
            case "analysis": return t("Insights (বিশ্লেষণ)", "Insights");
            case "settings": return "Settings";
            case "accounts": return t("My Wallet (হিসাবের খাতা)", "My Wallet");
            case "categories": return t("খাত (Categories)", "Categories");
            case "budgets": return "Budget";
            case "recurring": return t("নিয়মিত বিল (Recurring)", "Recurring & Bills");
            case "goals": return t("সঞ্চয়ের লক্ষ্য (Goals)", "Savings Goals");
            case "savings": return t("সঞ্চয় (Savings)", "Savings");
            case "debts": return t("পাওনা-দেনা", "Debts & Loans");
            case "zakat": return t("যাকাত হিসাব", "Zakat Calculator");
            case "reports": return t("রিপোর্ট (Reports)", "Reports");
            case "notifs": return t("নোটিফিকেশন", "Notifications");
            case "calendar": return t("ক্যালেন্ডার", "Calendar");
            case "daytxns": return dateShort(param);
            case "currencies": return t("মুদ্রা ও লাইভ দাম", "Currencies & Live Prices");
            case "profile": return "Profile";
            case "profiledetails": return "Profile Details";
            case "profileedit": return t("✏️ Profile Edit", "✏️ Edit Profile");
            case "security": return t("Security (সুরক্ষা)", "Security");
            case "help": return t("Help & Support", "Help & Support");
            case "gold": return t("👑 Gold Member", "👑 Gold Member");
            case "search": return t("খুঁজুন", "Search");
            case "features": return t("সব Feature", "All Features");
            case "privacy": return "Privacy Policy";
            case "developer": return "Developer Info";
            case "about": return "About";
            default: return "My Expense";
        }
    }
    String screenSubtitle() {
        switch (screen) {
            case "history": return t("সব আয়-খরচের তালিকা", "All income & expenses");
            case "add": return t("আয়, খরচ বা Transfer যোগ করুন", "Add income, expense or transfer");
            case "analysis": return t("কোথায় কত খরচ হচ্ছে", "Where your money goes");
            case "settings": return t("ভাষা, থিম ও সব অপশন এক জায়গায়", "Language, theme and all options");
            case "accounts": return t("নগদ, ব্যাংক, বিকাশ — সব খাতা", "Cash, bank, mobile banking");
            case "categories": return t("খরচ আর আয়ের খাত সাজান", "Organise income & expense heads");
            case "budgets": return t("মাসের খরচের সীমা ঠিক করুন", "Set monthly spending limits");
            case "recurring": return t("ভাড়া, বিল, বেতন — মনে করিয়ে দেবে", "Rent, bills, salary reminders");
            case "goals": return t("ঈদ, ভ্রমণ, জরুরি — লক্ষ্য ধরে জমান", "Save towards your goals");
            case "debts": return t("কে কত পাবে, কাকে কত দিতে হবে", "Who owes whom");
            case "zakat": return t("সম্পদের ২.৫% যাকাত হিসাব", "2.5% of eligible wealth");
            case "reports": return t("CSV, ছবি আর PDF শেয়ার করুন", "Share CSV, image card & PDF");
            case "notifs": return t("বিল আর Budget-এর খবর", "Bill & budget alerts");
            case "calendar": return t("প্রতিদিনের খরচ এক নজরে", "Daily spending at a glance");
            case "privacy": return t("তথ্য থাকে শুধু আপনার ফোনে", "Your data stays on your phone");
            case "developer": return t("কার তৈরি এই অ্যাপ", "Who built this app");
            case "currencies": return t("USD, SOL, BTC — লাইভ BDT দাম", "USD, SOL, BTC — live BDT prices");
            case "profile": return t("নাম, ছবি আর নিজের তথ্য", "Name, photo & your info");
            case "profiledetails": return t("সব তথ্য এক জায়গায়", "All your info in one place");
            case "profileedit": return t("নাম, ছবি, Username আর কার্ড বদলান", "Change name, photo, username & card");
            case "security": return t("Password, Fingerprint ও গোপনীয়তা", "PIN, fingerprint & privacy");
            case "help": return t("প্রশ্নের উত্তর ও যোগাযোগ", "FAQs and contact us");
            case "gold": return t("Verified badge আর premium feature", "Verified badge & premium features");
            case "savings": return t("লক্ষ্য, streak, graph আর জরুরি তহবিল", "Goal, streak, graph & emergency fund");
            case "search": return t("হিসাব, খাত, পেজ খুঁজুন", "Search entries, categories, screens");
            case "features": return t("এই অ্যাপে কী কী আছে", "Everything this app can do");
            default: return t("হিসাব রাখুন সহজে", "Track easily, spend wisely");
        }
    }
    void showDrawer() {
        if (drawerOpen || rootView == null) return;
        drawerOpen = true;
        FrameLayout frame = new FrameLayout(this);
        if (rootView.getParent() instanceof ViewGroup)
            ((ViewGroup) rootView.getParent()).removeView(rootView);
        frame.addView(rootView);
        View dim = new View(this);
        dim.setBackgroundColor(Color.parseColor("#99000000"));
        dim.setOnClickListener(v -> hideDrawer());
        frame.addView(dim, new FrameLayout.LayoutParams(-1, -1));
        View drawer = drawerPanel();
        frame.addView(drawer);
        drawerOverlay = frame;
        setScreenView(frame);
        if (animOn()) {
            drawer.setTranslationX(-getResources().getDisplayMetrics().widthPixels * 0.84f);
            drawer.animate().translationX(0f).setDuration(220).start();
        }
    }
    void hideDrawer() {
        if (!drawerOpen) return;
        drawerOpen = false; drawerOverlay = null;
        if (rootView != null) {
            if (rootView.getParent() instanceof ViewGroup)
                ((ViewGroup) rootView.getParent()).removeView(rootView);
            setScreenView(rootView);
        } else render();
    }
    View drawerPanel() {
        int width = (int) (getResources().getDisplayMetrics().widthPixels * 0.80f);
        LinearLayout outer = col();
        outer.setLayoutParams(new FrameLayout.LayoutParams(width, -1, Gravity.START));
        outer.setBackground(themeDark ? gradBg(Color.parseColor("#07301E"), BG, 0, 0)
                : gradBg(Color.parseColor("#FFF6DC"), BG, 0, 0));
        LinearLayout header = col();
        pad(header, 12, 12, 12, 8);
        LinearLayout head = row();
        head.addView(iconBtn("←", 0, this::hideDrawer));
        gapH(head, 8);
        LinearLayout titles = col();
        titles.addView(tv(t("সব মেনু", "All Menu"), 18, true, TEXT));
        titles.addView(tv(t("যেখানে যেতে চান বেছে নিন", "Pick where you want to go"), 11, false, MUTED));
        String month = thisMonth();
        titles.addView(tv(t("এ মাসে খরচ ", "Spent this month ")
                + money(db().sumBdt("expense", monthStart(month), monthEnd(month))),
                11, true, ACCENT2));
        head.addView(titles, lpWeight());
        View logo = logoView(48);
        logo.setOnClickListener(v -> { drawerOpen = false; go("about"); });
        head.addView(logo);
        header.addView(head);
        outer.addView(header);
        LinearLayout srow = row(); pad(srow, 12, 4, 12, 8);
        final android.widget.EditText sq = new android.widget.EditText(this);
        sq.setHint(t("খুঁজুন…", "Search…")); sq.setSingleLine(true);
        sq.setTextColor(TEXT); sq.setHintTextColor(MUTED);
        sq.setBackground(cardBg(12)); pad(sq, 12, 8, 12, 8);
        srow.addView(sq, lpWeight()); gapH(srow, 8);
        Button sb = btn(t("🔍 খুঁজুন", "🔍 Search"), true);
        sb.setOnClickListener(v -> { drawerOpen = false; searchQuery = sq.getText().toString(); go("search"); });
        srow.addView(sb);
        outer.addView(srow);
        divider(outer);
        ScrollView sv = new ScrollView(this);
        LinearLayout panel = col();
        pad(panel, 12, 10, 12, 14);
        sv.addView(panel);
        outer.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        String[][] items = {
            {"🏠", "Home", t("আজকের হিসাব এক নজরে", "Today at a glance"), "home"},
            {"➕", t("নতুন হিসাব যোগ করুন", "Add Entry"), t("আয় / খরচ / Transfer", "Income / expense / transfer"), "add"},
            {"🧾", "Transaction History", t("আগের সব আয়-খরচ দেখুন", "All income & expenses"), "history"},
            {"📊", "Insights", t("Chart, ক্যালেন্ডার, পূর্বাভাস", "Charts, calendar, forecast"), "analysis"},
            {"👛", "My Wallet", t("Balance ও সব খাতা", "Balance & accounts"), "accounts"},
            {"🏷️", t("খাত (Categories)", "Categories"), t("খরচ-আয়ের খাত সাজান", "Organise heads"), "categories"},
            {"🎯", "Budget", t("মাসের খরচের সীমা", "Monthly spending limits"), "budgets"},
            {"🧾", t("মাসিক বিল Reminder", "Monthly Bill Reminders"), t("ইন্টারনেট, বিদ্যুৎ, ভাড়া — প্রতি মাসে মনে করিয়ে দেবে", "Internet, electricity, rent — monthly reminders"), "recurring"},
            {"🐷", t("সঞ্চয়ের লক্ষ্য (Goals)", "Savings Goals"), t("লক্ষ্য ধরে টাকা জমান", "Save towards goals"), "goals"},
            {"💰", t("সঞ্চয় (Savings)", "Savings"), t("মাসিক লক্ষ্য, streak, graph", "Monthly goal, streak, graph"), "savings"},
            {"🤝", t("পাওনা-দেনা", "Debts & Loans"), t("ধার, Loan আর EMI", "Loans & EMI"), "debts"},
            {"🕌", t("যাকাত হিসাব", "Zakat Calculator"), t("সম্পদের ২.৫% হিসাব", "2.5% of eligible wealth"), "zakat"},
            {"📑", t("রিপোর্ট (Reports)", "Reports"), t("CSV, ছবি, PDF শেয়ার", "Share CSV, image, PDF"), "reports"},
            {"🗓️", t("ক্যালেন্ডার", "Calendar"), t("প্রতিদিনের খরচ", "Daily spending"), "calendar"},
            {"💱", t("মুদ্রা ও লাইভ দাম", "Currencies & Live Prices"), t("USD, SOL, BTC — লাইভ BDT দাম", "USD, SOL, BTC — live BDT prices"), "currencies"},
            {"🔔", t("নোটিফিকেশন", "Notifications"), t("বিল আর Budget-এর খবর", "Bill & budget alerts"), "notifs"},
            {"👤", "Profile", t("নাম, ছবি আর নিজের তথ্য", "Name, photo & your info"), "profile"},
            {"👑", "Gold Member", t("Verified badge আর premium feature", "Verified badge & premium features"), "gold"},
            {"🔍", t("খুঁজুন (Search)", "Search"), t("হিসাব, খাত, পেজ খুঁজুন", "Search entries, categories, screens"), "search"},
            {"⚙️", "Settings", t("ভাষা, থিম, Backup", "Language, theme, backup"), "settings"},
            {"🌟", t("সব Feature", "All Features"), t("অ্যাপে কী কী আছে", "Everything in this app"), "features"},
            {"📜", "Privacy Policy", t("তথ্য থাকে আপনার ফোনে", "Data stays on your phone"), "privacy"},
            {"👨‍💻", "Developer Info", t("কার তৈরি এই অ্যাপ", "Who built this app"), "developer"},
            {"ℹ️", "About", t("অ্যাপটা কী কাজে লাগে", "What this app is for"), "about"},
            {"⏰", t("Reminder", "Reminders"), t("বিল ও সারাংশের খবর", "Bill & summary alerts"), "settings"},
            {"🛡️", "Security", t("Password, Fingerprint ও গোপনীয়তা", "PIN, fingerprint & privacy"), "security"},
            {"❓", "Help & Support", t("প্রশ্নের উত্তর ও যোগাযোগ", "FAQs and contact us"), "help"},
            {"🔒", t("এখনই Lock করুন", "Lock now"), t("Password দিয়ে বন্ধ করুন", "Lock with password"), "lock"},
        };
        for (String[] it : items) {
            LinearLayout line = row();
            LinearLayout.LayoutParams lp2 = lpW(); lp2.bottomMargin = dp(6);
            line.setLayoutParams(lp2);
            line.setBackground(cardBg(16));
            pad(line, 11, 9, 11, 9);
            line.addView(goldCircle(it[0], 40));
            gapH(line, 10);
            LinearLayout mid = col();
            boolean active = it[3].equals(screen);
            mid.addView(tv(it[1], 14, true, active ? GOLD2 : TEXT));
            mid.addView(tv(it[2], 11, false, MUTED));
            line.addView(mid, lpWeight());
            if (it[3].equals("notifs")) {
                int unread = 0;
                try { unread = db().unreadNotifs(); } catch (Exception ignored) {}
                if (unread > 0) line.addView(pill(bnNum(String.valueOf(unread))));
            }
            final String dest = it[3];
            line.setOnClickListener(v -> {
                drawerOpen = false;
                if (dest.equals("lock")) lockNow();
                else if (dest.equals("add")) openAdd("expense", 0);
                else if (dest.equals("home") || dest.equals("history") || dest.equals("analysis")
                        || dest.equals("accounts") || dest.equals("profile")
                        || dest.equals("settings")) goRoot(dest);
                else go(dest);
            });
            panel.addView(line);
        }
        gap(panel, 6);
        TextView foot = tv("My Expense v" + appVersion() + " • "
                + t("হিসাব রাখুন সহজে", "Track easily, spend wisely"), 10.5f, false, MUTED);
        foot.setGravity(Gravity.CENTER);
        panel.addView(foot);
        return outer;
    }
    View bottomNav() {
        FrameLayout outer = new FrameLayout(this);
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        LinearLayout nav = row();
        nav.setBackground(cardBg(999)); nav.setElevation(dp(6));
        nav.setClipChildren(false);
        nav.setClipToPadding(false);
        pad(nav, 6, 6, 6, 6);
        nav.addView(navItem("🏠", "Home", screen.equals("home"), () -> goRoot("home")));
        nav.addView(navItem("📊", "Insights", screen.equals("analysis"), () -> goRoot("analysis")));
        View spacer = new View(this);
        spacer.setLayoutParams(lp(dp(56), dp(1)));
        nav.addView(spacer);
        nav.addView(navItem("👛", "Wallet", screen.equals("accounts"), () -> goRoot("accounts")));
        nav.addView(navItem("👤", "Profile", screen.equals("profile")
                || screen.equals("profiledetails")
                || screen.equals("profileedit"), () -> goRoot("profile")));
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-1, -2);
        np.leftMargin = dp(10); np.rightMargin = dp(10);
        np.topMargin = dp(20); np.bottomMargin = dp(10);
        outer.addView(nav, np);
        TextView centre = tv("+", 30, true, Color.parseColor("#3A2A00"));
        centre.setGravity(Gravity.CENTER);
        centre.setIncludeFontPadding(false);
        centre.setSingleLine(true);
        centre.setBackground(goldBg(999));
        centre.setElevation(dp(6));
        centre.setContentDescription(t("নতুন হিসাব যোগ করুন", "Add entry"));
        centre.setOnClickListener(v -> openAdd("expense", 0));
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(dp(56), dp(56));
        cp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        outer.addView(centre, cp);
        return outer;
    }
    View navItem(String icon, String label, boolean active, Runnable onClick) {
        LinearLayout l = col();
        l.setGravity(Gravity.CENTER);
        l.setLayoutParams(lpWeight());
        TextView i = tv(icon, 19, false, active ? GOLD2 : MUTED);
        i.setGravity(Gravity.CENTER);
        i.setSingleLine(true);
        TextView tx = tv(label, 11.5f, active, active ? GOLD2 : MUTED);
        tx.setGravity(Gravity.CENTER);
        tx.setSingleLine(true);
        tx.setEllipsize(android.text.TextUtils.TruncateAt.END);
        l.addView(i); l.addView(tx);
        if (active) {
            l.setBackground(roundBg(iconBg(), GOLD, 999));
            if (animOn()) {
                l.setScaleX(0.85f); l.setScaleY(0.85f);
                l.animate().scaleX(1f).scaleY(1f).setDuration(280).start();
            }
        }
        pad(l, 2, 4, 2, 4);
        l.setOnClickListener(v -> onClick.run());
        return l;
    }

    // ---------- lookups ----------
    Db.Account accountById(long id) {
        return id <= 0 ? null : db().getAccount(id);
    }
    String accountName(long id) {
        Db.Account a = accountById(id);
        return a == null ? t("(মুছে ফেলা খাতা)", "(deleted account)") : a.name;
    }
    Db.Category categoryById(long id) {
        return id <= 0 ? null : db().getCategory(id);
    }
    String categoryName(long id) {
        Db.Category c = categoryById(id);
        return c == null ? t("অন্যান্য", "Other") : c.name;
    }
    String categoryIcon(long id) {
        Db.Category c = categoryById(id);
        return c == null || c.icon == null || c.icon.isEmpty() ? "🏷️" : c.icon;
    }
    int categoryColor(long id, int fallback) {
        Db.Category c = categoryById(id);
        return c != null && c.color != 0 ? c.color : fallback;
    }
    /** BDT value without silent 1:1: a stored rate of exactly 1 on a
     *  foreign entry means "rate was missing" — use the live/cached
     *  rate instead of pretending 1 USD = 1 BDT. */
    double txnBdt(Db.Txn tx) {
        String cur = tx.currency == null ? "BDT" : tx.currency;
        if ("BDT".equalsIgnoreCase(cur)) return tx.amount;
        if (tx.rate > 0 && tx.rate != 1.0) return tx.amount * tx.rate;
        double live = rateFor(cur);
        return live > 0 ? tx.amount * live : tx.amount * Math.max(tx.rate, 0);
    }
    boolean txnRateMissing(Db.Txn tx) {
        String cur = tx.currency == null ? "BDT" : tx.currency;
        return !"BDT".equalsIgnoreCase(cur)
                && (tx.rate <= 0 || tx.rate == 1.0) && rateFor(cur) <= 0;
    }
    /** Amount expressed in an account's own currency. A foreign
     *  entry into a foreign account converts via BDT — it is NOT
     *  the BDT figure treated as foreign units (double conversion). */
    double amountInAccountCurrency(double amount, String fromCur,
                                   String acctCur) {
        String f = fromCur == null || fromCur.isEmpty() ? "BDT" : fromCur;
        String a = acctCur == null || acctCur.isEmpty() ? "BDT" : acctCur;
        if (f.equalsIgnoreCase(a)) return amount;
        double bdt;
        if ("BDT".equalsIgnoreCase(f)) bdt = amount;
        else {
            double rf = rateFor(f);
            if (rf <= 0) return 0; // unrated: excluded, warning shown
            bdt = amount * rf;
        }
        if ("BDT".equalsIgnoreCase(a)) return bdt;
        double ra = rateFor(a);
        return ra > 0 ? bdt / ra : 0;
    }
    double txnDeltaOwnCorrect(Db.Txn tx, Db.Account a) {
        String txCur = tx.currency == null ? "BDT" : tx.currency;
        String acctCur = a.currency == null ? "BDT" : a.currency;
        if (txCur.equalsIgnoreCase(acctCur)) return tx.amount;
        double bdt = txnBdt(tx);
        if ("BDT".equalsIgnoreCase(acctCur)) return bdt;
        double ra = rateFor(acctCur);
        return ra > 0 ? bdt / ra : 0;
    }
    /** Balances in each account's own currency, one pass, cached
     *  per render (Db.accountBalance double-converts foreign
     *  entries into foreign accounts). */
    HashMap<Long, Double> accountBalancesOwn() {
        if (balanceCache != null) return balanceCache;
        HashMap<Long, Db.Account> byId = new HashMap<>();
        HashMap<Long, Double> out = new HashMap<>();
        for (Db.Account a : db().listAccounts()) {
            byId.put(a.id, a);
            out.put(a.id, a.opening);
        }
        for (Db.Txn tx : db().listTxns()) {
            Db.Account src = byId.get(tx.accountId);
            if ("transfer".equals(tx.type)) {
                if (src != null) out.put(src.id,
                        out.get(src.id) - txnDeltaOwnCorrect(tx, src));
                Db.Account dst = byId.get(tx.toAccountId);
                if (dst != null) {
                    double received;
                    if (tx.toAmount > 0) {
                        String toCur = tx.toCurrency == null
                                || tx.toCurrency.isEmpty()
                                ? (dst.currency == null ? "BDT" : dst.currency)
                                : tx.toCurrency;
                        received = amountInAccountCurrency(tx.toAmount,
                                toCur, dst.currency);
                    } else received = txnDeltaOwnCorrect(tx, dst);
                    out.put(dst.id, out.get(dst.id) + received);
                }
            } else if (src != null) {
                double d = txnDeltaOwnCorrect(tx, src);
                out.put(src.id, out.get(src.id)
                        + ("income".equals(tx.type) ? d : -d));
            }
        }
        balanceCache = out;
        return out;
    }
    double accountBalanceOwn(Db.Account a) {
        if (a == null) return 0;
        Double v = accountBalancesOwn().get(a.id);
        return v == null ? a.opening : v;
    }
    boolean isOtherCategory(Db.Category c) {
        if (c == null || c.name == null) return false;
        String n = c.name.trim();
        return n.equals("অন্যান্য") || n.equals("অন্যান্য আয়")
                || n.equalsIgnoreCase("Other") || n.equalsIgnoreCase("Other Income");
    }
    /** 'Other' + custom name -> find or create that category, return its id. */
    /** Actual custom categories (non-default names) — deleting one
     *  frees a slot again (audit fix; old counter never decremented). */
    int customCategoryCount() {
        java.util.Set<String> defaults = new java.util.HashSet<>(
                java.util.Arrays.asList("খাবার","বাজার","যাতায়াত","বাসা ভাড়া",
                "বিল","মোবাইল ও ইন্টারনেট","চিকিৎসা","শিক্ষা","পোশাক","কেনাকাটা",
                "বিনোদন","পরিবার","দান ও যাকাত","ঋণ পরিশোধ","অন্যান্য","বেতন",
                "ব্যবসা","ফ্রিল্যান্স","ভাড়া আয়","বিনিয়োগ লাভ","উপহার","অন্যান্য আয়"));
        int n = 0;
        for (String type : new String[]{"expense", "income"})
            for (Db.Category c : db().listCategories(type))
                if (c.name == null || !defaults.contains(c.name.trim())) n++;
        return n;
    }
    long resolveCustomCategory(String name, String type) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) return 0;
        for (Db.Category c : db().listCategories(type))
            if (c.name != null && c.name.trim().equalsIgnoreCase(n)) return c.id;
        // v1.9: "Other — write your own" must not bypass the free
        // 10-custom-category limit (caller keeps the Other category).
        if (!isGold() && customCategoryCount() >= 10) return 0;
        Db.Category cat = new Db.Category();
        cat.name = n;
        cat.icon = "income".equals(type) ? "💰" : "📦";
        cat.type = type;
        cat.color = 0xFF78716C;
        long id = db().addCategory(cat);
        sp().edit().putInt("custom_cat_count",
                sp().getInt("custom_cat_count", 0) + 1).apply();
        return id;
    }
    String accountTypeLabel(String type) {
        if (type == null) return t("অন্যান্য", "Other");
        if (type.startsWith("other:") && type.length() > 6)
            return type.substring(6);
        switch (type) {
            case "cash": return t("নগদ (Cash)", "Cash");
            case "bank": return t("ব্যাংক (Bank)", "Bank");
            case "mobile": return t("মোবাইল ব্যাংকিং", "Mobile Banking");
            case "card": return t("কার্ড (Card)", "Card");
            case "wallet": return t("ওয়ালেট (Wallet)", "Wallet");
            case "exchange": return t("ডিজিটাল এক্সচেঞ্জ (Digital Exchange)", "Digital Exchange");
            default: return t("অন্যান্য", "Other");
        }
    }
    String accountTypeIcon(String type) {
        if (type == null || type.startsWith("other")) return "🧾";
        switch (type) {
            case "cash": return "💵";
            case "bank": return "🏦";
            case "mobile": return "📱";
            case "card": return "💳";
            case "wallet": return "👛";
            case "exchange": return "🪙";
            default: return "🧾";
        }
    }
    /** Brand badge drawn in-app (initial + brand colour, no logo files).
        Returns {initial, bgHex, brandName} or null. Detects Bangla/English. */
    final HashMap<String, String[]> brandCache = new HashMap<>();
    String[] brandFor(String name, String type) {
        String n = ((name == null ? "" : name) + " " + (type == null ? "" : type))
                .toLowerCase(Locale.US);
        if (brandCache.containsKey(n)) return brandCache.get(n);
        String[] result = brandForUncached(n);
        if (brandCache.size() > 400) brandCache.clear();
        brandCache.put(n, result);
        return result;
    }
    final HashMap<String, java.util.regex.Pattern> brandPatterns =
            new HashMap<>();
    java.util.regex.Pattern brandPattern(String regex) {
        java.util.regex.Pattern pat = brandPatterns.get(regex);
        if (pat == null) {
            pat = java.util.regex.Pattern.compile(regex);
            brandPatterns.put(regex, pat);
        }
        return pat;
    }
    String[] brandForUncached(String n) {
        String[][] brands = {
            {"bkash|বিকাশ", "b", "#E2136E", "bKash", "bkash"},
            {"nagad|নগদ", "N", "#EE4023", "Nagad", "nagad"},
            {"rocket|রকেট", "R", "#8C3494", "Rocket", "rocket"},
            {"upay|উপায়", "U", "#FFC72C", "Upay", "upay"},
            {"dbbl|dutch.bangla|ডাচ", "D", "#007A3D", "DBBL", "dbbl"},
            {"brac|ব্র্যাক", "B", "#0057A8", "BRAC Bank", "brac"},
            {"city bank|সিটি ব্যাংক", "C", "#ED1C24", "City Bank", "city"},
            {"eastern|ইস্টার্ন", "E", "#00843D", "Eastern Bank", "eastern"},
            {"sibl|social islami|সোশ্যাল", "S", "#009444", "Social Islami Bank", "socialislami"},
            {"global islami|গ্লোবাল ইসলামী", "G", "#009444", "Global Islami Bank", ""},
            {"shahjalal|শাহজালাল", "SJ", "#009444", "Shahjalal Islami Bank", ""},
            {"al.?arafah|আল-আরাফাহ", "AA", "#009444", "Al-Arafah Islami Bank", ""},
            {"fsibl|first security|ফার্স্ট সিকিউরিটি", "FS", "#0057A8", "First Security Islami Bank", ""},
            {"islami|ইসলামী", "I", "#009444", "Islami Bank", "islami"},
            {"pubali|পূবালী", "P", "#F26522", "Pubali Bank", "pubali"},
            {"sonali|সোনালী", "S", "#FFC72C", "Sonali Bank", "sonali"},
            {"janata|জনতা", "J", "#005EB8", "Janata Bank", "janata"},
            {"agrani|অগ্রণী", "A", "#009444", "Agrani Bank", "agrani"},
            {"rupali|রূপালী", "R", "#00A651", "Rupali Bank", "rupali"},
            {"mutual|mtb|মিউচুয়াল", "M", "#003DA5", "Mutual Trust Bank", "mtb"},
            {"prime bank|প্রাইম", "P", "#0072BC", "Prime Bank", "prime"},
            {"bank asia|ব্যাংক এশিয়া", "BA", "#ED1C24", "Bank Asia", "bankasia"},
            {"ific|আইএফআইসি", "I", "#ED1C24", "IFIC Bank", "ific"},
            {"ucbl|united commercial|ইউসিবি", "U", "#003087", "UCB", "ucb"},
            {"southeast|সাউথইস্ট", "SE", "#0057A8", "Southeast Bank", "southeast"},
            {"trust bank|ট্রাস্ট", "T", "#007A3D", "Trust Bank", ""},
            {"standard chartered", "SC", "#0072AA", "Standard Chartered", ""},
            {"hsbc", "H", "#DB0011", "HSBC", ""},
            {"exim|এক্সিম", "EX", "#0057A8", "EXIM Bank", "exim"},
            {"one bank|ওয়ান ব্যাংক", "1", "#ED1C24", "ONE Bank", "onebank"},
            {"premier|প্রিমিয়ার", "P", "#0057A8", "Premier Bank", ""},
            {"mercantile|মার্কেন্টাইল", "M", "#007A3D", "Mercantile Bank", ""},
            {"nrb|এনআরবি", "NRB", "#0057A8", "NRB Bank", "nrb"},
            {"meghna|মেঘনা", "M", "#F26522", "Meghna Bank", ""},
            {"modhumoti|মধুমতি", "M", "#009444", "Modhumoti Bank", "modhumoti"},
            {"midland|মিডল্যান্ড", "M", "#ED1C24", "Midland Bank", "midland"},
            {"jamuna|যমুনা", "J", "#0057A8", "Jamuna Bank", "jamuna"},
            {"padma|পদ্মা", "P", "#ED1C24", "Padma Bank", ""},
            {"union bank|ইউনিয়ন", "U", "#0057A8", "Union Bank", ""},
            {"bengal commercial|বেঙ্গল", "B", "#007A3D", "Bengal Commercial Bank", ""},
            {"community bank|কমিউনিটি", "C", "#0057A8", "Community Bank", ""},
            {"citizens|সিটিজেনস", "C", "#007A3D", "Citizens Bank", ""},
            {"basic bank|বেসিক", "B", "#0057A8", "BASIC Bank", ""},
            {"bangladesh bank|বাংলাদেশ ব্যাংক", "BB", "#006A4E", "Bangladesh Bank", ""},
            {"krishi|কৃষি", "K", "#009444", "Bangladesh Krishi Bank", ""},
            {"ansar|আনসার", "A", "#007A3D", "Ansar-VDP Bank", ""},
            {"probashi|প্রবাসী", "P", "#0057A8", "Probashi Kallyan Bank", ""},
            {"karmasangsthan|কর্মসংস্থান", "K", "#009444", "Karmasangsthan Bank", ""},
            {"rajshahi krishi|রাজশাহী কৃষি", "R", "#009444", "Rajshahi Krishi Bank", ""},
            {"dhaka bank|ঢাকা ব্যাংক", "D", "#0057A8", "Dhaka Bank", "dhaka"},
            {"national bank of pakistan|ন্যাশনাল ব্যাংক অব পাকিস্তান", "NBP", "#009444", "National Bank of Pakistan", ""},
            {"national bank|ন্যাশনাল", "N", "#ED1C24", "National Bank", ""},
            {"uttara bank|উত্তরা", "U", "#007A3D", "Uttara Bank", "uttara"},
            {"ab bank|এবি ব্যাংক", "AB", "#ED1C24", "AB Bank", "abbank"},
            {"standard bank|স্ট্যান্ডার্ড ব্যাংক", "S", "#007A3D", "Standard Bank", ""},
            {"simanto|সীমান্ত", "S", "#0057A8", "Simanto Bank", ""},
            {"police|পুলিশ", "P", "#003087", "Community Bank", ""},
            {"surecash|শিওরক্যাশ", "S", "#00A651", "SureCash", ""},
            {"t.?cash|টিক্যাশ", "T", "#007A3D", "T-Cash", ""},
            {"mycash", "M", "#007A3D", "MyCash", ""},
            {"ok wallet", "OK", "#ED1C24", "OK Wallet", ""},
            {"cellfin", "C", "#009444", "CellFin", ""},
            {"visa", "VISA", "#1A1F71", "Visa", ""},
            {"mastercard|master card", "MC", "#EB001B", "Mastercard", ""},
            {"payoneer|পেওনিয়ার", "P", "#FF4800", "Payoneer", ""},
            {"wise|ওয়াইজ", "W", "#00B9A3", "Wise", ""},
            {"paypal|পেপ্যাল", "PP", "#003087", "PayPal", ""},
            {"skrill|স্ক্রিল", "S", "#862165", "Skrill", ""},
            {"neteller|নেটেলার", "N", "#8DC63F", "Neteller", ""},
            {"trust wallet|ট্রাস্ট ওয়ালেট", "TW", "#3375BB", "Trust Wallet", ""},
            {"metamask|মেটামাস্ক", "MM", "#E2761B", "MetaMask", ""},
            {"binance|বাইনান্স", "B", "#F0B90B", "Binance", "binance"},
            {"coinbase|কয়েনবেস", "C", "#0052FF", "Coinbase", "coinbase"},
            {"kraken|ক্র্যাকেন", "K", "#5741D9", "Kraken", "kraken"},
            {"bybit|বাইবিট", "B", "#17181E", "Bybit", "bybit"},
            {"okx|ওকেএক্স", "O", "#000000", "OKX", "okx"},
            {"kucoin|কুকয়েন", "K", "#24AE8F", "KuCoin", "kucoin"},
            {"gate\\.io|gateio|গেট", "G", "#2354E6", "Gate.io", "gateio"},
            {"mexc|এমইএক্সসি", "M", "#1972E2", "MEXC", "mexc"},
            {"bitget|বিটগেট", "B", "#00F0FF", "Bitget", "bitget"},
            {"htx|huobi|এইচটিএক্স", "H", "#1B5AF9", "HTX", "htx"},
        };
        for (String[] b : brands)
            if (brandPattern(b[0]).matcher(n).find())
                return new String[]{b[1], b[2], b[3], b.length > 4 ? b[4] : ""};
        return null;
    }
    View brandBadge(String initial, String colorHex, String logoKey, int sizeDp) {
        if (logoKey != null && !logoKey.isEmpty()) {
            int res = getResources().getIdentifier("logo_" + logoKey,
                    "drawable", getPackageName());
            if (res != 0) {
                FrameLayout f = new FrameLayout(this);
                f.setLayoutParams(lp(dp(sizeDp), dp(sizeDp)));
                f.setBackground(roundBg(Color.WHITE, GOLD, 12));
                ImageView iv = new ImageView(this);
                iv.setImageResource(res);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setPadding(dp(3), dp(3), dp(3), dp(3));
                f.addView(iv, new FrameLayout.LayoutParams(-1, -1));
                return f;
            }
        }
        TextView v = tv(initial, initial.length() > 2 ? 10 : initial.length() > 1 ? 13 : 19,
                true, Color.WHITE);
        v.setGravity(Gravity.CENTER);
        v.setLayoutParams(lp(dp(sizeDp), dp(sizeDp)));
        int bg;
        try { bg = Color.parseColor(colorHex); } catch (Exception e) { bg = ACCENT; }
        v.setBackground(roundBg(bg, GOLD, 14));
        return v;
    }
    View accountBadge(Db.Account a, int sizeDp) {
        // "নগদ" means cash as well as Nagad — a Cash account must
        // never wear the Nagad logo.
        if ("cash".equals(a.type)) return goldCircle(accountTypeIcon(a.type), sizeDp);
        String probe = (a.name == null ? "" : a.name) + " "
                + (a.cardType == null ? "" : a.cardType);
        String[] br = brandFor(probe, a.type);
        if (br == null) return goldCircle(accountTypeIcon(a.type), sizeDp);
        return brandBadge(br[0], br[1], br.length > 3 ? br[3] : "", sizeDp);
    }
    // {English, Bangla, logoKey, initial, colour, groupBn, groupEn}
    static final String[][] BANKS_BD = {
        {"Sonali Bank","সোনালী ব্যাংক","sonali","S","#FFC72C","সরকারি","Government"},
        {"Janata Bank","জনতা ব্যাংক","janata","J","#005EB8","সরকারি","Government"},
        {"Agrani Bank","অগ্রণী ব্যাংক","agrani","A","#009444","সরকারি","Government"},
        {"Rupali Bank","রূপালী ব্যাংক","rupali","R","#00A651","সরকারি","Government"},
        {"BASIC Bank","বেসিক ব্যাংক","","B","#0057A8","সরকারি","Government"},
        {"Bangladesh Development Bank","বাংলাদেশ ডেভেলপমেন্ট ব্যাংক","","BD","#007A3D","সরকারি","Government"},
        {"Bangladesh Krishi Bank","বাংলাদেশ কৃষি ব্যাংক","","K","#009444","বিশেষায়িত","Specialised"},
        {"Rajshahi Krishi Unnayan Bank","রাজশাহী কৃষি উন্নয়ন ব্যাংক","","R","#009444","বিশেষায়িত","Specialised"},
        {"Ansar-VDP Unnayan Bank","আনসার-ভিডিপি উন্নয়ন ব্যাংক","","A","#007A3D","বিশেষায়িত","Specialised"},
        {"Karmasangsthan Bank","কর্মসংস্থান ব্যাংক","","K","#009444","বিশেষায়িত","Specialised"},
        {"Probashi Kallyan Bank","প্রবাসী কল্যাণ ব্যাংক","","P","#0057A8","বিশেষায়িত","Specialised"},
        {"Palli Sanchay Bank","পল্লী সঞ্চয় ব্যাংক","","P","#009444","বিশেষায়িত","Specialised"},
        {"AB Bank","এবি ব্যাংক","abbank","AB","#ED1C24","বেসরকারি","Private"},
        {"Bank Asia","ব্যাংক এশিয়া","bankasia","BA","#ED1C24","বেসরকারি","Private"},
        {"BRAC Bank","ব্র্যাক ব্যাংক","brac","B","#0057A8","বেসরকারি","Private"},
        {"City Bank","সিটি ব্যাংক","city","C","#ED1C24","বেসরকারি","Private"},
        {"Dhaka Bank","ঢাকা ব্যাংক","dhaka","D","#0057A8","বেসরকারি","Private"},
        {"Dutch-Bangla Bank (DBBL)","ডাচ্‌-বাংলা ব্যাংক","dbbl","D","#007A3D","বেসরকারি","Private"},
        {"Eastern Bank","ইস্টার্ন ব্যাংক","eastern","E","#00843D","বেসরকারি","Private"},
        {"IFIC Bank","আইএফআইসি ব্যাংক","ific","I","#ED1C24","বেসরকারি","Private"},
        {"Jamuna Bank","যমুনা ব্যাংক","jamuna","J","#0057A8","বেসরকারি","Private"},
        {"Meghna Bank","মেঘনা ব্যাংক","","M","#F26522","বেসরকারি","Private"},
        {"Mercantile Bank","মার্কেন্টাইল ব্যাংক","","M","#007A3D","বেসরকারি","Private"},
        {"Midland Bank","মিডল্যান্ড ব্যাংক","midland","M","#ED1C24","বেসরকারি","Private"},
        {"Modhumoti Bank","মধুমতি ব্যাংক","modhumoti","M","#009444","বেসরকারি","Private"},
        {"Mutual Trust Bank (MTB)","মিউচুয়াল ট্রাস্ট ব্যাংক","mtb","M","#003DA5","বেসরকারি","Private"},
        {"National Bank","ন্যাশনাল ব্যাংক","","N","#ED1C24","বেসরকারি","Private"},
        {"NRB Bank","এনআরবি ব্যাংক","nrb","NRB","#0057A8","বেসরকারি","Private"},
        {"NRBC Bank","এনআরবিসি ব্যাংক","","NRBC","#007A3D","বেসরকারি","Private"},
        {"ONE Bank","ওয়ান ব্যাংক","onebank","1","#ED1C24","বেসরকারি","Private"},
        {"Padma Bank","পদ্মা ব্যাংক","","P","#ED1C24","বেসরকারি","Private"},
        {"Premier Bank","প্রিমিয়ার ব্যাংক","","P","#0057A8","বেসরকারি","Private"},
        {"Prime Bank","প্রাইম ব্যাংক","prime","P","#0072BC","বেসরকারি","Private"},
        {"Pubali Bank","পূবালী ব্যাংক","pubali","P","#F26522","বেসরকারি","Private"},
        {"Shimanto Bank","সীমান্ত ব্যাংক","","S","#0057A8","বেসরকারি","Private"},
        {"Southeast Bank","সাউথইস্ট ব্যাংক","southeast","SE","#0057A8","বেসরকারি","Private"},
        {"Standard Bank","স্ট্যান্ডার্ড ব্যাংক","","S","#007A3D","বেসরকারি","Private"},
        {"Trust Bank","ট্রাস্ট ব্যাংক","","T","#007A3D","বেসরকারি","Private"},
        {"United Commercial Bank (UCB)","ইউনাইটেড কমার্শিয়াল ব্যাংক","ucb","U","#003087","বেসরকারি","Private"},
        {"Uttara Bank","উত্তরা ব্যাংক","uttara","U","#007A3D","বেসরকারি","Private"},
        {"Bengal Commercial Bank","বেঙ্গল কমার্শিয়াল ব্যাংক","","B","#007A3D","বেসরকারি","Private"},
        {"Citizens Bank","সিটিজেনস ব্যাংক","","C","#007A3D","বেসরকারি","Private"},
        {"Community Bank Bangladesh","কমিউনিটি ব্যাংক বাংলাদেশ","","C","#0057A8","বেসরকারি","Private"},
        {"Islami Bank Bangladesh","ইসলামী ব্যাংক বাংলাদেশ","islami","I","#009444","ইসলামী","Islamic"},
        {"Al-Arafah Islami Bank","আল-আরাফাহ ইসলামী ব্যাংক","","AA","#009444","ইসলামী","Islamic"},
        {"EXIM Bank","এক্সিম ব্যাংক","exim","EX","#0057A8","ইসলামী","Islamic"},
        {"First Security Islami Bank","ফার্স্ট সিকিউরিটি ইসলামী ব্যাংক","","FS","#0057A8","ইসলামী","Islamic"},
        {"Global Islami Bank","গ্লোবাল ইসলামী ব্যাংক","","G","#009444","ইসলামী","Islamic"},
        {"Shahjalal Islami Bank","শাহজালাল ইসলামী ব্যাংক","","SJ","#009444","ইসলামী","Islamic"},
        {"Social Islami Bank","সোশ্যাল ইসলামী ব্যাংক","socialislami","S","#009444","ইসলামী","Islamic"},
        {"Standard Chartered Bangladesh","স্ট্যান্ডার্ড চার্টার্ড বাংলাদেশ","","SC","#0072AA","বিদেশি","Foreign"},
        {"HSBC Bangladesh","এইচএসবিসি বাংলাদেশ","","H","#DB0011","বিদেশি","Foreign"},
        {"Citibank N.A. Bangladesh","সিটিব্যাংক বাংলাদেশ","","C","#2557D6","বিদেশি","Foreign"},
        {"Commercial Bank of Ceylon","কমার্শিয়াল ব্যাংক অব সিলন","","CBC","#0057A8","বিদেশি","Foreign"},
        {"Habib Bank Bangladesh","হাবিব ব্যাংক বাংলাদেশ","","H","#007A3D","বিদেশি","Foreign"},
        {"National Bank of Pakistan Bangladesh","ন্যাশনাল ব্যাংক অব পাকিস্তান বাংলাদেশ","","NBP","#009444","বিদেশি","Foreign"},
        {"State Bank of India Bangladesh","স্টেট ব্যাংক অব ইন্ডিয়া বাংলাদেশ","","SBI","#0057A8","বিদেশি","Foreign"},
        {"Woori Bank Bangladesh","উরি ব্যাংক বাংলাদেশ","","W","#003DA5","বিদেশি","Foreign"},
        {"Bank Alfalah Bangladesh","ব্যাংক আলফালাহ বাংলাদেশ","","BA","#ED1C24","বিদেশি","Foreign"},
    };
    static final String[][] MOBILE_BD = {
        {"bKash","বিকাশ","bkash","b","#E2136E","মোবাইল ব্যাংকিং","Mobile Banking"},
        {"Nagad","নগদ","nagad","N","#EE4023","মোবাইল ব্যাংকিং","Mobile Banking"},
        {"Rocket","রকেট","rocket","R","#8C3494","মোবাইল ব্যাংকিং","Mobile Banking"},
        {"Upay","উপায়","upay","U","#FFC72C","মোবাইল ব্যাংকিং","Mobile Banking"},
        {"SureCash","শিওরক্যাশ","","S","#00A651","মোবাইল ব্যাংকিং","Mobile Banking"},
        {"T-Cash","টিক্যাশ","","T","#007A3D","মোবাইল ব্যাংকিং","Mobile Banking"},
        {"MyCash","মাইক্যাশ","","M","#007A3D","মোবাইল ব্যাংকিং","Mobile Banking"},
        {"OK Wallet","ওকে ওয়ালেট","","OK","#ED1C24","মোবাইল ব্যাংকিং","Mobile Banking"},
        {"CellFin","সেলফিন","","C","#009444","মোবাইল ব্যাংকিং","Mobile Banking"},
        {"Hello","হ্যালো","","H","#ED1C24","মোবাইল ব্যাংকিং","Mobile Banking"},
    };
    static final String[][] EXCHANGES = {
        {"Binance","বাইনান্স","binance","B","#F0B90B","ডিজিটাল এক্সচেঞ্জ","Digital Exchange"},
        {"Coinbase","কয়েনবেস","coinbase","C","#0052FF","ডিজিটাল এক্সচেঞ্জ","Digital Exchange"},
        {"Kraken","ক্র্যাকেন","kraken","K","#5741D9","ডিজিটাল এক্সচেঞ্জ","Digital Exchange"},
        {"Bybit","বাইবিট","bybit","B","#17181E","ডিজিটাল এক্সচেঞ্জ","Digital Exchange"},
        {"OKX","ওকেএক্স","okx","O","#000000","ডিজিটাল এক্সচেঞ্জ","Digital Exchange"},
        {"KuCoin","কুকয়েন","kucoin","K","#24AE8F","ডিজিটাল এক্সচেঞ্জ","Digital Exchange"},
        {"Gate.io","গেট.আইও","gateio","G","#2354E6","ডিজিটাল এক্সচেঞ্জ","Digital Exchange"},
        {"MEXC","এমইএক্সসি","mexc","M","#1972E2","ডিজিটাল এক্সচেঞ্জ","Digital Exchange"},
        {"Bitget","বিটগেট","bitget","B","#00C9D6","ডিজিটাল এক্সচেঞ্জ","Digital Exchange"},
        {"HTX","এইচটিএক্স","htx","H","#1B5AF9","ডিজিটাল এক্সচেঞ্জ","Digital Exchange"},
    };
    static final String[][] WALLETS = {
        {"Payoneer","পেওনিয়ার","","P","#FF4800","ডিজিটাল ওয়ালেট","Digital Wallet"},
        {"Wise","ওয়াইজ","","W","#00B9A3","ডিজিটাল ওয়ালেট","Digital Wallet"},
        {"PayPal","পেপ্যাল","","PP","#003087","ডিজিটাল ওয়ালেট","Digital Wallet"},
        {"Skrill","স্ক্রিল","","S","#862165","ডিজিটাল ওয়ালেট","Digital Wallet"},
        {"Neteller","নেটেলার","","N","#8DC63F","ডিজিটাল ওয়ালেট","Digital Wallet"},
        {"Trust Wallet","ট্রাস্ট ওয়ালেট","","TW","#3375BB","ক্রিপ্টো ওয়ালেট","Crypto Wallet"},
        {"MetaMask","মেটামাস্ক","","MM","#E2761B","ক্রিপ্টো ওয়ালেট","Crypto Wallet"},
    };
    interface BrandCb { void picked(String[] entry); }
    void brandPicker(String kind, BrandCb cb) {
        String[][] all = "bank".equals(kind) ? BANKS_BD
                : "exchange".equals(kind) ? EXCHANGES
                : "wallet".equals(kind) ? WALLETS : MOBILE_BD;
        LinearLayout box = col(); pad(box, 18, 8, 18, 0);
        EditText search = input(t("🔎 বাংলা বা English-এ খুঁজুন", "🔎 Search Bangla or English"),
                "", false);
        box.addView(search, lpW());
        gap(box, 8);
        ScrollView sv = new ScrollView(this);
        LinearLayout list = col();
        sv.addView(list);
        box.addView(sv, new LinearLayout.LayoutParams(-1, dp(430)));
        AppDialog dlg = appDialog("bank".equals(kind)
                        ? t("🏦 ব্যাংক বেছে নিন", "🏦 Choose a bank")
                        : "exchange".equals(kind)
                                ? t("🪙 ডিজিটাল এক্সচেঞ্জ বেছে নিন", "🪙 Choose a digital exchange")
                                : "wallet".equals(kind)
                                        ? t("👛 ওয়ালেট বেছে নিন", "👛 Choose a wallet")
                                        : t("📱 মোবাইল ব্যাংকিং বেছে নিন", "📱 Choose mobile banking"),
                box, null, null, t("বাতিল", "Cancel"), null, null, null);
        Runnable build = () -> {
            list.removeAllViews();
            String q = search.getText().toString().trim().toLowerCase(Locale.US);
            int shown = 0;
            for (String[] e : all) {
                String hay = (e[0] + " " + e[1] + " " + e[5] + " " + e[6])
                        .toLowerCase(Locale.US);
                if (!q.isEmpty() && !hay.contains(q)) continue;
                shown++;
                LinearLayout line = row();
                LinearLayout.LayoutParams lp2 = lpW();
                lp2.topMargin = dp(5); lp2.bottomMargin = dp(5);
                line.setLayoutParams(lp2);
                line.setBackground(roundBg(BG, BORDER, 14));
                pad(line, 10, 8, 10, 8);
                line.addView(brandBadge(e[3], e[4], e[2], 46));
                gapH(line, 11);
                LinearLayout mid = col();
                mid.addView(tv(bn() ? e[1] : e[0], 14.5f, true, TEXT));
                mid.addView(tv((bn() ? e[0] : e[1]) + " • " + (bn() ? e[5] : e[6]),
                        11.5f, false, MUTED));
                line.addView(mid, lpWeight());
                line.addView(tv("›", 20, true, GOLD2));
                line.setOnClickListener(v -> { dlg.dismiss(); cb.picked(e); });
                list.addView(line);
            }
            if (shown == 0)
                list.addView(tv(t("কিছু পাওয়া যায়নি। অন্য নামে খুঁজুন, বা নিচে নিজের নাম লিখুন।",
                        "Nothing found. Try another name, or write your own below."),
                        12.5f, false, MUTED));
            gap(list, 8);
            Button other = btn(t("✏️ অন্যান্য (Custom) — নিজের নাম লিখুন",
                    "✏️ Other (Custom) — write your own name"), false);
            other.setOnClickListener(v -> {
                dlg.dismiss();
                inputDialogChecked(t("✏️ অন্যান্য — নাম লিখুন", "✏️ Other — write the name"),
                        "", false, val -> {
                            String n = val.trim();
                            if (n.isEmpty()) return t("নাম লিখুন।", "Enter a name.");
                            cb.picked(new String[]{n, n, "", "🧾", "#78716C",
                                    "অন্যান্য", "Other"});
                            return null;
                        });
            });
            list.addView(other, lpW());
        };
        final Runnable[] buildPending = {null};
        search.addTextChangedListener(simpleWatcher(v -> {
            if (buildPending[0] != null)
                handler.removeCallbacks(buildPending[0]);
            buildPending[0] = () -> build.run();
            handler.postDelayed(buildPending[0], 180);
        }));
        build.run();
    }
    double totalBalanceBdt() {
        double sum = 0;
        for (Db.Account a : db().listAccounts()) {
            if (a.hidden != 0) continue;
            double bal = accountBalanceOwn(a);
            String cur = a.currency == null ? "BDT" : a.currency;
            if ("BDT".equals(cur)) sum += bal;
            else {
                double r = rateFor(cur);
                if (r > 0) sum += bal * r;
            }
        }
        return sum;
    }
    boolean hasUnratedForeignAccount() {
        for (Db.Account a : db().listAccounts()) {
            if (a.hidden != 0) continue;
            String cur = a.currency == null ? "BDT" : a.currency;
            if (!"BDT".equals(cur) && rateFor(cur) <= 0) return true;
        }
        return false;
    }
    /** Net BDT effect of each day's entries on the displayed total
     *  (visible accounts only, current/cached FX rates). Income adds,
     *  expense subtracts; a transfer between two visible accounts is
     *  normally neutral, while a transfer to/from a hidden account or
     *  a cross-currency conversion difference changes the shown total.
     *  Opening balances are not entries, so they never invent PNL. */
    HashMap<String, Double> dailyNetBdt() {
        HashMap<Long, Db.Account> visible = new HashMap<>();
        HashMap<Long, Double> rates = new HashMap<>();
        for (Db.Account a : db().listAccounts()) {
            if (a.hidden != 0) continue;
            visible.put(a.id, a);
            String cur = a.currency == null ? "BDT" : a.currency;
            rates.put(a.id, "BDT".equals(cur) ? 1.0 : rateFor(cur));
        }
        HashMap<String, Double> out = new HashMap<>();
        for (Db.Txn tx : db().listTxns()) {
            String day = iso(tx.date);
            if (day.isEmpty()) continue;
            double effect = 0;
            Db.Account src = visible.get(tx.accountId);
            if ("transfer".equals(tx.type)) {
                if (src != null && rates.get(src.id) > 0)
                    effect -= txnDeltaOwn(tx, src) * rates.get(src.id);
                Db.Account dst = visible.get(tx.toAccountId);
                if (dst != null && rates.get(dst.id) > 0) {
                    double received;
                    if (tx.toAmount > 0) {
                        String toCur = tx.toCurrency == null
                                || tx.toCurrency.isEmpty()
                                ? (dst.currency == null ? "BDT" : dst.currency)
                                : tx.toCurrency;
                        received = amountInAccountCurrency(tx.toAmount,
                                toCur, dst.currency);
                    } else received = txnDeltaOwn(tx, dst);
                    effect += received * rates.get(dst.id);
                }
            } else if (src != null && rates.get(src.id) > 0) {
                double delta = txnDeltaOwn(tx, src) * rates.get(src.id);
                effect += "income".equals(tx.type) ? delta : -delta;
            }
            if (effect != 0) out.put(day, out.getOrDefault(day, 0.0) + effect);
        }
        return out;
    }
    /** Entry amount in the account's own currency, matching Db's
     *  accountBalance convention for foreign-currency entries. */
    double txnDeltaOwn(Db.Txn tx, Db.Account a) {
        return txnDeltaOwnCorrect(tx, a);
    }
    /** End-of-day displayed totals for the last {@code days} days,
     *  reconstructed from entry dates at current/cached FX rates.
     *  The last point is exactly today's displayed total. */
    double[] totalTrendBdt(double currentTotal,
            HashMap<String, Double> dailyNet, int days) {
        double[] values = new double[days];
        String today = today();
        for (int i = 0; i < days; i++) {
            String day = addDays(today, i - (days - 1));
            double after = 0;
            for (HashMap.Entry<String, Double> e : dailyNet.entrySet())
                if (e.getKey().compareTo(day) > 0
                        && e.getKey().compareTo(today) <= 0)
                    after += e.getValue();
            values[i] = currentTotal - after;
        }
        return values;
    }
    /** Small yellow balance-trend sparkline (reference-style). When
     *  balances are hidden it draws a flat muted line so the shape
     *  cannot leak the hidden amounts. */
    class SparklineView extends View {
        final double[] vals;
        final boolean hidden;
        SparklineView(double[] vals, boolean hidden) {
            super(MainActivity.this);
            this.vals = vals;
            this.hidden = hidden;
            setLayoutParams(lp(dp(88), dp(44)));
            setContentDescription(hidden
                    ? t("Balance লুকানো আছে", "Balance hidden")
                    : t("শেষ ১৪ দিনের মোট মূল্যের graph",
                            "Total value trend, last 14 days"));
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float left = dp(3), right = getWidth() - dp(3);
            float top = dp(5), bottom = getHeight() - dp(5);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            if (hidden || vals == null || vals.length == 0) {
                p.setColor(Color.parseColor("#7C8698"));
                p.setStrokeWidth(dp(1.6f));
                p.setPathEffect(new android.graphics.DashPathEffect(
                        new float[]{dp(4), dp(4)}, 0));
                float mid = (top + bottom) / 2f;
                c.drawLine(left, mid, right, mid, p);
                return;
            }
            double min = vals[0], max = vals[0];
            for (double v : vals) {
                min = Math.min(min, v);
                max = Math.max(max, v);
            }
            double range = max - min;
            android.graphics.Path line = new android.graphics.Path();
            for (int i = 0; i < vals.length; i++) {
                float x = vals.length == 1 ? right
                        : left + (right - left) * i / (vals.length - 1f);
                float y = range <= 0 ? (top + bottom) / 2f
                        : (float) (bottom - (vals[i] - min) / range
                                * (bottom - top));
                if (i == 0) line.moveTo(x, y); else line.lineTo(x, y);
            }
            // Soft yellow wash under the line, then the yellow line itself.
            android.graphics.Path fill = new android.graphics.Path(line);
            fill.lineTo(right, bottom);
            fill.lineTo(left, bottom);
            fill.close();
            Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG);
            fp.setStyle(Paint.Style.FILL);
            fp.setColor(Color.parseColor("#26FACC15"));
            c.drawPath(fill, fp);
            p.setColor(Color.parseColor("#FACC15"));
            p.setStrokeWidth(dp(2f));
            c.drawPath(line, p);
        }
    }
    /** Reference-style amount: symbol + two decimals, converted from
     *  BDT into the chosen display currency at its cached/live rate. */
    String formatTotalValue(double bdt, String cur, boolean signed) {
        double rate = "BDT".equals(cur) ? 1.0 : rateFor(cur);
        if (rate <= 0) { cur = "BDT"; rate = 1.0; } // never label BDT as $
        double value = bdt / rate;
        String sign = value < 0 ? "-" : signed ? "+" : "";
        java.text.DecimalFormat df = new java.text.DecimalFormat(
                "#,##0.00", new java.text.DecimalFormatSymbols(Locale.US));
        String symbol;
        switch (cur) {
            case "BDT": symbol = "৳"; break;
            case "USD": symbol = "$"; break;
            case "USDT": symbol = "₮"; break;
            case "EUR": symbol = "€"; break;
            case "GBP": symbol = "£"; break;
            case "INR": symbol = "₹"; break;
            case "JPY": symbol = "¥"; break;
            default: symbol = ""; break;
        }
        return sign + symbol + bnNum(df.format(Math.abs(value)));
    }
    /** Main-currency dropdown used by the total-value card and Settings.
     *  Gold gating for non-free/custom currencies is unchanged. */
    void pickMainCurrency() {
        java.util.List<String> codes = new java.util.ArrayList<>();
        for (CurrencyRates.Cur cc : CurrencyRates.list(this)) codes.add(cc.symbol);
        String[] items = new String[codes.size() + 1];
        for (int i = 0; i < codes.size(); i++) items[i] = codes.get(i);
        items[codes.size()] = t("✏️ অন্যান্য (Custom)", "✏️ Other (Custom)");
        showPicker(t("প্রধান মুদ্রা বেছে নিন", "Choose main currency"),
                items, Math.max(0, codes.indexOf(Prefs.currency(this))), idx -> {
                    if (idx == codes.size()) {
                        if (!requireGold("নিজের বানানো currency/crypto",
                                "Custom currencies/crypto")) return;
                        inputDialogChecked(t("✏️ অন্যান্য — মুদ্রার Symbol লিখুন",
                                        "✏️ Other — write the currency symbol"),
                                "", false, val -> {
                                    String sym = val.trim().toUpperCase(Locale.US);
                                    if (sym.isEmpty())
                                        return t("Symbol লিখুন।", "Enter a symbol.");
                                    if (!codes.contains(sym))
                                        CurrencyRates.add(this, sym, sym, "fiat", "");
                                    sp().edit().putString("currency", sym).apply();
                                    refreshRates(false);
                                    render();
                                    return null;
                                });
                    } else {
                        String picked = codes.get(idx);
                        if (!picked.equals(Prefs.currency(this))
                                && !isGold() && !Gold.freeCurrency(picked)) {
                            requireGold("সব currency/crypto (সাধারণদের BDT, USD, EUR, GBP, INR, USDT, BTC, ETH)",
                                    "All currencies/crypto (free: BDT, USD, EUR, GBP, INR, USDT, BTC, ETH)");
                            return;
                        }
                        sp().edit().putString("currency", picked).apply();
                        if (!"BDT".equals(picked) && rateFor(picked) <= 0)
                            refreshRates(false);
                        render();
                    }
                });
    }
    /** Reference-style total-value card shared by Home and Wallet:
     *  "Est. Total Value" + eye, big amount + currency dropdown, and
     *  "Today's PNL" (green when plus, red when minus) beside a small
     *  yellow 14-day trend graph. Only the eye hides/shows balances;
     *  tapping the amount itself does nothing. */
    void addTotalValueCard(LinearLayout card) {
        card.setBackground(gradBg(Color.parseColor("#1B2230"),
                Color.parseColor("#101722"),
                Color.parseColor("#2B3446"), 24));
        pad(card, 18, 16, 18, 16);
        final int white = Color.WHITE;
        final int mutedOnDark = Color.parseColor("#AEB6C2");
        final int green = Color.parseColor("#22C55E");
        final int red = Color.parseColor("#F87171");

        double total = totalBalanceBdt();
        HashMap<String, Double> dailyNet = dailyNetBdt();
        double pnl = dailyNet.getOrDefault(today(), 0.0);
        double startOfDay = total - pnl;
        boolean hidden = balancesHidden();

        String chosen = Prefs.currency(this);
        boolean rateMissing = !"BDT".equals(chosen) && rateFor(chosen) <= 0;
        String shownCur = rateMissing ? "BDT" : chosen;
        if (rateMissing && CurrencyRates.autoRefreshOn(this)
                && CurrencyRates.isStale(this))
            handler.postDelayed(() -> refreshRates(false), 400);

        LinearLayout top = row();
        top.addView(tv("Est. Total Value", 14, false, mutedOnDark));
        gapH(top, 2);
        top.addView(eyeBtn(mutedOnDark));
        card.addView(top, lpW());

        LinearLayout amountRow = row();
        TextView amount = tv(hidden ? "••••••"
                : formatTotalValue(total, shownCur, false), 34, true, white);
        amount.setSingleLine(true);
        amount.setEllipsize(android.text.TextUtils.TruncateAt.END);
        amount.setAutoSizeTextTypeUniformWithConfiguration(
                18, 34, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        amountRow.addView(amount, lpWeight());
        TextView curDrop = tv(shownCur + "  ▼", 16, true,
                Color.parseColor("#D7DCE5"));
        curDrop.setSingleLine(true);
        pad(curDrop, 8, 8, 2, 8);
        curDrop.setContentDescription(t("মুদ্রা বদলান", "Change currency"));
        curDrop.setOnClickListener(v -> pickMainCurrency());
        amountRow.addView(curDrop);
        card.addView(amountRow, lpW());

        gap(card, 8);
        LinearLayout pnlRow = row();
        LinearLayout pnlLeft = row();
        TextView pnlLabel = tv("Today's PNL", 13.5f, false, mutedOnDark);
        pnlLabel.setPaintFlags(pnlLabel.getPaintFlags()
                | Paint.UNDERLINE_TEXT_FLAG);
        pnlLabel.setSingleLine(true);
        pnlLeft.addView(pnlLabel);
        gapH(pnlLeft, 6);
        String pnlText;
        int pnlColor;
        if (hidden) {
            pnlText = "•••• (••%)";
            pnlColor = mutedOnDark;
        } else {
            String pct;
            if (startOfDay > 0) {
                double p = pnl * 100.0 / startOfDay;
                pct = (p < 0 ? "-" : "+") + bnNum(String.format(Locale.US,
                        "%.2f", Math.abs(p))) + "%";
            } else if (pnl == 0) {
                pct = "+" + bnNum("0.00") + "%";
            } else {
                // No positive starting value: a percentage would be
                // meaningless, so show the honest amount only.
                pct = "—";
            }
            pnlText = formatTotalValue(pnl, shownCur, true)
                    + " (" + pct + ")";
            pnlColor = pnl >= 0 ? green : red;
        }
        TextView pnlValue = tv(pnlText, 13.5f, true, pnlColor);
        pnlValue.setSingleLine(true);
        pnlValue.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pnlLeft.addView(pnlValue, lpWeight());
        pnlLeft.addView(tv("›", 18, true, mutedOnDark));
        pnlLeft.setContentDescription(t("আজকের হিসাব দেখুন",
                "See today's entries"));
        pnlLeft.setOnClickListener(v -> go("daytxns", today()));
        pnlRow.addView(pnlLeft, lpWeight());
        gapH(pnlRow, 8);
        pnlRow.addView(new SparklineView(
                totalTrendBdt(total, dailyNet, 14), hidden));
        card.addView(pnlRow, lpW());

        if (rateMissing) {
            gap(card, 6);
            card.addView(tv(t("⚠️ " + chosen
                            + "-এর দাম এখনো আসেনি বলে BDT-তে দেখানো হচ্ছে।",
                    "⚠️ " + chosen
                            + " price has not loaded yet, so BDT is shown."),
                    11.5f, false, Color.parseColor("#FBBF24")));
        }
        if (hasUnratedForeignAccount()) {
            gap(card, 6);
            card.addView(tv(t("⚠️ কোনো খাতার currency-র দাম আসেনি বলে সেটা মোটে যোগ হয়নি।",
                    "⚠️ An account currency has no price yet, so it is not in the total."),
                    11.5f, false, Color.parseColor("#FBBF24")));
        }
    }
    List<Db.Txn> sortedTxns(List<Db.Txn> in) {
        List<Db.Txn> list = new ArrayList<>(in);
        Collections.sort(list, (a, b) -> {
            int c = Long.compare(b.date, a.date);
            return c != 0 ? c : Long.compare(b.id, a.id);
        });
        return list;
    }
    /** One transaction row (tap = details with edit/delete/receipt). */
    void txnRow(LinearLayout parent, Db.Txn tx, boolean showDate) {
        LinearLayout line = row();
        LinearLayout.LayoutParams p = lpW(); p.topMargin = dp(6); p.bottomMargin = dp(6);
        line.setLayoutParams(p);
        String icon = "transfer".equals(tx.type) ? "🔁" : categoryIcon(tx.categoryId);
        line.addView(goldCircle(icon, 44));
        gapH(line, 11);
        LinearLayout mid = col();
        String title;
        if ("transfer".equals(tx.type))
            title = accountName(tx.accountId) + " → " + accountName(tx.toAccountId);
        else title = categoryName(tx.categoryId);
        if (tx.note != null && !tx.note.isEmpty()) title = tx.note;
        TextView ti = tv(title, 14.5f, true, TEXT);
        ti.setSingleLine(true);
        ti.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mid.addView(ti);
        StringBuilder sub = new StringBuilder();
        if (showDate) sub.append(dateShort(iso(tx.date))).append(" • ");
        sub.append(accountName(tx.accountId));
        if (!"transfer".equals(tx.type) && tx.note != null && !tx.note.isEmpty())
            sub.append(" • ").append(categoryName(tx.categoryId));
        if (tx.member != null && !tx.member.isEmpty()) sub.append(" • 👨‍👩‍👧 ").append(tx.member);
        if (tx.receipt != null && !tx.receipt.isEmpty()) sub.append(" • 🧾");
        TextView su = tv(sub.toString(), 11.5f, false, MUTED);
        su.setSingleLine(true);
        su.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mid.addView(su);
        line.addView(mid, lpWeight());
        LinearLayout amt = col();
        amt.setGravity(Gravity.END);
        int col = "income".equals(tx.type) ? INCOME
                : "expense".equals(tx.type) ? RED : GOLD2;
        TextView av = tv(moneySigned(txnBdt(tx), tx.type), 14.5f, true, col);
        av.setGravity(Gravity.END);
        amt.addView(av);
        if (txnRateMissing(tx)) {
            TextView cv = tv(t("⚠️ Rate নেই", "⚠️ no rate"), 10.5f, true, AMBER);
            cv.setGravity(Gravity.END);
            amt.addView(cv);
        } else if (tx.currency != null && !"BDT".equals(tx.currency)) {
            TextView cv = tv(moneyCur(tx.amount, tx.currency), 10.5f, false, MUTED);
            cv.setGravity(Gravity.END);
            amt.addView(cv);
        }
        line.addView(amt);
        line.setOnClickListener(v -> txnDetailDialog(tx));
        parent.addView(line);
    }
    void txnDetailDialog(Db.Txn tx) {
        LinearLayout box = col(); pad(box, 20, 10, 20, 0);
        String typeLabel = "income".equals(tx.type) ? t("💚 আয় (Income)", "💚 Income")
                : "expense".equals(tx.type) ? t("🔴 খরচ (Expense)", "🔴 Expense")
                : t("🔁 Transfer", "🔁 Transfer");
        box.addView(tv(typeLabel + "  •  " + moneyCur(tx.amount,
                tx.currency == null ? "BDT" : tx.currency), 17, true, TEXT));
        gap(box, 8);
        if (tx.currency != null && !"BDT".equals(tx.currency))
            box.addView(tv(t("টাকায়: ", "In BDT: ") + money(txnBdt(tx))
                    + "  (Rate: " + num(tx.rate) + ")", 13, false, MUTED));
        box.addView(tv(t("তারিখ: ", "Date: ") + dateLabel(iso(tx.date)), 13, false, TEXT));
        box.addView(tv(t("খাতা: ", "Account: ") + accountName(tx.accountId)
                + ("transfer".equals(tx.type) ? " → " + accountName(tx.toAccountId) : ""),
                13, false, TEXT));
        if ("transfer".equals(tx.type) && tx.toAmount > 0
                && tx.toCurrency != null && !tx.toCurrency.isEmpty()
                && !tx.toCurrency.equals(tx.currency))
            box.addView(tv(t("ওই খাতায় গেছে: ", "Received there: ")
                    + moneyCur(tx.toAmount, tx.toCurrency), 13, true, ACCENT2));
        if (!"transfer".equals(tx.type))
            box.addView(tv(t("খাত: ", "Category: ") + categoryIcon(tx.categoryId)
                    + " " + categoryName(tx.categoryId), 13, false, TEXT));
        if (tx.note != null && !tx.note.isEmpty())
            box.addView(tv(t("নোট: ", "Note: ") + tx.note, 13, false, TEXT));
        if (tx.member != null && !tx.member.isEmpty())
            box.addView(tv(t("কার জন্য: ", "For: ") + tx.member, 13, false, TEXT));
        boolean hasReceipt = tx.receipt != null && !tx.receipt.isEmpty();
        AppDialog dlg = appDialog(t("🧾 হিসাবের বিবরণ", "🧾 Entry details"), box,
                t("✏️ বদলান (Edit)", "✏️ Edit"), () -> openAdd(tx.type, tx.id),
                t("বন্ধ করুন", "Close"), null,
                hasReceipt ? t("🧾 রসিদ দেখুন", "🧾 Receipt") : null,
                hasReceipt ? () -> showReceipt(tx.receipt) : null);
        // Delete lives below the details so it is never tapped by accident.
        Button del = btn(t("🗑️ এই হিসাব মুছে ফেলুন", "🗑️ Delete this entry"), false);
        del.setTextColor(RED);
        del.setOnClickListener(v -> {
            dlg.dismiss();
            confirmDialog(t("মুছে ফেলবেন?", "Delete this entry?"),
                    t("এই হিসাবটা মুছে যাবে। মুছার পর কিছুক্ষণ ফিরিয়ে আনার সুযোগ থাকবে।",
                            "This entry will be deleted. You can undo for a few seconds."),
                    () -> {
                        Db.Txn snapshot = db().getTxn(tx.id);
                        db().deleteTxn(tx.id);
                        render();
                        showUndo(t("হিসাব মুছে ফেলা হয়েছে।", "Entry deleted."),
                                () -> db().restoreTxn(snapshot));
                    });
        });
        gap(box, 12);
        box.addView(del, lpW());
    }
    void showReceipt(String receipt) {
        try {
            Bitmap bmp = null;
            if (receipt.startsWith("content://") || receipt.startsWith("file://")) {
                bmp = decodeUriBitmap(Uri.parse(receipt), 1600);
            } else {
                bmp = decodeUriBitmap(Uri.fromFile(new File(receipt)), 1600);
            }
            if (bmp == null) {
                toast(t("রসিদের ছবি পাওয়া যায়নি।", "Receipt photo not found."));
                return;
            }
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(bmp);
            iv.setAdjustViewBounds(true);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            ScrollView sv = new ScrollView(this);
            sv.addView(iv);
            appDialog(t("🧾 রসিদ", "🧾 Receipt"), sv,
                    t("বন্ধ করুন", "Close"), null, null, null, null, null);
        } catch (Exception e) {
            toast(t("রসিদের ছবি খোলা যায়নি।", "Could not open receipt photo."));
        }
    }
    Bitmap decodeUriBitmap(Uri uri, int maxDim) {
        try {
            InputStream is = getContentResolver().openInputStream(uri);
            if (is == null) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(is, null, o);
            is.close();
            if (o.outWidth <= 0 || o.outHeight <= 0) return null;
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= maxDim)
                sample *= 2;
            // The loop above can still leave the result up to 2x
            // maxDim; one more step when clearly over.
            if (Math.max(o.outWidth, o.outHeight) / sample > maxDim * 3 / 2)
                sample *= 2;
            InputStream is2 = getContentResolver().openInputStream(uri);
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeStream(is2, null, o2);
            if (is2 != null) is2.close();
            if (bmp == null) return null;
            // EXIF orientation: camera receipts are often rotated.
            try {
                InputStream is3 = getContentResolver().openInputStream(uri);
                if (is3 != null) {
                    android.media.ExifInterface exif =
                            new android.media.ExifInterface(is3);
                    int ori = exif.getAttributeInt(
                            android.media.ExifInterface.TAG_ORIENTATION,
                            android.media.ExifInterface.ORIENTATION_NORMAL);
                    is3.close();
                    android.graphics.Matrix m = new android.graphics.Matrix();
                    switch (ori) {
                        case android.media.ExifInterface.ORIENTATION_ROTATE_90:
                            m.postRotate(90); break;
                        case android.media.ExifInterface.ORIENTATION_ROTATE_180:
                            m.postRotate(180); break;
                        case android.media.ExifInterface.ORIENTATION_ROTATE_270:
                            m.postRotate(270); break;
                        case android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                            m.postScale(-1, 1); break;
                        case android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL:
                            m.postScale(1, -1); break;
                        case android.media.ExifInterface.ORIENTATION_TRANSPOSE:
                            m.postRotate(90); m.postScale(-1, 1); break;
                        case android.media.ExifInterface.ORIENTATION_TRANSVERSE:
                            m.postRotate(270); m.postScale(-1, 1); break;
                        default: break;
                    }
                    if (!m.isIdentity()) {
                        Bitmap rotated = Bitmap.createBitmap(bmp, 0, 0,
                                bmp.getWidth(), bmp.getHeight(), m, true);
                        if (rotated != bmp) bmp.recycle();
                        bmp = rotated;
                    }
                }
            } catch (Exception ignored) {}
            return bmp;
        } catch (Exception e) { return null; }
    }

    // ---------- HOME ----------
    void screenHome(LinearLayout root) {
        String month = thisMonth();
        double income = db().sumBdt("income", monthStart(month), monthEnd(month));
        double expense = db().sumBdt("expense", monthStart(month), monthEnd(month));
        double savings = income - expense;
        List<Db.Account> accounts = db().listAccounts();

        TextView greet = tv(greeting(), 20, true, TEXT);
        root.addView(greet);
        root.addView(tv(dateLabel(today())
                + t(" • আপনার টাকার হিসাব এক নজরে", " • Here's your money overview"),
                12.5f, false, MUTED));
        View goldLine = new View(this);
        LinearLayout.LayoutParams glp = lp(dp(46), dp(3));
        glp.topMargin = dp(6); glp.bottomMargin = dp(10);
        goldLine.setLayoutParams(glp);
        goldLine.setBackground(goldBg(999));
        root.addView(goldLine);

        if (accounts.isEmpty()) {
            emptyState(root, "👛",
                    t("প্রথমে একটি হিসাবের খাতা বানান", "First, create an account"),
                    t("নগদ, ব্যাংক বা বিকাশ — যেখানে আপনার টাকা থাকে, সেই খাতা বানালেই হিসাব শুরু করা যাবে। কিছুই আগে থেকে বসানো নেই।",
                            "Cash, bank or mobile banking — create the account where your money lives to start. Nothing is pre-filled."),
                    t("➕ খাতা বানান (Add Account)", "➕ Add Account"),
                    () -> accountDialog(null));
            LinearLayout qc = card(root);
            qc.addView(tv(t("এই অ্যাপে যা যা আছে", "What this app can do"), 15, true, TEXT));
            gap(qc, 6);
            qc.addView(tv(t("আয়-খরচের হিসাব, Budget, বিলের Reminder, সঞ্চয়ের লক্ষ্য, পাওনা-দেনা, যাকাত হিসাব আর রিপোর্ট — সব অফলাইনে, Password দিয়ে সুরক্ষিত।",
                    "Income & expense tracking, budgets, bill reminders, savings goals, debts, zakat and reports — fully offline, password protected."),
                    12.5f, false, MUTED));
            gap(qc, 10);
            Button feat = btn(t("🌟 সব Feature দেখুন", "🌟 See all features"), false);
            feat.setOnClickListener(v -> go("features"));
            qc.addView(feat, lpW());
            return;
        }

        // Est. Total Value card (reference-style): eye, currency
        // dropdown, Today's PNL and yellow trend graph. Only the eye
        // hides/shows balances; tapping the amount does nothing.
        String prevMonthH = shiftMonth(month, -1);
        double prevIncomeH = db().sumBdt("income", monthStart(prevMonthH), monthEnd(prevMonthH));
        double prevExpenseH = db().sumBdt("expense", monthStart(prevMonthH), monthEnd(prevMonthH));
        LinearLayout bal = card(root);
        addTotalValueCard(bal);
        // This Month: Income / Expense / Savings mini cards (mockup)
        LinearLayout tmHead = row();
        LinearLayout.LayoutParams thp = lpW(); thp.bottomMargin = dp(8);
        tmHead.setLayoutParams(thp);
        tmHead.addView(tv(t("এই মাস (This Month)", "This Month"), 16, true, TEXT), lpWeight());
        tmHead.addView(tv(monthLabel(month), 12, true, GOLD2));
        root.addView(tmHead);
        LinearLayout trio = row();
        trio.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams trp = lpW(); trp.bottomMargin = dp(11);
        trio.setLayoutParams(trp);
        trio.addView(savingsMiniCard("⬇️", t("আয় (Income)", "Income"), moneyMain(income),
                pctChip(income, prevIncomeH), INCOME, () -> goRoot("history")));
        trio.addView(savingsMiniCard("⬆️", t("খরচ (Expense)", "Expense"), moneyMain(expense),
                pctChip(expense, prevExpenseH), RED, () -> goRoot("history")));
        trio.addView(savingsMiniCard("🐷", t("সঞ্চয় (Savings)", "Savings"), moneyMain(savings),
                pctChip(savings, prevIncomeH - prevExpenseH),
                savings >= 0 ? INCOME : RED, () -> go("savings")));
        root.addView(trio);

        // Monthly Budget / safe-to-spend card with gold progress (mockup)
        LinearLayout bal2 = card(root);
        // safe to spend per day
        int daysLeft = (int) Math.max(1, daysBetween(today(), monthEnd(month)) + 1);
        double totalBudget = budgetAmountFor(0, month);
        double safeBase = totalBudget > 0 ? totalBudget - expense : savings;
        double safePerDay = safeBase / daysLeft;
        if (totalBudget > 0) {
            LinearLayout bh2 = row();
            bh2.addView(goldCircle("🎯", 42)); gapH(bh2, 11);
            LinearLayout bm = col();
            bm.addView(tv(t("মাসিক Budget (Monthly Budget)", "Monthly Budget"), 14.5f, true, TEXT));
            bm.addView(tv(money(expense) + " / " + money(totalBudget), 12, false, MUTED));
            bh2.addView(bm, lpWeight());
            bh2.addView(tv("›", 22, true, GOLD2));
            bal2.addView(bh2, lpW());
            gap(bal2, 9);
            progressBar(bal2, totalBudget > 0 ? expense / totalBudget : 0);
            gap(bal2, 6);
            LinearLayout bl = row();
            bl.addView(tv(bnNum(String.valueOf(Math.round(
                    totalBudget > 0 ? expense * 100.0 / totalBudget : 0)))
                    + t("% খরচ হয়েছে", "% used"), 11.5f, false, MUTED), lpWeight());
            bl.addView(tv(money(Math.max(0, totalBudget - expense))
                    + t(" বাকি", " left"), 11.5f, true, GOLD2));
            bal2.addView(bl, lpW());
            gap(bal2, 10);
            bal2.setOnClickListener(v -> go("budgets"));
        }
        LinearLayout safe = row();
        safe.setBackground(cardBg(16));
        pad(safe, 12, 10, 12, 10);
        LinearLayout safeMid = col();
        safeMid.addView(tv(t("🛟 প্রতিদিন নিরাপদে খরচ করা যাবে", "🛟 Safe to spend per day"),
                12.5f, true, TEXT));
        safeMid.addView(tv(totalBudget > 0
                ? t("Budget বাকি ", "Budget left ") + money(Math.max(0, totalBudget - expense))
                        + t(" • বাকি ", " • ") + bnNum(String.valueOf(daysLeft)) + t(" দিন", " days left")
                : t("এ মাসের সঞ্চয় থেকে • বাকি ", "From this month's savings • ")
                        + bnNum(String.valueOf(daysLeft)) + t(" দিন", " days left"),
                11, false, MUTED));
        safe.addView(safeMid, lpWeight());
        safe.addView(tv(money(Math.max(0, safePerDay)), 17, true,
                safePerDay >= 0 ? GOLD2 : RED));
        bal2.addView(safe, lpW());

        // quick add
        LinearLayout quick = row();
        Button qExp = btn(t("➕ খরচ", "➕ Expense"), true);
        qExp.setOnClickListener(v -> openAdd("expense", 0));
        quick.addView(qExp, lpWeight());
        gapH(quick, 8);
        Button qInc = btn(t("💚 আয়", "💚 Income"), false);
        qInc.setOnClickListener(v -> openAdd("income", 0));
        quick.addView(qInc, lpWeight());
        gapH(quick, 8);
        Button qTr = btn("🔁 Transfer", false);
        qTr.setOnClickListener(v -> openAdd("transfer", 0));
        quick.addView(qTr, lpWeight());
        root.addView(quick, lpW());
        gap(root, 11);

        // alerts: budget warnings, due bills, unusual spending
        homeAlerts(root, month, expense);

        // budget progress (top warnings first)
        List<Db.Budget> budgets = db().listBudgets(month);
        if (!budgets.isEmpty()) {
            LinearLayout bc = card(root);
            LinearLayout bh = row();
            bh.addView(tv("🎯 Budget — " + monthLabel(month), 15, true, TEXT), lpWeight());
            TextView all = tv(t("সব দেখুন ›", "See all ›"), 12.5f, true, ACCENT2);
            all.setPadding(dp(6), dp(6), dp(6), dp(6));
            all.setOnClickListener(v -> go("budgets"));
            bh.addView(all);
            bc.addView(bh);
            int shown = 0;
            java.util.Set<Long> seenBudgetCats = new java.util.HashSet<>();
            for (int bi = budgets.size() - 1; bi >= 0; bi--) {
                Db.Budget b = budgets.get(bi); // newest row wins (dupes)
                if (!seenBudgetCats.add(b.categoryId)) continue;
                if (shown >= 4) break;
                double spent = b.categoryId == 0 ? expense
                        : db().sumCategoryBdt(b.categoryId, monthStart(month), monthEnd(month));
                budgetProgressRow(bc, b, spent);
                shown++;
            }
        }

        // explore cards (Analysis etc. live here + drawer; bottom nav is
        // Home / History / + / Profile / Settings)
        LinearLayout explore = card(root);
        explore.addView(tv(t("🧭 আরও দেখুন", "🧭 Explore"), 15, true, TEXT));
        settingRow(explore, "📊", t("বিশ্লেষণ (Analysis)", "Analysis"),
                t("Chart, ক্যালেন্ডার, পূর্বাভাস", "Charts, calendar, forecast"),
                "", () -> go("analysis"));
        settingRow(explore, "🎯", "Budget", t("মাসের খরচের সীমা", "Monthly spending limits"),
                "", () -> go("budgets"));
        settingRow(explore, "🧾", t("মাসিক বিল Reminder", "Monthly Bill Reminders"),
                t("ইন্টারনেট, বিদ্যুৎ, ভাড়া — প্রতি মাসে মনে করিয়ে দেবে",
                        "Internet, electricity, rent — monthly reminders"),
                "", () -> go("recurring"));
        settingRow(explore, "🐷", t("সঞ্চয়ের লক্ষ্য (Goals)", "Savings Goals"),
                t("ঈদ, ভ্রমণ, জরুরি তহবিল", "Eid, travel, emergency fund"), "", () -> go("goals"));
        settingRow(explore, "🤝", t("পাওনা-দেনা", "Debts & Loans"),
                t("ধার, Loan আর EMI", "Loans & EMI"), "", () -> go("debts"));
        settingRow(explore, "💱", t("মুদ্রা ও লাইভ দাম", "Currencies & Live Prices"),
                t("USD, SOL, BTC — লাইভ BDT দাম", "USD, SOL, BTC — live BDT prices"),
                "", () -> go("currencies"));
        settingRow(explore, "🕌", t("যাকাত হিসাব", "Zakat Calculator"),
                t("সম্পদের ২.৫% হিসাব", "2.5% of eligible wealth"), "", () -> go("zakat"));
        settingRow(explore, "📑", t("রিপোর্ট (Reports)", "Reports"),
                t("CSV, ছবি, PDF শেয়ার", "Share CSV, image, PDF"), "", () -> go("reports"));

        // accounts
        LinearLayout ac = card(root);
        LinearLayout ah = row();
        ah.addView(tv(t("👛 আমার খাতাগুলো", "👛 My Accounts"), 15, true, TEXT), lpWeight());
        TextView manage = tv(t("সাজান ›", "Manage ›"), 12.5f, true, ACCENT2);
        manage.setPadding(dp(6), dp(6), dp(6), dp(6));
        manage.setOnClickListener(v -> go("accounts"));
        ah.addView(manage);
        ac.addView(ah);
        for (Db.Account a : accounts) accountRow(ac, a, false);

        // recent transactions
        LinearLayout rc = card(root);
        LinearLayout rh = row();
        rh.addView(tv(t("🕐 সাম্প্রতিক হিসাব", "🕐 Recent Entries"), 15, true, TEXT), lpWeight());
        TextView hist = tv("History ›", 12.5f, true, ACCENT2);
        hist.setPadding(dp(6), dp(6), dp(6), dp(6));
        hist.setOnClickListener(v -> goRoot("history"));
        rh.addView(hist);
        rc.addView(rh);
        List<Db.Txn> recent = sortedTxns(db().listTxns(addDays(today(), -90), today()));
        if (recent.isEmpty()) {
            gap(rc, 6);
            rc.addView(tv(t("এখনো কোনো হিসাব যোগ হয়নি। উপরের ➕ খরচ বাটনে প্রথম হিসাব যোগ করুন।",
                    "No entries yet. Tap ➕ Expense above to add your first one."),
                    12.5f, false, MUTED));
        } else {
            int n = Math.min(8, recent.size());
            for (int i = 0; i < n; i++) {
                if (i > 0) divider(rc);
                txnRow(rc, recent.get(i), true);
            }
        }
    }
    String pctChip(double cur, double prev) {
        if (prev == 0) return cur > 0 ? t("↑ নতুন", "↑ new") : t("—", "—");
        double pct = (cur - prev) * 100.0 / Math.abs(prev);
        return (pct >= 0 ? "↑ +" : "↓ ") + bnNum(String.valueOf(Math.round(pct))) + "%";
    }
    View statBox(String label, String value, int valueColor) {
        LinearLayout box = col();
        box.setBackground(cardBg(16));
        pad(box, 10, 9, 10, 9);
        box.addView(tv(label, 11, true, MUTED));
        gap(box, 2);
        TextView v = tv(value, 15, true, valueColor);
        v.setSingleLine(true);
        v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setAutoSizeTextTypeUniformWithConfiguration(
                10, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        box.addView(v);
        return box;
    }
    double budgetAmountFor(long categoryId, String month) {
        double found = 0;
        // Last (newest) row wins, matching the budgets screen, so a
        // legacy duplicate row cannot show two different amounts.
        for (Db.Budget b : db().listBudgets(month))
            if (b.categoryId == categoryId) found = b.amount;
        return found;
    }
    String recurringAmountLabel(Db.Recurring r) {
        Db.Account a = accountById(r.accountId);
        String cur = a == null || a.currency == null ? "BDT" : a.currency;
        String label = moneyCur(r.amount, cur);
        String bracket = bdtBracket(r.amount, cur);
        if (bracket == null) label += t(" (⚠️ Rate নেই)", " (⚠️ no rate)");
        else if (!bracket.isEmpty()) label += " " + bracket;
        return label;
    }
    void budgetProgressRow(LinearLayout parent, Db.Budget b, double spent) {
        gap(parent, 10);
        LinearLayout line = row();
        String label = b.categoryId == 0 ? t("💰 মোট Budget", "💰 Total Budget")
                : categoryIcon(b.categoryId) + " " + categoryName(b.categoryId);
        line.addView(tv(label, 13.5f, true, TEXT), lpWeight());
        double frac = b.amount > 0 ? spent / b.amount : 0;
        int col = frac >= 1 ? RED : frac >= 0.8 ? AMBER : ACCENT2;
        line.addView(tv(money(spent) + " / " + money(b.amount), 12.5f, true, col));
        parent.addView(line);
        gap(parent, 5);
        progressBar(parent, frac);
        if (frac >= 1)
            parent.addView(tv(t("🚨 Budget শেষ! সীমা ছাড়িয়ে গেছে ", "🚨 Budget exceeded by ")
                    + money(spent - b.amount), 11.5f, true, RED));
        else if (frac >= 0.8)
            parent.addView(tv(t("⚠️ Budget-এর ", "⚠️ ") + bnNum(String.valueOf(Math.round(frac * 100)))
                    + t("% শেষ — সাবধানে খরচ করুন।", "% of budget used — spend carefully."),
                    11.5f, true, AMBER));
    }
    void homeAlerts(LinearLayout root, String month, double monthExpense) {
        // due / overdue: recurring within 3 days, monthly bills
        // within their own remind window (overdue always shown)
        List<Db.Recurring> due = new ArrayList<>();
        for (Db.Recurring r : RecurringEngine.upcoming(this, 7)) {
            long dd = daysBetween(today(), iso(r.nextDate));
            if (r.isBill() ? dd <= Math.max(0, r.remindDays) : dd <= 3)
                due.add(r);
        }
        if (!due.isEmpty()) {
            LinearLayout c = card(root);
            c.addView(tv(t("⏰ বিলের সময় হয়ে এসেছে", "⏰ Bills coming up"), 15, true, TEXT));
            for (Db.Recurring r : due) {
                gap(c, 8);
                LinearLayout line = row();
                LinearLayout mid = col();
                long d = daysBetween(today(), iso(r.nextDate));
                mid.addView(tv((r.note == null || r.note.isEmpty()
                        ? categoryName(r.categoryId) : r.note) + " • "
                        + recurringAmountLabel(r)
                        + (accountById(r.accountId) == null
                            ? t(" ⚠️ খাতা মুছে গেছে", " ⚠️ account deleted") : ""),
                        13.5f, true, TEXT));
                mid.addView(tv(d < 0 ? t("🚨 মেয়াদ পেরিয়ে গেছে (", "🚨 Overdue (")
                                + dateShort(iso(r.nextDate)) + ")"
                        : d == 0 ? t("আজই দিতে হবে", "Due today")
                        : t("বাকি ", "In ") + bnNum(String.valueOf(d)) + t(" দিন (", " days (")
                                + dateShort(iso(r.nextDate)) + ")",
                        11.5f, false, d < 0 ? RED : AMBER));
                line.addView(mid, lpWeight());
                Button pay = btn(r.isBill()
                        ? t("✅ পরিশোধ", "✅ Paid") : t("যোগ করুন", "Add"), true);
                pay.setTextSize(ts(12.5f));
                pay.setOnClickListener(v -> {
                    if (r.isBill()) markBillPaid(r); else postRecurring(r);
                });
                line.addView(pay);
                c.addView(line, lpW());
            }
            gap(c, 8);
            TextView all = tv(t("সব মাসিক বিল ও নিয়মিত হিসাব দেখুন ›",
                    "See all monthly bills & recurring ›"), 12.5f, true, ACCENT2);
            all.setPadding(dp(4), dp(6), dp(4), dp(6));
            all.setOnClickListener(v -> go("recurring"));
            c.addView(all);
        }
        // unusual spending today vs last-30-day average
        String msg = unusualSpendingMsg();
        if (msg != null) {
            LinearLayout c = card(root);
            LinearLayout line = row();
            line.addView(tv("👀", 20, false, TEXT));
            gapH(line, 10);
            LinearLayout mid = col();
            mid.addView(tv(t("অস্বাভাবিক খরচ", "Unusual spending"), 14.5f, true, TEXT));
            mid.addView(tv(msg, 12.5f, false, MUTED));
            line.addView(mid, lpWeight());
            c.addView(line, lpW());
            gap(c, 8);
            Button see = btn(t("📊 Analysis দেখুন", "📊 See Analysis"), false);
            see.setOnClickListener(v -> go("analysis"));
            c.addView(see, lpW());
        }
    }
    String unusualSpendingMsg() {
        double todayExp = db().sumBdt("expense", today(), today());
        if (todayExp <= 0) return null;
        double last30 = db().sumBdt("expense", addDays(today(), -30), addDays(today(), -1));
        double avg = last30 / 30.0;
        if (avg > 0 && todayExp > avg * 2 && todayExp - avg >= 200)
            return t("আজ খরচ ", "Today you spent ") + money(todayExp)
                    + t(", যা গত ৩০ দিনের গড় দৈনিক খরচের (", ", more than double your 30-day daily average (")
                    + money(avg) + t(") দ্বিগুণেরও বেশি।", ").");
        return null;
    }
    void postRecurring(Db.Recurring r) { postRecurring(r, r.amount); }
    void postRecurring(Db.Recurring r, double amount) {
        if (accountById(r.accountId) == null) {
            toastLong(t("এই নিয়মিত হিসাবের খাতাটি মুছে ফেলা হয়েছে — এটি বদলে নতুন খাতা বেছে নিন।",
                    "This recurring item's account was deleted — edit it and choose an account."));
            if (r.isBill()) billDialog(r); else recurringDialog(r);
            return;
        }
        if (!(amount > 0) || !Double.isFinite(amount)) {
            toastLong(t("পরিমাণ ঠিকমতো বসান।", "Enter a valid amount."));
            return;
        }
        Db.Txn tx = new Db.Txn();
        tx.type = r.type == null ? "expense" : r.type;
        tx.amount = amount;
        Db.Account acc = accountById(r.accountId);
        tx.currency = acc == null || acc.currency == null ? "BDT" : acc.currency;
        double liveRate = CurrencyRates.rateBdt(this, tx.currency);
        if (!"BDT".equals(tx.currency) && liveRate <= 0) {
            // Never post at a silent 1:1 rate.
            toastLong(t("⚠️ " + tx.currency + "-এর দাম এখনো আসেনি — মুদ্রা পেজ থেকে Refresh করুন, তারপর আবার চেষ্টা করুন।",
                    "⚠️ No price yet for " + tx.currency + " — refresh on the Currencies page, then try again."));
            return;
        }
        tx.rate = "BDT".equals(tx.currency) ? 1 : liveRate;
        tx.accountId = r.accountId;
        tx.categoryId = r.categoryId;
        tx.date = Db.parseDay(today());
        tx.note = r.note == null ? "" : r.note;
        tx.member = "";
        tx.receipt = "";
        if (r.anchorDay <= 0 && r.nextDate > 0)
            r.anchorDay = dayOfMonth(iso(r.nextDate));
        long base = r.nextDate <= 0 ? Db.parseDay(today()) : r.nextDate;
        r.nextDate = RecurringEngine.advance(base, r.periodDays, r.anchorDay);
        if (r.isBill()) r.lastPaidDate = Db.parseDay(today());
        db().inTransaction(() -> { db().addTxn(tx); db().updateRecurring(r); });
        try { ExpenseWidget.updateAll(this); } catch (Exception ignored) {}
        toast(r.isBill()
                ? t("✅ পরিশোধ হয়েছে, খরচ যোগ হয়েছে। পরের বিল: ",
                        "✅ Marked paid, expense added. Next bill: ")
                        + dateShort(iso(r.nextDate))
                : t("✅ হিসাব যোগ হয়েছে। পরের তারিখ: ", "✅ Entry added. Next date: ")
                        + dateShort(iso(r.nextDate)));
        render();
    }
    /** Mark a monthly bill paid: amount can be adjusted for this
     *  month only (electricity etc. varies); an expense entry is
     *  added and the next reminder moves to the same date next month. */
    void markBillPaid(Db.Recurring r) {
        if (accountById(r.accountId) == null) {
            toastLong(t("এই বিলের খাতাটি মুছে ফেলা হয়েছে — বিলটি বদলে নতুন খাতা বেছে নিন।",
                    "This bill's account was deleted — edit the bill and choose an account."));
            billDialog(r);
            return;
        }
        LinearLayout box = col(); pad(box, 20, 10, 20, 0);
        String name = r.note == null || r.note.isEmpty()
                ? categoryName(r.categoryId) : r.note;
        box.addView(tv(billIcon(r.billType) + " " + name, 16, true, TEXT));
        gap(box, 4);
        long base = r.nextDate <= 0 ? Db.parseDay(today()) : r.nextDate;
        long next = RecurringEngine.advance(base, 30,
                r.anchorDay > 0 ? r.anchorDay : dayOfMonth(iso(base)));
        box.addView(tv(t("খাতা: ", "Account: ") + accountName(r.accountId)
                + t("\nপরের বিলের তারিখ: ", "\nNext bill date: ")
                + dateLabel(iso(next)), 12.5f, false, MUTED));
        gap(box, 12);
        Db.Account billAcc = accountById(r.accountId);
        String billCur = billAcc == null || billAcc.currency == null
                ? "BDT" : billAcc.currency;
        fieldLabel(box, t("এবার কত পরিশোধ করলেন (" + billCur + ")",
                "Amount paid this time (" + billCur + ")"));
        EditText amtEt = input("0", trimNum(r.amount), true);
        box.addView(amtEt, lpW());
        gap(box, 6);
        box.addView(tv(t("পরিমাণ বদলালে শুধু এবারের খরচ বদলাবে; বিলের ঠিক করা পরিমাণ আগের মতোই থাকবে।",
                "Changing it affects only this payment; the bill amount stays as set."),
                11.5f, false, MUTED));
        AppDialog dlg = appDialog(t("✅ পরিশোধ হয়েছে", "✅ Mark Paid"), box,
                t("✅ পরিশোধ হয়েছে", "✅ Mark Paid"), null,
                t("বাতিল", "Cancel"), null, null, null);
        wireSaveButton(dlg, () -> {
            double amount = parseD(amtEt.getText().toString());
            if (amount <= 0)
                return t("পরিমাণ ঠিকমতো বসান।", "Enter a valid amount.");
            postRecurring(r, amount);
            return null;
        });
    }

    // ---------- ADD / EDIT TRANSACTION ----------
    void openAdd(String type, long txnId) {
        editTxnId = txnId;
        fLoaded = false;
        if (txnId > 0) {
            Db.Txn found = db().getTxn(txnId);
            if (found != null) {
                fType = found.type == null ? "expense" : found.type;
                fExpr = trimNum(found.amount);
                fCategoryId = found.categoryId;
                fAccountId = found.accountId;
                fToAccountId = found.toAccountId;
                fDate = found.date <= 0 ? today() : iso(found.date);
                fNote = found.note == null ? "" : found.note;
                fMember = found.member == null ? "" : found.member;
                fCurrency = found.currency == null ? "BDT" : found.currency;
                fRate = found.rate > 0 && !"BDT".equals(fCurrency) ? trimNum(found.rate) : "";
                fReceipt = found.receipt == null ? "" : found.receipt;
                fToExpr = found.toAmount > 0 ? trimNum(found.toAmount) : "";
                fToEdited = found.toAmount > 0;
                fCustomCategory = "";
                fLoaded = true;
            }
        }
        if (!fLoaded) {
            fType = type == null ? "expense" : type;
            fExpr = ""; fCategoryId = 0; fToAccountId = 0;
            fDate = today(); fNote = ""; fMember = "";
            fCurrency = "BDT"; fRate = ""; fReceipt = ""; fCustomCategory = "";
            fToExpr = ""; fToEdited = false;
            List<Db.Account> accs = db().listAccounts();
            fAccountId = accs.isEmpty() ? 0 : accs.get(0).id;
            fLoaded = true;
        }
        go("add");
    }
    String trimNum(double v) {
        if (!Double.isFinite(v)) return "0";
        // BigDecimal: no scientific notation, no (long) overflow,
        // small crypto amounts keep their decimals.
        return java.math.BigDecimal.valueOf(v).stripTrailingZeros()
                .toPlainString();
    }
    /** Calculator expression evaluator: + - × ÷ ( ) % decimals. NaN on error. */
    double evalExpr(String expr) {
        if (expr == null) return Double.NaN;
        String bnDigits = "০১২৩৪৫৬৭৮৯";
        StringBuilder norm = new StringBuilder();
        for (char c : expr.toCharArray()) {
            int i = bnDigits.indexOf(c);
            norm.append(i >= 0 ? (char) ('0' + i) : c);
        }
        String s = norm.toString().replace("×", "*").replace("÷", "/")
                .replace(",", "").replace(" ", "");
        if (s.isEmpty()) return Double.NaN;
        try {
            int[] pos = {0};
            double v = parseSum(s, pos);
            if (pos[0] != s.length() || !Double.isFinite(v))
                return Double.NaN;
            return v;
        } catch (Exception e) { return Double.NaN; }
    }
    double parseSum(String s, int[] pos) {
        double v = parseProduct(s, pos);
        while (pos[0] < s.length() && (s.charAt(pos[0]) == '+' || s.charAt(pos[0]) == '-')) {
            char op = s.charAt(pos[0]++);
            // "200+10%" means 200 + 10% of 200 (calculator style),
            // not 200 + 0.1. Detect a bare number% term ahead.
            int save = pos[0];
            double pct = Double.NaN;
            try {
                int[] probe = {pos[0]};
                double n = parseAtom(s, probe);
                if (probe[0] > save && s.charAt(probe[0] - 1) == '%'
                        && (probe[0] >= s.length()
                            || "+-)".indexOf(s.charAt(probe[0])) >= 0))
                    pct = n * 100.0; // parseAtom already divided by 100
            } catch (Exception ignored) {}
            if (!Double.isNaN(pct)) {
                // consume the term for real
                parseAtom(s, pos);
                double r = v * pct / 100.0;
                v = op == '+' ? v + r : v - r;
            } else {
                double r = parseProduct(s, pos);
                v = op == '+' ? v + r : v - r;
            }
        }
        return v;
    }
    double parseProduct(String s, int[] pos) {
        double v = parseAtom(s, pos);
        while (pos[0] < s.length() && (s.charAt(pos[0]) == '*' || s.charAt(pos[0]) == '/')) {
            char op = s.charAt(pos[0]++);
            double r = parseAtom(s, pos);
            if (op == '/' && r == 0)
                throw new IllegalArgumentException("div0");
            v = op == '*' ? v * r : v / r;
        }
        return v;
    }
    double parseAtom(String s, int[] pos) {
        if (pos[0] >= s.length()) throw new IllegalArgumentException("end");
        char c = s.charAt(pos[0]);
        double v;
        if (c == '(') {
            pos[0]++;
            v = parseSum(s, pos);
            if (pos[0] >= s.length() || s.charAt(pos[0]) != ')')
                throw new IllegalArgumentException("paren");
            pos[0]++;
        } else if (c == '-') {
            pos[0]++;
            v = -parseAtom(s, pos);
        } else if (c == '+') {
            pos[0]++;
            v = parseAtom(s, pos);
        } else {
            int start = pos[0];
            boolean dot = false;
            while (pos[0] < s.length()) {
                char d = s.charAt(pos[0]);
                if (d >= '0' && d <= '9') pos[0]++;
                else if (d == '.' && !dot) { dot = true; pos[0]++; }
                else break;
            }
            if (start == pos[0]) throw new IllegalArgumentException("num");
            v = Double.parseDouble(s.substring(start, pos[0]));
        }
        if (pos[0] < s.length() && s.charAt(pos[0]) == '%') { pos[0]++; v = v / 100.0; }
        return v;
    }

    void screenAdd(LinearLayout root) {
        List<Db.Account> accounts = db().listAccounts();
        // No account yet is fine (v2.9): the account picker lists
        // every possible account and creates the chosen one.
        if ((fAccountId == 0 || accountById(fAccountId) == null)
                && !accounts.isEmpty())
            fAccountId = accounts.get(0).id;

        // type tabs
        LinearLayout tabs = row();
        String[][] tabDef = {
            {"expense", t("🔴 খরচ", "🔴 Expense")},
            {"income", t("💚 আয়", "💚 Income")},
            {"transfer", "🔁 Transfer"},
        };
        for (String[] td : tabDef) {
            Button b = btn(td[1], td[0].equals(fType));
            final String ty = td[0];
            b.setOnClickListener(v -> {
                fType = ty;
                if (ty.equals("transfer")) {
                    Db.Account src = accountById(fAccountId);
                    if (src != null && src.currency != null
                            && !src.currency.equals(fCurrency)) {
                        fCurrency = src.currency;
                        double live = CurrencyRates.rateBdt(this, fCurrency);
                        fRate = live > 0 && !"BDT".equals(fCurrency)
                                ? trimNum(live) : "";
                        fToEdited = false; fToExpr = "";
                    }
                }
                if (!ty.equals("transfer")) {
                    // category must belong to the chosen type
                    Db.Category c = categoryById(fCategoryId);
                    if (c == null || !ty.equals(c.type)) fCategoryId = 0;
                }
                render();
            });
            tabs.addView(b, lpWeight());
            if (!td[0].equals("transfer")) gapH(tabs, 7);
        }
        root.addView(tabs, lpW());
        gap(root, 8);
        LinearLayout presets = row();
        String[][] presetDef = {
            {t("💼 বেতন", "💼 Salary"), "income", t("মাসিক বেতন", "Monthly salary")},
            {t("🏦 ব্যাংক থেকে তোলা", "🏦 Bank withdrawal"), "transfer", t("ব্যাংক থেকে টাকা তোলা", "Bank withdrawal")},
            {t("🏧 ATM Charge", "🏧 ATM charge"), "expense", "ATM charge"},
            {t("🤝 ধার দিলাম", "🤝 Lent money"), "expense", t("ধার দেওয়া", "Money lent")},
        };
        for (String[] pd : presetDef) {
            Button pb = btn(pd[0], false);
            pb.setTextSize(ts(11.5f));
            pb.setOnClickListener(v -> { fType = pd[1]; fNote = pd[2]; render(); });
            presets.addView(pb, lpWeight());
            gapH(presets, 5);
        }
        root.addView(presets, lpW());
        gap(root, 11);

        // amount display + calculator keypad
        LinearLayout calc = card(root);
        LinearLayout dispRow = row();
        LinearLayout dispMid = col();
        dispMid.addView(tv(t("পরিমাণ (Amount)", "Amount") + " • " + fCurrency,
                12, true, MUTED));
        TextView exprView = tv(fExpr.isEmpty() ? "0" : bnNum(fExpr), 30, true, TEXT);
        exprView.setSingleLine(true);
        dispMid.addView(exprView);
        double evaluated = evalExpr(fExpr);
        TextView evalView = tv(!fExpr.isEmpty() && !Double.isNaN(evaluated)
                && (fExpr.contains("+") || fExpr.contains("-") || fExpr.contains("×")
                    || fExpr.contains("÷") || fExpr.contains("%") || fExpr.contains("("))
                ? "= " + moneyCur(evaluated, fCurrency)
                : t("Calculator দিয়ে যোগ-বিয়োগ করেই বসাতে পারবেন",
                        "You can calculate right here"), 12, false, MUTED);
        dispMid.addView(evalView);
        dispRow.addView(dispMid, lpWeight());
        Button voice = btn(t("🎙️ বলুন", "🎙️ Voice"), false);
        voice.setOnClickListener(v -> { if (requireGold("Voice দিয়ে হিসাব লেখা","Voice entry")) startVoiceEntry(); });
        dispRow.addView(voice);
        calc.addView(dispRow, lpW());
        gap(calc, 10);
        String[][] keys = {
            {"7", "8", "9", "÷"},
            {"4", "5", "6", "×"},
            {"1", "2", "3", "-"},
            {".", "0", "%", "+"},
            {"(", ")", "⌫", "C"},
        };
        for (String[] rowKeys : keys) {
            LinearLayout kr = row();
            for (String k : rowKeys) {
                Button kb = btn(bnNum(k), false);
                kb.setTextSize(ts(17));
                kb.setMinimumHeight(dp(50));
                final String key = k;
                kb.setOnClickListener(v -> {
                    if (key.equals("C")) fExpr = "";
                    else if (key.equals("⌫")) {
                        if (!fExpr.isEmpty()) fExpr = fExpr.substring(0, fExpr.length() - 1);
                    } else fExpr = fExpr + key;
                    render();
                });
                kr.addView(kb, lpWeight());
                if (!k.equals(rowKeys[3])) gapH(kr, 7);
            }
            calc.addView(kr, lpW());
            gap(calc, 7);
        }
        // currency chips (user currencies) + live rate
        List<String> curSymbols = CurrencyRates.symbols(this);
        if (!curSymbols.contains(fCurrency)) curSymbols.add(fCurrency);
        LinearLayout chipRow = null;
        for (int i = 0; i < curSymbols.size(); i++) {
            if (i % 4 == 0) {
                chipRow = row();
                LinearLayout.LayoutParams cp = lpW(); cp.bottomMargin = dp(7);
                chipRow.setLayoutParams(cp);
                calc.addView(chipRow);
            }
            final String cc = curSymbols.get(i);
            Button cb = btn(cc, cc.equals(fCurrency));
            cb.setTextSize(ts(13));
            cb.setOnClickListener(v -> {
                if (!cc.equals(fCurrency) && !isGold() && !Gold.freeCurrency(cc)) {
                    requireGold("সব currency/crypto (সাধারণদের BDT, USD, EUR, GBP, INR, USDT, BTC, ETH)",
                            "All currencies/crypto (free: BDT, USD, EUR, GBP, INR, USDT, BTC, ETH)");
                    return;
                }
                fCurrency = cc;
                fToEdited = false; fToExpr = "";
                double live = CurrencyRates.rateBdt(this, cc);
                fRate = live > 0 && !"BDT".equals(cc) ? trimNum(live) : "";
                render();
            });
            chipRow.addView(cb, lpWeight());
            if (i % 4 != 3 && i != curSymbols.size() - 1) gapH(chipRow, 7);
        }
        LinearLayout curLinks = row();
        TextView manageCur = tv(t("💱 মুদ্রা যোগ/সাজান ›", "💱 Add/manage currencies ›"),
                12, true, ACCENT2);
        manageCur.setPadding(dp(4), dp(6), dp(10), dp(6));
        manageCur.setOnClickListener(v -> go("currencies"));
        curLinks.addView(manageCur);
        if (!"BDT".equals(fCurrency)) {
            TextView refreshCur = tv(t("🔄 লাইভ দাম আনুন", "🔄 Refresh live price"),
                    12, true, ACCENT2);
            refreshCur.setPadding(dp(4), dp(6), dp(4), dp(6));
            refreshCur.setOnClickListener(v -> refreshRates(true));
            curLinks.addView(refreshCur);
        }
        calc.addView(curLinks, lpW());
        if (!"BDT".equals(fCurrency)) {
            double live = CurrencyRates.rateBdt(this, fCurrency);
            if (fRate.isEmpty() && live > 0) fRate = trimNum(live);
            gap(calc, 6);
            fieldLabel(calc, t("Rate (1 " + fCurrency + " = কত টাকা) — লাইভ দাম নিজে আসে",
                    "Rate (1 " + fCurrency + " = BDT) — fetched live"));
            EditText rateEt = input(live > 0 ? trimNum(live)
                    : t("দাম আনা হয়নি — Refresh করুন বা হাতে বসান",
                            "No price yet — refresh or type manually"), fRate, true);
            rateEt.addTextChangedListener(simpleWatcher(s2 -> fRate = s2));
            calc.addView(rateEt, lpW());
            calc.addView(tv(live > 0
                    ? "1 " + fCurrency + " = " + money(live) + "  •  "
                            + rateTimeLabel(fCurrency)
                    : t("⚠️ এই মুদ্রার লাইভ দাম এখনো আনা হয়নি। Refresh করুন, অথবা দাম হাতে বসান (Manual)।",
                            "⚠️ No live price yet for this currency. Refresh, or type the price manually."),
                    11.5f, false, live > 0 ? MUTED : AMBER));
            double amt = evalExpr(fExpr);
            double rate = parseD(fRate);
            if (!Double.isNaN(amt) && rate > 0) {
                gap(calc, 5);
                calc.addView(tv(t("টাকায় হবে: ", "Equals: ") + money(amt * rate),
                        12.5f, true, ACCENT2));
            }
        }

        // category grid (not for transfer)
        if (!fType.equals("transfer")) {
            LinearLayout cc = card(root);
            LinearLayout ch = row();
            ch.addView(tv(t("🏷️ খাত বেছে নিন (Category)", "🏷️ Choose category"),
                    15, true, TEXT), lpWeight());
            TextView addCat = tv(t("➕ নতুন খাত", "➕ New"), 12.5f, true, ACCENT2);
            addCat.setPadding(dp(6), dp(6), dp(6), dp(6));
            addCat.setOnClickListener(v -> categoryDialog(null, fType));
            ch.addView(addCat);
            cc.addView(ch);
            gap(cc, 10);
            List<Db.Category> cats = db().listCategories(fType);
            if (cats.isEmpty()) {
                cc.addView(tv(t("এই ধরনের কোনো খাত নেই। ➕ নতুন খাত বানান।",
                        "No categories of this type yet. Add one with ➕ New."),
                        12.5f, false, MUTED));
            } else {
                LinearLayout gridRow = null;
                for (int i = 0; i < cats.size(); i++) {
                    if (i % 4 == 0) {
                        gridRow = row();
                        LinearLayout.LayoutParams gp = lpW(); gp.bottomMargin = dp(7);
                        gridRow.setLayoutParams(gp);
                        cc.addView(gridRow);
                    }
                    Db.Category cat = cats.get(i);
                    boolean sel = cat.id == fCategoryId;
                    LinearLayout cell = col();
                    cell.setGravity(Gravity.CENTER);
                    cell.setBackground(roundBg(sel ? iconBg() : BG,
                            sel ? ACCENT : BORDER, 14));
                    pad(cell, 4, 9, 4, 9);
                    TextView ic = tv(cat.icon == null || cat.icon.isEmpty() ? "🏷️" : cat.icon,
                            19, false, TEXT);
                    ic.setGravity(Gravity.CENTER);
                    cell.addView(ic);
                    TextView nm = tv(cat.name, 11, sel, sel ? ACCENT2 : TEXT);
                    nm.setGravity(Gravity.CENTER);
                    nm.setSingleLine(true);
                    nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    cell.addView(nm);
                    cell.setOnClickListener(v -> {
                        fCategoryId = cat.id;
                        if (!isOtherCategory(cat)) fCustomCategory = "";
                        render();
                    });
                    gridRow.addView(cell, lpWeight());
                    if (i % 4 != 3 && i != cats.size() - 1) gapH(gridRow, 7);
                }
            }
            if (isOtherCategory(categoryById(fCategoryId))) {
                gap(cc, 10);
                fieldLabel(cc, t("✏️ অন্যান্য — নিজের খাতের নাম লিখুন",
                        "✏️ Other — write your own category name"));
                EditText customCatEt = input(
                        t("যেমন: ওষুধ, মেরামত, উপহার পাঠানো",
                                "e.g. Medicine, Repairs, Gifts sent"),
                        fCustomCategory, false);
                customCatEt.addTextChangedListener(
                        simpleWatcher(v -> fCustomCategory = v));
                cc.addView(customCatEt, lpW());
                cc.addView(tv(t("নাম লিখলে সেই নামেই নতুন খাত তৈরি হয়ে হিসাবটা সেখানে যাবে। খালি রাখলে 'অন্যান্য'তেই থাকবে।",
                        "With a name, a category of that name is created and this entry goes there. Leave empty to keep 'Other'."),
                        11, false, MUTED));
            }
        }

        // account / date / note / member / receipt
        LinearLayout fc = card(root);
        fieldLabel(fc, fType.equals("transfer")
                ? t("কোন খাতা থেকে (From Account)", "From account")
                : t("কোন খাতায় (Account)", "Account"));
        Button accBtn = btn(accountById(fAccountId) == null
                ? t("👛 খাতা বেছে নিন — সব খাতা আছে ▾",
                        "👛 Choose account — all accounts ▾")
                : accountTypeIcon(accountById(fAccountId).type) + "  "
                        + accountName(fAccountId) + "  ▾", false);
        accBtn.setOnClickListener(v -> pickAccount(t("খাতা বেছে নিন", "Choose account"),
                id -> {
                    fAccountId = id;
                    Db.Account sel = accountById(id);
                    if (sel != null && sel.currency != null
                            && !sel.currency.isEmpty()
                            && !sel.currency.equals(fCurrency)) {
                        // Entry currency follows the chosen account
                        // (e.g. a newly created Binance = USDT).
                        fCurrency = sel.currency;
                        double live = CurrencyRates.rateBdt(this, fCurrency);
                        fRate = live > 0 && !"BDT".equals(fCurrency)
                                ? trimNum(live) : "";
                        fToEdited = false; fToExpr = "";
                    }
                    render();
                }));
        fc.addView(accBtn, lpW());
        gap(fc, 5);
        fc.addView(tv(t("চাপ দিলে সব অপশন আসবে: 📱 মোবাইল ব্যাংকিং (বিকাশ, নগদ, রকেট, উপায়সহ সব) • 🏦 বাংলাদেশের সব ব্যাংক • 🪙 ডিজিটাল এক্সচেঞ্জ/ক্রিপ্টো • 👛 ওয়ালেট • 💵 নগদ • 💳 কার্ড",
                        "Tap for every option: 📱 all mobile banking (bKash, Nagad, Rocket, Upay…) • 🏦 all Bangladesh banks • 🪙 digital exchanges/crypto • 👛 wallets • 💵 cash • 💳 cards"),
                11.5f, false, MUTED));
        if (fType.equals("transfer")) {
            gap(fc, 12);
            fieldLabel(fc, t("কোন খাতায় যাবে (To Account)", "To account"));
            Button toBtn = btn(fToAccountId == 0
                    ? t("খাতা বেছে নিন ▾", "Choose account ▾")
                    : accountName(fToAccountId) + "  ▾", false);
            toBtn.setOnClickListener(v -> pickAccount(t("কোন খাতায় যাবে", "To account"),
                    id -> { fToAccountId = id; fToEdited = false; fToExpr = ""; render(); }));
            fc.addView(toBtn, lpW());
            // v1.9 cross-currency transfer: destination amount is
            // converted at the live rates and stays editable (fees /
            // actual received amount may differ).
            Db.Account destAcc = accountById(fToAccountId);
            String destCur = destAcc == null || destAcc.currency == null
                    ? "BDT" : destAcc.currency;
            if (destAcc != null && !destCur.equals(fCurrency)) {
                double amtNow = evalExpr(fExpr);
                double srcRate = "BDT".equals(fCurrency) ? 1 : parseD(fRate);
                if (srcRate <= 0) srcRate = rateFor(fCurrency);
                double dstRate = rateFor(destCur);
                double auto = (!Double.isNaN(amtNow) && amtNow > 0
                        && srcRate > 0 && dstRate > 0)
                        ? amtNow * srcRate / dstRate : 0;
                if (!fToEdited)
                    fToExpr = auto > 0 ? trimNum(Math.round(auto * 100000000.0)
                            / 100000000.0) : "";
                gap(fc, 12);
                fieldLabel(fc, t("ওই খাতায় কত যাবে (" + destCur + ") — নিজে বদলাতে পারবেন",
                        "Amount received (" + destCur + ") — editable"));
                EditText toEt = input(auto > 0 ? trimNum(auto)
                        : t("Rate নেই — পরিমাণ হাতে বসান", "No rate — type the amount"),
                        fToExpr, true);
                toEt.addTextChangedListener(simpleWatcher(v2 -> {
                    fToExpr = v2; fToEdited = true;
                }));
                fc.addView(toEt, lpW());
                fc.addView(tv(auto > 0
                        ? t("লাইভ Rate-এ হিসাব করা হয়েছে। কম/বেশি পেলে ঠিক করে লিখুন।",
                            "Converted at live rates. Edit if you received a different amount.")
                        : t("⚠️ এই মুদ্রার Rate এখনো আসেনি — ওই খাতায় কত যাবে হাতে বসান।",
                            "⚠️ No rate yet for this currency — type the received amount."),
                        11.5f, false, auto > 0 ? MUTED : AMBER));
            }
        }
        gap(fc, 12);
        fieldLabel(fc, t("তারিখ (Date)", "Date"));
        Button dateBtn = btn("📅  " + dateLabel(fDate) + "  ▾", false);
        dateBtn.setOnClickListener(v -> pickDate(fDate, iso -> { fDate = iso; render(); }));
        fc.addView(dateBtn, lpW());
        gap(fc, 12);
        fieldLabel(fc, t("নোট (Note) — ইচ্ছা হলে", "Note (optional)"));
        EditText noteEt = input(t("যেমন: বাজারের খরচ", "e.g. Grocery shopping"), fNote, false);
        noteEt.addTextChangedListener(simpleWatcher(s -> fNote = s));
        fc.addView(noteEt, lpW());
        gap(fc, 12);
        fieldLabel(fc, t("কার জন্য (পরিবারের সদস্য) — ইচ্ছা হলে",
                "For whom (family member, optional)"));
        EditText memberEt = input(t("যেমন: মা, বাবা, নিজে", "e.g. Mother, Father, Myself"),
                fMember, false);
        memberEt.addTextChangedListener(simpleWatcher(s -> fMember = s));
        if (!isGold()) {
            memberEt.setFocusable(false);
            memberEt.setFocusableInTouchMode(false);
            memberEt.setHint(t("🔒👑 পরিবারের সদস্য — Gold Member feature",
                    "🔒👑 Family member — Gold Member feature"));
            memberEt.setOnClickListener(v -> requireGold(
                    "পরিবারের সদস্য অনুযায়ী হিসাব", "Family member tracking"));
        }
        fc.addView(memberEt, lpW());
        gap(fc, 12);
        fieldLabel(fc, t("রসিদের ছবি (Receipt) — ইচ্ছা হলে", "Receipt photo (optional)"));
        LinearLayout recRow = row();
        Button recBtn = btn(fReceipt.isEmpty()
                ? t("🧾 রসিদের ছবি দিন", "🧾 Add receipt photo")
                : t("🧾 রসিদ বদলান", "🧾 Change receipt"), false);
        recBtn.setOnClickListener(v -> { if (requireGold("রসিদের ছবি","Receipt photo")) pickReceiptPhoto(); });
        recRow.addView(recBtn, lpWeight());
        if (!fReceipt.isEmpty()) {
            gapH(recRow, 8);
            Button viewRec = btn(t("দেখুন", "View"), false);
            viewRec.setOnClickListener(v -> showReceipt(fReceipt));
            recRow.addView(viewRec);
            gapH(recRow, 8);
            Button rmRec = btn(t("সরান", "Remove"), false);
            rmRec.setOnClickListener(v -> { fReceipt = ""; render(); });
            recRow.addView(rmRec);
        }
        fc.addView(recRow, lpW());

        Button save = btn(editTxnId > 0
                ? t("✅ বদল Save করুন", "✅ Save changes")
                : t("✅ হিসাব যোগ করুন", "✅ Add entry"), true);
        save.setMinimumHeight(dp(54));
        save.setOnClickListener(v -> saveTxn());
        root.addView(save, lpW());
        if (editTxnId > 0) {
            gap(root, 9);
            Button del = btn(t("🗑️ এই হিসাব মুছে ফেলুন", "🗑️ Delete this entry"), false);
            del.setTextColor(RED);
            del.setOnClickListener(v -> confirmDialog(
                    t("মুছে ফেলবেন?", "Delete this entry?"),
                    t("এই হিসাবটা মুছে যাবে। মুছার পর কিছুক্ষণ ফিরিয়ে আনার সুযোগ থাকবে।",
                            "This entry will be deleted. You can undo for a few seconds."),
                    () -> {
                        Db.Txn snapshot = db().getTxn(editTxnId);
                        db().deleteTxn(editTxnId);
                        editTxnId = 0;
                        onBackPressed();
                        showUndo(t("হিসাব মুছে ফেলা হয়েছে।", "Entry deleted."),
                                () -> db().restoreTxn(snapshot));
                    }));
            root.addView(del, lpW());
        }
    }
    android.text.TextWatcher simpleWatcher(InputCb cb) {
        return new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) { cb.done(s.toString()); }
            public void afterTextChanged(android.text.Editable s) {}
        };
    }
    interface IdCb { void picked(long id); }
    String normalizeAccountName(String name) {
        return name == null ? "" : name.toLowerCase(Locale.US)
                .replaceAll("[^\\p{L}\\p{N}]", "");
    }
    List<Db.Account> pickerAccountsCache = null;
    long pickerAccountsCacheAt = 0;
    Db.Account findExistingPickerAccount(String type, String cardType,
                                         String... names) {
        // Picker build calls this ~90 times; don't re-query each time.
        if (pickerAccountsCache == null
                || System.currentTimeMillis() - pickerAccountsCacheAt > 3000) {
            pickerAccountsCache = db().listAccounts();
            pickerAccountsCacheAt = System.currentTimeMillis();
        }
        for (Db.Account a : pickerAccountsCache) {
            boolean sameType = type.equals(a.type)
                    || ("other".equals(type) && a.type != null
                            && a.type.startsWith("other"));
            if (!sameType) continue;
            if (cardType != null && !cardType.isEmpty()
                    && !cardType.equalsIgnoreCase(
                            a.cardType == null ? "" : a.cardType)) continue;
            String existing = normalizeAccountName(a.name);
            for (String n : names)
                if (!existing.isEmpty()
                        && existing.equals(normalizeAccountName(n))) return a;
        }
        return null;
    }
    /** Select an existing account, or create it on the spot (v2.9:
     *  the Add Entry picker lists every possible account, not only
     *  the ones already created). Free 5-account limit still applies. */
    void pickOrCreateAccount(AppDialog dlg, String name, String type,
                             String cardType, int color, IdCb cb,
                             String... aliases) {
        Db.Account existing = findExistingPickerAccount(type, cardType,
                aliases.length > 0 ? aliases : new String[]{name});
        if (existing != null) {
            dlg.dismiss();
            cb.picked(existing.id);
            return;
        }
        if (!isGold() && db().listAccounts().size() >= 5) {
            dlg.dismiss();
            requireGold("সীমাহীন খাতা (সাধারণদের ৫টি পর্যন্ত)",
                    "Unlimited accounts (free: up to 5)");
            return;
        }
        Db.Account a = new Db.Account();
        a.name = name;
        a.type = type;
        a.cardType = cardType == null ? "" : cardType;
        a.currency = "exchange".equals(type) ? "USDT"
                : "wallet".equals(type) && !"ওয়ালেট (Wallet)".equals(name)
                        && !"Wallet".equals(name) ? "USD" : "BDT";
        a.opening = 0;
        a.branch = "";
        a.color = color;
        a.pinned = 0;
        a.hidden = 0;
        long id = db().addAccount(a);
        pickerAccountsCache = null;
        dlg.dismiss();
        toast(t("✅ নতুন খাতা তৈরি হয়েছে: ", "✅ New account created: ") + name);
        cb.picked(id);
    }
    void promptCustomPickerAccount(AppDialog dlg, String type, IdCb cb) {
        dlg.dismiss();
        inputDialogChecked(t("✏️ অন্যান্য — খাতার নাম লিখুন",
                        "✏️ Other — write the account name"),
                "", false, val -> {
                    String n = val.trim();
                    if (n.isEmpty()) return t("নাম লিখুন।", "Enter a name.");
                    Db.Account existing =
                            findExistingPickerAccount(type, "", n);
                    if (existing != null) { cb.picked(existing.id); return null; }
                    if (!isGold() && db().listAccounts().size() >= 5) {
                        requireGold("সীমাহীন খাতা (সাধারণদের ৫টি পর্যন্ত)",
                                "Unlimited accounts (free: up to 5)");
                        return null;
                    }
                    Db.Account a = new Db.Account();
                    a.name = n;
                    a.type = type;
                    a.cardType = "";
                    a.currency = "exchange".equals(type) ? "USDT" : "BDT";
                    a.opening = 0;
                    a.branch = "";
                    a.color = Color.parseColor("#78716C");
                    long id = db().addAccount(a);
                    pickerAccountsCache = null;
                    toast(t("✅ নতুন খাতা তৈরি হয়েছে: ",
                            "✅ New account created: ") + n);
                    cb.picked(id);
                    return null;
                });
    }
    LinearLayout pickerAccountRow(View badge, String title, String sub,
                                  String right, int border) {
        LinearLayout line = row();
        LinearLayout.LayoutParams lp2 = lpW();
        lp2.topMargin = dp(4); lp2.bottomMargin = dp(4);
        line.setLayoutParams(lp2);
        line.setBackground(roundBg(BG, border != 0 ? border : BORDER, 14));
        pad(line, 10, 8, 10, 8);
        line.addView(badge);
        gapH(line, 11);
        LinearLayout mid = col();
        mid.addView(tv(title, 14.5f, true, TEXT));
        if (sub != null && !sub.isEmpty())
            mid.addView(tv(sub, 11.5f, false, MUTED));
        line.addView(mid, lpWeight());
        if (right != null && !right.isEmpty()) {
            TextView rv = tv(right, 13, true, GOLD2);
            rv.setGravity(Gravity.END);
            line.addView(rv);
        }
        return line;
    }
    TextView pickerSectionHeader(String text) {
        TextView h = tv(text, 13.5f, true, GOLD2);
        h.setPadding(dp(2), dp(12), dp(2), dp(4));
        return h;
    }
    void pickAccount(String title, IdCb cb) {
        // v2.9: existing accounts first (ALL of them — zero/negative
        // balance and hidden included), then EVERY possible new
        // account: all mobile banking, all Bangladesh banks, all
        // digital exchanges, cash, card types, wallet and custom.
        // Tapping a not-yet-created one creates it immediately.
        LinearLayout box = col(); pad(box, 18, 8, 18, 0);
        box.addView(tv(t("আপনার খাতা, আর নতুন সব খাতা — যেটায় চাপ দেবেন সেটাই তৈরি হয়ে বেছে যাবে।",
                        "Your accounts plus every new one — tap any and it is created and selected."),
                12, true, MUTED));
        gap(box, 7);
        EditText search = input(t("🔎 বাংলা বা English-এ খুঁজুন (বিকাশ, bank, Binance…)",
                        "🔎 Search Bangla or English (bKash, bank, Binance…)"),
                "", false);
        box.addView(search, lpW());
        gap(box, 6);
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setScrollbarFadingEnabled(false);
        LinearLayout list = col();
        sv.addView(list);
        box.addView(sv, new LinearLayout.LayoutParams(-1, dp(520)));
        AppDialog dlg = appDialog(title, box, null, null,
                t("বাতিল", "Cancel"), null, null, null);
        Runnable build = () -> {
            list.removeAllViews();
            String q = search.getText().toString().trim()
                    .toLowerCase(Locale.US);
            boolean limitReached = !isGold()
                    && db().listAccounts().size() >= 5;
            int shown = 0;
            // ---- existing accounts ----
            List<Db.Account> accs = db().listAccounts();
            LinearLayout existingBox = col();
            int existingShown = 0;
            for (Db.Account a : accs) {
                String hay = ((a.name == null ? "" : a.name) + " "
                        + accountTypeLabel(a.type) + " "
                        + (a.cardType == null ? "" : a.cardType))
                        .toLowerCase(Locale.US);
                if (!q.isEmpty() && !hay.contains(q)) continue;
                existingShown++;
                String sub = accountTypeLabel(a.type)
                        + (a.cardType != null && !a.cardType.isEmpty()
                                ? " • " + a.cardType : "")
                        + (a.branch != null && !a.branch.isEmpty()
                                ? " • " + t("শাখা: ", "Branch: ") + a.branch : "")
                        + (a.hidden != 0 ? " • "
                                + t("মোটে যোগ হয় না", "not in total") : "");
                String cur2 = a.currency == null ? "BDT" : a.currency;
                double bal2 = accountBalanceOwn(a);
                String right = moneyCur(bal2, cur2);
                String bracket = bdtBracket(bal2, cur2);
                if (bracket == null)
                    right += "\n" + t("(⚠️ দাম আসেনি)", "(⚠️ no price)");
                else if (!bracket.isEmpty())
                    right += "\n" + bracket;
                LinearLayout line = pickerAccountRow(accountBadge(a, 44),
                        (a.pinned != 0 ? "📌 " : "") + a.name, sub, right,
                        a.color);
                final long aid = a.id;
                line.setOnClickListener(v -> { dlg.dismiss(); cb.picked(aid); });
                existingBox.addView(line);
            }
            if (existingShown > 0) {
                list.addView(pickerSectionHeader(t("👛 আমার খাতা (",
                        "👛 My accounts (") + bnNum(String.valueOf(accs.size()))
                        + t("টি) — ০ ব্যালেন্সের খাতাও আছে",
                                ") — zero-balance accounts included")));
                list.addView(existingBox);
                shown += existingShown;
            }
            // ---- every possible new account ----
            String[][][] brandGroups = {MOBILE_BD, BANKS_BD, EXCHANGES, WALLETS};
            String[] groupTypes = {"mobile", "bank", "exchange", "wallet"};
            String[] groupHeads = {
                t("📱 মোবাইল ব্যাংকিং — সব (", "📱 Mobile banking — all (")
                        + bnNum(String.valueOf(MOBILE_BD.length)) + ")",
                t("🏦 ব্যাংক — বাংলাদেশের সব (", "🏦 Banks — all Bangladesh (")
                        + bnNum(String.valueOf(BANKS_BD.length)) + ")",
                t("🪙 ডিজিটাল এক্সচেঞ্জ / ক্রিপ্টো — সব (", "🪙 Digital exchanges / crypto — all (")
                        + bnNum(String.valueOf(EXCHANGES.length)) + ")",
                t("👛 ওয়ালেট — সব (", "👛 Wallets — all (")
                        + bnNum(String.valueOf(WALLETS.length)) + ")",
            };
            for (int g = 0; g < brandGroups.length; g++) {
                LinearLayout groupBox = col();
                int groupShown = 0;
                for (String[] e : brandGroups[g]) {
                    String hay = (e[0] + " " + e[1] + " " + e[5] + " " + e[6]
                            + " " + accountTypeLabel(groupTypes[g]))
                            .toLowerCase(Locale.US);
                    if (!q.isEmpty() && !hay.contains(q)) continue;
                    groupShown++;
                    Db.Account already = findExistingPickerAccount(
                            groupTypes[g], "", e[0], e[1]);
                    String sub = (bn() ? e[0] : e[1]) + " • "
                            + (bn() ? e[5] : e[6]) + " • "
                            + (already != null
                                    ? t("✓ খাতা আছে — চাপ দিলে বেছে যাবে",
                                            "✓ already added — tap to select")
                                    : t("চাপ দিলেই নতুন খাতা তৈরি হবে",
                                            "tap to create this account"));
                    int col;
                    try { col = Color.parseColor(e[4]); }
                    catch (Exception ex) { col = 0; }
                    LinearLayout line = pickerAccountRow(
                            brandBadge(e[3], e[4], e[2], 44),
                            bn() ? e[1] : e[0], sub,
                            already != null ? "✓"
                                    : (limitReached ? "🔒👑" : "➕"), col);
                    final String type = groupTypes[g];
                    final String[] entry = e;
                    final int color = col;
                    line.setOnClickListener(v -> pickOrCreateAccount(dlg,
                            bn() ? entry[1] : entry[0], type, "", color, cb,
                            entry[0], entry[1]));
                    groupBox.addView(line);
                }
                // custom name inside each group
                String customHay = ("other custom অন্যান্য নিজের "
                        + accountTypeLabel(groupTypes[g])).toLowerCase(Locale.US);
                if (q.isEmpty() || customHay.contains(q)) {
                    groupShown++;
                    LinearLayout line = pickerAccountRow(
                            goldCircle("✏️", 44),
                            t("অন্যান্য (Custom)", "Other (Custom)"),
                            t("নিজের নাম লিখে নতুন খাতা তৈরি করুন",
                                    "Write your own name to create it"),
                            limitReached ? "🔒👑" : "➕", 0);
                    final String type = groupTypes[g];
                    line.setOnClickListener(v ->
                            promptCustomPickerAccount(dlg, type, cb));
                    groupBox.addView(line);
                }
                if (groupShown > 0) {
                    list.addView(pickerSectionHeader(groupHeads[g]));
                    list.addView(groupBox);
                    shown += groupShown;
                }
            }
            // ---- cash / card / wallet / other types ----
            String[][] generic = {
                {"cash", "", t("নগদ (Cash)", "Cash"), "💵", "Cash|নগদ|নগদ (Cash)"},
                {"wallet", "", t("ওয়ালেট (Wallet)", "Wallet"), "👛", "Wallet|ওয়ালেট|ওয়ালেট (Wallet)"},
                {"card", "Visa Debit", "Visa Debit Card", "💳", "Visa Debit Card"},
                {"card", "Visa Credit", "Visa Credit Card", "💳", "Visa Credit Card"},
                {"card", "Mastercard Debit", "Mastercard Debit Card", "💳", "Mastercard Debit Card"},
                {"card", "Mastercard Credit", "Mastercard Credit Card", "💳", "Mastercard Credit Card"},
            };
            LinearLayout genericBox = col();
            int genericShown = 0;
            for (String[] gen : generic) {
                String hay = (gen[2] + " " + gen[0] + " " + gen[1] + " "
                        + accountTypeLabel(gen[0])).toLowerCase(Locale.US);
                if (!q.isEmpty() && !hay.contains(q)) continue;
                genericShown++;
                Db.Account already = findExistingPickerAccount(
                        gen[0], gen[1], gen[4].split("\\|"));
                LinearLayout line = pickerAccountRow(goldCircle(gen[3], 44),
                        gen[2],
                        accountTypeLabel(gen[0]) + " • " + (already != null
                                ? t("✓ খাতা আছে — চাপ দিলে বেছে যাবে",
                                        "✓ already added — tap to select")
                                : t("চাপ দিলেই নতুন খাতা তৈরি হবে",
                                        "tap to create this account")),
                        already != null ? "✓"
                                : (limitReached ? "🔒👑" : "➕"), 0);
                final String[] gg = gen;
                line.setOnClickListener(v -> pickOrCreateAccount(dlg,
                        gg[2], gg[0], gg[1], 0, cb, gg[4].split("\\|")));
                genericBox.addView(line);
            }
            String otherHay = "other custom অন্যান্য নিজের ধরন";
            if (q.isEmpty() || otherHay.contains(q)) {
                genericShown++;
                LinearLayout line = pickerAccountRow(goldCircle("🧾", 44),
                        t("অন্যান্য ধরন (Custom)", "Other type (Custom)"),
                        t("নিজের নাম লিখে নতুন খাতা তৈরি করুন",
                                "Write your own name to create it"),
                        limitReached ? "🔒👑" : "➕", 0);
                line.setOnClickListener(v ->
                        promptCustomPickerAccount(dlg, "other", cb));
                genericBox.addView(line);
            }
            if (genericShown > 0) {
                list.addView(pickerSectionHeader(
                        t("💵 নগদ, কার্ড, ওয়ালেট ও অন্যান্য",
                                "💵 Cash, card, wallet & other")));
                list.addView(genericBox);
                shown += genericShown;
            }
            if (shown == 0)
                list.addView(tv(t("কিছু পাওয়া যায়নি। অন্য নামে খুঁজুন।",
                        "Nothing found. Try another name."),
                        12.5f, false, MUTED));
            if (limitReached)
                list.addView(tv(t("🔒👑 সাধারণদের ৫টি খাতা পর্যন্ত — নতুন খাতা বানাতে Gold Member লাগবে।",
                        "🔒👑 Free includes up to 5 accounts — creating more needs Gold Member."),
                        11.5f, true, GOLD2));
        };
        final Runnable[] buildPending = {null};
        search.addTextChangedListener(simpleWatcher(v -> {
            if (buildPending[0] != null)
                handler.removeCallbacks(buildPending[0]);
            buildPending[0] = () -> build.run();
            handler.postDelayed(buildPending[0], 180);
        }));
        build.run();
    }
    void pickDate(String current, InputCb cb) {
        // Custom app-style calendar (never the system DatePicker):
        // gold-bordered card, month arrows, week-start aware,
        // today ring, selected day filled, holidays marked.
        String safeCurrent = isValidIsoDate(current) ? current : today();
        final Calendar shown = calOf(safeCurrent);
        shown.set(Calendar.DAY_OF_MONTH, 1);
        final String[] selected = {safeCurrent};
        LinearLayout box = col();
        AppDialog dlg = appDialog(t("📅 তারিখ বেছে নিন", "📅 Choose date"),
                box,
                t("ঠিক আছে", "OK"), () -> cb.done(selected[0]),
                t("বাতিল", "Cancel"), null,
                t("আজ", "Today"), () -> cb.done(today()));
        Runnable[] build = {null};
        build[0] = () -> {
            box.removeAllViews();
            String monthIso = fmtDate(shown).substring(0, 7);
            LinearLayout nav = row();
            TextView prev = tv("‹", 24, true, GOLD2);
            prev.setGravity(Gravity.CENTER);
            prev.setLayoutParams(lp(dp(42), dp(42)));
            prev.setBackground(roundBg(iconBg(), GOLD, 999));
            prev.setContentDescription(t("আগের মাস", "Previous month"));
            prev.setOnClickListener(v -> {
                shown.add(Calendar.MONTH, -1); build[0].run();
            });
            nav.addView(prev);
            TextView monthTv = tv(monthLabel(monthIso), 17, true, TEXT);
            monthTv.setGravity(Gravity.CENTER);
            nav.addView(monthTv, lpWeight());
            TextView next = tv("›", 24, true, GOLD2);
            next.setGravity(Gravity.CENTER);
            next.setLayoutParams(lp(dp(42), dp(42)));
            next.setBackground(roundBg(iconBg(), GOLD, 999));
            next.setContentDescription(t("পরের মাস", "Next month"));
            next.setOnClickListener(v -> {
                shown.add(Calendar.MONTH, 1); build[0].run();
            });
            nav.addView(next);
            box.addView(nav, lpW());
            gap(box, 8);
            TextView selTv = tv(dateLabel(selected[0]), 13, true, GOLD2);
            selTv.setGravity(Gravity.CENTER);
            box.addView(selTv, lpW());
            gap(box, 8);
            int startDow = weekStartDay();
            LinearLayout headRow = row();
            for (int i = 0; i < 7; i++) {
                int dow = ((startDow - 1 + i) % 7) + 1;
                TextView h = tv(weekDayName(dow, false), 11.5f, true,
                        weeklyHolidays().contains(dow) ? RED : MUTED);
                h.setGravity(Gravity.CENTER);
                headRow.addView(h, lpWeight());
            }
            box.addView(headRow, lpW());
            gap(box, 5);
            Calendar first = (Calendar) shown.clone();
            int offset = (first.get(Calendar.DAY_OF_WEEK) - startDow + 7) % 7;
            int days = first.getActualMaximum(Calendar.DAY_OF_MONTH);
            int cells = offset + days;
            int rows = (cells + 6) / 7;
            for (int r = 0; r < rows; r++) {
                LinearLayout week = row();
                LinearLayout.LayoutParams wp = lpW();
                wp.bottomMargin = dp(4);
                week.setLayoutParams(wp);
                for (int colI = 0; colI < 7; colI++) {
                    int dayNum = r * 7 + colI - offset + 1;
                    if (dayNum < 1 || dayNum > days) {
                        View empty = new View(this);
                        week.addView(empty, lpWeight());
                        continue;
                    }
                    Calendar dc = (Calendar) shown.clone();
                    dc.set(Calendar.DAY_OF_MONTH, dayNum);
                    String iso = fmtDate(dc);
                    boolean isSel = iso.equals(selected[0]);
                    boolean isToday = iso.equals(today());
                    boolean holiday = weeklyHolidays()
                            .contains(dc.get(Calendar.DAY_OF_WEEK));
                    TextView cell = tv(bnNum(String.valueOf(dayNum)),
                            14.5f, isSel || isToday,
                            isSel ? ONACCENT : holiday ? RED : TEXT);
                    cell.setGravity(Gravity.CENTER);
                    cell.setIncludeFontPadding(false);
                    cell.setLayoutParams(new LinearLayout.LayoutParams(
                            0, dp(42), 1f));
                    cell.setBackground(roundBg(
                            isSel ? ACCENT : isToday ? iconBg() : BG,
                            isSel || isToday ? GOLD : BORDER, 12));
                    cell.setContentDescription(dateLabel(iso));
                    cell.setOnClickListener(v -> {
                        selected[0] = iso;
                        build[0].run();
                    });
                    week.addView(cell);
                    if (colI < 6) gapH(week, 4);
                }
                box.addView(week, lpW());
            }
        };
        build[0].run();
    }
    void saveTxn() {
        double amount = evalExpr(fExpr);
        if (!Double.isFinite(amount) || amount <= 0) {
            toastLong(t("পরিমাণ ঠিকমতো বসান (০-এর বেশি)।",
                    "Enter a valid amount (more than 0)."));
            return;
        }
        if (amount > 1e12) {
            toastLong(t("পরিমাণ অনেক বড়।", "Amount is too large."));
            return;
        }
        if (fAccountId == 0 || accountById(fAccountId) == null) {
            toastLong(t("খাতা বেছে নিন।", "Choose an account."));
            return;
        }
        if (!fType.equals("transfer")) {
            Db.Category chosenCat = categoryById(fCategoryId);
            if (fCategoryId == 0 || chosenCat == null
                    || !fType.equals(chosenCat.type)) {
                toastLong(t("খাত (Category) বেছে নিন।", "Choose a category."));
                return;
            }
        }
        // Gold gate re-checked at save (currency chips alone are not enough).
        if (editTxnId == 0 && !isGold() && !Gold.freeCurrency(fCurrency)) {
            requireGold("সব currency/crypto", "All currencies/crypto");
            return;
        }
        if (!isValidIsoDate(fDate)) {
            toastLong(t("তারিখ ঠিকমতো বেছে নিন।", "Choose a valid date."));
            return;
        }
        if (fType.equals("transfer")) {
            if (fToAccountId == 0 || accountById(fToAccountId) == null) {
                toastLong(t("কোন খাতায় যাবে, তা বেছে নিন।", "Choose the destination account."));
                return;
            }
            if (fToAccountId == fAccountId) {
                toastLong(t("একই খাতায় Transfer হয় না — অন্য খাতা বেছে নিন।",
                        "Cannot transfer to the same account."));
                return;
            }
        }
        double rate = 1;
        if (!"BDT".equals(fCurrency)) {
            rate = parseD(fRate);
            if (rate <= 0 || !Double.isFinite(rate) || rate > 1e12) {
                toastLong(t("লাইভ দাম আনা হয়নি — 🔄 Refresh করুন, অথবা Rate হাতে বসান।",
                        "No live price yet — tap Refresh, or type the rate manually."));
                return;
            }
        }
        if (!fType.equals("transfer") && isOtherCategory(categoryById(fCategoryId))
                && fCustomCategory != null && !fCustomCategory.trim().isEmpty()) {
            long cid = resolveCustomCategory(fCustomCategory, fType);
            if (cid > 0) fCategoryId = cid;
        }
        Db.Txn tx = new Db.Txn();
        tx.id = editTxnId;
        tx.type = fType;
        // BDT: 2 decimals; foreign/crypto: 8 (0.00125 BTC must survive).
        double scale = "BDT".equals(fCurrency) ? 100.0 : 100000000.0;
        tx.amount = Math.round(amount * scale) / scale;
        if (tx.amount <= 0 || !Double.isFinite(tx.amount)) {
            toastLong(t("পরিমাণ খুব ছোট — Save করা যাচ্ছে না।",
                    "Amount is too small to save."));
            return;
        }
        tx.rate = rate;
        tx.currency = fCurrency;
        tx.accountId = fAccountId;
        tx.toAccountId = fType.equals("transfer") ? fToAccountId : 0;
        if (fType.equals("transfer")) {
            Db.Account destAcc = accountById(fToAccountId);
            String destCur = destAcc == null || destAcc.currency == null
                    ? "BDT" : destAcc.currency;
            tx.toCurrency = destCur;
            if (destCur.equals(fCurrency)) {
                tx.toAmount = tx.amount;
            } else {
                double toAmt = parseD(fToExpr);
                if (toAmt <= 0) {
                    double dstRate = rateFor(destCur);
                    if (dstRate > 0 && rate > 0) toAmt = amount * rate / dstRate;
                }
                if (toAmt <= 0 || !Double.isFinite(toAmt) || toAmt > 1e12) {
                    toastLong(t("ওই খাতায় কত যাবে (" + destCur + ") তা ঠিকমতো বসান — Rate এখনো আসেনি বা পরিমাণ ঠিক নয়।",
                            "Enter a valid amount received (" + destCur + ") — no rate yet, or the amount is invalid."));
                    return;
                }
                double tScale = "BDT".equals(destCur) ? 100.0 : 100000000.0;
                tx.toAmount = Math.round(toAmt * tScale) / tScale;
                if (tx.toAmount <= 0) {
                    toastLong(t("ওই খাতায় যাওয়ার পরিমাণ খুব ছোট — Save করা যাচ্ছে না।",
                            "Received amount is too small to save."));
                    return;
                }
            }
        }
        tx.categoryId = fType.equals("transfer") ? 0 : fCategoryId;
        tx.date = Db.parseDay(fDate == null || fDate.isEmpty() ? today() : fDate);
        tx.note = fNote == null ? "" : fNote.trim();
        tx.member = (isGold() || editTxnId > 0) && fMember != null
                ? fMember.trim() : "";
        tx.receipt = fReceipt == null ? "" : fReceipt;
        if (editTxnId > 0) db().updateTxn(tx); else db().addTxn(tx);
        try { ExpenseWidget.updateAll(this); } catch (Exception ignored) {}
        // Budget warning right after saving an expense.
        String warn = "";
        String txDay = iso(tx.date);
        if ("expense".equals(fType) && txDay.compareTo(monthStart(thisMonth())) >= 0
                && txDay.compareTo(monthEnd(thisMonth())) <= 0) {
            double totalBudget = budgetAmountFor(0, thisMonth());
            double spent = db().sumBdt("expense", monthStart(thisMonth()), monthEnd(thisMonth()));
            if (totalBudget > 0 && spent >= totalBudget)
                warn = t(" 🚨 এ মাসের Budget শেষ!", " 🚨 Monthly budget exceeded!");
            else if (totalBudget > 0 && spent >= totalBudget * 0.8)
                warn = t(" ⚠️ Budget-এর ৮০% শেষ!", " ⚠️ 80% of budget used!");
        }
        toastLong(t("✅ হিসাব যোগ হয়েছে।", "✅ Entry saved.") + warn);
        if (sp().getBoolean("sound_vibrate", false)) {
            try {
                android.media.ToneGenerator tg = new android.media.ToneGenerator(
                        android.media.AudioManager.STREAM_NOTIFICATION, 60);
                tg.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 120);
            } catch (Exception ignored) {}
            try {
                android.os.Vibrator vib = (android.os.Vibrator)
                        getSystemService(VIBRATOR_SERVICE);
                if (vib != null) vib.vibrate(60);
            } catch (Exception ignored) {}
        }
        editTxnId = 0;
        onBackPressed();
    }

    // ---------- voice entry ----------
    static final int REQ_VOICE = 61, REQ_RECEIPT = 62, REQ_EXPORT = 63,
            REQ_IMPORT = 64, REQ_AUTO_FOLDER = 65, REQ_EXPORT_ENC = 67;
    void startVoiceEntry() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, bn() ? "bn-BD" : "en-US");
        i.putExtra(RecognizerIntent.EXTRA_PROMPT,
                t("পরিমাণ বলুন, যেমন: পাঁচশো টাকা বাজার", "Say the amount, e.g. five hundred"));
        externalIntent = true;
        try { startActivityForResult(i, REQ_VOICE); }
        catch (Exception e) {
            externalIntent = false;
            toastLong(t("এই ফোনে Voice সুবিধা পাওয়া যায়নি।",
                    "Voice input is not available on this phone."));
        }
    }
    /** Parse an amount from spoken text (Bangla/English digits, হাজার/লাখ). */
    double parseSpokenAmount(String text) {
        if (text == null) return Double.NaN;
        String s = text;
        String bnDigits = "০১২৩৪৫৬৭৮৯";
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            int idx = bnDigits.indexOf(c);
            sb.append(idx >= 0 ? (char) ('0' + idx) : c);
        }
        s = sb.toString().replace(",", "");
        Matcher m = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(হাজার|লাখ|কোটি|thousand|lakh|lac|crore|k)?",
                Pattern.CASE_INSENSITIVE).matcher(s);
        if (m.find()) {
            double v = parseD(m.group(1));
            String unit = m.group(2);
            if (unit != null) {
                String u = unit.toLowerCase(Locale.US);
                if (u.equals("হাজার") || u.equals("thousand") || u.equals("k")) v *= 1000;
                else if (u.equals("লাখ") || u.equals("lakh") || u.equals("lac")) v *= 100000;
                else if (u.equals("কোটি") || u.equals("crore")) v *= 10000000;
            }
            return v;
        }
        // Sequential number-word parsing (Bangla + English):
        // "দুই হাজার পাঁচশো" = 2500, "এক লাখ বিশ হাজার" = 120000.
        // Longest-match-first over the whole string got these wrong.
        java.util.Map<String, Double> words = new java.util.HashMap<>();
        String[][] wordDef = {
            {"শূন্য","0"},{"এক","1"},{"দুই","2"},{"তিন","3"},{"চার","4"},
            {"পাঁচ","5"},{"ছয়","6"},{"সাত","7"},{"আট","8"},{"নয়","9"},
            {"দশ","10"},{"এগারো","11"},{"বারো","12"},{"তেরো","13"},
            {"চৌদ্দ","14"},{"পনেরো","15"},{"ষোলো","16"},{"সতেরো","17"},
            {"আঠারো","18"},{"ঊনিশ","19"},{"বিশ","20"},{"ত্রিশ","30"},
            {"চল্লিশ","40"},{"পঞ্চাশ","50"},{"ষাট","60"},{"সত্তর","70"},
            {"আশি","80"},{"নব্বই","90"},
            {"zero","0"},{"one","1"},{"two","2"},{"three","3"},
            {"four","4"},{"five","5"},{"six","6"},{"seven","7"},
            {"eight","8"},{"nine","9"},{"ten","10"},{"eleven","11"},
            {"twelve","12"},{"twenty","20"},{"thirty","30"},
            {"forty","40"},{"fifty","50"},{"sixty","60"},
            {"seventy","70"},{"eighty","80"},{"ninety","90"},
        };
        for (String[] w : wordDef) words.put(w[0], parseD(w[1]));
        java.util.Map<String, Double> mult = new java.util.HashMap<>();
        mult.put("শো", 100.0); mult.put("শত", 100.0);
        mult.put("hundred", 100.0);
        mult.put("হাজার", 1000.0); mult.put("thousand", 1000.0);
        mult.put("লাখ", 100000.0); mult.put("lakh", 100000.0);
        mult.put("lac", 100000.0);
        mult.put("কোটি", 10000000.0); mult.put("crore", 10000000.0);
        // Compound hundreds as single tokens (পাঁচশো = 500).
        java.util.Map<String, Double> compound = new java.util.HashMap<>();
        compound.put("একশো", 100.0); compound.put("দুইশো", 200.0);
        compound.put("তিনশো", 300.0); compound.put("চারশো", 400.0);
        compound.put("পাঁচশো", 500.0); compound.put("ছয়শো", 600.0);
        compound.put("সাতশো", 700.0); compound.put("আটশো", 800.0);
        compound.put("নয়শো", 900.0);
        double total = 0, current = 0;
        boolean any = false;
        for (String tok : s.toLowerCase(Locale.US).split("[^\\p{L}\\p{N}.]+")) {
            if (tok.isEmpty()) continue;
            if (compound.containsKey(tok)) {
                current += compound.get(tok); any = true;
            } else if (words.containsKey(tok)) {
                current += words.get(tok); any = true;
            } else if (mult.containsKey(tok)) {
                double mul = mult.get(tok);
                if (mul == 100.0) {
                    current = (current == 0 ? 1 : current) * 100.0;
                } else {
                    total += (current == 0 ? 1 : current) * mul;
                    current = 0;
                }
                any = true;
            } else if (tok.matches("\\d+(\\.\\d+)?")) {
                current += parseD(tok); any = true;
            }
        }
        total += current;
        return any && total > 0 ? total : Double.NaN;
    }
    /**
     * Pick a photo from Photos/Gallery — never the file manager
     * (user rule 2026-12-30, v3.9). The old ACTION_GET_CONTENT +
     * chooser opened Files/file-manager style pickers, so it is
     * now only a last-resort fallback for a phone with no gallery
     * app at all (feature must not become a dead button).
     *  1. Android 13+ (API 33): system Photo Picker
     *     (MediaStore.ACTION_PICK_IMAGES) — the Photos picker.
     *  2. Older Android: ACTION_PICK on the MediaStore images
     *     collection — opens the Gallery/Photos app directly.
     * No createChooser anywhere here: a chooser is what let file
     * managers into the list. The returned Uri carries a read
     * grant and onActivityResult copies it to private storage
     * immediately, exactly as before.
     */
    void pickPhotoFromGallery(int req) {
        externalIntent = true;
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                Intent i = new Intent(
                        "android.provider.action.PICK_IMAGES");
                i.setType("image/*");
                startActivityForResult(i, req);
                return;
            } catch (Exception ignored) {
                // No system Photo Picker on this device; fall
                // through to the Gallery intent below.
            }
        }
        try {
            Intent i = new Intent(Intent.ACTION_PICK);
            i.setDataAndType(
                    android.provider.MediaStore.Images.Media
                            .EXTERNAL_CONTENT_URI,
                    "image/*");
            startActivityForResult(i, req);
            return;
        } catch (Exception ignored) {
            // No Gallery/Photos app; last resort below so picking
            // a photo still works instead of failing outright.
        }
        try {
            Intent i = new Intent(Intent.ACTION_GET_CONTENT);
            i.setType("image/*");
            i.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(i, req);
        } catch (Exception e) {
            externalIntent = false;
            toast(t("ছবি বেছে নেওয়া যাচ্ছে না।", "Cannot pick a photo."));
        }
    }
    void pickReceiptPhoto() {
        pickPhotoFromGallery(REQ_RECEIPT);
    }
    String copyReceiptToPrivate(Uri uri) {
        try {
            File dir = new File(getFilesDir(), "receipts");
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, "receipt-" + System.currentTimeMillis() + ".jpg");
            Bitmap bmp = decodeUriBitmap(uri, 1600);
            if (bmp != null) {
                FileOutputStream fos = new FileOutputStream(out);
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, fos);
                fos.close();
                return out.getAbsolutePath();
            }
            InputStream is = getContentResolver().openInputStream(uri);
            if (is == null) return "";
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) fos.write(buf, 0, n);
            fos.close(); is.close();
            return out.getAbsolutePath();
        } catch (Exception e) { return ""; }
    }

    /** Db search uses LIKE, so % and _ in the query act as wildcards
     *  there; re-filter literally here so "100%" finds only "100%". */
    List<Db.Txn> literalSearchFilter(List<Db.Txn> in, String q) {
        if (q == null || (!q.contains("%") && !q.contains("_")
                && !q.contains("\\"))) return in;
        String needle = q.trim().toLowerCase(Locale.US);
        List<Db.Txn> out = new ArrayList<>();
        for (Db.Txn tx : in) {
            String hay = ((tx.note == null ? "" : tx.note) + " "
                    + (tx.member == null ? "" : tx.member) + " "
                    + (tx.currency == null ? "" : tx.currency) + " "
                    + (tx.type == null ? "" : tx.type) + " "
                    + categoryName(tx.categoryId) + " "
                    + accountName(tx.accountId)).toLowerCase(Locale.US);
            if (hay.contains(needle)) out.add(tx);
        }
        return out;
    }
    // ---------- HISTORY ----------
    void screenHistory(LinearLayout root) {
        LinearLayout sc = card(root);
        LinearLayout searchRow = row();
        EditText searchEt = input(t("🔍 খুঁজুন — নোট, খাত, সদস্য…",
                "🔍 Search note, category, member…"), histQuery, false);
        searchEt.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchRow.addView(searchEt, lpWeight());
        gapH(searchRow, 8);
        Button searchBtn = btn(t("খুঁজুন", "Search"), true);
        Runnable doSearch = () -> { histQuery = searchEt.getText().toString().trim(); histShown = 100; render(); };
        searchBtn.setOnClickListener(v -> doSearch.run());
        searchEt.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { doSearch.run(); return true; }
            return false;
        });
        searchRow.addView(searchBtn);
        sc.addView(searchRow, lpW());
        gap(sc, 10);
        LinearLayout chips = row();
        String[][] chipDef = {
            {"all", t("সব", "All")}, {"expense", t("🔴 খরচ", "🔴 Expense")},
            {"income", t("💚 আয়", "💚 Income")}, {"transfer", "🔁 Transfer"},
        };
        for (String[] cd : chipDef) {
            Button b = btn(cd[1], cd[0].equals(histFilter));
            b.setTextSize(ts(12.5f));
            final String f = cd[0];
            b.setOnClickListener(v -> { histFilter = f; histShown = 100; render(); });
            chips.addView(b, lpWeight());
            if (!cd[0].equals("transfer")) gapH(chips, 6);
        }
        sc.addView(chips, lpW());
        gap(sc, 10);
        LinearLayout monthRow = row();
        Button allMonths = btn(t("সব মাস", "All months"), histMonth.isEmpty());
        allMonths.setTextSize(ts(12.5f));
        allMonths.setOnClickListener(v -> { histMonth = ""; histShown = 100; render(); });
        monthRow.addView(allMonths, lpWeight());
        gapH(monthRow, 6);
        String shownMonth = histMonth.isEmpty() ? thisMonth() : histMonth;
        Button prev = btn("‹", false);
        prev.setOnClickListener(v -> { histMonth = shiftMonth(shownMonth, -1); histShown = 100; render(); });
        monthRow.addView(prev);
        gapH(monthRow, 6);
        Button thisM = btn(monthLabel(shownMonth), !histMonth.isEmpty());
        thisM.setTextSize(ts(12.5f));
        thisM.setOnClickListener(v -> { histMonth = shownMonth; histShown = 100; render(); });
        monthRow.addView(thisM, lpWeight());
        gapH(monthRow, 6);
        Button next = btn("›", false);
        next.setOnClickListener(v -> { histMonth = shiftMonth(shownMonth, 1); histShown = 100; render(); });
        monthRow.addView(next);
        sc.addView(monthRow, lpW());

        // v3.7 pagination: totals come from SQL aggregates and only
        // one page of entries is loaded/rendered, however large the
        // history grows. "Show more" loads the next page.
        String fromDay = histMonth.isEmpty() ? "" : monthStart(histMonth);
        String toDay = histMonth.isEmpty() ? "" : monthEnd(histMonth);
        double[] stats = db().historyStats(histQuery, histFilter, fromDay, toDay);
        int totalCount = (int) stats[0];
        double sumIn = stats[1], sumOut = stats[2];
        List<Db.Txn> filtered = db().historyPage(histQuery, histFilter,
                fromDay, toDay, histShown, 0);
        LinearLayout sum = card(root);
        LinearLayout sumRow = row();
        sumRow.addView(statBox(t("💚 মোট আয়", "💚 Income"), moneyMain(sumIn), ACCENT2), lpWeight());
        gapH(sumRow, 8);
        sumRow.addView(statBox(t("🔴 মোট খরচ", "🔴 Expense"), moneyMain(sumOut), RED), lpWeight());
        gapH(sumRow, 8);
        sumRow.addView(statBox(t("🧾 হিসাব সংখ্যা", "🧾 Entries"),
                bnNum(String.valueOf(totalCount)), TEXT), lpWeight());
        sum.addView(sumRow, lpW());

        if (filtered.isEmpty()) {
            emptyState(root, "🧾",
                    t("কোনো হিসাব পাওয়া যায়নি", "No entries found"),
                    db().listAccounts().isEmpty()
                            ? t("আগে একটি খাতা বানান, তারপর হিসাব যোগ করুন।",
                                    "Create an account first, then add entries.")
                            : t("খোঁজা/ছাঁকনি বদলে দেখুন, অথবা নতুন হিসাব যোগ করুন।",
                                    "Try a different search/filter, or add a new entry."),
                    t("➕ নতুন হিসাব", "➕ Add Entry"), () -> openAdd("expense", 0));
            return;
        }
        // Day totals from SQL per shown day (full day, not just page).
        HashMap<String, double[]> daySums = new HashMap<>();
        for (Db.Txn tx : filtered) {
            String d = iso(tx.date);
            if (!daySums.containsKey(d))
                daySums.put(d, new double[]{
                        db().sumBdt("income", d, d),
                        db().sumBdt("expense", d, d)});
        }
        String lastDate = "";
        LinearLayout dayCard = null;
        for (Db.Txn tx : filtered) {
            if (!iso(tx.date).equals(lastDate)) {
                lastDate = iso(tx.date);
                dayCard = card(root);
                LinearLayout dh = row();
                dh.addView(tv(dateLabel(iso(tx.date)), 13.5f, true, TEXT), lpWeight());
                double[] ds = daySums.get(lastDate);
                double dayIn = ds == null ? 0 : ds[0];
                double dayOut = ds == null ? 0 : ds[1];
                String daySum = balancesHidden() ? "••••"
                        : (dayIn > 0 ? "+৳" + num(dayIn) + "  " : "")
                        + (dayOut > 0 ? "-৳" + num(dayOut) : "");
                dh.addView(tv(daySum.trim(), 12.5f, true, MUTED));
                dayCard.addView(dh);
            } else if (dayCard != null) {
                divider(dayCard);
            }
            txnRow(dayCard, tx, false);
        }
        if (totalCount > filtered.size()) {
            LinearLayout moreCard = card(root);
            moreCard.addView(tv(t("আরও ", "And ")
                    + bnNum(String.valueOf(totalCount - filtered.size()))
                    + t("টি হিসাব আছে।", " more entries."),
                    12.5f, false, MUTED));
            gap(moreCard, 8);
            Button moreBtn = btn(t("⬇️ আরও দেখুন", "⬇️ Show more"), true);
            moreBtn.setOnClickListener(v -> { histShown += 100; render(); });
            moreCard.addView(moreBtn, lpW());
        }
    }
    void screenDayTxns(LinearLayout root, String date) {
        List<Db.Txn> txns = sortedTxns(db().listTxns(date, date));
        double sumIn = 0, sumOut = 0;
        for (Db.Txn tx : txns) {
            if ("income".equals(tx.type)) sumIn += txnBdt(tx);
            if ("expense".equals(tx.type)) sumOut += txnBdt(tx);
        }
        LinearLayout sum = card(root);
        sum.addView(tv(dateLabel(date), 16, true, TEXT));
        gap(sum, 8);
        LinearLayout sumRow = row();
        sumRow.addView(statBox(t("💚 আয়", "💚 Income"), moneyMain(sumIn), ACCENT2), lpWeight());
        gapH(sumRow, 8);
        sumRow.addView(statBox(t("🔴 খরচ", "🔴 Expense"), moneyMain(sumOut), RED), lpWeight());
        sum.addView(sumRow, lpW());
        if (txns.isEmpty()) {
            emptyState(root, "🧾", t("এই দিনে কোনো হিসাব নেই", "No entries this day"),
                    t("নতুন হিসাব যোগ করতে নিচের ➕ বাটন চাপুন।",
                            "Tap the ➕ button below to add an entry."),
                    t("➕ নতুন হিসাব", "➕ Add Entry"), () -> {
                        openAdd("expense", 0);
                        fDate = date;
                        render();
                    });
            return;
        }
        LinearLayout c = card(root);
        for (int i = 0; i < txns.size(); i++) {
            if (i > 0) divider(c);
            txnRow(c, txns.get(i), false);
        }
    }

    // ---------- ACCOUNTS ----------
    void accountRow(LinearLayout parent, Db.Account a, boolean manage) {
        gap(parent, 8);
        LinearLayout line = row();
        if (a.color != 0) {
            View stripe = new View(this);
            stripe.setBackground(roundBg(a.color, a.color, 999));
            stripe.setLayoutParams(lp(dp(5), dp(44)));
            line.addView(stripe);
            gapH(line, 7);
        }
        line.addView(accountBadge(a, 44));
        gapH(line, 11);
        LinearLayout mid = col();
        mid.addView(tv((a.pinned != 0 ? "📌 " : "") + a.name, 14.5f, true, TEXT));
        String[] br2 = brandFor((a.name == null ? "" : a.name) + " "
                + (a.cardType == null ? "" : a.cardType), a.type);
        StringBuilder sub2 = new StringBuilder();
        if (br2 != null) sub2.append(br2[2]).append(" • ");
        sub2.append(accountTypeLabel(a.type));
        if (a.cardType != null && !a.cardType.isEmpty())
            sub2.append(" • ").append(a.cardType);
        if (a.branch != null && !a.branch.isEmpty())
            sub2.append(" • ").append(t("শাখা: ", "Branch: ")).append(a.branch);
        sub2.append(" • ").append(a.currency == null ? "BDT" : a.currency);
        if (a.hidden != 0)
            sub2.append(" • ").append(t("মোটে যোগ হয় না", "not in total"));
        mid.addView(tv(sub2.toString(), 11.5f, false, MUTED));
        line.addView(mid, lpWeight());
        double bal = accountBalanceOwn(a);
        String cur = a.currency == null ? "BDT" : a.currency;
        LinearLayout amtCol = col();
        amtCol.setGravity(Gravity.END);
        // Main figure = balance in the account's own currency/crypto.
        TextView bv = tv(moneyCur(bal, cur), 18, true, bal < 0 ? RED : TEXT);
        bv.setGravity(Gravity.END);
        bv.setSingleLine(true);
        bv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bv.setAutoSizeTextTypeUniformWithConfiguration(
                11, 18, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        amtCol.addView(bv);
        // Below, in brackets: BDT equivalent at the live price.
        String bracket = bdtBracket(bal, cur);
        if (bracket == null) {
            TextView warn = tv(t("(দাম এখনো আসেনি)", "(price not loaded yet)"),
                    11, false, AMBER);
            warn.setGravity(Gravity.END);
            amtCol.addView(warn);
        } else if (!bracket.isEmpty()) {
            TextView bvBdt = tv(bracket, 11.5f, true, GOLD2);
            bvBdt.setGravity(Gravity.END);
            bvBdt.setSingleLine(true);
            amtCol.addView(bvBdt);
        }
        line.addView(amtCol);
        gapH(line, 6);
        line.addView(tv("✏️", 15, false, GOLD2));
        line.addView(tv("›", 20, true, GOLD2));
        // Tap any account (Home or Wallet) to edit it / its opening
        // balance; long-press for the Edit/Delete menu.
        line.setClickable(true);
        line.setLongClickable(true);
        line.setContentDescription(a.name);
        line.setOnClickListener(v -> accountDialog(a));
        line.setOnLongClickListener(v -> {
            accountActionsDialog(a);
            return true;
        });
        parent.addView(line, lpW());
    }
    /** Open History with no leftover search/filter/month, from the top. */
    void openFullHistory() {
        histQuery = "";
        histFilter = "all";
        histMonth = "";
        histShown = 100;
        tabScroll.remove("history|");
        goRoot("history");
    }
    /** One Wallet recent-history row: date, added/removed/transfer,
     *  account(s) and signed amount. Tap opens the full History. */
    void walletHistoryRow(LinearLayout parent, Db.Txn tx) {
        LinearLayout line = row();
        LinearLayout.LayoutParams p = lpW();
        p.topMargin = dp(6); p.bottomMargin = dp(6);
        line.setLayoutParams(p);
        boolean transfer = "transfer".equals(tx.type);
        boolean income = "income".equals(tx.type);
        line.addView(goldCircle(transfer ? "🔁" : categoryIcon(tx.categoryId), 44));
        gapH(line, 11);
        LinearLayout mid = col();
        String what = tx.note != null && !tx.note.isEmpty()
                ? tx.note : categoryName(tx.categoryId);
        String title = transfer
                ? t("Transfer", "Transfer")
                        + (tx.note != null && !tx.note.isEmpty() ? " • " + tx.note : "")
                : (income ? t("যোগ হয়েছে", "Added") : t("বাদ গেছে", "Removed"))
                        + " • " + what;
        TextView ti = tv(title, 14.5f, true, TEXT);
        ti.setSingleLine(true);
        ti.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mid.addView(ti);
        StringBuilder sub = new StringBuilder(dateShort(iso(tx.date))).append(" • ");
        if (transfer) {
            sub.append(accountName(tx.accountId)).append(" → ")
                    .append(accountName(tx.toAccountId));
        } else {
            sub.append(accountName(tx.accountId));
            if (tx.note != null && !tx.note.isEmpty())
                sub.append(" • ").append(categoryName(tx.categoryId));
        }
        if (tx.member != null && !tx.member.isEmpty())
            sub.append(" • 👨‍👩‍👧 ").append(tx.member);
        if (tx.receipt != null && !tx.receipt.isEmpty()) sub.append(" • 🧾");
        TextView su = tv(sub.toString(), 11.5f, false, MUTED);
        su.setSingleLine(true);
        su.setEllipsize(android.text.TextUtils.TruncateAt.END);
        mid.addView(su);
        line.addView(mid, lpWeight());
        LinearLayout amt = col();
        amt.setGravity(Gravity.END);
        int col = income ? INCOME : transfer ? GOLD2 : RED;
        TextView av = tv(moneySigned(txnBdt(tx), tx.type), 14.5f, true, col);
        av.setGravity(Gravity.END);
        av.setSingleLine(true);
        amt.addView(av);
        String secondary = "";
        if (transfer && tx.toAmount > 0 && tx.toCurrency != null
                && !tx.toCurrency.isEmpty() && !tx.toCurrency.equals(tx.currency)) {
            secondary = "→ " + moneyCur(tx.toAmount, tx.toCurrency);
        } else if (tx.currency != null && !"BDT".equals(tx.currency)) {
            secondary = (income ? "+" : transfer ? "" : "-")
                    + moneyCur(tx.amount, tx.currency);
        }
        if (!secondary.isEmpty()) {
            TextView cv = tv(secondary, 10.5f, false, MUTED);
            cv.setGravity(Gravity.END);
            cv.setSingleLine(true);
            amt.addView(cv);
        }
        line.addView(amt);
        gapH(line, 4);
        line.addView(tv("›", 20, true, GOLD2));
        line.setClickable(true);
        line.setContentDescription(title + ", " + sub);
        line.setOnClickListener(v -> openFullHistory());
        parent.addView(line);
    }
    /** Recent entries under the Wallet accounts. The header, every row
     *  and the footer button all open the full Transaction History. */
    void walletRecentHistory(LinearLayout root) {
        // Fetch one extra only to know whether older entries exist.
        List<Db.Txn> recent = db().recentTxns(9);
        boolean hasMore = recent.size() > 8;
        int shown = Math.min(8, recent.size());
        LinearLayout c = card(root);
        LinearLayout header = row();
        header.addView(tv(t("🧾 সাম্প্রতিক History", "🧾 Recent History"),
                16, true, TEXT), lpWeight());
        TextView all = tv(t("সব History ›", "All History ›"), 12.5f, true, ACCENT2);
        all.setPadding(dp(6), dp(6), dp(6), dp(6));
        header.addView(all);
        header.setClickable(true);
        header.setContentDescription(t("সব History দেখুন", "See full History"));
        header.setOnClickListener(v -> openFullHistory());
        c.addView(header);
        gap(c, 3);
        c.addView(tv(hasMore
                        ? t("সর্বশেষ ৮টি — কখন, কোন খাতায় কত যোগ/বাদ হয়েছে। চাপ দিলে সব History খুলবে।",
                                "Latest 8 — when, which account, and how much was added/removed. Tap for full History.")
                        : t("কখন, কোন খাতায় কত যোগ/বাদ হয়েছে। চাপ দিলে সব History খুলবে।",
                                "When, which account, and how much was added/removed. Tap for full History."),
                12, false, MUTED));
        if (shown == 0) {
            gap(c, 10);
            c.addView(tv(t("এখনো কোনো আয়, খরচ বা Transfer যোগ হয়নি। হিসাব যোগ করলেই এখানে তারিখ, খাতা আর পরিমাণ দেখা যাবে।",
                            "No income, expense or transfer yet. Once you add an entry, its date, account and amount will appear here."),
                    12.5f, false, MUTED));
        } else {
            for (int i = 0; i < shown; i++) {
                if (i > 0) divider(c);
                walletHistoryRow(c, recent.get(i));
            }
        }
        gap(c, 10);
        Button allBtn = btn(t("🧾 সব History দেখুন ›", "🧾 See Full History ›"), false);
        allBtn.setOnClickListener(v -> openFullHistory());
        c.addView(allBtn, lpW());
        c.setClickable(true);
        c.setContentDescription(t("সাম্প্রতিক History — সব History দেখতে চাপ দিন",
                "Recent History — tap to see full History"));
        c.setOnClickListener(v -> openFullHistory());
    }
    void screenAccounts(LinearLayout root) {
        List<Db.Account> accounts = db().listAccounts();
        LinearLayout head = card(root);
        addTotalValueCard(head);
        gap(head, 10);
        head.addView(tv(t("শুধু চোখের আইকনে চাপ দিলে Balance লুকাবে/দেখাবে। খাতায় চাপ দিলে Edit খুলবে (ভেতরে Delete button-ও আছে); খাতায় লম্বা চাপ দিলে Edit/Delete menu আসবে।",
                "Only the eye icon hides/shows balances. Tap an account to edit it (Delete button inside); long-press an account for the Edit/Delete menu."),
                12, false, Color.parseColor("#AEB6C2")));
        boolean hasForeign = false;
        for (Db.Account a : accounts) {
            String c2 = a.currency == null ? "BDT" : a.currency;
            if (!"BDT".equals(c2)) { hasForeign = true; break; }
        }
        if (hasForeign) {
            if (!hasUnratedForeignAccount()) {
                gap(head, 4);
                head.addView(tv(t("💱 Dollar/crypto খাতা live দামে টাকায় বদলে মোটে যোগ করা হয়েছে।",
                        "💱 Dollar/crypto accounts are converted at live prices into this total."),
                        11.5f, true, Color.parseColor("#D7DCE5")));
            }
            if (CurrencyRates.autoRefreshOn(this) && CurrencyRates.isStale(this))
                handler.postDelayed(() -> refreshRates(false), 400);
        }
        gap(head, 10);
        LinearLayout btnRow = row();
        Button add = btn(t("➕ Balance / নতুন খাতা যোগ", "➕ Add Balance / New Account"), true);
        add.setOnClickListener(v -> accountDialog(null));
        btnRow.addView(add, lpWeight());
        gapH(btnRow, 8);
        Button transfer = btn("🔁 Transfer", false);
        transfer.setOnClickListener(v -> openAdd("transfer", 0));
        btnRow.addView(transfer, lpWeight());
        head.addView(btnRow, lpW());
        if (accounts.isEmpty()) {
            emptyState(root, "👛", t("এখনো কোনো খাতা নেই", "No accounts yet"),
                    t("নগদ, ব্যাংক বা বিকাশ — প্রথম খাতাটা বানান। শুরুর ব্যালেন্স থাকলে বসাতে পারবেন, না থাকলে ০ রাখুন।",
                            "Cash, bank or mobile banking — create your first account. Add an opening balance if you have one, or keep 0."),
                    t("➕ খাতা বানান", "➕ Add Account"), () -> accountDialog(null));
            walletRecentHistory(root);
            return;
        }
        LinearLayout ah2 = row();
        LinearLayout.LayoutParams ahp = lpW(); ahp.bottomMargin = dp(8);
        ah2.setLayoutParams(ahp);
        ah2.addView(tv(t("👛 সব খাতা (All Accounts)", "👛 All Accounts"), 16, true, TEXT), lpWeight());
        ah2.addView(tv(bnNum(String.valueOf(accounts.size())), 12, true, GOLD2));
        root.addView(ah2);
        for (Db.Account a : accounts) {
            LinearLayout ac2 = card(root);
            accountRow(ac2, a, true);
        }
        walletRecentHistory(root);
    }
    void confirmDeleteAccount(Db.Account a) { confirmDeleteAccount(a, null); }
    void confirmDeleteAccount(Db.Account a, Runnable onCancel) {
        if (a == null) return;
        confirmDialog(t("খাতা মুছে ফেলবেন?", "Delete this account?"),
                t("খাতাটা মুছে যাবে। এই খাতার হিসাবগুলো History-তে থেকে যাবে, কিন্তু ব্যালেন্সে আর যোগ হবে না।",
                        "The account will be deleted. Its entries stay in History but no longer count in balances."),
                () -> {
                    Db.Account snapshot = db().getAccount(a.id);
                    db().deleteAccount(a.id);
                    render();
                    if (snapshot != null)
                        showUndo(t("খাতা মুছে ফেলা হয়েছে।", "Account deleted."),
                                () -> db().restoreAccount(snapshot));
                }, onCancel);
    }
    void accountActionsDialog(Db.Account a) {
        if (a == null) return;
        String[] items = {
                t("✏️ খাতা ও ব্যালেন্স বদলান", "✏️ Edit account & balance"),
                t("🗑️ খাতা মুছে ফেলুন", "🗑️ Delete account")};
        menuDialog("👛 " + a.name, items, which -> {
            if (which == 0) accountDialog(a);
            else confirmDeleteAccount(a);
        });
    }
    void accountDialog(Db.Account existing) {
        if (existing == null && !isGold() && db().listAccounts().size() >= 5) {
            requireGold("সীমাহীন খাতা (সাধারণদের ৫টি পর্যন্ত)",
                    "Unlimited accounts (free: up to 5)");
            return;
        }
        LinearLayout box = col(); pad(box, 20, 10, 20, 0);
        ScrollView acctSv = new ScrollView(this);
        acctSv.addView(box);
        final Runnable[] refreshSections = {null};
        // v3.0: EVERY wallet option visible at the top of Add
        // Balance / New Account — all mobile banking, all banks,
        // digital exchanges/crypto, wallets, cash and cards.
        // (Before, the brand list only appeared after changing
        // Type, so most options looked missing.)
        fieldLabel(box, t("সব অপশন থেকে বেছে নিন", "Choose from every option"));
        String[] quickLabels = {
            t("📱 মোবাইল ব্যাংকিং (", "📱 Mobile banking (")
                    + bnNum(String.valueOf(MOBILE_BD.length)) + t("টি)", ")"),
            t("🏦 ব্যাংক — সব (", "🏦 Banks — all (")
                    + bnNum(String.valueOf(BANKS_BD.length)) + t("টি)", ")"),
            t("🪙 এক্সচেঞ্জ/ক্রিপ্টো (", "🪙 Exchange/crypto (")
                    + bnNum(String.valueOf(EXCHANGES.length)) + t("টি)", ")"),
            t("👛 ওয়ালেট (", "👛 Wallets (")
                    + bnNum(String.valueOf(WALLETS.length)) + t("টি)", ")"),
            t("💵 নগদ (Cash)", "💵 Cash"),
            t("💳 কার্ড (Card)", "💳 Card"),
        };
        Button[] quickBtns = new Button[quickLabels.length];
        for (int i = 0; i < quickLabels.length; i += 2) {
            LinearLayout qr = row();
            for (int j = i; j < Math.min(i + 2, quickLabels.length); j++) {
                quickBtns[j] = btn(quickLabels[j], false);
                quickBtns[j].setTextSize(ts(12.5f));
                qr.addView(quickBtns[j], lpWeight());
                if (j == i) gapH(qr, 8);
            }
            box.addView(qr, lpW());
            gap(box, 8);
        }
        box.addView(tv(t("বিকাশ, নগদ, রকেট, উপায়, শিওরক্যাশসহ সব মোবাইল ব্যাংকিং • বাংলাদেশের সব ব্যাংক • Binanceসহ সব ডিজিটাল এক্সচেঞ্জ • Payoneer, Wise, PayPalসহ সব ওয়ালেট — যেটায় চাপ দেবেন নাম, logo আর ধরন নিজে বসে যাবে।",
                        "All mobile banking (bKash, Nagad, Rocket, Upay, SureCash…) • all Bangladesh banks • all digital exchanges (Binance…) • all wallets (Payoneer, Wise, PayPal…) — tap any and its name, logo and type fill in."),
                11.5f, false, MUTED));
        gap(box, 12);
        fieldLabel(box, t("খাতার নাম", "Account name"));
        EditText nameEt = input(t("যেমন: নগদ, বিকাশ, ব্যাংক", "e.g. Cash, bKash, Bank"),
                existing == null ? "" : existing.name, false);
        box.addView(nameEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("ধরন (Type)", "Type"));
        String[] typeKeys = {"cash", "bank", "mobile", "exchange", "card", "wallet", "other"};
        String[] typeLabels = new String[typeKeys.length];
        for (int i = 0; i < typeKeys.length; i++)
            typeLabels[i] = accountTypeIcon(typeKeys[i]) + " " + accountTypeLabel(typeKeys[i]);
        final int[] typeSel = {0};
        String existingCustomType = "";
        if (existing != null && existing.type != null
                && existing.type.startsWith("other")) {
            typeSel[0] = typeKeys.length - 1;
            if (existing.type.startsWith("other:"))
                existingCustomType = existing.type.substring(6);
        } else if (existing != null)
            for (int i = 0; i < typeKeys.length; i++)
                if (typeKeys[i].equals(existing.type)) typeSel[0] = i;
        Button typeBtn = btn(typeLabels[typeSel[0]] + "  ▾", false);
        box.addView(typeBtn, lpW());
        LinearLayout customTypeBox = col();
        gap(customTypeBox, 10);
        fieldLabel(customTypeBox, t("✏️ অন্যান্য — নিজের ধরনের নাম লিখুন",
                "✏️ Other — write your own type name"));
        EditText customTypeEt = input(
                t("যেমন: সমিতি, দোকানের ক্যাশ, পকেট মানি",
                        "e.g. Samity, Shop cash, Pocket money"),
                existingCustomType, false);
        customTypeBox.addView(customTypeEt, lpW());
        customTypeBox.setVisibility(
                "other".equals(typeKeys[typeSel[0]]) ? View.VISIBLE : View.GONE);
        box.addView(customTypeBox, lpW());
        typeBtn.setOnClickListener(v -> showPicker(t("ধরন বেছে নিন", "Choose type"),
                typeLabels, typeSel[0], idx -> {
                    typeSel[0] = idx;
                    typeBtn.setText(typeLabels[idx] + "  ▾");
                    boolean other = "other".equals(typeKeys[idx]);
                    customTypeBox.setVisibility(other ? View.VISIBLE : View.GONE);
                    if (refreshSections[0] != null) refreshSections[0].run();
                    if (other) customTypeEt.requestFocus();
                }));

        // Bank / mobile-banking searchable selection with real logo preview.
        LinearLayout brandBox = col();
        gap(brandBox, 12);
        fieldLabel(brandBox, t("তালিকা থেকে বেছে নিন (logo-সহ)",
                "Choose from list (with logo)"));
        LinearLayout brandPreview = row();
        brandPreview.setBackground(roundBg(BG, BORDER, 14));
        pad(brandPreview, 10, 8, 10, 8);
        brandBox.addView(brandPreview, lpW());
        gap(brandBox, 8);
        Button brandBtn = btn(t("🔎 তালিকা থেকে বেছে নিন", "🔎 Choose from list"), false);
        brandBox.addView(brandBtn, lpW());
        box.addView(brandBox, lpW());
        final String[][] selectedBrand = {null};
        Runnable drawBrandPreview = () -> {
            brandPreview.removeAllViews();
            String[] e = selectedBrand[0];
            if (e != null) {
                brandPreview.addView(brandBadge(e[3], e[4], e[2], 46));
                gapH(brandPreview, 11);
                LinearLayout mid = col();
                mid.addView(tv(bn() ? e[1] : e[0], 14.5f, true, TEXT));
                mid.addView(tv((bn() ? e[0] : e[1]) + " • " + (bn() ? e[5] : e[6]),
                        11.5f, false, MUTED));
                brandPreview.addView(mid, lpWeight());
            } else {
                String[] br = brandFor(nameEt.getText().toString(), typeKeys[typeSel[0]]);
                if (br != null) {
                    brandPreview.addView(brandBadge(br[0], br[1],
                            br.length > 3 ? br[3] : "", 46));
                    gapH(brandPreview, 11);
                    brandPreview.addView(tv(br[2], 14.5f, true, TEXT), lpWeight());
                } else {
                    brandPreview.addView(tv(t("এখনো বেছে নেওয়া হয়নি — তালিকা থেকে বেছে নিলে logo-সহ নাম বসে যাবে।",
                            "Not chosen yet — pick from the list to fill the name with its logo."),
                            12, false, MUTED), lpWeight());
                }
            }
        };
        brandBtn.setOnClickListener(v -> brandPicker(typeKeys[typeSel[0]], e -> {
            selectedBrand[0] = e;
            nameEt.setText(bn() && !"অন্যান্য".equals(e[5]) ? e[1] : e[0]);
            drawBrandPreview.run();
        }));
        nameEt.addTextChangedListener(simpleWatcher(v -> {
            if (selectedBrand[0] == null) drawBrandPreview.run();
        }));
        // Card type (Visa/Mastercard debit/credit + Other custom).
        LinearLayout cardBox = col();
        gap(cardBox, 12);
        fieldLabel(cardBox, t("কার্ডের ধরন (Card Type)", "Card type"));
        String[] cardKeys = {"Visa Debit", "Visa Credit", "Mastercard Debit",
                "Mastercard Credit", "Other"};
        String[] cardLabels = {"Visa Debit", "Visa Credit", "Mastercard Debit",
                "Mastercard Credit", t("✏️ অন্যান্য (Custom)", "✏️ Other (Custom)")};
        final int[] cardSel = {cardKeys.length - 1};
        String existingCard = existing == null || existing.cardType == null
                ? "" : existing.cardType;
        for (int i = 0; i < cardKeys.length - 1; i++)
            if (cardKeys[i].equalsIgnoreCase(existingCard)) cardSel[0] = i;
        if (existingCard.isEmpty()) cardSel[0] = 0;
        Button cardBtn = btn(cardLabels[cardSel[0]] + "  ▾", false);
        cardBox.addView(cardBtn, lpW());
        LinearLayout customCardBox = col();
        gap(customCardBox, 10);
        fieldLabel(customCardBox, t("✏️ অন্যান্য — কার্ডের ধরন লিখুন",
                "✏️ Other — write the card type"));
        EditText customCardEt = input(t("যেমন: Amex Credit, Nexus Debit",
                "e.g. Amex Credit, Nexus Debit"),
                cardSel[0] == cardKeys.length - 1 ? existingCard : "", false);
        customCardBox.addView(customCardEt, lpW());
        customCardBox.setVisibility(cardSel[0] == cardKeys.length - 1
                && !existingCard.isEmpty() ? View.VISIBLE : View.GONE);
        cardBox.addView(customCardBox, lpW());
        cardBtn.setOnClickListener(v -> showPicker(t("কার্ডের ধরন বেছে নিন", "Choose card type"),
                cardLabels, cardSel[0], idx -> {
                    cardSel[0] = idx;
                    cardBtn.setText(cardLabels[idx] + "  ▾");
                    boolean other = idx == cardKeys.length - 1;
                    customCardBox.setVisibility(other ? View.VISIBLE : View.GONE);
                    if (other) customCardEt.requestFocus();
                }));
        box.addView(cardBox, lpW());
        refreshSections[0] = () -> {
            String tk = typeKeys[typeSel[0]];
            brandBox.setVisibility("bank".equals(tk) || "mobile".equals(tk)
                    || "exchange".equals(tk) || "wallet".equals(tk)
                    ? View.VISIBLE : View.GONE);
            brandBtn.setText("bank".equals(tk)
                    ? t("🏦 ব্যাংকের তালিকা থেকে বেছে নিন", "🏦 Choose from bank list")
                    : "exchange".equals(tk)
                            ? t("🪙 এক্সচেঞ্জের তালিকা থেকে বেছে নিন", "🪙 Choose from exchange list")
                            : "wallet".equals(tk)
                                    ? t("👛 ওয়ালেটের তালিকা থেকে বেছে নিন", "👛 Choose from wallet list")
                                    : t("📱 মোবাইল ব্যাংকিংয়ের তালিকা থেকে বেছে নিন",
                                            "📱 Choose from mobile banking list"));
            cardBox.setVisibility("card".equals(tk) ? View.VISIBLE : View.GONE);
            drawBrandPreview.run();
        };
        refreshSections[0].run();
        gap(box, 12);
        fieldLabel(box, t("মুদ্রা (Currency)", "Currency"));
        List<String> curList = CurrencyRates.symbols(this);
        if (existing != null && existing.currency != null
                && !curList.contains(existing.currency)) curList.add(existing.currency);
        final int[] curSel = {0};
        if (existing != null)
            for (int i = 0; i < curList.size(); i++)
                if (curList.get(i).equals(existing.currency)) curSel[0] = i;
        Button curBtn = btn(curList.get(curSel[0]) + "  ▾", false);
        curBtn.setOnClickListener(v -> {
            String[] items = new String[curList.size() + 1];
            for (int i = 0; i < curList.size(); i++) items[i] = curList.get(i);
            items[curList.size()] = t("✏️ অন্যান্য (Custom)", "✏️ Other (Custom)");
            showPicker(t("মুদ্রা বেছে নিন", "Choose currency"), items, curSel[0], idx -> {
                if (idx < curList.size()) {
                    String picked = curList.get(idx);
                    boolean unchanged = existing != null
                            && picked.equals(existing.currency);
                    if (!unchanged && !isGold() && !Gold.freeCurrency(picked)) {
                        requireGold("সব currency/crypto (সাধারণদের BDT, USD, EUR, GBP, INR, USDT, BTC, ETH)",
                                "All currencies/crypto (free: BDT, USD, EUR, GBP, INR, USDT, BTC, ETH)");
                        return;
                    }
                    curSel[0] = idx;
                    curBtn.setText(curList.get(idx) + "  ▾");
                } else {
                    if (!requireGold("নিজের বানানো currency/crypto",
                            "Custom currencies/crypto")) return;
                    inputDialogChecked(t("✏️ অন্যান্য — মুদ্রার Symbol লিখুন",
                                    "✏️ Other — write the currency symbol"),
                            "", false, val -> {
                                String sym = val.trim().toUpperCase(Locale.US);
                                if (sym.isEmpty())
                                    return t("Symbol লিখুন।", "Enter a symbol.");
                                if (!curList.contains(sym)) {
                                    CurrencyRates.add(this, sym, sym, "fiat", "");
                                    curList.add(sym);
                                }
                                curSel[0] = curList.indexOf(sym);
                                curBtn.setText(sym + "  ▾");
                                return null;
                            });
                }
            });
        });
        box.addView(curBtn, lpW());
        gap(box, 12);
        fieldLabel(box, t("শুরুর ব্যালেন্স (Opening Balance)", "Opening balance"));
        EditText openEt = input("0", existing == null ? ""
                : trimNum(existing.opening), true);
        box.addView(openEt, lpW());
        box.addView(tv(t("খাতায় আগে থেকে থাকা টাকা। না থাকলে খালি/০ রাখুন।",
                "Money already in this account. Leave empty/0 if none."), 11, false, MUTED));

        gap(box, 12);
        fieldLabel(box, t("শাখা (Branch) — নাম বা নম্বর, ইচ্ছা হলে",
                "Branch name or number (optional)"));
        EditText branchEt = input(t("যেমন: ধানমন্ডি শাখা / 0123", "e.g. Dhanmondi Branch / 0123"),
                existing == null ? "" : existing.branch, false);
        box.addView(branchEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("খাতার রঙ (Account Color)", "Account colour"));
        final int[] colorSel = {existing == null ? 0 : existing.color};
        String[] acctColorHex = {"#22C55E", "#0EA5E9", "#F59E0B", "#EF4444",
                "#8B5CF6", "#EC4899", "#E2136E", "#D4AF37"};
        LinearLayout colorRow = row();
        List<View> colorDots = new ArrayList<>();
        List<Integer> colorDotCols = new ArrayList<>();
        final EditText[] customColorRef = {null};
        Runnable redrawColorDots = () -> {
            for (int i = 0; i < colorDots.size(); i++) {
                int c = colorDotCols.get(i);
                colorDots.get(i).setBackground(roundBg(c,
                        colorSel[0] == c ? TEXT : c, 999));
            }
        };
        for (String hex : acctColorHex) {
            int col = Color.parseColor(hex);
            View dot = new View(this);
            dot.setBackground(roundBg(col, colorSel[0] == col ? TEXT : col, 999));
            dot.setLayoutParams(lp(dp(30), dp(30)));
            dot.setContentDescription(hex);
            dot.setOnClickListener(v -> {
                colorSel[0] = col;
                // Tapped dot wins: clear the prefilled hex that used
                // to silently override it on save.
                if (customColorRef[0] != null) customColorRef[0].setText("");
                redrawColorDots.run();
            });
            colorDots.add(dot); colorDotCols.add(col);
            colorRow.addView(dot);
            gapH(colorRow, 7);
        }
        box.addView(colorRow, lpW());
        gap(box, 8);
        fieldLabel(box, t("✏️ অন্যান্য রঙ — Hex code লিখুন (ইচ্ছা হলে)",
                "✏️ Other colour — write a hex code (optional)"));
        EditText customColorEt = input("#RRGGBB",
                existing != null && existing.color != 0
                        ? String.format(Locale.US, "#%06X", existing.color & 0xFFFFFF) : "",
                false);
        customColorRef[0] = customColorEt;
        box.addView(customColorEt, lpW());
        gap(box, 12);
        final boolean[] pinnedSel = {existing != null && existing.pinned != 0};
        final boolean[] hiddenSel = {existing != null && existing.hidden != 0};
        Button pinBtn = btn("", false);
        Button hideBtn = btn("", false);
        Runnable drawToggles = () -> {
            pinBtn.setText(t("📌 প্রিয় খাতা সবার উপরে রাখুন: ", "📌 Pin favourite on top: ")
                    + (pinnedSel[0] ? "ON" : "OFF"));
            hideBtn.setText(t("🙈 মোট Balance থেকে লুকান: ", "🙈 Hide from total balance: ")
                    + (hiddenSel[0] ? "ON" : "OFF"));
        };
        pinBtn.setOnClickListener(v -> { pinnedSel[0] = !pinnedSel[0]; drawToggles.run(); });
        hideBtn.setOnClickListener(v -> { hiddenSel[0] = !hiddenSel[0]; drawToggles.run(); });
        drawToggles.run();
        box.addView(pinBtn, lpW());
        gap(box, 8);
        box.addView(hideBtn, lpW());
        box.addView(tv(t("লুকানো খাতা তালিকায় থাকবে, কিন্তু মোট Balance-এ যোগ হবে না।",
                "A hidden account stays in the list but is not added to the total balance."),
                11, false, MUTED));
        java.util.function.Supplier<String> saveAction = () -> {
                    String name = nameEt.getText().toString().trim();
                    if (name.isEmpty()) {
                        return t("খাতার নাম লিখুন।", "Enter an account name.");
                    }
                    // Changing currency after entries exist would silently
                    // reinterpret history — block it (audit fix).
                    if (existing != null && existing.currency != null
                            && !existing.currency.equals(curList.get(curSel[0]))) {
                        boolean hasTxns = false;
                        for (Db.Txn tx : db().listTxns(null, null))
                            if (tx.accountId == existing.id
                                    || tx.toAccountId == existing.id) {
                                hasTxns = true; break;
                            }
                        if (hasTxns) return t("এই খাতায় হিসাব আছে — এখন currency বদলানো যাবে না। নতুন খাতা বানান।",
                                "This account has entries — currency cannot be changed now. Create a new account.");
                    }
                    Db.Account a = existing == null ? new Db.Account() : existing;
                    a.name = name;
                    String customType = customTypeEt.getText().toString().trim();
                    a.type = "other".equals(typeKeys[typeSel[0]])
                            ? (customType.isEmpty() ? "other" : "other:" + customType)
                            : typeKeys[typeSel[0]];
                    a.currency = curList.get(curSel[0]);
                    a.opening = parseD(openEt.getText().toString());
                    a.branch = branchEt.getText().toString().trim();
                    if ("card".equals(typeKeys[typeSel[0]])) {
                        String cc = customCardEt.getText().toString().trim();
                        a.cardType = cardSel[0] == cardKeys.length - 1
                                ? (cc.isEmpty() ? t("অন্যান্য", "Other") : cc)
                                : cardKeys[cardSel[0]];
                    } else a.cardType = "";
                    int chosenColor = colorSel[0];
                    String hex = customColorEt.getText().toString().trim();
                    if (!hex.isEmpty()) {
                        try { chosenColor = Color.parseColor(hex.startsWith("#") ? hex : "#" + hex); }
                        catch (Exception e) {
                            return t("রঙের Hex code ঠিক নয়। যেমন: #22C55E",
                                    "Invalid colour hex. Example: #22C55E");
                        }
                    }
                    a.color = chosenColor;
                    a.pinned = pinnedSel[0] ? 1 : 0;
                    a.hidden = hiddenSel[0] ? 1 : 0;
                    if (existing == null) db().addAccount(a); else db().updateAccount(a);
                    toast(t("✅ খাতা Save হয়েছে।", "✅ Account saved."));
                    render();
                    return null;
        };
        // Wire the all-options grid now that every control exists.
        java.util.function.BiConsumer<String, String[]> applyBrand =
                (kind, e) -> {
                    for (int i = 0; i < typeKeys.length; i++)
                        if (typeKeys[i].equals(kind)) typeSel[0] = i;
                    typeBtn.setText(typeLabels[typeSel[0]] + "  ▾");
                    customTypeBox.setVisibility(View.GONE);
                    selectedBrand[0] = e;
                    nameEt.setText(bn() ? e[1] : e[0]);
                    try { colorSel[0] = Color.parseColor(e[4]); }
                    catch (Exception ignored) {}
                    customColorEt.setText(""); // brand colour wins
                    redrawColorDots.run();
                    String wantCur = "exchange".equals(kind) ? "USDT"
                            : "wallet".equals(kind) ? "USD" : "BDT";
                    int ci = curList.indexOf(wantCur);
                    if (ci >= 0) {
                        curSel[0] = ci;
                        curBtn.setText(wantCur + "  ▾");
                    }
                    if (refreshSections[0] != null) refreshSections[0].run();
                    toast(t("✅ বেছে নেওয়া হয়েছে: ", "✅ Selected: ")
                            + (bn() ? e[1] : e[0]));
                };
        String[] quickKinds = {"mobile", "bank", "exchange", "wallet"};
        for (int i = 0; i < quickKinds.length; i++) {
            final String kind = quickKinds[i];
            quickBtns[i].setOnClickListener(v ->
                    brandPicker(kind, e -> applyBrand.accept(kind, e)));
        }
        quickBtns[4].setOnClickListener(v -> {
            typeSel[0] = 0;
            typeBtn.setText(typeLabels[0] + "  ▾");
            customTypeBox.setVisibility(View.GONE);
            selectedBrand[0] = null;
            if (nameEt.getText().toString().trim().isEmpty())
                nameEt.setText(t("নগদ (Cash)", "Cash"));
            if (refreshSections[0] != null) refreshSections[0].run();
        });
        quickBtns[5].setOnClickListener(v -> {
            for (int i = 0; i < typeKeys.length; i++)
                if ("card".equals(typeKeys[i])) typeSel[0] = i;
            typeBtn.setText(typeLabels[typeSel[0]] + "  ▾");
            customTypeBox.setVisibility(View.GONE);
            selectedBrand[0] = null;
            if (refreshSections[0] != null) refreshSections[0].run();
        });
        brandBtn.setOnClickListener(v -> {
            String kind = typeKeys[typeSel[0]];
            brandPicker(kind, e -> applyBrand.accept(kind, e));
        });
        AppDialog dlg = appDialog(existing == null
                        ? t("➕ Balance / নতুন খাতা যোগ", "➕ Add Balance / New Account")
                        : t("✏️ খাতা ও ব্যালেন্স বদলান", "✏️ Edit Account & Balance"),
                acctSv,
                t("Save করুন", "Save"), null,
                t("বাতিল", "Cancel"), null,
                existing != null ? t("🗑️ মুছুন", "🗑️ Delete") : null,
                existing != null ? () -> confirmDeleteAccount(existing,
                        () -> accountDialog(existing)) : null);
        wireSaveButton(dlg, saveAction);
    }

    // ---------- CATEGORIES ----------
    static final String[] CAT_ICONS = {"🍚", "🛒", "🚌", "🏠", "💡", "📱", "🏥", "🎓",
            "👕", "🎁", "🍔", "☕", "⛽", "🧾", "💼", "🏦", "📈", "🎮", "✈️", "🕌",
            "👨‍👩‍👧", "🐄", "🌾", "🔧", "💊", "📚", "🎬", "🏋️", "💇", "🧴", "🏷️", "💰"};
    static final String[] CAT_COLOR_HEX = {"#22C55E", "#0EA5E9", "#F59E0B", "#EF4444",
            "#8B5CF6", "#EC4899", "#14B8A6", "#F97316", "#EAB308", "#64748B"};
    static final String[] CAT_COLORS = CAT_COLOR_HEX;
    String catTab = "expense";
    void screenCategories(LinearLayout root) {
        LinearLayout tabs = row();
        Button expTab = btn(t("🔴 খরচের খাত", "🔴 Expense"), catTab.equals("expense"));
        expTab.setOnClickListener(v -> { catTab = "expense"; render(); });
        tabs.addView(expTab, lpWeight());
        gapH(tabs, 8);
        Button incTab = btn(t("💚 আয়ের খাত", "💚 Income"), catTab.equals("income"));
        incTab.setOnClickListener(v -> { catTab = "income"; render(); });
        tabs.addView(incTab, lpWeight());
        root.addView(tabs, lpW());
        gap(root, 11);
        String month = thisMonth();
        List<Db.Category> cats = db().listCategories(catTab);
        LinearLayout c = card(root);
        LinearLayout ch = row();
        ch.addView(tv(catTab.equals("expense")
                ? t("🏷️ খরচের খাতগুলো", "🏷️ Expense Categories")
                : t("🏷️ আয়ের খাতগুলো", "🏷️ Income Categories"), 15, true, TEXT), lpWeight());
        TextView add = tv(t("➕ নতুন", "➕ New"), 12.5f, true, ACCENT2);
        add.setPadding(dp(6), dp(6), dp(6), dp(6));
        add.setOnClickListener(v -> categoryDialog(null, catTab));
        ch.addView(add);
        c.addView(ch);
        c.addView(tv(t("এ মাসে প্রতিটি খাতে কত গেছে/এসেছে। খাত বদলাতে চাপ দিন।",
                "This month's total per category. Tap to edit."), 11.5f, false, MUTED));
        if (cats.isEmpty()) {
            gap(c, 8);
            c.addView(tv(t("এখনো কোনো খাত নেই। ➕ নতুন দিয়ে বানান।",
                    "No categories yet. Add one with ➕ New."), 12.5f, false, MUTED));
        }
        for (Db.Category cat : cats) {
            gap(c, 9);
            LinearLayout line = row();
            TextView ic = tv(cat.icon == null || cat.icon.isEmpty() ? "🏷️" : cat.icon,
                    18, false, TEXT);
            ic.setGravity(Gravity.CENTER);
            int col = cat.color != 0 ? cat.color : ACCENT;
            ic.setBackground(roundBg(iconBg(), col, 12));
            ic.setLayoutParams(lp(dp(42), dp(42)));
            line.addView(ic);
            gapH(line, 11);
            line.addView(tv(cat.name, 14.5f, true, TEXT), lpWeight());
            double sum = db().sumCategoryBdt(cat.id, monthStart(month), monthEnd(month));
            line.addView(tv(money(sum), 13.5f, true,
                    catTab.equals("income") ? ACCENT2 : RED));
            gapH(line, 6);
            line.addView(tv("›", 20, true, MUTED));
            line.setOnClickListener(v -> categoryDialog(cat, catTab));
            c.addView(line, lpW());
        }
        Button addBtn = btn(t("➕ নতুন খাত বানান", "➕ Add Category"), true);
        addBtn.setOnClickListener(v -> categoryDialog(null, catTab));
        root.addView(addBtn, lpW());
    }
    void categoryDialog(Db.Category existing, String type) {
        if (existing == null && !isGold()
                && customCategoryCount() >= 10) {
            requireGold("সীমাহীন নিজের খাত (সাধারণদের ১০টি পর্যন্ত)",
                    "Unlimited custom categories (free: up to 10)");
            return;
        }
        LinearLayout box = col(); pad(box, 20, 10, 20, 0);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        fieldLabel(box, t("খাতের নাম", "Category name"));
        EditText nameEt = input(t("যেমন: বাজার, যাতায়াত, বেতন", "e.g. Groceries, Transport, Salary"),
                existing == null ? "" : existing.name, false);
        box.addView(nameEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("ধরন (Type)", "Type"));
        final String[] typeSel = {existing == null ? type : existing.type};
        LinearLayout typeRow = row();
        Button expB = btn(t("🔴 খরচ", "🔴 Expense"), "expense".equals(typeSel[0]));
        Button incB = btn(t("💚 আয়", "💚 Income"), "income".equals(typeSel[0]));
        expB.setOnClickListener(v -> {
            typeSel[0] = "expense";
            expB.setBackground(roundBg(ACCENT, ACCENT, 14)); expB.setTextColor(ONACCENT);
            incB.setBackground(roundBg(CARD, BORDER, 14)); incB.setTextColor(TEXT);
        });
        incB.setOnClickListener(v -> {
            typeSel[0] = "income";
            incB.setBackground(roundBg(ACCENT, ACCENT, 14)); incB.setTextColor(ONACCENT);
            expB.setBackground(roundBg(CARD, BORDER, 14)); expB.setTextColor(TEXT);
        });
        typeRow.addView(expB, lpWeight());
        gapH(typeRow, 8);
        typeRow.addView(incB, lpWeight());
        box.addView(typeRow, lpW());
        gap(box, 12);
        fieldLabel(box, t("আইকন (Icon) বেছে নিন", "Choose an icon"));
        final String[] iconSel = {existing == null || existing.icon == null
                || existing.icon.isEmpty() ? "🏷️" : existing.icon};
        LinearLayout iconGrid = col();
        box.addView(iconGrid, lpW());
        Runnable buildIcons = () -> {
            iconGrid.removeAllViews();
            LinearLayout gr = null;
            for (int i = 0; i < CAT_ICONS.length; i++) {
                if (i % 8 == 0) {
                    gr = row();
                    LinearLayout.LayoutParams gp = lpW(); gp.bottomMargin = dp(6);
                    gr.setLayoutParams(gp);
                    iconGrid.addView(gr);
                }
                String ic = CAT_ICONS[i];
                TextView cell = tv(ic, 18, false, TEXT);
                cell.setGravity(Gravity.CENTER);
                boolean sel = ic.equals(iconSel[0]);
                cell.setBackground(roundBg(sel ? iconBg() : BG, sel ? ACCENT : BORDER, 10));
                pad(cell, 2, 7, 2, 7);
                cell.setOnClickListener(v -> { iconSel[0] = ic; });
                // re-highlight via dialog rebuild is heavy; mark by background swap:
                cell.setOnClickListener(v -> {
                    iconSel[0] = ic;
                    for (int r = 0; r < iconGrid.getChildCount(); r++) {
                        LinearLayout rowV = (LinearLayout) iconGrid.getChildAt(r);
                        for (int k = 0; k < rowV.getChildCount(); k++) {
                            View child = rowV.getChildAt(k);
                            if (child instanceof TextView)
                                child.setBackground(roundBg(BG, BORDER, 10));
                        }
                    }
                    cell.setBackground(roundBg(iconBg(), ACCENT, 10));
                });
                gr.addView(cell, lpWeight());
                if (i % 8 != 7) gapH(gr, 5);
            }
        };
        buildIcons.run();
        gap(box, 8);
        fieldLabel(box, t("✏️ অন্যান্য আইকন — নিজের Emoji লিখুন (ইচ্ছা হলে)",
                "✏️ Other icon — write your own emoji (optional)"));
        EditText customIconEt = input("Emoji", "", false);
        box.addView(customIconEt, lpW());
        gap(box, 10);
        fieldLabel(box, t("রং (Color) বেছে নিন", "Choose a colour"));
        final int[] colorSel = {existing == null || existing.color == 0
                ? Color.parseColor(CAT_COLORS[0]) : existing.color};
        LinearLayout colorRow = row();
        List<View> catDots = new ArrayList<>();
        List<Integer> catDotCols = new ArrayList<>();
        final EditText[] customCatColorRef = {null};
        for (String colHex : CAT_COLORS) {
            View dot = new View(this);
            int col = Color.parseColor(colHex);
            boolean sel = col == colorSel[0];
            dot.setBackground(roundBg(col, sel ? TEXT : col, 999));
            dot.setLayoutParams(lp(dp(30), dp(30)));
            dot.setContentDescription(colHex);
            dot.setOnClickListener(v -> {
                colorSel[0] = col;
                if (customCatColorRef[0] != null)
                    customCatColorRef[0].setText("");
                for (int i = 0; i < catDots.size(); i++) {
                    int c = catDotCols.get(i);
                    catDots.get(i).setBackground(roundBg(c,
                            c == col ? TEXT : c, 999));
                }
            });
            catDots.add(dot); catDotCols.add(col);
            colorRow.addView(dot);
            gapH(colorRow, 7);
        }
        box.addView(colorRow, lpW());
        gap(box, 8);
        fieldLabel(box, t("✏️ অন্যান্য রঙ — Hex code লিখুন (ইচ্ছা হলে)",
                "✏️ Other colour — write a hex code (optional)"));
        EditText customCatColorEt = input("#RRGGBB", "", false);
        customCatColorRef[0] = customCatColorEt;
        box.addView(customCatColorEt, lpW());
        java.util.function.Supplier<String> saveAction = () -> {
                    String name = nameEt.getText().toString().trim();
                    if (name.isEmpty()) {
                        return t("খাতের নাম লিখুন।", "Enter a category name.");
                    }
                    // Type change would reinterpret every past entry,
                    // budget and recurring item using this category.
                    if (existing != null && existing.type != null
                            && !existing.type.equals(typeSel[0])) {
                        boolean used = false;
                        for (Db.Txn tx : db().listTxns())
                            if (tx.categoryId == existing.id) { used = true; break; }
                        if (!used) for (Db.Recurring r : db().listRecurring())
                            if (r.categoryId == existing.id) { used = true; break; }
                        if (used) return t("এই খাতে আগের হিসাব আছে — খরচ থেকে আয় (বা উল্টো) করা যাবে না। নতুন খাত বানান।",
                                "This category has past entries — its type cannot be changed. Create a new category.");
                    }
                    for (Db.Category other : db().listCategories(typeSel[0])) {
                        if ((existing == null || other.id != existing.id)
                                && other.name != null
                                && other.name.trim().equalsIgnoreCase(name))
                            return t("এই নামে খাত আগেই আছে।",
                                    "A category with this name already exists.");
                    }
                    Db.Category cat = existing == null ? new Db.Category() : existing;
                    cat.name = name;
                    String ci = customIconEt.getText().toString().trim();
                    cat.icon = ci.isEmpty() ? iconSel[0] : ci;
                    cat.type = typeSel[0];
                    cat.color = colorSel[0];
                    String ch = customCatColorEt.getText().toString().trim();
                    if (!ch.isEmpty()) {
                        try { cat.color = Color.parseColor(ch.startsWith("#") ? ch : "#" + ch); }
                        catch (Exception e) {
                            return t("রঙের Hex code ঠিক নয়। যেমন: #22C55E",
                                    "Invalid colour hex. Example: #22C55E");
                        }
                    }
                    if (existing == null) { db().addCategory(cat);
                        sp().edit().putInt("custom_cat_count",
                                sp().getInt("custom_cat_count", 0) + 1).apply();
                    } else db().updateCategory(cat);
                    catTab = typeSel[0];
                    toast(t("✅ খাত Save হয়েছে।", "✅ Category saved."));
                    render();
                    return null;
        };
        AppDialog dlg = appDialog(existing == null ? t("➕ নতুন খাত", "➕ New Category")
                        : t("✏️ খাত বদলান", "✏️ Edit Category"), sv,
                t("Save করুন", "Save"), null,
                t("বাতিল", "Cancel"), null, null, null);
        wireSaveButton(dlg, saveAction);
        if (existing != null) {
            gap(box, 14);
            Button del = btn(t("🗑️ এই খাত মুছে ফেলুন", "🗑️ Delete this category"), false);
            del.setTextColor(RED);
            del.setOnClickListener(v -> {
                // Confirm sits above this dialog: Cancel returns to
                // the form exactly as it was.
                confirmDialog(t("খাত মুছে ফেলবেন?", "Delete this category?"),
                        t("খাতটা মুছে যাবে। আগের হিসাবগুলো History-তে থাকবে।",
                                "The category will be deleted. Past entries stay in History."),
                        () -> {
                            Db.Category snapshot = db().getCategory(existing.id);
                            db().deleteCategory(existing.id);
                            render();
                            dlg.dismiss();
                            showUndo(t("খাত মুছে ফেলা হয়েছে।", "Category deleted."),
                                    () -> db().restoreCategory(snapshot));
                        });
            });
            box.addView(del, lpW());
        }
    }

    // ---------- BUDGETS ----------
    void screenBudgets(LinearLayout root) {
        if (budgetMonth.isEmpty()) budgetMonth = thisMonth();
        LinearLayout nav = row();
        Button prev = btn("‹", false);
        prev.setOnClickListener(v -> { budgetMonth = shiftMonth(budgetMonth, -1); render(); });
        nav.addView(prev);
        gapH(nav, 8);
        TextView label = tv(monthLabel(budgetMonth), 16, true, TEXT);
        label.setGravity(Gravity.CENTER);
        nav.addView(label, lpWeight());
        gapH(nav, 8);
        Button next = btn("›", false);
        next.setOnClickListener(v -> { budgetMonth = shiftMonth(budgetMonth, 1); render(); });
        nav.addView(next);
        root.addView(nav, lpW());
        gap(root, 11);

        double monthExpense = db().sumBdt("expense",
                monthStart(budgetMonth), monthEnd(budgetMonth));
        double monthIncome = db().sumBdt("income",
                monthStart(budgetMonth), monthEnd(budgetMonth));
        List<Db.Budget> budgets = db().listBudgets(budgetMonth);

        LinearLayout total = card(root);
        total.addView(tv(t("💰 মোট মাসিক Budget", "💰 Total Monthly Budget"), 16, true, TEXT));
        gap(total, 4);
        total.addView(tv(t("এ মাসে আয় ", "Income this month ") + money(monthIncome)
                + t(" • খরচ ", " • Expense ") + money(monthExpense), 12.5f, false, MUTED));
        Db.Budget totalBudget = null;
        for (Db.Budget b : budgets) if (b.categoryId == 0) totalBudget = b;
        if (totalBudget == null || totalBudget.amount <= 0) {
            gap(total, 8);
            total.addView(tv(t("মোট Budget বসানো হয়নি। বসালে ৮০% ও ১০০%-এ সতর্কবার্তা পাবেন, আর Home-এ প্রতিদিন নিরাপদ খরচের হিসাব আসবে।",
                    "No total budget set. Set one to get 80%/100% warnings and a safe-to-spend figure on Home."),
                    12.5f, false, MUTED));
            gap(total, 10);
            Button set = btn(t("🎯 মোট Budget বসান", "🎯 Set Total Budget"), true);
            set.setOnClickListener(v -> budgetDialog(0, budgetMonth, 0));
            total.addView(set, lpW());
        } else {
            budgetProgressRow(total, totalBudget, monthExpense);
            gap(total, 10);
            LinearLayout br = row();
            Button edit = btn(t("✏️ বদলান", "✏️ Edit"), false);
            final Db.Budget tb = totalBudget;
            edit.setOnClickListener(v -> budgetDialog(0, budgetMonth, tb.amount));
            br.addView(edit, lpWeight());
            gapH(br, 8);
            Button del = btn(t("🗑️ মুছুন", "🗑️ Delete"), false);
            del.setTextColor(RED);
            del.setOnClickListener(v -> confirmDialog(
                    t("Budget মুছে ফেলবেন?", "Delete budget?"),
                    t("মোট Budget-টা মুছে যাবে।", "The total budget will be deleted."),
                    () -> {
                        Db.Budget snapshot = db().getBudgetById(tb.id);
                        db().deleteBudget(tb.id); render();
                        showUndo(t("Budget মুছে ফেলা হয়েছে।", "Budget deleted."),
                                () -> db().restoreBudget(snapshot));
                    }));
            br.addView(del, lpWeight());
            total.addView(br, lpW());
        }

        LinearLayout cc = card(root);
        cc.addView(tv(t("🏷️ খাত অনুযায়ী Budget", "🏷️ Budget by Category"), 15, true, TEXT));
        cc.addView(tv(t("প্রতিটি খরচের খাতের জন্য আলাদা সীমা বসাতে পারেন।",
                "Set a separate limit for each expense category."), 11.5f, false, MUTED));
        List<Db.Category> cats = db().listCategories("expense");
        if (cats.isEmpty()) {
            gap(cc, 8);
            cc.addView(tv(t("আগে খরচের খাত বানান (Menu → খাত)।",
                    "Create expense categories first (Menu → Categories)."),
                    12.5f, false, MUTED));
            gap(cc, 10);
            Button goCats = btn(t("🏷️ খাত বানান", "🏷️ Add Categories"), true);
            goCats.setOnClickListener(v -> go("categories"));
            cc.addView(goCats, lpW());
        }
        for (Db.Category cat : cats) {
            Db.Budget cb = null;
            for (Db.Budget b : budgets) if (b.categoryId == cat.id) cb = b;
            double spent = db().sumCategoryBdt(cat.id,
                    monthStart(budgetMonth), monthEnd(budgetMonth));
            if (cb != null && cb.amount > 0) {
                budgetProgressRow(cc, cb, spent);
                LinearLayout br = row();
                TextView edit = tv(t("✏️ বদলান", "✏️ Edit"), 12, true, ACCENT2);
                edit.setPadding(dp(4), dp(6), dp(10), dp(6));
                final Db.Budget fcb = cb;
                edit.setOnClickListener(v -> budgetDialog(cat.id, budgetMonth, fcb.amount));
                br.addView(edit);
                TextView del = tv(t("🗑️ মুছুন", "🗑️ Delete"), 12, true, RED);
                del.setPadding(dp(4), dp(6), dp(4), dp(6));
                del.setOnClickListener(v -> confirmDialog(
                        t("Budget মুছে ফেলবেন?", "Delete budget?"),
                        categoryName(cat.id) + t("-এর Budget মুছে যাবে।",
                                " budget will be deleted."),
                        () -> {
                            Db.Budget snapshot = db().getBudgetById(fcb.id);
                            db().deleteBudget(fcb.id); render();
                            showUndo(t("Budget মুছে ফেলা হয়েছে।", "Budget deleted."),
                                    () -> db().restoreBudget(snapshot));
                        }));
                br.addView(del);
                cc.addView(br);
            } else {
                gap(cc, 10);
                LinearLayout line = row();
                line.addView(tv((cat.icon == null ? "🏷️" : cat.icon) + " " + cat.name
                        + "  •  " + t("খরচ ", "spent ") + money(spent),
                        13.5f, true, TEXT), lpWeight());
                Button set = btn(t("🎯 Budget বসান", "🎯 Set"), false);
                set.setTextSize(ts(12.5f));
                set.setOnClickListener(v -> budgetDialog(cat.id, budgetMonth, 0));
                line.addView(set);
                cc.addView(line, lpW());
            }
        }
    }
    void budgetDialog(long categoryId, String month, double current) {
        Db.Category cat = categoryId == 0 ? null : db().getCategory(categoryId);
        if (cat != null && isOtherCategory(cat)) {
            inputDialog(t("✏️ অন্যান্য — নিজের খাতের নাম লিখুন (খালি রাখলে অন্যান্য)",
                            "✏️ Other — write your category name (blank keeps Other)"),
                    "", false, name -> {
                        long id = categoryId;
                        if (!name.trim().isEmpty()) {
                            long nid = resolveCustomCategory(name.trim(), "expense");
                            if (nid > 0) id = nid;
                        }
                        budgetAmountDialog(id, month, current);
                    });
            return;
        }
        budgetAmountDialog(categoryId, month, current);
    }
    void budgetAmountDialog(long categoryId, String month, double current) {
        String title = categoryId == 0
                ? t("💰 মোট Budget — ", "💰 Total Budget — ") + monthLabel(month)
                : categoryIcon(categoryId) + " " + categoryName(categoryId)
                        + t(" Budget — ", " Budget — ") + monthLabel(month);
        inputDialogChecked(title, current > 0 ? trimNum(current) : "", true, v -> {
            double amount = parseD(v);
            if (amount <= 0 || !Double.isFinite(amount) || amount > 1e12
                    || month == null
                    || !month.matches("\\d{4}-(0[1-9]|1[0-2])"))
                return t("Budget-এর পরিমাণ ঠিকমতো বসান।", "Enter a valid budget amount.");
            db().setBudget(categoryId, month, amount);
            toast(t("✅ Budget বসানো হয়েছে।", "✅ Budget set."));
            render();
            return null;
        });
    }

    // ---------- RECURRING / BILLS ----------
    String periodLabel(int days) {
        if (days == 1) return t("প্রতিদিন", "Daily");
        if (days == 7) return t("প্রতি সপ্তাহে", "Weekly");
        if (days == 30) return t("প্রতি মাসে", "Monthly");
        if (days == 90) return t("প্রতি ৩ মাসে", "Every 3 months");
        if (days == 365) return t("প্রতি বছরে", "Yearly");
        return t("প্রতি ", "Every ") + bnNum(String.valueOf(days)) + t(" দিনে", " days");
    }
    // ---------- MONTHLY BILLS (v3.2) ----------
    // key, icon, Bangla name, English name, default category (Bangla)
    static final String[][] BILL_TYPES = {
        {"internet", "🌐", "ইন্টারনেট বিল", "Internet Bill", "মোবাইল ও ইন্টারনেট"},
        {"electricity", "💡", "বিদ্যুৎ বিল", "Electricity Bill", "বিল"},
        {"gas", "🔥", "গ্যাস বিল", "Gas Bill", "বিল"},
        {"water", "💧", "পানি বিল", "Water Bill", "বিল"},
        {"rent", "🏠", "বাসা ভাড়া", "House Rent", "বাসা ভাড়া"},
        {"mobile", "📱", "মোবাইল রিচার্জ / প্যাকেজ", "Mobile Recharge / Package", "মোবাইল ও ইন্টারনেট"},
        {"tv", "📺", "ডিশ / কেবল টিভি", "Dish / Cable TV", "বিল"},
        {"education", "🎓", "স্কুল / কোচিং ফি", "School / Coaching Fee", "শিক্ষা"},
        {"card", "💳", "ক্রেডিট কার্ড বিল", "Credit Card Bill", "বিল"},
        {"emi", "🏦", "ঋণের কিস্তি (EMI)", "Loan EMI", "ঋণ পরিশোধ"},
        {"subscription", "🎬", "সাবস্ক্রিপশন", "Subscription", "বিনোদন"},
        {"other", "🧾", "অন্যান্য বিল", "Other Bill", "বিল"},
    };
    String[] billTypeDef(String key) {
        for (String[] d : BILL_TYPES) if (d[0].equals(key)) return d;
        return BILL_TYPES[BILL_TYPES.length - 1];
    }
    String billIcon(String key) { return billTypeDef(key == null ? "" : key)[1]; }
    String billTypeLabel(String key) {
        String[] d = billTypeDef(key == null ? "" : key);
        return d[1] + " " + t(d[2], d[3]);
    }
    /** Default expense category for a bill type (created if deleted). */
    long categoryForBill(String key) {
        String want = billTypeDef(key)[4];
        for (Db.Category c : db().listCategories("expense"))
            if (c.name != null && c.name.trim().equals(want)) return c.id;
        Db.Category cat = new Db.Category();
        cat.name = want; cat.icon = billIcon(key);
        cat.type = "expense"; cat.color = 0xFFF97316;
        return db().addCategory(cat);
    }
    void screenRecurring(LinearLayout root) {
        List<Db.Recurring> all = db().listRecurring();
        List<Db.Recurring> bills = new ArrayList<>();
        List<Db.Recurring> autos = new ArrayList<>();
        for (Db.Recurring r : all) (r.isBill() ? bills : autos).add(r);
        Collections.sort(bills, (a, b) -> Long.compare(a.nextDate, b.nextDate));
        Collections.sort(autos, (a, b) -> Long.compare(a.nextDate, b.nextDate));

        // ---- monthly bill reminders ----
        LinearLayout head = card(root);
        head.addView(tv(t("🧾 মাসিক বিল Reminder", "🧾 Monthly Bill Reminders"),
                16, true, TEXT));
        gap(head, 4);
        head.addView(tv(t("ইন্টারনেট, বিদ্যুৎ, গ্যাস, বাসা ভাড়া — একবার বসিয়ে রাখলেই প্রতি মাসে একই তারিখে অ্যাপ মনে করিয়ে দেবে। পরিশোধ হলে \"পরিশোধ হয়েছে\" চাপুন, খরচটা হিসাবেও যোগ হয়ে যাবে।",
                "Internet, electricity, gas, rent — set once and the app reminds you on the same date every month. Tap Mark Paid when paid and the expense is recorded too."),
                12.5f, false, MUTED));
        gap(head, 10);
        Button addBill = btn(t("➕ মাসিক বিল যোগ করুন", "➕ Add Monthly Bill"), true);
        addBill.setOnClickListener(v -> billDialog(null));
        head.addView(addBill, lpW());
        toggleRow(head, "⏰", t("বিলের Reminder", "Bill reminders"),
                t("পরিশোধের তারিখের আগে ও তারিখ পার হলে Notification আসবে",
                        "Notification before the due date, and after it passes until paid"),
                Prefs.notifBills(this), () -> {
                    boolean on = !Prefs.notifBills(this);
                    sp().edit().putBoolean("notif_bills", on).apply();
                    if (on) maybeAskNotifPermission();
                    try { ReminderReceiver.scheduleAll(this); } catch (Exception ignored) {}
                    render();
                });
        if (bills.isEmpty()) {
            gap(head, 8);
            head.addView(tv(t("এখনো কোনো মাসিক বিল বসানো নেই। যেমন: ইন্টারনেট বিল প্রতি মাসের ৫ তারিখে — একবার বসালেই আর ভুল হবে না।",
                    "No monthly bills yet. E.g. internet bill on the 5th of every month — set it once and never forget."),
                    12.5f, false, MUTED));
        } else {
            double monthTotal = 0;
            for (Db.Recurring r : bills) if (r.active != 0) monthTotal += r.amount;
            gap(head, 8);
            head.addView(tv(t("📋 সব মাসিক বিল — মাসে মোট ", "📋 All monthly bills — total ")
                    + money(monthTotal), 15, true, TEXT));
            for (Db.Recurring r : bills) {
                gap(head, 10);
                LinearLayout line = row();
                TextView ic = tv(billIcon(r.billType), 17, false, TEXT);
                ic.setGravity(Gravity.CENTER);
                ic.setBackground(roundBg(iconBg(), 0, 12));
                ic.setLayoutParams(lp(dp(42), dp(42)));
                line.addView(ic);
                gapH(line, 11);
                LinearLayout mid = col();
                String name = r.note == null || r.note.isEmpty()
                        ? t(billTypeDef(r.billType)[2], billTypeDef(r.billType)[3])
                        : r.note;
                mid.addView(tv(name + "  •  " + recurringAmountLabel(r), 14, true,
                        r.active != 0 ? TEXT : MUTED));
                long d = r.nextDate <= 0 ? 999 : daysBetween(today(), iso(r.nextDate));
                String dueText = r.active == 0 ? t("বন্ধ আছে (Paused)", "Paused")
                        : d < 0 ? t("🚨 মেয়াদ পেরিয়েছে: ", "🚨 Overdue: ")
                                + dateShort(iso(r.nextDate))
                        : d == 0 ? t("⏰ আজই পরিশোধের তারিখ", "⏰ Due today")
                        : t("পরিশোধের তারিখ: ", "Due: ") + dateShort(iso(r.nextDate))
                                + " (" + bnNum(String.valueOf(d))
                                + t(" দিন বাকি)", " days left)");
                String sub = dueText + " • " + accountName(r.accountId);
                if (r.lastPaidDate > 0)
                    sub += "\n" + t("✅ শেষ পরিশোধ: ", "✅ Last paid: ")
                            + dateShort(iso(r.lastPaidDate));
                mid.addView(tv(sub, 11.5f, false,
                        r.active != 0 && d < 0 ? RED
                                : r.active != 0 && d <= Math.max(0, r.remindDays)
                                        ? AMBER : MUTED));
                line.addView(mid, lpWeight());
                if (r.active != 0) {
                    Button pay = btn(t("✅ পরিশোধ", "✅ Paid"), true);
                    pay.setTextSize(ts(12.5f));
                    pay.setOnClickListener(v -> markBillPaid(r));
                    line.addView(pay);
                }
                line.setOnClickListener(v -> billDialog(r));
                head.addView(line, lpW());
            }
            gap(head, 6);
            head.addView(tv(t("বদলাতে বা বন্ধ করতে যেকোনো বিলে চাপ দিন।",
                    "Tap any bill to edit or pause it."), 11.5f, false, MUTED));
        }

        // ---- auto recurring income/expense ----
        LinearLayout c = card(root);
        c.addView(tv(t("🔁 নিয়মিত বিল ও আয় (নিজে থেকে যোগ হয়)",
                "🔁 Recurring Bills & Income (auto-added)"), 16, true, TEXT));
        gap(c, 4);
        c.addView(tv(t("বেতন বা নির্দিষ্ট খরচ — সময় হলেই হিসাবটা নিজে থেকে যোগ হয়ে পরের তারিখ বসে যাবে।",
                "Salary or fixed expenses — recorded automatically when due, then moved to the next date."),
                12.5f, false, MUTED));
        gap(c, 10);
        Button add = btn(t("➕ নিয়মিত বিল/আয় যোগ করুন", "➕ Add Recurring"), true);
        add.setOnClickListener(v -> recurringDialog(null));
        c.addView(add, lpW());
        if (autos.isEmpty()) {
            gap(c, 8);
            c.addView(tv(t("এখনো কোনো নিয়মিত হিসাব নেই।",
                    "No recurring items yet."), 12.5f, false, MUTED));
            return;
        }
        gap(c, 8);
        c.addView(tv(t("📋 সব নিয়মিত হিসাব", "📋 All Recurring"), 15, true, TEXT));
        for (Db.Recurring r : autos) {
            gap(c, 10);
            LinearLayout line = row();
            boolean income = "income".equals(r.type);
            TextView ic = tv(income ? "💚" : "🧾", 17, false, TEXT);
            ic.setGravity(Gravity.CENTER);
            ic.setBackground(roundBg(iconBg(), 0, 12));
            ic.setLayoutParams(lp(dp(42), dp(42)));
            line.addView(ic);
            gapH(line, 11);
            LinearLayout mid = col();
            String name = r.note == null || r.note.isEmpty()
                    ? categoryName(r.categoryId) : r.note;
            mid.addView(tv(name + "  •  " + recurringAmountLabel(r), 14, true,
                    r.active != 0 ? TEXT : MUTED));
            long d = r.nextDate <= 0 ? 999 : daysBetween(today(), iso(r.nextDate));
            String dueText = r.active == 0 ? t("বন্ধ আছে (Paused)", "Paused")
                    : d < 0 ? t("🚨 মেয়াদ পেরিয়েছে: ", "🚨 Overdue: ") + dateShort(iso(r.nextDate))
                    : d == 0 ? t("⏰ আজই মেয়াদ", "⏰ Due today")
                    : t("পরের তারিখ: ", "Next: ") + dateShort(iso(r.nextDate))
                            + " (" + bnNum(String.valueOf(d)) + t(" দিন বাকি)", " days left)");
            mid.addView(tv(periodLabel(r.periodDays) + " • " + accountName(r.accountId)
                    + "\n" + dueText, 11.5f, false,
                    r.active != 0 && d < 0 ? RED : r.active != 0 && d <= 3 ? AMBER : MUTED));
            line.addView(mid, lpWeight());
            if (r.active != 0) {
                Button pay = btn(t("যোগ করুন", "Add"), true);
                pay.setTextSize(ts(12.5f));
                pay.setOnClickListener(v -> postRecurring(r));
                line.addView(pay);
            }
            line.setOnClickListener(v -> recurringDialog(r));
            c.addView(line, lpW());
        }
        c.addView(tv(t("বদলাতে বা বন্ধ করতে যেকোনোটিতে চাপ দিন।",
                "Tap any item to edit or pause it."), 11.5f, false, MUTED));
    }
    void billDialog(Db.Recurring existing) {
        if (db().listAccounts().isEmpty()) {
            toastLong(t("আগে একটি খাতা বানান — বিল পরিশোধ হলে খরচটা সেই খাতা থেকে যাবে।",
                    "Create an account first — the paid bill is recorded from it."));
            go("accounts");
            return;
        }
        LinearLayout box = col(); pad(box, 20, 10, 20, 0);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        final String[] typeKey = {existing == null || existing.billType == null
                || existing.billType.isEmpty() ? "internet" : existing.billType};
        fieldLabel(box, t("বিলের ধরন (Bill Type)", "Bill type"));
        Button typeBtn = btn(billTypeLabel(typeKey[0]) + "  ▾", false);
        box.addView(typeBtn, lpW());
        gap(box, 12);
        fieldLabel(box, t("নাম (যেমন: ইন্টারনেট বিল / কোম্পানির নাম)",
                "Name (e.g. Internet bill / provider)"));
        EditText nameEt = input(t("ইন্টারনেট বিল", "Internet bill"),
                existing == null ? t(billTypeDef(typeKey[0])[2], billTypeDef(typeKey[0])[3])
                        : existing.note, false);
        box.addView(nameEt, lpW());
        typeBtn.setOnClickListener(v -> {
            String[] items = new String[BILL_TYPES.length];
            int sel = 0;
            for (int i = 0; i < BILL_TYPES.length; i++) {
                items[i] = BILL_TYPES[i][1] + " " + t(BILL_TYPES[i][2], BILL_TYPES[i][3]);
                if (BILL_TYPES[i][0].equals(typeKey[0])) sel = i;
            }
            showPicker(t("বিলের ধরন বেছে নিন", "Choose bill type"), items, sel, idx -> {
                String oldLabel = t(billTypeDef(typeKey[0])[2], billTypeDef(typeKey[0])[3]);
                typeKey[0] = BILL_TYPES[idx][0];
                typeBtn.setText(billTypeLabel(typeKey[0]) + "  ▾");
                String cur = nameEt.getText().toString().trim();
                if (cur.isEmpty() || cur.equals(oldLabel))
                    nameEt.setText(t(BILL_TYPES[idx][2], BILL_TYPES[idx][3]));
                if ("other".equals(typeKey[0])) nameEt.requestFocus();
            });
        });
        gap(box, 12);
        Db.Account billAcc0 = existing == null ? null
                : accountById(existing.accountId);
        String billCur0 = billAcc0 == null || billAcc0.currency == null
                ? "BDT" : billAcc0.currency;
        TextView billAmtLabel = fieldLabel(box,
                t("পরিমাণ (Amount, " + billCur0 + ")",
                        "Amount (" + billCur0 + ")"));
        EditText amtEt = input("0", existing == null ? "" : trimNum(existing.amount), true);
        box.addView(amtEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("পরিশোধের তারিখ (Due Date)", "Due date"));
        final String[] dateSel = {existing == null || existing.nextDate <= 0
                ? today() : iso(existing.nextDate)};
        Button dateBtn = btn("📅  " + dateLabel(dateSel[0]) + "  ▾", false);
        dateBtn.setOnClickListener(v -> pickDate(dateSel[0], iso -> {
            dateSel[0] = iso;
            dateBtn.setText("📅  " + dateLabel(iso) + "  ▾");
        }));
        box.addView(dateBtn, lpW());
        gap(box, 6);
        box.addView(tv(t("প্রতি মাসে এই একই তারিখে Reminder আসবে। ৩১ তারিখ বাছলে ছোট মাসে মাসের শেষ দিনে আসবে।",
                "You will be reminded on this same date every month. Picking the 31st reminds on the last day of shorter months."),
                11.5f, false, MUTED));
        gap(box, 12);
        fieldLabel(box, t("কতদিন আগে মনে করিয়ে দেবে (Reminder)", "Remind me"));
        int[] remindDays = {0, 1, 3, 7};
        String[] remindLabels = {
            t("⏰ তারিখের দিন সকালে", "⏰ On the due date morning"),
            t("⏰ ১ দিন আগে", "⏰ 1 day before"),
            t("⏰ ৩ দিন আগে", "⏰ 3 days before"),
            t("⏰ ৭ দিন আগে", "⏰ 7 days before"),
        };
        final int[] remindSel = {2};
        if (existing != null)
            for (int i = 0; i < remindDays.length; i++)
                if (remindDays[i] == existing.remindDays) remindSel[0] = i;
        Button remindBtn = btn(remindLabels[remindSel[0]] + "  ▾", false);
        remindBtn.setOnClickListener(v -> showPicker(
                t("কতদিন আগে মনে করিয়ে দেবে", "Remind me"), remindLabels,
                remindSel[0], idx -> {
                    remindSel[0] = idx;
                    remindBtn.setText(remindLabels[idx] + "  ▾");
                }));
        box.addView(remindBtn, lpW());
        gap(box, 6);
        box.addView(tv(t("তারিখ পার হয়ে গেলে পরিশোধ না করা পর্যন্ত প্রতিদিন সকালে মনে করিয়ে দেবে।",
                "If the date passes, it reminds every morning until you mark it paid."),
                11.5f, false, MUTED));
        gap(box, 12);
        fieldLabel(box, t("কোন খাতা থেকে পরিশোধ হবে (Account)", "Paid from account"));
        final long[] accSel = {existing == null
                ? db().listAccounts().get(0).id : existing.accountId};
        Button accBtn = btn(accountName(accSel[0]) + "  ▾", false);
        accBtn.setOnClickListener(v -> pickAccount(t("খাতা বেছে নিন", "Choose account"),
                id -> {
                    accSel[0] = id;
                    accBtn.setText(accountName(id) + "  ▾");
                    Db.Account na = accountById(id);
                    String nc = na == null || na.currency == null
                            ? "BDT" : na.currency;
                    billAmtLabel.setText(t("পরিমাণ (Amount, " + nc + ")",
                            "Amount (" + nc + ")"));
                }));
        box.addView(accBtn, lpW());
        final boolean[] activeSel = {existing == null || existing.active != 0};
        if (existing != null) {
            gap(box, 6);
            final TextView[] billSw = {null};
            billSw[0] = toggleRow(box, "⏰", t("Reminder চালু", "Reminder active"),
                    t("বন্ধ রাখলে মনে করিয়ে দেবে না", "Paused bills do not remind"),
                    activeSel[0], () -> {
                        activeSel[0] = !activeSel[0];
                        refreshToggle(billSw[0], activeSel[0]);
                        toast(activeSel[0] ? t("চালু হবে (Save চাপুন)", "Will activate (tap Save)")
                                : t("বন্ধ হবে (Save চাপুন)", "Will pause (tap Save)"));
                    });
        }
        AppDialog dlg = appDialog(existing == null
                        ? t("🧾 মাসিক বিল যোগ করুন", "🧾 Add Monthly Bill")
                        : t("✏️ মাসিক বিল বদলান", "✏️ Edit Monthly Bill"), sv,
                t("Save করুন", "Save"), null,
                t("বাতিল", "Cancel"), null, null, null);
        wireSaveButton(dlg, () -> {
            double amount = parseD(amtEt.getText().toString());
            if (amount <= 0)
                return t("পরিমাণ ঠিকমতো বসান।", "Enter a valid amount.");
            String name = nameEt.getText().toString().trim();
            if (name.isEmpty())
                return t("বিলের নাম লিখুন।", "Write the bill name.");
            if (accSel[0] == 0 || accountById(accSel[0]) == null)
                return t("খাতা বেছে নিন।", "Choose an account.");
            Db.Recurring r = existing == null ? new Db.Recurring() : existing;
            r.type = "expense";
            r.amount = amount;
            r.accountId = accSel[0];
            r.categoryId = categoryForBill(typeKey[0]);
            r.note = name;
            r.periodDays = 30;
            r.nextDate = Db.parseDay(dateSel[0]);
            r.anchorDay = dayOfMonth(dateSel[0]);
            r.active = activeSel[0] ? 1 : 0;
            r.billType = typeKey[0];
            r.autoPost = 0;
            r.remindDays = remindDays[remindSel[0]];
            if (existing == null) db().addRecurring(r); else db().updateRecurring(r);
            maybeAskNotifPermission();
            try { ReminderReceiver.scheduleAll(this); } catch (Exception ignored) {}
            toast(t("✅ Save হয়েছে। প্রতি মাসে ", "✅ Saved. Reminder every month on ")
                    + dateShort(dateSel[0])
                    + t(" তারিখে Reminder আসবে।", "."));
            render();
            return null;
        });
        if (existing != null) {
            gap(box, 14);
            Button del = btn(t("🗑️ মুছে ফেলুন", "🗑️ Delete"), false);
            del.setTextColor(RED);
            del.setOnClickListener(v -> {
                confirmDialog(t("মুছে ফেলবেন?", "Delete this?"),
                        t("মাসিক বিলটা মুছে যাবে, Reminder আর আসবে না।",
                                "This monthly bill will be deleted and reminders will stop."),
                        () -> {
                            Db.Recurring snapshot = db().getRecurring(existing.id);
                            db().deleteRecurring(existing.id); render();
                            dlg.dismiss();
                            showUndo(t("মাসিক বিল মুছে ফেলা হয়েছে।", "Monthly bill deleted."),
                                    () -> db().restoreRecurring(snapshot));
                        });
            });
            box.addView(del, lpW());
        }
    }
    void recurringDialog(Db.Recurring existing) {
        if (db().listAccounts().isEmpty()) {
            toastLong(t("আগে একটি খাতা বানান।", "Create an account first."));
            go("accounts");
            return;
        }
        LinearLayout box = col(); pad(box, 20, 10, 20, 0);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        final String[] typeSel = {existing == null || existing.type == null
                ? "expense" : existing.type};
        fieldLabel(box, t("ধরন (Type)", "Type"));
        LinearLayout typeRow = row();
        Button expB = btn(t("🔴 খরচ/বিল", "🔴 Expense/Bill"), "expense".equals(typeSel[0]));
        Button incB = btn(t("💚 আয়/বেতন", "💚 Income/Salary"), "income".equals(typeSel[0]));
        expB.setOnClickListener(v -> {
            typeSel[0] = "expense";
            expB.setBackground(roundBg(ACCENT, ACCENT, 14)); expB.setTextColor(ONACCENT);
            incB.setBackground(roundBg(CARD, BORDER, 14)); incB.setTextColor(TEXT);
        });
        incB.setOnClickListener(v -> {
            typeSel[0] = "income";
            incB.setBackground(roundBg(ACCENT, ACCENT, 14)); incB.setTextColor(ONACCENT);
            expB.setBackground(roundBg(CARD, BORDER, 14)); incB.setTextColor(TEXT);
        });
        typeRow.addView(expB, lpWeight());
        gapH(typeRow, 8);
        typeRow.addView(incB, lpWeight());
        box.addView(typeRow, lpW());
        gap(box, 12);
        fieldLabel(box, t("নাম (যেমন: বাসা ভাড়া)", "Name (e.g. House rent)"));
        EditText nameEt = input(t("বাসা ভাড়া / বিদ্যুৎ বিল / বেতন", "Rent / Electricity / Salary"),
                existing == null ? "" : existing.note, false);
        box.addView(nameEt, lpW());
        gap(box, 12);
        Db.Account recAcc0 = existing == null ? null
                : accountById(existing.accountId);
        String recCur0 = recAcc0 == null || recAcc0.currency == null
                ? "BDT" : recAcc0.currency;
        TextView recAmtLabel = fieldLabel(box,
                t("পরিমাণ (Amount, " + recCur0 + ")",
                        "Amount (" + recCur0 + ")"));
        EditText amtEt = input("0", existing == null ? "" : trimNum(existing.amount), true);
        box.addView(amtEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("কতদিন পর পর (Period)", "How often"));
        int[] periodDays = {1, 7, 30, 90, 365};
        String[] periodLabels = new String[periodDays.length + 1];
        for (int i = 0; i < periodDays.length; i++) periodLabels[i] = periodLabel(periodDays[i]);
        periodLabels[periodDays.length] = t("✏️ অন্যান্য (Custom)", "✏️ Other (Custom)");
        final int[] periodSel = {2};
        boolean periodCustom = false;
        if (existing != null) {
            periodCustom = true;
            for (int i = 0; i < periodDays.length; i++)
                if (periodDays[i] == existing.periodDays) {
                    periodSel[0] = i; periodCustom = false;
                }
            if (periodCustom) periodSel[0] = periodDays.length;
        }
        Button periodBtn = btn(periodLabels[periodSel[0]] + "  ▾", false);
        box.addView(periodBtn, lpW());
        LinearLayout customPeriodBox = col();
        gap(customPeriodBox, 10);
        fieldLabel(customPeriodBox, t("✏️ অন্যান্য — কতদিন পর পর, সংখ্যা লিখুন",
                "✏️ Other — write the number of days"));
        EditText customPeriodEt = input(t("যেমন: 15", "e.g. 15"),
                periodCustom ? String.valueOf(existing.periodDays) : "", true);
        customPeriodBox.addView(customPeriodEt, lpW());
        customPeriodBox.setVisibility(periodCustom ? View.VISIBLE : View.GONE);
        box.addView(customPeriodBox, lpW());
        periodBtn.setOnClickListener(v -> showPicker(t("কতদিন পর পর", "How often"),
                periodLabels, periodSel[0], idx -> {
                    periodSel[0] = idx;
                    periodBtn.setText(periodLabels[idx] + "  ▾");
                    boolean other = idx == periodDays.length;
                    customPeriodBox.setVisibility(other ? View.VISIBLE : View.GONE);
                    if (other) customPeriodEt.requestFocus();
                }));
        gap(box, 12);
        fieldLabel(box, t("পরের তারিখ (Next Date)", "Next date"));
        final String[] dateSel = {existing == null || existing.nextDate <= 0
                ? today() : iso(existing.nextDate)};
        Button dateBtn = btn("📅  " + dateLabel(dateSel[0]) + "  ▾", false);
        dateBtn.setOnClickListener(v -> pickDate(dateSel[0], iso -> {
            dateSel[0] = iso;
            dateBtn.setText("📅  " + dateLabel(iso) + "  ▾");
        }));
        box.addView(dateBtn, lpW());
        gap(box, 12);
        fieldLabel(box, t("কোন খাতায় (Account)", "Account"));
        final long[] accSel = {existing == null
                ? (db().listAccounts().isEmpty() ? 0
                        : db().listAccounts().get(0).id)
                : existing.accountId};
        Button accBtn = btn(accSel[0] == 0
                ? t("👛 খাতা বেছে নিন — সব খাতা আছে ▾",
                        "👛 Choose account — all accounts ▾")
                : accountName(accSel[0]) + "  ▾", false);
        accBtn.setOnClickListener(v -> pickAccount(t("খাতা বেছে নিন", "Choose account"),
                id -> {
                    accSel[0] = id;
                    accBtn.setText(accountName(id) + "  ▾");
                    Db.Account na = accountById(id);
                    String nc = na == null || na.currency == null
                            ? "BDT" : na.currency;
                    recAmtLabel.setText(t("পরিমাণ (Amount, " + nc + ")",
                            "Amount (" + nc + ")"));
                }));
        box.addView(accBtn, lpW());
        gap(box, 12);
        fieldLabel(box, t("খাত (Category)", "Category"));
        final long[] catSel = {existing == null ? 0 : existing.categoryId};
        Button catBtn = btn(catSel[0] == 0 ? t("খাত বেছে নিন ▾", "Choose category ▾")
                : categoryIcon(catSel[0]) + " " + categoryName(catSel[0]) + "  ▾", false);
        LinearLayout customRecCatBox = col();
        gap(customRecCatBox, 10);
        fieldLabel(customRecCatBox, t("✏️ অন্যান্য — নিজের খাতের নাম লিখুন",
                "✏️ Other — write your own category name"));
        EditText customRecCatEt = input(t("যেমন: কোচিং ফি, ওষুধ", "e.g. Coaching fee, Medicine"),
                "", false);
        customRecCatBox.addView(customRecCatEt, lpW());
        customRecCatBox.setVisibility(View.GONE);
        catBtn.setOnClickListener(v -> {
            List<Db.Category> cats = db().listCategories(typeSel[0]);
            if (cats.isEmpty()) {
                toastLong(t("এই ধরনের খাত নেই — আগে খাত বানান।",
                        "No categories of this type — create one first."));
                return;
            }
            String[] items = new String[cats.size()];
            for (int i = 0; i < cats.size(); i++)
                items[i] = (cats.get(i).icon == null ? "🏷️" : cats.get(i).icon)
                        + " " + cats.get(i).name;
            showPicker(t("খাত বেছে নিন", "Choose category"), items, -1, idx -> {
                catSel[0] = cats.get(idx).id;
                catBtn.setText(items[idx] + "  ▾");
                boolean other = isOtherCategory(cats.get(idx));
                customRecCatBox.setVisibility(other ? View.VISIBLE : View.GONE);
                if (other) customRecCatEt.requestFocus();
            });
        });
        box.addView(catBtn, lpW());
        box.addView(customRecCatBox, lpW());
        final boolean[] activeSel = {existing == null || existing.active != 0};
        if (existing != null) {
            gap(box, 6);
            final TextView[] recSw = {null};
            recSw[0] = toggleRow(box, "⏰", t("Reminder চালু", "Reminder active"),
                    t("বন্ধ রাখলে মনে করিয়ে দেবে না", "Paused items do not remind"),
                    activeSel[0], () -> {
                        activeSel[0] = !activeSel[0];
                        refreshToggle(recSw[0], activeSel[0]);
                        toast(activeSel[0] ? t("চালু হবে (Save চাপুন)", "Will activate (tap Save)")
                                : t("বন্ধ হবে (Save চাপুন)", "Will pause (tap Save)"));
                    });
        }
        java.util.function.Supplier<String> saveAction = () -> {
                    double amount = parseD(amtEt.getText().toString());
                    if (amount <= 0) {
                        return t("পরিমাণ ঠিকমতো বসান।", "Enter a valid amount.");
                    }
                    if (catSel[0] == 0) {
                        return t("খাত (Category) বেছে নিন।", "Choose a category.");
                    }
                    if (accSel[0] == 0 || accountById(accSel[0]) == null) {
                        return t("খাতা বেছে নিন।", "Choose an account.");
                    }
                    Db.Recurring r = existing == null ? new Db.Recurring() : existing;
                    r.type = typeSel[0];
                    r.amount = amount;
                    r.accountId = accSel[0];
                    r.categoryId = catSel[0];
                    r.note = nameEt.getText().toString().trim();
                    if (periodSel[0] == periodDays.length) {
                        int pdays = parseIntSafe(customPeriodEt.getText().toString().trim(), 0);
                        if (pdays <= 0) {
                            return t("কতদিন পর পর — ঠিক সংখ্যা লিখুন।",
                                    "Enter a valid number of days.");
                        }
                        r.periodDays = pdays;
                    } else r.periodDays = periodDays[periodSel[0]];
                    String crc = customRecCatEt.getText().toString().trim();
                    if (!crc.isEmpty()) {
                        Db.Category curCat = db().getCategory(catSel[0]);
                        if (curCat != null && isOtherCategory(curCat)) {
                            long nid = resolveCustomCategory(crc, typeSel[0]);
                            if (nid > 0) catSel[0] = nid;
                        }
                    }
                    r.categoryId = catSel[0];
                    r.nextDate = Db.parseDay(dateSel[0]);
                    r.anchorDay = dayOfMonth(dateSel[0]);
                    r.active = activeSel[0] ? 1 : 0;
                    if (existing == null) db().addRecurring(r); else db().updateRecurring(r);
                    toast(t("✅ Save হয়েছে।", "✅ Saved."));
                    render();
                    return null;
        };
        AppDialog dlg = appDialog(existing == null ? t("➕ নিয়মিত বিল/আয়", "➕ Add Recurring")
                        : t("✏️ নিয়মিত হিসাব বদলান", "✏️ Edit Recurring"), sv,
                t("Save করুন", "Save"), null,
                t("বাতিল", "Cancel"), null, null, null);
        wireSaveButton(dlg, saveAction);
        if (existing != null) {
            gap(box, 14);
            Button del = btn(t("🗑️ মুছে ফেলুন", "🗑️ Delete"), false);
            del.setTextColor(RED);
            del.setOnClickListener(v -> {
                confirmDialog(t("মুছে ফেলবেন?", "Delete this?"),
                        t("নিয়মিত হিসাবটা মুছে যাবে।", "This recurring item will be deleted."),
                        () -> {
                            Db.Recurring snapshot = db().getRecurring(existing.id);
                            db().deleteRecurring(existing.id); render();
                            dlg.dismiss();
                            showUndo(t("নিয়মিত হিসাব মুছে ফেলা হয়েছে।", "Recurring deleted."),
                                    () -> db().restoreRecurring(snapshot));
                        });
            });
            box.addView(del, lpW());
        }
    }

    // ---------- GOALS ----------
    void screenGoals(LinearLayout root) {
        LinearLayout head = card(root);
        head.addView(tv(t("🐷 সঞ্চয়ের লক্ষ্য", "🐷 Savings Goals"), 16, true, TEXT));
        gap(head, 4);
        head.addView(tv(t("ঈদ, ভ্রমণ, জরুরি তহবিল — লক্ষ্য ঠিক করে অল্প অল্প করে জমান। নিচের নামগুলো শুধু পরামর্শ, চাপলেই লক্ষ্য বানানো শুরু হবে।",
                "Eid, travel, emergency fund — set a goal and save little by little. The names below are only suggestions."),
                12.5f, false, MUTED));
        gap(head, 10);
        LinearLayout presets = row();
        String[][] presetDef = {
            {"🕌 " + t("ঈদ", "Eid"), t("ঈদ", "Eid")},
            {"✈️ " + t("ভ্রমণ", "Travel"), t("ভ্রমণ", "Travel")},
            {"🚨 " + t("জরুরি তহবিল", "Emergency"), t("জরুরি তহবিল", "Emergency Fund")},
        };
        for (String[] pd : presetDef) {
            Button b = btn(pd[0], false);
            b.setTextSize(ts(12.5f));
            final String name = pd[1];
            b.setOnClickListener(v -> goalDialog(null, name));
            presets.addView(b, lpWeight());
            if (!pd[0].startsWith("🚨")) gapH(presets, 7);
        }
        head.addView(presets, lpW());
        gap(head, 9);
        Button add = btn(t("➕ নিজের লক্ষ্য বানান", "➕ Create Your Own Goal"), true);
        add.setOnClickListener(v -> goalDialog(null, ""));
        head.addView(add, lpW());

        List<Db.Goal> goals = db().listGoals();
        if (goals.isEmpty()) {
            emptyState(root, "🐷", t("এখনো কোনো লক্ষ্য নেই", "No goals yet"),
                    t("উপরের পরামর্শ থেকে বেছে নিন, অথবা নিজের লক্ষ্য বানান।",
                            "Pick a suggestion above, or create your own goal."),
                    null, null);
        } else {
            double totalTarget = 0, totalSaved = 0;
            for (Db.Goal g : goals) { totalTarget += g.target; totalSaved += g.saved; }
            LinearLayout sum = card(root);
            sum.addView(tv(t("মোট জমানো: ", "Total saved: ") + money(totalSaved)
                    + " / " + money(totalTarget), 15, true, TEXT));
            gap(sum, 7);
            progressBar(sum, totalTarget > 0 ? totalSaved / totalTarget : 0);
            // split suggestion
            gap(sum, 12);
            sum.addView(tv(t("💡 মাসের সঞ্চয় ভাগ করে দেওয়ার পরামর্শ",
                    "💡 Split your monthly savings"), 13.5f, true, TEXT));
            gap(sum, 6);
            LinearLayout splitRow = row();
            EditText splitEt = input(t("মাসে কত জমাবেন? (৳)", "Monthly savings (BDT)"),
                    sp().getString("goal_split_amount", ""), true);
            splitRow.addView(splitEt, lpWeight());
            gapH(splitRow, 8);
            Button splitBtn = btn(t("ভাগ দেখুন", "Split"), true);
            splitRow.addView(splitBtn);
            sum.addView(splitRow, lpW());
            LinearLayout splitOut = col();
            sum.addView(splitOut, lpW());
            Runnable showSplit = () -> {
                double amount = parseD(splitEt.getText().toString());
                splitOut.removeAllViews();
                if (amount <= 0) {
                    toastLong(t("মাসের সঞ্চয়ের পরিমাণ বসান।", "Enter your monthly savings."));
                    return;
                }
                sp().edit().putString("goal_split_amount",
                        splitEt.getText().toString().trim()).apply();
                double remainingTotal = 0;
                for (Db.Goal g : goals) remainingTotal += Math.max(0, g.target - g.saved);
                gap(splitOut, 8);
                for (Db.Goal g : goals) {
                    double remaining = Math.max(0, g.target - g.saved);
                    double share = remainingTotal > 0
                            ? amount * remaining / remainingTotal : 0;
                    LinearLayout line = row();
                    line.addView(tv(g.name, 13, true, TEXT), lpWeight());
                    line.addView(tv(money(share) + t("/মাস", "/month"), 13, true, ACCENT2));
                    splitOut.addView(line, lpW());
                    gap(splitOut, 4);
                }
                splitOut.addView(tv(t("বাকি টাকার অনুপাতে ভাগ করা হয়েছে — যার বেশি বাকি, সে বেশি পাবে।",
                        "Split in proportion to what remains — goals further away get more."),
                        11.5f, false, MUTED));
            };
            splitBtn.setOnClickListener(v -> showSplit.run());

            for (Db.Goal g : goals) {
                LinearLayout c = card(root);
                LinearLayout gh = row();
                gh.addView(tv("🎯 " + g.name, 15.5f, true, TEXT), lpWeight());
                double frac = g.target > 0 ? g.saved / g.target : 0;
                gh.addView(pill(bnNum(String.valueOf(Math.round(frac * 100))) + "%"));
                c.addView(gh);
                gap(c, 7);
                progressBar(c, frac);
                gap(c, 6);
                c.addView(tv(money(g.saved) + " / " + money(g.target)
                        + (g.saved >= g.target
                            ? t("  🎉 লক্ষ্য পূরণ হয়েছে!", "  🎉 Goal reached!")
                            : t("  • বাকি ", "  • ") + money(g.target - g.saved)
                                    + t(" বাকি", " to go")),
                        13, true, g.saved >= g.target ? ACCENT2 : TEXT));
                if (g.deadline > 0) {
                    long days = daysBetween(today(), iso(g.deadline));
                    double remaining = Math.max(0, g.target - g.saved);
                    String dl = t("শেষ তারিখ: ", "Deadline: ") + dateShort(iso(g.deadline));
                    if (days > 0 && remaining > 0)
                        dl += t(" • প্রতিদিন ", " • save ") + money(remaining / days)
                                + t(" করে জমালে হবে", " per day");
                    else if (days < 0 && remaining > 0)
                        dl += t(" • 🚨 মেয়াদ পেরিয়ে গেছে", " • 🚨 deadline passed");
                    c.addView(tv(dl, 11.5f, false, days < 0 && remaining > 0 ? RED : MUTED));
                }
                gap(c, 10);
                LinearLayout br = row();
                Button addMoney = btn(t("➕ টাকা জমান", "➕ Add Money"), true);
                addMoney.setOnClickListener(v -> inputDialogChecked(
                        t("কত টাকা জমাবেন? — ", "How much to add? — ") + g.name,
                        "", true, val -> {
                            double amt = parseD(val);
                            if (amt <= 0)
                                return t("পরিমাণ ঠিকমতো বসান।", "Enter a valid amount.");
                            g.saved += amt;
                            db().updateGoal(g);
                            toast(t("✅ জমানো হয়েছে। মোট: ", "✅ Added. Total: ")
                                    + money(g.saved));
                            render();
                            return null;
                        }));
                br.addView(addMoney, lpWeight());
                gapH(br, 8);
                Button edit = btn(t("✏️ বদলান", "✏️ Edit"), false);
                edit.setOnClickListener(v -> goalDialog(g, ""));
                br.addView(edit, lpWeight());
                c.addView(br, lpW());
            }
        }
    }
    void goalDialog(Db.Goal existing, String presetName) {
        LinearLayout box = col(); pad(box, 20, 10, 20, 0);
        fieldLabel(box, t("লক্ষ্যের নাম", "Goal name"));
        EditText nameEt = input(t("যেমন: ঈদ, ভ্রমণ, নতুন ফোন", "e.g. Eid, Travel, New phone"),
                existing == null ? presetName : existing.name, false);
        box.addView(nameEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("কত টাকা জমাতে চান (Target, ৳)", "Target amount (BDT)"));
        EditText targetEt = input("0", existing == null ? "" : trimNum(existing.target), true);
        box.addView(targetEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("এখন পর্যন্ত জমানো (Saved, ৳)", "Already saved (BDT)"));
        EditText savedEt = input("0", existing == null ? "" : trimNum(existing.saved), true);
        box.addView(savedEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("শেষ তারিখ (Deadline) — ইচ্ছা হলে", "Deadline (optional)"));
        final String[] deadlineSel = {existing == null || existing.deadline <= 0
                ? "" : iso(existing.deadline)};
        Button dateBtn = btn(deadlineSel[0] == null || deadlineSel[0].isEmpty()
                ? t("📅 তারিখ বেছে নিন (ইচ্ছা হলে)", "📅 Pick a date (optional)")
                : "📅  " + dateLabel(deadlineSel[0]) + "  ▾", false);
        final TextView[] clearRef = {null};
        dateBtn.setOnClickListener(v -> pickDate(
                deadlineSel[0] == null || deadlineSel[0].isEmpty() ? today() : deadlineSel[0],
                iso -> {
                    deadlineSel[0] = iso;
                    dateBtn.setText("📅  " + dateLabel(iso) + "  ▾");
                    if (clearRef[0] != null)
                        clearRef[0].setVisibility(View.VISIBLE);
                }));
        box.addView(dateBtn, lpW());
        gap(box, 6);
        TextView clear = tv(t("তারিখ সরিয়ে দিন", "Clear deadline"), 12, true, RED);
        clear.setPadding(dp(4), dp(6), dp(4), dp(6));
        clear.setVisibility(deadlineSel[0] == null || deadlineSel[0].isEmpty()
                ? View.GONE : View.VISIBLE);
        clear.setOnClickListener(v -> {
            deadlineSel[0] = "";
            dateBtn.setText(t("📅 তারিখ বেছে নিন (ইচ্ছা হলে)", "📅 Pick a date (optional)"));
            clear.setVisibility(View.GONE);
        });
        clearRef[0] = clear;
        box.addView(clear);
        java.util.function.Supplier<String> saveAction = () -> {
                    String name = nameEt.getText().toString().trim();
                    double target = parseD(targetEt.getText().toString());
                    if (deadlineSel[0] != null && !deadlineSel[0].isEmpty()) {
                        if (!isValidIsoDate(deadlineSel[0]))
                            return t("শেষ তারিখ ঠিকমতো বেছে নিন।",
                                    "Choose a valid deadline.");
                        boolean unchanged = existing != null
                                && existing.deadline > 0
                                && deadlineSel[0].equals(iso(existing.deadline));
                        if (!unchanged && deadlineSel[0].compareTo(today()) < 0)
                            return t("শেষ তারিখ আজকের আগের হতে পারে না — সামনের তারিখ বেছে নিন, অথবা তারিখ সরিয়ে দিন।",
                                    "Deadline cannot be in the past — pick a future date or clear it.");
                    }
                    if (!Double.isFinite(target) || target > 1e12)
                        return t("কত টাকা জমাতে চান, তা ঠিকমতো বসান।",
                                "Enter a valid target amount.");
                    if (name.isEmpty()) {
                        return t("লক্ষ্যের নাম লিখুন।", "Enter a goal name.");
                    }
                    if (target <= 0) {
                        return t("কত টাকা জমাতে চান, তা বসান।", "Enter the target amount.");
                    }
                    Db.Goal g = existing == null ? new Db.Goal() : existing;
                    g.name = name;
                    g.target = target;
                    g.saved = Math.max(0, parseD(savedEt.getText().toString()));
                    g.deadline = deadlineSel[0] == null || deadlineSel[0].isEmpty()
                            ? 0 : Db.parseDay(deadlineSel[0]);
                    if (existing == null) db().addGoal(g); else db().updateGoal(g);
                    toast(t("✅ লক্ষ্য Save হয়েছে।", "✅ Goal saved."));
                    render();
                    return null;
        };
        AppDialog dlg = appDialog(existing == null ? t("🐷 নতুন লক্ষ্য", "🐷 New Goal")
                        : t("✏️ লক্ষ্য বদলান", "✏️ Edit Goal"), box,
                t("Save করুন", "Save"), null,
                t("বাতিল", "Cancel"), null, null, null);
        wireSaveButton(dlg, saveAction);
        if (existing != null) {
            gap(box, 14);
            Button del = btn(t("🗑️ লক্ষ্য মুছে ফেলুন", "🗑️ Delete goal"), false);
            del.setTextColor(RED);
            del.setOnClickListener(v -> {
                confirmDialog(t("মুছে ফেলবেন?", "Delete this goal?"),
                        t("লক্ষ্যটা মুছে যাবে।", "This goal will be deleted."),
                        () -> {
                            Db.Goal snapshot = db().getGoal(existing.id);
                            db().deleteGoal(existing.id); render();
                            dlg.dismiss();
                            showUndo(t("লক্ষ্য মুছে ফেলা হয়েছে।", "Goal deleted."),
                                    () -> db().restoreGoal(snapshot));
                        });
            });
            box.addView(del, lpW());
        }
    }

    // ---------- DEBTS / LOANS ----------
    String debtTab = "borrowed";
    void screenDebts(LinearLayout root) {
        List<Db.Debt> debts = db().listDebts();
        double receivable = 0, payable = 0;
        for (Db.Debt d : debts) {
            double remaining = Math.max(0, d.total - d.paid);
            if ("lent".equals(d.kind)) receivable += remaining;
            else payable += remaining;
        }
        LinearLayout sum = card(root);
        LinearLayout sumRow = row();
        sumRow.addView(statBox(t("💚 মোট পাওনা (পাবো)", "💚 Owed to me"),
                money(receivable), ACCENT2), lpWeight());
        gapH(sumRow, 8);
        sumRow.addView(statBox(t("🔴 মোট দেনা (দেবো)", "🔴 I owe"),
                money(payable), RED), lpWeight());
        sum.addView(sumRow, lpW());
        gap(sum, 10);
        Button add = btn(t("➕ পাওনা/দেনা যোগ করুন", "➕ Add Debt/Loan"), true);
        add.setOnClickListener(v -> debtDialog(null));
        sum.addView(add, lpW());

        LinearLayout tabs = row();
        Button payTab = btn(t("🔴 দেনা (দিতে হবে)", "🔴 I Owe"), debtTab.equals("borrowed"));
        payTab.setOnClickListener(v -> { debtTab = "borrowed"; render(); });
        tabs.addView(payTab, lpWeight());
        gapH(tabs, 8);
        Button recTab = btn(t("💚 পাওনা (পাবো)", "💚 Owed to Me"), debtTab.equals("lent"));
        recTab.setOnClickListener(v -> { debtTab = "lent"; render(); });
        tabs.addView(recTab, lpWeight());
        root.addView(tabs, lpW());
        gap(root, 11);

        List<Db.Debt> shown = new ArrayList<>();
        for (Db.Debt d : debts) if (debtTab.equals(d.kind)) shown.add(d);
        if (shown.isEmpty()) {
            emptyState(root, "🤝",
                    debtTab.equals("borrowed")
                            ? t("কোনো দেনা নেই 🎉", "No debts 🎉")
                            : t("কোনো পাওনা নেই", "Nothing owed to you"),
                    debtTab.equals("borrowed")
                            ? t("কারো কাছ থেকে ধার/Loan নিলে এখানে লিখে রাখুন, কিস্তি (EMI) সহ।",
                                    "Record loans you take here, with EMI if any.")
                            : t("কাউকে ধার দিলে এখানে লিখে রাখুন, ফেরত পেলে হিসাব মেলান।",
                                    "Record money you lend here and track repayments."),
                    t("➕ যোগ করুন", "➕ Add"), () -> debtDialog(null));
        }
        for (Db.Debt d : shown) {
            LinearLayout c = card(root);
            LinearLayout dh = row();
            dh.addView(tv(("lent".equals(d.kind) ? "💚 " : "🔴 ") + d.name,
                    15.5f, true, TEXT), lpWeight());
            double remaining = Math.max(0, d.total - d.paid);
            dh.addView(pill(remaining <= 0 ? t("শেষ ✅", "Settled ✅")
                    : t("বাকি ", "Left ") + money(remaining)));
            c.addView(dh);
            gap(c, 7);
            progressBar(c, d.total > 0 ? d.paid / d.total : 0);
            gap(c, 6);
            StringBuilder info = new StringBuilder();
            info.append(t("মোট: ", "Total: ")).append(money(d.total))
                    .append(t(" • শোধ: ", " • Paid: ")).append(money(d.paid));
            if (d.emi > 0) info.append("\nEMI: ").append(money(d.emi))
                    .append(t("/মাস", "/month"));
            if (d.months > 0) info.append(t(" • মেয়াদ: ", " • Term: "))
                    .append(bnNum(String.valueOf(d.months))).append(t(" মাস", " months"));
            if (d.dueDate > 0)
                info.append("\n").append(t("শেষ তারিখ: ", "Due: ")).append(dateShort(iso(d.dueDate)));
            if (d.note != null && !d.note.isEmpty())
                info.append("\n").append(d.note);
            c.addView(tv(info.toString(), 12.5f, false, MUTED));
            gap(c, 10);
            LinearLayout br = row();
            if (remaining > 0) {
                Button repay = btn("lent".equals(d.kind)
                        ? t("💚 ফেরত পেলাম", "💚 Got Repaid")
                        : t("💸 শোধ দিলাম", "💸 Repay"), true);
                repay.setOnClickListener(v -> inputDialogChecked(
                        ("lent".equals(d.kind)
                                ? t("কত ফেরত পেলেন? — ", "How much repaid? — ")
                                : t("কত শোধ দিলেন? — ", "How much are you repaying? — "))
                                + d.name + t(" (বাকি ", " (left ") + money(remaining) + ")",
                        d.emi > 0 ? trimNum(Math.min(d.emi, remaining)) : "", true, val -> {
                            double amt = parseD(val);
                            if (amt <= 0)
                                return t("পরিমাণ ঠিকমতো বসান।", "Enter a valid amount.");
                            d.paid = Math.min(d.total, d.paid + amt);
                            db().updateDebt(d);
                            toast(d.paid >= d.total
                                    ? t("🎉 পুরোটা শোধ হয়ে গেছে!", "🎉 Fully settled!")
                                    : t("✅ হিসাব মেলানো হয়েছে। বাকি: ", "✅ Updated. Left: ")
                                            + money(d.total - d.paid));
                            render();
                            return null;
                        }));
                br.addView(repay, lpWeight());
                gapH(br, 8);
            }
            Button edit = btn(t("✏️ বদলান", "✏️ Edit"), false);
            edit.setOnClickListener(v -> debtDialog(d));
            br.addView(edit, lpWeight());
            c.addView(br, lpW());
        }

        // Loan / EMI calculator
        LinearLayout emi = card(root);
        emi.addView(tv(t("🧮 Loan / EMI হিসাব", "🧮 Loan / EMI Calculator"), 15, true, TEXT));
        gap(emi, 4);
        emi.addView(tv(t("Loan নেওয়ার আগে মাসে কত কিস্তি (EMI) যাবে, জেনে নিন।",
                "Know your monthly EMI before taking a loan."), 12, false, MUTED));
        gap(emi, 10);
        fieldLabel(emi, t("Loan-এর পরিমাণ (Principal, ৳)", "Loan amount (BDT)"));
        EditText principalEt = input("0", "", true);
        emi.addView(principalEt, lpW());
        gap(emi, 10);
        fieldLabel(emi, t("সুদের হার (বছরে %)", "Interest rate (% per year)"));
        EditText rateEt = input(t("যেমন 12", "e.g. 12"), "", true);
        emi.addView(rateEt, lpW());
        gap(emi, 10);
        fieldLabel(emi, t("মেয়াদ (মাস)", "Term (months)"));
        EditText monthsEt = input(t("যেমন 12", "e.g. 12"), "", true);
        emi.addView(monthsEt, lpW());
        gap(emi, 12);
        LinearLayout emiOut = col();
        Button calcBtn = btn(t("🧮 EMI হিসাব করুন", "🧮 Calculate EMI"), true);
        calcBtn.setOnClickListener(v -> {
            double p = parseD(principalEt.getText().toString());
            double annual = parseD(rateEt.getText().toString());
            double monthsD = parseD(monthsEt.getText().toString());
            emiOut.removeAllViews();
            if (p <= 0 || !Double.isFinite(p) || p > 1e12
                    || monthsD != Math.floor(monthsD)
                    || monthsD < 1 || monthsD > 600
                    || !Double.isFinite(annual) || annual < 0 || annual > 100) {
                toastLong(t("Loan-এর পরিমাণ, সুদের হার (০–১০০%) আর মেয়াদ (১–৬০০ মাস, পুরো সংখ্যা) ঠিকমতো বসান।",
                        "Enter a valid loan amount, rate (0–100%) and term (1–600 whole months)."));
                return;
            }
            int months = (int) monthsD;
            double monthlyRate = annual / 1200.0;
            double emiVal = monthlyRate > 0
                    ? p * monthlyRate * Math.pow(1 + monthlyRate, months)
                            / (Math.pow(1 + monthlyRate, months) - 1)
                    : p / months;
            gap(emiOut, 10);
            emiOut.addView(tv(t("মাসিক কিস্তি (EMI): ", "Monthly EMI: ") + money(emiVal),
                    16, true, ACCENT2));
            emiOut.addView(tv(t("মোট শোধ করতে হবে: ", "Total repayment: ")
                    + money(emiVal * months) + t(" • মোট সুদ: ", " • Total interest: ")
                    + money(Math.max(0, emiVal * months - p)), 12.5f, false, MUTED));
            gap(emiOut, 8);
            Button saveLoan = btn(t("➕ এই Loan দেনায় যোগ করুন", "➕ Add as Debt"), false);
            saveLoan.setOnClickListener(v2 -> {
                Db.Debt d = new Db.Debt();
                d.name = t("Loan", "Loan");
                d.kind = "borrowed";
                d.note = "";
                d.total = Math.round(emiVal * months);
                d.paid = 0;
                d.emi = Math.round(emiVal);
                d.months = months;
                d.dueDate = Db.parseDay(shiftMonthDate(today(), months));
                debtDialog(d);
            });
            emiOut.addView(saveLoan, lpW());
        });
        emi.addView(calcBtn, lpW());
        emi.addView(emiOut, lpW());
    }
    void debtDialog(Db.Debt existing) {
        boolean isNew = existing == null || existing.id == 0;
        LinearLayout box = col(); pad(box, 20, 10, 20, 0);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        final String[] kindSel = {existing == null || existing.kind == null
                ? debtTab : existing.kind};
        fieldLabel(box, t("ধরন (Type)", "Type"));
        LinearLayout kindRow = row();
        Button payB = btn(t("🔴 দেনা (দেবো)", "🔴 I Owe"), "borrowed".equals(kindSel[0]));
        Button recB = btn(t("💚 পাওনা (পাবো)", "💚 Owed to Me"), "lent".equals(kindSel[0]));
        payB.setOnClickListener(v -> {
            kindSel[0] = "borrowed";
            payB.setBackground(roundBg(ACCENT, ACCENT, 14)); payB.setTextColor(ONACCENT);
            recB.setBackground(roundBg(CARD, BORDER, 14)); recB.setTextColor(TEXT);
        });
        recB.setOnClickListener(v -> {
            kindSel[0] = "lent";
            recB.setBackground(roundBg(ACCENT, ACCENT, 14)); recB.setTextColor(ONACCENT);
            payB.setBackground(roundBg(CARD, BORDER, 14)); payB.setTextColor(TEXT);
        });
        kindRow.addView(payB, lpWeight());
        gapH(kindRow, 8);
        kindRow.addView(recB, lpWeight());
        box.addView(kindRow, lpW());
        gap(box, 12);
        fieldLabel(box, t("কার নাম / কোন Loan", "Person / loan name"));
        EditText nameEt = input(t("যেমন: রহিম, ব্যাংক Loan", "e.g. Rahim, Bank loan"),
                existing == null ? "" : existing.name, false);
        box.addView(nameEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("মোট পরিমাণ (Total, ৳)", "Total amount (BDT)"));
        EditText totalEt = input("0", existing == null ? "" : trimNum(existing.total), true);
        box.addView(totalEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("ইতিমধ্যে শোধ (Paid, ৳)", "Already paid (BDT)"));
        EditText paidEt = input("0", existing == null ? "" : trimNum(existing.paid), true);
        box.addView(paidEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("মাসিক কিস্তি EMI (৳) — ইচ্ছা হলে", "Monthly EMI (BDT, optional)"));
        EditText emiEt = input("0", existing == null || existing.emi <= 0
                ? "" : trimNum(existing.emi), true);
        box.addView(emiEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("মেয়াদ (মাস) — ইচ্ছা হলে", "Term in months (optional)"));
        EditText monthsEt = input("0", existing == null || existing.months <= 0
                ? "" : String.valueOf(existing.months), true);
        box.addView(monthsEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("শেষ তারিখ — ইচ্ছা হলে", "Due date (optional)"));
        final String[] dueSel = {existing == null || existing.dueDate <= 0
                ? "" : iso(existing.dueDate)};
        Button dateBtn = btn(dueSel[0] == null || dueSel[0].isEmpty()
                ? t("📅 তারিখ বেছে নিন (ইচ্ছা হলে)", "📅 Pick a date (optional)")
                : "📅  " + dateLabel(dueSel[0]) + "  ▾", false);
        dateBtn.setOnClickListener(v -> pickDate(
                dueSel[0] == null || dueSel[0].isEmpty() ? today() : dueSel[0],
                iso -> {
                    dueSel[0] = iso;
                    dateBtn.setText("📅  " + dateLabel(iso) + "  ▾");
                }));
        box.addView(dateBtn, lpW());
        gap(box, 12);
        fieldLabel(box, t("নোট — ইচ্ছা হলে", "Note (optional)"));
        EditText noteEt = input(t("যেমন: ঈদের আগে শোধ দেবো", "e.g. Repay before Eid"),
                existing == null ? "" : existing.note, false);
        box.addView(noteEt, lpW());
        java.util.function.Supplier<String> saveAction = () -> {
                    String name = nameEt.getText().toString().trim();
                    double total = parseD(totalEt.getText().toString());
                    if (name.isEmpty()) {
                        return t("নাম লিখুন।", "Enter a name.");
                    }
                    if (total <= 0) {
                        return t("মোট পরিমাণ বসান।", "Enter the total amount.");
                    }
                    Db.Debt debt = existing == null ? new Db.Debt() : existing;
                    debt.name = name;
                    debt.kind = kindSel[0];
                    debt.total = total;
                    debt.paid = Math.min(total,
                            Math.max(0, parseD(paidEt.getText().toString())));
                    double emiV = parseD(emiEt.getText().toString());
                    double monthsV = parseD(monthsEt.getText().toString());
                    if (!Double.isFinite(emiV) || emiV < 0 || emiV > 1e12
                            || monthsV != Math.floor(monthsV)
                            || monthsV < 0 || monthsV > 600)
                        return t("EMI আর মেয়াদ (পুরো মাস, সর্বোচ্চ ৬০০) ঠিকমতো বসান।",
                                "Enter a valid EMI and term (whole months, max 600).");
                    debt.emi = emiV;
                    debt.months = (int) monthsV;
                    if (debt.emi <= 0 && debt.months > 0)
                        debt.emi = Math.round((total - debt.paid) / debt.months);
                    debt.dueDate = dueSel[0] == null || dueSel[0].isEmpty()
                            ? 0 : Db.parseDay(dueSel[0]);
                    debt.note = noteEt.getText().toString().trim();
                    if (isNew) db().addDebt(debt); else db().updateDebt(debt);
                    debtTab = kindSel[0];
                    toast(t("✅ Save হয়েছে।", "✅ Saved."));
                    render();
                    return null;
        };
        AppDialog dlg = appDialog(isNew ? t("➕ পাওনা/দেনা যোগ করুন", "➕ Add Debt/Loan")
                        : t("✏️ পাওনা/দেনা বদলান", "✏️ Edit Debt/Loan"), sv,
                t("Save করুন", "Save"), null,
                t("বাতিল", "Cancel"), null, null, null);
        wireSaveButton(dlg, saveAction);
        if (!isNew) {
            gap(box, 14);
            Button del = btn(t("🗑️ মুছে ফেলুন", "🗑️ Delete"), false);
            del.setTextColor(RED);
            del.setOnClickListener(v -> {
                confirmDialog(t("মুছে ফেলবেন?", "Delete this?"),
                        t("এই পাওনা/দেনার হিসাবটা মুছে যাবে।",
                                "This debt record will be deleted."),
                        () -> {
                            Db.Debt snapshot = db().getDebt(existing.id);
                            db().deleteDebt(existing.id); render();
                            dlg.dismiss();
                            showUndo(t("পাওনা/দেনা মুছে ফেলা হয়েছে।", "Debt record deleted."),
                                    () -> db().restoreDebt(snapshot));
                        });
            });
            box.addView(del, lpW());
        }
    }

    // ---------- charts ----------
    class BarChart extends View {
        double[] vals; String[] labels; int[] colors; int highlight = -1;
        java.util.function.IntConsumer onTap;
        BarChart(double[] v, String[] l) {
            super(MainActivity.this);
            vals = v; labels = l;
            setLayoutParams(lp(-1, dp(130)));
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            if (vals == null || vals.length == 0) return;
            double max = 1;
            for (double v : vals) max = Math.max(max, v);
            float w = getWidth(), h = getHeight() - dp(22);
            float slot = w / vals.length, bw = Math.min(dp(30), slot * 0.62f);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(MUTED);
            tp.setTextSize(dp(10));
            tp.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < vals.length; i++) {
                float bh = (float) Math.max(dp(4), h * vals[i] / max);
                float x = slot * i + (slot - bw) / 2;
                int col = colors != null && i < colors.length ? colors[i]
                        : i == highlight ? GOLD2 : vals[i] > 0 ? GOLD : BORDER;
                p.setColor(col);
                c.drawRoundRect(new RectF(x, h - bh, x + bw, h), dp(5), dp(5), p);
                if (labels != null && i < labels.length && labels[i] != null
                        && !labels[i].isEmpty())
                    c.drawText(labels[i], slot * i + slot / 2, getHeight() - dp(5), tp);
            }
        }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_UP && onTap != null
                    && vals != null && vals.length > 0) {
                int idx = (int) (e.getX() / (getWidth() / (float) vals.length));
                if (idx >= 0 && idx < vals.length) onTap.accept(idx);
                performClick();
                return true;
            }
            return true;
        }
        @Override public boolean performClick() { return super.performClick(); }
    }
    class PieChart extends View {
        double[] vals; int[] colors;
        PieChart(double[] v, int[] cols) {
            super(MainActivity.this);
            vals = v; colors = cols;
            setLayoutParams(lp(dp(150), dp(150)));
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            double total = 0;
            for (double v : vals) total += v;
            if (total <= 0) return;
            float size = Math.min(getWidth(), getHeight());
            RectF r = new RectF(dp(4), dp(4), size - dp(4), size - dp(4));
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float start = -90;
            for (int i = 0; i < vals.length; i++) {
                if (vals[i] <= 0) continue;
                float sweep = (float) (360 * vals[i] / total);
                p.setColor(colors[i % colors.length]);
                c.drawArc(r, start, sweep, true, p);
                start += sweep;
            }
            // donut hole
            p.setColor(CARD);
            c.drawCircle(size / 2, size / 2, size * 0.26f, p);
        }
    }

    // ---------- ANALYSIS ----------
    void screenAnalysis(LinearLayout root) {
        if (analysisTab.equals("year") && !isGold()) analysisTab = "month";
        String month = thisMonth();
        LinearLayout tabs = row();
        String[][] tabDef = {
            {"week", t("সপ্তাহ", "Week")}, {"month", t("মাস", "Month")},
            {"year", t("বছর", "Year")},
        };
        for (String[] td : tabDef) {
            Button b = btn(td[1], td[0].equals(analysisTab));
            final String tab = td[0];
            b.setOnClickListener(v -> {
                if (tab.equals("year") && !requireGold(
                        "বাৎসরিক Analysis আর তুলনা", "Yearly analysis & comparison")) return;
                analysisTab = tab; render();
            });
            tabs.addView(b, lpWeight());
            if (!td[0].equals("year")) gapH(tabs, 7);
        }
        root.addView(tabs, lpW());
        gap(root, 11);

        // unusual spending alert
        String unusual = unusualSpendingMsg();
        if (unusual != null) {
            LinearLayout c = card(root);
            LinearLayout line = row();
            line.addView(tv("👀", 20, false, TEXT));
            gapH(line, 10);
            LinearLayout mid = col();
            mid.addView(tv(t("অস্বাভাবিক খরচের সতর্কতা", "Unusual spending alert"),
                    14.5f, true, TEXT));
            mid.addView(tv(unusual, 12.5f, false, MUTED));
            line.addView(mid, lpWeight());
            c.addView(line, lpW());
        }

        // bar chart
        LinearLayout chartCard = card(root);
        double[] vals; String[] labels; String chartTitle;
        final String[] tapDates;
        if (analysisTab.equals("week")) {
            String wkStart = weekStartDate(today());
            chartTitle = t("📊 এই সপ্তাহের খরচ (", "📊 This week's expense (")
                    + weekDayName(weekStartDay(), false) + "–"
                    + weekDayName(weekStartDay() % 7 + 1, false) + ")";
            vals = new double[7]; labels = new String[7]; tapDates = new String[7];
            for (int i = 0; i < 7; i++) {
                String date = addDays(wkStart, i);
                tapDates[i] = date;
                vals[i] = db().sumBdt("expense", date, date);
                labels[i] = (isHoliday(date) ? "🏖️" : "")
                        + weekDayName(calOf(date).get(Calendar.DAY_OF_WEEK), false);
            }
        } else if (analysisTab.equals("year")) {
            chartTitle = t("📊 মাস অনুযায়ী খরচ (গত ১২ মাস)", "📊 Monthly expense (last 12 months)");
            vals = new double[12]; labels = new String[12]; tapDates = new String[12];
            String[] moBn = {"জানু", "ফেব্রু", "মার্চ", "এপ্রিল", "মে", "জুন", "জুলাই",
                    "আগস্ট", "সেপ্টে", "অক্টো", "নভে", "ডিসে"};
            String[] moEn = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul",
                    "Aug", "Sep", "Oct", "Nov", "Dec"};
            for (int i = 0; i < 12; i++) {
                String m = shiftMonth(month, i - 11);
                tapDates[i] = monthStart(m);
                vals[i] = db().sumBdt("expense", monthStart(m), monthEnd(m));
                int mi = calOf(monthStart(m)).get(Calendar.MONTH);
                labels[i] = bn() ? moBn[mi] : moEn[mi];
            }
        } else {
            chartTitle = t("📊 প্রতিদিনের খরচ — ", "📊 Daily expense — ") + monthLabel(month);
            // Salary-day period days (may spill into next month).
            int dim = (int) daysBetween(monthStart(month), monthEnd(month)) + 1;
            vals = new double[dim]; labels = new String[dim]; tapDates = new String[dim];
            java.util.Map<Long, Double> daily = db().dailyTotals("expense",
                    Db.parseDay(monthStart(month)), Db.parseDay(monthEnd(month)) + 86399999L);
            for (int d = 1; d <= dim; d++) {
                String date = addDays(monthStart(month), d - 1);
                tapDates[d - 1] = date;
                Double v = daily.get(Db.parseDay(date));
                vals[d - 1] = v == null ? 0 : v;
                labels[d - 1] = (d == 1 || d == 10 || d == 20 || d == dim)
                        ? bnNum(String.valueOf(dayOfMonth(date))) : "";
            }
        }
        chartCard.addView(tv(chartTitle, 15, true, TEXT));
        gap(chartCard, 4);
        double chartTotal = 0, chartMax = 0;
        for (double v : vals) { chartTotal += v; chartMax = Math.max(chartMax, v); }
        chartCard.addView(tv(t("মোট খরচ: ", "Total: ") + money(chartTotal)
                + t(" • সর্বোচ্চ: ", " • Highest: ") + money(chartMax)
                + t(" • বারে চাপ দিলে সেই দিনের হিসাব", " • Tap a bar for that day"),
                11.5f, false, MUTED));
        gap(chartCard, 8);
        BarChart chart = new BarChart(vals, labels);
        if (analysisTab.equals("week")) {
            chart.colors = new int[7];
            for (int i = 0; i < 7; i++)
                chart.colors[i] = isHoliday(tapDates[i]) ? RED
                        : tapDates[i].equals(today()) ? GOLD2
                        : vals[i] > 0 ? GOLD : BORDER;
            chartCard.addView(tv(t("🏖️ লাল বার = সাপ্তাহিক ছুটি (" + weeklyHolidaysLabel() + ")",
                    "🏖️ Red bars = weekly holidays (" + weeklyHolidaysLabel() + ")"),
                    11.5f, true, RED));
            gap(chartCard, 4);
        }
        chart.highlight = analysisTab.equals("week")
                ? (int) daysBetween(weekStartDate(today()), today())
                : analysisTab.equals("month")
                        ? (int) Math.max(0, Math.min(vals.length - 1,
                                daysBetween(monthStart(month), today())))
                        : 11;
        chart.onTap = idx -> {
            if (analysisTab.equals("year")) {
                histMonth = monthOf(tapDates[idx]);
                histFilter = "expense";
                goRoot("history");
            } else go("daytxns", tapDates[idx]);
        };
        chartCard.addView(chart, lpW());

        // month summary vs previous month + forecast
        double income = db().sumBdt("income", monthStart(month), monthEnd(month));
        double expense = db().sumBdt("expense", monthStart(month), monthEnd(month));
        String prevMonth = shiftMonth(month, -1);
        double prevIncome = db().sumBdt("income", monthStart(prevMonth), monthEnd(prevMonth));
        double prevExpense = db().sumBdt("expense", monthStart(prevMonth), monthEnd(prevMonth));
        LinearLayout sum = card(root);
        sum.addView(tv(t("🗓️ মাসের সারাংশ — ", "🗓️ Month summary — ") + monthLabel(month),
                15, true, TEXT));
        gap(sum, 8);
        LinearLayout sumRow = row();
        sumRow.addView(statBox(t("💚 আয়", "💚 Income"), money(income), INCOME), lpWeight());
        gapH(sumRow, 8);
        sumRow.addView(statBox(t("🔴 খরচ", "🔴 Expense"), money(expense), RED), lpWeight());
        gapH(sumRow, 8);
        sumRow.addView(statBox(t("🐷 সঞ্চয়", "🐷 Savings"), money(income - expense),
                income - expense >= 0 ? INCOME : RED), lpWeight());
        sum.addView(sumRow, lpW());
        gap(sum, 10);
        sum.addView(tv(t("গত মাসের (", "vs last month (") + monthLabel(prevMonth) + "): "
                + t("আয় ", "income ") + money(prevIncome)
                + " (" + diffLabel(income - prevIncome) + "), "
                + t("খরচ ", "expense ") + money(prevExpense)
                + " (" + diffLabel(expense - prevExpense) + ")",
                12.5f, false, MUTED));
        int dim = (int) daysBetween(monthStart(month), monthEnd(month)) + 1;
        int elapsed = month.equals(thisMonth())
                ? (int) Math.max(1, Math.min(dim,
                        daysBetween(monthStart(month), today()) + 1))
                : dim;
        double forecast = expense / elapsed * dim;
        gap(sum, 6);
        sum.addView(tv(t("🔮 এই গতিতে চললে মাস শেষে খরচ হতে পারে প্রায় ",
                "🔮 At this pace, month-end expense may reach about ")
                + money(forecast) + t(" (প্রতিদিন গড় ", " (daily average ")
                + money(expense / elapsed) + t(")", ")"), 12.5f, true, TEXT));
        double totalBudget = budgetAmountFor(0, month);
        if (totalBudget > 0) {
            gap(sum, 6);
            sum.addView(tv(forecast > totalBudget
                    ? t("⚠️ পূর্বাভাস Budget (", "⚠️ Forecast exceeds your budget (")
                            + money(totalBudget) + t(") ছাড়িয়ে যাচ্ছে — খরচ কমান।",
                                    ") — slow down spending.")
                    : t("✅ পূর্বাভাস Budget-এর (", "✅ Forecast is within your budget (")
                            + money(totalBudget) + t(") মধ্যেই আছে।", ")."),
                    12.5f, true, forecast > totalBudget ? AMBER : ACCENT2));
        }
        gap(sum, 10);
        Button calBtn = btn(t("🗓️ ক্যালেন্ডারে প্রতিদিনের খরচ দেখুন",
                "🗓️ Daily spending calendar"), false);
        calBtn.setOnClickListener(v -> go("calendar"));
        sum.addView(calBtn, lpW());

        // category breakdown (this month, expense) pie + bars
        LinearLayout cc = card(root);
        cc.addView(tv(t("🏷️ খাত অনুযায়ী খরচ — ", "🏷️ Expense by category — ")
                + monthLabel(month), 15, true, TEXT));
        List<Db.Category> cats = db().listCategories("expense");
        List<Db.Category> used = new ArrayList<>();
        List<Double> amounts = new ArrayList<>();
        for (Db.Category cat : cats) {
            double amt = db().sumCategoryBdt(cat.id, monthStart(month), monthEnd(month));
            if (amt > 0) { used.add(cat); amounts.add(amt); }
        }
        // sort desc by amount
        for (int i = 0; i < used.size(); i++)
            for (int j = i + 1; j < used.size(); j++)
                if (amounts.get(j) > amounts.get(i)) {
                    Collections.swap(used, i, j);
                    Collections.swap(amounts, i, j);
                }
        if (used.isEmpty()) {
            gap(cc, 8);
            cc.addView(tv(t("এ মাসে এখনো কোনো খরচ যোগ হয়নি।",
                    "No expenses recorded this month yet."), 12.5f, false, MUTED));
        } else {
            gap(cc, 10);
            LinearLayout pieRow = row();
            pieRow.setGravity(Gravity.CENTER);
            double[] pv = new double[used.size()];
            int[] pc = new int[used.size()];
            for (int i = 0; i < used.size(); i++) {
                pv[i] = amounts.get(i);
                pc[i] = used.get(i).color != 0 ? used.get(i).color
                        : Color.parseColor(CAT_COLOR_HEX[i % CAT_COLOR_HEX.length]);
            }
            PieChart pie = new PieChart(pv, pc);
            LinearLayout pieWrap = col();
            pieWrap.setGravity(Gravity.CENTER_HORIZONTAL);
            pieWrap.addView(pie);
            pieRow.addView(pieWrap, lpWeight());
            cc.addView(pieRow, lpW());
            for (int i = 0; i < used.size(); i++) {
                Db.Category cat = used.get(i);
                double amt = amounts.get(i);
                double frac = expense > 0 ? amt / expense : 0;
                gap(cc, 10);
                LinearLayout line = row();
                View dot = new View(this);
                dot.setBackground(roundBg(pc[i], 0, 999));
                dot.setLayoutParams(lp(dp(12), dp(12)));
                line.addView(dot);
                gapH(line, 8);
                line.addView(tv((cat.icon == null ? "🏷️" : cat.icon) + " " + cat.name,
                        13.5f, true, TEXT), lpWeight());
                line.addView(tv(money(amt) + "  •  "
                        + bnNum(String.valueOf(Math.round(frac * 100))) + "%",
                        12.5f, true, MUTED));
                cc.addView(line, lpW());
                gap(cc, 5);
                // category bar in its own colour
                FrameLayout track = new FrameLayout(this);
                LinearLayout.LayoutParams tp = lpW(); tp.height = dp(8);
                track.setLayoutParams(tp);
                track.setBackground(roundBg(BORDER, 0, 999));
                View fill = new View(this);
                fill.setBackground(roundBg(pc[i], 0, 999));
                track.addView(fill, new FrameLayout.LayoutParams(0, -1));
                final double f = Math.max(0.02, Math.min(1, frac));
                track.post(() -> {
                    ViewGroup.LayoutParams fp = fill.getLayoutParams();
                    fp.width = Math.max(dp(8), (int) (track.getWidth() * f));
                    fill.setLayoutParams(fp);
                });
                cc.addView(track);
            }
        }
        // top expense this month
        List<Db.Txn> monthTxns = db().listTxns(monthStart(month), monthEnd(month));
        Db.Txn biggest = null;
        for (Db.Txn tx : monthTxns)
            if ("expense".equals(tx.type)
                    && (biggest == null || txnBdt(tx) > txnBdt(biggest))) biggest = tx;
        if (biggest != null) {
            LinearLayout bc = card(root);
            bc.addView(tv(t("🔝 এ মাসের সবচেয়ে বড় খরচ", "🔝 Biggest expense this month"),
                    15, true, TEXT));
            txnRow(bc, biggest, true);
        }
    }
    String diffLabel(double diff) {
        if (Math.abs(diff) < 0.5) return t("একই", "same");
        return (diff > 0 ? "▲ " : "▼ ") + money(Math.abs(diff));
    }
    // ---------- CALENDAR ----------
    void screenCalendar(LinearLayout root) {
        if (calMonth.isEmpty()) calMonth = thisMonth();
        LinearLayout nav = row();
        Button prev = btn("‹", false);
        prev.setOnClickListener(v -> { calMonth = shiftMonth(calMonth, -1); render(); });
        nav.addView(prev);
        gapH(nav, 8);
        TextView label = tv(monthLabel(calMonth), 16, true, TEXT);
        label.setGravity(Gravity.CENTER);
        nav.addView(label, lpWeight());
        gapH(nav, 8);
        Button next = btn("›", false);
        next.setOnClickListener(v -> { calMonth = shiftMonth(calMonth, 1); render(); });
        nav.addView(next);
        root.addView(nav, lpW());
        gap(root, 11);
        LinearLayout c = card(root);
        String[] wd = new String[7];
        for (int i = 0; i < 7; i++)
            wd[i] = weekDayName((weekStartDay() - 1 + i) % 7 + 1, false);
        LinearLayout head = row();
        for (int i = 0; i < wd.length; i++) {
            int dow = (weekStartDay() - 1 + i) % 7 + 1;
            boolean hol = weeklyHolidays().contains(dow);
            TextView v = tv((hol ? "🏖️" : "") + wd[i], 11.5f, true,
                    hol ? RED : MUTED);
            v.setGravity(Gravity.CENTER);
            head.addView(v, lpWeight());
        }
        c.addView(head, lpW());
        gap(c, 8);
        // Grid is a calendar month: totals, weekday offset and the
        // summary below all use that same calendar month (not the
        // salary-day period, which shifted everything).
        String calFirst = calMonth + "-01";
        String calLast = calMonth + "-" + String.format(Locale.US, "%02d",
                daysInMonth(calMonth));
        java.util.Map<Long, Double> dailyExp = db().dailyTotals("expense",
                Db.parseDay(calFirst), Db.parseDay(calLast) + 86399999L);
        java.util.Map<Long, Double> dailyInc = db().dailyTotals("income",
                Db.parseDay(calFirst), Db.parseDay(calLast) + 86399999L);
        int firstDow = (calOf(calFirst).get(Calendar.DAY_OF_WEEK)
                - weekStartDay() + 7) % 7;
        int dim = daysInMonth(calMonth);
        int cells = firstDow + dim;
        int rows = (cells + 6) / 7;
        double maxDay = 1;
        for (double v : dailyExp.values()) maxDay = Math.max(maxDay, v);
        for (int r = 0; r < rows; r++) {
            LinearLayout rowV = row();
            LinearLayout.LayoutParams rp = lpW(); rp.bottomMargin = dp(6);
            rowV.setLayoutParams(rp);
            for (int colI = 0; colI < 7; colI++) {
                int day = r * 7 + colI - firstDow + 1;
                LinearLayout cell = col();
                cell.setGravity(Gravity.CENTER);
                pad(cell, 2, 7, 2, 7);
                if (day < 1 || day > dim) {
                    cell.addView(tv("", 13, false, MUTED));
                    rowV.addView(cell, lpWeight());
                } else {
                    String date = calMonth + "-" + String.format(Locale.US, "%02d", day);
                    Double exp = dailyExp.get(Db.parseDay(date));
                    Double inc = dailyInc.get(Db.parseDay(date));
                    double expV = exp == null ? 0 : exp;
                    boolean isToday = date.equals(today());
                    boolean hol = isHoliday(date);
                    int bg = isToday ? iconBg()
                            : hol ? blend(RED, BG, themeDark ? 0.18f : 0.10f) : BG;
                    int stroke = isToday ? ACCENT : hol ? RED : BORDER;
                    cell.setBackground(roundBg(bg, stroke, 12));
                    TextView dv = tv((hol ? "🏖️" : "") + bnNum(String.valueOf(day)),
                            13.5f, isToday || hol,
                            isToday ? ACCENT2 : hol ? RED : TEXT);
                    dv.setGravity(Gravity.CENTER);
                    cell.addView(dv);
                    TextView av = tv(balancesHidden()
                                    ? (expV > 0 || (inc != null && inc > 0) ? "•" : "·")
                                    : expV > 0 ? "-" + num(expV)
                                    : inc != null && inc > 0 ? "+" + num(inc) : "·",
                            9.5f, true, expV > 0
                                    ? (expV >= maxDay * 0.66 ? RED : AMBER)
                                    : inc != null && inc > 0 ? ACCENT2 : MUTED);
                    av.setGravity(Gravity.CENTER);
                    av.setSingleLine(true);
                    cell.addView(av);
                    final String fDate = date;
                    cell.setOnClickListener(v -> go("daytxns", fDate));
                    rowV.addView(cell, lpWeight());
                }
                if (colI < 6) gapH(rowV, 5);
            }
            c.addView(rowV);
        }
        gap(c, 4);
        c.addView(tv(t("🏖️ = সাপ্তাহিক ছুটি (" + weeklyHolidaysLabel() + ")। লাল/হলুদ সংখ্যা = সেই দিনের খরচ, সবুজ = আয়। দিনে চাপ দিলে বিস্তারিত।",
                "🏖️ = weekly holiday (" + weeklyHolidaysLabel() + "). Red/amber = that day's expense, green = income. Tap a day for details."),
                11.5f, false, MUTED));
        double monthExp = db().sumBdt("expense", calFirst, calLast);
        double monthInc = db().sumBdt("income", calFirst, calLast);
        LinearLayout sum = card(root);
        LinearLayout sumRow = row();
        sumRow.addView(statBox(t("💚 আয়", "💚 Income"), moneyMain(monthInc), ACCENT2), lpWeight());
        gapH(sumRow, 8);
        sumRow.addView(statBox(t("🔴 খরচ", "🔴 Expense"), moneyMain(monthExp), RED), lpWeight());
        gapH(sumRow, 8);
        sumRow.addView(statBox(t("🐷 সঞ্চয়", "🐷 Savings"), money(monthInc - monthExp),
                monthInc - monthExp >= 0 ? ACCENT2 : RED), lpWeight());
        sum.addView(sumRow, lpW());
    }

    // ---------- ZAKAT ----------
    void screenZakat(LinearLayout root) {
        if (!isGold()) { goldLockedCard(root,
                t("যাকাত হিসাব", "Zakat calculator")); return; }
        LinearLayout head = card(root);
        head.addView(tv(t("🕌 যাকাত হিসাব", "🕌 Zakat Calculator"), 17, true, TEXT));
        gap(head, 5);
        head.addView(tv(t("নিসাব পরিমাণ সম্পদ এক বছর (হিজরি) থাকলে তার ২.৫% যাকাত দিতে হয়। নিচে আপনার সম্পদের বর্তমান টাকার মূল্য বসান — খালি রাখলে ০ ধরা হবে।",
                "If your eligible wealth reaches the nisab and a lunar year passes, 2.5% is due as zakat. Enter current BDT values below — empty counts as 0."),
                12.5f, false, MUTED));
        gap(head, 8);
        double balance = Math.max(0, totalBalanceBdt());
        Button useBalance = btn(t("💰 খাতার মোট ব্যালেন্স বসান (", "💰 Use total balance (")
                + money(balance) + ")", false);
        head.addView(useBalance, lpW());

        // v2.5: Hijri zakat reminder
        LinearLayout rem = card(root);
        rem.addView(tv(t("🌙 যাকাতের Reminder (হিজরি তারিখ)", "🌙 Zakat Reminder (Hijri date)"),
                15.5f, true, TEXT));
        gap(rem, 4);
        rem.addView(tv(t("আজ: ", "Today: ") + HijriUtil.formatToday(bn())
                + t("। চাঁদ দেখার উপর ভিত্তি করে স্থানীয় তারিখ একদিন এদিক-ওদিক হতে পারে। (সময় অঞ্চল: ",
                    ". Local moon sighting can shift the date by a day. (Timezone: ")
                + java.util.TimeZone.getDefault().getID() + ")", 
                12.5f, false, MUTED));
        int zMonth = sp().getInt("zakat_reminder_month", 9);
        int zDay = sp().getInt("zakat_reminder_day", 1);
        int zBefore = sp().getInt("zakat_reminder_before", 7);
        java.time.chrono.HijrahDate nextZ = HijriUtil.nextOccurrence(zMonth, zDay);
        long zDays = HijriUtil.daysUntil(nextZ);
        gap(rem, 6);
        rem.addView(tv(t("পরের যাকাতের তারিখ: ", "Next zakat date: ")
                + HijriUtil.format(nextZ, bn())
                + " (" + HijriUtil.toGregorian(nextZ) + ") • "
                + (zDays == 0 ? t("আজকেই", "today")
                        : bnNum(String.valueOf(zDays)) + t(" দিন বাকি", " days left")),
                13, true, GOLD2));
        toggleRow(rem, "🔔", t("যাকাতের Reminder চালু", "Zakat reminder on"),
                t("হিজরি তারিখ এলেই জানিয়ে দেবে", "Notifies you on your Hijri date"),
                sp().getBoolean("zakat_reminder_on", false), () -> {
                    sp().edit().putBoolean("zakat_reminder_on",
                            !sp().getBoolean("zakat_reminder_on", false)).apply();
                    try { ReminderReceiver.scheduleAll(this); } catch (Exception ignored) {}
                    render();
                });
        String[] monthNames = bn() ? HijriUtil.MONTHS_BN : HijriUtil.MONTHS_EN;
        settingRow(rem, "🌙", t("হিজরি মাস", "Hijri month"), "",
                monthNames[Math.max(1, Math.min(12, zMonth)) - 1],
                () -> showPicker(t("হিজরি মাস বেছে নিন", "Pick Hijri month"),
                        monthNames, zMonth - 1, idx -> {
                            sp().edit().putInt("zakat_reminder_month", idx + 1)
                                    .remove("zakat_reminder_last_year").apply();
                            render();
                        }));
        String[] dayNames = new String[30];
        for (int i = 0; i < 30; i++) dayNames[i] = bnNum(String.valueOf(i + 1));
        settingRow(rem, "📅", t("হিজরি তারিখ (দিন)", "Hijri day"), "",
                bnNum(String.valueOf(zDay)),
                () -> showPicker(t("হিজরি তারিখ বেছে নিন", "Pick Hijri day"),
                        dayNames, zDay - 1, idx -> {
                            sp().edit().putInt("zakat_reminder_day", idx + 1)
                                    .remove("zakat_reminder_last_year").apply();
                            render();
                        }));
        int[] beforeOpts = {0, 1, 7, 30};
        String[] beforeLabels = {t("সেদিনই", "On the day"),
                t("১ দিন আগে", "1 day before"), t("৭ দিন আগে", "7 days before"),
                t("৩০ দিন আগে", "30 days before")};
        int beforeSel = 2;
        for (int i = 0; i < beforeOpts.length; i++)
            if (beforeOpts[i] == zBefore) beforeSel = i;
        final int beforeSelF = beforeSel;
        settingRow(rem, "⏰", t("কতদিন আগে জানাবে", "Remind me"), "",
                beforeLabels[beforeSelF],
                () -> showPicker(t("কতদিন আগে জানাবে", "Remind me"),
                        beforeLabels, beforeSelF, idx -> {
                            sp().edit().putInt("zakat_reminder_before",
                                    beforeOpts[idx])
                                    .remove("zakat_reminder_last_year").apply();
                            render();
                        }));

        LinearLayout form = card(root);
        String[][] fields = {
            {"cash", t("নগদ টাকা (Cash, ৳)", "Cash (BDT)")},
            {"bank", t("ব্যাংক/বিকাশে জমানো (৳)", "Bank / mobile banking (BDT)")},
            {"gold", t("সোনার বর্তমান মূল্য (৳)", "Gold value today (BDT)")},
            {"silver", t("রুপার বর্তমান মূল্য (৳)", "Silver value today (BDT)")},
            {"business", t("ব্যবসার পণ্য/মালের মূল্য (৳)", "Business goods value (BDT)")},
            {"lent", t("পাওনা টাকা (ফেরত পাবেন, ৳)", "Money owed to you (BDT)")},
            {"debts", t("দেনা/ঋণ বাদ যাবে (৳)", "Debts to deduct (BDT)")},
            {"nisab", t("নিসাবের টাকার মূল্য (৳)", "Nisab value in BDT")},
        };
        HashMap<String, EditText> inputs = new HashMap<>();
        for (String[] f : fields) {
            fieldLabel(form, f[1]);
            EditText et = input("0", sp().getString("zakat_" + f[0], ""), true);
            inputs.put(f[0], et);
            form.addView(et, lpW());
            gap(form, 10);
        }
        form.addView(tv(t("নিসাব: সোনা ৮৭.৪৮ গ্রাম (৭.৫ ভরি) অথবা রুপা ৬১২.৩৬ গ্রাম (৫২.৫ ভরি) — আজকের দামে টাকায় হিসাব করে বসান।",
                "Nisab: 87.48g gold (7.5 vori) or 612.36g silver (52.5 vori) — enter today's BDT value."),
                11.5f, false, MUTED));
        useBalance.setOnClickListener(v -> {
            EditText bankEt = inputs.get("bank");
            EditText cashEt = inputs.get("cash");
            if (bankEt != null) bankEt.setText(trimNum(balance));
            // Total balance already includes cash accounts: clear
            // cash so the same money is not counted twice.
            if (cashEt != null) cashEt.setText("");
            toastLong(t("সব খাতার মোট বসানো হয়েছে (নগদসহ) — নগদের ঘর খালি রাখা হয়েছে, আবার যোগ করবেন না। দরকার হলে বদলে নিন।",
                    "Total of all accounts filled (cash included) — cash field cleared so it is not counted twice. Adjust if needed."));
        });
        gap(form, 12);
        LinearLayout out = col();
        Button calc = btn(t("🧮 যাকাত হিসাব করুন", "🧮 Calculate Zakat"), true);
        calc.setMinimumHeight(dp(52));
        calc.setOnClickListener(v -> {
            double assets = 0;
            for (String k : new String[]{"cash", "bank", "gold", "silver",
                    "business", "lent"}) {
                double val = parseD(inputs.get(k).getText().toString());
                assets += Math.max(0, val);
                sp().edit().putString("zakat_" + k,
                        inputs.get(k).getText().toString().trim()).apply();
            }
            double debts = Math.max(0, parseD(inputs.get("debts").getText().toString()));
            double nisab = Math.max(0, parseD(inputs.get("nisab").getText().toString()));
            sp().edit().putString("zakat_debts",
                    inputs.get("debts").getText().toString().trim())
                    .putString("zakat_nisab",
                            inputs.get("nisab").getText().toString().trim()).apply();
            double net = Math.max(0, assets - debts);
            out.removeAllViews();
            gap(out, 12);
            out.addView(tv(t("মোট সম্পদ: ", "Total assets: ") + money(assets)
                    + t(" • দেনা বাদ: ", " • minus debts: ") + money(debts), 13, false, MUTED));
            out.addView(tv(t("যাকাতযোগ্য সম্পদ: ", "Zakatable wealth: ") + money(net),
                    15, true, TEXT));
            gap(out, 6);
            if (nisab <= 0) {
                out.addView(tv(t("⚠️ নিসাবের টাকার মূল্য বসান — তাহলে যাকাত লাগবে কিনা জানা যাবে। তবু হিসাব: ২.৫% = ",
                        "⚠️ Enter the nisab value to know if zakat is due. For reference, 2.5% = ")
                        + money(net * 0.025), 13, true, AMBER));
            } else if (net >= nisab) {
                LinearLayout result = row();
                result.setBackground(roundBg(iconBg(), ACCENT, 14));
                pad(result, 14, 12, 14, 12);
                LinearLayout mid = col();
                mid.addView(tv(t("🕌 আপনার যাকাত (২.৫%)", "🕌 Your zakat (2.5%)"),
                        13, true, TEXT));
                mid.addView(tv(t("সম্পদ নিসাবের (", "Wealth is above nisab (")
                        + money(nisab) + t(") বেশি", ")"), 11.5f, false, MUTED));
                result.addView(mid, lpWeight());
                result.addView(tv(money(net * 0.025), 22, true, ACCENT2));
                out.addView(result, lpW());
            } else {
                out.addView(tv(t("✅ যাকাতযোগ্য সম্পদ নিসাবের (", "✅ Wealth is below nisab (")
                        + money(nisab) + t(") কম — এই সম্পদে যাকাত ফরজ হয়নি। তবু দান-সদকা করতে পারেন।",
                                ") — zakat is not obligatory on this wealth. Charity is still welcome."),
                        13, true, ACCENT2));
            }
        });
        form.addView(calc, lpW());
        form.addView(out, lpW());
        sourceLine(form, t("কুরআন, সূরা আত-তাওবা ৯:৬০ (যাকাতের খাত); নিসাব ও ২.৫% হার সহিহ হাদিসে নির্ধারিত (সহিহ বুখারি, যাকাত অধ্যায়)। নিজের অবস্থা অনুযায়ী নির্ভরযোগ্য আলেমের পরামর্শ নিন।",
                "Quran, Surah At-Tawbah 9:60 (zakat categories); nisab and the 2.5% rate are set in authentic hadith (Sahih al-Bukhari, Book of Zakat). Consult a trusted scholar for your situation."));
    }

    // ---------- REPORTS ----------
    void screenReports(LinearLayout root) {
        if (reportMonth.isEmpty()) reportMonth = thisMonth();
        LinearLayout nav = row();
        Button prev = btn("‹", false);
        prev.setOnClickListener(v -> { reportMonth = shiftMonth(reportMonth, -1); render(); });
        nav.addView(prev);
        gapH(nav, 8);
        TextView label = tv(monthLabel(reportMonth), 16, true, TEXT);
        label.setGravity(Gravity.CENTER);
        nav.addView(label, lpWeight());
        gapH(nav, 8);
        Button next = btn("›", false);
        next.setOnClickListener(v -> { reportMonth = shiftMonth(reportMonth, 1); render(); });
        nav.addView(next);
        root.addView(nav, lpW());
        gap(root, 11);
        double income = db().sumBdt("income", monthStart(reportMonth), monthEnd(reportMonth));
        double expense = db().sumBdt("expense", monthStart(reportMonth), monthEnd(reportMonth));
        int count = db().listTxns(monthStart(reportMonth), monthEnd(reportMonth)).size();
        LinearLayout sum = card(root);
        sum.addView(tv(t("📄 মাসিক রিপোর্ট — ", "📄 Monthly Report — ")
                + monthLabel(reportMonth), 16, true, TEXT));
        gap(sum, 8);
        LinearLayout sumRow = row();
        sumRow.addView(statBox(t("💚 আয়", "💚 Income"), money(income), ACCENT2), lpWeight());
        gapH(sumRow, 8);
        sumRow.addView(statBox(t("🔴 খরচ", "🔴 Expense"), money(expense), RED), lpWeight());
        gapH(sumRow, 8);
        sumRow.addView(statBox(t("🐷 সঞ্চয়", "🐷 Savings"), money(income - expense),
                income - expense >= 0 ? ACCENT2 : RED), lpWeight());
        sum.addView(sumRow, lpW());
        gap(sum, 8);
        sum.addView(tv(t("মোট হিসাব: ", "Entries: ") + bnNum(String.valueOf(count))
                + t("টি • মোট ব্যালেন্স: ", " • Total balance: ") + money(totalBalanceBdt()),
                12.5f, false, MUTED));
        LinearLayout share = card(root);
        share.addView(tv(t("📤 শেয়ার করুন", "📤 Share"), 15, true, TEXT));
        gap(share, 10);
        Button csvBtn = btn(t("📊 CSV ফাইল শেয়ার করুন", "📊 Share CSV file") + goldLock(), true);
        csvBtn.setOnClickListener(v -> { if (requireGold("Excel/CSV বিস্তারিত রিপোর্ট","Detailed Excel/CSV reports")) shareReportCsv(); });
        share.addView(csvBtn, lpW());
        gap(share, 9);
        Button imgBtn = btn(t("🖼️ ছবির কার্ড শেয়ার করুন", "🖼️ Share image card"), false);
        imgBtn.setOnClickListener(v -> shareReportImage());
        share.addView(imgBtn, lpW());
        gap(share, 9);
        Button pdfBtn = btn(t("📕 PDF রিপোর্ট শেয়ার করুন", "📕 Share PDF report") + goldLock(), false);
        pdfBtn.setOnClickListener(v -> { if (requireGold("PDF বিস্তারিত রিপোর্ট","Detailed PDF reports")) shareReportPdf(); });
        share.addView(pdfBtn, lpW());
        gap(share, 8);
        share.addView(tv(t("CSV Excel/Google Sheets-এ খুলবে, ছবি আর PDF যেকোনো জায়গায় পাঠানো যাবে।",
                "CSV opens in Excel/Google Sheets; the image and PDF can be sent anywhere."),
                11.5f, false, MUTED));
    }
    File reportFile(String name) {
        File dir = new File(getCacheDir(), "reports");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, name);
    }
    void shareFile(File f, String title) {
        if (isFinishing() || isDestroyed() || !unlocked) return;
        try {
            Intent i = ShareProvider.shareFileIntent(this, f, title);
            externalIntent = true;
            startActivity(Intent.createChooser(i, title));
        } catch (Exception e) {
            externalIntent = false;
            toastLong(t("শেয়ার করা যায়নি।", "Could not share."));
        }
    }
    String csvCell(String s) {
        if (s == null) s = "";
        // Neutralize spreadsheet formula injection.
        String trimmed = s.trim();
        if (!trimmed.isEmpty() && "=+-@\t\r".indexOf(trimmed.charAt(0)) >= 0)
            s = "'" + s;
        if (s.contains(",") || s.contains("\"") || s.contains("\n")
                || s.contains("\r"))
            return "\"" + s.replace("\"", "\"\"") + "\"";
        return s;
    }
    void confirmReportPrivacy(Runnable go) {
        if (!balancesHidden()) { go.run(); return; }
        confirmDialog(t("গোপন Mode চালু আছে", "Privacy mode is on"),
                t("পর্দায় টাকা লুকানো থাকলেও এই ফাইলে সব টাকার অঙ্ক দেখা যাবে। তবু শেয়ার করবেন?",
                        "Amounts are hidden on screen, but this file will show them. Share anyway?"),
                go);
    }
    void shareReportCsv() {
        confirmReportPrivacy(this::shareReportCsvNow);
    }
    void shareReportCsvNow() {
        new Thread(() -> {
            try {
                List<Db.Txn> txns = sortedTxns(db().listTxns(
                        monthStart(reportMonth), monthEnd(reportMonth)));
                Collections.reverse(txns);
                StringBuilder sb = new StringBuilder();
                sb.append("\uFEFF"); // UTF-8 BOM so Bangla opens right in Excel
                sb.append("Date,Type,Category,Account,To Account,Amount,Currency,Rate,Amount BDT,Note,Member\n");
                for (Db.Txn tx : txns) {
                    sb.append(csvCell(iso(tx.date))).append(',')
                            .append(csvCell(tx.type)).append(',')
                            .append(csvCell("transfer".equals(tx.type) ? ""
                                    : categoryName(tx.categoryId))).append(',')
                            .append(csvCell(accountName(tx.accountId))).append(',')
                            .append(csvCell(tx.toAccountId > 0
                                    ? accountName(tx.toAccountId) : "")).append(',')
                            .append(tx.amount).append(',')
                            .append(csvCell(tx.currency)).append(',')
                            .append(tx.rate).append(',')
                            .append(String.format(Locale.US, "%.2f", txnBdt(tx))).append(',')
                            .append(csvCell(tx.note)).append(',')
                            .append(csvCell(tx.member)).append('\n');
                }
                File f = reportFile("my-expense-" + reportMonth + ".csv");
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                fos.close();
                handler.post(() -> shareFile(f,
                        t("My Expense রিপোর্ট ", "My Expense Report ") + reportMonth));
            } catch (Exception e) {
                handler.post(() -> toastLong(t("CSV বানানো যায়নি।", "Could not create CSV.")));
            }
        }).start();
    }
    void shareReportImage() {
        confirmReportPrivacy(this::shareReportImageNow);
    }
    void shareReportImageNow() {
        new Thread(() -> {
            try {
                double income = db().sumBdt("income",
                        monthStart(reportMonth), monthEnd(reportMonth));
                double expense = db().sumBdt("expense",
                        monthStart(reportMonth), monthEnd(reportMonth));
                Bitmap bmp = Bitmap.createBitmap(1080, 1080, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(Color.parseColor("#03130B"));
                c.drawRect(0, 0, 1080, 1080, p);
                p.setColor(Color.parseColor("#062015"));
                c.drawRoundRect(new RectF(48, 48, 1032, 1032), 48, 48, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(4);
                p.setColor(Color.parseColor("#166534"));
                c.drawRoundRect(new RectF(48, 48, 1032, 1032), 48, 48, p);
                p.setStyle(Paint.Style.FILL);
                p.setTextAlign(Paint.Align.CENTER);
                p.setTypeface(Typeface.DEFAULT_BOLD);
                p.setColor(Color.parseColor("#EAFFF2"));
                p.setTextSize(64);
                c.drawText("My Expense", 540, 170, p);
                p.setTextSize(40);
                p.setColor(Color.parseColor("#4ADE80"));
                c.drawText(monthLabel(reportMonth), 540, 240, p);
                String[][] rows = {
                    {t("মোট আয় (Income)", "Total Income"), money(income), "#4ADE80"},
                    {t("মোট খরচ (Expense)", "Total Expense"), money(expense), "#F87171"},
                    {t("সঞ্চয় (Savings)", "Savings"), money(income - expense),
                            income - expense >= 0 ? "#4ADE80" : "#F87171"},
                    {t("মোট ব্যালেন্স (Balance)", "Total Balance"),
                            money(totalBalanceBdt()), "#EAFFF2"},
                };
                float y = 380;
                for (String[] r : rows) {
                    p.setTypeface(Typeface.DEFAULT);
                    p.setTextSize(38);
                    p.setColor(Color.parseColor("#B7D8C2"));
                    c.drawText(r[0], 540, y, p);
                    p.setTypeface(Typeface.DEFAULT_BOLD);
                    p.setTextSize(58);
                    p.setColor(Color.parseColor(r[2]));
                    c.drawText(r[1], 540, y + 68, p);
                    y += 165;
                }
                p.setTypeface(Typeface.DEFAULT);
                p.setTextSize(32);
                p.setColor(Color.parseColor("#B7D8C2"));
                c.drawText(t("হিসাব রাখুন সহজে, খরচ থাকুক নিয়ন্ত্রণে",
                        "Track easily, spend wisely"), 540, 990, p);
                File f = reportFile("my-expense-" + reportMonth + ".png");
                FileOutputStream fos = new FileOutputStream(f);
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                fos.close();
                handler.post(() -> shareFile(f,
                        t("My Expense রিপোর্ট ", "My Expense Report ") + reportMonth));
            } catch (Exception e) {
                handler.post(() -> toastLong(t("ছবি বানানো যায়নি।", "Could not create image.")));
            }
        }).start();
    }
    String ellipsizePaint(Paint paint, String text, float maxWidth) {
        if (text == null) return "";
        if (paint.measureText(text) <= maxWidth) return text;
        int n = paint.breakText(text, true, maxWidth - paint.measureText("…"),
                null);
        return n > 0 ? text.substring(0, n) + "…" : "…";
    }
    void shareReportPdf() {
        confirmReportPrivacy(this::shareReportPdfNow);
    }
    void shareReportPdfNow() {
        new Thread(() -> {
            try {
                List<Db.Txn> txns = sortedTxns(db().listTxns(
                        monthStart(reportMonth), monthEnd(reportMonth)));
                Collections.reverse(txns);
                double income = db().sumBdt("income",
                        monthStart(reportMonth), monthEnd(reportMonth));
                double expense = db().sumBdt("expense",
                        monthStart(reportMonth), monthEnd(reportMonth));
                // Rows as columns (date | type | what | amount) drawn
                // at fixed x positions with measured truncation, so
                // Bangla text shapes correctly (monospace %-32s did
                // not) and amounts right-align.
                List<String[]> rows = new ArrayList<>();
                rows.add(new String[]{"My Expense - "
                        + t("মাসিক রিপোর্ট", "Monthly Report"), "", "", ""});
                rows.add(new String[]{monthLabel(reportMonth), "", "", ""});
                rows.add(new String[]{"", "", "", ""});
                rows.add(new String[]{t("আয়: ", "Income: ")
                        + num(income), "", "", ""});
                rows.add(new String[]{t("খরচ: ", "Expense: ")
                        + num(expense), "", "", ""});
                rows.add(new String[]{t("সঞ্চয়: ", "Savings: ")
                        + num(income - expense), "", "", ""});
                rows.add(new String[]{t("মোট ব্যালেন্স: ", "Total balance: ")
                        + num(totalBalanceBdt()), "", "", ""});
                rows.add(new String[]{"", "", "", ""});
                rows.add(new String[]{t("তারিখ", "Date"), t("ধরন", "Type"),
                        t("খাত / খাতা", "Category / Account"),
                        t("পরিমাণ (৳)", "Amount (BDT)")});
                for (Db.Txn tx : txns) {
                    String what = "transfer".equals(tx.type)
                            ? accountName(tx.accountId) + " -> " + accountName(tx.toAccountId)
                            : categoryName(tx.categoryId) + " (" + accountName(tx.accountId) + ")";
                    if (tx.note != null && !tx.note.isEmpty()) what += " - " + tx.note;
                    String amt = ("income".equals(tx.type) ? "+"
                            : "expense".equals(tx.type) ? "-" : "")
                            + String.format(Locale.US, "%,.2f", txnBdt(tx));
                    rows.add(new String[]{iso(tx.date),
                            tx.type == null ? "" : tx.type, what, amt});
                }
                List<String> lines = new ArrayList<>();
                PdfDocument doc = new PdfDocument();
                Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
                paint.setTextSize(11);
                paint.setTypeface(Typeface.DEFAULT);
                int pageW = 595, pageH = 842, margin = 40, lineH = 16;
                int perPage = (pageH - margin * 2) / lineH;
                int pageNum = 1;
                float[] colX = {margin, margin + 78, margin + 138};
                float amtRight = pageW - margin;
                for (int start = 0; start < rows.size() || start == 0; start += perPage) {
                    PdfDocument.PageInfo info = new PdfDocument.PageInfo
                            .Builder(pageW, pageH, pageNum++).create();
                    PdfDocument.Page page = doc.startPage(info);
                    Canvas c = page.getCanvas();
                    paint.setColor(Color.BLACK);
                    float y = margin + lineH;
                    for (int i = start; i < Math.min(rows.size(), start + perPage); i++) {
                        String[] r = rows.get(i);
                        if (i < 2) {
                            paint.setTextSize(16);
                            paint.setTypeface(Typeface.DEFAULT_BOLD);
                        } else {
                            paint.setTextSize(11);
                            paint.setTypeface(Typeface.DEFAULT);
                        }
                        if (r[1].isEmpty() && r[2].isEmpty() && r[3].isEmpty()) {
                            c.drawText(ellipsizePaint(paint, r[0],
                                    pageW - margin * 2), margin, y, paint);
                        } else {
                            paint.setTextAlign(Paint.Align.LEFT);
                            c.drawText(ellipsizePaint(paint, r[0], 74),
                                    colX[0], y, paint);
                            c.drawText(ellipsizePaint(paint, r[1], 56),
                                    colX[1], y, paint);
                            c.drawText(ellipsizePaint(paint, r[2],
                                    amtRight - colX[2] - 92), colX[2], y, paint);
                            paint.setTextAlign(Paint.Align.RIGHT);
                            c.drawText(r[3], amtRight, y, paint);
                            paint.setTextAlign(Paint.Align.LEFT);
                        }
                        y += lineH;
                    }
                    doc.finishPage(page);
                    if (rows.isEmpty()) break;
                }
                File f = reportFile("my-expense-" + reportMonth + ".pdf");
                FileOutputStream fos = new FileOutputStream(f);
                doc.writeTo(fos);
                fos.close();
                doc.close();
                handler.post(() -> shareFile(f,
                        t("My Expense রিপোর্ট ", "My Expense Report ") + reportMonth));
            } catch (Exception e) {
                handler.post(() -> toastLong(t("PDF বানানো যায়নি।", "Could not create PDF.")));
            }
        }).start();
    }

    String maskAmountsIfHidden(String text) {
        if (text == null || !balancesHidden()) return text == null ? "" : text;
        // Old notification bodies may contain amounts written when
        // privacy was off; mask ৳-amounts while balances are hidden.
        return text.replaceAll("৳[0-9০-৯][0-9০-৯,]*\\.?[0-9০-৯]*", "৳••••");
    }
    // ---------- NOTIFICATIONS ----------
    void screenNotifs(LinearLayout root) {
        List<Db.Notif> notifs = db().listNotifs();
        LinearLayout head = card(root);
        LinearLayout hh = row();
        hh.addView(tv(t("🔔 নোটিফিকেশন", "🔔 Notifications"), 16, true, TEXT), lpWeight());
        int unread = db().unreadNotifs();
        if (unread > 0) hh.addView(pill(bnNum(String.valueOf(unread))
                + t("টি নতুন", " new")));
        head.addView(hh);
        gap(head, 10);
        LinearLayout br = row();
        Button markAll = btn(t("✓ সব পড়া হয়েছে", "✓ Mark all read"), false);
        markAll.setTextSize(ts(12.5f));
        markAll.setOnClickListener(v -> { db().markNotifsRead(); render(); });
        br.addView(markAll, lpWeight());
        gapH(br, 7);
        Button delRead = btn(t("পড়াগুলো মুছুন", "Delete read"), false);
        delRead.setTextSize(ts(12.5f));
        delRead.setOnClickListener(v -> {
            java.util.List<Db.Notif> snapshot = new java.util.ArrayList<>();
            for (Db.Notif x : db().listNotifs()) if (x.read != 0) snapshot.add(x);
            int n = db().deleteReadNotifs();
            render();
            showUndo(bnNum(String.valueOf(n)) + t("টি মুছে ফেলা হয়েছে।", " deleted."),
                    () -> { boolean ok = true;
                        for (Db.Notif x : snapshot) ok &= db().restoreNotif(x);
                        return ok; });
        });
        br.addView(delRead, lpWeight());
        gapH(br, 7);
        Button delAll = btn(t("সব মুছুন", "Delete all"), false);
        delAll.setTextSize(ts(12.5f));
        delAll.setTextColor(RED);
        delAll.setOnClickListener(v -> confirmDialog(
                t("সব নোটিফিকেশন মুছবেন?", "Delete all notifications?"),
                t("সব নোটিফিকেশন মুছে যাবে।", "All notifications will be deleted."),
                () -> {
                    java.util.List<Db.Notif> snapshot = db().listNotifs();
                    db().deleteAllNotifs(); render();
                    showUndo(t("সব নোটিফিকেশন মুছে ফেলা হয়েছে।",
                            "All notifications deleted."),
                            () -> { boolean ok = true;
                        for (Db.Notif x : snapshot) ok &= db().restoreNotif(x);
                        return ok; });
                }));
        br.addView(delAll, lpWeight());
        head.addView(br, lpW());
        if (notifs.isEmpty()) {
            emptyState(root, "🔔", t("কোনো নোটিফিকেশন নেই", "No notifications"),
                    t("বিলের মেয়াদ, Budget সতর্কতা আর সাপ্তাহিক/মাসিক সারাংশ এখানে আসবে।",
                            "Bill dues, budget warnings and weekly/monthly summaries will appear here."),
                    null, null);
            return;
        }
        for (Db.Notif n : notifs) {
            LinearLayout c = card(root);
            LinearLayout line = row();
            LinearLayout mid = col();
            mid.addView(tv(n.title == null ? "" : n.title, 14, n.read == 0,
                    n.read == 0 ? TEXT : MUTED));
            if (n.body != null && !n.body.isEmpty())
                mid.addView(tv(maskAmountsIfHidden(n.body), 12.5f, false, MUTED));
            mid.addView(tv(dateShort(iso(n.date)), 11, false, MUTED));
            line.addView(mid, lpWeight());
            if (n.read == 0) {
                View dot = new View(this);
                dot.setBackground(roundBg(ACCENT, 0, 999));
                dot.setLayoutParams(lp(dp(10), dp(10)));
                line.addView(dot);
                gapH(line, 8);
            }
            Button del = btn("🗑️", false);
            del.setTextSize(ts(13));
            del.setOnClickListener(v -> {
                db().deleteNotif(n.id); render();
                showUndo(t("নোটিফিকেশন মুছে ফেলা হয়েছে।", "Notification deleted."),
                        () -> db().restoreNotif(n));
            });
            line.addView(del);
            c.addView(line, lpW());
            c.setOnClickListener(v -> {
                if (n.read == 0) { db().markNotifRead(n.id); render(); }
            });
        }
    }
    String iso(long millis) {
        return millis <= 0 ? "" : Db.fmtDay(millis);
    }

    // ---------- CURRENCIES (live BDT prices) ----------
    String rateTimeLabel(String symbol) {
        if (CurrencyRates.isManual(this, symbol))
            return t("হাতে বসানো দাম (Manual override)", "Manual override price");
        long at = CurrencyRates.lastUpdated(this, symbol);
        if (at <= 0) return t("দাম এখনো আনা হয়নি", "Price not fetched yet");
        long mins = (System.currentTimeMillis() - at) / 60000;
        String when = new SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH)
                .format(new Date(at));
        if (mins < 1) return t("দাম হালনাগাদ: এইমাত্র", "Updated just now");
        if (mins < 60) return t("দাম হালনাগাদ: ", "Updated ") + bnNum(String.valueOf(mins))
                + t(" মিনিট আগে", " min ago");
        return t("দাম হালনাগাদ: ", "Updated ") + when;
    }
    boolean ratesFetching = false;
    long lastRateAttempt = 0;
    void refreshRates(boolean announce) {
        if (ratesFetching) return;
        // Backoff: automatic refresh at most every 10 minutes, so a
        // failed (offline) fetch cannot loop render->fetch->render.
        if (!announce && System.currentTimeMillis() - lastRateAttempt < 600_000L)
            return;
        lastRateAttempt = System.currentTimeMillis();
        ratesFetching = true;
        if (announce) toast(t("💱 লাইভ দাম আনা হচ্ছে…", "💱 Fetching live prices…"));
        CurrencyRates.fetchAll(this, (ok, updated, error) -> {
            ratesFetching = false;
            if (announce) {
                if (ok) toast(t("✅ দাম হালনাগাদ হয়েছে (", "✅ Prices updated (")
                        + bnNum(String.valueOf(updated)) + t("টি)।", ")."));
                else toastLong(t("দাম আনা যায়নি — Internet দেখুন। আগের (cached) দামই ব্যবহার হবে।",
                        "Could not fetch prices — check internet. Cached prices will be used."));
            }
            if (unlocked && (screen.equals("currencies") || screen.equals("accounts")
                    || screen.equals("home") || screen.equals("add")
                    || screen.equals("home") || screen.equals("settings"))) render();
        });
    }
    void screenCurrencies(LinearLayout root) {
        LinearLayout head = card(root);
        head.addView(tv(t("💱 মুদ্রা ও লাইভ দাম (Currencies)", "💱 Currencies & Live Prices"),
                16, true, TEXT));
        gap(head, 4);
        head.addView(tv(t("Dollar, SOL, BTC, ETH, USDT — যে মুদ্রা দরকার নিজে যোগ করুন। টাকায় দাম নিজে নিজেই লাইভ আসবে, হাতে বসাতে হবে না। Internet শুধু দাম আর Update চেকের জন্য — আপনার হিসাব ফোনেই থাকে।",
                "Add the currencies you need — Dollar, SOL, BTC, ETH, USDT and more. BDT prices fetch live automatically. Internet is only for prices and update checks; your data stays on your phone."),
                12.5f, false, MUTED));
        gap(head, 10);
        LinearLayout br = row();
        Button refresh = btn(ratesFetching
                ? t("⏳ আনা হচ্ছে…", "⏳ Fetching…")
                : t("🔄 লাইভ দাম আনুন (Refresh)", "🔄 Refresh Live Prices"), true);
        refresh.setOnClickListener(v -> refreshRates(true));
        br.addView(refresh, lpWeight());
        gapH(br, 8);
        Button add = btn(t("➕ মুদ্রা যোগ করুন", "➕ Add Currency"), false);
        add.setOnClickListener(v -> currencyPickerDialog());
        br.addView(add, lpWeight());
        head.addView(br, lpW());
        toggleRow(head, "🔄", t("নিজে থেকে দাম হালনাগাদ", "Auto-refresh prices"),
                t("অ্যাপ খুললে পুরোনো দাম (৬ ঘণ্টার বেশি) নিজে থেকে হালনাগাদ হবে",
                        "On app open, prices older than 6 hours refresh automatically"),
                CurrencyRates.autoRefreshOn(this), () -> {
                    CurrencyRates.setAutoRefresh(this, !CurrencyRates.autoRefreshOn(this));
                    render();
                });

        LinearLayout tabRow = row();
        Button fiatTab = btn(t("💵 Currency (দেশের মুদ্রা)", "💵 Currency"), "fiat".equals(curTab));
        fiatTab.setOnClickListener(v -> { curTab = "fiat"; render(); });
        tabRow.addView(fiatTab, lpWeight());
        gapH(tabRow, 8);
        Button cryptoTab = btn(t("🪙 Digital Cryptocurrency", "🪙 Digital Cryptocurrency"),
                "crypto".equals(curTab));
        cryptoTab.setOnClickListener(v -> { curTab = "crypto"; render(); });
        tabRow.addView(cryptoTab, lpWeight());
        root.addView(tabRow, lpW());
        gap(root, 11);
        if ("crypto".equals(curTab)) {
            // USDT prominently first — present, or one tap to add.
            CurrencyRates.Cur usdt = CurrencyRates.find(this, "USDT");
            LinearLayout uc = card(root);
            uc.setBackground(cardBg(22));
            LinearLayout ul = row();
            ul.addView(goldCircle("₮", 52));
            gapH(ul, 12);
            LinearLayout um = col();
            LinearLayout ut = row();
            ut.addView(tv("USDT  •  Tether", 17, true, TEXT));
            gapH(ut, 8);
            TextView chip = tv(t("সবচেয়ে বেশি ব্যবহৃত", "Most used"), 10.5f, true, GOLD2);
            chip.setBackground(roundBg(iconBg(), GOLD, 999));
            pad(chip, 8, 3, 8, 3);
            ut.addView(chip);
            um.addView(ut, lpW());
            double ur = CurrencyRates.rateBdt(this, "USDT");
            um.addView(tv(usdt == null
                    ? t("এক চাপে যোগ করুন — live দাম নিজে আসবে",
                            "Add in one tap — live price fetches itself")
                    : ur > 0 ? "1 USDT = " + money(ur) + "  •  " + rateTimeLabel("USDT")
                    : rateTimeLabel("USDT"),
                    12, false, ur > 0 || usdt == null ? MUTED : AMBER));
            ul.addView(um, lpWeight());
            if (usdt == null) {
                Button addU = btn(t("➕ যোগ করুন", "➕ Add"), true);
                addU.setOnClickListener(v -> {
                    CurrencyRates.add(this, "USDT", "Tether", "crypto", "tether");
                    toast(t("✅ USDT যোগ হয়েছে — লাইভ দাম আনা হচ্ছে।",
                            "✅ USDT added — fetching live price."));
                    refreshRates(true);
                    render();
                });
                ul.addView(addU);
            } else {
                Button menuU = btn("⋯", false);
                final CurrencyRates.Cur usdtF = usdt;
                menuU.setOnClickListener(v -> currencyMenuDialog(usdtF));
                ul.addView(menuU);
            }
            uc.addView(ul, lpW());
        }
        LinearLayout c = card(root);
        c.addView(tv("crypto".equals(curTab)
                ? t("আমার Digital Cryptocurrency", "My Digital Cryptocurrency")
                : t("আমার Currency", "My Currencies"), 15, true, TEXT));
        boolean anyCur = false;
        for (CurrencyRates.Cur cur : CurrencyRates.list(this)) {
            if ("crypto".equals(curTab) != cur.isCrypto()) continue;
            if ("crypto".equals(curTab) && cur.symbol.equals("USDT")) {
                anyCur = true; continue;
            }
            anyCur = true;
            gap(c, 10);
            LinearLayout line = row();
            line.addView(goldCircle(cur.symbol.equals("BDT") ? "৳"
                    : cur.isCrypto() ? "🪙" : "💵", 44));
            gapH(line, 11);
            LinearLayout mid = col();
            mid.addView(tv(cur.symbol + "  •  " + cur.name, 14.5f, true, TEXT));
            double rate = CurrencyRates.rateBdt(this, cur.symbol);
            mid.addView(tv(cur.symbol.equals("BDT")
                    ? t("মূল মুদ্রা (Base currency)", "Base currency")
                    : rate > 0 ? "1 " + cur.symbol + " = " + money(rate)
                            + "  •  " + rateTimeLabel(cur.symbol)
                    : rateTimeLabel(cur.symbol), 11.5f, false,
                    rate > 0 || cur.symbol.equals("BDT") ? MUTED : AMBER));
            line.addView(mid, lpWeight());
            if (!cur.symbol.equals("BDT")) {
                Button menu = btn("⋯", false);
                menu.setOnClickListener(v -> currencyMenuDialog(cur));
                line.addView(menu);
            }
            c.addView(line, lpW());
        }
        if (!anyCur) {
            gap(c, 8);
            c.addView(tv(t("এই ভাগে এখনো কোনো মুদ্রা যোগ হয়নি — উপরের ➕ বাটনে যোগ করুন।",
                    "Nothing added in this section yet — use the ➕ button above."),
                    12.5f, false, MUTED));
        }
        gap(c, 12);
        LinearLayout addRow = row();
        Button addMore = btn("crypto".equals(curTab)
                ? t("➕ অন্য coin যোগ করুন", "➕ Add another coin")
                : t("➕ অন্য মুদ্রা যোগ করুন", "➕ Add another currency"), true);
        addMore.setOnClickListener(v -> currencyPickerDialog());
        addRow.addView(addMore, lpWeight());
        gapH(addRow, 8);
        Button custom = btn("crypto".equals(curTab)
                ? t("✏️ নিজের coin (Custom)", "✏️ Custom coin")
                : t("✏️ নিজে বানান (Custom)", "✏️ Custom"), false);
        custom.setOnClickListener(v -> customCurrencyDialog());
        addRow.addView(custom, lpWeight());
        c.addView(addRow, lpW());
        gap(c, 8);
        c.addView(tv(t("দাম অফলাইনে শেষ আনা (cached) দামই ব্যবহার হয়। কোনো মুদ্রার দাম ভুল মনে হলে ⋯ থেকে হাতে বসিয়ে (Manual override) রাখতে পারবেন।",
                "Offline, the last cached price is used. If a price looks wrong, set a manual override from ⋯."),
                11.5f, false, MUTED));
        // fetch on open if stale (respecting the auto-refresh toggle)
        if (CurrencyRates.autoRefreshOn(this)
                && CurrencyRates.isStale(this) && !ratesFetching)
            handler.postDelayed(() -> refreshRates(false), 400);
    }
    void currencyMenuDialog(CurrencyRates.Cur cur) {
        double rate = CurrencyRates.rateBdt(this, cur.symbol);
        String[] items = {
            t("✏️ হাতে দাম বসান (Manual override)", "✏️ Set manual price"),
            CurrencyRates.isManual(this, cur.symbol)
                    ? t("🔄 লাইভ দামে ফিরে যান", "🔄 Back to live price")
                    : t("🔄 এই মুদ্রার দাম আনুন", "🔄 Refresh this price"),
            t("🗑️ মুদ্রা সরিয়ে দিন", "🗑️ Remove currency"),
        };
        menuDialog("💱 " + cur.symbol + " — " + cur.name
                        + (rate > 0 ? " · 1 " + cur.symbol + " = " + money(rate) : ""),
                items, w -> {
                    if (w == 0) {
                        inputDialogChecked(t("1 " + cur.symbol + " = কত টাকা? (Manual)",
                                        "1 " + cur.symbol + " = BDT? (Manual)"),
                                rate > 0 ? trimNum(rate) : "", true, v -> {
                                    double r = parseD(v);
                                    if (r <= 0)
                                        return t("দাম ঠিকমতো বসান।", "Enter a valid price.");
                                    CurrencyRates.setManualRate(this, cur.symbol, r);
                                    toast(t("✅ হাতে বসানো দাম Save হয়েছে।",
                                            "✅ Manual price saved."));
                                    render();
                                    return null;
                                });
                    } else if (w == 1) {
                        CurrencyRates.clearManualRate(this, cur.symbol);
                        refreshRates(true);
                        render();
                    } else {
                        confirmDialog(t("মুদ্রা সরাবেন?", "Remove currency?"),
                                cur.symbol + t(" সরিয়ে দেওয়া হবে। আগের হিসাবগুলো যেমন আছে থাকবে।",
                                        " will be removed. Past entries stay as they are."),
                                () -> {
                                    CurrencyRates.remove(this, cur.symbol);
                                    render();
                                });
                    }
                });
    }
    /** Searchable picker over the built-in fiat + crypto catalogs, plus custom. */
    void currencyPickerDialog() {
        LinearLayout box = col(); pad(box, 18, 10, 18, 6);
        EditText searchEt = input(t("🔍 খুঁজুন — USD, SOL, Bitcoin…",
                "🔍 Search — USD, SOL, Bitcoin…"), "", false);
        box.addView(searchEt, lpW());
        gap(box, 8);
        ScrollView sv = new ScrollView(this);
        LinearLayout listBox = col();
        sv.addView(listBox);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.52f);
        box.addView(sv, new LinearLayout.LayoutParams(-1, maxH));
        AppDialog dlg = appDialog(t("➕ মুদ্রা যোগ করুন", "➕ Add Currency"), box,
                null, null,
                t("বাতিল", "Cancel"), null,
                t("✏️ নিজে বানান (Custom)", "✏️ Custom"),
                () -> customCurrencyDialog());
        Runnable rebuild = () -> {
            listBox.removeAllViews();
            String q = searchEt.getText().toString();
            List<CurrencyRates.Cur> all = CurrencyRates.searchCatalog(q);
            List<CurrencyRates.Cur> results = new java.util.ArrayList<>();
            for (CurrencyRates.Cur cc : all)
                if ("crypto".equals(curTab) == cc.isCrypto()) results.add(cc);
            if (results.isEmpty()) {
                listBox.addView(tv(t("কিছু পাওয়া যায়নি। নিচের \"নিজে বানান\" দিয়ে যোগ করুন।",
                        "Nothing found. Use Custom below to add it."), 12.5f, false, MUTED));
                return;
            }
            String lastType = "";
            for (CurrencyRates.Cur cur : results) {
                if (!cur.type.equals(lastType)) {
                    lastType = cur.type;
                    gap(listBox, 8);
                    listBox.addView(tv(cur.isCrypto()
                            ? t("🪙 Crypto মুদ্রা", "🪙 Cryptocurrencies")
                            : t("💵 দেশি মুদ্রা (Fiat)", "💵 Fiat currencies"),
                            13, true, ACCENT2));
                    gap(listBox, 4);
                }
                boolean added = CurrencyRates.find(this, cur.symbol) != null;
                LinearLayout line = row();
                LinearLayout.LayoutParams lp2 = lpW();
                lp2.topMargin = dp(4); lp2.bottomMargin = dp(4);
                line.setLayoutParams(lp2);
                line.setBackground(roundBg(added ? iconBg() : BG,
                        added ? ACCENT : BORDER, 12));
                pad(line, 11, 9, 11, 9);
                LinearLayout mid = col();
                mid.addView(tv(cur.symbol, 14, true, TEXT));
                mid.addView(tv(cur.name, 11.5f, false, MUTED));
                line.addView(mid, lpWeight());
                line.addView(tv(added ? t("যোগ আছে ✓", "Added ✓") : "➕",
                        12.5f, true, ACCENT2));
                if (!added) {
                    line.setOnClickListener(v -> {
                        if (!isGold() && !Gold.freeCurrency(cur.symbol)) {
                            requireGold("সব currency/crypto (সাধারণদের BDT, USD, EUR, GBP, INR, USDT, BTC, ETH)",
                                    "All currencies/crypto (free: BDT, USD, EUR, GBP, INR, USDT, BTC, ETH)");
                            return;
                        }
                        if (CurrencyRates.add(this, cur.symbol, cur.name,
                                cur.type, cur.cgId)) {
                            toast(t("✅ ", "✅ ") + cur.symbol
                                    + t(" যোগ হয়েছে — লাইভ দাম আনা হচ্ছে।",
                                            " added — fetching live price."));
                            dlg.dismiss();
                            refreshRates(true);
                            render();
                        }
                    });
                }
                listBox.addView(line);
            }
        };
        final Runnable[] rebuildPending = {null};
        searchEt.addTextChangedListener(simpleWatcher(s -> {
            if (rebuildPending[0] != null)
                handler.removeCallbacks(rebuildPending[0]);
            rebuildPending[0] = () -> rebuild.run();
            handler.postDelayed(rebuildPending[0], 180);
        }));
        rebuild.run();
    }
    void customCurrencyDialog() {
        if (!requireGold("নিজের বানানো currency/crypto", "Custom currencies/crypto")) return;
        LinearLayout box = col(); pad(box, 20, 10, 20, 0);
        fieldLabel(box, t("মুদ্রার Symbol (যেমন: SOL, USD)", "Symbol (e.g. SOL, USD)"));
        EditText symEt = input("SOL", "", false);
        box.addView(symEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("নাম (Name)", "Name"));
        EditText nameEt = input(t("যেমন: Solana, Dollar", "e.g. Solana, Dollar"), "", false);
        box.addView(nameEt, lpW());
        gap(box, 12);
        fieldLabel(box, t("ধরন (Type)", "Type"));
        final String[] typeSel = {"crypto"};
        LinearLayout typeRow = row();
        Button cryptoB = btn(t("🪙 Crypto", "🪙 Crypto"), true);
        Button fiatB = btn(t("💵 Fiat (দেশি মুদ্রা)", "💵 Fiat"), false);
        cryptoB.setOnClickListener(v -> {
            typeSel[0] = "crypto";
            cryptoB.setBackground(roundBg(ACCENT, ACCENT, 14)); cryptoB.setTextColor(ONACCENT);
            fiatB.setBackground(roundBg(CARD, BORDER, 14)); fiatB.setTextColor(TEXT);
        });
        fiatB.setOnClickListener(v -> {
            typeSel[0] = "fiat";
            fiatB.setBackground(roundBg(ACCENT, ACCENT, 14)); fiatB.setTextColor(ONACCENT);
            cryptoB.setBackground(roundBg(CARD, BORDER, 14)); cryptoB.setTextColor(TEXT);
        });
        typeRow.addView(cryptoB, lpWeight());
        gapH(typeRow, 8);
        typeRow.addView(fiatB, lpWeight());
        box.addView(typeRow, lpW());
        gap(box, 12);
        fieldLabel(box, t("CoinGecko ID (Crypto হলে, ইচ্ছা হলে)",
                "CoinGecko ID (for crypto, optional)"));
        EditText cgEt = input(t("যেমন: solana, bitcoin", "e.g. solana, bitcoin"), "", false);
        box.addView(cgEt, lpW());
        box.addView(tv(t("পরিচিত Crypto (BTC, ETH, SOL…) হলে ID নিজে থেকেই বসবে। অজানা হলে CoinGecko-র ID দিন, নাহলে দাম হাতে বসাতে হবে।",
                "Known cryptos (BTC, ETH, SOL…) get their ID automatically. For unknown ones, give the CoinGecko ID or set the price manually."),
                11, false, MUTED));
        java.util.function.Supplier<String> saveAction = () -> {
                    String sym = symEt.getText().toString().trim();
                    if (sym.isEmpty()) {
                        return t("Symbol লিখুন।", "Enter a symbol.");
                    }
                    if (!CurrencyRates.add(this, sym, nameEt.getText().toString(),
                            typeSel[0], cgEt.getText().toString())) {
                        return t("এই মুদ্রা আগেই যোগ আছে।", "This currency is already added.");
                    }
                    toast(t("✅ মুদ্রা যোগ হয়েছে — লাইভ দাম আনা হচ্ছে।",
                            "✅ Currency added — fetching live price."));
                    refreshRates(true);
                    render();
                    return null;
        };
        AppDialog dlg = appDialog(t("✏️ নিজের মুদ্রা বানান", "✏️ Custom Currency"),
                box,
                t("যোগ করুন", "Add"), null,
                t("বাতিল", "Cancel"), null, null, null);
        wireSaveButton(dlg, saveAction);
    }

    // ---------- PROFILE ----------
    View avatarView(int sizeDp) {
        String uri = sp().getString("user_photo_uri", "");
        if (uri != null && !uri.isEmpty()) {
            try {
                Bitmap bmp;
                if (uri.equals(avatarCacheUri) && avatarCacheBmp != null
                        && !avatarCacheBmp.isRecycled()) bmp = avatarCacheBmp;
                else {
                    bmp = decodeUriBitmap(Uri.parse(uri), 256);
                    avatarCacheUri = uri;
                    avatarCacheBmp = bmp;
                }
                if (bmp != null) {
                    ImageView iv = new ImageView(this);
                    iv.setImageBitmap(bmp);
                    iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                    iv.setLayoutParams(lp(dp(sizeDp), dp(sizeDp)));
                    iv.setClipToOutline(true);
                    iv.setOutlineProvider(new android.view.ViewOutlineProvider() {
                        @Override public void getOutline(View view, android.graphics.Outline o) {
                            o.setOval(0, 0, view.getWidth(), view.getHeight());
                        }
                    });
                    iv.setBackground(roundBg(CARD, ACCENT, 999));
                    return iv;
                }
            } catch (Exception ignored) {}
        }
        String name = Prefs.name(this);
        String label = name.isEmpty() ? "👤" : initials(name);
        TextView v = tv(label, sizeDp * (name.isEmpty() ? 0.44f : 0.36f), true, Color.WHITE);
        v.setGravity(Gravity.CENTER);
        v.setLayoutParams(lp(dp(sizeDp), dp(sizeDp)));
        v.setBackground(roundBg(Color.parseColor("#14532D"), ACCENT, 999));
        return v;
    }
    String initials(String name) {
        if (name == null || name.trim().isEmpty()) return "👤";
        String[] parts = name.trim().split("\\s+");
        String s = parts[0].substring(0, 1).toUpperCase(Locale.US);
        if (parts.length > 1)
            s += parts[parts.length - 1].substring(0, 1).toUpperCase(Locale.US);
        return s;
    }
    static final int REQ_PROFILE_PHOTO = 66;
    double monthSavings(String month) {
        Double cached = monthSavingsCache.get(month);
        if (cached != null) return cached;
        double v = db().sumBdt("income", monthStart(month), monthEnd(month))
                - db().sumBdt("expense", monthStart(month), monthEnd(month));
        monthSavingsCache.put(month, v);
        return v;
    }
    // ---------- PROFILE (mockup-style, own implementation) ----------
    TextView goldCircle(String icon, int sizeDp) {
        // v2.1: bright white-cream circle with thick gold border so every
        // section emoji is clearly legible on dark and light cards alike
        // (yellow/gold emoji blended into the old gold-gradient circle).
        TextView v = tv(icon, sizeDp * 0.52f, false, Color.parseColor("#3A2A00"));
        v.setGravity(Gravity.CENTER);
        v.setIncludeFontPadding(false);
        v.setSingleLine(true);
        v.setLayoutParams(lp(dp(sizeDp), dp(sizeDp)));
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.parseColor("#FFFFFF"),
                        Color.parseColor("#FFF8E1")});
        bg.setCornerRadius(dp(999));
        bg.setStroke(Math.max(dp(2f), dp(sizeDp * 0.05f)),
                Color.parseColor("#B8912A"));
        v.setBackground(bg); v.setElevation(dp(2));
        return v;
    }
    void goldProgress(LinearLayout parent, double frac) {
        FrameLayout track = new FrameLayout(this);
        LinearLayout.LayoutParams p = lpW(); p.height = dp(9);
        track.setLayoutParams(p);
        track.setBackground(roundBg(themeDark ? Color.parseColor("#123524")
                : Color.parseColor("#EFE3C2"), 0, 999));
        View fill = new View(this);
        fill.setBackground(goldBg(999));
        track.addView(fill, new FrameLayout.LayoutParams(0, -1));
        final double f = Math.max(0, Math.min(1, frac));
        track.post(() -> {
            ViewGroup.LayoutParams fp = fill.getLayoutParams();
            fp.width = f <= 0 ? 0 : Math.max(dp(9), (int) (track.getWidth() * f));
            fill.setLayoutParams(fp);
        });
        parent.addView(track);
    }
    LinearLayout savingsMiniCard(String icon, String label, String amount,
                                 String sub, int subColor, Runnable onClick) {
        LinearLayout c = col();
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setBackground(cardBg(18)); c.setElevation(dp(3));
        pad(c, 6, 12, 6, 12);
        LinearLayout.LayoutParams p = lpWeight();
        p.leftMargin = dp(3); p.rightMargin = dp(3);
        c.setLayoutParams(p);
        c.addView(goldCircle(icon, 46));
        gap(c, 8);
        TextView lb = tv(label, 11.5f, false, MUTED);
        lb.setGravity(Gravity.CENTER);
        c.addView(lb);
        gap(c, 3);
        TextView am = tv(amount, 15.5f, true, TEXT);
        am.setGravity(Gravity.CENTER);
        am.setSingleLine(true);
        am.setEllipsize(android.text.TextUtils.TruncateAt.END);
        am.setAutoSizeTextTypeUniformWithConfiguration(
                10, 16, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        c.addView(am);
        gap(c, 6);
        TextView sb = tv(sub, 10.5f, true, subColor);
        sb.setGravity(Gravity.CENTER);
        sb.setBackground(roundBg(iconBg(), 0, 999));
        pad(sb, 8, 3, 8, 3);
        c.addView(sb);
        if (onClick != null) c.setOnClickListener(v -> onClick.run());
        return c;
    }
    void profileMenuRow(LinearLayout parent, String icon, String title,
                        String sub, String value, Runnable onClick) {
        LinearLayout line = row();
        LinearLayout.LayoutParams p = lpW(); p.topMargin = dp(6); p.bottomMargin = dp(6);
        line.setLayoutParams(p);
        line.addView(goldCircle(icon, 42));
        gapH(line, 12);
        LinearLayout mid = col();
        mid.addView(tv(title, 15, true, TEXT));
        mid.addView(tv(sub, 11.5f, false, MUTED));
        line.addView(mid, lpWeight());
        if (value != null && !value.isEmpty()) {
            line.addView(tv(value, 12.5f, true, GOLD));
            gapH(line, 4);
        }
        line.addView(tv("›", 22, true, MUTED));
        line.setOnClickListener(v -> onClick.run());
        parent.addView(line);
    }

    // ---------- MEMBER CARD (v2.4, own original design) ----------
    boolean cardFlipped = false;
    int memberCardColor() {
        int c = sp().getInt("member_card_color", 0);
        return c != 0 ? c : Color.parseColor("#0B3D2E");
    }
    String memberSince() {
        try {
            long t = getPackageManager().getPackageInfo(getPackageName(), 0).firstInstallTime;
            return new SimpleDateFormat("MM/yy", Locale.US).format(new Date(t));
        } catch (Exception e) { return ""; }
    }
    String memberId() {
        String seed = Gold.username(this);
        if (seed.isEmpty()) seed = Prefs.name(this);
        int h = ((seed + "|myexpense").hashCode()) & 0x7fffffff;
        return String.format(Locale.US, "ME %04d %04d", h % 10000, (h / 10000) % 10000);
    }
    class MemberCardView extends View {
        MemberCardView() {
            super(MainActivity.this);
            setLayoutParams(new LinearLayout.LayoutParams(-1, dp(212)));
            setElevation(dp(6));
            setOnClickListener(v -> flipMemberCard(this));
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            drawMemberCard(c, getWidth(), getHeight(), cardFlipped);
            // gentle Gold/Verified shine keeps moving on the card
            if (animOn() && resumed && isGold() && isShown()) postInvalidateDelayed(140);
        }
    }
    void flipMemberCard(View card) {
        if (!animOn()) { cardFlipped = !cardFlipped; card.invalidate(); return; }
        card.setCameraDistance(dp(9000));
        card.animate().rotationY(90f).setDuration(180)
                .withEndAction(() -> {
                    cardFlipped = !cardFlipped;
                    card.invalidate();
                    card.setRotationY(-90f);
                    card.animate().rotationY(0f).setDuration(180).start();
                }).start();
    }
    int shade(int color, float f) {
        return Color.rgb(Math.min(255, (int) (Color.red(color) * f)),
                Math.min(255, (int) (Color.green(color) * f)),
                Math.min(255, (int) (Color.blue(color) * f)));
    }
    // Crisp vector Gold badge (v3.2, Facebook/Telegram-premium style):
    // clean gold pill, flat crown mark, one hairline rim, bold dark
    // lettering and a mini verified rosette — no sparkles or texture,
    // so it stays sharp at every size. phase 0..1 = light sweep.
    /** Shared 0..1 phase for the gentle badge shine/spin (v3.4).
     *  Frozen mid-shine when the Animation setting is off. */
    float badgePhase() {
        return animOn() ? (System.currentTimeMillis() % 4200L) / 4200f : 0.35f;
    }
    void drawGoldBadge(Canvas c, RectF r, String label) {
        drawGoldBadge(c, r, label, badgePhase());
    }
    void drawGoldBadge(Canvas c, RectF r, String label, float phase) {
        float u = r.height() / 30f;
        float rad = r.height() / 2f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // soft shadow
        p.setColor(Color.argb(70, 90, 55, 0));
        c.drawRoundRect(new RectF(r.left, r.top + 1.6f * u,
                r.right, r.bottom + 2.2f * u), rad, rad, p);
        // bright shiny gold fill (v3.3): luminous top band into rich
        // gold — stays bright on Dark, Mid and Light backgrounds.
        // v3.5: reset alpha after the translucent shadow. Paint alpha
        // multiplies shader colours, so leaving it at 70 made the gold
        // blend into dark backgrounds (fine on Light, dull/invisible
        // on Dark). The fill itself must be fully opaque.
        p.setAlpha(255);
        p.setShader(new android.graphics.LinearGradient(r.left, r.top, r.left, r.bottom,
                new int[]{Color.parseColor("#FFF6B7"), Color.parseColor("#FFE45C"),
                        Color.parseColor("#FFC400"), Color.parseColor("#FFD93D"),
                        Color.parseColor("#F59E0B")},
                new float[]{0f, 0.28f, 0.55f, 0.78f, 1f},
                android.graphics.Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, p);
        p.setShader(null);
        c.save();
        android.graphics.Path clip = new android.graphics.Path();
        clip.addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW);
        c.clipPath(clip);
        // gentle top highlight
        p.setShader(new android.graphics.LinearGradient(r.left, r.top, r.left, r.bottom,
                new int[]{Color.argb(150, 255, 255, 255), Color.argb(0, 255, 255, 255)},
                new float[]{0f, 0.5f}, android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(r, p);
        p.setShader(null);
        // travelling light sweep
        float sweepX = r.left - r.width() * 0.3f + phase * r.width() * 1.6f;
        p.setShader(new android.graphics.LinearGradient(
                sweepX - 10 * u, r.top, sweepX + 10 * u, r.bottom,
                new int[]{Color.argb(0, 255, 255, 255), Color.argb(120, 255, 255, 245),
                        Color.argb(0, 255, 255, 255)},
                new float[]{0f, 0.5f, 1f}, android.graphics.Shader.TileMode.CLAMP));
        android.graphics.Path sweep = new android.graphics.Path();
        sweep.moveTo(sweepX - 9 * u, r.bottom);
        sweep.lineTo(sweepX + 1 * u, r.top);
        sweep.lineTo(sweepX + 11 * u, r.top);
        sweep.lineTo(sweepX + 1 * u, r.bottom);
        sweep.close();
        c.drawPath(sweep, p);
        p.setShader(null);
        c.restore();
        // rim: bronze edge + inner hairline
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.3f * u);
        p.setColor(Color.parseColor(themeDark ? "#FFE89A" : "#8A5A00"));
        c.drawRoundRect(r, rad, rad, p);
        RectF in = new RectF(r.left + 1.7f * u, r.top + 1.7f * u,
                r.right - 1.7f * u, r.bottom - 1.7f * u);
        p.setStrokeWidth(0.8f * u);
        p.setColor(Color.argb(160, 255, 250, 220));
        c.drawRoundRect(in, in.height() / 2, in.height() / 2, p);
        p.setStyle(Paint.Style.FILL);
        // flat crown mark (deep bronze on gold, crisp silhouette)
        float cx = r.left + 17.5f * u, cy = r.centerY();
        p.setColor(Color.parseColor("#6E4203"));
        android.graphics.Path crown = new android.graphics.Path();
        crown.moveTo(cx - 9f * u, cy + 6.5f * u);
        crown.lineTo(cx - 10f * u, cy - 5f * u);
        crown.lineTo(cx - 4f * u, cy - 0.5f * u);
        crown.lineTo(cx, cy - 8f * u);
        crown.lineTo(cx + 4f * u, cy - 0.5f * u);
        crown.lineTo(cx + 10f * u, cy - 5f * u);
        crown.lineTo(cx + 9f * u, cy + 6.5f * u);
        crown.close();
        c.drawPath(crown, p);
        c.drawCircle(cx - 10f * u, cy - 7.2f * u, 2f * u, p);
        c.drawCircle(cx, cy - 10.2f * u, 2.4f * u, p);
        c.drawCircle(cx + 10f * u, cy - 7.2f * u, 2f * u, p);
        RectF band = new RectF(cx - 9f * u, cy + 7.6f * u,
                cx + 9f * u, cy + 10f * u);
        c.drawRoundRect(band, 1.2f * u, 1.2f * u, p);
        // three clean gem dots cut into the crown
        p.setColor(Color.parseColor("#FFDE7A"));
        c.drawCircle(cx, cy + 2.6f * u, 1.9f * u, p);
        c.drawCircle(cx - 5.6f * u, cy + 3.8f * u, 1.4f * u, p);
        c.drawCircle(cx + 5.6f * u, cy + 3.8f * u, 1.4f * u, p);
        // bold dark lettering, single crisp pass
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setTextSize(13.5f * u);
        p.setLetterSpacing(0.015f);
        p.setColor(Color.parseColor("#3A2200"));
        c.drawText(label, r.left + 33.5f * u, r.centerY() + 4.9f * u, p);
        p.setLetterSpacing(0f);
        // two tiny twinkling sparkles riding the light sweep
        for (int i = 0; i < 2; i++) {
            float ph = (phase + i * 0.5f) % 1f;
            float sx = r.left + r.width() * (0.18f + 0.64f * ph);
            float sy = r.top + r.height() * (i == 0 ? 0.24f : 0.76f);
            float tw = (float) Math.sin(ph * Math.PI);
            float sr = 3.4f * u * tw;
            if (sr > 0.4f) {
                p.setColor(Color.argb((int) (200 * tw), 255, 255, 240));
                android.graphics.Path star = new android.graphics.Path();
                star.moveTo(sx, sy - sr);
                star.quadTo(sx, sy, sx + sr, sy);
                star.quadTo(sx, sy, sx, sy + sr);
                star.quadTo(sx, sy, sx - sr, sy);
                star.quadTo(sx, sy, sx, sy - sr);
                star.close();
                c.drawPath(star, p);
            }
        }
        // mini verified rosette at the right end (spins with the shine)
        drawVerifiedSeal(c, r.right - 10.5f * u, r.centerY(), 6.4f * u, "gold", phase);
    }
    // Elegant platinum Member badge for normal users — same clean
    // vector layout as Gold, without the premium gold extras.
    void drawMemberBadge(Canvas c, RectF r, String label) {
        float u = r.height() / 30f;
        float rad = r.height() / 2f;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.argb(70, 0, 0, 0));
        c.drawRoundRect(new RectF(r.left, r.top + 1.6f * u, r.right,
                r.bottom + 2.2f * u), rad, rad, p);
        p.setAlpha(255); // opaque fill; shadow alpha must not tint it
        p.setShader(new android.graphics.LinearGradient(r.left, r.top, r.right, r.bottom,
                new int[]{Color.parseColor("#F8FAFC"), Color.parseColor("#E2E8F0"),
                        Color.parseColor("#CBD5E1")},
                new float[]{0f, 0.5f, 1f}, android.graphics.Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, p);
        p.setShader(null);
        c.save();
        android.graphics.Path clip = new android.graphics.Path();
        clip.addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW);
        c.clipPath(clip);
        p.setShader(new android.graphics.LinearGradient(r.left, r.top, r.left, r.bottom,
                new int[]{Color.argb(110, 255, 255, 255), Color.argb(0, 255, 255, 255)},
                new float[]{0f, 0.55f}, android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(r, p);
        p.setShader(null);
        c.restore();
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.3f * u);
        p.setColor(Color.parseColor(themeDark ? "#6EE7B7" : "#065F46"));
        c.drawRoundRect(r, rad, rad, p);
        RectF in = new RectF(r.left + 1.7f * u, r.top + 1.7f * u,
                r.right - 1.7f * u, r.bottom - 1.7f * u);
        p.setStrokeWidth(0.8f * u);
        p.setColor(Color.argb(170, 255, 255, 255));
        c.drawRoundRect(in, in.height() / 2, in.height() / 2, p);
        p.setStyle(Paint.Style.FILL);
        // flat emerald medallion with a white star
        float cx = r.left + 17.5f * u, cy = r.centerY();
        p.setShader(new android.graphics.LinearGradient(cx, cy - 10 * u, cx, cy + 10 * u,
                new int[]{Color.parseColor("#10B981"), Color.parseColor("#047857")},
                null, android.graphics.Shader.TileMode.CLAMP));
        c.drawCircle(cx, cy, 9.5f * u, p);
        p.setShader(null);
        p.setColor(Color.WHITE);
        android.graphics.Path star = new android.graphics.Path();
        for (int i = 0; i < 10; i++) {
            double ang = Math.PI * i / 5 - Math.PI / 2;
            float rr = (i % 2 == 0 ? 6.2f : 2.7f) * u;
            float x = cx + (float) Math.cos(ang) * rr;
            float y = cy + (float) Math.sin(ang) * rr;
            if (i == 0) star.moveTo(x, y); else star.lineTo(x, y);
        }
        star.close();
        c.drawPath(star, p);
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setTextSize(13.5f * u);
        p.setLetterSpacing(0.015f);
        p.setColor(Color.parseColor("#06392B"));
        c.drawText(label, r.left + 33.5f * u, r.centerY() + 4.9f * u, p);
        p.setLetterSpacing(0f);
    }
    class MemberBadgeView extends View {
        final String label;
        final int heightDp;
        MemberBadgeView(String label, int heightDp) {
            super(MainActivity.this);
            this.label = label;
            this.heightDp = heightDp;
            setContentDescription(label);
        }
        @Override protected void onMeasure(int wSpec, int hSpec) {
            int h = dp(heightDp);
            int w = Math.round(goldBadgeWidth(label, h));
            int wMode = MeasureSpec.getMode(wSpec);
            int wSize = MeasureSpec.getSize(wSpec);
            if (wMode != MeasureSpec.UNSPECIFIED && wSize > 0 && w > wSize) {
                h = Math.max(dp(22), Math.round(h * (wSize / (float) w)));
                w = wSize;
            }
            setMeasuredDimension(w, h);
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            drawMemberBadge(c, new RectF(1, 1, getWidth() - 1, getHeight() - 3), label);
        }
    }
    float goldBadgeWidth(String label, float heightPx) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        float u = heightPx / 30f;
        p.setTextSize(13.5f * u);
        p.setLetterSpacing(0.01f);
        return 33.5f * u + p.measureText(label) + 20 * u;
    }
    class GoldBadgeView extends View {
        final String label;
        final int heightDp;
        GoldBadgeView(String label) { this(label, 40); }
        GoldBadgeView(String label, int heightDp) {
            super(MainActivity.this);
            this.label = label;
            this.heightDp = heightDp;
            setContentDescription(label + " — "
                    + t("সুবিধা দেখতে চাপ দিন", "tap to see benefits"));
            setClickable(true);
            setOnClickListener(v -> goldBenefitsDialog());
        }
        @Override protected void onMeasure(int wSpec, int hSpec) {
            int h = dp(heightDp);
            int w = Math.round(goldBadgeWidth(label, h));
            int wMode = MeasureSpec.getMode(wSpec);
            int wSize = MeasureSpec.getSize(wSpec);
            if (wMode != MeasureSpec.UNSPECIFIED && wSize > 0 && w > wSize) {
                // Never overflow the parent: shrink the whole pill
                // proportionally instead of clipping its right edge.
                h = Math.max(dp(22), Math.round(h * (wSize / (float) w)));
                w = wSize;
            }
            int hMode = MeasureSpec.getMode(hSpec);
            int hSize = MeasureSpec.getSize(hSpec);
            if (hMode != MeasureSpec.UNSPECIFIED && hSize > 0 && h > hSize) {
                w = Math.round(w * (hSize / (float) h));
                h = hSize;
            }
            setMeasuredDimension(w, h);
        }
        @Override protected void onDraw(Canvas c) {
            super.onDraw(c);
            float phase = badgePhase();
            drawGoldBadge(c, new RectF(1, 1, getWidth() - 1, getHeight() - 3),
                    label, phase);
            if (animOn() && resumed && isShown()) postInvalidateDelayed(140);
        }
    }
    // Crisp vector verified seal (v3.2, Facebook/Telegram style):
    // smooth 12-bump rosette in the chosen colour with a clean bold
    // tick — flat, sharp at small sizes, no gloss or rim clutter.
    void drawVerifiedSeal(Canvas c, float cx, float cy, float r) {
        drawVerifiedSeal(c, cx, cy, r, verifiedColorKey());
    }
    void drawVerifiedSeal(Canvas c, float cx, float cy, float r, String colorKey) {
        drawVerifiedSeal(c, cx, cy, r, colorKey, badgePhase());
    }
    void drawVerifiedSeal(Canvas c, float cx, float cy, float r,
            String colorKey, float phase) {
        String[] pal = verifiedPalette(colorKey);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        // smooth rosette: radius modulated by cos(12θ), densely sampled
        android.graphics.Path seal = new android.graphics.Path();
        int steps = 180;
        // gentle spin: the rosette bumps rotate one full bump period
        // per cycle, so the loop is seamless; the tick stays upright
        double spin = phase * 2 * Math.PI / 12;
        for (int i = 0; i <= steps; i++) {
            double ang = 2 * Math.PI * i / steps - Math.PI / 2;
            float rad = r * (0.925f + 0.075f
                    * (float) Math.cos(12 * (ang + Math.PI / 2 - spin)));
            float x = cx + (float) Math.cos(ang) * rad;
            float y = cy + (float) Math.sin(ang) * rad;
            if (i == 0) seal.moveTo(x, y); else seal.lineTo(x, y);
        }
        seal.close();
        // coloured glow + soft shadow so it pops on every theme
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(r * 0.22f);
        int glow = Color.parseColor(pal[4]);
        p.setColor(Color.argb(70, Color.red(glow), Color.green(glow),
                Color.blue(glow)));
        c.drawPath(seal, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.argb(55, 0, 0, 0));
        c.save(); c.translate(0, r * 0.06f); c.drawPath(seal, p); c.restore();
        // bright shiny fill: light top-left, vivid colour dominates,
        // deeper shade only at the very bottom-right corner.
        // Reset alpha after glow/shadow so the seal stays vivid on Dark.
        p.setAlpha(255);
        p.setShader(new android.graphics.LinearGradient(cx - r, cy - r, cx + r, cy + r,
                new int[]{Color.parseColor(pal[3]), Color.parseColor(pal[4]),
                        Color.parseColor(pal[4]), Color.parseColor(pal[5])},
                new float[]{0f, 0.4f, 0.82f, 1f},
                android.graphics.Shader.TileMode.CLAMP));
        c.drawPath(seal, p);
        p.setShader(null);
        // glossy highlight slowly orbiting inside the seal (shine)
        double ga = phase * 2 * Math.PI - Math.PI * 0.75;
        float gx = cx + (float) Math.cos(ga) * r * 0.38f;
        float gy = cy + (float) Math.sin(ga) * r * 0.38f;
        c.save();
        c.clipPath(seal);
        p.setShader(new android.graphics.RadialGradient(gx, gy, r * 0.95f,
                new int[]{Color.argb(150, 255, 255, 255),
                        Color.argb(0, 255, 255, 255)},
                null, android.graphics.Shader.TileMode.CLAMP));
        c.drawCircle(gx, gy, r * 0.95f, p);
        p.setShader(null);
        c.restore();
        // tiny sparkle travelling around the rim
        double sa = phase * 2 * Math.PI + Math.PI * 0.3;
        float sx = cx + (float) Math.cos(sa) * r * 0.92f;
        float sy = cy + (float) Math.sin(sa) * r * 0.92f;
        float sr = r * 0.20f
                * (0.55f + 0.45f * (float) Math.sin(phase * 4 * Math.PI));
        p.setColor(Color.argb(215, 255, 255, 245));
        android.graphics.Path spark = new android.graphics.Path();
        spark.moveTo(sx, sy - sr);
        spark.quadTo(sx, sy, sx + sr, sy);
        spark.quadTo(sx, sy, sx, sy + sr);
        spark.quadTo(sx, sy, sx - sr, sy);
        spark.quadTo(sx, sy, sx, sy - sr);
        spark.close();
        c.drawPath(spark, p);
        // white hairline edge: crisp on Dark, Mid and Light alike
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(0.8f, r * 0.05f));
        p.setColor(Color.argb(210, 255, 255, 255));
        c.drawPath(seal, p);
        // bold tick, exact vector geometry
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeWidth(r * 0.27f);
        p.setColor(Color.parseColor(pal[6]));
        android.graphics.Path tick = new android.graphics.Path();
        tick.moveTo(cx - r * 0.43f, cy + r * 0.02f);
        tick.lineTo(cx - r * 0.14f, cy + r * 0.33f);
        tick.lineTo(cx + r * 0.47f, cy - r * 0.35f);
        c.drawPath(tick, p);
        p.setStyle(Paint.Style.FILL);
    }
    class VerifiedDrawable extends Drawable {
        @Override public void draw(Canvas c) {
            Rect b = getBounds();
            drawVerifiedSeal(c, b.centerX(), b.centerY(),
                    Math.min(b.width(), b.height()) / 2f - 1f);
        }
        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }
    float profileNameTextSize(String name, float base) {
        int n = name == null ? 0 : name.trim().length();
        if (n <= 16) return base;
        if (n <= 22) return base - 2;
        if (n <= 30) return base - 5;
        if (n <= 42) return base - 8;
        return Math.max(15f, base - 10);
    }
    /** Full name, never ellipsised: it wraps inside its own width and
     *  the verified seal rides inline right after the last word. */
    void setNameWithVerified(TextView v, String name, boolean gold, int sealDp) {
        v.setSingleLine(false);
        v.setEllipsize(null);
        v.setMaxLines(4);
        if (!gold) {
            v.setText(name);
            v.setContentDescription(name);
            return;
        }
        SpannableString ss = new SpannableString(name + " \uFFFC");
        VerifiedDrawable seal = new VerifiedDrawable();
        int sz = dp(sealDp);
        seal.setBounds(0, 0, sz, sz);
        ss.setSpan(new ImageSpan(seal, ImageSpan.ALIGN_BASELINE),
                name.length() + 1, name.length() + 2,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        v.setText(ss);
        v.setContentDescription(name + " — Verified Gold Member — "
                + t("সুবিধা দেখতে চাপ দিন", "tap to see benefits"));
        v.setClickable(true);
        v.setOnClickListener(x -> goldBenefitsDialog());
        // keep the seal's shine/spin moving while the name is on
        // screen; stops by itself when detached or Animation is off
        if (v.getTag() == null) {
            v.setTag("seal-anim");
            Runnable tick = new Runnable() {
                @Override public void run() {
                    if (!v.isAttachedToWindow()) { v.setTag(null); return; }
                    if (animOn() && v.isShown()) v.invalidate();
                    v.postDelayed(this, 60);
                }
            };
            v.postDelayed(tick, 60);
        }
    }
    void drawMemberCard(Canvas c, float w, float h, boolean back) {
        float u = w / 360f; // design units
        int base = memberCardColor();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        RectF r = new RectF(2 * u, 2 * u, w - 2 * u, h - 2 * u);
        p.setShader(new android.graphics.LinearGradient(0, 0, w, h,
                new int[]{shade(base, 1.35f), base, shade(base, 0.55f)},
                null, android.graphics.Shader.TileMode.CLAMP));
        c.drawRoundRect(r, 20 * u, 20 * u, p);
        p.setShader(null);
        // decorative arcs
        p.setStyle(Paint.Style.STROKE);
        p.setColor(Color.argb(70, 212, 175, 55));
        for (int i = 0; i < 3; i++) {
            p.setStrokeWidth(1.4f * u);
            c.drawCircle(w * 0.92f, h * 0.1f, (46 + i * 26) * u, p);
            c.drawCircle(w * 0.05f, h * 1.02f, (40 + i * 24) * u, p);
        }
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.8f * u);
        p.setColor(Color.parseColor("#D4AF37"));
        c.drawRoundRect(r, 20 * u, 20 * u, p);
        p.setStyle(Paint.Style.FILL);
        float pad = 20 * u;
        // logo plaque
        try {
            Bitmap logo = BitmapFactory.decodeResource(getResources(),
                    R.drawable.ic_logo_plaque);
            if (logo != null) {
                p.setColor(Color.WHITE);
                RectF lr = new RectF(pad, pad, pad + 46 * u, pad + 46 * u);
                c.drawRoundRect(lr, 12 * u, 12 * u, p);
                c.save();
                android.graphics.Path clip = new android.graphics.Path();
                clip.addRoundRect(lr, 12 * u, 12 * u, android.graphics.Path.Direction.CW);
                c.clipPath(clip);
                c.drawBitmap(logo, null, lr, p);
                c.restore();
            }
        } catch (Exception ignored) {}
        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setTextSize(19 * u);
        c.drawText("MY EXPENSE", pad + 56 * u, pad + 21 * u, p);
        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setTextSize(9.5f * u); p.setColor(Color.parseColor("#F0D98C"));
        c.drawText(t("হিসাব সহজে, খরচ বুঝে", "TRACK EASILY · SPEND WISELY"),
                pad + 56 * u, pad + 37 * u, p);
        // shiny gold badge pill top-right — small (v3.3) and it must
        // NEVER overlap the MY EXPENSE title or the subtitle under it:
        // measure both lines in their real typefaces, then shrink the
        // badge to exactly the space left beside them.
        String badge = isGold() ? "Gold Member" : t("সদস্য", "Member");
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setTextSize(19 * u);
        float titleEnd = pad + 56 * u + p.measureText("MY EXPENSE");
        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setTextSize(9.5f * u);
        float subEnd = pad + 56 * u + p.measureText(
                t("হিসাব সহজে, খরচ বুঝে", "TRACK EASILY · SPEND WISELY"));
        float avail = w - pad - Math.max(titleEnd, subEnd) - 10 * u;
        float bh = 28 * u;
        float bw = goldBadgeWidth(badge, bh);
        if (bw > avail && avail > 40 * u) {
            bh = bh * avail / bw;
            bw = goldBadgeWidth(badge, bh);
        }
        RectF br = new RectF(w - pad - bw, pad + 1 * u, w - pad, pad + 1 * u + bh);
        if (isGold()) drawGoldBadge(c, br, badge);
        else drawMemberBadge(c, br, badge);
        p.setStyle(Paint.Style.FILL);
        p.setTextAlign(Paint.Align.LEFT);
        if (!back) drawCardFront(c, w, h, u, pad, p);
        else drawCardBack(c, w, h, u, pad, p);
    }
    void drawCardFront(Canvas c, float w, float h, float u, float pad, Paint p) {
        // chip
        p.setColor(Color.parseColor("#E8C96A"));
        RectF chip = new RectF(pad, h * 0.40f, pad + 38 * u, h * 0.40f + 28 * u);
        c.drawRoundRect(chip, 6 * u, 6 * u, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(1.2f * u);
        p.setColor(Color.parseColor("#8A6D1F"));
        c.drawRoundRect(chip, 6 * u, 6 * u, p);
        c.drawLine(chip.left, chip.centerY(), chip.right, chip.centerY(), p);
        c.drawLine(chip.centerX(), chip.top, chip.centerX(), chip.bottom, p);
        p.setStyle(Paint.Style.FILL);
        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        p.setTextSize(19 * u);
        c.drawText(memberId(), pad + 50 * u, h * 0.40f + 21 * u, p);
        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setTextSize(8.5f * u); p.setColor(Color.argb(200, 255, 255, 255));
        c.drawText("MEMBER ID", pad + 50 * u, h * 0.40f + 36 * u, p);
        // photo circle right
        float cx = w - pad - 31 * u, cy = h * 0.50f, cr = 31 * u;
        Bitmap photo = null;
        String uri = sp().getString("user_photo_uri", "");
        if (uri != null && !uri.isEmpty()) {
            try { photo = decodeUriBitmap(Uri.parse(uri), 256); }
            catch (Exception ignored) {}
        }
        p.setColor(Color.parseColor("#FFF8E1"));
        c.drawCircle(cx, cy, cr, p);
        if (photo != null) {
            c.save();
            android.graphics.Path clip = new android.graphics.Path();
            clip.addCircle(cx, cy, cr - 2 * u, android.graphics.Path.Direction.CW);
            c.clipPath(clip);
            c.drawBitmap(photo, null,
                    new RectF(cx - cr, cy - cr, cx + cr, cy + cr), p);
            c.restore();
        } else {
            p.setColor(shade(memberCardColor(), 0.8f));
            p.setTextAlign(Paint.Align.CENTER);
            p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
            p.setTextSize(24 * u);
            String nm = Prefs.name(this);
            c.drawText(nm.isEmpty() ? "👤" : initials(nm), cx, cy + 8 * u, p);
            p.setTextAlign(Paint.Align.LEFT);
        }
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2 * u);
        p.setColor(Color.parseColor("#D4AF37"));
        c.drawCircle(cx, cy, cr, p);
        p.setStyle(Paint.Style.FILL);
        // Bottom grid (v2.9): the member name gets the full left
        // width, auto-shrinks, then wraps — it is NEVER ellipsised.
        // Balance keeps its own reserved column on the right, and
        // the verified seal is drawn right after the last name line.
        String name = Prefs.isNameSet(this) ? Prefs.name(this)
                : t("নাম বসান", "Your name");
        String balance = money(totalBalanceBdt());
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setTextSize(16 * u);
        float balanceW = Math.max(58 * u, p.measureText(balance) + 10 * u);
        float sealReserve = isGold() ? 22 * u : 0;
        float nameAvail = Math.max(90 * u,
                w - pad * 2 - balanceW - sealReserve - 8 * u);
        float nameSize = 19 * u;
        p.setTextSize(nameSize);
        while (nameSize > 14.5f * u && p.measureText(name) > nameAvail) {
            nameSize -= 0.5f * u;
            p.setTextSize(nameSize);
        }
        java.util.List<String> nameLines =
                wrapCanvasText(p, name, nameAvail);
        if (nameLines.size() > 2) {
            nameSize = 13.5f * u;
            p.setTextSize(nameSize);
            nameLines = wrapCanvasText(p, name, nameAvail);
        }
        float lineH = nameSize * 1.18f;
        float metaY = h - 17 * u;
        float firstBaseline = metaY - 19 * u
                - (nameLines.size() - 1) * lineH;
        float labelY = firstBaseline - nameSize - 7 * u;
        // labels
        p.setTextAlign(Paint.Align.LEFT);
        p.setTextSize(8.5f * u);
        p.setColor(Color.argb(200, 255, 255, 255));
        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        c.drawText(t("সদস্যের নাম", "MEMBER NAME"), pad, labelY, p);
        p.setTextAlign(Paint.Align.RIGHT);
        c.drawText("BALANCE", w - pad, labelY, p);
        p.setTextAlign(Paint.Align.LEFT);
        // full name lines + verified seal after the last line
        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setTextSize(nameSize);
        float ny = firstBaseline;
        for (String ln : nameLines) {
            c.drawText(ln, pad, ny, p);
            ny += lineH;
        }
        if (isGold() && !nameLines.isEmpty()) {
            String last = nameLines.get(nameLines.size() - 1);
            float sealCx = pad + p.measureText(last) + 12 * u;
            float sealCy = firstBaseline + (nameLines.size() - 1) * lineH
                    - nameSize * 0.34f;
            drawVerifiedSeal(c, sealCx, sealCy, 8.5f * u);
        }
        // balance, right column, aligned with the first name line
        p.setTextAlign(Paint.Align.RIGHT);
        p.setTextSize(16 * u);
        p.setColor(Color.parseColor("#F0D98C"));
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        c.drawText(balance, w - pad, firstBaseline, p);
        p.setTextAlign(Paint.Align.LEFT);
        // meta line: member since + username + email
        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setTextSize(10 * u);
        p.setColor(Color.parseColor("#F0D98C"));
        String un = Gold.username(this);
        String email = sp().getString("profile_email", "");
        StringBuilder meta = new StringBuilder();
        meta.append(t("সদস্য হয়েছেন ", "MEMBER SINCE "))
                .append(memberSince());
        if (!un.isEmpty()) meta.append("  ·  @").append(un);
        if (!email.isEmpty()) meta.append("  ·  ").append(email);
        c.drawText(ellipsize(p, meta.toString(), w - pad * 2), pad, metaY, p);
    }
    /** Word-wrap for canvas text; a single over-long word is broken
     *  by characters so nothing is ever cut off with an ellipsis. */
    java.util.List<String> wrapCanvasText(Paint p, String text, float maxW) {
        java.util.List<String> lines = new ArrayList<>();
        String[] words = (text == null ? "" : text.trim()).split("\\s+");
        String cur = "";
        for (String word : words) {
            if (word.isEmpty()) continue;
            while (p.measureText(word) > maxW && word.length() > 1) {
                int cut = word.length() - 1;
                while (cut > 1 && p.measureText(word.substring(0, cut)) > maxW)
                    cut--;
                if (!cur.isEmpty()) { lines.add(cur); cur = ""; }
                lines.add(word.substring(0, cut));
                word = word.substring(cut);
            }
            String trial = cur.isEmpty() ? word : cur + " " + word;
            if (p.measureText(trial) <= maxW || cur.isEmpty()) cur = trial;
            else { lines.add(cur); cur = word; }
        }
        if (!cur.isEmpty() || lines.isEmpty()) lines.add(cur);
        return lines;
    }
    void drawCardBack(Canvas c, float w, float h, float u, float pad, Paint p) {
        float y = h * 0.36f;
        p.setColor(Color.WHITE);
        p.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        p.setTextSize(13 * u);
        c.drawText(t("এই কার্ডে যা আছে", "WHAT THIS CARD CARRIES"), pad, y, p);
        String[] feats = {
            t("👛 সব খাতার Balance এক জায়গায়", "👛 Every account balance in one place"),
            t("📊 সপ্তাহ · মাস · বছর Analysis", "📊 Week · month · year analysis"),
            isGold() ? t("👑 Gold Member — সব premium feature চালু",
                         "👑 Gold Member — all premium features on")
                     : t("👑 Gold Member হলে সব premium feature",
                         "👑 Gold Member unlocks all premium features"),
            t("🔒 হিসাব শুধু আপনার ফোনেই থাকে", "🔒 Your data stays only on your phone"),
        };
        p.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        p.setTextSize(11 * u); p.setColor(Color.argb(235, 255, 255, 255));
        for (String f : feats) { y += 21 * u; c.drawText(f, pad, y, p); }
        // decorative pattern (not a scannable code)
        float size = 74 * u, x0 = w - pad - size, y0 = h * 0.38f;
        p.setColor(Color.WHITE);
        c.drawRoundRect(new RectF(x0 - 6 * u, y0 - 6 * u, x0 + size + 6 * u,
                y0 + size + 6 * u), 8 * u, 8 * u, p);
        int seed = Math.abs((Gold.username(this) + Prefs.name(this)).hashCode());
        java.util.Random rnd = new java.util.Random(seed);
        int n = 12; float cell = size / n;
        p.setColor(Color.parseColor("#123524"));
        for (int i = 0; i < n; i++) for (int j = 0; j < n; j++) {
            boolean corner = (i < 3 && j < 3) || (i >= n - 3 && j < 3)
                    || (i < 3 && j >= n - 3);
            if (corner ? (i % 2 == 0 || j % 2 == 0) : rnd.nextBoolean())
                c.drawRect(x0 + i * cell, y0 + j * cell,
                        x0 + (i + 1) * cell, y0 + (j + 1) * cell, p);
        }
        p.setTextAlign(Paint.Align.CENTER);
        p.setTextSize(9.5f * u); p.setColor(Color.parseColor("#F0D98C"));
        String un = Gold.username(this);
        c.drawText(un.isEmpty() ? memberId() : "@" + un,
                x0 + size / 2, y0 + size + 20 * u, p);
        p.setTextAlign(Paint.Align.LEFT);
        p.setTextSize(10 * u); p.setColor(Color.argb(220, 255, 255, 255));
        c.drawText(t("তৈরি করেছেন: Md. Mashrafe Fardoush",
                     "Designed & developed by Md. Mashrafe Fardoush"),
                pad, h - pad, p);
        p.setTextAlign(Paint.Align.RIGHT);
        c.drawText("v" + appVersion(), w - pad, h - pad, p);
        p.setTextAlign(Paint.Align.LEFT);
    }
    String ellipsize(Paint p, String s, float maxW) {
        if (p.measureText(s) <= maxW) return s;
        while (s.length() > 1 && p.measureText(s + "…") > maxW)
            s = s.substring(0, s.length() - 1);
        return s + "…";
    }
    Bitmap memberCardBitmap() {
        Bitmap b = Bitmap.createBitmap(1200, 706, Bitmap.Config.ARGB_8888);
        drawMemberCard(new Canvas(b), 1200, 706, cardFlipped);
        return b;
    }
    void downloadMemberCard() {
        try {
            Bitmap b = memberCardBitmap();
            String name = "MyExpense-Card-" + System.currentTimeMillis() + ".png";
            if (Build.VERSION.SDK_INT >= 29) {
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name);
                cv.put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png");
                cv.put(android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                        "Pictures/MyExpense");
                Uri uri = getContentResolver().insert(
                        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new Exception("no uri");
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    b.compress(Bitmap.CompressFormat.PNG, 100, os);
                }
                toast(t("✅ কার্ড Gallery-তে save হয়েছে (Pictures/MyExpense)।",
                        "✅ Card saved to Gallery (Pictures/MyExpense)."));
            } else {
                File dir = new File(getExternalFilesDir(
                        android.os.Environment.DIRECTORY_PICTURES), "MyExpense");
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, name);
                try (FileOutputStream os = new FileOutputStream(f)) {
                    b.compress(Bitmap.CompressFormat.PNG, 100, os);
                }
                toast(t("✅ কার্ড save হয়েছে: ", "✅ Card saved: ") + f.getPath());
            }
        } catch (Exception e) {
            toast(t("কার্ড save করা যায়নি।", "Could not save the card."));
        }
    }
    void shareMemberCard() {
        try {
            File f = new File(getCacheDir(), "MyExpense-Card.png");
            try (FileOutputStream os = new FileOutputStream(f)) {
                memberCardBitmap().compress(Bitmap.CompressFormat.PNG, 100, os);
            }
            externalIntent = true;
            startActivity(Intent.createChooser(
                    ShareProvider.shareFileIntent(this, f, "My Expense Card"),
                    t("কার্ড Share করুন", "Share card")));
        } catch (Exception e) {
            externalIntent = false;
            toast(t("কার্ড Share করা যায়নি।", "Could not share the card."));
        }
    }
    void memberCardSection(LinearLayout root) { memberCardSection(root, true); }
    void memberCardSection(LinearLayout root, boolean showEditIcon) {
        LinearLayout sec = card(root);
        sec.setBackground(cardBg(22));
        LinearLayout hr = row();
        hr.addView(tv(t("⭐ আমার Member Card", "⭐ My Member Card"),
                16, true, TEXT), lpWeight());
        if (showEditIcon) {
            TextView editIc = tv("✏️", 16, true, GOLD2);
            editIc.setGravity(Gravity.CENTER);
            editIc.setLayoutParams(lp(dp(38), dp(38)));
            editIc.setBackground(roundBg(iconBg(), GOLD, 999));
            editIc.setContentDescription(t("Profile বদলান", "Edit Profile"));
            // Pencil opens a NEW Edit Profile page (not scroll-down).
            editIc.setOnClickListener(v -> go("profileedit"));
            hr.addView(editIc);
        }
        sec.addView(hr, lpW());
        gap(sec, 4);
        sec.addView(tv(t("আপনার member কার্ড — কার্ডে চাপ দিলে উল্টে যাবে।",
                "Your member card — tap the card to flip it over."),
                12, false, MUTED));
        gap(sec, 10);
        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(new MemberCardView());
        sec.addView(wrap, lpW());
        gap(sec, 8);
        LinearLayout hint = row();
        hint.setGravity(Gravity.CENTER);
        hint.addView(tv(cardFlipped
                ? t("↩ আবার চাপ দিলে সামনের দিক", "↩ Tap again for the front")
                : t("👆 কার্ডে চাপ দিন — পেছনের দিক দেখুন", "👆 Tap the card to see the back"),
                11.5f, true, MUTED));
        sec.addView(hint, lpW());
        // colour choices
        gap(sec, 12);
        String[][] cols = {
            {"#0B3D2E", t("সবুজ", "Emerald")}, {"#1D4ED8", t("নীল", "Royal Blue")},
            {"#6D28D9", t("বেগুনি", "Purple")}, {"#1F2937", t("কালো", "Graphite")},
            {"#991B1B", t("লাল", "Deep Red")}, {"#0F766E", t("টিল", "Teal")},
            {"#92600A", t("সোনালি", "Gold")},
        };
        LinearLayout sw = row();
        // Top-aligned: every circle the same size on one line,
        // labels below on one line — never vertically centred
        // against a two-line label (which pushed circles up/down).
        sw.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        for (String[] col : cols) {
            int cval = Color.parseColor(col[0]);
            LinearLayout item = col();
            item.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            View dot = new View(this);
            dot.setLayoutParams(lp(dp(38), dp(38)));
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(cval);
            bg.setStroke(dp(memberCardColor() == cval ? 3.5f : 1.5f),
                    memberCardColor() == cval ? GOLD
                            : Color.parseColor("#9CA3AF"));
            dot.setBackground(bg);
            item.addView(dot);
            TextView lb = tv(col[1], 9.5f, memberCardColor() == cval,
                    memberCardColor() == cval ? GOLD2 : MUTED);
            lb.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lb.setMinLines(2);
            lb.setMaxLines(2);
            lb.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(30)));
            item.addView(lb);
            item.setOnClickListener(v -> {
                sp().edit().putInt("member_card_color", cval).apply();
                render();
            });
            LinearLayout.LayoutParams ip = lpWeight();
            item.setLayoutParams(ip);
            sw.addView(item);
        }
        sec.addView(sw, lpW());
        gap(sec, 10);
        Button custom = btn(t("🎨 নিজের রঙ (Custom Colour)",
                "🎨 Custom Colour"), false);
        custom.setOnClickListener(v -> inputDialogChecked(
                t("🎨 কার্ডের রঙের Hex code লিখুন", "🎨 Card colour hex code"),
                String.format(Locale.US, "#%06X", memberCardColor() & 0xFFFFFF),
                false, val -> {
                    try {
                        int cval = Color.parseColor(
                                val.startsWith("#") ? val : "#" + val);
                        sp().edit().putInt("member_card_color", cval).apply();
                        render();
                        return null;
                    } catch (Exception e) {
                        return t("রঙের Hex code ঠিক নয়। যেমন: #0B3D2E",
                                "Invalid colour hex. Example: #0B3D2E");
                    }
                }));
        sec.addView(custom, lpW());
        gap(sec, 8);
        LinearLayout br = row();
        Button dl = btn(t("⬇ কার্ড Download", "⬇ Download Card"), true);
        dl.setOnClickListener(v -> downloadMemberCard());
        br.addView(dl, lpWeight());
        gapH(br, 8);
        Button sh = btn(t("↗ কার্ড Share", "↗ Share Card"), false);
        sh.setOnClickListener(v -> shareMemberCard());
        br.addView(sh, lpWeight());
        sec.addView(br, lpW());
    }


    void screenProfileDetails(LinearLayout root) {
        LinearLayout head = card(root);
        head.setBackground(cardBg(22));
        LinearLayout hr = row();
        hr.addView(avatarView(72));
        gapH(hr, 14);
        LinearLayout mid = col();
        String detailFullName = Prefs.isNameSet(this) ? Prefs.name(this)
                : t("নাম বসান", "Add your name");
        TextView detailName = tv(detailFullName,
                profileNameTextSize(detailFullName, 23), true, TEXT);
        setNameWithVerified(detailName, detailFullName, isGold(), 21);
        mid.addView(detailName, lpW());
        gap(mid, 7);
        LinearLayout badgeRow = row();
        badgeRow.addView(isGold() ? new GoldBadgeView("Gold Member", 38)
                : new MemberBadgeView(t("সদস্য", "Member"), 38));
        mid.addView(badgeRow, lpW());
        gap(mid, 5);
        if (!Gold.username(this).isEmpty())
            mid.addView(tv("@" + Gold.username(this), 13, true, GOLD2));
        mid.addView(tv(isGold()
                ? t("Verified ✔ — সব premium feature চালু", "Verified ✔ — all premium features on")
                : t("সাধারণ Member", "Free Member"), 12.5f, true, GOLD2));
        hr.addView(mid, lpWeight());
        head.addView(hr, lpW());
        LinearLayout info = card(root);
        String[][] rows = {
            {"👤", t("নাম", "Name"), Prefs.isNameSet(this) ? Prefs.name(this) : "—"},
            {"🆔", "Username", Gold.username(this).isEmpty() ? "—" : "@" + Gold.username(this)},
            {"✉️", "Email", sp().getString("profile_email", "").isEmpty() ? "—" : sp().getString("profile_email", "")},
            {"☎️", "Phone", sp().getString("profile_phone", "").isEmpty() ? "—" : sp().getString("profile_phone", "")},
            {"👑", "Gold Member", isGold()
                ? t("চালু — Verified ✔", "Active — Verified ✔")
                    + (Gold.expiryIso(this).isEmpty() ? ""
                       : t(" • মেয়াদ শেষ ", " • expires ") + dateShort(Gold.expiryIso(this)))
                : t("চালু নেই", "Not active")},
            {"📅", t("সদস্য হয়েছেন", "Member since"), memberSince()},
            {"💰", "Balance", money(totalBalanceBdt())},
            {"🧾", t("এ মাসে খরচ", "Spent this month"),
                money(db().sumBdt("expense", monthStart(thisMonth()), monthEnd(thisMonth())))},
            {"🔐", "Password Lock", lockOn()
                ? t("চালু", "On") : t("বন্ধ (No lock)", "Off (No lock)")},
        };
        for (String[] r : rows) {
            LinearLayout line = row();
            LinearLayout.LayoutParams lp2 = lpW();
            lp2.topMargin = dp(6); lp2.bottomMargin = dp(6);
            line.setLayoutParams(lp2);
            line.addView(goldCircle(r[0], 40));
            gapH(line, 11);
            LinearLayout m2 = col();
            m2.addView(tv(r[1], 12, false, MUTED));
            m2.addView(tv(r[2], 14.5f, true, TEXT));
            line.addView(m2, lpWeight());
            info.addView(line, lpW());
        }
        gap(info, 10);
        Button edit = btn(t("✏️ Edit — তথ্য বদলান", "✏️ Edit details"), true);
        edit.setOnClickListener(v -> go("profileedit"));
        info.addView(edit, lpW());
        gap(info, 8);
        info.addView(tv(t("নাম, ছবি, Email আর Phone সম্পূর্ণ ইচ্ছাধীন — কিছুই আগে থেকে বসানো নেই, আর এগুলো ফোনেই থাকে।",
                "Name, photo, email and phone are fully optional — nothing is pre-filled, and they stay on your phone."),
                11.5f, false, MUTED));
    }
    void profileIdentityHeader(LinearLayout root) {
        // v2.9 professional identity header: full name on its own
        // full-width lines (wraps, never truncated), verified seal
        // inline after the name, Gold badge centred on the next line
        // fully inside the card — nothing can clip at either edge.
        LinearLayout head = card(root);
        head.setBackground(cardBg(22));
        head.setGravity(Gravity.CENTER_HORIZONTAL);
        head.addView(avatarView(88));
        gap(head, 10);
        String fullName = Prefs.isNameSet(this) ? Prefs.name(this)
                : t("আপনার নাম", "Your name");
        TextView nameTv = tv(fullName,
                profileNameTextSize(fullName, 27), true, TEXT);
        nameTv.setGravity(Gravity.CENTER);
        setNameWithVerified(nameTv, fullName, isGold(), 24);
        head.addView(nameTv, lpW());
        gap(head, 8);
        LinearLayout badgeRow = row();
        badgeRow.setGravity(Gravity.CENTER);
        badgeRow.addView(isGold() ? new GoldBadgeView("Gold Member", 42)
                : new MemberBadgeView(t("সদস্য", "Member"), 42));
        head.addView(badgeRow, lpW());
        String email = sp().getString("profile_email", "");
        String phone = sp().getString("profile_phone", "");
        String un = Gold.username(this);
        if (!un.isEmpty()) {
            gap(head, 7);
            TextView unTv = tv("@" + un, 13.5f, true, GOLD2);
            unTv.setGravity(Gravity.CENTER);
            head.addView(unTv, lpW());
        }
        if (!email.isEmpty()) {
            gap(head, 3);
            TextView emailTv = tv("✉️ " + email, 13, false, MUTED);
            emailTv.setGravity(Gravity.CENTER);
            head.addView(emailTv, lpW());
        }
        if (!phone.isEmpty()) {
            gap(head, 2);
            TextView phoneTv = tv("☎️ " + phone, 13, false, MUTED);
            phoneTv.setGravity(Gravity.CENTER);
            head.addView(phoneTv, lpW());
        }
        if (!isGold()) {
            gap(head, 10);
            TextView hint = tv(t("👑 Gold Member হলে Verified ✔ badge আর সব premium সুবিধা পাবেন — দেখতে চাপ দিন",
                    "👑 Gold Members get the Verified ✔ badge & all premium benefits — tap to see"),
                    12, true, GOLD2);
            hint.setGravity(Gravity.CENTER);
            hint.setClickable(true);
            hint.setOnClickListener(v -> goldBenefitsDialog());
            head.addView(hint, lpW());
        }
    }
    void screenProfileEdit(LinearLayout root) {
        // v2.9: dedicated Edit Profile page (pencil opens this new
        // screen). Preview on top, every edit option below it, then
        // the member-card colour / download / share options.
        String email = sp().getString("profile_email", "");
        String phone = sp().getString("profile_phone", "");
        profileIdentityHeader(root);
            LinearLayout head = card(root);
            head.setBackground(cardBg(22));
            fieldLabel(head, t("আপনার নাম (Name) — ইচ্ছা হলে", "Your name (optional)"));
            EditText nameEt = input(t("নাম লিখুন (খালি রাখলেও চলবে)",
                    "Your name (can stay empty)"), Prefs.name(this), false);
            head.addView(nameEt, lpW());
            gap(head, 10);
            boolean goldBound = !sp().getString("gold_username", "").isEmpty();
            fieldLabel(head, t("Username — আপনার আলাদা পরিচয়", "Username — your unique identity"));
            EditText usernameEt = input(t("যেমন user123 (ইংরেজি ছোট হরফ, সংখ্যা, . _)",
                    "e.g. user123 (small letters, digits, . _)"),
                    Gold.username(this), false);
            if (goldBound) usernameEt.setEnabled(false);
            head.addView(usernameEt, lpW());
            head.addView(tv(goldBound
                    ? t("Gold Member এই Username-এর সঙ্গে যুক্ত — বদলানো যাবে না।",
                        "Gold Member is tied to this username — it cannot be changed.")
                    : t("Gold Member-এর code এই Username দিয়েই তৈরি হয়, তাই নিজের আলাদা Username বেছে নিন।",
                        "Your Gold Member code is made for this username, so pick your own unique one."),
                    11, false, MUTED));
            gap(head, 10);
            fieldLabel(head, t("Email — ইচ্ছা হলে", "Email (optional)"));
            EditText emailEt = input("you@example.com", email, false);
            emailEt.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
            head.addView(emailEt, lpW());
            gap(head, 10);
            fieldLabel(head, t("Phone — ইচ্ছা হলে", "Phone (optional)"));
            EditText phoneEt = input(t("মোবাইল নম্বর", "Mobile number"), phone, false);
            phoneEt.setInputType(InputType.TYPE_CLASS_PHONE);
            head.addView(phoneEt, lpW());
            gap(head, 12);
            LinearLayout br = row();
            Button save = btn(t("✅ Save করুন", "✅ Save"), true);
            save.setOnClickListener(v -> {
                String un = Gold.normalizeUsername(usernameEt.getText().toString());
                if (!un.isEmpty() && !Gold.validUsername(un)) {
                    toast(t("Username ঠিকমতো লিখুন: ৩–২০ অক্ষর, ইংরেজি ছোট হরফ/সংখ্যা/. /_ দিয়ে।",
                            "Username must be 3-20 chars: small letters, digits, . or _."));
                    return;
                }
                String em = emailEt.getText().toString().trim();
                String ph = phoneEt.getText().toString().trim();
                if (!em.isEmpty() && !em.contains("@")) {
                    toast(t("Email ঠিকমতো লিখুন (যেমন you@example.com)।",
                            "Please enter a valid email."));
                    return;
                }
                if (!ph.isEmpty() && ph.replaceAll("[^0-9]", "").length() < 6) {
                    toast(t("Phone নম্বর ঠিকমতো লিখুন।", "Please enter a valid phone number."));
                    return;
                }
                sp().edit().putString("name", nameEt.getText().toString().trim())
                        .putString("username", un)
                        .putString("profile_email", em)
                        .putString("profile_phone", ph).apply();
                toast(t("✅ Save হয়েছে।", "✅ Saved."));
                if (!stack.isEmpty()) onBackPressed();
                else goReplace("profile");
            });
            br.addView(save, lpWeight());
            gapH(br, 8);
            Button cancel = btn(t("বাতিল", "Cancel"), false);
            cancel.setOnClickListener(v -> {
                if (!stack.isEmpty()) onBackPressed();
                else goReplace("profile");
            });
            br.addView(cancel, lpWeight());
            head.addView(br, lpW());
            gap(head, 8);
            Button photoBtn = btn(sp().getString("user_photo_uri", "").isEmpty()
                    ? t("🖼️ ছবি দিন", "🖼️ Add Photo")
                    : t("🖼️ ছবি বদলান", "🖼️ Change Photo"), false);
            photoBtn.setOnClickListener(v ->
                    pickPhotoFromGallery(REQ_PROFILE_PHOTO));
            head.addView(photoBtn, lpW());
            if (!sp().getString("user_photo_uri", "").isEmpty()) {
                gap(head, 8);
                TextView rm = tv(t("ছবি সরিয়ে দিন", "Remove photo"), 12.5f, true, RED);
                rm.setPadding(dp(4), dp(6), dp(4), dp(6));
                rm.setOnClickListener(v -> {
                    sp().edit().remove("user_photo_uri").apply();
                    render();
                });
                head.addView(rm);
            }
        memberCardSection(root, false);
    }
    void screenProfile(LinearLayout root) {
        String month = thisMonth();
        String email = sp().getString("profile_email", "");
        String phone = sp().getString("profile_phone", "");

        profileIdentityHeader(root);
        // v2.4: beautiful member card (small edit icon, no big button)
        memberCardSection(root);
        // Gold Member: prominent, right under the profile card so it is
        // easy to find (user request 2026-12-30; was at the very bottom).
        LinearLayout goldCard = card(root);
        goldCard.setBackground(cardBg(22));
        LinearLayout goldRow = row();
        goldRow.addView(goldCircle("👑", 46));
        gapH(goldRow, 12);
        LinearLayout goldMid = col();
        goldMid.addView(tv("Gold Member", 16.5f, true, GOLD2));
        goldMid.addView(tv(isGold()
                ? t("Verified ✔ — সব premium feature চালু আছে", "Verified ✔ — all premium features are on")
                : t("Verified badge আর সব premium feature পেতে এখানে চাপ দিন",
                    "Tap here for the Verified badge & all premium features"),
                12, false, MUTED));
        goldRow.addView(goldMid, lpWeight());
        gapH(goldRow, 6);
        goldRow.addView(tv("›", 24, true, GOLD));
        goldCard.addView(goldRow, lpW());
        gap(goldCard, 9);
        LinearLayout goldBadgeRow = row();
        View goldBadgeSpacer = new View(this);
        goldBadgeSpacer.setLayoutParams(lp(dp(58), dp(1)));
        goldBadgeRow.addView(goldBadgeSpacer);
        goldBadgeRow.addView(new GoldBadgeView(
                isGold() ? "Gold Member" : "Premium", 38));
        goldCard.addView(goldBadgeRow, lpW());
        goldCard.setOnClickListener(v -> go("gold"));

        // My Savings: header + See All, then 3 beautiful cards
        double thisSav = monthSavings(month);
        double prevSav = monthSavings(shiftMonth(month, -1));
        double totalSav = 0, bestSav = -1e18;
        String bestMonth = "";
        for (int i = 0; i < 24; i++) {
            String m = shiftMonth(month, -i);
            double sv = monthSavings(m);
            totalSav += sv;
            if (sv > bestSav) { bestSav = sv; bestMonth = m; }
        }
        double goal = sp().getFloat("monthly_savings_goal", 0f);
        LinearLayout savHead = row();
        LinearLayout.LayoutParams shp = lpW(); shp.bottomMargin = dp(8);
        savHead.setLayoutParams(shp);
        savHead.addView(tv(t("💰 My Savings", "💰 My Savings"), 17, true, TEXT), lpWeight());
        TextView seeAll = tv(t("সব দেখুন ›", "See All ›"), 12.5f, true, GOLD);
        seeAll.setOnClickListener(v -> go("savings"));
        savHead.addView(seeAll);
        root.addView(savHead);

        String changeSub;
        int changeColor;
        if (prevSav == 0) {
            changeSub = thisSav > 0 ? t("↑ নতুন সঞ্চয়", "↑ new savings")
                    : t("গত মাসের মতোই", "same as last month");
            changeColor = thisSav > 0 ? ACCENT2 : MUTED;
        } else {
            double pct = (thisSav - prevSav) * 100.0 / Math.abs(prevSav);
            changeSub = (pct >= 0 ? "↑ +" : "↓ ")
                    + bnNum(String.valueOf(Math.round(pct))) + "%";
            changeColor = pct >= 0 ? ACCENT2 : RED;
        }
        if (balancesHidden()) {
            // Percentages/best-month leak amounts while hidden.
            changeSub = "••••";
        }
        String goalSub = balancesHidden() ? "••••" : goal > 0
                ? t("বছরের লক্ষ্যের ", "Year goal ")
                        + bnNum(String.valueOf(Math.max(0, Math.round(
                                totalSav * 100.0 / (goal * 12))))) + "%"
                : t("লক্ষ্য বসান ›", "Set a goal ›");
        Runnable privacyTap = () -> {
            if (balancesHidden()) toggleBalances();
            else go("savings");
        };
        LinearLayout trio = row();
        trio.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams tp = lpW(); tp.bottomMargin = dp(11);
        trio.setLayoutParams(tp);
        trio.addView(savingsMiniCard("📅",
                t("এ মাসের savings", "Savings this month"),
                money(thisSav), changeSub, changeColor, privacyTap));
        trio.addView(savingsMiniCard("🐷",
                t("শেষ ২৪ মাসের savings", "Savings, last 24 months"),
                money(totalSav), goalSub, GOLD, privacyTap));
        trio.addView(savingsMiniCard("🏆",
                t("সেরা মাস", "Best month") + "\n"
                        + (bestSav > 0 ? monthLabel(bestMonth) : "—"),
                money(Math.max(0, bestSav)),
                balancesHidden() ? "••••"
                        : bestSav > 0 ? monthLabel(bestMonth)
                        : t("এখনো নয়", "not yet"), GOLD, privacyTap));
        root.addView(trio);

        // Monthly Goal card with gold progress
        LinearLayout gc = card(root);
        gc.setBackground(cardBg(22));
        gc.addView(tv(t("🎯 মাসিক লক্ষ্য (Monthly Goal)", "🎯 Monthly Goal"), 15, true, TEXT));
        gap(gc, 6);
        if (goal > 0) {
            double frac = Math.max(0, thisSav) / goal;
            gc.addView(tv(money(goal) + t(" / মাস", " / month"), 22, true, TEXT));
            gap(gc, 8);
            goldProgress(gc, frac);
            gap(gc, 7);
            gc.addView(tv(money(Math.max(0, thisSav)) + t(" জমানো হয়েছে ", " saved of ")
                    + money(goal) + "  •  "
                    + (balancesHidden() ? "••"
                            : bnNum(String.valueOf(Math.min(999, Math.round(frac * 100))))) + "%"
                    + (thisSav >= goal
                            ? t("  🏅 পূরণ হয়েছে! আলহামদুলিল্লাহ", "  🏅 Reached! 🎉")
                            : t("  •  আর বাকি ", "  •  Remaining ")
                                    + money(goal - thisSav)),
                    12.5f, true, thisSav >= goal ? ACCENT2 : MUTED));
        } else {
            gc.addView(tv(t("এখনো মাসিক সঞ্চয়ের লক্ষ্য বসানো হয়নি। লক্ষ্য বসালে এখানে অগ্রগতি দেখা যাবে।",
                    "No monthly savings goal yet. Set one to see your progress here."),
                    13, false, MUTED));
            gap(gc, 10);
            Button setGoal = btn(t("🎯 মাসিক লক্ষ্য বসান", "🎯 Set monthly goal"), true);
            setGoal.setOnClickListener(v -> inputDialog(
                    t("প্রতি মাসে কত টাকা জমাতে চান?", "Monthly savings goal (BDT)?"),
                    "", true, val -> {
                        sp().edit().putFloat("monthly_savings_goal",
                                (float) Math.max(0, parseD(val))).apply();
                        render();
                    }));
            gc.addView(setGoal, lpW());
        }
        gc.setOnClickListener(v -> go("savings"));

        // menu rows like the mockup — every one a real screen
        LinearLayout menu = card(root);
        profileMenuRow(menu, "👛", "My Wallet",
                t("Balance ও সব খাতা", "Balance & accounts"),
                moneyMain(totalBalanceBdt()), () -> goRoot("accounts"));
        divider(menu);
        profileMenuRow(menu, "🧾", "Transaction History",
                t("সব আয়-খরচের তালিকা", "All income & expenses"),
                "", () -> goRoot("history"));
        divider(menu);
        profileMenuRow(menu, "🛡️", "Security",
                t("Password, Fingerprint ও গোপনীয়তা", "PIN, fingerprint & privacy"),
                "", () -> go("security"));
        divider(menu);
        profileMenuRow(menu, "❓", "Help & Support",
                t("প্রশ্নের উত্তর ও যোগাযোগ", "FAQs and contact us"),
                "", () -> go("help"));
        divider(menu);
        profileMenuRow(menu, "⚙️", "Settings",
                t("ভাষা, থিম, Backup ও Update", "Language, theme, backup & update"),
                "", () -> goRoot("settings"));
    }


    // ---------- GOLD MEMBER ----------
    void goldLockedCard(LinearLayout root, String feature) {
        LinearLayout c = card(root);
        c.setBackground(cardBg(22));
        c.addView(tv("👑 " + feature, 17, true, GOLD2));
        gap(c, 6);
        c.addView(tv(t("🔒 এই feature শুধু Verified Gold Member-দের জন্য।",
                "🔒 This feature is for Verified Gold Members only."),
                13, false, MUTED));
        gap(c, 10);
        c.addView(goldFreeNoticeView(12.5f), lpW());
        gap(c, 12);
        c.addView(featureCompareColumns(true), lpW());
        gap(c, 12);
        Button b = btn(t("👑 Gold Member দেখুন", "👑 See Gold Member"), true);
        b.setOnClickListener(v -> go("gold"));
        c.addView(b, lpW());
    }

    void screenGold(LinearLayout root) {
        LinearLayout head = card(root);
        head.setBackground(cardBg(22));
        head.addView(tv("👑 Gold Member", 20, true, GOLD2));
        gap(head, 5);
        if (isGold()) {
            head.addView(tv(t("✔ Verified — আপনি Gold Member! আলহামদুলিল্লাহ। সব premium feature চালু আছে।",
                    "✔ Verified — you are a Gold Member! All premium features are on."),
                    13.5f, true, ACCENT2));
            gap(head, 5);
            if (!Gold.username(this).isEmpty())
                head.addView(tv("@" + Gold.username(this), 13, true, GOLD2));
            if (!Gold.goldEmail(this).isEmpty())
                head.addView(tv("✉️ " + Gold.goldEmail(this), 12.5f, false, MUTED));
            if (!Gold.expiryIso(this).isEmpty()) {
                long rem = Gold.remainingDays(this);
                gap(head, 5);
                head.addView(tv(t("⏳ মেয়াদ শেষ: ", "⏳ Expires: ")
                        + dateShort(Gold.expiryIso(this))
                        + (rem == 0 ? t(" — আজই শেষ দিন", " — today is the last day")
                           : t(" — বাকি ", " — ") + bnNum(String.valueOf(rem))
                             + t(" দিন", " days left")),
                        12.5f, true, GOLD2));
            }
            if (Gold.username(this).isEmpty()) {
                gap(head, 5);
                head.addView(tv(t("আপনার Gold পুরোনো Email দিয়ে চালু আছে। Profile-এ নিজের Username বসিয়ে নিন — তাহলে আপনার পরিচয় আলাদা থাকবে।",
                        "Your Gold was activated with the old email system. Set your username in Profile so your identity stays unique."),
                        12, false, MUTED));
            }
        } else if (Gold.isExpired(this)) {
            head.addView(tv(t("⏳ আপনার Gold Member-এর মেয়াদ শেষ হয়েছে ("
                            + dateShort(Gold.expiryIso(this))
                            + ")। হিসাবের তথ্য মুছেনি — এখন সাধারণ member হিসেবে চলছে। আবার Gold পেতে নতুন code-এর জন্য অনুরোধ পাঠান, code পেলে নিচে বসান।",
                    "⏳ Your Gold Member has expired ("
                            + dateShort(Gold.expiryIso(this))
                            + "). Your data is not deleted — you are now a free member. Request a new code to renew, then enter it below."),
                    13, true, RED));
        } else if (!Gold.revokedUsername(this).isEmpty()) {
            head.addView(tv(t("⛔ @" + Gold.revokedUsername(this)
                            + " Username-এর Gold Member মালিক বাতিল করেছেন। আপনার হিসাবের তথ্য মুছেনি — সাধারণ member হিসেবে অ্যাপ চলবে। ভুল মনে হলে Email-এ যোগাযোগ করুন।",
                    "⛔ Gold Member for username @" + Gold.revokedUsername(this)
                            + " has been cancelled by the owner. Your data is not deleted — the app continues as a free member. Email us if you think this is a mistake."),
                    13, true, RED));
        } else {
            head.addView(tv(t("Verified ✔ badge আর সব premium feature পেতে নিজের Username দিয়ে Email-এ অনুরোধ পাঠান। প্রত্যেকের Username আলাদা — অনুমতি পেলে শুধু আপনার Username-এর জন্য আলাদা code দেওয়া হবে, অন্য কারো code আপনার কাজে লাগবে না, আপনার code-ও অন্য কারো কাজে লাগবে না।",
                    "Request by email with your own username to get the Verified ✔ badge and all premium features. Every username is unique — if approved, you receive a code made only for your username; nobody else's code works for you, and yours works for nobody else."),
                    13, false, MUTED));
        }

        gap(head, 12);
        head.addView(goldFreeNoticeView(13f), lpW());

        LinearLayout colorCard = card(root);
        addVerifiedColorPicker(colorCard);

        LinearLayout feats = card(root);
        feats.addView(tv(t("👑 Premium (Gold) বনাম 🆓 সাধারণ (Free)",
                "👑 Premium (Gold) vs 🆓 Normal (Free)"), 15.5f, true, TEXT));
        gap(feats, 4);
        gap(feats, 10);
        feats.addView(featureCompareColumns(false), lpW());
        gap(feats, 10);
        feats.addView(tv(t("আগের সব হিসাব যেমন আছে তেমনই থাকবে — Gold না হলেও কোনো তথ্য মুছবে না।",
                "All your existing data stays as it is — nothing is deleted without Gold."),
                12, false, MUTED));

        if (!isGold()) {
            boolean requestSent = sp().getBoolean("gold_request_sent", false)
                    || Gold.isExpired(this);
            if (!requestSent) {
                LinearLayout req = card(root);
                req.addView(tv(t("✉️ ১) অনুরোধ পাঠান", "✉️ 1) Send a request"), 15.5f, true, TEXT));
                gap(req, 6);
                req.addView(tv(t("আগে নিজের আলাদা Username বেছে নিন — code শুধু ওই Username-এর জন্যই তৈরি হবে, মেয়াদসহ (যেমন ৩ মাস)। তারপর বোতামে চাপ দিলেই Email app-এ পুরো অনুরোধ তৈরি হয়ে যাবে, শুধু Send চাপলেই হবে। অনুমতি পেলে এই Email-এই code পাঠানো হবে।",
                        "First pick your own unique username — the code is made only for that username, with an expiry (e.g. 3 months). Then tap below and the full request is written for you in your email app — just press Send. If approved, the code is sent to this email."),
                        12.5f, false, MUTED));
                gap(req, 10);
                fieldLabel(req, t("আপনার নাম", "Your name"));
                EditText nameEt = input(t("নাম লিখুন", "Your name"), Prefs.name(this), false);
                req.addView(nameEt, lpW());
                gap(req, 10);
                fieldLabel(req, t("Username — আপনার আলাদা পরিচয়", "Username — your unique identity"));
                EditText usernameEt = input(t("যেমন user123 (ইংরেজি ছোট হরফ, সংখ্যা, . _)",
                        "e.g. user123 (small letters, digits, . _)"),
                        Gold.username(this), false);
                req.addView(usernameEt, lpW());
                gap(req, 10);
                fieldLabel(req, "Email");
                EditText emailEt = input("you@example.com",
                        sp().getString("profile_email", ""), false);
                emailEt.setInputType(InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
                req.addView(emailEt, lpW());
                gap(req, 12);
                Button send = btn(t("✉️ Email-এ অনুরোধ পাঠান", "✉️ Request by Email"), true);
                send.setOnClickListener(v -> {
                    String em = Gold.normalizeEmail(emailEt.getText().toString());
                    String nm = nameEt.getText().toString().trim();
                    String un = Gold.normalizeUsername(usernameEt.getText().toString());
                    if (!Gold.validUsername(un)) {
                        toastLong(t("আগে ঠিক Username লিখুন: ৩–২০ অক্ষর, ইংরেজি ছোট হরফ/সংখ্যা/. /_ দিয়ে, যেমন user123।",
                                "Enter a valid username first: 3-20 chars, small letters/digits/. /_, e.g. user123."));
                        return;
                    }
                    if (Gold.isRevoked(un)) {
                        toastLong(t("⛔ এই Username-এর Gold মালিক বাতিল করেছেন — অন্য Username বেছে নিন।",
                                "⛔ Gold for this username was cancelled by the owner — choose another username."));
                        return;
                    }
                    if (nm.isEmpty()) {
                        toast(t("আগে আপনার নাম লিখুন।", "Enter your name first."));
                        return;
                    }
                    if (!em.contains("@")) {
                        toast(t("আগে ঠিক Email লিখুন।", "Enter a valid email first."));
                        return;
                    }
                    String version = appVersion();
                    String mailSubject =
                            "My Expense — Verified Gold Member Code Request (@" + un + ")";
                    String mailBody =
                            "আসসালামু আলাইকুম,\n\n"
                            + "আমি My Expense অ্যাপের Verified Gold Member হতে চাই। অনুগ্রহ করে আমার নিচের Username-এর জন্য Gold Member activation code পাঠাবেন।\n\n"
                            + "নাম: " + nm + "\n"
                            + "Username: @" + un + "\n"
                            + "Email: " + em + "\n"
                            + "App Version: My Expense v" + version + "\n\n"
                            + "আপনার অনুমতির অপেক্ষায় রইলাম। ধন্যবাদ।\n\n"
                            + "--------------------------------\n\n"
                            + "Assalamu Alaikum,\n\n"
                            + "I would like to become a Verified Gold Member of the My Expense app. Please send the Gold Member activation code for my username below.\n\n"
                            + "Name: " + nm + "\n"
                            + "Username: @" + un + "\n"
                            + "Email: " + em + "\n"
                            + "App Version: My Expense v" + version + "\n\n"
                            + "Thank you. I look forward to your approval.";
                    try {
                        sendEmailTemplate("whyitworks.science@gmail.com",
                                mailSubject, mailBody);
                        sp().edit()
                                .putString("username", un)
                                .putString("profile_email", em)
                                .putBoolean("gold_request_sent", true)
                                .apply();
                        render();
                    } catch (Exception e) {
                        externalIntent = false;
                        toastLong(t("Email app পাওয়া যায়নি। whyitworks.science@gmail.com-এ নিজে Email পাঠান।",
                                "No email app found. Email whyitworks.science@gmail.com yourself."));
                    }
                });
                req.addView(send, lpW());
                gap(req, 10);
                TextView haveCode = tv(t("আমার কাছে ইতিমধ্যে code আছে ›",
                        "I already have a code ›"), 12.5f, true, GOLD2);
                haveCode.setGravity(Gravity.CENTER);
                haveCode.setPadding(0, dp(6), 0, dp(6));
                haveCode.setOnClickListener(v -> {
                    sp().edit().putBoolean("gold_request_sent", true).apply();
                    render();
                });
                req.addView(haveCode, lpW());
            } else {
                LinearLayout act = card(root);
                act.addView(tv(t("🔑 ২) Code পেলে এখানে বসান", "🔑 2) Enter your code"),
                        15.5f, true, TEXT));
                gap(act, 6);
                act.addView(tv(Gold.isExpired(this)
                        ? t("নতুন code পেলে এখানে বসান — মেয়াদ code-এর ভেতরেই লেখা থাকে, মেয়াদ শেষ হলে Gold নিজে থেকেই বন্ধ হয়ে সাধারণ member হয়ে যাবেন।",
                            "Enter your new code here — the expiry is inside the code; when it ends, Gold turns off by itself and you become a free member.")
                        : t("আপনার অনুরোধ পাঠানো হয়েছে। অনুমতি পেলে Email-এ code আসবে — সেই code এখানে বসান। Code শুধু যে Username-এর জন্য দেওয়া, সেই Username দিয়েই কাজ করবে, আর মেয়াদ code-এর ভেতরেই থাকে। ভুল code-এ কিছুই চালু হবে না।",
                            "Your request has been sent. If approved, your code will arrive by email — enter it here. The code works only with the username it was made for, and its expiry is inside the code. A wrong code activates nothing."),
                        12.5f, false, MUTED));
                gap(act, 10);
                fieldLabel(act, t("Username (পুরোনো Email code থাকলে Email)", "Username (or email for an old code)"));
                EditText actEmail = input(t("আপনার Username", "Your username"),
                        Gold.username(this), false);
                act.addView(actEmail, lpW());
                gap(act, 10);
                fieldLabel(act, t("Activation Code", "Activation Code"));
                EditText codeEt = input("XXXX-XXXX-XXXX-XXXX", "", false);
                act.addView(codeEt, lpW());
                gap(act, 12);
                Button activate = btn(t("👑 Gold Member চালু করুন", "👑 Activate Gold Member"), true);
                activate.setOnClickListener(v -> {
                    String who = actEmail.getText().toString().trim();
                    String code = codeEt.getText().toString();
                    boolean ok = who.contains("@")
                            ? Gold.activate(this, who, code)
                            : Gold.activateUsername(this, who, code);
                    if (ok) {
                        sp().edit().putBoolean("gold_request_sent", false).apply();
                        toastLong(t("🎉 আলহামদুলিল্লাহ! Verified Gold Member চালু হয়েছে।",
                                "🎉 Verified Gold Member activated!"));
                        render();
                    } else if (!who.contains("@") && Gold.isRevoked(who)) {
                        toastLong(t("⛔ এই Username-এর Gold মালিক বাতিল করেছেন — এই code আর কাজ করবে না।",
                                "⛔ Gold for this username was cancelled by the owner — this code no longer works."));
                    } else if (!who.contains("@")
                            && Gold.codeExpiryDays(who, code) >= 0
                            && Gold.codeExpiryDays(who, code) < Gold.todayEpochDay()) {
                        toastLong(t("⏳ এই code-এর মেয়াদ শেষ হয়ে গেছে — নতুন code-এর জন্য অনুরোধ পাঠান।",
                                "⏳ This code has expired — request a new code."));
                    } else {
                        toastLong(t("❌ Code মেলেনি। Username আর Code ঠিকমতো বসান — code শুধু নিজের Username-এর জন্যই কাজ করে।",
                                "❌ Code does not match. Check username and code — a code works only for its own username."));
                    }
                });
                act.addView(activate, lpW());
                gap(act, 10);
                TextView again = tv(t("আবার অনুরোধ পাঠান", "Send request again"),
                        12.5f, true, GOLD2);
                again.setGravity(Gravity.CENTER);
                again.setPadding(0, dp(6), 0, dp(6));
                again.setOnClickListener(v -> {
                    sp().edit().putBoolean("gold_request_sent", false).apply();
                    render();
                });
                act.addView(again, lpW());
            }
        } else {
            LinearLayout act = card(root);
            Button off = btn(t("Gold Member বন্ধ করুন", "Deactivate Gold Member"), false);
            off.setOnClickListener(v -> messageDialog(
                    t("👑 Gold Member বন্ধ করবেন?", "👑 Deactivate Gold Member?"),
                    t("Badge আর premium feature বন্ধ হয়ে যাবে। হিসাবের তথ্য মুছবে না, code দিয়ে আবার চালু করা যাবে।",
                            "Badge and premium features turn off. Your data is not deleted; the code can reactivate."),
                    t("বন্ধ করুন", "Deactivate"), () -> {
                        Gold.deactivate(this);
                        sp().edit().putBoolean("gold_request_sent", false).apply();
                        render();
                    },
                    t("বাতিল", "Cancel")));
            act.addView(off, lpW());
        }
    }

    // ---------- SECURITY ----------
    void screenSecurity(LinearLayout root) {
        LinearLayout sec = card(root);
        sec.setBackground(roundBg(CARD, GOLD, 20));
        sec.addView(tv(t("🛡️ Security", "🛡️ Security"), 16, true, TEXT));
        gap(sec, 4);
        sec.addView(tv(t("আপনার হিসাব শুধু আপনার — Password ছাড়া অ্যাপ খুলবে না।",
                "Your data is yours only — the app will not open without your password."),
                12, false, MUTED));
        settingRow(sec, "🔑", t("Password বদলান", "Change Password"),
                t("আগে পুরোনো Password লাগবে", "Current password required"), "",
                () -> { if (pinSet()) { unlocked = false; showLock("change_old"); }
                        else { unlocked = false; showLock("set1"); } });
        lockToggleRow(sec);
        toggleRow(sec, "👆", t("Fingerprint দিয়ে খুলুন", "Fingerprint unlock"),
                Build.VERSION.SDK_INT < 28
                        ? t("এই ফোনে Fingerprint সুবিধা নেই", "Not available on this phone")
                        : t("Password-এর পাশাপাশি Fingerprint-ও চলবে",
                                "Fingerprint works alongside your password"),
                sp().getBoolean("fingerprint_on", false), () -> {
                    boolean on = !sp().getBoolean("fingerprint_on", false);
                    if (on && !requireGold("Fingerprint দিয়ে খোলা", "Fingerprint unlock")) return;
                    sp().edit().putBoolean("fingerprint_on", on).apply();
                    if (on) toast(t("✅ Fingerprint চালু। পরেরবার খুললে চাইবে।",
                            "✅ Fingerprint on. It will be offered next open."));
                    render();
                });
        int[] lockSecs = {0, 5, 10, 15, 30, 60, 300, 600};
        String[] lockLabels = {t("কখনো নয় — সময় বসানো নেই", "Never — no time set"),
                t("সঙ্গে সঙ্গে", "Immediately"),
                bnNum("5") + t(" সেকেন্ড", " seconds"), bnNum("10") + t(" সেকেন্ড", " seconds"),
                bnNum("15") + t(" সেকেন্ড", " seconds"), bnNum("30") + t(" সেকেন্ড", " seconds"),
                bnNum("1") + t(" মিনিট", " minute"), bnNum("5") + t(" মিনিট", " minutes"),
                bnNum("10") + t(" মিনিট", " minutes"),
                t("✏️ অন্যান্য (Custom)", "✏️ Other (Custom)")};
        int lockSel = 0; // no time set = never auto-lock
        if (sp().contains("lock_after_sec")) {
            lockSel = lockLabels.length - 1;
            for (int i = 0; i < lockSecs.length; i++)
                if (lockSecs[i] == sp().getInt("lock_after_sec", 60)) lockSel = i + 1;
        }
        final int lockSelF = lockSel;
        settingRow(sec, "⏱️", t("কতক্ষণ বাইরে থাকলে Lock হবে", "Auto-lock after"),
                t("অ্যাপ থেকে বেরিয়ে থাকলে এই সময় পর Password চাইবে",
                        "Password required after this long in background"),
                lockAfterLabel(),
                () -> showPicker(t("Lock-এর সময় বেছে নিন", "Choose auto-lock time"),
                        lockLabels, lockSelF, idx -> {
                            if (idx == 0) {
                                sp().edit().remove("lock_after_sec").apply();
                                render();
                            } else if (idx == lockSecs.length + 1) {
                                inputDialogChecked(t("✏️ অন্যান্য — কত সেকেন্ড পর Lock হবে",
                                                "✏️ Other — seconds before lock"),
                                        String.valueOf(sp().getInt("lock_after_sec", 0)),
                                        true, val -> {
                                            int secVal = parseIntSafe(val.trim(), -1);
                                            if (secVal < 0)
                                                return t("ঠিক সংখ্যা লিখুন (০ বা বেশি)।",
                                                        "Enter a valid number (0 or more).");
                                            sp().edit().putInt("lock_after_sec", secVal).apply();
                                            render();
                                            return null;
                                        });
                            } else {
                                sp().edit().putInt("lock_after_sec", lockSecs[idx - 1]).apply();
                                render();
                            }
                        }));
        toggleRow(sec, "🙈", t("গোপন Mode (Privacy Mode)", "Privacy Mode"),
                t("Balance •••• হয়ে থাকবে, Est. Total Value কার্ডের চোখের icon-এ চাপ দিলে দেখা যাবে",
                        "Balances hidden as ••••; tap the eye on the Est. Total Value card to reveal"),
                sp().getBoolean("privacy_mode", false), () -> {
                    boolean on = !sp().getBoolean("privacy_mode", false);
                    if (on && !requireGold("গোপন Mode", "Privacy mode")) return;
                    sp().edit().putBoolean("privacy_mode", on).apply();
                    balanceRevealed = false;
                    render();
                });
        gap(sec, 8);
        Button lock = btn(t("🔒 এখনই Lock করুন", "🔒 Lock now"), true);
        lock.setOnClickListener(v -> lockNow());
        sec.addView(lock, lpW());
    }

    // ---------- HELP & SUPPORT ----------
    void screenHelp(LinearLayout root) {
        LinearLayout faq = card(root);
        faq.setBackground(roundBg(CARD, GOLD, 20));
        faq.addView(tv(t("❓ সাধারণ প্রশ্ন (FAQs)", "❓ FAQs"), 16, true, TEXT));
        String[][] faqs = bn() ? new String[][]{
            {"হিসাব যোগ করব কীভাবে?",
             "নিচের সোনালি + বোতামে চাপ দিন, পরিমাণ লিখে খাত আর খাতা বেছে Save করুন।"},
            {"Password ভুলে গেলে কী হবে?",
             "Password ফিরে পাওয়ার উপায় নেই — তাই মনে রাখুন বা নিরাপদ জায়গায় লিখে রাখুন। Backup থাকলে নতুন করে শুরু করে Backup ফিরিয়ে আনা যাবে।"},
            {"আমার তথ্য কোথায় থাকে?",
             "সব তথ্য শুধু আপনার ফোনেই থাকে। কোনো server-এ যায় না, account লাগে না।"},
            {"অন্য মুদ্রা বা Crypto যোগ করব কীভাবে?",
             "Menu থেকে মুদ্রা ও লাইভ দাম পেজে গিয়ে Currency বা Digital Cryptocurrency থেকে যোগ করুন — BDT দাম নিজে থেকে live আসবে।"},
            {"Backup নেব কীভাবে?",
             "Settings থেকে Export Backup, অথবা Auto Backup Folder বেছে দিলে নিজে থেকে Backup হবে।"},
            {"অ্যাপ খুললেই Welcome পর্দা কেন আসে?",
             "প্রতিবার অ্যাপ খুললে logo, নাম ও Welcome লেখাসহ splash আসে, নিচের progress line ৪.৫ সেকেন্ডে ভরে। অপেক্ষা করতে না চাইলে পর্দায় চাপ দিলেই skip হয়ে Password Lock / অ্যাপে যাবেন।"},
            {"Update কীভাবে আসবে?",
             "নতুন version এলে notification আসবে, অ্যাপ খুললে popup-এ কী কী নতুন তা দেখাবে — Update চাপলেই অ্যাপের ভেতরেই Download হয়ে যাবে।"},
        } : new String[][]{
            {"How do I add an entry?",
             "Tap the gold + button at the bottom, enter the amount, pick a category and account, then Save."},
            {"What if I forget my password?",
             "It cannot be recovered — keep it safe. With a backup you can start fresh and restore your data."},
            {"Where is my data stored?",
             "Only on your phone. Nothing goes to any server and no account is needed."},
            {"How do I add another currency or crypto?",
             "Open Currencies & Live Prices from the Menu and add from Currency or Digital Cryptocurrency — live BDT prices come automatically."},
            {"How do I back up?",
             "Use Export Backup in Settings, or pick an Auto Backup folder and backups happen by themselves."},
            {"Why does a Welcome screen appear when I open the app?",
             "On every open a splash shows the logo, app name and Welcome text while the progress line fills in 4.5 seconds. Tap the screen to skip straight to the password lock / app."},
            {"How do updates arrive?",
             "You get a notification, and a popup in the app shows what is new — tap Update and it downloads inside the app."},
        };
        for (String[] f : faqs) {
            settingRow(faq, "❔", f[0], "", "", () -> infoDialog(f[0], f[1]));
        }
        LinearLayout links = card(root);
        links.addView(tv(t("🔗 আরও সাহায্য", "🔗 More Help"), 16, true, TEXT));
        settingRow(links, "🌟", t("সব Feature", "All Features"),
                t("অ্যাপে কী কী আছে", "Everything in this app"), "",
                () -> go("features"));
        settingRow(links, "🔒", "Privacy Policy",
                t("তথ্য থাকে আপনার ফোনে", "Data stays on your phone"), "",
                () -> go("privacy"));
        settingRow(links, "👨‍💻", "Developer Info",
                t("কার তৈরি এই অ্যাপ", "Who built this app"), "",
                () -> go("developer"));
        gap(links, 8);
        Button bug = btn(t("✉️ যোগাযোগ / Bug Report", "✉️ Contact / Bug Report"), true);
        bug.setOnClickListener(v -> contactBugReport());
        links.addView(bug, lpW());
    }

    // ---------- SAVINGS ----------
    void screenSavings(LinearLayout root) {
        String month = thisMonth();
        double income = db().sumBdt("income", monthStart(month), monthEnd(month));
        double expense = db().sumBdt("expense", monthStart(month), monthEnd(month));
        double sav = income - expense;
        double goal = sp().getFloat("monthly_savings_goal", 0f);

        LinearLayout head = card(root);
        head.addView(tv(t("💰 এ মাসের সঞ্চয়", "💰 This Month's Savings"), 16, true, TEXT));
        gap(head, 6);
        head.addView(tv(money(sav), 26, true, sav >= 0 ? ACCENT2 : RED));
        head.addView(tv(t("আয় ", "Income ") + money(income) + t(" • খরচ ", " • Expense ")
                + money(expense)
                + (income > 0 ? t(" • আয়ের ", " • ") + bnNum(String.valueOf(
                        Math.round(sav * 100.0 / income))) + t("% সঞ্চয়", "% of income saved")
                        : ""), 12.5f, false, MUTED));
        gap(head, 10);
        if (goal > 0) {
            boolean met = sav >= goal;
            head.addView(tv((met ? "🏅 " : "🎯 ")
                    + t("মাসিক লক্ষ্য: ", "Monthly goal: ") + money(goal)
                    + (met ? t(" — পূরণ হয়েছে! আলহামদুলিল্লাহ 🎉", " — reached! 🎉")
                            : t(" • আর বাকি ", " • Remaining ") + money(goal - sav)),
                    13.5f, true, met ? ACCENT2 : TEXT));
            gap(head, 8);
        }
        Button goalBtn = btn(goal > 0
                ? t("🎯 মাসিক লক্ষ্য বদলান", "🎯 Change monthly goal")
                : t("🎯 মাসিক সঞ্চয়ের লক্ষ্য বসান", "🎯 Set monthly savings goal"), false);
        goalBtn.setOnClickListener(v -> inputDialog(
                t("প্রতি মাসে কত টাকা জমাতে চান?", "Monthly savings goal (BDT)?"),
                goal > 0 ? trimNum(goal) : "", true, val -> {
                    double g = parseD(val);
                    sp().edit().putFloat("monthly_savings_goal", (float) Math.max(0, g)).apply();
                    render();
                }));
        head.addView(goalBtn, lpW());

        // streak + best + graph (last 6 months)
        LinearLayout g = card(root);
        g.addView(tv(t("📈 সঞ্চয়ের ধারা", "📈 Savings Trend"), 15, true, TEXT));
        int streak = 0;
        // Current month is still running: if it is not positive yet,
        // count the streak up to last month instead of showing 0.
        int streakStart = monthSavings(month) > 0 ? 0 : 1;
        for (int i = streakStart; i < 24; i++) {
            if (monthSavings(shiftMonth(month, -i)) > 0) streak++;
            else break;
        }
        gap(g, 6);
        g.addView(tv("🔥 " + t("Savings streak: ", "Savings streak: ")
                + bnNum(String.valueOf(streak)) + t(" মাস টানা", " months in a row"),
                13.5f, true, TEXT));
        double maxAbs = 1;
        double[] vals = new double[6];
        for (int i = 0; i < 6; i++) {
            vals[i] = monthSavings(shiftMonth(month, i - 5));
            maxAbs = Math.max(maxAbs, Math.abs(vals[i]));
        }
        for (int i = 0; i < 6; i++) {
            String m = shiftMonth(month, i - 5);
            gap(g, 8);
            LinearLayout line = row();
            TextView lbl = tv(monthLabel(m), 11.5f, false, MUTED);
            lbl.setLayoutParams(lp(dp(92), -2));
            line.addView(lbl);
            View bar = new View(this);
            int w = balancesHidden() || vals[i] == 0 ? 0
                    : Math.max(dp(4), (int) (dp(130) * Math.abs(vals[i]) / maxAbs));
            bar.setLayoutParams(lp(w, dp(14)));
            bar.setBackground(roundBg(vals[i] >= 0 ? ACCENT : RED, 0, 7));
            line.addView(bar);
            gapH(line, 8);
            line.addView(tv(money(vals[i]), 11.5f, true, TEXT));
            g.addView(line, lpW());
        }

        // emergency fund + daily limit + big purchase + Eid/Ramadan budget
        LinearLayout plan = card(root);
        plan.addView(tv(t("🛡️ পরিকল্পনা", "🛡️ Planning"), 15, true, TEXT));
        double avgExp = 0;
        for (int i = 1; i <= 3; i++) {
            String m = shiftMonth(month, -i);
            avgExp += db().sumBdt("expense", monthStart(m), monthEnd(m));
        }
        avgExp /= 3;
        double bal = totalBalanceBdt();
        gap(plan, 6);
        plan.addView(tv(t("জরুরি তহবিল: ", "Emergency fund: ")
                + (avgExp > 0 && bal > 0
                        ? bnNum(String.format(Locale.US, "%.1f", bal / avgExp))
                                + t(" মাসের খরচ জমানো আছে", " months of expenses saved")
                        : avgExp > 0
                                ? t("এখনো জমানো নেই (ব্যালেন্স শূন্য বা ঋণাত্মক)",
                                        "nothing saved yet (balance is zero or negative)")
                        : t("আগের মাসের খরচের হিসাব থাকলে দেখা যাবে",
                                "Needs past months' expenses to calculate")),
                13, false, TEXT));
        double dailyLimit = sp().getFloat("daily_limit", 0f);
        double todayExp = db().sumBdt("expense", today(), today());
        gap(plan, 6);
        plan.addView(tv(t("আজকের খরচ: ", "Spent today: ") + money(todayExp)
                + (dailyLimit > 0
                        ? t(" • দৈনিক সীমা ", " • Daily limit ") + money(dailyLimit)
                                + (todayExp > dailyLimit
                                        ? t(" ⚠️ সীমা পার হয়েছে", " ⚠️ over limit") : " ✅")
                        : ""), 13, false, TEXT));
        gap(plan, 8);
        Button dlBtn = btn(t("📏 দৈনিক খরচের সীমা বসান", "📏 Set daily spending limit"), false);
        dlBtn.setOnClickListener(v -> inputDialog(
                t("প্রতিদিন সর্বোচ্চ কত টাকা খরচ?", "Daily spending limit (BDT)?"),
                dailyLimit > 0 ? trimNum(dailyLimit) : "", true, val -> {
                    sp().edit().putFloat("daily_limit",
                            (float) Math.max(0, parseD(val))).apply();
                    render();
                }));
        plan.addView(dlBtn, lpW());
        gap(plan, 8);
        String bigName = sp().getString("big_purchase_name", "");
        double bigTarget = sp().getFloat("big_purchase_target", 0f);
        if (bigTarget > 0) {
            double remain = Math.max(0, bigTarget - Math.max(0, bal));
            plan.addView(tv(t("🛍️ বড় কেনাকাটা: ", "🛍️ Big purchase: ") + bigName
                    + " • " + money(bigTarget)
                    + t(" • বর্তমান ব্যালেন্স ধরে আর বাকি ", " • Remaining vs current balance ") + money(remain)
                    + (goal > 0 && remain > 0
                            ? t(" • প্রায় ", " • about ")
                                    + bnNum(String.valueOf((int) Math.ceil(remain / goal)))
                                    + t(" মাস লাগবে", " months to go") : ""),
                    13, false, TEXT));
            gap(plan, 8);
        }
        Button bigBtn = btn(t("🛍️ বড় কেনাকাটার পরিকল্পনা", "🛍️ Big purchase plan"), false);
        bigBtn.setOnClickListener(v -> inputDialog(
                t("কী কিনতে চান? (যেমন: ফোন)", "What do you want to buy? (e.g. Phone)"),
                bigName, false, name -> inputDialog(
                        t("কত টাকা লাগবে?", "How much will it cost (BDT)?"),
                        bigTarget > 0 ? trimNum(bigTarget) : "", true, val -> {
                            sp().edit().putString("big_purchase_name", name.trim())
                                    .putFloat("big_purchase_target",
                                            (float) Math.max(0, parseD(val))).apply();
                            render();
                        })));
        plan.addView(bigBtn, lpW());
        gap(plan, 8);
        double eidBudget = sp().getFloat("eid_budget", 0f);
        double ramadanBudget = sp().getFloat("ramadan_budget", 0f);
        plan.addView(tv(t("🌙 ঈদের বাজেট: ", "🌙 Eid budget: ")
                + (eidBudget > 0 ? money(eidBudget) : t("বসানো হয়নি", "Not set"))
                + t(" • রমজানের বাজেট: ", " • Ramadan budget: ")
                + (ramadanBudget > 0 ? money(ramadanBudget) : t("বসানো হয়নি", "Not set")),
                13, false, TEXT));
        gap(plan, 8);
        LinearLayout er = row();
        Button eidBtn = btn(t("🌙 ঈদ বাজেট", "🌙 Eid budget"), false);
        eidBtn.setOnClickListener(v -> {
            if (!requireGold("ঈদ বাজেট", "Eid budget")) return;
            inputDialog(t("ঈদের বাজেট কত টাকা?", "Eid budget (BDT)?"),
                eidBudget > 0 ? trimNum(eidBudget) : "", true, val -> {
                    sp().edit().putFloat("eid_budget", (float) Math.max(0, parseD(val))).apply();
                    render();
                });
        });
        er.addView(eidBtn, lpWeight());
        gapH(er, 8);
        Button ramBtn = btn(t("🌙 রমজান বাজেট", "🌙 Ramadan budget"), false);
        ramBtn.setOnClickListener(v -> {
            if (!requireGold("রমজান বাজেট", "Ramadan budget")) return;
            inputDialog(
                t("রমজানের বাজেট কত টাকা?", "Ramadan budget (BDT)?"),
                ramadanBudget > 0 ? trimNum(ramadanBudget) : "", true, val -> {
                    sp().edit().putFloat("ramadan_budget",
                            (float) Math.max(0, parseD(val))).apply();
                    render();
                });
        });
        er.addView(ramBtn, lpWeight());
        plan.addView(er, lpW());

        // net worth trend (cumulative balance estimate by month)
        LinearLayout nw = card(root);
        nw.addView(tv(t("🏦 খাতার ব্যালেন্সের ধারা (আনুমানিক)",
                "🏦 Account balance trend (estimated)"), 15, true, TEXT));
        gap(nw, 6);
        nw.addView(tv(t("এখন মোট ব্যালেন্স: ", "Current total balance: ") + money(bal),
                14, true, ACCENT2));
        nw.addView(tv(t("আগের মাসগুলো মাসিক সঞ্চয় থেকে অনুমান করা — দেনা/পাওনা ও দামের ওঠানামা এতে নেই, তাই এটি পুরো Net Worth নয়।",
                "Past months are estimated from monthly savings — debts and price changes are not included, so this is not full net worth."),
                11.5f, false, MUTED));
        double run = bal;
        double[] nwVals = new double[6];
        for (int i = 5; i >= 0; i--) {
            nwVals[i] = run;
            run -= monthSavings(shiftMonth(month, i - 5));
        }
        double nwMax = 1;
        for (double v : nwVals) nwMax = Math.max(nwMax, Math.abs(v));
        for (int i = 0; i < 6; i++) {
            gap(nw, 8);
            LinearLayout line = row();
            TextView lbl = tv(monthLabel(shiftMonth(month, i - 5)), 11.5f, false, MUTED);
            lbl.setLayoutParams(lp(dp(92), -2));
            line.addView(lbl);
            View bar = new View(this);
            int w = balancesHidden() || nwVals[i] == 0 ? 0
                    : Math.max(dp(4), (int) (dp(130) * Math.abs(nwVals[i]) / nwMax));
            bar.setLayoutParams(lp(w, dp(14)));
            bar.setBackground(roundBg(ACCENT, 0, 7));
            line.addView(bar);
            gapH(line, 8);
            line.addView(tv(money(nwVals[i]), 11.5f, true, TEXT));
            nw.addView(line, lpW());
        }
    }

    // ---------- SEARCH ----------
    String searchQuery = "";
    void screenSearch(LinearLayout root) {
        LinearLayout sc = card(root);
        LinearLayout searchRow = row();
        EditText searchEt = input(t("🔍 খুঁজুন — হিসাব, খাত, পেজ…",
                "🔍 Search entries, categories, screens…"), searchQuery, false);
        searchEt.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchRow.addView(searchEt, lpWeight());
        gapH(searchRow, 8);
        Button searchBtn = btn(t("খুঁজুন", "Search"), true);
        Runnable doSearch = () -> {
            searchQuery = searchEt.getText().toString().trim();
            render();
        };
        searchBtn.setOnClickListener(v -> doSearch.run());
        searchEt.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { doSearch.run(); return true; }
            return false;
        });
        searchRow.addView(searchBtn);
        sc.addView(searchRow, lpW());

        String q = searchQuery.trim().toLowerCase(Locale.US);
        if (q.isEmpty()) {
            LinearLayout c = card(root);
            c.addView(tv(t("💡 যা খুঁজতে পারেন", "💡 Things you can search"), 15, true, TEXT));
            gap(c, 6);
            c.addView(tv(t("হিসাবের নোট, খাতের নাম, পরিবারের সদস্যের নাম, অথবা অ্যাপের পেজ — যেমন \"বাজার\", \"Budget\", \"যাকাত\"।",
                    "Entry notes, category names, family members, or app screens — e.g. \"groceries\", \"Budget\", \"zakat\"."),
                    12.5f, false, MUTED));
            return;
        }
        // screens
        String[][] screens = {
            {"🏠 Home", "home"}, {"🧾 Transaction History history", "history"},
            {"📊 Insights Analysis বিশ্লেষণ", "analysis"}, {"👛 My Wallet Accounts খাতা balance", "accounts"},
            {"🛡️ Security password fingerprint", "security"}, {"❓ Help & Support সাহায্য", "help"},
            {"🏷️ Categories খাত", "categories"}, {"🎯 Budget বাজেট", "budgets"},
            {"🧾 মাসিক বিল Reminder internet electricity bill পরিশোধ", "recurring"}, {"🔁 Recurring বিল", "recurring"}, {"🐷 Goals সঞ্চয় লক্ষ্য", "goals"},
            {"🤝 Debts পাওনা দেনা loan emi", "debts"}, {"🕌 Zakat যাকাত", "zakat"},
            {"📄 Reports রিপোর্ট csv pdf", "reports"}, {"🗓️ Calendar ক্যালেন্ডার", "calendar"},
            {"💱 Currencies মুদ্রা dollar btc sol rate দাম", "currencies"},
            {"🔔 Notifications নোটিফিকেশন", "notifs"}, {"👤 Profile প্রোফাইল নাম", "profile"}, {"👤 Profile Details তথ্য", "profiledetails"}, {"✏️ Edit Profile প্রোফাইল বদলান", "profileedit"},
            {"⚙️ Settings সেটিংস backup theme ভাষা", "settings"},
            {"🌟 Features ফিচার", "features"}, {"📄 Privacy Policy গোপনীয়তা", "privacy"},
            {"👨‍💻 Developer Info", "developer"}, {"ℹ️ About", "about"},
            {"👑 Gold Member verified premium", "gold"},
        };
        List<String[]> screenHits = new ArrayList<>();
        java.util.Set<String> seenDest = new java.util.HashSet<>();
        for (String[] s : screens)
            if (s[0] != null && s[0].toLowerCase(Locale.US).contains(q)
                    && seenDest.add(s[1])) screenHits.add(s);
        if (!screenHits.isEmpty()) {
            LinearLayout c = card(root);
            c.addView(tv(t("📱 পেজ", "📱 Screens"), 15, true, TEXT));
            for (String[] s : screenHits) {
                gap(c, 6);
                TextView rowV = tv(s[0] + "  ›", 14, true, ACCENT2);
                rowV.setPadding(dp(4), dp(8), dp(4), dp(8));
                final String dest = s[1];
                rowV.setOnClickListener(v -> {
                    if (dest.equals("home") || dest.equals("history")
                            || dest.equals("profile") || dest.equals("settings"))
                        goRoot(dest);
                    else go(dest);
                });
                c.addView(rowV);
            }
        }
        // categories
        List<Db.Category> catHits = new ArrayList<>();
        for (String type : new String[]{"expense", "income"})
            for (Db.Category cat : db().listCategories(type))
                if (cat.name != null && cat.name.toLowerCase(Locale.US).contains(q)) catHits.add(cat);
        if (!catHits.isEmpty()) {
            LinearLayout c = card(root);
            c.addView(tv(t("🏷️ খাত (Categories)", "🏷️ Categories"), 15, true, TEXT));
            String month = thisMonth();
            for (Db.Category cat : catHits) {
                gap(c, 8);
                LinearLayout line = row();
                line.addView(tv((cat.icon == null ? "🏷️" : cat.icon) + " " + cat.name
                        + "  •  " + ("income".equals(cat.type)
                                ? t("আয়", "Income") : t("খরচ", "Expense")),
                        14, true, TEXT), lpWeight());
                line.addView(tv(money(db().sumCategoryBdt(cat.id,
                        monthStart(month), monthEnd(month))), 13, true, MUTED));
                line.setOnClickListener(v -> {
                    catTab = cat.type;
                    go("categories");
                });
                c.addView(line, lpW());
            }
        }
        // transactions
        List<Db.Txn> txns = literalSearchFilter(sortedTxns(db().searchTxns(searchQuery.trim())), searchQuery.trim());
        LinearLayout c = card(root);
        c.addView(tv(t("🧾 হিসাব (", "🧾 Entries (") + bnNum(String.valueOf(txns.size()))
                + t("টি)", ")"), 15, true, TEXT));
        if (txns.isEmpty()) {
            gap(c, 6);
            c.addView(tv(t("এই নামে কোনো হিসাব পাওয়া যায়নি।",
                    "No entries found for this search."), 12.5f, false, MUTED));
        } else {
            int n = Math.min(50, txns.size());
            for (int i = 0; i < n; i++) {
                if (i > 0) divider(c);
                txnRow(c, txns.get(i), true);
            }
            if (txns.size() > n)
                c.addView(tv(t("আরও ", "And ") + bnNum(String.valueOf(txns.size() - n))
                        + t("টি আছে — History-তে খুঁজে দেখুন।", " more — search in History."),
                        12, false, MUTED));
        }
    }

    String hourLabel12(int h24) {
        int h = h24 % 12;
        if (h == 0) h = 12;
        return bnNum(String.valueOf(h)) + ":00 "
                + (h24 < 12 ? "am" : "pm");
    }
    // ---------- SETTINGS ----------
    void screenSettings(LinearLayout root) {
        // profile header (mockup) — blank until user fills it
        LinearLayout ph = card(root);
        LinearLayout phr = row();
        phr.addView(avatarView(60));
        gapH(phr, 13);
        LinearLayout phm = col();
        phm.addView(tv(Prefs.isNameSet(this) ? Prefs.name(this)
                : t("নাম বসান", "Add your name"), 18, true, TEXT));
        String phEmail = sp().getString("profile_email", "");
        phm.addView(tv(phEmail.isEmpty()
                ? t("Profile-এ নিজের তথ্য বসান", "Add your info in Profile")
                : phEmail, 12, false, MUTED));
        TextView prem = tv(lockOn()
                ? t("🛡️ Password দিয়ে সুরক্ষিত", "🛡️ Password protected")
                : t("🔓 No lock — Password ছাড়া খোলে", "🔓 No lock — opens without password"),
                11, true, GOLD2);
        prem.setBackground(roundBg(iconBg(), GOLD, 999));
        pad(prem, 9, 4, 9, 4);
        LinearLayout premRow = row(); premRow.addView(prem);
        gap(phm, 5); phm.addView(premRow, lpW());
        phr.addView(phm, lpWeight());
        phr.addView(tv("›", 24, true, GOLD2));
        ph.addView(phr, lpW());
        ph.setOnClickListener(v -> go("profiledetails"));
        settingRow(ph, "👤", t("Profile Details", "Profile Details"),
                t("নাম, Username, Email, Phone — সব তথ্য ও Edit",
                        "Name, username, email, phone — all info & Edit"),
                "", () -> go("profiledetails"));
        // language / appearance / text size
        LinearLayout look = card(root);
        look.addView(tv(t("🎨 ভাষা ও চেহারা", "🎨 Language & Appearance"), 16, true, TEXT));
        settingRow(look, "🌐", t("ভাষা (Language)", "Language"),
                t("বাংলা / English", "Bangla / English"),
                bn() ? "বাংলা" : "English",
                () -> showPicker(t("ভাষা বেছে নিন", "Choose language"),
                        new String[]{"বাংলা", "English"}, bn() ? 0 : 1, idx -> {
                            Prefs.setBn(this, idx == 0);
                            render();
                        }));
        String appearance = Prefs.appearance(this);
        String[] appKeys = {"dark", "mid", "light", "system"};
        String[] appLabels = {t("🌑 Dark (গাঢ় সবুজ)", "🌑 Dark"),
                t("🌗 Mid (মাঝারি)", "🌗 Mid"), t("☀️ Light (হালকা)", "☀️ Light"),
                t("📱 System (ফোন অনুযায়ী)", "📱 System")};
        int appSel = 0;
        for (int i = 0; i < appKeys.length; i++) if (appKeys[i].equals(appearance)) appSel = i;
        final int appSelF = appSel;
        settingRow(look, "🌓", t("চেহারা (Appearance)", "Appearance"),
                t("Dark / Mid / Light / System — সবগুলোই সুন্দর", "Dark / Mid / Light / System"),
                appLabels[appSelF],
                () -> showPicker(t("চেহারা বেছে নিন", "Choose appearance"),
                        appLabels, appSelF, idx -> {
                            Prefs.setAppearance(this, appKeys[idx]);
                            render();
                        }));
        String[] sizeKeys = {"small", "normal", "large", "xlarge"};
        String[] sizeLabels = {t("ছোট (Small)", "Small"), t("সাধারণ (Normal)", "Normal"),
                t("বড় (Large)", "Large"), t("খুব বড় (Extra Large)", "Extra Large")};
        String curSize = sp().getString("textsize", "normal");
        int sizeSel = 1;
        for (int i = 0; i < sizeKeys.length; i++) if (sizeKeys[i].equals(curSize)) sizeSel = i;
        final int sizeSelF = sizeSel;
        settingRow(look, "🔤", t("লেখার আকার (Text Size)", "Text Size"),
                t("অ্যাপের লেখা কত বড় হবে", "How big app text is"),
                sizeLabels[sizeSelF],
                () -> showPicker(t("লেখার আকার", "Text size"), sizeLabels, sizeSelF,
                        idx -> {
                            sp().edit().putString("textsize", sizeKeys[idx]).apply();
                            uiCacheKey = "";
                            render();
                        }));
        toggleRow(look, "✨", t("Animation", "Animation"),
                t("কার্ডগুলো হালকা সরে আসবে", "Cards slide in gently"),
                animOn(), () -> {
                    sp().edit().putBoolean("animation_on", !animOn()).apply();
                    render();
                });
        String[] fontKeys = {"sans", "serif", "rounded"};
        String[] fontLabels = {t("সাধারণ (Sans)", "Sans"),
                t("Serif", "Serif"), t("গোলগাল (Rounded)", "Rounded")};
        int fontSel = 0;
        for (int i = 0; i < fontKeys.length; i++)
            if (fontKeys[i].equals(Prefs.font(this))) fontSel = i;
        final int fontSelF = fontSel;
        settingRow(look, "🔡", t("লেখার ধরন (Font)", "Font"),
                t("অ্যাপের লেখা কোন ধরনে দেখাবে", "Which font the app uses"),
                fontLabels[fontSelF],
                () -> showPicker(t("লেখার ধরন বেছে নিন", "Choose font"),
                        fontLabels, fontSelF, idx -> {
                            sp().edit().putString("font", fontKeys[idx]).apply();
                            uiCacheKey = "";
                            render();
                        }));
        String[] bgKeys = {"classic", "plain"};
        String[] bgLabels = {t("Classic (রঙিন ধার)", "Classic"),
                t("Plain (সাদামাটা)", "Plain")};
        int bgSel = "plain".equals(sp().getString("bgdesign", "classic"))
                ? 1 : 0;
        final int bgSelF = bgSel;
        settingRow(look, "🖼️", t("পেছনের নকশা (Background)", "Background design"),
                t("কার্ডের ধার কেমন দেখাবে", "How card borders look"),
                bgLabels[bgSelF],
                () -> showPicker(t("নকশা বেছে নিন", "Choose design"),
                        bgLabels, bgSelF, idx -> {
                            sp().edit().putString("bgdesign", bgKeys[idx]).apply();
                            uiCacheKey = "";
                            render();
                        }));

        // currencies
        LinearLayout cur = card(root);
        cur.addView(tv(t("💱 মুদ্রা ও লাইভ দাম", "💱 Currencies & Live Prices"), 16, true, TEXT));
        StringBuilder curSummary = new StringBuilder();
        for (CurrencyRates.Cur c : CurrencyRates.list(this)) {
            if (curSummary.length() > 0) curSummary.append("  •  ");
            curSummary.append(c.symbol);
            double r = CurrencyRates.rateBdt(this, c.symbol);
            if (!c.symbol.equals("BDT") && r > 0)
                curSummary.append(" ").append(money(r));
        }
        settingRow(cur, "💱", t("মুদ্রা সাজান (Currencies)", "Manage Currencies"),
                curSummary.toString(), "", () -> go("currencies"));
        toggleRow(cur, "🔄", t("নিজে থেকে দাম হালনাগাদ", "Auto-refresh prices"),
                t("অ্যাপ খুললে পুরোনো দাম নিজে থেকে হালনাগাদ হবে",
                        "Stale prices refresh on app open"),
                CurrencyRates.autoRefreshOn(this), () -> {
                    CurrencyRates.setAutoRefresh(this, !CurrencyRates.autoRefreshOn(this));
                    render();
                });

        // security
        LinearLayout sec = card(root);
        sec.addView(tv(t("🔐 সুরক্ষা (Security)", "🔐 Security"), 16, true, TEXT));
        settingRow(sec, "🔑", t("Password বদলান", "Change Password"),
                t("আগে পুরোনো Password লাগবে", "Current password required"), "",
                () -> { if (pinSet()) { unlocked = false; showLock("change_old"); }
                        else { unlocked = false; showLock("set1"); } });
        lockToggleRow(sec);
        toggleRow(sec, "👆", t("Fingerprint দিয়ে খুলুন", "Fingerprint unlock"),
                Build.VERSION.SDK_INT < 28
                        ? t("এই ফোনে Fingerprint সুবিধা নেই", "Not available on this phone")
                        : t("Password-এর পাশাপাশি Fingerprint-ও চলবে",
                                "Fingerprint works alongside your password"),
                sp().getBoolean("fingerprint_on", false), () -> {
                    boolean on = !sp().getBoolean("fingerprint_on", false);
                    if (on && !requireGold("Fingerprint দিয়ে খোলা", "Fingerprint unlock")) return;
                    sp().edit().putBoolean("fingerprint_on", on).apply();
                    if (on) toast(t("✅ Fingerprint চালু। পরেরবার খুললে চাইবে।",
                            "✅ Fingerprint on. It will be offered next open."));
                    render();
                });
        settingRow(sec, "🔒", t("এখনই Lock করুন", "Lock now"),
                t("Password দিয়ে সঙ্গে সঙ্গে বন্ধ করুন", "Lock immediately with password"),
                "", this::lockNow);
        int[] lockSecs = {0, 5, 10, 15, 30, 60, 300, 600};
        String[] lockLabels = {t("কখনো নয় — সময় বসানো নেই", "Never — no time set"),
                t("সঙ্গে সঙ্গে", "Immediately"),
                bnNum("5") + t(" সেকেন্ড", " seconds"), bnNum("10") + t(" সেকেন্ড", " seconds"),
                bnNum("15") + t(" সেকেন্ড", " seconds"), bnNum("30") + t(" সেকেন্ড", " seconds"),
                bnNum("1") + t(" মিনিট", " minute"), bnNum("5") + t(" মিনিট", " minutes"),
                bnNum("10") + t(" মিনিট", " minutes"),
                t("✏️ অন্যান্য (Custom)", "✏️ Other (Custom)")};
        int lockSel = 0; // no time set = never auto-lock
        if (sp().contains("lock_after_sec")) {
            lockSel = lockLabels.length - 1;
            for (int i = 0; i < lockSecs.length; i++)
                if (lockSecs[i] == sp().getInt("lock_after_sec", 60)) lockSel = i + 1;
        }
        final int lockSelF = lockSel;
        settingRow(sec, "⏱️", t("কতক্ষণ বাইরে থাকলে Lock হবে", "Auto-lock after"),
                t("অ্যাপ থেকে বেরিয়ে থাকলে এই সময় পর Password চাইবে",
                        "Password required after this long in background"),
                lockAfterLabel(),
                () -> showPicker(t("Lock-এর সময় বেছে নিন", "Choose auto-lock time"),
                        lockLabels, lockSelF, idx -> {
                            if (idx == 0) {
                                sp().edit().remove("lock_after_sec").apply();
                                render();
                            } else if (idx == lockSecs.length + 1) {
                                inputDialogChecked(t("✏️ অন্যান্য — কত সেকেন্ড পর Lock হবে",
                                                "✏️ Other — seconds before lock"),
                                        String.valueOf(sp().getInt("lock_after_sec", 0)),
                                        true, val -> {
                                            int secVal = parseIntSafe(val.trim(), -1);
                                            if (secVal < 0)
                                                return t("ঠিক সংখ্যা লিখুন (০ বা বেশি)।",
                                                        "Enter a valid number (0 or more).");
                                            sp().edit().putInt("lock_after_sec", secVal).apply();
                                            render();
                                            return null;
                                        });
                            } else {
                                sp().edit().putInt("lock_after_sec", lockSecs[idx - 1]).apply();
                                render();
                            }
                        }));

        // reminders
        LinearLayout rem = card(root);
        rem.addView(tv(t("⏰ Reminder", "⏰ Reminders"), 16, true, TEXT));
        toggleRow(rem, "🔔", t("বিলের Reminder", "Bill reminders"),
                t("মাসিক বিলের তারিখের আগে ও পার হলে, আর দেনার মেয়াদের আগে জানাবে",
                        "Alerts before monthly bill dates, after they pass until paid, and before debts are due"),
                Prefs.notifBills(this), () -> {
                    boolean on = !Prefs.notifBills(this);
                    sp().edit().putBoolean("notif_bills", on).apply();
                    if (on) maybeAskNotifPermission();
                    try { ReminderReceiver.scheduleAll(this); } catch (Exception ignored) {}
                    render();
                });
        toggleRow(rem, "📊", t("সাপ্তাহিক/মাসিক সারাংশ", "Weekly/monthly summary"),
                t("সপ্তাহ আর মাস শেষে আয়-খরচের সারাংশ Notification-এ আসবে",
                        "Income/expense summary at week & month end"),
                sp().getBoolean("remind_summary", true), () -> {
                    boolean on = !sp().getBoolean("remind_summary", true);
                    sp().edit().putBoolean("remind_summary", on).apply();
                    if (on) maybeAskNotifPermission();
                    try { ReminderReceiver.scheduleAll(this); } catch (Exception ignored) {}
                    render();
                });
        int summaryHour = sp().getInt("summary_hour", 21);
        if (summaryHour < 0 || summaryHour > 23) summaryHour = 21;
        final int summaryHourF = summaryHour;
        settingRow(rem, "🕘", t("দৈনিক সারাংশের সময়", "Daily summary time"),
                t("প্রতিদিন এই সময়ে সারাংশ আসবে", "Summary arrives at this time daily"),
                hourLabel12(summaryHourF),
                () -> {
                    String[] hours = new String[24];
                    for (int i = 0; i < 24; i++) hours[i] = hourLabel12(i);
                    showPicker(t("সময় বেছে নিন", "Choose time"), hours,
                            summaryHourF, idx -> {
                                sp().edit().putInt("summary_hour", idx).apply();
                                try { ReminderReceiver.scheduleAll(this); }
                                catch (Exception ignored) {}
                                render();
                            });
                });
        toggleRow(rem, "🔔", t("দৈনিক সারাংশ Notification", "Daily summary notification"),
                t("প্রতিদিন রাতে আজকের খরচ জানাবে", "Tonight's spending summary daily"),
                Prefs.notifSummary(this), () -> {
                    boolean on = !Prefs.notifSummary(this);
                    sp().edit().putBoolean("notif_summary", on).apply();
                    if (on) maybeAskNotifPermission();
                    try { ReminderReceiver.scheduleAll(this); } catch (Exception ignored) {}
                    render();
                });
        // Exact-alarm permission (Android 12+): reminders on the minute.
        boolean exactOk = ReminderReceiver.canExact(this);
        settingRow(rem, "⏰", t("ঠিক সময়ে Reminder (Exact Alarm)",
                        "On-time reminders (exact alarm)"),
                exactOk
                        ? t("চালু আছে ✓ বিল ও সারাংশ ঠিক সময়েই আসবে",
                                "On ✓ bills & summary arrive exactly on time")
                        : t("বন্ধ আছে — Reminder কয়েক মিনিট দেরি হতে পারে। চাপ দিয়ে অনুমতি দিন",
                                "Off — reminders may be a few minutes late. Tap to allow"),
                exactOk ? t("চালু ✓", "On ✓") : t("অনুমতি দিন", "Allow"),
                () -> {
                    if (ReminderReceiver.canExact(this)) {
                        toast(t("✅ Exact Alarm চালু আছে।", "✅ Exact alarm is on."));
                        return;
                    }
                    try {
                        Intent i2 = new Intent(
                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:" + getPackageName()));
                        externalIntent = true;
                        startActivity(i2);
                    } catch (Exception e) {
                        externalIntent = false;
                        toastLong(t("ফোনের Settings → Apps → My Expense → Alarms & reminders থেকে অনুমতি দিন।",
                                "Allow it in Settings → Apps → My Expense → Alarms & reminders."));
                    }
                });

        // more options (v1.1)
        LinearLayout more = card(root);
        more.addView(tv(t("⚙️ আরও অপশন", "⚙️ More Options"), 16, true, TEXT));
        String[] accentKeys = {"gold", "green", "blue", "purple", "orange", "pink", "custom"};
        String[] accentLabels = {t("🟡 সোনালি (Gold)", "🟡 Gold"),
                t("🟢 সবুজ (Green)", "🟢 Green"), t("🔵 নীল (Blue)", "🔵 Blue"),
                t("🟣 বেগুনি (Purple)", "🟣 Purple"), t("🟠 কমলা (Orange)", "🟠 Orange"),
                t("🌸 গোলাপি (Pink)", "🌸 Pink"),
                t("✏️ অন্যান্য (Custom)", "✏️ Other (Custom)")};
        int accSel = 0;
        for (int i = 0; i < accentKeys.length; i++)
            if (accentKeys[i].equals(Prefs.accent(this))
                    || (accentKeys[i].equals("custom")
                            && Prefs.accent(this).startsWith("custom:"))) accSel = i;
        final int accSelF = accSel;
        settingRow(more, "🎨", t("Accent Color", "Accent Color"),
                t("বাটন আর highlight-এর রঙ", "Buttons & highlight colour"),
                accentLabels[accSelF],
                () -> showPicker(t("Accent Color বেছে নিন", "Choose accent colour"),
                        accentLabels, accSelF, idx -> {
                            if (accentKeys[idx].equals("custom")) {
                                inputDialogChecked(t("✏️ অন্যান্য — রঙের Hex code লিখুন",
                                                "✏️ Other — write a colour hex code"),
                                        Prefs.accent(this).startsWith("custom:")
                                                ? Prefs.accent(this).substring(7) : "#22C55E",
                                        false, val -> {
                                            String hex = val.trim();
                                            if (!hex.startsWith("#")) hex = "#" + hex;
                                            try { Color.parseColor(hex); }
                                            catch (Exception e) {
                                                return t("Hex code ঠিক নয়। যেমন: #22C55E",
                                                        "Invalid hex. Example: #22C55E");
                                            }
                                            Prefs.setAccent(this, "custom:" + hex);
                                            uiCacheKey = "";
                                            render();
                                            return null;
                                        });
                                return;
                            }
                            if (accentKeys[idx].equals("gold") && !isGold()
                                    && !Prefs.accent(this).equals("gold")) {
                                requireGold("সোনালি theme/icon রঙ", "Gold theme/icon accents");
                                return;
                            }
                            Prefs.setAccent(this, accentKeys[idx]);
                            uiCacheKey = "";
                            render();
                        }));
        settingRow(more, "📅", t("মাস শুরুর তারিখ", "Month start date"),
                t("বেতনের দিন থেকে মাস গুনতে চাইলে", "Count months from payday"),
                bnNum(String.valueOf(monthStartDay())),
                () -> inputDialogChecked(t("মাস শুরুর তারিখ (১–২৮)", "Month start day (1-28)"),
                        String.valueOf(monthStartDay()), true, v -> {
                            int d = parseIntSafe(v, 0);
                            if (d < 1 || d > 28)
                                return t("১ থেকে ২৮-এর মধ্যে দিন।", "Enter 1 to 28.");
                            sp().edit().putInt("month_start_day", d).apply();
                            budgetMonth = ""; calMonth = "";
                            reportMonth = ""; histMonth = "";
                            render();
                            return null;
                        }));
        settingRow(more, "🗓️", t("সপ্তাহ শুরুর দিন", "Week start day"),
                t("সাপ্তাহিক Analysis ও Calendar এই দিন থেকে শুরু হবে",
                        "Weekly analysis & calendar start from this day"),
                weekDayName(weekStartDay(), true),
                () -> {
                    String[] days = new String[7];
                    for (int i = 0; i < 7; i++) days[i] = weekDayName(i + 1, true);
                    showPicker(t("সপ্তাহ কোন দিন থেকে শুরু হবে?",
                                    "Which day does your week start?"),
                            days, weekStartDay() - 1, idx -> {
                                sp().edit().putInt("week_start_day", idx + 1).apply();
                                render();
                            });
                });
        settingRow(more, "🏖️", t("সাপ্তাহিক ছুটি", "Weekly holidays"),
                t("একাধিক দিন বেছে নেওয়া যাবে — Calendar ও সাপ্তাহিক Analysis-এ চিহ্নিত থাকবে",
                        "Pick multiple days — marked in Calendar & weekly analysis"),
                weeklyHolidaysLabel(), this::pickWeeklyHolidays);
        settingRow(more, "💱", t("প্রধান মুদ্রা (Main Currency)", "Main Currency"),
                t("হিসাবের মূল মুদ্রা", "Base currency for totals"),
                Prefs.currency(this), this::pickMainCurrency);
        toggleRow(more, "🔢", t("English সংখ্যা", "English digits"),
                t("বাংলা মোডেও 123 সংখ্যা দেখাবে", "Show 123 digits even in Bangla mode"),
                sp().getBoolean("digits_en", false), () -> {
                    sp().edit().putBoolean("digits_en",
                            !sp().getBoolean("digits_en", false)).apply();
                    render();
                });
        toggleRow(more, "🗓️", t("English তারিখ", "English dates"),
                t("তারিখ English-এ দেখাবে", "Show dates in English"),
                sp().getBoolean("date_en", false), () -> {
                    sp().edit().putBoolean("date_en",
                            !sp().getBoolean("date_en", false)).apply();
                    render();
                });
        toggleRow(more, "🙈", t("গোপন Mode (Balance লুকানো)", "Privacy mode (hide balance)"),
                t("Balance •••• দেখাবে, Est. Total Value কার্ডের চোখের icon-এ চাপ দিলে দেখা যাবে",
                        "Balances show as ••••; tap the eye on the Est. Total Value card to reveal"),
                sp().getBoolean("privacy_mode", false), () -> {
                    boolean on = !sp().getBoolean("privacy_mode", false);
                    if (on && !requireGold("গোপন Mode", "Privacy mode")) return;
                    sp().edit().putBoolean("privacy_mode", on).apply();
                    balanceRevealed = false;
                    render();
                });
        toggleRow(more, "🔊", t("শব্দ ও কম্পন", "Sound & vibration"),
                t("হিসাব যোগ করলে ছোট শব্দ ও কম্পন", "Small beep & vibration on add"),
                sp().getBoolean("sound_vibrate", false), () -> {
                    sp().edit().putBoolean("sound_vibrate",
                            !sp().getBoolean("sound_vibrate", false)).apply();
                    render();
                });
        String[] widgetKeys = {"expense", "balance", "both"};
        String[] widgetLabels = {t("এ মাসের খরচ", "This month's expense"),
                t("মোট Balance", "Total balance"), t("দুটোই", "Both")};
        int wSel = 0;
        for (int i = 0; i < widgetKeys.length; i++)
            if (widgetKeys[i].equals(sp().getString("widget_type", "expense"))) wSel = i;
        final int wSelF = wSel;
        settingRow(more, "🧩", t("Widget-এর ধরন", "Widget type"),
                t("Home screen widget-এ কী দেখাবে", "What the home widget shows"),
                widgetLabels[wSelF],
                () -> showPicker(t("Widget-এর ধরন", "Widget type"), widgetLabels, wSelF,
                        idx -> {
                            if (!widgetKeys[idx].equals("expense")
                                    && !requireGold("Widget-এর সব ধরন", "All widget types")) return;
                            sp().edit().putString("widget_type", widgetKeys[idx]).apply();
                            try { ExpenseWidget.updateAll(this); } catch (Exception ignored) {}
                            render();
                        }));
        settingRow(more, "💰", t("সঞ্চয় (Savings)", "Savings"),
                t("মাসিক লক্ষ্য, streak, graph, জরুরি তহবিল",
                        "Monthly goal, streak, graph, emergency fund"),
                "", () -> go("savings"));
        settingRow(more, "🗑️", t("সব তথ্য মুছে ফেলুন", "Delete all data"),
                t("Password লাগবে — ফিরিয়ে আনা যাবে না",
                        "Password required — cannot be undone"),
                "", () -> {
                    Runnable confirmWipe = () -> confirmDialog(
                            t("সব তথ্য মুছবেন?", "Delete all data?"),
                            t("সব হিসাব, খাতা, খাত, Budget, লক্ষ্য, দেনা, রসিদের ছবি, নাম-ছবি, নিজের মুদ্রা — সব মুছে যাবে। শুধু Password আর Gold Member activation থাকবে। Backup না থাকলে ফিরিয়ে আনা যাবে না।",
                                    "Everything goes: entries, accounts, categories, budgets, goals, debts, receipt photos, name/photo, custom currencies. Only your password and Gold activation stay. No backup = no way back."),
                            this::wipeAllData);
                    if (pinSet()) verifyPasswordThen(
                            t("নিশ্চিত করতে Password দিন", "Enter password to confirm"),
                            confirmWipe);
                    else confirmWipe.run(); // no password set: confirm only
                });

        // backup
        LinearLayout bk = card(root);
        bk.addView(tv(t("💾 Backup", "💾 Backup"), 16, true, TEXT));
        gap(bk, 4);
        bk.addView(tv(t("অ্যাপ মুছে ফেললে ফোনের তথ্যও মুছে যায়। Backup ফাইল আলাদা জায়গায় থাকলে সব ফিরিয়ে আনা যায়।",
                "Uninstalling deletes app data. A backup file kept separately restores everything."),
                12, false, MUTED));
        settingRow(bk, "💾", t("Backup বের করুন (Export)", "Export Backup"),
                t("সব হিসাব ফাইলে সেভ করুন", "Save all data to a file"), "",
                this::exportBackup);
        settingRow(bk, "🔐", t("Password দিয়ে Encrypted Backup", "Encrypted Backup (password)"),
                t("Password ছাড়া কেউ Backup পড়তে পারবে না", "Nobody can read it without the password"), "",
                this::exportEncryptedBackup);
        settingRow(bk, "📂", t("Backup ফিরিয়ে আনুন (Import)", "Import Backup"),
                t("আগের Backup ফাইল থেকে হিসাব ফেরত আনুন", "Restore from a backup file"),
                "", this::importBackup);
        addAutoBackupReloadRow(bk);
        boolean bkFolderSet = !BackupUtil.autoBackupFolder(this).isEmpty();
        settingRow(bk, "📁", t("File Manager Folder", "File Manager Folder"),
                t("ফোনের File Manager থেকে একবার Folder বেছে দিন — অনুমতি একবারই, তারপর আর জিজ্ঞেস করবে না",
                        "Pick a folder once from the phone File Manager — permission once, never asked again"),
                BackupUtil.SOURCE_FILE.equals(BackupUtil.autoBackupSource(this))
                        ? t("বসানো আছে ✓", "Set ✓") : "",
                () -> pickAutoBackupFolder(BackupUtil.SOURCE_FILE));
        settingRow(bk, "☁️", t("Google Drive Folder", "Google Drive Folder"),
                t("Google Drive থেকে একবার Folder বেছে দিন — অনুমতি একবারই, তারপর আর জিজ্ঞেস করবে না",
                        "Pick a folder once from Google Drive — permission once, never asked again"),
                BackupUtil.SOURCE_DRIVE.equals(BackupUtil.autoBackupSource(this))
                        ? t("বসানো আছে ✓", "Set ✓") : "",
                () -> pickAutoBackupFolder(BackupUtil.SOURCE_DRIVE));
        if (bkFolderSet) {
            toggleRow(bk, "🔄", t("Auto Backup চালু", "Auto Backup on"),
                    t("প্রতিদিন রাত ৯টায় (বাংলাদেশ সময়) নিজে থেকে Backup হবে — অ্যাপ বন্ধ থাকলেও, কোনো Notification আসবে না",
                            "Backs up daily at 9:00 pm Bangladesh time, even when the app is closed — no notification"),
                    BackupUtil.autoBackupOn(this), () -> {
                        BackupUtil.setAutoBackupOn(this, !BackupUtil.autoBackupOn(this));
                        render();
                    });
            gap(bk, 8);
            LinearLayout bkBtns = row();
            Button changeBtn = btn(t("🗂️ Change Folder", "🗂️ Change Folder"), false);
            changeBtn.setOnClickListener(v -> pickAutoBackupFolder());
            bkBtns.addView(changeBtn, lpWeight());
            gapH(bkBtns, 8);
            Button refreshBtn = btn(t("🔄 Refresh", "🔄 Refresh"), false);
            refreshBtn.setOnClickListener(v -> reloadAutoBackup());
            bkBtns.addView(refreshBtn, lpWeight());
            gapH(bkBtns, 8);
            Button restoreBtn = btn(t("↩️ Restore", "↩️ Restore"), true);
            restoreBtn.setOnClickListener(v -> restoreFromAutoBackupFolder());
            bkBtns.addView(restoreBtn, lpWeight());
            bk.addView(bkBtns, lpW());
        }
        if (BackupUtil.autoBackupNeedsAttention(this)) {
            gap(bk, 8);
            LinearLayout warn = row();
            warn.setBackground(roundBg(Color.parseColor(themeDark ? "#3B2F0B" : "#FEF3C7"),
                    AMBER, 14));
            pad(warn, 12, 10, 12, 10);
            warn.addView(tv(t("⚠️ Auto Backup লেখা যাচ্ছে না — Folder মুছে গেছে বা অনুমতি হারিয়ে গেছে। আবার Folder বেছে দিন।",
                    "⚠️ Auto Backup cannot write — the folder is gone or permission was lost. Pick the folder again."),
                    12.5f, true, TEXT), lpWeight());
            Button fix = btn(t("ঠিক করুন", "Fix"), true);
            fix.setOnClickListener(v -> pickAutoBackupFolder());
            warn.addView(fix);
            bk.addView(warn, lpW());
        }

        // app update
        LinearLayout u = card(root);
        LinearLayout uh = row();
        uh.addView(tv("🔄", 17, false, TEXT));
        gapH(uh, 9);
        LinearLayout um = col();
        um.addView(tv("App Update", 16, true, TEXT));
        um.addView(tv(t("নতুন version এলে এখান থেকে জানা যাবে। হিসাব সবসময় offline, internet শুধু Update আর মুদ্রার দামের জন্য।",
                "Internet is only for update checks and currency prices. Your data stays offline."),
                11.5f, false, MUTED));
        uh.addView(um, lpWeight());
        u.addView(uh);
        gap(u, 9);
        long lastCheck = sp().getLong("update_last_check", 0);
        String latest = sp().getString("update_latest", "");
        String status;
        if (lastCheck == 0)
            status = t("এখনো Update চেক করা হয়নি।", "Not checked yet.");
        else
            status = t("শেষ চেক: ", "Last checked: ")
                    + new SimpleDateFormat("d MMM, h:mm a", Locale.ENGLISH)
                            .format(new Date(lastCheck))
                    + (latest.isEmpty() ? "" : " • Latest: " + latest)
                    + (UpdateChecker.isNewer(this, latest)
                            ? t(" • নতুন Update আছে!", " • Update available!")
                            : t(" • আপনি সর্বশেষ version-এ আছেন।",
                                    " • You are on the latest version."));
        u.addView(tv(t("বর্তমান Version: ", "Current version: ") + appVersion(),
                12.5f, true, TEXT));
        gap(u, 3);
        u.addView(tv(status, 12, false, MUTED));
        long lastErrAt = sp().getLong("update_last_error_time", 0);
        String lastErr = sp().getString("update_last_error", "");
        if (lastErrAt > lastCheck && lastErr != null && !lastErr.isEmpty()) {
            gap(u, 3);
            u.addView(tv(t("শেষ চেষ্টায় সমস্যা: ", "Last attempt problem: ")
                    + (lastErr.length() > 110
                            ? lastErr.substring(0, 110) + "…" : lastErr),
                    11.5f, false, AMBER));
        }
        if (!UpdateChecker.notificationsAllowed(this)) {
            gap(u, 8);
            LinearLayout warn = row();
            warn.setBackground(roundBg(
                    Color.parseColor(themeDark ? "#3B2F0B" : "#FEF3C7"),
                    AMBER, 14));
            pad(warn, 12, 10, 12, 10);
            warn.addView(tv(t("🔔 Notification বন্ধ আছে — নতুন version এলে খবর পাবেন না।",
                    "🔔 Notifications are off — you will not be told about new versions."),
                    12.5f, true, TEXT), lpWeight());
            Button fix = btn(t("চালু করুন", "Turn on"), true);
            fix.setOnClickListener(v -> maybeAskNotifPermission());
            warn.addView(fix);
            u.addView(warn, lpW());
        }
        gap(u, 10);
        Button check = btn(t("🔄 নতুন Version আছে কিনা দেখুন", "🔄 Check for a new version"), true);
        check.setOnClickListener(v -> doUpdateCheck());
        u.addView(check, lpW());
        gap(u, 6);
        toggleRow(u, "⏰", t("নিজে থেকে Update খুঁজবে", "Look for updates automatically"),
                t("চালু থাকলে অ্যাপ খুললেই আর প্রায় প্রতি ১৫ মিনিটে background-এ নতুন version খুঁজে notification ও popup-এ জানাবে",
                        "When on, checks on open and about every 15 minutes in the background, then tells you by notification and popup"),
                UpdateChecker.autoUpdateOn(this), () -> {
                    boolean turnOn = !UpdateChecker.autoUpdateOn(this);
                    UpdateChecker.setAutoUpdate(this, turnOn);
                    render();
                    if (turnOn) {
                        maybeAutoUpdateCheck(true);
                        handler.postDelayed(
                                this::maybeAskUpdateNotifPermissionOnce, 900);
                    }
                });
        settingRow(u, "✋", t("এই Version-এই থাকুন", "Stay on this version"),
                UpdateChecker.stayOn(this)
                        ? t("বর্তমান version-এই থাকবেন, Update-এর খবর দেখাবে না",
                                "Staying on current version; update alerts off")
                        : t("Update এলে কী করবেন, বেছে নিন", "Choose what happens when an update arrives"),
                UpdateChecker.stayOn(this) ? "ON" : "OFF", this::stayDialog);

        // privacy / about / features / developer / bug report
        LinearLayout pa = card(root);
        settingRow(pa, "🔒", "Privacy",
                t("তথ্য থাকে শুধু আপনার ফোনে", "Data stays only on your phone"),
                expandPrivacy ? "▾" : "▸",
                () -> { expandPrivacy = !expandPrivacy; render(); });
        if (expandPrivacy) {
            pa.addView(tv(t("আপনার হিসাব, খাতা আর Profile শুধু এই ফোনেই থাকে। কোনো server-এ যায় না, account লাগে না, বিজ্ঞাপন বা tracking নেই। Internet শুধু Update চেক আর মুদ্রার লাইভ দামের জন্য।",
                    "Your entries, accounts and profile stay only on this phone. No server, no account, no ads, no tracking. Internet is only for update checks and live currency prices."),
                    12.5f, false, MUTED));
            gap(pa, 6);
        }
        settingRow(pa, "ℹ️", "About", t("অ্যাপটা কী কাজে লাগে", "What this app is for"),
                expandAbout ? "▾" : "▸",
                () -> { expandAbout = !expandAbout; render(); });
        if (expandAbout) {
            pa.addView(tv("My Expense Version " + appVersion() + " — "
                    + t("প্রতিদিনের আয়-খরচ, Budget, বিল, সঞ্চয়, পাওনা-দেনা আর যাকাত হিসাব করে, সম্পূর্ণ offline।",
                            "daily income & expense, budgets, bills, savings, debts and zakat, fully offline."),
                    12.5f, false, MUTED));
            gap(pa, 6);
        }
        settingRow(pa, "🌟", t("সব Feature", "All Features"),
                t("এই অ্যাপে কী কী আছে, সহজ ভাষায়", "Everything this app can do"),
                "", () -> go("features"));
        settingRow(pa, "📜", t("Privacy Policy (পুরোটা পড়ুন)", "Privacy Policy (read in full)"),
                "", "", () -> go("privacy"));
        settingRow(pa, "👨‍💻", "Developer Info", t("কার তৈরি এই অ্যাপ", "Who built this app"),
                "", () -> go("developer"));
        settingRow(pa, "✉️", t("যোগাযোগ / Bug Report", "Contact / Bug Report"),
                t("সমস্যা পেলে Email করে জানান", "Email us if you find a problem"),
                "", this::contactBugReport);
        TextView foot = tv("My Expense v" + appVersion() + " • "
                + t("হিসাব রাখুন সহজে, খরচ থাকুক নিয়ন্ত্রণে", "Track easily, spend wisely"),
                10.5f, false, MUTED);
        foot.setGravity(Gravity.CENTER);
        root.addView(foot);
    }
    void stayDialog() {
        boolean stay = UpdateChecker.stayOn(this);
        messageDialog(t("🔄 Stay — এই version-এই থাকুন", "🔄 Stay on this version"),
                t("বর্তমান version-এই থাকতে চাইলে Update-এর খবর আর দেখাবে না। পরে যেকোনো সময় \"Check For Updates\" চেপে নিজে চেক করতে পারবেন।",
                        "Staying on the current version turns off update alerts. You can still check manually any time."),
                stay ? t("Update-এর খবর চালু করুন", "Turn update alerts on")
                        : t("বর্তমান version-এই থাকুন", "Stay on current version"),
                () -> {
                    UpdateChecker.setStay(this, !stay);
                    render();
                    if (stay) maybeAutoUpdateCheck(true);
                },
                t("বাতিল", "Cancel"));
    }
    boolean notifPermissionMissing() {
        return Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED;
    }
    void openNotificationSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            externalIntent = true;
            startActivity(i);
        } catch (Exception e) {
            try {
                externalIntent = true;
                startActivity(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {}
        }
    }
    /** Ask for the notification permission, or open system settings
     *  when it can no longer be asked for / the channel is blocked.
     *  (The old flow only asked from reminder toggles, so update
     *  notifications silently never arrived on Android 13+.) */
    void requestNotifPermissionOrSettings() {
        if (notifPermissionMissing()) {
            boolean askedBefore =
                    sp().getBoolean("notif_permission_requested", false);
            if (askedBefore && Build.VERSION.SDK_INT >= 33
                    && !shouldShowRequestPermissionRationale(
                            Manifest.permission.POST_NOTIFICATIONS)) {
                openNotificationSettings(); // permanently denied
                return;
            }
            sp().edit().putBoolean("notif_permission_requested", true).apply();
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, 8);
        } else if (!UpdateChecker.notificationsAllowed(this)) {
            openNotificationSettings(); // channel/app notifications off
        }
    }
    void maybeAskNotifPermission() {
        if (UpdateChecker.notificationsAllowed(this)) return;
        messageDialog(t("🔔 Notification চালু করুন", "🔔 Enable notifications"),
                t("নতুন version, বিল, Budget আর সারাংশের খবর জানাতে Notification permission লাগবে। পরের ধাপে ফোন জিজ্ঞেস করলে Allow চাপুন।",
                        "New-version, bill, budget and summary alerts need the Notification permission. Tap Allow on the next screen."),
                t("ঠিক আছে, চালু করুন", "OK, enable"),
                () -> requestNotifPermissionOrSettings(),
                t("এখন না", "Not now"));
    }
    /** One contextual ask after entering the app (v2.7), only while
     *  auto-check is ON and notifications cannot be shown. The
     *  Settings App Update card keeps a permanent Turn-on button. */
    void maybeAskUpdateNotifPermissionOnce() {
        if (!resumed || !splashDone || !unlocked || introShowing
                || updateSheetShowing) return;
        if (!UpdateChecker.autoCheckOn(this)) return;
        if (UpdateChecker.notificationsAllowed(this)) return;
        if (sp().getBoolean("update_notif_prompt_v27", false)) return;
        // A pending popup takes priority; ask on a later open.
        if (UpdateChecker.shouldShowPendingPopup(this)) return;
        sp().edit().putBoolean("update_notif_prompt_v27", true).apply();
        maybeAskNotifPermission();
    }

    /** v1.9 truly delete all user data: every table, receipt/report/
     *  cache files, and prefs (name, photo, currencies, rates, auto-
     *  backup folder...). Kept only: password, Gold activation, and
     *  language/theme/text-size preferences. */
    void wipeAllData() {
        try { BackupUtil.clearAutoBackupFolder(this); } catch (Exception ignored) {}
        db().resetAll();
        for (String dirName : new String[]{"receipts", "reports"}) {
            File dir = new File(getFilesDir(), dirName);
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) {
                try { f.delete(); } catch (Exception ignored) {}
            }
            try { dir.delete(); } catch (Exception ignored) {}
        }
        File[] cache = getCacheDir().listFiles();
        if (cache != null) for (File f : cache) {
            try { f.delete(); } catch (Exception ignored) {}
        }
        java.util.Map<String, ?> all = sp().getAll();
        SharedPreferences.Editor ed = sp().edit().clear();
        for (String k : new String[]{"pin_hash", "pin_salt", "lock_enabled",
                "gold_email", "gold_username", "username", "gold_code",
                "lang", "appearance", "textsize",
                "intro_seen"}) {
            Object v = all.get(k);
            if (v instanceof String) ed.putString(k, (String) v);
            else if (v instanceof Boolean) ed.putBoolean(k, (Boolean) v);
        }
        ed.apply();
        balanceRevealed = false;
        dismissUndo();
        dismissOpenDialogs();
        drawerOpen = false; drawerOverlay = null;
        histQuery = ""; histFilter = "all"; histMonth = "";
        analysisTab = "month";
        budgetMonth = ""; calMonth = ""; reportMonth = "";
        searchQuery = "";
        fType = "expense"; fExpr = ""; fNote = ""; fMember = "";
        fDate = today(); editTxnId = 0; fLoaded = false;
        fCurrency = "BDT"; fRate = ""; fReceipt = "";
        fCustomCategory = ""; fCategoryId = 0; fAccountId = 0;
        fToAccountId = 0; fToExpr = ""; fToEdited = false;
        pendingQuickAdd = false; pendingOpenUpdate = false;
        pendingOpenNotifs = false; pendingOpenRecurring = false;
        pendingBackupPassword = "";
        updateDismissedVersion = ""; updateSheetShowing = false;
        balanceCache = null; monthSavingsCache.clear();
        brandCache.clear(); pickerAccountsCache = null;
        avatarCacheBmp = null; avatarCacheUri = "";
        catTab = "expense"; debtTab = "borrowed";
        expandPrivacy = false; expandAbout = false;
        uiCacheKey = "";
        stack.clear(); screen = "home"; param = "";
        try { ExpenseWidget.updateAll(this); } catch (Exception ignored) {}
        try { ReminderReceiver.scheduleAll(this); } catch (Exception ignored) {}
        toastLong(t("✅ সব তথ্য মোছা হয়েছে।",
                "✅ All data deleted."));
        render();
    }

    // ---------- backup flows ----------
    void exportBackup() {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json");
        i.putExtra(Intent.EXTRA_TITLE, BackupUtil.suggestedBackupName());
        externalIntent = true;
        try { startActivityForResult(i, REQ_EXPORT); }
        catch (Exception e) {
            externalIntent = false;
            toast(t("ফাইল সেভ করা যাচ্ছে না।", "Cannot save file."));
        }
    }
    void exportEncryptedBackup() {
        LinearLayout box = col(); pad(box, 20, 8, 20, 0);
        box.addView(tv(t("এই Password দিয়ে Backup ফাইল lock হবে। Password ভুলে গেলে Backup আর খোলা যাবে না — নিরাপদ জায়গায় লিখে রাখুন।",
                "This password locks the backup file. If you forget it, the backup cannot be opened — keep it somewhere safe."),
                12.5f, false, MUTED));
        gap(box, 10);
        fieldLabel(box, t("Backup Password (কমপক্ষে ৬ অক্ষর)", "Backup password (at least 6 characters)"));
        EditText pw = input(t("Password লিখুন", "Enter password"), "", false);
        pw.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(pw, lpW());
        gap(box, 10);
        fieldLabel(box, t("আবার একই Password", "Same password again"));
        EditText pw2 = input(t("আবার লিখুন", "Enter again"), "", false);
        pw2.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(pw2, lpW());
        TextView err = tv("", 12.5f, true, RED);
        err.setVisibility(View.GONE);
        gap(box, 8); box.addView(err, lpW());
        AppDialog dlg = appDialog(t("🔐 Encrypted Backup", "🔐 Encrypted Backup"),
                box,
                t("ফাইল সেভ করুন", "Save file"), null,
                t("বাতিল", "Cancel"), null, null, null);
        dlg.positiveButton.setOnClickListener(v -> {
            String p1 = pw.getText().toString();
            String p2 = pw2.getText().toString();
            String error = p1.length() < 6
                    ? t("Password কমপক্ষে ৬ অক্ষর হতে হবে।", "Password must be at least 6 characters.")
                    : !p1.equals(p2)
                    ? t("দুই Password মেলেনি।", "Passwords do not match.") : null;
            if (error != null) {
                err.setText("⚠️ " + error); err.setVisibility(View.VISIBLE);
                return;
            }
            pendingBackupPassword = p1;
            dlg.dismiss();
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("application/json");
            i.putExtra(Intent.EXTRA_TITLE,
                    BackupUtil.suggestedEncryptedBackupName());
            externalIntent = true;
            try { startActivityForResult(i, REQ_EXPORT_ENC); }
            catch (Exception e) {
                externalIntent = false;
                pendingBackupPassword = "";
                toast(t("ফাইল সেভ করা যাচ্ছে না।", "Cannot save file."));
            }
        });
    }
    void importBackup() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        externalIntent = true;
        try { startActivityForResult(i, REQ_IMPORT); }
        catch (Exception e) {
            externalIntent = false;
            toast(t("ফাইল খোলা যাচ্ছে না।", "Cannot open file."));
        }
    }
    /** Two folder options: File Manager or Google Drive. */
    void pickAutoBackupFolder() {
        showPicker(t("Backup Folder কোথায় রাখবেন?", "Where should backups go?"),
                new String[]{
                        t("📁 File Manager Folder", "📁 File Manager Folder"),
                        t("☁️ Google Drive Folder", "☁️ Google Drive Folder")},
                BackupUtil.SOURCE_DRIVE.equals(BackupUtil.autoBackupSource(this)) ? 1 : 0,
                idx -> pickAutoBackupFolder(idx == 1
                        ? BackupUtil.SOURCE_DRIVE : BackupUtil.SOURCE_FILE));
    }
    void pickAutoBackupFolder(String source) {
        if (BackupUtil.SOURCE_DRIVE.equals(source)) {
            if (!BackupUtil.isDriveAvailable(this)) {
                messageDialog(t("☁️ Google Drive", "☁️ Google Drive"),
                        t("এই ফোনে Google Drive অ্যাপ পাওয়া যাচ্ছে না, তাই Drive Folder বেছে নেওয়া যাবে না। Google Drive অ্যাপ ইনস্টল করে আবার চেষ্টা করুন, অথবা File Manager Folder বেছে নিন।",
                                "The Google Drive app was not found on this phone, so a Drive folder cannot be picked. Install Google Drive and try again, or pick a File Manager folder."),
                        t("ঠিক আছে", "OK"), null,
                        t("বাতিল", "Cancel"));
                return;
            }
            if (!BackupUtil.hasGrantedFolderFor(this, source)) {
                // First Drive pick: Android does not let an app force
                // the system picker into Drive or read Drive's roots
                // (MANAGE_DOCUMENTS is system-only), so say exactly
                // what to tap if the picker still opens elsewhere.
                // Once a Drive folder is picked, later taps open
                // straight inside Drive (real granted URI).
                messageDialog(t("☁️ Google Drive Folder", "☁️ Google Drive Folder"),
                        t("এখন Google Drive-এর Folder বাছাই খুলবে।\n\nযদি Folder বাছাই ফোনের File Manager-এ খোলে, তাহলে উপরের ☰ মেনু চেপে Google Drive বেছে নিন, তারপর Drive-এর ভেতর থেকে একটি Folder বেছে \"Use this folder\" চাপুন।\n\nএকবার বেছে দিলে এরপর থেকে Google Drive চাপলেই সরাসরি Drive-এর Folder-এ খুলবে।",
                                "The Google Drive folder picker will open now.\n\nIf it opens in the phone File Manager instead, tap the ☰ menu at the top, choose Google Drive, then pick a folder inside Drive and tap \"Use this folder\".\n\nAfter this first pick, tapping Google Drive will open straight inside Drive."),
                        t("☁️ Drive খুলুন", "☁️ Open Drive"),
                        () -> launchAutoBackupPicker(source),
                        t("বাতিল", "Cancel"));
                return;
            }
        }
        launchAutoBackupPicker(source);
    }
    void launchAutoBackupPicker(String source) {
        pendingBackupSource = source;
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        // Open the picker at the chosen place: the real granted
        // folder for this option when there is one (direct Drive /
        // File Manager opening), else a best-effort URI in the
        // provider's real ID format. See BackupUtil.initialUriFor.
        try {
            Uri initial = BackupUtil.initialUriFor(this, source);
            if (initial != null)
                i.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                        initial);
        } catch (Exception ignored) {}
        externalIntent = true;
        try { startActivityForResult(i, REQ_AUTO_FOLDER); }
        catch (Exception e) {
            externalIntent = false;
            pendingBackupSource = "";
            toast(t("Folder বেছে নেওয়া যাচ্ছে না।", "Cannot pick folder."));
        }
    }
    /** Folder picked; if it is not where the user tapped (Drive vs
     *  File Manager), warn and offer re-pick instead of silently
     *  backing up to the wrong place under the wrong label. */
    void onAutoBackupFolderPicked(Uri uri) {
        String wanted = pendingBackupSource;
        pendingBackupSource = "";
        String actual = BackupUtil.sourceForUri(uri);
        if (!wanted.isEmpty() && !wanted.equals(actual)) {
            boolean wantedDrive = BackupUtil.SOURCE_DRIVE.equals(wanted);
            messageDialog(t("⚠️ Folder-টা অন্য জায়গার", "⚠️ Folder is in another place"),
                    wantedDrive
                            ? t("আপনি Google Drive বেছেছিলেন, কিন্তু এই Folder-টা ফোনের File Manager-এ — Google Drive-এ নয়। এখানে Backup রাখলে তা Drive-এ যাবে না।\n\nআবার Drive থেকে বাছুন: Folder বাছাইয়ে উপরের ☰ মেনু চেপে Google Drive বেছে নিন।",
                                    "You chose Google Drive, but this folder is in the phone File Manager — not on Google Drive. Backups kept here will not go to Drive.\n\nPick from Drive again: in the picker, tap the ☰ menu at the top and choose Google Drive.")
                            : t("আপনি File Manager বেছেছিলেন, কিন্তু এই Folder-টা Google Drive-এ। এখানে Backup রাখলে তা Drive-এ যাবে, ফোনে নয়।",
                                    "You chose File Manager, but this folder is on Google Drive. Backups kept here will go to Drive, not the phone."),
                    wantedDrive
                            ? t("☁️ আবার Drive থেকে বাছুন", "☁️ Pick from Drive again")
                            : t("📁 আবার File Manager থেকে বাছুন", "📁 Pick from File Manager again"),
                    () -> launchAutoBackupPicker(wanted),
                    t("এই Folder-ই ব্যবহার করুন", "Use this folder anyway"),
                    () -> applyAutoBackupFolder(uri));
            return;
        }
        applyAutoBackupFolder(uri);
    }
    void applyAutoBackupFolder(Uri uri) {
        boolean ok = BackupUtil.setAutoBackupFolder(this, uri,
                BackupUtil.sourceForUri(uri));
        toastLong(ok
                ? t("✅ Auto Backup Folder বসানো হয়েছে। এখন থেকে নিজে Backup হবে।",
                        "✅ Auto Backup folder set. Backups will happen automatically.")
                : t("Folder বসানো যায়নি।", "Could not set folder."));
        if (ok) reloadAutoBackup();
        render();
    }
    /** Restore from a backup in the chosen folder (Yes/No confirm). */
    void restoreFromAutoBackupFolder() {
        if (BackupUtil.autoBackupFolder(this).isEmpty()) {
            pickAutoBackupFolder();
            return;
        }
        if (!BackupUtil.hasAutoBackupPermission(this)) {
            toastLong(t("⚠️ Folder-এর অনুমতি হারিয়ে গেছে — আবার Folder বেছে দিন।",
                    "⚠️ Folder permission was lost — pick the folder again."));
            pickAutoBackupFolder();
            return;
        }
        toast(t("Backup খোঁজা হচ্ছে…", "Looking for backups…"));
        new Thread(() -> {
            java.util.List<BackupUtil.AutoBackupFile> files =
                    BackupUtil.listAutoBackups(this);
            handler.post(() -> {
                if (files.isEmpty()) {
                    toastLong(t("এই Folder-এ এখনো কোনো Backup নেই।",
                            "No backup in this folder yet."));
                    return;
                }
                String[] labels = new String[files.size()];
                for (int i = 0; i < files.size(); i++) {
                    BackupUtil.AutoBackupFile f = files.get(i);
                    labels[i] = (i == 0 ? t("সবশেষ • ", "Latest • ") : "")
                            + f.name;
                }
                showPicker(t("কোন Backup ফিরিয়ে আনবেন?", "Restore which backup?"),
                        labels, 0, idx -> new Thread(() -> {
                            String text = BackupUtil.readUri(this, files.get(idx).uri);
                            handler.post(() -> handleImportText(text));
                        }).start());
            });
        }).start();
    }
    void addAutoBackupReloadRow(LinearLayout parent) {
        String folder = BackupUtil.autoBackupFolder(this);
        gap(parent, 10);
        LinearLayout line = row();
        LinearLayout mid = col();
        long lastAuto = BackupUtil.lastAutoBackup(this);
        mid.addView(tv("Auto Backup", 14, true, TEXT));
        String status;
        if (folder.isEmpty()) {
            status = t("Folder বসানো হয়নি — নিচে File Manager বা Google Drive থেকে একবার বেছে দিন, তারপর প্রতিদিন রাত ৯টায় নিজে Backup হবে।",
                    "No folder set — pick File Manager or Google Drive below once; then it backs up daily at 9:00 pm by itself.");
        } else {
            String src = BackupUtil.SOURCE_DRIVE.equals(BackupUtil.autoBackupSource(this))
                    ? "Google Drive" : "File Manager";
            String name = BackupUtil.autoBackupFolderName(this);
            status = src + (name.isEmpty() ? "" : " • " + name) + "\n"
                    + (lastAuto > 0
                            ? t("শেষ Backup: ", "Last backup: ")
                                    + new SimpleDateFormat("d MMM yyyy, h:mm a", Locale.ENGLISH)
                                            .format(new Date(lastAuto))
                            : t("এখনো Backup হয়নি।", "No backup yet."))
                    + "\n" + t("পরের Auto Backup: আজ/কাল রাত ৯টা (বাংলাদেশ সময়)",
                            "Next auto backup: 9:00 pm Bangladesh time")
                    + (BackupUtil.autoBackupNeedsAttention(this)
                            ? t("\n⚠️ সমস্যা হয়েছে — নিচের সতর্কবার্তা দেখুন",
                                    "\n⚠️ Needs attention — see the warning below") : "");
        }
        mid.addView(tv(status, 11.5f, false, MUTED));
        line.addView(mid, lpWeight());
        Button reload = btn("🔄", false);
        reload.setContentDescription(t("এখনই আবার Backup নিন (Refresh)", "Back up again now (Refresh)"));
        reload.setOnClickListener(v -> reloadAutoBackup());
        line.addView(reload);
        parent.addView(line, lpW());
    }
    void reloadAutoBackup() {
        if (BackupUtil.autoBackupFolder(this).isEmpty()) {
            messageDialog(t("💾 Auto Backup Folder", "💾 Auto Backup Folder"),
                    t("File Manager বা Google Drive থেকে একবার Folder বেছে দিন। এরপর প্রতিদিন রাত ৯টায় একই Folder-এ Backup হবে, আর জিজ্ঞেস করবে না।",
                            "Pick a folder once from File Manager or Google Drive. Then it backs up to that same folder daily at 9:00 pm."),
                    t("Folder বেছে নিন", "Pick folder"),
                    () -> pickAutoBackupFolder(),
                    t("বাতিল", "Cancel"));
            return;
        }
        toast(t("Backup নেওয়া হচ্ছে…", "Backing up…"));
        new Thread(() -> {
            boolean ok = BackupUtil.writeAutoBackup(this);
            BackupUtil.schedule(this);
            int omitted = BackupUtil.lastReceiptsOmitted(this);
            handler.post(() -> {
                if (ok && omitted > 0) toastLong(t("⚠️ Backup হয়ে গেছে, কিন্তু ", "⚠️ Backed up, but ")
                        + bnNum(String.valueOf(omitted))
                        + t("টি রসিদের ছবি Backup-এ যায়নি।",
                                " receipt photo(s) did not fit in the backup."));
                else if (ok) toastLong(t("✅ একই Folder-এ Backup হয়ে গেছে।",
                        "✅ Backed up to the same folder."));
                else toastLong(t("Backup হয়নি। Folder-টা আছে কিনা দেখুন।",
                        "Backup failed. Check the folder still exists."));
                render();
            });
        }).start();
    }
    void checkAutoBackup() {
        try {
            BackupUtil.schedule(this);
            if (BackupUtil.isAutoBackupDue(this))
                new Thread(() -> {
                    BackupUtil.writeAutoBackup(this);
                    BackupUtil.schedule(this);
                }).start();
        } catch (Exception ignored) {}
    }

    // ---------- update ----------
    void maybeAutoUpdateCheck() { maybeAutoUpdateCheck(false); }
    void maybeAutoUpdateCheck(boolean force) {
        try {
            UpdateChecker.scheduleBackground(this);
            if (!UpdateChecker.autoCheckOn(this)) return;
            // Throttle only rapid re-opens; ETag + redirect fallback
            // keep each check cheap. Manual check always runs.
            long lastAttempt = sp().getLong("update_last_attempt", 0);
            if (!force && System.currentTimeMillis() - lastAttempt < 20_000L) {
                handler.postDelayed(() -> maybeShowUpdateSheet(false), 350);
                return;
            }
            UpdateChecker.check(this, (ok, tag, url, err) -> {
                if (ok && UpdateChecker.isNewer(this, tag))
                    handler.post(() -> maybeShowUpdateSheet(false));
            });
        } catch (Exception ignored) {}
    }
    void doUpdateCheck() {
        updateDismissedVersion = "";
        toast(t("Update চেক করা হচ্ছে…", "Checking for updates…"));
        UpdateChecker.checkManual(this, (ok, newer, tag, url, err, message) ->
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    render();
                    if (!canShowDialog()) return; // stays pending
                    if (ok && newer && !UpdateChecker.stayOn(this)) {
                        toastLong(message);
                        showUpdateSheet(tag);
                    } else {
                        infoDialog("App Update", message);
                    }
                }));
    }
    boolean updateSheetShowing = false;
    void maybeShowUpdateSheet(boolean explicitTap) {
        if (updateSheetShowing || !splashDone || !unlocked || introShowing)
            return;
        String pending = UpdateChecker.pendingVersion(this);
        if (pending.isEmpty() || !UpdateChecker.isNewer(this, pending)) return;
        if (!explicitTap && !UpdateChecker.shouldShowPendingPopup(this)) return;
        // Later = not again in this foreground session; it returns
        // on the next open / background return / notification tap.
        if (!explicitTap && pending.equals(updateDismissedVersion)) return;
        showUpdateSheet(pending);
    }
    void showUpdateSheet(String version) {
        if (updateSheetShowing || !canShowDialog() || !resumed) return;
        updateSheetShowing = true;
        Dialog dialog = new Dialog(this, dialogStyle());
        LinearLayout sheet = col();
        sheet.setBackground(roundBg(CARD, GOLD, 26));
        pad(sheet, 20, 18, 20, 18);
        TextView ver = tv(version.startsWith("v") || version.startsWith("V")
                ? version : "v" + version, 26, true, ACCENT2);
        ver.setGravity(Gravity.CENTER);
        sheet.addView(ver);
        gap(sheet, 4);
        TextView head = tv("What Is New In This Version", 17, true, TEXT);
        head.setGravity(Gravity.CENTER);
        sheet.addView(head);
        gap(sheet, 14);
        ScrollView changelogScroll = new ScrollView(this);
        // All changelog items are listed (no cap) in this scroll
        // area; keep the scrollbar visible so long lists are
        // obviously scrollable.
        changelogScroll.setVerticalScrollBarEnabled(true);
        changelogScroll.setScrollbarFadingEnabled(false);
        LinearLayout changelogBox = col();
        List<String> items = UpdateChecker.changelogItems(this);
        for (int i = 0; i < items.size(); i++) {
            LinearLayout line = row();
            LinearLayout.LayoutParams p = lpW(); p.bottomMargin = dp(8);
            line.setLayoutParams(p);
            // Serial always in Bangla numerals (১. ২. ৩. …), matching
            // the Bangla changelog, regardless of digit setting.
            line.addView(tv(bnSerial(i + 1) + ".", 14, true, ACCENT2),
                    new LinearLayout.LayoutParams(dp(34), -2));
            line.addView(tv(items.get(i), 14, false, TEXT), lpWeight());
            changelogBox.addView(line);
        }
        changelogScroll.addView(changelogBox);
        int maxH = (int) (getResources().getDisplayMetrics().heightPixels * 0.42f);
        sheet.addView(changelogScroll, new LinearLayout.LayoutParams(-1, maxH));
        LinearLayout progressBox = col();
        progressBox.setVisibility(View.GONE);
        gap(sheet, 6);
        TextView progressLabel = tv("", 13, true, TEXT);
        progressBox.addView(progressLabel);
        gap(progressBox, 6);
        ProgressBar bar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        progressBox.addView(bar, lpW());
        sheet.addView(progressBox);
        gap(sheet, 14);
        LinearLayout btnRow = row();
        // Cancel (বাতিল) and Update side by side, same width.
        Button later = btn(t("বাতিল", "Cancel"), false);
        later.setOnClickListener(v -> dialog.dismiss());
        btnRow.addView(later, lpWeight());
        gapH(btnRow, 10);
        Button update = btn(t("⬇️ Update করুন", "⬇️ Update"), true);
        btnRow.addView(update, lpWeight());
        sheet.addView(btnRow, lpW());
        Button cancelDl = btn(t("Download বাতিল করুন", "Cancel download"), false);
        cancelDl.setVisibility(View.GONE);
        gap(sheet, 8);
        sheet.addView(cancelDl, lpW());
        cancelDl.setOnClickListener(v -> {
            UpdateChecker.cancelActiveDownload(this);
            cancelDl.setVisibility(View.GONE);
            update.setEnabled(true); later.setEnabled(true);
            dialog.setCancelable(true);
            progressLabel.setText(t("Download বাতিল করা হয়েছে।", "Download cancelled."));
        });
        update.setOnClickListener(v -> {
            if (!UpdateChecker.canRequestPackageInstalls(this)) {
                messageDialog(t("⬇️ Install-এর অনুমতি লাগবে", "⬇️ Install permission needed"),
                        t("Update install করতে ফোনের Settings-এ এই অ্যাপকে \"Unknown apps install\" অনুমতি দিতে হবে। Settings খুলে অনুমতি দিয়ে ফিরে এসে আবার Update চাপুন।",
                                "To install the update, allow this app to install unknown apps in Settings, then tap Update again."),
                        t("Settings খুলুন", "Open Settings"), () -> {
                            externalIntent = true;
                            try { startActivity(UpdateChecker.installPermissionIntent(this)); }
                            catch (Exception e) {
                                try { startActivity(new Intent(
                                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)); }
                                catch (Exception ignored) {}
                            }
                        },
                        t("বাতিল", "Cancel"));
                return;
            }
            if (UpdateChecker.pendingApkUrl(this).isEmpty()) {
                toastLong(t("এই Release-এ APK ফাইল পাওয়া যায়নি।",
                        "No APK file in this release."));
                return;
            }
            update.setEnabled(false); later.setEnabled(false);
            cancelDl.setVisibility(View.VISIBLE);
            dialog.setCancelable(false);
            progressBox.setVisibility(View.VISIBLE);
            progressLabel.setText(t("Download শুরু হচ্ছে…", "Starting download…"));
            UpdateChecker.downloadAndInstall(this,
                    new UpdateChecker.DownloadCallback() {
                        @Override public void onProgress(int pct, long done,
                                                         long total, String label) {
                            if (isFinishing() || isDestroyed()
                                    || !dialog.isShowing()) return;
                            if (pct >= 0) bar.setProgress(pct);
                            progressLabel.setText(label == null || label.isEmpty()
                                    ? t("Download হচ্ছে… ", "Downloading… ")
                                            + bnNum(String.valueOf(Math.max(0, pct))) + "%"
                                    : label);
                        }
                        @Override public void onDone(boolean ok, String message) {
                            if (isFinishing() || isDestroyed()) return;
                            cancelDl.setVisibility(View.GONE);
                            dialog.setCancelable(true);
                            update.setEnabled(true); later.setEnabled(true);
                            progressLabel.setText(message == null ? "" : message);
                            if (ok) dialog.dismiss();
                        }
                    });
        });
        dialog.setContentView(sheet);
        android.view.Window win = dialog.getWindow();
        if (win != null) {
            win.setGravity(Gravity.BOTTOM);
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                    Color.TRANSPARENT));
        }
        openDialogs.add(dialog);
        dialog.setOnDismissListener(d -> {
            updateSheetShowing = false;
            updateDismissedVersion = version;
            openDialogs.remove(dialog);
        });
        try { dialog.show(); }
        catch (Exception e) {
            updateSheetShowing = false;
            openDialogs.remove(dialog);
        }
    }

    // ---------- reminders / summaries on open ----------
    void checkDueReminders() {
        try { RecurringEngine.processDue(this); } catch (Exception ignored) {}
        try { ReminderReceiver.scheduleAll(this); } catch (Exception ignored) {}
        // weekly / monthly summary into in-app notifications (once each)
        if (!sp().getBoolean("remind_summary", true)) return;
        Calendar now = Calendar.getInstance();
        String weekKey = weekStartDate(today());
        if (!weekKey.equals(sp().getString("summary_week_done", ""))) {
            String from = addDays(today(), -6);
            double inc = db().sumBdt("income", from, today());
            double exp = db().sumBdt("expense", from, today());
            if (inc > 0 || exp > 0) {
                db().addNotif(t("📊 সাপ্তাহিক সারাংশ", "📊 Weekly summary"),
                        t("গত ৭ দিনে আয় ", "Last 7 days: income ") + money(inc)
                                + t(", খরচ ", ", expense ") + money(exp)
                                + t(", সঞ্চয় ", ", savings ") + money(inc - exp));
            }
            sp().edit().putString("summary_week_done", weekKey).apply();
        }
        String prevMonth = shiftMonth(thisMonth(), -1);
        if (!prevMonth.equals(sp().getString("summary_month_done", ""))
                && daysBetween(monthStart(thisMonth()), today()) <= 6) {
            double inc = db().sumBdt("income", monthStart(prevMonth), monthEnd(prevMonth));
            double exp = db().sumBdt("expense", monthStart(prevMonth), monthEnd(prevMonth));
            if (inc > 0 || exp > 0) {
                db().addNotif(t("🗓️ মাসিক সারাংশ — ", "🗓️ Monthly summary — ")
                                + monthLabel(prevMonth),
                        t("আয় ", "Income ") + money(inc)
                                + t(", খরচ ", ", expense ") + money(exp)
                                + t(", সঞ্চয় ", ", savings ") + money(inc - exp));
            }
            sp().edit().putString("summary_month_done", prevMonth).apply();
        }
        // budget 80/100 warnings (once per month per level)
        String month = thisMonth();
        double totalBudget = budgetAmountFor(0, month);
        if (totalBudget > 0) {
            double spent = db().sumBdt("expense", monthStart(month), monthEnd(month));
            double frac = spent / totalBudget;
            String level = frac >= 1 ? "100" : frac >= 0.8 ? "80" : "";
            String key = month + "-" + level;
            if (!level.isEmpty() && !key.equals(sp().getString("budget_warn_done", ""))) {
                db().addNotif(frac >= 1
                                ? t("🚨 Budget শেষ!", "🚨 Budget exceeded!")
                                : t("⚠️ Budget-এর ৮০% শেষ", "⚠️ 80% of budget used"),
                        t("এ মাসে খরচ ", "Spent this month ") + money(spent)
                                + " / " + money(totalBudget));
                sp().edit().putString("budget_warn_done", key).apply();
            }
        }
    }

    // ---------- FEATURES / PRIVACY / DEVELOPER / ABOUT ----------
    void featureRow(LinearLayout parent, String icon, String title, String sub,
                    String dest) {
        settingRow(parent, icon, title, sub, "", () -> {
            if (dest.equals("add")) openAdd("expense", 0);
            else if (dest.equals("home") || dest.equals("history")
                    || dest.equals("profile") || dest.equals("settings")) goRoot(dest);
            else go(dest);
        });
    }
    void screenFeatures(LinearLayout root) {
        LinearLayout c = card(root);
        c.addView(tv(t("🌟 সব Feature", "🌟 All Features"), 17, true, TEXT));
        gap(c, 4);
        c.addView(tv(t("নিচের তালিকার পর যেকোনো Feature-এ চাপ দিলেই সেখানে যাওয়া যাবে।",
                "After the list below, tap any feature to go straight to it."), 12, false, MUTED));
        gap(c, 12);
        c.addView(featureCompareColumns(false), lpW());
        gap(c, 14);
        c.addView(tv(t("👇 সব feature-এ যান", "👇 Go to a feature"),
                15, true, TEXT));
        featureRow(c, "👋", t("Welcome Splash", "Welcome Splash"),
                t("প্রতিবার অ্যাপ খুললে logo, My Expense নাম ও Welcome লেখা, ৪.৫ সেকেন্ডে ভরা progress line আর সুন্দর transition — চাপ দিলেই skip, তারপর আগের মতো Password Lock / অ্যাপ",
                        "On every app open: logo, My Expense name & Welcome text, a progress line filling in 4.5 seconds and a beautiful transition — tap to skip, then password lock / the app as before"), "home");
        featureRow(c, "🔐", t("Password Lock ও Security", "Password Lock & Security"),
                t("Password Lock চালু/বন্ধ (No lock / No password), ঠিক বেছে নেওয়া সেকেন্ডে Auto-lock, সময় না বসালে Lock নয়, 👑 Fingerprint ও গোপন Mode",
                        "Password Lock on/off (No lock / No password), auto-lock at exactly the chosen seconds, no time set = no auto-lock, 👑 fingerprint & privacy mode"), "security");
        featureRow(c, "➕", t("আয়-খরচ-Transfer", "Income, Expense & Transfer"),
                t("Calculator keypad, বেতন/ATM/ধার preset, 👑 রসিদের ছবি ও Voice দিয়ে পরিমাণ",
                        "Calculator keypad, salary/ATM/loan presets, 👑 receipt photo & voice amount"), "add");
        featureRow(c, "👛", t("হিসাবের খাতা (Accounts / My Wallet)", "Accounts / My Wallet"),
                t("নগদ, ব্যাংক, মোবাইল ব্যাংকিং, ডিজিটাল এক্সচেঞ্জ, কার্ড, ওয়ালেট — Est. Total Value, মুদ্রা dropdown, Today's PNL, হলুদ trend graph, আর খাতার নিচে সাম্প্রতিক History",
                        "Cash, bank, mobile banking, digital exchange, card, wallet — Est. Total Value, currency dropdown, Today's PNL, yellow trend graph, and recent History below the accounts"), "accounts");
        featureRow(c, "🏦", t("বাংলাদেশের সব ব্যাংকের তালিকা", "All Bangladesh banks list"),
                t("সরকারি-বেসরকারি-ইসলামী-বিদেশি ৫৯ ব্যাংক, বাংলা/English search, আসল logo-সহ বেছে নিন",
                        "59 government/private/Islamic/foreign banks, Bangla/English search, real logos"), "accounts");
        featureRow(c, "📱", t("মোবাইল ব্যাংকিং তালিকা", "Mobile banking list"),
                t("বিকাশ, নগদ, রকেট, উপায়সহ ১০টি — logo-সহ, বাংলা/English search",
                        "bKash, Nagad, Rocket, Upay & 10 total — with logos, Bangla/English search"), "accounts");
        featureRow(c, "🪙", t("ডিজিটাল এক্সচেঞ্জ তালিকা", "Digital exchange list"),
                t("Binance, Coinbase, Kraken, Bybit, OKX, KuCoin, Gate.io, MEXC, Bitget, HTX — logo-সহ",
                        "Binance, Coinbase, Kraken, Bybit, OKX, KuCoin, Gate.io, MEXC, Bitget, HTX — with logos"), "accounts");
        featureRow(c, "✏️", t("Other (Custom) নিজের নাম", "Other (Custom) your own name"),
                t("যেকোনো জায়গায় Other বাছলেই নিজের নাম/ধরন/রঙ/সময় লিখতে পারবেন",
                        "Wherever Other appears, write your own name/type/colour/time"), "accounts");
        featureRow(c, "💳", t("কার্ডের ধরন, রঙ, Pin, লুকানো, শাখা", "Card type, colour, pin, hide, branch"),
                t("Visa/Mastercard Debit-Credit, খাতার নিজের রঙ, 📌 প্রিয় খাতা উপরে, মোট থেকে লুকানো, শাখার নাম/নম্বর",
                        "Visa/Mastercard debit-credit, account colour, 📌 pin on top, hide from total, branch name/number"), "accounts");
        featureRow(c, "👛", t("সব খাতা এক জায়গায় বাছুন", "Every account in one picker"),
                t("Balance যোগ আর হিসাব যোগ — দুই জায়গাতেই সব অপশন: মোবাইল ব্যাংকিং ১০টি (বিকাশ, নগদ, রকেট, উপায়, শিওরক্যাশ…), বাংলাদেশের সব ৫৯ ব্যাংক, ডিজিটাল এক্সচেঞ্জ/ক্রিপ্টো ১০টি, ওয়ালেট ৭টি (Payoneer, Wise, PayPal…), নগদ, কার্ড ও Custom — বাংলা/English খোঁজা যায়",
                        "Add Balance and Add Entry both show every option: 10 mobile banking (bKash, Nagad, Rocket, Upay, SureCash…), all 59 Bangladesh banks, 10 digital exchanges/crypto, 7 wallets (Payoneer, Wise, PayPal…), cash, card & custom — Bangla/English search"), "add");
        featureRow(c, "👑", t("Verified / Gold badge-এ চাপ দিন", "Tap the Verified / Gold badge"),
                t("Profile-এ নামের পাশের ঘূর্ণায়মান ঝকঝকে Verified seal বা উজ্জ্বল সোনালি Gold Member badge-এ (Dark/Light সব mode-এই স্পষ্ট) চাপ দিলেই সব premium সুবিধার তালিকা খুলবে (badge-এর shine/spin Animation setting থেকে বন্ধ করা যায়)",
                        "Tap the gently spinning shiny Verified seal beside your name or the bright Gold Member badge (clear in Dark and Light modes) in Profile to see every premium benefit (badge shine/spin follows the Animation setting)"), "gold");
        featureRow(c, "🏷️", t("খাত (Categories)", "Categories"),
                t("নিজের মতো আইকন আর রং দিয়ে সাজান, Other বাছলে নতুন খাত তৈরি হয়",
                        "Your own icons and colours; Other creates a new category"), "categories");
        featureRow(c, "🎯", "Budget",
                t("মোট ও খাত অনুযায়ী, ৮০%/১০০% সতর্কতা, দৈনিক খরচের সীমা",
                        "Total & per-category, 80%/100% warnings, daily spend limit"), "budgets");
        featureRow(c, "🧾", t("মাসিক বিল Reminder", "Monthly Bill Reminders"),
                t("ইন্টারনেট, বিদ্যুৎ, গ্যাস, বাসা ভাড়া — ধরন, তারিখ আর পরিমাণ একবার বসালেই প্রতি মাসে একই তারিখে Notification, পরিশোধ হলে এক চাপে খরচ যোগ",
                        "Internet, electricity, gas, rent — set type, date & amount once for a notification on the same date every month; one tap Mark Paid records the expense"), "recurring");
        featureRow(c, "🔁", t("নিয়মিত বিল (Recurring)", "Recurring & Bills"),
                t("ভাড়া, বিল, বেতন নিজে থেকে যোগ, মেয়াদ পারের সতর্কতা",
                        "Rent, bills & salary auto-added, overdue alerts"), "recurring");
        featureRow(c, "🐷", t("সঞ্চয়ের লক্ষ্য (Goals)", "Savings Goals"),
                t("ঈদ, ভ্রমণ, জরুরি তহবিল, বড় কেনাকাটার পরিকল্পনা",
                        "Eid, travel, emergency fund, big-purchase plans"), "goals");
        featureRow(c, "🤝", t("পাওনা-দেনা ও EMI", "Debts & EMI"),
                t("ধার দেওয়া-নেওয়া, অংশে অংশে শোধ, Loan/EMI হিসাব, ফেরতের তারিখ",
                        "Lent & borrowed, partial repayment, loan/EMI calculator, due dates"), "debts");
        featureRow(c, "📊", t("বিশ্লেষণ (Insights/Analysis)", "Insights / Analysis"),
                t("সাপ্তাহিক-মাসিক-👑বাৎসরিক graph, ক্যালেন্ডার, পূর্বাভাস, অস্বাভাবিক খরচের সতর্কতা",
                        "Weekly-monthly-👑yearly graphs, calendar, forecast, unusual-spending alert"), "analysis");
        featureRow(c, "🗓️", t("ক্যালেন্ডার", "Calendar"),
                t("প্রতিদিনের খরচ এক নজরে", "Daily spending at a glance"), "calendar");
        featureRow(c, "🧾", t("Transaction History ও Search", "Transaction History & Search"),
                t("সব আয়-খরচ, বাংলা/English খোঁজা, বদলানো ও মোছা; Wallet-এর নিচে সাম্প্রতিক ৮টি, চাপ দিলে সব History",
                        "All entries, Bangla/English search, edit & delete; latest 8 under Wallet, tap for full History"), "history");
        featureRow(c, "💱", t("মুদ্রা ও লাইভ দাম", "Currencies & Live Prices"),
                t("দেশের মুদ্রা আর Digital Cryptocurrency আলাদা — USD, USDT, BTC, SOL লাইভ BDT দাম নিজে থেকে, balance-এর নিচে বন্ধনীতে টাকা",
                        "Fiat & crypto separate — USD, USDT, BTC, SOL live BDT prices, BDT value in brackets"), "currencies");
        featureRow(c, "💰", t("সঞ্চয় (Savings)", "Savings"),
                t("মাসিক লক্ষ্য, badge, streak, graph, আয়ের % সঞ্চয়, সেরা মাস, জরুরি তহবিল",
                        "Monthly goal, badge, streak, graph, % of income, best month, emergency fund"), "savings");
        featureRow(c, "👤", t("Profile", "Profile"),
                t("পুরো বড় bold নাম (কখনো কাটা নয়), নামের পাশে Verified ✔ seal (Gold Member-রা নীল/সোনালি/লালসহ ৮ রঙ থেকে বেছে নিতে পারবেন), অতি সুন্দর ঝকঝকে সোনালি Gold Member badge (আলোর ঝলকসহ), সুন্দর Member Card (পুরো নামসহ, চাপ দিলে উল্টায়, রঙ বদলানো, Download/Share), ছোট Edit icon, Settings-এ Profile Details",
                        "Your full big bold name (never cut off), Verified seal beside it, ultra-shiny Gold Member badge with a light sweep, beautiful member card with your full name (tap to flip, colours, download/share), small edit icon, Profile Details in Settings"), "profile");
        featureRow(c, "🕌", t("👑 যাকাত হিসাব", "👑 Zakat Calculator"),
                t("নিসাবসহ ২.৫% হিসাব, হিজরি তারিখে যাকাতের Reminder", "2.5% with nisab check, Hijri-date zakat reminder"), "zakat");
        featureRow(c, "🌙", t("👑 ঈদ ও রমজান বাজেট", "👑 Eid & Ramadan Budget"),
                t("ঈদ/রমজানের আলাদা বাজেট পরিকল্পনা", "Separate Eid/Ramadan budget planning"), "savings");
        featureRow(c, "👨‍👩‍👧", t("👑 পরিবারের সদস্য অনুযায়ী হিসাব", "👑 Family member tracking"),
                t("কার জন্য খরচ, আলাদা করে দেখুন", "See spending per family member"), "add");
        featureRow(c, "📄", t("রিপোর্ট (Reports)", "Reports"),
                t("ছবির কার্ড সবার জন্য; 👑 CSV/Excel আর PDF শেয়ার",
                        "Image card for everyone; 👑 CSV/Excel & PDF sharing"), "reports");
        featureRow(c, "🔔", t("Notification", "Notifications"),
                t("বিল, Budget, সাপ্তাহিক-মাসিক সারাংশের খবর, পড়া/মোছা যায়",
                        "Bill, budget & summary alerts; mark read or delete"), "notifs");
        featureRow(c, "🧩", t("Home-screen Widget", "Home-screen Widget"),
                t("মাসের খরচ এক নজরে, দ্রুত হিসাব যোগ; 👑 Balance-সহ সব ধরন",
                        "Month spending at a glance, quick add; 👑 all types incl. balance"), "settings");
        featureRow(c, "💾", "Backup",
                t("Export/Import, Password দিয়ে Encrypted Backup, File Manager/Google Drive Folder-এ প্রতিদিন রাত ৯টায় Auto Backup ও Restore — সবার জন্য",
                        "Export/import, password-encrypted backup, daily 9:00 pm auto backup & restore to a File Manager/Google Drive folder — for everyone"), "settings");
        featureRow(c, "↩️", t("মুছলে ফিরিয়ে আনা (Undo)", "Undo Delete"),
                t("হিসাব, খাতা, খাত, Budget, লক্ষ্য, দেনা মুছলে ৮ সেকেন্ডের মধ্যে ফিরিয়ে আনা যাবে",
                        "Deleted entries, accounts, categories, budgets, goals & debts can be restored within 8 seconds"), "history");
        featureRow(c, "🏖️", t("সাপ্তাহিক ছুটি", "Weekly holidays"),
                t("একাধিক দিন (শুক্র/শনি ইত্যাদি) বেছে নিন — Calendar ও সাপ্তাহিক Analysis-এ 🏖️ চিহ্ন থাকবে",
                        "Pick multiple days (Fri/Sat etc.) — marked 🏖️ in Calendar & weekly analysis"), "settings");
        featureRow(c, "🎨", t("Theme ও সাজ", "Themes & Appearance"),
                t("Dark/Mid/Light/System, Accent Color (👑 সোনালি), Text Size, বাংলা/English, সংখ্যা ও তারিখের ধরন; সব picker/dialog গোল কার্ড, সোনালি border আর iconসহ অ্যাপের নিজের design-এ",
                        "Dark/Mid/Light/System, accent colour (👑 gold), text size, Bangla/English, number & date formats; every picker/dialog in the app's own rounded gold-bordered design with icons"), "settings");
        featureRow(c, "🔄", "App Update",
                t("অ্যাপ খুললেই ও প্রায় প্রতি ১৫ মিনিটে নিজে থেকে খুঁজে notification ও popup-এ জানাবে, অ্যাপের ভেতরেই download",
                        "Checks on open and about every 15 minutes; announced by notification & popup, in-app download"), "settings");
        featureRow(c, "❓", t("Help & Support", "Help & Support"),
                t("প্রশ্নের উত্তর, Privacy Policy, Developer Info, Bug Report",
                        "FAQs, Privacy Policy, Developer Info, Bug Report"), "help");
        featureRow(c, "📱", t("আমার অন্য App", "My Other Apps"),
                t("Developer Info পেজে Developer-এর বাকি ৯টা App — আসল logo, ছোট line আর Open Now / Play Now button; চাপলেই GitHub থেকে latest version download হবে",
                        "The developer's other nine apps on the Developer Info page — real logo, short line and an Open Now / Play Now button that downloads the latest version from GitHub"),
                "developer");

        LinearLayout g = card(root);
        g.setBackground(cardBg(22));
        g.addView(tv(t("👑 Gold Member — সাধারণ বনাম Gold", "👑 Gold Member — Free vs Gold"),
                16, true, GOLD2));
        gap(g, 8);
        g.addView(goldFreeNoticeView(12.5f), lpW());
        gap(g, 6);
        gap(g, 12);
        Button goldBtn = btn(isGold()
                ? t("👑 আপনি Gold Member ✔", "👑 You are a Gold Member ✔")
                : t("👑 Gold Member হোন", "👑 Become a Gold Member"), true);
        goldBtn.setOnClickListener(v -> go("gold"));
        g.addView(goldBtn, lpW());
        gap(g, 8);
        g.addView(tv(t("প্রত্যেকের আলাদা Username থাকে, Gold code শুধু নিজের Username-এর জন্যই কাজ করে — অন্যের code বসালে চালু হবে না। Code-এ মেয়াদ থাকে (যেমন ৩ মাস), বাকি দিন Profile-এ দেখা যায়, মেয়াদ শেষ হলে Gold নিজে থেকে বন্ধ হয়ে সাধারণ member হয়ে যাবেন। আগের সব হিসাব Gold না হলেও থেকে যাবে, কিছু মুছবে না।",
                "Everyone has their own username and a Gold code works only for that username — someone else's code will not activate. Codes have an expiry (e.g. 3 months), remaining days show in Profile, and when it ends Gold turns off by itself. All your data stays even without Gold; nothing is deleted."),
                12, false, MUTED));
    }
    void screenPrivacy(LinearLayout root) {
        LinearLayout c = card(root);
        c.addView(tv("🔒 Privacy Policy", 17, true, TEXT));
        gap(c, 8);
        String[] paras = bn() ? new String[]{
            "আপনার সব হিসাব — আয়, খরচ, খাতা, Budget, লক্ষ্য, পাওনা-দেনা, রসিদের ছবি, নাম ও Profile ছবি — শুধু আপনার ফোনেই থাকে। কোনো server-এ পাঠানো হয় না, কোনো account লাগে না।",
            "বিজ্ঞাপন নেই, tracking নেই, আপনার তথ্য কারো কাছে বিক্রি বা শেয়ার করা হয় না।",
            "Internet শুধু তিনটি কাজে: (১) নতুন App Update আছে কিনা দেখা ও Download, (২) আপনার বেছে দেওয়া মুদ্রার (USD, BTC, SOL ইত্যাদি) লাইভ BDT দাম আনা, (৩) Developer Info পেজে অন্য App-এর Open Now / Play Now button চাপলে GitHub থেকে সেই App-এর latest version download করা। কোনো ক্ষেত্রেই আপনার হিসাবের কোনো তথ্য পাঠানো হয় না।",
            "Password আপনার ফোনেই সুরক্ষিতভাবে (hash করে) রাখা হয় — আসল Password কোথাও পাঠানো বা রাখা হয় না। Password ভুলে গেলে তা ফিরে পাওয়ার উপায় নেই।",
            "Backup ফাইল আপনি নিজে বানালে সেটা আপনার বেছে দেওয়া জায়গাতেই থাকে; অ্যাপ নিজে থেকে কোথাও Backup পাঠায় না।",
            "Notification শুধু বিল, Budget আর সারাংশের খবর জানাতে — Settings থেকে যেকোনো সময় বন্ধ করা যায়।",
            "অ্যাপ মুছে ফেললে ফোনের সব তথ্য মুছে যাবে। তাই মাঝে মাঝে Backup নিয়ে আলাদা জায়গায় রাখুন।",
        } : new String[]{
            "All your data — income, expenses, accounts, budgets, goals, debts, receipt photos, name and profile photo — stays only on your phone. Nothing is sent to any server and no account is needed.",
            "No ads, no tracking, and your data is never sold or shared with anyone.",
            "Internet is used for only three things: (1) checking for and downloading app updates, (2) fetching live BDT prices for currencies you added (USD, BTC, SOL, etc.), and (3) downloading the latest version from GitHub when you tap an Open Now / Play Now button for another app on the Developer Info page. In no case is any of your financial data sent.",
            "Your password is stored on your phone only as a secure hash — the real password is never sent or stored anywhere. If you forget it, it cannot be recovered.",
            "Backup files you create stay where you put them; the app never uploads backups anywhere by itself.",
            "Notifications are only for bills, budgets and summaries — you can turn them off any time in Settings.",
            "Uninstalling the app deletes all data on the phone, so take backups from time to time and keep them somewhere safe.",
        };
        for (String p : paras) {
            c.addView(tv(p, 13, false, TEXT));
            gap(c, 10);
        }
        c.addView(tv("My Expense v" + appVersion() + " • Md. Mashrafe Fardoush",
                11.5f, false, MUTED));
    }
    /** Open a Developer Info other-app promotion link. The GitHub
     *  releases/latest/download URL always resolves to the newest
     *  release asset, so the button never goes stale. */
    void openOtherAppDownload(String url) {
        try {
            externalIntent = true;
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            externalIntent = false;
            toast(t("Download link খোলা যায়নি — Browser আছে কিনা দেখুন।",
                    "Could not open the download link — please check for a browser."));
        }
    }
    /** One screenshot-style dark-green promotion card: serial badge,
     *  rounded logo, app name, English line and Open/Play button.
     *  Fixed dark colours keep it readable in every app theme. */
    LinearLayout otherAppPromoCard(int serial, int logoRes, String name,
                                   String line, String buttonText,
                                   boolean play, String url) {
        LinearLayout card = col();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(gradBg(Color.parseColor("#06351F"),
                Color.parseColor("#02140B"),
                Color.parseColor("#14532D"), 22));
        card.setElevation(dp(3));
        pad(card, 12, 14, 12, 14);
        card.setContentDescription(name + " — " + line + " — " + buttonText);

        // Real logo, prominent (56dp, rounded); the serial is only
        // a small 20dp badge overlaid on its top corner — never a
        // big number square in place of the logo.
        FrameLayout logoWrap = new FrameLayout(this);
        logoWrap.setLayoutParams(lp(dp(62), dp(62)));
        ImageView logo = new ImageView(this);
        try { logo.setImageResource(logoRes); } catch (Exception ignored) {}
        logo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        logo.setBackground(roundBg(Color.TRANSPARENT, 0, 14));
        logo.setClipToOutline(true);
        logo.setContentDescription(name + " logo");
        FrameLayout.LayoutParams logoLp =
                new FrameLayout.LayoutParams(dp(56), dp(56));
        logoLp.gravity = Gravity.CENTER;
        logoWrap.addView(logo, logoLp);
        TextView badge = tv(String.valueOf(serial), 10.5f, true,
                Color.parseColor("#032316"));
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(roundBg(Color.parseColor("#D4AF37"), 0, 999));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                dp(20), dp(20), Gravity.TOP | Gravity.START);
        logoWrap.addView(badge, bp);
        card.addView(logoWrap);
        gap(card, 10);

        TextView appName = tv(name, 15, true, Color.WHITE);
        appName.setGravity(Gravity.CENTER);
        appName.setMinHeight(dp(42));
        card.addView(appName, lpW());
        TextView tag = tv(line, 11.5f, false, Color.parseColor("#5ED6B2"));
        tag.setGravity(Gravity.CENTER);
        tag.setMinHeight(dp(50));
        card.addView(tag, lpW());
        gap(card, 8);

        Button open = new Button(this);
        open.setText(buttonText);
        open.setTextSize(ts(13.5f));
        if (fontNormal == null) refreshUiCache();
        open.setTypeface(fontBold);
        open.setAllCaps(false);
        open.setTextColor(play ? Color.parseColor("#032316") : Color.WHITE);
        open.setBackground(roundBg(Color.parseColor(play ? "#D4AF37" : "#16A34A"),
                0, 999));
        open.setMinHeight(dp(42));
        pad(open, 14, 7, 14, 7);
        open.setOnClickListener(v -> openOtherAppDownload(url));
        card.addView(open, lpW());
        card.setOnClickListener(v -> openOtherAppDownload(url));
        return card;
    }
    /** "আমার অন্য App" promotion on Developer Info: the other nine
     *  apps (My Expense itself excluded) keeping their true serial
     *  numbers (1,2,4,5,6,7,8,9,10), two per row. */
    void addOtherAppsPromotion(LinearLayout root) {
        LinearLayout section = card(root);
        section.addView(tv(t("📱 আমার অন্য App", "📱 My Other Apps"),
                17, true, TEXT));
        gap(section, 4);
        section.addView(tv(t("Developer-এর বাকি ৯টা App — Button চাপলেই GitHub থেকে সেই App-এর latest version download হবে।",
                "The developer's other nine apps — tap a button to download that app's latest version from GitHub."),
                12, false, MUTED));
        gap(section, 12);

        Object[][] apps = {
            {1, R.drawable.promo_strength_builder, "My Strength Builder",
             "You are stronger than the urge.", "Open Now", false,
             "https://github.com/Mashrafe0274/my-strength-builder-updates/releases/latest/download/My-Strength-Builder.apk"},
            {2, R.drawable.promo_step_counter, "My Step Counter",
             "Walk daily, stay healthy.", "Open Now", false,
             "https://github.com/Mashrafe0274/MyStepCounter/releases/latest/download/MyStepCounter.apk"},
            {4, R.drawable.promo_social_tracker, "My Social Tracker",
             "All your social followers in one place.", "Open Now", false,
             "https://github.com/Mashrafe0274/MySocialTracker/releases/latest/download/MySocialTracker.apk"},
            {5, R.drawable.promo_gaming_app, "My Gaming App",
             "Play, win, level up.", "Play Now", true,
             "https://github.com/Mashrafe0274/MyGamingApp/releases/latest/download/MyGamingApp.apk"},
            {6, R.drawable.promo_gk_master, "My GK Master",
             "Grow knowledge, be a Master.", "Open Now", false,
             "https://github.com/Mashrafe0274/MyGKMaster/releases/latest/download/MyGKMaster.apk"},
            {7, R.drawable.promo_weather_app, "My Weather App",
             "Weather, alerts and disasters.", "Open Now", false,
             "https://github.com/Mashrafe0274/MyWeatherApp/releases/latest/download/MyWeatherApp.apk"},
            {8, R.drawable.promo_calculator_pro, "My Calculator Pro",
             "Fast, exact, professional.", "Open Now", false,
             "https://github.com/Mashrafe0274/MyCalculatorPro/releases/latest/download/MyCalculatorPro.apk"},
            {9, R.drawable.promo_theme, "My Theme",
             "Dark wallpapers, themes and fonts.", "Open Now", false,
             "https://github.com/Mashrafe0274/MyTheme/releases/latest/download/MyTheme.apk"},
            {10, R.drawable.promo_ramadan, "My Ramadan",
             "Sehri, Iftar, prayer and Quran.", "Open Now", false,
             "https://github.com/Mashrafe0274/MyRamadan/releases/latest/download/MyRamadan.apk"},
        };
        for (int i = 0; i < apps.length; i += 2) {
            LinearLayout row = row();
            row.setGravity(Gravity.TOP);
            for (int j = i; j < Math.min(i + 2, apps.length); j++) {
                Object[] a = apps[j];
                LinearLayout promo = otherAppPromoCard((Integer) a[0],
                        (Integer) a[1], (String) a[2], (String) a[3],
                        (String) a[4], (Boolean) a[5], (String) a[6]);
                LinearLayout.LayoutParams p =
                        new LinearLayout.LayoutParams(0, -2, 1f);
                if (j == i) p.rightMargin = dp(5); else p.leftMargin = dp(5);
                row.addView(promo, p);
            }
            if (i + 1 >= apps.length) {
                // Odd last card keeps the same half-row width.
                View spacer = new View(this);
                LinearLayout.LayoutParams p =
                        new LinearLayout.LayoutParams(0, 1, 1f);
                p.leftMargin = dp(5);
                row.addView(spacer, p);
            }
            section.addView(row, lpW());
            if (i + 2 < apps.length) gap(section, 10);
        }
    }
    void screenDeveloper(LinearLayout root) {
        LinearLayout c = card(root);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView devPic = new ImageView(this);
        try {
            devPic.setImageResource(R.drawable.dev_photo);
        } catch (Exception ignored) {}
        devPic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        devPic.setLayoutParams(lp(dp(104), dp(104)));
        devPic.setBackground(roundBg(CARD, BORDER, 999));
        devPic.setClipToOutline(true);
        LinearLayout logoWrap = col();
        logoWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        logoWrap.addView(devPic);
        c.addView(logoWrap, lpW());
        gap(c, 12);
        TextView designed = tv("DESIGNED & DEVELOPED BY", 11, true, MUTED);
        designed.setGravity(Gravity.CENTER);
        c.addView(designed);
        gap(c, 4);
        TextView devName = tv("Md. Mashrafe Fardoush", 20, true, TEXT);
        devName.setGravity(Gravity.CENTER);
        c.addView(devName);
        gap(c, 8);
        LinearLayout pillRow = row();
        pillRow.setGravity(Gravity.CENTER);
        pillRow.addView(pill("💰 My Expense • v" + appVersion()));
        c.addView(pillRow, lpW());
        gap(c, 14);
        String[][] rows = {
            {"📱 Platform", "Android"},
            {"🔨 Build", String.valueOf(UpdateChecker.currentVersionCode(this))},
            {"📦 Package", "com.mashrafe.myexpense"},
            {"🌐 Language", t("বাংলা / English", "Bangla / English")},
        };
        for (String[] r : rows) {
            LinearLayout line = row();
            line.addView(tv(r[0], 13, true, MUTED), lpWeight());
            line.addView(tv(r[1], 13, true, TEXT));
            c.addView(line, lpW());
            gap(c, 8);
        }
        gap(c, 4);
        Button bug = btn(t("✉️ যোগাযোগ / Bug Report", "✉️ Contact / Bug Report"), true);
        bug.setOnClickListener(v -> contactBugReport());
        c.addView(bug, lpW());
        gap(c, 12);
        TextView copy = tv("© 2026 Md. Mashrafe Fardoush", 11.5f, false, MUTED);
        copy.setGravity(Gravity.CENTER);
        c.addView(copy);
        addOtherAppsPromotion(root);
    }
    void screenAbout(LinearLayout root) {
        LinearLayout c = card(root);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout logoWrap = col();
        logoWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        logoWrap.addView(logoView(96));
        c.addView(logoWrap, lpW());
        gap(c, 12);
        TextView name = tv("My Expense", 24, true, TEXT);
        name.setGravity(Gravity.CENTER);
        c.addView(name);
        TextView tag = tv(t("হিসাব রাখুন সহজে, খরচ থাকুক নিয়ন্ত্রণে",
                "Track easily, spend wisely"), 13, false, ACCENT2);
        tag.setGravity(Gravity.CENTER);
        c.addView(tag);
        gap(c, 6);
        TextView ver = tv("Version " + appVersion(), 12, false, MUTED);
        ver.setGravity(Gravity.CENTER);
        c.addView(ver);
        gap(c, 12);
        c.addView(tv(t("প্রতিদিনের আয়-খরচের হিসাব, Budget, বিলের Reminder, সঞ্চয়ের লক্ষ্য, পাওনা-দেনা, লাইভ মুদ্রার দাম আর যাকাত হিসাব — সব এক অ্যাপে, সম্পূর্ণ অফলাইনে, Password দিয়ে সুরক্ষিত। কিছুই আগে থেকে বসানো নেই; সব হিসাব আপনার নিজের।",
                "Daily income & expense tracking, budgets, bill reminders, savings goals, debts, live currency prices and zakat — all in one app, fully offline, password protected. Nothing is pre-filled; every number is yours."),
                13, false, TEXT));
        gap(c, 12);
        TextView compareHead = tv(t("👑 Premium (Gold) বনাম 🆓 সাধারণ (Free)",
                "👑 Premium (Gold) vs 🆓 Normal (Free)"), 14, true, TEXT);
        compareHead.setGravity(Gravity.CENTER);
        c.addView(compareHead, lpW());
        gap(c, 8);
        c.addView(featureCompareColumns(true), lpW());
        gap(c, 12);
        Button feat = btn(t("🌟 সব Feature দেখুন", "🌟 See All Features"), true);
        feat.setOnClickListener(v -> go("features"));
        c.addView(feat, lpW());
        gap(c, 9);
        Button dev = btn("👨‍💻 Developer Info", false);
        dev.setOnClickListener(v -> go("developer"));
        c.addView(dev, lpW());
    }
    /** Open mail compose with recipient+subject+body pre-filled.
     *  v1.9: subject/body go BOTH in the mailto URI (percent-encoded,
     *  Bangla included) and as extras — bare mailto + extras alone
     *  left Gmail's compose empty on some phones. */
    void sendEmailTemplate(String to, String subject, String body) {
        Uri uri = Uri.parse("mailto:" + to
                + "?subject=" + Uri.encode(subject)
                + "&body=" + Uri.encode(body));
        Intent i = new Intent(Intent.ACTION_SENDTO, uri);
        i.putExtra(Intent.EXTRA_EMAIL, new String[]{to});
        i.putExtra(Intent.EXTRA_SUBJECT, subject);
        i.putExtra(Intent.EXTRA_TEXT, body);
        externalIntent = true;
        startActivity(i);
    }
    void contactBugReport() {
        String subject = "My Expense Bug Report / Feedback (v" + appVersion() + ")";
        String body = t("আসসালামু আলাইকুম,\n\nসমস্যাটা এখানে লিখুন:\n\n\nকোন পেজে সমস্যা হয়েছে:\n\n\nApp Version: ",
                "Hello,\n\nDescribe the problem here:\n\n\nWhich screen:\n\n\nApp Version: ")
                + appVersion() + "\nAndroid: " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ")"
                + "\nDevice: " + Build.MANUFACTURER + " " + Build.MODEL + "\n";
        try { sendEmailTemplate("whyitworks.science@gmail.com", subject, body); }
        catch (Exception e) {
            externalIntent = false;
            toastLong(t("Email অ্যাপ পাওয়া যায়নি। ঠিকানা: whyitworks.science@gmail.com",
                    "No email app found. Address: whyitworks.science@gmail.com"));
        }
    }

    // ---------- activity results ----------
    @Override protected void onActivityResult(int req, int result, Intent data) {
        super.onActivityResult(req, result, data);
        // Do NOT clear externalIntent here: onResume (called right
        // after) needs it for the picker/share/voice relock grace,
        // and clears it itself after the decision.
        if (result != RESULT_OK || data == null) {
            if (req == REQ_AUTO_FOLDER) pendingBackupSource = "";
            if (req == REQ_VOICE)
                toast(t("কিছু শোনা যায়নি — আবার চেষ্টা করুন।",
                        "Nothing heard — try again."));
            return;
        }
        Uri uri = data.getData();
        switch (req) {
            case REQ_VOICE: {
                ArrayList<String> heard = data.getStringArrayListExtra(
                        RecognizerIntent.EXTRA_RESULTS);
                if (heard == null || heard.isEmpty()) {
                    toast(t("কিছু শোনা যায়নি — আবার চেষ্টা করুন।",
                            "Nothing heard — try again."));
                    return;
                }
                String text = heard.get(0);
                double amount = parseSpokenAmount(text);
                if (!Double.isFinite(amount) || amount <= 0) {
                    toastLong(t("পরিমাণ বোঝা যায়নি: \"", "Could not understand amount: \"")
                            + text + "\"");
                    return;
                }
                fExpr = trimNum(amount);
                if (fNote == null || fNote.isEmpty()) fNote = text;
                toast(t("🎙️ শোনা গেছে: ", "🎙️ Heard: ") + text
                        + "  →  " + moneyCur(amount, fCurrency));
                render();
                break;
            }
            case REQ_RECEIPT: {
                if (uri == null) return;
                final Uri receiptUri = uri;
                new Thread(() -> {
                    String path = copyReceiptToPrivate(receiptUri);
                    handler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (path.isEmpty()) {
                            toastLong(t("রসিদের ছবি সেভ করা যায়নি।",
                                    "Could not save receipt photo."));
                            return;
                        }
                        fReceipt = path;
                        toast(t("🧾 রসিদ যোগ হয়েছে।", "🧾 Receipt added."));
                        if (unlocked) render();
                    });
                }).start();
                break;
            }
            case REQ_PROFILE_PHOTO: {
                if (uri == null) return;
                final Uri photoUri = uri;
                new Thread(() -> {
                    String path = copyReceiptToPrivate(photoUri);
                    handler.post(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (path.isEmpty()) {
                            toastLong(t("ছবি সেভ করা যায়নি।",
                                    "Could not save photo."));
                            return;
                        }
                        avatarCacheBmp = null; avatarCacheUri = "";
                        sp().edit().putString("user_photo_uri",
                                Uri.fromFile(new File(path)).toString()).apply();
                        toast(t("✅ ছবি বসানো হয়েছে।", "✅ Photo set."));
                        if (unlocked) render();
                    });
                }).start();
                break;
            }
            case REQ_EXPORT: {
                if (uri == null) return;
                new Thread(() -> {
                    boolean ok = BackupUtil.exportToUri(this, uri);
                    int omitted = BackupUtil.lastReceiptsOmitted(this);
                    handler.post(() -> toastLong(ok
                            ? (omitted > 0
                                ? t("⚠️ Backup সেভ হয়েছে, কিন্তু ", "⚠️ Backup saved, but ")
                                        + bnNum(String.valueOf(omitted))
                                        + t("টি রসিদের ছবি জায়গা না হওয়ায় Backup-এ যায়নি। হিসাব সব আছে।",
                                                " receipt photo(s) did not fit in the backup. All entries are included.")
                                : t("✅ Backup ফাইল সেভ হয়েছে।", "✅ Backup file saved."))
                            : t("Backup সেভ করা যায়নি।", "Could not save backup.")));
                }).start();
                break;
            }
            case REQ_EXPORT_ENC: {
                String pw = pendingBackupPassword;
                pendingBackupPassword = "";
                if (uri == null || pw.isEmpty()) return;
                new Thread(() -> {
                    boolean ok = BackupUtil.exportEncryptedToUri(this, uri, pw);
                    int omitted = BackupUtil.lastReceiptsOmitted(this);
                    handler.post(() -> toastLong(ok
                            ? (omitted > 0
                                ? t("⚠️ Encrypted Backup সেভ হয়েছে, কিন্তু ", "⚠️ Encrypted backup saved, but ")
                                        + bnNum(String.valueOf(omitted))
                                        + t("টি রসিদের ছবি Backup-এ যায়নি। Password মনে রাখুন।",
                                                " receipt photo(s) did not fit. Remember the password.")
                                : t("✅ Encrypted Backup সেভ হয়েছে। Password মনে রাখুন।",
                                        "✅ Encrypted backup saved. Remember the password."))
                            : t("Encrypted Backup সেভ করা যায়নি।",
                                    "Could not save encrypted backup.")));
                }).start();
                break;
            }
            case REQ_IMPORT: {
                if (uri == null) return;
                new Thread(() -> {
                    String text = BackupUtil.readUri(this, uri);
                    handler.post(() -> handleImportText(text));
                }).start();
                break;
            }
            case REQ_AUTO_FOLDER: {
                if (uri == null) { pendingBackupSource = ""; return; }
                onAutoBackupFolderPicked(uri);
                break;
            }
        }
    }
    void handleImportText(String text) {
        if (text == null || BackupUtil.validateBackupJson(text) != null) {
            toastLong(t("এই ফাইলটা My Expense-এর Backup নয়।",
                    "This file is not a My Expense backup."));
            return;
        }
        if (BackupUtil.isEncryptedBackup(text)) {
            LinearLayout box = col(); pad(box, 20, 8, 20, 0);
            box.addView(tv(t("এই Backup Password দিয়ে lock করা। খুলতে Password দিন।",
                    "This backup is password-locked. Enter the password to open it."),
                    12.5f, false, MUTED));
            gap(box, 10);
            EditText pw = input(t("Backup Password", "Backup password"), "", false);
            pw.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            box.addView(pw, lpW());
            TextView err = tv("", 12.5f, true, RED);
            err.setVisibility(View.GONE);
            gap(box, 8); box.addView(err, lpW());
            AppDialog dlg = appDialog(t("🔐 Encrypted Backup", "🔐 Encrypted Backup"),
                    box,
                    t("খুলুন", "Unlock"), null,
                    t("বাতিল", "Cancel"), null, null, null);
            dlg.positiveButton.setOnClickListener(v -> {
                String password = pw.getText().toString();
                new Thread(() -> {
                    String plain = BackupUtil.decryptBackupJson(text, password);
                    handler.post(() -> {
                        if (plain == null) {
                            err.setText(t("⚠️ Password মেলেনি। আবার চেষ্টা করুন।",
                                    "⚠️ Wrong password. Try again."));
                            err.setVisibility(View.VISIBLE);
                            return;
                        }
                        dlg.dismiss();
                        confirmRestoreBackup(plain);
                    });
                }).start();
            });
            return;
        }
        confirmRestoreBackup(text);
    }
    void confirmRestoreBackup(String text) {
        BackupUtil.Summary s = BackupUtil.summarize(text);
        confirmDialog(t("Backup ফিরিয়ে আনবেন?", "Restore this backup?"),
                t("বর্তমান সব হিসাব বদলে Backup-এর হিসাব আসবে।\n\nখাতা: ",
                        "Current data will be replaced by the backup.\n\nAccounts: ")
                        + bnNum(String.valueOf(s.accounts))
                        + t("টি • হিসাব: ", " • Entries: ")
                        + bnNum(String.valueOf(s.txns))
                        + t("টি • Budget: ", " • Budgets: ")
                        + bnNum(String.valueOf(s.budgets))
                        + t("টি", "")
                        + (s.receiptsOmitted > 0
                            ? t("\n\n⚠️ এই Backup-এ ", "\n\n⚠️ This backup is missing ")
                                    + bnNum(String.valueOf(s.receiptsOmitted))
                                    + t("টি রসিদের ছবি নেই (Backup নেওয়ার সময় জায়গা হয়নি)। হিসাব সব আসবে।",
                                            " receipt photo(s) (they did not fit when the backup was made). All entries will restore.")
                            : ""),
                () -> new Thread(() -> {
                    boolean ok = BackupUtil.importJson(this, text);
                    handler.post(() -> {
                        toastLong(ok
                                ? t("✅ Backup ফিরিয়ে আনা হয়েছে।",
                                        "✅ Backup restored.")
                                : t("Backup ফিরিয়ে আনা যায়নি।",
                                        "Could not restore backup."));
                        if (ok) { stack.clear(); screen = "home"; }
                        render();
                    });
                }).start());
    }
    @Override public void onRequestPermissionsResult(int rc, String[] p, int[] g) {
        super.onRequestPermissionsResult(rc, p, g);
        if (rc == 8) {
            for (int r : g)
                if (r == PackageManager.PERMISSION_GRANTED) {
                    toast(t("✅ Notification চালু হয়েছে।", "✅ Notifications enabled."));
                    try { ReminderReceiver.scheduleAll(this); } catch (Exception ignored) {}
                    try {
                        UpdateChecker.scheduleBackground(this);
                        UpdateChecker.notifyPendingIfNeeded(this);
                    } catch (Exception ignored) {}
                    maybeAutoUpdateCheck(true);
                    render();
                }
        }
    }
}
