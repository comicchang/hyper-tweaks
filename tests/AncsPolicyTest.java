package com.ooxxcc.hypertweaks.ancs;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Set;

public final class AncsPolicyTest {

    private static int passed = 0;

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAILED: " + msg);
        }
        passed++;
    }

    public static void main(String[] args) {
        check(AncsPolicy.shouldAcceptAncsSource(0, 0, true), "Added + normal flag accepted");
        check(!AncsPolicy.shouldAcceptAncsSource(0, 4, true), "Added + PreExisting suppressed when enabled");
        check(AncsPolicy.shouldAcceptAncsSource(0, 4, false), "Added + PreExisting allowed when disabled");
        check(!AncsPolicy.shouldAcceptAncsSource(1, 0, false), "Modified event rejected");
        check(!AncsPolicy.shouldAcceptAncsSource(2, 0, false), "Removed event rejected");

        long now = System.currentTimeMillis();
        String ancsNow = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).format(new Date(now));
        long parsed = AncsPolicy.DedupGuard.parseAncsTimestamp(ancsNow);
        check(Math.abs(parsed - now) < 2_000L, "ANCS yyyyMMddTHHmmss parsed accurately");
        check(AncsPolicy.DedupGuard.parseAncsTimestamp("1700000000") == 1700000000000L, "10-digit epoch sec");
        check(AncsPolicy.DedupGuard.parseAncsTimestamp("1700000000123") == 1700000000123L, "13-digit epoch ms");
        check(AncsPolicy.DedupGuard.parseAncsTimestamp("invalid") == -1L, "invalid date returns -1");

        String oldDate = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).format(new Date(now - 300_000L));
        String freshDate = new SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).format(new Date(now - 10_000L));
        check(AncsPolicy.DedupGuard.isStaleReconnectRepush(oldDate, now, 90_000L), "stale repush suppressed");
        check(!AncsPolicy.DedupGuard.isStaleReconnectRepush(freshDate, now, 90_000L), "fresh notification allowed");

        AncsPolicy.DedupGuard guard = new AncsPolicy.DedupGuard(16, 60_000L);
        String k1 = AncsPolicy.DedupGuard.digest("dev1", "com.tencent.xin", "20261225T160000", "Hi", "", "Body");
        String k2 = AncsPolicy.DedupGuard.digest("dev1", "com.tencent.xin", "20261225T160001", "Hi", "", "Body");
        check(!k1.equals(k2), "distinct dates produce distinct digests");
        check(!guard.checkAndMark(k1, 1000L), "first arrival passes");
        check(guard.checkAndMark(k1, 30_000L), "duplicate within TTL suppressed");
        check(!guard.checkAndMark(k1, 65_000L), "duplicate after TTL passes");
        for (int i = 0; i < 32; i++) {
            guard.checkAndMark("k-" + i, 70_000L + i);
        }
        check(guard.size() == 16, "LRU bound respected");

        check(AncsPolicy.isLoopbackPackage("com.milink.service", "com.ooxxcc.hypertweaks"), "milink loopback blocked");
        check(AncsPolicy.isLoopbackPackage("com.xiaomi.mirror", "com.ooxxcc.hypertweaks"), "mirror loopback blocked");
        check(AncsPolicy.isLoopbackPackage("com.xiaomi.mi_connect_service", "com.ooxxcc.hypertweaks"), "mi_connect loopback blocked");
        check(AncsPolicy.isLoopbackPackage("android", "com.ooxxcc.hypertweaks"), "android system noise blocked");
        check(AncsPolicy.isLoopbackPackage("com.android.systemui", "com.ooxxcc.hypertweaks"), "systemui noise blocked");
        check(AncsPolicy.isLoopbackPackage("com.ooxxcc.hypertweaks", "com.ooxxcc.hypertweaks"), "self loopback blocked");
        check(!AncsPolicy.isLoopbackPackage("com.tencent.mm", "com.ooxxcc.hypertweaks"), "normal app allowed");

        check(AncsPolicy.isLoopbackNotification("com.other.pkg", "com.ooxxcc.hypertweaks", "ancs_channel", false), "ancs_channel loopback blocked regardless of pkg");
        check(AncsPolicy.isLoopbackNotification("com.other.pkg", "com.ooxxcc.hypertweaks", "default", true), "hyperOs extras marker loopback blocked");
        check(!AncsPolicy.isLoopbackNotification("com.tencent.mm", "com.ooxxcc.hypertweaks", "msg_channel", false), "normal notification passes loopback check");

        check(AncsPolicy.isLoopbackIosBundle("com.xiaomi.hyperConnect"), "iOS HyperConnect loopback blocked");
        check(AncsPolicy.isLoopbackIosBundle("COM.XIAOMI.HYPERCONNECT.NotificationService"), "iOS HyperConnect extension loopback blocked");
        check(AncsPolicy.isLoopbackIosBundle("com.xiaomi.interconnectivity"), "iOS Interconnectivity loopback blocked");
        check(AncsPolicy.isLoopbackIosBundle("com.xiaomi.milink"), "iOS MiLink loopback blocked");
        check(AncsPolicy.isLoopbackIosBundle("com.mi.hyperconnect"), "iOS mi.hyperconnect loopback blocked");
        check(!AncsPolicy.isLoopbackIosBundle("com.xiaomi.smarthome"), "normal Mi Home iOS app allowed");
        check(!AncsPolicy.isLoopbackIosBundle("com.xiaomi.mico"), "normal XiaoAi iOS app allowed");
        check(!AncsPolicy.isLoopbackIosBundle("com.xiaomi.hm.health"), "normal Mi Fitness iOS app allowed");
        check(!AncsPolicy.isLoopbackIosBundle("com.tencent.xin"), "normal WeChat iOS app allowed");

        check(AncsPolicy.isIphoneTarget(11, "Phone"), "deviceType 11 recognized as iPhone");
        check(AncsPolicy.isIphoneTarget(0, "iPhone 16 Pro"), "name containing iPhone recognized");
        check(!AncsPolicy.isIphoneTarget(1, "Generic Android Phone"), "non-iPhone rejected");

        Set<String> blocked = AncsPolicy.parseBlockedBundles("com.apple.mobilecal,\n com.apple.reminders");
        Set<String> allowed = AncsPolicy.parseBlockedBundles("com.tencent.xin, com.apple.mobilesms, com.xiaomi.hyperConnect");
        check(AncsPolicy.isBundleBlocked("COM.APPLE.MOBILECAL", blocked), "case-insensitive blocklist match");
        check(!AncsPolicy.isBundleBlocked("com.tencent.xin", blocked), "unblocked bundle passes");
        check(AncsPolicy.shouldBlockIncomingBundle("com.xiaomi.hyperConnect", blocked), "unified block catches loopback bundle");
        check(AncsPolicy.shouldBlockIncomingBundle("com.apple.mobilecal", blocked), "unified block catches user blocklist");
        check(!AncsPolicy.shouldBlockIncomingBundle("com.tencent.xin", blocked), "unified block allows normal bundle");

        // 入站黑白名单策略（含白名单下依然强拦回环包）
        check(AncsPolicy.normalizeFilterMode("WHITELIST").equals(AncsPolicy.MODE_WHITELIST), "normalize whitelist mode");
        check(AncsPolicy.normalizeFilterMode("unknown").equals(AncsPolicy.MODE_BLACKLIST), "unknown mode defaults to blacklist");
        check(AncsPolicy.shouldAllowIncomingBundle("com.tencent.xin", AncsPolicy.MODE_BLACKLIST, blocked, allowed), "inbound blacklist allows non-blocked");
        check(!AncsPolicy.shouldAllowIncomingBundle("com.apple.mobilecal", AncsPolicy.MODE_BLACKLIST, blocked, allowed), "inbound blacklist blocks listed");
        check(AncsPolicy.shouldAllowIncomingBundle("com.tencent.xin", AncsPolicy.MODE_WHITELIST, blocked, allowed), "inbound whitelist allows listed");
        check(!AncsPolicy.shouldAllowIncomingBundle("com.apple.mobilemail", AncsPolicy.MODE_WHITELIST, blocked, allowed), "inbound whitelist blocks unlisted");
        check(!AncsPolicy.shouldAllowIncomingBundle("com.xiaomi.hyperConnect", AncsPolicy.MODE_WHITELIST, blocked, allowed), "inbound whitelist still blocks loopback bundle");

        // 出站黑白名单策略（大小写不敏感 + 回环免疫）
        Set<String> outBlocked = AncsPolicy.parseBlockedBundles("com.taobao.taobao, com.eg.android.AlipayGphone");
        Set<String> outAllowed = AncsPolicy.parseBlockedBundles("com.tencent.mm, com.milink.service");
        check(AncsPolicy.shouldAllowOutgoingPackage("com.tencent.mm", "com.ooxxcc.hypertweaks", AncsPolicy.MODE_BLACKLIST, outBlocked, outAllowed), "outbound blacklist allows normal");
        check(!AncsPolicy.shouldAllowOutgoingPackage("com.eg.android.AlipayGphone", "com.ooxxcc.hypertweaks", AncsPolicy.MODE_BLACKLIST, outBlocked, outAllowed), "outbound blacklist blocks mixed-case pkg");
        check(AncsPolicy.shouldAllowOutgoingPackage("com.tencent.mm", "com.ooxxcc.hypertweaks", AncsPolicy.MODE_WHITELIST, outBlocked, outAllowed), "outbound whitelist allows listed");
        check(!AncsPolicy.shouldAllowOutgoingPackage("com.taobao.taobao", "com.ooxxcc.hypertweaks", AncsPolicy.MODE_WHITELIST, outBlocked, outAllowed), "outbound whitelist blocks unlisted");
        check(!AncsPolicy.shouldAllowOutgoingPackage("com.milink.service", "com.ooxxcc.hypertweaks", AncsPolicy.MODE_WHITELIST, outBlocked, outAllowed), "outbound whitelist still blocks milink loopback");
        check(AncsPolicy.commonIosPresets().length >= 30, "common iOS presets populated");
        check("a\nb".equals(AncsPolicy.formatTokenLines(AncsPolicy.parseBlockedBundles("b, a"))), "formatTokenLines sorted");

        check(AncsPolicy.hasXiaomiNativeAppleIcon("com.apple.MobileSMS"), "native Xiaomi Apple icon detected");
        check(!AncsPolicy.hasXiaomiNativeAppleIcon("com.alipay.iphoneclient"), "third-party iOS app uses local mapper");
        check("com.eg.android.AlipayGphone".equals(AncsPolicy.mapToAndroidPackage("com.alipay.iphoneclient")), "Alipay mapped");
        check("com.ss.android.lark".equals(AncsPolicy.mapToAndroidPackage("com.bytedance.ee.lark")), "Lark mapped");
        check("com.smile.gifmaker".equals(AncsPolicy.mapToAndroidPackage("com.jiangjia.gif")), "Kuaishou mapped");
        check("org.thoughtcrime.securesms".equals(AncsPolicy.mapToAndroidPackage("org.whispersystems.signal")), "Signal mapped");
        check("com.google.android.apps.maps".equals(AncsPolicy.mapToAndroidPackage("com.google.Maps")), "Google Maps mapped");
        check("com.Slack".equals(AncsPolicy.mapToAndroidPackage("com.tinyspeck.chatlyio")), "Slack package exact case");
        check(AncsPolicy.mappedAppCount() >= 70, "mapped app count >= 70");

        AncsPolicy.BadgeSpec b1 = AncsPolicy.deriveOfflineBadge("com.notion.id");
        AncsPolicy.BadgeSpec b2 = AncsPolicy.deriveOfflineBadge("COM.NOTION.ID");
        check("No".equals(b1.label) && b1.bgColor == b2.bgColor, "Notion badge deterministic");
        AncsPolicy.BadgeSpec bRem = AncsPolicy.deriveOfflineBadge("com.apple.reminders");
        check("Re".equals(bRem.label), "Reminders badge label");
        AncsPolicy.BadgeSpec bMail = AncsPolicy.deriveOfflineBadge("com.apple.mobilemail");
        check("Ma".equals(bMail.label), "MobileMail strips mobile prefix");
        AncsPolicy.BadgeSpec bEmpty = AncsPolicy.deriveOfflineBadge("");
        check("iO".equals(bEmpty.label), "empty bundle fallback badge");

        check(AncsPolicy.clampStaleSeconds(5L) == 15L, "clamp min stale seconds");
        check(AncsPolicy.clampStaleSeconds(9999L) == 3600L, "clamp max stale seconds");

        System.out.println("AncsPolicyTest OK (" + passed + " checks passed)");
    }
}
