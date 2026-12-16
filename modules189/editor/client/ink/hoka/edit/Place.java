package ink.hoka.edit;

import java.util.function.Supplier;

/** Кусок, который ещё подгоняют: место, поворот, отражения, размер. Предпросмотр пересчитывается только когда что-то сменилось. */
final class Place {
    Clip base;
    /** откуда брать кусок заново, когда сменились настройки (фигура, надпись); null — неизменный */
    Supplier<Clip> source;
    /** блок, за который держат */
    int x, y, z;
    double yaw, pitch, roll, sx = 1, sy = 1, sz = 1;
    /** ставить и воздух; только на пустое место; низ продолжить до земли */
    boolean air, onlyAir, ground;
    /** очистить перед этим (перенос): блоки, откуда взяли */
    Sel from;
    String name;
    private Clip posed;
    private Cells ghost;

    Place(Clip c, int x, int y, int z, String name) {
        base = c;
        this.x = x;
        this.y = y;
        this.z = z;
        this.name = name;
    }

    void dirty() {
        posed = null;
        ghost = null;
    }

    void moved() {
        ghost = null;
    }

    /** повороты и отражения по порядку: собрали кусок заново — повторить их */
    private final java.util.List<Integer> turns = new java.util.ArrayList<>();

    void rebuild() {
        if (source != null) {
            base = source.get();
            for (int t : turns) base = base.turned(t);
        }
        dirty();
    }

    void shift(int dx, int dy, int dz) {
        x += dx;
        y += dy;
        z += dz;
        moved();
    }

    void turn(int t) {
        base = base.turned(t);
        turns.add(t);
        dirty();
    }

    Clip posed() {
        if (posed == null) posed = base.posed(yaw, pitch, roll, sx, sy, sz);
        return posed;
    }

    /** {x0, y0, z0, x1, y1, z1} — занимаемый ящик. */
    int[] box() {
        Clip c = posed();
        return new int[] {x + c.ox, y + c.oy, z + c.oz, x + c.ox + c.w - 1, y + c.oy + c.h - 1, z + c.oz + c.l - 1};
    }

    /** Что изменится в мире w. */
    Cells cells(World w, Mask m, Sel sel, long seed) {
        if (ghost != null) return ghost;
        Cells r = new Cells();
        if (from != null) from.each((a, b, c) -> Ops.put(r, w, a, b, c, 0));
        World was = from == null ? w : (a, b, c) -> from.has(a, b, c) ? 0 : w.get(a, b, c);
        posed().each(x, y, z, (a, b, c, s) -> {
            if (!air && Info.air(s) || onlyAir && !Info.air(was.get(a, b, c)) || !m.ok(was, a, b, c, sel, seed)) return;
            set(r, w, a, b, c, s);
        });
        if (ground) {
            Clip p = posed();
            for (int i = 0; i < p.w; i++) for (int k = 0; k < p.l; k++) {
                int b = p.get(i, 0, k);
                if (b < 0 || !Info.solid(b)) continue;
                for (int d = 1; d <= 128; d++) {
                    int a = x + p.ox + i, q = y + p.oy - d, c = z + p.oz + k;
                    if (Info.solid(was.get(a, q, c))) break;
                    set(r, w, a, q, c, b);
                }
            }
        }
        return ghost = r;
    }

    /** Не Ops.put: при переносе клетка уже записана как очищенная, а нужен новый блок — даже если он такой же, как был. */
    private static void set(Cells r, World w, int x, int y, int z, int b) {
        r.put(x, y, z, w.get(x, y, z) == b ? -1 : b);
        if (r.size() > Ops.MAX) throw new Ops.TooBig();
    }
}
