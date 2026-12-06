/**
 * Блок с моделью из Blockbench: повёрнут лицом к игроку (как Mc189Facing), сквозь него видно соседей, свет проходит.
 * Геометрию рисует запечённая модель (Mc189BakedModel, в сетке чанка), здесь — только рамка для столкновений и выделения:
 * часть модели внутри своей клетки (свисающее за клетку — декор без столкновений).
 */
public class Mc189Model extends Mc189Facing {
    /** рамка при взгляде модели на север, доли блока: x1 y1 z1 x2 y2 z2 */
    float[] box = {0f, 0f, 0f, 1f, 1f, 1f};

    public Mc189Model(arm m) {
        super(m);
    }

    public void setBox(float[] b) {
        box = b;
        a(b[0], b[1], b[2], b[3], b[4], b[5]);
    }

    public Mc189Block setup(boolean opaque, int layer, int tint, boolean glassy) {
        // слой — CUTOUT_MIPPED; с -Dmc189.bb.solid=1 Blocks берёт слой из mc189_bb/<id>.json (setLayer)
        super.setup(false, 1, tint, false);
        this.s = 0; // свет проходит
        return this;
    }

    /** -Dmc189.bb.solid=1: слой модели по тексёлям под её гранями (bbmodel_to_blocks.py): 0 SOLID, 1 CUTOUT_MIPPED */
    public void setLayer(int l) { layer = l; }

    public boolean d() { return false; } // isFullCube

    /**
     * -Dmc189.bb.edgecull=1 (BBModels.edges): прямоугольники граней на краю клетки — [поворот: север, восток, юг, запад]
     * [сторона EnumFacing][грань] = {a0, b0, a1, b1}; null — выкл. (как раньше).
     */
    float[][][][] edges;

    public void setEdges(float[][][][] e) { edges = e; }

    /**
     * shouldSideBeRendered (p — соседняя клетка): только для граней модели на краю клетки — за непрозрачным соседом не видно.
     * С edges (-Dmc189.bb.edgecull=1) — и за соседней моделью, если её грани на обратной стороне закрывают каждую нашу.
     */
    public boolean a(adq w, cj p, cq side) {
        alz n = w.p(p);
        if (n.c().c()) return false;
        if (edges != null && n.c() instanceof Mc189Model) {
            float[][][][] o = ((Mc189Model) n.c()).edges;
            if (o != null) {
                float[][] mine = edges[turn(w.p(p.a(side.d())))][side.a()];
                float[][] theirs = o[turn(n)][side.d().a()];
                if (mine != null && theirs != null && covered(mine, theirs)) return false;
            }
        }
        return true;
    }

    /**
     * -Dmc189.bb.lod=1 (BBModels.lodModels): [поворот: север, восток, юг, запад][главное, мелочь, только вдали] — boq
     * (Mc189BakedModel); null — выкл. Берёт только Mc189Mesher (R2).
     */
    public Object[][] lod;

    public void setLod(Object[][] l) { lod = l; }

    /** поворот модели в состоянии s: север 0, восток 1, юг 2, запад 3 (как BBModels.FACINGS) */
    int turn(alz s) {
        if (!(s.c() instanceof Mc189Model)) return 0;
        cq f = (cq) s.b(FACING);
        return f == cq.f ? 1 : f == cq.d ? 2 : f == cq.e ? 3 : 0;
    }

    /** каждый прямоугольник из mine целиком внутри одного из theirs */
    static boolean covered(float[][] mine, float[][] theirs) {
        final float e = 1e-4f;
        for (float[] m : mine) {
            boolean in = false;
            for (float[] t : theirs)
                if (t[0] <= m[0] + e && t[1] <= m[1] + e && t[2] >= m[2] - e && t[3] >= m[3] - e) { in = true; break; }
            if (!in) return false;
        }
        return true;
    }

    /** рамка под поворот: север 0°, восток 90°, юг 180°, запад 270° (по часовой сверху) */
    void bounds(alz s) {
        cq f = s.c() == this ? (cq) s.b(FACING) : cq.c;
        float x1 = box[0], z1 = box[2], x2 = box[3], z2 = box[5];
        float ax, az, bx, bz;
        if (f == cq.f) { ax = 1 - z2; bx = 1 - z1; az = x1; bz = x2; }           // восток: (x,z) → (1−z, x)
        else if (f == cq.d) { ax = 1 - x2; bx = 1 - x1; az = 1 - z2; bz = 1 - z1; } // юг
        else if (f == cq.e) { ax = z1; bx = z2; az = 1 - x2; bz = 1 - x1; }     // запад: (x,z) → (z, 1−x)
        else { ax = x1; bx = x2; az = z1; bz = z2; }
        a(ax, box[1], az, bx, box[4], bz);
    }

    public void a(adq w, cj p) { bounds(w.p(p)); } // setBlockBoundsBasedOnState

    public void j() { a(box[0], box[1], box[2], box[3], box[4], box[5]); } // setBlockBoundsForItemRender

    public void a(adm w, cj p, alz s, aug b, java.util.List list, pk e) { // addCollisionBoxesToList
        bounds(s);
        super.a(w, p, s, b, list, e);
    }
}
