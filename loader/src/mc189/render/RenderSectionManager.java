/*
 * По мотивам Celeritas (https://github.com/GTNewHorizons/Celeritas, ветка nh-main,
 * org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager и DefaultChunkRenderer) — форк Embeddium/Sodium.
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9: этап R1 — кольцо секций вокруг камеры по трём осям (высокий мир: окно 2048 блоков,
 * сдвиг окна Tall.shift без пересборки), отсечение пустых столбцов, сборка в пуле потоков через игру (Backend),
 * загрузка в главном потоке с бюджетом времени, по одному VBO на секцию и слой (формат BLOCK игры, 28 байт),
 * отрисовка фиксированным конвейером как VboRenderList 1.8.9; пересортировка прозрачного как у игры; Java 8.
 * R2: секции лежат кусками в общих буферах регионов 8×4×8 (RegionArena, вершины от угла региона), на регион и слой —
 * один glMultiDrawArrays; группы граней, отвёрнутые от камеры, не рисуются (FaceGroups).
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3, as published by the Free Software Foundation (see LICENSE-LGPL-3.0.txt and LICENSE-GPL-3.0.txt
 * in this directory). This program is distributed WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
package mc189.render;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Менеджер секций: какие секции есть (кольцо), какие видны (OcclusionCuller), какие собрать (ChunkBuilder),
 * загрузка готовых и отрисовка слоёв. Все методы, кроме задач сборки, — только из главного потока (GL).
 */
public final class RenderSectionManager {
    public static final int SOLID = 0, CUTOUT_MIPPED = 1, CUTOUT = 2, TRANSLUCENT = 3, LAYERS = 4;
    /** секций по высоте в окне клиента (2048 блоков) */
    public static final int WORLD_SECTIONS = 128;
    /** бюджет загрузки готовых секций за кадр */
    public static final long UPLOAD_BUDGET_NS = 4_000_000L;
    /** сколько ближайших прозрачных секций пересортировать за раз (как игра) */
    static final int RESORT_LIMIT = 15;

    /** Фильтр входа обхода (высокий мир: только между блоками столбца и камерой). */
    public interface EnterFilter {
        boolean allowed(int x, int y, int z, int camSectionY);
    }

    final Backend backend;
    public final int rd, vr, rx, ry, rz;
    final RenderSection[] ring;
    final OcclusionCuller culler = new OcclusionCuller();
    final ChunkBuilder builder;
    final int maxInFlight;
    final ArrayDeque<Object> freeContexts = new ArrayDeque<Object>();
    int contexts;
    Object syncContext;
    final ConcurrentLinkedQueue<BuildResult> results = new ConcurrentLinkedQueue<BuildResult>();
    public final ArrayList<RenderSection> visible = new ArrayList<RenderSection>();
    public volatile EnterFilter filter;

    int camSX = Integer.MIN_VALUE, camSY, camSZ;
    boolean positioned;
    int frame, epoch, inFlight;
    boolean graphDirty = true;
    double lastX = Double.NaN, lastY, lastZ;
    float lastYaw, lastPitch;
    double sortX = Double.NaN, sortY, sortZ;
    boolean destroyed;

    // счётчики (F7/F6)
    public int statBuilds, statSync, statSorts, statDiscarded, statUploads, statDraws;
    public long statUploadBytes;
    /** квадов в пропущенных (отвёрнутых) группах по сторонам FaceGroups — всего с начала */
    public final long[] statCulledQuads = new long[FaceGroups.OCT ? FaceGroups.COUNT : 6];
    /** -Dmc189.bb.rebuild=1: пересборки секций с моделями Blockbench (счётчики, задержка); null — выкл. */
    public final ModelRebuilds mdl = ModelRebuilds.ON ? new ModelRebuilds() : null;

    // R2: регионы
    final HashMap<Long, RenderRegion> regions = new HashMap<Long, RenderRegion>();
    /** сумма сдвигов окна высокого мира (Y секции + yBase — постоянный) */
    int yBase;
    final ArrayList<RenderRegion> compactQueue = new ArrayList<RenderRegion>();
    /**
     * Списки отрисовки (по мотивам ChunkRenderList Sodium): на слой — регионы в порядке первого появления в обходе,
     * в каждом — ячейки видимых секций (RenderRegion.Layer.list); собираются при обходе видимости, а не на каждый слой.
     */
    @SuppressWarnings("unchecked")
    final ArrayList<RenderRegion>[] drawOrders = new ArrayList[LAYERS];
    {
        for (int l = 0; l < LAYERS; l++) drawOrders[l] = new ArrayList<RenderRegion>();
    }
    final ArrayList<RenderRegion> sortTmp = new ArrayList<RenderRegion>();
    int listStamp;
    /** списки устарели (у видимой секции освободилась ячейка или появился прозрачный кусок) — пересобрать из visible */
    boolean listsDirty;
    /** видимые грязные секции (порядок — как в visible) — для schedule без прохода по всем видимым */
    RenderSection[] dirtyList = new RenderSection[256];
    int dirtyN;
    boolean dirtySorted = true;
    static final Comparator<RenderSection> BY_VIS_IDX = new Comparator<RenderSection>() {
        public int compare(RenderSection a, RenderSection b) {
            return a.visIdx < b.visIdx ? -1 : (a.visIdx > b.visIdx ? 1 : 0);
        }
    };
    IntBuffer firsts = BufferUtils.createIntBuffer(4096), counts = BufferUtils.createIntBuffer(4096);
    final FloatBuffer mvBuf = BufferUtils.createFloatBuffer(16);
    final double[] camTmp = new double[3];
    /** пропускать отвёрнутые группы граней (выключается для проверок) */
    public boolean faceCull = true;
    static final Comparator<RenderRegion> FAR_FIRST = new Comparator<RenderRegion>() {
        public int compare(RenderRegion a, RenderRegion b) {
            return Double.compare(b.dist, a.dist);
        }
    };

    final OcclusionCuller.Graph graph = new OcclusionCuller.Graph() {
        public RenderSection get(int x, int y, int z) {
            return RenderSectionManager.this.get(x, y, z);
        }

        public boolean canEnter(RenderSection s) {
            if (!s.inWorld()) return false;
            EnterFilter f = filter;
            return f == null || f.allowed(s.x, s.y, s.z, camSY);
        }
    };

    final OcclusionCuller.Visitor collector = new OcclusionCuller.Visitor() {
        public void visit(RenderSection s, boolean vis) {
            if (vis && s.inWorld()) {
                s.visFrame = frame;
                s.visIdx = visible.size();
                visible.add(s);
                listSection(s);
                if (s.isDirty()) addDirty(s);
            }
        }
    };

    /** Начать новые списки отрисовки (старые записи становятся чужими по метке). */
    void beginLists() {
        listStamp++;
        for (int l = 0; l < LAYERS; l++) drawOrders[l].clear();
        listsDirty = false;
    }

    /** Видимую секцию — в списки слоёв, где у неё есть кусок. */
    void listSection(RenderSection s) {
        s.listStamp = listStamp;
        RenderRegion g = s.region;
        if (g == null) return;
        for (int l = 0; l < LAYERS; l++) {
            int slot = s.slot[l];
            if (slot >= 0) appendSlot(g, l, slot);
        }
    }

    void appendSlot(RenderRegion g, int l, int slot) {
        RenderRegion.Layer L = g.layers[l];
        if (L.stamp != listStamp) {
            L.stamp = listStamp;
            L.listN = 0;
            drawOrders[l].add(g);
        }
        L.addToList(slot);
    }

    void rebuildLists() {
        beginLists();
        for (int i = 0, n = visible.size(); i < n; i++) listSection(visible.get(i));
    }

    void addDirty(RenderSection s) {
        if (dirtyN == dirtyList.length) dirtyList = java.util.Arrays.copyOf(dirtyList, dirtyN * 2);
        if (dirtyN > 0 && dirtyList[dirtyN - 1].visIdx > s.visIdx) dirtySorted = false;
        dirtyList[dirtyN++] = s;
        s.dirtyListed = frame;
    }

    /** Пометить «перестроить»; видимую — в список грязных. */
    void markDirty(RenderSection s) {
        s.dirtyVersion++;
        if (s.visFrame == frame && s.dirtyListed != frame) addDirty(s);
    }

    /**
     * rd — дальность по горизонтали (секций от камеры), vr — по вертикали; threads — потоков сборки
     * (0 — без потоков: всё собирается в главном, для проверок).
     */
    public RenderSectionManager(Backend backend, int rd, int vr, int threads) {
        this.backend = backend;
        this.rd = Math.max(1, rd);
        this.vr = Math.max(1, vr);
        this.rx = this.rz = 2 * this.rd + 1;
        this.ry = Math.min(WORLD_SECTIONS, 2 * this.vr + 1);
        this.ring = new RenderSection[rx * ry * rz];
        for (int i = 0; i < ring.length; i++) {
            RenderSection s = new RenderSection();
            s.index = i;
            ring[i] = s;
        }
        culler.ensureCapacity(ring.length);
        this.builder = threads > 0 ? new ChunkBuilder(threads) : null;
        this.maxInFlight = threads > 0 ? threads * 2 + 2 : 0;
    }

    public int sectionCount() {
        return ring.length;
    }

    int index(int x, int y, int z) {
        return (Math.floorMod(z, rz) * ry + Math.floorMod(y, ry)) * rx + Math.floorMod(x, rx);
    }

    /** Секция ровно с этими координатами или null. */
    public RenderSection get(int x, int y, int z) {
        int i = slot(x, y, z);
        RenderSection s = ring[i >= 0 ? i : index(x, y, z)];
        return s.x == x && s.y == y && s.z == z ? s : null;
    }

    /*
     * Окно кольца вокруг камеры (обновляется в reposition): начало по осям и таблицы «смещение от начала → часть
     * индекса кольца» — вместо трёх floorMod на каждый поиск соседа. Пока окно на месте, клетка по таблицам держит
     * ровно эти координаты (place), так что обходу видимости сравнивать координаты в самой секции не нужно.
     */
    int winX, winY, winZ;
    int[] lutX, lutY, lutZ;

    /** Индекс кольца для координат внутри окна или −1 (снаружи окна / окна ещё нет). */
    int slot(int x, int y, int z) {
        int[] lx = lutX;
        if (lx == null) return -1;
        int dx = x - winX, dy = y - winY, dz = z - winZ;
        if ((dx | dy | dz) < 0 || dx >= rx || dy >= ry || dz >= rz) return -1;
        return lutZ[dz] + lutY[dy] + lx[dx];
    }

    void updateWindow(int bx, int by, int bz) {
        int[] lx = new int[rx], ly = new int[ry], lz = new int[rz];
        for (int d = 0; d < rx; d++) lx[d] = Math.floorMod(bx + d, rx);
        for (int d = 0; d < ry; d++) ly[d] = Math.floorMod(by + d, ry) * rx;
        for (int d = 0; d < rz; d++) lz[d] = Math.floorMod(bz + d, rz) * ry * rx;
        winX = bx;
        winY = by;
        winZ = bz;
        lutY = ly;
        lutZ = lz;
        lutX = lx;
    }

    // ---------------------------------------------------------------- кольцо

    /** Камера (глаз) — центр кольца; при смене секции переставить кольцо (как ViewFrustum игры). */
    void updateCamera(double cx, double cy, double cz) {
        int sx = OcclusionCuller.floor16(cx), sy = OcclusionCuller.floor16(cy), sz = OcclusionCuller.floor16(cz);
        if (positioned && sx == camSX && sy == camSY && sz == camSZ) return;
        camSX = sx;
        camSY = sy;
        camSZ = sz;
        positioned = true;
        reposition();
        graphDirty = true;
    }

    /** Координата по оси для каждого индекса кольца при прошлой расстановке (null — ещё не было / после сдвига окна). */
    int[] mapX, mapY, mapZ;

    static int[] axisMap(int base, int r) {
        int[] m = new int[r];
        for (int i = 0; i < r; i++) m[i] = base + Math.floorMod(i - base, r);
        return m;
    }

    /**
     * Каждой клетке кольца — свои координаты вокруг центра; переехавшие очищаются и ждут сборки. Проходим только
     * плоскости, у которых координата сменилась (при шаге на одну секцию — 1–3 плоскости, а не всё кольцо).
     */
    void reposition() {
        int bx = camSX - rd, bz = camSZ - rd, by = ry >= WORLD_SECTIONS ? 0 : camSY - vr;
        int[] nx = axisMap(bx, rx), ny = axisMap(by, ry), nz = axisMap(bz, rz);
        boolean full = mapX == null || mapY == null || mapZ == null || mapX.length != rx || mapY.length != ry || mapZ.length != rz;
        if (full) {
            for (int i = 0; i < ring.length; i++) place(i, nx, ny, nz);
        } else {
            for (int ix = 0; ix < rx; ix++) {
                if (nx[ix] == mapX[ix]) continue;
                for (int iz = 0; iz < rz; iz++) for (int iy = 0; iy < ry; iy++) place((iz * ry + iy) * rx + ix, nx, ny, nz);
            }
            for (int iy = 0; iy < ry; iy++) {
                if (ny[iy] == mapY[iy]) continue;
                for (int iz = 0; iz < rz; iz++) for (int ix = 0; ix < rx; ix++) place((iz * ry + iy) * rx + ix, nx, ny, nz);
            }
            for (int iz = 0; iz < rz; iz++) {
                if (nz[iz] == mapZ[iz]) continue;
                for (int iy = 0; iy < ry; iy++) for (int ix = 0; ix < rx; ix++) place((iz * ry + iy) * rx + ix, nx, ny, nz);
            }
        }
        mapX = nx;
        mapY = ny;
        mapZ = nz;
        updateWindow(bx, by, bz);
    }

    void place(int i, int[] nx, int[] ny, int[] nz) {
        int ix = i % rx, iy = (i / rx) % ry, iz = i / (rx * ry);
        int x = nx[ix], y = ny[iy], z = nz[iz];
        RenderSection s = ring[i];
        if (s.x != x || s.y != y || s.z != z) {
            reset(s);
            s.x = x;
            s.y = y;
            s.z = z;
            backend.positionChanged(s);
        }
    }

    /** Убрать геометрию (куски в аренах регионов освобождаются), секция снова «грязная»; начатые сборки — в мусор. */
    void reset(RenderSection s) {
        boolean had = s.built || s.hasGeometry();
        for (int l = 0; l < LAYERS; l++) {
            freeSlice(s, l);
            s.count[l] = 0;
        }
        releaseRegion(s);
        s.translucentState = null;
        s.visibility = VisibilityEncoding.NULL;
        s.built = false;
        s.posVersion++;
        s.dirtyVersion++;
        if (had || s.extra != null) backend.clearExtras(s);
    }

    /**
     * Сдвиг окна высокого мира на k секций (Tall.shift: клиентские Y −16k). Секции переезжают в кольце вместе с
     * геометрией (она хранится от угла секции); вышедшие из мира — очищаются; начатые сборки — заново.
     */
    public void shift(int k) {
        if (k == 0 || !positioned) return;
        yBase += k; // регионы держатся за постоянный Y: куски секций остаются на местах, меняется только начало региона в окне
        epoch++; // результаты сборок, начатых до сдвига, — по старым координатам
        for (RenderSection s : ring) {
            if (s.building || s.sorting) s.dirtyVersion++;
        }
        RenderSection[] col = new RenderSection[ry];
        for (int iz = 0; iz < rz; iz++) {
            for (int ix = 0; ix < rx; ix++) {
                for (int iy = 0; iy < ry; iy++) col[iy] = ring[(iz * ry + iy) * rx + ix];
                for (int iy = 0; iy < ry; iy++) {
                    RenderSection s = col[iy];
                    s.y -= k;
                    int ni = (iz * ry + Math.floorMod(s.y, ry)) * rx + ix;
                    ring[ni] = s;
                    s.index = ni;
                }
            }
        }
        camSY -= k;
        lutX = null; // окно неверно до reposition ниже
        mapY = null; // после сдвига окна клетки переставлены — следующая расстановка полная
        for (RenderSection s : ring) {
            if (!s.inWorld() && (s.built || s.hasGeometry())) reset(s);
            backend.positionChanged(s);
        }
        reposition(); // окно на весь мир по высоте: клетки, ушедшие за край, — на новые места
        graphDirty = true;
    }

    /** Пометить блоки (мировые координаты клиента, включительно) к перестройке — как ViewFrustum.markBlocksForUpdate. */
    public void markBlocks(int x1, int y1, int z1, int x2, int y2, int z2) {
        if (!positioned) return;
        int sx1 = x1 >> 4, sy1 = Math.max(0, y1 >> 4), sz1 = z1 >> 4;
        int sx2 = x2 >> 4, sy2 = Math.min(WORLD_SECTIONS - 1, y2 >> 4), sz2 = z2 >> 4;
        // шире кольца — смысла нет: все клетки кольца по оси
        if (sx2 - sx1 >= rx) { sx1 = camSX - rd; sx2 = camSX + rd; }
        if (sz2 - sz1 >= rz) { sz1 = camSZ - rd; sz2 = camSZ + rd; }
        for (int z = sz1; z <= sz2; z++) {
            for (int x = sx1; x <= sx2; x++) {
                for (int y = sy1; y <= sy2; y++) {
                    RenderSection s = get(x, y, z);
                    if (s != null) markDirty(s);
                }
            }
        }
    }

    public void markAllDirty() {
        for (RenderSection s : ring) s.dirtyVersion++;
        graphDirty = true;
    }

    public void markGraphDirty() {
        graphDirty = true;
    }

    // ---------------------------------------------------------------- кадр

    /**
     * Видимость и планирование сборок. eyeX/Y/Z — глаз камеры; yaw/pitch — для «камера повернулась»;
     * frustum — пирамида игры; useOcclusion=false — без отсечения невидимого (наблюдатель внутри блока).
     */
    public void setupTerrain(double eyeX, double eyeY, double eyeZ, float yaw, float pitch, OcclusionCuller.Frustum frustum,
                             boolean useOcclusion, boolean forceGraph) {
        backend.profiler(Backend.PROF_START, "camera");
        if (mdl != null) mdl.frame();
        updateCamera(eyeX, eyeY, eyeZ);
        boolean moved = eyeX != lastX || eyeY != lastY || eyeZ != lastZ || yaw != lastYaw || pitch != lastPitch;
        if (graphDirty || moved || forceGraph) {
            backend.profiler(Backend.PROF_END_START, "iteration");
            lastX = eyeX;
            lastY = eyeY;
            lastZ = eyeZ;
            lastYaw = yaw;
            lastPitch = pitch;
            graphDirty = false;
            visible.clear();
            dirtyN = 0;
            dirtySorted = true;
            beginLists();
            culler.findVisibleRing(collector, this, frustum, eyeX, eyeY, eyeZ, rd, useOcclusion, ++frame);
            backend.visibleChanged(visible);
        }
        backend.profiler(Backend.PROF_END_START, "rebuildNear");
        schedule(eyeX, eyeY, eyeZ);
        backend.profiler(Backend.PROF_END, null);
    }

    /** Грязные видимые секции: ближние (камера в 16 блоках от угла) — сразу здесь, остальные — в потоки. */
    void schedule(double eyeX, double eyeY, double eyeZ) {
        int bx = (int) Math.floor(eyeX), by = (int) Math.floor(eyeY), bz = (int) Math.floor(eyeZ);
        float fx = (float) eyeX, fy = (float) eyeY, fz = (float) eyeZ;
        long schedStart = System.nanoTime();
        if (!dirtySorted) {
            java.util.Arrays.sort(dirtyList, 0, dirtyN, BY_VIS_IDX);
            dirtySorted = true;
        }
        RenderSection[] dl = dirtyList;
        int w = 0, n = dirtyN;
        for (int i = 0; i < n; i++) {
            RenderSection s = dl[i];
            if (!s.isDirty()) { // собрана — из списка вон
                s.dirtyListed = -1;
                continue;
            }
            dl[w++] = s;
            if (s.building || s.sorting) continue;
            if (mdl != null && mdl.hold(s)) continue; // -Dmc189.bb.rebuild=1: секция с моделями собрана недавно — подождать
            // как у игры: центр секции ближе ~27.7 блока (distSq < 768) — симметрично во все стороны
            double ddx = eyeX - ((s.x << 4) + 8), ddy = eyeY - ((s.y << 4) + 8), ddz = eyeZ - ((s.z << 4) + 8);
            boolean near = ddx * ddx + ddy * ddy + ddz * ddz < 768.0;
            if (near || builder == null) {
                buildNow(s, fx, fy, fz);
                continue;
            }
            if (inFlight >= maxInFlight) continue; // ближние дальше по списку всё равно соберём сразу
            // проверка пустоты и отправка — не дольше ~2 мс за кадр: при входе в мир их тысячи
            // (снимок мира берёт сам поток сборки, как RenderChunk.rebuildChunk игры, — здесь только дешёвое)
            if (System.nanoTime() - schedStart > 2_000_000L) continue;
            Object source = backend.deferredSource(s); // чанки области ищутся здесь, в главном потоке
            if (source == Backend.EMPTY) {
                applyEmpty(s);
                continue;
            }
            final Object ctx = takeContext();
            final RenderSection sec = s;
            final Object snapshot = source;
            final int x = s.x, y = s.y, z = s.z, ver = s.dirtyVersion, pv = s.posVersion, ep = epoch;
            final float cx = fx, cy = fy, cz = fz;
            s.building = true;
            inFlight++;
            builder.submit(new Runnable() {
                public void run() {
                    BuildResult r;
                    try {
                        r = backend.build(snapshot, x, y, z, ctx, cx, cy, cz);
                    } catch (Throwable t) {
                        r = new BuildResult();
                        r.error = t;
                    }
                    r.section = sec;
                    r.ctx = ctx;
                    r.version = ver;
                    r.posVersion = pv;
                    r.epoch = ep;
                    results.add(r);
                }
            }, false);
        }
        // ужать список; добавленные во время прохода (за n) — сдвинуть следом
        dl = dirtyList;
        for (int i = n, m = dirtyN; i < m; i++) dl[w++] = dl[i];
        for (int i = w, m = dirtyN; i < m; i++) dl[i] = null;
        dirtyN = w;
    }

    Object takeContext() {
        Object c = freeContexts.poll();
        if (c == null) {
            c = backend.newContext();
            contexts++;
        }
        return c;
    }

    /** Собрать сейчас в главном потоке (ближние секции — как «build near» игры) и сразу загрузить. */
    public void buildNow(RenderSection s, float cx, float cy, float cz) {
        backend.profiler(Backend.PROF_START, "build near");
        try {
            Object snap = backend.snapshot(s);
            if (snap == Backend.EMPTY) {
                applyEmpty(s);
                return;
            }
            if (syncContext == null) syncContext = backend.newContext();
            BuildResult r;
            try {
                r = backend.build(snap, s.x, s.y, s.z, syncContext, cx, cy, cz);
            } catch (Throwable t) {
                r = new BuildResult();
                r.error = t;
            }
            r.section = s;
            r.version = s.dirtyVersion;
            r.posVersion = s.posVersion;
            r.epoch = epoch;
            statSync++;
            apply(r);
        } finally {
            backend.profiler(Backend.PROF_END, null);
        }
    }

    /** Пустой итог для пустых секций — один на менеджер (apply синхронен и итог не хранит; только главный поток). */
    final BuildResult emptyResult = new BuildResult();

    void applyEmpty(RenderSection s) {
        BuildResult r = emptyResult;
        r.section = s;
        r.version = s.dirtyVersion;
        r.posVersion = s.posVersion;
        r.epoch = epoch;
        apply(r);
    }

    /** Загрузить готовое: не дольше deadline (System.nanoTime), но хотя бы одну секцию. */
    public void updateChunks(long deadlineNs) {
        long limit = Math.min(deadlineNs, System.nanoTime() + UPLOAD_BUDGET_NS);
        int n = 0;
        BuildResult r;
        while ((r = results.poll()) != null) {
            inFlight--;
            apply(r);
            if (r.ctx != null) freeContexts.add(r.ctx);
            n++;
            if (System.nanoTime() > limit) break;
        }
        compactPending();
    }

    /** Все задачи завершены и загружены (для проверок). */
    public boolean idle() {
        return inFlight == 0 && results.isEmpty();
    }

    /** Обход видимости устарел (загружено новое и т.п.) — пересчитается в следующем setupTerrain. */
    public boolean needsGraphUpdate() {
        return graphDirty;
    }

        /** Есть видимые грязные секции. */
    public int pendingVisible() {
        int n = 0;
        for (RenderSection s : visible) if (s.isDirty() || s.building) n++;
        return n;
    }

    void apply(BuildResult r) {
        RenderSection s = r.section;
        if (r.sortOnly) s.sorting = false;
        else s.building = false;
        if (destroyed || r.epoch != epoch || r.posVersion != s.posVersion) {
            statDiscarded++;
            if (!r.sortOnly && r.posVersion == s.posVersion) markDirty(s); // сдвиг окна: собрать заново
            return;
        }
        if (r.error != null) {
            System.err.println("[render] секция " + s + " не собралась: " + r.error);
            if (!ChunkBuilder.loggedError) {
                ChunkBuilder.loggedError = true;
                r.error.printStackTrace();
            }
            // не зацикливаться: считать собранной пустой
        }
        for (int l = 0; l < LAYERS; l++) {
            if (r.sortOnly && l != TRANSLUCENT) continue;
            if (r.sortOnly && r.error != null) continue; // пересортировка не удалась — оставить прежнюю геометрию
            int n = r.error == null ? r.vertices[l] : 0;
            freeArena(s, l);
            if (n > 0 && r.data[l] != null) {
                s.count[l] = n;
                s.groups[l] = r.groups[l];
                s.planes[l] = r.planes[l];
                upload(s, l, r.data[l], n);
            } else {
                releaseSlot(s, l);
                s.count[l] = 0;
            }
        }
        releaseRegion(s);
        if (r.sortOnly) {
            if (r.error == null) s.translucentState = r.translucentState;
            statSorts++;
            return;
        }
        statUploads++;
        boolean wasBuilt = s.built;
        long oldVis = s.visibility;
        s.visibility = r.error == null ? r.visibility : VisibilityEncoding.EVERYTHING;
        s.built = true;
        s.builtVersion = r.version;
        if (mdl != null) mdl.built(s, r.error == null ? r.models : 0);
        s.translucentState = r.error == null ? r.translucentState : null;
        backend.applyExtras(s, r.error == null ? r.extras : null);
        if (!wasBuilt || oldVis != s.visibility) graphDirty = true;
        statBuilds++;
    }

    // ---------------------------------------------------------------- регионы и арены

    /** Регион секции (по её нынешним координатам), создаётся при первой нужде. */
    RenderRegion regionFor(RenderSection s) {
        int x = s.x >> 3, y = (s.y + yBase) >> 2, z = s.z >> 3;
        Long key = RenderRegion.key(x, y, z);
        RenderRegion g = regions.get(key);
        if (g == null) {
            g = new RenderRegion(x, y, z);
            regions.put(key, g);
        }
        return g;
    }

    /** Начало региона в блоках окна (Y — с учётом сдвигов окна). */
    double originX(RenderRegion g) {
        return g.x * (16.0 * RenderRegion.SX);
    }

    double originY(RenderRegion g) {
        return g.y * (16.0 * RenderRegion.SY) - yBase * 16.0;
    }

    double originZ(RenderRegion g) {
        return g.z * (16.0 * RenderRegion.SZ);
    }

    /** Сдвиг вершин секции к началу её региона (блоки): {x, y, z}. */
    public int[] regionOffset(RenderSection s) {
        return new int[] {(s.x & 7) << 4, ((s.y + yBase) & 3) << 4, (s.z & 7) << 4};
    }

    /** Данные слоя секции → сдвиг к началу региона (прямо в буфере сборки) → кусок в арене региона. */
    void upload(RenderSection s, int l, ByteBuffer data, int n) {
        RenderRegion g = s.region;
        if (g == null) s.region = g = regionFor(s);
        int bytes = n * RegionArena.VERTEX_BYTES;
        ByteBuffer d = data.duplicate().order(ByteOrder.nativeOrder());
        d.limit(d.position() + bytes);
        float dx = (s.x & 7) << 4, dy = ((s.y + yBase) & 3) << 4, dz = (s.z & 7) << 4;
        if (dx != 0 || dy != 0 || dz != 0) {
            for (int o = d.position(), end = d.limit(); o < end; o += RegionArena.VERTEX_BYTES) {
                d.putFloat(o, d.getFloat(o) + dx);
                d.putFloat(o + 4, d.getFloat(o + 4) + dy);
                d.putFloat(o + 8, d.getFloat(o + 8) + dz);
            }
        }
        RegionArena a = g.arenas[l];
        if (a == null) g.arenas[l] = a = new RegionArena(Math.max(128 * 1024, bytes * 4));
        RegionArena.Slice sl = a.upload(d);
        s.slice[l] = sl;
        g.live[l]++;
        statUploadBytes += bytes;
        // плоские данные отрисовки в ячейке секции
        RenderRegion.Layer L = g.layers[l];
        if (L == null) g.layers[l] = L = new RenderRegion.Layer();
        int slot = s.slot[l];
        boolean fresh = slot < 0;
        if (fresh) {
            s.slot[l] = slot = L.alloc();
            L.sec[slot] = s;
            L.local[slot * 3] = (s.x & 7) << 4;
            L.local[slot * 3 + 1] = ((s.y + yBase) & 3) << 4;
            L.local[slot * 3 + 2] = (s.z & 7) << 4;
        }
        L.first[slot] = sl.firstVertex;
        L.count[slot] = n;
        int[] gr = s.groups[l];
        float[] pl = s.planes[l];
        if (gr != null && pl != null) {
            System.arraycopy(gr, 0, L.groups, slot * FaceGroups.STRIDE, FaceGroups.STRIDE);
            System.arraycopy(pl, 0, L.planes, slot * FaceGroups.PLANES, FaceGroups.PLANES);
        } else {
            L.groups[slot * FaceGroups.STRIDE] = -1;
        }
        if (fresh && s.listStamp == listStamp) {
            // видимая секция получила кусок в слое: непрозрачные — в конец списка (порядок внутри них не важен),
            // прозрачный — пересобрать списки (порядок дальние→ближние)
            if (l == TRANSLUCENT) listsDirty = true;
            else appendSlot(g, l, slot);
        }
    }

    /** Освободить ячейку секции в слое региона (её место в списках отрисовки может занять другая — пересобрать). */
    void releaseSlot(RenderSection s, int l) {
        int slot = s.slot[l];
        if (slot < 0) return;
        s.slot[l] = -1;
        s.region.layers[l].release(slot);
        if (s.listStamp == listStamp) listsDirty = true;
    }

    /** Освободить кусок слоя секции и её ячейку отрисовки. */
    void freeSlice(RenderSection s, int l) {
        freeArena(s, l);
        releaseSlot(s, l);
    }

    /** Освободить кусок слоя секции (место в арене — свободным; пустая арена удаляется); ячейка остаётся. */
    void freeArena(RenderSection s, int l) {
        RegionArena.Slice sl = s.slice[l];
        s.groups[l] = null;
        s.planes[l] = null;
        if (sl == null) return;
        s.slice[l] = null;
        RenderRegion g = s.region;
        RegionArena a = g.arenas[l];
        a.free(sl);
        if (--g.live[l] == 0) {
            a.destroy();
            g.arenas[l] = null;
            g.compact[l] = false;
        } else {
            g.compact[l] = true;
            if (!g.queued) {
                g.queued = true;
                compactQueue.add(g);
            }
        }
    }

    /** У секции не осталось кусков — отвязать от региона; пустой регион — удалить. */
    void releaseRegion(RenderSection s) {
        RenderRegion g = s.region;
        if (g == null) return;
        for (RegionArena.Slice sl : s.slice) if (sl != null) return;
        s.region = null;
        if (g.liveTotal() == 0) {
            regions.remove(g.key);
            g.dead = true;
        }
    }

    /** Уплотнить арены, в которых освобождали (сама арена решает, нужно ли: дыр больше половины). */
    void compactPending() {
        for (int i = 0, n = compactQueue.size(); i < n; i++) {
            RenderRegion g = compactQueue.get(i);
            g.queued = false;
            if (g.dead) continue;
            for (int l = 0; l < LAYERS; l++) {
                if (g.compact[l] && g.arenas[l] != null && g.arenas[l].compactIfNeeded()) refreshFirst(g, l);
                g.compact[l] = false;
            }
        }
        compactQueue.clear();
    }

    /** После уплотнения арены — новые начала кусков в плоские данные. */
    void refreshFirst(RenderRegion g, int l) {
        RenderRegion.Layer L = g.layers[l];
        if (L == null) return;
        for (int i = 0; i < L.used; i++) {
            RenderSection s = L.sec[i];
            if (s != null && L.count[i] > 0 && s.slice[l] != null) L.first[i] = s.slice[l].firstVertex;
        }
    }

    public int regionCount() {
        return regions.size();
    }

    // ---------------------------------------------------------------- отрисовка

    /**
     * Слой: видимые секции по регионам, на регион — один glMultiDrawArrays(GL_QUADS) по кускам секций в его арене, со
     * сдвигом «начало региона − камера» (камера — ноги сущности, как у игры; глаз в матрице; разность — в double).
     * Непрозрачные: регионы и секции в порядке обхода видимости; группы граней, повёрнутые от камеры, пропускаются.
     * Прозрачный: регионы дальние→ближние, внутри — секции дальние→ближние; перед ним — пересортировка ближних.
     */
    public int render(int layer, double camX, double camY, double camZ, double eyeX, double eyeY, double eyeZ) {
        if (layer == TRANSLUCENT) {
            backend.profiler(Backend.PROF_START, "translucent_sort");
            resortTranslucent(eyeX, eyeY, eyeZ);
            backend.profiler(Backend.PROF_END, null);
        }
        backend.profiler(Backend.PROF_START, "filterempty");
        compactPending();
        // настоящая точка камеры (вид от 3-го лица, покачивание) — из матрицы вида: −Rᵀ·t относительно ног
        double vx = eyeX, vy = eyeY, vz = eyeZ;
        boolean cull = faceCull && layer != TRANSLUCENT;
        if (cull) {
            mvBuf.clear();
            GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, mvBuf);
            double[] c = camTmp;
            boolean ok = true;
            for (int i = 0; i < 3; i++) {
                double m0 = mvBuf.get(i * 4), m1 = mvBuf.get(i * 4 + 1), m2 = mvBuf.get(i * 4 + 2);
                double len2 = m0 * m0 + m1 * m1 + m2 * m2;
                if (!(len2 > 1.0E-12)) ok = false;
                c[i] = -(m0 * mvBuf.get(12) + m1 * mvBuf.get(13) + m2 * mvBuf.get(14)) / len2;
            }
            if (ok && !Double.isNaN(c[0] + c[1] + c[2])) {
                vx = camX + c[0];
                vy = camY + c[1];
                vz = camZ + c[2];
            }
        }
        // списки собраны при обходе видимости; пересобрать, только если устарели
        if (listsDirty) rebuildLists();
        ArrayList<RenderRegion> order = drawOrders[layer];
        boolean translucent = layer == TRANSLUCENT;
        if (translucent) {
            // копия: порядок до сортировки — как в обходе (устойчивая сортировка, равные расстояния — как раньше)
            sortTmp.clear();
            sortTmp.addAll(order);
            order = sortTmp;
            for (int i = 0, n = order.size(); i < n; i++) {
                RenderRegion g = order.get(i);
                double dx = originX(g) + 64 - eyeX, dy = originY(g) + 32 - eyeY, dz = originZ(g) + 64 - eyeZ;
                g.dist = dx * dx + dy * dy + dz * dz;
            }
            Collections.sort(order, FAR_FIRST);
        }
        backend.profiler(Backend.PROF_END_START, "render_" + layerName(layer));
        backend.beginLayer(layer);
        int drawn = 0;
        long[] culled = statCulledQuads;
        for (int i = 0, nr = order.size(); i < nr; i++) {
            RenderRegion g = order.get(i);
            RenderRegion.Layer L = g.layers[layer];
            RegionArena arena = g.arenas[layer];
            if (arena == null || L == null || L.stamp != listStamp) continue;
            int nb = L.listN;
            ensureDrawBuffers(nb * FaceGroups.COUNT);
            IntBuffer fb = firsts, cb = counts;
            fb.clear();
            cb.clear();
            double ox = originX(g), oy = originY(g), oz = originZ(g);
            int[] list = L.list, lFirst = L.first, lCount = L.count, lGroups = L.groups, lLocal = L.local;
            float[] lPlanes = L.planes;
            for (int j = 0; j < nb; j++) {
                int slot = list[translucent ? nb - 1 - j : j];
                int cnt = lCount[slot];
                if (cnt == 0) continue;
                int fv = lFirst[slot];
                int gb = slot * FaceGroups.STRIDE;
                // -Dmc189.bb.lod=1: в секции куски моделей — рисовать по группам и без отбрасывания (вблизи / вдали)
                boolean lodSec = FaceGroups.LOD && lGroups[gb] >= 0 && lGroups[gb + FaceGroups.LOD_ANY] != 0;
                if ((!cull && !lodSec) || lGroups[gb] < 0) {
                    fb.put(fv);
                    cb.put(cnt);
                    continue;
                }
                // камера в координатах секции (угол секции = угол региона + local, целые — как s.x<<4); соседние видимые группы — одним куском
                int lb = slot * 3, pb = slot * FaceGroups.PLANES;
                double cx = vx - (ox + lLocal[lb]), cy = vy - (oy + lLocal[lb + 1]), cz = vz - (oz + lLocal[lb + 2]);
                boolean lodFar = lodSec && FaceGroups.lodFar(cx, cy, cz);
                int runA = -1, runB = 0;
                for (int f = 0; f < FaceGroups.COUNT; f++) {
                    int a = lGroups[gb + f], e = lGroups[gb + f + 1];
                    if (lodSec) {
                        // вдали: без мелочи (она в начале группы); вблизи: без «только вдали» (в конце)
                        if (lodFar) a = lGroups[gb + FaceGroups.LOD_COMMON_AT + f];
                        else e = lGroups[gb + FaceGroups.LOD_FAR_AT + f];
                        if (runA >= 0 && a != runB && a != e) {
                            fb.put(fv + runA * 4);
                            cb.put((runB - runA) * 4);
                            runA = -1;
                        }
                    }
                    if (a == e) continue;
                    if (!cull || FaceGroups.visibleAt(f, lPlanes, pb, cx, cy, cz)) {
                        if (runA < 0) runA = a;
                        runB = e;
                    } else {
                        culled[f] += e - a;
                        if (runA >= 0) {
                            fb.put(fv + runA * 4);
                            cb.put((runB - runA) * 4);
                            runA = -1;
                        }
                    }
                }
                if (runA >= 0) {
                    fb.put(fv + runA * 4);
                    cb.put((runB - runA) * 4);
                }
            }
            if (fb.position() == 0) continue;
            fb.flip();
            cb.flip();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, arena.vbo());
            backend.setupPointers();
            GL11.glPushMatrix();
            GL11.glTranslatef((float) (ox - camX), (float) (oy - camY), (float) (oz - camZ));
            GL14.glMultiDrawArrays(GL11.GL_QUADS, fb, cb);
            GL11.glPopMatrix();
            drawn++;
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        backend.endLayer(layer);
        backend.profiler(Backend.PROF_END, null);
        statDraws += drawn;
        mc189.loader.Perf.draws += drawn;
        return drawn;
    }

    /** Буферы firsts/counts — переиспользуются, растут по нужде (без мусора каждый кадр). */
    void ensureDrawBuffers(int n) {
        if (firsts.capacity() >= n) return;
        int c = Math.max(n, firsts.capacity() * 2);
        firsts = BufferUtils.createIntBuffer(c);
        counts = BufferUtils.createIntBuffer(c);
    }

    static String layerName(int layer) {
        switch (layer) {
            case SOLID: return "Solid";
            case CUTOUT_MIPPED: return "Mipped Cutout";
            case CUTOUT: return "Cutout";
            default: return "Translucent";
        }
    }

    void resortTranslucent(double ex, double ey, double ez) {
        double dx = ex - sortX, dy = ey - sortY, dz = ez - sortZ;
        if (!Double.isNaN(sortX) && dx * dx + dy * dy + dz * dz <= 1.0) return;
        sortX = ex;
        sortY = ey;
        sortZ = ez;
        final float cx = (float) ex, cy = (float) ey, cz = (float) ez;
        int k = 0;
        for (RenderSection s : visible) {
            if (s.translucentState == null || s.count[TRANSLUCENT] == 0) continue;
            if (k++ >= RESORT_LIMIT) break;
            if (s.building || s.sorting) continue;
            final Object state = s.translucentState;
            final RenderSection sec = s;
            final int x = s.x, y = s.y, z = s.z, pv = s.posVersion, ep = epoch;
            if (builder == null) {
                if (syncContext == null) syncContext = backend.newContext();
                BuildResult r = backend.resort(state, x, y, z, syncContext, cx, cy, cz);
                r.section = sec;
                r.sortOnly = true;
                r.posVersion = pv;
                r.epoch = ep;
                s.sorting = true;
                apply(r);
                continue;
            }
            if (inFlight >= maxInFlight) break;
            final Object ctx = takeContext();
            s.sorting = true;
            inFlight++;
            builder.submit(new Runnable() {
                public void run() {
                    BuildResult r;
                    try {
                        r = backend.resort(state, x, y, z, ctx, cx, cy, cz);
                    } catch (Throwable t) {
                        r = new BuildResult();
                        r.error = t;
                    }
                    r.sortOnly = true;
                    r.section = sec;
                    r.ctx = ctx;
                    r.posVersion = pv;
                    r.epoch = ep;
                    results.add(r);
                }
            }, true);
        }
    }

    // ---------------------------------------------------------------- конец

    /** Освободить всё (главный поток, контекст GL жив). */
    public void destroy() {
        destroyed = true;
        if (builder != null) builder.shutdown();
        results.clear();
        for (RenderSection s : ring) {
            for (int l = 0; l < LAYERS; l++) {
                s.slice[l] = null;
                s.slot[l] = -1;
                s.groups[l] = null;
                s.planes[l] = null;
                s.count[l] = 0;
            }
            s.region = null;
            if (s.extra != null) backend.clearExtras(s);
        }
        for (RenderRegion g : regions.values()) {
            for (int l = 0; l < LAYERS; l++) {
                if (g.arenas[l] != null) g.arenas[l].destroy();
                g.arenas[l] = null;
            }
            g.dead = true;
        }
        regions.clear();
        compactQueue.clear();
        visible.clear();
        dirtyN = 0;
        beginLists();
        freeContexts.clear();
    }

    public String status() {
        int geo = 0;
        for (RenderSection s : visible) if (s.hasGeometry()) geo++;
        return String.format(java.util.Locale.ROOT, "R2 VIS %d/%d GEO %d REG %d  FLIGHT %d Q %d  BUILT %d SYNC %d SORT %d DROP %d  T%d",
                visible.size(), ring.length, geo, regions.size(), inFlight, builder == null ? 0 : builder.queued(), statBuilds, statSync, statSorts,
                statDiscarded, builder == null ? 0 : builder.threads()) + (mdl != null ? mdl.status() : "");
    }

    public int threads() {
        return builder == null ? 0 : builder.threads();
    }

    public OcclusionCuller culler() {
        return culler;
    }
}
