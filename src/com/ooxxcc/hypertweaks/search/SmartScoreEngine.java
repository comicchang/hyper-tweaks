package com.ooxxcc.hypertweaks.search;

import com.ooxxcc.hypertweaks.PinyinHelper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 纯 Java 本地零词推荐与多维搜索排序引擎（无 Android 依赖，便于单元测试与离线回归）。
 *
 * 核心机制：
 * 1. 下拉零词推荐（ZKW / Proactive）：
 *    - 使用频率优先（35%）+ 36h 近期指数衰减（25%）+ 24h 时段/星期（20%）+ Wi-Fi/粗网格位置（20%）；
 *    - 时间桶香农熵加权 1/(1 + 0.35*H)：放大固定时段专属习惯 App，防止全天常驻软件霸榜；
 *    - 一阶马尔可夫应用转移（7 天半衰期）预测“刚用完 A 后最可能打开 B”；
 *    - 每日习惯缺口（DailyDose）温和提权“每天常开但今天尚未打开”的应用；
 *    - 轻量硬件上下文锚点（充电 / 蓝牙音频 / 车载模式），高条件概率（>=25% 且 >=3 次）触发强提权。
 * 2. 搜索匹配与排序（Top Hit 分层）：
 *    - 四维独立匹配：中文/英文标题 + 拼音首字母（含多音字）+ 全拼/简全混拼/别名 + 包名独立段；
 *    - CJK 别名/混拼权重 0.91（英文 0.60），关键词/包名权重 0.59；
 *    - 词边界梯度加分（空格+10/标点+9/CJK 跨脚本+8/驼峰与数字+7）；
 *    - 仅在长查询（>=4）且无强命中时启用 1 步 Damerau-Levenshtein 拼写容错（带错误位置 index 0/1/2 惩罚）；
 *    - 查询长度自适应权重（短词放大频率与点击记忆，长词放大词法覆盖与多重匹配）；
 *    - 端侧 Query-to-App 点击学习（3 天精确词直通 Top Hit + 7 天前缀共享反超窗口，带词法硬门禁）。
 */
public final class SmartScoreEngine {

    public static final int CTX_CHARGING = 1;
    public static final int CTX_AUDIO_OUT = 1 << 1;
    public static final int CTX_CAR_MODE = 1 << 2;

    private static final double LN2 = Math.log(2.0);
    private static final double RECENCY_HALF_LIFE_HOURS = 36.0;
    private static final double CONTEXT_HALF_LIFE_HOURS = 168.0; // 7 天上下文 / 序列半衰期
    private static final double SLOT_SIGMA_HOURS = 2.0;          // ±2 小时高斯时段窗
    private static final long MAX_EVENT_AGE_MS = 14L * 24L * 3600L * 1000L;
    private static final long SEQ_MAX_GAP_MS = 15L * 60L * 1000L; // 连续应用切换最大间隔 15 分钟

    // 中日韩（CJK）与英文差异化别名及关键词权重
    private static final double WEIGHT_ALT_CJK = 0.91;
    private static final double WEIGHT_ALT_EN = 0.60;
    private static final double WEIGHT_KEYWORD_CJK = 0.59;

    // 常见无区分度包名公共前缀段，避免搜索 "com"/"android"/"app" 把无关应用抬升进强匹配层
    private static final Set<String> GENERIC_PKG_SEGMENTS = new HashSet<>(Arrays.asList(
            "com", "cn", "org", "net", "io", "co", "hk", "tw", "me", "tv", "cc",
            "android", "app", "apps", "mobile", "client", "phone", "release", "global"
    ));

    public static final class Weights {
        public final double recency;
        public final double freq;
        public final double timeSlot;
        public final double location;

        public Weights(double recency, double freq, double timeSlot, double location) {
            this.recency = Math.max(0.0, recency);
            this.freq = Math.max(0.0, freq);
            this.timeSlot = Math.max(0.0, timeSlot);
            this.location = Math.max(0.0, location);
        }

        /** 默认权重：使用频率优先（频次 35% > 近期 25% > 时段 20% = 位置 20%）。 */
        public static Weights defaults() {
            return new Weights(0.25, 0.35, 0.20, 0.20);
        }
    }

    public static final class LaunchEvent {
        public final String pkg;
        public final long timestampMs;
        public final int hourOfDay;   // 0..23
        public final boolean isWeekday;
        public final String locKey;
        public final int ctxFlags;    // 位掩码：CTX_CHARGING | CTX_AUDIO_OUT | CTX_CAR_MODE

        public LaunchEvent(String pkg, long timestampMs, int hourOfDay, boolean isWeekday, String locKey) {
            this(pkg, timestampMs, hourOfDay, isWeekday, locKey, 0);
        }

        public LaunchEvent(String pkg, long timestampMs, int hourOfDay, boolean isWeekday,
                           String locKey, int ctxFlags) {
            this.pkg = pkg;
            this.timestampMs = timestampMs;
            this.hourOfDay = ((hourOfDay % 24) + 24) % 24;
            this.isWeekday = isWeekday;
            this.locKey = locKey != null ? locKey : "";
            this.ctxFlags = ctxFlags;
        }
    }

    public static final class RecScore {
        public final String pkg;
        public final double total;
        public final double recencyNorm;
        public final double freqNorm;
        public final double slotNorm;
        public final double locNorm;
        public final double seqNorm;
        public final double doseGap;
        public final double anchorNorm;
        public final int launchCount;
        public final long lastUsedMs;

        public RecScore(String pkg, double total, double recencyNorm, double freqNorm,
                        double slotNorm, double locNorm, int launchCount, long lastUsedMs) {
            this(pkg, total, recencyNorm, freqNorm, slotNorm, locNorm, 0.0, 0.0, 0.0, launchCount, lastUsedMs);
        }

        public RecScore(String pkg, double total, double recencyNorm, double freqNorm,
                        double slotNorm, double locNorm, double seqNorm, double doseGap,
                        double anchorNorm, int launchCount, long lastUsedMs) {
            this.pkg = pkg;
            this.total = total;
            this.recencyNorm = recencyNorm;
            this.freqNorm = freqNorm;
            this.slotNorm = slotNorm;
            this.locNorm = locNorm;
            this.seqNorm = seqNorm;
            this.doseGap = doseGap;
            this.anchorNorm = anchorNorm;
            this.launchCount = launchCount;
            this.lastUsedMs = lastUsedMs;
        }
    }

    /** 端侧 Query-to-App 点击学习信号（对应 iOS 3 天精确词直通 + 7 天前缀共享反超窗口）。 */
    public static final class QueryClickSignal {
        public static final QueryClickSignal NONE = new QueryClickSignal(0, 0.0, 0.0);

        /** 最近 3 天内用完全相同 query 点击打开该 App 的次数。 */
        public final int exact3dHits;
        /** 最近 7 天内精确/前缀衰减累计点击权重。 */
        public final double weighted7dScore;
        /** 最佳命中历史查询的前缀重叠比（精确命中为 1.0）。 */
        public final double prefixRatio;

        public QueryClickSignal(int exact3dHits, double weighted7dScore, double prefixRatio) {
            this.exact3dHits = Math.max(0, exact3dHits);
            this.weighted7dScore = Math.max(0.0, weighted7dScore);
            this.prefixRatio = Math.max(0.0, Math.min(1.0, prefixRatio));
        }
    }

    public static final class AppCandidate {
        public final String pkg;
        public final String title;
        public final List<String> aliases;
        public final String pinyin;
        public final String splitPinyin;
        public final String forShort;
        public final List<String> aliasPinyin;
        public final List<String> aliasForShort;
        public final double origScore;
        public final double localClickScore;

        public AppCandidate(String pkg, String title, List<String> aliases,
                            String pinyin, String splitPinyin, String forShort,
                            List<String> aliasPinyin, List<String> aliasForShort,
                            double origScore, double localClickScore) {
            this.pkg = pkg != null ? pkg : "";
            this.title = title != null ? title : "";
            this.aliases = aliases;
            this.pinyin = pinyin != null ? pinyin : "";
            this.splitPinyin = splitPinyin != null ? splitPinyin : "";
            this.forShort = forShort != null ? forShort : "";
            this.aliasPinyin = aliasPinyin;
            this.aliasForShort = aliasForShort;
            this.origScore = origScore;
            this.localClickScore = localClickScore;
        }
    }

    public static final class RankResult {
        /** 3=精确层，2=强前缀/首字母/混拼/包名段层，1=弱子串或1步错字容错层，0=兜底。 */
        public final int tier;
        /** 命中的独立维度数（0..4：标题 / 拼音首字母 / 全拼混拼别名 / 包名）。 */
        public final int matchedDims;
        public final double baseTierScore;
        public final double matchBonus;
        public final double personalPart;
        public final double queryAffinity;
        public final double personalScore;
        public final double lengthMatchScale;
        public final double lengthPersonalScale;
        public final double finalScore;
        public final String tierLabel;
        public final String hitTagsSummary;

        public RankResult(int tier, int matchedDims, double matchBonus, double personalScore,
                          double finalScore, String tierLabel) {
            this(tier, matchedDims, tier * 1000.0, matchBonus, personalScore, 0.0,
                    1.0, 1.0, finalScore, tierLabel, tierLabel);
        }

        public RankResult(int tier, int matchedDims, double baseTierScore, double matchBonus,
                          double personalPart, double queryAffinity, double lengthMatchScale,
                          double lengthPersonalScale, double finalScore, String tierLabel,
                          String hitTagsSummary) {
            this.tier = tier;
            this.matchedDims = matchedDims;
            this.baseTierScore = baseTierScore;
            this.matchBonus = matchBonus;
            this.personalPart = personalPart;
            this.queryAffinity = queryAffinity;
            this.personalScore = personalPart + queryAffinity;
            this.lengthMatchScale = lengthMatchScale;
            this.lengthPersonalScale = lengthPersonalScale;
            this.finalScore = finalScore;
            this.tierLabel = tierLabel;
            this.hitTagsSummary = hitTagsSummary != null ? hitTagsSummary : "";
        }
    }

    private static final class DimMatch {
        final int tier;       // 0..3
        final double score;   // 0..240
        final String tag;

        DimMatch(int tier, double score, String tag) {
            this.tier = tier;
            this.score = score;
            this.tag = tag;
        }

        static final DimMatch NONE = new DimMatch(0, 0.0, "");
    }

    private static final class Accumulator {
        double recencySum;
        int count;
        int todayCount;
        int activeDayMask; // 近 14 天活跃天数位图
        final int[] hourBuckets = new int[24];
        double slotSum;
        double locMatchSum;
        double locTaggedSum;
        double seqWeight;
        int anchorTotalHits;
        int anchorMatchHits;
        long lastUsedMs;
    }

    /** 兼容 7 参入口（不传前序应用与硬件锚点）。 */
    public static List<RecScore> computeRecommendations(
            List<LaunchEvent> events,
            long nowMs,
            int nowHour,
            boolean nowWeekday,
            String nowLocKey,
            Set<String> excludedPkgs,
            Weights weights) {
        return computeRecommendations(events, nowMs, nowHour, nowWeekday, nowLocKey,
                "", 0, excludedPkgs, weights);
    }

    /**
     * 基于历史启动事件与实时上下文计算下拉零词推荐排序（ATX 多维融合）。
     */
    public static List<RecScore> computeRecommendations(
            List<LaunchEvent> events,
            long nowMs,
            int nowHour,
            boolean nowWeekday,
            String nowLocKey,
            String lastAppPkg,
            int nowCtxFlags,
            Set<String> excludedPkgs,
            Weights weights) {
        if (events == null || events.isEmpty()) {
            return Collections.emptyList();
        }
        Weights w = weights != null ? weights : Weights.defaults();
        String curLoc = nowLocKey != null ? nowLocKey : "";
        boolean hasCurLoc = !curLoc.isEmpty();
        String prevAnchorPkg = lastAppPkg != null ? lastAppPkg.trim() : "";

        // 按时间升序保留非过期事件；仅对非排除包累积候选分，同时保留 prevAnchorPkg 以准确追踪 A -> B 转移
        List<LaunchEvent> validEvents = new ArrayList<>(events.size());
        for (LaunchEvent ev : events) {
            if (ev == null || ev.pkg == null || ev.pkg.isEmpty()) continue;
            boolean isExcluded = excludedPkgs != null && excludedPkgs.contains(ev.pkg);
            if (isExcluded && !ev.pkg.equals(prevAnchorPkg)) continue;
            long ageMs = nowMs - ev.timestampMs;
            if (ageMs < -60000L || ageMs > MAX_EVENT_AGE_MS) continue;
            validEvents.add(ev);
        }
        if (validEvents.isEmpty()) {
            return Collections.emptyList();
        }
        Collections.sort(validEvents, new Comparator<LaunchEvent>() {
            @Override
            public int compare(LaunchEvent a, LaunchEvent b) {
                return Long.compare(a.timestampMs, b.timestampMs);
            }
        });

        long todayStartMs = startOfDayMs(nowMs);
        Map<String, Accumulator> accMap = new HashMap<>();
        LaunchEvent prevEv = null;
        double totalSeqFromPrev = 0.0;
        int totalAnchorEvents = 0;

        for (LaunchEvent ev : validEvents) {
            boolean isExcluded = excludedPkgs != null && excludedPkgs.contains(ev.pkg);
            if (isExcluded) {
                prevEv = ev;
                continue;
            }
            long ageMs = Math.max(0L, nowMs - ev.timestampMs);
            double ageHours = ageMs / 3600000.0;

            Accumulator acc = accMap.get(ev.pkg);
            if (acc == null) {
                acc = new Accumulator();
                accMap.put(ev.pkg, acc);
            }
            acc.count++;
            if (ev.timestampMs >= todayStartMs) {
                acc.todayCount++;
            }
            int dayBucket = (int) Math.min(14, ageMs / 86400_000L);
            acc.activeDayMask |= (1 << dayBucket);
            acc.hourBuckets[ev.hourOfDay]++;
            if (ev.timestampMs > acc.lastUsedMs) {
                acc.lastUsedMs = ev.timestampMs;
            }

            // 1. 近期指数衰减（36h 半衰期）
            acc.recencySum += Math.exp(-LN2 * ageHours / RECENCY_HALF_LIFE_HOURS);

            // 2. 时段 + 工作日/周末（7 天半衰期）
            double ctxDecay = Math.exp(-LN2 * ageHours / CONTEXT_HALF_LIFE_HOURS);
            int dHour = circularHourDiff(nowHour, ev.hourOfDay);
            double slotKernel = Math.exp(-0.5 * (dHour * dHour) / (SLOT_SIGMA_HOURS * SLOT_SIGMA_HOURS));
            double dayFactor = (ev.isWeekday == nowWeekday) ? 1.0 : 0.45;
            acc.slotSum += ctxDecay * slotKernel * dayFactor;

            // 3. 位置围栏相似度
            if (hasCurLoc && ev.locKey != null && !ev.locKey.isEmpty()) {
                acc.locTaggedSum += ctxDecay;
                double sim = matchLocation(curLoc, ev.locKey);
                if (sim > 0.0) {
                    acc.locMatchSum += ctxDecay * sim;
                }
            }

            // 4. 一阶马尔可夫转移（15 分钟内的 A -> B 切换）
            if (!prevAnchorPkg.isEmpty() && prevEv != null
                    && prevAnchorPkg.equals(prevEv.pkg)
                    && !ev.pkg.equals(prevEv.pkg)) {
                long gap = ev.timestampMs - prevEv.timestampMs;
                if (gap >= 0L && gap <= SEQ_MAX_GAP_MS) {
                    acc.seqWeight += ctxDecay;
                    totalSeqFromPrev += ctxDecay;
                }
            }

            // 5. 硬件上下文锚点（充电 / 蓝牙音频 / 车载）
            if (nowCtxFlags != 0) {
                if ((ev.ctxFlags & nowCtxFlags) != 0) {
                    acc.anchorMatchHits++;
                    totalAnchorEvents++;
                }
                if (ev.ctxFlags != 0) {
                    acc.anchorTotalHits++;
                }
            }
            prevEv = ev;
        }

        if (accMap.isEmpty()) {
            return Collections.emptyList();
        }

        double maxRecency = 0.0;
        double maxFreq = 0.0;
        double maxSlot = 0.0;
        double maxLoc = 0.0;
        double maxSeq = 0.0;

        Map<String, double[]> rawDims = new HashMap<>(accMap.size());
        for (Map.Entry<String, Accumulator> entry : accMap.entrySet()) {
            Accumulator acc = entry.getValue();
            double rVal = Math.log1p(acc.recencySum);
            double fVal = Math.log1p(acc.count);
            // 香农熵抑制万金油 App 霸占时段分：时间分布越集中，entropy 越低，权重越接近 1.0
            double hourEntropy = computeNormalizedEntropy(acc.hourBuckets, acc.count);
            double sVal = Math.log1p(acc.slotSum) / (1.0 + 0.35 * hourEntropy);
            double lVal = 0.0;
            if (acc.locMatchSum > 0.0) {
                double ratio = acc.locMatchSum / Math.max(0.5, acc.locTaggedSum);
                lVal = Math.log1p(acc.locMatchSum) * (0.4 + 0.6 * Math.min(1.0, ratio));
            }
            double seqVal = 0.0;
            if (totalSeqFromPrev > 0.5 && acc.seqWeight > 0.0) {
                // Laplace 平滑条件概率 P(next | prev) * log 置信度
                double condProb = (acc.seqWeight + 0.1) / (totalSeqFromPrev + 1.0);
                seqVal = condProb * Math.log1p(acc.seqWeight);
            }
            // DailyDose 缺口分：历史至少 3 个不同活跃日且日均 >= 1 次，今日尚未达标时温和提权
            int activeDays = Integer.bitCount(acc.activeDayMask);
            double doseGap = 0.0;
            if (activeDays >= 3) {
                double avgDaily = (double) acc.count / activeDays;
                if (avgDaily >= 1.0 && acc.todayCount < avgDaily) {
                    doseGap = Math.min(1.0, (avgDaily - acc.todayCount) / (avgDaily + 1.0));
                }
            }
            // 轻量硬件上下文锚点（至少命中 3 次且条件概率 >= 0.25 才生效，避免噪声误触发）
            double anchorNorm = 0.0;
            if (nowCtxFlags != 0 && acc.anchorMatchHits >= 3 && totalAnchorEvents >= 3) {
                double condP = (double) acc.anchorMatchHits / totalAnchorEvents;
                double selfRatio = (double) acc.anchorMatchHits / Math.max(1, acc.count);
                if (condP >= 0.25 || selfRatio >= 0.50) {
                    anchorNorm = Math.min(1.0, condP * 0.6 + selfRatio * 0.4);
                }
            }

            rawDims.put(entry.getKey(), new double[]{rVal, fVal, sVal, lVal, seqVal, doseGap, anchorNorm});
            if (rVal > maxRecency) maxRecency = rVal;
            if (fVal > maxFreq) maxFreq = fVal;
            if (sVal > maxSlot) maxSlot = sVal;
            if (lVal > maxLoc) maxLoc = lVal;
            if (seqVal > maxSeq) maxSeq = seqVal;
        }

        double effWRec = w.recency;
        double effWFreq = w.freq;
        double effWSlot = w.timeSlot;
        double effWLoc = (maxLoc > 1e-6) ? w.location : 0.0;
        double wSum = effWRec + effWFreq + effWSlot + effWLoc;
        if (wSum <= 1e-6) {
            effWFreq = 1.0;
            wSum = 1.0;
        }

        List<RecScore> result = new ArrayList<>(accMap.size());
        for (Map.Entry<String, Accumulator> entry : accMap.entrySet()) {
            String pkg = entry.getKey();
            Accumulator acc = entry.getValue();
            double[] d = rawDims.get(pkg);
            double rNorm = maxRecency > 1e-6 ? d[0] / maxRecency : 0.0;
            double fNorm = maxFreq > 1e-6 ? d[1] / maxFreq : 0.0;
            double sNorm = maxSlot > 1e-6 ? d[2] / maxSlot : 0.0;
            double lNorm = maxLoc > 1e-6 ? d[3] / maxLoc : 0.0;
            double seqNorm = maxSeq > 1e-6 ? d[4] / maxSeq : 0.0;
            double doseGap = d[5];
            double anchorNorm = d[6];

            double baseTotal = (effWRec * rNorm + effWFreq * fNorm + effWSlot * sNorm + effWLoc * lNorm) / wSum;
            // ATX 增量信号叠加：硬件锚点(+0.16) > 马尔可夫序列(+0.12) > DailyDose 习惯缺口(+0.08)
            double total = Math.min(1.35, baseTotal + seqNorm * 0.12 + doseGap * 0.08 + anchorNorm * 0.16);
            result.add(new RecScore(pkg, total, rNorm, fNorm, sNorm, lNorm,
                    seqNorm, doseGap, anchorNorm, acc.count, acc.lastUsedMs));
        }

        Collections.sort(result, new Comparator<RecScore>() {
            @Override
            public int compare(RecScore a, RecScore b) {
                int c = Double.compare(b.total, a.total);
                if (c != 0) return c;
                return Long.compare(b.lastUsedMs, a.lastUsedMs);
            }
        });
        return result;
    }

    private static long startOfDayMs(long nowMs) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    /** 计算 24 小时直方图的归一化香农熵（范围 [0, 1]）。 */
    private static double computeNormalizedEntropy(int[] buckets, int total) {
        if (total <= 1) return 0.0;
        double h = 0.0;
        for (int c : buckets) {
            if (c > 0) {
                double p = (double) c / total;
                h -= p * Math.log(p);
            }
        }
        return Math.min(1.0, h / Math.log(24.0));
    }

    public static double matchLocation(String locA, String locB) {
        if (locA == null || locB == null || locA.isEmpty() || locB.isEmpty()) {
            return 0.0;
        }
        if (locA.equals(locB)) {
            return 1.0;
        }
        if (locA.startsWith("wifi:") && locB.startsWith("wifi:")) {
            String ssidA = extractWifiSsid(locA);
            String ssidB = extractWifiSsid(locB);
            if (!ssidA.isEmpty() && ssidA.equals(ssidB)) {
                return 0.85;
            }
            return 0.0;
        }
        if (locA.startsWith("geo:") && locB.startsWith("geo:")) {
            int[] gA = parseGeoBucket(locA);
            int[] gB = parseGeoBucket(locB);
            if (gA != null && gB != null) {
                int dist = Math.max(Math.abs(gA[0] - gB[0]), Math.abs(gA[1] - gB[1]));
                if (dist == 0) return 1.0;
                if (dist == 1) return 0.60;
            }
        }
        return 0.0;
    }

    private static String extractWifiSsid(String loc) {
        String body = loc.substring(5);
        int bar = body.indexOf('|');
        return (bar >= 0 ? body.substring(0, bar) : body).trim();
    }

    private static int[] parseGeoBucket(String loc) {
        try {
            String body = loc.substring(4);
            int comma = body.indexOf(',');
            if (comma <= 0) return null;
            int lat = Integer.parseInt(body.substring(0, comma).trim());
            int lon = Integer.parseInt(body.substring(comma + 1).trim());
            return new int[]{lat, lon};
        } catch (Exception ignored) {
            return null;
        }
    }

    public static int circularHourDiff(int h1, int h2) {
        int d = Math.abs(h1 - h2) % 24;
        return Math.min(d, 24 - d);
    }

    /** 兼容 3 参入口。 */
    public static RankResult computeSearchRank(String rawQuery, AppCandidate app, double recScoreNorm) {
        return computeSearchRank(rawQuery, app, recScoreNorm, recScoreNorm, QueryClickSignal.NONE);
    }

    /** 兼容 4 参入口。 */
    public static RankResult computeSearchRank(String rawQuery, AppCandidate app,
                                               double recScoreNorm, double freqScoreNorm) {
        return computeSearchRank(rawQuery, app, recScoreNorm, freqScoreNorm, QueryClickSignal.NONE);
    }

    /** 输出当前生效的内部算法参数与常量摘要（供后台算法细节面板展示）。 */
    public static String formatAlgorithmSummary(Weights w, String lastAppLabel,
                                                String locDesc, String timeSlotDesc) {
        Weights eff = w != null ? w : Weights.defaults();
        double wSum = Math.max(1e-6, eff.recency + eff.freq + eff.timeSlot + eff.location);
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US,
                "零词基础权重：频次 %.0f%% · 近期 %.0f%% · 时段 %.0f%% · 位置 %.0f%%\n",
                eff.freq / wSum * 100.0, eff.recency / wSum * 100.0,
                eff.timeSlot / wSum * 100.0, eff.location / wSum * 100.0));
        sb.append("实时上下文：时段 ").append(timeSlotDesc != null ? timeSlotDesc : "-")
                .append(" | 位置与锚点 ").append(locDesc != null ? locDesc : "-").append('\n');
        sb.append("前序应用（马尔可夫锚）：")
                .append(lastAppLabel != null && !lastAppLabel.isEmpty() ? lastAppLabel : "(无)").append('\n');
        sb.append("ZKW 零词衰减与增量：近期半衰期 36h | 上下文/序列半衰期 7d | 高斯时段窗 ±2h | ")
                .append("香农熵抑制 1/(1+0.35H) | 15min 序列 +0.12 | DailyDose 缺口 +0.08 | 硬件锚点 +0.16\n");
        sb.append("搜索词法基准常量：CJK 别名 0.91 (EN 0.60) | 关键词/包名 0.59 | ")
                .append("词边界 +10/+9/+8/+7 | 长度调节 <=2(个×1.20,词×0.90) >=4(个×0.85,词×1.15)\n");
        sb.append("宏层级与点击门禁：T3精确(3000) > T2强前缀/首字母/混拼/包名段(2000) > ")
                .append("T1弱子串/1步错字容错(1000) | 3天精确 TopHit(+360~540) | 7天前缀反超(<=+220) | 词法硬门禁 T>=1");
        return sb.toString();
    }

    /**
     * 多重匹配 + Spotlight 点击学习 + 使用频率优先搜索排序：
     * - Macro Tier 3 (3000): 精确命中（中文/标题完全、全拼完全、中文全名拼音首字母完全如 zfb=支付宝、别名完全、完整包名精确）
     * - Macro Tier 2 (2000): 强前缀/首字母/简全混拼/包名段匹配
     * - Macro Tier 1 (1000): 弱子串或长词 1 步错字容错
     * - Macro Tier 0 (0):    未命中兜底
     */
    public static RankResult computeSearchRank(String rawQuery, AppCandidate app,
                                               double recScoreNorm, double freqScoreNorm,
                                               QueryClickSignal queryClick) {
        String q = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        String qCompact = stripDelims(q);

        double clampedRec = Math.max(0.0, Math.min(1.0, recScoreNorm));
        double clampedFreq = Math.max(0.0, Math.min(1.0, freqScoreNorm));
        double clickBoost = Math.min(80.0, Math.log1p(Math.max(0.0, app.localClickScore)) * 35.0);
        double basePersonal = clampedFreq * 320.0 + clampedRec * 160.0 + clickBoost;

        if (q.isEmpty()) {
            return new RankResult(0, 0, 0.0, 0.0, basePersonal, 0.0, 1.0, 1.0, basePersonal, "T0", "T0");
        }

        DimMatch dTitle = evalTitleMatch(app.title, q, qCompact);
        DimMatch dInitial = evalInitialMatch(app, qCompact);
        DimMatch dPinyinAlias = evalPinyinAndAliasMatch(app, q, qCompact);
        DimMatch dPkg = evalPackageMatch(app.pkg, qCompact);

        DimMatch[] dims = {dTitle, dInitial, dPinyinAlias, dPkg};
        int maxTier = 0;
        int matchedDims = 0;
        double primaryScore = 0.0;
        double secondaryScore = 0.0;
        List<String> hitTags = new ArrayList<>(4);

        for (DimMatch d : dims) {
            if (d.tier > 0) {
                matchedDims++;
                hitTags.add(d.tag);
                if (d.tier > maxTier) maxTier = d.tier;
            }
        }

        // 轻量 1 步错字容错：仅在查询 >= 4、非汉字、且无任何强命中（Tier < 2）时触发，不污染正常前缀排序
        if (maxTier < 2 && qCompact.length() >= 4 && !PinyinHelper.containsHanzi(qCompact)) {
            DimMatch fuzzy = evalOneEditTypoMatch(app, qCompact);
            if (fuzzy.tier > 0) {
                if (fuzzy.tier > maxTier) maxTier = fuzzy.tier;
                if (fuzzy.score > primaryScore) primaryScore = fuzzy.score;
                matchedDims = Math.max(1, matchedDims);
                hitTags.add(fuzzy.tag);
            }
        }

        for (DimMatch d : dims) {
            if (d.tier == maxTier && d.score > primaryScore) {
                primaryScore = d.score;
            }
        }
        boolean skippedPrimary = false;
        for (DimMatch d : dims) {
            if (d.tier == 0) continue;
            if (!skippedPrimary && d.tier == maxTier && d.score == primaryScore) {
                skippedPrimary = true;
                continue;
            }
            secondaryScore += d.score * 0.15;
        }

        double multiSynergy = 0.0;
        if (matchedDims == 2) multiSynergy = 45.0;
        else if (matchedDims == 3) multiSynergy = 80.0;
        else if (matchedDims >= 4) multiSynergy = 105.0;

        // 按查询长度自适应调节权重：短词（<=2）强化个人频率，长词（>=4）强化词法匹配精度
        double personalScale = (qCompact.length() <= 2) ? 1.20 : (qCompact.length() >= 4 ? 0.85 : 1.0);
        double matchScale = (qCompact.length() <= 2) ? 0.90 : (qCompact.length() >= 4 ? 1.15 : 1.0);

        double rawMatchBonus = (primaryScore + Math.min(40.0, secondaryScore) + multiSynergy) * matchScale;
        double matchBonus = Math.min(340.0, rawMatchBonus);
        double personalScore = Math.min(580.0, basePersonal * personalScale);

        // Spotlight Query-to-App 点击学习（硬词法门禁：仅 maxTier >= 1 允许获得 Top Hit 加权）
        double queryAffinity = 0.0;
        QueryClickSignal qcs = queryClick != null ? queryClick : QueryClickSignal.NONE;
        if (maxTier >= 1) {
            if (qcs.exact3dHits > 0) {
                // 3 天内用完全相同词点过：强 Top Hit 晋升（同层内稳居第一）
                queryAffinity = 360.0 + Math.min(180.0, Math.log1p(qcs.exact3dHits + qcs.weighted7dScore) * 85.0);
                hitTags.add("TopHit");
            } else if (qcs.weighted7dScore > 0.05) {
                // 7 天内前缀共享点击反超窗口
                queryAffinity = Math.min(220.0, Math.log1p(qcs.weighted7dScore) * 110.0 * Math.max(0.4, qcs.prefixRatio));
            }
        }

        double baseTierScore = maxTier * 1000.0;
        // 保证强匹配层（>=2120）在无 TopHit 记忆时依然稳压弱子串层（1000 + 340 + 580 = 1920）
        double finalScore = baseTierScore + matchBonus + personalScore + queryAffinity;
        String tierLabel = buildTierLabel(maxTier, hitTags);
        String hitTagsSummary = joinTags(hitTags);
        return new RankResult(maxTier, matchedDims, baseTierScore, matchBonus, personalScore,
                queryAffinity, matchScale, personalScale, finalScore, tierLabel, hitTagsSummary);
    }

    private static String joinTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) return "无";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tags.size(); i++) {
            if (i > 0) sb.append('+');
            sb.append(tags.get(i));
        }
        return sb.toString();
    }

    private static DimMatch evalTitleMatch(String rawTitle, String q, String qCompact) {
        String titleLower = rawTitle.trim().toLowerCase(Locale.ROOT);
        String titleCompact = stripDelims(titleLower);
        if (titleLower.isEmpty()) return DimMatch.NONE;

        if (titleLower.equals(q) || titleCompact.equals(qCompact)) {
            return new DimMatch(3, 225.0, "标题完全");
        }
        if (titleLower.startsWith(q) || (!qCompact.isEmpty() && titleCompact.startsWith(qCompact))) {
            double cov = Math.min(1.0, (double) qCompact.length() / Math.max(1, titleCompact.length()));
            return new DimMatch(2, 165.0 + cov * 55.0, "标题前缀");
        }
        int boundaryBonus = wordOrCamelBoundaryBonus(rawTitle, q);
        if (boundaryBonus > 0) {
            double cov = Math.min(1.0, (double) qCompact.length() / Math.max(1, titleCompact.length()));
            return new DimMatch(2, 130.0 + boundaryBonus * 2.0 + cov * 35.0, "词边界");
        }
        if (titleLower.contains(q) || (!qCompact.isEmpty() && titleCompact.contains(qCompact))) {
            double cov = Math.min(1.0, (double) qCompact.length() / Math.max(1, titleCompact.length()));
            return new DimMatch(1, 80.0 + cov * 45.0, "标题包含");
        }
        return DimMatch.NONE;
    }

    private static DimMatch evalInitialMatch(AppCandidate app, String qCompact) {
        if (qCompact.isEmpty() || PinyinHelper.containsHanzi(qCompact)) {
            return DimMatch.NONE;
        }
        Set<String> initialCandidates = new LinkedHashSet<>();
        addDelimTokens(app.forShort, initialCandidates);
        if (PinyinHelper.containsHanzi(app.title)) {
            initialCandidates.addAll(PinyinHelper.extractInitialVariants(app.title));
        }

        boolean isCjk = PinyinHelper.containsHanzi(app.title);
        DimMatch best = DimMatch.NONE;
        for (String init : initialCandidates) {
            if (init.isEmpty()) continue;
            DimMatch cur = matchInitialString(init, qCompact, true, isCjk);
            if (isBetter(cur, best)) best = cur;
        }
        if (app.aliasForShort != null) {
            for (String aliasShort : app.aliasForShort) {
                if (aliasShort == null) continue;
                Set<String> aliasTokens = new LinkedHashSet<>();
                addDelimTokens(aliasShort, aliasTokens);
                for (String norm : aliasTokens) {
                    DimMatch cur = matchInitialString(norm, qCompact, false, isCjk);
                    if (isBetter(cur, best)) best = cur;
                }
            }
        }
        return best;
    }

    private static DimMatch matchInitialString(String initials, String qCompact, boolean primaryTitle, boolean isCjk) {
        double cov = Math.min(1.0, (double) qCompact.length() / Math.max(1, initials.length()));
        double cjkFactor = isCjk ? WEIGHT_ALT_CJK : WEIGHT_ALT_EN;
        if (initials.equals(qCompact)) {
            if (primaryTitle && initials.length() >= 2) {
                return new DimMatch(3, 210.0 * (isCjk ? 1.0 : 0.92), "首字母全中");
            }
            return new DimMatch(2, (primaryTitle ? 185.0 : 155.0) * cjkFactor + cov * 40.0, "首字母");
        }
        if (initials.startsWith(qCompact)) {
            return new DimMatch(2, (primaryTitle ? 175.0 : 145.0) * cjkFactor + cov * 45.0, "首字母前缀");
        }
        if (qCompact.length() >= 2 && initials.contains(qCompact)) {
            return new DimMatch(1, (primaryTitle ? 95.0 : 75.0) * cjkFactor + cov * 35.0, "首字母包含");
        }
        return DimMatch.NONE;
    }

    private static DimMatch evalPinyinAndAliasMatch(AppCandidate app, String q, String qCompact) {
        DimMatch best = DimMatch.NONE;
        boolean isCjk = PinyinHelper.containsHanzi(app.title);
        double altWeight = isCjk ? WEIGHT_ALT_CJK : WEIGHT_ALT_EN;
        String pinyinLower = stripDelims(app.pinyin.toLowerCase(Locale.ROOT));
        String[] syllables = extractSyllables(app.splitPinyin);

        if (!qCompact.isEmpty() && !PinyinHelper.containsHanzi(qCompact)) {
            if (!pinyinLower.isEmpty()) {
                double cov = Math.min(1.0, (double) qCompact.length() / Math.max(1, pinyinLower.length()));
                if (qCompact.length() >= 2 && pinyinLower.equals(qCompact)) {
                    best = pickBetter(best, new DimMatch(3, 215.0, "全拼完全"));
                } else if (pinyinLower.startsWith(qCompact)) {
                    best = pickBetter(best, new DimMatch(2, 165.0 * altWeight + cov * 50.0, "拼音前缀"));
                } else if (syllables.length > 0 && matchesMixedPinyin(syllables, qCompact)) {
                    // iOS Spotlight 中文简全混拼（如 zhifb -> zhi fu bao, gaodedt -> gao de di tu）
                    best = pickBetter(best, new DimMatch(2, 168.0 * altWeight + cov * 45.0, "简全混拼"));
                } else if (matchesAnyWordPrefix(syllables, qCompact)) {
                    best = pickBetter(best, new DimMatch(2, 150.0 * altWeight + cov * 40.0, "音节前缀"));
                } else if (pinyinLower.contains(qCompact)) {
                    best = pickBetter(best, new DimMatch(1, 70.0 * altWeight + cov * 30.0, "拼音包含"));
                }
            } else if (syllables.length > 0 && matchesMixedPinyin(syllables, qCompact)) {
                best = pickBetter(best, new DimMatch(2, 168.0 * altWeight + 25.0, "简全混拼"));
            }
        }

        if (app.aliases != null) {
            for (String alias : app.aliases) {
                if (alias == null) continue;
                for (String part : splitMultiValue(alias)) {
                    String low = part.toLowerCase(Locale.ROOT);
                    String comp = stripDelims(low);
                    if (low.isEmpty()) continue;
                    double w = PinyinHelper.containsHanzi(part) || isCjk ? WEIGHT_ALT_CJK : WEIGHT_ALT_EN;
                    if (low.equals(q) || comp.equals(qCompact)) {
                        best = pickBetter(best, new DimMatch(3, 210.0 * w, "别名完全"));
                    } else if (low.startsWith(q) || (!qCompact.isEmpty() && comp.startsWith(qCompact))) {
                        double cov = Math.min(1.0, (double) qCompact.length() / Math.max(1, comp.length()));
                        best = pickBetter(best, new DimMatch(2, 160.0 * w + cov * 40.0, "别名前缀"));
                    } else if (low.contains(q) || (!qCompact.isEmpty() && comp.contains(qCompact))) {
                        best = pickBetter(best, new DimMatch(1, 75.0 * w, "别名包含"));
                    }
                }
            }
        }

        if (app.aliasPinyin != null && !qCompact.isEmpty() && !PinyinHelper.containsHanzi(qCompact)) {
            for (String ap : app.aliasPinyin) {
                if (ap == null) continue;
                for (String part : splitMultiValue(ap)) {
                    String comp = stripDelims(part.toLowerCase(Locale.ROOT));
                    if (comp.isEmpty()) continue;
                    if (comp.startsWith(qCompact)) {
                        best = pickBetter(best, new DimMatch(2, 145.0 * altWeight, "别名拼音"));
                    } else if (comp.contains(qCompact)) {
                        best = pickBetter(best, new DimMatch(1, 65.0 * altWeight, "别名拼音含"));
                    }
                }
            }
        }
        return best;
    }

    private static DimMatch evalPackageMatch(String rawPkg, String qCompact) {
        if (rawPkg == null || rawPkg.isEmpty() || qCompact.isEmpty() || PinyinHelper.containsHanzi(qCompact)) {
            return DimMatch.NONE;
        }
        String pkgLower = rawPkg.trim().toLowerCase(Locale.ROOT);
        if (pkgLower.equals(qCompact)) {
            return new DimMatch(3, 215.0, "包名完全");
        }

        if (qCompact.indexOf('.') >= 0) {
            if (pkgLower.startsWith(qCompact) || pkgLower.contains("." + qCompact)) {
                double cov = Math.min(1.0, (double) qCompact.length() / Math.max(1, pkgLower.length()));
                return new DimMatch(2, 165.0 + cov * 45.0, "包名路径");
            }
            if (pkgLower.contains(qCompact)) {
                return new DimMatch(1, 80.0, "包名包含");
            }
            return DimMatch.NONE;
        }

        String[] segments = pkgLower.split("[._-]+");
        DimMatch best = DimMatch.NONE;
        for (int i = 0; i < segments.length; i++) {
            String seg = segments[i];
            if (seg.isEmpty() || GENERIC_PKG_SEGMENTS.contains(seg)) {
                continue;
            }
            boolean isTail = (i == segments.length - 1);
            double cov = Math.min(1.0, (double) qCompact.length() / Math.max(1, seg.length()));
            if (seg.equals(qCompact)) {
                best = pickBetter(best, new DimMatch(2, (isTail ? 175.0 : 160.0) + cov * 30.0, "包名段全"));
            } else if (qCompact.length() >= 2 && seg.startsWith(qCompact)) {
                best = pickBetter(best, new DimMatch(2, (isTail ? 145.0 : 130.0) + cov * 40.0, "包名段前缀"));
            } else if (qCompact.length() >= 2 && seg.contains(qCompact)) {
                best = pickBetter(best, new DimMatch(1, (65.0 + cov * 30.0) * WEIGHT_KEYWORD_CJK, "包名包含"));
            }
        }
        return best;
    }

    /**
     * 轻量 1 步 Damerau-Levenshtein 拼写容错（删除/插入/替换/相邻换位）：
     * 按首个错字出现下标（0/1/2+）递减惩罚，首字母错字惩罚最重。
     */
    private static DimMatch evalOneEditTypoMatch(AppCandidate app, String qCompact) {
        List<String> targets = new ArrayList<>(4);
        String titleComp = stripDelims(app.title.toLowerCase(Locale.ROOT));
        if (!titleComp.isEmpty() && !PinyinHelper.containsHanzi(titleComp)) {
            targets.add(titleComp);
        }
        String pinyinComp = stripDelims(app.pinyin.toLowerCase(Locale.ROOT));
        if (!pinyinComp.isEmpty()) {
            targets.add(pinyinComp);
        }
        if (!app.pkg.isEmpty()) {
            String[] segs = app.pkg.toLowerCase(Locale.ROOT).split("[._-]+");
            if (segs.length > 0) {
                String tail = segs[segs.length - 1];
                if (!tail.isEmpty() && !GENERIC_PKG_SEGMENTS.contains(tail)) {
                    targets.add(tail);
                }
            }
        }

        double bestScore = 0.0;
        for (String target : targets) {
            if (target.length() < 4) continue;
            // 支持全串容错或等长前缀容错（如 ingres -> ingress 前 6 字或全 7 字）
            int errIdx = firstErrorIndexWithinOneEdit(qCompact, target);
            if (errIdx < 0 && target.length() > qCompact.length()) {
                errIdx = firstErrorIndexWithinOneEdit(qCompact, target.substring(0, qCompact.length()));
            }
            if (errIdx >= 0) {
                // index 0 错字惩罚最重（0.65），index 1（0.80），index >= 2（0.95）
                double posFactor = (errIdx == 0) ? 0.65 : (errIdx == 1 ? 0.80 : 0.95);
                double score = 95.0 * posFactor;
                if (score > bestScore) bestScore = score;
            }
        }
        return bestScore > 0.0 ? new DimMatch(1, bestScore, "容错") : DimMatch.NONE;
    }

    /**
     * 判断 query 与 target 是否在 1 步 Damerau-Levenshtein 距离内；
     * 若是，返回首个失配字符下标（>=0），否则返回 -1。
     */
    static int firstErrorIndexWithinOneEdit(String a, String b) {
        int la = a.length();
        int lb = b.length();
        if (Math.abs(la - lb) > 1) return -1;
        int i = 0;
        int minLen = Math.min(la, lb);
        while (i < minLen && a.charAt(i) == b.charAt(i)) {
            i++;
        }
        if (i == la && i == lb) return -1; // 完全相同不是容错
        if (la == lb) {
            // 单字符替换
            if (a.substring(i + 1).equals(b.substring(i + 1))) {
                return i;
            }
            // 相邻字符换位（如 ingrses vs ingress）
            if (i + 1 < la
                    && a.charAt(i) == b.charAt(i + 1)
                    && a.charAt(i + 1) == b.charAt(i)
                    && a.substring(i + 2).equals(b.substring(i + 2))) {
                return i;
            }
            return -1;
        }
        // 单字符删除或插入
        if (la < lb) {
            return a.substring(i).equals(b.substring(i + 1)) ? i : -1;
        }
        return a.substring(i + 1).equals(b.substring(i)) ? i : -1;
    }

    /**
     * 中文简全混拼回溯匹配：
     * 从任意起始音节（优先第 0 音节）起，每个连续音节可消耗 query 中的「仅首字母 / 音节前缀 / 完整音节」，
     * 如 ["zhi","fu","bao"] 可匹配 "zfb"、"zhifb"、"zhifub"、"zfb"、"fub"。
     */
    static boolean matchesMixedPinyin(String[] syllables, String query) {
        if (syllables == null || syllables.length == 0 || query == null || query.isEmpty()) {
            return false;
        }
        // 要求从第 0 个音节起连续匹配，确保属于强前缀语义（不把尾音节碎片误抬进 T2）
        return matchSyllableAt(syllables, 0, query, 0);
    }

    private static boolean matchSyllableAt(String[] syllables, int sIdx, String query, int qIdx) {
        if (qIdx >= query.length()) return true;
        if (sIdx >= syllables.length) return false;
        String syl = syllables[sIdx];
        if (syl.isEmpty()) {
            return matchSyllableAt(syllables, sIdx + 1, query, qIdx);
        }
        if (query.charAt(qIdx) != syl.charAt(0)) {
            return false;
        }
        // 1. 尝试完整音节匹配（如 "zhi"）
        if (query.startsWith(syl, qIdx)) {
            if (matchSyllableAt(syllables, sIdx + 1, query, qIdx + syl.length())) {
                return true;
            }
        }
        // 2. 尝试仅用首字母推进下一音节（如 "z" -> 接 "fu"）
        if (matchSyllableAt(syllables, sIdx + 1, query, qIdx + 1)) {
            return true;
        }
        // 3. 若已到达 query 尾部，允许匹配当前音节任意长度前缀（如 "zhif" 的 "f" 或 "zhifu" 的 "fu"）
        int rem = query.length() - qIdx;
        if (rem < syl.length() && syl.startsWith(query.substring(qIdx))) {
            return true;
        }
        return false;
    }

    /**
     * 词边界梯度加分：
     * 空格后 +10、标点后 +9、CJK 跨脚本边界 +8、驼峰或数字边界 +7。
     */
    private static int wordOrCamelBoundaryBonus(String rawTitle, String qLower) {
        if (rawTitle == null || rawTitle.isEmpty() || qLower == null || qLower.isEmpty()) {
            return 0;
        }
        String lower = rawTitle.toLowerCase(Locale.ROOT);
        int bestBonus = 0;
        for (int i = 1; i < rawTitle.length(); i++) {
            char prev = rawTitle.charAt(i - 1);
            char cur = rawTitle.charAt(i);
            int bonus = boundaryBonus(prev, cur);
            if (bonus > 0 && lower.startsWith(qLower, i)) {
                if (bonus > bestBonus) bestBonus = bonus;
            }
        }
        return bestBonus;
    }

    private static int boundaryBonus(char prev, char cur) {
        int pCls = charClass(prev);
        int cCls = charClass(cur);
        if (pCls == 0) return 10; // 空格后首字
        if (pCls == 2) return 9;  // 标点后首字
        if ((pCls == 1) != (cCls == 1)) return 8; // CJK 与英文/数字跨脚本边界
        if (pCls == 3 && cCls == 4) return 7; // 驼峰 aB
        if (pCls != 1 && ((pCls == 5) != (cCls == 5))) return 7; // 数字与字母边界
        return 0;
    }

    private static int charClass(char c) {
        if (Character.isWhitespace(c)) return 0;
        if (c >= 'a' && c <= 'z') return 3;
        if (c >= 'A' && c <= 'Z') return 4;
        if (c >= '0' && c <= '9') return 5;
        if (c == '-' || c == '_' || c == '.' || c == '/' || c == ':' || c == '+' || c == '&') return 2;
        return 1; // CJK 或其他符号
    }

    private static boolean isBetter(DimMatch candidate, DimMatch current) {
        if (candidate.tier != current.tier) {
            return candidate.tier > current.tier;
        }
        return candidate.score > current.score;
    }

    private static DimMatch pickBetter(DimMatch a, DimMatch b) {
        return isBetter(b, a) ? b : a;
    }

    private static String buildTierLabel(int maxTier, List<String> hitTags) {
        if (maxTier == 0 || hitTags.isEmpty()) {
            return "T0兜底";
        }
        StringBuilder sb = new StringBuilder();
        sb.append('T').append(maxTier);
        int show = Math.min(2, hitTags.size());
        for (int i = 0; i < show; i++) {
            if (i > 0) sb.append('+');
            sb.append(hitTags.get(i));
        }
        if (hitTags.size() > 2) {
            sb.append('×').append(hitTags.size());
        }
        return sb.toString();
    }

    private static String stripDelims(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isWhitespace(c) && c != ';') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String[] extractSyllables(String rawSplitPinyin) {
        if (rawSplitPinyin == null || rawSplitPinyin.trim().isEmpty()) {
            return new String[0];
        }
        String[] raw = rawSplitPinyin.toLowerCase(Locale.ROOT).split("[;,\\s]+");
        List<String> out = new ArrayList<>(raw.length);
        for (String p : raw) {
            if (!p.isEmpty()) out.add(p);
        }
        return out.toArray(new String[0]);
    }

    private static void addDelimTokens(String raw, Set<String> out) {
        if (raw == null || raw.isEmpty()) return;
        for (String part : raw.toLowerCase(Locale.ROOT).split("[;\\s,]+")) {
            if (!part.isEmpty()) out.add(part);
        }
    }

    private static List<String> splitMultiValue(String raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (String p : raw.split("[;]+")) {
            String t = p.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    private static boolean matchesAnyWordPrefix(String[] parts, String qCompact) {
        if (parts == null || parts.length == 0 || qCompact == null || qCompact.isEmpty()) {
            return false;
        }
        if (parts[0].startsWith(qCompact)) {
            return true;
        }
        for (int i = 0; i < parts.length; i++) {
            StringBuilder joined = new StringBuilder();
            for (int j = i; j < parts.length; j++) {
                joined.append(parts[j]);
                if (joined.length() >= qCompact.length()) {
                    if (joined.toString().startsWith(qCompact)) {
                        return true;
                    }
                    break;
                }
            }
        }
        return false;
    }
}
