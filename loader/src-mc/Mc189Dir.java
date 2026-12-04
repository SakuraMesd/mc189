/**
 * Блок с шестью направлениями (стержень, ловец молний, друзы аметиста): свойство facing, meta = индекс EnumFacing
 * (0 вниз, 1 вверх, 2 север, 3 юг, 4 запад, 5 восток). Ставится «наружу» от грани, по которой кликнули. На сервере то же (blocks.rs, Kind::Dir).
 */
public class Mc189Dir extends Mc189Part {
    public static final amm FACING = amm.a("facing", cq.class);

    public Mc189Dir(arm m) {
        super(m);
        j(P().b().a(FACING, cq.b));
    }

    protected ama e() { return new ama(this, new amo[] {FACING}); }

    public alz a(int meta) { return Q().a(FACING, cq.a(meta % 6)); }

    public int c(alz s) { return ((cq) s.b(FACING)).a(); }

    protected cq place(cq face, pr placer) { return face; }

    public alz a(adm w, cj p, cq face, float hx, float hy, float hz, int meta, pr placer) {
        return Q().a(FACING, place(face, placer));
    }
}
