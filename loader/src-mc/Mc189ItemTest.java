/**
 * Только для проверки без окна (mc189.loader.VerifyItems): слоты с NBT как у сервера (docs/ITEMS-V1.md §4), подсказка,
 * скорость копания, и настоящая отрисовка предметов в слотах RenderItem'ом игры (нужен текущий GL-контекст).
 */
public class Mc189ItemTest {
    /** Слот своего предмета: display { Name, Lore }, mc189 { r, x, spd, dmax, kind }. */
    public static zx stack(int id, int count, int damage, int r, long x, float spd, int dmax, String kind, String name, String[] lore) {
        zx s = new zx(zw.b(id), count, damage);
        dn root = new dn(), disp = new dn(), m = new dn();
        disp.a("Name", name);
        du l = new du();
        for (String line : lore) l.a(new ea(line));
        disp.a("Lore", l);
        root.a("display", disp);
        m.a("r", (byte) r);
        m.a("x", x);
        if (spd > 0f) m.a("spd", spd);
        if (dmax > 0) m.a("dmax", dmax);
        m.a("kind", kind);
        root.a("mc189", m);
        s.d(root);
        return s;
    }

    /** Слот без NBT (как у ванильного предмета). */
    public static zx plain(int id, int count, int damage) {
        return new zx(zw.b(id), count, damage);
    }

    public static java.util.List<String> tooltip(zx s) {
        return s.a((wn) null, false);
    }

    public static String name(zx s) {
        return s.q();
    }

    public static int maxStack(zx s) {
        return s.c();
    }

    public static float strVs(zx s, int block) {
        return s.a(afh.c(block));
    }

    public static boolean harvest(zx s, int block) {
        return s.b(afh.c(block));
    }

    /** RenderItem со своим TextureManager и ModelManager в текущем GL-контексте: {RenderItem, ModelManager, TextureManager}. */
    public static Object[] renderer(bni res) {
        bqs.a(); // initializeTextures: без окна не вызывался — иначе glClientActiveTexture(0) и падение в Tessellator
        bmh tex = new bmh("textures");
        bmj tm = new bmj(res);
        tm.a(bmh.g, tex); // loadTickableTexture: атлас пустой, его заполнит ModelManager
        bou mm = new bou(tex);
        mm.a(res); // onResourceManagerReload: выпечка всех моделей (с нашими) и сборка атласа
        bjh ri = new bjh(tm, mm);
        return new Object[] {ri, mm, tm};
    }

    /** Модель, которую игра возьмёт для слота (ItemModelMesher.getItemModel). */
    public static Object model(Object ri, zx s) {
        return ((bjh) ri).a().a(s);
    }

    /** Слоты как в окне: предмет (renderItemAndEffectIntoGUI) и надписи/полоски (renderItemOverlayIntoGUI). */
    public static void draw(Object riObj, Object frObj, zx[] stacks, int[] xs, int[] ys) {
        bjh ri = (bjh) riObj;
        avn fr = (avn) frObj;
        reset();
        bfl.w();
        bfl.j();
        bfl.d();
        bfl.B();
        avc.c(); // enableGUIStandardItemLighting
        for (int i = 0; i < stacks.length; i++) {
            if (stacks[i] == null) continue;
            ri.b(stacks[i], xs[i], ys[i]);
            ri.a(fr, stacks[i], xs[i], ys[i], null);
        }
        avc.a(); // disableStandardItemLighting
        bfl.C();
    }

    /** Кэш GlStateManager остался от прошлых контекстов — привести к состоянию свежего. */
    public static void reset() {
        bfl.e(); bfl.f();
        bfl.j(); bfl.i();
        bfl.w(); bfl.x();
        bfl.d(); bfl.c();
        bfl.l(); bfl.k();
        bfl.o(); bfl.p();
        bfl.B(); bfl.C();
        bfl.g(); bfl.h();
        bfl.a(0); bfl.b(0);
        bfl.a(1); bfl.b(1);
        bfl.b(1, 0); bfl.b(770, 771);
        bfl.a(519, 0f); bfl.a(516, 0.1f);
        bfl.c(513); bfl.c(515);
        bfl.a(false); bfl.a(true);
        bfl.i(1); bfl.i(0);
        bfl.c(0f, 0f, 0f, 0f); bfl.c(1f, 1f, 1f, 1f);
    }
}
