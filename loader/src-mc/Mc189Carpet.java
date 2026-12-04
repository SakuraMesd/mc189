/** Ковёр (1/16 высотой), meta 0; ставится только на твёрдое (на воздух — нет), как ковёр игры. */
public class Mc189Carpet extends Mc189Block {
    public Mc189Carpet(arm m) {
        super(m);
        a(0f, 0f, 0f, 1f, 0.0625f, 1f);
    }

    public Mc189Block setup(boolean opaque, int layer, int tint, boolean glassy) {
        super.setup(false, layer, tint, glassy);
        this.s = 0;     // свет проходит
        this.v = true;  // яркость берётся у соседей (useNeighborBrightness)
        return this;
    }

    public boolean d() { return false; }

    public boolean d(adm w, cj p) { return super.d(w, p) && !w.d(p.b()); } // canPlaceBlockAt: снизу не воздух

    public void j() { a(0f, 0f, 0f, 1f, 0.0625f, 1f); } // setBlockBoundsForItemRender
}
