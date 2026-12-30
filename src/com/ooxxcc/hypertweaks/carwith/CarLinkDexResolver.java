package com.ooxxcc.hypertweaks.carwith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * CarWith (com.miui.carlink) 轻量 DEX 字节码符号解析器（纯 Java，无 Android 依赖）。
 *
 * 自动适配 CarWith 各版本混淆漂移（如 4.0.20/4.0.23 的 o1.j / a2 与 4.0.25 的 o1.i / f2）：
 * 1. 全屏投屏门控：定位 FloatingWindCastWrapper 的 (II)V 分发方法，提取其调用的混淆工具类 (String)Z 方法；
 * 2. 反射诊断钩子：扫描 com.carwith.common.utils.* 中引用 "setAppWindowCastWhiteList" / "addThirdCastAppSet"
 *    的对应方法（Bundle / List 参数）。
 */
public final class CarLinkDexResolver {

    static final String DESC_FLOATING_WRAPPER =
            "Lcom/carwith/launcher/surface/FloatingWindCastWrapper;";
    static final String PREFIX_UTILS = "Lcom/carwith/common/utils/";

    public static final class Symbols {
        public final String fullscreenClass;
        public final String fullscreenMethod;
        public final String reflectorClass;
        public final String setWhiteListMethod;
        public final String addThirdCastMethod;

        public Symbols(
                String fullscreenClass,
                String fullscreenMethod,
                String reflectorClass,
                String setWhiteListMethod,
                String addThirdCastMethod) {
            this.fullscreenClass = fullscreenClass;
            this.fullscreenMethod = fullscreenMethod;
            this.reflectorClass = reflectorClass;
            this.setWhiteListMethod = setWhiteListMethod;
            this.addThirdCastMethod = addThirdCastMethod;
        }

        public static Symbols empty() {
            return new Symbols(null, null, null, null, null);
        }

        @Override
        public String toString() {
            return "fs=" + fullscreenClass + "." + fullscreenMethod
                    + " refl=" + reflectorClass
                    + " setWL=" + setWhiteListMethod
                    + " addThird=" + addThirdCastMethod;
        }
    }

    private CarLinkDexResolver() {
    }

    public static Symbols resolveFromApk(String apkPath) {
        if (apkPath == null || apkPath.isEmpty()) {
            return Symbols.empty();
        }
        File file = new File(apkPath);
        if (!file.isFile()) {
            return Symbols.empty();
        }
        Builder out = new Builder();
        try (ZipFile zip = new ZipFile(file)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".dex") || name.indexOf('/') >= 0) {
                    continue;
                }
                byte[] dex = readAll(zip.getInputStream(entry), (int) entry.getSize());
                scanDex(dex, out);
                if (out.isComplete()) {
                    break;
                }
            }
        } catch (Throwable ignored) {
        }
        return out.build();
    }

    public static Symbols resolveFromDexBytes(byte[] dex) {
        Builder out = new Builder();
        if (dex != null && dex.length >= 112) {
            scanDex(dex, out);
        }
        return out.build();
    }

    private static final class Builder {
        String fullscreenClass;
        String fullscreenMethod;
        String reflectorClass;
        String setWhiteListMethod;
        String addThirdCastMethod;

        boolean isComplete() {
            return fullscreenClass != null
                    && reflectorClass != null
                    && setWhiteListMethod != null
                    && addThirdCastMethod != null;
        }

        Symbols build() {
            return new Symbols(
                    fullscreenClass,
                    fullscreenMethod,
                    reflectorClass,
                    setWhiteListMethod,
                    addThirdCastMethod);
        }
    }

    private static void scanDex(byte[] data, Builder out) {
        if (data == null || data.length < 112) return;
        if (data[0] != 'd' || data[1] != 'e' || data[2] != 'x' || data[3] != '\n') return;

        DexReader dex = new DexReader(data);
        for (int ci = 0; ci < dex.classDefsSize; ci++) {
            int off = dex.classDefsOff + ci * 32;
            String cname = dex.type(dex.u32(off));
            if (out.fullscreenClass == null && DESC_FLOATING_WRAPPER.equals(cname)) {
                int cdOff = dex.u32(off + 24);
                if (cdOff != 0) {
                    inspectFloatingWrapper(dex, cdOff, out);
                }
            } else if ((out.setWhiteListMethod == null || out.addThirdCastMethod == null)
                    && cname.startsWith(PREFIX_UTILS) && cname.indexOf('$') < 0) {
                int cdOff = dex.u32(off + 24);
                if (cdOff != 0) {
                    inspectUtilsClass(dex, cname, cdOff, out);
                }
            }
            if (out.isComplete()) {
                return;
            }
        }
    }

    private static void inspectFloatingWrapper(DexReader dex, int classDataOff, Builder out) {
        int[] p = {classDataOff};
        int sfCnt = dex.uleb(p);
        int ifCnt = dex.uleb(p);
        int dmCnt = dex.uleb(p);
        int vmCnt = dex.uleb(p);
        dex.skipFields(p, sfCnt);
        dex.skipFields(p, ifCnt);

        for (int kind = 0; kind < 2; kind++) {
            int cnt = (kind == 0) ? dmCnt : vmCnt;
            int methodIdx = 0;
            for (int i = 0; i < cnt; i++) {
                methodIdx += dex.uleb(p);
                dex.uleb(p);
                int codeOff = dex.uleb(p);
                if (codeOff == 0) continue;

                String proto = dex.methodProto(methodIdx);
                if (!"(II)V".equals(proto)) continue;

                CodeRefs refs = dex.scanCode(codeOff);
                for (String call : refs.calls) {
                    if (!call.endsWith("(Ljava/lang/String;)Z")) continue;
                    int arrow = call.indexOf("->");
                    if (arrow <= 2) continue;
                    String targetDesc = call.substring(0, arrow);
                    if (targetDesc.startsWith("Lcom/carwith/")
                            || targetDesc.startsWith("Landroid/")
                            || targetDesc.startsWith("Ljava/")
                            || targetDesc.startsWith("Lkotlin/")) {
                        continue;
                    }
                    String mName = call.substring(arrow + 2, call.indexOf('(', arrow + 2));
                    out.fullscreenClass = descriptorToClassName(targetDesc);
                    out.fullscreenMethod = mName;
                    return;
                }
            }
        }
    }

    private static void inspectUtilsClass(DexReader dex, String cname, int classDataOff, Builder out) {
        int[] p = {classDataOff};
        int sfCnt = dex.uleb(p);
        int ifCnt = dex.uleb(p);
        int dmCnt = dex.uleb(p);
        int vmCnt = dex.uleb(p);
        dex.skipFields(p, sfCnt);
        dex.skipFields(p, ifCnt);

        for (int kind = 0; kind < 2; kind++) {
            int cnt = (kind == 0) ? dmCnt : vmCnt;
            int methodIdx = 0;
            for (int i = 0; i < cnt; i++) {
                methodIdx += dex.uleb(p);
                dex.uleb(p);
                int codeOff = dex.uleb(p);
                if (codeOff == 0) continue;

                String proto = dex.methodProto(methodIdx);
                boolean isBundle = "(Landroid/os/Bundle;)V".equals(proto);
                boolean isList = "(Ljava/util/List;)V".equals(proto);
                if (!isBundle && !isList) continue;

                CodeRefs refs = dex.scanCode(codeOff);
                if (isBundle && containsSubstring(refs.strings, "setAppWindowCastWhiteList")) {
                    out.reflectorClass = descriptorToClassName(cname);
                    out.setWhiteListMethod = dex.methodName(methodIdx);
                }
                if (isList && containsSubstring(refs.strings, "addThirdCastAppSet")) {
                    out.reflectorClass = descriptorToClassName(cname);
                    out.addThirdCastMethod = dex.methodName(methodIdx);
                }
            }
        }
    }

    private static boolean containsSubstring(Set<String> strings, String needle) {
        for (String s : strings) {
            if (s != null && s.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    static String descriptorToClassName(String desc) {
        if (desc == null || desc.length() < 3 || desc.charAt(0) != 'L'
                || desc.charAt(desc.length() - 1) != ';') {
            return desc;
        }
        return desc.substring(1, desc.length() - 1).replace('/', '.');
    }

    private static final class CodeRefs {
        final Set<String> calls = new HashSet<>();
        final Set<String> strings = new HashSet<>();
    }

    private static final class DexReader {
        final byte[] d;
        final int stringIdsSize, stringIdsOff;
        final int typeIdsSize, typeIdsOff;
        final int protoIdsSize, protoIdsOff;
        final int methodIdsSize, methodIdsOff;
        final int classDefsSize, classDefsOff;

        DexReader(byte[] data) {
            this.d = data;
            this.stringIdsSize = u32(56);
            this.stringIdsOff = u32(60);
            this.typeIdsSize = u32(64);
            this.typeIdsOff = u32(68);
            this.protoIdsSize = u32(72);
            this.protoIdsOff = u32(76);
            this.methodIdsSize = u32(88);
            this.methodIdsOff = u32(92);
            this.classDefsSize = u32(96);
            this.classDefsOff = u32(100);
        }

        int u16(int off) {
            return (d[off] & 0xff) | ((d[off + 1] & 0xff) << 8);
        }

        int u32(int off) {
            return (d[off] & 0xff)
                    | ((d[off + 1] & 0xff) << 8)
                    | ((d[off + 2] & 0xff) << 16)
                    | ((d[off + 3] & 0xff) << 24);
        }

        int uleb(int[] pos) {
            int res = 0;
            int shift = 0;
            int o = pos[0];
            while (true) {
                int b = d[o++] & 0xff;
                res |= (b & 0x7f) << shift;
                if ((b & 0x80) == 0) break;
                shift += 7;
            }
            pos[0] = o;
            return res;
        }

        void skipFields(int[] pos, int count) {
            for (int i = 0; i < count; i++) {
                uleb(pos);
                uleb(pos);
            }
        }

        String string(int idx) {
            if (idx < 0 || idx >= stringIdsSize) return "";
            int off = u32(stringIdsOff + idx * 4);
            int[] p = {off};
            uleb(p);
            int start = p[0];
            int end = start;
            while (end < d.length && d[end] != 0) end++;
            return new String(d, start, end - start, StandardCharsets.UTF_8);
        }

        String type(int idx) {
            if (idx < 0 || idx >= typeIdsSize) return "";
            return string(u32(typeIdsOff + idx * 4));
        }

        String proto(int idx) {
            if (idx < 0 || idx >= protoIdsSize) return "";
            int off = protoIdsOff + idx * 12;
            String ret = type(u32(off + 4));
            int paramsOff = u32(off + 8);
            StringBuilder sb = new StringBuilder();
            sb.append('(');
            if (paramsOff != 0) {
                int len = u32(paramsOff);
                for (int i = 0; i < len; i++) {
                    sb.append(type(u16(paramsOff + 4 + i * 2)));
                }
            }
            sb.append(')').append(ret);
            return sb.toString();
        }

        String methodName(int idx) {
            if (idx < 0 || idx >= methodIdsSize) return "";
            return string(u32(methodIdsOff + idx * 8 + 4));
        }

        String methodProto(int idx) {
            if (idx < 0 || idx >= methodIdsSize) return "";
            return proto(u16(methodIdsOff + idx * 8 + 2));
        }

        String methodFull(int idx) {
            if (idx < 0 || idx >= methodIdsSize) return "";
            int off = methodIdsOff + idx * 8;
            return type(u16(off)) + "->" + string(u32(off + 4)) + proto(u16(off + 2));
        }

        CodeRefs scanCode(int codeOff) {
            CodeRefs refs = new CodeRefs();
            int insnsSize = u32(codeOff + 12);
            int base = codeOff + 16;
            int i = 0;
            while (i < insnsSize) {
                int w0 = u16(base + i * 2);
                if (w0 == 0x0100) {
                    int sz = u16(base + (i + 1) * 2);
                    i += 4 + sz * 2;
                    continue;
                }
                if (w0 == 0x0200) {
                    int sz = u16(base + (i + 1) * 2);
                    i += 2 + sz * 4;
                    continue;
                }
                if (w0 == 0x0300) {
                    int ew = u16(base + (i + 1) * 2);
                    int sz = u32(base + (i + 2) * 2);
                    i += 4 + (sz * ew + 1) / 2;
                    continue;
                }
                int op = w0 & 0xff;
                if (op == 0x1a) {
                    refs.strings.add(string(u16(base + (i + 1) * 2)));
                    i += 2;
                } else if (op == 0x1b) {
                    refs.strings.add(string(u32(base + (i + 1) * 2)));
                    i += 3;
                } else if ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)) {
                    refs.calls.add(methodFull(u16(base + (i + 1) * 2)));
                    i += 3;
                } else {
                    i += opcodeWidth(op);
                }
            }
            return refs;
        }
    }

    private static int opcodeWidth(int op) {
        if (op == 0x18) return 5;
        if (op == 0x03 || op == 0x06 || op == 0x09 || op == 0x14 || op == 0x17
                || (op >= 0x24 && op <= 0x26) || (op >= 0x2a && op <= 0x2c)
                || (op >= 0xfa && op <= 0xfd)) {
            return 3;
        }
        if (op == 0x02 || op == 0x05 || op == 0x08 || op == 0x13 || op == 0x15
                || op == 0x16 || op == 0x19 || op == 0x1c || (op >= 0x1f && op <= 0x23)
                || op == 0x29 || (op >= 0x2d && op <= 0x3d)
                || (op >= 0x44 && op <= 0x6d) || (op >= 0x90 && op <= 0xaf)
                || (op >= 0xd0 && op <= 0xe2) || op == 0xfe || op == 0xff) {
            return 2;
        }
        return 1;
    }

    private static byte[] readAll(InputStream in, int sizeHint) throws Exception {
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(sizeHint > 0 ? sizeHint : 65536);
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) >= 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        }
    }
}
