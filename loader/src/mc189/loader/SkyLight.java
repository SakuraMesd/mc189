package mc189.loader;

import net.minecraft.launchwrapper.Launch;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Настоящий свет неба для высоких столбцов (режим sao, docs/SAO-MODE.md §3, §5).
 *
 * Сервер шлёт столбцы без света. В режиме космоса клиент заливает свет неба 15 везде (Tall.pump), в режиме sao — если
 * в MC189|World пришёл флаг (бит 0) — считает сам: для каждой колонки x,z сверху вниз свет 15 до первого блока с
 * непрозрачностью > 0, дальше свет = max(0, свет − max(1, непрозрачность)) (ванильное правило). Края теней (рядом с
 * колонкой, где светло до этой высоты: края навесов, входы в дома) ставятся в очередь World.checkLightFor(SKY) с
 * бюджетом как у света блоков (до 256 за кадр); ванильный пересчёт растекается от них сам. isLightPopulated остаётся true.
 *
 * Координаты в очереди — клиентские (окно): при сдвиге и замене окна очередь сбрасывается, столбцы придут заново.
 * Имена 1.8.9: Block.getLightOpacity = afh.p(), EnumSkyBlock.SKY = ads.a, World.checkLightFor = adm.c(ads, cj).
 */
public final class SkyLight {
    /** флаг сервера «настоящий свет неба»; false — как раньше (заливка 15) */
    static volatile boolean enabled;
    /** лобби (бит 1): без теней от блоков — всё освещено полностью, углы не темнеют; тени игроков остаются */
    static volatile boolean flat;
    /** флаг только что включился: столбцы, пришедшие раньше, пересчитать */
    static boolean redoAll;

    static int[] opacity;
    static Method mCheck;
    static Object sky;

    /** очередь краёв: {x, y, z, попыток} в координатах окна */
    static final ArrayDeque<int[]> queue = new ArrayDeque<int[]>();
    static final int QUEUE_MAX = 1 << 20;
    /** столбцы на пересчёт после включения флага: {cx, cz} */
    static final ArrayDeque<int[]> redo = new ArrayDeque<int[]>();
    static long computed, queued;

    /** MC189|World: i32 мир [, i32 флаги]. Бит 0 флагов — настоящий свет неба. */
    static void onWorld(byte[] d) {
        boolean on = d.length >= 8 && (Tall.i32(d, 4) & 1) != 0;
        flat = d.length >= 8 && (Tall.i32(d, 4) & 2) != 0;
        if (on && !enabled) redoAll = true;
        enabled = on;
        if (!on) {
            redo.clear();
            queue.clear();
        }
    }

    /** Новое подключение или выход с нашего сервера. */
    static void reset() {
        enabled = false;
        flat = false;
        redoAll = false;
        redo.clear();
        queue.clear();
    }

    /** Окно сдвинуто или заменено: координаты в очереди устарели (столбцы придут заново). */
    static void clearQueue() {
        queue.clear();
    }

    /** Таблица непрозрачности по id блока и имена для checkLightFor(SKY). */
    static void init(ClassLoader cl) throws Exception {
        if (opacity != null) return;
        Class<?> cBlock = Class.forName("afh", false, cl);
        Method byId = cBlock.getMethod("c", int.class), op = cBlock.getMethod("p");
        int[] o = new int[4096];
        for (int id = 1; id < 4096; id++) {
            Object b = byId.invoke(null, id);
            if (b != null) o[id] = (Integer) op.invoke(b);
        }
        Class<?> cSky = Class.forName("ads", false, cl);
        sky = cSky.getField("a").get(null); // SKY (b — BLOCK)
        mCheck = Class.forName("adm", false, cl).getMethod("c", cSky, Class.forName("cj", false, cl));
        opacity = o;
    }

    // ---------- расчёт по колонкам (без игры: проверяется в --verify) ----------

    /**
     * Свет неба всего столбца: data[i] — блоки секции i (id << 4 | meta, индекс y << 8 | z << 4 | x), null — секции нет
     * (воздух); sky[i] — байты свет-неба секции (полубайт, чётный индекс — младший), null — не писать.
     * height[z << 4 | x] ← высота (клиентская Y + 1) верхнего блока с непрозрачностью > 0, 0 — нет таких.
     */
    static void columns(char[][] data, byte[][] sky, int[] opac, int[] height) {
        int[] l = new int[256];
        Arrays.fill(l, 15);
        Arrays.fill(height, 0);
        boolean full = true, dark = false;
        for (int i = data.length - 1; i >= 0; i--) {
            char[] d = data[i];
            byte[] s = sky[i];
            if (d == null) {
                // секции нет — воздух: свет неба 15 идёт дальше, остальное гаснет за 16 блоков (ваниль: ниже карты высот 0)
                if (!full && !dark) {
                    dark = true;
                    for (int c = 0; c < 256; c++) {
                        if (l[c] < 15) l[c] = 0;
                        if (l[c] != 0) dark = false;
                    }
                }
                continue;
            }
            if (dark) {
                if (s != null) Arrays.fill(s, (byte) 0);
                continue;
            }
            for (int y = 15; y >= 0; y--) {
                int row = y << 8;
                for (int c = 0; c < 256; c += 2) {
                    int v0 = l[c], v1 = l[c + 1];
                    int o0 = opac[d[row | c] >> 4], o1 = opac[d[row | c | 1] >> 4];
                    if (v0 < 15 || o0 > 0) {
                        if (v0 == 15) height[c] = (i << 4) + y + 1;
                        v0 = Math.max(0, v0 - Math.max(1, o0));
                        l[c] = v0;
                    }
                    if (v1 < 15 || o1 > 0) {
                        if (v1 == 15) height[c + 1] = (i << 4) + y + 1;
                        v1 = Math.max(0, v1 - Math.max(1, o1));
                        l[c + 1] = v1;
                    }
                    if (s != null) s[(row | c) >> 1] = (byte) (v0 | v1 << 4);
                }
            }
            full = true;
            dark = true;
            for (int c = 0; c < 256; c++) {
                if (l[c] != 15) full = false;
                if (l[c] != 0) dark = false;
            }
        }
    }

    // ---------- в игре: после применения Col/Sec (Tall.pump) ----------

    /**
     * Пересчитать свет неба столбца (cx, cz) и поставить края теней в очередь. Не вышло (имена не сошлись) — выключиться
     * и залить столбец светом 15, как в режиме космоса: светло без теней лучше, чем чёрный мир.
     */
    static void column(Object prov, Object blank, Object ch, int cx, int cz) throws Exception {
        if (flat) {
            fillFull(ch);
            return;
        }
        try {
            compute(prov, blank, ch, cx, cz);
        } catch (Throwable t) {
            enabled = false;
            redo.clear();
            queue.clear();
            System.err.println("[skylight] выключен, свет неба — полный: " + t);
            fillFull(ch);
        }
    }

    static java.lang.reflect.Field fProvider;
    static Method mTable;

    /**
     * Лобби: таблица яркости мира (WorldProvider.lightBrightnessTable) — вся полная. Тогда не видно и теней, которые игра
     * считает сама, когда ставят и ломают блоки. У нового мира таблица своя — обратно возвращать не надо. Каждый кадр.
     */
    static void bright(Object world) {
        if (!flat || world == null) return;
        try {
            if (mTable == null) {
                fProvider = Class.forName("adm", false, Launch.classLoader).getField("t");
                mTable = Class.forName("anm", false, Launch.classLoader).getMethod("p");
            }
            float[] t = (float[]) mTable.invoke(fProvider.get(world));
            if (t[0] != 1f) Arrays.fill(t, 1f);
        } catch (Throwable e) {
            flat = false;
            System.err.println("[skylight] без теней не вышло: " + e);
        }
    }

    static void fillFull(Object ch) throws Exception {
        for (Object sec : (Object[]) Tall.fChStorage.get(ch)) {
            Object nib = sec == null ? null : Tall.fSecSky.get(sec);
            if (nib != null) Arrays.fill((byte[]) Tall.fNibData.get(nib), (byte) 0xFF);
        }
    }

    static void compute(Object prov, Object blank, Object ch, int cx, int cz) throws Exception {
        if (opacity == null) init(Launch.classLoader);
        Object[] st = (Object[]) Tall.fChStorage.get(ch);
        int n = st.length;
        char[][] data = new char[n][];
        byte[][] sky = new byte[n][];
        for (int i = 0; i < n; i++) {
            if (st[i] == null) continue;
            data[i] = (char[]) Tall.mSecData.invoke(st[i]);
            Object nib = Tall.fSecSky.get(st[i]);
            if (nib != null) sky[i] = (byte[]) Tall.fNibData.get(nib);
        }
        int[] h = new int[256];
        columns(data, sky, opacity, h);
        computed++;
        // карты высот соседних столбцов (null — не загружен: его края досчитаются, когда он придёт — см. ниже)
        int[][] nh = new int[4][];
        Object[][] ns = new Object[4][];
        int[][] dirs = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        for (int k = 0; k < 4; k++) {
            Object o = Tall.mProvide.invoke(prov, cx + dirs[k][0], cz + dirs[k][1]);
            if (o == null || o == blank) continue;
            nh[k] = (int[]) Tall.fChHeight.get(o);
            ns[k] = (Object[]) Tall.fChStorage.get(o);
        }
        int bx = cx << 4, bz = cz << 4;
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                int here = h[z << 4 | x];
                for (int k = 0; k < 4; k++) {
                    int nx = x + dirs[k][0], nz = z + dirs[k][1];
                    if (nx >= 0 && nx < 16 && nz >= 0 && nz < 16) {
                        // сосед в этом же чанке: тёмная часть этой колонки рядом с его светлой (обратное — когда дойдём до соседа)
                        int there = h[nz << 4 | nx];
                        if (there < here) edge(data, null, bx + x, bz + z, x, z, there, here);
                        continue;
                    }
                    if (nh[k] == null) continue;
                    int ox = nx & 15, oz = nz & 15;
                    int there = nh[k][oz << 4 | ox];
                    if (there < here) edge(data, null, bx + x, bz + z, x, z, there, here);
                    else if (there > here) edge(null, ns[k], bx + nx, bz + nz, ox, oz, here, there); // тень у соседа
                }
            }
    }

    /** Колонка (wx, wz) тёмная в [from, to), а рядом светло: каждую не непрозрачную клетку — в очередь. */
    static void edge(char[][] data, Object[] st, int wx, int wz, int x, int z, int from, int to) throws Exception {
        for (int y = Math.max(0, from); y < to; y++) {
            int i = y >> 4;
            char[] d;
            if (data != null) d = i < data.length ? data[i] : null;
            else d = st == null || i >= st.length || st[i] == null ? null : (char[]) Tall.mSecData.invoke(st[i]);
            if (d != null && opacity[d[(y & 15) << 8 | z << 4 | x] >> 4] >= 15) continue; // сплошной: свет не войдёт
            if (queue.size() >= QUEUE_MAX) return;
            queue.add(new int[] {wx, y, wz, 0});
            queued++;
        }
    }

    /** Каждый кадр: пересчёт столбцов после включения флага (по времени) и до 256 checkLightFor(SKY). */
    static void pump(Object world, long budgetNs) {
        if (!enabled) return;
        try {
            if (redoAll) {
                redoAll = false;
                redo.clear();
                Object prov = Tall.fWcProv.get(world);
                for (Object ch : new ArrayList<Object>((List<?>) Tall.fProvList.get(prov)))
                    redo.add(new int[] {chunkX(ch), chunkZ(ch)});
            }
            if (!redo.isEmpty()) {
                long t0 = System.nanoTime();
                Object prov = Tall.fWcProv.get(world), blank = Tall.fProvBlank.get(prov);
                Object rg = Tall.fMcRG.get(Tall.fMcInst.get(null));
                while (!redo.isEmpty() && System.nanoTime() - t0 < budgetNs) {
                    int[] c = redo.poll();
                    Object ch = Tall.mProvide.invoke(prov, c[0], c[1]);
                    if (ch == null || ch == blank) continue;
                    column(prov, blank, ch, c[0], c[1]);
                    if (rg != null) Tall.mRgMark.invoke(rg, c[0] << 4, 0, c[1] << 4, (c[0] << 4) + 15, TallView.H - 1, (c[1] << 4) + 15);
                }
            }
            relight(world);
        } catch (Throwable t) {
            redo.clear();
            queue.clear();
            System.err.println("[skylight] ошибка: " + t);
        }
    }

    static java.lang.reflect.Field fChX, fChZ;

    static int chunkX(Object ch) throws Exception {
        if (fChX == null) {
            fChX = Tall.cChunk.getDeclaredField("a"); // xPosition
            fChZ = Tall.cChunk.getDeclaredField("b"); // zPosition
            fChX.setAccessible(true);
            fChZ.setAccessible(true);
        }
        return fChX.getInt(ch);
    }

    static int chunkZ(Object ch) throws Exception {
        chunkX(ch);
        return fChZ.getInt(ch);
    }

    /** Не больше 256 за кадр; false — соседние чанки ещё не пришли, попробуем позже (~10 с, потом бросаем). */
    static void relight(Object world) throws Exception {
        if (queue.isEmpty() || mCheck == null) return;
        int n = Math.min(256, queue.size());
        for (int k = 0; k < n; k++) {
            int[] p = queue.poll();
            Object pos = Tall.kPos.newInstance(p[0], p[1], p[2]);
            if (!(Boolean) mCheck.invoke(world, sky, pos) && ++p[3] < 600) queue.add(p);
        }
    }

    static String status() {
        return enabled ? "SKYLIGHT ON  COLS " + computed + "  EDGES " + queued + "  QUEUE " + queue.size() : null;
    }

    private SkyLight() {}
}
