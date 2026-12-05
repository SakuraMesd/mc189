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
 * Проверка своего рендерера R1 без окна игры (вызывает Verify.bakeModels, без OptiFine):
 *  1. модели и текстуры игры (ModelManager), BlockRendererDispatcher — как в игре;
 *  2. ненастоящий мир (WorldClient без конструктора + свой поставщик чанков) с небольшой сценой: земля, вода, стекло,
 *     цветное стекло, лёд, дерево с листвой, цветы, факел, модель Blockbench;
 *  3. сборка секции: RenderChunk.rebuildChunk игры против Mc189Mesher (одиночные блоки и вся сцена, байт в байт,
 *     сцена — из VBO своего конвейера после загрузки);
 *  4. картинка: свой конвейер (менеджер секций, потоки сборки, обход видимости, VBO) → game/render-r1-test.png,
 *     те же сетки игры через WorldVertexBufferUploader → game/render-vanilla-test.png, попиксельное сравнение;
 *  5. сдвиг окна высокого мира (данные чанков и камера −16 блоков, менеджер shift) без пересборки — та же картинка.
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
        System.out.println("VERIFY: рендерер R1: " + s);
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
        for (int x = -10; x <= 25; x++) for (int y = 64; y <= 70; y++) put(x, y, 22, stone);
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
        bff c = Mc189Mesher.snapshot(world, ox, oy, oz);
        byte[][] out = new byte[4][];
        if (c == null) return out;
        mc189.render.BuildResult r = Mc189Mesher.build(c, ox, oy, oz, new Mc189Mesher.Ctx(), cx, cy, cz);
        for (int l = 0; l < 4; l++) {
            if (r.vertices[l] == 0) continue;
            ByteBuffer b = r.data[l];
            byte[] d = new byte[b.limit()];
            b.get(d);
            out[l] = d;
        }
        return out;
    }

    static String cmp(byte[][] a, byte[][] b) {
        StringBuilder sb = new StringBuilder();
        for (int l = 0; l < 4; l++) {
            if (a[l] == null && b[l] == null) continue;
            if (a[l] == null || b[l] == null || !java.util.Arrays.equals(a[l], b[l])) {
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

    static void camera() {
        GL11.glViewport(0, 0, W, H);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        double near = 0.05, far = 256, top = near * Math.tan(Math.toRadians(70) / 2), right = top * W / H;
        GL11.glFrustum(-right, right, -top, top, near, far);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        GL11.glRotatef(pitch, 1, 0, 0);
        GL11.glRotatef(yaw + 180.0F, 0, 1, 0);
        GL11.glTranslatef(0, -EYE, 0);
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
        r.camera = fr;
        int it = 0;
        for (; it < 400; it++) {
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
        beginFrame(tex);
        int draws = mc189.loader.Perf.draws, n = 0;
        for (int l = 0; l < 4; l++) {
            layerState(l, true);
            n += r.mgr.render(l, feetX, feetY, feetZ, feetX, feetY + EYE, feetZ);
            layerState(l, false);
        }
        return mc189.loader.Perf.draws - draws;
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
                byte[][] a = vanilla(ox, oy, oz, cx, cy, cz), b = ours(ox, oy, oz, cx, cy, cz);
                String d = cmp(a, b);
                if (!d.isEmpty() || layers(a).equals("пусто")) singleBad++;
                single.append(" ").append(names[i].equals("bb") ? bbName : names[i]).append("[").append(layers(a)).append(d.isEmpty() ? " =" : d).append("]");
            }
            p("сборка одиночных блоков (игра RenderChunk.rebuildChunk ↔ Mc189Mesher):" + single + (singleBad == 0 ? " — совпадает" : " ОШИБКА"));
            if (singleBad > 0) fail++;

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
                        byte[][] a = vanilla(sx << 4, sy << 4, sz << 4, ex, ey, ez);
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
                        for (int l = 0; l < 4; l++) {
                            if (s.count[l] == 0) continue;
                            ByteBuffer bb = BufferUtils.createByteBuffer(s.count[l] * 28);
                            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, s.vbo(l));
                            GL15.glGetBufferSubData(GL15.GL_ARRAY_BUFFER, 0, bb);
                            b[l] = new byte[bb.remaining()];
                            bb.get(b[l]);
                        }
                        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                        String d = cmp(a, b);
                        if (d.isEmpty()) secOk++;
                        else {
                            secBad++;
                            bad.append(" ").append(sx).append(",").append(sy).append(",").append(sz).append(d);
                        }
                    }
            p("сетки сцены в VBO против игры: секций " + secAll + "/" + inFrustumGeo + " в пирамиде, совпало " + secOk
                    + (secBad + missing == 0 ? "" : " ОШИБКИ:" + bad));
            if (secBad + missing > 0 || secAll == 0) fail++;

            // 3. картинка своим конвейером
            int draws = drawOurs(r, atlas);
            BufferedImage ours = grab("render-r1-test.png");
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
            boolean imgOk = df[0] <= W * H / 500 && df[1] > W * H / 3;
            p("картинка: свой конвейер game/render-r1-test.png (вызовов отрисовки " + draws + "), игра game/render-vanilla-test.png ("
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
            BufferedImage shifted = grab("render-r1-shift-test.png");
            int[] ds = diff(ours, shifted);
            boolean shiftOk = lost == 0 && ds[0] <= W * H / 500;
            p("сдвиг окна на 1 секцию: секций с геометрией сохранено " + kept + ", потеряно " + lost + ", собрано заново " + rebuilt
                    + " (новые пустые с краёв кольца), картинка отличается на " + ds[0] + " пикс. (game/render-r1-shift-test.png)"
                    + (shiftOk ? " — без пересборки" : " ОШИБКА"));
            if (!shiftOk) fail++;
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

    private Mc189RenderVerify() {}
}
