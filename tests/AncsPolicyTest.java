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
        check(AncsPolicy.isLoopbackPackage("com.ooxxcc.hypertweaks", "com.ooxxcc.hypertweaks"), "self loopback blocked");
        check(!AncsPolicy.isLoopbackPackage("com.tencent.mm", "com.ooxxcc.hypertweaks"), "normal app allowed");
        check(AncsPolicy.isIphoneTarget(11, "Phone"), "deviceType 11 recognized as iPhone");
        check(AncsPolicy.isIphoneTarget(0, "iPhone 16 Pro"), "name containing iPhone recognized");
        check(!AncsPolicy.isIphoneTarget(1, "Generic Android Phone"), "non-iPhone rejected");

        Set<String> blocked = AncsPolicy.parseBlockedBundles("com.apple.mobilecal,\n com.apple.reminders");
        check(AncsPolicy.isBundleBlocked("COM.APPLE.MOBILECAL", blocked), "case-insensitive blocklist match");
        check(!AncsPolicy.isBundleBlocked("com.tencent.xin", blocked), "unblocked bundle passes");

        check(AncsPolicy.hasXiaomiNativeAppleIcon("com.apple.MobileSMS"), "native Xiaomi Apple icon detected");
        check(!AncsPolicy.hasXiaomiNativeAppleIcon("com.alipay.iphoneclient"), "third-party iOS app uses local mapper");
        check("com.eg.android.AlipayGphone".equals(AncsPolicy.mapToAndroidPackage("com.alipay.iphoneclient")), "Alipay mapped");
        check("com.ss.android.lark".equals(AncsPolicy.mapToAndroidPackage("com.bytedance.ee.lark")), "Lark mapped");
        check(AncsPolicy.mappedAppCount() >= 45, "mapped app count >= 45");
        check(AncsPolicy.clampStaleSeconds(5L) == 15L, "clamp min stale seconds");
        check(AncsPolicy.clampStaleSeconds(9999L) == 3600L, "clamp max stale seconds");

        System.out.println("AncsPolicyTest OK (" + passed + " checks passed)");
    }
}
