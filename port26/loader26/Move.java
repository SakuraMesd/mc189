package honoka.loader26;

/**
 * Движение в «Хамелеоне» (перенос src-mc/Mc189Move.java 1.8.9, docs/CHAMELEON-MODE.md): двойной прыжок — всем на арене,
 * прилипание к стене — прячущимся. Вшито в Entity.move (PatchesCham: chamMove): before — в начале (true — не двигаться
 * в этот тик), after — перед каждым выходом. Логика — на модели тела Body (без игры: ChamCheck гоняет её юнит-тестом),
 * перенос полей игрока в модель и обратно — ChamWorld.
 */
final class Move {
    private Move() {}

    /** Тело своего игрока на этот тик (поля игры 26.4.1 в скобках). */
    static final class Body {
        double x, y, z;
        /** скорость (getDeltaMovement) */
        double vx, vy, vz;
        /** высота падения (fallDistance) */
        double fall;
        /** onGround(), isInWater(), onClimbable(), getAbilities().mayfly */
        boolean onGround, inWater, climb, fly;
        /** клавиши: прыжок, присед (input.keyPresses), жмёт ли движение (input.getMoveVector() ≠ 0) */
        boolean jump, shift, moving;
        /** упёрся в стену (horizontalCollision) — после сдвига */
        boolean wall;
    }

    /** висит на стене */
    static boolean stuck;
    static boolean jumped, held, slid;
    static double atX, atY, atZ, down;
    /** свой игрок прячется (между paint open и close — как Paint.allowed 1.8.9) */
    static volatile boolean hider;

    static void reset() {
        stuck = jumped = held = slid = false;
    }

    /**
     * Начало сдвига: dy — сдвиг по высоте этого тика, arena — идёт мини-игра, hold — под ногами ещё не загрузилась земля.
     * true — не двигаться (висит).
     */
    static boolean before(Body p, double dy, boolean arena, boolean hold) {
        if (hold) {
            // под ногами ещё не загрузилась земля (вход, телепорт): висеть на месте, а не проваливаться
            p.vx = p.vy = p.vz = 0;
            p.fall = 0;
            return true;
        }
        down = dy;
        if (!arena || p.fly) {
            stuck = held = jumped = slid = false;
            return false;
        }
        boolean key = p.jump, press = key && !held;
        held = key;
        if (p.onGround || p.inWater || p.climb) jumped = slid = false;
        if (stuck) {
            // слез (Shift), перестал прятаться или унесло (телепорт)
            if (p.shift || !hider || Math.abs(p.x - atX) + Math.abs(p.y - atY) + Math.abs(p.z - atZ) > 1.5) {
                stuck = false;
                slid = true; // снова прилипнет, когда коснётся земли или прыгнет второй раз
            } else {
                p.vx = p.vy = p.vz = 0;
                p.fall = 0;
                p.onGround = false;
                return true;
            }
        }
        if (press && !p.onGround && !jumped && !p.inWater && !p.climb) {
            jumped = true;
            slid = false;
            p.vy = 0.42 / 0.98 + 0.08; // после этого тика игра вычтет тяжесть: останется 0,42 — обычный прыжок
            p.fall = 0;
            down = p.vy; // это уже взлёт: к стене сейчас не липнуть (сдвиг этого тика ещё вниз)
        }
        return false;
    }

    /** Конец сдвига: врезался в стену в воздухе, уже падая — прилипнуть. */
    static void after(Body p, boolean arena) {
        if (stuck || slid || !arena || !hider) return;
        // на подъёме — не липнуть, иначе не запрыгнуть на блок
        if (p.shift || !p.moving || p.fly || p.onGround || !p.wall || down >= 0 || p.inWater || p.climb) return;
        stuck = true;
        atX = p.x;
        atY = p.y;
        atZ = p.z;
        p.vx = p.vy = p.vz = 0;
    }
}
