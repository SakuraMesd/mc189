import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Function;

/**
 * Игровая часть модуля НПС (docs/NPC-HITBOX.md): классы игры без пакета, поэтому и этот без пакета. Вокруг НПС ставится невидимая
 * сущность с рамкой нужного размера; номер у неё — номер самого НПС, поэтому серверу уходит обычный клик по НПС. Имена 1.8.9: bdb — мир
 * клиента, j — игроки мира, pk.aR — рамка, pk.F — номер, pk.ad — можно ли навестись, pk.aD — можно ли бить.
 * Поворот НПС — {@link Turner}: pr.aI/aJ — тело, pr.aK/aL — голова, pk.y/A и z/B — поворот и наклон (сейчас и тик назад).
 */
public final class HokaNpc {
    /** номера своих сущностей — вдали от серверных и от тех, что даёт сама игра */
    private static final int BASE = -1500000000, TURNER = -1400000000;
    private static final Map<Integer, Zone> zones = new HashMap<Integer, Zone>();
    private static Object world;
    private static Turner turner;
    /** НПС, которые поворотчик уже обходит: появился новый — поворотчик встаёт в очередь мира после него */
    private static Set<Integer> turned = new HashSet<Integer>();

    /**
     * Раз в тик. Функция получает {номер НПС на сервере, номер сущности, x, y, z, поворот тела} и отвечает рамкой {x0, y0, z0, x1, y1, z1}
     * в координатах клиента или null — обычная. pose: номер НПС на сервере → {поворот, наклон, 1 — смотрит на игрока} или null — не трогать.
     */
    public static void tick(Function<Object[], double[]> want, Function<Integer, float[]> pose) {
        ave mc = ave.A();
        bdb w = mc == null ? null : mc.f;
        if (w != world) {
            zones.clear(); // прежний мир ушёл вместе со своими сущностями
            turner = null;
            turned.clear();
            world = w;
        }
        if (w == null || mc.h == null) return;
        Set<Integer> seen = new HashSet<Integer>(), all = new HashSet<Integer>();
        for (Object o : w.j.toArray()) {
            wn e = (wn) o;
            String n = e.e_();
            if (e == mc.h || n == null || !n.startsWith("§8npc")) continue;
            int handle;
            try {
                handle = Integer.parseInt(n.substring(5));
            } catch (NumberFormatException x) {
                continue;
            }
            all.add(System.identityHashCode(e));
            double[] b = want.apply(new Object[] {handle, e.F(), e.s, e.t, e.u, e.aI});
            if (b == null) continue;
            seen.add(e.F());
            Zone z = zones.get(e.F());
            if (z == null || z.I) {
                z = new Zone(w, e.F());
                z.want = b;
                z.follow();
                zones.put(e.F(), z);
                w.a(BASE - e.F(), z);
            }
            z.want = b;
        }
        for (Iterator<Map.Entry<Integer, Zone>> i = zones.entrySet().iterator(); i.hasNext(); ) {
            Map.Entry<Integer, Zone> z = i.next();
            if (seen.contains(z.getKey())) continue;
            w.e(BASE - z.getKey());
            i.remove();
        }
        if (turner == null || turner.I || !turned.containsAll(all)) {
            if (turner != null) w.e(TURNER);
            turner = new Turner(w);
            turner.follow();
            w.a(TURNER, turner);
        }
        turner.pose = pose;
        turned = all;
    }

    public static void clear() {
        ave mc = ave.A();
        if (mc != null && mc.f != null && mc.f == world) for (Integer eid : zones.keySet()) mc.f.e(BASE - eid);
        if (turner != null && mc != null && mc.f != null && mc.f == world) mc.f.e(TURNER);
        turner = null;
        turned.clear();
        zones.clear();
    }

    /**
     * Ставит НПС тело и голову. Игра у «игроков» поворачивает по пакету только голову, а тело подтягивает, когда голова ушла дальше 50°:
     * повёрнутый НПС стоял бы прежним боком. Обновляется в мире после всех НПС, поэтому последнее слово за ним, и поворот плавный.
     */
    static final class Turner extends Ghost {
        Function<Integer, float[]> pose;
        /** НПС → поворот тела сейчас */
        private final Map<wn, float[]> body = new WeakHashMap<wn, float[]>();

        Turner(adm w) {
            super(w);
        }

        void follow() {
            bew p = ave.A().h;
            if (p == null) return;
            at(p.s, p.t, p.u);
            a(new aug(0, -999, 0, 0, -999, 0));
        }

        @Override
        public void t_() {
            follow();
            if (pose == null) return;
            for (Object o : o().toArray()) {
                wn e = (wn) o;
                String n = e.e_();
                if (n == null || !n.startsWith("§8npc")) continue;
                float[] q;
                try {
                    q = pose.apply(Integer.parseInt(n.substring(5)));
                } catch (NumberFormatException x) {
                    continue;
                }
                if (q == null) continue;
                boolean look = q[2] > 0;
                float[] b = body.get(e);
                if (b == null) body.put(e, b = new float[] {q[0]});
                float was = b[0], now = step(was, q[0], look ? e.aK : q[0]);
                b[0] = now;
                e.aJ = was;
                e.aI = now;
                if (look) continue;
                e.aL = e.A = was;
                e.aK = e.y = now;
                e.B = e.z = q[1];
            }
        }

        private java.util.List<?> o() {
            return o.j;
        }

        /**
         * Следующий поворот тела: стоит как настроено, а когда голова смотрит дальше 50° вбок — доворачивается за ней. Отсчёт не
         * сбрасывается через 360°, иначе между тиками тело крутанулось бы кругом.
         */
        static float step(float was, float rest, float head) {
            float side = wrap(head - rest), goal = rest + (Math.abs(side) <= 50 ? 0 : side - Math.signum(side) * 50);
            float d = wrap(goal - was);
            return Math.abs(d) < 0.5f ? was + d : was + d * 0.3f;
        }

        static float wrap(float a) {
            a %= 360;
            return a >= 180 ? a - 360 : a < -180 ? a + 360 : a;
        }
    }

    /** Невидимая сущность только у клиента: не рисуется, не толкается, не сохраняется, на неё нельзя навестись. */
    static class Ghost extends pk {
        Ghost(adm w) {
            super(w);
            n = true; // появиться, даже если кусок мира ещё едет
            T = true; // ни во что не упирается
        }

        void at(double x, double y, double z) {
            s = p = P = x;
            t = q = Q = y;
            u = r = R = z;
        }

        @Override
        public boolean ad() {
            return false;
        }

        @Override
        public boolean aD() {
            return false;
        }

        @Override
        public boolean h(double x, double y, double z) {
            return false; // не рисуется
        }

        @Override
        public boolean a(double d) {
            return false;
        }

        @Override
        protected void h() {}

        @Override
        protected void a(dn t) {}

        @Override
        protected void b(dn t) {}
    }

    static final class Zone extends Ghost {
        private final int npc;
        double[] want;

        Zone(adm w, int npc) {
            super(w);
            this.npc = npc;
        }

        /** Клик уходит серверу с номером НПС. */
        @Override
        public int F() {
            return npc;
        }

        /**
         * Игра ищет цель только в ближних кусках мира — сама сущность стоит в ближайшей к игроку точке рамки. Игрок зашёл внутрь — рамки нет:
         * иначе любое нажатие попадало бы в НПС; сам он по-прежнему нажимается.
         */
        void follow() {
            bew p = ave.A().h;
            double[] b = want;
            if (p == null || b == null) return;
            double ex = p.s, ey = p.t + p.aS(), ez = p.u, m = 0.15;
            at(clamp(ex, b[0], b[3]), clamp(ey, Math.max(0, b[1]), Math.min(255, b[4])), clamp(ez, b[2], b[5]));
            boolean in = ex > b[0] - m && ex < b[3] + m && ey > b[1] - m && ey < b[4] + m && ez > b[2] - m && ez < b[5] + m;
            a(in ? new aug(0, -999, 0, 0, -999, 0) : new aug(b[0], b[1], b[2], b[3], b[4], b[5]));
        }

        private static double clamp(double v, double a, double b) {
            return Math.max(a, Math.min(b, v));
        }

        @Override
        public void t_() {
            follow();
        }

        @Override
        public boolean ad() {
            return !I;
        }
    }

    private HokaNpc() {}
}
