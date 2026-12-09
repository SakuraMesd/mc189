package mc189.loader;

/**
 * Полёт пилота — порт Pilot.tick из HokaOdyssey/vessels (те же числа): мышь ведёт прицел (отклонение от носа в осях
 * корабля), нос доводится к нему; W/S — ход с разгоном, Ctrl+W — форсаж, A/D — крен, пробел/Shift — вверх/вниз по
 * «верху» корабля. Поворот — кватернион в осях корабля (без складывания осей). Столкновения — по клеткам корпуса.
 * Позиция — МИРОВАЯ (Y мира, не окна клиента). Не зависит от игры: клетки мира спрашивает у {@link Collider}.
 */
final class Pilot {
    /** Занят ли блок мира (мировые целые координаты). Незагруженное — занято. */
    interface Collider {
        boolean solid(int bx, int by, int bz);
    }

    /** Клавиши этого тика. */
    static final class Input {
        boolean fwd, back, left, right, up, down, sprint;
    }

    // постоянные оригинала (config.yml: control, aim)
    static final double TURN_SPEED = 90, ROLL_SPEED = 120, ACCEL = 15;     // °/с, °/с, блоков/с²
    static final double TURN_ACCEL = 360, ROLL_ACCEL = 480, SMOOTHING = 0.08;
    static final double REVERSE = 0.3, LIFT = 0.3, COAST_TIME = 8, GRIP_TIME = 1;
    static final double SENSITIVITY = 0.5, MAX_YAW = 35, MAX_PITCH = 25;

    final Ships.Kind kind;
    final int id;
    /** Характеристики этого корабля: до STATS — из таблицы вида (как v1), потом — от сервера (корпус + модули). */
    double topSpeed, topBoost, turnMul = 1;
    /** Автопилот (клиентский): ведёт прицел на цель и тянет вперёд. */
    boolean auto;
    double x, y, z, px, py, pz, vx, vy, vz;
    double[] q = Quat.id(), pq = Quat.id();
    double yawRate, pitchRate, rollRate;
    /** Прицел — отклонение от носа в осях корабля (°): вбок и вверх/вниз (вниз — плюс). */
    double offYaw, offPitch;
    boolean boost;
    /** Бур работает (ЛКМ зажата, {@link Drill}): без W/S снос гаснет быстро (как сцепление бортов), цель не уезжает. */
    boolean hold;
    int throttle;
    long tickNo;

    Pilot(int id, Ships.Kind kind, double x, double y, double z, double[] rot) {
        this.id = id;
        this.kind = kind;
        this.topSpeed = kind.speed;
        this.topBoost = kind.boost;
        this.x = px = x;
        this.y = py = y;
        this.z = pz = z;
        q = Quat.norm(rot);
        pq = q;
    }

    /** Характеристики от сервера (STATS): скорость, форсаж (б/с), множитель поворота. */
    void apply(double speed, double boost, double turnMul) {
        if (speed > 0 && speed < 1e4) topSpeed = speed;
        if (boost > 0 && boost < 1e4) topBoost = boost;
        if (turnMul > 0 && turnMul < 100) this.turnMul = turnMul;
    }

    /**
     * Автопилот на этот тик: прицел — на цель (мировые координаты), тяга вперёд (форсаж дальше 2000 блоков), заранее
     * тормозит реверсом, чтобы встать у «stop». Клавиши пилота уже отброшены вызывающим. true — прибыли (тяга 0, выключиться).
     */
    boolean steer(Input in, double tx, double ty, double tz, double stop) {
        double dx = tx - x, dy = ty - y, dz = tz - z;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        in.fwd = in.back = in.left = in.right = in.up = in.down = in.sprint = false;
        if (dist <= stop) return true;
        // направление на цель в осях корабля: нос +Z, левый борт +X, верх +Y
        double[] l = Quat.rotate(Quat.conj(q), dx, dy, dz);
        double yaw = Math.toDegrees(Math.atan2(-l[0], l[2]));                  // вправо — плюс
        double pitch = Math.toDegrees(Math.atan2(-l[1], Math.sqrt(l[0] * l[0] + l[2] * l[2]))); // вниз — плюс
        offYaw = yaw;
        offPitch = pitch;
        clampAim();
        // скорость вдоль направления на цель (б/с) и путь торможения реверсом (2×разгон, с запасом)
        double vT = (vx * dx + vy * dy + vz * dz) / dist * 20;
        double left = dist - stop;
        double brakeDist = vT > 0 ? vT * vT / (2 * ACCEL * 2 * 0.8) + vT * 0.15 : 0;
        boolean facing = l[2] > 0 && Math.abs(yaw) < 60 && Math.abs(pitch) < 60;
        if (left <= brakeDist && vT > 0.5) {
            in.back = true;                                                     // тормоз
        } else if (facing) {
            in.fwd = true;
            in.sprint = left > 2000;
        }
        return false;
    }

    /** Доля пути к цели за тик, чтобы пройти 90% за t секунд. */
    static double rate(double seconds) {
        return seconds <= 0 ? 1 : 1 - Math.pow(0.1, 1 / (20 * seconds));
    }

    static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    /** Новая скорость поворота (°/тик): к желаемой (доля оставшегося угла, не больше max), меняясь не быстрее accel. */
    static double approach(double rate, double diff, double k, double max, double accel) {
        if (Math.abs(diff) < 0.05 && Math.abs(rate) < accel) return diff;
        double want = clamp(diff * k, -max, max);
        double next = rate + clamp(want - rate, -accel, accel);
        if (Math.abs(next) > Math.abs(diff) && Math.signum(next) == Math.signum(diff)) next = diff;
        return next;
    }

    /** Скорость вдоль носа: к цели не быстрее разгона (тормоз — вдвое быстрее); без газа — гаснет за coast-time. */
    static double thrust(double v, double target, boolean throttle, double accelPerTick, double coastRate) {
        if (!throttle) return v + (0 - v) * coastRate;
        double step = target * v >= 0 && Math.abs(target) >= Math.abs(v) ? accelPerTick : accelPerTick * 2;
        return v + clamp(target - v, -step, step);
    }

    /** Мышь двигает прицел (градусы: рысканье вправо +, тангаж вниз +). */
    void mouse(double dyaw, double dpitch) {
        offYaw += dyaw * SENSITIVITY;
        offPitch += dpitch * SENSITIVITY;
        clampAim();
    }

    void clampAim() {
        offYaw = clamp(offYaw, -MAX_YAW, MAX_YAW);
        offPitch = clamp(offPitch, -MAX_PITCH, MAX_PITCH);
    }

    /** Сервер не принял позу — встать в присланную. */
    void correct(double cx, double cy, double cz, double[] rot) {
        x = px = cx;
        y = py = cy;
        z = pz = cz;
        q = Quat.norm(rot);
        pq = q;
        vx = vy = vz = 0;
        yawRate = pitchRate = rollRate = 0;
        offYaw = offPitch = 0;
    }

    /** Один тик (20 Гц). */
    void tick(Input in, Collider col) {
        px = x;
        py = y;
        pz = z;
        pq = q;
        tickNo++;

        // поворот носа к прицелу — в осях корабля
        double turnMax = TURN_SPEED * turnMul / 20.0, turnAcc = TURN_ACCEL * turnMul / 400.0;
        yawRate = approach(yawRate, offYaw, SMOOTHING, turnMax, turnAcc);
        pitchRate = approach(pitchRate, offPitch, SMOOTHING, turnMax, turnAcc);
        int side = (in.right ? 1 : 0) - (in.left ? 1 : 0);
        double rollMax = ROLL_SPEED / 20.0, rollAcc = ROLL_ACCEL / 400.0;
        rollRate += clamp(side * rollMax - rollRate, -rollAcc, rollAcc);
        double[] nq = Quat.rot(Quat.rot(Quat.rot(q, 1, -yawRate), 0, pitchRate), 2, rollRate);
        nq = Quat.norm(nq);

        // ход: скорость по осям корабля
        int fwd = (in.fwd ? 1 : 0) - (in.back ? 1 : 0);
        int vert = (in.up ? 1 : 0) - (in.down ? 1 : 0);
        boost = in.fwd && in.sprint;
        throttle = fwd;
        double max = topSpeed / 20.0, maxBoost = topBoost / 20.0;
        double[] f = Quat.rotate(nq, 0, 0, 1), r = Quat.rotate(nq, -1, 0, 0), u = Quat.rotate(nq, 0, 1, 0);
        double tF = fwd > 0 ? (boost ? maxBoost : max) : fwd < 0 ? -max * REVERSE : 0;
        double tU = vert * max * LIFT;
        double vF = vx * f[0] + vy * f[1] + vz * f[2], vR = vx * r[0] + vy * r[1] + vz * r[2], vU = vx * u[0] + vy * u[1] + vz * u[2];
        double acc = ACCEL / 400.0;                                            // блоков/с² → блоков/тик за тик
        vF = thrust(vF, tF, fwd != 0, acc, rate(hold && fwd == 0 ? GRIP_TIME : COAST_TIME));
        double kG = rate(GRIP_TIME);
        vR += (0 - vR) * kG;
        vU += (tU - vU) * kG;
        double nvx = f[0] * vF + r[0] * vR + u[0] * vU, nvy = f[1] * vF + r[1] * vR + u[1] * vU, nvz = f[2] * vF + r[2] * vR + u[2] * vU;
        double cap = Math.max(max, maxBoost), len = Math.sqrt(nvx * nvx + nvy * nvy + nvz * nvz);
        if (!(len < 1e9)) {
            nvx = nvy = nvz = 0;
        } else if (len > cap) {
            nvx *= cap / len;
            nvy *= cap / len;
            nvz *= cap / len;
        }

        // столкновения: сначала сразу итог (поворот + ход); занято — поворот на месте, потом ход целиком или по осям.
        // Уже внутри блоков (рельеф пришёл, когда корабль был в незагруженном столбце) — только наружу: см. unstick.
        if (hits(col, x, y, z, q)) {
            double[] m = unstick(col, nq, nvx, nvy, nvz);
            nvx = m[0];
            nvy = m[1];
            nvz = m[2];
        } else if (!hits(col, x + nvx, y + nvy, z + nvz, nq)) {
            escape = null;
            offYaw -= yawRate;                                                  // прицел стоит, нос подходит к нему
            offPitch -= pitchRate;
            q = nq;
            x += nvx;
            y += nvy;
            z += nvz;
        } else {
            escape = null;
            if (hits(col, x, y, z, nq)) {
                nq = q;
                yawRate = pitchRate = rollRate = 0;
                offYaw = offPitch = 0;
            } else {
                offYaw -= yawRate;
                offPitch -= pitchRate;
            }
            q = nq;
            if (!hits(col, x + nvx, y + nvy, z + nvz, q)) {
                x += nvx;
                y += nvy;
                z += nvz;
            } else {
                if (!hits(col, x + nvx, y, z, q)) x += nvx; else nvx = 0;
                if (!hits(col, x, y + nvy, z, q)) y += nvy; else nvy = 0;
                if (!hits(col, x, y, z + nvz, q)) z += nvz; else nvz = 0;
            }
        }
        vx = nvx;
        vy = nvy;
        vz = nvz;
        clampAim();
    }

    /** Направление выхода из блоков (ось), пока корабль внутри; null — снаружи. */
    double[] escape;
    /** Дальше стольких блоков выход не ищется (тогда — вверх). */
    static final int ESCAPE_MAX = 48;
    /** Выталкивание наружу без ввода, блоков за тик. */
    static final double PUSH_OUT = 0.25;

    /**
     * Корабль внутри блоков: поворот — только если не добавляет занятых клеток; ход — только по направлению выхода
     * (ближайшая по осям поза без блоков), не медленнее PUSH_OUT. Раньше внутри блоков принимался любой ход — корабль
     * проходил сквозь горы, стены башен и пол базы, пока задевал хоть что-то. Возвращает принятую скорость.
     */
    double[] unstick(Collider col, double[] nq, double nvx, double nvy, double nvz) {
        if (overlap(col, x, y, z, nq) <= overlap(col, x, y, z, q)) {
            offYaw -= yawRate;
            offPitch -= pitchRate;
            q = nq;
        } else {
            yawRate = pitchRate = rollRate = 0;
            offYaw = offPitch = 0;
        }
        if (escape == null) escape = findEscape(col);
        double along = Math.max(PUSH_OUT, nvx * escape[0] + nvy * escape[1] + nvz * escape[2]);
        double mx = escape[0] * along, my = escape[1] * along, mz = escape[2] * along;
        x += mx;
        y += my;
        z += mz;
        return new double[] {mx, my, mz};
    }

    /** Ближайший выход по шести осям (шаг 1 блок); не нашёлся — вверх. */
    double[] findEscape(Collider col) {
        double[][] dirs = {{0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}, {0, -1, 0}};
        for (int d = 1; d <= ESCAPE_MAX; d++) {
            for (double[] e : dirs) {
                if (!hits(col, x + e[0] * d, y + e[1] * d, z + e[2] * d, q)) return e;
            }
        }
        return dirs[0];
    }

    /** Сколько клеток корпуса в блоках. */
    int overlap(Collider col, double cx, double cy, double cz, double[] o) {
        float[] h = kind.hull;
        int n = 0;
        for (int k = 0; k < h.length; k += 3) {
            double[] v = Quat.rotate(o, h[k], h[k + 1], h[k + 2]);
            if (col.solid((int) Math.floor(cx + v[0]), (int) Math.floor(cy + v[1]), (int) Math.floor(cz + v[2]))) n++;
        }
        return n;
    }

    /** Корабль задевает блоки мира (по серединам клеток корпуса, повёрнутым). */
    boolean hits(Collider col, double cx, double cy, double cz, double[] o) {
        float[] h = kind.hull;
        for (int k = 0; k < h.length; k += 3) {
            double[] v = Quat.rotate(o, h[k], h[k + 1], h[k + 2]);
            if (col.solid((int) Math.floor(cx + v[0]), (int) Math.floor(cy + v[1]), (int) Math.floor(cz + v[2]))) return true;
        }
        return false;
    }

    /** Скорость, блоков/с. */
    double speed() {
        return Math.sqrt(vx * vx + vy * vy + vz * vz) * 20;
    }

    /** Поза на кадр между тиками. */
    void poseAt(float pt, double[] pos, double[][] rot) {
        pos[0] = px + (x - px) * pt;
        pos[1] = py + (y - py) * pt;
        pos[2] = pz + (z - pz) * pt;
        rot[0] = Quat.slerp(pq, q, pt);
    }
}
