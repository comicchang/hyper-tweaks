package com.ooxxcc.hypertweaks.carwith;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * AppFilterPolicy 纯 Java 回归测试：金融过滤、哨兵编解码、稳定 App ID 与包名校验。
 */
public final class AppFilterPolicyTest {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        // 1. 金融类应用识别（无误杀）
        check(AppFilterPolicy.isFinanceApp("com.android.bankabc", "中国农业银行"), "bankabc");
        check(AppFilterPolicy.isFinanceApp("hk.com.hsbc.hsbchkmobilebanking", "HSBC HK"), "hsbc");
        check(AppFilterPolicy.isFinanceApp("com.eg.android.AlipayGphone", "支付宝"), "alipay");
        check(AppFilterPolicy.isFinanceApp("com.chinamworld.bocmbci", "中国银行"), "boc");
        check(AppFilterPolicy.isFinanceApp("com.example.cmb.app", "招商"), "cmb token");
        check(!AppFilterPolicy.isFinanceApp("com.abc.news", "ABC News"), "ABC News must NOT be false-positive");
        check(!AppFilterPolicy.isFinanceApp("com.google.android.apps.maps", "Google Maps"), "Maps allowed");
        check(!AppFilterPolicy.isFinanceApp("com.example.display.tool", "Display Tool"), "display must NOT match pay");
        check(!AppFilterPolicy.isFinanceApp("com.nianticproject.ingress", "Ingress"), "Ingress allowed");

        // 2. 哨兵编解码（空集=全选，NONE_SENTINEL=全清）
        check(AppFilterPolicy.decodeEnabledApps(null) == null, "null => unrestricted");
        check(AppFilterPolicy.decodeEnabledApps(Collections.<String>emptySet()) == null, "empty => unrestricted");
        Set<String> noneSet = Collections.singleton(AppFilterPolicy.NONE_SENTINEL);
        Set<String> decodedNone = AppFilterPolicy.decodeEnabledApps(noneSet);
        check(decodedNone != null && decodedNone.isEmpty(), "sentinel => none");

        Set<String> partial = new HashSet<>(Arrays.asList("com.a.one", "com.b.two"));
        Set<String> decodedPartial = AppFilterPolicy.decodeEnabledApps(partial);
        check(decodedPartial != null && decodedPartial.size() == 2 && decodedPartial.contains("com.a.one"),
                "partial preserved");

        Set<String> encodedNone = AppFilterPolicy.encodeEnabledApps(Collections.<String>emptySet(), true);
        check(encodedNone.size() == 1 && encodedNone.contains(AppFilterPolicy.NONE_SENTINEL), "encode none");
        Set<String> encodedAll = AppFilterPolicy.encodeEnabledApps(partial, false);
        check(encodedAll.isEmpty(), "encode all => empty");
        Set<String> encodedSome = AppFilterPolicy.encodeEnabledApps(partial, true);
        check(encodedSome.equals(partial), "encode partial");

        // 3. 稳定 App ID：不受其他包增删影响
        Set<Integer> used1 = new HashSet<>();
        int idB1 = AppFilterPolicy.allocateStableAppId("com.example.beta", used1);
        Set<Integer> used2 = new HashSet<>();
        int idA2 = AppFilterPolicy.allocateStableAppId("com.example.alpha", used2);
        int idB2 = AppFilterPolicy.allocateStableAppId("com.example.beta", used2);
        check(idB1 == idB2, "beta appId must stay stable across alpha install: " + idB1 + " vs " + idB2);
        check(idA2 != idB2, "distinct packages must get distinct IDs");
        check(idA2 >= AppFilterPolicy.SYNTHETIC_APP_ID_BASE && idB2 >= AppFilterPolicy.SYNTHETIC_APP_ID_BASE,
                "IDs must be >= base");

        // 4. 黑白名单模式切换与统一判定
        check(AppFilterPolicy.normalizeFilterMode("BLACKLIST").equals(AppFilterPolicy.MODE_BLACKLIST), "normalize blacklist");
        check(AppFilterPolicy.normalizeFilterMode("other").equals(AppFilterPolicy.MODE_WHITELIST), "unknown defaults to whitelist");
        Set<String> blocked = AppFilterPolicy.decodeBlockedApps(new HashSet<>(Arrays.asList("com.game.heavy", AppFilterPolicy.NONE_SENTINEL)));
        check(blocked.size() == 1 && blocked.contains("com.game.heavy"), "decodeBlockedApps strips sentinel");
        check(AppFilterPolicy.shouldAllowSyntheticApp("com.new.app", "新应用", AppFilterPolicy.MODE_BLACKLIST, Collections.<String>emptySet(), blocked),
                "blacklist mode allows newly installed app");
        check(!AppFilterPolicy.shouldAllowSyntheticApp("com.game.heavy", "大型游戏", AppFilterPolicy.MODE_BLACKLIST, null, blocked),
                "blacklist mode blocks listed app");
        check(!AppFilterPolicy.shouldAllowSyntheticApp("com.eg.android.AlipayGphone", "支付宝", AppFilterPolicy.MODE_BLACKLIST, null, Collections.<String>emptySet()),
                "blacklist mode still blocks finance app");
        check(AppFilterPolicy.shouldAllowSyntheticApp("com.a.one", "App One", AppFilterPolicy.MODE_WHITELIST, decodedPartial, blocked),
                "whitelist mode allows listed app");
        check(!AppFilterPolicy.shouldAllowSyntheticApp("com.new.app", "新应用", AppFilterPolicy.MODE_WHITELIST, decodedPartial, Collections.<String>emptySet()),
                "whitelist mode rejects unlisted app");
        check(AppFilterPolicy.shouldAllowSyntheticApp("com.new.app", "新应用", AppFilterPolicy.MODE_WHITELIST, null, blocked),
                "whitelist unrestricted (null) allows non-finance app");

        // 5. 包名校验
        check(AppFilterPolicy.isValidPackageName("com.miui.carlink"), "valid pkg");
        check(!AppFilterPolicy.isValidPackageName(""), "empty pkg");
        check(!AppFilterPolicy.isValidPackageName("nodot"), "no dot pkg");
        check(!AppFilterPolicy.isValidPackageName(".leading.dot"), "leading dot");
        check(!AppFilterPolicy.isValidPackageName("bad;pkg.name"), "bad chars");

        System.out.println("AppFilterPolicyTest: ALL PASSED");
    }
}
