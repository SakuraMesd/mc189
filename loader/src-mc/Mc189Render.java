import mc189.render.Backend;
import mc189.render.BuildResult;
import mc189.render.ChunkBuilder;
import mc189.render.OcclusionCuller;
import mc189.render.RenderSection;
import mc189.render.RenderSectionManager;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Свой рендерер, этапы R1–R2 (docs/RENDERER.md, RENDERER-R2.md): сюда ведут вставки TallTransformer.patchRenderer в RenderGlobal (bfr),
 * только когда включён Render.active (галочка в лаунчере, без OptiFine). Менеджер секций и обход видимости — в
 * mc189.render (перенос из Celeritas, LGPL-3.0); здесь — связь с игрой 1.8.9: снимок мира (RegionRenderCache),
 * сборка (Mc189Mesher), состояние GL слоя как у RenderGlobal/VboRenderList, список renderInfos для renderEntities
 * (существа и блоки с содержимым в видимых секциях рисует игра), профайлер.
 *
 * Имена 1.8.9: bfr RenderGlobal, bht RenderChunk, bfr$a ContainerLocalRenderInformation, bhq CompiledChunk,
 * bic Frustum, bia ICamera, pk Entity, ave Minecraft, avh GameSettings, bqs OpenGlHelper, bfl GlStateManager.
 */
public class Mc189Render implements Backend, mc189.loader.Render.Listener {
    static volatile Mc189Render INSTANCE;

    static final Field F_INFOS, F_DIRTY, F_RD, F_WORLD, F_RC_POS;
    static final Constructor<?> K_INFO;
    /** типы параметров K_INFO (getParameterTypes копирует массив при каждом вызове) */
    static final Class<?>[] K_INFO_TYPES;
    static final Object UNSAFE;
    static final java.lang.reflect.Method ALLOC;

    static {
        try {
            F_INFOS = field(bfr.class, "m");
            F_DIRTY = field(bfr.class, "ac");
            F_RD = field(bfr.class, "P");
            F_WORLD = field(bfr.class, "k");
            F_RC_POS = field(bht.class, "f");
            Class<?> info = Class.forName("bfr$a", false, bfr.class.getClassLoader());
            // у игры (bfr, bht, cq, int, bfr$1); у OptiFine свой вид — берём любой с RenderChunk внутри
            Constructor<?> k = null;
            for (Constructor<?> c : info.getDeclaredConstructors()) {
                for (Class<?> t : c.getParameterTypes()) if (t == bht.class && (k == null || c.isSynthetic())) k = c;
            }
            if (k == null) throw new NoSuchMethodException("bfr$a(bht…)");
            k.setAccessible(true);
            K_INFO = k;
            K_INFO_TYPES = k.getParameterTypes();
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            UNSAFE = uf.get(null);
            ALLOC = uc.getMethod("allocateInstance", Class.class);
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    static Field field(Class<?> c, String n) throws NoSuchFieldException {
        Field f = c.getDeclaredField(n);
        f.setAccessible(true);
        return f;
    }

    final bfr rg;
    adm world;
    RenderSectionManager mgr;
    /** renderInfos игры: вид на mgr.visible без копирования (заглушка секции создаётся при первом обращении) */
    final List<Object> infos = new InfosView();

    final class InfosView extends java.util.AbstractList<Object> implements java.util.RandomAccess {
        public int size() {
            RenderSectionManager m = mgr;
            return m == null ? 0 : m.visible.size();
        }

        public Object get(int i) {
            RenderSection s = mgr.visible.get(i);
            Object info = s.gameInfo;
            return info != null ? info : proxy(s).info;
        }

        /** игра свой список не чистит (setupTerrain заменён), но на всякий случай — не падать */
        public void clear() {
        }
    }
    /** текущая пирамида игры (setupTerrain) */
    bia camera;
    final OcclusionCuller.Frustum frustum = new OcclusionCuller.Frustum() {
        public boolean isBoxVisible(double x1, double y1, double z1, double x2, double y2, double z2) {
            bia c = camera;
            if (c == null) return true;
            if (c instanceof bic) return ((bic) c).b(x1, y1, z1, x2, y2, z2);
            return c.a(new aug(x1, y1, z1, x2, y2, z2));
        }

        /** плоскости ClippingHelper игры и сдвиг Frustum — для проверки блоками секций (только ровно bic игры) */
        public boolean planes(double[] out) {
            bia c = camera;
            if (c == null || c.getClass() != bic.class || F_BIC_HELPER == null) return false;
            try {
                Object h = F_BIC_HELPER.get(c);
                if (h == null || (h.getClass() != bid.class && h.getClass() != bib.class)) return false; // bib — ClippingHelperImpl игры
                float[][] f = ((bid) h).a;
                for (int p = 0; p < 6; p++) {
                    for (int k = 0; k < 4; k++) out[p * 4 + k] = f[p][k];
                }
                out[24] = F_BIC_X.getDouble(c);
                out[25] = F_BIC_Y.getDouble(c);
                out[26] = F_BIC_Z.getDouble(c);
                return true;
            } catch (Exception e) {
                return false;
            }
        }
    };
    /** поля bic (ClippingHelper и сдвиг камеры); null — не нашлись (тогда проверка по секции, как раньше) */
    static final Field F_BIC_HELPER, F_BIC_X, F_BIC_Y, F_BIC_Z;

    static {
        Field h = null, x = null, y = null, z = null;
        try {
            h = bic.class.getDeclaredField("a");
            x = bic.class.getDeclaredField("b");
            y = bic.class.getDeclaredField("c");
            z = bic.class.getDeclaredField("d");
            if (h.getType() != bid.class || x.getType() != double.class || y.getType() != double.class || z.getType() != double.class) {
                throw new NoSuchFieldException("bic");
            }
            h.setAccessible(true);
            x.setAccessible(true);
            y.setAccessible(true);
            z.setAccessible(true);
        } catch (Exception e) {
            h = x = y = z = null;
        }
        F_BIC_HELPER = h;
        F_BIC_X = x;
        F_BIC_Y = y;
        F_BIC_Z = z;
    }
    /** камера последнего кадра: ноги (для сдвига секций) и глаз */
    double camX, camY, camZ, eyeX, eyeY, eyeZ;

    protected Mc189Render(bfr rg) {
        this.rg = rg;
    }

    static Mc189Render of(bfr rg) {
        Mc189Render r = INSTANCE;
        if (r == null || r.rg != rg) {
            if (r != null) r.release();
            r = new Mc189Render(rg);
            INSTANCE = r;
            mc189.loader.Render.listener = r;
        }
        return r;
    }

    // ================================================================ вставки в RenderGlobal

    /** Конец loadRenderers (настройки графики, дальность, новый мир): всё заново. */
    public static void loadRenderers(bfr rg) {
        try {
            Mc189Render r = of(rg);
            r.reload((adm) F_WORLD.get(rg), ave.A().t.c);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    /** Конец setWorldAndLoadRenderers: мир выгружен — освободить секции и VBO. */
    public static void worldChanged(bfr rg) {
        try {
            if (F_WORLD.get(rg) == null) of(rg).release();
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    public static void setupTerrain(bfr rg, pk view, double pt, bia camera, int frame, boolean spectator) {
        ave mc = ave.A();
        try {
            if (mc.t.c != F_RD.getInt(rg)) rg.a(); // дальность сменилась — как у игры
            Mc189Render r = of(rg);
            if (r.mgr == null) r.reload((adm) F_WORLD.get(rg), mc.t.c);
            if (r.mgr == null) return;
            boolean dirty = F_DIRTY.getBoolean(rg);
            if (dirty) F_DIRTY.setBoolean(rg, false);
            r.camera = camera;
            r.updateCamera(view, pt);
            boolean occlusion = true;
            if (spectator) { // наблюдатель внутри блока — видно всё (как у игры)
                afh b = r.world.p(new cj(r.eyeX, r.eyeY, r.eyeZ)).c();
                if (b.c()) occlusion = false;
            }
            r.mgr.setupTerrain(r.eyeX, r.eyeY, r.eyeZ, view.y, view.z, r.frustum, occlusion, dirty);
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    public static int renderLayer(bfr rg, adf layer, double pt, int pass, pk view) {
        avc.a(); // RenderHelper.disableStandardItemLighting — как в начале renderBlockLayer игры
        Mc189Render r = of(rg);
        if (r.mgr == null) return 0;
        r.updateCamera(view, pt);
        return r.mgr.render(layer.ordinal(), r.camX, r.camY, r.camZ, r.eyeX, r.eyeY, r.eyeZ);
    }

    public static void markBlocks(bfr rg, int x1, int y1, int z1, int x2, int y2, int z2) {
        Mc189Render r = of(rg);
        if (r.mgr != null) r.mgr.markBlocks(x1, y1, z1, x2, y2, z2);
    }

    public static void updateChunks(bfr rg, long finishNs) {
        Mc189Render r = of(rg);
        if (r.mgr == null) return;
        r.mgr.updateChunks(finishNs);
    }

    // ================================================================ своё

    void updateCamera(pk view, double pt) {
        camX = view.P + (view.s - view.P) * pt;
        camY = view.Q + (view.t - view.Q) * pt;
        camZ = view.R + (view.u - view.R) * pt;
        eyeX = camX;
        eyeY = camY + view.aS();
        eyeZ = camZ;
    }

    /** Новый менеджер под мир и дальность (старый — освободить). */
    void reload(adm w, int renderDistance) throws IllegalAccessException {
        release();
        world = w;
        if (w == null) return;
        int cy = mc189.loader.TallView.countY(renderDistance);
        int vr = Math.max(1, (cy - 1) / 2);
        if (cy >= RenderSectionManager.WORLD_SECTIONS) vr = RenderSectionManager.WORLD_SECTIONS / 2;
        mgr = new RenderSectionManager(this, renderDistance, vr, ChunkBuilder.optimalThreadCount());
        mgr.filter = new RenderSectionManager.EnterFilter() {
            public boolean allowed(int x, int y, int z, int camY) {
                return mc189.loader.TallView.allowedFor(x, y, z, camY);
            }
        };
        if (rg != null && F_INFOS.get(rg) != infos) F_INFOS.set(rg, infos);
        System.out.println("[render] R2: секций " + mgr.sectionCount() + " (" + mgr.rx + "×" + mgr.ry + "×" + mgr.rz + "), потоков сборки " + mgr.threads());
    }

    void release() {
        if (mgr != null) mgr.destroy();
        mgr = null;
    }

    // ---------------------------------------------------------------- Backend

    public Object newContext() {
        return new Mc189Mesher.Ctx();
    }

    public Object snapshot(RenderSection s) {
        bff c = Mc189Mesher.snapshot(world, s.x << 4, s.y << 4, s.z << 4);
        return c == null ? EMPTY : c;
    }

    /** Чанки для проверки пустоты (только главный поток); непустой секции уходит копия. */
    final amy[] gatherBuf = new amy[9];

    /** Источник снимка для потока сборки: мир и чанки области, найденные здесь (главный поток). */
    static final class Deferred {
        final adm world;
        final amy[] chunks;

        Deferred(adm world, amy[] chunks) {
            this.world = world;
            this.chunks = chunks;
        }
    }

    public Object deferredSource(RenderSection s) {
        amy[] b = gatherBuf;
        boolean any = Mc189Mesher.gather(world, s.x << 4, s.y << 4, s.z << 4, b);
        Object r = any ? new Deferred(world, b.clone()) : EMPTY;
        java.util.Arrays.fill(b, null); // не держать чанки
        return r;
    }

    public BuildResult build(Object snapshot, int x, int y, int z, Object ctx, float cx, float cy, float cz) {
        if (snapshot instanceof Deferred) { // снимок в потоке сборки (как rebuildChunk игры), чанки — из главного
            Deferred d = (Deferred) snapshot;
            snapshot = Mc189Mesher.snapshot(d.world, d.chunks, x << 4, y << 4, z << 4);
            if (snapshot == null) return new BuildResult(); // опустела, пока ждала: пустая (как applyEmpty)
        }
        return Mc189Mesher.build((adq) snapshot, x << 4, y << 4, z << 4, (Mc189Mesher.Ctx) ctx, cx, cy, cz);
    }

    public BuildResult resort(Object state, int x, int y, int z, Object ctx, float cx, float cy, float cz) {
        return Mc189Mesher.resort((bfd.a) state, x << 4, y << 4, z << 4, (Mc189Mesher.Ctx) ctx, cx, cy, cz);
    }

    /** Заглушка секции для renderInfos игры: RenderChunk без GL (позиция + CompiledChunk с блоками-содержимым). */
    static final class Proxy {
        bht chunk;
        Object info;
        List<akw> globals = Collections.emptyList();
    }

    Proxy proxy(RenderSection s) {
        Proxy p = (Proxy) s.extra;
        if (p == null) {
            p = new Proxy();
            try {
                p.chunk = (bht) ALLOC.invoke(UNSAFE, bht.class);
                F_RC_POS.set(p.chunk, new cj(s.x << 4, s.y << 4, s.z << 4));
                p.chunk.b = bhq.a;
                Class<?>[] ts = K_INFO_TYPES;
                Object[] args = new Object[ts.length];
                for (int i = 0; i < ts.length; i++) {
                    if (ts[i] == bfr.class) args[i] = rg;
                    else if (ts[i] == bht.class) args[i] = p.chunk;
                    else if (ts[i] == int.class) args[i] = 0;
                }
                p.info = K_INFO.newInstance(args);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            s.extra = p;
            s.gameInfo = p.info;
        }
        return p;
    }

    public void applyExtras(RenderSection s, Object extras) {
        Mc189Mesher.Extras ex = (Mc189Mesher.Extras) extras;
        Proxy p = (Proxy) s.extra;
        if (p == null && (ex == null || ex.tiles.isEmpty())) return;
        p = proxy(s);
        if (ex == null || ex.tiles.isEmpty()) {
            p.chunk.b = bhq.a;
        } else {
            bhq c = new bhq();
            for (akw te : ex.tiles) c.a(te);
            p.chunk.b = c;
        }
        List<akw> now = ex == null ? Collections.<akw>emptyList() : ex.globals;
        if (!p.globals.isEmpty() || !now.isEmpty()) {
            List<akw> removed = new ArrayList<akw>(p.globals);
            removed.removeAll(now);
            List<akw> added = new ArrayList<akw>(now);
            added.removeAll(p.globals);
            if (rg != null) rg.a(removed, added); // updateTileEntities
            p.globals = new ArrayList<akw>(now);
        }
    }

    public void clearExtras(RenderSection s) {
        Proxy p = (Proxy) s.extra;
        if (p == null) return;
        p.chunk.b = bhq.a;
        if (!p.globals.isEmpty() && rg != null) rg.a(p.globals, Collections.<akw>emptyList());
        p.globals = Collections.emptyList();
    }

    public void positionChanged(RenderSection s) {
        Proxy p = (Proxy) s.extra;
        if (p == null) return;
        try {
            F_RC_POS.set(p.chunk, new cj(s.x << 4, s.y << 4, s.z << 4));
        } catch (IllegalAccessException e) {
            throw new RuntimeException(e);
        }
    }

    /** renderInfos игры = видимые секции (renderEntities рисует существ и блоки-содержимое по нему): infos — вид на visible, копировать нечего. */
    public void visibleChanged(List<RenderSection> visible) {
    }

    /** Как RenderGlobal.renderBlockLayer(adf) игры при VBO: световая карта и клиентские массивы. */
    public void beginLayer(int layer) {
        lightmap(true);
        org.lwjgl.opengl.GL11.glEnableClientState(org.lwjgl.opengl.GL11.GL_VERTEX_ARRAY);
        bqs.l(bqs.q);
        org.lwjgl.opengl.GL11.glEnableClientState(org.lwjgl.opengl.GL11.GL_TEXTURE_COORD_ARRAY);
        bqs.l(bqs.r);
        org.lwjgl.opengl.GL11.glEnableClientState(org.lwjgl.opengl.GL11.GL_TEXTURE_COORD_ARRAY);
        bqs.l(bqs.q);
        org.lwjgl.opengl.GL11.glEnableClientState(org.lwjgl.opengl.GL11.GL_COLOR_ARRAY);
    }

    /** VboRenderList.setupArrayPointers: формат BLOCK — позиция 3f, цвет 4ub, текстура 2f, свет 2s (28 байт). */
    public void setupPointers() {
        org.lwjgl.opengl.GL11.glVertexPointer(3, org.lwjgl.opengl.GL11.GL_FLOAT, 28, 0L);
        org.lwjgl.opengl.GL11.glColorPointer(4, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, 28, 12L);
        org.lwjgl.opengl.GL11.glTexCoordPointer(2, org.lwjgl.opengl.GL11.GL_FLOAT, 28, 16L);
        bqs.l(bqs.r);
        org.lwjgl.opengl.GL11.glTexCoordPointer(2, org.lwjgl.opengl.GL11.GL_SHORT, 28, 24L);
        bqs.l(bqs.q);
    }

    public void endLayer(int layer) {
        org.lwjgl.opengl.GL11.glDisableClientState(org.lwjgl.opengl.GL11.GL_VERTEX_ARRAY);
        bqs.l(bqs.q);
        org.lwjgl.opengl.GL11.glDisableClientState(org.lwjgl.opengl.GL11.GL_TEXTURE_COORD_ARRAY);
        bqs.l(bqs.r);
        org.lwjgl.opengl.GL11.glDisableClientState(org.lwjgl.opengl.GL11.GL_TEXTURE_COORD_ARRAY);
        bqs.l(bqs.q);
        org.lwjgl.opengl.GL11.glDisableClientState(org.lwjgl.opengl.GL11.GL_COLOR_ARRAY);
        bfl.G(); // resetColor: цвет менялся массивом
        lightmap(false);
    }

    /** Световая карта игры (EntityRenderer.enableLightmap/disableLightmap); проверка без окна подменяет. */
    protected void lightmap(boolean on) {
        bfk er = ave.A().o;
        if (er == null) return;
        if (on) er.i();
        else er.h();
    }

    public void profiler(int op, String name) {
        ave mc = ave.A();
        nt p = mc == null ? null : mc.A;
        if (p == null) return;
        if (op == PROF_START) p.a(name);
        else if (op == PROF_END_START) p.c(name);
        else p.b();
    }

    // ---------------------------------------------------------------- Render.Listener

    public void shift(int k) {
        if (mgr != null) mgr.shift(k);
    }

    public String status() {
        return mgr == null ? "R2 NO WORLD" : mgr.status();
    }

    public String report() {
        return mgr == null ? "нет мира" : mgr.status();
    }
}
