import mc189.loader.Arena;
import mc189.loader.Pose;

/**
 * Движение в «Хамелеоне» (docs/CHAMELEON-MODE.md): двойной прыжок — всем, прилипание к стене — прячущимся. Вшито в
 * Entity.moveEntity (pk.d(DDD)): before — в начале (true — не двигаться), after — перед каждым выходом.
 * Имена 1.8.9: pk C onGround, D isCollidedHorizontally, v/w/x motion, O fallDistance; bew.b — movementInput (beu: a/b —
 * вбок/вперёд, c — прыжок, d — присед); wn.bA.c — можно летать (творческий, наблюдатель); k_() — на лестнице, V() — в воде.
 */
public final class Mc189Move {
    /** висит на стене */
    static boolean stuck;
    static boolean jumped, held, slid;
    static double atX, atY, atZ, down;

    public static boolean before(pk e, double dy) {
        if (!(e instanceof bew) || ave.A() == null || e != ave.A().h) return false;
        bew p = (bew) e;
        if (mc189.loader.Tall.hold(p.s, p.u)) {
            // под ногами ещё не загрузилась земля (вход, телепорт): висеть на месте, а не проваливаться
            p.v = p.w = p.x = 0;
            p.O = 0;
            return true;
        }
        down = dy;
        if (!Arena.on || p.b == null || p.bA.c) {
            stuck = held = jumped = slid = false;
            return false;
        }
        boolean key = p.b.c, press = key && !held;
        held = key;
        if (p.C || p.V() || p.k_()) jumped = slid = false;
        if (stuck) {
            // слез (Shift), перестал прятаться или унесло (телепорт)
            if (p.b.d || !Pose.hider() || Math.abs(p.s - atX) + Math.abs(p.t - atY) + Math.abs(p.u - atZ) > 1.5) {
                stuck = false;
                slid = true; // снова прилипнет, когда коснётся земли или прыгнет второй раз
            } else {
                p.v = p.w = p.x = 0;
                p.O = 0;
                p.C = false;
                return true;
            }
        }
        if (press && !p.C && !jumped && !p.V() && !p.k_()) {
            jumped = true;
            slid = false;
            p.w = 0.42 / 0.98 + 0.08; // после этого тика игра вычтет тяжесть: останется 0,42 — обычный прыжок
            p.O = 0;
            down = p.w; // это уже взлёт: к стене сейчас не липнуть (сдвиг этого тика ещё вниз)
        }
        return false;
    }

    public static void after(pk e) {
        if (stuck || slid || !Arena.on || !(e instanceof bew) || e != ave.A().h || !Pose.hider()) return;
        bew p = (bew) e;
        // врезался в стену в воздухе, уже падая: на подъёме — не липнуть, иначе не запрыгнуть на блок
        if (p.b == null || p.b.d || p.b.a == 0 && p.b.b == 0 || p.bA.c || p.C || !p.D || down >= 0 || p.V() || p.k_()) return;
        stuck = true;
        atX = p.s;
        atY = p.t;
        atZ = p.u;
        p.v = p.w = p.x = 0;
    }
}
