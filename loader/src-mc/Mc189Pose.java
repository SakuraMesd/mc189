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
        if (q == null) return;
        float[][] a = Pose.ANGLES[q.pose], at = Pose.place(q.pose);
        bct[] b = {m.e, m.g, m.h, m.i, m.j, m.k};
        for (int i = 0; i < 6; i++) {
            b[i].f = a[i][0];
            b[i].g = a[i][1];
            b[i].h = a[i][2];
            if (curl) place(b[i], at[i][0], at[i][1], at[i][2]);
        }
        if (!curl) { // присел или бил рукой — игра сдвинула точки поворота; в позе они обычные
            place(m.e, 0, 0, 0);
            place(m.h, -5, m.h.d, 0);
            place(m.i, 5, m.i.d, 0);
            place(m.j, m.j.c, 12, 0);
            place(m.k, m.k.c, 12, 0);
        }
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
