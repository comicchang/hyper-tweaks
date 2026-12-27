package com.ooxxcc.hypertweaks.carwith;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * CarWithAllApps 纯 Java 策略层（UI 与 Hook 共享的单一真源）。
 *
 * 负责：
 * 1. 银行/金融类应用识别（防止在默认全选模式下误投屏敏感金融应用到车机）；
 * 2. 配置集合哨兵编解码（空集=全选，单元素 NONE_SENTINEL=全清）；
 * 3. 与安装集合无关的稳定合成 App ID 分配（避免增删应用导致车机映射漂移）；
 * 4. 跨进程包名格式校验。
 */
public final class AppFilterPolicy {

    /** enabled_apps 哨兵：单元素表示 UI 全部取消勾选。 */
    public static final String NONE_SENTINEL = "com.ooxxcc.hypertweaks.carwith.none";

    public static final String KEY_FILTER_MODE = "filter_mode";
    public static final String KEY_BLOCKED_APPS = "blocked_apps";
    public static final String MODE_WHITELIST = "whitelist";
    public static final String MODE_BLACKLIST = "blacklist";

    public static final int SYNTHETIC_APP_ID_BASE = 2000;
    public static final int SYNTHETIC_APP_ID_SPAN = 28000;

    // 精确包名匹配的金融/支付/航旅敏感应用
    private static final String[] FINANCE_PACKAGES = {
            "cmb.pb",
            "com.android.bankabc",
            "com.icbc",
            "com.icbc.elife",
            "com.icbc.icbcasia",
            "com.chinamworld.bocmbci",
            "com.cib.cibmb",
            "com.cgbchina.xpt",
            "com.cs_credit_bank",
            "com.ecitic.bank.mobile",
            "com.webank.wemoney",
            "com.zhongan.ibank",
            "com.airstarbank.mobilebanking",
            "hk.com.hsbc.hsbchkmobilebanking",
            "com.livibank.hk",
            "com.unionpay",
            "com.mipay.wallet",
            "hk.alipay.wallet",
            "com.eg.android.AlipayGphone",
            "com.umetrip.android.msky.app",
    };

    // 无歧义子串关键词（匹配包名或应用名）
    private static final String[] FINANCE_SUBSTRING_KEYWORDS = {
            "bank", "bankabc", "icbc", "unionpay", "finance", "wemoney",
            "zhongan", "airstar", "hsbc", "livibank", "jrapp", "alipay",
            "mipay", "paypal", "wechatpay", "longbridge",
            "钱包", "证券", "长桥", "银行",
    };

    // 短缩写仅按包名分段（. / _ / -）精确匹配，避免误杀 ABC News / display 等普通应用
    private static final String[] FINANCE_PKG_TOKENS = {
            "cmb", "boc", "cib", "ceb", "psbc", "pay", "wallet",
    };

    private AppFilterPolicy() {
    }

    /** 判断指定应用是否属于需默认隐藏且禁止合成投屏的金融/银行类应用。 */
    public static boolean isFinanceApp(String pkg, String label) {
        String p = pkg == null ? "" : pkg.toLowerCase(Locale.ROOT);
        String l = label == null ? "" : label.toLowerCase(Locale.ROOT);
        for (String known : FINANCE_PACKAGES) {
            if (p.equals(known)) {
                return true;
            }
        }
        for (String kw : FINANCE_SUBSTRING_KEYWORDS) {
            if (p.contains(kw) || l.contains(kw)) {
                return true;
            }
        }
        if (!p.isEmpty()) {
            String[] segments = p.split("[._-]");
            for (String seg : segments) {
                for (String token : FINANCE_PKG_TOKENS) {
                    if (seg.equals(token)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 解码持久化的 enabled_apps 集合：
     * - null 或空集 => 返回 null（代表不限制，除金融应用外全部允许）
     * - 仅含 NONE_SENTINEL => 返回空集（代表全部取消）
     * - 其他 => 返回不可变包名集合
     */
    public static Set<String> decodeEnabledApps(Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Set<String> clean = new HashSet<>();
        for (String s : raw) {
            if (s != null && !s.isEmpty()) {
                clean.add(s);
            }
        }
        if (clean.isEmpty()) {
            return null;
        }
        if (clean.size() == 1 && clean.contains(NONE_SENTINEL)) {
            return Collections.emptySet();
        }
        clean.remove(NONE_SENTINEL);
        return Collections.unmodifiableSet(clean);
    }

    /** 编码 UI 勾选状态为持久化集合（与既有 SharedPreferences 契约保持 100% 兼容）。 */
    public static Set<String> encodeEnabledApps(Set<String> checked, boolean anyUnchecked) {
        Set<String> out = new HashSet<>();
        if (checked == null || checked.isEmpty()) {
            out.add(NONE_SENTINEL);
            return out;
        }
        if (!anyUnchecked) {
            // 空集代表“全部可见非金融应用已勾选”
            return out;
        }
        out.addAll(checked);
        return out;
    }

    /**
     * 为包名分配稳定的合成 App ID（位于 [2000, 30000) 区间）。
     * 基于包名确定性哈希 + 线性探测去重，不因其他应用增删而漂移。
     */
    public static int allocateStableAppId(String pkg, Set<Integer> usedIds) {
        int hash = pkg == null ? 0 : pkg.hashCode();
        int baseOffset = Math.floorMod(hash, SYNTHETIC_APP_ID_SPAN);
        for (int probe = 0; probe < SYNTHETIC_APP_ID_SPAN; probe++) {
            int candidate = SYNTHETIC_APP_ID_BASE + ((baseOffset + probe) % SYNTHETIC_APP_ID_SPAN);
            if (usedIds == null || usedIds.add(candidate)) {
                return candidate;
            }
        }
        return SYNTHETIC_APP_ID_BASE + baseOffset;
    }

    /** 规范化过滤模式，默认沿用白名单模式保持与历史配置完全兼容。 */
    public static String normalizeFilterMode(String raw) {
        if (raw != null && MODE_BLACKLIST.equalsIgnoreCase(raw.trim())) {
            return MODE_BLACKLIST;
        }
        return MODE_WHITELIST;
    }

    public static boolean isBlacklistMode(String mode) {
        return MODE_BLACKLIST.equals(normalizeFilterMode(mode));
    }

    /** 解码黑名单包名集合（null 或空集表示不屏蔽任何非金融应用）。 */
    public static Set<String> decodeBlockedApps(Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> clean = new HashSet<>();
        for (String s : raw) {
            if (s != null && !s.isEmpty() && !NONE_SENTINEL.equals(s)) {
                clean.add(s);
            }
        }
        return clean.isEmpty() ? Collections.<String>emptySet() : Collections.unmodifiableSet(clean);
    }

    /**
     * 统一判定指定应用是否应合成加入 CarWith 投屏列表：
     * - 金融/银行类应用在任何模式下均禁止自动合成投屏；
     * - 黑名单模式：除 blockedApps 外全部放行（新安装应用自动放行）；
     * - 白名单模式：enabledApps==null 表示全选放行，否则仅放行已勾选包名。
     */
    public static boolean shouldAllowSyntheticApp(
            String pkg,
            String label,
            String mode,
            Set<String> enabledApps,
            Set<String> blockedApps) {
        if (pkg == null || pkg.isEmpty() || isFinanceApp(pkg, label)) {
            return false;
        }
        if (isBlacklistMode(mode)) {
            return blockedApps == null || !blockedApps.contains(pkg);
        }
        return enabledApps == null || enabledApps.contains(pkg);
    }

    /** 校验跨进程传入的 Android 包名是否合法（防止异常/超长字符串污染快照）。 */
    public static boolean isValidPackageName(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.length() > 255) {
            return false;
        }
        if (pkg.charAt(0) == '.' || pkg.charAt(pkg.length() - 1) == '.' || pkg.indexOf('.') < 0) {
            return false;
        }
        for (int i = 0; i < pkg.length(); i++) {
            char c = pkg.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
