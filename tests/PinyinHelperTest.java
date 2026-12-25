package com.ooxxcc.hypertweaks;

import java.util.List;

/**
 * PinyinHelper 纯 JVM 单元测试：常用中文应用名、二级字、多音字变体与中英混排提取。
 */
public final class PinyinHelperTest {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        checkContains("微信", "wx");
        checkContains("支付宝", "zfb");
        checkContains("高德地图", "gddt");
        checkContains("哔哩哔哩", "blbl");
        checkContains("拼多多", "pdd");
        checkContains("抖音", "dy");
        checkContains("钉钉", "dd");
        checkContains("小红书", "xhs");
        checkContains("豆包输入法", "dbsrf");

        // 多音字变体：银行(yh) 与 出行(cx) 均须准确命中
        checkContains("中国银行", "zgyh");
        checkContains("智能出行", "zncx");
        checkContains("QQ音乐", "qqyy");
        checkContains("长桥", "cq");
        checkContains("成长守护", "czsh");

        // 中英数字混排
        checkContains("B站", "bz");
        checkContains("12306铁路", "12306tl");
        checkContains("WPS Office", "wpso");

        check(PinyinHelper.extractInitialVariants("   ").isEmpty(), "blank => empty");
        System.out.println("PinyinHelperTest: ALL PASSED");
    }

    private static void checkContains(String text, String expected) {
        List<String> variants = PinyinHelper.extractInitialVariants(text);
        check(variants.contains(expected),
                "text='" + text + "' expected '" + expected + "' in " + variants);
    }
}
