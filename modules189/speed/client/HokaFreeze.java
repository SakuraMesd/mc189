import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Неподвижное — цельными кусками (docs/PERF-189.md «Модуль speed»): стойки для брони и головы-блоки игра каждый кадр собирает заново из
 * десятков частей. Первые показы — как всегда (игра собирает модели и качает картинки), потом её же отрисовка идёт в режиме обратной связи
 * OpenGL: вместо точек приходят готовые освещённые треугольники. Они складываются в список, по куску на картинку. Время от времени — заново:
 * поза, вещи и картинка головы могли смениться. (Просто записать отрисовку в список мало: драйвер тратит время на те же мелкие куски.)
 * Имена 1.8.9: um — стойка (p(i) — вещь, aN — имя всегда видно), bjl — рисовальщик живых, alo — голова-блок, bhk — её рисовальщик, bfl —
 * GlStateManager: он помнит состояние и лишнего в видеокарту не шлёт, поэтому перед записью и показом оно всегда одно ({@link #plain}).
 */
public final class HokaFreeze {
    private static final class Ice {
        int list, first, tex, shows, look;
        long made, at;
        /** списком выходит не так — всегда рисует игра */
        boolean never;
    }

    private interface Draw {
        void run();
    }

    private static final Map<Object, Ice> all = new WeakHashMap<Object, Ice>();
    /** сколько обычных показов до записи */
    private static final int WARM = 4;
    private static boolean writing;
    /** открыто окно редактора: там всё должно меняться сразу */
    public static boolean off;

    /** Состояние, с которого начинают и запись, и показ. */
    private static void plain() {
        bfl.w(); // текстуры
        bfl.e(); // свет
        bfl.k(); // без смешивания
        bfl.d(); // отсев прозрачного
        bfl.a(516, 0.1f);
        bfl.j(); // глубина
        bfl.a(true);
        bfl.o(); // задние грани не рисовать
        bfl.C();
        bfl.c(1f, 1f, 1f, 1f);
    }

    /** Показать стойку списком; false — пусть рисует игра. */
    public static boolean stand(Object r, Object e, double x, double y, double z, float yaw, float pt) {
        if (writing || off || !(e instanceof um)) return false;
        um s = (um) e;
        if (s.aN() || s.au > 0) return false; // имя поворачивается к игроку; стойку ударили — качается
        int look = Float.floatToIntBits(yaw);
        for (int i = 0; i < 5; i++) {
            zx it = s.p(i);
            if (it == null) continue;
            int id = zw.b(it.b());
            if (id >= 5000 || it.t()) return false; // свои предметы бывают живыми, зачарованные переливаются
            look = look * 31 + System.identityHashCode(it);
        }
        return show(e, look, 1500, x, y, z, () -> ((bjl) r).a(s, 0, 0, 0, yaw, pt), "стойка");
    }

    public static boolean skull(Object r, Object e, double x, double y, double z, float pt, int crack) {
        if (writing || off || crack >= 0) return false;
        return show(e, 0, 5000, x, y, z, () -> ((bhk) r).a((alo) e, 0, 0, 0, pt, crack), "голова");
    }

    private static boolean show(Object key, int look, long fresh, double x, double y, double z, Draw d, String name) {
        Ice i = all.get(key);
        if (i == null) all.put(key, i = new Ice());
        long now = System.currentTimeMillis();
        i.at = now;
        if (i.look != look) { // другие вещи — снова несколько обычных показов: новую модель игра собирает сама
            i.look = look;
            i.shows = 0;
            i.never = false;
            if (i.list != 0) GL11.glDeleteLists(i.list, 1);
            i.list = 0;
        }
        if (i.never || i.shows++ < WARM) return false;
        boolean first = i.list == 0;
        // вразброс, чтобы не все в один кадр
        if (first || now - i.made > fresh + (System.identityHashCode(key) & 1023)) {
            if (!write(i, d)) return false;
            i.made = now;
            if (first) { // каждую вещь при первой записи сверяем с тем, как её рисует игра
                i.never = !check(i, d, name);
                if (i.never) return false;
            }
        }
        play(i, x, y, z);
        return true;
    }

    // ---------- запись ----------

    /** x, y, z окна, цвет, место на картинке */
    private static final int STEP = 11, ROOM = 1 << 20;
    private static FloatBuffer back;
    private static Object[] holders;
    private static Field[][] slots;
    private static Watch watch;

    /** Подменный TextureManager на время записи: говорит, с какого места пошла другая картинка. */
    private static final class Watch extends bmj {
        bmj real;

        Watch() {
            super(null);
        }

        @Override
        public void a(jy n) {
            real.a(n);
            bmk t = real.b(n);
            if (t != null) GL11.glPassThrough(t.b());
        }

        @Override
        public boolean a(jy n, bmk t) {
            return real.a(n, t);
        }

        @Override
        public boolean a(jy n, bmn t) {
            return real.a(n, t);
        }

        @Override
        public jy a(String n, blz t) {
            return real.a(n, t);
        }

        @Override
        public bmk b(jy n) {
            return real.b(n);
        }
    }

    private static void holders() throws Exception {
        ave mc = ave.A();
        holders = new Object[] {mc, mc.af(), mc.ag(), bhc.a};
        slots = new Field[holders.length][];
        for (int i = 0; i < holders.length; i++) {
            List<Field> l = new ArrayList<Field>();
            for (Class<?> c = holders[i].getClass(); c != null; c = c.getSuperclass())
                for (Field f : c.getDeclaredFields()) if (f.getType() == bmj.class && !java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    l.add(f);
                }
            slots[i] = l.toArray(new Field[0]);
        }
        watch = new Watch();
        watch.real = mc.P();
        back = BufferUtils.createFloatBuffer(ROOM);
    }

    private static void swap(bmj t) throws Exception {
        for (int i = 0; i < holders.length; i++) for (Field f : slots[i]) f.set(holders[i], t);
    }

    private static boolean write(Ice i, Draw d) {
        if (GL11.glGetInteger(GL11.GL_LIST_INDEX) != 0 || GL11.glGetInteger(GL11.GL_RENDER_MODE) != GL11.GL_RENDER) return false;
        if (i.list == 0 && (i.list = GL11.glGenLists(1)) == 0) return false;
        int n;
        IntBuffer port = BufferUtils.createIntBuffer(16);
        FloatBuffer mb = BufferUtils.createFloatBuffer(16);
        try {
            if (holders == null) holders();
            GL11.glGetInteger(GL11.GL_VIEWPORT, port);
            GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, mb);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPushMatrix();
            GL11.glLoadIdentity();
            GL11.glOrtho(-BOX, BOX, -BOX, BOX, -BOX, BOX); // поворот камеры остаётся: по нему стоит свет
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPushMatrix();
            mb.put(12, 0).put(13, 0).put(14, 0);
            GL11.glLoadMatrix(mb);
            GL11.glViewport(0, 0, 1024, 1024);
            back.clear();
            plain();
            swap(watch);
            writing = true;
            GL11.glFeedbackBuffer(GL11.GL_3D_COLOR_TEXTURE, back);
            GL11.glRenderMode(GL11.GL_FEEDBACK);
            try {
                d.run();
            } finally {
                n = GL11.glRenderMode(GL11.GL_RENDER);
                writing = false;
                swap(watch.real);
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopMatrix();
                GL11.glViewport(port.get(0), port.get(1), port.get(2), port.get(3));
                plain();
            }
        } catch (Exception e) {
            System.err.println("[speed] заморозка выключена: " + e);
            off = broken = true;
            return false;
        }
        if (n <= 0) return false;
        return pack(i, n, mb);
    }

    private static final double BOX = 4;

    /** Треугольники из окна — обратно в блоки от ног стойки; соседние с одной картинкой — одним куском. */
    private static boolean pack(Ice i, int n, FloatBuffer m) {
        int tex = 0, parts = 0, blocks = -1, min = 0;
        bmk at = watch.real.b(bmh.g);
        if (at != null) { // вещи в руках игра рисует без сглаживания вдали (RenderItem), сам атлас — со сглаживанием
            blocks = at.b();
            bfl.i(blocks);
            min = GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER);
        }
        boolean open = false, sharp = false;
        GL11.glNewList(i.list, GL11.GL_COMPILE);
        for (int p = 0; p < n; ) {
            int t = (int) back.get(p++);
            if (t == GL11.GL_PASS_THROUGH_TOKEN) {
                int q = (int) back.get(p++);
                if (q == tex) continue;
                tex = q;
                if (open) GL11.glEnd();
                open = false;
                if (sharp) GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, min);
                sharp = false;
                continue;
            }
            if (t != GL11.GL_POLYGON_TOKEN) {
                p += (t == GL11.GL_LINE_TOKEN || t == GL11.GL_LINE_RESET_TOKEN ? 2 : 1) * STEP;
                continue;
            }
            int k = (int) back.get(p++);
            if (tex == 0) { // нарисовано без картинки — такого здесь не ждём
                p += k * STEP;
                continue;
            }
            if (!open) {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                sharp = tex == blocks && min != GL11.GL_NEAREST;
                if (sharp) GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
                GL11.glBegin(GL11.GL_TRIANGLES);
                open = true;
                parts++;
                if (i.first == 0 || parts == 1) i.first = tex;
                i.tex = tex;
            }
            for (int q = 1; q + 1 < k; q++) {
                vertex(p, m);
                vertex(p + q * STEP, m);
                vertex(p + (q + 1) * STEP, m);
            }
            p += k * STEP;
        }
        if (open) GL11.glEnd();
        if (sharp) GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, min);
        GL11.glEndList();
        return parts > 0;
    }

    private static void vertex(int o, FloatBuffer m) {
        double x = (back.get(o) / 512 - 1) * BOX, y = (back.get(o + 1) / 512 - 1) * BOX, z = -(back.get(o + 2) * 2 - 1) * BOX;
        GL11.glColor4f(back.get(o + 3), back.get(o + 4), back.get(o + 5), back.get(o + 6));
        GL11.glTexCoord2f(back.get(o + 7), back.get(o + 8));
        // поворот камеры — в обратную сторону: у поворота обратная матрица — она же, отражённая по диагонали
        GL11.glVertex3d(m.get(0) * x + m.get(1) * y + m.get(2) * z, m.get(4) * x + m.get(5) * y + m.get(6) * z, m.get(8) * x + m.get(9) * y + m.get(10) * z);
    }

    private static void play(Ice i, double x, double y, double z) {
        plain();
        bfl.f(); // свет уже в цветах
        bfl.p();
        bfl.i(i.first);
        GL11.glPushMatrix();
        GL11.glTranslated(x, y, z);
        GL11.glCallList(i.list);
        GL11.glPopMatrix();
        bfl.i(i.tex); // список оставил последнюю картинку и свой цвет — пусть GlStateManager это знает
        bfl.G();
        bfl.c(1f, 1f, 1f, 1f);
        bfl.e();
        bfl.o();
    }

    /** Точка в точку ли: один раз нарисовать на свой холст игрой и списком. Итог — в журнал. */
    private static boolean check(Ice i, Draw d, String name) {
        int n = 256, was = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING), fb = GL30.glGenFramebuffers(), c = GL30.glGenRenderbuffers(), z = GL30.glGenRenderbuffers();
        IntBuffer port = BufferUtils.createIntBuffer(16);
        GL11.glGetInteger(GL11.GL_VIEWPORT, port);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, fb);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, c);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL11.GL_RGBA8, n, n);
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL30.GL_RENDERBUFFER, c);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, z);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL30.GL_DEPTH24_STENCIL8, n, n);
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_STENCIL_ATTACHMENT, GL30.GL_RENDERBUFFER, z);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(-2.4, 2.4, -2.4, 2.4, -10, 10);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix(); // поворот камеры — как есть: по нему стоит свет
        FloatBuffer mb = BufferUtils.createFloatBuffer(16);
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, mb);
        mb.put(12, 0).put(13, 0).put(14, 0);
        GL11.glLoadMatrix(mb);
        GL11.glViewport(0, 0, n, n);
        ByteBuffer[] b = new ByteBuffer[2];
        writing = true;
        try {
            for (int k = 0; k < 2; k++) {
                plain();
                GL11.glClearColor(0.2f, 0.4f, 0.6f, 1);
                GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
                if (k == 0) d.run();
                else play(i, 0, 0, 0);
                b[k] = BufferUtils.createByteBuffer(n * n * 4);
                GL11.glReadPixels(0, 0, n, n, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b[k]);
            }
        } finally {
            writing = false;
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, was);
            GL30.glDeleteFramebuffers(fb);
            GL30.glDeleteRenderbuffers(c);
            GL30.glDeleteRenderbuffers(z);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glViewport(port.get(0), port.get(1), port.get(2), port.get(3));
            plain();
        }
        int lit = 0, bad = 0;
        for (int p = 0; p < n * n * 4; p += 4) {
            int q = 0;
            for (int k = 0; k < 3; k++) q = Math.max(q, Math.abs((b[0].get(p + k) & 255) - (b[1].get(p + k) & 255)));
            if (q > 6) bad++; // округление цвета — не отличие
            if (Math.abs((b[0].get(p) & 255) - 51) + Math.abs((b[0].get(p + 1) & 255) - 102) + Math.abs((b[0].get(p + 2) & 255) - 153) > 6) lit++;
        }
        boolean ok = bad <= lit / 100 + 8;
        same += ok ? 1 : 0;
        if (!ok) {
            System.out.println("[speed] " + name + ": списком иначе " + bad + " точек из " + lit + " — рисует игра");
            if (fails++ < 4) try { // что именно — посмотреть потом
                java.awt.image.BufferedImage im = new java.awt.image.BufferedImage(n * 2, n, java.awt.image.BufferedImage.TYPE_INT_RGB);
                for (int k = 0; k < 2; k++) for (int q = 0; q < n * n; q++) im.setRGB(k * n + q % n, n - 1 - q / n, (b[k].get(q * 4) & 255) << 16 | (b[k].get(q * 4 + 1) & 255) << 8 | b[k].get(q * 4 + 2) & 255);
                java.io.File f = new java.io.File(net.minecraft.launchwrapper.Launch.minecraftHome, "mc189/modules/speed");
                f.mkdirs();
                javax.imageio.ImageIO.write(im, "png", new java.io.File(f, "differ-" + fails + ".png"));
            } catch (java.io.IOException e) { // не записалось — не важно
            }
        }
        return ok;
    }

    private static int fails;
    /** сколько вещей сошлось — для журнала */
    public static int same;
    private static boolean broken;

    /** Раз в тик; editing — открыто какое-то окно загрузчика. */
    public static void tick(boolean editing) {
        off = broken || editing;
        long now = System.currentTimeMillis();
        for (Iterator<Ice> it = all.values().iterator(); it.hasNext(); ) {
            Ice i = it.next();
            if (now - i.at < 5000) continue;
            if (i.list != 0) GL11.glDeleteLists(i.list, 1);
            it.remove();
        }
    }

    public static void clear() {
        for (Ice i : all.values()) if (i.list != 0) GL11.glDeleteLists(i.list, 1);
        all.clear();
    }

    private HokaFreeze() {}
}
