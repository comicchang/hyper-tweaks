package com.ooxxcc.hypertweaks.search;

import android.app.UiModeManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 本地应用启动事件、硬件上下文锚点与搜索点击学习持久化存储（运行在 com.android.quicksearchbox 后台线程）：
 * 1. launch_events（含 ctx_flags 充电/蓝牙音频/车载位掩码，保留近 14 天最多 8000 条）；
 * 2. query_clicks（端侧 Query-to-App 点击学习表，支持 3 天精确词直通 Top Hit + 7 天前缀共享半衰期衰减）；
 * 3. 零额外权限采集实时场景（Wi-Fi SSID/BSSID、被动粗网格、充电、蓝牙/有线音频、车载模式）。
 */
public final class ContextCollector {

    private static final String TAG = SearchPlusHook.TAG;
    private static final String DB_NAME = "qsb_smart_usage.db";
    private static final int DB_VERSION = 3;
    private static final String TABLE = "launch_events";
    private static final String META_TABLE = "collector_meta";
    private static final String CLICKS_TABLE = "query_clicks";
    private static final String META_CLEAR_CUTOFF = "clear_cutoff_ts";

    private static final long FOURTEEN_DAYS_MS = 14L * 24L * 3600L * 1000L;
    private static final long THREE_DAYS_MS = 3L * 24L * 3600L * 1000L;
    private static final long SEVEN_DAYS_MS = 7L * 24L * 3600L * 1000L;
    private static final double LN2 = Math.log(2.0);
    private static final long MIN_SYNC_INTERVAL_MS = 5000L;
    private static final long DEDUP_WINDOW_MS = 8000L;
    private static final long RECENT_LOC_WINDOW_MS = 5L * 60L * 1000L;
    private static final long PASSIVE_LOC_MAX_AGE_MS = 30L * 60L * 1000L;
    private static final int MAX_ROWS = 8000;
    private static final int MAX_CLICK_ROWS = 1500;
    private static final int EVENT_ACTIVITY_RESUMED = 1;

    private static final class ClickRow {
        final String queryNorm;
        final String pkg;
        final double weighted;
        final int exactHits;
        final long lastTs;

        ClickRow(String queryNorm, String pkg, double weighted, int exactHits, long lastTs) {
            this.queryNorm = queryNorm;
            this.pkg = pkg;
            this.weighted = weighted;
            this.exactHits = exactHits;
            this.lastTs = lastTs;
        }
    }

    private final Context mAppCtx;
    private final DbHelper mDbHelper;
    private long mLastSyncWallMs = 0L;
    private long mLastSyncedEventTs = 0L;
    private long mClearCutoffTs = 0L;
    private String mLastAcceptedPkg = "";
    private long mLastAcceptedTs = 0L;
    private volatile String mLastKnownLocKey = "";
    private volatile int mLastKnownCtxFlags = 0;
    private volatile int mTotalEvents = 0;
    private volatile int mLocTaggedEvents = 0;
    private volatile int mTotalQueryClicks = 0;
    private volatile boolean mUsageStatsAvailable = false;
    private volatile List<ClickRow> mClickCache = new ArrayList<>();

    private static final class DbHelper extends SQLiteOpenHelper {
        DbHelper(Context ctx) {
            super(ctx, DB_NAME, null, DB_VERSION);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE + " ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + "pkg TEXT NOT NULL,"
                    + "ts INTEGER NOT NULL,"
                    + "hour INTEGER NOT NULL,"
                    + "weekday INTEGER NOT NULL,"
                    + "loc_key TEXT NOT NULL DEFAULT '',"
                    + "ctx_flags INTEGER NOT NULL DEFAULT 0"
                    + ")");
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS idx_pkg_ts ON " + TABLE + "(pkg, ts)");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_ts ON " + TABLE + "(ts)");
            db.execSQL("CREATE TABLE IF NOT EXISTS " + META_TABLE + " ("
                    + "k TEXT PRIMARY KEY,"
                    + "v INTEGER NOT NULL"
                    + ")");
            createClicksTable(db);
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                db.execSQL("CREATE TABLE IF NOT EXISTS " + META_TABLE + " ("
                        + "k TEXT PRIMARY KEY,"
                        + "v INTEGER NOT NULL"
                        + ")");
            }
            if (oldVersion < 3) {
                try {
                    db.execSQL("ALTER TABLE " + TABLE + " ADD COLUMN ctx_flags INTEGER NOT NULL DEFAULT 0");
                } catch (Throwable ignored) {
                }
                createClicksTable(db);
            }
        }

        private static void createClicksTable(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + CLICKS_TABLE + " ("
                    + "query_norm TEXT NOT NULL,"
                    + "pkg TEXT NOT NULL,"
                    + "weighted REAL NOT NULL DEFAULT 0,"
                    + "exact_hits INTEGER NOT NULL DEFAULT 0,"
                    + "last_ts INTEGER NOT NULL,"
                    + "PRIMARY KEY(query_norm, pkg)"
                    + ")");
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_clicks_ts ON " + CLICKS_TABLE + "(last_ts)");
        }
    }

    public ContextCollector(Context appCtx) {
        this.mAppCtx = appCtx.getApplicationContext();
        this.mDbHelper = new DbHelper(this.mAppCtx);
        initStatsFromDb();
        reloadClickCache();
    }

    private void initStatsFromDb() {
        try {
            SQLiteDatabase db = mDbHelper.getReadableDatabase();
            try (Cursor c = db.rawQuery(
                    "SELECT MAX(ts), COUNT(*), SUM(CASE WHEN loc_key != '' THEN 1 ELSE 0 END) FROM " + TABLE, null)) {
                if (c.moveToFirst()) {
                    long maxDbTs = c.isNull(0) ? 0L : c.getLong(0);
                    mLastSyncedEventTs = Math.max(mLastSyncedEventTs, maxDbTs);
                    mTotalEvents = c.getInt(1);
                    mLocTaggedEvents = c.isNull(2) ? 0 : c.getInt(2);
                }
            }
            try (Cursor mc = db.rawQuery(
                    "SELECT v FROM " + META_TABLE + " WHERE k = ?", new String[]{META_CLEAR_CUTOFF})) {
                if (mc.moveToFirst()) {
                    mClearCutoffTs = mc.getLong(0);
                    mLastSyncedEventTs = Math.max(mLastSyncedEventTs, mClearCutoffTs);
                }
            }
            try (Cursor lc = db.rawQuery(
                    "SELECT pkg, ts FROM " + TABLE + " ORDER BY ts DESC LIMIT 1", null)) {
                if (lc.moveToFirst()) {
                    mLastAcceptedPkg = lc.getString(0);
                    mLastAcceptedTs = lc.getLong(1);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "initStatsFromDb failed: " + t.getMessage());
        }
    }

    private synchronized void reloadClickCache() {
        List<ClickRow> rows = new ArrayList<>();
        try {
            long cutoff = System.currentTimeMillis() - FOURTEEN_DAYS_MS;
            SQLiteDatabase db = mDbHelper.getReadableDatabase();
            try (Cursor c = db.query(CLICKS_TABLE,
                    new String[]{"query_norm", "pkg", "weighted", "exact_hits", "last_ts"},
                    "last_ts >= ?",
                    new String[]{String.valueOf(cutoff)},
                    null, null, "last_ts DESC", String.valueOf(MAX_CLICK_ROWS))) {
                while (c.moveToNext()) {
                    rows.add(new ClickRow(
                            c.getString(0),
                            c.getString(1),
                            c.getDouble(2),
                            c.getInt(3),
                            c.getLong(4)));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "reloadClickCache failed: " + t.getMessage());
        }
        mClickCache = rows;
        mTotalQueryClicks = rows.size();
    }

    /** 记录搜索结果页点击：(query -> pkg) 端侧学习，用于 Spotlight Top Hit 晋升。 */
    public synchronized void recordQueryClick(String rawQuery, String pkg) {
        if (TextUtils.isEmpty(pkg)) return;
        recordDirectLaunch(pkg);
        String qNorm = normalizeQuery(rawQuery);
        if (qNorm.isEmpty()) return;

        long now = System.currentTimeMillis();
        try {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            double prevWeighted = 0.0;
            int prevHits = 0;
            long prevTs = 0L;
            try (Cursor c = db.query(CLICKS_TABLE,
                    new String[]{"weighted", "exact_hits", "last_ts"},
                    "query_norm = ? AND pkg = ?",
                    new String[]{qNorm, pkg}, null, null, null)) {
                if (c.moveToFirst()) {
                    prevWeighted = c.getDouble(0);
                    prevHits = c.getInt(1);
                    prevTs = c.getLong(2);
                }
            }
            double decayed = prevTs > 0L
                    ? prevWeighted * Math.exp(-LN2 * Math.max(0L, now - prevTs) / (double) SEVEN_DAYS_MS)
                    : 0.0;
            double nextWeighted = decayed + 1.0;
            int nextHits = (prevTs > 0L && (now - prevTs) <= THREE_DAYS_MS) ? (prevHits + 1) : 1;

            ContentValues cv = new ContentValues();
            cv.put("query_norm", qNorm);
            cv.put("pkg", pkg);
            cv.put("weighted", nextWeighted);
            cv.put("exact_hits", nextHits);
            cv.put("last_ts", now);
            db.insertWithOnConflict(CLICKS_TABLE, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
            db.delete(CLICKS_TABLE, "last_ts < ?", new String[]{String.valueOf(now - FOURTEEN_DAYS_MS)});
            reloadClickCache();
            Log.i(TAG, "[LEARN] query click recorded len=" + qNorm.length() + " pkg=" + pkg
                    + " hits3d=" + nextHits);
        } catch (Throwable t) {
            Log.w(TAG, "recordQueryClick failed: " + t.getMessage());
        }
    }

    /** 实时写入一次直接启动事件（如下拉推荐点击或搜索打开），不等 5s UsageStats 轮询即可刷新序列与频次。 */
    public synchronized void recordDirectLaunch(String pkg) {
        if (TextUtils.isEmpty(pkg)) return;
        long now = System.currentTimeMillis();
        if (isDuplicateRecent(pkg, now)) return;
        mLastKnownLocKey = resolveCurrentLocationKey(mAppCtx);
        mLastKnownCtxFlags = resolveCurrentContextFlags(mAppCtx);
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        int dow = cal.get(Calendar.DAY_OF_WEEK);
        boolean weekday = (dow != Calendar.SATURDAY && dow != Calendar.SUNDAY);
        try {
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            ContentValues cv = new ContentValues();
            cv.put("pkg", pkg);
            cv.put("ts", now);
            cv.put("hour", hour);
            cv.put("weekday", weekday ? 1 : 0);
            cv.put("loc_key", mLastKnownLocKey);
            cv.put("ctx_flags", mLastKnownCtxFlags);
            db.insertWithOnConflict(TABLE, null, cv, SQLiteDatabase.CONFLICT_IGNORE);
            mLastAcceptedPkg = pkg;
            mLastAcceptedTs = now;
            mLastSyncedEventTs = Math.max(mLastSyncedEventTs, now);
            initStatsFromDb();
        } catch (Throwable ignored) {
        }
    }

    /** O(N_clicks) 纯内存读取当前查询词对每个包名的点击亲和信号（主线程零 SQLite I/O）。 */
    public Map<String, SmartScoreEngine.QueryClickSignal> buildQueryClickMap(String rawQuery) {
        String qNorm = normalizeQuery(rawQuery);
        List<ClickRow> cache = mClickCache;
        if (qNorm.isEmpty() || cache == null || cache.isEmpty()) {
            return java.util.Collections.emptyMap();
        }
        long now = System.currentTimeMillis();
        Map<String, double[]> acc = new HashMap<>(); // [exact3dHits, weighted7d, maxPrefixRatio]
        for (ClickRow row : cache) {
            long ageMs = now - row.lastTs;
            if (ageMs < 0L || ageMs > SEVEN_DAYS_MS) continue;
            double ratio;
            boolean exact = row.queryNorm.equals(qNorm);
            if (exact) {
                ratio = 1.0;
            } else if (row.queryNorm.startsWith(qNorm)) {
                // 曾搜 "wx" 点过微信 -> 这次打 "w" 也共享前缀强化
                ratio = (double) qNorm.length() / Math.max(1, row.queryNorm.length());
            } else if (qNorm.startsWith(row.queryNorm) && row.queryNorm.length() >= 2) {
                ratio = (double) row.queryNorm.length() / Math.max(1, qNorm.length());
            } else {
                continue;
            }
            double decayed = row.weighted * Math.exp(-LN2 * ageMs / (double) SEVEN_DAYS_MS);
            double[] st = acc.get(row.pkg);
            if (st == null) {
                st = new double[3];
                acc.put(row.pkg, st);
            }
            if (exact && ageMs <= THREE_DAYS_MS) {
                st[0] += row.exactHits;
            }
            st[1] += decayed * ratio;
            if (ratio > st[2]) st[2] = ratio;
        }
        Map<String, SmartScoreEngine.QueryClickSignal> out = new HashMap<>(acc.size());
        for (Map.Entry<String, double[]> e : acc.entrySet()) {
            double[] st = e.getValue();
            out.put(e.getKey(), new SmartScoreEngine.QueryClickSignal(
                    (int) Math.round(st[0]), st[1], st[2]));
        }
        return out;
    }

    public synchronized void syncIfNeeded(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && (now - mLastSyncWallMs) < MIN_SYNC_INTERVAL_MS) {
            return;
        }
        mLastSyncWallMs = now;
        mLastKnownLocKey = resolveCurrentLocationKey(mAppCtx);
        mLastKnownCtxFlags = resolveCurrentContextFlags(mAppCtx);

        long floorTs = Math.max(now - FOURTEEN_DAYS_MS, mClearCutoffTs);
        long startTs = mLastSyncedEventTs > 0 ? Math.max(mLastSyncedEventTs, floorTs) : floorTs;
        if (startTs >= now) {
            return;
        }

        List<SmartScoreEngine.LaunchEvent> batch = new ArrayList<>();
        long maxTs = mLastSyncedEventTs;
        int rawEventCount = 0;
        boolean directOk = false;

        try {
            UsageStatsManager usm = (UsageStatsManager) mAppCtx.getSystemService(Context.USAGE_STATS_SERVICE);
            UsageEvents events = (usm != null) ? usm.queryEvents(startTs, now) : null;
            if (events != null) {
                UsageEvents.Event ev = new UsageEvents.Event();
                Calendar cal = Calendar.getInstance();
                while (events.hasNextEvent()) {
                    events.getNextEvent(ev);
                    rawEventCount++;
                    if (ev.getEventType() != EVENT_ACTIVITY_RESUMED) continue;
                    String pkg = ev.getPackageName();
                    long ts = ev.getTimeStamp();
                    if (TextUtils.isEmpty(pkg) || ts < floorTs) continue;
                    if (isDuplicateRecent(pkg, ts)) continue;
                    mLastAcceptedPkg = pkg;
                    mLastAcceptedTs = ts;
                    if (ts > maxTs) maxTs = ts;

                    cal.setTimeInMillis(ts);
                    int hour = cal.get(Calendar.HOUR_OF_DAY);
                    int dow = cal.get(Calendar.DAY_OF_WEEK);
                    boolean isWeekday = (dow != Calendar.SATURDAY && dow != Calendar.SUNDAY);
                    boolean isRecent = (now - ts) <= RECENT_LOC_WINDOW_MS;
                    String locKey = isRecent ? mLastKnownLocKey : "";
                    int ctxFlags = isRecent ? mLastKnownCtxFlags : 0;
                    batch.add(new SmartScoreEngine.LaunchEvent(pkg, ts, hour, isWeekday, locKey, ctxFlags));
                }
                if (rawEventCount > 0) directOk = true;
            }
        } catch (SecurityException se) {
            Log.w(TAG, "Direct UsageStats unavailable, will try module provider: " + se.getMessage());
        } catch (Throwable t) {
            Log.e(TAG, "syncIfNeeded direct error", t);
        }

        boolean providerOk = false;
        if (!directOk) {
            try {
                Bundle req = new Bundle();
                req.putLong(UsageStatsProvider.EXTRA_START_TS, startTs);
                req.putLong(UsageStatsProvider.EXTRA_END_TS, now);
                Bundle res = mAppCtx.getContentResolver().call(
                        UsageStatsProvider.CONTENT_URI, UsageStatsProvider.METHOD_QUERY_EVENTS, null, req);
                if (res != null && res.getBoolean(UsageStatsProvider.EXTRA_OK, false)) {
                    providerOk = true;
                    String[] pkgs = res.getStringArray(UsageStatsProvider.EXTRA_PKGS);
                    long[] tss = res.getLongArray(UsageStatsProvider.EXTRA_TS);
                    if (pkgs != null && tss != null) {
                        int n = Math.min(pkgs.length, tss.length);
                        Calendar cal = Calendar.getInstance();
                        for (int i = 0; i < n; i++) {
                            String pkg = pkgs[i];
                            long ts = tss[i];
                            if (TextUtils.isEmpty(pkg) || ts < floorTs) continue;
                            if (isDuplicateRecent(pkg, ts)) continue;
                            mLastAcceptedPkg = pkg;
                            mLastAcceptedTs = ts;
                            if (ts > maxTs) maxTs = ts;
                            cal.setTimeInMillis(ts);
                            int hour = cal.get(Calendar.HOUR_OF_DAY);
                            int dow = cal.get(Calendar.DAY_OF_WEEK);
                            boolean isWeekday = (dow != Calendar.SATURDAY && dow != Calendar.SUNDAY);
                            boolean isRecent = (now - ts) <= RECENT_LOC_WINDOW_MS;
                            String locKey = isRecent ? mLastKnownLocKey : "";
                            int ctxFlags = isRecent ? mLastKnownCtxFlags : 0;
                            batch.add(new SmartScoreEngine.LaunchEvent(pkg, ts, hour, isWeekday, locKey, ctxFlags));
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "UsageStatsProvider fallback failed: " + t.getMessage());
            }
        }

        mUsageStatsAvailable = directOk || providerOk || mTotalEvents > 0;

        if (!batch.isEmpty()) {
            try {
                SQLiteDatabase db = mDbHelper.getWritableDatabase();
                db.beginTransaction();
                try {
                    ContentValues cv = new ContentValues();
                    for (SmartScoreEngine.LaunchEvent item : batch) {
                        cv.clear();
                        cv.put("pkg", item.pkg);
                        cv.put("ts", item.timestampMs);
                        cv.put("hour", item.hourOfDay);
                        cv.put("weekday", item.isWeekday ? 1 : 0);
                        cv.put("loc_key", item.locKey);
                        cv.put("ctx_flags", item.ctxFlags);
                        db.insertWithOnConflict(TABLE, null, cv, SQLiteDatabase.CONFLICT_IGNORE);
                    }
                    long cutoff = now - FOURTEEN_DAYS_MS;
                    db.delete(TABLE, "ts < ?", new String[]{String.valueOf(cutoff)});
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
                mLastSyncedEventTs = Math.max(mLastSyncedEventTs, maxTs);
                initStatsFromDb();
                if (mTotalEvents > MAX_ROWS) {
                    trimOverflowRows(db);
                    initStatsFromDb();
                }
                Log.i(TAG, "synced " + batch.size() + " launch events (" + (providerOk ? "provider" : "direct")
                        + "), total=" + mTotalEvents + " locTagged=" + mLocTaggedEvents
                        + " ctxFlags=" + mLastKnownCtxFlags);
            } catch (Throwable t) {
                Log.e(TAG, "syncIfNeeded db error", t);
            }
        }
    }

    private boolean isDuplicateRecent(String pkg, long ts) {
        return pkg.equals(mLastAcceptedPkg)
                && ts >= mLastAcceptedTs
                && (ts - mLastAcceptedTs) < DEDUP_WINDOW_MS;
    }

    public synchronized List<SmartScoreEngine.LaunchEvent> loadRecentEvents() {
        List<SmartScoreEngine.LaunchEvent> list = new ArrayList<>();
        try {
            long cutoff = Math.max(System.currentTimeMillis() - FOURTEEN_DAYS_MS, mClearCutoffTs);
            SQLiteDatabase db = mDbHelper.getReadableDatabase();
            try (Cursor c = db.query(TABLE,
                    new String[]{"pkg", "ts", "hour", "weekday", "loc_key", "ctx_flags"},
                    "ts >= ?",
                    new String[]{String.valueOf(cutoff)},
                    null, null, "ts DESC", String.valueOf(MAX_ROWS))) {
                while (c.moveToNext()) {
                    list.add(new SmartScoreEngine.LaunchEvent(
                            c.getString(0),
                            c.getLong(1),
                            c.getInt(2),
                            c.getInt(3) == 1,
                            c.getString(4),
                            c.getInt(5)));
                }
            }
        } catch (Throwable t) {
            Log.e(TAG, "loadRecentEvents error", t);
        }
        return list;
    }

    /** 找出最近一次非系统排除列表的前台应用包名，用于一阶马尔可夫序列推荐。 */
    public static String findLastAppPkg(List<SmartScoreEngine.LaunchEvent> descEvents, Set<String> excluded) {
        if (descEvents == null) return "";
        for (SmartScoreEngine.LaunchEvent ev : descEvents) {
            if (ev == null || TextUtils.isEmpty(ev.pkg)) continue;
            if (excluded != null && excluded.contains(ev.pkg)) continue;
            return ev.pkg;
        }
        return "";
    }

    public synchronized void clearAllEvents() {
        try {
            long now = System.currentTimeMillis();
            SQLiteDatabase db = mDbHelper.getWritableDatabase();
            db.beginTransaction();
            try {
                db.delete(TABLE, null, null);
                db.delete(CLICKS_TABLE, null, null);
                ContentValues cv = new ContentValues();
                cv.put("k", META_CLEAR_CUTOFF);
                cv.put("v", now);
                db.insertWithOnConflict(META_TABLE, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            mClearCutoffTs = now;
            mLastSyncedEventTs = now;
            mLastAcceptedPkg = "";
            mLastAcceptedTs = 0L;
            mTotalEvents = 0;
            mLocTaggedEvents = 0;
            mClickCache = new ArrayList<>();
            mTotalQueryClicks = 0;
        } catch (Throwable t) {
            Log.w(TAG, "clearAllEvents failed: " + t.getMessage());
        }
    }

    public String getCurrentLocationKey() {
        return mLastKnownLocKey;
    }

    public int getCurrentContextFlags() {
        return mLastKnownCtxFlags;
    }

    public int getTotalEvents() {
        return mTotalEvents;
    }

    public int getLocTaggedEvents() {
        return mLocTaggedEvents;
    }

    public int getTotalQueryClicks() {
        return mTotalQueryClicks;
    }

    /** 格式化端侧 (query -> app) 点击学习表（按 7 天衰减权重降序，供内部算法细节面板查看）。 */
    public String formatClickLearningReport(Map<String, String> labelByPkg, int maxRows) {
        List<ClickRow> cache = mClickCache;
        if (cache == null || cache.isEmpty()) {
            return "(暂无搜索点击学习样本，在全局搜索点击应用后将自动学习)";
        }
        long now = System.currentTimeMillis();
        List<ClickRow> active = new ArrayList<>();
        final Map<ClickRow, Double> decayedMap = new HashMap<>();
        for (ClickRow row : cache) {
            long ageMs = now - row.lastTs;
            if (ageMs < 0L || ageMs > SEVEN_DAYS_MS) continue;
            double decayed = row.weighted * Math.exp(-LN2 * ageMs / (double) SEVEN_DAYS_MS);
            active.add(row);
            decayedMap.put(row, decayed);
        }
        if (active.isEmpty()) {
            return "(近 7 天暂无活跃搜索点击记忆)";
        }
        java.util.Collections.sort(active, (a, b) -> Double.compare(decayedMap.get(b), decayedMap.get(a)));
        StringBuilder sb = new StringBuilder();
        int cap = Math.min(maxRows, active.size());
        for (int i = 0; i < cap; i++) {
            ClickRow r = active.get(i);
            long ageMs = Math.max(0L, now - r.lastTs);
            int hits3d = ageMs <= THREE_DAYS_MS ? r.exactHits : 0;
            String label = (labelByPkg != null && labelByPkg.containsKey(r.pkg))
                    ? labelByPkg.get(r.pkg) : r.pkg;
            String ageText = ageMs < 3600_000L
                    ? ((ageMs / 60_000L) + "m前")
                    : (ageMs < 86400_000L ? ((ageMs / 3600_000L) + "h前") : ((ageMs / 86400_000L) + "d前"));
            sb.append(String.format(Locale.US, "%2d. \"%s\" -> %s [3d精确:%d | 7d权:%.2f | %s]\n",
                    i + 1, r.queryNorm, label, hits3d, decayedMap.get(r), ageText));
        }
        return sb.toString().trim();
    }

    public boolean isUsageStatsAvailable() {
        return mUsageStatsAvailable;
    }

    private void trimOverflowRows(SQLiteDatabase db) {
        try {
            db.execSQL("DELETE FROM " + TABLE + " WHERE id NOT IN (SELECT id FROM " + TABLE + " ORDER BY ts DESC LIMIT " + MAX_ROWS + ")");
        } catch (Throwable ignored) {
        }
    }

    private static String normalizeQuery(String raw) {
        if (raw == null) return "";
        String t = raw.trim().toLowerCase(Locale.ROOT);
        if (t.length() > 32) t = t.substring(0, 32);
        return t;
    }

    /** 零额外权限探测硬件上下文锚点：充电 / 蓝牙与有线音频输出 / 车载模式。 */
    public static int resolveCurrentContextFlags(Context ctx) {
        int flags = 0;
        if (ctx == null) return 0;
        try {
            Intent bat = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null && bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0) {
                flags |= SmartScoreEngine.CTX_CHARGING;
            }
        } catch (Throwable ignored) {
        }
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                AudioDeviceInfo[] outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
                if (outs != null) {
                    for (AudioDeviceInfo d : outs) {
                        int type = d.getType();
                        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                                || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                                || type == AudioDeviceInfo.TYPE_BLE_HEADSET
                                || type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                                || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                                || type == AudioDeviceInfo.TYPE_USB_HEADSET) {
                            flags |= SmartScoreEngine.CTX_AUDIO_OUT;
                            break;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            UiModeManager umm = (UiModeManager) ctx.getSystemService(Context.UI_MODE_SERVICE);
            if (umm != null && umm.getCurrentModeType() == Configuration.UI_MODE_TYPE_CAR) {
                flags |= SmartScoreEngine.CTX_CAR_MODE;
            }
        } catch (Throwable ignored) {
        }
        return flags;
    }

    public static String describeContextFlags(int flags) {
        if (flags == 0) return "常规";
        StringBuilder sb = new StringBuilder();
        if ((flags & SmartScoreEngine.CTX_CHARGING) != 0) sb.append("充电");
        if ((flags & SmartScoreEngine.CTX_AUDIO_OUT) != 0) {
            if (sb.length() > 0) sb.append("+");
            sb.append("耳机/蓝牙");
        }
        if ((flags & SmartScoreEngine.CTX_CAR_MODE) != 0) {
            if (sb.length() > 0) sb.append("+");
            sb.append("车载");
        }
        return sb.toString();
    }

    @SuppressWarnings("deprecation")
    public static String resolveCurrentLocationKey(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            boolean onWifi = false;
            boolean onCellular = false;
            if (cm != null) {
                Network active = cm.getActiveNetwork();
                if (active != null) {
                    NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                    if (caps != null) {
                        onWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                        onCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
                    }
                }
            }

            if (onWifi) {
                try {
                    WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        WifiInfo info = wm.getConnectionInfo();
                        if (info != null) {
                            String rawSsid = info.getSSID();
                            String ssid = "";
                            if (rawSsid != null && !rawSsid.isEmpty() && !"<unknown ssid>".equalsIgnoreCase(rawSsid)) {
                                ssid = rawSsid.startsWith("\"") && rawSsid.endsWith("\"") && rawSsid.length() >= 2
                                        ? rawSsid.substring(1, rawSsid.length() - 1)
                                        : rawSsid;
                            }
                            String rawBssid = info.getBSSID();
                            String bssidPrefix = "";
                            if (rawBssid != null && !rawBssid.isEmpty() && !"02:00:00:00:00:00".equals(rawBssid)) {
                                String[] parts = rawBssid.toLowerCase(Locale.US).split(":");
                                if (parts.length >= 4) {
                                    bssidPrefix = parts[0] + ":" + parts[1] + ":" + parts[2] + ":" + parts[3];
                                } else {
                                    bssidPrefix = rawBssid.toLowerCase(Locale.US);
                                }
                            }
                            if (!ssid.isEmpty() || !bssidPrefix.isEmpty()) {
                                return "wifi:" + ssid + "|" + bssidPrefix;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                String geo = resolvePassiveGeoGrid(ctx);
                return !geo.isEmpty() ? geo : "wifi:connected";
            }

            String geo = resolvePassiveGeoGrid(ctx);
            if (!geo.isEmpty()) return geo;
            if (onCellular) return "mobile";
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String resolvePassiveGeoGrid(Context ctx) {
        try {
            LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) return "";
            Location loc = lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER);
            if (loc == null) return "";
            long ageMs = System.currentTimeMillis() - loc.getTime();
            if (ageMs < 0 || ageMs > PASSIVE_LOC_MAX_AGE_MS) return "";
            int latBucket = (int) Math.round(loc.getLatitude() * 200.0);
            int lonBucket = (int) Math.round(loc.getLongitude() * 200.0);
            return "geo:" + latBucket + "," + lonBucket;
        } catch (Throwable ignored) {
            return "";
        }
    }
}
