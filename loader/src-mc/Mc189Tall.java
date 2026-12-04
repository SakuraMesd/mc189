/**
 * Двухэтажное растение (кувшинка-хищница): нижняя половинка meta 0, верхняя meta 8 (как BlockDoublePlant игры).
 * Обе кладёт и ломает сервер (blocks.rs, Kind::Tall). Сквозь растение проходят.
 */
public class Mc189Tall extends Mc189Plant {
    public static final amk UPPER = amk.a("upper");

    public Mc189Tall(arm m) {
        super(m);
        j(P().b().a(UPPER, Boolean.FALSE));
        a(0.1f, 0f, 0.1f, 0.9f, 1f, 0.9f);
    }

    protected ama e() { return new ama(this, new amo[] {UPPER}); }

    public alz a(int meta) { return Q().a(UPPER, (meta & 8) != 0); }

    public int c(alz s) { return ((Boolean) s.b(UPPER)) ? 8 : 0; }
}
