/**
 * Стена новых версий: столб (up) и четыре боковины (north/east/south/west, сплошь «низкие»).
 * Соединения считает клиент в getActualState как BlockWall игры; meta всегда 0 (сервер ничего не хранит).
 * Форма и коллизия — как у стен игры (коллизия высотой 1.5).
 */
public class Mc189Wall extends Mc189Block {
    public static final amk UP = amk.a("up"), NORTH = amk.a("north"), EAST = amk.a("east"), SOUTH = amk.a("south"), WEST = amk.a("west");

    public Mc189Wall(arm m) {
        super(m);
        j(P().b().a(UP, Boolean.FALSE).a(NORTH, Boolean.FALSE).a(EAST, Boolean.FALSE).a(SOUTH, Boolean.FALSE).a(WEST, Boolean.FALSE));
        a(0f, 0f, 0f, 1f, 1f, 1f);
    }

    public Mc189Block setup(boolean opaque, int layer, int tint, boolean glassy) {
        return super.setup(false, layer, tint, glassy); // стена никогда не «полный блок»
    }

    protected ama e() { return new ama(this, new amo[] {UP, NORTH, EAST, SOUTH, WEST}); }

    public boolean d() { return false; }

    public int c(alz s) { return 0; }

    /** canConnectTo: к стенам, калиткам и полным непрозрачным блокам. */
    boolean conn(adq w, cj p) {
        afh b = w.p(p).c();
        return b instanceof Mc189Wall || b instanceof akl || b instanceof agu || (b.J.k() && b.d());
    }

    public alz a(alz s, adq w, cj p) { // getActualState
        boolean n = conn(w, p.c()), e = conn(w, p.f()), so = conn(w, p.d()), we = conn(w, p.e());
        boolean straight = (n && so && !e && !we) || (!n && !so && e && we);
        boolean up = !straight || !w.d(p.a());
        return s.a(UP, up).a(NORTH, n).a(EAST, e).a(SOUTH, so).a(WEST, we);
    }

    public void a(adq w, cj p) { // setBlockBoundsBasedOnState
        boolean n = conn(w, p.c()), so = conn(w, p.d()), we = conn(w, p.e()), e = conn(w, p.f());
        float x0 = 0.25f, x1 = 0.75f, z0 = 0.25f, z1 = 0.75f, h = 1f;
        if (n) z0 = 0f;
        if (so) z1 = 1f;
        if (we) x0 = 0f;
        if (e) x1 = 1f;
        if (n && so && !we && !e) { h = 0.8125f; x0 = 0.3125f; x1 = 0.6875f; }
        else if (!n && !so && we && e) { h = 0.8125f; z0 = 0.3125f; z1 = 0.6875f; }
        a(x0, 0f, z0, x1, h, z1);
    }

    public aug a(adm w, cj p, alz s) { // getCollisionBoundingBox
        a((adq) w, p);
        this.F = 1.5;
        return super.a(w, p, s);
    }

    public void j() { a(0.25f, 0f, 0.25f, 0.75f, 1f, 0.75f); }
}
