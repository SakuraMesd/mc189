/** Столб (брёвна, базальт): ось по грани, на которую ставят. meta: 0 — y, 1 — x, 2 — z (так же на сервере). */
public class Mc189Pillar extends Mc189Block {
    public static final amm AXIS = amm.a("axis", cq.a.class);
    static final Comparable[] BY_META;
    static {
        Comparable[] v = (Comparable[]) cq.a.class.getEnumConstants(); // X, Y, Z
        BY_META = new Comparable[] {v[1], v[0], v[2]};
    }

    public Mc189Pillar(arm m) {
        super(m);
        j(P().b().a(AXIS, BY_META[0]));
    }

    protected ama e() { return new ama(this, new amo[] {AXIS}); }

    public alz a(int meta) { return Q().a(AXIS, BY_META[meta >= 0 && meta < 3 ? meta : 0]); }

    public int c(alz s) {
        Comparable v = s.b(AXIS);
        for (int i = 0; i < 3; i++) if (BY_META[i] == v) return i;
        return 0;
    }

    public alz a(adm w, cj p, cq face, float hx, float hy, float hz, int meta, pr placer) {
        return Q().a(AXIS, face.k());
    }
}
