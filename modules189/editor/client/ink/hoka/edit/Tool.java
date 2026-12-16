package ink.hoka.edit;

import java.util.ArrayList;
import java.util.List;

/** Инструмент редактора. Сам ничего в мир не пишет: отдаёт готовую правку через Ctx.commit. */
abstract class Tool {
    /** Куда смотрит мышь: блок, грань (0 низ, 1 верх, 2 север, 3 юг, 4 запад, 5 восток) и точка. */
    static final class Hit {
        int x, y, z, side;
        double[] p;

        Hit(int x, int y, int z, int side, double[] p) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.side = side;
            this.p = p;
        }

        int[] next() {
            int[] d = Sel.SIDES[side];
            return new int[] {x + d[0], y + d[1], z + d[2]};
        }
    }

    /** Что инструменту дают снаружи. */
    interface Ctx {
        World world();

        Palette palette();

        Mask mask();

        Sel sel();

        /** Новое выделение поверх прежнего: mode — replace, add, subtract, intersect; null — как выбрано в окне. */
        void sel(Sel s, String mode);

        void commit(Cells c, String name);

        /** Поставить кусок с подгонкой (перенос, поворот) — окно предпросмотра. */
        void place(Place p);

        Clip clip();

        long seed();

        /** Взгляд: {x, y, z, dx, dy, dz} */
        double[] eye();

        void say(String text, boolean bad);
    }

    final String id, name, cat, about;
    /** предмет-значок: номер и вид */
    final int icon, iconDamage;
    final List<Opt> opts = new ArrayList<>();
    Ctx ctx;

    Tool(String id, String name, String cat, int icon, int iconDamage, String about) {
        this.id = id;
        this.name = name;
        this.cat = cat;
        this.icon = icon;
        this.iconDamage = iconDamage;
        this.about = about;
    }

    <T extends Opt> Opt opt(T o) {
        opts.add(o);
        return o;
    }

    /** Нажали, ведут, отпустили; h = null — мимо мира. */
    void down(Hit h) {}

    void move(Hit h) {}

    void up() {}

    /** Мышь над миром без кнопки. */
    void hover(Hit h) {}

    /** Enter — закончить, Esc — бросить начатое; true — было что. */
    boolean enter() {
        return false;
    }

    boolean cancel() {
        return false;
    }

    /** Колесо над миром: true — забрал. */
    boolean wheel(int d) {
        return false;
    }

    /** Что показать в мире: ещё не поставленные блоки; null — ничего. */
    Cells ghost() {
        return null;
    }

    /** Линии в мире: {x0, y0, z0, x1, y1, z1, цвет RGB}. */
    void lines(List<double[]> out) {}

    /** Подсказка внизу окна. */
    String hint() {
        return about;
    }

    static void boxLines(List<double[]> out, double x0, double y0, double z0, double x1, double y1, double z1, int rgb) {
        double[][] c = {{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}, {x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}, {x0, y1, z1}};
        int[] e = {0, 1, 1, 2, 2, 3, 3, 0, 4, 5, 5, 6, 6, 7, 7, 4, 0, 4, 1, 5, 2, 6, 3, 7};
        for (int i = 0; i < e.length; i += 2) out.add(new double[] {c[e[i]][0], c[e[i]][1], c[e[i]][2], c[e[i + 1]][0], c[e[i + 1]][1], c[e[i + 1]][2], rgb});
    }

    static void cell(List<double[]> out, int x, int y, int z, int rgb) {
        boxLines(out, x - 0.01, y - 0.01, z - 0.01, x + 1.01, y + 1.01, z + 1.01, rgb);
    }
}
