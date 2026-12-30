package com.ooxxcc.hypertweaks.carwith;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 解除 CarWith (com.miui.carlink) 应用投屏白名单限制。
 *
 * 设计要点：
 * 1. 总开关（master_enabled）统一门控白名单合并、黑名单屏蔽与全屏投屏限制，关闭后恢复原厂行为；
 * 2. 银行/金融类应用由 UI 与 Hook 共享 AppFilterPolicy 过滤，默认或全选模式下均不会误投屏；
 * 3. 合成条目采用不可变 SyntheticSpec 缓存，每次合并动态实例化全新 AppWhiteItem，防止调用方
 *    修改 appMode 导致跨调用串扰；并通过弱引用表精确追踪合成对象；
 * 4. 合成 App ID 由包名稳定哈希 + 线性探测生成，应用增删时不漂移；
 * 5. 配置读取走短 TTL 快照（XSharedPreferences → Provider → 保留上次成功配置 / 安全降级），
 *    避免在类级同步锁内高频发起跨进程 Binder 调用。
 */
public class CarWithHook implements IXposedHookLoadPackage {

    private static final String TAG = "HyperTweaks:CarWith";
    public static final String TARGET_PKG = "com.miui.carlink";

    // CarWith 4.0.x 核心稳定符号（混淆漂移的全屏门与反射诊断入口由 CarLinkDexResolver 动态解析）
    private static final String CLS_MGR = "com.carwith.common.utils.d0";
    private static final String CLS_ITEM = "com.carwith.common.bean.AppWhiteItem";
    private static final String CLS_CLOUD = "com.carwith.common.bean.CloudControlBean";
    private static final String[] FALLBACK_FS_CLASSES = {"o1.i", "o1.j"};
    private static final String[] FALLBACK_REFLECTOR_CLASSES = {
            "com.carwith.common.utils.f2", "com.carwith.common.utils.a2"
    };

    private static final long CONFIG_TTL_MS = 5_000L;
    private static final long SYNTHETIC_TTL_MS = 15_000L;
    private static final long SNAPSHOT_MIN_INTERVAL_MS = 30_000L;

    private static final String CONFIG_PKG = "com.ooxxcc.hypertweaks";
    private static final String CONFIG_FILE = "carwith_config";
    private static final String KEY_MASTER_ENABLED = "master_enabled";
    private static final String KEY_ENABLED_APPS = "enabled_apps";
    private static final String KEY_FILTER_MODE = AppFilterPolicy.KEY_FILTER_MODE;
    private static final String KEY_BLOCKED_APPS = AppFilterPolicy.KEY_BLOCKED_APPS;

    private static final String SNAPSHOT_AUTHORITY = DefaultAllowProvider.AUTHORITY;
    private static final String SNAPSHOT_METHOD = "set_default_allow";
    private static final String METHOD_GET_CONFIG = "get_config";

    private static volatile ClassLoader sClassLoader;
    private static volatile Context sContext;

    // 配置快照（独立于合并锁刷新，失败时优先沿用上次成功配置，冷启动均不可读时安全降级关闭）
    private static final Object CONFIG_LOCK = new Object();
    private static volatile Config sCachedConfig;
    private static volatile long sConfigAt;
    private static volatile String sLastConfigLogSig = "";

    // 不可变合成条目规格缓存（包含空集合，避免“全部取消”残留旧缓存）
    private static final Object SPEC_LOCK = new Object();
    private static volatile List<SyntheticSpec> sSyntheticSpecs = Collections.emptyList();
    private static volatile boolean sSyntheticSpecsReady;
    private static volatile long sSyntheticSpecsAt;
    private static volatile int sSyntheticConfigVersion = -1;
    private static volatile boolean sSyntheticsLogged;

    // 精确追踪本模块创建的合成 AppWhiteItem 实例（弱引用避免内存泄漏）
    private static final Map<Object, Boolean> sCreatedSynthetics =
            Collections.synchronizedMap(new WeakHashMap<Object, Boolean>());

    private static volatile long sLastSnapshotAt;
    private static final ExecutorService sSnapshotExecutor =
            Executors.newSingleThreadExecutor(new SnapshotThreadFactory());

    private static final class SnapshotThreadFactory implements ThreadFactory {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "CarWithAllApps-snapshot");
            t.setDaemon(true);
            return t;
        }
    }

    private static final class SyntheticSpec {
        final String pkg;
        final String label;
        final int appId;

        SyntheticSpec(String pkg, String label, int appId) {
            this.pkg = pkg;
            this.label = label;
            this.appId = appId;
        }
    }

    private static final class Config {
        final boolean masterEnabled;
        final String filterMode;
        /** 白名单模式：null = 全选；空集 = 全清；非空集 = 指定允许包名。 */
        final Set<String> enabledApps;
        /** 黑名单模式：空集 = 全部放行；非空集 = 指定屏蔽包名。 */
        final Set<String> blockedApps;
        final int signatureHash;

        Config(boolean masterEnabled, String filterMode, Set<String> enabledApps, Set<String> blockedApps) {
            this.masterEnabled = masterEnabled;
            this.filterMode = AppFilterPolicy.normalizeFilterMode(filterMode);
            this.enabledApps = enabledApps;
            this.blockedApps = blockedApps == null ? Collections.<String>emptySet() : blockedApps;
            int h = masterEnabled ? 1 : 0;
            h = 31 * h + this.filterMode.hashCode();
            h = 31 * h + (enabledApps == null ? -1 : enabledApps.hashCode());
            h = 31 * h + this.blockedApps.hashCode();
            this.signatureHash = h;
        }
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        sClassLoader = lpparam.classLoader;
        log("hooking process=" + lpparam.processName);

        boolean ctxOk = hookContext(lpparam.classLoader);
        if (XposedHelpers.findClassIfExists(CLS_MGR, lpparam.classLoader) == null) {
            log("target class " + CLS_MGR + " absent in process=" + lpparam.processName + ", skipping whitelist hooks");
            return;
        }
        String hostApk = (lpparam.appInfo != null) ? lpparam.appInfo.sourceDir : null;
        CarLinkDexResolver.Symbols dexSyms = CarLinkDexResolver.resolveFromApk(hostApk);
        log("dex symbols: " + dexSyms);
        int wlCount = hookWhitelistAccessors(lpparam.classLoader);
        int blCount = hookBlacklist(lpparam.classLoader);
        boolean fsOk = hookFullscreenGate(lpparam.classLoader, dexSyms);
        int diagCount = hookDiagnostics(lpparam.classLoader, dexSyms);
        log("hooks installed: ctx=" + ctxOk + " whitelist=" + wlCount + "/4 blacklist=" + blCount
                + "/3 fullscreen=" + fsOk + " diag=" + diagCount + "/2");
    }

    // ---------------------------------------------------------------- hooks

    private static boolean hookContext(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(Application.class.getName(), cl, "attach",
                    Context.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            sContext = (Context) param.args[0];
                        }
                    });
            return true;
        } catch (Throwable t) {
            log("Application.attach hook failed: " + t);
            return false;
        }
    }

    private static int hookWhitelistAccessors(ClassLoader cl) {
        int count = 0;
        XC_MethodHook mergeFull = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable()) {
                    return;
                }
                param.setResult(merge(asList(param.getResult()), true));
            }
        };
        XC_MethodHook mergeWorkMode = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable()) {
                    return;
                }
                // Q(workMode) 仅为单工作模式子集，不覆盖全局原厂快照
                param.setResult(merge(asList(param.getResult()), false));
            }
        };
        if (hookQuietly(cl, mergeFull, CLS_MGR, "P")) count++;
        if (hookQuietly(cl, mergeWorkMode, CLS_MGR, "Q", int.class)) count++;
        if (hookQuietly(cl, mergeFull, CLS_CLOUD, "getAppWhiteList")) count++;
        if (hookQuietly(cl, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                List<Object> arg = asList(param.args[0]);
                if (arg != null) {
                    param.args[0] = merge(arg, true);
                }
            }
        }, CLS_MGR, "v0", List.class)) {
            count++;
        }
        return count;
    }

    private static int hookBlacklist(ClassLoader cl) {
        int count = 0;
        XC_MethodHook emptyIfMasterOn = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.hasThrowable()) {
                    return;
                }
                if (!getConfigSnapshot().masterEnabled) {
                    return;
                }
                param.setResult(new ArrayList<>());
            }
        };
        if (hookQuietly(cl, emptyIfMasterOn, CLS_CLOUD, "getAppBlackList")) count++;
        if (hookQuietly(cl, emptyIfMasterOn, CLS_CLOUD, "getCarModelBlackList")) count++;

        try {
            XposedHelpers.findAndHookMethod(CLS_MGR, cl, "i0", String.class, long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!getConfigSnapshot().masterEnabled) {
                                return;
                            }
                            param.setResult(false);
                        }
                    });
            count++;
        } catch (Throwable t) {
            log("hook d0.i0 failed: " + t);
        }
        return count;
    }

    private static boolean hookFullscreenGate(ClassLoader cl, CarLinkDexResolver.Symbols syms) {
        XC_MethodHook allowFullscreen = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!getConfigSnapshot().masterEnabled) {
                    return;
                }
                param.setResult(true);
            }
        };
        if (syms != null && syms.fullscreenClass != null && syms.fullscreenMethod != null) {
            if (tryHookMethod(cl, syms.fullscreenClass, syms.fullscreenMethod, allowFullscreen, String.class)) {
                log("fullscreen gate hooked: " + syms.fullscreenClass + "." + syms.fullscreenMethod);
                return true;
            }
        }
        for (String cls : FALLBACK_FS_CLASSES) {
            if (tryHookMethod(cl, cls, "a", allowFullscreen, String.class)) {
                log("fullscreen gate hooked (fallback): " + cls + ".a");
                return true;
            }
        }
        log("hook fullscreen gate failed (no matching candidate)");
        return false;
    }

    private static int hookDiagnostics(ClassLoader cl, CarLinkDexResolver.Symbols syms) {
        int count = 0;
        XC_MethodHook bundleHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                log("setAppWindowCastWhiteList <- " + describe((Bundle) param.args[0]));
            }
        };
        XC_MethodHook listHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                log("addThirdCastAppSet <- " + summarize((List<?>) param.args[0]));
            }
        };

        boolean wlHooked = false;
        boolean thirdHooked = false;
        if (syms != null && syms.reflectorClass != null) {
            if (syms.setWhiteListMethod != null
                    && tryHookMethod(cl, syms.reflectorClass, syms.setWhiteListMethod, bundleHook, Bundle.class)) {
                wlHooked = true;
                count++;
            }
            if (syms.addThirdCastMethod != null
                    && tryHookMethod(cl, syms.reflectorClass, syms.addThirdCastMethod, listHook, List.class)) {
                thirdHooked = true;
                count++;
            }
        }
        for (String cls : FALLBACK_REFLECTOR_CLASSES) {
            if (!wlHooked && tryHookMethod(cl, cls, "c0", bundleHook, Bundle.class)) {
                wlHooked = true;
                count++;
            }
            if (!thirdHooked && tryHookMethod(cl, cls, "b", listHook, List.class)) {
                thirdHooked = true;
                count++;
            }
        }
        if (!wlHooked) {
            log("hook setAppWindowCastWhiteList diagnostic failed");
        }
        if (!thirdHooked) {
            log("hook addThirdCastAppSet diagnostic failed");
        }
        return count;
    }

    private static boolean tryHookMethod(
            ClassLoader cl, String clsName, String method, XC_MethodHook hook, Class<?>... params) {
        Class<?> cls = XposedHelpers.findClassIfExists(clsName, cl);
        if (cls == null) {
            return false;
        }
        try {
            XposedHelpers.findAndHookMethod(cls, method, append(params, hook));
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean hookQuietly(ClassLoader cl, XC_MethodHook hook, String cls,
            String method, Class<?>... params) {
        try {
            XposedHelpers.findAndHookMethod(cls, cl, method, append(params, hook));
            return true;
        } catch (Throwable t) {
            log("hook " + cls + "." + method + " failed: " + t);
            return false;
        }
    }

    private static Object[] append(Class<?>[] params, Object callback) {
        Object[] all = new Object[params.length + 1];
        System.arraycopy(params, 0, all, 0, params.length);
        all[params.length] = callback;
        return all;
    }

    // ------------------------------------------------------- whitelist logic

    private static List<Object> merge(List<Object> orig, boolean reportSnapshot) {
        if (reportSnapshot) {
            reportOriginalWhitelist(orig);
        }
        Config config = getConfigSnapshot();
        if (!config.masterEnabled) {
            return copyWithoutSynthetics(orig);
        }
        List<SyntheticSpec> specs = syntheticSpecs(config);
        if (specs.isEmpty()) {
            return copyWithoutSynthetics(orig);
        }

        // 先保留原厂条目，同时剥离可能残留的旧合成对象（防止取消授权后旧对象漏网）
        ArrayList<Object> merged = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (orig != null) {
            for (Object item : orig) {
                if (item == null || isSyntheticItem(item)) {
                    continue;
                }
                merged.add(item);
                String pkg = pkgOf(item);
                if (pkg != null) {
                    seen.add(pkg);
                }
            }
        }

        // 每次合并实例化全新合成 AppWhiteItem，避免调用方 setAppMode() 跨调用串扰
        Class<?> itemCls = XposedHelpers.findClassIfExists(CLS_ITEM, sClassLoader);
        if (itemCls == null) {
            return merged;
        }
        for (SyntheticSpec spec : specs) {
            if (seen.contains(spec.pkg)) {
                continue;
            }
            Object item = instantiateSyntheticItem(itemCls, spec);
            if (item != null) {
                merged.add(item);
                seen.add(spec.pkg);
            }
        }
        return merged;
    }

    private static List<Object> copyWithoutSynthetics(List<Object> orig) {
        ArrayList<Object> copy = new ArrayList<>();
        if (orig == null) {
            return copy;
        }
        for (Object item : orig) {
            if (item != null && !isSyntheticItem(item)) {
                copy.add(item);
            }
        }
        return copy;
    }

    private static Object instantiateSyntheticItem(Class<?> itemCls, SyntheticSpec spec) {
        try {
            Object item = XposedHelpers.newInstance(itemCls);
            XposedHelpers.callMethod(item, "setPackageName", spec.pkg);
            XposedHelpers.callMethod(item, "setAppName", spec.label);
            XposedHelpers.callMethod(item, "setApplicationType", "other");
            XposedHelpers.callMethod(item, "setCastType", 2);
            XposedHelpers.callMethod(item, "setAppMode", 7);
            XposedHelpers.callMethod(item, "setAppCategory", 2);
            XposedHelpers.callMethod(item, "setVersionCode", 0L);
            XposedHelpers.callMethod(item, "setAppId", spec.appId);
            sCreatedSynthetics.put(item, Boolean.TRUE);
            return item;
        } catch (Throwable t) {
            log("instantiateSyntheticItem failed for " + spec.pkg + ": " + t);
            return null;
        }
    }

    // ------------------------------------------------ default-allow snapshot

    /**
     * 同步提取不可变原厂包名列表，再投递至单线程后台发送，避免异步线程读取宿主可变列表。
     */
    private static void reportOriginalWhitelist(List<Object> orig) {
        try {
            if (orig == null || orig.isEmpty()) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - sLastSnapshotAt < SNAPSHOT_MIN_INTERVAL_MS) {
                return;
            }
            final ArrayList<String> pkgs = extractOriginalPackageNames(orig);
            if (pkgs.isEmpty()) {
                return;
            }
            sLastSnapshotAt = now;
            sSnapshotExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        Context ctx = sContext;
                        if (ctx == null) {
                            return;
                        }
                        Bundle bundle = new Bundle();
                        bundle.putStringArrayList("packages", pkgs);
                        ctx.getContentResolver().call(
                                SNAPSHOT_AUTHORITY, SNAPSHOT_METHOD, null, bundle);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static ArrayList<String> extractOriginalPackageNames(List<Object> items) {
        ArrayList<String> pkgs = new ArrayList<>();
        Set<String> dedup = new HashSet<>();
        if (items == null) {
            return pkgs;
        }
        for (Object item : items) {
            try {
                if (item == null || isSyntheticItem(item)) {
                    continue;
                }
                String pkg = pkgOf(item);
                if (AppFilterPolicy.isValidPackageName(pkg) && dedup.add(pkg)) {
                    pkgs.add(pkg);
                }
            } catch (Throwable ignored) {
            }
        }
        return pkgs;
    }

    private static boolean isSyntheticItem(Object item) {
        return item != null && Boolean.TRUE.equals(sCreatedSynthetics.get(item));
    }

    private static List<SyntheticSpec> syntheticSpecs(Config config) {
        Context ctx = sContext;
        if (ctx == null) {
            return sSyntheticSpecs;
        }
        long now = System.currentTimeMillis();
        if (sSyntheticSpecsReady
                && sSyntheticConfigVersion == config.signatureHash
                && now - sSyntheticSpecsAt < SYNTHETIC_TTL_MS) {
            return sSyntheticSpecs;
        }
        synchronized (SPEC_LOCK) {
            now = System.currentTimeMillis();
            if (sSyntheticSpecsReady
                    && sSyntheticConfigVersion == config.signatureHash
                    && now - sSyntheticSpecsAt < SYNTHETIC_TTL_MS) {
                return sSyntheticSpecs;
            }
            List<SyntheticSpec> built = buildSyntheticSpecs(ctx, config);
            // 即便结果为空（例如“全部取消”），也必须发布并刷新时间戳，防止旧缓存残留
            sSyntheticSpecs = built;
            sSyntheticConfigVersion = config.signatureHash;
            sSyntheticSpecsAt = System.currentTimeMillis();
            sSyntheticSpecsReady = true;
            if (!sSyntheticsLogged) {
                sSyntheticsLogged = true;
                log("synthetic whitelist specs built: " + built.size() + " apps");
            }
            return sSyntheticSpecs;
        }
    }

    private static List<SyntheticSpec> buildSyntheticSpecs(Context ctx, Config config) {
        if (!AppFilterPolicy.isBlacklistMode(config.filterMode)
                && config.enabledApps != null && config.enabledApps.isEmpty()) {
            return Collections.emptyList();
        }
        List<SyntheticSpec> specs = new ArrayList<>();
        try {
            PackageManager pm = ctx.getPackageManager();
            // 一次性拉取已安装应用信息建立包名->名称映射，减少高频逐包 Binder IPC
            Map<String, String> labelCache = new HashMap<>();
            try {
                List<ApplicationInfo> installed = pm.getInstalledApplications(0);
                if (installed != null) {
                    for (ApplicationInfo ai : installed) {
                        if (ai != null && ai.packageName != null) {
                            CharSequence lbl = ai.loadLabel(pm);
                            labelCache.put(ai.packageName, lbl != null ? lbl.toString() : ai.packageName);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }

            Set<Integer> usedIds = new HashSet<>();
            for (String pkg : launcherPackages(pm)) {
                try {
                    String label = labelCache.containsKey(pkg) ? labelCache.get(pkg) : appName(pm, pkg);
                    if (!AppFilterPolicy.shouldAllowSyntheticApp(
                            pkg, label, config.filterMode, config.enabledApps, config.blockedApps)) {
                        continue;
                    }
                    int appId = AppFilterPolicy.allocateStableAppId(pkg, usedIds);
                    specs.add(new SyntheticSpec(pkg, label, appId));
                } catch (Throwable perPkgErr) {
                    log("skip synthetic spec for " + pkg + ": " + perPkgErr);
                }
            }
        } catch (Throwable t) {
            log("buildSyntheticSpecs failed: " + t);
            return sSyntheticSpecs;
        }
        return Collections.unmodifiableList(specs);
    }

    // ------------------------------------------------------------- ui config

    private static Config getConfigSnapshot() {
        long now = System.currentTimeMillis();
        Config cached = sCachedConfig;
        if (cached != null && now - sConfigAt < CONFIG_TTL_MS) {
            return cached;
        }
        synchronized (CONFIG_LOCK) {
            now = System.currentTimeMillis();
            cached = sCachedConfig;
            if (cached != null && now - sConfigAt < CONFIG_TTL_MS) {
                return cached;
            }
            Config fresh = readConfig();
            if (fresh != null) {
                sCachedConfig = fresh;
                sConfigAt = System.currentTimeMillis();
                return fresh;
            }
            // 读取通道均不可用时：优先沿用上次成功配置；冷启动首次失败则安全降级为关闭
            sConfigAt = System.currentTimeMillis();
            if (cached != null) {
                return cached;
            }
            return new Config(false, AppFilterPolicy.MODE_WHITELIST,
                    Collections.<String>emptySet(), Collections.<String>emptySet());
        }
    }

    private static Config readConfig() {
        // 通道 1：XSharedPreferences
        try {
            XSharedPreferences prefs = new XSharedPreferences(CONFIG_PKG, CONFIG_FILE);
            prefs.reload();
            if (prefs.getFile().exists()) {
                boolean master = prefs.getBoolean(KEY_MASTER_ENABLED, true);
                String mode = AppFilterPolicy.normalizeFilterMode(
                        prefs.getString(KEY_FILTER_MODE, AppFilterPolicy.MODE_WHITELIST));
                Set<String> rawEnabled = prefs.getStringSet(KEY_ENABLED_APPS, null);
                Set<String> rawBlocked = prefs.getStringSet(KEY_BLOCKED_APPS, null);
                if (!master
                        || AppFilterPolicy.isBlacklistMode(mode)
                        || (rawEnabled != null && !rawEnabled.isEmpty())
                        || (rawBlocked != null && !rawBlocked.isEmpty())) {
                    Config c = new Config(master, mode,
                            AppFilterPolicy.decodeEnabledApps(rawEnabled),
                            AppFilterPolicy.decodeBlockedApps(rawBlocked));
                    logConfigIfChanged(c, "xsp");
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }

        // 通道 2：导出 Provider（含 UID 鉴权；首次安装尚未保存过时返回 ok=true, master=true, enabled=[]）
        try {
            Context ctx = sContext;
            if (ctx != null) {
                Bundle out = ctx.getContentResolver().call(
                        SNAPSHOT_AUTHORITY, METHOD_GET_CONFIG, null, null);
                Config c = configFromBundle(out);
                if (c != null) {
                    logConfigIfChanged(c, "provider");
                    return c;
                }
            }
        } catch (Throwable ignored) {
        }

        logConfigIfChanged(null, "none");
        return null;
    }

    private static void logConfigIfChanged(Config c, String via) {
        String sig = c == null
                ? ("unavailable via " + via)
                : ("master=" + c.masterEnabled + " mode=" + c.filterMode
                        + " filter=" + syntheticFilterSize(c) + " via " + via);
        if (!sig.equals(sLastConfigLogSig)) {
            sLastConfigLogSig = sig;
            log("config: " + sig);
        }
    }

    private static Config configFromBundle(Bundle bundle) {
        if (bundle == null || !bundle.getBoolean("ok")) {
            return null;
        }
        boolean master = bundle.getBoolean("master", true);
        String mode = AppFilterPolicy.normalizeFilterMode(
                bundle.getString("filter_mode", AppFilterPolicy.MODE_WHITELIST));
        ArrayList<String> apps = bundle.getStringArrayList("enabled");
        Set<String> rawEnabled = (apps == null || apps.isEmpty()) ? null : new HashSet<>(apps);
        ArrayList<String> blocked = bundle.getStringArrayList("blocked");
        Set<String> rawBlocked = (blocked == null || blocked.isEmpty()) ? null : new HashSet<>(blocked);
        return new Config(master, mode,
                AppFilterPolicy.decodeEnabledApps(rawEnabled),
                AppFilterPolicy.decodeBlockedApps(rawBlocked));
    }

    private static int syntheticFilterSize(Config c) {
        if (c == null) {
            return 0;
        }
        if (AppFilterPolicy.isBlacklistMode(c.filterMode)) {
            return c.blockedApps.size();
        }
        if (c.enabledApps == null) {
            return -1;
        }
        return c.enabledApps.size();
    }

    private static List<String> launcherPackages(PackageManager pm) {
        Set<String> pkgs = new HashSet<>();
        String[] categories = {Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER};
        for (String category : categories) {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(category);
            List<ResolveInfo> resolved = pm.queryIntentActivities(intent, 0);
            if (resolved == null) {
                continue;
            }
            for (ResolveInfo ri : resolved) {
                if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                    pkgs.add(ri.activityInfo.packageName);
                }
            }
        }
        return new ArrayList<>(new TreeSet<>(pkgs));
    }

    private static String appName(PackageManager pm, String pkg) {
        try {
            CharSequence label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            return label != null ? label.toString() : pkg;
        } catch (Throwable t) {
            return pkg;
        }
    }

    // ------------------------------------------------------------- utilities

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object result) {
        return result instanceof List ? (List<Object>) result : null;
    }

    private static String pkgOf(Object item) {
        try {
            Object pkg = XposedHelpers.callMethod(item, "getPackageName");
            return pkg != null ? pkg.toString() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String describe(Bundle bundle) {
        if (bundle == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("Bundle{");
        for (String key : bundle.keySet()) {
            Object value = bundle.get(key);
            sb.append(key).append('=').append(value instanceof List
                    ? summarize((List<?>) value) : value).append(", ");
        }
        return sb.append('}').toString();
    }

    private static String summarize(List<?> list) {
        if (list == null) {
            return "null";
        }
        int shown = Math.min(list.size(), 8);
        return "size=" + list.size() + " " + list.subList(0, shown);
    }

    private static void log(String msg) {
        XposedBridge.log(TAG + ": " + msg);
    }
}
