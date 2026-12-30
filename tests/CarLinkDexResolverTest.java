package com.ooxxcc.hypertweaks.carwith;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * CarLinkDexResolver 行为测试：
 * 1. 验证任意混淆类名/方法名（如 4.0.23 的 o1.j / a2 与 4.0.25 的 o1.i / f2）均可按语义锚点精准解析；
 * 2. 验证无效路径与畸形 DEX 安全返回空对象；
 * 3. 若传入 CARLINK_APK 环境变量，则额外验证真实 CarWith APK 解析结果。
 */
public final class CarLinkDexResolverTest {

    public static void main(String[] args) {
        testMalformed();
        testSynthetic("Lo1/i;", "a", "Lcom/carwith/common/utils/f2;", "c0", "b");
        testSynthetic("Lx9/k;", "m", "Lcom/carwith/common/utils/z7;", "d1", "q2");

        String realApk = System.getenv("CARLINK_APK");
        if (realApk != null && !realApk.isEmpty()) {
            CarLinkDexResolver.Symbols syms = CarLinkDexResolver.resolveFromApk(realApk);
            assertEq("real.fsCls", "o1.i", syms.fullscreenClass);
            assertEq("real.fsMth", "a", syms.fullscreenMethod);
            assertEq("real.reflCls", "com.carwith.common.utils.f2", syms.reflectorClass);
            assertEq("real.setWL", "c0", syms.setWhiteListMethod);
            assertEq("real.addThird", "b", syms.addThirdCastMethod);
            System.out.println("CarLinkDexResolverTest real APK PASS: " + syms);
        }
        System.out.println("CarLinkDexResolverTest PASS");
    }

    private static void testMalformed() {
        CarLinkDexResolver.Symbols s1 = CarLinkDexResolver.resolveFromApk(null);
        CarLinkDexResolver.Symbols s2 = CarLinkDexResolver.resolveFromApk("/nonexistent/carlink.apk");
        CarLinkDexResolver.Symbols s3 = CarLinkDexResolver.resolveFromDexBytes(new byte[]{0, 1, 2});
        assertNull("null apk", s1.fullscreenClass);
        assertNull("missing apk", s2.reflectorClass);
        assertNull("bad dex", s3.setWhiteListMethod);
    }

    private static void testSynthetic(
            String fsDesc, String fsMethod, String reflDesc, String setWlMethod, String addThirdMethod) {
        MiniDexBuilder b = new MiniDexBuilder();
        int mFs = b.method(fsDesc, fsMethod, "Z", "Ljava/lang/String;");
        b.addClassMethod(CarLinkDexResolver.DESC_FLOATING_WRAPPER, "G", "V", new String[]{"I", "I"}, 0x1,
                new short[]{0x0071, (short) mFs, 0, 0x000e});

        int sWl = b.str("setAppWindowCastWhiteList failed=");
        b.addClassMethod(reflDesc, setWlMethod, "V", new String[]{"Landroid/os/Bundle;"}, 0x1,
                new short[]{0x001a, (short) sWl, 0x000e});
        int sThird = b.str("addThirdCastAppSet fail: ");
        b.addClassMethod(reflDesc, addThirdMethod, "V", new String[]{"Ljava/util/List;"}, 0x1,
                new short[]{0x001a, (short) sThird, 0x000e});

        CarLinkDexResolver.Symbols syms = CarLinkDexResolver.resolveFromDexBytes(b.build());
        assertEq("fsCls", CarLinkDexResolver.descriptorToClassName(fsDesc), syms.fullscreenClass);
        assertEq("fsMth", fsMethod, syms.fullscreenMethod);
        assertEq("reflCls", CarLinkDexResolver.descriptorToClassName(reflDesc), syms.reflectorClass);
        assertEq("setWL", setWlMethod, syms.setWhiteListMethod);
        assertEq("addThird", addThirdMethod, syms.addThirdCastMethod);
    }

    private static void assertEq(String label, String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError(label + ": expected=" + expected + " actual=" + actual);
        }
    }

    private static void assertNull(String label, Object actual) {
        if (actual != null) {
            throw new AssertionError(label + ": expected null, got " + actual);
        }
    }

    private static final class MiniDexBuilder {
        final List<String> strings = new ArrayList<>();
        final Map<String, Integer> strMap = new HashMap<>();
        final List<Integer> types = new ArrayList<>();
        final Map<String, Integer> typeMap = new HashMap<>();
        final List<int[]> protos = new ArrayList<>();
        final Map<String, Integer> protoMap = new HashMap<>();
        final List<int[]> methods = new ArrayList<>();
        final Map<String, Integer> methodMap = new HashMap<>();
        final Map<String, List<MethodDef>> classMethods = new HashMap<>();

        static final class MethodDef {
            final int methodIdx;
            final int access;
            final short[] insns;
            MethodDef(int methodIdx, int access, short[] insns) {
                this.methodIdx = methodIdx;
                this.access = access;
                this.insns = insns;
            }
        }

        int str(String s) {
            Integer id = strMap.get(s);
            if (id != null) return id;
            int idx = strings.size();
            strings.add(s);
            strMap.put(s, idx);
            return idx;
        }

        int type(String desc) {
            Integer id = typeMap.get(desc);
            if (id != null) return id;
            int sid = str(desc);
            int idx = types.size();
            types.add(sid);
            typeMap.put(desc, idx);
            return idx;
        }

        int proto(String retDesc, String... paramDescs) {
            String key = retDesc + Arrays.toString(paramDescs);
            Integer id = protoMap.get(key);
            if (id != null) return id;
            StringBuilder shorty = new StringBuilder();
            shorty.append(shortyChar(retDesc));
            int[] rec = new int[2 + paramDescs.length];
            rec[1] = type(retDesc);
            for (int i = 0; i < paramDescs.length; i++) {
                shorty.append(shortyChar(paramDescs[i]));
                rec[2 + i] = type(paramDescs[i]);
            }
            rec[0] = str(shorty.toString());
            int idx = protos.size();
            protos.add(rec);
            protoMap.put(key, idx);
            return idx;
        }

        private static char shortyChar(String desc) {
            return (desc.startsWith("L") || desc.startsWith("[")) ? 'L' : desc.charAt(0);
        }

        int method(String clsDesc, String name, String retDesc, String... paramDescs) {
            int ct = type(clsDesc);
            int pi = proto(retDesc, paramDescs);
            int ni = str(name);
            String key = ct + ":" + pi + ":" + ni;
            Integer id = methodMap.get(key);
            if (id != null) return id;
            int idx = methods.size();
            methods.add(new int[]{ct, pi, ni});
            methodMap.put(key, idx);
            return idx;
        }

        void addClassMethod(String clsDesc, String name, String retDesc, String[] paramDescs,
                            int access, short[] insns) {
            int mid = method(clsDesc, name, retDesc, paramDescs);
            classMethods.computeIfAbsent(clsDesc, k -> new ArrayList<>()).add(new MethodDef(mid, access, insns));
        }

        byte[] build() {
            int objType = type("Ljava/lang/Object;");
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            int headerSize = 112;
            int strIdsOff = headerSize;
            int typeIdsOff = strIdsOff + strings.size() * 4;
            int protoIdsOff = typeIdsOff + types.size() * 4;
            int methodIdsOff = protoIdsOff + protos.size() * 12;
            int classDefsOff = methodIdsOff + methods.size() * 8;
            int dataBase = classDefsOff + classMethods.size() * 32;

            int[] strDataOff = new int[strings.size()];
            for (int i = 0; i < strings.size(); i++) {
                strDataOff[i] = dataBase + data.size();
                byte[] utf = strings.get(i).getBytes(StandardCharsets.UTF_8);
                writeUleb(data, strings.get(i).length());
                data.write(utf, 0, utf.length);
                data.write(0);
            }
            align4(data);

            int[] protoParamOff = new int[protos.size()];
            for (int i = 0; i < protos.size(); i++) {
                int[] rec = protos.get(i);
                int plen = rec.length - 2;
                if (plen > 0) {
                    align4(data);
                    protoParamOff[i] = dataBase + data.size();
                    writeU32(data, plen);
                    for (int k = 0; k < plen; k++) writeU16(data, rec[2 + k]);
                }
            }

            List<String> clsKeys = new ArrayList<>(classMethods.keySet());
            int[] clsDataOff = new int[clsKeys.size()];
            for (int ci = 0; ci < clsKeys.size(); ci++) {
                List<MethodDef> mlist = classMethods.get(clsKeys.get(ci));
                Collections.sort(mlist, (a, b) -> Integer.compare(a.methodIdx, b.methodIdx));
                int[] codeOffs = new int[mlist.size()];
                for (int i = 0; i < mlist.size(); i++) {
                    align4(data);
                    codeOffs[i] = dataBase + data.size();
                    short[] ins = mlist.get(i).insns;
                    writeU16(data, 4);
                    writeU16(data, 1);
                    writeU16(data, 1);
                    writeU16(data, 0);
                    writeU32(data, 0);
                    writeU32(data, ins.length);
                    for (short w : ins) writeU16(data, w & 0xffff);
                }
                clsDataOff[ci] = dataBase + data.size();
                writeUleb(data, 0);
                writeUleb(data, 0);
                writeUleb(data, 0);
                writeUleb(data, mlist.size());
                int prev = 0;
                for (int i = 0; i < mlist.size(); i++) {
                    MethodDef md = mlist.get(i);
                    writeUleb(data, md.methodIdx - prev);
                    prev = md.methodIdx;
                    writeUleb(data, md.access);
                    writeUleb(data, codeOffs[i]);
                }
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] magic = {'d', 'e', 'x', '\n', '0', '3', '5', 0};
            out.write(magic, 0, 8);
            for (int i = 8; i < 56; i++) out.write(0);
            writeU32(out, strings.size());
            writeU32(out, strIdsOff);
            writeU32(out, types.size());
            writeU32(out, typeIdsOff);
            writeU32(out, protos.size());
            writeU32(out, protoIdsOff);
            writeU32(out, 0);
            writeU32(out, 0);
            writeU32(out, methods.size());
            writeU32(out, methodIdsOff);
            writeU32(out, clsKeys.size());
            writeU32(out, classDefsOff);
            writeU32(out, data.size());
            writeU32(out, dataBase);

            for (int off : strDataOff) writeU32(out, off);
            for (int sid : types) writeU32(out, sid);
            for (int i = 0; i < protos.size(); i++) {
                writeU32(out, protos.get(i)[0]);
                writeU32(out, protos.get(i)[1]);
                writeU32(out, protoParamOff[i]);
            }
            for (int[] m : methods) {
                writeU16(out, m[0]);
                writeU16(out, m[1]);
                writeU32(out, m[2]);
            }
            for (int ci = 0; ci < clsKeys.size(); ci++) {
                writeU32(out, type(clsKeys.get(ci)));
                writeU32(out, 1);
                writeU32(out, objType);
                writeU32(out, 0);
                writeU32(out, -1);
                writeU32(out, 0);
                writeU32(out, clsDataOff[ci]);
                writeU32(out, 0);
            }
            byte[] tail = data.toByteArray();
            out.write(tail, 0, tail.length);
            return out.toByteArray();
        }

        private static void align4(ByteArrayOutputStream o) {
            while ((o.size() & 3) != 0) o.write(0);
        }

        private static void writeU16(ByteArrayOutputStream o, int v) {
            o.write(v & 0xff);
            o.write((v >>> 8) & 0xff);
        }

        private static void writeU32(ByteArrayOutputStream o, int v) {
            o.write(v & 0xff);
            o.write((v >>> 8) & 0xff);
            o.write((v >>> 16) & 0xff);
            o.write((v >>> 24) & 0xff);
        }

        private static void writeUleb(ByteArrayOutputStream o, int v) {
            do {
                int b = v & 0x7f;
                v >>>= 7;
                if (v != 0) b |= 0x80;
                o.write(b);
            } while (v != 0);
        }
    }
}
