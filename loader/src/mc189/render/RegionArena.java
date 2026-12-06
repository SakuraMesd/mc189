package mc189.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import org.lwjgl.opengl.ARBCopyBuffer;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GLContext;

/**
 * Общий буфер вершин региона для одного слоя: GL15 VBO, внутри — куски секций.
 * Рост (×2) и уплотнение — на GPU через glCopyBufferSubData (GL31 / ARB_copy_buffer);
 * без неё держим в куче копию данных живых кусков и перезаливаем.
 * Все вызовы — только на GL-потоке. Смещения кратны VERTEX_BYTES, чтобы first считался целым числом вершин.
 */
public final class RegionArena {
    public static final int VERTEX_BYTES = 28;

    private static final int TARGET = GL15.GL_ARRAY_BUFFER;

    /** Ручка куска в арене. */
    public static final class Slice {
        public int firstVertex, vertexCount;   // для glMultiDrawArrays (в вершинах)
        long offsetBytes, sizeBytes;
        boolean live;
        byte[] shadow;                          // только без copy_buffer
        RegionArena owner;
    }

    private int vbo;
    private long capacity;
    private long used;                          // сумма размеров живых кусков
    private final boolean hwCopy;
    private final boolean useGl31;
    private final List<Slice> slices = new ArrayList<Slice>();
    /** Свободные дыры, отсортированы по смещению: {offset, size}. */
    private final List<long[]> holes = new ArrayList<long[]>();
    private boolean destroyed;

    public RegionArena(int initialBytes) {
        ContextCapabilities c = GLContext.getCapabilities();
        useGl31 = c.OpenGL31;
        hwCopy = !Boolean.getBoolean("mc189.arena.noCopy") && (useGl31 || c.GL_ARB_copy_buffer); // noCopy — только для теста запасного пути
        capacity = align(Math.max(initialBytes, VERTEX_BYTES));
        vbo = newBuffer(capacity);
        holes.add(new long[] {0, capacity});
    }

    private static long align(long n) {
        long r = n % VERTEX_BYTES;
        return r == 0 ? n : n + (VERTEX_BYTES - r);
    }

    private static int newBuffer(long size) {
        int prev = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        int id = GL15.glGenBuffers();
        GL15.glBindBuffer(TARGET, id);
        GL15.glBufferData(TARGET, size, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(TARGET, prev);
        return id;
    }

    public Slice upload(ByteBuffer data) {
        int n = data.remaining();
        if (n <= 0 || n % VERTEX_BYTES != 0) {
            throw new IllegalArgumentException("размер данных не кратен " + VERTEX_BYTES + ": " + n);
        }
        long off = allocate(n);
        ByteBuffer src = data.duplicate();
        if (!src.isDirect()) {
            ByteBuffer d = ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder());
            d.put(src);
            d.flip();
            src = d;
        }
        Slice s = new Slice();
        s.owner = this;
        s.offsetBytes = off;
        s.sizeBytes = n;
        s.firstVertex = (int) (off / VERTEX_BYTES);
        s.vertexCount = n / VERTEX_BYTES;
        s.live = true;
        if (!hwCopy) {
            byte[] sh = new byte[n];
            src.duplicate().get(sh);
            s.shadow = sh;
        }
        int prev = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        GL15.glBindBuffer(TARGET, vbo);
        GL15.glBufferSubData(TARGET, off, src);
        GL15.glBindBuffer(TARGET, prev);
        slices.add(s);
        used += n;
        return s;
    }

    /** Найти место (первое подходящее), при нехватке — вырасти. */
    private long allocate(long n) {
        long off = takeHole(n);
        if (off >= 0) return off;
        long need = used + n;
        long newCap = capacity;
        // хвостовая дыра может быть уже частично свободна — растим минимум ×2 и до нужного
        while (newCap < need + n || newCap < capacity * 2) newCap = Math.max(newCap * 2, align(need + n));
        grow(newCap);
        off = takeHole(n);
        if (off < 0) throw new IllegalStateException("RegionArena: нет места после роста");
        return off;
    }

    private long takeHole(long n) {
        for (int i = 0; i < holes.size(); i++) {
            long[] h = holes.get(i);
            if (h[1] >= n) {
                long off = h[0];
                if (h[1] == n) holes.remove(i);
                else { h[0] += n; h[1] -= n; }
                return off;
            }
        }
        return -1;
    }

    private void grow(long newCap) {
        newCap = align(newCap);
        int nb = newBuffer(newCap);
        copyAll(nb, null);
        GL15.glDeleteBuffers(vbo);
        vbo = nb;
        addHole(capacity, newCap - capacity);
        capacity = newCap;
    }

    /** Переложить живые куски в буфер nb: при relocate != null — подряд (уплотнение), иначе на тех же местах. */
    private void copyAll(int nb, long[] relocate) {
        int prev = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        if (hwCopy) {
            GL15.glBindBuffer(useGl31 ? GL31.GL_COPY_READ_BUFFER : ARBCopyBuffer.GL_COPY_READ_BUFFER, vbo);
            GL15.glBindBuffer(useGl31 ? GL31.GL_COPY_WRITE_BUFFER : ARBCopyBuffer.GL_COPY_WRITE_BUFFER, nb);
        } else {
            GL15.glBindBuffer(TARGET, nb);
        }
        long cursor = 0;
        for (Slice s : slices) {
            long dst = relocate != null ? cursor : s.offsetBytes;
            if (hwCopy) {
                if (useGl31) {
                    GL31.glCopyBufferSubData(GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER, s.offsetBytes, dst, s.sizeBytes);
                } else {
                    ARBCopyBuffer.glCopyBufferSubData(ARBCopyBuffer.GL_COPY_READ_BUFFER, ARBCopyBuffer.GL_COPY_WRITE_BUFFER, s.offsetBytes, dst, s.sizeBytes);
                }
            } else {
                ByteBuffer b = ByteBuffer.allocateDirect((int) s.sizeBytes).order(ByteOrder.nativeOrder());
                b.put(s.shadow);
                b.flip();
                GL15.glBufferSubData(TARGET, dst, b);
            }
            if (relocate != null) {
                s.offsetBytes = dst;
                s.firstVertex = (int) (dst / VERTEX_BYTES);
                cursor += s.sizeBytes;
            }
        }
        if (hwCopy) {
            GL15.glBindBuffer(useGl31 ? GL31.GL_COPY_READ_BUFFER : ARBCopyBuffer.GL_COPY_READ_BUFFER, 0);
            GL15.glBindBuffer(useGl31 ? GL31.GL_COPY_WRITE_BUFFER : ARBCopyBuffer.GL_COPY_WRITE_BUFFER, 0);
        }
        GL15.glBindBuffer(TARGET, prev);
    }

    public void free(Slice s) {
        if (s == null || !s.live || s.owner != this) return;
        s.live = false;
        s.shadow = null;
        slices.remove(s);
        used -= s.sizeBytes;
        addHole(s.offsetBytes, s.sizeBytes);
    }

    /** Добавить дыру с слиянием соседних. */
    private void addHole(long off, long size) {
        int i = 0;
        while (i < holes.size() && holes.get(i)[0] < off) i++;
        holes.add(i, new long[] {off, size});
        if (i + 1 < holes.size()) {
            long[] a = holes.get(i), b = holes.get(i + 1);
            if (a[0] + a[1] == b[0]) { a[1] += b[1]; holes.remove(i + 1); }
        }
        if (i > 0) {
            long[] a = holes.get(i - 1), b = holes.get(i);
            if (a[0] + a[1] == b[0]) { a[1] += b[1]; holes.remove(i); }
        }
    }

    /** Занятый размах: конец самого правого живого куска. */
    private long extent() {
        long e = 0;
        for (Slice s : slices) e = Math.max(e, s.offsetBytes + s.sizeBytes);
        return e;
    }

    /** @return true — куски переложены (firstVertex изменились) */
    public boolean compactIfNeeded() {
        long ext = extent();
        long gaps = ext - used;
        if (gaps * 2 <= ext || gaps <= 0) return false;
        Collections.sort(slices, new Comparator<Slice>() {
            public int compare(Slice a, Slice b) { return a.offsetBytes < b.offsetBytes ? -1 : (a.offsetBytes > b.offsetBytes ? 1 : 0); }
        });
        int nb = newBuffer(capacity);
        copyAll(nb, new long[1]);
        GL15.glDeleteBuffers(vbo);
        vbo = nb;
        holes.clear();
        if (capacity > used) holes.add(new long[] {used, capacity - used});
        return true;
    }

    public int vbo() { return vbo; }
    public long usedBytes() { return used; }
    public long capacityBytes() { return capacity; }
    /** Число дыр (для тестов). */
    int holeCount() { return holes.size(); }
    int sliceCount() { return slices.size(); }

    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        GL15.glDeleteBuffers(vbo);
        vbo = 0;
        for (Slice s : slices) { s.live = false; s.shadow = null; }
        slices.clear();
        holes.clear();
        used = 0;
    }
}
