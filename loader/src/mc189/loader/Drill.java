package mc189.loader;

import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Бур корабля, клиент (docs/TOWERS-DRILL-5G.md §10.2, §10.6, §10.7): ЛКМ, зажатая в корабле, включает бур, если он
 * стоит в отсеке (DRILL_INFO). Направление луча — прицел мыши в системе корабля (нос +Z). Пока зажато, снос корабля
 * гасится ({@link Pilot#hold}). Меню навигации первое; автопилот, зарядка варпа и переход на планету луч не включают.
 *
 *   S→C MC189|Ship: 13 DRILL_INFO u8 есть бур, f32 дальность, f32 конус° | 14 DRILL u8 состояние (0 выкл, 1 режет, 2 нет
 *                   цели, 3 рюкзак полон, 4 нельзя: блок/база/постройка, 5 нельзя: мир/варп/переход), i32 x,y,z, f32
 *                   прогресс, string причина (у 1 — название блока) | 15 BEAM i32 корабль, u8 вид (0 выкл, 1 режет,
 *                   2 нет цели, 3 отказ), f64 x,y,z — конец луча (мир)
 *   C→S MC189|ShipC: 6 DRILL u8 вкл, f32 dx,dy,dz — при нажатии, отпускании и каждые 5 тиков, пока зажато
 * Старый клиент операции 13–15 пропускает (Nav.onPayload их не знает).
 */
final class Drill {
    // ---------- от сервера ----------

    static volatile boolean has;
    static volatile double range, cone;
    static volatile int state;
    static volatile int tx, ty, tz;
    static volatile float progress;
    static volatile String reason = "";

    static final class Beam {
        int ship, kind;
        double x, y, z;
    }

    /** Лучи буров: id корабля → конец и вид. */
    static final Map<Integer, Beam> beams = new ConcurrentHashMap<Integer, Beam>();

    // ---------- ввод ----------

    static boolean wasOn, lmbWas;
    static int ticks;

    static void reset() {
        endPilot();
        beams.clear();
    }

    /** Вышли из корабля: бура больше нет (сервер сам гасит луч). */
    static void endPilot() {
        has = false;
        state = 0;
        reason = "";
        wasOn = false;
        lmbWas = false;
        ticks = 0;
    }

    /** Операции 13–15 канала MC189|Ship; false — не наша. */
    static boolean onPayload(byte[] d) {
        int op = d[0];
        if (op == 13) {
            if (d.length < 10) throw new IllegalArgumentException("DRILL_INFO: " + d.length + " байт");
            has = d[1] != 0;
            range = Ships.f32(d, 2);
            cone = Ships.f32(d, 6);
        } else if (op == 14) {
            if (d.length < 19) throw new IllegalArgumentException("DRILL: " + d.length + " байт");
            int st = d[1] & 0xFF;
            int x = Tall.i32(d, 2), y = Tall.i32(d, 6), z = Tall.i32(d, 10);
            float pr = Ships.f32(d, 14);
            String why = Nav.str(d, new int[] {18});
            state = st;
            tx = x;
            ty = y;
            tz = z;
            progress = pr;
            reason = why;
        } else if (op == 15) {
            if (d.length < 30) throw new IllegalArgumentException("BEAM: " + d.length + " байт");
            Beam b = new Beam();
            b.ship = Tall.i32(d, 1);
            b.kind = d[5] & 0xFF;
            b.x = Ships.f64(d, 6);
            b.y = Ships.f64(d, 14);
            b.z = Ships.f64(d, 22);
            if (b.kind == 0) beams.remove(b.ship);
            else beams.put(b.ship, b);
        } else {
            return false;
        }
        return true;
    }

    /** Шлём ли луч: ЛКМ зажата, бур стоит, меню навигации нет, не автопилот, не зарядка варпа, не переход. */
    static boolean wantBeam(boolean lmb, boolean has, boolean menu, boolean auto, boolean warp, boolean transit) {
        return lmb && has && !menu && !auto && !warp && !transit;
    }

    /** Прицел мыши в системе корабля (нос +Z, левый борт +X, верх +Y) — как прицел HUD. */
    static double[] aim(Pilot p) {
        return Quat.rotate(Quat.rot(Quat.rot(Quat.id(), 1, -p.offYaw), 0, p.offPitch), 0, 0, 1);
    }

    static byte[] packet(boolean on, double[] dir) {
        ByteBuffer b = ByteBuffer.allocate(14);
        b.put((byte) 6).put((byte) (on ? 1 : 0)).putFloat((float) dir[0]).putFloat((float) dir[1]).putFloat((float) dir[2]);
        return b.array();
    }

    /** Тик пилота (20 Гц, до Pilot.tick): DRILL при нажатии, отпускании и каждые 5 тиков; гашение сноса. */
    static void tick(Pilot p, boolean lmb, boolean menu) {
        boolean transit = Planet.holding() || Planet.inputK() < 0.5;
        boolean on = wantBeam(lmb, has, menu, p.auto, Nav.chargeNs != 0, transit);
        if (lmb && !lmbWas && !menu && !has) Nav.say("Бур не установлен · оружие — этап 6", 0xFFD060);
        lmbWas = lmb;
        p.hold = on;
        if (on != wasOn) {
            wasOn = on;
            ticks = 0;
            Nav.send(packet(on, aim(p)));
        } else if (on && ++ticks % 5 == 0) {
            Nav.send(packet(true, aim(p)));
        }
    }

    // ---------- HUD ----------

    /** Строка HUD пилота; null — бура нет. */
    static String line() {
        if (!has) return null;
        switch (state) {
            case 1: return "Бур (ЛКМ): работает · " + reason + " " + Math.round(Math.max(0, Math.min(1, progress)) * 100) + " %";
            case 2: return "Бур (ЛКМ): нет цели";
            case 3: return "Бур (ЛКМ): рюкзак полон";
            case 4:
            case 5: return "Бур (ЛКМ): " + (reason.isEmpty() ? "нельзя" : reason);
            default: return "Бур (ЛКМ): готов";
        }
    }

    static int color() {
        switch (state) {
            case 1: return 0xFFB040;
            case 2: return 0xA8A8B0;
            case 3:
            case 4:
            case 5: return 0xFF6060;
            default: return 0x9FE8FF;
        }
    }

    // ---------- луч (проход мира, из Ships.render) ----------

    static float[] rgb(int kind) {
        if (kind == 1) return new float[] {1f, 0.55f, 0.15f};
        if (kind == 3) return new float[] {1f, 0.18f, 0.12f};
        return new float[] {0.62f, 0.64f, 0.7f};
    }

    /**
     * Луч от s до e (координаты относительно камеры): линия толщиной 3 и лента поперёк взгляда, аддитивно, без
     * текстуры, света и тумана, глубина проверяется, но не пишется. Состояние GL — вызывающего (push/pop).
     */
    static void drawBeam(double[] s, double[] e, int kind, float a) {
        float[] c = rgb(kind);
        double[] d = {e[0] - s[0], e[1] - s[1], e[2] - s[2]};
        double[] w = {d[1] * s[2] - d[2] * s[1], d[2] * s[0] - d[0] * s[2], d[0] * s[1] - d[1] * s[0]};
        double wl = Math.sqrt(w[0] * w[0] + w[1] * w[1] + w[2] * w[2]);
        if (wl < 1e-9) w = new double[] {0.2, 0, 0};
        else for (int i = 0; i < 3; i++) w[i] = w[i] / wl * 0.22;
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        GL11.glDepthMask(false);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glColor4f(c[0], c[1], c[2], 0.5f * a);
        GL11.glVertex3d(s[0] - w[0], s[1] - w[1], s[2] - w[2]);
        GL11.glVertex3d(s[0] + w[0], s[1] + w[1], s[2] + w[2]);
        GL11.glColor4f(c[0], c[1], c[2], 0.3f * a);
        GL11.glVertex3d(e[0] + w[0], e[1] + w[1], e[2] + w[2]);
        GL11.glVertex3d(e[0] - w[0], e[1] - w[1], e[2] - w[2]);
        GL11.glEnd();
        GL11.glLineWidth(3f);
        GL11.glBegin(GL11.GL_LINES);
        GL11.glColor4f(Math.min(1f, c[0] + 0.3f), Math.min(1f, c[1] + 0.3f), Math.min(1f, c[2] + 0.3f), 0.95f * a);
        GL11.glVertex3d(s[0], s[1], s[2]);
        GL11.glVertex3d(e[0], e[1], e[2]);
        GL11.glEnd();
        GL11.glLineWidth(1f);
        GL11.glDepthMask(true);
    }

    /** Все лучи: начало — нос корабля (свой — поза пилота), конец — от сервера. cam — ноги наблюдателя (клиент). */
    static void render(float pt, double[] cam) {
        if (beams.isEmpty()) return;
        long now = System.nanoTime();
        Pilot pl = Ships.pilot;
        double[] pos = new double[3];
        double[][] rot = new double[1][];
        for (Beam b : beams.values()) {
            Ships.Kind k;
            if (pl != null && pl.id == b.ship) {
                pl.poseAt(pt, pos, rot);
                Planet.pose(pl, pos, rot);
                k = pl.kind;
            } else {
                Ships.Ship s = Ships.ships.get(b.ship);
                if (s == null) continue;
                s.pose(now, pos, rot);
                k = s.kind;
            }
            double[] n = Quat.rotate(rot[0], 0, 0, k.half[2]);
            double[] s0 = {pos[0] + n[0] - cam[0], pos[1] + n[1] - Tall.wy - cam[1], pos[2] + n[2] - cam[2]};
            double[] e0 = {b.x - cam[0], b.y - Tall.wy - cam[1], b.z - cam[2]};
            drawBeam(s0, e0, b.kind, 1f);
        }
    }

    private Drill() {}
}
