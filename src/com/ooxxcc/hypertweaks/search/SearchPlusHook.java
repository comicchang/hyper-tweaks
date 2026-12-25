package com.ooxxcc.hypertweaks.search;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.UriMatcher;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.database.MergeCursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 小米全局搜索智能召回、点击学习、零词推荐与排序模块（作用域：com.android.quicksearchbox）：
 * 1. ApplicationsProvider.query 原生补召回（MergeCursor）：补齐纯包名、中文首字母、简全混拼、1 步错字容错，
 *    原生兼容图标、点击打开、高亮与 WebView/SugNative 双视图；
 * 2. H2.b.onClick + V2.F0.m 点击学习：端侧记录 (query -> pkg) 3 天精确词直通 Top Hit 与 7 天前缀反超；
 * 3. F0.E0.j()/k()/l() 后台线程接管下拉零词推荐：彻底免疫云端覆盖与广告回插，融合频次/近期/时段熵/位置/马尔可夫序列/DailyDose/硬件锚点；
 * 4. n2.i.N() 四维多重匹配 + 使用频率优先重排，彻底清零原厂云端热度。
 */
public class SearchPlusHook implements IXposedHookLoadPackage {

    public static final String TAG = "HyperTweaks:Search";
    public static final String PKG_SELF = "com.ooxxcc.hypertweaks";
    public static final String PKG_QSB = "com.android.quicksearchbox";
    public static final String PERM_CONTROL = "com.ooxxcc.hypertweaks.permission.CONTROL";

    public static final String ACTION_QUERY_STATE = "com.ooxxcc.hypertweaks.search.ACTION_QUERY_STATE";
    public static final String ACTION_STATE_RESULT = "com.ooxxcc.hypertweaks.search.ACTION_STATE_RESULT";
    public static final String ACTION_UPDATE_CONFIG = "com.ooxxcc.hypertweaks.search.ACTION_UPDATE_CONFIG";
    public static final String ACTION_FORCE_SYNC = "com.ooxxcc.hypertweaks.search.ACTION_FORCE_SYNC";
    public static final String ACTION_CLEAR_DATA = "com.ooxxcc.hypertweaks.search.ACTION_CLEAR_DATA";
    public static final String EXTRA_QUERY_NONCE = "query_nonce";
    public static final String EXTRA_SAVE_ACK = "save_ack";

    private static final String PREF_NAME = "qsb_smart_rank_cfg";
    public static final String KEY_ENABLE_REC = "enable_smart_rec";
    public static final String KEY_BLOCK_ADS = "block_ads";
    public static final String KEY_ENABLE_RANK = "enable_smart_rank";
    public static final String KEY_BLOCK_NOTIFY_PIN = "block_notify_pin";
    public static final String KEY_ENABLE_GOOGLE_ENGINE = "enable_google_engine";
    public static final String KEY_ENABLE_GOOGLE_BROWSER = "enable_google_browser";
    public static final String KEY_BLOCK_H5_SUGGEST = "block_h5_suggest";
    public static final String KEY_W_RECENCY = "w_recency";
    public static final String KEY_W_FREQ = "w_freq";
    public static final String KEY_W_SLOT = "w_slot";
    public static final String KEY_W_LOC = "w_loc";
    public static final String KEY_BLACKLIST = "blacklist_pkgs";

    private static final long SNAPSHOT_TTL_MS = 5000L;
    private static final long SUBPROC_CFG_TTL_MS = 5000L;
    private static final long APP_INDEX_TTL_MS = 15_000L;
    private static final int MAX_EXTRA_RECALLS = 12;
    private static final int MAX_ZKW_ITEMS = 10;

    private static final String[] DEFAULT_SUGGEST_COLUMNS = {
            "_id",
            "suggest_text_1",
            "suggest_intent_data",
            "suggest_icon_1",
            "suggest_icon_2",
            "suggest_shortcut_id",
            "suggest_text_pinyin",
            "suggest_text_split_pinyin",
            "suggest_text_for_short",
            "suggest_text_alias",
            "suggest_text_alias_pinyin",
            "suggest_text_alias_split_pinyin",
            "suggest_text_alias_for_short",
            "suggest_text_keywords",
            "suggest_text_description",
            "suggest_text_tags",
            "suggest_text_global_hot",
            "suggest_text_user_hot",
            "suggest_miui_extras_1"
    };

    private static final Set<String> SYSTEM_EXCLUDED_PKGS = new HashSet<>(Arrays.asList(
            "android",
            "com.android.systemui",
            "com.miui.home",
            "com.android.quicksearchbox",
            "com.lbe.security.miui",
            "com.miui.packageinstaller",
            "com.android.permissioncontroller",
            "com.miui.securitycenter",
            "com.xiaomi.xmsf",
            "com.miui.guardprovider"
    ));

    private static final class AppMeta {
        final String pkg;
        final String className;
        final String componentFlatten;
        final String intentUri;
        final String appDataUri;
        final String label;

        AppMeta(String pkg, String className, String componentFlatten, String intentUri, String label) {
            this.pkg = pkg;
            this.className = className;
            this.componentFlatten = componentFlatten;
            this.intentUri = intentUri;
            this.appDataUri = "content://com.android.quicksearchbox.applications/applications/" + pkg + "/" + className;
            this.label = label;
        }
    }

    private static final class AppIndexRow {
        final String title;
        final String alias;
        final String description;
        final String pinyin;
        final String splitPinyin;
        final String aliasPinyin;
        final String aliasSplitPinyin;
        final String forShort;
        final String pkg;
        final String cls;
        final String aliasForShort;
        final String tags;
        final String keywords;
        final String icon;
        final double userHot;
        final long lastResumeTime;
        final String functions;
        final String shortcutId;
        final SmartScoreEngine.AppCandidate candidate;

        AppIndexRow(String title, String alias, String description, String pinyin, String splitPinyin,
                    String aliasPinyin, String aliasSplitPinyin, String forShort, String pkg, String cls,
                    String aliasForShort, String tags, String keywords, String icon,
                    double userHot, long lastResumeTime, String functions) {
            this.title = nonNull(title);
            this.alias = nonNull(alias);
            this.description = nonNull(description);
            this.pinyin = nonNull(pinyin);
            this.splitPinyin = nonNull(splitPinyin);
            this.aliasPinyin = nonNull(aliasPinyin);
            this.aliasSplitPinyin = nonNull(aliasSplitPinyin);
            this.forShort = nonNull(forShort);
            this.pkg = nonNull(pkg);
            this.cls = nonNull(cls);
            this.aliasForShort = nonNull(aliasForShort);
            this.tags = nonNull(tags);
            this.keywords = nonNull(keywords);
            this.icon = nonNull(icon);
            this.userHot = userHot;
            this.lastResumeTime = lastResumeTime;
            this.functions = nonNull(functions);
            this.shortcutId = this.pkg + "/" + this.cls;
            this.candidate = new SmartScoreEngine.AppCandidate(
                    this.pkg,
                    this.title,
                    this.alias.isEmpty() ? null : Collections.singletonList(this.alias),
                    this.pinyin,
                    this.splitPinyin,
                    this.forShort,
                    this.aliasPinyin.isEmpty() ? null : Collections.singletonList(this.aliasPinyin),
                    this.aliasForShort.isEmpty() ? null : Collections.singletonList(this.aliasForShort),
                    0.0,
                    Math.max(0.0, userHot));
        }

        private static String nonNull(String s) {
            return s != null ? s : "";
        }
    }

    private static final class RecSnapshot {
        final List<SmartScoreEngine.RecScore> recs;
        final Map<String, SmartScoreEngine.RecScore> recByPkg;
        final List<AppMeta> readyApps;
        final long computedAtMs;
        final String locKey;
        final int ctxFlags;
        final String lastAppPkg;

        RecSnapshot(List<SmartScoreEngine.RecScore> recs,
                    Map<String, SmartScoreEngine.RecScore> recByPkg,
                    List<AppMeta> readyApps,
                    long computedAtMs,
                    String locKey,
                    int ctxFlags,
                    String lastAppPkg) {
            this.recs = recs;
            this.recByPkg = recByPkg;
            this.readyApps = readyApps;
            this.computedAtMs = computedAtMs;
            this.locKey = locKey;
            this.ctxFlags = ctxFlags;
            this.lastAppPkg = lastAppPkg != null ? lastAppPkg : "";
        }

        static final RecSnapshot EMPTY = new RecSnapshot(
                Collections.<SmartScoreEngine.RecScore>emptyList(),
                Collections.<String, SmartScoreEngine.RecScore>emptyMap(),
                Collections.<AppMeta>emptyList(),
                0L,
                "",
                0,
                "");
    }

    private static final class SubprocessConfig {
        final boolean rankEnabled;
        final long fetchedAtMs;

        SubprocessConfig(boolean rankEnabled, long fetchedAtMs) {
            this.rankEnabled = rankEnabled;
            this.fetchedAtMs = fetchedAtMs;
        }
    }

    private static volatile boolean sInitialized = false;
    private static volatile Context sAppCtx;
    private static volatile ContextCollector sCollector;
    private static volatile Handler sWorker;

    private static volatile RecSnapshot sSnapshot = RecSnapshot.EMPTY;
    private static final AtomicBoolean sRefreshScheduled = new AtomicBoolean(false);
    private static final AtomicInteger sExtraRecallCount = new AtomicInteger(0);

    // ApplicationsProvider 本地应用索引与跨进程开关短 TTL 内存缓存
    private static final Object APP_INDEX_LOCK = new Object();
    private static volatile List<AppIndexRow> sAppIndexCache = Collections.emptyList();
    private static volatile long sAppIndexAt = 0L;
    private static volatile SubprocessConfig sSubprocCfg = null;

    private static final ArrayDeque<String> sRecentSearchTraces = new ArrayDeque<>();
    private static final ArrayDeque<String> sRecentDetailedTraces = new ArrayDeque<>();

    @Override
    public void handleLoadPackage(final XC_LoadPackage.LoadPackageParam lpparam) {
        if (!PKG_QSB.equals(lpparam.packageName)) {
            return;
        }
        if ("com.android.quicksearchbox:ApplicationsProvider".equals(lpparam.processName)) {
            hookAppRecall(lpparam.classLoader);
            return;
        }
        if (!PKG_QSB.equals(lpparam.processName)) {
            return;
        }
        hookApplication(lpparam.classLoader);
        hookRecentAppAndAds(lpparam.classLoader);
        hookAppRecall(lpparam.classLoader);
        hookClientFilter(lpparam.classLoader);
        hookSearchRanking(lpparam.classLoader);
        hookClickLearning(lpparam.classLoader);
        GoogleSearchHook.install(lpparam);
    }

    static boolean isGoogleEngineEnabled() {
        return sAppCtx != null && getPrefs().getBoolean(KEY_ENABLE_GOOGLE_ENGINE, true);
    }

    static boolean isGoogleBrowserEnabled() {
        return sAppCtx != null && getPrefs().getBoolean(KEY_ENABLE_GOOGLE_BROWSER, true);
    }

    static boolean isBlockH5SuggestEnabled() {
        return sAppCtx != null && getPrefs().getBoolean(KEY_BLOCK_H5_SUGGEST, true);
    }

    private void hookApplication(final ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.quicksearchbox.QsbApplicationWrapper",
                    cl,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            initInQsbProcess((Context) param.thisObject);
                        }
                    });
            Log.i(TAG, "hooked QsbApplicationWrapper.onCreate");
        } catch (Throwable t) {
            Log.e(TAG, "hook QsbApplicationWrapper.onCreate failed", t);
            XposedBridge.log(t);
        }
    }

    private static synchronized void initInQsbProcess(Context app) {
        if (sInitialized || app == null) {
            return;
        }
        sInitialized = true;
        sAppCtx = app.getApplicationContext();
        sCollector = new ContextCollector(sAppCtx);

        HandlerThread ht = new HandlerThread("HyperTweaksSearchWorker");
        ht.start();
        sWorker = new Handler(ht.getLooper());

        sWorker.post(() -> {
            pullAuthoritativeConfig();
            refreshRecommendationsOnWorker(true);
        });

        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_QUERY_STATE);
        filter.addAction(ACTION_UPDATE_CONFIG);
        filter.addAction(ACTION_FORCE_SYNC);
        filter.addAction(ACTION_CLEAR_DATA);

        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, final Intent intent) {
                if (intent == null || intent.getAction() == null) return;
                final String action = intent.getAction();
                final String nonce = intent.getStringExtra(EXTRA_QUERY_NONCE);
                sWorker.post(() -> {
                    if (ACTION_UPDATE_CONFIG.equals(action)) {
                        boolean pulled = pullAuthoritativeConfig();
                        refreshRecommendationsOnWorker(true);
                        replyState(nonce, pulled);
                    } else if (ACTION_FORCE_SYNC.equals(action)) {
                        refreshRecommendationsOnWorker(true);
                        replyState(nonce, false);
                    } else if (ACTION_CLEAR_DATA.equals(action)) {
                        if (sCollector != null) sCollector.clearAllEvents();
                        refreshRecommendationsOnWorker(true);
                        replyState(nonce, false);
                    } else if (ACTION_QUERY_STATE.equals(action)) {
                        pullAuthoritativeConfig();
                        refreshRecommendationsOnWorker(false);
                        replyState(nonce, false);
                    }
                });
            }
        };

        if (Build.VERSION.SDK_INT >= 33) {
            sAppCtx.registerReceiver(receiver, filter, PERM_CONTROL, null, Context.RECEIVER_EXPORTED);
        } else {
            sAppCtx.registerReceiver(receiver, filter, PERM_CONTROL, null);
        }
        Log.i(TAG, "HyperTweaks Search initialized in com.android.quicksearchbox");
    }

    /**
     * 下拉零词推荐与广告拦截：
     * - 接管后台线程的 F0.E0.j() / k() / l()，彻底免疫云端 F0.m0 覆盖与 E0.u() 截断，并补全 F0.d0 点击/图标字段；
     * - 保留 recentapp.c.g()/h()/l()、F0.E0.a()/c()、f3.d0.P() 拦截广告、小游戏与通知强置顶。
     */
    private void hookRecentAppAndAds(final ClassLoader cl) {
        // 1. 后台线程主入口：F0.E0.j() / k() / l() 实时输出 Top-10 ATX 多维推荐
        XC_MethodHook replaceRecentListHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (sAppCtx == null) {
                        try {
                            Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "c");
                            if (ctx != null) initInQsbProcess(ctx);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (sAppCtx == null || !getPrefs().getBoolean(KEY_ENABLE_REC, true)) {
                        return;
                    }
                    // F0.E0.j/k/l 运行在后台线程 HandlerC0064n，可直接刷新过期的快照而不阻塞 UI
                    refreshRecommendationsOnWorker(false);
                    @SuppressWarnings("unchecked")
                    List<Object> origList = param.getResult() instanceof List
                            ? (List<Object>) param.getResult() : null;
                    ArrayList<Object> smartList = buildSmartRecentAppObjects(cl, origList, MAX_ZKW_ITEMS);
                    if (smartList != null && !smartList.isEmpty()) {
                        param.setResult(smartList);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "F0.E0 recentapp hook error: " + t.getMessage());
                }
            }
        };
        for (String m : new String[]{"j", "k", "l"}) {
            try {
                XposedHelpers.findAndHookMethod("F0.E0", cl, m, replaceRecentListHook);
                Log.i(TAG, "hooked F0.E0." + m + "()");
            } catch (Throwable t) {
                Log.w(TAG, "hook F0.E0." + m + "() failed: " + t.getMessage());
            }
        }

        // 2. 保留 recentapp.c.g() 兜底，避免其他调用路径拿到云端脏数据
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.quicksearchbox.recentapp.c",
                    cl,
                    "g",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (sAppCtx == null) {
                                try {
                                    Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "a");
                                    if (ctx != null) initInQsbProcess(ctx);
                                } catch (Throwable ignored) {
                                }
                            }
                            if (sAppCtx == null || !getPrefs().getBoolean(KEY_ENABLE_REC, true)) {
                                return;
                            }
                            ArrayList<Object> smartList = buildSmartRecentAppObjects(cl, null, MAX_ZKW_ITEMS);
                            if (smartList != null && !smartList.isEmpty()) {
                                param.setResult(smartList);
                            }
                        }
                    });
            Log.i(TAG, "hooked recentapp.c.g()");
        } catch (Throwable t) {
            Log.w(TAG, "hook recentapp.c.g() failed: " + t.getMessage());
        }

        // 3. 关闭下载广告与小游戏推荐标志 recentapp.c.h() / recentapp.c.l()
        for (final String method : new String[]{"h", "l"}) {
            try {
                XposedHelpers.findAndHookMethod(
                        "com.android.quicksearchbox.recentapp.c",
                        cl,
                        method,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                if (sAppCtx != null && getPrefs().getBoolean(KEY_BLOCK_ADS, true)) {
                                    param.setResult(Boolean.FALSE);
                                }
                            }
                        });
            } catch (Throwable t) {
                Log.w(TAG, "hook recentapp.c." + method + " failed: " + t.getMessage());
            }
        }

        // 4. 拦截 F0.E0.a(LinkedList) 和 F0.E0.c(ArrayList, ArrayList) 广告插槽
        try {
            XposedHelpers.findAndHookMethod("F0.E0", cl, "a", java.util.LinkedList.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (sAppCtx != null && getPrefs().getBoolean(KEY_BLOCK_ADS, true)) {
                                param.setResult(null);
                            }
                        }
                    });
            XposedHelpers.findAndHookMethod("F0.E0", cl, "c", ArrayList.class, ArrayList.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (sAppCtx != null && getPrefs().getBoolean(KEY_BLOCK_ADS, true)) {
                                param.setResult(null);
                            }
                        }
                    });
            Log.i(TAG, "hooked F0.E0.a()/c()");
        } catch (Throwable t) {
            Log.w(TAG, "hook F0.E0.a()/c() failed: " + t.getMessage());
        }

        // 5. 拦截未读通知强行置顶 f3.d0.P()
        try {
            XposedHelpers.findAndHookMethod("f3.d0", cl, "P", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (sAppCtx != null && getPrefs().getBoolean(KEY_BLOCK_NOTIFY_PIN, true)) {
                        param.setResult(Boolean.FALSE);
                    }
                }
            });
            Log.i(TAG, "hooked f3.d0.P() notify pin");
        } catch (Throwable t) {
            Log.w(TAG, "hook f3.d0.P() failed: " + t.getMessage());
        }
    }

    /**
     * 直接修改小米全局搜索本地应用召回逻辑：
     * Hook ApplicationsProvider.query()，在原 SQL 结果之外通过 MergeCursor 补齐
     * 纯包名、中文拼音首字母（多音字）、简全混拼与 1 步错字容错命中的本地应用。
     */
    private void hookAppRecall(final ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.quicksearchbox.applications.ApplicationsProvider",
                    cl,
                    "query",
                    Uri.class,
                    String[].class,
                    String.class,
                    String[].class,
                    String.class,
                    CancellationSignal.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Context providerCtx = ((android.content.ContentProvider) param.thisObject).getContext();
                                Context ctx = providerCtx != null ? providerCtx.getApplicationContext() : sAppCtx;
                                SubprocessConfig subCfg = getSubprocessConfig(ctx);
                                if (!subCfg.rankEnabled) return;
                                Uri uri = (Uri) param.args[0];
                                if (uri == null) return;
                                UriMatcher matcher = (UriMatcher) XposedHelpers.getStaticObjectField(
                                        param.thisObject.getClass(), "e");
                                if (matcher == null || matcher.match(uri) != 0) {
                                    return;
                                }
                                if (uri.getPathSegments().size() <= 1) return;
                                String rawQuery = uri.getLastPathSegment();
                                if (TextUtils.isEmpty(rawQuery) || rawQuery.trim().isEmpty()) {
                                    return;
                                }
                                rawQuery = rawQuery.trim();

                                SQLiteOpenHelper dbHelper = (SQLiteOpenHelper) XposedHelpers.getObjectField(
                                        param.thisObject, "a");
                                if (dbHelper == null) return;

                                List<AppIndexRow> allRows = getCachedAppIndex(dbHelper);
                                if (allRows.isEmpty()) return;

                                Cursor origCursor = param.getResult() instanceof Cursor
                                        ? (Cursor) param.getResult() : null;
                                String[] projection = (String[]) param.args[1];
                                Set<String> existingShortcutIds = new HashSet<>();
                                String[] columns = null;
                                if (origCursor != null) {
                                    columns = origCursor.getColumnNames();
                                    int scIdx = origCursor.getColumnIndex("suggest_shortcut_id");
                                    if (scIdx >= 0 && origCursor.moveToFirst()) {
                                        do {
                                            String sc = origCursor.getString(scIdx);
                                            if (!TextUtils.isEmpty(sc)) existingShortcutIds.add(sc);
                                        } while (origCursor.moveToNext());
                                        origCursor.moveToPosition(-1);
                                    }
                                }
                                if (columns == null || columns.length == 0) {
                                    columns = (projection != null && projection.length > 0)
                                            ? projection : DEFAULT_SUGGEST_COLUMNS;
                                }

                                Map<String, SmartScoreEngine.RecScore> recByPkg = getRecByPkgSnapshot();
                                Map<String, SmartScoreEngine.QueryClickSignal> clickMap =
                                        sCollector != null ? sCollector.buildQueryClickMap(rawQuery) : Collections.emptyMap();

                                List<AppIndexRow> extraRows = new ArrayList<>();
                                final Map<AppIndexRow, Double> extraScores = new HashMap<>();
                                for (AppIndexRow row : allRows) {
                                    if (existingShortcutIds.contains(row.shortcutId)) continue;
                                    SmartScoreEngine.RecScore rs = recByPkg.get(row.pkg);
                                    double recNorm = rs != null ? rs.total : 0.0;
                                    double freqNorm = rs != null ? rs.freqNorm : 0.0;
                                    SmartScoreEngine.QueryClickSignal qcs = clickMap.get(row.pkg);
                                    SmartScoreEngine.RankResult rr = SmartScoreEngine.computeSearchRank(
                                            rawQuery, row.candidate, recNorm, freqNorm, qcs);
                                    if (rr.tier >= 1) {
                                        extraRows.add(row);
                                        extraScores.put(row, rr.finalScore);
                                    }
                                }
                                if (extraRows.isEmpty()) {
                                    return;
                                }

                                Collections.sort(extraRows, (a, b) -> Double.compare(
                                        extraScores.get(b), extraScores.get(a)));
                                int limit = Math.min(MAX_EXTRA_RECALLS, extraRows.size());
                                MatrixCursor extraCursor = new MatrixCursor(columns, limit);
                                for (int i = 0; i < limit; i++) {
                                    extraCursor.addRow(buildCursorRow(columns, extraRows.get(i), -(10000 + i)));
                                }
                                sExtraRecallCount.addAndGet(limit);
                                Log.i(TAG, "[RECALL] injected " + limit + " apps for qLen=" + rawQuery.length());
                                if (origCursor != null) {
                                    param.setResult(new MergeCursor(new Cursor[]{origCursor, extraCursor}));
                                } else {
                                    param.setResult(extraCursor);
                                }
                            } catch (Throwable t) {
                                Log.w(TAG, "ApplicationsProvider.query recall hook error: " + t.getMessage());
                            }
                        }
                    });
            Log.i(TAG, "hooked ApplicationsProvider.query() local app recall");
        } catch (Throwable t) {
            Log.e(TAG, "hook ApplicationsProvider.query() failed", t);
            XposedBridge.log(t);
        }
    }

    private static List<AppIndexRow> getCachedAppIndex(SQLiteOpenHelper dbHelper) {
        long now = System.currentTimeMillis();
        List<AppIndexRow> cached = sAppIndexCache;
        if (!cached.isEmpty() && (now - sAppIndexAt) < APP_INDEX_TTL_MS) {
            return cached;
        }
        synchronized (APP_INDEX_LOCK) {
            now = System.currentTimeMillis();
            if (!sAppIndexCache.isEmpty() && (now - sAppIndexAt) < APP_INDEX_TTL_MS) {
                return sAppIndexCache;
            }
            List<AppIndexRow> rows = new ArrayList<>();
            try {
                SQLiteDatabase db = dbHelper.getReadableDatabase();
                try (Cursor c = db.rawQuery(
                        "SELECT title, alias, description, pinyin, split_pinyin, alias_pinyin, "
                                + "alias_split_pinyin, for_short, package, class, alias_for_short, "
                                + "tags, keywords, icon, userAppScore, last_resume_time, functions "
                                + "FROM applications", null)) {
                    while (c.moveToNext()) {
                        String pkg = c.getString(8);
                        String cls = c.getString(9);
                        if (TextUtils.isEmpty(pkg) || TextUtils.isEmpty(cls)) continue;
                        rows.add(new AppIndexRow(
                                c.getString(0), c.getString(1), c.getString(2),
                                c.getString(3), c.getString(4), c.getString(5),
                                c.getString(6), c.getString(7), pkg, cls,
                                c.getString(10), c.getString(11), c.getString(12),
                                c.getString(13), c.isNull(14) ? 0.0 : c.getDouble(14),
                                c.isNull(15) ? 0L : c.getLong(15), c.getString(16)));
                    }
                }
                if (!rows.isEmpty()) {
                    sAppIndexCache = Collections.unmodifiableList(rows);
                    sAppIndexAt = System.currentTimeMillis();
                }
            } catch (Throwable t) {
                Log.w(TAG, "load applications index failed: " + t.getMessage());
            }
            return sAppIndexCache;
        }
    }

    private static SubprocessConfig getSubprocessConfig(Context ctx) {
        long now = System.currentTimeMillis();
        SubprocessConfig cached = sSubprocCfg;
        if (cached != null && (now - cached.fetchedAtMs) < SUBPROC_CFG_TTL_MS) {
            return cached;
        }
        boolean rankEnabled = true;
        boolean fromProvider = false;
        if (ctx != null) {
            try {
                Bundle res = ctx.getContentResolver().call(
                        UsageStatsProvider.CONTENT_URI, UsageStatsProvider.METHOD_GET_CONFIG, null, null);
                if (res != null && res.getBoolean(UsageStatsProvider.EXTRA_OK, false)) {
                    rankEnabled = res.getBoolean(KEY_ENABLE_RANK, true);
                    fromProvider = true;
                }
            } catch (Throwable ignored) {
            }
            if (!fromProvider) {
                try {
                    SharedPreferences sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
                    rankEnabled = sp.getBoolean(KEY_ENABLE_RANK, true);
                } catch (Throwable ignored) {
                }
            }
        }
        SubprocessConfig fresh = new SubprocessConfig(rankEnabled, now);
        sSubprocCfg = fresh;
        return fresh;
    }

    /**
     * 放行由 ApplicationsProvider 补召回注入的本地应用行（_id <= -10000），
     * 避免 a1.f.Q0 在 f4545n==60 分支误杀纯包名、拼音首字母简写、简全混拼与容错结果。
     */
    private void hookClientFilter(final ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod("a1.f", cl, "Q0", int.class, String.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        if (!Boolean.FALSE.equals(param.getResult())) return;
                        if (sAppCtx == null || !getPrefs().getBoolean(KEY_ENABLE_RANK, true)) return;
                        Object cursorObj = XposedHelpers.getObjectField(param.thisObject, "b");
                        if (!(cursorObj instanceof Cursor)) return;
                        Cursor c = (Cursor) cursorObj;
                        int idCol = c.getColumnIndex("_id");
                        if (idCol >= 0 && c.getInt(idCol) <= -10000) {
                            Object titleObj = XposedHelpers.callMethod(param.thisObject, "j0");
                            if (titleObj instanceof CharSequence && !TextUtils.isEmpty((CharSequence) titleObj)) {
                                param.setResult(Boolean.TRUE);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            Log.i(TAG, "hooked a1.f.Q0() recall filter guard");
        } catch (Throwable t) {
            Log.w(TAG, "hook a1.f.Q0() failed: " + t.getMessage());
        }
    }

    private static Object[] buildCursorRow(String[] columns, AppIndexRow r, int rowId) {
        Object[] vals = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            String col = columns[i];
            if ("_id".equals(col)) vals[i] = rowId;
            else if ("suggest_text_1".equals(col)) vals[i] = r.title;
            else if ("suggest_intent_data".equals(col))
                vals[i] = "content://com.android.quicksearchbox.applications/applications/" + r.pkg + "/" + r.cls;
            else if ("suggest_icon_1".equals(col)) vals[i] = r.icon;
            else if ("suggest_icon_2".equals(col)) vals[i] = null;
            else if ("suggest_shortcut_id".equals(col)) vals[i] = r.shortcutId;
            else if ("suggest_text_pinyin".equals(col)) vals[i] = r.pinyin;
            else if ("suggest_text_split_pinyin".equals(col)) vals[i] = r.splitPinyin;
            else if ("suggest_text_for_short".equals(col)) vals[i] = r.forShort;
            else if ("suggest_text_alias".equals(col)) vals[i] = r.alias;
            else if ("suggest_text_alias_pinyin".equals(col)) vals[i] = r.aliasPinyin;
            else if ("suggest_text_alias_split_pinyin".equals(col)) vals[i] = r.aliasSplitPinyin;
            else if ("suggest_text_alias_for_short".equals(col)) vals[i] = r.aliasForShort;
            else if ("suggest_text_keywords".equals(col)) vals[i] = r.keywords;
            else if ("suggest_text_description".equals(col)) vals[i] = r.description;
            else if ("suggest_text_tags".equals(col)) vals[i] = r.tags;
            else if ("suggest_text_global_hot".equals(col)) vals[i] = 0.0;
            else if ("suggest_text_user_hot".equals(col)) vals[i] = r.userHot;
            else if ("suggest_miui_extras_1".equals(col)) vals[i] = r.functions;
            else if ("suggest_last_access_hint".equals(col)) vals[i] = r.lastResumeTime;
            else vals[i] = null;
        }
        return vals;
    }

    /**
     * 端侧点击学习 Hook：
     * - H2.b.onClick(View)（case 1）：捕获搜索结果页本地应用点击 (query -> pkg)，驱动 Spotlight Top Hit 晋升；
     * - V2.F0.m(Context, String, String)：捕获下拉推荐栏点击（from_recommend），立即刷新序列与频次。
     */
    private void hookClickLearning(final ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod("H2.b", cl, "onClick", View.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        int mode = XposedHelpers.getIntField(param.thisObject, "a");
                        if (mode != 1) return;
                        Object sugItem = XposedHelpers.getObjectField(param.thisObject, "c");
                        if (sugItem == null) return;
                        final String pkg = safeGetString(sugItem, "i");
                        String q = safeGetString(sugItem, "c");
                        if (TextUtils.isEmpty(q)) {
                            try {
                                Class<?> dCls = XposedHelpers.findClass("v2.d", cl);
                                Object res = XposedHelpers.callStaticMethod(dCls, "l");
                                if (res instanceof String) q = (String) res;
                            } catch (Throwable ignored) {
                            }
                        }
                        final String query = q;
                        if (!TextUtils.isEmpty(pkg) && sWorker != null && sCollector != null) {
                            sWorker.post(() -> {
                                sCollector.recordQueryClick(query, pkg);
                                refreshRecommendationsOnWorker(true);
                            });
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            Log.i(TAG, "hooked H2.b.onClick() query click learning");
        } catch (Throwable t) {
            Log.w(TAG, "hook H2.b.onClick() failed: " + t.getMessage());
        }

        try {
            XposedHelpers.findAndHookMethod("V2.F0", cl, "m",
                    Context.class, String.class, String.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                final String pkg = (String) param.args[1];
                                String src = (String) param.args[2];
                                if ("from_recommend".equals(src) && !TextUtils.isEmpty(pkg)
                                        && sWorker != null && sCollector != null) {
                                    sWorker.post(() -> {
                                        sCollector.recordDirectLaunch(pkg);
                                        refreshRecommendationsOnWorker(true);
                                    });
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            Log.i(TAG, "hooked V2.F0.m() recommend click learning");
        } catch (Throwable t) {
            Log.w(TAG, "hook V2.F0.m() failed: " + t.getMessage());
        }
    }

    private void hookSearchRanking(final ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "n2.i",
                    cl,
                    "N",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (sAppCtx == null || !getPrefs().getBoolean(KEY_ENABLE_RANK, true)) {
                                return;
                            }
                            Object group = param.thisObject;
                            if (group == null) return;
                            boolean isLocalApp = false;
                            try {
                                Object res = XposedHelpers.callMethod(group, "y");
                                isLocalApp = Boolean.TRUE.equals(res);
                            } catch (Throwable ignored) {
                            }
                            if (!isLocalApp) return;
                            @SuppressWarnings("unchecked")
                            List<Object> items = (List<Object>) XposedHelpers.getObjectField(group, "s");
                            if (items == null || items.size() <= 1) return;
                            String query = safeGetString(group, "h");
                            if (TextUtils.isEmpty(query)) {
                                query = safeGetString(items.get(0), "c");
                            }
                            if (TextUtils.isEmpty(query)) return;
                            rerankLocalAppSuggestions(query, items);
                        }
                    });
            Log.i(TAG, "hooked n2.i.N() local app ranking");
        } catch (Throwable t) {
            Log.e(TAG, "hook n2.i.N() failed", t);
            XposedBridge.log(t);
        }
    }

    private static void rerankLocalAppSuggestions(String query, List<Object> items) {
        try {
            Map<String, SmartScoreEngine.RecScore> recByPkg = getRecByPkgSnapshot();
            Map<String, SmartScoreEngine.QueryClickSignal> clickMap =
                    sCollector != null ? sCollector.buildQueryClickMap(query) : Collections.emptyMap();
            final Map<Object, Double> newScores = new HashMap<>(items.size());
            final Map<Object, SmartScoreEngine.RankResult> ranks = new HashMap<>(items.size());
            int writeFailures = 0;

            for (Object item : items) {
                if (item == null) continue;
                String pkg = safeGetString(item, "i");
                String title = safeGetString(item, "e");
                List<String> aliases = safeGetStringList(item, "s");
                String pinyin = safeGetString(item, "t");
                String splitPinyin = safeGetString(item, "u");
                String forShort = safeGetString(item, "v");
                List<String> aliasPinyin = safeGetStringList(item, "w");
                List<String> aliasForShort = safeGetStringList(item, "y");
                double localHotRaw = Math.max(0.0, safeGetDouble(item, "H") / 4.0);

                double recNorm = 0.0;
                double freqNorm = 0.0;
                if (!TextUtils.isEmpty(pkg)) {
                    SmartScoreEngine.RecScore rs = recByPkg.get(pkg);
                    if (rs != null) {
                        recNorm = rs.total;
                        freqNorm = rs.freqNorm;
                    }
                }
                SmartScoreEngine.QueryClickSignal qcs = !TextUtils.isEmpty(pkg) ? clickMap.get(pkg) : null;

                SmartScoreEngine.AppCandidate cand = new SmartScoreEngine.AppCandidate(
                        pkg, title, aliases, pinyin, splitPinyin, forShort,
                        aliasPinyin, aliasForShort, 0.0, localHotRaw);
                SmartScoreEngine.RankResult rr = SmartScoreEngine.computeSearchRank(
                        query, cand, recNorm, freqNorm, qcs);

                if (!safeSetDouble(item, "W", rr.finalScore)) writeFailures++;
                if (!safeSetDouble(item, "J", rr.finalScore)) writeFailures++;
                newScores.put(item, rr.finalScore);
                ranks.put(item, rr);
            }

            try {
                Collections.sort(items, (a, b) -> {
                    double sa = newScores.containsKey(a) ? newScores.get(a) : 0.0;
                    double sb = newScores.containsKey(b) ? newScores.get(b) : 0.0;
                    return Double.compare(sb, sa);
                });
            } catch (UnsupportedOperationException uoe) {
                Log.w(TAG, "rerankLocalAppSuggestions: host list is unmodifiable");
                return;
            }

            if (writeFailures > 0) {
                Log.w(TAG, "rerankLocalAppSuggestions: score field write failures=" + writeFailures);
            }

            Calendar nowCal = Calendar.getInstance();
            String tsStr = String.format(Locale.US, "%02d:%02d:%02d",
                    nowCal.get(Calendar.HOUR_OF_DAY),
                    nowCal.get(Calendar.MINUTE),
                    nowCal.get(Calendar.SECOND));
            StringBuilder sb = new StringBuilder();
            StringBuilder detailSb = new StringBuilder();
            sb.append(tsStr).append(" q=\"").append(query).append("\" -> ");
            detailSb.append(tsStr).append(" q=\"").append(query).append("\" (候选 ")
                    .append(items.size()).append(")\n");
            int limit = Math.min(5, items.size());
            for (int i = 0; i < limit; i++) {
                Object it = items.get(i);
                SmartScoreEngine.RankResult rr = ranks.get(it);
                String t = safeGetString(it, "e");
                if (i > 0) sb.append(" | ");
                sb.append('#').append(i + 1).append(' ').append(t);
                if (rr != null) {
                    sb.append('[').append(rr.tierLabel).append(' ')
                            .append(String.format(Locale.US, "%.0f", rr.finalScore)).append(']');
                    detailSb.append(String.format(Locale.US,
                            "  #%d %-8s 总%.0f = 宏%.0f + 词%.0f + 个%.0f + 点%.0f [%s, 维%d]\n",
                            i + 1, truncate(t, 8), rr.finalScore, rr.baseTierScore,
                            rr.matchBonus, rr.personalPart, rr.queryAffinity,
                            rr.hitTagsSummary, rr.matchedDims));
                }
            }
            String trace = sb.toString();
            String detailTrace = detailSb.toString().trim();
            synchronized (sRecentSearchTraces) {
                if (sRecentSearchTraces.size() >= 12) sRecentSearchTraces.removeFirst();
                sRecentSearchTraces.addLast(trace);
            }
            synchronized (sRecentDetailedTraces) {
                if (sRecentDetailedTraces.size() >= 12) sRecentDetailedTraces.removeFirst();
                sRecentDetailedTraces.addLast(detailTrace);
            }
            Log.i(TAG, "[RANK] reranked " + items.size() + " local app items");
        } catch (Throwable t) {
            Log.e(TAG, "rerankLocalAppSuggestions error", t);
        }
    }

    /**
     * 构建下拉零词推荐 F0.d0 列表：
     * 优先复用原列表已有对象；新建对象填齐 g/e/b/h/d/I/J 及防广告标志，保证图标与点击快路径零异常。
     */
    private static ArrayList<Object> buildSmartRecentAppObjects(ClassLoader cl, List<Object> existing, int maxItems) {
        try {
            RecSnapshot snap = getSnapshotAndMaybeRefresh();
            if (snap.readyApps.isEmpty()) return null;

            Map<String, Object> reusable = new HashMap<>();
            if (existing != null) {
                for (Object obj : existing) {
                    if (obj == null) continue;
                    String p = safeGetString(obj, "g");
                    if (!TextUtils.isEmpty(p) && !reusable.containsKey(p)) {
                        // 仅复用原生本地应用对象，绝不复用推广位/广告对象
                        if (safeGetObject(obj, "n") == null) {
                            reusable.put(p, obj);
                        }
                    }
                }
            }

            Class<?> recentAppCls = XposedHelpers.findClass("F0.d0", cl);
            int cap = Math.min(maxItems, snap.readyApps.size());
            ArrayList<Object> out = new ArrayList<>(cap);

            for (int i = 0; i < cap; i++) {
                AppMeta meta = snap.readyApps.get(i);
                Object reused = reusable.get(meta.pkg);
                if (reused != null) {
                    out.add(reused);
                    continue;
                }
                Object item = recentAppCls.getDeclaredConstructor().newInstance();
                boolean okPkg = safeSetObject(item, "g", meta.pkg);
                boolean okComp = safeSetObject(item, "b", meta.componentFlatten);
                boolean okLabel = safeSetObject(item, "e", meta.label);
                boolean okUri = safeSetObject(item, "h", meta.intentUri);
                boolean okData = safeSetObject(item, "d", meta.appDataUri);
                boolean okSrc = safeSetObject(item, "J", "LOCAL");
                boolean okFlag = safeSetBoolean(item, "I", true);
                safeSetBoolean(item, "r", false);
                safeSetBoolean(item, "x", false);
                safeSetBoolean(item, "y", false);
                safeSetBoolean(item, "R", false);
                safeSetBoolean(item, "T", false);
                safeSetObject(item, "D", null);
                safeSetObject(item, "n", null);
                safeSetObject(item, "P", null);
                if (!okPkg || !okComp || !okLabel || !okUri || !okData || !okSrc || !okFlag) {
                    Log.w(TAG, "[REC] F0.d0 field schema mismatch, falling back to stock");
                    return null;
                }
                out.add(item);
            }
            Log.i(TAG, "[REC] generated " + out.size() + " ZKW smart apps (locType="
                    + describeLocationType(snap.locKey)
                    + " ctx=" + ContextCollector.describeContextFlags(snap.ctxFlags) + ")");
            return out;
        } catch (Throwable t) {
            Log.e(TAG, "buildSmartRecentAppObjects failed", t);
            return null;
        }
    }

    private static RecSnapshot getSnapshotAndMaybeRefresh() {
        RecSnapshot snap = sSnapshot;
        long now = System.currentTimeMillis();
        if ((now - snap.computedAtMs) >= SNAPSHOT_TTL_MS) {
            scheduleAsyncRefresh();
        }
        return snap;
    }

    private static void scheduleAsyncRefresh() {
        Handler worker = sWorker;
        if (worker == null) return;
        if (!sRefreshScheduled.compareAndSet(false, true)) return;
        worker.post(() -> {
            try {
                refreshRecommendationsOnWorker(false);
            } finally {
                sRefreshScheduled.set(false);
            }
        });
    }

    private static synchronized void refreshRecommendationsOnWorker(boolean force) {
        long now = System.currentTimeMillis();
        RecSnapshot cur = sSnapshot;
        if (!force && cur.computedAtMs > 0L && (now - cur.computedAtMs) < SNAPSHOT_TTL_MS) {
            return;
        }
        ContextCollector collector = sCollector;
        Context appCtx = sAppCtx;
        if (collector == null || appCtx == null) {
            sSnapshot = RecSnapshot.EMPTY;
            return;
        }
        collector.syncIfNeeded(force);
        List<SmartScoreEngine.LaunchEvent> events = collector.loadRecentEvents();
        String curLoc = collector.getCurrentLocationKey();
        int curCtxFlags = collector.getCurrentContextFlags();
        if (events.isEmpty()) {
            sSnapshot = new RecSnapshot(
                    Collections.<SmartScoreEngine.RecScore>emptyList(),
                    Collections.<String, SmartScoreEngine.RecScore>emptyMap(),
                    Collections.<AppMeta>emptyList(),
                    now,
                    curLoc,
                    curCtxFlags,
                    "");
            return;
        }

        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(now);
        int hour = cal.get(Calendar.HOUR_OF_DAY);
        int dow = cal.get(Calendar.DAY_OF_WEEK);
        boolean isWeekday = (dow != Calendar.SATURDAY && dow != Calendar.SUNDAY);

        Set<String> excluded = new HashSet<>(SYSTEM_EXCLUDED_PKGS);
        excluded.addAll(getUserBlacklist());
        String lastAppPkg = ContextCollector.findLastAppPkg(events, excluded);

        SharedPreferences p = getPrefs();
        SmartScoreEngine.Weights w = new SmartScoreEngine.Weights(
                p.getInt(KEY_W_RECENCY, 25) / 100.0,
                p.getInt(KEY_W_FREQ, 35) / 100.0,
                p.getInt(KEY_W_SLOT, 20) / 100.0,
                p.getInt(KEY_W_LOC, 20) / 100.0
        );

        List<SmartScoreEngine.RecScore> computed = SmartScoreEngine.computeRecommendations(
                events, now, hour, isWeekday, curLoc, lastAppPkg, curCtxFlags, excluded, w);

        Map<String, SmartScoreEngine.RecScore> recByPkg = new HashMap<>(computed.size());
        for (SmartScoreEngine.RecScore rs : computed) {
            recByPkg.put(rs.pkg, rs);
        }

        PackageManager pm = appCtx.getPackageManager();
        List<AppMeta> readyApps = new ArrayList<>(32);
        for (SmartScoreEngine.RecScore rs : computed) {
            if (readyApps.size() >= 32) break;
            try {
                Intent launch = pm.getLaunchIntentForPackage(rs.pkg);
                if (launch == null || launch.getComponent() == null) continue;
                String clsName = launch.getComponent().getClassName();
                String flatten = launch.getComponent().flattenToString();
                String intentUri = launch.toUri(0);
                String label = resolveAppLabel(pm, rs.pkg);
                readyApps.add(new AppMeta(rs.pkg, clsName, flatten, intentUri, label));
            } catch (Throwable ignored) {
            }
        }

        sSnapshot = new RecSnapshot(
                Collections.unmodifiableList(computed),
                Collections.unmodifiableMap(recByPkg),
                Collections.unmodifiableList(readyApps),
                now,
                curLoc,
                curCtxFlags,
                lastAppPkg);
    }

    private static Map<String, SmartScoreEngine.RecScore> getRecByPkgSnapshot() {
        return getSnapshotAndMaybeRefresh().recByPkg;
    }

    private static SharedPreferences getPrefs() {
        return sAppCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    private static Set<String> getUserBlacklist() {
        String raw = getPrefs().getString(KEY_BLACKLIST, "");
        Set<String> out = new HashSet<>();
        if (!TextUtils.isEmpty(raw)) {
            for (String s : raw.split("[,\\s\\n]+")) {
                String t = s.trim();
                if (!t.isEmpty()) out.add(t);
            }
        }
        return out;
    }

    private static boolean pullAuthoritativeConfig() {
        Context ctx = sAppCtx;
        if (ctx == null) return false;
        try {
            Bundle res = ctx.getContentResolver().call(
                    UsageStatsProvider.CONTENT_URI, UsageStatsProvider.METHOD_GET_CONFIG, null, null);
            if (res == null || !res.getBoolean(UsageStatsProvider.EXTRA_OK, false)) {
                return false;
            }
            SharedPreferences.Editor ed = getPrefs().edit();
            ed.putBoolean(KEY_ENABLE_REC, res.getBoolean(KEY_ENABLE_REC, true));
            ed.putBoolean(KEY_BLOCK_ADS, res.getBoolean(KEY_BLOCK_ADS, true));
            ed.putBoolean(KEY_ENABLE_RANK, res.getBoolean(KEY_ENABLE_RANK, true));
            ed.putBoolean(KEY_BLOCK_NOTIFY_PIN, res.getBoolean(KEY_BLOCK_NOTIFY_PIN, true));
            ed.putBoolean(KEY_ENABLE_GOOGLE_ENGINE, res.getBoolean(KEY_ENABLE_GOOGLE_ENGINE, true));
            ed.putBoolean(KEY_ENABLE_GOOGLE_BROWSER, res.getBoolean(KEY_ENABLE_GOOGLE_BROWSER, true));
            ed.putBoolean(KEY_BLOCK_H5_SUGGEST, res.getBoolean(KEY_BLOCK_H5_SUGGEST, true));
            ed.putInt(KEY_W_RECENCY, clampWeight(res.getInt(KEY_W_RECENCY, 25)));
            ed.putInt(KEY_W_FREQ, clampWeight(res.getInt(KEY_W_FREQ, 35)));
            ed.putInt(KEY_W_SLOT, clampWeight(res.getInt(KEY_W_SLOT, 20)));
            ed.putInt(KEY_W_LOC, clampWeight(res.getInt(KEY_W_LOC, 20)));
            ed.putString(KEY_BLACKLIST, res.getString(KEY_BLACKLIST, ""));
            boolean ok = ed.commit();
            sSubprocCfg = null;
            Log.i(TAG, "config pulled from provider: ok=" + ok);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "pullAuthoritativeConfig failed: " + t.getMessage());
            return false;
        }
    }

    private static int clampWeight(int v) {
        return Math.max(0, Math.min(100, v));
    }

    private static void replyState(String nonce, boolean saveAck) {
        if (sAppCtx == null) return;
        try {
            SharedPreferences p = getPrefs();
            Calendar cal = Calendar.getInstance();
            int hour = cal.get(Calendar.HOUR_OF_DAY);
            int dow = cal.get(Calendar.DAY_OF_WEEK);
            boolean weekday = (dow != Calendar.SATURDAY && dow != Calendar.SUNDAY);
            RecSnapshot snap = sSnapshot;
            String curLoc = !TextUtils.isEmpty(snap.locKey)
                    ? snap.locKey
                    : (sCollector != null ? sCollector.getCurrentLocationKey() : "");
            String ctxDesc = ContextCollector.describeContextFlags(snap.ctxFlags);

            Map<String, String> labelByPkg = new HashMap<>();
            for (AppMeta m : snap.readyApps) {
                labelByPkg.put(m.pkg, m.label);
            }

            StringBuilder recPreview = new StringBuilder();
            StringBuilder zkwDetail = new StringBuilder();
            int shown = 0;
            for (SmartScoreEngine.RecScore rs : snap.recs) {
                if (shown >= 12) break;
                String label = labelByPkg.get(rs.pkg);
                if (label == null) continue;
                shown++;
                recPreview.append(String.format(Locale.US,
                        "%2d. %-10s %.2f [频%.2f 近%.2f 时%.2f 位%.2f 序%.2f | %d次]\n",
                        shown, truncate(label, 10), rs.total,
                        rs.freqNorm, rs.recencyNorm, rs.slotNorm, rs.locNorm, rs.seqNorm, rs.launchCount));
                zkwDetail.append(String.format(Locale.US,
                        "%2d. %-9s 总%.3f | 频%.2f 近%.2f 时熵%.2f 位%.2f | 序+%.2f 缺+%.2f 锚+%.2f | %d次\n",
                        shown, truncate(label, 9), rs.total,
                        rs.freqNorm, rs.recencyNorm, rs.slotNorm, rs.locNorm,
                        rs.seqNorm * 0.12, rs.doseGap * 0.08, rs.anchorNorm * 0.16, rs.launchCount));
            }
            if (shown == 0) {
                recPreview.append("(暂无本地事件，请确认已为 HyperTweaks 授予使用情况权限)");
                zkwDetail.append("(暂无本地事件)");
            }

            StringBuilder traceBuf = new StringBuilder();
            synchronized (sRecentSearchTraces) {
                for (String t : sRecentSearchTraces) traceBuf.append(t).append('\n');
            }
            StringBuilder detailTraceBuf = new StringBuilder();
            synchronized (sRecentDetailedTraces) {
                for (String t : sRecentDetailedTraces) detailTraceBuf.append(t).append("\n\n");
            }

            String curSlotText = String.format(Locale.US, "%02d:00 (%s)", hour, weekday ? "工作日" : "周末");
            String curLocText = (TextUtils.isEmpty(curLoc) ? "(未识别)" : curLoc) + " · " + ctxDesc;
            String lastAppLabel = "";
            if (!TextUtils.isEmpty(snap.lastAppPkg)) {
                lastAppLabel = labelByPkg.containsKey(snap.lastAppPkg)
                        ? labelByPkg.get(snap.lastAppPkg) + " (" + snap.lastAppPkg + ")"
                        : resolveAppLabel(sAppCtx.getPackageManager(), snap.lastAppPkg);
            }
            SmartScoreEngine.Weights activeWeights = new SmartScoreEngine.Weights(
                    p.getInt(KEY_W_RECENCY, 25) / 100.0,
                    p.getInt(KEY_W_FREQ, 35) / 100.0,
                    p.getInt(KEY_W_SLOT, 20) / 100.0,
                    p.getInt(KEY_W_LOC, 20) / 100.0);
            String algoParams = SmartScoreEngine.formatAlgorithmSummary(
                    activeWeights, lastAppLabel, curLocText, curSlotText);
            String clickReport = sCollector != null
                    ? sCollector.formatClickLearningReport(labelByPkg, 20)
                    : "(点击学习未初始化)";

            Intent resp = new Intent(ACTION_STATE_RESULT);
            resp.setPackage(PKG_SELF);
            if (!TextUtils.isEmpty(nonce)) resp.putExtra(EXTRA_QUERY_NONCE, nonce);
            resp.putExtra(EXTRA_SAVE_ACK, saveAck);
            resp.putExtra(KEY_ENABLE_REC, p.getBoolean(KEY_ENABLE_REC, true));
            resp.putExtra(KEY_BLOCK_ADS, p.getBoolean(KEY_BLOCK_ADS, true));
            resp.putExtra(KEY_ENABLE_RANK, p.getBoolean(KEY_ENABLE_RANK, true));
            resp.putExtra(KEY_BLOCK_NOTIFY_PIN, p.getBoolean(KEY_BLOCK_NOTIFY_PIN, true));
            resp.putExtra(KEY_ENABLE_GOOGLE_ENGINE, p.getBoolean(KEY_ENABLE_GOOGLE_ENGINE, true));
            resp.putExtra(KEY_ENABLE_GOOGLE_BROWSER, p.getBoolean(KEY_ENABLE_GOOGLE_BROWSER, true));
            resp.putExtra(KEY_BLOCK_H5_SUGGEST, p.getBoolean(KEY_BLOCK_H5_SUGGEST, true));
            resp.putExtra("google_blocked_count", GoogleSearchHook.getBlockedSuggestCount());
            resp.putExtra("extra_recall_count", sExtraRecallCount.get());
            resp.putExtra("query_click_count", sCollector != null ? sCollector.getTotalQueryClicks() : 0);
            resp.putExtra(KEY_W_RECENCY, p.getInt(KEY_W_RECENCY, 25));
            resp.putExtra(KEY_W_FREQ, p.getInt(KEY_W_FREQ, 35));
            resp.putExtra(KEY_W_SLOT, p.getInt(KEY_W_SLOT, 20));
            resp.putExtra(KEY_W_LOC, p.getInt(KEY_W_LOC, 20));
            resp.putExtra(KEY_BLACKLIST, p.getString(KEY_BLACKLIST, ""));
            resp.putExtra("usage_ok", sCollector != null && sCollector.isUsageStatsAvailable());
            resp.putExtra("total_events", sCollector != null ? sCollector.getTotalEvents() : 0);
            resp.putExtra("loc_events", sCollector != null ? sCollector.getLocTaggedEvents() : 0);
            resp.putExtra("cur_loc", curLocText);
            resp.putExtra("cur_time_slot", curSlotText);
            resp.putExtra("rec_preview", recPreview.toString().trim());
            resp.putExtra("search_traces", traceBuf.length() > 0 ? traceBuf.toString().trim() : "(暂无搜索排序记录)");
            resp.putExtra("algo_params", algoParams);
            resp.putExtra("algo_zkw_detail", zkwDetail.toString().trim());
            resp.putExtra("algo_click_table", clickReport);
            resp.putExtra("algo_search_detail",
                    detailTraceBuf.length() > 0 ? detailTraceBuf.toString().trim() : "(暂无搜索打分拆解记录)");
            sAppCtx.sendBroadcast(resp);
        } catch (Throwable t) {
            Log.e(TAG, "replyState failed", t);
        }
    }

    private static String describeLocationType(String locKey) {
        if (TextUtils.isEmpty(locKey)) return "none";
        if (locKey.startsWith("wifi:")) return "wifi";
        if (locKey.startsWith("geo:")) return "geo";
        if ("mobile".equals(locKey)) return "mobile";
        return "other";
    }

    private static String resolveAppLabel(PackageManager pm, String pkg) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            if (!TextUtils.isEmpty(cs)) return cs.toString();
        } catch (Throwable ignored) {
        }
        return pkg;
    }

    private static String truncate(String s, int maxChars) {
        if (s == null) return "";
        return s.length() <= maxChars ? s : s.substring(0, maxChars - 1) + "…";
    }

    private static String safeGetString(Object obj, String field) {
        try {
            Object v = XposedHelpers.getObjectField(obj, field);
            return v != null ? String.valueOf(v) : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static Object safeGetObject(Object obj, String field) {
        try {
            return XposedHelpers.getObjectField(obj, field);
        } catch (Throwable ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static List<String> safeGetStringList(Object obj, String field) {
        try {
            Object v = XposedHelpers.getObjectField(obj, field);
            if (v instanceof List) return (List<String>) v;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Field findField(Class<?> cls, String name) throws NoSuchFieldException {
        Class<?> c = cls;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static double safeGetDouble(Object obj, String field) {
        try {
            return findField(obj.getClass(), field).getDouble(obj);
        } catch (Throwable ignored) {
            return 0.0;
        }
    }

    private static boolean safeSetDouble(Object obj, String field, double val) {
        try {
            findField(obj.getClass(), field).setDouble(obj, val);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean safeSetObject(Object obj, String field, Object val) {
        try {
            findField(obj.getClass(), field).set(obj, val);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean safeSetBoolean(Object obj, String field, boolean val) {
        try {
            findField(obj.getClass(), field).setBoolean(obj, val);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
