import mc189.loader.Cam;
import mc189.loader.Pose;
import mc189.loader.Scale;

/**
 * Камера маленького игрока и раскраски («Хамелеон», docs/CHAMELEON-MODE.md): вшито в EntityRenderer (bfk) и
 * RenderPlayer (bln). Имена 1.8.9: ave Minecraft (A() — экземпляр, h — свой игрок, f — мир, t — настройки avh, o — bfk),
 * avh.aB thirdPersonView, avh.aH debugCamEnable; pk: s/t/u и p/q/r — место сейчас и тик назад, y/A — поворот, z/B —
 * наклон; aui Vec3, auh MovingObjectPosition (b — грань, c — точка); adm.a(aui, aui, жидкости, без травы, …) — луч.
 */
public final class Mc189Cam {
    static int oldView = -1;
    static float seenYaw = Float.NaN, seenPitch;

    static void turn(float a, float x, float y, float z) {
        bfl.b(a, x, y, z);
    }

    /** Вместо EntityRenderer.orientCamera — у маленького игрока и в раскраске; false — как в игре. */
    public static boolean orient(float pt) {
        try {
            ave mc = ave.A();
            bew p = mc.h;
            float s = Scale.localScale();
            if (p == null || mc.f == null || mc.ac() != p || mc.t.aH || !Cam.paint && s >= 1f || p.bJ()) return false;
            float yaw = p.A + (p.y - p.A) * pt, pitch = p.B + (p.z - p.B) * pt, eye = p.aS();
            if (!Cam.paint && mc.t.aB == 0) {
                // от первого лица игра отводит камеру назад на 0,1 — у маленького это уже за стенкой тела
                bfl.b(0f, 0f, -0.1f * s);
                turn(pitch, 1, 0, 0);
                turn(yaw + 180f, 0, 1, 0);
                bfl.b(0f, -eye, 0f);
                return true;
            }
            double x = p.p + (p.s - p.p) * pt, y = p.q + (p.t - p.q) * pt, z = p.r + (p.u - p.r) * pt;
            float cy = yaw, cp = pitch, ty = eye;
            double want = Math.max(1.6, 4.0 * s);
            if (Cam.paint) {
                cy = Cam.yaw;
                cp = Cam.pitch;
                ty = 0.9f * s * Pose.tall(); // в середину тела
                want = Cam.dist;
                if (cy != seenYaw || cp != seenPitch) {
                    // какие куски мира видно, игра пересчитывает по повороту игрока, а он стоит — сказать самим
                    seenYaw = cy;
                    seenPitch = cp;
                    mc.g.m();
                }
            } else if (mc.t.aB == 2) {
                cy = yaw + 180f;
                cp = -pitch;
            }
            double d = clear(mc.f, x, y + ty, z, cy, cp, want);
            bfl.b(0f, 0f, (float) -d);
            turn(cp, 1, 0, 0);
            turn(cy + 180f, 0, 1, 0);
            bfl.b(0f, -ty, 0f);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * На сколько можно отвести камеру: лучи из точки внутри тела (отступ меньше его половины — у соседнего блока не
     * упирается сразу); трава и цветы не мешают (у игры мешают — маленький в траве не мог отвести камеру совсем).
     */
    static double clear(adm w, double x, double y, double z, float yaw, float pitch, double want) {
        double ry = Math.toRadians(yaw), rp = Math.toRadians(pitch);
        double lx = -Math.sin(ry) * Math.cos(rp), ly = -Math.sin(rp), lz = Math.cos(ry) * Math.cos(rp);
        double best = want;
        for (int i = 0; i < 8; i++) {
            double ox = ((i & 1) * 2 - 1) * 0.04, oy = ((i >> 1 & 1) * 2 - 1) * 0.04, oz = ((i >> 2 & 1) * 2 - 1) * 0.04;
            auh h = w.a(new aui(x + ox, y + oy, z + oz), new aui(x + ox - lx * want, y + oy - ly * want, z + oz - lz * want), false, true, false);
            if (h == null || h.c == null) continue;
            double dx = h.c.a - x - ox, dy = h.c.b - y - oy, dz = h.c.c - z - oz;
            best = Math.min(best, Math.sqrt(dx * dx + dy * dy + dz * dz) - 0.03);
        }
        return Math.max(0.05, best);
    }

    /** Раскраска открыта: вид F5 лицом к камере; если перед лицом стена — ближайшая сторона, где есть место. */
    public static void begin() {
        ave mc = ave.A();
        bew p = mc.h;
        if (p == null || mc.f == null) return;
        if (oldView < 0) oldView = mc.t.aB;
        mc.t.aB = 2;
        float face = p.y + 180f;
        double most = -1;
        for (int k = 0; k <= 6; k++)
            for (int sign = 1; sign >= -1; sign -= 2) {
                float a = face + sign * k * 30f;
                double d = clear(mc.f, p.s, p.t + 0.9 * Scale.localScale(), p.u, a, Cam.pitch, Cam.dist);
                if (d > most + 0.01) {
                    most = d;
                    Cam.yaw = a;
                }
                if (most >= Cam.dist * 0.7) return;
            }
    }

    /** Раскраска закрыта: вид как был. */
    public static void end() {
        ave mc = ave.A();
        if (oldView >= 0 && mc != null && mc.t != null) mc.t.aB = oldView;
        seenYaw = Float.NaN;
        if (mc != null && mc.g != null) mc.g.m(); // снова вид от игрока
        oldView = -1;
    }

    /** Вшито в конец RenderPlayer.doRender: повороты частей тела своего игрока (модель — одна на всех игроков). */
    public static void drawn(bln r, bet p) {
        if (!Cam.paint || p != ave.A().h) return;
        bbr m = r.g();
        bct[] b = {m.e, m.g, m.h, m.i, m.j, m.k};
        for (int i = 0; i < 6; i++) {
            float[] q = Cam.parts[i];
            q[0] = b[i].o;
            q[1] = b[i].p;
            q[2] = b[i].q;
            q[3] = b[i].c;
            q[4] = b[i].d;
            q[5] = b[i].e;
            q[6] = b[i].f;
            q[7] = b[i].g;
            q[8] = b[i].h;
        }
        Cam.sneak = p.av();
        Cam.haveParts = true;
    }

    static java.lang.reflect.Field fLight;

    /** Цвет точки экрана без тени грани блока и без света (o, d — луч: от ног наблюдателя). */
    public static int unshade(int rgb, double[] o, double[] d) throws Exception {
        ave mc = ave.A();
        bew p = mc.h;
        double len = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]), x = p.s + o[0], y = p.t + o[1], z = p.u + o[2];
        double k = 120 / len;
        auh h = mc.f.a(new aui(x, y, z), new aui(x + d[0] * k, y + d[1] * k, z + d[2] * k), false, false, false);
        if (h == null || h.b == null) return rgb; // небо — как на экране
        double face;
        switch (h.b.ordinal()) { // тени граней у блоков игры
            case 0: face = 0.5; break;
            case 1: face = 1; break;
            case 2:
            case 3: face = 0.8; break;
            default: face = 0.6;
        }
        int light = 0xFFFFFF;
        try {
            if (fLight == null) {
                fLight = bfk.class.getDeclaredField("H"); // lightmapColors
                fLight.setAccessible(true);
            }
            int b = p.b(1f);
            light = ((int[]) fLight.get(mc.o))[(b >> 20 & 15) * 16 + (b >> 4 & 15)];
        } catch (Throwable ignored) {
        }
        int out = 0;
        for (int sh = 16; sh >= 0; sh -= 8) {
            double l = Math.max(40, light >> sh & 255) / 255.0;
            out |= Math.min(255, (int) Math.round((rgb >> sh & 255) / (face * l))) << sh;
        }
        return out;
    }
}
