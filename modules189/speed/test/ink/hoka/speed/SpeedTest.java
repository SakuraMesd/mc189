package ink.hoka.speed;

import mc189.loader.ClientModule;
import mc189.loader.Kit;
import mc189.loader.Window;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Модуль speed без игры: то же, что рисует игра, — точка в точку, и во сколько раз быстрее. Запуск — как окно модуля (docs/CLIENT-MODULES.md):
 * классы дописать в копию jar, main — этот класс, нужен -javaagent загрузчика; сценарий: «msg TEST &lt;hud.json&gt;», «shot t».
 */
public final class SpeedTest implements ClientModule {
    private final Speed m = new Speed();
    private String file;
    private boolean done;

    @Override
    public void enable(Kit k) throws Exception {
        k.listen("TEST", d -> {
            file = new String(d, "UTF-8");
            k.open(new Window() {
                public String id() { return "speed"; }
                public void click(int a, int b, int c) { }
                public void drag(int a, int b) { }
                public void release(int a, int b) { }
                public void wheel(int a, int b, int c) { }
                public void key(char a, int b) { }
                public void close() { }
                public void size(int a, int b) { }
                public void draw(int mx, int my, float pt) {
                    if (done) return;
                    done = true;
                    try {
                        run(k);
                    } catch (Throwable e) {
                        System.out.println("МОДУЛЬ speed: НЕВЕРНО " + e);
                        e.printStackTrace(System.out);
                    }
                }
            });
        });
    }

    private static final String[] TEXT = {
        "Minecraft 1.8.9 (412 fps)", "§aЛобби §7— все режимы", "§4§l[Владелец] §4Takuyamov§r §8» §fсейчас", "XYZ: 1062.512 / 9.00000 / -225.035", "§nПодчёркнутый§r и §mзачёркнутый§r и §oкурсив",
        "№ 5 «Хамелеон» 12 000 ₽", "жирный §lтекст ABC абв§r обычный", "Ёё Ўў Її Єє", "   отступ", "§c", "a", "Настройки графики…", "§1с§2и§3н§4и§5й §6ц§7в§8е§9т"};

    private static byte[] shot() {
        ByteBuffer b = BufferUtils.createByteBuffer(1280 * 720 * 4);
        GL11.glReadPixels(0, 0, 1280, 720, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
        byte[] r = new byte[b.capacity()];
        b.get(r);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        return r;
    }

    private static int diff(byte[] a, byte[] b) {
        int n = 0, big = 0;
        for (int i = 0; i < a.length; i += 4) {
            int q = 0;
            for (int k = 0; k < 4; k++) q = Math.max(q, Math.abs((a[i + k] & 255) - (b[i + k] & 255)));
            if (q > 2) n++;
            big = Math.max(big, q);
        }
        return n;
    }

    private static int lit(byte[] a) {
        int n = 0;
        for (int i = 0; i < a.length; i += 4) if ((a[i] | a[i + 1] | a[i + 2]) != 0) n++;
        return n;
    }

    private static void say(String s, boolean ok) {
        System.out.println("МОДУЛЬ speed: " + s + (ok ? " — верно" : " — НЕВЕРНО"));
    }

    private void run(Kit k) throws Exception {
        GL11.glClearColor(0, 0, 0, 0);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        // ---------- надписи ----------
        Class<?> screens = Class.forName("mc189.loader.Screens");
        Method fm = screens.getDeclaredMethod("font");
        fm.setAccessible(true);
        Object fr = fm.invoke(null);
        Method draw = null;
        for (Class<?> c = fr.getClass(); c != null && draw == null; c = c.getSuperclass()) try {
            draw = c.getDeclaredMethod("a", String.class, float.class, float.class, int.class, boolean.class);
        } catch (NoSuchMethodException e) { /* выше */ }
        // «Юникод» — как у игры на русском языке
        Method uni = fr.getClass().getMethod("a", boolean.class);
        uni.invoke(fr, true);
        List<Object> u0 = text(fr, draw);
        byte[] uniWas = shot();
        uni.invoke(fr, false);
        List<Object> r0 = text(fr, draw);
        byte[] was = shot();
        long t0 = time(fr, draw);
        shot();
        int atlas = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        m.enable(k);
        m.text.getMethod("font", Object.class, int.class).invoke(null, fr, atlas);
        int bad = 0;
        for (int i = 0; i < 4; i++) {
            List<Object> r = text(fr, draw);
            byte[] now = shot();
            int d = diff(was, now);
            if (d > 0 || !r.equals(r0)) {
                bad++;
                System.out.println("МОДУЛЬ speed: показ " + i + ": точек иначе " + d + ", ширины " + (r.equals(r0) ? "те же" : r + " вместо " + r0));
            }
        }
        uni.invoke(fr, true);
        m.text.getMethod("font", Object.class, int.class).invoke(null, fr, atlas);
        int ub = 0;
        for (int i = 0; i < 3; i++) {
            List<Object> u = text(fr, draw);
            ub += diff(uniWas, shot()) + (u.equals(u0) ? 0 : 1);
        }
        uni.invoke(fr, false);
        m.text.getMethod("font", Object.class, int.class).invoke(null, fr, atlas);
        Field sf = m.text.getDeclaredField("solid");
        sf.setAccessible(true);
        say("«Юникод»: точек иначе " + ub + ", одним куском строк " + sf.getInt(null), ub == 0);
        long t1 = time(fr, draw);
        shot();
        long cpu = System.nanoTime();
        for (int i = 0; i < 200; i++) text(fr, draw);
        cpu = (System.nanoTime() - cpu) / 200;
        GL11.glFinish();
        // голые списки: сколько берёт сам драйвер
        Field lf = m.text.getDeclaredField("lines");
        lf.setAccessible(true);
        List<Integer> ids = new ArrayList<>();
        for (Object q : ((Map<?, ?>) lf.get(null)).values()) {
            Field li = q.getClass().getDeclaredField("list");
            li.setAccessible(true);
            if (li.getInt(q) != 0) ids.add(li.getInt(q));
        }
        long raw = System.nanoTime();
        for (int i = 0; i < 200; i++) for (int id : ids) GL11.glCallList(id);
        raw = (System.nanoTime() - raw) / 200;
        GL11.glFinish();
        shot();
        System.out.println("МОДУЛЬ speed: процессор " + cpu / 1000 + " мкс, голые списки (" + ids.size() + ") " + raw / 1000 + " мкс");
        say("надписи: точек " + lit(was) + ", " + t0 / 1000 + " → " + t1 / 1000 + " мкс", bad == 0 && lit(was) > 500);
        // ---------- HUD ----------
        Class<?> hl = Class.forName("mc189.loader.HudLayer"), cv = Class.forName("mc189.loader.Canvas");
        Method parse = hl.getDeclaredMethod("parse", String.class, Set[].class), dh = cv.getDeclaredMethod("drawHud", Object.class, double.class, double.class, double.class, Map.class);
        parse.setAccessible(true);
        dh.setAccessible(true);
        Object hud = parse.invoke(null, Files.readString(Path.of(file)), new Set[1]);
        byte[][] on = new byte[3][], off = new byte[3][];
        Field plain = Speed.class.getDeclaredField("hud");
        plain.setAccessible(true);
        Object mine = plain.get(m);
        Field w = Hud.class.getDeclaredField("writing");
        w.setAccessible(true);
        long[] t = new long[2];
        for (int q = 0; q < 2; q++) {
            w.setBoolean(mine, q == 0); // «пишется» — модуль пропускает к игре
            for (int s = 0; s < 3; s++) {
                hud(dh, fr, hud, s);
                (q == 0 ? off : on)[s] = shot();
            }
            long a = System.nanoTime();
            for (int i = 0; i < 300; i++) hud(dh, fr, hud, 1);
            GL11.glFinish();
            t[q] = (System.nanoTime() - a) / 300;
            shot();
        }
        w.setBoolean(mine, false);
        int d = diff(off[0], on[0]) + diff(off[1], on[1]) + diff(off[2], on[2]);
        say("HUD: точек " + lit(off[0]) + ", слоты разные: " + (diff(off[0], off[1]) > 0) + ", " + t[0] / 1000 + " → " + t[1] / 1000 + " мкс", d == 0 && lit(off[0]) > 1000 && diff(off[0], off[1]) > 0);
        // ---------- видео ----------
        Class<?> vc = Class.forName("mc189.loader.Holo$Video"), ho = Class.forName("mc189.loader.Holo");
        Constructor<?> nc = vc.getDeclaredConstructor();
        nc.setAccessible(true);
        Object v = nc.newInstance();
        byte[][] jpg = new byte[3][];
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        int[] at = new int[3], len = new int[3];
        for (int i = 0; i < 3; i++) {
            BufferedImage im = new BufferedImage(426, 240, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = im.createGraphics();
            g.setColor(new java.awt.Color[] {java.awt.Color.RED, java.awt.Color.GREEN, java.awt.Color.ORANGE}[i]);
            g.fillRect(0, 0, 426, 240);
            g.dispose();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(im, "jpg", o);
            at[i] = all.size();
            len[i] = o.size();
            o.writeTo(all);
        }
        for (Object[] q : new Object[][] {{"w", 426}, {"h", 240}, {"n", 3}, {"fps", 10f}, {"off", at}, {"len", len}, {"d", all.toByteArray()}}) {
            Field f = vc.getDeclaredField((String) q[0]);
            f.setAccessible(true);
            f.set(v, q[1]);
        }
        Method frame = ho.getDeclaredMethod("frame", vc, float.class, boolean.class);
        frame.setAccessible(true);
        StringBuilder seen = new StringBuilder();
        int tex = (Integer) frame.invoke(null, v, 0f, true);
        seen.append(tex);
        long worst = 0;
        for (int i = 0; i < 3; i++) {
            for (int z = 0; z < 40; z++) {
                long a = System.nanoTime();
                tex = (Integer) frame.invoke(null, v, i / 10f + 0.05f, true);
                worst = Math.max(worst, System.nanoTime() - a);
                Thread.sleep(5);
            }
            ByteBuffer b = BufferUtils.createByteBuffer(426 * 240 * 4);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
            seen.append(' ').append(b.get(400) & 255).append('/').append(b.get(401) & 255).append('/').append(b.get(402) & 255).append('/').append(b.get(403) & 255);
        }
        say("видео: " + seen + ", самый долгий вызов " + worst / 1000 + " мкс", seen.toString().matches("-1 25[0-9]/[0-3]/[0-3]/255 [0-3]/25[0-9]/[0-3]/255 25[0-9]/(19|20)[0-9]/[0-3]/255"));
        m.disable();
    }

    private static List<Object> text(Object fr, Method draw) throws Exception {
        List<Object> r = new ArrayList<>();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        for (int i = 0; i < TEXT.length; i++) {
            r.add(draw.invoke(fr, TEXT[i], 10f, 8f + i * 12, i % 3 == 0 ? 0xFFFFFF : i % 3 == 1 ? 0x80FFD65A : 0xFF55AAFF, i % 2 == 0));
            r.add(draw.invoke(fr, TEXT[i], 300.5f, 8f + i * 12, 0xE0E0E0, true));
        }
        return r;
    }

    private static long time(Object fr, Method draw) throws Exception {
        for (int i = 0; i < 50; i++) text(fr, draw);
        GL11.glFinish();
        long a = System.nanoTime();
        for (int i = 0; i < 200; i++) text(fr, draw);
        GL11.glFinish();
        return (System.nanoTime() - a) / 200;
    }

    private static void hud(Method dh, Object fr, Object hud, int slot) throws Exception {
        Map<String, Double> v = new HashMap<>();
        for (String q : new String[] {"health", "max_health", "armor", "air", "food", "level", "xp", "survival"}) v.put(q, 1.0);
        v.put("slot", (double) slot * 3);
        Method begin = Class.forName("mc189.loader.Ships").getDeclaredMethod("begin2d", int.class, int.class), end = Class.forName("mc189.loader.Ships").getDeclaredMethod("end2d");
        begin.setAccessible(true);
        end.setAccessible(true);
        begin.invoke(null, 1280, 720);
        GL11.glScaled(2, 2, 1);
        dh.invoke(hud, fr, 640.0, 360.0, 2.0, v);
        end.invoke(null);
    }

    @Override
    public void disable() { }
}
