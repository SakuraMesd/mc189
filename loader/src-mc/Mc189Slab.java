/** Полублок одним блоком: meta 0 — низ, 1 — верх, 2 — двойной (сервер собирает двойной, когда кладут на половинку). */
public class Mc189Slab extends Mc189Block {
    public static final amm TYPE = amm.a("type", Mc189SlabType.class);

    public Mc189Slab(arm m) {
        super(m);
        j(P().b().a(TYPE, Mc189SlabType.BOTTOM));
        a(0f, 0f, 0f, 1f, 0.5f, 1f);
    }

    public Mc189Block setup(boolean opaque, int layer, int tint, boolean glassy) {
        super.setup(false, layer, tint, glassy);
        this.s = 255;    // как у полублоков игры: свет не проходит,
        this.v = true;   // а яркость берётся у соседей (useNeighborBrightness)
        return this;
    }

    protected ama e() { return new ama(this, new amo[] {TYPE}); }

    public boolean d() { return false; }

    public alz a(int meta) { return Q().a(TYPE, Mc189SlabType.values()[meta >= 0 && meta < 3 ? meta : 0]); }

    public int c(alz s) { return ((Mc189SlabType) s.b(TYPE)).ordinal(); }

    public alz a(adm w, cj p, cq face, float hx, float hy, float hz, int meta, pr placer) {
        boolean bottom = face != cq.a && (face == cq.b || hy <= 0.5f);
        return Q().a(TYPE, bottom ? Mc189SlabType.BOTTOM : Mc189SlabType.TOP);
    }

    void bounds(alz s) {
        Mc189SlabType t = (Mc189SlabType) s.b(TYPE);
        if (t == Mc189SlabType.DOUBLE) a(0f, 0f, 0f, 1f, 1f, 1f);
        else if (t == Mc189SlabType.TOP) a(0f, 0.5f, 0f, 1f, 1f, 1f);
        else a(0f, 0f, 0f, 1f, 0.5f, 1f);
    }

    public void a(adq w, cj p) { // setBlockBoundsBasedOnState
        alz s = w.p(p);
        if (s.c() == this) bounds(s);
    }

    public void j() { a(0f, 0f, 0f, 1f, 0.5f, 1f); } // setBlockBoundsForItemRender

    public void a(adm w, cj p, alz s, aug box, java.util.List list, pk e) { // addCollisionBoxesToList
        bounds(s);
        super.a(w, p, s, box, list, e);
    }

    /** У модели полублока грани с cullface только по краям клетки — прятать, если сосед непрозрачный. */
    public boolean a(adq w, cj p, cq side) {
        return !w.p(p).c().c();
    }
}
