/*
 * По мотивам Celeritas (https://github.com/GTNewHorizons/Celeritas, ветка nh-main,
 * org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager и DefaultChunkRenderer) — форк Embeddium/Sodium.
 * Copyright (C) JellySquid (Sodium), embeddedt (Embeddium), Celeritas/GTNH contributors.
 * изменено для MC189 1.8.9: этап R1 — кольцо секций вокруг камеры по трём осям (высокий мир: окно 2048 блоков,
 * сдвиг окна Tall.shift без пересборки), отсечение пустых столбцов, сборка в пуле потоков через игру (Backend),
 * загрузка в главном потоке с бюджетом времени, по одному VBO на секцию и слой (формат BLOCK игры, 28 байт),
 * отрисовка фиксированным конвейером как VboRenderList 1.8.9; пересортировка прозрачного как у игры; Java 8.
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3, as published by the Free Software Foundation (see LICENSE-LGPL-3.0.txt and LICENSE-GPL-3.0.txt
 * in this directory). This program is distributed WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */
package mc189.render;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.util.ArrayDeque;
import java.util.ArrayList;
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
            if (vis && s.inWorld()) visible.add(s);
        }
    };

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
        RenderSection s = ring[index(x, y, z)];
        return s.x == x && s.y == y && s.z == z ? s : null;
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

    /** Убрать геометрию (VBO остаются для новой), секция снова «грязная»; начатые сборки — в мусор. */
    void reset(RenderSection s) {
        boolean had = s.built || s.hasGeometry();
        for (int l = 0; l < LAYERS; l++) s.count[l] = 0;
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
                    if (s != null) s.dirtyVersion++;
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
            culler.findVisible(collector, graph, frustum, eyeX, eyeY, eyeZ, 0, WORLD_SECTIONS, rd, useOcclusion, ++frame);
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
        for (int i = 0, n = visible.size(); i < n; i++) {
            RenderSection s = visible.get(i);
            if (!s.isDirty() || s.building || s.sorting) continue;
            // как у игры: центр секции ближе ~27.7 блока (distSq < 768) — симметрично во все стороны
            double ddx = eyeX - ((s.x << 4) + 8), ddy = eyeY - ((s.y << 4) + 8), ddz = eyeZ - ((s.z << 4) + 8);
            boolean near = ddx * ddx + ddy * ddy + ddz * ddz < 768.0;
            if (near || builder == null) {
                buildNow(s, fx, fy, fz);
                continue;
            }
            if (inFlight >= maxInFlight) continue; // ближние дальше по списку всё равно соберём сразу
            // снимки (и проверка пустоты) — не дольше ~2 мс за кадр: при входе в мир их тысячи
            if (System.nanoTime() - schedStart > 2_000_000L) continue;
            Object snap = backend.snapshot(s);
            if (snap == Backend.EMPTY) {
                applyEmpty(s);
                continue;
            }
            final Object ctx = takeContext();
            final RenderSection sec = s;
            final Object snapshot = snap;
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

    void applyEmpty(RenderSection s) {
        BuildResult r = new BuildResult();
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
            if (!r.sortOnly && r.posVersion == s.posVersion) s.dirtyVersion++; // сдвиг окна: собрать заново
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
            if (n > 0 && r.data[l] != null) {
                if (s.vbo[l] == 0) s.vbo[l] = GL15.glGenBuffers();
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, s.vbo[l]);
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, r.data[l], GL15.GL_STATIC_DRAW);
                statUploadBytes += r.data[l].remaining();
                s.count[l] = n;
            } else {
                s.count[l] = 0;
            }
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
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
        s.translucentState = r.error == null ? r.translucentState : null;
        backend.applyExtras(s, r.error == null ? r.extras : null);
        if (!wasBuilt || oldVis != s.visibility) graphDirty = true;
        statBuilds++;
    }

    // ---------------------------------------------------------------- отрисовка

    /**
     * Слой: по VBO на секцию, сдвиг «угол секции − камера» (камера — ноги сущности, как у игры; глаз в матрице),
     * масштаб 1.000001 от центра секции (как RenderChunk игры — без щелей). Прозрачный — от дальних к ближним,
     * перед ним — пересортировка ближних, если камера сдвинулась больше чем на блок.
     */
    public int render(int layer, double camX, double camY, double camZ, double eyeX, double eyeY, double eyeZ) {
        if (layer == TRANSLUCENT) {
            backend.profiler(Backend.PROF_START, "translucent_sort");
            resortTranslucent(eyeX, eyeY, eyeZ);
            backend.profiler(Backend.PROF_END, null);
        }
        backend.profiler(Backend.PROF_START, "filterempty");
        backend.profiler(Backend.PROF_END_START, "render_" + layerName(layer));
        backend.beginLayer(layer);
        int drawn = 0;
        final float f = 1.000001F, c = 8.0F * f - 8.0F;
        int n = visible.size();
        for (int k = 0; k < n; k++) {
            RenderSection s = visible.get(layer == TRANSLUCENT ? n - 1 - k : k);
            int cnt = s.count[layer];
            if (cnt == 0) continue;
            GL11.glPushMatrix();
            GL11.glTranslatef((float) ((s.x << 4) - camX) + c, (float) ((s.y << 4) - camY) + c, (float) ((s.z << 4) - camZ) + c);
            GL11.glScalef(f, f, f);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, s.vbo[layer]);
            backend.setupPointers();
            GL11.glDrawArrays(GL11.GL_QUADS, 0, cnt);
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
                if (s.vbo[l] != 0) GL15.glDeleteBuffers(s.vbo[l]);
                s.vbo[l] = 0;
                s.count[l] = 0;
            }
            if (s.extra != null) backend.clearExtras(s);
        }
        visible.clear();
        freeContexts.clear();
    }

    public String status() {
        int geo = 0;
        for (RenderSection s : visible) if (s.hasGeometry()) geo++;
        return String.format(java.util.Locale.ROOT, "R1 VIS %d/%d GEO %d  FLIGHT %d Q %d  BUILT %d SYNC %d SORT %d DROP %d  T%d",
                visible.size(), ring.length, geo, inFlight, builder == null ? 0 : builder.queued(), statBuilds, statSync, statSorts,
                statDiscarded, builder == null ? 0 : builder.threads());
    }

    public int threads() {
        return builder == null ? 0 : builder.threads();
    }

    public OcclusionCuller culler() {
        return culler;
    }
}
