/** Куб, повёрнутый лицом к игроку (глазурованная керамика). meta — горизонтальный индекс: 0 юг, 1 запад, 2 север, 3 восток. */
public class Mc189Facing extends Mc189Block {
    static final cq[] BY_META = {cq.d, cq.e, cq.c, cq.f};
    public static final amm FACING = amm.a("facing", cq.class, java.util.Arrays.asList(BY_META));

    public Mc189Facing(arm m) {
        super(m);
        j(P().b().a(FACING, cq.c));
    }

    protected ama e() { return new ama(this, new amo[] {FACING}); }

    public alz a(int meta) { return Q().a(FACING, BY_META[meta & 3]); }

    public int c(alz s) { return ((cq) s.b(FACING)).b(); }

    public alz a(adm w, cj p, cq face, float hx, float hy, float hz, int meta, pr placer) {
        return Q().a(FACING, placer.aP().d());
    }
}
