package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Модели предметов на ходу (docs/ITEMS-V1.md §12): пакет MC189|Items пришёл во время игры — новые и изменённые модели
 * встают сразу, без перезагрузки ресурсов (она замораживала игру на 5 секунд). В атласе при каждой сборке лежит пустой
 * спрайт items/mc189_live (512×512): текстуры новых предметов дописываются в него прямо в видеопамяти, модели
 * кладутся в готовый реестр моделей. Не вышло (кончилось место) — обычная перезагрузка ресурсов, она и освободит место.
 */
final class LiveItems {
    static final String LIVE = "items/mc189_live";
    /** сторона запаса в атласе и клетка раздачи (кратна 16 — чтобы не мешались уменьшенные копии, mip 4) */
    static final int SIZE = 512, CELL = 16, N = SIZE / CELL;

    /** что сейчас на экране: id → модель (JSON), ключ текстуры → PNG */
    static final Map<Integer, String> shownModels = new HashMap<Integer, String>();
    static Map<String, byte[]> shownTex = new HashMap<String, byte[]>();
    /** текстуры в запасе: ключ → спрайт, место {клетка x, y, ширина, высота в клетках} */
    static final Map<String, Object> sprites = new HashMap<String, Object>();
    static final Map<String, int[]> places = new HashMap<String, int[]>();
    static final boolean[] busy = new boolean[N * N];
    static int updated;

    /** Ресурсы загружены целиком (Items.inject): в атласе всё своё, запас пуст. */
    static void loaded() {
        shownModels.clear();
        for (int id = Items.FIRST; id < Items.FIRST + Items.COUNT; id++) {
            JsonObject m = Items.mesh(id);
            if (m != null) shownModels.put(id, key(id, m));
        }
        shownTex = new HashMap<String, byte[]>(Items.textures);
        sprites.clear();
        places.clear();
        Arrays.fill(busy, false);
    }

    static String key(int id, JsonObject m) {
        return Items.isTool(id) + m.toString();
    }

    /** Показать предметы из Items.defs / Items.textures. false — нужна перезагрузка ресурсов. */
    static boolean update() {
        try {
            Class<?> cMc = Class.forName("ave", false, Items.cl());
            Field inst = cMc.getDeclaredField("S");
            inst.setAccessible(true);
            Object mc = inst.get(null);
            Object ri = mc == null ? null : cMc.getMethod("ag").invoke(mc), tm = mc == null ? null : cMc.getMethod("T").invoke(mc);
            if (ri == null || tm == null) return false;
            Field f = cMc.getDeclaredField("aP");
            f.setAccessible(true);
            return update(ri, f.get(mc), tm);
        } catch (Throwable t) {
            System.err.println("[items] на ходу не вышло: " + t);
            return false;
        }
    }

    /** ri — RenderItem (bjh), mm — ModelManager (bou), tm — атлас (bmh). */
    static boolean update(Object ri, Object mm, Object tm) {
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        long t0 = System.nanoTime();
        try {
            ClassLoader cl = Items.cl();
            Field fReg = Class.forName("bou", false, cl).getDeclaredField("a");
            fReg.setAccessible(true);
            Object registry = fReg.get(mm);
            if (registry == null) return false;
            Class<?> cReg = Class.forName("db", false, cl), cMrl = Class.forName("bov", false, cl);
            Method get = cReg.getMethod("a", Object.class), put = cReg.getMethod("a", Object.class, Object.class);
            Constructor<?> kMrl = cMrl.getConstructor(String.class, String.class);
            Atlas atlas = new Atlas(tm);

            // текстуры: убранные — освободить, новые и изменённые — в видеопамять
            for (String k : new ArrayList<String>(places.keySet())) if (!Items.textures.containsKey(k)) free(k);
            TreeSet<String> used = new TreeSet<String>();
            for (int id : Items.defs.keySet()) {
                JsonObject m = Items.mesh(id);
                if (m != null) for (int i = 0; i < m.getAsJsonArray("tex").size(); i++) used.add(m.getAsJsonArray("tex").get(i).getAsString());
            }
            TreeSet<String> redone = new TreeSet<String>();
            int tex = 0;
            for (String k : used) {
                byte[] png = Items.textures.get(k);
                if (png == null) return false;
                if (Arrays.equals(png, shownTex.get(k)) && (sprites.containsKey(k) || atlas.sprite(k) != null)) continue;
                BufferedImage img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
                if (img == null) return false;
                if (!texture(k, img, atlas)) {
                    System.out.println("[items] место в атласе кончилось — перезагрузка ресурсов");
                    return false;
                }
                shownTex.put(k, png);
                redone.add(k);
                tex++;
            }
            // модели
            TreeSet<Integer> ids = new TreeSet<Integer>(shownModels.keySet());
            ids.addAll(Items.defs.keySet());
            Object unknown = null;
            int models = 0;
            for (int id : ids) {
                JsonObject m = Items.mesh(id);
                String now = m == null ? null : key(id, m), was = shownModels.get(id);
                boolean moved = false;
                if (m != null) for (int i = 0; i < m.getAsJsonArray("tex").size(); i++) moved |= redone.contains(m.getAsJsonArray("tex").get(i).getAsString());
                if (now == null ? was == null : now.equals(was) && !moved) continue;
                Object loc = kMrl.newInstance("minecraft:mc189_item_" + id, "inventory");
                if (m == null) {
                    if (unknown == null) unknown = unknown(registry, get, kMrl);
                    if (unknown == null) return false;
                    put.invoke(registry, loc, unknown);
                    shownModels.remove(id);
                } else {
                    JsonArray names = m.getAsJsonArray("tex");
                    Object[] sp = new Object[names.size()];
                    for (int i = 0; i < sp.length; i++) {
                        String k = names.get(i).getAsString();
                        sp[i] = sprites.containsKey(k) ? sprites.get(k) : atlas.sprite(k);
                        if (sp[i] == null) return false;
                    }
                    put.invoke(registry, loc, Items.bake(m, sp, transforms(m, Items.isTool(id))));
                    shownModels.put(id, now);
                }
                models++;
            }
            if (models > 0) {
                Object mesher = ri.getClass().getMethod("a").invoke(ri); // ItemModelMesher помнит модели — забыть
                mesher.getClass().getMethod("b").invoke(mesher);
            }
            updated++;
            Hands.loaded(null);
            System.out.println("[items] на ходу: моделей " + models + ", текстур " + tex + ", " + (System.nanoTime() - t0) / 1000000 + " мс");
            return true;
        } catch (Throwable t) {
            System.err.println("[items] на ходу не вышло: " + t);
            t.printStackTrace();
            return false;
        } finally {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        }
    }

    /** Повороты модели (display) — как их прочла бы сама игра из models/item/…json. */
    static Object transforms(JsonObject mesh, boolean tool) throws Exception {
        Class<?> c = Class.forName("bgl", true, Items.cl()); // ModelBlock
        Object model = c.getMethod("a", String.class).invoke(null, Items.itemModel(mesh, tool).toString());
        return c.getMethod("g").invoke(model);
    }

    /** Кубик «неизвестный предмет» — модель любого id, у которого ничего нет. */
    static Object unknown(Object registry, Method get, Constructor<?> kMrl) throws Exception {
        for (int id = Items.FIRST + Items.COUNT - 2; id >= Items.FIRST; id--)
            if (!shownModels.containsKey(id)) return get.invoke(registry, kMrl.newInstance("minecraft:mc189_item_" + id, "inventory"));
        return null;
    }

    static void free(String k) {
        int[] p = places.remove(k);
        sprites.remove(k);
        shownTex.remove(k);
        if (p != null) fill(p, false);
    }

    static void fill(int[] p, boolean v) {
        for (int y = 0; y < p[3]; y++) for (int x = 0; x < p[2]; x++) busy[(p[1] + y) * N + p[0] + x] = v;
    }

    /** Первое свободное место w×h клеток; null — нет. */
    static int[] place(int w, int h) {
        for (int y = 0; y + h <= N; y++)
            next:
            for (int x = 0; x + w <= N; x++) {
                for (int b = 0; b < h; b++) for (int a = 0; a < w; a++) if (busy[(y + b) * N + x + a]) continue next;
                return new int[] {x, y, w, h};
            }
        return null;
    }

    /** Текстуру — в атлас: на прежнее место (тот же размер) или в запас. */
    static boolean texture(String k, BufferedImage img, Atlas atlas) throws Exception {
        int w = img.getWidth(), h = img.getHeight();
        Object old = sprites.get(k);
        boolean live = old != null;
        if (old == null) old = atlas.sprite(k);
        if (old != null && atlas.w(old) == w && atlas.h(old) == h) {
            int[] p = places.get(k);
            atlas.upload(img, atlas.x(old), atlas.y(old), live ? p[2] * CELL : w, live ? p[3] * CELL : h);
            return true;
        }
        Object area = atlas.sprite(LIVE);
        if (area == null || atlas.w(area) != SIZE || atlas.h(area) != SIZE) return false;
        if (live) free(k);
        int[] p = place((w + CELL - 1) / CELL, (h + CELL - 1) / CELL);
        if (p == null) return false;
        fill(p, true);
        int x = atlas.x(area) + p[0] * CELL, y = atlas.y(area) + p[1] * CELL;
        atlas.upload(img, x, y, p[2] * CELL, p[3] * CELL);
        places.put(k, p);
        sprites.put(k, Class.forName("Mc189Sprite", true, Items.cl())
                .getConstructor(String.class, int.class, int.class, int.class, int.class, int.class, int.class)
                .newInstance("minecraft:" + k, w, h, atlas.width, atlas.height, x, y));
        return true;
    }

    /** Атлас блоков и предметов (TextureMap, bmh) в видеопамяти. */
    static final class Atlas {
        final Object map;
        final Method sprite, name, x, y, w, h;
        final int width, height, levels;

        Atlas(Object map) throws Exception {
            this.map = map;
            ClassLoader cl = Items.cl();
            Class<?> c = Class.forName("bmi", false, cl);
            sprite = Class.forName("bmh", false, cl).getMethod("a", String.class);
            name = c.getMethod("i");
            x = c.getMethod("a");
            y = c.getMethod("b");
            w = c.getMethod("c");
            h = c.getMethod("d");
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, (Integer) map.getClass().getMethod("b").invoke(map)); // getGlTextureId
            width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
            height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
            int n = 0;
            while (n < 4 && GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, n + 1, GL11.GL_TEXTURE_WIDTH) == width >> n + 1) n++;
            levels = n;
        }

        /** Спрайт из атласа; null — такого нет. */
        Object sprite(String k) throws Exception {
            Object s = sprite.invoke(map, "minecraft:" + k);
            return s != null && ("minecraft:" + k).equals(name.invoke(s)) ? s : null;
        }

        int x(Object s) throws Exception { return (Integer) x.invoke(s); }
        int y(Object s) throws Exception { return (Integer) y.invoke(s); }
        int w(Object s) throws Exception { return (Integer) w.invoke(s); }
        int h(Object s) throws Exception { return (Integer) h.invoke(s); }

        /** Картинка в (x, y), место cw×ch (лишнее — продолжение края), и все уменьшенные копии. */
        void upload(BufferedImage img, int x, int y, int cw, int ch) {
            int[] px = new int[cw * ch];
            for (int b = 0; b < ch; b++)
                for (int a = 0; a < cw; a++) px[b * cw + a] = img.getRGB(Math.min(a, img.getWidth() - 1), Math.min(b, img.getHeight() - 1));
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
            for (int l = 0; l <= levels; l++) {
                ByteBuffer buf = BufferUtils.createByteBuffer(cw * ch * 4).order(java.nio.ByteOrder.BIG_ENDIAN);
                for (int p : px) buf.putInt((p & 0xFFFFFF) << 8 | p >>> 24);
                buf.flip();
                GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, l, x >> l, y >> l, cw, ch, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
                if (cw < 2 || ch < 2 || (cw & 1) != 0 || (ch & 1) != 0) return;
                int hw = cw / 2, hh = ch / 2;
                int[] half = new int[hw * hh];
                for (int b = 0; b < hh; b++)
                    for (int a = 0; a < hw; a++) half[b * hw + a] = avg(px[b * 2 * cw + a * 2], px[b * 2 * cw + a * 2 + 1], px[(b * 2 + 1) * cw + a * 2], px[(b * 2 + 1) * cw + a * 2 + 1]);
                px = half;
                cw = hw;
                ch = hh;
            }
        }

        /** Среднее четырёх точек: цвет — с весом непрозрачности (прозрачные не темнят края). */
        static int avg(int... v) {
            int sa = 0, r = 0, g = 0, b = 0;
            for (int p : v) {
                int a = p >>> 24;
                sa += a;
                r += (p >> 16 & 255) * a;
                g += (p >> 8 & 255) * a;
                b += (p & 255) * a;
            }
            return sa == 0 ? 0 : sa / 4 << 24 | r / sa << 16 | g / sa << 8 | b / sa;
        }
    }

    private LiveItems() {}
}
