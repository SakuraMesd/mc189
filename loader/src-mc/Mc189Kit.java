import java.util.ArrayList;
import java.util.List;

/** Предметы игры для модулей с сервера (mc189.loader.Kit): список с названиями и отрисовка значков. */
public class Mc189Kit {
    /** {id, вариант, название, куда надевается (−1 — никуда), красится ли} */
    public static List<Object[]> list() {
        List<Object[]> r = new ArrayList<Object[]>();
        for (Object o : zw.e) {
            zw it = (zw) o;
            if (it == null) continue;
            int id = zw.b(it);
            List<zx> sub = new ArrayList<zx>();
            try {
                it.a(it, (yz) null, sub);
            } catch (Throwable t) {
                sub.clear();
            }
            if (sub.isEmpty()) sub.add(new zx(it, 1, 0));
            int last = -1;
            for (zx s : sub) {
                if (s == null || s.b() != it || s.i() == last) continue;
                last = s.i();
                String n;
                try {
                    n = s.q();
                } catch (Throwable t) {
                    continue;
                }
                boolean armor = it instanceof yj;
                r.add(new Object[] {id, s.i(), n, armor ? ((yj) it).b : -1, armor && ((yj) it).x_().ordinal() == 0});
            }
        }
        return r;
    }

    private static zx stack(int id, int damage, int color, boolean glint) {
        zw it = zw.b(id);
        if (it == null) return null;
        zx s = new zx(it, 1, damage);
        if (color >= 0 || glint) {
            dn root = new dn();
            if (color >= 0) {
                dn d = new dn();
                d.a("color", color);
                root.a("display", d);
            }
            if (glint) root.a("ench", new du());
            s.d(root);
        }
        return s;
    }

    /** По 6 чисел: id, вариант, цвет, блеск, x, y. */
    public static void draw(Object render, double[] l, double size) {
        bjh ri = render != null ? (bjh) render : ave.A().ag();
        // кэш GlStateManager не знает, что мы рисовали мимо него, — привести к известному
        Mc189ItemTest.reset();
        bfl.w();
        bfl.j();
        bfl.d();
        bfl.B();
        bfl.l();
        avc.c();
        for (int i = 0; i + 5 < l.length; i += 6) {
            zx s = stack((int) l[i], (int) l[i + 1], (int) l[i + 2], l[i + 3] > 0);
            if (s == null) continue;
            bfl.E();
            bfl.b((float) l[i + 4], (float) l[i + 5], 0f);
            bfl.a((float) (size / 16), (float) (size / 16), 1f);
            try {
                ri.b(s, 0, 0);
            } catch (Throwable ignored) { // свой предмет без модели
            }
            bfl.F();
        }
        avc.a();
        bfl.C();
        Mc189ItemTest.reset();
    }
}
