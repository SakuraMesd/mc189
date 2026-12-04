/**
 * Блок не во весь куб с рамкой по состоянию: рамки (в долях блока) приходят из mc189_blocks.txt (10-е поле) — по meta.
 * Выделение и коллизия — рамка своей meta; свет проходит, «полным блоком» не считается. noCollide — насквозь проходимый (веер).
 */
public class Mc189Part extends Mc189Block {
    public float[][] boxes;
    public boolean noCollide;

    public Mc189Part(arm m) {
        super(m);
    }

    public Mc189Block setup(boolean opaque, int layer, int tint, boolean glassy) {
        return super.setup(false, layer, tint, glassy);
    }

    public boolean d() { return false; }

    public void setBoxes(float[][] b) { boxes = b; }

    void box(int meta) {
        float[] b = boxes != null && meta >= 0 && meta < boxes.length ? boxes[meta] : null;
        if (b == null) a(0f, 0f, 0f, 1f, 1f, 1f);
        else a(b[0], b[1], b[2], b[3], b[4], b[5]);
    }

    public void a(adq w, cj p) { box(c(w.p(p))); } // setBlockBoundsBasedOnState

    public aug a(adm w, cj p, alz s) { // getCollisionBoundingBox
        if (noCollide) return null;
        box(c(s));
        return super.a(w, p, s);
    }

    public void j() { box(1); } // setBlockBoundsForItemRender
}
