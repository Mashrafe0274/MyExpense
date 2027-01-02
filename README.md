# 💰 My Expense

**হিসাব রাখো প্রতিদিন, নিশ্চিন্ত থাকো** — Track every taka, stay in control.

একটি সম্পূর্ণ offline Android Expense Tracker অ্যাপ। আয়-খরচের সব হিসাব ফোনেই থাকে — কোনো account নেই, বিজ্ঞাপন নেই, tracking নেই। Internet শুধু Update চেক, লাইভ মুদ্রার দাম আর Developer Info পেজে অন্য App-এর download button চাপলে ব্যবহার হয়। কোনো ব্যক্তিগত তথ্য আগে থেকে বসানো থাকে না — নাম, Account, হিসাব সব নিজে যোগ করতে হয়।

A fully offline Android expense tracker. All your money data stays on your phone — no account, no ads, no tracking. Internet is used only for update checks, live currency prices, and when you tap another app's download button on the Developer Info page. Nothing personal is pre-filled.

## Screenshots

<!-- TODO: add screenshots here, e.g. ![Home](docs/home.png) -->

## Features / ফিচার

- প্রতিবার অ্যাপ খুললে Welcome splash — logo, My Expense নাম ও Welcome লেখা, ৪.৫ সেকেন্ডে ভরা progress line, সুন্দর transition, চাপ দিলেই skip (তারপর আগের মতো Password Lock / অ্যাপ)
- আয় / খরচ / Transfer — একাধিক Account (নগদ, ব্যাংক, মোবাইল ব্যাংকিং, কার্ড), প্রতিটির আলাদা Balance
- Category (বাংলা নাম + emoji, নিজে যোগ/বদল করা যায়), Note; 👑 পরিবারের সদস্য অনুযায়ী হিসাব ও রসিদের ছবি (Gold)
- একাধিক Currency (BDT-তে রূপান্তরের Rate সহ), সব Report BDT-তে
- মাসিক Budget (Category অনুযায়ী), Budget শেষ হলে সতর্কবার্তা
- নিয়মিত আয়/খরচ (Recurring) — তারিখ এলে নিজে থেকে যোগ হয়, বিলের আগাম Reminder
- সঞ্চয়ের লক্ষ্য (Goal), ধার-দেনা ও কিস্তি (EMI) হিসাব, মেয়াদের Reminder
- Report ও Graph, Search, Home Screen Widget (এই মাসের খরচ + এক চাপে যোগ)
- প্রতিদিনের সারসংক্ষেপ Notification (চাইলে), অ্যাপের ভেতরে Notification তালিকা
- Bangla + English ভাষা (Expense, Budget, Report-এর মতো শব্দ English-এই থাকে)
- Appearance: Dark / Mid Theme / Light / System; Accent Color, Text Size, Font
- ঐচ্ছিক PIN/Password App Lock; 👑 Fingerprint দিয়ে খোলা ও গোপন Mode (Gold)
- Backup Export/Import (JSON ফাইল) ও Encrypted Backup; সবার জন্য Auto Backup — File Manager বা Google Drive Folder একবার বেছে দিলে (অনুমতি একবারই) প্রতিদিন রাত ৯টায় (বাংলাদেশ সময়) অ্যাপ বন্ধ থাকলেও নিজে Backup হবে, Notification আসবে না; Change Folder / Refresh / Restore (Yes/No), শেষ Backup-এর সময় স্পষ্ট দেখা যাবে, অনুমতি হারালে সতর্কবার্তা; Auto Backup Folder-এ একটাই ফাইল (`my-expense-backup.json`) প্রতিবার overwrite হয় — নতুন timestamp ফাইল তৈরি/delete হয় না, তাই Google Drive-এ বারবার upload notification আসে না; ওই ফাইলের ভিতরে checksumসহ সর্বশেষ ও আগের Backup থাকে, লেখা/যাচাই fail হলে আগের ভালো Backup থেকে Restore করা যায়; পুরোনো timestamp Backup থেকেও Restore কাজ করে (migration)
- App Update: GitHub Releases থেকে চেক, Auto-check, Stay অপশন, "What Is New In This Version" popup (বাতিল/Update পাশাপাশি, পুরো changelog বাংলা serial-এ scroll করে দেখা যায়; Cancel/Later দিয়ে বন্ধ করলেও background থেকে ফিরে বা Lock খুললেই আবার আসবে, notification চাপলে intro চললেও হারাবে না; GitHub rate limit হলেও update.json থেকে একই MSC1 changelog আসবে)
- Privacy Policy ও Developer Info স্ক্রিন
- Back বোতাম (v4.6): যেকোনো পেজ থেকে Back চাপলে ঠিক আগের পেজেই ফিরবে — Bottom tab, drawer, Profile ছবি, Search কিংবা Home-এ যাওয়ার ক্ষেত্রেও আগের পেজ মনে থাকবে (যেমন Home → History → Profile থেকে Back দিলে History, আবার Back দিলে Home)। আগের পেজের ইতিহাস শেষ হলে Home-এ যাবে, আর অ্যাপ থেকে বের হওয়া যাবে শুধু ইতিহাস খালি থাকা অবস্থায় Home পেজ থেকে Back চাপলেই। Gesture/predictive Back-ও একই নিয়মে চলবে; Home ছাড়া সব পেজের উপরে ← বোতামও একই কাজ করবে
- Developer Info পেজে **আমার অন্য App** promotion: Developer-এর বাকি ৮টা App (My Strength Builder, My Step Counter, My Social Tracker, My Gaming App (Play Now), My GK Master, My Weather App, My Calculator Pro, My Ramadan) — screenshot-style dark-green card-এ আসল rounded logo বড় করে, কোণায় ছোট serial badge, নাম, English line আর Open Now / Play Now button; চাপলেই GitHub থেকে সেই App-এর latest version download হবে। My Expense নিজের promotion এখানে নেই

**Feature পেজ (v4.2-এ নতুন করে সাজানো):** সব Feature পেজ, Gold Member
পেজ, Gold benefits Dialog, Welcome Intro-র শেষ পেজ ও About-এ Feature-গুলো
Category অনুযায়ী সাজানো (খাতা ও হিসাব, মুদ্রা ও লাইভ দাম, Budget/বিল/সঞ্চয়,
যাকাত/ঈদ/রমজান, Analysis/History/রিপোর্ট, Profile ও Verified Badge,
Theme/Widget/ভাষা, নিরাপত্তা/Backup, Membership)। প্রতিটি সারিতে Feature-এর
নাম, **🆓 Normal/Free**-তে কেমন আর **👑 Premium/Gold**-এ কেমন — ছোট করে
পাশাপাশি; ✅ মানে আছে, 👑 মানে শুধু Premium-এ বাড়তি (সোনালি করে চিহ্নিত),
— মানে নেই। উপরে "সহজ কথায়" সারসংক্ষেপও আছে। বাংলা/English দুটোতেই,
Dark/Mid/Light-এ মানানসই রঙে। Gold Code সম্পূর্ণ ফ্রি — কোনো টাকা লাগবে না।

## সত্যি কথা / Honest limitations

- হিসাব ঠিক থাকা আপনার যোগ করা তথ্যের উপর নির্ভর করে — অ্যাপ ব্যাংক থেকে নিজে তথ্য আনে না।
- Currency-র Rate নিজে বসাতে হয়; Rate পুরনো হলে BDT হিসাবও পুরনো Rate-এই হবে।
- কিছু ফোন battery-saver চালু থাকলে Reminder/Auto Backup দেরি হতে পারে — অ্যাপের ভেতরে নির্দেশনা আছে।

## Permissions / অনুমতি কেন লাগে

| Permission | কেন / Why |
|---|---|
| Notifications | বিল, Budget ও Update-এর খবর / bill, budget and update alerts |
| Boot Completed | Restart-এর পর Reminder চালু রাখতে / re-arm reminders after reboot |
| Install Packages | Update install করতে (শুধু আপনি Update চাপলে) / install updates you approve |
| Biometric | ঐচ্ছিক App Lock-এর জন্য / optional app lock |
| Internet | Update চেক, লাইভ মুদ্রার দাম ও Developer Info থেকে অন্য App download / update checks, live currency prices and other-app downloads from Developer Info |

## Build / তৈরি করা

দরকার: JDK 17, Android SDK platform 34 + build-tools 34.0.0. Gradle লাগে না — `build.sh` সরাসরি `aapt2 + javac + d8 + zipalign + apksigner` ব্যবহার করে।

```bash
./build.sh
# তৈরি হবে: MyExpense.apk
```

`tools/` ফোল্ডারে JDK/SDK থাকলে script সেটাই ব্যবহার করে (স্থানীয়ভাবে এটি `../step-counter-app/tools`-এর symlink), নইলে `JAVA_HOME` / `ANDROID_HOME` environment variable দেখে। GitHub Actions-এ push করলেই APK build হয়ে artifact হিসেবে পাওয়া যাবে (`.github/workflows/build-apk.yml`)।

Signing: `debug.keystore` (My Step Counter-এর একই keystore-এর কপি, project-এই থাকে)। একই keystore দিয়ে সাইন করা APK-র উপরেই update install হবে — keystore হারালে পুরনো অ্যাপ মুছে নতুন করে install করতে হবে, তাই এটি যত্নে রাখুন।

## Update চালু করা / Enabling updates

Update check চালু আছে: repo [Mashrafe0274/MyExpense](https://github.com/Mashrafe0274/MyExpense)। GitHub-এ নতুন Release তৈরি করলেই (tag যেমন `v1.1`) অ্যাপ Update খুঁজে পাবে।

Release body-তে পড়া যায় এমন changelog/history দেওয়া যাবে না — শুধু title line আর encoded block থাকবে; "What Is New In This Version" তালিকা শুধু অ্যাপের popup-এ decode হয়ে দেখাবে:

```text
# My Expense Version 1.1

# <!--MSC1:BASE64_OF_NUMBERED_CHANGELOG_LINES-->
```

Base64 বানানো: `printf '1. ...\n2. ...\n' | base64 -w0` (UTF-8 numbered lines)।

Release publish হওয়ার **পরে** repo-root `update.json`-ও একই version/APK URL/size/SHA-256/MSC1 block দিয়ে update করতে হবে — GitHub API rate limit হলে অ্যাপ ওখান থেকে একই changelog পড়ে (আগে update করলে নেই এমন version-এর খবর যেতে পারে)।

## Tech

Pure Java, কোনো third-party library নেই। minSdk 26 (Android 8.0+), targetSdk 34. Package: `com.mashrafe.myexpense`, Version 5.1 (Build 42).

## Developer

Designed & Developed by **Md. Mashrafe Fardoush** — © 2026 My Expense.
❤️ যত্ন আর নিষ্ঠা দিয়ে তৈরি।
