import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Игровая часть модуля стоек (docs/STANDS.md): классы игры без пакета, поэтому и этот без пакета; грузит его ink.hoka.stands.Game
 * своим загрузчиком поверх игрового. Имена 1.8.9: big — RenderArmorStand, bky — слой предмета в руке, bks — слой предмета на
 * голове, bjl.h — список слоёв, biu.k — рисовальщики по классам, bbj.h/.e — правая рука и голова модели, bct.f/g/h — углы, .j — видна.
 */
public final class HokaStand {
    private static List<Object> layers;

    /** Слои стойки — со своим положением предмета (NBT «hoka»). Без игры (проверка) — ничего. */
    @SuppressWarnings("unchecked")
    public static void install() throws Exception {
        if (ave.A() == null || ave.A().af() == null) return;
        Field k = biu.class.getDeclaredField("k"), h = bjl.class.getDeclaredField("h");
        k.setAccessible(true);
        h.setAccessible(true);
        Object r = ((Map<?, ?>) k.get(ave.A().af())).get(um.class);
        if (r == null) throw new IllegalStateException("нет рисовальщика стоек");
        layers = (List<Object>) h.get(r);
        for (int i = 0; i < layers.size(); i++) {
            Object l = layers.get(i);
            if (l instanceof bky || l instanceof bks) layers.set(i, new Fit((bjl<?>) r, (blb<pr>) l, l instanceof bks));
        }
    }

    public static void remove() {
        if (layers == null) return;
        for (int i = 0; i < layers.size(); i++) if (layers.get(i) instanceof Fit) layers.set(i, ((Fit) layers.get(i)).base);
        layers = null;
    }

    private static final Map<String, float[]> FITS = new HashMap<String, float[]>();

    /** Сдвиг, поворот, размер и, может быть, углы руки, от которой предмет отвязан; null — обычное положение. */
    static float[] fit(zx s) {
        if (s == null || !s.n() || !s.o().c("hoka")) return null;
        String t = s.o().j("hoka");
        float[] f = FITS.get(t);
        if (f == null) {
            String[] q = t.split(" ");
            f = new float[q.length == 10 ? 10 : 7];
            f[6] = 1;
            try {
                for (int i = 0; i < f.length && i < q.length; i++) f[i] = Float.parseFloat(q[i]);
            } catch (NumberFormatException e) {
                f = new float[] {0, 0, 0, 0, 0, 0, 1};
            }
            if (FITS.size() > 500) FITS.clear();
            FITS.put(t, f);
        }
        return f;
    }

    /** Точка p модели после поворотов сустава (Z, потом Y, потом X — как postRender). */
    static float[] turn(float x, float y, float z, float a, float b, float c) {
        double y1 = y * Math.cos(a) - z * Math.sin(a), z1 = y * Math.sin(a) + z * Math.cos(a);
        double x2 = x * Math.cos(b) + z1 * Math.sin(b), z2 = -x * Math.sin(b) + z1 * Math.cos(b);
        return new float[] {(float) (x2 * Math.cos(c) - y1 * Math.sin(c)), (float) (x2 * Math.sin(c) + y1 * Math.cos(c)), (float) z2};
    }

    /** Где предмет держат — в блоках модели (y вниз, лицо к −z). */
    static float[] hold(bct p, boolean head, boolean small) {
        float[] v = head ? new float[] {0, -0.25f, 0} : new float[] {-0.0625f, 0.59f, 0};
        if (p.j) v = turn(v[0], v[1], v[2], p.f, p.g, p.h);
        if (p.j) {
            v[0] += p.c / 16;
            v[1] += p.d / 16;
            v[2] += p.e / 16;
        }
        if (!small) return v;
        if (head) return new float[] {v[0] * 0.7f, 0.03125f + 0.7f * (v[1] + 1), v[2] * 0.7f};
        v = turn(v[0] / 2, v[1] / 2, v[2] / 2, (float) Math.toRadians(20), 0, 0);
        v[1] += 0.625f;
        return v;
    }

    /**
     * Обычный слой игры, но вся его отрисовка сдвинута, повёрнута и увеличена вокруг точки, за которую предмет держат: так
     * работают и предметы, и блоки, и оружие.
     */
    static final class Fit implements blb<pr> {
        final bjl<?> r;
        final blb<pr> base;
        final boolean head;

        Fit(bjl<?> r, blb<pr> base, boolean head) {
            this.r = r;
            this.base = base;
            this.head = head;
        }

        @Override
        public void a(pr e, float a, float b, float pt, float c, float d, float f, float s) {
            float[] q = fit(head ? e.p(4) : e.bA());
            if (q == null || !(r.b() instanceof bbj)) {
                base.a(e, a, b, pt, c, d, f, s);
                return;
            }
            bbj m = (bbj) r.b();
            bct p = head ? m.e : m.h;
            float ox = p.f, oy = p.g, oz = p.h;
            if (q.length == 10) { // отвязан: рука двигается, а предмет — как был
                p.f = (float) Math.toRadians(q[7]);
                p.g = (float) Math.toRadians(q[8]);
                p.h = (float) Math.toRadians(q[9]);
            }
            bfl.E();
            try {
                place(q, hold(p, head, m.r), m.r ? 0.5f : 1);
                base.a(e, a, b, pt, c, d, f, s);
            } finally {
                bfl.F();
                p.f = ox;
                p.g = oy;
                p.h = oz;
            }
        }

        @Override
        public boolean b() {
            return base.b();
        }
    }

    /** Сдвиг: вправо для того, кто смотрит стойке в лицо, вверх, вперёд от стойки. */
    static void place(float[] q, float[] h, float k) {
        bfl.b(h[0] + q[0] * k, h[1] - q[1] * k, h[2] - q[2] * k);
        bfl.b(q[5], 0, 0, 1);
        bfl.b(q[4], 0, 1, 0);
        bfl.b(q[3], 1, 0, 0);
        bfl.a(q[6], q[6], q[6]);
        bfl.b(-h[0], -h[1], -h[2]);
    }

    // ---------- значки голов ----------

    private static final Map<String, zx> HEADS = new HashMap<String, zx>();

    /** Голова с картинкой — как её шлёт сервер (heads.rs): один хэш — один профиль, картинку игра качает и помнит сама. */
    static zx head(String hash) {
        zx s = HEADS.get(hash);
        if (s != null) return s;
        String url = "{\"textures\":{\"SKIN\":{\"url\":\"http://textures.minecraft.net/texture/" + hash + "\"}}}";
        dn value = new dn(), props = new dn(), owner = new dn(), root = new dn();
        value.a("Value", java.util.Base64.getEncoder().encodeToString(url.getBytes()));
        du list = new du();
        list.a(value);
        props.a("textures", list);
        String h = hash.substring(0, 32);
        owner.a("Id", new UUID(Long.parseUnsignedLong(h.substring(0, 16), 16), Long.parseUnsignedLong(h.substring(16), 16)).toString());
        owner.a("Name", "Head");
        owner.a("Properties", props);
        root.a("SkullOwner", owner);
        s = new zx(zw.b(397), 1, 3);
        s.d(root);
        if (HEADS.size() > 2000) HEADS.clear();
        HEADS.put(hash, s);
        return s;
    }

    /** Значки голов разом; xy — по два числа на голову. render — свой RenderItem (проверка) или null. */
    public static void heads(Object render, String[] hashes, double[] xy, double size) {
        bjh ri = render != null ? (bjh) render : ave.A().ag();
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        IntBuffer vp = BufferUtils.createIntBuffer(16);
        GL11.glGetInteger(GL11.GL_VIEWPORT, vp);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, vp.get(2), vp.get(3), 0, -2000, 2000);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        int depth = GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH);
        try {
            GL11.glDepthMask(true);
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
            Mc189ItemTest.reset();
            bfl.w();
            bfl.j();
            bfl.d();
            bfl.B();
            bfl.l();
            avc.c();
            for (int i = 0; i < hashes.length; i++) {
                bfl.E();
                bfl.b((float) xy[i * 2], (float) xy[i * 2 + 1], 0f);
                bfl.a((float) (size / 16), (float) (size / 16), 1f);
                try {
                    ri.b(head(hashes[i]), 0, 0);
                } catch (RuntimeException ignored) { // картинка битая
                }
                while (GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH) > depth) GL11.glPopMatrix();
            }
            avc.a();
            bfl.C();
            Mc189ItemTest.reset();
        } finally {
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopAttrib();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        }
    }
}
