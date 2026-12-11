import mc189.loader.Pose;

/** Позы «Хамелеона» на модели игрока (mc189.loader.Pose): вшито в RenderPlayer.doRender и ModelBiped (bbj). */
public final class Mc189Pose {
    /** Перед отрисовкой: тело стоит, куда стояло, а не крутится за взглядом (aI/aJ — поворот тела). */
    public static void start(bet p) {
        Pose.P q = Pose.of(((wn) p).e_());
        if (q == null) return;
        double dx = p.s - p.p, dz = p.u - p.r;
        if (dx * dx + dz * dz > 1e-4) q.yaw = p.y; // идёт — лицом, куда смотрит
        p.aI = p.aJ = q.yaw;
    }

    /** Вшито в конец ModelBiped.setRotationAngles: части тела — как в позе. */
    public static void angles(bbj m, pk e) {
        if (!(e instanceof bet)) return;
        Pose.P q = Pose.of(((wn) e).e_());
        if (q == null) return;
        float[][] a = Pose.ANGLES[q.pose];
        bct[] b = {m.e, m.g, m.h, m.i, m.j, m.k};
        for (int i = 0; i < 6; i++) {
            b[i].f = a[i][0];
            b[i].g = a[i][1];
            b[i].h = a[i][2];
        }
        // присел или бил рукой — игра сдвинула и точки поворота; в позе они обычные
        place(m.e, 0, 0, 0);
        place(m.h, -5, 2, 0);
        place(m.i, 5, 2, 0);
        place(m.j, -1.9f, 12, 0);
        place(m.k, 1.9f, 12, 0);
        m.f.f = m.e.f;
        m.f.g = m.e.g;
        m.f.h = m.e.h;
        m.f.d = m.e.d;
    }

    static void place(bct b, float x, float y, float z) {
        b.c = x;
        b.d = y;
        b.e = z;
    }
}
