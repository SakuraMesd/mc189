package mc189.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

/** Тест RegionArena без окна: нужен текущий GL-контекст (Pbuffer создаёт вызывающий). */
public final class ArenaSelfTest {
    private ArenaSelfTest() {}

    private static int fails;
    private static final List<String> out = new ArrayList<String>();

    private static void check(boolean ok, String what) {
        if (!ok) { fails++; out.add("fail: " + what); }
    }

    private static byte[] pattern(Random r, int verts) {
        byte[] b = new byte[verts * RegionArena.VERTEX_BYTES];
        r.nextBytes(b);
        return b;
    }

    private static ByteBuffer wrap(byte[] b) {
        ByteBuffer d = ByteBuffer.allocateDirect(b.length).order(ByteOrder.nativeOrder());
        d.put(b);
        d.flip();
        return d;
    }

    private static boolean same(RegionArena a, RegionArena.Slice s, byte[] exp) {
        int n = s.vertexCount * RegionArena.VERTEX_BYTES;
        if (n != exp.length) return false;
        ByteBuffer rd = ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder());
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, a.vbo());
        GL15.glGetBufferSubData(GL15.GL_ARRAY_BUFFER, (long) s.firstVertex * RegionArena.VERTEX_BYTES, rd);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        byte[] got = new byte[n];
        rd.get(got);
        return java.util.Arrays.equals(got, exp);
    }

    private static boolean allSame(RegionArena a, List<RegionArena.Slice> ss, List<byte[]> ds, String tag) {
        for (int i = 0; i < ss.size(); i++) {
            if (ss.get(i) == null) continue;
            if (!same(a, ss.get(i), ds.get(i))) { out.add("  " + tag + ": кусок " + i + " не совпал"); return false; }
        }
        return true;
    }

    public static List<String> run() {
        fails = 0;
        out.clear();
        out.add("");
        try {
            out.add("copy: GL31=" + org.lwjgl.opengl.GLContext.getCapabilities().OpenGL31
                + " ARB=" + org.lwjgl.opengl.GLContext.getCapabilities().GL_ARB_copy_buffer);
            Random r = new Random(42);
            RegionArena a = new RegionArena(28 * 100);
            List<RegionArena.Slice> ss = new ArrayList<RegionArena.Slice>();
            List<byte[]> ds = new ArrayList<byte[]>();
            long cap0 = a.capacityBytes();
            long expUsed = 0;
            for (int i = 0; i < 60; i++) {
                int v = 1 + r.nextInt(120);
                byte[] d = pattern(r, v);
                ss.add(a.upload(wrap(d)));
                ds.add(d);
                expUsed += d.length;
            }
            check(a.capacityBytes() > cap0, "рост буфера");
            check(a.usedBytes() == expUsed, "usedBytes после загрузки");
            check(allSame(a, ss, ds, "после роста"), "содержимое после роста");
            // уникальность и непересечение
            for (int i = 0; i < ss.size(); i++) for (int j = i + 1; j < ss.size(); j++) {
                long a0 = ss.get(i).firstVertex, a1 = a0 + ss.get(i).vertexCount;
                long b0 = ss.get(j).firstVertex, b1 = b0 + ss.get(j).vertexCount;
                check(a1 <= b0 || b1 <= a0, "пересечение кусков " + i + "/" + j);
            }
            // освободить 2/3
            for (int i = 0; i < ss.size(); i++) {
                if (i % 3 != 0) { a.free(ss.get(i)); expUsed -= ds.get(i).length; ss.set(i, null); }
            }
            check(a.usedBytes() == expUsed, "usedBytes после free");
            check(allSame(a, ss, ds, "после free"), "содержимое после free");
            a.compactIfNeeded();
            check(allSame(a, ss, ds, "после compact"), "содержимое после compact");
            check(a.usedBytes() == expUsed, "usedBytes после compact");
            long maxEnd = 0;
            for (RegionArena.Slice s : ss) if (s != null) maxEnd = Math.max(maxEnd, (long) (s.firstVertex + s.vertexCount) * RegionArena.VERTEX_BYTES);
            check(maxEnd == expUsed, "после уплотнения куски подряд: " + maxEnd + " vs " + expUsed);
            check(a.holeCount() <= 1, "одна дыра после уплотнения: " + a.holeCount());
            // повторное использование дыр + слияние: освободить всё, одна дыра на всю ёмкость
            for (int i = 0; i < ss.size(); i++) { if (ss.get(i) != null) a.free(ss.get(i)); }
            check(a.usedBytes() == 0 && a.holeCount() == 1, "слияние дыр после полной очистки: holes=" + a.holeCount());
            ss.clear(); ds.clear();
            long capBefore = a.capacityBytes();
            for (int i = 0; i < 20; i++) {
                byte[] d = pattern(r, 50);
                ss.add(a.upload(wrap(d))); ds.add(d);
            }
            check(a.capacityBytes() == capBefore, "дыры переиспользованы без роста");
            check(allSame(a, ss, ds, "повтор"), "содержимое после повторной загрузки");
            // двойной free безопасен
            a.free(ss.get(0)); a.free(ss.get(0)); ss.set(0, null);
            check(allSame(a, ss, ds, "двойной free"), "двойной free");
            // не-direct буфер и position/limit
            byte[] big = pattern(r, 10);
            ByteBuffer heap = ByteBuffer.allocate(big.length + 28).order(ByteOrder.nativeOrder());
            heap.position(28); heap.put(big); heap.position(28);
            RegionArena.Slice hs = a.upload(heap);
            check(same(a, hs, big) && heap.position() == 28, "heap-буфер со сдвигом позиции");
            // рост ещё раз с большим куском
            byte[] huge = pattern(r, 5000);
            RegionArena.Slice h2 = a.upload(wrap(huge));
            check(same(a, h2, huge), "огромный кусок");
            check(same(a, hs, big), "старый кусок после второго роста");
            int old = a.vbo();
            a.destroy();
            check(!GL15.glIsBuffer(old), "VBO удалён после destroy");
            // утечки: после destroy нет живых буферов арены (старые при росте/уплотнении удалены)
            check(a.vbo() == 0, "vbo()==0 после destroy");
            check(GL11.glGetError() == 0, "glGetError == 0");
        } catch (Throwable t) {
            fails++;
            out.add("исключение: " + t);
        }
        out.set(0, fails == 0 ? "OK" : "FAIL " + fails);
        return new ArrayList<String>(out);
    }
}
