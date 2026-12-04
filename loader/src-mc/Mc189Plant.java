/** Растение крестом: насквозь проходимое, с вырезами, не полный блок. */
public class Mc189Plant extends Mc189Block {
    public Mc189Plant(arm m) {
        super(m);
        a(0.15f, 0f, 0.15f, 0.85f, 0.8f, 0.85f);
    }

    public Mc189Block setup(boolean opaque, int layer, int tint, boolean glassy) {
        return super.setup(false, 1, tint, false);
    }

    public boolean d() { return false; }

    public aug a(adm w, cj p, alz s) { return null; } // getCollisionBoundingBox
}
