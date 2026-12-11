import mc189.loader.Pose;
import mc189.loader.Scale;

/** Позы «Хамелеона» на модели игрока (mc189.loader.Pose): вшито в RenderPlayer.doRender и ModelBiped (bbj). */
public final class Mc189Pose {
    /** Перед отрисовкой: тело стоит, куда стояло, а не крутится за взглядом (aI/aJ — поворот тела). */
    public static void start(bet p) {
        Pose.sx = Pose.sz = Pose.up = 0;
        Pose.crouch = false;
        Pose.P q = Pose.of(((wn) p).e_());
        if (q == null) return;
        double dx = p.s - p.p, dz = p.u - p.r, ex = q.x - p.s, ez = q.z - p.u; // ex — NaN, если место неизвестно
        boolean far = !(ex * ex + ez * ez < 0.45 * 0.45);
        if (dx * dx + dz * dz > 1e-4 && far) q.yaw = p.y; // идёт — лицом, куда смотрит (а не встаёт к стене)
        p.aI = p.aJ = q.yaw;
        if (p instanceof bew) {
            Pose.crouch = p.av();
            return;
        }
        if (p.av()) { // присевшего чужого игра рисует ниже
            Pose.crouch = true;
            Pose.up = 0.125f;
        }
        if (dx == 0 && dz == 0 && ex * ex + ez * ez < 0.08 * 0.08) { // стоит — точно туда, где он у себя
            Pose.sx = (float) ex;
            Pose.sz = (float) ez;
        }
    }

    // ---------- свой игрок: вплотную к блокам ----------

    /** поза, в которой уже встал, и где */
    static Pose.P settled;
    static double atX, atY, atZ;
    /** рамка тела сейчас по фигуре (шире обычной) */
    static boolean boxed;

    /**
     * Каждый кадр, свой игрок в позе: остановился — у стены повернуть тело по сетке блоков и придвинуть (отодвинуть),
     * чтобы части тела касались стены и не входили в неё; рамка тела — по фигуре. Пошёл — снова обычная рамка.
     */
    public static void settle() {
        bew p = ave.A().h;
        Pose.P q = p == null ? null : Pose.of(((wn) p).e_());
        if (q == null || p.o == null) {
            settled = null;
            if (boxed && p != null) p.b(p.s, p.t, p.u); // встал обычно — и рамка обычная
            boxed = false;
            return;
        }
        // жмёт клавиши движения — рамка сразу обычная: широкая фигура не пустила бы в проход, куда сам игрок пролезает
        boolean go = !Mc189Move.stuck && p.b != null && (p.b.a != 0 || p.b.b != 0);
        if (!go && settled == q && Math.abs(p.s - atX) < 0.01 && Math.abs(p.u - atZ) < 0.01 && Math.abs(p.t - atY) < 0.05) return;
        if (settled != null) {
            settled = null;
            if (boxed) p.b(p.s, p.t, p.u); // рамка — снова квадрат вокруг ног (тоньше фигуры: в стену не попадёт)
            boxed = false;
        }
        q.x = Double.NaN;
        double dx = p.s - p.p, dz = p.u - p.r;
        if (dx * dx + dz * dz > 1e-4) q.yaw = p.y;
        if (go || !p.C && !Mc189Move.stuck || dx * dx + dz * dz > 1e-8) return; // ещё идёт или в воздухе
        double k = Pose.PX * Scale.localScale(), a = Pose.HALF[q.pose][0] * k, b = Pose.HALF[q.pose][1] * k, h = Pose.HIGH[q.pose] * k;
        double r = Math.max(a, b) + 0.6, x = p.s, y = p.t, z = p.u;
        java.util.List<double[]> walls = new java.util.ArrayList<double[]>();
        for (aug w : p.o.a((pk) p, new aug(x - r, y + 0.01, z - r, x + r, y + h - 0.01, z + r))) walls.add(new double[] {w.a, w.c, w.d, w.f});
        boolean front = false;
        if (!walls.isEmpty()) {
            float yaw = ((q.yaw % 360) + 360) % 360;
            int near = Math.round(yaw / 90), other = near * 90 > yaw ? near - 1 : near + 1;
            for (int t : new int[] {near, other}) {
                int turn = (t + 4) % 4; // 0 — лицом к +z, 1 — к −x, 2 — к −z, 3 — к +x
                double hx = turn % 2 == 0 ? a : b, hz = turn % 2 == 0 ? b : a;
                double[] f = Pose.fit(walls, x, z, hx, hz, p.J / 2);
                if (f == null) continue;
                int touch = (int) f[2], face = new int[] {8, 1, 4, 2}[turn], back = new int[] {4, 2, 8, 1}[turn];
                if (touch == 0) break; // стены далеко — стоит, как стоял
                x = f[0];
                z = f[1];
                q.yaw = turn * 90;
                front = (touch & face) != 0 && (touch & back) == 0 && q.pose <= 2;
                p.b(x, y, z);
                ((pk) p).a(new aug(x - hx, y, z - hz, x + hx, y + p.K, z + hz));
                boxed = true;
                break;
            }
        }
        q.front = front;
        q.z = z;
        q.x = x;
        settled = q;
        atX = x;
        atY = y;
        atZ = z;
        Pose.send(q.pose, q.yaw, x, z, front);
    }

    /** Меню поз закрыто: в игре — как нажаты (могли отпустить при меню), открылось другое окно — отпустить все. */
    public static void keysEnd() {
        if (ave.A().m == null) keys();
        else avb.a();
    }

    /** Открыто меню поз: клавиши движения — как нажаты на самом деле. */
    public static void keys() {
        avh t = ave.A().t;
        for (avb k : new avb[] {t.Y, t.Z, t.aa, t.ab, t.ac, t.ad, t.ae}) {
            int c = k.i();
            if (c == 0 || c == org.lwjgl.input.Keyboard.KEY_X) continue;
            avb.a(c, c > 0 ? org.lwjgl.input.Keyboard.isKeyDown(c) : org.lwjgl.input.Mouse.isButtonDown(c + 100));
        }
    }

    /** что у модели было до поз: высота рук, вбок ноги, туловище — их игра сама каждый кадр не ставит */
    static final java.util.Map<bbj, float[]> orig = new java.util.IdentityHashMap<bbj, float[]>();

    static void restore(bbj m) {
        float[] o = orig.get(m);
        if (o == null) orig.put(m, o = new float[] {m.h.d, m.i.d, m.j.c, m.k.c, m.g.c, m.g.d, m.g.e});
        m.h.d = o[0];
        m.i.d = o[1];
        m.j.c = o[2];
        m.k.c = o[3];
        place(m.g, o[4], o[5], o[6]);
    }

    /** Вшито в конец ModelBiped.setRotationAngles: части тела — как в позе. */
    public static void angles(bbj m, pk e) {
        if (!(e instanceof bet)) return;
        Pose.P q = Pose.of(((wn) e).e_());
        boolean curl = q != null && q.pose == Pose.CURL;
        m.e.k = m.f.k = curl; // калачик: голова внутри — не рисовать (модель одна на всех — у прочих рисовать)
        restore(m);
        if (hand) {
            m.e.k = m.f.k = false;
            return; // рука от первого лица — как обычно
        }
        if (q == null) return;
        float[][] a = Pose.ANGLES[q.pose], at = Pose.place(q.pose, q.front);
        bct[] b = {m.e, m.g, m.h, m.i, m.j, m.k};
        for (int i = 0; i < 6; i++) {
            b[i].f = a[i][0];
            b[i].g = a[i][1];
            b[i].h = a[i][2];
            if (curl) place(b[i], at[i][0], at[i][1], at[i][2]);
        }
        if (!curl) { // присел или бил рукой — игра сдвинула точки поворота; в позе они обычные
            place(m.e, 0, 0, 0);
            place(m.g, m.g.c, m.g.d, at[1][2]);
            place(m.h, -5, m.h.d, at[2][2]);
            place(m.i, 5, m.i.d, at[3][2]);
            place(m.j, m.j.c, 12, at[4][2]);
            place(m.k, m.k.c, 12, at[5][2]);
        }
        m.f.f = m.e.f;
        m.f.g = m.e.g;
        m.f.h = m.e.h;
        m.f.d = m.e.d;
    }

    /** рисуется рука от первого лица (RenderPlayer.renderRightArm, renderLeftArm) */
    static boolean hand;

    public static void hand(boolean on) {
        hand = on;
    }

    static void place(bct b, float x, float y, float z) {
        b.c = x;
        b.d = y;
        b.e = z;
    }
}
