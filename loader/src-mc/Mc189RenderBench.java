import mc189.render.RenderSection;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Замер скорости своего рендерера (R2) против отрисовки игры без окна — часть проверки
 * {@code --verify --no-optifine}, только при {@code -Dmc189.bench=1} (передать в игру: переменная MC189_JVM_EXTRA, README).
 *
 * Сцены (в ненастоящем мире Mc189RenderVerify, вдали от сцен проверки):
 *  - terrain: холмы (шум), пещеры-«спагетти», вода (уровень 62), деревья с листвой (fancy), трава и цветы;
 *  - space: поле астероидов (глыбы Mc189RenderVerify.rock), с отсечением пустого высокого мира (TallView), как в космосе;
 *  - flat / models / models-close / models-dense: ровная трава (точка отсчёта), на ней — модели Blockbench: models —
 *    случай юзера (30 телевизоров + 30 ограждений; close — тот же, камера вплотную к телевизорам), models-dense — ~1500 разных моделей (сетка через клетку + 20×20 вплотную).
 *    Камера стоит у моделей (медленно движется вперёд, качание ±60°); перед прогонами — время сборки секций с моделями.
 * Дальности 16/32/64 (кольцо по горизонтали 2·RD+1, по вертикали — TallView.countY, как в игре).
 * Камера: после полной загрузки — разогрев (поворот на месте), затем замер: полёт вперёд 0.5 бл./кадр с качанием
 * по рысканию ±60° (секции входят и выходят, кольцо сдвигается).
 *
 * Конвейеры:
 *  - r2: свой (RenderSectionManager: setupTerrain → updateChunks → render по слоям), как Mc189Render в игре;
 *  - vanilla-dl / vanilla-vbo: настоящий RenderGlobal игры (bfr, без OptiFine, со вставками высокого мира TallTransformer)
 *    со своим ChunkRenderDispatcher (2 потока игры), списками отображения (useVbo:false, по умолчанию у игры и у юзера)
 *    или VBO: setupTerrain → updateChunks → renderBlockLayer ×4 — как EntityRenderer.renderWorldPass.
 * Срок загрузки за кадр у обоих — 1 мс от начала кадра (как у игры при ~260 FPS: 1/FPS/4).
 *
 * На кадр: CPU мс — видимость/подготовка (setupTerrain, вкл. сборку ближних), загрузка готовых (updateChunks),
 * отправка отрисовки (4 слоя); «с GPU» — весь кадр до конца glFinish; вызовы отрисовки; выделено памяти потоком
 * отрисовки (ThreadMXBean); примитивов за кадр (запрос GL_PRIMITIVES_GENERATED, если есть GL 3.0; mc189.bench.prims=0 — выкл.). Печать — медиана и p99 строками «VERIFY: рендерер R2 bench: …».
 *
 * Свойства: mc189.bench.rd (16,32,64), mc189.bench.scenes (terrain,space; ещё flat,models,models-close,models-dense,models-place), mc189.bench.pipes (r2,vanilla-dl,vanilla-vbo —
 * порядок задаёт порядок прогона), mc189.bench.frames (600), mc189.bench.warm (150), mc189.bench.size (1920x1080),
 * mc189.bench.terrain (полуразмер суши в чанках, 40).
 */
final class Mc189RenderBench {
    static void p(String s) {
        System.out.println("VERIFY: рендерер R2 bench: " + s);
    }

    static boolean requested() {
        String v = System.getProperty("mc189.bench");
        return v != null && (v.equals("1") || v.equalsIgnoreCase("true") || v.equalsIgnoreCase("yes"));
    }

    static final long BUDGET_NS = 1_000_000L;
    static final double SPEED = 0.5;

    /** камера для RenderGlobal игры: сущность без мира-тика, глаз на 1.62 */
    static final class Cam extends pk {
        Cam(adm w) {
            super(w);
        }

        protected void h() {}

        protected void a(dn t) {}

        protected void b(dn t) {}

        public float aS() {
            return Mc189RenderVerify.EYE;
        }
    }

    // ---------------------------------------------------------------- память потока

    static java.lang.reflect.Method allocM;
    static Object tmx;

    static long alloc() {
        try {
            if (allocM == null) {
                tmx = java.lang.management.ManagementFactory.getThreadMXBean();
                Class<?> c = Class.forName("com.sun.management.ThreadMXBean");
                allocM = c.getMethod("getThreadAllocatedBytes", long.class);
            }
            return (Long) allocM.invoke(tmx, Thread.currentThread().getId());
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------------------------------------------------------------- статистика

    static final class Stats {
        final int n;
        final double[] setup, upload, draw, cpu, gpu, finish;
        final int[] draws, vis;
        final long[] bytes, prims;
        int i;
        long loadMs;
        int pendingEnd, visStart;
        /** доля пикселей последнего кадра не цвета неба, % (обе отрисовки видят одну сцену) */
        double filled;

        Stats(int n) {
            this.n = n;
            setup = new double[n];
            upload = new double[n];
            draw = new double[n];
            cpu = new double[n];
            gpu = new double[n];
            finish = new double[n];
            draws = new int[n];
            vis = new int[n];
            bytes = new long[n];
            prims = new long[n];
        }

        void add(long t0, long t1, long t2, long t3, long t4, int d, int v, long b) {
            if (i >= n) return;
            setup[i] = (t1 - t0) / 1e6;
            upload[i] = (t2 - t1) / 1e6;
            draw[i] = (t3 - t2) / 1e6;
            cpu[i] = (t3 - t0) / 1e6;
            gpu[i] = (t4 - t0) / 1e6;
            finish[i] = (t4 - t3) / 1e6;
            draws[i] = d;
            vis[i] = v;
            bytes[i] = b;
            prims[i] = lastPrims;
            i++;
        }

        static double q(double[] a, int n, double q) {
            double[] c = Arrays.copyOf(a, n);
            Arrays.sort(c);
            int k = Math.min(n - 1, Math.max(0, (int) Math.ceil(q * n) - 1));
            return c[k];
        }

        String mp(double[] a) {
            return String.format(Locale.ROOT, "%.3f/%.3f", q(a, i, 0.5), q(a, i, 0.99));
        }

        double med(int[] a) {
            double[] d = new double[i];
            for (int k = 0; k < i; k++) d[k] = a[k];
            return q(d, i, 0.5);
        }

        double medPrims() {
            double[] d = new double[i];
            for (int k = 0; k < i; k++) d[k] = prims[k];
            return q(d, i, 0.5);
        }

        double medBytes() {
            double[] d = new double[i];
            for (int k = 0; k < i; k++) d[k] = bytes[k];
            return q(d, i, 0.5);
        }

        double p99Bytes() {
            double[] d = new double[i];
            for (int k = 0; k < i; k++) d[k] = bytes[k];
            return q(d, i, 0.99);
        }

        String line() {
            return "CPU кадра мед/p99 " + mp(cpu) + " мс (видимость " + mp(setup) + ", загрузка " + mp(upload) + ", отрисовка " + mp(draw)
                    + "), с GPU (glFinish) " + mp(gpu) + " мс (ожидание GPU " + mp(finish) + "), вызовов "
                    + String.format(Locale.ROOT, "%.0f", med(draws)) + ", выделено " + String.format(Locale.ROOT, "%.1f/%.1f", medBytes() / 1024, p99Bytes() / 1024)
                    + " КБ/кадр, видно секций " + String.format(Locale.ROOT, "%.0f", med(vis)) + ", недостроено в конце " + pendingEnd
                    + ", полная загрузка " + loadMs + " мс, кадров " + i + String.format(Locale.ROOT, ", не небо %.1f%%", filled)
                    + (query != 0 ? String.format(Locale.ROOT, ", примитивов %.0f", medPrims()) : "");
        }
    }

    /** Доля пикселей кадра (только что нарисованного) не цвета очистки (небо 0.55/0.7/1.0). */
    static double filled() {
        int w = Mc189RenderVerify.vw, h = Mc189RenderVerify.vh;
        java.nio.ByteBuffer px = org.lwjgl.BufferUtils.createByteBuffer(w * h * 4);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
        int n = 0;
        int skyR = Math.round(0.55F * 255), skyG = Math.round(0.7F * 255), skyB = 255;
        for (int i = 0; i < w * h; i++) {
            int r = px.get(i * 4) & 0xFF, g = px.get(i * 4 + 1) & 0xFF, b = px.get(i * 4 + 2) & 0xFF;
            if (Math.abs(r - skyR) > 2 || Math.abs(g - skyG) > 2 || Math.abs(b - skyB) > 2) n++;
        }
        return n * 100.0 / (w * h);
    }

    // ---------------------------------------------------------------- примитивы за кадр

    static int query;
    static long lastPrims;

    static void initQuery() {
        if (query != 0 || "0".equals(System.getProperty("mc189.bench.prims"))) return;
        if (!org.lwjgl.opengl.GLContext.getCapabilities().OpenGL30) return;
        query = org.lwjgl.opengl.GL15.glGenQueries();
    }

    static void beginPrims() {
        if (query != 0) org.lwjgl.opengl.GL15.glBeginQuery(org.lwjgl.opengl.GL30.GL_PRIMITIVES_GENERATED, query);
    }

    static void endPrims() {
        if (query != 0) org.lwjgl.opengl.GL15.glEndQuery(org.lwjgl.opengl.GL30.GL_PRIMITIVES_GENERATED);
    }

    /** после glFinish: результат уже готов, ожидания нет */
    static void readPrims() {
        lastPrims = query != 0 ? org.lwjgl.opengl.GL15.glGetQueryObjecti(query, org.lwjgl.opengl.GL15.GL_QUERY_RESULT) & 0xFFFFFFFFL : 0;
    }

    // ---------------------------------------------------------------- сцены

    static final int T_X = 4096, T_Z = 4096, S_X = 20000, S_Z = 20000;

    static int hash(int x, int y, int z, int s) {
        int h = x * 374761393 + y * 1103515245 + z * 668265263 + s * 1442695041;
        h = (h ^ (h >>> 13)) * 1274126177;
        return h ^ (h >>> 16);
    }

    static double lat(int x, int y, int z, int s) {
        return (hash(x, y, z, s) & 0xFFFF) / 65535.0;
    }

    static double fade(double t) {
        return t * t * (3 - 2 * t);
    }

    /** шум значений 0..1 */
    static double noise(double x, double y, double z, int s) {
        int x0 = (int) Math.floor(x), y0 = (int) Math.floor(y), z0 = (int) Math.floor(z);
        double fx = fade(x - x0), fy = fade(y - y0), fz = fade(z - z0);
        double a = lat(x0, y0, z0, s) + (lat(x0 + 1, y0, z0, s) - lat(x0, y0, z0, s)) * fx;
        double b = lat(x0, y0 + 1, z0, s) + (lat(x0 + 1, y0 + 1, z0, s) - lat(x0, y0 + 1, z0, s)) * fx;
        double c = lat(x0, y0, z0 + 1, s) + (lat(x0 + 1, y0, z0 + 1, s) - lat(x0, y0, z0 + 1, s)) * fx;
        double d = lat(x0, y0 + 1, z0 + 1, s) + (lat(x0 + 1, y0 + 1, z0 + 1, s) - lat(x0, y0 + 1, z0 + 1, s)) * fx;
        double ab = a + (b - a) * fy, cd = c + (d - c) * fy;
        return ab + (cd - ab) * fz;
    }

    static int height(int x, int z) {
        double h = 0, amp = 1, f = 1.0 / 128, sum = 0;
        for (int o = 0; o < 4; o++) {
            h += (noise(x * f, 0, z * f, 11 + o) * 2 - 1) * amp;
            sum += amp;
            amp *= 0.5;
            f *= 2;
        }
        return (int) Math.round(66 + 30 * h / sum);
    }

    static boolean cave(int x, int y, int z) {
        double a = noise(x / 22.0, y / 14.0, z / 22.0, 101) * 2 - 1, b = noise(x / 22.0, y / 14.0, z / 22.0, 202) * 2 - 1;
        return a * a + b * b < 0.010;
    }

    static amz sec(amz[] arr, int y) {
        int sy = y >> 4;
        if (arr[sy] == null) {
            arr[sy] = new amz(sy << 4, true);
            Arrays.fill(arr[sy].i().a(), (byte) 0xFF);
        }
        return arr[sy];
    }

    static void set(amz[] arr, int lx, int y, int lz, alz st) {
        sec(arr, y).a(lx, y & 15, lz, st);
    }

    static alz get(amz[] arr, int lx, int y, int lz) {
        amz s = arr[y >> 4];
        return s == null ? null : s.a(lx, y & 15, lz);
    }

    static int terrainChunks, terrainHalf;

    /** Суша вокруг (T_X, T_Z): полуразмер half чанков по Z и half+pathChunks по X (путь камеры вдоль +X). */
    static void terrain(int half, int pathChunks) {
        alz bedrock = Mc189RenderVerify.st("bedrock"), stone = Mc189RenderVerify.st("stone"), dirt = Mc189RenderVerify.st("dirt");
        alz grass = Mc189RenderVerify.st("grass"), sand = Mc189RenderVerify.st("sand"), gravel = Mc189RenderVerify.st("gravel");
        alz water = Mc189RenderVerify.st("water"), coal = Mc189RenderVerify.st("coal_ore"), iron = Mc189RenderVerify.st("iron_ore");
        alz log = Mc189RenderVerify.st("log"), leaves = Mc189RenderVerify.st("leaves");
        alz tall = afh.b("tallgrass").a(1), flower = Mc189RenderVerify.st("red_flower"), flower2 = Mc189RenderVerify.st("yellow_flower");
        int c0x = T_X >> 4, c0z = T_Z >> 4;
        List<amy> made = new ArrayList<amy>();
        int[] hs = new int[16 * 16];
        for (int cx = c0x - half - pathChunks; cx <= c0x + half + pathChunks; cx++)
            for (int cz = c0z - half; cz <= c0z + half; cz++) {
                amy c = Mc189RenderVerify.prov.create(cx, cz);
                made.add(c);
                amz[] arr = c.h();
                for (int lx = 0; lx < 16; lx++)
                    for (int lz = 0; lz < 16; lz++) {
                        int x = (cx << 4) + lx, z = (cz << 4) + lz, h = height(x, z);
                        hs[lx * 16 + lz] = h;
                        int top = Math.max(h, 62);
                        boolean dry = h >= 64;
                        for (int y = 0; y <= top; y++) {
                            alz s;
                            if (y == 0) s = bedrock;
                            else if (y < h - 3) {
                                int k = hash(x, y, z, 7) & 127;
                                s = k == 0 ? iron : k < 3 ? coal : stone;
                            } else if (y < h) s = dry ? dirt : sand;
                            else if (y == h) s = dry ? grass : (h < 56 ? gravel : sand);
                            else s = water;
                            if (y >= 5 && (dry ? y <= h + 1 : y <= h - 4) && s != water && cave(x, y, z)) continue;
                            set(arr, lx, y, lz, s);
                        }
                    }
                // растения и деревья (внутри чанка — без соседей)
                for (int lx = 0; lx < 16; lx++)
                    for (int lz = 0; lz < 16; lz++) {
                        int x = (cx << 4) + lx, z = (cz << 4) + lz, h = hs[lx * 16 + lz];
                        if (h < 64 || get(arr, lx, h, lz) != grass) continue;
                        int k = hash(x, 0, z, 33) & 1023;
                        boolean tree = k < 10 && lx >= 2 && lx <= 13 && lz >= 2 && lz <= 13 && h + 8 < 255;
                        if (tree) {
                            int th = 4 + (k & 1);
                            for (int dy = -2; dy <= 1; dy++) {
                                int r = dy >= 0 ? 1 : 2;
                                for (int dx = -r; dx <= r; dx++)
                                    for (int dz = -r; dz <= r; dz++) {
                                        if (r == 2 && Math.abs(dx) == 2 && Math.abs(dz) == 2 && ((hash(x + dx, dy, z + dz, 5) & 1) == 0)) continue;
                                        set(arr, lx + dx, h + th + dy, lz + dz, leaves);
                                    }
                            }
                            for (int y = h + 1; y < h + th; y++) set(arr, lx, y, lz, log);
                            set(arr, lx, h + th, lz, leaves);
                        } else if (k < 180) {
                            if (get(arr, lx, h + 1, lz) == null || get(arr, lx, h + 1, lz).c() == afh.b("air"))
                                set(arr, lx, h + 1, lz, k < 14 ? flower : k < 18 ? flower2 : tall);
                        }
                    }
            }
        for (amy c : made) for (amz s : c.h()) if (s != null) s.e();
        terrainChunks = made.size();
        terrainHalf = half;
    }

    static final java.util.LinkedHashSet<Long> spaceSecs = new java.util.LinkedHashSet<Long>();

    static void space(int count) {
        java.util.Random rnd = new java.util.Random(4242);
        java.util.Set<Long> before = new java.util.HashSet<Long>(Mc189RenderVerify.rockSecs);
        for (int i = 0; i < count; i++) {
            int x = S_X + rnd.nextInt(1400) - 700, z = S_Z + rnd.nextInt(1400) - 700, y = 40 + rnd.nextInt(180);
            if (Math.abs(z - S_Z) < 24 && Math.abs(y - 130) < 30) z += 60; // не на пути камеры
            Mc189RenderVerify.rock(x, y, z, 6 + rnd.nextInt(20), 9000 + i);
        }
        for (long k : Mc189RenderVerify.rockSecs) if (!before.contains(k)) spaceSecs.add(k);
        Mc189RenderVerify.recount();
    }

    // ---------------------------------------------------------------- модели Blockbench

    /** центры сцен flat / models / models-dense (далеко друг от друга и от суши: RD64 = 64 чанка) */
    static final int M_X = 8192, FLAT_Z = 8192, MODELS_Z = 10240, DENSE_Z = 12288, PLACE_Z = 14336, GROUND = 63;
    /**
     * models-place (только r2): та же расстановка, что models (30 телевизоров + 30 ограждений), но модели ставятся во время
     * замера по одной за кадр с кадра PLACE_AT (пометка как World.markBlockForUpdate: клетка ±1) — {x, y, z, meta, 0 тв / 1 ограждение}.
     * Отдельная строка — кадры от PLACE_AT до PLACE_AT + 60 + PLACE_TAIL (-Dmc189.bb.rebuild=1 — пересборки секций с моделями реже).
     */
    static final java.util.List<int[]> placeList = new ArrayList<int[]>();
    static final int PLACE_AT = 100, PLACE_TAIL = 30;
    static String placeLine;
    /** секции с моделями по сценам (ключи Mc189RenderVerify.sk) — для замера сборки */
    static final java.util.Map<String, java.util.LinkedHashSet<Long>> modelSecs = new java.util.HashMap<String, java.util.LinkedHashSet<Long>>();
    static final java.util.Map<String, Integer> modelCount = new java.util.HashMap<String, Integer>();
    /** модели (имя без mc189_): висящие (низ ниже клетки на 2–3 блока) ставятся выше */
    static final String[] MODELS = {"hydrant", "trash_bin", "traffic_cone", "cone_stack", "leaning_ladder", "stepladder", "road_barrier",
            "caution_sign", "funny_tv", "bracket_monitor", "monitor_cluster", "hanging_tv", "terminal_desk", "control_desk",
            "space_workbench", "snack_machine", "drink_machine"};

    static boolean hanging(String m) {
        return m.equals("funny_tv") || m.equals("bracket_monitor") || m.equals("monitor_cluster") || m.equals("hanging_tv");
    }

    /** Ровная трава (камень 60..62, трава 63) полуразмером half чанков вокруг (M_X, cz). */
    static void flatGround(int cz0, int half) {
        alz stone = Mc189RenderVerify.st("stone"), grass = Mc189RenderVerify.st("grass");
        int c0x = M_X >> 4, c0z = cz0 >> 4;
        for (int cx = c0x - half; cx <= c0x + half; cx++)
            for (int cz = c0z - half; cz <= c0z + half; cz++) {
                amz[] arr = Mc189RenderVerify.prov.create(cx, cz).h();
                for (int lx = 0; lx < 16; lx++)
                    for (int lz = 0; lz < 16; lz++) {
                        for (int y = GROUND - 3; y < GROUND; y++) set(arr, lx, y, lz, stone);
                        set(arr, lx, GROUND, lz, grass);
                    }
            }
    }

    static void model(String scene, String m, int x, int y, int z, int meta) {
        afh b = afh.b("mc189_" + m);
        if (b == null) throw new IllegalStateException("нет блока mc189_" + m);
        Mc189RenderVerify.put(x, y, z, b.a(meta));
        java.util.LinkedHashSet<Long> s = modelSecs.get(scene);
        if (s == null) modelSecs.put(scene, s = new java.util.LinkedHashSet<Long>());
        s.add(Mc189RenderVerify.sk(x >> 4, y >> 4, z >> 4));
        Integer n = modelCount.get(scene);
        modelCount.put(scene, n == null ? 1 : n + 1);
    }

    /** meta Mc189Facing: 0 юг, 1 запад, 2 север, 3 восток (куда смотрит лицо модели) */
    static void modelScenes(String[] scenes, int half) {
        for (String raw : scenes) {
            String sc = raw.trim();
            if (sc.equals("flat")) flatGround(FLAT_Z, half);
            if (sc.equals("models") || sc.equals("models-close")) {
                if (modelCount.containsKey("models")) continue;
                sc = "models";
                flatGround(MODELS_Z, half);
                // случай юзера: 30 телевизоров (сетка 6×5 через клетку, лицом к камере) + 30 ограждений (два ряда по 15)
                for (int i = 0; i < 6; i++)
                    for (int j = 0; j < 5; j++) model(sc, "funny_tv", M_X + 6 + 2 * i, GROUND + 3, MODELS_Z - 4 + 2 * j, 1);
                for (int i = 0; i < 15; i++) {
                    model(sc, "road_barrier", M_X + 3 + 2 * i, GROUND + 1, MODELS_Z - 8, 2);
                    model(sc, "road_barrier", M_X + 3 + 2 * i, GROUND + 1, MODELS_Z + 8, 2);
                }
            }
            if (sc.equals("models-place") && placeList.isEmpty()) {
                flatGround(PLACE_Z, half);
                for (int i = 0; i < 6; i++)
                    for (int j = 0; j < 5; j++) placeList.add(new int[] {M_X + 6 + 2 * i, GROUND + 3, PLACE_Z - 4 + 2 * j, 1, 0});
                for (int i = 0; i < 15; i++) {
                    placeList.add(new int[] {M_X + 3 + 2 * i, GROUND + 1, PLACE_Z - 8, 2, 1});
                    placeList.add(new int[] {M_X + 3 + 2 * i, GROUND + 1, PLACE_Z + 8, 2, 1});
                }
            }
            if (sc.equals("models-dense")) {
                flatGround(DENSE_Z, half);
                // сетка 33×33 через клетку — все 17 моделей вперемешку, повороты случайные
                for (int i = 0; i <= 32; i++)
                    for (int j = 0; j <= 32; j++) {
                        int x = M_X + 4 + 2 * i, z = DENSE_Z - 32 + 2 * j, h = hash(x, 0, z, 77);
                        String m = MODELS[(h & 0x7FFFFFFF) % MODELS.length];
                        model(sc, m, x, GROUND + (hanging(m) ? 4 : 1), z, (h >>> 8) & 3);
                    }
                // вплотную 20×20: мелкие модели клетка к клетке (грани на краю клетки — за соседями)
                String[] small = {"trash_bin", "hydrant", "traffic_cone", "cone_stack", "terminal_desk", "stepladder"};
                for (int i = 0; i < 20; i++)
                    for (int j = 0; j < 20; j++) {
                        int x = M_X + 72 + i, z = DENSE_Z - 10 + j, h = hash(x, 1, z, 78);
                        model(sc, small[(h & 0x7FFFFFFF) % small.length], x, GROUND + 1, z, (h >>> 8) & 3);
                    }
            }
        }
    }

    /** Сборка секций с моделями (и для сравнения — секции пустой травы) в главном потоке: мс на секцию и квадов. */
    static void buildTimes(String sc) {
        java.util.LinkedHashSet<Long> secs = modelSecs.get(sc);
        java.util.List<Long> list = new ArrayList<Long>();
        if (secs != null) list.addAll(secs);
        else list.add(Mc189RenderVerify.sk(M_X >> 4, GROUND >> 4, FLAT_Z >> 4));
        Mc189Mesher.Ctx ctx = new Mc189Mesher.Ctx();
        int reps = 7;
        double[] per = new double[reps];
        long[] q = new long[4];
        for (int r = 0; r < reps; r++) {
            long t = System.nanoTime();
            for (long k : list) {
                int ox = Mc189RenderVerify.rx(k) << 4, oy = Mc189RenderVerify.ry(k) << 4, oz = Mc189RenderVerify.rz(k) << 4;
                bff c = Mc189Mesher.snapshot(Mc189RenderVerify.world, ox, oy, oz);
                if (c == null) continue;
                mc189.render.BuildResult b = Mc189Mesher.build(c, ox, oy, oz, ctx, 8, 8, 8);
                if (r == 0) for (int l = 0; l < 4; l++) q[l] += b.vertices[l] / 4;
            }
            per[r] = (System.nanoTime() - t) / 1e6 / list.size();
        }
        Arrays.sort(per);
        Integer n = modelCount.get(sc);
        p(sc + ": моделей " + (n == null ? 0 : n) + ", секций с ними " + list.size() + String.format(Locale.ROOT, ", сборка секции мед %.3f мс (мин %.3f)", per[reps / 2], per[0])
                + ", квадов по слоям solid/cutout_mipped/cutout/translucent " + q[0] + "/" + q[1] + "/" + q[2] + "/" + q[3]);
    }

    // ---------------------------------------------------------------- камера

    /** Поза: phase 0 — разогрев (поворот на месте), 1 — полёт; f — номер кадра фазы. */
    static void pose(String scene, int phase, int f) {
        if (scene.equals("flat") || scene.startsWith("models")) {
            boolean dense = scene.equals("models-dense"), close = scene.equals("models-close");
            int cz = scene.equals("flat") ? FLAT_Z : dense ? DENSE_Z : scene.equals("models-place") ? PLACE_Z : MODELS_Z;
            // стоим перед моделями, медленно идём вперёд (models — 6 блоков, dense — 60 за замер) с качанием ±60°;
            // close — в 2.5 блока от первого ряда телевизоров (они на весь экран)
            Mc189RenderVerify.feetX = (close ? M_X + 3.5 : M_X - 2.5) + (phase == 1 ? f * (dense ? 0.1 : close ? 0.001 : 0.01) : 0);
            Mc189RenderVerify.feetY = dense ? GROUND + 9.0 : GROUND + 1.0;
            Mc189RenderVerify.feetZ = cz + 0.5;
            Mc189RenderVerify.yaw = (float) (-90 + 60 * Math.sin(2 * Math.PI * f / 240.0));
            Mc189RenderVerify.pitch = dense ? 25F : 10F;
            Mc189RenderVerify.camMode = 0;
            return;
        }
        boolean sp = scene.equals("space");
        double x0 = (sp ? S_X : T_X) - 150.5, z0 = (sp ? S_Z : T_Z) + 0.5;
        Mc189RenderVerify.feetX = x0 + (phase == 1 ? f * SPEED : 0);
        Mc189RenderVerify.feetY = sp ? 128.0 : 112.0;
        Mc189RenderVerify.feetZ = z0;
        double a = Math.sin(2 * Math.PI * f / 240.0);
        Mc189RenderVerify.yaw = (float) (-90 + 60 * a);
        Mc189RenderVerify.pitch = (float) (sp ? 10 * Math.sin(2 * Math.PI * f / 170.0) : 22);
        Mc189RenderVerify.camMode = 0;
    }

    // ---------------------------------------------------------------- свой конвейер

    static Stats runR2(String scene, int rd, int atlas, int warm, int frames) throws Exception {
        boolean place = scene.equals("models-place");
        if (place) { // модели ставятся во время замера — сначала убрать поставленные прошлым прогоном
            alz air = afh.b("air").Q();
            for (int[] m : placeList) Mc189RenderVerify.put(m[0], m[1], m[2], air);
        }
        Mc189RenderVerify.TestRender r = new Mc189RenderVerify.TestRender(Mc189RenderVerify.fakeRg);
        try {
            r.reload(Mc189RenderVerify.world, rd);
            pose(scene, 0, 0);
            long tl = System.nanoTime();
            for (int it = 0; it < 200000; it++) {
                Mc189RenderVerify.beginFrame(atlas);
                r.camera = Mc189RenderVerify.frustum();
                r.mgr.setupTerrain(Mc189RenderVerify.feetX, Mc189RenderVerify.feetY + Mc189RenderVerify.EYE, Mc189RenderVerify.feetZ,
                        Mc189RenderVerify.yaw, Mc189RenderVerify.pitch, r.frustum, true, false);
                r.mgr.updateChunks(Long.MAX_VALUE);
                r.mgr.setupTerrain(Mc189RenderVerify.feetX, Mc189RenderVerify.feetY + Mc189RenderVerify.EYE, Mc189RenderVerify.feetZ,
                        Mc189RenderVerify.yaw, Mc189RenderVerify.pitch, r.frustum, true, false);
                if (it > 1 && r.mgr.idle() && r.mgr.pendingVisible() == 0 && !r.mgr.needsGraphUpdate()) break;
                if (System.nanoTime() - tl > 300_000_000_000L) throw new IllegalStateException("R2 не загрузился за 300 с");
                Thread.sleep(1);
            }
            long loadMs = (System.nanoTime() - tl) / 1_000_000;
            Stats w = new Stats(warm);
            for (int f = 0; f < warm; f++) {
                pose(scene, 0, f);
                frameR2(r, atlas, w);
            }
            System.gc();
            Stats s = new Stats(frames);
            s.loadMs = loadMs;
            Stats win = place ? new Stats(placeList.size() + PLACE_TAIL) : null;
            int sync0 = 0, built0 = 0;
            long mdl0 = 0, held0 = 0;
            for (int f = 0; f < frames; f++) {
                pose(scene, 1, f);
                int k = f - PLACE_AT;
                if (place && k == 0) {
                    sync0 = r.mgr.statSync;
                    built0 = r.mgr.statBuilds;
                    if (r.mgr.mdl != null) {
                        mdl0 = r.mgr.mdl.total;
                        held0 = r.mgr.mdl.held;
                    }
                }
                if (place && k >= 0 && k < placeList.size()) {
                    int[] m = placeList.get(k);
                    afh b = afh.b(m[4] == 0 ? "mc189_funny_tv" : "mc189_road_barrier");
                    Mc189RenderVerify.put(m[0], m[1], m[2], b.a(m[3]));
                    r.mgr.markBlocks(m[0] - 1, m[1] - 1, m[2] - 1, m[0] + 1, m[1] + 1, m[2] + 1);
                }
                frameR2(r, atlas, s);
                if (win != null && k >= 0 && win.i < win.n) {
                    int last = s.i - 1;
                    win.setup[win.i] = s.setup[last];
                    win.upload[win.i] = s.upload[last];
                    win.draw[win.i] = s.draw[last];
                    win.cpu[win.i] = s.cpu[last];
                    win.gpu[win.i] = s.gpu[last];
                    win.finish[win.i] = s.finish[last];
                    win.draws[win.i] = s.draws[last];
                    win.vis[win.i] = s.vis[last];
                    win.bytes[win.i] = s.bytes[last];
                    win.prims[win.i] = s.prims[last];
                    win.i++;
                    if (win.i == win.n) {
                        double sum = 0, max = 0;
                        for (int q = 0; q < win.i; q++) {
                            sum += win.cpu[q];
                            max = Math.max(max, win.cpu[q]);
                        }
                        placeLine = "постановка " + placeList.size() + " моделей по одной за кадр, кадры " + PLACE_AT + ".." + (PLACE_AT + win.n - 1)
                                + ": CPU сумма " + String.format(Locale.ROOT, "%.2f", sum) + " мс, макс " + String.format(Locale.ROOT, "%.3f", max)
                                + " мс, мед/p99 " + win.mp(win.cpu) + " (видимость " + win.mp(win.setup) + ", загрузка " + win.mp(win.upload)
                                + "), с GPU " + win.mp(win.gpu) + "; сборок сразу (главный поток) " + (r.mgr.statSync - sync0) + ", всего собрано "
                                + (r.mgr.statBuilds - built0) + (r.mgr.mdl != null ? ", пересборок секций с моделями " + (r.mgr.mdl.total - mdl0)
                                + ", отложено (секция·кадр) " + (r.mgr.mdl.held - held0) + ", задержка " + mc189.render.ModelRebuilds.FRAMES + " кадров" : "")
                                + ", недостроено " + r.mgr.pendingVisible();
                    }
                }
            }
            s.pendingEnd = r.mgr.pendingVisible();
            s.filled = filled();
            if (place && placeLine != null) placeLine += ", примитивов в последнем кадре " + s.prims[s.i - 1];
            return s;
        } finally {
            r.release();
        }
    }

    static void frameR2(Mc189RenderVerify.TestRender r, int atlas, Stats st) {
        double fx = Mc189RenderVerify.feetX, fy = Mc189RenderVerify.feetY, fz = Mc189RenderVerify.feetZ, ey = fy + Mc189RenderVerify.EYE;
        Mc189RenderVerify.beginFrame(atlas);
        r.camera = Mc189RenderVerify.frustum();
        long a0 = alloc();
        long t0 = System.nanoTime();
        r.mgr.setupTerrain(fx, ey, fz, Mc189RenderVerify.yaw, Mc189RenderVerify.pitch, r.frustum, true, false);
        long t1 = System.nanoTime();
        r.mgr.updateChunks(t0 + BUDGET_NS);
        long t2 = System.nanoTime();
        int d = 0;
        beginPrims();
        for (int l = 0; l < 4; l++) {
            Mc189RenderVerify.layerState(l, true);
            avc.a();
            d += r.mgr.render(l, fx, fy, fz, fx, ey, fz);
            Mc189RenderVerify.layerState(l, false);
        }
        endPrims();
        long t3 = System.nanoTime();
        GL11.glFinish();
        long t4 = System.nanoTime();
        readPrims();
        long a1 = alloc();
        st.add(t0, t1, t2, t3, t4, d, r.mgr.visible.size(), a1 - a0);
    }

    // ---------------------------------------------------------------- игра (RenderGlobal)

    static bfr vrg;
    static Cam cam;
    static int vframe;
    static Field fN, fO, fM, fL, fQueue, fUploads;

    static Object fget(Field f, Object o) throws Exception {
        return f.get(o);
    }

    static Field fld(Class<?> c, String n) throws Exception {
        Field f = c.getDeclaredField(n);
        f.setAccessible(true);
        return f;
    }

    /** Minecraft без конструктора (Verify) → поля, нужные RenderGlobal/EntityRenderer/потокам сборки игры. */
    static void setupVanilla(Object res) throws Exception {
        ave mc = ave.A();
        bni rm = (bni) res;
        Mc189RenderVerify.set(ave.class, mc, "R", new bmj(rm));     // TextureManager
        Mc189RenderVerify.set(ave.class, mc, "A", new nt());        // mcProfiler
        Mc189RenderVerify.set(ave.class, mc, "aO", Thread.currentThread()); // mcThread: загрузка геометрии — в этом потоке
        Mc189RenderVerify.set(ave.class, mc, "G", true);            // renderChunksMany
        Mc189RenderVerify.set(adm.class, Mc189RenderVerify.world, "B", new nt());
        bfk er = new bfk(mc, rm);
        blz lm = (blz) fld(bfk.class, "G").get(er);                 // световая карта: белая (свою не считаем)
        Arrays.fill(lm.e(), 0xFFFFFFFF);
        lm.d();
        Mc189RenderVerify.set(ave.class, mc, "o", er);
        cam = new Cam(Mc189RenderVerify.world);
        Mc189RenderVerify.set(ave.class, mc, "ad", cam);
        vrg = new bfr(mc);
        Mc189RenderVerify.set(bfr.class, vrg, "k", Mc189RenderVerify.world);
        Mc189RenderVerify.set(ave.class, mc, "g", vrg);
        fN = fld(bfr.class, "N");
        fO = fld(bfr.class, "o");
        fM = fld(bfr.class, "m");
        fL = fld(bfr.class, "l");
        fQueue = fld(bho.class, "d");
        fUploads = fld(bho.class, "h");
    }

    static void camToPose() {
        double x = Mc189RenderVerify.feetX, y = Mc189RenderVerify.feetY, z = Mc189RenderVerify.feetZ;
        cam.s = cam.P = cam.p = x;
        cam.t = cam.Q = cam.q = y;
        cam.u = cam.R = cam.r = z;
        cam.y = cam.A = Mc189RenderVerify.yaw;
        cam.z = cam.B = Mc189RenderVerify.pitch;
        cam.ae = ns.c(x) >> 4;
        cam.af = ns.c(y) >> 4;
        cam.ag = ns.c(z) >> 4;
    }

    /** {в renderInfos, из них не собрано} */
    static int[] vanillaPending() throws Exception {
        List<?> infos = (List<?>) fM.get(vrg);
        int bad = 0;
        for (Object o : infos) {
            bht rc = ((bfr.a) o).a;
            if (rc.g() == bhq.a || rc.l()) bad++;
        }
        return new int[] {infos.size(), bad};
    }

    static Stats runVanilla(String scene, int rd, boolean vbo, int atlas, int warm, int frames) throws Exception {
        ave mc = ave.A();
        mc.t.c = rd;
        mc.t.u = vbo;
        mc.t.i = true;
        pose(scene, 0, 0);
        camToPose();
        try {
            vrg.a(); // loadRenderers
            bho disp = (bho) fN.get(vrg);
            java.util.Queue<?> q = (java.util.Queue<?>) fQueue.get(disp), up = (java.util.Queue<?>) fUploads.get(disp);
            long tl = System.nanoTime();
            int stable = 0, lastSize = -1;
            for (int it = 0; it < 400000; it++) {
                Mc189RenderVerify.beginFrame(atlas);
                camToPose();
                vrg.a(cam, 1.0, Mc189RenderVerify.frustum(), vframe++, false);
                vrg.a(Long.MAX_VALUE);
                int[] pd = vanillaPending();
                boolean done = pd[1] == 0 && ((java.util.Set<?>) fL.get(vrg)).isEmpty() && q.isEmpty() && up.isEmpty() && pd[0] == lastSize;
                lastSize = pd[0];
                stable = done ? stable + 1 : 0;
                if (stable >= 3) break;
                if (System.nanoTime() - tl > 300_000_000_000L) throw new IllegalStateException("игра не загрузилась за 300 с: " + Arrays.toString(pd));
                Thread.sleep(1);
            }
            long loadMs = (System.nanoTime() - tl) / 1_000_000;
            Stats w = new Stats(warm);
            for (int f = 0; f < warm; f++) {
                pose(scene, 0, f);
                frameVanilla(atlas, w);
            }
            System.gc();
            Stats s = new Stats(frames);
            s.loadMs = loadMs;
            for (int f = 0; f < frames; f++) {
                pose(scene, 1, f);
                frameVanilla(atlas, s);
            }
            s.pendingEnd = vanillaPending()[1];
            s.filled = filled();
            return s;
        } catch (Throwable t) {
            p("ОШИБКА в отрисовке игры (" + scene + " RD" + rd + (vbo ? " VBO" : " списки") + "): " + t);
            t.printStackTrace(System.out);
            throw t;
        } finally {
            stopVanilla();
        }
    }

    static final adf[] LAYERS = adf.values();

    static void frameVanilla(int atlas, Stats st) throws Exception {
        Mc189RenderVerify.beginFrame(atlas);
        camToPose();
        bic fr = Mc189RenderVerify.frustum();
        long a0 = alloc();
        long t0 = System.nanoTime();
        vrg.a(cam, 1.0, fr, vframe++, false);
        long t1 = System.nanoTime();
        vrg.a(t0 + BUDGET_NS);
        long t2 = System.nanoTime();
        int d = 0;
        beginPrims();
        for (int l = 0; l < 4; l++) {
            Mc189RenderVerify.layerState(l, true);
            d += vrg.a(LAYERS[l], 1.0, 2, cam);
            Mc189RenderVerify.layerState(l, false);
        }
        endPrims();
        long t3 = System.nanoTime();
        GL11.glFinish();
        long t4 = System.nanoTime();
        readPrims();
        long a1 = alloc();
        st.add(t0, t1, t2, t3, t4, d, ((List<?>) fM.get(vrg)).size(), a1 - a0);
    }

    /** Остановить сборку игры, дождаться загрузок, удалить куски (VBO/списки) — память под следующий прогон. */
    static void stopVanilla() throws Exception {
        // как RenderGlobal.stopChunkUpdates, но без вечного ожидания строителей (bho.b ждёт все 5 — при сбое висит)
        ((java.util.Set<?>) fL.get(vrg)).clear();
        bho disp = (bho) fN.get(vrg);
        disp.e(); // clearChunkUpdates: невзятые задачи — прочь
        java.util.Collection<?> free = (java.util.Collection<?>) fld(bho.class, "e").get(disp);
        long until = System.nanoTime() + 10_000_000_000L;
        while (free.size() < 5 && System.nanoTime() < until) {
            disp.a(Long.MAX_VALUE); // загрузки готового — их ждут строители
            Thread.sleep(2);
        }
        disp.a(Long.MAX_VALUE);
        if (free.size() < 5) p("предупреждение: строителей игры вернулось " + free.size() + " из 5");
        bga vf = (bga) fO.get(vrg);
        if (vf != null) vf.a();
        fO.set(vrg, null);
        fM.set(vrg, new ArrayList<Object>());
    }

    // ---------------------------------------------------------------- прогон

    static int run(org.lwjgl.opengl.Pbuffer shared, int atlas, Object res) {
        int fail = 0;
        org.lwjgl.opengl.Pbuffer pb = null;
        ave mc = ave.A();
        Object[] saved = new Object[6];
        String[] savedNames = {"R", "A", "aO", "o", "ad", "g"};
        int vwOld = Mc189RenderVerify.vw, vhOld = Mc189RenderVerify.vh;
        double farOld = Mc189RenderVerify.far;
        try {
            for (int i = 0; i < savedNames.length; i++) saved[i] = fld(ave.class, savedNames[i]).get(mc);
            String[] size = System.getProperty("mc189.bench.size", "1920x1080").split("x");
            int bw = Integer.parseInt(size[0].trim()), bh = Integer.parseInt(size[1].trim());
            int frames = Integer.getInteger("mc189.bench.frames", 600), warm = Integer.getInteger("mc189.bench.warm", 150);
            int half = Integer.getInteger("mc189.bench.terrain", 40);
            String[] rds = System.getProperty("mc189.bench.rd", "16,32,64").split(",");
            String[] scenes = System.getProperty("mc189.bench.scenes", "terrain,space").split(",");
            String[] pipes = System.getProperty("mc189.bench.pipes", "r2,vanilla-dl,vanilla-vbo").split(",");
            pb = new org.lwjgl.opengl.Pbuffer(bw, bh, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null, shared);
            pb.makeCurrent();
            Mc189RenderVerify.vw = bw;
            Mc189RenderVerify.vh = bh;
            p("GL " + GL11.glGetString(GL11.GL_RENDERER) + " / " + GL11.glGetString(GL11.GL_VERSION) + ", кадр " + bw + "×" + bh
                    + ", кадров " + frames + " (разогрев " + warm + "), потоков сборки R2 " + mc189.render.ChunkBuilder.optimalThreadCount()
                    + ", вертикаль (TallView.countY): RD16 " + mc189.loader.TallView.countY(16) + ", RD64 " + mc189.loader.TallView.countY(64)
                    + ", JVM " + System.getProperty("java.version") + ", куча " + Runtime.getRuntime().maxMemory() / (1 << 20) + " МБ");
            afi.t.b(true); // листва fancy — как у игры по умолчанию (loadRenderers ставит то же)
            afi.u.b(true);
            long tg = System.nanoTime();
            int pathChunks = (int) Math.ceil((150 + frames * SPEED) / 16.0) + 1;
            for (String sc : scenes) {
                if (sc.trim().equals("terrain")) terrain(half, pathChunks);
                if (sc.trim().equals("space")) space(70);
            }
            modelScenes(scenes, Math.min(half, 24));
            Mc189RenderVerify.recount();
            p("сцены: суша " + terrainChunks + " чанков (полуразмер " + terrainHalf + " + путь " + pathChunks + "), астероидов 70 (секций " + spaceSecs.size()
                    + "), построено за " + (System.nanoTime() - tg) / 1_000_000 + " мс");
            setupVanilla(res);
            initQuery();
            for (String sc : scenes) {
                String t = sc.trim();
                if (t.equals("flat") || t.equals("models") || t.equals("models-dense")) buildTimes(t);
            }
            Mc189RenderVerify.far = 1200; // дальняя плоскость: RD64 = 1024 блока
            Class<?> tv = Class.forName("mc189.loader.TallView");
            Field fc = tv.getDeclaredField("cull");
            fc.setAccessible(true);
            java.lang.reflect.Method setRange = tv.getDeclaredMethod("setRange", int.class, int.class, int.class, int.class);
            setRange.setAccessible(true);
            java.lang.reflect.Method clear = tv.getDeclaredMethod("clearRanges");
            clear.setAccessible(true);
            for (String scRaw : scenes) {
                String sc = scRaw.trim();
                boolean sp = sc.equals("space");
                if (sp) { // как в космосе: обход только между блоками столбца и камерой
                    java.util.Map<Long, int[]> cols = new java.util.HashMap<Long, int[]>();
                    for (long k : spaceSecs) {
                        int x = Mc189RenderVerify.rx(k), y = Mc189RenderVerify.ry(k), z = Mc189RenderVerify.rz(k);
                        long ck = Mc189RenderVerify.Prov.key(x, z);
                        int[] c = cols.get(ck);
                        if (c == null) cols.put(ck, c = new int[] {x, z, y, y});
                        c[2] = Math.min(c[2], y);
                        c[3] = Math.max(c[3], y);
                    }
                    for (int[] c : cols.values()) setRange.invoke(null, c[0], c[1], c[2], c[3]);
                    fc.setBoolean(null, true);
                }
                try {
                    for (String rdS : rds) {
                        int rd = Integer.parseInt(rdS.trim());
                        for (String pipeRaw : pipes) {
                            String pipe = pipeRaw.trim();
                            System.gc();
                            Stats s;
                            if (sc.equals("models-place") && !pipe.equals("r2")) {
                                p(sc + " RD" + rd + " " + pipe + ": пропущено (постановка моделей — только r2)");
                                continue;
                            }
                            placeLine = null;
                            if (pipe.equals("r2")) s = runR2(sc, rd, atlas, warm, frames);
                            else if (pipe.equals("vanilla-dl")) s = runVanilla(sc, rd, false, atlas, warm, frames);
                            else if (pipe.equals("vanilla-vbo")) s = runVanilla(sc, rd, true, atlas, warm, frames);
                            else throw new IllegalArgumentException("конвейер " + pipe);
                            p(sc + " RD" + rd + " " + pipe + ": " + s.line());
                            if (placeLine != null) p(sc + " RD" + rd + " " + pipe + ": " + placeLine);
                        }
                    }
                } finally {
                    if (sp) {
                        fc.setBoolean(null, false);
                        clear.invoke(null);
                    }
                }
            }
        } catch (Throwable t) {
            fail++;
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            p("ОШИБКА: " + c);
            c.printStackTrace(System.out);
        } finally {
            Mc189RenderVerify.vw = vwOld;
            Mc189RenderVerify.vh = vhOld;
            Mc189RenderVerify.far = farOld;
            try {
                for (int i = 0; i < savedNames.length; i++) fld(ave.class, savedNames[i]).set(mc, saved[i]);
                if (query != 0) {
                    org.lwjgl.opengl.GL15.glDeleteQueries(query);
                    query = 0;
                }
                if (pb != null) {
                    shared.makeCurrent();
                    pb.destroy();
                }
            } catch (Throwable ignored) {
            }
        }
        return fail;
    }

    private Mc189RenderBench() {}
}
