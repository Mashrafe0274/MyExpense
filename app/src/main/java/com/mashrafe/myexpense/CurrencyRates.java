package com.mashrafe.myexpense;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * User-managed currencies with LIVE BDT prices (user rule 2026-12-30:
 * the user adds currencies himself — Dollar, SOL, BTC, ETH, USDT,
 * others — and the BDT price is fetched automatically, never typed by
 * hand; manual entry is only a fallback override).
 *
 * Sources (free, no API key):
 *  - Crypto: CoinGecko simple/price?vs_currencies=bdt
 *  - Fiat:   open.er-api.com/v6/latest/USD (fallback: frankfurter.app)
 * Prices + fetch time are cached in prefs (rate_<SYM> via Prefs.setRate,
 * rate_time_<SYM>); offline the cached price is used and its age shown.
 * Fetching happens only when the currency screen opens, on Refresh, or
 * on app open when the periodic toggle is on and the cache is stale.
 * Internet is used ONLY for prices and update checks (privacy note).
 */
public class CurrencyRates {
    public static class Cur {
        public String symbol = "", name = "", type = "fiat", cgId = "";
        public Cur() {}
        public Cur(String symbol, String name, String type, String cgId) {
            this.symbol = symbol; this.name = name; this.type = type;
            this.cgId = cgId == null ? "" : cgId;
        }
        public boolean isCrypto() { return "crypto".equals(type); }
    }

    private static final String KEY_LIST = "user_currencies";
    /** Guards list read-modify-write and the manual-rate race: a fetch
     *  completing after the user set a manual rate must not overwrite
     *  it, and two add/remove calls must not lose each other's edit. */
    private static final Object LOCK = new Object();
    private static final java.util.concurrent.atomic.AtomicBoolean FETCHING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** Known symbol -> CoinGecko id (user can override/add their own id). */
    private static final Map<String, String> KNOWN_CG = new HashMap<>();
    static {
        KNOWN_CG.put("BTC", "bitcoin");   KNOWN_CG.put("ETH", "ethereum");
        KNOWN_CG.put("SOL", "solana");    KNOWN_CG.put("USDT", "tether");
        KNOWN_CG.put("USDC", "usd-coin"); KNOWN_CG.put("BNB", "binancecoin");
        KNOWN_CG.put("XRP", "ripple");    KNOWN_CG.put("DOGE", "dogecoin");
        KNOWN_CG.put("ADA", "cardano");   KNOWN_CG.put("TRX", "tron");
        KNOWN_CG.put("TON", "the-open-network"); KNOWN_CG.put("DOT", "polkadot");
        KNOWN_CG.put("LTC", "litecoin");  KNOWN_CG.put("BCH", "bitcoin-cash");
        KNOWN_CG.put("LINK", "chainlink"); KNOWN_CG.put("XLM", "stellar");
        KNOWN_CG.put("NEAR", "near");     KNOWN_CG.put("ARB", "arbitrum");
        KNOWN_CG.put("OP", "optimism");   KNOWN_CG.put("SUI", "sui");
        KNOWN_CG.put("PEPE", "pepe");     KNOWN_CG.put("SHIB", "shiba-inu");
        KNOWN_CG.put("DAI", "dai");       KNOWN_CG.put("MATIC", "matic-network");
        KNOWN_CG.put("AVAX", "avalanche-2"); KNOWN_CG.put("ATOM", "cosmos");
    }
    public static String knownCgId(String symbol) {
        String id = KNOWN_CG.get(norm(symbol));
        if (id != null) return id;
        for (String[] c : CRYPTO_CATALOG) if (c[0].equals(norm(symbol))) return c[2];
        return "";
    }
    public static String norm(String symbol) {
        return symbol == null ? "" : symbol.trim().toUpperCase(Locale.US);
    }

    /** Plausible currency symbol: 1-10 letters/digits (BTC, USDT, USD). */
    public static boolean validSymbol(String symbol) {
        return norm(symbol).matches("[A-Z0-9]{1,10}");
    }
    /** Validate a stored user_currencies JSON string (backup restore).
     *  @return null if valid (or empty), else an error key. */
    public static String validateListJson(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            JSONArray arr = new JSONArray(raw);
            if (arr.length() > 200) return "too_many_currencies";
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) return "bad_currency";
                String sym = norm(o.optString("symbol", ""));
                if (!validSymbol(sym) || sym.equals("BDT")
                        || !seen.add(sym)) return "bad_currency";
                Object name = o.opt("name"), type = o.opt("type"),
                        cg = o.opt("cgId");
                if ((name != null && !(name instanceof String))
                        || (type != null && !(type instanceof String))
                        || (cg != null && !(cg instanceof String)))
                    return "bad_currency";
                String t = o.optString("type", "fiat");
                if (!t.equals("fiat") && !t.equals("crypto"))
                    return "bad_currency";
                if (o.optString("name", "").length() > 60
                        || !o.optString("cgId", "")
                                .matches("[a-z0-9-]{0,60}"))
                    return "bad_currency";
            }
            return null;
        } catch (Exception e) { return "bad_currency"; }
    }

    /** All currencies: BDT (base, fixed) + user's list.
     *  First run seeds USD + USDT only (units, not personal data);
     *  everything else the user adds himself. A corrupt stored list
     *  never crashes and is never silently destroyed: the raw value
     *  is preserved under user_currencies_corrupt_backup before any
     *  later save replaces the list. */
    public static List<Cur> list(Context ctx) {
        synchronized (LOCK) { return listLocked(ctx); }
    }
    private static List<Cur> listLocked(Context ctx) {
        List<Cur> out = new ArrayList<>();
        out.add(new Cur("BDT", Prefs.bn(ctx) ? "টাকা" : "Taka", "fiat", ""));
        String raw = Prefs.safeString(ctx, KEY_LIST, null);
        if (raw == null) {
            out.add(new Cur("USD", "Dollar", "fiat", ""));
            out.add(new Cur("USDT", "Tether USDT", "crypto", "tether"));
            saveLocked(ctx, out);
            return out;
        }
        JSONArray arr;
        try {
            arr = new JSONArray(raw);
        } catch (Exception e) {
            // Preserve the corrupt value once, then behave as an empty
            // user list (BDT only) instead of crashing or pretending
            // the user's currencies never existed.
            if (Prefs.safeString(ctx, KEY_LIST + "_corrupt_backup", null) == null)
                Prefs.sp(ctx).edit()
                        .putString(KEY_LIST + "_corrupt_backup", raw).apply();
            return out;
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        seen.add("BDT");
        for (int i = 0; i < arr.length() && out.size() <= 200; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue; // one bad entry loses only itself
            String sym = norm(o.optString("symbol", ""));
            if (!validSymbol(sym) || !seen.add(sym)) continue;
            String name = o.optString("name", sym);
            if (name.trim().isEmpty()) name = sym;
            if (name.length() > 60) name = name.substring(0, 60);
            String type = "crypto".equals(o.optString("type", "fiat"))
                    ? "crypto" : "fiat";
            String cg = o.optString("cgId", "").trim()
                    .toLowerCase(Locale.US);
            if (!cg.matches("[a-z0-9-]{0,60}")) cg = "";
            out.add(new Cur(sym, name, type, cg));
        }
        return out;
    }
    /** Symbols for pickers: BDT first, then USDT (most used), then rest. */
    public static List<String> symbols(Context ctx) {
        List<String> out = new ArrayList<>();
        for (Cur c : list(ctx)) out.add(c.symbol);
        if (out.remove("USDT")) out.add(Math.min(1, out.size()), "USDT");
        return out;
    }
    public static Cur find(Context ctx, String symbol) {
        for (Cur c : list(ctx)) if (c.symbol.equals(norm(symbol))) return c;
        return null;
    }
    private static void saveLocked(Context ctx, List<Cur> list) {
        try {
            JSONArray arr = new JSONArray();
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Cur c : list) {
                String sym = norm(c.symbol);
                if (sym.equals("BDT") || !validSymbol(sym)
                        || !seen.add(sym)) continue;
                JSONObject o = new JSONObject();
                o.put("symbol", sym);
                o.put("name", c.name == null || c.name.trim().isEmpty()
                        ? sym : c.name.trim());
                o.put("type", c.isCrypto() ? "crypto" : "fiat");
                o.put("cgId", c.cgId == null ? "" : c.cgId);
                arr.put(o);
            }
            // commit(): the currency list is user data; apply() could
            // lose the last edit if the process dies right after.
            Prefs.sp(ctx).edit().putString(KEY_LIST, arr.toString()).commit();
        } catch (Exception ignored) {}
    }
    /** @return false if the symbol already exists / is invalid. */
    public static boolean add(Context ctx, String symbol, String name,
                              String type, String cgId) {
        String sym = norm(symbol);
        if (!validSymbol(sym) || sym.equals("BDT")) return false;
        synchronized (LOCK) {
            List<Cur> list = listLocked(ctx);
            for (Cur c : list) if (c.symbol.equals(sym)) return false;
            if (list.size() > 200) return false;
            String id = cgId == null ? "" : cgId.trim().toLowerCase(Locale.US);
            if (!id.matches("[a-z0-9-]{0,60}")) id = "";
            if (id.isEmpty() && "crypto".equals(type)) id = knownCgId(sym);
            String nm = name == null || name.trim().isEmpty() ? sym : name.trim();
            if (nm.length() > 60) nm = nm.substring(0, 60);
            list.add(new Cur(sym, nm,
                    "crypto".equals(type) ? "crypto" : "fiat", id));
            saveLocked(ctx, list);
            return true;
        }
    }
    public static boolean remove(Context ctx, String symbol) {
        String sym = norm(symbol);
        if (sym.equals("BDT")) return false;
        synchronized (LOCK) {
            List<Cur> list = listLocked(ctx);
            boolean removed = list.removeIf(c -> c.symbol.equals(sym));
            if (removed) {
                saveLocked(ctx, list);
                // Drop its rate/manual flag too, or re-adding the
                // currency later would resurrect a stale manual rate.
                Prefs.removeRate(ctx, sym);
            }
            return removed;
        }
    }

    // ---------- cached prices ----------
    /** Cached BDT price of 1 unit, 0 when never fetched / no manual rate. */
    public static double rateBdt(Context ctx, String symbol) {
        String sym = norm(symbol);
        if (sym.equals("BDT")) return 1;
        return Prefs.hasRate(ctx, sym) ? Prefs.rateFor(ctx, sym) : 0;
    }
    public static long lastUpdated(Context ctx, String symbol) {
        return Prefs.safeLong(ctx, "rate_time_" + norm(symbol), 0);
    }
    public static boolean isManual(Context ctx, String symbol) {
        return Prefs.safeBoolean(ctx, "rate_manual_" + norm(symbol), false);
    }
    /** Manual fallback override (fetch will not overwrite it).
     *  Rate + flag + time are written in ONE editor under LOCK, so a
     *  fetch finishing at the same moment cannot slip between them. */
    public static void setManualRate(Context ctx, String symbol, double rate) {
        String sym = norm(symbol);
        if (!Double.isFinite(rate) || rate <= 0 || rate > 1e15
                || sym.equals("BDT") || !validSymbol(sym)) return;
        synchronized (LOCK) {
            Prefs.sp(ctx).edit()
                    .putString("rate_d_" + sym, Double.toString(rate))
                    .putFloat("rate_" + sym, (float) rate)
                    .putBoolean("rate_manual_" + sym, true)
                    .putLong("rate_time_" + sym, System.currentTimeMillis())
                    .commit();
        }
    }
    public static void clearManualRate(Context ctx, String symbol) {
        synchronized (LOCK) {
            // Also zero the timestamp so the next fetch treats the
            // (manual) price as stale and refreshes it.
            Prefs.sp(ctx).edit().remove("rate_manual_" + norm(symbol))
                    .putLong("rate_time_" + norm(symbol), 0).apply();
        }
    }
    public static boolean autoRefreshOn(Context ctx) {
        return Prefs.safeBoolean(ctx, "rates_auto_refresh", true);
    }
    public static void setAutoRefresh(Context ctx, boolean on) {
        Prefs.sp(ctx).edit().putBoolean("rates_auto_refresh", on).apply();
    }
    /** True when any non-manual currency price is missing or >6h old. */
    public static boolean isStale(Context ctx) {
        long now = System.currentTimeMillis();
        for (Cur c : list(ctx)) {
            if (c.symbol.equals("BDT") || isManual(ctx, c.symbol)) continue;
            long at = lastUpdated(ctx, c.symbol);
            if (rateBdt(ctx, c.symbol) <= 0 || at <= 0 || at > now + 60000
                    || now - at > 6L * 60 * 60 * 1000)
                return true;
        }
        return false;
    }

    public interface Callback { void done(boolean ok, int updated, String error); }

    /** Fetch live BDT prices for all user currencies (background thread;
     *  callback on the main thread). Manual overrides are kept.
     *  Crypto and fiat are fetched INDEPENDENTLY: a CoinGecko outage
     *  must not block fiat prices and vice versa. Partial success is
     *  reported as ok with the error noted. */
    public static void fetchAll(final Context ctx, final Callback cb) {
        final Context app = ctx.getApplicationContext();
        if (!FETCHING.compareAndSet(false, true)) {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (cb != null) cb.done(false, 0, "busy");
            });
            return;
        }
        new Thread(() -> {
            int updated = 0;
            StringBuilder errors = new StringBuilder();
            try {
                List<Cur> curs = list(app);
                // --- crypto via CoinGecko (one batched call) ---
                try {
                    // id -> symbols (two symbols may share one cg id)
                    Map<String, List<String>> idToSyms = new HashMap<>();
                    StringBuilder ids = new StringBuilder();
                    for (Cur c : curs) {
                        if (!c.isCrypto() || isManual(app, c.symbol)) continue;
                        String id = c.cgId == null || c.cgId.isEmpty()
                                ? knownCgId(c.symbol) : c.cgId;
                        if (id.isEmpty() || !id.matches("[a-z0-9-]{1,60}"))
                            continue;
                        if (!idToSyms.containsKey(id)) {
                            idToSyms.put(id, new ArrayList<>());
                            if (ids.length() > 0) ids.append(',');
                            ids.append(id);
                        }
                        idToSyms.get(id).add(c.symbol);
                    }
                    if (ids.length() > 0) {
                        String url = "https://api.coingecko.com/api/v3/simple/price?ids="
                                + ids + "&vs_currencies=bdt";
                        JSONObject root = new JSONObject(httpGet(url));
                        for (Map.Entry<String, List<String>> e : idToSyms.entrySet()) {
                            JSONObject o = root.optJSONObject(e.getKey());
                            if (o == null) continue;
                            Object raw = o.opt("bdt");
                            if (!(raw instanceof Number)) continue;
                            double price = ((Number) raw).doubleValue();
                            if (!Double.isFinite(price) || price <= 0
                                    || price > 1e15) continue;
                            for (String sym : e.getValue())
                                if (storeRateIfNotManual(app, sym, price))
                                    updated++;
                        }
                    }
                } catch (Exception e) {
                    errors.append("crypto:").append(e.getClass().getSimpleName());
                }
                // --- fiat via open.er-api.com (USD base), frankfurter fallback ---
                try {
                    boolean needFiat = false;
                    for (Cur c : curs)
                        if (!c.isCrypto() && !c.symbol.equals("BDT")
                                && !isManual(app, c.symbol)) needFiat = true;
                    if (needFiat) {
                        JSONObject rates = null;
                        try {
                            JSONObject root = new JSONObject(
                                    httpGet("https://open.er-api.com/v6/latest/USD"));
                            rates = root.optJSONObject("rates");
                            // A response without a usable BDT rate is a
                            // failure too — fall through to the fallback.
                            if (rates != null && !(rates.opt("BDT") instanceof Number))
                                rates = null;
                        } catch (Exception ignored) { rates = null; }
                        if (rates == null) {
                            JSONObject root = new JSONObject(httpGet(
                                    "https://api.frankfurter.app/latest?from=USD"));
                            rates = root.optJSONObject("rates");
                            if (rates != null && !rates.has("USD"))
                                rates.put("USD", 1.0);
                        }
                        if (rates != null && rates.opt("BDT") instanceof Number) {
                            double usdBdt = ((Number) rates.opt("BDT")).doubleValue();
                            if (Double.isFinite(usdBdt) && usdBdt > 0
                                    && usdBdt <= 1e12) {
                                for (Cur c : curs) {
                                    if (c.isCrypto() || c.symbol.equals("BDT")
                                            || isManual(app, c.symbol)) continue;
                                    Object raw = c.symbol.equals("USD")
                                            ? 1.0 : rates.opt(c.symbol);
                                    if (!(raw instanceof Number)) continue;
                                    double perUsd = ((Number) raw).doubleValue();
                                    if (!Double.isFinite(perUsd) || perUsd <= 0)
                                        continue;
                                    double price = usdBdt / perUsd;
                                    if (Double.isFinite(price) && price > 0
                                            && price <= 1e15
                                            && storeRateIfNotManual(app,
                                                    c.symbol, price))
                                        updated++;
                                }
                            }
                        }
                    }
                } catch (Exception e) {
                    if (errors.length() > 0) errors.append("; ");
                    errors.append("fiat:").append(e.getClass().getSimpleName());
                }
            } catch (Exception e) {
                if (errors.length() > 0) errors.append("; ");
                errors.append(e.getClass().getSimpleName());
            } finally {
                FETCHING.set(false);
            }
            final int fUpdated = updated;
            final String fError = errors.length() == 0 ? null : errors.toString();
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (cb != null) cb.done(fUpdated > 0, fUpdated, fError);
            });
        }).start();
    }
    /** Store a fetched rate only if the user has not set a manual rate
     *  in the meantime (checked and written atomically under LOCK). */
    private static boolean storeRateIfNotManual(Context ctx, String symbol,
                                                double rate) {
        if (!Double.isFinite(rate) || rate <= 0 || rate > 1e15) return false;
        synchronized (LOCK) {
            if (isManual(ctx, symbol)) return false;
            String sym = norm(symbol);
            Prefs.sp(ctx).edit()
                    .putString("rate_d_" + sym, Double.toString(rate))
                    .putFloat("rate_" + sym, (float) rate)
                    .putLong("rate_time_" + sym, System.currentTimeMillis())
                    .apply();
            return true;
        }
    }
    private static String httpGet(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(12000);
        con.setReadTimeout(12000);
        con.setRequestProperty("User-Agent", "MyExpense/1.0 (Android)");
        con.setRequestProperty("Accept", "application/json");
        try {
            int code = con.getResponseCode();
            if (code < 200 || code >= 300)
                throw new java.io.IOException("HTTP " + code);
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    con.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                char[] buf = new char[8192];
                int n;
                while ((n = br.read(buf)) != -1) {
                    sb.append(buf, 0, n);
                    if (sb.length() > 1024 * 1024) // prices are tiny
                        throw new java.io.IOException("response too large");
                }
                return sb.toString();
            }
        } finally {
            con.disconnect();
        }
    }

    // ---------- built-in searchable catalogs ----------
    /** Major world fiat currencies: {ISO code, English name, symbol}. */
    public static final String[][] FIAT_CATALOG = {
        {"USD","US Dollar","$"},{"EUR","Euro","€"},{"GBP","British Pound","£"},
        {"JPY","Japanese Yen","¥"},{"CNY","Chinese Yuan","¥"},{"INR","Indian Rupee","₹"},
        {"PKR","Pakistani Rupee","Rs"},{"SAR","Saudi Riyal","﷼"},{"AED","UAE Dirham","د.إ"},
        {"KWD","Kuwaiti Dinar","د.ك"},{"QAR","Qatari Riyal","﷼"},{"MYR","Malaysian Ringgit","RM"},
        {"SGD","Singapore Dollar","S$"},{"AUD","Australian Dollar","A$"},{"CAD","Canadian Dollar","C$"},
        {"CHF","Swiss Franc","CHF"},{"HKD","Hong Kong Dollar","HK$"},{"NZD","New Zealand Dollar","NZ$"},
        {"KRW","South Korean Won","₩"},{"THB","Thai Baht","฿"},{"IDR","Indonesian Rupiah","Rp"},
        {"PHP","Philippine Peso","₱"},{"VND","Vietnamese Dong","₫"},{"LKR","Sri Lankan Rupee","Rs"},
        {"NPR","Nepalese Rupee","Rs"},{"MMK","Myanmar Kyat","K"},{"BTN","Bhutanese Ngultrum","Nu"},
        {"MVR","Maldivian Rufiyaa","Rf"},{"AFN","Afghan Afghani","؋"},{"OMR","Omani Rial","﷼"},
        {"BHD","Bahraini Dinar","د.ب"},{"JOD","Jordanian Dinar","د.ا"},{"EGP","Egyptian Pound","E£"},
        {"TRY","Turkish Lira","₺"},{"RUB","Russian Ruble","₽"},{"ZAR","South African Rand","R"},
        {"BRL","Brazilian Real","R$"},{"MXN","Mexican Peso","$"},{"SEK","Swedish Krona","kr"},
        {"NOK","Norwegian Krone","kr"},{"DKK","Danish Krone","kr"},{"PLN","Polish Zloty","zł"},
        {"NGN","Nigerian Naira","₦"},{"KES","Kenyan Shilling","KSh"},{"IQD","Iraqi Dinar","د.ع"},
        {"IRR","Iranian Rial","﷼"},{"BND","Brunei Dollar","B$"},{"TWD","Taiwan Dollar","NT$"},
    };
    /** Top cryptocurrencies: {symbol, name, CoinGecko id}. */
    public static final String[][] CRYPTO_CATALOG = {
        {"USDT","Tether","tether"},{"BTC","Bitcoin","bitcoin"},
        {"ETH","Ethereum","ethereum"},{"USDC","USD Coin","usd-coin"},
        {"BNB","BNB","binancecoin"},{"SOL","Solana","solana"},
        {"XRP","XRP","ripple"},{"ADA","Cardano","cardano"},
        {"DOGE","Dogecoin","dogecoin"},{"TRX","TRON","tron"},
        {"TON","Toncoin","the-open-network"},{"LINK","Chainlink","chainlink"},
        {"AVAX","Avalanche","avalanche-2"},{"DOT","Polkadot","polkadot"},
        {"LTC","Litecoin","litecoin"},{"BCH","Bitcoin Cash","bitcoin-cash"},
        {"NEAR","NEAR Protocol","near"},{"UNI","Uniswap","uniswap"},
        {"ATOM","Cosmos","cosmos"},{"XLM","Stellar","stellar"},
        {"ETC","Ethereum Classic","ethereum-classic"},{"FIL","Filecoin","filecoin"},
        {"APT","Aptos","aptos"},{"ARB","Arbitrum","arbitrum"},
        {"OP","Optimism","optimism"},{"INJ","Injective","injective-protocol"},
        {"SUI","Sui","sui"},{"PEPE","Pepe","pepe"},{"SHIB","Shiba Inu","shiba-inu"},
        {"DAI","Dai","dai"},{"MATIC","Polygon","matic-network"},
        {"ICP","Internet Computer","internet-computer"},{"HBAR","Hedera","hedera-hashgraph"},
        {"VET","VeChain","vechain"},{"ALGO","Algorand","algorand"},
        {"XMR","Monero","monero"},{"AAVE","Aave","aave"},
        {"GRT","The Graph","the-graph"},{"SAND","The Sandbox","the-sandbox"},
        {"MANA","Decentraland","decentraland"},{"AXS","Axie Infinity","axie-infinity"},
    };
    /** Search both catalogs by symbol or name (empty query = all).
     *  Returns Cur objects ready for add(); already-added ones included
     *  so the UI can mark them. */
    public static List<Cur> searchCatalog(String query) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.US);
        List<Cur> out = new ArrayList<>();
        for (String[] f : FIAT_CATALOG)
            if (q.isEmpty() || f[0].toLowerCase(Locale.US).contains(q)
                    || f[1].toLowerCase(Locale.US).contains(q))
                out.add(new Cur(f[0], f[1] + " (" + f[2] + ")", "fiat", ""));
        for (String[] c : CRYPTO_CATALOG)
            if (q.isEmpty() || c[0].toLowerCase(Locale.US).contains(q)
                    || c[1].toLowerCase(Locale.US).contains(q))
                out.add(new Cur(c[0], c[1], "crypto", c[2]));
        return out;
    }
    public static String fiatSymbol(String code) {
        for (String[] f : FIAT_CATALOG) if (f[0].equals(norm(code))) return f[2];
        return norm(code);
    }
}
