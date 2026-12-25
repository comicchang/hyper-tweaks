package com.ooxxcc.hypertweaks.ancs;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java policy, deduplication guard, and offline iOS-to-Android icon mapper
 * for HyperOS 4 ANCS notification bridging (zero Android framework dependencies).
 */
public final class AncsPolicy {

    public static final String PREFS_NAME = "ancs_bridge";
    public static final String KEY_MASTER = "master_enabled";
    public static final String KEY_UNLOCK_INCOMING = "unlock_incoming";
    public static final String KEY_UNLOCK_OUTGOING = "unlock_outgoing";
    public static final String KEY_OUTGOING_ONLY_LOCKED = "outgoing_only_locked";
    public static final String KEY_SUPPRESS_STALE = "suppress_stale";
    public static final String KEY_STALE_SECONDS = "stale_seconds";
    public static final String KEY_DEDUP_ENABLED = "dedup_enabled";
    public static final String KEY_LOCAL_ICONS = "local_icons";
    public static final String KEY_BLOCKED_BUNDLES = "blocked_bundles";

    public static final long DEFAULT_STALE_SECONDS = 90L;
    public static final long MIN_STALE_SECONDS = 15L;
    public static final long MAX_STALE_SECONDS = 3600L;

    public static final int DEFAULT_DEDUP_MAX_ENTRIES = 256;
    public static final long DEFAULT_DEDUP_TTL_MS = 45_000L;

    /** Apple ANCS Notification Source EventID=0 (Added). */
    public static final int ANCS_EVENT_ADDED = 0;
    /** Apple ANCS EventFlagPreExisting bit (1 << 2). */
    public static final int ANCS_FLAG_PRE_EXISTING = 4;

    private static final String TARGET_MILINK = "com.milink.service";

    /** Xiaomi already ships crisp built-in Apple icons for these four bundles. */
    private static final Set<String> XIAOMI_NATIVE_APPLE_ICONS;
    private static final Map<String, String> IOS_TO_ANDROID;

    static {
        Set<String> nativeSet = new HashSet<>();
        nativeSet.add("com.apple.mobilephone");
        nativeSet.add("com.apple.mobilesms");
        nativeSet.add("com.tencent.xin");
        nativeSet.add("com.tencent.mqq");
        XIAOMI_NATIVE_APPLE_ICONS = Collections.unmodifiableSet(nativeSet);

        Map<String, String> m = new HashMap<>();
        // IM & Work
        m.put("com.tencent.xin", "com.tencent.mm");
        m.put("com.tencent.mqq", "com.tencent.mobileqq");
        m.put("com.tencent.tim", "com.tencent.tim");
        m.put("com.tencent.ww", "com.tencent.wework");
        m.put("com.bytedance.ee.lark", "com.ss.android.lark");
        m.put("com.ss.iphone.lark", "com.ss.android.lark");
        m.put("com.alibaba.dingtalk", "com.alibaba.android.rimet");
        m.put("com.laiwang.dingtalk", "com.alibaba.android.rimet");
        m.put("ph.telegra.telegraph", "org.telegram.messenger");
        m.put("net.whatsapp.whatsapp", "com.whatsapp");
        m.put("com.tinyspeck.chatlyio", "com.slack");
        m.put("com.hammerandchisel.discord", "com.discord");
        m.put("com.microsoft.skype.teams", "com.microsoft.teams");
        m.put("us.zoom.videomeetings", "us.zoom.videomeetings");
        // Social & Content
        m.put("com.sina.weibo", "com.sina.weibo");
        m.put("com.ss.iphone.ugc.aweme", "com.ss.android.ugc.aweme");
        m.put("com.xingin.discover", "com.xingin.xhs");
        m.put("tv.danmaku.bilianime", "tv.danmaku.bili");
        m.put("com.zhihu.ios", "com.zhihu.android");
        m.put("com.atebits.tweetie2", "com.twitter.android");
        m.put("com.reddit.reddit", "com.reddit.frontpage");
        m.put("com.google.ios.youtube", "com.google.android.youtube");
        m.put("com.burbn.instagram", "com.instagram.android");
        // Finance & Payments
        m.put("com.alipay.iphoneclient", "com.eg.android.AlipayGphone");
        m.put("com.unionpay.chsp", "com.unionpay");
        m.put("com.cmbchina.mpb", "cmb.pb");
        m.put("com.icbc.iphoneclient", "com.icbc");
        m.put("com.bankcomm.maidanba", "com.bankcomm.Bankcomm");
        m.put("com.boc.bocmbci", "com.chinamworld.bocmbci");
        m.put("com.abchina.ebank", "com.android.bankabc");
        m.put("com.ccb.ccbmobilebank", "com.chinamworld.main");
        // Commerce, Local Life & Travel
        m.put("com.taobao.taobao4iphone", "com.taobao.taobao");
        m.put("com.taobao.fleamarket", "com.taobao.idlefish");
        m.put("com.360buy.jdmobile", "com.jingdong.app.mall");
        m.put("com.xunmeng.pinduoduo", "com.xunmeng.pinduoduo");
        m.put("com.meituan.imeituan", "com.sankuai.meituan");
        m.put("com.meituan.itakeaway", "com.sankuai.meituan.takeoutnew");
        m.put("me.ele.ios.eleme", "me.ele");
        m.put("com.dianping.dpscope", "com.dianping.v1");
        m.put("com.xiaojukeji.didi", "com.sdu.didi.psnger");
        m.put("com.autonavi.amap", "com.autonavi.minimap");
        m.put("com.baidu.map", "com.baidu.BaiduMap");
        m.put("cn.12306.rails12306", "com.MobileTicket");
        m.put("ctrip.com", "ctrip.android.view");
        m.put("com.umetrip.umetrip", "com.umetrip.android.msky.app");
        // Mail, Productivity & Media
        m.put("com.google.gmail", "com.google.android.gm");
        m.put("com.microsoft.office.outlook", "com.microsoft.office.outlook");
        m.put("com.apple.mobilemail", "com.android.email");
        m.put("com.apple.mobilecal", "com.android.calendar");
        m.put("com.netease.cloudmusic", "com.netease.cloudmusic");
        m.put("com.tencent.qqmusic", "com.tencent.qqmusic");
        m.put("com.apple.music", "com.apple.android.music");
        m.put("com.spotify.client", "com.spotify.music");
        m.put("com.openai.chat", "com.openai.chatgpt");
        m.put("com.deepseek.chat", "com.deepseek.chat");
        IOS_TO_ANDROID = Collections.unmodifiableMap(m);
    }

    private AncsPolicy() {
    }

    public static long clampStaleSeconds(long sec) {
        return Math.max(MIN_STALE_SECONDS, Math.min(MAX_STALE_SECONDS, sec));
    }

    public static boolean shouldAcceptAncsSource(int eventId, int eventFlag, boolean suppressPreExisting) {
        if (eventId != ANCS_EVENT_ADDED) {
            return false;
        }
        return !suppressPreExisting || (eventFlag & ANCS_FLAG_PRE_EXISTING) == 0;
    }

    public static boolean isIphoneTarget(int deviceType, String deviceName) {
        if (deviceType == 11) {
            return true;
        }
        return deviceName != null && deviceName.toLowerCase(Locale.US).contains("iphone");
    }

    public static boolean isLoopbackPackage(String pkg, String selfPkg) {
        if (pkg == null || pkg.isEmpty()) {
            return true;
        }
        return TARGET_MILINK.equals(pkg) || (selfPkg != null && selfPkg.equals(pkg));
    }

    public static Set<String> parseBlockedBundles(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> set = new HashSet<>();
        for (String token : raw.split("[,;\\s]+")) {
            String t = token.trim().toLowerCase(Locale.US);
            if (!t.isEmpty()) {
                set.add(t);
            }
        }
        return set;
    }

    public static boolean isBundleBlocked(String appIdentifier, Set<String> blocked) {
        if (appIdentifier == null || appIdentifier.isEmpty() || blocked == null || blocked.isEmpty()) {
            return false;
        }
        return blocked.contains(appIdentifier.trim().toLowerCase(Locale.US));
    }

    public static boolean hasXiaomiNativeAppleIcon(String iosBundleId) {
        if (iosBundleId == null || iosBundleId.isEmpty()) {
            return false;
        }
        return XIAOMI_NATIVE_APPLE_ICONS.contains(iosBundleId.trim().toLowerCase(Locale.US));
    }

    public static String mapToAndroidPackage(String iosBundleId) {
        if (iosBundleId == null || iosBundleId.isEmpty()) {
            return null;
        }
        return IOS_TO_ANDROID.get(iosBundleId.trim().toLowerCase(Locale.US));
    }

    public static int mappedAppCount() {
        return IOS_TO_ANDROID.size();
    }

    /**
     * In-memory SHA-256 LRU deduplication & reconnect stale-repush guard.
     * Never writes notification text to disk.
     */
    public static final class DedupGuard {
        private final int maxEntries;
        private final long ttlMs;
        private final LinkedHashMap<String, Long> seen;

        public DedupGuard() {
            this(DEFAULT_DEDUP_MAX_ENTRIES, DEFAULT_DEDUP_TTL_MS);
        }

        public DedupGuard(int maxEntries, long ttlMs) {
            this.maxEntries = Math.max(16, maxEntries);
            this.ttlMs = Math.max(1_000L, ttlMs);
            this.seen = new LinkedHashMap<String, Long>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > DedupGuard.this.maxEntries;
                }
            };
        }

        public static long parseAncsTimestamp(String raw) {
            if (raw == null) {
                return -1L;
            }
            String s = raw.trim();
            if (s.isEmpty()) {
                return -1L;
            }
            if (s.matches("^\\d{10}$")) {
                return Long.parseLong(s) * 1000L;
            }
            if (s.matches("^\\d{13}$")) {
                return Long.parseLong(s);
            }
            if (s.matches("^\\d{8}T\\d{6}$")) {
                SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US);
                fmt.setLenient(false);
                try {
                    Date d = fmt.parse(s);
                    return d != null ? d.getTime() : -1L;
                } catch (ParseException ignored) {
                    return -1L;
                }
            }
            return -1L;
        }

        public static boolean isStaleReconnectRepush(String dateStr, long nowMs, long maxAgeMs) {
            if (maxAgeMs <= 0L) {
                return false;
            }
            long ts = parseAncsTimestamp(dateStr);
            if (ts <= 0L) {
                return false;
            }
            return (nowMs - ts) > maxAgeMs;
        }

        public static String digest(
                String deviceId,
                String appId,
                String date,
                String title,
                String subtitle,
                String message) {
            String joined = safe(deviceId) + "\0" + safe(appId) + "\0" + safe(date)
                    + "\0" + safe(title) + "\0" + safe(subtitle) + "\0" + safe(message);
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] hash = md.digest(joined.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder(hash.length * 2);
                for (byte b : hash) {
                    sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                    sb.append(Character.forDigit(b & 0xF, 16));
                }
                return sb.toString();
            } catch (NoSuchAlgorithmException e) {
                return Integer.toHexString(joined.hashCode());
            }
        }

        public synchronized boolean checkAndMark(String key, long nowMs) {
            if (key == null || key.isEmpty()) {
                return false;
            }
            Long prev = seen.get(key);
            if (prev != null && (nowMs - prev) < ttlMs) {
                return true;
            }
            seen.put(key, nowMs);
            return false;
        }

        public synchronized int size() {
            return seen.size();
        }

        private static String safe(String s) {
            return s != null ? s : "";
        }
    }
}
