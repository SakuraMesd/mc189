import mc189.render.RenderSection;
import mc189.render.RenderSectionManager;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Проверка своего рендерера (R1 + R2) без окна игры (вызывает Verify.bakeModels, без OptiFine):
 *  1. модели и текстуры игры (ModelManager), BlockRendererDispatcher — как в игре;
 *  2. ненастоящий мир (WorldClient без конструктора + свой поставщик чанков) с небольшой сценой: земля, вода, стекло,
 *     цветное стекло, лёд, дерево с листвой, цветы, факел, модель Blockbench;
 *  0. R2: ArenaSelfTest (общий буфер региона: куски, освобождение, уплотнение, рост);
 *  3. сборка секции: RenderChunk.rebuildChunk игры против Mc189Mesher (одиночные блоки и вся сцена, байт в байт —
 *     сетки игры разложены по группам сторон FaceGroups; сцена — из арен регионов, сетки игры сдвинуты к региону);
 *  4. картинка: свой конвейер (менеджер секций, потоки сборки, обход видимости, регионы, glMultiDrawArrays) →
 *     game/render-r2-test.png (и без отбрасывания граней — render-r2-nocull-test.png), те же сетки игры через
 *     WorldVertexBufferUploader → game/render-vanilla-test.png, попиксельное сравнение; вызовов — по одному на регион и слой;
 *  5. сдвиг окна высокого мира (данные чанков и камера −16 блоков, менеджер shift) без пересборки — та же картинка;
 *  6. камера сверху: нижние группы граней не рисуются, картинка с отбрасыванием = без него.
 */
public final class Mc189RenderVerify {
    static final int W = 640, H = 400;
    static final float EYE = 1.62F;
    static final String[] LN = {"SOLID", "CUTOUT_MIPPED", "CUTOUT", "TRANSLUCENT"};

    static Object unsafe;
    static java.lang.reflect.Method alloc;

    static Object alloc(Class<?> c) throws Exception {
        if (unsafe == null) {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            unsafe = uf.get(null);
            alloc = uc.getMethod("allocateInstance", Class.class);
        }
        return alloc.invoke(unsafe, c);
    }

    static void set(Class<?> c, Object o, String f, Object v) throws Exception {
        Field fl = c.getDeclaredField(f);
        fl.setAccessible(true);
        fl.set(o, v);
    }

    static void p(String s) {
        System.out.println("VERIFY: рендерер R2: " + s);
    }

    // ---------------------------------------------------------------- мир

    /**
     * Поставщик чанков ненастоящего мира — как ChunkProviderClient: чего нет, то пустой общий чанк (без вставки:
     * его спрашивают и потоки сборки). Чанки сцены создаются заранее (create) в главном потоке.
     */
    static final class Prov implements amv {
        final Map<Long, amy> chunks = new java.util.concurrent.ConcurrentHashMap<Long, amy>();
        adm w;
        amy blank;

        static long key(int x, int z) {
            return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
        }

        amy create(int x, int z) {
            amy c = chunks.get(key(x, z));
            if (c == null) {
                c = new amy(w, x, z);
                java.util.Arrays.fill(c.k(), (byte) 1); // равнины
                chunks.put(key(x, z), c);
            }
            return c;
        }

        public boolean a(int x, int z) { return true; } // «загружен» любой (пустой общий) — биом из чанка

        public amy d(int x, int z) {
            amy c = chunks.get(key(x, z));
            if (c != null) return c;
            if (blank == null) {
                blank = new amy(w, 0, 0);
                java.util.Arrays.fill(blank.k(), (byte) 1);
            }
            return blank;
        }

        public amy a(cj p) { return d(p.n() >> 4, p.p() >> 4); }
        public void a(amv a, int x, int z) {}
        public boolean a(amv a, amy c, int x, int z) { return false; }
        public boolean a(boolean b, nu n) { return true; }
        public boolean d() { return false; }
        public boolean e() { return false; }
        public String f() { return "mc189 verify"; }
        public List<ady.c> a(pt t, cj p) { return null; }
        public cj a(adm w, String s, cj p) { return null; }
        public int g() { return chunks.size(); }
        public void a(amy c, int x, int z) {}
        public void c() {}
    }

    static Prov prov;
    static bdb world;

    static void put(int x, int y, int z, alz st) {
        amy c = prov.create(x >> 4, z >> 4);
        amz[] arr = c.h();
        int sy = y >> 4;
        if (arr[sy] == null) {
            arr[sy] = new amz(sy << 4, true);
            java.util.Arrays.fill(arr[sy].i().a(), (byte) 0xFF); // свет неба полный (как Tall)
        }
        arr[sy].a(x & 15, y & 15, z & 15, st);
    }

    static void recount() {
        for (amy c : prov.chunks.values()) for (amz s : c.h()) if (s != null) s.e();
    }

    static alz st(String name) {
        afh b = afh.b(name);
        if (b == null) throw new IllegalStateException("нет блока " + name);
        return b.Q();
    }

    static alz bbState;
    static String bbName;

    static void scene() {
        alz stone = st("stone"), dirt = st("dirt"), grass = st("grass"), water = st("water");
        for (int x = -16; x < 32; x++)
            for (int z = -16; z < 32; z++) {
                put(x, 60, z, stone);
                put(x, 61, z, dirt);
                put(x, 62, z, dirt);
                put(x, 63, z, grass);
            }
        for (int x = 2; x <= 6; x++) for (int z = 2; z <= 6; z++) { put(x, 63, z, water); put(x, 62, z, water); }
        alz glass = st("glass");
        put(10, 64, 4, glass); put(11, 64, 4, glass); put(10, 65, 4, glass);
        put(14, 64, 8, st("stained_glass"));
        put(16, 64, 4, st("ice"));
        alz log = st("log"), leaves = st("leaves");
        for (int x = 18; x <= 22; x++) for (int y = 67; y <= 69; y++) for (int z = 8; z <= 12; z++) put(x, y, z, leaves);
        for (int y = 64; y <= 68; y++) put(20, y, 10, log);
        put(5, 64, 12, st("red_flower")); put(6, 64, 13, st("red_flower"));
        put(8, 64, 8, st("torch"));
        if (bbState != null) { put(12, 64, 12, bbState); put(13, 64, 14, bbState); put(-5, 64, 18, bbState); }
        if (EDGECULL && bbByName("monitor_cluster") != null && bbByName("bracket_monitor") != null) { // -Dmc189.bb.edgecull=1: модели вплотную друг на друге
            put(-6, 64, 8, bbByName("monitor_cluster")); put(-6, 65, 8, bbByName("trash_bin"));
            put(-8, 64, 8, bbByName("bracket_monitor")); put(-8, 65, 8, bbByName("hydrant"));
        }
        if (bbState != null && mc189.render.FaceGroups.OCT) { put(1, 68, 10, bbState); put(15, 68, 14, bbState); put(-3, 69, 4, bbState); }
        for (int x = -10; x <= 25; x++) for (int y = 64; y <= 70; y++) put(x, y, 22, stone);
    }

    /** -Dmc189.bb.edgecull=1 (Mc189Model.edges): грань модели на краю клетки прячется и за соседней моделью */
    static final boolean EDGECULL = "1".equals(System.getProperty("mc189.bb.edgecull"));

    /** состояние модели Blockbench по части имени блока (null — нет такой) */
    static alz bbByName(String part) {
        for (int id = 1; id < 4096; id++) {
            afh b = afh.c(id);
            if (b instanceof Mc189Model && b.a() != null && b.a().contains(part)) return b.Q();
        }
        return null;
    }

    /**
     * -Dmc189.bb.edgecull=1: мусорка на кластере мониторов (дно 0.1875..0.8125 = верх кластера) — обе грани шва не
     * рисуются: квадов на 2 меньше, чем у моделей по отдельности; гидрант на кронштейне (дно гидранта больше верха
     * кронштейна) — прячется только верх кронштейна; кластер на мусорке (у мусорки нет верха на краю) — без изменений.
     * Сборка игры и своя — байт в байт.
     */
    static int edgeCull(float cx, float cy, float cz) throws Exception {
        String[][] pairs = {{"monitor_cluster", "trash_bin", "2"}, {"bracket_monitor", "hydrant", "1"}, {"trash_bin", "monitor_cluster", "0"}};
        StringBuilder sb = new StringBuilder();
        int bad = 0;
        for (int i = 0; i < pairs.length; i++) {
            alz lo = bbByName(pairs[i][0]), hi = bbByName(pairs[i][1]);
            if (lo == null || hi == null) { sb.append(" нет ").append(pairs[i][0]).append("/").append(pairs[i][1]); bad++; continue; }
            int[] q = new int[3];
            for (int k = 0; k < 3; k++) {
                int ox = 16 * (40 + 6 * i + 2 * k), oy = 16 * 4, oz = 16 * 20;
                if (k != 1) put(ox + 7, oy + 7, oz + 7, lo);
                if (k != 0) put(ox + 7, oy + 8, oz + 7, hi);
                recount();
                byte[][] a = grouped(vanilla(ox, oy, oz, cx, cy, cz)), b = ours(ox, oy, oz, cx, cy, cz);
                if (!cmp(a, b).isEmpty()) bad++;
                for (byte[] l : a) if (l != null) q[k] += l.length / 112;
            }
            int want = Integer.parseInt(pairs[i][2]), got = q[0] + q[1] - q[2];
            if (got != want) bad++;
            sb.append(" ").append(pairs[i][1]).append(" на ").append(pairs[i][0]).append(": ").append(q[0]).append("+").append(q[1])
                    .append("→").append(q[2]).append(" (−").append(got).append(", ждём −").append(want).append(")");
        }
        p("-Dmc189.bb.edgecull=1, модели вплотную:" + sb + (bad == 0 ? " — верно" : " ОШИБКА"));
        return bad > 0 ? 1 : 0;
    }

    // ---------------------------------------------------------------- игра: сборка секции

    static bfr fakeRg;

    /** RenderChunk.rebuildChunk игры для секции → байты по слоям (null — слой пуст). */
    static byte[][] vanilla(int ox, int oy, int oz, float cx, float cy, float cz) throws Exception {
        bht rc = new bht(world, fakeRg, new cj(ox, oy, oz), 0);
        Object rebuild = Class.forName("bhn$b").getEnumConstants()[0];
        bhn task = new bhn(rc, (bhn.b) rebuild);
        bfg builder = new bfg();
        task.a(builder);
        task.a((bhn.a) Class.forName("bhn$a").getEnumConstants()[1]); // COMPILING
        rc.b(cx, cy, cz, task);
        bhq comp = task.c();
        byte[][] out = new byte[4][];
        for (adf l : adf.values()) {
            if (comp == null || !comp.d(l) || comp.b(l)) continue;
            ByteBuffer b = builder.a(l).f();
            byte[] d = new byte[b.limit()];
            b.position(0);
            b.get(d);
            b.position(0);
            out[l.ordinal()] = d;
        }

        return out;
    }

    static byte[][] ours(int ox, int oy, int oz, float cx, float cy, float cz) {
        bff g = Mc189Mesher.snapshot(world, ox, oy, oz);
        // дешёвая проверка пустоты (планировщик R2) обязана совпадать со снимком игры; собираем же тем путём,
        // что поток сборки R2: чанки найдены «в главном потоке» (gather), снимок — из них
        amy[] chunks = new amy[9];
        boolean any = Mc189Mesher.gather(world, ox, oy, oz, chunks);
        bff c = any ? Mc189Mesher.snapshot(world, chunks, ox, oy, oz) : null;
        if (Mc189Mesher.isEmpty(world, ox, oy, oz) != (g == null) || any == (g == null) || (c == null) != (g == null))
            throw new IllegalStateException("isEmpty/gather не совпал со снимком в " + ox + "," + oy + "," + oz);
        byte[][] out = new byte[4][];
        if (c == null) return out;
        mc189.render.BuildResult r = Mc189Mesher.build(c, ox, oy, oz, new Mc189Mesher.Ctx(), cx, cy, cz);
        for (int l = 0; l < 4; l++) {
            if (r.vertices[l] == 0) continue;
            ByteBuffer b = r.data[l];
            byte[] d = new byte[b.limit()];
            b.get(d);
            out[l] = lodNear(d, r.groups[l]);
        }
        return out;
    }

    /**
     * -Dmc189.bb.lod=1: сетка R2 без квадов «только вдали» (FaceGroups.LOD_FAR — их у игры нет); вблизи рисуется ровно
     * остальное. Без флага / без кусков моделей — как есть.
     */
    static byte[] lodNear(byte[] d, int[] g) {
        if (!mc189.render.FaceGroups.LOD || d == null || g == null || g.length < mc189.render.FaceGroups.STRIDE
                || g[mc189.render.FaceGroups.LOD_ANY] == 0) return d;
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(d.length);
        for (int f = 0; f < mc189.render.FaceGroups.COUNT; f++) {
            int a = g[f], e = g[mc189.render.FaceGroups.LOD_FAR_AT + f];
            o.write(d, a * 112, (e - a) * 112);
        }
        return o.toByteArray();
    }

    /** -Dmc189.bb.lod=1: квады (по 112 байт) по порядку байт — модель кладётся частями, порядок внутри группы другой. */
    static byte[] quadsSorted(byte[] d) {
        if (d == null) return null;
        final int n = d.length / 112;
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        final byte[] dd = d;
        java.util.Arrays.sort(idx, new java.util.Comparator<Integer>() {
            public int compare(Integer x, Integer y) {
                for (int k = 0; k < 112; k++) {
                    int c = dd[x * 112 + k] - dd[y * 112 + k];
                    if (c != 0) return c;
                }
                return 0;
            }
        });
        byte[] out = new byte[d.length];
        for (int i = 0; i < n; i++) System.arraycopy(d, idx[i] * 112, out, i * 112, 112);
        return out;
    }

    /** Сетка игры, разложенная по группам сторон как у Mc189Mesher (R2; прозрачный — как есть). */
    static byte[][] grouped(byte[][] a) {
        byte[][] out = new byte[4][];
        for (int l = 0; l < 4; l++) {
            if (a[l] == null) continue;
            if (l == 3) {
                out[l] = a[l];
                continue;
            }
            ByteBuffer b = ByteBuffer.allocateDirect(a[l].length).order(java.nio.ByteOrder.nativeOrder());
            b.put(a[l]);
            b.flip();
            mc189.render.FaceGroups.sort(b, a[l].length / 28, new int[mc189.render.FaceGroups.COUNT + 1], new float[mc189.render.FaceGroups.PLANES]);
            out[l] = new byte[a[l].length];
            b.get(out[l]);
        }
        return out;
    }

    /** Позиции вершин + сдвиг (как при загрузке в арену региона). */
    static byte[] shifted(byte[] d, int[] off) {
        ByteBuffer b = ByteBuffer.wrap(d.clone()).order(java.nio.ByteOrder.nativeOrder());
        for (int o = 0; o < d.length; o += 28)
            for (int k = 0; k < 3; k++) b.putFloat(o + 4 * k, b.getFloat(o + 4 * k) + off[k]);
        return b.array();
    }

    static String cmp(byte[][] a, byte[][] b) {
        StringBuilder sb = new StringBuilder();
        for (int l = 0; l < 4; l++) {
            if (a[l] == null && b[l] == null) continue;
            boolean same = a[l] != null && b[l] != null && (java.util.Arrays.equals(a[l], b[l])
                    || mc189.render.FaceGroups.LOD && java.util.Arrays.equals(quadsSorted(a[l]), quadsSorted(b[l])));
            if (!same) {
                sb.append(" ").append(LN[l]).append(" ОТЛИЧАЕТСЯ (игра ").append(a[l] == null ? 0 : a[l].length / 28)
                        .append(" вершин, своё ").append(b[l] == null ? 0 : b[l].length / 28).append(")");
            }
        }
        return sb.toString();
    }

    static String layers(byte[][] a) {
        StringBuilder sb = new StringBuilder();
        for (int l = 0; l < 4; l++) if (a[l] != null) sb.append(sb.length() > 0 ? "+" : "").append(LN[l]).append(":").append(a[l].length / 28);
        return sb.length() == 0 ? "пусто" : sb.toString();
    }

    // ---------------------------------------------------------------- GL

    static int lightTex;

    /** Своя световая карта (как EntityRenderer.enableLightmap): яркость = max(блок, небо)/15. */
    static void lightmap(boolean on) {
        GL13.glActiveTexture(bqs.r);
        if (on) {
            GL11.glMatrixMode(GL11.GL_TEXTURE);
            GL11.glLoadIdentity();
            float f = 0.00390625F;
            GL11.glScalef(f, f, f);
            GL11.glTranslatef(8.0F, 8.0F, 8.0F);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, lightTex);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
        } else {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
        }
        GL13.glActiveTexture(bqs.q);
    }

    static void makeLightTex() {
        lightTex = GL11.glGenTextures();
        ByteBuffer b = BufferUtils.createByteBuffer(16 * 16 * 4);
        for (int v = 0; v < 16; v++)
            for (int u = 0; u < 16; u++) {
                int c = 40 + Math.max(u, v) * 215 / 15;
                b.put((byte) c).put((byte) c).put((byte) c).put((byte) 255);
            }
        b.flip();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, lightTex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 16, 16, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
    }

    static double feetX, feetY, feetZ;
    static float yaw = -20F, pitch = 28F;

    /** вид: 0 — от первого лица; 1 — от третьего (на 4 блока назад) с креном; 2 — как пилот корабля (Ships: крен, сдвиг −d, без высоты глаз) */
    static int camMode;
    static float roll;
    static double pdx, pdy, pdz, far = 256;

    /** размер кадра для camera() (замер Mc189RenderBench рисует в свой Pbuffer побольше) */
    static int vw = W, vh = H;

    static void camera() {
        GL11.glViewport(0, 0, vw, vh);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        double near = 0.05, top = near * Math.tan(Math.toRadians(70) / 2), right = top * vw / vh;
        GL11.glFrustum(-right, right, -top, top, near, far);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        if (camMode == 1) GL11.glTranslatef(0, 0, -4F);
        if (camMode != 0) GL11.glRotatef(roll, 0, 0, 1);
        GL11.glRotatef(pitch, 1, 0, 0);
        GL11.glRotatef(yaw + 180.0F, 0, 1, 0);
        if (camMode == 2) GL11.glTranslated(-pdx, -pdy, -pdz);
        else GL11.glTranslatef(0, -EYE, 0);
    }

    static void beginFrame(int tex) {
        camera();
        GL11.glClearColor(0.55F, 0.7F, 1.0F, 1.0F);
        GL11.glClearDepth(1.0);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_BLEND);
        GL13.glActiveTexture(bqs.q);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glColor4f(1, 1, 1, 1);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1F);
    }

    /** Состояние слоя как EntityRenderer.renderWorldPass 1.8.9. */
    static void layerState(int l, boolean begin) {
        if (begin) {
            if (l == 0) GL11.glDisable(GL11.GL_ALPHA_TEST);
            else GL11.glEnable(GL11.GL_ALPHA_TEST);
            if (l == 3) {
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glDepthMask(false);
            }
        } else if (l == 3) {
            GL11.glDepthMask(true);
            GL11.glDisable(GL11.GL_BLEND);
        }
    }

    static BufferedImage grab(String file) throws Exception {
        GL11.glFinish();
        ByteBuffer px = BufferUtils.createByteBuffer(W * H * 4);
        GL11.glReadPixels(0, 0, W, H, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int i = ((H - 1 - y) * W + x) * 4;
                img.setRGB(x, y, (px.get(i) & 0xFF) << 16 | (px.get(i + 1) & 0xFF) << 8 | (px.get(i + 2) & 0xFF));
            }
        java.io.File out = new java.io.File(net.minecraft.launchwrapper.Launch.minecraftHome, file);
        javax.imageio.ImageIO.write(img, "png", out);
        return img;
    }

    /** {пикселей с разницей > 24 по каналу, не цвета неба в A} */
    static int[] diff(BufferedImage a, BufferedImage b) {
        int bad = 0, filled = 0;
        int sky = a.getRGB(0, 0);
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int p = a.getRGB(x, y), q = b.getRGB(x, y);
                if (p != sky) filled++;
                for (int s = 0; s <= 16; s += 8) {
                    if (Math.abs(((p >> s) & 0xFF) - ((q >> s) & 0xFF)) > 24) {
                        bad++;
                        break;
                    }
                }
            }
        return new int[] {bad, filled};
    }

    // ---------------------------------------------------------------- свой конвейер

    static final class TestRender extends Mc189Render {
        TestRender(bfr rg) {
            super(rg);
        }

        @Override
        protected void lightmap(boolean on) {
            Mc189RenderVerify.lightmap(on);
        }
    }

    static bic frustum() {
        bic f = new bic(bib.a());
        f.a(feetX, feetY, feetZ);
        return f;
    }

    /** Обход + сборка + загрузка, пока видимые не собраны. */
    static int settle(TestRender r, bic fr) throws Exception {
        return settle(r, fr, 400);
    }

    static int settle(TestRender r, bic fr, int maxIt) throws Exception {
        r.camera = fr;
        int it = 0;
        for (; it < maxIt; it++) {
            r.mgr.setupTerrain(feetX, feetY + EYE, feetZ, yaw, pitch, r.frustum, true, false);
            r.mgr.updateChunks(Long.MAX_VALUE);
            // загруженное могло открыть новые секции — обход ещё раз (в игре — в следующем кадре)
            r.mgr.setupTerrain(feetX, feetY + EYE, feetZ, yaw, pitch, r.frustum, true, false);
            if (it > 1 && r.mgr.idle() && r.mgr.pendingVisible() == 0 && !r.mgr.needsGraphUpdate()) break;
            Thread.sleep(3);
        }
        return it;
    }

    static int drawOurs(TestRender r, int tex) {
        return drawOurs(r, tex, true);
    }

    static int drawOurs(TestRender r, int tex, boolean cull) {
        r.mgr.faceCull = cull;
        beginFrame(tex);
        int draws = mc189.loader.Perf.draws, n = 0;
        for (int l = 0; l < 4; l++) {
            layerState(l, true);
            n += r.mgr.render(l, feetX, feetY, feetZ, feetX, feetY + EYE, feetZ);
            layerState(l, false);
        }
        r.mgr.faceCull = true;
        return mc189.loader.Perf.draws - draws;
    }

    /** Пар (регион, слой) с геометрией среди видимых — столько должно быть вызовов отрисовки без отбрасывания граней. */
    static int regionLayers(TestRender r) {
        java.util.HashSet<String> set = new java.util.HashSet<String>();
        for (RenderSection s : r.mgr.visible) {
            int[] off = r.mgr.regionOffset(s);
            for (int l = 0; l < 4; l++) {
                if (s.count[l] == 0) continue;
                set.add(l + ":" + (s.x >> 3) + "," + ((s.y * 16 - off[1]) >> 4) + "," + (s.z >> 3));
            }
        }
        return set.size();
    }

    // ---------------------------------------------------------------- проверка

    public static int run(Object resObj) {
        int fail = 0;
        org.lwjgl.opengl.Pbuffer pb = null;
        TestRender r = null;
        try {
            long t0 = System.currentTimeMillis();
            pb = new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null);
            pb.makeCurrent();
            bqs.a(); // OpenGlHelper.initializeTextures: номера текстурных блоков, VBO
            // 0. R2: общий буфер региона (агент A) — в том же контексте GL
            List<String> at = mc189.render.ArenaSelfTest.run();
            boolean arenaOk = !at.isEmpty() && "OK".equals(at.get(0));
            StringBuilder ab = new StringBuilder();
            for (int i = 1; i < at.size(); i++) ab.append(i > 1 ? "; " : "").append(at.get(i));
            p("арена региона (ArenaSelfTest): " + (arenaOk ? "совпадает" : "ОШИБКА " + at.get(0)) + " | " + ab);
            if (!arenaOk) fail++;
            ave mc = ave.A();
            bni res = (bni) resObj;
            // как Minecraft при старте: разделы .mcmeta текстур (анимация воды и т.п.) и карты цвета травы/листвы
            Field mf = bnn.class.getDeclaredField("f");
            mf.setAccessible(true);
            bny ser = (bny) mf.get(res);
            ser.a(new boo(), bon.class);
            ser.a(new bob(), boa.class);
            new bnf().a(res);
            new bne().a(res);
            bmh tex = new bmh("textures");
            bou man = new bou(tex);
            set(ave.class, mc, "aG", tex);
            man.a(res); // модели и атлас, как при загрузке игры
            bgd disp = new bgd(man.c(), mc.t);
            set(ave.class, mc, "aQ", disp);

            // ненастоящий мир
            prov = new Prov();
            world = (bdb) alloc(bdb.class);
            prov.w = world;
            prov.blank = new amy(world, 0, 0);
            java.util.Arrays.fill(prov.blank.k(), (byte) 1);
            set(adm.class, world, "v", prov);
            set(adm.class, world, "t", new ano());
            ato info = (ato) alloc(ato.class);
            set(ato.class, info, "c", adr.b);
            set(adm.class, world, "x", info);
            fakeRg = (bfr) alloc(bfr.class);
            set(bfr.class, fakeRg, "n", new java.util.HashSet<akw>());

            // модель Blockbench: первый блок, у которого модель — Mc189BakedModel
            for (int id = 1; id < 4096 && bbState == null; id++) {
                afh b = afh.c(id);
                if (b == null || b == afh.c(0)) continue;
                if (disp.a().b(b.Q()) instanceof Mc189BakedModel) {
                    bbState = b.Q();
                    bbName = b.a();
                }
            }
            if (mc189.render.FaceGroups.OCT) {
                // -Dmc189.bb.octgroups=1: проверять модель с наклонными гранями (телевизор), иначе их в сцене нет
                for (int id = 1; id < 4096; id++) {
                    afh b = afh.c(id);
                    if (b == null || b == afh.c(0) || b.a() == null || !b.a().contains("funny_tv")) continue;
                    if (disp.a().b(b.Q()) instanceof Mc189BakedModel) {
                        bbState = b.Q();
                        bbName = b.a();
                        break;
                    }
                }
            }
            p("модель Blockbench для проверки: " + bbName);

            // 1. одиночные блоки: сборка игры и своя — байт в байт
            String[] names = {"stone", "glass", "water", "stained_glass", "leaves", "red_flower", "torch", "bb"};
            float cx = 100.5F, cy = 75.3F, cz = 90.2F;
            StringBuilder single = new StringBuilder();
            int singleBad = 0;
            for (int i = 0; i < names.length; i++) {
                alz s = names[i].equals("bb") ? bbState : st(names[i]);
                if (s == null) continue;
                int ox = 16 * (20 + 2 * i), oy = 16 * 4, oz = 16 * 20;
                put(ox + 7, oy + 7, oz + 7, s);
                put(ox + 8, oy + 7, oz + 7, st("stone")); // сосед — грань прячется
                recount();
                byte[][] a = grouped(vanilla(ox, oy, oz, cx, cy, cz)), b = ours(ox, oy, oz, cx, cy, cz);
                String d = cmp(a, b);
                if (!d.isEmpty() || layers(a).equals("пусто")) singleBad++;
                single.append(" ").append(names[i].equals("bb") ? bbName : names[i]).append("[").append(layers(a)).append(d.isEmpty() ? " =" : d).append("]");
            }
            p("сборка одиночных блоков (игра RenderChunk.rebuildChunk ↔ Mc189Mesher):" + single + (singleBad == 0 ? " — совпадает" : " ОШИБКА"));
            if (singleBad > 0) fail++;
            if (EDGECULL) fail += edgeCull(cx, cy, cz);

            // 2. сцена и камера
            scene();
            recount();
            feetX = 8.5;
            feetY = 69.0;
            feetZ = -14.5;
            makeLightTex();
            int atlas = tex.b();

            r = new TestRender(fakeRg);
            r.reload(world, 3);
            beginFrame(atlas);
            bic fr = frustum();
            long tb = System.nanoTime();
            int iters = settle(r, fr);
            long buildMs = (System.nanoTime() - tb) / 1_000_000;
            int vis = r.mgr.visible.size(), geo = 0;
            for (RenderSection s : r.mgr.visible) if (s.hasGeometry()) geo++;
            if (Boolean.getBoolean("mc189.r1debug")) {
                java.util.TreeSet<String> vs = new java.util.TreeSet<String>();
                for (RenderSection s : r.mgr.visible) vs.add(s.x + "," + s.y + "," + s.z + (s.built ? "" : "u"));
                p("видимые: " + vs);
            }
            p("свой конвейер: секций в кольце "+ r.mgr.sectionCount() + ", видно " + vis + ", с геометрией " + geo + ", шагов " + iters
                    + ", сборка " + buildMs + " мс, потоков " + r.mgr.threads() + " | " + r.mgr.status());

            // renderInfos игры (по ним renderEntities рисует существ и блоки-содержимое) = видимые секции, позиции верные
            List<?> infoList = (List<?>) Mc189Render.F_INFOS.get(fakeRg);
            int infoOk = 0;
            for (int i = 0; i < infoList.size() && i < r.mgr.visible.size(); i++) {
                RenderSection s = r.mgr.visible.get(i);
                bht rc = ((bfr.a) infoList.get(i)).a;
                if (rc.j().equals(new cj(s.x << 4, s.y << 4, s.z << 4)) && rc.g() != null) infoOk++;
            }
            boolean infosOk = infoList.size() == r.mgr.visible.size() && infoOk == infoList.size();
            p("renderInfos для существ/блоков-содержимого: " + infoList.size() + " записей, позиции верны у " + infoOk + (infosOk ? "" : " ОШИБКА"));
            if (!infosOk) fail++;

            // сетки сцены: VBO своего конвейера против сборки игры
            float ex = (float) feetX, ey = (float) (feetY + EYE), ez = (float) feetZ;
            int secOk = 0, secBad = 0, secAll = 0, inFrustumGeo = 0, missing = 0;
            StringBuilder bad = new StringBuilder();
            List<int[]> vanillaSecs = new ArrayList<int[]>();
            Map<String, byte[][]> vmesh = new HashMap<String, byte[][]>();
            for (int sx = -2; sx <= 2; sx++)
                for (int sy = 2; sy <= 5; sy++)
                    for (int sz = -2; sz <= 2; sz++) {
                        byte[][] a = grouped(vanilla(sx << 4, sy << 4, sz << 4, ex, ey, ez));
                        if (layers(a).equals("пусто")) continue;
                        boolean inFr = fr.b(sx * 16 - 1, sy * 16 - 1, sz * 16 - 1, sx * 16 + 17, sy * 16 + 17, sz * 16 + 17);
                        vanillaSecs.add(new int[] {sx, sy, sz});
                        vmesh.put(sx + "," + sy + "," + sz, a);
                        if (!inFr) continue;
                        inFrustumGeo++;
                        RenderSection s = r.mgr.get(sx, sy, sz);
                        if (s == null || !r.mgr.visible.contains(s)) {
                            missing++;
                            bad.append(" нет в видимых ").append(sx).append(",").append(sy).append(",").append(sz);
                            continue;
                        }
                        secAll++;
                        byte[][] b = new byte[4][];
                        int[] off = r.mgr.regionOffset(s);
                        byte[][] as = new byte[4][];
                        for (int l = 0; l < 4; l++) {
                            if (a[l] != null) as[l] = shifted(a[l], off);
                            if (s.count[l] == 0) continue;
                            mc189.render.RegionArena.Slice sl = s.slice(l);
                            ByteBuffer bb = BufferUtils.createByteBuffer(sl.vertexCount * 28);
                            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, s.arena(l).vbo());
                            GL15.glGetBufferSubData(GL15.GL_ARRAY_BUFFER, (long) sl.firstVertex * 28, bb);
                            b[l] = new byte[bb.remaining()];
                            bb.get(b[l]);
                            b[l] = lodNear(b[l], s.groups(l));
                        }
                        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                        String d = cmp(as, b);
                        if (d.isEmpty()) secOk++;
                        else {
                            secBad++;
                            bad.append(" ").append(sx).append(",").append(sy).append(",").append(sz).append(d);
                        }
                    }
            p("сетки сцены в аренах регионов (сдвиг к региону) против игры: секций " + secAll + "/" + inFrustumGeo + " в пирамиде, совпало " + secOk
                    + (secBad + missing == 0 ? "" : " ОШИБКИ:" + bad));
            if (secBad + missing > 0 || secAll == 0) fail++;

            // 3. картинка своим конвейером: без отбрасывания граней — вызовов ровно по одному на регион и слой
            long[] cul0 = r.mgr.statCulledQuads.clone();
            int expDraws = regionLayers(r);
            int draws0 = drawOurs(r, atlas, false);
            BufferedImage noCull = grab("render-r2-nocull-test.png");
            int draws = drawOurs(r, atlas);
            BufferedImage ours = grab("render-r2-test.png");
            long culled = 0;
            for (int i = 0; i < cul0.length; i++) culled += r.mgr.statCulledQuads[i] - cul0[i];
            int[] dc = diff(noCull, ours);
            boolean drawsOk = draws0 == expDraws && draws <= draws0 && draws0 > 0;
            p("вызовов отрисовки: " + draws0 + " (регион×слой с геометрией: " + expDraws + ", регионов " + r.mgr.regionCount()
                    + ", секций с геометрией " + geo + "), с отбрасыванием граней " + draws + ", пропущено квадов " + culled
                    + ", картинка с отбрасыванием ↔ без: " + dc[0] + " пикс." + (drawsOk && dc[0] == 0 ? " — верно" : " ОШИБКА"));
            if (!drawsOk || dc[0] != 0) fail++;
            // пересортировки, начатые прозрачным слоем, — дождаться
            for (int i = 0; i < 200 && !r.mgr.idle(); i++) {
                Thread.sleep(3);
                r.mgr.updateChunks(Long.MAX_VALUE);
            }

            // 4. те же сетки игры её же отрисовкой (WorldVertexBufferUploader), порядок и сдвиг как у RenderGlobal
            beginFrame(atlas);
            bfe up = new bfe();
            final double fx = feetX, fy = feetY, fz = feetZ;
            List<int[]> order = new ArrayList<int[]>();
            for (int[] s : vanillaSecs) if (fr.b(s[0] * 16 - 1, s[1] * 16 - 1, s[2] * 16 - 1, s[0] * 16 + 17, s[1] * 16 + 17, s[2] * 16 + 17)) order.add(s);
            java.util.Collections.sort(order, new java.util.Comparator<int[]>() {
                public int compare(int[] a, int[] b) {
                    return Double.compare(d2(a), d2(b));
                }

                double d2(int[] s) {
                    double dx = s[0] * 16 + 8 - fx, dy = s[1] * 16 + 8 - fy, dz = s[2] * 16 + 8 - fz;
                    return dx * dx + dy * dy + dz * dz;
                }
            });
            int vdraws = 0;
            for (int l = 0; l < 4; l++) {
                layerState(l, true);
                lightmap(true);
                for (int k = 0; k < order.size(); k++) {
                    int[] s = order.get(l == 3 ? order.size() - 1 - k : k);
                    byte[] d = vmesh.get(s[0] + "," + s[1] + "," + s[2])[l];
                    if (d == null) continue;
                    bfd wr = new bfd(d.length / 4 + 64);
                    wr.a(7, bms.a);
                    java.nio.IntBuffer ib = ByteBuffer.wrap(d).order(java.nio.ByteOrder.nativeOrder()).asIntBuffer();
                    int[] ints = new int[ib.remaining()];
                    ib.get(ints);
                    wr.a(ints);
                    wr.e();
                    float f = 1.000001F, c = 8.0F * f - 8.0F;
                    GL11.glPushMatrix();
                    GL11.glTranslatef((float) (s[0] * 16 - fx) + c, (float) (s[1] * 16 - fy) + c, (float) (s[2] * 16 - fz) + c);
                    GL11.glScalef(f, f, f);
                    up.a(wr);
                    GL11.glPopMatrix();
                    vdraws++;
                }
                lightmap(false);
                layerState(l, false);
            }
            BufferedImage van = grab("render-vanilla-test.png");
            int[] df = diff(ours, van);
            double share = df[0] * 100.0 / (W * H);
            boolean imgOk = df[0] <= W * H / 1000 && df[1] > W * H / 3;
            p("картинка: свой конвейер game/render-r2-test.png (вызовов отрисовки " + draws + "), игра game/render-vanilla-test.png ("
                    + vdraws + "): отличается пикселей " + df[0] + " (" + String.format(java.util.Locale.ROOT, "%.3f", share)
                    + "%), не небо " + df[1] + (imgOk ? " — совпадает" : " ОШИБКА"));
            if (!imgOk) fail++;

            // 5. сдвиг окна на 1 секцию вверх: данные чанков и камера −16, секции переезжают с геометрией
            int builtBefore = r.mgr.statBuilds + r.mgr.statSync;
            for (amy c : prov.chunks.values()) {
                amz[] stor = c.h();
                amz[] old = stor.clone();
                for (int i = 0; i < stor.length; i++) {
                    amz s = i + 1 < old.length ? old[i + 1] : null;
                    if (s != null) set(amz.class, s, "a", i << 4);
                    stor[i] = s;
                }
            }
            feetY -= 16;
            r.mgr.shift(1);
            int kept = 0, lost = 0;
            for (int[] s : vanillaSecs) {
                RenderSection sec = r.mgr.get(s[0], s[1] - 1, s[2]);
                if (sec != null && sec.hasGeometry() && !sec.isDirty()) kept++;
                else if (Math.abs(s[0]) <= 3 && Math.abs(s[2] + 1) <= 3) lost++;
            }
            beginFrame(atlas);
            fr = frustum();
            settle(r, fr);
            int rebuilt = r.mgr.statBuilds + r.mgr.statSync - builtBefore, rebuiltGeo = 0;
            drawOurs(r, atlas);
            BufferedImage shifted = grab("render-r2-shift-test.png");
            int[] ds = diff(ours, shifted);
            boolean shiftOk = lost == 0 && ds[0] <= W * H / 1000;
            p("сдвиг окна на 1 секцию: секций с геометрией сохранено " + kept + ", потеряно " + lost + ", собрано заново " + rebuilt
                    + " (новые пустые с краёв кольца), картинка отличается на " + ds[0] + " пикс. (game/render-r2-shift-test.png)"
                    + (shiftOk ? " — без пересборки" : " ОШИБКА"));
            if (!shiftOk) fail++;

            // 6. камера сверху (смотрит вниз): нижние группы (−Y) не рисуются, верхние — все; картинка та же
            feetX = 9.5;
            feetY = 70.0;
            feetZ = 9.5;
            float py = pitch, yy = yaw;
            pitch = 90F;
            yaw = 0F;
            beginFrame(atlas);
            fr = frustum();
            settle(r, fr);
            long[] c0 = r.mgr.statCulledQuads.clone();
            int topDraws = drawOurs(r, atlas);
            BufferedImage top = grab("render-r2-top-test.png");
            long down = r.mgr.statCulledQuads[mc189.render.FaceGroups.DOWN] - c0[mc189.render.FaceGroups.DOWN];
            long upQ = r.mgr.statCulledQuads[mc189.render.FaceGroups.UP] - c0[mc189.render.FaceGroups.UP];
            long side = 0;
            for (int i = 2; i < 6; i++) side += r.mgr.statCulledQuads[i] - c0[i];
            drawOurs(r, atlas, false);
            BufferedImage topAll = grab("render-r2-top-nocull-test.png");
            int[] dt = diff(topAll, top);
            boolean topOk = down > 0 && upQ == 0 && dt[0] == 0 && dt[1] > W * H / 3;
            p("камера сверху: пропущено квадов −Y " + down + ", +Y " + upQ + ", боковых " + side + ", вызовов " + topDraws
                    + ", картинка с отбрасыванием ↔ без: " + dt[0] + " пикс. (game/render-r2-top-test.png)" + (topOk ? " — верно" : " ОШИБКА"));
            if (!topOk) fail++;
            pitch = py;
            yaw = yy;
            r.release();
            r = null;

            // 7. астероиды (как в космосе): большие глыбы на 60/150/230 блоков, отрицательные и огромные координаты,
            //    вид от первого/третьего лица и пилота (крен), много пересборок (рост/уплотнение арен), пересортировка
            fail += rocks(atlas);
            // -Dmc189.bb.itemcache=1: предметы-модели Blockbench списком отображения — та же картинка, что без него
            if (mc189.loader.BBModels.ITEMCACHE) fail += itemCache(atlas);
            // замер скорости (только с -Dmc189.bench=1): свой конвейер против игры на больших сценах
            if (Mc189RenderBench.requested()) fail += Mc189RenderBench.run(pb, atlas, res);
            p("готово за " + (System.currentTimeMillis() - t0) + " мс");
        } catch (Throwable t) {
            fail++;
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            p("ОШИБКА: " + c);
            c.printStackTrace(System.out);
        } finally {
            try {
                if (r != null) r.release();
                if (pb != null) pb.destroy();
            } catch (Throwable ignored) {
            }
        }
        return fail;
    }

    // ---------------------------------------------------------------- астероиды

    /** секции с блоками астероидов */
    /** -Dmc189.bb.itemcache=1: кадр с предметами-моделями (сетка 6×3), как в инвентаре: свет GUI, поворот 30°/225°. */
    static ByteBuffer itemFrame(Object ri, java.lang.reflect.Method rm, List<Object> models, int atlas) throws Exception {
        GL11.glViewport(0, 0, W, H);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        GL11.glOrtho(0, W, H, 0, 1000, 3000);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        GL11.glTranslatef(0, 0, -2000);
        GL11.glClearColor(0.55F, 0.7F, 1.0F, 1.0F);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1F);
        GL13.glActiveTexture(bqs.q);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, atlas);
        GL11.glColor4f(1, 1, 1, 1);
        // свет как RenderHelper.enableGUIStandardItemLighting: нормали из списка тоже проверяются
        GL11.glEnable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_LIGHT0);
        GL11.glEnable(GL11.GL_COLOR_MATERIAL);
        GL11.glColorMaterial(GL11.GL_FRONT_AND_BACK, GL11.GL_AMBIENT_AND_DIFFUSE);
        java.nio.FloatBuffer fb = BufferUtils.createFloatBuffer(4);
        fb.put(new float[] {0.2F, 1.0F, -0.7F, 0}).flip();
        GL11.glLight(GL11.GL_LIGHT0, GL11.GL_POSITION, fb);
        fb.clear();
        fb.put(new float[] {0.6F, 0.6F, 0.6F, 1}).flip();
        GL11.glLight(GL11.GL_LIGHT0, GL11.GL_DIFFUSE, fb);
        fb.clear();
        fb.put(new float[] {0.4F, 0.4F, 0.4F, 1}).flip();
        GL11.glLightModel(GL11.GL_LIGHT_MODEL_AMBIENT, fb);
        for (int i = 0; i < models.size(); i++) {
            GL11.glPushMatrix();
            GL11.glTranslatef(60 + (i % 6) * 100, 70 + (i / 6) * 120, 0);
            GL11.glScalef(96, -96, 96);
            GL11.glRotatef(30, 1, 0, 0);
            GL11.glRotatef(225, 0, 1, 0);
            GL11.glScalef(0.625F, 0.625F, 0.625F);
            GL11.glTranslatef(-0.5F, -0.5F, -0.5F);
            rm.invoke(ri, models.get(i), -1, null);
            GL11.glPopMatrix();
        }
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_LIGHT0);
        GL11.glDisable(GL11.GL_COLOR_MATERIAL);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glFinish();
        ByteBuffer px = BufferUtils.createByteBuffer(W * H * 4);
        GL11.glReadPixels(0, 0, W, H, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
        return px;
    }

    /** Пикселей, отличающихся хоть одним байтом RGB. */
    static int bytesDiff(ByteBuffer a, ByteBuffer b) {
        int bad = 0;
        for (int i = 0; i < W * H * 4; i += 4)
            if (a.get(i) != b.get(i) || a.get(i + 1) != b.get(i + 1) || a.get(i + 2) != b.get(i + 2)) bad++;
        return bad;
    }

    /**
     * -Dmc189.bb.itemcache=1: RenderItem.renderModel (вшитый Mc189ItemCache) для всех предметов-моделей — мимо кэша,
     * с записью списка и списком; картинки байт в байт. И время на предмет: Tessellator против glCallList.
     */
    static int itemCache(int atlas) throws Exception {
        List<Object> models = mc189.loader.BBModels.itemModels;
        Object ri = alloc(bjh.class);
        java.lang.reflect.Method rm = bjh.class.getDeclaredMethod("a", boq.class, int.class, zx.class);
        rm.setAccessible(true);
        Mc189ItemCache.bypass = true;
        ByteBuffer a = itemFrame(ri, rm, models, atlas);
        Mc189ItemCache.bypass = false;
        int h0 = Mc189ItemCache.hits, c0 = Mc189ItemCache.compiles, s0 = Mc189ItemCache.skips;
        ByteBuffer b = itemFrame(ri, rm, models, atlas);
        int compiled = Mc189ItemCache.compiles - c0;
        ByteBuffer c = itemFrame(ri, rm, models, atlas);
        int hits = Mc189ItemCache.hits - h0, skips = Mc189ItemCache.skips - s0;
        grab("render-itemcache-test.png");
        int filled = 0;
        for (int i = 0; i < W * H * 4; i += 4)
            if (a.get(i) != a.get(0) || a.get(i + 1) != a.get(1) || a.get(i + 2) != a.get(2)) filled++;
        int dB = bytesDiff(a, b), dC = bytesDiff(a, c);
        // время: каждый предмет 300 раз (в одной точке), Tessellator против списка
        int n = 300;
        long[] t = new long[2];
        for (int round = 0; round < 3; round++)
            for (int mode = 0; mode < 2; mode++) {
                Mc189ItemCache.bypass = mode == 0;
                GL11.glFinish();
                long t1 = System.nanoTime();
                for (Object m : models)
                    for (int k = 0; k < n; k++) rm.invoke(ri, m, -1, null);
                GL11.glFinish();
                if (round > 0) t[mode] += System.nanoTime() - t1; // первый круг — разогрев
            }
        Mc189ItemCache.bypass = false;
        double per = 2.0 * models.size() * n;
        boolean ok = mc189.loader.HookTransformer.injectedItemCache && models.size() > 0 && dB == 0 && dC == 0 && filled > W * H / 20
                && (skips > 0 || (compiled == models.size() && hits == models.size()));
        p("-Dmc189.bb.itemcache=1, предметы-модели списком: моделей " + models.size() + ", записано списков " + compiled + ", вызовов списком "
                + hits + ", мимо (OptiFine) " + skips + ", картинка без кэша ↔ запись ↔ список: " + dB + "/" + dC + " пикс. из " + filled
                + " (game/render-itemcache-test.png); на предмет " + String.format(java.util.Locale.ROOT, "%.1f мкс → %.1f мкс", t[0] / per / 1000.0, t[1] / per / 1000.0)
                + (ok ? " — совпадает" : " ОШИБКА"));
        return ok ? 0 : 1;
    }

    static final java.util.LinkedHashSet<Long> rockSecs = new java.util.LinkedHashSet<Long>();

    static long sk(int x, int y, int z) {
        return ((long) (x & 0xFFFFFF) << 40) | ((long) (y & 0xFFFF) << 24) | (z & 0xFFFFFF);
    }

    /** Неровная глыба: шар + бугры − воронки; камень, булыжник, руда; сверху — пятна цветного стекла (прозрачный слой). */
    static void rock(int cx, int cy, int cz, int rad, long seed) {
        java.util.Random rnd = new java.util.Random(seed);
        double[][] bumps = new double[8][4];
        for (int i = 0; i < bumps.length; i++) {
            double a = rnd.nextDouble() * Math.PI * 2, b = Math.acos(2 * rnd.nextDouble() - 1);
            double d = rad * (0.55 + 0.3 * rnd.nextDouble());
            bumps[i] = new double[] {Math.sin(b) * Math.cos(a) * d, Math.cos(b) * d, Math.sin(b) * Math.sin(a) * d,
                    rad * (0.35 + 0.25 * rnd.nextDouble()) * (i < 6 ? 1 : -1)};
        }
        alz stone = st("stone"), cob = st("cobblestone"), ore = st("coal_ore"), sg = st("stained_glass");
        afh air = afh.b("air");
        int e = (int) (rad * 1.6);
        for (int dx = -e; dx <= e; dx++)
            for (int dy = -e; dy <= e; dy++)
                for (int dz = -e; dz <= e; dz++) {
                    boolean in = dx * dx + dy * dy + dz * dz <= rad * rad;
                    for (double[] b : bumps) {
                        double qx = dx - b[0], qy = dy - b[1], qz = dz - b[2], r2 = b[3] * b[3];
                        if (qx * qx + qy * qy + qz * qz <= r2) in = b[3] > 0;
                    }
                    if (!in) continue;
                    int x = cx + dx, y = cy + dy, z = cz + dz;
                    if (y < 1 || y > 250) continue;
                    long h = (x * 73856093L) ^ (y * 19349663L) ^ (z * 83492791L);
                    int k = (int) ((h >>> 3) & 15);
                    put(x, y, z, k < 9 ? stone : k < 14 ? cob : ore);
                    rockSecs.add(sk(x >> 4, y >> 4, z >> 4));
                }
        // стекло сверху
        for (int dx = -rad / 3; dx <= rad / 3; dx += 2)
            for (int dz = -rad / 3; dz <= rad / 3; dz += 3) {
                int x = cx + dx, z = cz + dz, top = -1;
                for (int y = Math.min(250, cy + e); y > cy; y--) {
                    if (world.p(new cj(x, y, z)).c() != air) { top = y; break; }
                }
                if (top > 0 && top < 250) {
                    put(x, top + 1, z, sg);
                    rockSecs.add(sk(x >> 4, (top + 1) >> 4, z >> 4));
                }
            }
    }

    static int rx(long k) { return (int) (k << 0 >> 40); }
    static int ry(long k) { return (int) ((k >>> 24) & 0xFFFF); }
    static int rz(long k) { return (int) (k << 40 >> 40); }

    /** Направить взгляд (yaw/pitch игры) из глаза на точку. */
    static void aim(double ex, double ey, double ez, double tx, double ty, double tz) {
        double dx = tx - ex, dy = ty - ey, dz = tz - ez;
        yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
    }

    /** Картинка игры (WorldVertexBufferUploader, порядок и сдвиг как у RenderGlobal) по секциям астероидов в пирамиде. */
    static BufferedImage vanillaRocks(bic fr, int atlas, String file, int[] info) throws Exception {
        beginFrame(atlas);
        final double fx = feetX, fy = feetY, fz = feetZ;
        float ex = (float) feetX, ey = (float) (feetY + EYE), ez = (float) feetZ;
        List<int[]> order = new ArrayList<int[]>();
        Map<Long, byte[][]> mesh = new HashMap<Long, byte[][]>();
        for (long k : rockSecs) {
            int sx = rx(k), sy = ry(k), sz = rz(k);
            if (!fr.b(sx * 16 - 1, sy * 16 - 1, sz * 16 - 1, sx * 16 + 17, sy * 16 + 17, sz * 16 + 17)) continue;
            byte[][] a = vanilla(sx << 4, sy << 4, sz << 4, ex, ey, ez);
            if (layers(a).equals("пусто")) continue;
            mesh.put(k, a);
            order.add(new int[] {sx, sy, sz});
        }
        java.util.Collections.sort(order, new java.util.Comparator<int[]>() {
            public int compare(int[] a, int[] b) {
                return Double.compare(d2(a), d2(b));
            }

            double d2(int[] s) {
                double dx = s[0] * 16 + 8 - fx, dy = s[1] * 16 + 8 - fy, dz = s[2] * 16 + 8 - fz;
                return dx * dx + dy * dy + dz * dz;
            }
        });
        bfe up = new bfe();
        for (int l = 0; l < 4; l++) {
            layerState(l, true);
            lightmap(true);
            for (int k = 0; k < order.size(); k++) {
                int[] s = order.get(l == 3 ? order.size() - 1 - k : k);
                byte[] d = mesh.get(sk(s[0], s[1], s[2]))[l];
                if (d == null) continue;
                bfd wr = new bfd(d.length / 4 + 64);
                wr.a(7, bms.a);
                java.nio.IntBuffer ib = ByteBuffer.wrap(d).order(java.nio.ByteOrder.nativeOrder()).asIntBuffer();
                int[] ints = new int[ib.remaining()];
                ib.get(ints);
                wr.a(ints);
                wr.e();
                float f = 1.000001F, c = 8.0F * f - 8.0F;
                GL11.glPushMatrix();
                GL11.glTranslatef((float) (s[0] * 16 - fx) + c, (float) (s[1] * 16 - fy) + c, (float) (s[2] * 16 - fz) + c);
                GL11.glScalef(f, f, f);
                up.a(wr);
                GL11.glPopMatrix();
            }
            lightmap(false);
            layerState(l, false);
        }
        info[0] = order.size();
        return grab(file);
    }

    /** Одна точка обзора: свой конвейер (с отбрасыванием и без) против игры. */
    static int rockView(TestRender r, int atlas, String name, String tag, int mode) throws Exception {
        camMode = mode;
        beginFrame(atlas);
        bic fr = frustum();
        settle(r, fr, 3000);
        int missing = 0;
        StringBuilder miss = new StringBuilder();
        for (long k : rockSecs) {
            int sx = rx(k), sy = ry(k), sz = rz(k);
            if (!fr.b(sx * 16 - 1, sy * 16 - 1, sz * 16 - 1, sx * 16 + 17, sy * 16 + 17, sz * 16 + 17)) continue;
            double dx = sx * 16 + 8 - feetX, dz = sz * 16 + 8 - feetZ;
            if (Math.abs(dx) > (r.mgr.rd - 1) * 16 || Math.abs(dz) > (r.mgr.rd - 1) * 16) continue;
            RenderSection s = r.mgr.get(sx, sy, sz);
            if (s == null || !r.mgr.visible.contains(s) || !s.built) {
                if (missing++ < 4) miss.append(" ").append(sx).append(",").append(sy).append(",").append(sz);
            }
        }
        drawOurs(r, atlas);
        BufferedImage ours = grab("render-r2-rock-" + tag + ".png");
        drawOurs(r, atlas, false);
        BufferedImage noCull = grab("render-r2-rock-" + tag + "-nocull.png");
        int[] info = new int[1];
        BufferedImage van = vanillaRocks(fr, atlas, "render-r2-rock-" + tag + "-vanilla.png", info);
        int[] d1 = diff(van, ours), d2 = diff(van, noCull);
        int tol = Math.max(20, d1[1] / 200);
        boolean ok = d1[1] > 1500 && d1[0] <= tol && d2[0] <= tol;
        p("астероид " + name + ": камера " + String.format(java.util.Locale.ROOT, "%.1f %.1f %.1f yaw %.1f pitch %.1f", feetX, feetY, feetZ, yaw, pitch)
                + (mode == 0 ? "" : mode == 1 ? " (3-е лицо, крен " + roll + ")" : " (пилот, крен " + roll + ")")
                + ", секций игры " + info[0] + ", пикс. астероида " + d1[1] + ", отличие от игры: с отбрасыванием " + d1[0] + ", без " + d2[0]
                + (missing > 0 ? ", вне обхода (закрыты) секций " + missing : "") + " (game/render-r2-rock-" + tag + ".png)" + (ok ? " — совпадает" : " ОШИБКА"));
        camMode = 0;
        return ok ? 0 : 1;
    }

    static int rocks(int atlas) throws Exception {
        int fail = 0;
        double farOld = far;
        far = 640;
        // начало у отрицательных координат (на границе регионов), второе — у x=+150000
        double[][] origins = {{-3072.5, 131.0, -2047.5}, {150000.5, 131.0, 4096.5}};
        double[][] targets = new double[3][];
        int[] dist = {60, 150, 230};
        float[] dirDeg = {30, 150, 260};
        for (double[] o : origins)
            for (int i = 0; i < 3; i++) {
                double a = Math.toRadians(dirDeg[i]);
                int tx = (int) Math.floor(o[0] + Math.cos(a) * dist[i]), tz = (int) Math.floor(o[2] + Math.sin(a) * dist[i]);
                int ty = 118 + 12 * i;
                rock(tx, ty, tz, 34 - 2 * i, 189 + i);
                if (o == origins[0]) targets[i] = new double[] {tx, ty, tz};
            }
        recount();
        p("астероиды: секций с блоками " + rockSecs.size());
        TestRender r = new TestRender(fakeRg);
        try {
            r.reload(world, 17);
            int[] modes = {0, 1, 2};
            for (int oi = 0; oi < origins.length; oi++) {
                double[] o = origins[oi];
                for (int i = 0; i < 3; i++) {
                    double a = Math.toRadians(dirDeg[i]);
                    double tx = Math.floor(o[0] + Math.cos(a) * dist[i]) + 0.5, ty = 118 + 12 * i, tz = Math.floor(o[2] + Math.sin(a) * dist[i]) + 0.5;
                    for (int mode : modes) {
                        feetX = o[0];
                        feetY = o[1];
                        feetZ = o[2];
                        roll = mode == 0 ? 0 : 25F + 10 * i;
                        pdx = -6.3;
                        pdy = 3.7;
                        pdz = 8.9;
                        double ex = feetX + (mode == 2 ? pdx : 0), ey = feetY + (mode == 2 ? pdy : EYE), ez = feetZ + (mode == 2 ? pdz : 0);
                        aim(ex, ey, ez, tx, ty, tz);
                        fail += rockView(r, atlas, dist[i] + " бл." + (oi == 0 ? " (x<0)" : " (x=+150000)"), oi + "-" + dist[i] + "-" + mode, mode);
                    }
                }
            }
            // много пересборок: арены растут и уплотняются, куски переезжают
            double[] o = origins[0];
            feetX = o[0];
            feetY = o[1];
            feetZ = o[2];
            aim(feetX, feetY + EYE, feetZ, targets[1][0] + 0.5, targets[1][1], targets[1][2] + 0.5);
            long upl = r.mgr.statUploads;
            for (int k = 0; k < 6; k++) {
                if ((k & 1) == 0) r.mgr.markAllDirty();
                else r.mgr.markBlocks((int) targets[1][0] - 20, 90, (int) targets[1][2] - 20, (int) targets[1][0] + 20, 170, (int) targets[1][2] + 20);
                beginFrame(atlas);
                settle(r, frustum(), 3000);
                r.mgr.updateChunks(Long.MAX_VALUE);
            }
            p("астероиды: после пересборок загружено кусков " + (r.mgr.statUploads - upl) + ", регионов " + r.mgr.regionCount());
            fail += rockView(r, atlas, "150 бл. после пересборок", "rebuild", 0);
            // пересортировка прозрачного: сдвиг камеры на 3 блока
            feetX += 3;
            feetZ -= 2;
            aim(feetX, feetY + EYE, feetZ, targets[0][0] + 0.5, targets[0][1], targets[0][2] + 0.5);
            beginFrame(atlas);
            settle(r, frustum(), 3000);
            drawOurs(r, atlas); // начинает пересортировку
            for (int i = 0; i < 400 && !r.mgr.idle(); i++) {
                Thread.sleep(3);
                r.mgr.updateChunks(Long.MAX_VALUE);
            }
            int sorts = r.mgr.statSorts;
            fail += rockView(r, atlas, "60 бл. после пересортировки (сортировок " + sorts + ")", "resort", 0);
            // отсечение пустого высокого мира (TallView: обход только между блоками столбца и камерой ±1), как в космосе
            fail += rocksTallCull(r, atlas, origins[0], targets);
        } finally {
            r.release();
            far = farOld;
            camMode = 0;
        }
        return fail;
    }

    static int rocksTallCull(TestRender r, int atlas, double[] o, double[][] targets) throws Exception {
        Class<?> tv = Class.forName("mc189.loader.TallView");
        Field fc = tv.getDeclaredField("cull");
        fc.setAccessible(true);
        java.lang.reflect.Method setRange = tv.getDeclaredMethod("setRange", int.class, int.class, int.class, int.class);
        setRange.setAccessible(true);
        java.lang.reflect.Method clear = tv.getDeclaredMethod("clearRanges");
        clear.setAccessible(true);
        Map<Long, int[]> cols = new HashMap<Long, int[]>();
        for (long k : rockSecs) {
            long ck = Prov.key(rx(k), rz(k));
            int[] c = cols.get(ck);
            if (c == null) cols.put(ck, c = new int[] {rx(k), rz(k), ry(k), ry(k)});
            c[2] = Math.min(c[2], ry(k));
            c[3] = Math.max(c[3], ry(k));
        }
        int fail = 0;
        try {
            for (int[] c : cols.values()) setRange.invoke(null, c[0], c[1], c[2], c[3]);
            fc.setBoolean(null, true);
            r.mgr.markGraphDirty();
            double[] heights = {131.0, 60.0, 205.0};
            int[] ti = {0, 1};
            for (double hy : heights)
                for (int t : ti) {
                    feetX = o[0];
                    feetY = hy;
                    feetZ = o[2];
                    aim(feetX, feetY + EYE, feetZ, targets[t][0] + 0.5, targets[t][1], targets[t][2] + 0.5);
                    fail += rockView(r, atlas, "с отсечением пустого (TallView), высота камеры " + hy + ", до глыбы ~" + (t == 0 ? 60 : 150), "tall-" + (int) hy + "-" + t, 0);
                }
        } finally {
            fc.setBoolean(null, false);
            clear.invoke(null);
        }
        return fail;
    }

    private Mc189RenderVerify() {}
}
