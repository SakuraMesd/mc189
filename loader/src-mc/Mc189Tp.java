/**
 * После телепорта (конец NetHandlerPlayClient.handlePlayerPosLook — bcy.a(fi)): игра рисует мир от «прошлого» места
 * игрока к новому, пока не пройдёт тик, — камера пролетала через всю карту. Прошлое место = новое.
 * Имена 1.8.9: pk s/t/u — место, p/q/r — прошлый тик, P/Q/R — прошлый кадр сущности, y/z и A/B — поворот, O — падение;
 * bew f/g/h/i — поворот руки.
 */
public final class Mc189Tp {
    public static void placed() {
        bew p = ave.A() == null ? null : ave.A().h;
        if (p == null) return;
        p.P = p.p = p.s;
        p.Q = p.q = p.t;
        p.R = p.r = p.u;
        p.A = p.y;
        p.B = p.z;
        p.f = p.h = p.y;
        p.g = p.i = p.z;
        p.O = 0;
        Mc189Move.stuck = false;
        mc189.loader.Fade.placed();
    }
}
