package com.ooxxcc.hypertweaks.ancs;

import android.app.KeyguardManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.PowerManager;
import android.service.notification.StatusBarNotification;

import com.ooxxcc.hypertweaks.MainHook;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * HyperOS (com.milink.service) clean-room ANCS bidirectional notification unlock.
 *
 * Hook points:
 * - persistent process:
 *   1. com.xiaomi.dist.xntc.core.handler.NotificationHandler#isValidNotification(AncsNotificationSource)
 *   2. com.xiaomi.dist.xntc.core.handler.NotificationHandler#isAppSubscribed(String, String)
 *   3. com.xiaomi.dist.notification.handler.NotificationPresenter#handleNotification(NotificationData)
 *   4. com.xiaomi.dist.notification.handler.NotificationController#createNotificationBuilder(...) + getBitmap(Context, int)
 * - crossdeviceservice / main process:
 *   5. com.xiaomi.dist.notification.listener.handle.NotificationHandler#isDeviceSupported(StatusBarNotification, DeviceSubInfo)
 *
 * Security: zero extra permissions, zero exported providers, zero disk persistence of notification text.
 */
public final class AncsBridgeHook implements IXposedHookLoadPackage {

    public static final String TARGET_PKG = "com.milink.service";
    private static final String TAG = "[HyperTweaks:ANCS] ";

    private static final String CLS_IN_HANDLER = "com.xiaomi.dist.xntc.core.handler.NotificationHandler";
    private static final String CLS_ANCS_SOURCE = "com.xiaomi.dist.xntc.core.data.AncsNotificationSource";
    private static final String CLS_IN_PRESENTER = "com.xiaomi.dist.notification.handler.NotificationPresenter";
    private static final String CLS_NOTIF_DATA = "com.xiaomi.dist.notification.handler.data.NotificationData";
    private static final String CLS_NOTIF_CTRL = "com.xiaomi.dist.notification.handler.NotificationController";
    private static final String CLS_OUT_HANDLER = "com.xiaomi.dist.notification.listener.handle.NotificationHandler";
    private static final String CLS_DEVICE_SUB = "com.xiaomi.dist.notification.common.data.DeviceSubInfo";

    private static final long CONFIG_TTL_MS = 3_000L;

    private static final class Config {
        final boolean master;
        final boolean unlockIncoming;
        final boolean unlockOutgoing;
        final boolean outgoingOnlyLocked;
        final boolean suppressStale;
        final long staleSeconds;
        final boolean dedupEnabled;
        final boolean localIcons;
        final Set<String> blockedBundles;

        Config(boolean master, boolean unlockIncoming, boolean unlockOutgoing,
               boolean outgoingOnlyLocked, boolean suppressStale, long staleSeconds,
               boolean dedupEnabled, boolean localIcons, Set<String> blockedBundles) {
            this.master = master;
            this.unlockIncoming = unlockIncoming;
            this.unlockOutgoing = unlockOutgoing;
            this.outgoingOnlyLocked = outgoingOnlyLocked;
            this.suppressStale = suppressStale;
            this.staleSeconds = AncsPolicy.clampStaleSeconds(staleSeconds);
            this.dedupEnabled = dedupEnabled;
            this.localIcons = localIcons;
            this.blockedBundles = blockedBundles;
        }

        static Config defaults() {
            return new Config(true, true, true, true, true,
                    AncsPolicy.DEFAULT_STALE_SECONDS, true, true,
                    AncsPolicy.parseBlockedBundles(""));
        }
    }

    private final AncsPolicy.DedupGuard dedupGuard = new AncsPolicy.DedupGuard();
    private final ThreadLocal<String> currentIconBundle = new ThreadLocal<>();
    private volatile Config cachedConfig = Config.defaults();
    private volatile long lastConfigLoadMs = 0L;
    private volatile XSharedPreferences sharedPrefs;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !TARGET_PKG.equals(lpparam.packageName)) {
            return;
        }
        String proc = lpparam.processName != null ? lpparam.processName : TARGET_PKG;
        boolean isIncoming = "com.milink.service.persistent".equals(proc);
        boolean isOutgoing = "com.milink.crossdeviceservice".equals(proc);
        if (!isIncoming && !isOutgoing) {
            return;
        }

        ClassLoader cl = lpparam.classLoader;
        int installed = 0;
        if (isIncoming) {
            if (hookIncomingValid(cl)) installed++;
            if (hookIncomingSubscribed(cl)) installed++;
            if (hookIncomingPresent(cl)) installed++;
            if (hookLocalIcons(cl)) installed++;
        }
        if (isOutgoing) {
            if (hookOutgoingDeviceGate(cl)) installed++;
        }
        XposedBridge.log(TAG + "loaded in " + proc + " (hooks=" + installed + ")");
    }

    private Config readConfig() {
        long now = System.currentTimeMillis();
        if ((now - lastConfigLoadMs) < CONFIG_TTL_MS && cachedConfig != null) {
            return cachedConfig;
        }
        lastConfigLoadMs = now;
        try {
            if (sharedPrefs == null) {
                sharedPrefs = new XSharedPreferences(MainHook.PKG_SELF, AncsPolicy.PREFS_NAME);
            }
            sharedPrefs.reload();
            if (sharedPrefs.getFile().canRead()) {
                cachedConfig = new Config(
                        sharedPrefs.getBoolean(AncsPolicy.KEY_MASTER, true),
                        sharedPrefs.getBoolean(AncsPolicy.KEY_UNLOCK_INCOMING, true),
                        sharedPrefs.getBoolean(AncsPolicy.KEY_UNLOCK_OUTGOING, true),
                        sharedPrefs.getBoolean(AncsPolicy.KEY_OUTGOING_ONLY_LOCKED, true),
                        sharedPrefs.getBoolean(AncsPolicy.KEY_SUPPRESS_STALE, true),
                        sharedPrefs.getLong(AncsPolicy.KEY_STALE_SECONDS, AncsPolicy.DEFAULT_STALE_SECONDS),
                        sharedPrefs.getBoolean(AncsPolicy.KEY_DEDUP_ENABLED, true),
                        sharedPrefs.getBoolean(AncsPolicy.KEY_LOCAL_ICONS, true),
                        AncsPolicy.parseBlockedBundles(
                                sharedPrefs.getString(AncsPolicy.KEY_BLOCKED_BUNDLES, "")));
            }
        } catch (Throwable ignored) {
        }
        return cachedConfig;
    }

    private boolean hookIncomingValid(ClassLoader cl) {
        try {
            Class<?> srcCls = XposedHelpers.findClass(CLS_ANCS_SOURCE, cl);
            XposedHelpers.findAndHookMethod(CLS_IN_HANDLER, cl, "isValidNotification", srcCls,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Config cfg = readConfig();
                            if (!cfg.master || !cfg.unlockIncoming) {
                                return;
                            }
                            Object src = param.args[0];
                            if (src == null) {
                                return;
                            }
                            int eventId = invokeInt(src, "getEventID", -1);
                            int eventFlag = invokeInt(src, "getEventFlag", 0);
                            if (eventId >= 0) {
                                param.setResult(AncsPolicy.shouldAcceptAncsSource(
                                        eventId, eventFlag, cfg.suppressStale));
                            }
                        }
                    });
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookIncomingValid failed: " + t.getMessage());
            return false;
        }
    }

    private boolean hookIncomingSubscribed(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(CLS_IN_HANDLER, cl, "isAppSubscribed",
                    String.class, String.class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Config cfg = readConfig();
                            if (!cfg.master || !cfg.unlockIncoming) {
                                return;
                            }
                            if (Boolean.TRUE.equals(param.getResult())) {
                                return;
                            }
                            try {
                                Object mapObj = XposedHelpers.getObjectField(param.thisObject, "mDeviceSubInfoList");
                                if (mapObj instanceof Map) {
                                    Object dev = ((Map<?, ?>) mapObj).get(param.args[0]);
                                    if (dev != null && Boolean.TRUE.equals(invokeObj(dev, "isSubscribed"))) {
                                        param.setResult(Boolean.TRUE);
                                    }
                                    return;
                                }
                            } catch (Throwable ignored) {
                            }
                            param.setResult(Boolean.TRUE);
                        }
                    });
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookIncomingSubscribed failed: " + t.getMessage());
            return false;
        }
    }

    private boolean hookIncomingPresent(ClassLoader cl) {
        try {
            Class<?> dataCls = XposedHelpers.findClass(CLS_NOTIF_DATA, cl);
            XposedHelpers.findAndHookMethod(CLS_IN_PRESENTER, cl, "handleNotification", dataCls,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Config cfg = readConfig();
                            if (!cfg.master) {
                                return;
                            }
                            Object data = param.args[0];
                            if (data == null) {
                                return;
                            }
                            try {
                                String appId = invokeString(data, "appIdentifier");
                                if (appId.isEmpty()) {
                                    return;
                                }
                                if (AncsPolicy.isBundleBlocked(appId, cfg.blockedBundles)) {
                                    param.setResult(null);
                                    return;
                                }
                                String date = invokeString(data, "date");
                                long now = System.currentTimeMillis();
                                if (cfg.suppressStale && AncsPolicy.DedupGuard.isStaleReconnectRepush(
                                        date, now, cfg.staleSeconds * 1000L)) {
                                    param.setResult(null);
                                    return;
                                }
                                if (cfg.dedupEnabled) {
                                    String title = invokeString(data, "title");
                                    String subtitle = invokeString(data, "subtitle");
                                    String message = invokeString(data, "message");
                                    Object src = invokeObj(data, "sourceDeviceInfo");
                                    String deviceId = src != null ? invokeString(src, "deviceId") : "";
                                    String key = AncsPolicy.DedupGuard.digest(
                                            deviceId, appId, date, title, subtitle, message);
                                    if (dedupGuard.checkAndMark(key, now)) {
                                        param.setResult(null);
                                    }
                                }
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "hookIncomingPresent fallback: " + t.getMessage());
                            }
                        }
                    });
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookIncomingPresent failed: " + t.getMessage());
            return false;
        }
    }

    private boolean hookLocalIcons(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(CLS_NOTIF_CTRL, cl, "createNotificationBuilder",
                    boolean.class, String.class, String.class, String.class,
                    String.class, String.class, PendingIntent.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object arg = param.args[1];
                            currentIconBundle.set(arg instanceof String ? (String) arg : null);
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            currentIconBundle.remove();
                        }
                    });

            XposedHelpers.findAndHookMethod(CLS_NOTIF_CTRL, cl, "getBitmap",
                    Context.class, int.class, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Config cfg = readConfig();
                            if (!cfg.master || !cfg.localIcons) {
                                return;
                            }
                            String iosBundle = currentIconBundle.get();
                            if (iosBundle == null || AncsPolicy.hasXiaomiNativeAppleIcon(iosBundle)) {
                                return;
                            }
                            Object ctxObj = param.args[0];
                            if (ctxObj instanceof Context) {
                                Bitmap bmp = loadInstalledAppIcon((Context) ctxObj, iosBundle);
                                if (bmp != null) {
                                    param.setResult(bmp);
                                }
                            }
                        }
                    });
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookLocalIcons failed: " + t.getMessage());
            return false;
        }
    }

    private boolean hookOutgoingDeviceGate(ClassLoader cl) {
        try {
            Class<?> subCls = XposedHelpers.findClass(CLS_DEVICE_SUB, cl);
            XposedHelpers.findAndHookMethod(CLS_OUT_HANDLER, cl, "isDeviceSupported",
                    StatusBarNotification.class, subCls, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Config cfg = readConfig();
                            if (!cfg.master || !cfg.unlockOutgoing) {
                                return;
                            }
                            if (Boolean.TRUE.equals(param.getResult())) {
                                return;
                            }
                            try {
                                StatusBarNotification sbn = (StatusBarNotification) param.args[0];
                                Object sub = param.args[1];
                                if (sbn == null || sub == null) {
                                    return;
                                }
                                if (AncsPolicy.isLoopbackPackage(sbn.getPackageName(), MainHook.PKG_SELF)) {
                                    return;
                                }
                                if (invokeInt(sub, "getDeviceSwitch", 0) != 1) {
                                    return;
                                }
                                int devType = invokeInt(sub, "getDeviceType", -1);
                                String devName = invokeString(sub, "getDeviceName");
                                if (!AncsPolicy.isIphoneTarget(devType, devName)) {
                                    return;
                                }
                                if (cfg.outgoingOnlyLocked) {
                                    Object ctxObj = XposedHelpers.getObjectField(param.thisObject, "mContext");
                                    if (ctxObj instanceof Context) {
                                        Context ctx = (Context) ctxObj;
                                        KeyguardManager km = (KeyguardManager) ctx.getSystemService(Context.KEYGUARD_SERVICE);
                                        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                                        if (km != null && pm != null && !km.isKeyguardLocked() && pm.isInteractive()) {
                                            return;
                                        }
                                    }
                                }
                                param.setResult(Boolean.TRUE);
                            } catch (Throwable t) {
                                XposedBridge.log(TAG + "hookOutgoingDeviceGate fallback: " + t.getMessage());
                            }
                        }
                    });
            return true;
        } catch (Throwable t) {
            XposedBridge.log(TAG + "hookOutgoingDeviceGate failed: " + t.getMessage());
            return false;
        }
    }

    private static Bitmap loadInstalledAppIcon(Context ctx, String iosBundle) {
        try {
            String androidPkg = AncsPolicy.mapToAndroidPackage(iosBundle);
            if (androidPkg == null) {
                return null;
            }
            PackageManager pm = ctx.getPackageManager();
            Drawable d = pm.getApplicationIcon(androidPkg);
            if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                return ((BitmapDrawable) d).getBitmap();
            }
            int size = Math.max(96, Math.min(192, Math.max(d.getIntrinsicWidth(), d.getIntrinsicHeight())));
            Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            d.setBounds(0, 0, size, size);
            d.draw(canvas);
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object invokeObj(Object target, String name) {
        if (target == null) {
            return null;
        }
        try {
            Method m = target.getClass().getMethod(name);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String invokeString(Object target, String name) {
        Object v = invokeObj(target, name);
        return v != null ? String.valueOf(v) : "";
    }

    private static int invokeInt(Object target, String name, int def) {
        Object v = invokeObj(target, name);
        return v instanceof Integer ? (Integer) v : def;
    }
}
