package com.ooxxcc.hypertweaks;

import com.ooxxcc.hypertweaks.ancs.AncsBridgeHook;
import com.ooxxcc.hypertweaks.carwith.CarWithHook;
import com.ooxxcc.hypertweaks.nfc.NfcCycleHook;
import com.ooxxcc.hypertweaks.search.SearchPlusHook;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * HyperTweaks 统一 Xposed 入口，按宿主包名严格隔离分发：
 * - com.miui.carlink          -> CarWithHook（全应用投屏解锁）
 * - com.android.quicksearchbox -> SearchPlusHook（Google 搜索直达 + 本地智能排序）
 * - com.android.nfc / com.miui.tsmclient -> NfcCycleHook（门禁多卡离场轮询）
 * - com.milink.service        -> AncsBridgeHook（iOS ANCS 双向通知增强）
 *
 * 用户在 Vector / LSPosed 中仅勾选需要的宿主即可按需启用，其余子模块零加载开销。
 */
public class MainHook implements IXposedHookLoadPackage {

    public static final String PKG_SELF = "com.ooxxcc.hypertweaks";
    public static final String PERM_CONTROL = "com.ooxxcc.hypertweaks.permission.CONTROL";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) {
            return;
        }
        String pkg = lpparam.packageName;
        if (CarWithHook.TARGET_PKG.equals(pkg)) {
            new CarWithHook().handleLoadPackage(lpparam);
        } else if (SearchPlusHook.PKG_QSB.equals(pkg)) {
            new SearchPlusHook().handleLoadPackage(lpparam);
        } else if (NfcCycleHook.PKG_NFC.equals(pkg) || NfcCycleHook.PKG_TSM.equals(pkg)) {
            new NfcCycleHook().handleLoadPackage(lpparam);
        } else if (AncsBridgeHook.TARGET_PKG.equals(pkg)) {
            new AncsBridgeHook().handleLoadPackage(lpparam);
        }
    }
}
