package com.ooxxcc.hypertweaks.search;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * SmartScoreEngine 行为与契约单元测试（纯 JVM 运行，无外部依赖）：
 * 覆盖中文匹配、拼音首字母匹配中文名、包名段匹配、多重匹配协同加分与使用频率优先权重。
 */
public final class SmartScoreEngineTest {

    private static int sPassed = 0;

    public static void main(String[] args) {
        testPrefixBeatsSubstringRegardlessOfUsageOrHotScore();
        testFrequencyFirstWithinStrongMatchTier();
        testChinesePinyinInitialFallbackWithoutHostForShort();
        testMultiMatchSynergyBonus();
        testPackageSegmentMatchAndGenericRootExclusion();
        testTimeOfDayAndMidnightWraparound();
        testLocationWifiRoamingAndHomeSwitch();
        testExcludedAndExpiredEvents();
        testDefaultWeightsPrioritizeFrequency();
        testMixedPinyinAndSemicolonSplitFormat();
        testOneEditTypoToleranceAndPositionPenalty();
        testQueryClickTopHitAndLexicalGate();
        testAtxMarkovSequenceDailyDoseAndContextAnchor();
        testScoreBreakdownIdentity();
        testPureLocalRankingIgnoresOrigScoreAndEdgeCases();
        System.out.println("ALL " + sPassed + " TESTS PASSED");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("ASSERT FAILED: " + msg);
        }
    }

    private static void testPrefixBeatsSubstringRegardlessOfUsageOrHotScore() {
        SmartScoreEngine.AppCandidate ingress = new SmartScoreEngine.AppCandidate(
                "com.nianticproject.ingress", "Ingress", null,
                "ingress", "ingress", "i", null, null,
                14.17, 0.0);
        SmartScoreEngine.AppCandidate gemini = new SmartScoreEngine.AppCandidate(
                "com.google.android.apps.bard", "Gemini", null,
                "gemini", "gemini", "g", null, null,
                99.99, 50.0);

        // 即使 Gemini 使用频率满格且原厂分极高，Ingress 强前缀仍压制子串匹配
        SmartScoreEngine.RankResult rIngress = SmartScoreEngine.computeSearchRank("in", ingress, 0.0, 0.0);
        SmartScoreEngine.RankResult rGemini = SmartScoreEngine.computeSearchRank("in", gemini, 1.0, 1.0);

        assertTrue(rIngress.tier > rGemini.tier, "Ingress tier should beat Gemini tier");
        assertTrue(rIngress.finalScore > rGemini.finalScore,
                "Ingress (" + rIngress.finalScore + ") must beat Gemini (" + rGemini.finalScore + ")");
        sPassed++;
    }

    private static void testFrequencyFirstWithinStrongMatchTier() {
        // 场景 1：高频中文首字母前缀（微信读书）vs 冷门英文标题前缀（WXTool），同属强匹配层，高频优先胜出
        SmartScoreEngine.AppCandidate wxRead = new SmartScoreEngine.AppCandidate(
                "com.tencent.weread", "微信读书", null,
                "weixindushu", "wei xin du shu", "wxds", null, null,
                0.0, 4.0);
        SmartScoreEngine.AppCandidate wxTool = new SmartScoreEngine.AppCandidate(
                "com.example.wxtool", "WXTool", null,
                "wxtool", "wxtool", "w", null, null,
                99.0, 0.0);

        SmartScoreEngine.RankResult rWxRead = SmartScoreEngine.computeSearchRank("wx", wxRead, 0.85, 0.95);
        SmartScoreEngine.RankResult rWxTool = SmartScoreEngine.computeSearchRank("wx", wxTool, 0.05, 0.02);
        assertTrue(rWxRead.tier == rWxTool.tier && rWxRead.tier == 2, "Both should be in strong tier 2");
        assertTrue(rWxRead.finalScore > rWxTool.finalScore,
                "High-frequency Chinese initial match (" + rWxRead.finalScore
                        + ") must beat low-frequency English prefix (" + rWxTool.finalScore + ")");

        // 场景 2：完整首字母命中中文全名（微信 wx）进入精确层 Tier 3，稳居第一
        SmartScoreEngine.AppCandidate wechat = new SmartScoreEngine.AppCandidate(
                "com.tencent.mm", "微信", Collections.singletonList("WeChat"),
                "weixin", "wei xin", "wx", null, null,
                0.0, 2.0);
        SmartScoreEngine.RankResult rWechat = SmartScoreEngine.computeSearchRank("wx", wechat, 0.90, 1.0);
        assertTrue(rWechat.tier == 3 && rWechat.finalScore > rWxRead.finalScore,
                "Exact Chinese initial 'wx' -> 微信 must hit Tier 3 and beat prefix match");

        // 场景 3：同为前缀，高频高于低频
        SmartScoreEngine.AppCandidate highFreq = new SmartScoreEngine.AppCandidate(
                "com.nianticproject.ingress", "Ingress", null, "ingress", "ingress", "i", null, null, 0, 0);
        SmartScoreEngine.AppCandidate lowFreq = new SmartScoreEngine.AppCandidate(
                "com.instagram.android", "Instagram", null, "instagram", "instagram", "i", null, null, 0, 0);
        SmartScoreEngine.RankResult rHigh = SmartScoreEngine.computeSearchRank("in", highFreq, 0.30, 0.95);
        SmartScoreEngine.RankResult rLow = SmartScoreEngine.computeSearchRank("in", lowFreq, 0.70, 0.10);
        assertTrue(rHigh.finalScore > rLow.finalScore,
                "Higher freqNorm must outweigh higher recency/rec alone (" + rHigh.finalScore + " vs " + rLow.finalScore + ")");
        sPassed++;
    }

    private static void testChinesePinyinInitialFallbackWithoutHostForShort() {
        // 即使宿主未提供 pinyin/forShort（如 CarWith 应用选单或精简宿主对象），也能自动提取中文拼音首字母匹配
        SmartScoreEngine.AppCandidate alipay = new SmartScoreEngine.AppCandidate(
                "com.eg.android.AlipayGphone", "支付宝", null, "", "", "", null, null, 0, 0);
        SmartScoreEngine.AppCandidate gaode = new SmartScoreEngine.AppCandidate(
                "com.autonavi.minimap", "高德地图", null, "", "", "", null, null, 0, 0);
        SmartScoreEngine.AppCandidate bilibili = new SmartScoreEngine.AppCandidate(
                "tv.danmaku.bili", "哔哩哔哩", null, "", "", "", null, null, 0, 0);

        SmartScoreEngine.RankResult rZfb = SmartScoreEngine.computeSearchRank("zfb", alipay, 0.5, 0.5);
        assertTrue(rZfb.tier == 3, "zfb -> 支付宝 should hit exact initial tier 3, got " + rZfb.tier);

        SmartScoreEngine.RankResult rGd = SmartScoreEngine.computeSearchRank("gd", gaode, 0.5, 0.5);
        assertTrue(rGd.tier == 2, "gd -> 高德地图 should hit strong initial prefix tier 2, got " + rGd.tier);

        SmartScoreEngine.RankResult rDt = SmartScoreEngine.computeSearchRank("dt", gaode, 0.5, 0.5);
        assertTrue(rDt.tier == 1, "dt -> 高德地图 internal initials should hit tier 1, got " + rDt.tier);

        SmartScoreEngine.RankResult rBl = SmartScoreEngine.computeSearchRank("blbl", bilibili, 0.5, 0.5);
        assertTrue(rBl.tier == 3, "blbl -> 哔哩哔哩 should hit exact initial tier 3, got " + rBl.tier);

        // 直接中文匹配
        SmartScoreEngine.RankResult rCnExact = SmartScoreEngine.computeSearchRank("高德地图", gaode, 0.5, 0.5);
        SmartScoreEngine.RankResult rCnPrefix = SmartScoreEngine.computeSearchRank("高德", gaode, 0.5, 0.5);
        SmartScoreEngine.RankResult rCnSub = SmartScoreEngine.computeSearchRank("地图", gaode, 0.5, 0.5);
        assertTrue(rCnExact.tier == 3 && rCnPrefix.tier == 2 && rCnSub.tier == 1,
                "Chinese exact/prefix/substring tiers should be 3/2/1");
        sPassed++;
    }

    private static void testMultiMatchSynergyBonus() {
        // 同频次下：同时命中“拼音首字母/别名 + 包名段”的多重匹配，得分高于仅命中单一维度
        SmartScoreEngine.AppCandidate multiHit = new SmartScoreEngine.AppCandidate(
                "com.taobao.taobao", "淘宝", Collections.singletonList("Taobao"),
                "taobao", "tao bao", "tb", null, null, 0, 0);
        SmartScoreEngine.AppCandidate singleHit = new SmartScoreEngine.AppCandidate(
                "com.other.shop", "淘宝客", null,
                "taobaoke", "tao bao ke", "tbk", null, null, 0, 0);

        SmartScoreEngine.RankResult rMulti = SmartScoreEngine.computeSearchRank("tao", multiHit, 0.5, 0.5);
        SmartScoreEngine.RankResult rSingle = SmartScoreEngine.computeSearchRank("tao", singleHit, 0.5, 0.5);
        assertTrue(rMulti.matchedDims >= 2, "taobao should match >=2 dims (pinyin/alias + pkg), got " + rMulti.matchedDims);
        assertTrue(rMulti.finalScore > rSingle.finalScore,
                "Multi-dim match (" + rMulti.finalScore + ", dims=" + rMulti.matchedDims
                        + ") must beat single-dim (" + rSingle.finalScore + ", dims=" + rSingle.matchedDims + ")");
        sPassed++;
    }

    private static void testPackageSegmentMatchAndGenericRootExclusion() {
        SmartScoreEngine.AppCandidate carlink = new SmartScoreEngine.AppCandidate(
                "com.miui.carlink", "智能出行", null, "", "", "", null, null, 0, 0);
        SmartScoreEngine.AppCandidate wechat = new SmartScoreEngine.AppCandidate(
                "com.tencent.mm", "微信", null, "", "", "", null, null, 0, 0);

        // 包名独立段精确/前缀命中进入强匹配层 Tier 2
        SmartScoreEngine.RankResult rCar = SmartScoreEngine.computeSearchRank("carlink", carlink, 0.4, 0.4);
        assertTrue(rCar.tier == 2, "Package tail segment 'carlink' must hit Tier 2, got " + rCar.tier);

        SmartScoreEngine.RankResult rMm = SmartScoreEngine.computeSearchRank("mm", wechat, 0.9, 0.9);
        assertTrue(rMm.tier == 2, "Package tail segment 'mm' must hit Tier 2, got " + rMm.tier);

        // 完整包名精确命中 Tier 3
        SmartScoreEngine.RankResult rFullPkg = SmartScoreEngine.computeSearchRank("com.tencent.mm", wechat, 0.5, 0.5);
        assertTrue(rFullPkg.tier == 3, "Full package exact match must hit Tier 3");

        // 公共根段 com / android 不得抬升无关应用
        SmartScoreEngine.RankResult rCom = SmartScoreEngine.computeSearchRank("com", wechat, 0.5, 0.5);
        assertTrue(rCom.tier == 0, "Generic root segment 'com' must NOT match unrelated package, got tier " + rCom.tier);
        sPassed++;
    }

    private static void testTimeOfDayAndMidnightWraparound() {
        assertTrue(SmartScoreEngine.circularHourDiff(23, 1) == 2, "23:00 vs 01:00 diff should be 2h");
        assertTrue(SmartScoreEngine.circularHourDiff(0, 22) == 2, "00:00 vs 22:00 diff should be 2h");

        long now = 1_796_900_000_000L;
        long dayMs = 24L * 3600_000L;
        List<SmartScoreEngine.LaunchEvent> events = new ArrayList<>();
        for (int d = 1; d <= 5; d++) {
            events.add(new SmartScoreEngine.LaunchEvent("com.work.checkin", now - d * dayMs, 9, true, ""));
            events.add(new SmartScoreEngine.LaunchEvent("com.night.video", now - d * dayMs, 23, true, ""));
        }

        List<SmartScoreEngine.RecScore> morning = SmartScoreEngine.computeRecommendations(
                events, now, 9, true, "", null, SmartScoreEngine.Weights.defaults());
        List<SmartScoreEngine.RecScore> night = SmartScoreEngine.computeRecommendations(
                events, now, 0, true, "", null, SmartScoreEngine.Weights.defaults());

        assertTrue("com.work.checkin".equals(morning.get(0).pkg),
                "At 09:00, checkin app should rank #1, got " + morning.get(0).pkg);
        assertTrue("com.night.video".equals(night.get(0).pkg),
                "At 00:00, night video app should rank #1, got " + night.get(0).pkg);
        sPassed++;
    }

    private static void testLocationWifiRoamingAndHomeSwitch() {
        assertTrue(SmartScoreEngine.matchLocation("wifi:Corp|aa:bb:cc:11", "wifi:Corp|aa:bb:cc:99") > 0.8,
                "Same SSID different AP should yield strong roaming similarity");
        assertTrue(SmartScoreEngine.matchLocation("geo:8000,23200", "geo:8001,23200") > 0.5,
                "Adjacent 500m geo grid should yield positive similarity");
        assertTrue(SmartScoreEngine.matchLocation("wifi:Corp|aa:bb", "wifi:Home|cc:dd") == 0.0,
                "Different SSIDs should not match");

        long now = 1_796_900_000_000L;
        long dayMs = 24L * 3600_000L;
        List<SmartScoreEngine.LaunchEvent> events = new ArrayList<>();
        for (int d = 1; d <= 4; d++) {
            events.add(new SmartScoreEngine.LaunchEvent("com.office.chat", now - d * dayMs, 14, true, "wifi:Office-5G|aa:bb:cc:11"));
            events.add(new SmartScoreEngine.LaunchEvent("com.home.mijia", now - d * dayMs, 14, true, "wifi:Home-5G|11:22:33:44"));
        }

        List<SmartScoreEngine.RecScore> atOffice = SmartScoreEngine.computeRecommendations(
                events, now, 14, true, "wifi:Office-5G|aa:bb:cc:99", null, SmartScoreEngine.Weights.defaults());
        assertTrue("com.office.chat".equals(atOffice.get(0).pkg),
                "On office roaming AP, office app must rank #1, got " + atOffice.get(0).pkg);

        List<SmartScoreEngine.RecScore> atHome = SmartScoreEngine.computeRecommendations(
                events, now, 14, true, "wifi:Home-5G|11:22:33:44", null, SmartScoreEngine.Weights.defaults());
        assertTrue("com.home.mijia".equals(atHome.get(0).pkg),
                "On home Wi-Fi, home app must rank #1, got " + atHome.get(0).pkg);
        sPassed++;
    }

    private static void testExcludedAndExpiredEvents() {
        long now = 1_796_900_000_000L;
        long dayMs = 24L * 3600_000L;
        List<SmartScoreEngine.LaunchEvent> events = Arrays.asList(
                new SmartScoreEngine.LaunchEvent("com.blocked.app", now - 1000L, 11, true, ""),
                new SmartScoreEngine.LaunchEvent("com.expired.app", now - 20L * dayMs, 11, true, ""),
                new SmartScoreEngine.LaunchEvent("com.valid.app", now - dayMs, 11, true, "")
        );
        Set<String> excluded = new HashSet<>(Collections.singletonList("com.blocked.app"));
        List<SmartScoreEngine.RecScore> res = SmartScoreEngine.computeRecommendations(
                events, now, 11, true, "", excluded, SmartScoreEngine.Weights.defaults());
        assertTrue(res.size() == 1 && "com.valid.app".equals(res.get(0).pkg),
                "Only valid non-excluded recent app should remain");
        sPassed++;
    }

    private static void testDefaultWeightsPrioritizeFrequency() {
        SmartScoreEngine.Weights def = SmartScoreEngine.Weights.defaults();
        assertTrue(def.freq > def.recency && def.freq > def.timeSlot && def.freq > def.location,
                "Default weights must prioritize frequency");

        long now = 1_796_900_000_000L;
        long hourMs = 3600_000L;
        List<SmartScoreEngine.LaunchEvent> events = new ArrayList<>();
        // 高频 App：过去 5 天每天打开 4 次（共 20 次），最近一次在 8 小时前
        for (int i = 0; i < 20; i++) {
            events.add(new SmartScoreEngine.LaunchEvent("com.daily.habit", now - (8 + i * 6L) * hourMs, 12, true, ""));
        }
        // 偶发 App：仅 10 分钟前打开过 1 次
        events.add(new SmartScoreEngine.LaunchEvent("com.once.recent", now - 10 * 60_000L, 12, true, ""));

        List<SmartScoreEngine.RecScore> recs = SmartScoreEngine.computeRecommendations(
                events, now, 12, true, "", null, def);
        assertTrue("com.daily.habit".equals(recs.get(0).pkg),
                "Frequent app should rank #1 over one-off recent app, got " + recs.get(0).pkg);
        sPassed++;
    }

    private static void testMixedPinyinAndSemicolonSplitFormat() {
        // 小米 QSB 数据库真机原格式 split_pinyin=";zhi,fu,bao;"，for_short=";zfb;"
        SmartScoreEngine.AppCandidate alipay = new SmartScoreEngine.AppCandidate(
                "com.eg.android.AlipayGphone", "支付宝", null,
                ";zhifubao;", ";zhi,fu,bao;", ";zfb;", null, null, 0, 0);
        SmartScoreEngine.AppCandidate gaode = new SmartScoreEngine.AppCandidate(
                "com.autonavi.minimap", "高德地图", null,
                ";gaodeditu;", ";gao,de,di,tu;", ";gddt;", null, null, 0, 0);

        SmartScoreEngine.RankResult rZhifb = SmartScoreEngine.computeSearchRank("zhifb", alipay, 0.5, 0.5);
        assertTrue(rZhifb.tier == 2 && rZhifb.hitTagsSummary.contains("简全混拼"),
                "Mixed pinyin 'zhifb' must hit Tier 2 简全混拼, got " + rZhifb.tierLabel);

        SmartScoreEngine.RankResult rGaodedt = SmartScoreEngine.computeSearchRank("gaodedt", gaode, 0.5, 0.5);
        assertTrue(rGaodedt.tier == 2 && rGaodedt.hitTagsSummary.contains("简全混拼"),
                "Mixed pinyin 'gaodedt' must hit Tier 2 简全混拼, got " + rGaodedt.tierLabel);

        SmartScoreEngine.RankResult rZfb = SmartScoreEngine.computeSearchRank("zfb", alipay, 0.5, 0.5);
        assertTrue(rZfb.tier == 3, "Semicolon forShort ';zfb;' exact match must hit Tier 3, got " + rZfb.tier);
        sPassed++;
    }

    private static void testOneEditTypoToleranceAndPositionPenalty() {
        SmartScoreEngine.AppCandidate ingress = new SmartScoreEngine.AppCandidate(
                "com.nianticproject.ingress", "Ingress", null,
                "ingress", "ingress", "i", null, null, 0, 0);
        // 1 步删字/换位容错（长度>=4）命中 Tier 1
        SmartScoreEngine.RankResult rDel = SmartScoreEngine.computeSearchRank("ingres", ingress, 0.5, 0.5);
        SmartScoreEngine.RankResult rTrans = SmartScoreEngine.computeSearchRank("ingrses", ingress, 0.5, 0.5);
        assertTrue(rDel.tier >= 1 && rTrans.tier == 1,
                "1-edit typo 'ingres'/'ingrses' must be rescued in Tier >= 1");

        // 首字母错字（index 0）惩罚重于末尾错字（index >= 2）
        SmartScoreEngine.RankResult rErr0 = SmartScoreEngine.computeSearchRank("xngress", ingress, 0.5, 0.5);
        SmartScoreEngine.RankResult rErr5 = SmartScoreEngine.computeSearchRank("ingresz", ingress, 0.5, 0.5);
        assertTrue(rErr0.tier == 1 && rErr5.tier == 1 && rErr5.finalScore > rErr0.finalScore,
                "Later typo index (" + rErr5.finalScore + ") must beat index-0 typo (" + rErr0.finalScore + ")");

        // 短查询（<4）绝不误触发模糊容错
        SmartScoreEngine.RankResult rShort = SmartScoreEngine.computeSearchRank("ixg", ingress, 0.5, 0.5);
        assertTrue(rShort.tier == 0, "Short query <4 must not trigger fuzzy typo");
        sPassed++;
    }

    private static void testQueryClickTopHitAndLexicalGate() {
        SmartScoreEngine.AppCandidate candA = new SmartScoreEngine.AppCandidate(
                "com.example.alpha", "AlphaNotes", null, "alphanotes", "alpha notes", "an", null, null, 0, 0);
        SmartScoreEngine.AppCandidate candB = new SmartScoreEngine.AppCandidate(
                "com.example.alps", "AlpsMap", null, "alpsmap", "alps map", "am", null, null, 0, 0);
        SmartScoreEngine.AppCandidate unrelated = new SmartScoreEngine.AppCandidate(
                "com.unrelated.zoo", "ZooGame", null, "zoogame", "zoo game", "zg", null, null, 0, 0);

        // 3 天精确词点击记忆：即使全局频次略低，搜 "al" 时点过 2 次的 AlpsMap 晋升为 Top Hit
        SmartScoreEngine.RankResult rA = SmartScoreEngine.computeSearchRank(
                "al", candA, 0.85, 0.90, SmartScoreEngine.QueryClickSignal.NONE);
        SmartScoreEngine.RankResult rB = SmartScoreEngine.computeSearchRank(
                "al", candB, 0.40, 0.45, new SmartScoreEngine.QueryClickSignal(2, 2.0, 1.0));
        assertTrue(rB.finalScore > rA.finalScore,
                "3-day exact query click Top Hit (" + rB.finalScore + ") must beat unclicked peer (" + rA.finalScore + ")");

        // 词法硬门禁：无关应用即使伪造点击信号也不得跳过 tier 0
        SmartScoreEngine.RankResult rUnrel = SmartScoreEngine.computeSearchRank(
                "al", unrelated, 1.0, 1.0, new SmartScoreEngine.QueryClickSignal(5, 5.0, 1.0));
        assertTrue(rUnrel.tier == 0 && rUnrel.finalScore < rA.finalScore,
                "Unrelated app must fail lexical gate despite click history");
        sPassed++;
    }

    private static void testAtxMarkovSequenceDailyDoseAndContextAnchor() {
        long now = 1_796_900_000_000L;
        long dayMs = 24L * 3600_000L;
        long minMs = 60_000L;
        List<SmartScoreEngine.LaunchEvent> events = new ArrayList<>();
        // 连续 5 天：开完 App A 后 2 分钟内必开 App B（马尔可夫序列）；插耳机/蓝牙时必开音乐 App M
        for (int d = 1; d <= 5; d++) {
            long base = now - d * dayMs;
            events.add(new SmartScoreEngine.LaunchEvent("com.prev.app", base, 14, true, "", 0));
            events.add(new SmartScoreEngine.LaunchEvent("com.next.seq", base + 2 * minMs, 14, true, "", 0));
            events.add(new SmartScoreEngine.LaunchEvent("com.plain.peer", base + 40 * minMs, 14, true, "", 0));
            events.add(new SmartScoreEngine.LaunchEvent("com.audio.music", base + 80 * minMs, 14, true, "",
                    SmartScoreEngine.CTX_AUDIO_OUT));
        }

        // 场景 1：刚用完 com.prev.app，无耳机 -> com.next.seq 靠马尔可夫转移胜过同频次的 com.plain.peer
        List<SmartScoreEngine.RecScore> afterPrev = SmartScoreEngine.computeRecommendations(
                events, now, 14, true, "", "com.prev.app", 0,
                Collections.singleton("com.prev.app"), SmartScoreEngine.Weights.defaults());
        assertTrue("com.next.seq".equals(afterPrev.get(0).pkg),
                "Markov sequence next app should rank #1 after prev app, got " + afterPrev.get(0).pkg);

        // 场景 2：连上蓝牙/耳机（CTX_AUDIO_OUT）-> com.audio.music 靠硬件锚点跃升第一
        List<SmartScoreEngine.RecScore> withAudio = SmartScoreEngine.computeRecommendations(
                events, now, 14, true, "", "", SmartScoreEngine.CTX_AUDIO_OUT,
                Collections.singleton("com.prev.app"), SmartScoreEngine.Weights.defaults());
        assertTrue("com.audio.music".equals(withAudio.get(0).pkg),
                "Audio anchor should promote music app to #1, got " + withAudio.get(0).pkg);
        sPassed++;
    }

    private static void testScoreBreakdownIdentity() {
        SmartScoreEngine.AppCandidate alipay = new SmartScoreEngine.AppCandidate(
                "com.eg.android.AlipayGphone", "支付宝", null, "", "", "", null, null, 0, 0);
        SmartScoreEngine.RankResult rZfb = SmartScoreEngine.computeSearchRank(
                "zfb", alipay, 0.5, 0.6, new SmartScoreEngine.QueryClickSignal(1, 1.0, 1.0));
        assertTrue(rZfb.tier == 3 && rZfb.baseTierScore == 3000.0 && rZfb.hitTagsSummary.contains("首字母全中"),
                "zfb -> 支付宝 must hit Tier 3 automatic pinyin initials, got " + rZfb.tierLabel);
        double reconstructed = rZfb.baseTierScore + rZfb.matchBonus + rZfb.personalPart + rZfb.queryAffinity;
        assertTrue(Math.abs(reconstructed - rZfb.finalScore) < 1e-6,
                "RankResult breakdown must sum to finalScore");
        sPassed++;
    }

    private static void testPureLocalRankingIgnoresOrigScoreAndEdgeCases() {
        SmartScoreEngine.AppCandidate lowOrig = new SmartScoreEngine.AppCandidate(
                "com.a.app", "AlphaTool", null,
                "alphatool", "alpha tool", "at", null, null,
                1.0, 2.0);
        SmartScoreEngine.AppCandidate highOrig = new SmartScoreEngine.AppCandidate(
                "com.b.app", "AlphaBeta", null,
                "alphabeta", "alpha beta", "ab", null, null,
                9999.0, 2.0);
        SmartScoreEngine.RankResult rLow = SmartScoreEngine.computeSearchRank("alpha", lowOrig, 0.5, 0.5);
        SmartScoreEngine.RankResult rHigh = SmartScoreEngine.computeSearchRank("alpha", highOrig, 0.5, 0.5);
        assertTrue(Math.abs(rLow.finalScore - rHigh.finalScore) < 1e-6,
                "Cloud origScore must not alter finalScore: " + rLow.finalScore + " vs " + rHigh.finalScore);

        SmartScoreEngine.RankResult rEmpty = SmartScoreEngine.computeSearchRank("   ", lowOrig, 0.5, 0.5);
        assertTrue(rEmpty.tier == 0, "Empty query should return tier 0");

        long now = 1_796_900_000_000L;
        List<SmartScoreEngine.LaunchEvent> events = Collections.singletonList(
                new SmartScoreEngine.LaunchEvent("com.a.app", now - 60_000L, 10, true, "mobile"));
        List<SmartScoreEngine.RecScore> zeroW = SmartScoreEngine.computeRecommendations(
                events, now, 10, true, "mobile", null, new SmartScoreEngine.Weights(0, 0, 0, 0));
        assertTrue(zeroW.size() == 1 && !Double.isNaN(zeroW.get(0).total),
                "Zero weights must degrade gracefully without NaN");
        sPassed++;
    }
}
