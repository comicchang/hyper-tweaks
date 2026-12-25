package com.ooxxcc.hypertweaks.nfc;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * NFC 门禁多卡「场内锁定 + 显式离场切卡 + 落盘确认」模块（v7.0）：
 * 1. 严格仅限门禁卡（MIFARE / 门禁 IC 卡），自动过滤并拒绝切换公交卡、银行卡、车钥匙等非门禁卡。
 * 2. TSM 侧驻留在常驻守护进程 com.miui.tsmclient:daemon，消除主进程频繁被杀导致的冷启动延迟与漏切。
 * 3. 实时读取 Settings.Secure("TSM_CARD_ACTIVATE_RECORD") 作为当前激活卡唯一权威真源，杜绝跨进程内存缓存过期。
 * 4. 切卡后同步轮询确认 SE 落盘生效才震动并结束 SWITCHING 态；配合 NFC 侧 setDiscoveryTech 瞬态屏蔽与
 *    状态机切卡后置静默窗，彻底杜绝射频重配引起的“刚切完 1 秒又反切回上一张卡”。
 */
public class NfcCycleHook implements IXposedHookLoadPackage {

    public static final String TAG = "HyperTweaks:Nfc";
    public static final String PKG_SELF = "com.ooxxcc.hypertweaks";
    public static final String PKG_NFC = "com.android.nfc";
    public static final String PKG_TSM = "com.miui.tsmclient";
    public static final String PKG_TSM_DAEMON = "com.miui.tsmclient:daemon";
    public static final String PERM_CONTROL = "com.ooxxcc.hypertweaks.permission.CONTROL";

    public static final String ACTION_RF_ON = "com.ooxxcc.hypertweaks.nfc.ACTION_RF_ON";
    public static final String ACTION_RF_OFF = "com.ooxxcc.hypertweaks.nfc.ACTION_RF_OFF";
    public static final String ACTION_QUERY_CARDS = "com.ooxxcc.hypertweaks.nfc.ACTION_QUERY_CARDS";
    public static final String ACTION_CARDS_RESULT = "com.ooxxcc.hypertweaks.nfc.ACTION_CARDS_RESULT";
    public static final String ACTION_UPDATE_CONFIG = "com.ooxxcc.hypertweaks.nfc.ACTION_UPDATE_CONFIG";
    public static final String ACTION_MANUAL_TOGGLE = "com.ooxxcc.hypertweaks.nfc.ACTION_MANUAL_TOGGLE";
    public static final String ACTION_TOGGLE_RESULT = "com.ooxxcc.hypertweaks.nfc.ACTION_TOGGLE_RESULT";
    public static final String ACTION_CLEAR_LOGS = "com.ooxxcc.hypertweaks.nfc.ACTION_CLEAR_LOGS";

    public static final String EXTRA_QUERY_NONCE = "query_nonce";
    public static final String EXTRA_SAVE_ACK = "save_ack";
    private static final String EXTRA_RF_SENDER_ID = "rf_sender_id";
    private static final String EXTRA_RF_SEQ = "rf_seq";
    private static final String EXTRA_POST_DISCOVERY = "post_discovery";
    private static final long COLD_START_RF_ON_RETRY_MS = 250L;
    private static final long COLD_START_RF_OFF_RETRY_MS = 450L;

    private static final String ACTION_TSM_WAKE_UP = "com.miui.tsmclient.action.WAKE_UP_DAEMON";
    private static final String CLS_TSM_DAEMON = "com.miui.tsmclient.service.DaemonService";
    private static final String SETTING_ACTIVATE_RECORD = "TSM_CARD_ACTIVATE_RECORD";

    private static final String PREF_NAME = "nfc_card_toggle_cfg";
    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_RING_AIDS = "ring_aids";
    public static final String KEY_RING_CONFIGURED = "ring_configured";
    private static final String KEY_AID_A = "aid_a";
    private static final String KEY_AID_B = "aid_b";
    public static final String KEY_REMOVE_CONFIRM_MS = "remove_confirm_ms";
    public static final String KEY_COOLDOWN_MS = "cooldown_ms";
    public static final String KEY_VIBRATE = "vibrate";

    public static final int DEFAULT_REMOVE_CONFIRM_MS = CardRingRouter.DEFAULT_REMOVE_CONFIRM_MS;
    public static final int DEFAULT_COOLDOWN_MS = CardRingRouter.DEFAULT_COOLDOWN_MS;
    private static final long ACTIVATE_VERIFY_TIMEOUT_MS = 1600L;
    private static final long ACTIVATE_POLL_INTERVAL_MS = 40L;
    // InternalDaemonService 写完 TSM_CARD_ACTIVATE_RECORD 后还会补足 MIFARE_ENTRANCE 的 360ms toggle 间隔再调用 setDiscoveryTech(1, tech) 恢复监听（全程约 430ms）
    private static final long RF_RESUME_SETTLE_FLOOR_MS = 460L;
    private static final long DISCOVERY_GUARD_MAX_MS = 3000L;
    private static final long DISCOVERY_POST_WINDOW_MS = 600L;
    private static final String LOG_FILE_NAME = "nfctoggle_events.log";
    private static final int MAX_LOG_LINES = 120;

    // com.android.nfc 侧状态
    private static final long sRfSenderId = SystemClock.elapsedRealtimeNanos() ^ (((long) Process.myPid()) << 32);
    private static volatile long sLastFieldOnMs = 0L;
    private static volatile boolean sDiscoveryGuardActive = false;
    private static volatile long sDiscoveryGuardDeadlineMs = 0L;
    private static volatile long sLastDiscoveryResumeMs = 0L;
    private static final AtomicLong sRfSeq = new AtomicLong(0L);
    private static final AtomicBoolean sBootWakeSent = new AtomicBoolean(false);
    private static PowerManager.WakeLock sNfcWakeLock;
    private static Handler sNfcHandler;
    private static Runnable sPendingRfRetry;

    // com.miui.tsmclient:daemon 侧状态（除 sInRfField 供实时复检外，均仅由 sWorkerHandler 单线程读写）
    private static volatile boolean sTsmInitialized = false;
    private static volatile long sLastSwitchElapsedMs = 0L;
    private static volatile boolean sInRfField = false;
    private static Handler sWorkerHandler;
    private static final CardRingRouter.ContactSwitchStateMachine sStateMachine =
            new CardRingRouter.ContactSwitchStateMachine();
    private static Runnable sPendingRemovalTask;
    private static PowerManager.WakeLock sTsmWakeLock;
    private static final Object sLogLock = new Object();
    private static final SimpleDateFormat sLogDateFmt = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (PKG_NFC.equals(lpparam.packageName)) {
            hookNfcService(lpparam);
        } else if (PKG_TSM.equals(lpparam.packageName) && PKG_TSM_DAEMON.equals(lpparam.processName)) {
            hookTsmDaemon(lpparam);
        }
    }

    private static Handler getNfcHandler() {
        if (sNfcHandler == null) {
            synchronized (NfcCycleHook.class) {
                if (sNfcHandler == null) {
                    sNfcHandler = new Handler(Looper.getMainLooper());
                }
            }
        }
        return sNfcHandler;
    }

    private static void acquireNfcWakeLock(Context ctx, long timeoutMs) {
        try {
            if (ctx == null) return;
            synchronized (NfcCycleHook.class) {
                if (sNfcWakeLock == null) {
                    PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        sNfcWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HyperNfcCycle:NfcSide");
                        sNfcWakeLock.setReferenceCounted(false);
                    }
                }
                if (sNfcWakeLock != null) {
                    sNfcWakeLock.acquire(timeoutMs);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void acquireTsmWakeLock(Context ctx, long timeoutMs) {
        try {
            if (ctx == null) return;
            synchronized (NfcCycleHook.class) {
                if (sTsmWakeLock == null) {
                    PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                    if (pm != null) {
                        sTsmWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HyperNfcCycle:TsmSide");
                        sTsmWakeLock.setReferenceCounted(false);
                    }
                }
                if (sTsmWakeLock != null) {
                    sTsmWakeLock.acquire(timeoutMs);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void wakeTsmDaemon(Context ctx) {
        if (ctx == null) return;
        Intent wake = new Intent(ACTION_TSM_WAKE_UP);
        wake.setComponent(new ComponentName(PKG_TSM, CLS_TSM_DAEMON));
        try {
            ctx.startService(wake);
        } catch (Throwable t) {
            try {
                wake.putExtra("key_start_foreground_service", true);
                ctx.startForegroundService(wake);
            } catch (Throwable t2) {
                Log.w(TAG, "[NFC] wakeTsmDaemon failed: " + t2.getMessage());
            }
        }
    }

    private static void scheduleBootDaemonWake(Context ctx) {
        if (ctx == null || !sBootWakeSent.compareAndSet(false, true)) {
            return;
        }
        final Context appCtx = ctx.getApplicationContext();
        getNfcHandler().postDelayed(() -> wakeTsmDaemon(appCtx), 1200L);
    }

    private static void sendRfBroadcast(Context ctx, String action, long seq, long duration,
            long sentMs, boolean postDiscovery, boolean isRetry) {
        try {
            Intent intent = new Intent(action);
            intent.setPackage(PKG_TSM);
            intent.addFlags(Intent.FLAG_RECEIVER_FOREGROUND | Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            intent.putExtra(EXTRA_RF_SENDER_ID, sRfSenderId);
            intent.putExtra(EXTRA_RF_SEQ, seq);
            intent.putExtra("duration_ms", duration);
            intent.putExtra("nfc_sent_ms", sentMs);
            intent.putExtra(EXTRA_POST_DISCOVERY, postDiscovery);
            ctx.sendBroadcast(intent);
            Log.i(TAG, "[NFC] sent " + action + " seq=" + seq + " dur=" + duration
                    + "ms postDisc=" + postDiscovery + " retry=" + isRetry);
        } catch (Throwable t) {
            Log.e(TAG, "[NFC] send " + action + " failed", t);
        }
    }

    private static void replacePendingRfRetry(Handler handler, Runnable nextRetry, long delayMs) {
        synchronized (NfcCycleHook.class) {
            if (sPendingRfRetry != null) {
                handler.removeCallbacks(sPendingRfRetry);
                sPendingRfRetry = null;
            }
            if (nextRetry != null) {
                sPendingRfRetry = nextRetry;
                handler.postDelayed(nextRetry, delayMs);
            }
        }
    }

    private void hookNfcService(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.nfc.NfcService",
                    lpparam.classLoader,
                    "onRemoteFieldDeactivated",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                                acquireNfcWakeLock(ctx, 2500L);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            Log.i(TAG, "[NFC] hook installed: NfcService.onRemoteFieldDeactivated");
        } catch (Throwable t) {
            Log.w(TAG, "[NFC] hook onRemoteFieldDeactivated failed", t);
        }

        // 重启 NFC 后主动拉起一次 :daemon 常驻进程，保障设置页与首次刷卡即连
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.nfc.NfcService",
                    lpparam.classLoader,
                    "applyRouting",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (sBootWakeSent.get()) return;
                            try {
                                Context ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                                scheduleBootDaemonWake(ctx);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "[NFC] hook applyRouting for boot wake failed", t);
        }

        // 屏蔽 InternalDaemonService.o4() 执行 setDiscoveryTech(1, 0) -> (1, tech) 期间产生的内部射频抖动
        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.nfc.NfcService$MiNfcAdapterService",
                    lpparam.classLoader,
                    "setDiscoveryTech",
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            int mode = (Integer) param.args[0];
                            int tech = (Integer) param.args[1];
                            if ((mode & 1) == 1 && tech == 0) {
                                sDiscoveryGuardActive = true;
                                sDiscoveryGuardDeadlineMs = SystemClock.elapsedRealtime() + DISCOVERY_GUARD_MAX_MS;
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            int mode = (Integer) param.args[0];
                            int tech = (Integer) param.args[1];
                            if ((mode & 1) == 1 && tech != 0) {
                                sDiscoveryGuardActive = false;
                                sDiscoveryGuardDeadlineMs = 0L;
                                sLastDiscoveryResumeMs = SystemClock.elapsedRealtime();
                            }
                        }
                    });
            Log.i(TAG, "[NFC] hook installed: MiNfcAdapterService.setDiscoveryTech");
        } catch (Throwable t) {
            Log.w(TAG, "[NFC] hook setDiscoveryTech optional failed: " + t.getMessage());
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.nfc.cardemulation.CardEmulationManager",
                    lpparam.classLoader,
                    "onFieldChangeDetected",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                boolean fieldOn = (Boolean) param.args[0];
                                long now = SystemClock.elapsedRealtime();
                                Handler nfcHandler = getNfcHandler();
                                if (sDiscoveryGuardActive && now < sDiscoveryGuardDeadlineMs) {
                                    sLastFieldOnMs = 0L;
                                    replacePendingRfRetry(nfcHandler, null, 0L);
                                    Log.i(TAG, "[NFC] suppress fieldChange(" + fieldOn + ") during setDiscoveryTech");
                                    return;
                                }
                                if (sDiscoveryGuardActive && now >= sDiscoveryGuardDeadlineMs) {
                                    sDiscoveryGuardActive = false;
                                    sDiscoveryGuardDeadlineMs = 0L;
                                }

                                final boolean postDiscovery = sLastDiscoveryResumeMs > 0L
                                        && (now - sLastDiscoveryResumeMs) < DISCOVERY_POST_WINDOW_MS;
                                Context ctx = null;
                                try {
                                    ctx = (Context) XposedHelpers.getObjectField(param.thisObject, "mContext");
                                } catch (Throwable ignored) {
                                }
                                if (fieldOn) {
                                    sLastFieldOnMs = now;
                                    if (ctx != null) {
                                        final Context appCtx = ctx.getApplicationContext();
                                        final long seq = sRfSeq.incrementAndGet();
                                        acquireNfcWakeLock(appCtx, 2500L);
                                        wakeTsmDaemon(appCtx);
                                        sendRfBroadcast(appCtx, ACTION_RF_ON, seq, 0L, now, postDiscovery, false);

                                        // 冷启动兜底：250ms 后携带同一 rf_seq 幂等补发，热进程按 seq 自动去重。
                                        replacePendingRfRetry(nfcHandler, () -> sendRfBroadcast(
                                                appCtx, ACTION_RF_ON, seq, 0L,
                                                SystemClock.elapsedRealtime(), postDiscovery, true),
                                                COLD_START_RF_ON_RETRY_MS);
                                    }
                                    return;
                                }
                                final long duration = (sLastFieldOnMs > 0L) ? (now - sLastFieldOnMs) : -1L;
                                sLastFieldOnMs = 0L;
                                if (ctx != null) {
                                    final Context appCtx = ctx.getApplicationContext();
                                    final long seq = sRfSeq.incrementAndGet();
                                    acquireNfcWakeLock(appCtx, COLD_START_RF_OFF_RETRY_MS + 2000L);
                                    wakeTsmDaemon(appCtx);
                                    sendRfBroadcast(appCtx, ACTION_RF_OFF, seq, duration, now, postDiscovery, false);

                                    // 离场同样做一次冷启动幂等补发，防止极端重启时丢失离场事件。
                                    replacePendingRfRetry(nfcHandler, () -> sendRfBroadcast(
                                            appCtx, ACTION_RF_OFF, seq, duration,
                                            SystemClock.elapsedRealtime(), postDiscovery, true),
                                            COLD_START_RF_OFF_RETRY_MS);
                                } else {
                                    replacePendingRfRetry(nfcHandler, null, 0L);
                                }
                            } catch (Throwable t) {
                                Log.e(TAG, "[NFC] onFieldChangeDetected hook error", t);
                            }
                        }
                    });
            Log.i(TAG, "[NFC] hook installed: CardEmulationManager.onFieldChangeDetected");
            XposedBridge.log(TAG + ": [NFC] hook installed");
        } catch (Throwable t) {
            Log.e(TAG, "[NFC] hook failed", t);
            XposedBridge.log(t);
        }
    }

    private void hookTsmDaemon(final XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.miui.tsmclient.App",
                    lpparam.classLoader,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Context app = (Context) param.thisObject;
                            initTsmSide(app, lpparam.classLoader);
                        }
                    });
            Log.i(TAG, "[TSM] hook installed: App.onCreate in :daemon");
        } catch (Throwable t) {
            Log.e(TAG, "[TSM] hook App.onCreate in :daemon failed", t);
            XposedBridge.log(t);
        }

        // 兜底：若启动路径先进入 DaemonService.onCreate 也能幂等完成注册
        try {
            XposedHelpers.findAndHookMethod(
                    CLS_TSM_DAEMON,
                    lpparam.classLoader,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Context svc = (Context) param.thisObject;
                            initTsmSide(svc.getApplicationContext(), lpparam.classLoader);
                        }
                    });
        } catch (Throwable t) {
            Log.w(TAG, "[TSM] hook DaemonService.onCreate fallback failed: " + t.getMessage());
        }
    }

    private static synchronized void initTsmSide(final Context appCtx, final ClassLoader cl) {
        if (sTsmInitialized || appCtx == null) {
            return;
        }
        sTsmInitialized = true;

        HandlerThread ht = new HandlerThread("HyperNfcCycleWorker");
        ht.start();
        sWorkerHandler = new Handler(ht.getLooper());

        // 1. RF 事件通道（仅放行持有 WRITE_SECURE_SETTINGS 的系统 NFC 进程）
        IntentFilter rfFilter = new IntentFilter();
        rfFilter.addAction(ACTION_RF_ON);
        rfFilter.addAction(ACTION_RF_OFF);
        BroadcastReceiver rfReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) {
                    return;
                }
                final String action = intent.getAction();
                final long senderId = intent.getLongExtra(EXTRA_RF_SENDER_ID, 0L);
                final long rfSeq = intent.getLongExtra(EXTRA_RF_SEQ, -1L);
                final long durationMs = intent.getLongExtra("duration_ms", -1L);
                final long nfcSentMs = intent.getLongExtra("nfc_sent_ms", 0L);
                final boolean postDiscovery = intent.getBooleanExtra(EXTRA_POST_DISCOVERY, false);
                final long recvMs = SystemClock.elapsedRealtime();
                final long ipcDelayMs = nfcSentMs > 0L ? Math.max(0L, recvMs - nfcSentMs) : -1L;

                if (ACTION_RF_ON.equals(action)) {
                    sInRfField = true;
                    acquireTsmWakeLock(appCtx, 2500L);
                    sWorkerHandler.post(() -> {
                        if (!sStateMachine.acceptRfSeq(senderId, rfSeq)) {
                            return;
                        }
                        handleRfOnOnWorker(recvMs);
                    });
                } else if (ACTION_RF_OFF.equals(action)) {
                    sInRfField = false;
                    int confirmMs = CardRingRouter.clampRemoveConfirmMs(
                            getPrefs(appCtx).getInt(KEY_REMOVE_CONFIRM_MS, DEFAULT_REMOVE_CONFIRM_MS));
                    acquireTsmWakeLock(appCtx, confirmMs + ACTIVATE_VERIFY_TIMEOUT_MS + 2500L);
                    sWorkerHandler.post(() -> {
                        if (!sStateMachine.acceptRfSeq(senderId, rfSeq)) {
                            return;
                        }
                        handleRfOffOnWorker(appCtx, cl, recvMs, durationMs, ipcDelayMs, postDiscovery);
                    });
                }
            }
        };

        // 2. 控制通道（仅放行持有本模块自签 signature 权限 PERM_CONTROL 的发送方）
        IntentFilter ctrlFilter = new IntentFilter();
        ctrlFilter.addAction(ACTION_QUERY_CARDS);
        ctrlFilter.addAction(ACTION_UPDATE_CONFIG);
        ctrlFilter.addAction(ACTION_MANUAL_TOGGLE);
        ctrlFilter.addAction(ACTION_CLEAR_LOGS);
        BroadcastReceiver ctrlReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) {
                    return;
                }
                final String action = intent.getAction();
                final String nonce = intent.getStringExtra(EXTRA_QUERY_NONCE);
                if (ACTION_QUERY_CARDS.equals(action)) {
                    sWorkerHandler.post(() -> handleQueryCards(appCtx, cl, nonce, false));
                } else if (ACTION_UPDATE_CONFIG.equals(action)) {
                    final Bundle extras = intent.getExtras();
                    sWorkerHandler.post(() -> {
                        try {
                            boolean ok = handleUpdateConfig(appCtx, extras);
                            handleQueryCards(appCtx, cl, nonce, ok);
                        } catch (Throwable t) {
                            Log.e(TAG, "[TSM] handleUpdateConfig error", t);
                        }
                    });
                } else if (ACTION_CLEAR_LOGS.equals(action)) {
                    sWorkerHandler.post(() -> {
                        clearEventLogs(appCtx);
                        handleQueryCards(appCtx, cl, nonce, false);
                    });
                } else if (ACTION_MANUAL_TOGGLE.equals(action)) {
                    acquireTsmWakeLock(appCtx, ACTIVATE_VERIFY_TIMEOUT_MS + 2500L);
                    sWorkerHandler.post(() -> {
                        cancelPendingRemovalOnWorker();
                        sStateMachine.resetSession();
                        String msg = performToggle(appCtx, cl, true, "manual");
                        Intent resp = new Intent(ACTION_TOGGLE_RESULT);
                        resp.setPackage(PKG_SELF);
                        if (!TextUtils.isEmpty(nonce)) {
                            resp.putExtra(EXTRA_QUERY_NONCE, nonce);
                        }
                        resp.putExtra("message", msg);
                        appCtx.sendBroadcast(resp);
                        // performToggle 已同步等待落盘确认，短延迟后直接刷新 UI 状态
                        sWorkerHandler.postDelayed(() -> handleQueryCards(appCtx, cl, nonce, false), 150L);
                    });
                }
            }
        };

        final String permNfcSender = "android.permission.WRITE_SECURE_SETTINGS";
        if (Build.VERSION.SDK_INT >= 33) {
            appCtx.registerReceiver(rfReceiver, rfFilter, permNfcSender, null, Context.RECEIVER_EXPORTED);
            appCtx.registerReceiver(ctrlReceiver, ctrlFilter, PERM_CONTROL, null, Context.RECEIVER_EXPORTED);
        } else {
            appCtx.registerReceiver(rfReceiver, rfFilter, permNfcSender, null);
            appCtx.registerReceiver(ctrlReceiver, ctrlFilter, PERM_CONTROL, null);
        }
        sWorkerHandler.post(() -> appendEventLog(appCtx, "INIT",
                "daemon_ready v7.0 (verified-switch + bounce-guard)"));
        Log.i(TAG, "[TSM] BroadcastReceivers registered in :daemon process (v7.0)");
    }

    private static SharedPreferences getPrefs(Context ctx) {
        return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    private static List<String> loadConfiguredRing(SharedPreferences prefs) {
        return CardRingRouter.parseRing(
                prefs.getString(KEY_RING_AIDS, ""),
                prefs.getString(KEY_AID_A, ""),
                prefs.getString(KEY_AID_B, ""));
    }

    private static void cancelPendingRemovalOnWorker() {
        if (sPendingRemovalTask != null) {
            sWorkerHandler.removeCallbacks(sPendingRemovalTask);
            sPendingRemovalTask = null;
        }
    }

    private static boolean handleUpdateConfig(Context ctx, Bundle extras) {
        if (extras == null) {
            return false;
        }
        SharedPreferences.Editor ed = getPrefs(ctx).edit();
        if (extras.containsKey(KEY_ENABLED)) {
            ed.putBoolean(KEY_ENABLED, extras.getBoolean(KEY_ENABLED, true));
        }
        if (extras.containsKey(KEY_RING_AIDS)) {
            ArrayList<String> list = extras.getStringArrayList(KEY_RING_AIDS);
            String csv = list != null
                    ? CardRingRouter.serializeRing(list)
                    : CardRingRouter.serializeRing(CardRingRouter.parseRing(extras.getString(KEY_RING_AIDS, ""), "", ""));
            ed.putString(KEY_RING_AIDS, csv);
            ed.putBoolean(KEY_RING_CONFIGURED, !csv.isEmpty());
        } else if (extras.containsKey(KEY_AID_A) || extras.containsKey(KEY_AID_B)) {
            List<String> legacy = CardRingRouter.parseRing("", extras.getString(KEY_AID_A, ""), extras.getString(KEY_AID_B, ""));
            String csv = CardRingRouter.serializeRing(legacy);
            ed.putString(KEY_RING_AIDS, csv);
            ed.putBoolean(KEY_RING_CONFIGURED, !csv.isEmpty());
        }
        if (extras.containsKey(KEY_REMOVE_CONFIRM_MS)) {
            ed.putInt(KEY_REMOVE_CONFIRM_MS,
                    CardRingRouter.clampRemoveConfirmMs(extras.getInt(KEY_REMOVE_CONFIRM_MS, DEFAULT_REMOVE_CONFIRM_MS)));
        }
        if (extras.containsKey(KEY_COOLDOWN_MS)) {
            ed.putInt(KEY_COOLDOWN_MS,
                    CardRingRouter.clampCooldownMs(extras.getInt(KEY_COOLDOWN_MS, DEFAULT_COOLDOWN_MS)));
        }
        if (extras.containsKey(KEY_VIBRATE)) {
            ed.putBoolean(KEY_VIBRATE, extras.getBoolean(KEY_VIBRATE, true));
        }
        boolean ok = ed.commit();

        SharedPreferences p = getPrefs(ctx);
        boolean enabledNow = p.getBoolean(KEY_ENABLED, true);
        if (!enabledNow) {
            cancelPendingRemovalOnWorker();
            sStateMachine.resetSession();
        }
        List<String> ring = loadConfiguredRing(p);
        String detail = "enabled=" + enabledNow
                + " ring=" + ring.size()
                + " confirm=" + CardRingRouter.clampRemoveConfirmMs(
                        p.getInt(KEY_REMOVE_CONFIRM_MS, DEFAULT_REMOVE_CONFIRM_MS))
                + "ms cooldown=" + CardRingRouter.clampCooldownMs(
                        p.getInt(KEY_COOLDOWN_MS, DEFAULT_COOLDOWN_MS)) + "ms";
        appendEventLog(ctx, "CFG", detail);
        Log.i(TAG, "[TSM] config updated: " + detail);
        return ok;
    }

    /**
     * RF_ON（贴靠读卡器）：
     * 仅做纯内存状态更新，取消任何未到期的离场切卡倒计时，始终锁定当前卡；
     * 刻意不在此处做反射查卡表、磁盘写日志或 SE 操作，避免干扰正在进行的门禁读卡。
     */
    private static void handleRfOnOnWorker(final long recvMs) {
        CardRingRouter.ContactSwitchStateMachine.OnFieldOnAction action = sStateMachine.onFieldOn(recvMs);
        if (action == CardRingRouter.ContactSwitchStateMachine.OnFieldOnAction.IGNORED_WHILE_SWITCHING) {
            Log.i(TAG, "[TSM] RF_ON ignored while SE switch in progress");
        } else if (action == CardRingRouter.ContactSwitchStateMachine.OnFieldOnAction.RESUME_CONTACT_CANCEL_REMOVAL) {
            cancelPendingRemovalOnWorker();
            Log.i(TAG, "[TSM] RF_ON resumed same contact (pulses=" + sStateMachine.getPulseCount() + "), hold card");
        } else {
            Log.i(TAG, "[TSM] RF_ON entered contact (pulses=" + sStateMachine.getPulseCount() + "), hold card");
        }
    }

    /**
     * RF_OFF（移开或脉冲掉场）：
     * 启动离场确认倒计时（默认 350ms，叠加系统原生 150ms 共约 500ms）；
     * 期间若再次 RF_ON 会立刻取消倒计时并保持当前卡，只有显式拿开稳定无场才切到下一张。
     */
    private static void handleRfOffOnWorker(final Context ctx, final ClassLoader cl,
            final long recvMs, final long durationMs, final long ipcDelayMs, final boolean postDiscovery) {
        SharedPreferences prefs = getPrefs(ctx);
        if (!prefs.getBoolean(KEY_ENABLED, true)) {
            cancelPendingRemovalOnWorker();
            sStateMachine.resetSession();
            appendEventLog(ctx, "SKIP", "disabled");
            return;
        }
        List<String> configuredRing = loadConfiguredRing(prefs);
        if (configuredRing.size() < 2) {
            cancelPendingRemovalOnWorker();
            sStateMachine.resetSession();
            appendEventLog(ctx, "SKIP", "ring_lt_2");
            return;
        }

        int confirmMs = CardRingRouter.clampRemoveConfirmMs(
                prefs.getInt(KEY_REMOVE_CONFIRM_MS, DEFAULT_REMOVE_CONFIRM_MS));
        CardRingRouter.ContactSwitchStateMachine.RemovalSchedule sched =
                sStateMachine.onFieldOff(recvMs, durationMs, confirmMs);
        if (!sched.shouldSchedule) {
            Log.d(TAG, "[TSM] ignore RF_OFF (state=" + sStateMachine.getState() + " dur=" + durationMs + "ms)");
            return;
        }

        cancelPendingRemovalOnWorker();
        acquireTsmWakeLock(ctx, sched.delayMs + ACTIVATE_VERIFY_TIMEOUT_MS + 2500L);
        final long token = sched.token;
        Runnable task = () -> {
            sPendingRemovalTask = null;
            runRemovalConfirmOnWorker(ctx, cl, token, durationMs, ipcDelayMs, sched.delayMs, postDiscovery);
        };
        sPendingRemovalTask = task;
        sWorkerHandler.postDelayed(task, sched.delayMs);
    }

    private static void runRemovalConfirmOnWorker(final Context ctx, final ClassLoader cl,
            final long token, final long lastPulseDurMs, final long ipcDelayMs,
            final int confirmMs, final boolean postDiscovery) {
        SharedPreferences prefs = getPrefs(ctx);
        if (!prefs.getBoolean(KEY_ENABLED, true)) {
            sStateMachine.resetSession();
            appendEventLog(ctx, "SKIP", "disabled");
            return;
        }
        int cooldownMs = CardRingRouter.clampCooldownMs(
                prefs.getInt(KEY_COOLDOWN_MS, DEFAULT_COOLDOWN_MS));
        long now = SystemClock.elapsedRealtime();
        CardRingRouter.ContactSwitchStateMachine.TimeoutDecision decision =
                sStateMachine.onRemovalTimeout(token, now, sInRfField, cooldownMs);

        if (decision.outcome == CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.IGNORE) {
            return;
        }
        String meta = "span=" + decision.contactSpanMs + "ms pulses=" + decision.pulseCount
                + " lastDur=" + lastPulseDurMs + "ms confirm=" + confirmMs
                + "ms ipc=" + ipcDelayMs + "ms screen=" + isInteractive(ctx)
                + (postDiscovery ? " postDisc=1" : "");
        if (decision.outcome == CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.ABORT_REENTERED) {
            appendEventLog(ctx, "HOLD", "rf_reentered " + meta);
            return;
        }
        if (decision.outcome == CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SKIP_POST_SWITCH_BOUNCE) {
            appendEventLog(ctx, "BOUNCE", "post_switch_settle gap=" + decision.sinceSwitchStartGapMs
                    + "ms " + meta);
            return;
        }
        if (decision.outcome == CardRingRouter.ContactSwitchStateMachine.TimeoutOutcome.SKIP_COOLDOWN) {
            appendEventLog(ctx, "SKIP", "cooldown " + decision.sinceLastSwitchMs + "ms<" + cooldownMs + "ms " + meta);
            return;
        }
        performToggle(ctx, cl, false, meta);
    }

    private static String performToggle(Context ctx, ClassLoader cl, boolean forceManual, String reason) {
        boolean enteredSwitching = false;
        try {
            acquireTsmWakeLock(ctx, ACTIVATE_VERIFY_TIMEOUT_MS + 2500L);
            SharedPreferences prefs = getPrefs(ctx);
            List<String> configuredRing = loadConfiguredRing(prefs);
            Map<String, Object> doorCards = getDoorAccessCardMap(ctx, cl);
            List<String> validRing = CardRingRouter.retainValidDoorCards(configuredRing, doorCards.keySet());
            if (validRing.size() < 2) {
                return "请至少选择 2 张有效门禁卡加入轮询队列";
            }

            int cooldownMs = CardRingRouter.clampCooldownMs(
                    prefs.getInt(KEY_COOLDOWN_MS, DEFAULT_COOLDOWN_MS));
            long now = SystemClock.elapsedRealtime();
            long sinceLast = sLastSwitchElapsedMs > 0L ? (now - sLastSwitchElapsedMs) : -1L;
            if (!forceManual && sinceLast >= 0L && sinceLast < cooldownMs) {
                appendEventLog(ctx, "SKIP", "cooldown_run " + sinceLast + "ms<" + cooldownMs + "ms");
                return "冷却中，跳过";
            }

            String beforeRaw = readRawActivateRecord(ctx);
            String activeAid = CardRingRouter.parseActivateRecordAid(beforeRaw);
            long beforeTs = CardRingRouter.parseActivateRecordTimestamp(beforeRaw);
            if (TextUtils.isEmpty(activeAid)) {
                activeAid = getCurrentActiveAidFallback(ctx, cl);
            }
            String defaultAid = getCurrentDefaultAid(ctx, cl);
            String curAid = !TextUtils.isEmpty(activeAid) ? activeAid : defaultAid;

            String targetAid = CardRingRouter.resolveNext(validRing, curAid, forceManual);
            if (targetAid == null) {
                appendEventLog(ctx, "SKIP", "not_in_door_ring cur=" + shortAid(curAid) + " " + reason);
                return "当前非已选门禁卡，不切换";
            }

            Object targetCard = doorCards.get(targetAid);
            if (targetCard == null) {
                appendEventLog(ctx, "ERR", "door_card_missing target=" + shortAid(targetAid));
                return "目标门禁卡不可用: " + shortAid(targetAid);
            }

            // 激活前最后一次复检 RF 场，避免在读取卡表期间重新放回读卡器仍被切卡打断
            if (!forceManual && sInRfField) {
                appendEventLog(ctx, "HOLD", "rf_reentered_before_activate " + reason);
                return "读卡器仍在场，保持当前卡";
            }

            String targetName = safeCardName(targetCard, targetAid);
            sStateMachine.beginSwitch();
            enteredSwitching = true;

            long switchStartMs = SystemClock.elapsedRealtime();
            activateCardViaDaemon(ctx, cl, targetCard);
            boolean verified = awaitActivateRecord(ctx, targetAid, activeAid, beforeTs, ACTIVATE_VERIFY_TIMEOUT_MS);
            if (verified) {
                long remainRfResumeMs = (switchStartMs + RF_RESUME_SETTLE_FLOOR_MS) - SystemClock.elapsedRealtime();
                if (remainRfResumeMs > 0L) {
                    try {
                        Thread.sleep(remainRfResumeMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            long doneMs = SystemClock.elapsedRealtime();
            long actCostMs = doneMs - switchStartMs;

            if (!verified) {
                String actualAid = getCurrentActiveAid(ctx, cl);
                sStateMachine.finishSwitch(doneMs, false, sInRfField);
                enteredSwitching = false;
                appendEventLog(ctx, "FAIL", shortAid(curAid) + "->" + shortAid(targetAid)
                        + " actual=" + shortAid(actualAid) + " wait=" + actCostMs + "ms " + reason);
                Log.w(TAG, "[TSM] activate not confirmed: target=" + shortAid(targetAid)
                        + " actual=" + shortAid(actualAid) + " wait=" + actCostMs + "ms");
                return "切卡未确认生效（当前仍为 " + shortAid(actualAid) + "）";
            }

            if (!TextUtils.isEmpty(defaultAid) && !defaultAid.contains("none")) {
                try {
                    saveDefaultRfCard(ctx, cl, targetCard);
                } catch (Throwable saveErr) {
                    Log.w(TAG, "[TSM] saveDefaultRfCard failed after activate: " + saveErr.getMessage());
                }
            }

            sLastSwitchElapsedMs = doneMs;
            sStateMachine.finishSwitch(doneMs, true, sInRfField);
            enteredSwitching = false;

            if (prefs.getBoolean(KEY_VIBRATE, true)) {
                vibrateTick(ctx, 40L);
            }
            int nextPos = validRing.indexOf(targetAid) + 1;
            String msg = "已切换至 #" + nextPos + "/" + validRing.size() + " " + targetName + " (" + actCostMs + "ms)";
            appendEventLog(ctx, "CYCLE", shortAid(curAid) + "->" + shortAid(targetAid) + "(" + targetName + " #"
                    + nextPos + "/" + validRing.size() + ") act=" + actCostMs + "ms " + reason);
            Log.i(TAG, "[TSM] " + msg);
            return msg;
        } catch (Throwable t) {
            if (enteredSwitching) {
                sStateMachine.finishSwitch(SystemClock.elapsedRealtime(), false, sInRfField);
            }
            Log.e(TAG, "[TSM] performToggle error", t);
            appendEventLog(ctx, "ERR", String.valueOf(t.getMessage()));
            return "切换异常: " + t.getMessage();
        }
    }

    /**
     * 轮询 Settings.Secure("TSM_CARD_ACTIVATE_RECORD") 直到确认目标卡已在 SE 激活落盘或超时。
     * 运行在独立的 HyperNfcCycleWorker 线程，不会阻塞主线程与 DaemonService 处理线程。
     */
    private static boolean awaitActivateRecord(Context ctx, String targetAid, String beforeAid,
            long beforeTs, long timeoutMs) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        boolean sameAidTarget = TextUtils.equals(targetAid, beforeAid);
        while (true) {
            String raw = readRawActivateRecord(ctx);
            String nowAid = CardRingRouter.parseActivateRecordAid(raw);
            long nowTs = CardRingRouter.parseActivateRecordTimestamp(raw);
            if (TextUtils.equals(targetAid, nowAid) && (!sameAidTarget || nowTs > beforeTs)) {
                return true;
            }
            long remain = deadline - SystemClock.elapsedRealtime();
            if (remain <= 0L) {
                return false;
            }
            try {
                Thread.sleep(Math.min(ACTIVATE_POLL_INTERVAL_MS, remain));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private static void handleQueryCards(Context ctx, ClassLoader cl, String nonce, boolean saveAck) {
        try {
            Map<String, Object> doorCards = getDoorAccessCardMap(ctx, cl);
            ArrayList<String> aids = new ArrayList<>();
            ArrayList<String> names = new ArrayList<>();
            for (Map.Entry<String, Object> entry : doorCards.entrySet()) {
                aids.add(entry.getKey());
                names.add(safeCardName(entry.getValue(), entry.getKey()));
            }
            SharedPreferences prefs = getPrefs(ctx);
            ArrayList<String> ring = new ArrayList<>(CardRingRouter.retainValidDoorCards(
                    loadConfiguredRing(prefs), doorCards.keySet()));
            Intent resp = new Intent(ACTION_CARDS_RESULT);
            resp.setPackage(PKG_SELF);
            if (!TextUtils.isEmpty(nonce)) {
                resp.putExtra(EXTRA_QUERY_NONCE, nonce);
            }
            resp.putExtra(EXTRA_SAVE_ACK, saveAck);
            resp.putExtra(KEY_RING_CONFIGURED, prefs.getBoolean(KEY_RING_CONFIGURED, !ring.isEmpty()));
            resp.putStringArrayListExtra("aids", aids);
            resp.putStringArrayListExtra("names", names);
            resp.putStringArrayListExtra(KEY_RING_AIDS, ring);
            resp.putExtra("active_aid", getCurrentActiveAid(ctx, cl));
            resp.putExtra("default_aid", getCurrentDefaultAid(ctx, cl));
            resp.putExtra(KEY_ENABLED, prefs.getBoolean(KEY_ENABLED, true));
            resp.putExtra(KEY_REMOVE_CONFIRM_MS,
                    CardRingRouter.clampRemoveConfirmMs(prefs.getInt(KEY_REMOVE_CONFIRM_MS, DEFAULT_REMOVE_CONFIRM_MS)));
            resp.putExtra(KEY_COOLDOWN_MS,
                    CardRingRouter.clampCooldownMs(prefs.getInt(KEY_COOLDOWN_MS, DEFAULT_COOLDOWN_MS)));
            resp.putExtra(KEY_VIBRATE, prefs.getBoolean(KEY_VIBRATE, true));
            resp.putExtra("recent_logs", readRecentEventLogs(ctx, 18));
            ctx.sendBroadcast(resp);
        } catch (Throwable t) {
            Log.e(TAG, "[TSM] handleQueryCards error", t);
        }
    }

    private static Map<String, Object> getDoorAccessCardMap(Context ctx, ClassLoader cl) throws Exception {
        Map<String, Object> map = new HashMap<>();
        List<?> cards = getMifareCards(ctx, cl);
        if (cards == null) return map;
        for (Object c : cards) {
            if (c == null) continue;
            String aid = safeStringField(c, "mAid");
            String cardType = safeStringField(c, "mCardType");
            if (CardRingRouter.isDoorAccessCard(cardType, aid)) {
                map.put(aid, c);
            }
        }
        return map;
    }

    private static String safeStringField(Object obj, String field) {
        try {
            Object v = XposedHelpers.getObjectField(obj, field);
            return v == null ? "" : String.valueOf(v).trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String safeCardName(Object card, String aid) {
        String name = safeStringField(card, "mCardName");
        return TextUtils.isEmpty(name) ? ("未命名门禁卡 " + shortAid(aid)) : name;
    }

    private static boolean isInteractive(Context ctx) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isInteractive();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void appendEventLog(Context ctx, String event, String detail) {
        synchronized (sLogLock) {
            try {
                File f = new File(ctx.getFilesDir(), LOG_FILE_NAME);
                ArrayDeque<String> lines = new ArrayDeque<>();
                if (f.exists()) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                        String l;
                        while ((l = br.readLine()) != null) {
                            lines.addLast(l);
                            if (lines.size() >= MAX_LOG_LINES) lines.removeFirst();
                        }
                    }
                }
                String ts = sLogDateFmt.format(new Date());
                lines.addLast(ts + " [" + event + "] " + detail);
                StringBuilder sb = new StringBuilder();
                for (String l : lines) sb.append(l).append('\n');
                try (FileOutputStream fos = new FileOutputStream(f, false)) {
                    fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static String readRecentEventLogs(Context ctx, int limit) {
        synchronized (sLogLock) {
            try {
                File f = new File(ctx.getFilesDir(), LOG_FILE_NAME);
                if (!f.exists()) return "(暂无刷卡事件日志)";
                ArrayDeque<String> lines = new ArrayDeque<>();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                    String l;
                    while ((l = br.readLine()) != null) {
                        lines.addLast(l);
                        if (lines.size() > limit) lines.removeFirst();
                    }
                }
                if (lines.isEmpty()) return "(暂无刷卡事件日志)";
                StringBuilder sb = new StringBuilder();
                for (String l : lines) sb.append(l).append('\n');
                return sb.toString().trim();
            } catch (Throwable t) {
                return "(读取日志失败: " + t.getMessage() + ")";
            }
        }
    }

    private static void clearEventLogs(Context ctx) {
        synchronized (sLogLock) {
            try {
                File f = new File(ctx.getFilesDir(), LOG_FILE_NAME);
                if (f.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static Object getCardInfoManager(Context ctx, ClassLoader cl) throws Exception {
        Class<?> cimCls = XposedHelpers.findClass("com.miui.tsmclient.entity.CardInfoManager", cl);
        Method getInst = cimCls.getMethod("getInstance", Context.class);
        return getInst.invoke(null, ctx);
    }

    private static List<?> getMifareCards(Context ctx, ClassLoader cl) throws Exception {
        Object cim = getCardInfoManager(ctx, cl);
        Class<?> clCls = XposedHelpers.findClass("com.miui.tsmclient.entity.CardInfoManager$CacheLauncher", cl);
        Method m = cim.getClass().getMethod("getMifareCards", clCls);
        return (List<?>) m.invoke(cim, new Object[]{null});
    }

    private static String readRawActivateRecord(Context ctx) {
        try {
            String raw = Settings.Secure.getString(ctx.getContentResolver(), SETTING_ACTIVATE_RECORD);
            return raw != null ? raw : "";
        } catch (Throwable t) {
            Log.w(TAG, "[TSM] readRawActivateRecord failed", t);
            return "";
        }
    }

    private static String getCurrentActiveAid(Context ctx, ClassLoader cl) {
        String aid = CardRingRouter.parseActivateRecordAid(readRawActivateRecord(ctx));
        if (!TextUtils.isEmpty(aid)) {
            return aid;
        }
        return getCurrentActiveAidFallback(ctx, cl);
    }

    private static String getCurrentActiveAidFallback(Context ctx, ClassLoader cl) {
        try {
            Class<?> recCls = XposedHelpers.findClass("com.miui.tsmclient.service.InternalDaemonService$a", cl);
            Method f = recCls.getMethod("f", Context.class);
            Object rec = f.invoke(null, ctx);
            if (rec != null) {
                String aid = (String) recCls.getMethod("d").invoke(rec);
                if (!TextUtils.isEmpty(aid)) return aid;
            }
        } catch (Throwable t) {
            Log.w(TAG, "[TSM] getCurrentActiveAidFallback failed", t);
        }
        return "";
    }

    private static String getCurrentDefaultAid(Context ctx, ClassLoader cl) {
        try {
            Class<?> w2Cls = XposedHelpers.findClass("com.miui.tsmclient.util.w2", cl);
            Method h = w2Cls.getMethod("h", Context.class, boolean.class);
            Object rfData = h.invoke(null, ctx, Boolean.FALSE);
            if (rfData != null) {
                String aid = (String) rfData.getClass().getMethod("getAid").invoke(rfData);
                if (!TextUtils.isEmpty(aid)) return aid;
            }
        } catch (Throwable t) {
            Log.w(TAG, "[TSM] getCurrentDefaultAid failed", t);
        }
        return "";
    }

    private static void saveDefaultRfCard(Context ctx, ClassLoader cl, Object cardInfo) throws Exception {
        Class<?> w2Cls = XposedHelpers.findClass("com.miui.tsmclient.util.w2", cl);
        Class<?> cardCls = XposedHelpers.findClass("com.miui.tsmclient.entity.CardInfo", cl);
        Method w = w2Cls.getMethod("w", Context.class, cardCls, boolean.class, Bundle.class);
        w.invoke(null, ctx, cardInfo, Boolean.FALSE, new Bundle());
    }

    private static void activateCardViaDaemon(Context ctx, ClassLoader cl, Object cardInfo) throws Exception {
        Class<?> daemonCls = XposedHelpers.findClass(CLS_TSM_DAEMON, cl);
        Class<?> cardCls = XposedHelpers.findClass("com.miui.tsmclient.entity.CardInfo", cl);
        Method d = daemonCls.getMethod("d", Context.class, cardCls);
        d.invoke(null, ctx, cardInfo);
    }

    private static void vibrateTick(Context ctx, long durationMs) {
        try {
            Vibrator v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                v.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE));
            }
        } catch (Throwable ignored) {
        }
    }

    private static String shortAid(String aid) {
        if (aid == null) return "";
        return aid.length() > 8 ? (".." + aid.substring(aid.length() - 8)) : aid;
    }
}
