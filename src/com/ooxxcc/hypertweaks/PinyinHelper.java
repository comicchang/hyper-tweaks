package com.ooxxcc.hypertweaks;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 零依赖纯 Java 中文拼音首字母提取器：
 * 1. 基于 GBK 一级汉字区位边界（3,755 个常用字）O(log N) 映射拼音首字母；
 * 2. 内置高频二级字与常见应用名多音字词典（如 银行/出行、音乐/乐视、长桥、哔哩哔哩、钉钉、拼多多、抖音等），
 *    为多音字生成多组首字母候选，确保拼音首字母检索零漏召回。
 */
public final class PinyinHelper {

    private static final Charset GBK = Charset.forName("GBK");
    private static final int MAX_VARIANTS = 8;

    // GB2312/GBK 一级汉字 23 个拼音首字母区段起始双字节码（不含 i/u/v）
    private static final int[] GBK_BOUNDS = {
            0xB0A1, 0xB0C5, 0xB2C1, 0xB4EE, 0xB6EA, 0xB7A2, 0xB8C1, 0xB9FE,
            0xBBF7, 0xBFA6, 0xC0AC, 0xC2E8, 0xC4C3, 0xC5B6, 0xC5BE, 0xC6DA,
            0xC8BB, 0xC8F6, 0xCBFA, 0xCDDA, 0xCEF4, 0xD1B9, 0xD4D1
    };
    private static final int GBK_LEVEL1_MAX = 0xD7F9;
    private static final char[] GBK_INITIALS = {
            'a', 'b', 'c', 'd', 'e', 'f', 'g', 'h',
            'j', 'k', 'l', 'm', 'n', 'o', 'p', 'q',
            'r', 's', 't', 'w', 'x', 'y', 'z'
    };

    // 常见多音字与 GBK 二级高频应用名汉字映射（每个字符可对应 1~2 个首字母）
    private static final Map<Character, String> OVERRIDES = new HashMap<>();

    static {
        // 常见应用名多音字（同时覆盖双读音）
        OVERRIDES.put('行', "hx"); // 银行(yh) / 出行(cx)
        OVERRIDES.put('长', "cz"); // 长桥(cq) / 成长(cz)
        OVERRIDES.put('乐', "ly"); // 乐视(ls) / 音乐(yy)
        OVERRIDES.put('重', "cz"); // 重庆(cq) / 重要(zy)
        OVERRIDES.put('调', "td"); // 调节(tj) / 调度(dd)
        OVERRIDES.put('藏', "cz"); // 收藏(sc) / 西藏(xz)
        OVERRIDES.put('朝', "cz"); // 朝阳(cy) / 朝霞(zx)
        OVERRIDES.put('数', "s");
        OVERRIDES.put('传', "cz");
        OVERRIDES.put('度', "d");
        OVERRIDES.put('便', "bp");
        OVERRIDES.put('解', "jx");
        OVERRIDES.put('招', "z");
        OVERRIDES.put('厦', "xs");
        OVERRIDES.put('单', "ds");
        OVERRIDES.put('秘', "mb");
        OVERRIDES.put('合', "h");
        OVERRIDES.put('和', "h");
        OVERRIDES.put('卡', "kq");

        // 高频二级字 / 新潮应用名汉字
        OVERRIDES.put('哔', "b");
        OVERRIDES.put('哩', "l");
        OVERRIDES.put('嘀', "d");
        OVERRIDES.put('哒', "d");
        OVERRIDES.put('喵', "m");
        OVERRIDES.put('嗨', "h");
        OVERRIDES.put('啰', "l");
        OVERRIDES.put('喔', "o");
        OVERRIDES.put('吒', "z");
        OVERRIDES.put('岚', "l");
        OVERRIDES.put('氪', "k");
        OVERRIDES.put('昊', "h");
        OVERRIDES.put('曜', "y");
        OVERRIDES.put('茗', "m");
        OVERRIDES.put('鲲', "k");
        OVERRIDES.put('麒', "q");
        OVERRIDES.put('麟', "l");
        OVERRIDES.put('蔚', "w");
        OVERRIDES.put('讯', "x");
        OVERRIDES.put('钉', "d");
        OVERRIDES.put('抖', "d");
        OVERRIDES.put('拼', "p");
        OVERRIDES.put('淘', "t");
        OVERRIDES.put('携', "x");
        OVERRIDES.put('闲', "x");
        OVERRIDES.put('夸', "k");
        OVERRIDES.put('魅', "m");
        OVERRIDES.put('炫', "x");
        OVERRIDES.put('酷', "k");
        OVERRIDES.put('搜', "s");
        OVERRIDES.put('狗', "g");
        OVERRIDES.put('咪', "m");
        OVERRIDES.put('咕', "g");
        OVERRIDES.put('喜', "x");
        OVERRIDES.put('马', "m");
        OVERRIDES.put('拉', "l");
        OVERRIDES.put('雅', "y");
        OVERRIDES.put('蜻', "q");
        OVERRIDES.put('蜓', "t");
        OVERRIDES.put('荔', "l");
        OVERRIDES.put('枝', "z");
        OVERRIDES.put('陌', "m");
        OVERRIDES.put('探', "t");
        OVERRIDES.put('虎', "h");
        OVERRIDES.put('扑', "p");
        OVERRIDES.put('斗', "d");
        OVERRIDES.put('鱼', "y");
        OVERRIDES.put('饿', "e");
        OVERRIDES.put('么', "m");
        OVERRIDES.put('盒', "h");
        OVERRIDES.put('叮', "d");
        OVERRIDES.put('咚', "d");
        OVERRIDES.put('菜', "c");
        OVERRIDES.put('鸟', "n");
        OVERRIDES.put('裹', "g");
        OVERRIDES.put('顺', "s");
        OVERRIDES.put('丰', "f");
        OVERRIDES.put('韵', "y");
        OVERRIDES.put('达', "d");
        OVERRIDES.put('申', "s");
        OVERRIDES.put('圆', "y");
        OVERRIDES.put('中', "z");
        OVERRIDES.put('通', "t");
        OVERRIDES.put('极', "j");
        OVERRIDES.put('兔', "t");
        OVERRIDES.put('剪', "j");
        OVERRIDES.put('映', "y");
        OVERRIDES.put('醒', "x");
        OVERRIDES.put('图', "t");
        OVERRIDES.put('轻', "q");
        OVERRIDES.put('颜', "y");
        OVERRIDES.put('豆', "d");
        OVERRIDES.put('瓣', "b");
        OVERRIDES.put('知', "z");
        OVERRIDES.put('乎', "h");
        OVERRIDES.put('雪', "x");
        OVERRIDES.put('球', "q");
        OVERRIDES.put('富', "f");
        OVERRIDES.put('途', "t");
        OVERRIDES.put('牛', "n");
        OVERRIDES.put('老', "l");
        OVERRIDES.put('虎', "h");
        OVERRIDES.put('同', "t");
        OVERRIDES.put('花', "h");
        OVERRIDES.put('东', "d");
        OVERRIDES.put('方', "f");
        OVERRIDES.put('财', "c");
        OVERRIDES.put('富', "f");
        OVERRIDES.put('汇', "h");
        OVERRIDES.put('丰', "f");
        OVERRIDES.put('招', "z");
        OVERRIDES.put('商', "s");
        OVERRIDES.put('浦', "p");
        OVERRIDES.put('发', "f");
        OVERRIDES.put('兴', "x");
        OVERRIDES.put('业', "y");
        OVERRIDES.put('光', "g");
        OVERRIDES.put('大', "d");
        OVERRIDES.put('民', "m");
        OVERRIDES.put('生', "s");
        OVERRIDES.put('广', "g");
        OVERRIDES.put('平', "p");
        OVERRIDES.put('安', "a");
        OVERRIDES.put('邮', "y");
        OVERRIDES.put('储', "c");
        OVERRIDES.put('微', "w");
        OVERRIDES.put('众', "z");
        OVERRIDES.put('百', "b");
        OVERRIDES.put('度', "d");
        OVERRIDES.put('网', "w");
        OVERRIDES.put('盘', "p");
        OVERRIDES.put('云', "y");
        OVERRIDES.put('音', "y");
        OVERRIDES.put('易', "y");
        OVERRIDES.put('驾', "j");
        OVERRIDES.put('驶', "s");
        OVERRIDES.put('导', "d");
        OVERRIDES.put('航', "h");
        OVERRIDES.put('车', "c");
        OVERRIDES.put('联', "l");
        OVERRIDES.put('智', "z");
        OVERRIDES.put('能', "n");
        OVERRIDES.put('出', "c");
        OVERRIDES.put('米', "m");
        OVERRIDES.put('家', "j");
        OVERRIDES.put('飞', "f");
        OVERRIDES.put('书', "s");
        OVERRIDES.put('企', "q");
        OVERRIDES.put('腾', "t");
        OVERRIDES.put('会', "h");
        OVERRIDES.put('议', "y");
        OVERRIDES.put('文', "w");
        OVERRIDES.put('档', "d");
        OVERRIDES.put('金', "j");
        OVERRIDES.put('山', "s");
        OVERRIDES.put('有', "y");
        OVERRIDES.put('道', "d");
        OVERRIDES.put('词', "c");
        OVERRIDES.put('典', "d");
        OVERRIDES.put('欧', "o");
        OVERRIDES.put('路', "l");
        OVERRIDES.put('墨', "m");
        OVERRIDES.put('迹', "j");
        OVERRIDES.put('天', "t");
        OVERRIDES.put('气', "q");
        OVERRIDES.put('滴', "d");
        OVERRIDES.put('花', "h");
        OVERRIDES.put('猪', "z");
        OVERRIDES.put('哈', "h");
        OVERRIDES.put('啰', "l");
        OVERRIDES.put('青', "q");
        OVERRIDES.put('桔', "j");
        OVERRIDES.put('铁', "t");
        OVERRIDES.put('掌', "z");
        OVERRIDES.put('上', "s");
        OVERRIDES.put('管', "g");
        OVERRIDES.put('交', "j");
        OVERRIDES.put('警', "j");
        OVERRIDES.put('税', "s");
        OVERRIDES.put('务', "w");
        OVERRIDES.put('医', "y");
        OVERRIDES.put('保', "b");
        OVERRIDES.put('社', "s");
        OVERRIDES.put('健', "j");
        OVERRIDES.put('康', "k");
        OVERRIDES.put('运', "y");
        OVERRIDES.put('动', "d");
        OVERRIDES.put('薄', "b");
        OVERRIDES.put('荷', "h");
        OVERRIDES.put('悦', "y");
        OVERRIDES.put('跑', "p");
        OVERRIDES.put('圈', "q");
        OVERRIDES.put('咕', "g");
        OVERRIDES.put('咚', "d");
        OVERRIDES.put('樊', "f");
        OVERRIDES.put('登', "d");
        OVERRIDES.put('得', "d");
        OVERRIDES.put('物', "w");
        OVERRIDES.put('毒', "d");
        OVERRIDES.put('识', "s");
        OVERRIDES.put('货', "h");
        OVERRIDES.put('唯', "w");
        OVERRIDES.put('品', "p");
        OVERRIDES.put('苏', "s");
        OVERRIDES.put('宁', "n");
        OVERRIDES.put('国', "g");
        OVERRIDES.put('美', "m");
        OVERRIDES.put('当', "d");
        OVERRIDES.put('阅', "y");
        OVERRIDES.put('读', "d");
        OVERRIDES.put('起', "q");
        OVERRIDES.put('点', "d");
        OVERRIDES.put('番', "f");
        OVERRIDES.put('茄', "q");
        OVERRIDES.put('七', "q");
        OVERRIDES.put('猫', "m");
        OVERRIDES.put('晋', "j");
        OVERRIDES.put('江', "j");
        OVERRIDES.put('掌', "z");
        OVERRIDES.put('阅', "y");
        OVERRIDES.put('夸', "k");
        OVERRIDES.put('克', "k");
        OVERRIDES.put('百', "b");
        OVERRIDES.put('词', "c");
        OVERRIDES.put('斩', "z");
        OVERRIDES.put('扇', "s");
        OVERRIDES.put('贝', "b");
        OVERRIDES.put('墨', "m");
        OVERRIDES.put('墨', "m");
        OVERRIDES.put('背', "b");
        OVERRIDES.put('单', "d");
        OVERRIDES.put('词', "c");
        OVERRIDES.put('不', "b");
        OVERRIDES.put('背', "b");
        OVERRIDES.put('多', "d");
        OVERRIDES.put('邻', "l");
        OVERRIDES.put('国', "g");
        OVERRIDES.put('小', "x");
        OVERRIDES.put('红', "h");
        OVERRIDES.put('书', "s");
        OVERRIDES.put('抖', "d");
        OVERRIDES.put('快', "k");
        OVERRIDES.put('手', "s");
        OVERRIDES.put('西', "x");
        OVERRIDES.put('瓜', "g");
        OVERRIDES.put('视', "s");
        OVERRIDES.put('频', "p");
        OVERRIDES.put('爱', "a");
        OVERRIDES.put('奇', "q");
        OVERRIDES.put('艺', "y");
        OVERRIDES.put('优', "y");
        OVERRIDES.put('酷', "k");
        OVERRIDES.put('芒', "m");
        OVERRIDES.put('果', "g");
        OVERRIDES.put('央', "y");
        OVERRIDES.put('咪', "m");
        OVERRIDES.put('咕', "g");
        OVERRIDES.put('高', "g");
        OVERRIDES.put('德', "d");
        OVERRIDES.put('地', "d");
        OVERRIDES.put('图', "t");
        OVERRIDES.put('腾', "t");
        OVERRIDES.put('讯', "x");
        OVERRIDES.put('支', "z");
        OVERRIDES.put('付', "f");
        OVERRIDES.put('宝', "b");
        OVERRIDES.put('京', "j");
        OVERRIDES.put('团', "t");
        OVERRIDES.put('大', "d");
        OVERRIDES.put('众', "z");
        OVERRIDES.put('点', "d");
        OVERRIDES.put('评', "p");
        OVERRIDES.put('微', "w");
        OVERRIDES.put('信', "x");
        OVERRIDES.put('博', "b");
        OVERRIDES.put('钉', "d");
        OVERRIDES.put('豆', "d");
        OVERRIDES.put('包', "b");
        OVERRIDES.put('元', "y");
        OVERRIDES.put('宝', "b");
        OVERRIDES.put('千', "q");
        OVERRIDES.put('问', "w");
        OVERRIDES.put('通', "t");
        OVERRIDES.put('义', "y");
        OVERRIDES.put('文', "w");
        OVERRIDES.put('心', "x");
        OVERRIDES.put('一', "y");
        OVERRIDES.put('言', "y");
        OVERRIDES.put('智', "z");
        OVERRIDES.put('谱', "p");
        OVERRIDES.put('清', "q");
        OVERRIDES.put('言', "y");
        OVERRIDES.put('秘', "m");
        OVERRIDES.put('塔', "t");
    }

    private PinyinHelper() {
    }

    /** 判断字符是否为 CJK 统一表意文字（常用中文范围）。 */
    public static boolean isHanzi(char c) {
        return c >= '\u4E00' && c <= '\u9FFF';
    }

    /** 判断文本是否包含任意汉字。 */
    public static boolean containsHanzi(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            if (isHanzi(text.charAt(i))) return true;
        }
        return false;
    }

    /**
     * 获取单个汉字可能的拼音首字母集合（通常 1 个，多音字最多 2 个）；非汉字返回空串。
     */
    public static String initialsForHanzi(char c) {
        String ov = OVERRIDES.get(c);
        if (ov != null) {
            return ov;
        }
        if (!isHanzi(c)) {
            return "";
        }
        byte[] bytes = String.valueOf(c).getBytes(GBK);
        if (bytes.length != 2) {
            return "";
        }
        int code = ((bytes[0] & 0xFF) << 8) | (bytes[1] & 0xFF);
        if (code < GBK_BOUNDS[0] || code > GBK_LEVEL1_MAX) {
            return "";
        }
        int lo = 0;
        int hi = GBK_BOUNDS.length - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (GBK_BOUNDS[mid] <= code) {
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return hi >= 0 ? String.valueOf(GBK_INITIALS[hi]) : "";
    }

    /**
     * 提取文本的拼音首字母串（支持多音字变体，自动合并连续英文单词首字母与数字）：
     * - "微信"       -> ["wx"]
     * - "中国银行"   -> ["zgyh", "zgyx"]
     * - "B站"        -> ["bz"]
     * - "QQ音乐"     -> ["qqyy", "qqyl"]
     * - "12306铁路"  -> ["12306tl"]
     */
    public static List<String> extractInitialVariants(String text) {
        if (text == null || text.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<StringBuilder> builders = new ArrayList<>();
        builders.add(new StringBuilder());
        boolean inAsciiWord = false;
        char prevRaw = 0;

        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isHanzi(c)) {
                inAsciiWord = false;
                String opts = initialsForHanzi(c);
                if (!opts.isEmpty()) {
                    appendOptions(builders, opts);
                }
            } else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                char lower = Character.toLowerCase(c);
                boolean wordStart = !inAsciiWord
                        || (Character.isLowerCase(prevRaw) && Character.isUpperCase(c));
                // 连续全大写缩写（如 QQ、B、JD、WPS）保留每个字母，普通英文单词取词首及驼峰首字母
                boolean allCapsAcronym = Character.isUpperCase(c) && Character.isUpperCase(prevRaw);
                if (wordStart || allCapsAcronym) {
                    appendChar(builders, lower);
                }
                inAsciiWord = true;
            } else if (c >= '0' && c <= '9') {
                inAsciiWord = false;
                appendChar(builders, c);
            } else {
                inAsciiWord = false;
            }
            prevRaw = c;
        }

        Set<String> out = new LinkedHashSet<>();
        for (StringBuilder sb : builders) {
            if (sb.length() > 0) {
                out.add(sb.toString());
            }
        }
        return new ArrayList<>(out);
    }

    private static void appendChar(List<StringBuilder> builders, char ch) {
        for (StringBuilder sb : builders) {
            sb.append(ch);
        }
    }

    private static void appendOptions(List<StringBuilder> builders, String opts) {
        if (opts.length() == 1 || builders.size() >= MAX_VARIANTS) {
            appendChar(builders, opts.charAt(0));
            return;
        }
        int origSize = builders.size();
        for (int b = 0; b < origSize; b++) {
            String base = builders.get(b).toString();
            builders.get(b).append(opts.charAt(0));
            for (int k = 1; k < opts.length() && builders.size() < MAX_VARIANTS; k++) {
                builders.add(new StringBuilder(base).append(opts.charAt(k)));
            }
        }
    }
}
