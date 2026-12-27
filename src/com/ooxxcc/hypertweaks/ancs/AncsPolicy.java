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
    public static final String KEY_INBOUND_MODE = "inbound_filter_mode";
    public static final String KEY_BLOCKED_BUNDLES = "blocked_bundles";
    public static final String KEY_ALLOWED_BUNDLES = "allowed_bundles";
    public static final String KEY_OUTBOUND_MODE = "outbound_filter_mode";
    public static final String KEY_OUTBOUND_BLOCKED_PKGS = "outbound_blocked_pkgs";
    public static final String KEY_OUTBOUND_ALLOWED_PKGS = "outbound_allowed_pkgs";

    public static final String MODE_BLACKLIST = "blacklist";
    public static final String MODE_WHITELIST = "whitelist";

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
    /** 小米 ANCS 同步通知在本机落盘的专属通知渠道与 extras 标记（用于零死角阻断 iOS → 小米 → iOS 回环）。 */
    public static final String ANCS_NOTIFICATION_CHANNEL_ID = "ancs_channel";
    public static final String EXTRA_HYPEROS_CATEGORY = "hyperOs.category";
    public static final String EXTRA_HYPEROS_CATEGORY_MSG = "hyperOs_msg";
    public static final String EXTRA_HYPEROS_PACKAGE_NAME = "hyperOs.packageName";

    private static final String[] LOOPBACK_ANDROID_PKGS = {
            TARGET_MILINK,
            "com.xiaomi.mi_connect_service",
            "com.xiaomi.mirror",
            "android",
            "com.android.systemui"
    };
    /** iOS 侧小米互联服务及衍生包名前缀：用于阻断 小米 → iPhone → ANCS 回环回本机。 */
    private static final String[] LOOPBACK_IOS_BUNDLE_PREFIXES = {
            "com.xiaomi.hyperconnect",
            "com.xiaomi.interconnectivity",
            "com.xiaomi.interconnect",
            "com.xiaomi.milink",
            "com.xiaomi.miplay",
            "com.mi.hyperconnect",
            "com.mi.interconnectivity"
    };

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
        m.put("com.larksuite.suite", "com.larksuite.suite");
        m.put("com.alibaba.dingtalk", "com.alibaba.android.rimet");
        m.put("com.laiwang.dingtalk", "com.alibaba.android.rimet");
        m.put("ph.telegra.telegraph", "org.telegram.messenger");
        m.put("net.whatsapp.whatsapp", "com.whatsapp");
        m.put("org.whispersystems.signal", "org.thoughtcrime.securesms");
        m.put("jp.naver.line", "jp.naver.line.android");
        m.put("com.tinyspeck.chatlyio", "com.Slack");
        m.put("com.hammerandchisel.discord", "com.discord");
        m.put("com.microsoft.skype.teams", "com.microsoft.teams");
        m.put("us.zoom.videomeetings", "us.zoom.videomeetings");
        // Social & Content
        m.put("com.sina.weibo", "com.sina.weibo");
        m.put("com.ss.iphone.ugc.aweme", "com.ss.android.ugc.aweme");
        m.put("com.jiangjia.gif", "com.smile.gifmaker");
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
        m.put("cmb.pb", "cmb.pb");
        m.put("com.icbc.iphoneclient", "com.icbc");
        m.put("com.bankcomm.maidanba", "com.bankcomm.Bankcomm");
        m.put("com.boc.bocmbci", "com.chinamworld.bocmbci");
        m.put("com.abchina.ebank", "com.android.bankabc");
        m.put("com.bankabc.iphonerelease", "com.android.bankabc");
        m.put("com.ccb.ccbmobilebank", "com.chinamworld.main");
        m.put("com.ccb.ccbdemo", "com.chinamworld.main");
        // Commerce, Local Life & Travel
        m.put("com.taobao.taobao4iphone", "com.taobao.taobao");
        m.put("com.tmall.tmalliphone", "com.tmall.wireless");
        m.put("com.taobao.fleamarket", "com.taobao.idlefish");
        m.put("com.cainiao.cnwireless", "com.cainiao.wireless");
        m.put("com.sf-express.waybill", "com.sf.activity");
        m.put("com.360buy.jdmobile", "com.jingdong.app.mall");
        m.put("com.xunmeng.pinduoduo", "com.xunmeng.pinduoduo");
        m.put("com.meituan.imeituan", "com.sankuai.meituan");
        m.put("com.meituan.itakeaway", "com.sankuai.meituan.takeoutnew");
        m.put("me.ele.ios.eleme", "me.ele");
        m.put("com.dianping.dpscope", "com.dianping.v1");
        m.put("com.xiaojukeji.didi", "com.sdu.didi.psnger");
        m.put("com.ubercab.uberclient", "com.ubercab");
        m.put("com.autonavi.amap", "com.autonavi.minimap");
        m.put("com.baidu.map", "com.baidu.BaiduMap");
        m.put("com.google.maps", "com.google.android.apps.maps");
        m.put("cn.12306.rails12306", "com.MobileTicket");
        m.put("ctrip.com", "ctrip.android.view");
        m.put("com.umetrip.umetrip", "com.umetrip.android.msky.app");
        // Mail, Productivity, Media & Apple Built-in Fallbacks
        m.put("com.google.gmail", "com.google.android.gm");
        m.put("com.microsoft.office.outlook", "com.microsoft.office.outlook");
        m.put("com.tencent.qqmail", "com.tencent.androidqqmail");
        m.put("com.apple.mobilemail", "com.android.email");
        m.put("com.apple.mobilecal", "com.android.calendar");
        m.put("com.apple.facetime", "com.android.contacts");
        m.put("com.apple.reminders", "com.miui.notes");
        m.put("com.apple.mobilenotes", "com.miui.notes");
        m.put("com.apple.mobileslideshow", "com.miui.gallery");
        m.put("com.apple.findmy", "com.miui.cloudservice");
        m.put("com.apple.passbook", "com.mipay.wallet");
        m.put("com.apple.appstore", "com.xiaomi.market");
        m.put("com.apple.mobiletimer", "com.android.deskclock");
        m.put("com.apple.weather", "com.miui.weather2");
        m.put("com.netease.cloudmusic", "com.netease.cloudmusic");
        m.put("com.tencent.qqmusic", "com.tencent.qqmusic");
        m.put("com.apple.music", "com.apple.android.music");
        m.put("com.spotify.client", "com.spotify.music");
        m.put("com.openai.chat", "com.openai.chatgpt");
        m.put("com.deepseek.chat", "com.deepseek.chat");
        IOS_TO_ANDROID = Collections.unmodifiableMap(m);
    }

    /** 离线首字母徽标调色板（高对比度、无刺眼纯色，按 bundleId 哈希稳定取色）。 */
    private static final int[] BADGE_PALETTE = {
            0xFF2563EB, 0xFF0891B2, 0xFF059669, 0xFFD97706,
            0xFFDC2626, 0xFF7C3AED, 0xFFDB2777, 0xFF4F46E5,
            0xFF0D9488, 0xFFEA580C, 0xFF0284C7, 0xFF65A30D
    };

    private static final Set<String> GENERIC_BUNDLE_SEGMENTS = new HashSet<>();

    static {
        String[] generic = {
                "com", "net", "org", "io", "cn", "co", "me", "jp", "uk", "de", "ph", "tv", "app",
                "ios", "iphone", "ipad", "apple", "mobile", "client", "release", "official",
                "global", "prod", "main", "id", "suite", "discover", "ugc"
        };
        Collections.addAll(GENERIC_BUNDLE_SEGMENTS, generic);
    }

    /** 离线彩色首字母徽标规格（当本机未安装对应安卓应用时用于离线绘制图标）。 */
    public static final class BadgeSpec {
        public final String label;
        public final int bgColor;

        public BadgeSpec(String label, int bgColor) {
            this.label = label;
            this.bgColor = bgColor;
        }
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

    /** 常用 iOS 应用预设项（供界面快捷勾选入站黑白名单，不依赖联网查询）。 */
    public static final class IosAppPreset {
        public final String label;
        public final String bundleId;

        public IosAppPreset(String label, String bundleId) {
            this.label = label;
            this.bundleId = bundleId;
        }
    }

    private static final IosAppPreset[] COMMON_IOS_PRESETS = {
            new IosAppPreset("电话", "com.apple.mobilephone"),
            new IosAppPreset("信息 (SMS/iMessage)", "com.apple.mobilesms"),
            new IosAppPreset("微信", "com.tencent.xin"),
            new IosAppPreset("QQ", "com.tencent.mqq"),
            new IosAppPreset("企业微信", "com.tencent.ww"),
            new IosAppPreset("飞书", "com.bytedance.ee.lark"),
            new IosAppPreset("钉钉", "com.laiwang.dingtalk"),
            new IosAppPreset("Telegram", "ph.telegra.telegraph"),
            new IosAppPreset("WhatsApp", "net.whatsapp.whatsapp"),
            new IosAppPreset("Discord", "com.hammerandchisel.discord"),
            new IosAppPreset("Slack", "com.tinyspeck.chatlyio"),
            new IosAppPreset("Teams", "com.microsoft.skype.teams"),
            new IosAppPreset("支付宝", "com.alipay.iphoneclient"),
            new IosAppPreset("招商银行", "com.cmbchina.mpb"),
            new IosAppPreset("淘宝", "com.taobao.taobao4iphone"),
            new IosAppPreset("闲鱼", "com.taobao.fleamarket"),
            new IosAppPreset("京东", "com.360buy.jdmobile"),
            new IosAppPreset("拼多多", "com.xunmeng.pinduoduo"),
            new IosAppPreset("美团", "com.meituan.imeituan"),
            new IosAppPreset("美团外卖", "com.meituan.itakeaway"),
            new IosAppPreset("饿了么", "me.ele.ios.eleme"),
            new IosAppPreset("菜鸟", "com.cainiao.cnwireless"),
            new IosAppPreset("顺丰速运", "com.sf-express.waybill"),
            new IosAppPreset("小红书", "com.xingin.discover"),
            new IosAppPreset("微博", "com.sina.weibo"),
            new IosAppPreset("抖音", "com.ss.iphone.ugc.aweme"),
            new IosAppPreset("哔哩哔哩", "tv.danmaku.bilianime"),
            new IosAppPreset("知乎", "com.zhihu.ios"),
            new IosAppPreset("X (Twitter)", "com.atebits.tweetie2"),
            new IosAppPreset("Apple 邮件", "com.apple.mobilemail"),
            new IosAppPreset("Gmail", "com.google.gmail"),
            new IosAppPreset("Outlook", "com.microsoft.office.outlook"),
            new IosAppPreset("QQ 邮箱", "com.tencent.qqmail"),
            new IosAppPreset("Apple 日历", "com.apple.mobilecal"),
            new IosAppPreset("Apple 提醒事项", "com.apple.reminders"),
            new IosAppPreset("Apple 钱包", "com.apple.passbook"),
            new IosAppPreset("查找 (Find My)", "com.apple.findmy"),
            new IosAppPreset("滴滴出行", "com.xiaojukeji.didi"),
            new IosAppPreset("铁路 12306", "cn.12306.rails12306"),
            new IosAppPreset("航旅纵横", "com.umetrip.umetrip"),
            new IosAppPreset("ChatGPT", "com.openai.chat"),
            new IosAppPreset("DeepSeek", "com.deepseek.chat")
    };

    public static IosAppPreset[] commonIosPresets() {
        return COMMON_IOS_PRESETS.clone();
    }

    public static String normalizeFilterMode(String raw) {
        if (raw != null && MODE_WHITELIST.equalsIgnoreCase(raw.trim())) {
            return MODE_WHITELIST;
        }
        return MODE_BLACKLIST;
    }

    public static boolean isWhitelistMode(String mode) {
        return MODE_WHITELIST.equals(normalizeFilterMode(mode));
    }

    public static boolean isLoopbackPackage(String pkg, String selfPkg) {
        if (pkg == null || pkg.isEmpty()) {
            return true;
        }
        String norm = pkg.trim().toLowerCase(Locale.US);
        if (norm.isEmpty()) {
            return true;
        }
        if (selfPkg != null && norm.equals(selfPkg.trim().toLowerCase(Locale.US))) {
            return true;
        }
        for (String loopbackPkg : LOOPBACK_ANDROID_PKGS) {
            if (loopbackPkg.equals(norm)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 基于包名、通知渠道与 HyperOS 跨端 extras 标记综合判定出站通知是否属于回环通知（阻断 iOS → 小米 → iOS/其他设备）。
     */
    public static boolean isLoopbackNotification(
            String pkg,
            String selfPkg,
            String channelId,
            boolean hasHyperOsMarker) {
        if (hasHyperOsMarker) {
            return true;
        }
        if (channelId != null && ANCS_NOTIFICATION_CHANNEL_ID.equalsIgnoreCase(channelId.trim())) {
            return true;
        }
        return isLoopbackPackage(pkg, selfPkg);
    }

    /** 判断 iOS Bundle ID 是否属于小米互联服务自身（含扩展后缀），防止出站通知经 ANCS 回环同步回小米手机。 */
    public static boolean isLoopbackIosBundle(String appIdentifier) {
        if (appIdentifier == null) {
            return false;
        }
        String norm = appIdentifier.trim().toLowerCase(Locale.US);
        if (norm.isEmpty()) {
            return false;
        }
        for (String prefix : LOOPBACK_IOS_BUNDLE_PREFIXES) {
            if (norm.equals(prefix) || norm.startsWith(prefix + ".")) {
                return true;
            }
        }
        return false;
    }

    /** 兼容旧调用：黑名单模式下的入站拦截判定。 */
    public static boolean shouldBlockIncomingBundle(String appIdentifier, Set<String> blocked) {
        return !shouldAllowIncomingBundle(appIdentifier, MODE_BLACKLIST, blocked, Collections.<String>emptySet());
    }

    /**
     * 入站（iPhone → 小米）统一黑白名单判定：
     * - 内置小米互联服务回环包在任何模式下均强制拦截；
     * - 白名单模式：仅放行 allowed 集合中的 iOS Bundle ID；
     * - 黑名单模式：放行除 blocked 集合外的 iOS Bundle ID。
     */
    public static boolean shouldAllowIncomingBundle(
            String appIdentifier,
            String mode,
            Set<String> blocked,
            Set<String> allowed) {
        if (appIdentifier == null || appIdentifier.trim().isEmpty()) {
            return false;
        }
        if (isLoopbackIosBundle(appIdentifier)) {
            return false;
        }
        if (isWhitelistMode(mode)) {
            return isBundleBlocked(appIdentifier, allowed);
        }
        return !isBundleBlocked(appIdentifier, blocked);
    }

    /**
     * 出站（小米 → iPhone）统一黑白名单判定：
     * - 内置 com.milink.service / 跨屏协同 / 模块自身包在任何模式下均强制拦截；
     * - 白名单模式：仅放行 allowed 集合中的安卓包名；
     * - 黑名单模式：放行除 blocked 集合外的安卓包名。
     */
    public static boolean shouldAllowOutgoingPackage(
            String androidPkg,
            String selfPkg,
            String mode,
            Set<String> blocked,
            Set<String> allowed) {
        if (isLoopbackPackage(androidPkg, selfPkg)) {
            return false;
        }
        if (isWhitelistMode(mode)) {
            return isBundleBlocked(androidPkg, allowed);
        }
        return !isBundleBlocked(androidPkg, blocked);
    }

    /** 将字符串集合格式化为换行分隔文本，便于界面输入框展示与持久保存。 */
    public static String formatTokenLines(Set<String> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return "";
        }
        java.util.List<String> sorted = new java.util.ArrayList<>(tokens);
        Collections.sort(sorted);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sorted.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(sorted.get(i));
        }
        return sb.toString();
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
     * 基于 iOS Bundle ID 离线推导确定性彩色首字母徽标（如 com.notion.id -> "NO"，com.apple.reminders -> "RE"）。
     * 零网络请求，同一 Bundle ID 始终映射为固定配色与标签。
     */
    public static BadgeSpec deriveOfflineBadge(String iosBundleId) {
        String norm = iosBundleId == null ? "" : iosBundleId.trim().toLowerCase(Locale.US);
        if (norm.isEmpty()) {
            return new BadgeSpec("iO", BADGE_PALETTE[0]);
        }
        String[] parts = norm.split("[._-]+");
        String picked = "";
        for (int i = parts.length - 1; i >= 0; i--) {
            String seg = parts[i];
            if (seg.isEmpty() || GENERIC_BUNDLE_SEGMENTS.contains(seg)) continue;
            if (seg.startsWith("mobile") && seg.length() > 6) {
                seg = seg.substring(6);
            }
            picked = seg;
            break;
        }
        if (picked.isEmpty()) {
            for (int i = parts.length - 1; i >= 0; i--) {
                if (!parts[i].isEmpty()) {
                    picked = parts[i];
                    break;
                }
            }
        }
        StringBuilder alnum = new StringBuilder();
        for (int i = 0; i < picked.length(); i++) {
            char c = picked.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                alnum.append(c);
            }
        }
        String clean = alnum.toString();
        String label;
        if (clean.isEmpty()) {
            label = "iO";
        } else if (clean.length() == 1) {
            label = clean.toUpperCase(Locale.US);
        } else {
            label = Character.toUpperCase(clean.charAt(0)) + clean.substring(1, 2);
        }
        int hash = 0x811c9dc5;
        for (int i = 0; i < norm.length(); i++) {
            hash ^= norm.charAt(i);
            hash *= 0x01000193;
        }
        int color = BADGE_PALETTE[(hash & 0x7fffffff) % BADGE_PALETTE.length];
        return new BadgeSpec(label, color);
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
