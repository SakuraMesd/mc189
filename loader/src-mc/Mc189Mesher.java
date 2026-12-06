/**
 * Сборка секции для своего рендерера (docs/RENDERER.md, R1) — ровно как RenderChunk.rebuildChunk 1.8.9 (bht.b):
 * блоки секции по порядку BlockPos.getAllInBoxMutable, BlockRendererDispatcher.renderBlock (bgd) в WorldRenderer слоя
 * (вершины от угла секции: setTranslation −угол), VisGraph по непрозрачным, блоки с отрисовщиком (TESR) — в список,
 * прозрачный слой сортируется от камеры. R2: квады остальных слоёв раскладываются по сторонам (FaceGroups). Вставки в BlockModelRenderer (Light.addQuadBlock) работают как у игры.
 * Потокобезопасно в той же мере, что сборка игры (она тоже идёт в потоках ChunkRenderWorker).
 *
 * Имена 1.8.9: bff RegionRenderCache, adq IBlockAccess, bfd WorldRenderer, bms.a DefaultVertexFormats.BLOCK,
 * bhw VisGraph, bhx SetVisibility, bhc TileEntityRendererDispatcher, bhd TileEntitySpecialRenderer, akw TileEntity.
 */
public final class Mc189Mesher {
    static final adf[] LAYERS = adf.values();
    static final cq[] FACINGS = cq.values();

    /** Буферы одной сборки (по WorldRenderer на слой). */
    public static final class Ctx {
        final bfd[] buf = new bfd[LAYERS.length];

        /** -Dmc189.bb.lod=1: куски моделей в буфере слоя — тройки {первая вершина, конец, класс FaceGroups.LOD_*} */
        final int[][] lod = new int[LAYERS.length][];
        final int[] lodN = new int[LAYERS.length];

        /** -Dmc189.bb.rebuild=1: моделей Blockbench в сборке */
        int models;

        public Ctx() {
            for (int i = 0; i < buf.length; i++) buf[i] = new bfd(i == 0 ? 262144 : 65536); // в int; растут сами
        }

        void mark(int j, int from, int to, int cls) {
            if (to <= from) return;
            int[] a = lod[j];
            if (a == null) a = lod[j] = new int[48];
            else if (lodN[j] + 3 > a.length) a = lod[j] = java.util.Arrays.copyOf(a, a.length * 2);
            a[lodN[j]++] = from;
            a[lodN[j]++] = to;
            a[lodN[j]++] = cls;
        }
    }

    /** Блоки с содержимым секции: все (для renderEntities) и «глобальные» (рисуются всегда, как маяк). */
    public static final class Extras {
        public final java.util.List<akw> tiles = new java.util.ArrayList<akw>();
        public final java.util.List<akw> globals = new java.util.ArrayList<akw>();
    }

    /** Снимок мира для секции — как в RenderChunk.rebuildChunk; null, если в области нет блоков. */
    public static bff snapshot(adm world, int ox, int oy, int oz) {
        cj p = new cj(ox, oy, oz);
        bff c = new bff(world, p.a(-1, -1, -1), p.a(15, 15, 15).a(1, 1, 1), 1);
        return c.W() ? null : c;
    }

    /**
     * Без выделений: снимок {@link #snapshot} был бы пуст — та же проверка, что в конструкторе ChunkCache (adv):
     * чанки от (o−1)>>4 до (o+16)>>4, Chunk.getAreLevelsEmpty(oy−1, oy+16).
     */
    public static boolean isEmpty(adm world, int ox, int oy, int oz) {
        int x0 = (ox - 1) >> 4, x1 = (ox + 16) >> 4, z0 = (oz - 1) >> 4, z1 = (oz + 16) >> 4;
        for (int cx = x0; cx <= x1; cx++) {
            for (int cz = z0; cz <= z1; cz++) {
                amy c = world.a(cx, cz);
                if (c != null && !c.c(oy - 1, oy + 16)) return false;
            }
        }
        return true;
    }

    /**
     * Главный поток: чанки области секции (3×3 — ровно массив ChunkCache игры для bff(o−1, o+16, 1): чанки
     * (o−2)>>4…(o+17)>>4; у секции o кратно 16) в out[(cx−x0)*3 + (cz−z0)]; true — в области есть блоки
     * (проверка {@link #isEmpty}). Поиск чанка идёт в таблице мира (LongHashMap nq) — она не потокобезопасна,
     * поэтому только здесь, а не в потоке сборки.
     */
    public static boolean gather(adm world, int ox, int oy, int oz, amy[] out) {
        int x0 = (ox - 2) >> 4, z0 = (oz - 2) >> 4;
        if (x0 != (ox - 1) >> 4 || ((ox + 17) >> 4) != x0 + 2 || z0 != (oz - 1) >> 4 || ((oz + 17) >> 4) != z0 + 2)
            throw new IllegalArgumentException("секция не кратна 16: " + ox + "," + oz);
        boolean any = false;
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                amy c = world.a(x0 + i, z0 + j);
                out[i * 3 + j] = c;
                if (!any && c != null && !c.c(oy - 1, oy + 16)) any = true;
            }
        }
        return any;
    }

    /**
     * Поток сборки: снимок из чанков, найденных в главном потоке ({@link #gather}); null — область опустела.
     * Конструктор bff сам ищет чанки в мире (как rebuildChunk игры) — из чужого потока это гонка с перестройкой
     * таблицы чанков (пустой чанк вместо загруженного, ArrayIndexOutOfBounds), поэтому его массив чанков заменяется
     * найденными в главном потоке, а пустота считается заново по ним. Сбой поиска в конструкторе — повтор
     * (его итог всё равно заменяется).
     */
    public static bff snapshot(adm world, amy[] chunks, int ox, int oy, int oz) {
        cj p = new cj(ox, oy, oz);
        cj from = p.a(-1, -1, -1), to = p.a(15, 15, 15).a(1, 1, 1);
        bff c;
        for (int t = 0;; t++) {
            try {
                c = new bff(world, from, to, 1);
                break;
            } catch (RuntimeException e) {
                if (t >= 7) throw e;
            }
        }
        amy[][] a = c.c;
        boolean empty = true;
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                amy ch = chunks[i * 3 + j];
                a[i][j] = ch;
                if (empty && ch != null && !ch.c(oy - 1, oy + 16)) empty = false;
            }
        }
        c.d = empty;
        return empty ? null : c;
    }

    public static mc189.render.BuildResult build(adq cache, int ox, int oy, int oz, Ctx ctx, float cx, float cy, float cz) {
        mc189.render.BuildResult r = new mc189.render.BuildResult();
        Extras ex = new Extras();
        bhw vis = new bhw();
        boolean[] started = new boolean[LAYERS.length], used = new boolean[LAYERS.length];
        bgd disp = ave.A().ae();
        cj from = new cj(ox, oy, oz), to = from.a(15, 15, 15);
        if (mc189.render.FaceGroups.LOD) java.util.Arrays.fill(ctx.lodN, 0);
        ctx.models = 0;
        try {
            loop(cache, from, to, disp, vis, ex, ctx, started, used, ox, oy, oz);
        } catch (RuntimeException | Error e) {
            // буферы контекста вернуть в начальное состояние (иначе следующая сборка: «Already building!»)
            for (int j = 0; j < LAYERS.length; j++) if (started[j]) ctx.buf[j].e();
            throw e;
        }
        boolean[] done = new boolean[LAYERS.length];
        try {
            for (int j = 0; j < LAYERS.length; j++) {
                if (!started[j]) continue;
                bfd wr = ctx.buf[j];
                if (LAYERS[j] == adf.d && used[j]) {
                    wr.a(cx, cy, cz); // сортировка от камеры
                    r.translucentState = wr.a();
                }
                wr.e(); // finishDrawing: буфер от 0 до конца данных
                done[j] = true;
                if (used[j]) {
                    r.data[j] = wr.f();
                    r.vertices[j] = wr.h();
                    if (LAYERS[j] != adf.d) group(r, j, ctx);
                }
            }
        } catch (RuntimeException | Error e) {
            // ошибка при сортировке/завершении: незавершённые буферы закрыть, иначе контекст «Already building!»
            for (int j = 0; j < LAYERS.length; j++) {
                if (started[j] && !done[j]) {
                    try {
                        ctx.buf[j].e();
                    } catch (Throwable ignored) {
                    }
                }
            }
            throw e;
        }
        final bhx sv = vis.a();
        r.visibility = mc189.render.VisibilityEncoding.encode(new mc189.render.VisibilityEncoding.DataHolder() {
            public boolean canFaceSeeFace(int from, int to) {
                return sv.a(FACINGS[from], FACINGS[to]);
            }
        });
        r.extras = ex;
        r.models = ctx.models;
        return r;
    }

    /** R2: квады непрозрачного слоя — по группам сторон (FaceGroups), на месте в буфере контекста. */
    static void group(mc189.render.BuildResult r, int j, Ctx ctx) {
        r.groups[j] = new int[mc189.render.FaceGroups.STRIDE];
        r.planes[j] = new float[mc189.render.FaceGroups.PLANES];
        byte[] cls = null;
        if (mc189.render.FaceGroups.LOD && ctx.lodN[j] > 0) {
            // -Dmc189.bb.lod=1: класс каждого квада (0 — обычный, мелочь / только вдали — по кускам моделей)
            cls = new byte[r.vertices[j] / 4];
            int[] a = ctx.lod[j];
            for (int i = 0; i < ctx.lodN[j]; i += 3)
                java.util.Arrays.fill(cls, a[i] / 4, a[i + 1] / 4, (byte) a[i + 2]);
        }
        mc189.render.FaceGroups.sort(r.data[j], r.vertices[j], r.groups[j], r.planes[j], cls);
    }

    static void loop(adq cache, cj from, cj to, bgd disp, bhw vis, Extras ex, Ctx ctx, boolean[] started, boolean[] used, int ox, int oy, int oz) {
        for (cj.a p : cj.b(from, to)) {
            alz st = cache.p(p);
            afh b = st.c();
            if (b.c()) vis.a(p);
            if (b.z()) {
                akw te = cache.s(new cj(p));
                bhd<akw> tesr = bhc.a.b(te);
                if (te != null && tesr != null) {
                    ex.tiles.add(te);
                    if (tesr.a()) ex.globals.add(te);
                }
            }
            if (b.b() != -1) {
                if (mc189.render.ModelRebuilds.ON && b instanceof Mc189Model) ctx.models++;
                int j = b.m().ordinal();
                bfd wr = ctx.buf[j];
                if (!started[j]) {
                    started[j] = true;
                    wr.a(7, bms.a);
                    wr.c((double) -ox, (double) -oy, (double) -oz);
                }
                Object[][] lod;
                if (mc189.render.FaceGroups.LOD && b instanceof Mc189Model && (lod = ((Mc189Model) b).lod) != null && b.b() == 3) {
                    // -Dmc189.bb.lod=1: модель — тремя частями (главное, мелочь, только вдали), куски помечаются для FaceGroups
                    Object[] m = lod[((Mc189Model) b).turn(st)];
                    bgf mr = disp.b();
                    used[j] |= mr.a(cache, (boq) m[0], st, p, wr);
                    int v1 = wr.h();
                    used[j] |= mr.a(cache, (boq) m[1], st, p, wr);
                    int v2 = wr.h();
                    used[j] |= mr.a(cache, (boq) m[2], st, p, wr);
                    ctx.mark(j, v1, v2, mc189.render.FaceGroups.LOD_DETAIL);
                    ctx.mark(j, v2, wr.h(), mc189.render.FaceGroups.LOD_FAR);
                    continue;
                }
                used[j] |= disp.a(st, p, cache, wr);
            }
        }
    }

    /** Пересортировка прозрачного — как RenderChunk.resortTransparency. */
    public static mc189.render.BuildResult resort(bfd.a state, int ox, int oy, int oz, Ctx ctx, float cx, float cy, float cz) {
        mc189.render.BuildResult r = new mc189.render.BuildResult();
        r.sortOnly = true;
        bfd wr = ctx.buf[adf.d.ordinal()];
        wr.a(7, bms.a);
        wr.c((double) -ox, (double) -oy, (double) -oz);
        try {
            wr.a(state);
            wr.a(cx, cy, cz);
            r.translucentState = wr.a();
        } finally {
            wr.e();
        }
        r.data[3] = wr.f();
        r.vertices[3] = wr.h();
        return r;
    }

    private Mc189Mesher() {}
}
