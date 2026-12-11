package mc189.loader;

import net.minecraft.launchwrapper.Launch;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;

/**
 * Отрисовка высокого мира (клиент держит 2048 блоков): куски отрисовки по вертикали — кольцо
 * из 2·дальность+1 слоёв вокруг камеры, как у игры по горизонтали.
 * Сюда ведут вставки TallTransformer в ViewFrustum и RenderGlobal (игра и OptiFine).
 * Вызовы через MethodHandle в static final — JIT встраивает их как прямые.
 */
public final class TallView {
    /** высота мира у клиента */
    public static final int H = 2048;
    public static final int SECTIONS = H >> 4;
    public static final int MAX_RD = 32;

    static final MethodHandle VF_CY, VF_CX, VF_CZ, VF_ARR, RC_POS, RC_SETPOS, RC_NEEDS, RC_IS_NEEDS, RC_TASK, TASK_STATUS, RC_COMPILED, RC_SET_COMPILED,
            POS_X, POS_Y, POS_Z, POS_NEW, POS_OFFSET, MC_INST, MC_VIEW, ENT_Y, MC_RG, RG_VF, VBO;
    static final Object DUMMY;
    /** ChunkCompileTaskGenerator.Status.DONE (bhn$a.d) */
    static final int DONE = 3;

    static {
        if (!Tall.ready) Tall.resolve(Launch.classLoader);
        MethodHandles.Lookup L = MethodHandles.lookup();
        try {
            VF_CY = get(L, Tall.fVfY, int.class);
            VF_CX = get(L, Tall.fVfX, int.class);
            VF_CZ = get(L, Tall.fVfZ, int.class);
            VF_ARR = get(L, Tall.fVfArr, Object[].class);
            RC_POS = mh(L, Tall.mRcPos, Object.class, Object.class);
            RC_SETPOS = mh(L, Tall.mRcSetPos, void.class, Object.class, Object.class);
            RC_NEEDS = mh(L, Tall.mRcNeedsUpdate, void.class, Object.class, boolean.class);
            RC_IS_NEEDS = mh(L, Tall.mRcIsNeedsUpdate, boolean.class, Object.class);
            RC_TASK = get(L, Tall.fRcTask, Object.class);
            TASK_STATUS = get(L, Tall.fTaskStatus, Object.class);
            RC_COMPILED = get(L, Tall.fRcCompiled, Object.class);
            RC_SET_COMPILED = L.unreflectSetter(Tall.fRcCompiled).asType(MethodType.methodType(void.class, Object.class, Object.class));
            POS_X = mh(L, Tall.mPosX, int.class, Object.class);
            POS_Y = mh(L, Tall.mPosY, int.class, Object.class);
            POS_Z = mh(L, Tall.mPosZ, int.class, Object.class);
            POS_NEW = L.unreflectConstructor(Tall.kPos).asType(MethodType.methodType(Object.class, int.class, int.class, int.class));
            POS_OFFSET = mh(L, Tall.mPosOffset, Object.class, Object.class, Object.class, int.class);
            MC_INST = L.unreflectGetter(Tall.fMcInst).asType(MethodType.methodType(Object.class));
            MC_VIEW = get(L, Tall.fMcView, Object.class);
            ENT_Y = get(L, Tall.fPosY, double.class);
            MC_RG = get(L, Tall.fMcRG, Object.class);
            RG_VF = get(L, Tall.fRgVF, Object.class);
            Method vbo = Tall.mVboRegion;
            VBO = vbo == null ? null : mh(L, vbo, void.class, Object.class, Object.class);
            DUMMY = Tall.fDummy.get(null);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static MethodHandle get(MethodHandles.Lookup L, java.lang.reflect.Field f, Class<?> type) throws IllegalAccessException {
        return L.unreflectGetter(f).asType(MethodType.methodType(type, Object.class));
    }

    static MethodHandle mh(MethodHandles.Lookup L, Method m, Class<?> ret, Class<?>... args) throws IllegalAccessException {
        return L.unreflect(m).asType(MethodType.methodType(ret, args));
    }

    /** Дальность по вертикали из лаунчера (-Dmc189.vrd), 0 — как по горизонтали. */
    public static final int VRD = Integer.getInteger("mc189.vrd", 0);

    /** ViewFrustum.setCountChunksXYZ: слоёв по вертикали — по вертикальной дальности. */
    public static int countY(int renderDistance) {
        int rd = Math.max(2, Math.min(MAX_RD, VRD > 0 ? Math.min(VRD, renderDistance) : renderDistance));
        return Math.min(SECTIONS, rd * 2 + 1);
    }

    // ---------- отсечение пустого: диапазон высот с блоками по столбцам (сетка 256×256 по модулю) ----------

    static final int G = 256;
    static final int[] colX = new int[G * G], colZ = new int[G * G], colLo = new int[G * G], colHi = new int[G * G];
    static final boolean[] colHas = new boolean[G * G];
    /** включено только в высоком режиме (сервер прислал окно 2048) */
    static volatile boolean cull;
    /** секция камеры (клиентская) */
    static volatile int camSec = SECTIONS / 2;

    static int slot(int cx, int cz) {
        return (cx & (G - 1)) << 8 | (cz & (G - 1));
    }

    /**
     * Общий диапазон высот с блоками по всем загруженным столбцам: сколько столбцов начинается (кончается) на каждой
     * секции. Столбец без блоков или без данных пропускает обход видимости в этом диапазоне — иначе при крутом взгляде
     * вниз (обход идёт только «вперёд» и только внутри пирамиды взгляда) до земли под пустыми столбцами было не дойти.
     */
    static final int[] loCount = new int[SECTIONS], hiCount = new int[SECTIONS];
    static int globalLo = Integer.MAX_VALUE, globalHi = Integer.MIN_VALUE;

    static void count(int s, int d) {
        if (colHas[s] && colLo[s] <= colHi[s] && colLo[s] >= 0 && colHi[s] < SECTIONS) {
            loCount[colLo[s]] += d;
            hiCount[colHi[s]] += d;
        }
    }

    static void recountGlobal() {
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int i = 0; i < SECTIONS; i++) if (loCount[i] > 0) { lo = i; break; }
        for (int i = SECTIONS - 1; i >= 0; i--) if (hiCount[i] > 0) { hi = i; break; }
        globalLo = lo;
        globalHi = hi;
    }

    /** lo > hi — в столбце нет блоков */
    static void setRange(int cx, int cz, int lo, int hi) {
        int s = slot(cx, cz);
        count(s, -1);
        colX[s] = cx; colZ[s] = cz; colLo[s] = lo; colHi[s] = hi; colHas[s] = true;
        count(s, 1);
        recountGlobal();
    }

    /** Высоты столбца с блоками {lo, hi} (lo > hi — пустой); null — неизвестно. */
    static int[] range(int cx, int cz) {
        int s = slot(cx, cz);
        return colHas[s] && colX[s] == cx && colZ[s] == cz ? new int[] {colLo[s], colHi[s]} : null;
    }

    static void clearRange(int cx, int cz) {
        int s = slot(cx, cz);
        if (colHas[s] && colX[s] == cx && colZ[s] == cz) {
            count(s, -1);
            colHas[s] = false;
            recountGlobal();
        }
    }

    static void clearRanges() {
        java.util.Arrays.fill(colHas, false);
        java.util.Arrays.fill(loCount, 0);
        java.util.Arrays.fill(hiCount, 0);
        recountGlobal();
    }

    static void shiftRanges(int k) {
        java.util.Arrays.fill(loCount, 0);
        java.util.Arrays.fill(hiCount, 0);
        for (int s = 0; s < colHas.length; s++) {
            if (colHas[s] && colLo[s] <= colHi[s]) {
                colLo[s] -= k;
                colHi[s] -= k;
                count(s, 1);
            }
        }
        recountGlobal();
    }

    /** Заходить ли обходу видимости в секцию: между блоками столбца и камерой (±1); пустой столбец — в общем диапазоне. */
    static boolean allowed(int cx, int sec, int cz) {
        if (!cull) return true;
        int cam = camSec;
        int s = slot(cx, cz);
        boolean own = colHas[s] && colX[s] == cx && colZ[s] == cz && colLo[s] <= colHi[s];
        int lo = own ? colLo[s] : globalLo, hi = own ? colHi[s] : globalHi;
        if (lo > hi) return Math.abs(sec - cam) <= 1; // нигде нет блоков
        return sec >= Math.min(lo, cam) - 1 && sec <= Math.max(hi, cam) + 1;
    }

    static double cameraY() throws Throwable {
        Object e = MC_VIEW.invokeExact((Object) MC_INST.invokeExact());
        return e == null ? H / 2.0 : (double) ENT_Y.invokeExact(e);
    }

    /** как ViewFrustum.func_178157_a: позиция слоя index в кольце вокруг base */
    static int wrap(int base, int size, int index) {
        int i = index * 16;
        int j = i - base + size / 2;
        if (j < 0) j -= size - 1;
        return i - j / size * size;
    }

    /** Замена ViewFrustum.updateChunkPositions(x, z): кольцо по всем трём осям вокруг камеры. */
    public static void update(Object vf, double x, double z) throws Throwable {
        int cy = (int) VF_CY.invokeExact(vf), cx = (int) VF_CX.invokeExact(vf), cz = (int) VF_CZ.invokeExact(vf);
        Object[] arr = (Object[]) VF_ARR.invokeExact(vf);
        double cam = cameraY();
        camSec = ((int) Math.floor(cam)) >> 4;
        int bx = (int) Math.floor(x) - 8, bz = (int) Math.floor(z) - 8, by = (int) Math.floor(cam) - 8;
        int sx = cx * 16, sy = cy * 16, sz = cz * 16;
        boolean regions = VBO != null && Tall.optifineRegions();
        ringSync(arr, cx, cy, cz, false);
        ringVf = vf;
        ringX = x;
        ringZ = z;
        ringLo = cull && globalLo <= globalHi ? Math.min(globalLo, camSec) - 1 : Integer.MIN_VALUE;
        ringHi = cull && globalLo <= globalHi ? Math.max(globalHi, camSec) + 1 : Integer.MAX_VALUE;
        for (int l = 0; l < cx; l++) {
            int px = wrap(bx, sx, l);
            for (int n = 0; n < cz; n++) {
                int pz = wrap(bz, sz, n);
                for (int m = 0; m < cy; m++) {
                    int py = wrap(by, sy, m);
                    int idx = (n * cy + m) * cx + l;
                    Object rc = arr[idx];
                    Object p = RC_POS.invokeExact(rc);
                    int sec = py >> 4;
                    if (sec < ringLo || sec > ringHi) {
                        // сюда обход видимости не зайдёт (выше и ниже всех блоков): не переставлять — при дальности 16
                        // это 33 слоя вместо нескольких, дальний телепорт из-за них дёргал кадр
                        rpx[idx] = (int) POS_X.invokeExact(p); rpy[idx] = (int) POS_Y.invokeExact(p); rpz[idx] = (int) POS_Z.invokeExact(p);
                        continue;
                    }
                    rpx[idx] = px; rpy[idx] = py; rpz[idx] = pz;
                    if ((int) POS_X.invokeExact(p) != px || (int) POS_Y.invokeExact(p) != py || (int) POS_Z.invokeExact(p) != pz) {
                        RC_SETPOS.invokeExact(rc, (Object) POS_NEW.invokeExact(px, py, pz));
                        // старая геометрия — другого места: убрать и перестроить
                        RC_SET_COMPILED.invokeExact(rc, DUMMY);
                        RC_NEEDS.invokeExact(rc, true);
                        if (regions) VBO.invokeExact(vf, rc);
                    }
                }
            }
        }
    }

    /** для какого диапазона высот расставлено кольцо и вокруг чего */
    static int ringLo = Integer.MIN_VALUE, ringHi = Integer.MAX_VALUE;
    static Object ringVf;
    static double ringX, ringZ;

    /** Пришли столбцы выше или ниже прежних: расставить и эти слои кольца. */
    static void widen() throws Throwable {
        if (ringLo == Integer.MIN_VALUE || ringVf == null || ring == null) return;
        if (cull && globalLo > globalHi || cull && Math.min(globalLo, camSec) - 1 >= ringLo && Math.max(globalHi, camSec) + 1 <= ringHi) return;
        if ((Object[]) VF_ARR.invokeExact(ringVf) != ring) return; // кольцо уже другое — игра расставит сама
        update(ringVf, ringX, ringZ);
    }

    /** Замена ViewFrustum.getRenderChunk(pos): по модулю, как у игры (без строгой проверки — её ждёт OptiFine). */
    public static Object get(Object vf, Object pos) throws Throwable {
        int y = (int) POS_Y.invokeExact(pos);
        if (y < 0 || y >= H) return null;
        int cy = (int) VF_CY.invokeExact(vf), cx = (int) VF_CX.invokeExact(vf), cz = (int) VF_CZ.invokeExact(vf);
        int i = Math.floorMod(Math.floorDiv((int) POS_X.invokeExact(pos), 16), cx);
        int j = Math.floorMod(y >> 4, cy);
        int k = Math.floorMod(Math.floorDiv((int) POS_Z.invokeExact(pos), 16), cz);
        return ((Object[]) VF_ARR.invokeExact(vf))[(k * cy + j) * cx + i];
    }

    /** Кусок ровно в этой позиции или null — для обхода видимости. */
    public static Object validated(Object vf, Object pos) throws Throwable {
        Object rc = get(vf, pos);
        if (rc == null) return null;
        Object p = RC_POS.invokeExact(rc);
        if ((int) POS_Y.invokeExact(p) != (((int) POS_Y.invokeExact(pos)) & ~15)) return null;
        if ((int) POS_X.invokeExact(p) != (((int) POS_X.invokeExact(pos)) & ~15)) return null;
        int pz = (int) POS_Z.invokeExact(p);
        if (pz != (((int) POS_Z.invokeExact(pos)) & ~15)) return null;
        // пустое небо над блоками и пустота под ними не обходятся
        if (!allowed(((int) POS_X.invokeExact(p)) >> 4, ((int) POS_Y.invokeExact(p)) >> 4, pz >> 4)) return null;
        return rc;
    }

    // ---------- кэш кольца: объект → индекс, позиции по индексу (без вызовов в игру и без мусора) ----------

    static Object[] ring;
    static int rcx, rcy, rcz;
    static int[] rpx = new int[0], rpy = new int[0], rpz = new int[0];
    static final java.util.IdentityHashMap<Object, Integer> ringIdx = new java.util.IdentityHashMap<Object, Integer>();
    /** EnumFacing: DOWN, UP, NORTH(-z), SOUTH(+z), WEST(-x), EAST(+x) */
    static final int[] FX = {0, 0, 0, 0, -1, 1}, FY = {-1, 1, 0, 0, 0, 0}, FZ = {0, 0, -1, 1, 0, 0};

    static void ringSync(Object[] arr, int cx, int cy, int cz, boolean force) {
        if (!force && arr == ring && ringIdx.size() == arr.length) return;
        ringIdx.clear();
        for (int i = 0; i < arr.length; i++) ringIdx.put(arr[i], i);
        ring = arr;
        rcx = cx; rcy = cy; rcz = cz;
        if (rpx.length != arr.length) {
            rpx = new int[arr.length]; rpy = new int[arr.length]; rpz = new int[arr.length];
        }
    }

    /** Замена RenderChunk.getRenderChunkNeighbour (OptiFine): сосед по индексу кольца, позиция проверяется. */
    public static Object neighbour(Object rc, Object facing) throws Throwable {
        Integer at = ring == null ? null : ringIdx.get(rc);
        if (at != null) {
            int i = at, cx = rcx, cy = rcy, cz = rcz;
            int x = i % cx, y = (i / cx) % cy, z = i / (cx * cy);
            int f = ((Enum<?>) facing).ordinal();
            int ex = rpx[i] + 16 * FX[f], ey = rpy[i] + 16 * FY[f], ez = rpz[i] + 16 * FZ[f];
            if (ey < 0 || ey >= H) return null;
            int j = (Math.floorMod(z + FZ[f], cz) * cy + Math.floorMod(y + FY[f], cy)) * cx + Math.floorMod(x + FX[f], cx);
            if (rpx[j] != ex || rpy[j] != ey || rpz[j] != ez) return null;
            if (!allowed(ex >> 4, ey >> 4, ez >> 4)) return null;
            return ring[j];
        }
        Object np = POS_OFFSET.invokeExact((Object) RC_POS.invokeExact(rc), facing, 16);
        Object vf = RG_VF.invokeExact((Object) MC_RG.invokeExact((Object) MC_INST.invokeExact()));
        return validated(vf, np);
    }

    /**
     * Сдвиг окна на k секций (клиентские Y уменьшаются на 16k): куски переезжают по кольцу вместе
     * с содержимым, геометрия сохраняется (она хранится от угла куска; setPosition её сбрасывает — возвращаем).
     * Возвращает {сохранено, в перестройку, очищено}.
     */
    static int[] shiftRing(Object vf, int k, boolean regions) throws Throwable {
        int cy = (int) VF_CY.invokeExact(vf), cx = (int) VF_CX.invokeExact(vf), cz = (int) VF_CZ.invokeExact(vf);
        Object[] arr = (Object[]) VF_ARR.invokeExact(vf);
        int dy = -16 * k, reused = 0, rebuilt = 0, cleared = 0;
        Object[] col = new Object[cy];
        ringSync(arr, cx, cy, cz, false);
        for (int n = 0; n < cz; n++) {
            for (int l = 0; l < cx; l++) {
                for (int m = 0; m < cy; m++) col[m] = arr[(n * cy + m) * cx + l];
                for (int m = 0; m < cy; m++) {
                    Object rc = col[Math.floorMod(m + k, cy)];
                    arr[(n * cy + m) * cx + l] = rc;
                    Object p = RC_POS.invokeExact(rc);
                    int ny = (int) POS_Y.invokeExact(p) + dy;
                    // setPosition отменяет начатую перестройку — запомнить, что кусок её ждал. Задача построенного
                    // куска остаётся в поле со статусом DONE: ждёт только задача не в DONE (раньше любая не-null
                    // задача считалась ждущей — и каждый построенный кусок после сдвига оставался пустым)
                    Object old = (Object) RC_COMPILED.invokeExact(rc);
                    Object task = (Object) RC_TASK.invokeExact(rc);
                    boolean redo = (boolean) RC_IS_NEEDS.invokeExact(rc) || old == DUMMY
                            || task != null && ((Enum<?>) (Object) TASK_STATUS.invokeExact(task)).ordinal() != DONE;
                    int ox = (int) POS_X.invokeExact(p), oz = (int) POS_Z.invokeExact(p);
                    // setPosition (игра и OptiFine) начинает со stopCompileTask: compiledChunk = DUMMY. DUMMY пуст и
                    // «непрозрачен» для обхода видимости — без возврата готовой геометрии после сдвига исчезал весь
                    // построенный рельеф (и всё за ним), пока что-то не пометит кусок (9 дек: «пропадают чанки на высоте»)
                    RC_SETPOS.invokeExact(rc, (Object) POS_NEW.invokeExact(ox, ny, oz));
                    int idx = (n * cy + m) * cx + l;
                    rpx[idx] = ox; rpy[idx] = ny; rpz[idx] = oz;
                    if (ny < 0 || ny >= H) {
                        RC_SET_COMPILED.invokeExact(rc, DUMMY);
                        RC_NEEDS.invokeExact(rc, true);
                        cleared++;
                    } else if (regions) {
                        RC_NEEDS.invokeExact(rc, true); // регионы OptiFine хранят геометрию по абсолютной высоте
                        rebuilt++;
                    } else {
                        // геометрия хранится от угла куска — годна; ждавший перестройки кусок показывает старую,
                        // пока не построится новая (DUMMY закрыл бы обход видимости и всё за куском)
                        if (old != DUMMY) RC_SET_COMPILED.invokeExact(rc, old);
                        if (redo) {
                            RC_NEEDS.invokeExact(rc, true);
                            rebuilt++;
                        } else {
                            reused++;
                        }
                    }
                }
            }
        }
        ringSync(arr, cx, cy, cz, true); // объекты переставлены — индексы заново (позиции уже записаны)
        return new int[] {reused, rebuilt, cleared};
    }

    private TallView() {}
}
