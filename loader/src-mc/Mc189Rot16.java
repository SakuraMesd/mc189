/**
 * Блок с поворотом на 16 положений (таблички 26.3: стоячая и висячая под блоком): свойство rotation 0..15 = meta,
 * как у ванильной таблички — 0 лицом на юг, по часовой через каждые 22.5°. Ставится лицом к игроку. На сервере — Kind::Rot16.
 */
public class Mc189Rot16 extends Mc189Part {
    public static final amn ROTATION = amn.a("rotation", 0, 15);

    public Mc189Rot16(arm m) {
        super(m);
        j(P().b().a(ROTATION, Integer.valueOf(0)));
    }

    protected ama e() { return new ama(this, new amo[] {ROTATION}); }

    public alz a(int meta) { return Q().a(ROTATION, Integer.valueOf(meta & 15)); }

    public int c(alz s) { return ((Integer) s.b(ROTATION)).intValue(); }

    public alz a(adm w, cj p, cq face, float hx, float hy, float hz, int meta, pr placer) {
        return Q().a(ROTATION, Integer.valueOf(ns.c((double) ((180.0F + placer.y) * 16.0F / 360.0F) + 0.5D) & 15));
    }
}
