package mc189.loader;

import org.lwjgl.BufferUtils;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Корабли v2, клиент (docs/SHIPS-V2.md, разделы 3–4): характеристики (STATS), состояние (STATUS), варп, метки навигации
 * (MARKS/NAV), автопилот, клавиши N/G/J, метки на экране и дополнения HUD пилота.
 *
 *   S→C MC189|Ship: 6 STATS f32×7 | 7 STATUS f32 hull, f32 shield, f32 warp_left, u8 бой | 8 WARP_CHARGE f32 с |
 *                   9 WARP_CANCEL string | 10 WARP_JUMP f64 x,y,z, f32 q×4 | 11 MARKS u16 n, n×(string id, string название,
 *                   f64 x,y,z, f32 радиус, i32 цвет, u8 вид) | 12 NAV string id
 *   C→S MC189|ShipC: 4 WARP | 5 NAV string id
 */
final class Nav {
    static final Charset UTF8 = Charset.forName("UTF-8");

    /** Цель навигации. Координаты — мировые (Y мира). Вид: 0 солнце, 1 планета, 2 станция, 3 корабль. */
    static final class Mark {
        String id, name;
        double x, y, z;
        float radius;
        int color, kind;
    }

    // ---------- состояние (пишет onPayload, читают тик и HUD) ----------

    static volatile List<Mark> marks = Collections.emptyList();
    static volatile String navId = "";
    /** STATS: speed, boost, turn_mul, hull_max, shield_max, warp_charge, warp_cooldown; null — ещё не приходили. */
    static volatile double[] stats;
    static volatile boolean hasStatus, inCombat;
    static volatile double hull, shield, warpLeft;
    static volatile long statusNs;
    /** Зарядка варпа: длительность (с) и начало; 0 — не заряжается. */
    static volatile double chargeSec;
    static volatile long chargeNs;
    /** Вспышка прыжка (момент), 0 — нет. */
    static volatile long flashNs;
    /** Сообщение в HUD (автопилот, срыв варпа) и когда появилось. */
    static volatile String msg;
    static volatile int msgColor;
    static volatile long msgNs;

    static void reset() {
        marks = Collections.emptyList();
        navId = "";
        endPilot();
    }

    /** Пилот вышел: характеристики и состояние корабля больше не наши. */
    static void endPilot() {
        stats = null;
        hasStatus = false;
        inCombat = false;
        chargeSec = 0;
        chargeNs = 0;
        flashNs = 0;
    }

    static void say(String text, int color) {
        msg = text;
        msgColor = color;
        msgNs = System.nanoTime();
    }

    // ---------- разбор ----------

    static String str(byte[] d, int[] at) {
        int n = Skins.varint(d, at);
        String s = new String(d, at[0], n, UTF8);
        at[0] += n;
        return s;
    }

    static int u16(byte[] d, int at) {
        return (d[at] & 0xFF) << 8 | (d[at + 1] & 0xFF);
    }

    /** MARKS (без байта операции — с позиции at). */
    static List<Mark> parseMarks(byte[] d, int at) {
        int n = u16(d, at);
        int[] p = {at + 2};
        List<Mark> out = new ArrayList<Mark>(n);
        for (int i = 0; i < n; i++) {
            Mark m = new Mark();
            m.id = str(d, p);
            m.name = str(d, p);
            int q = p[0];
            m.x = Ships.f64(d, q);
            m.y = Ships.f64(d, q + 8);
            m.z = Ships.f64(d, q + 16);
            m.radius = Ships.f32(d, q + 24);
            m.color = Tall.i32(d, q + 28) & 0xFFFFFF;
            m.kind = d[q + 32] & 0xFF;
            p[0] = q + 33;
            out.add(m);
        }
        return out;
    }

    /** Операции 6–12 канала MC189|Ship; false — не наша. */
    static boolean onPayload(byte[] d) {
        int op = d[0];
        if (op == 6) { // STATS
            double[] s = new double[7];
            for (int i = 0; i < 7; i++) s[i] = Ships.f32(d, 1 + i * 4);
            stats = s;
            Pilot p = Ships.pilot;
            if (p != null) p.apply(s[0], s[1], s[2]);
        } else if (op == 7) { // STATUS
            hull = Ships.f32(d, 1);
            shield = Ships.f32(d, 5);
            warpLeft = Ships.f32(d, 9);
            inCombat = d[13] != 0;
            statusNs = System.nanoTime();
            hasStatus = true;
        } else if (op == 8) { // WARP_CHARGE
            chargeSec = Math.max(0.05, Ships.f32(d, 1));
            chargeNs = System.nanoTime();
        } else if (op == 9) { // WARP_CANCEL
            chargeSec = 0;
            chargeNs = 0;
            String why = str(d, new int[] {1});
            say(why.isEmpty() ? "Варп отменён" : why, 0xFF6060);
        } else if (op == 10) { // WARP_JUMP
            chargeSec = 0;
            chargeNs = 0;
            flashNs = System.nanoTime();
            double[] st = stats;
            if (st != null && st[6] > 0) { // перезарядка — пока не пришёл STATUS
                warpLeft = st[6];
                statusNs = System.nanoTime();
            }
            Pilot p = Ships.pilot;
            if (p != null) {
                p.correct(Ships.f64(d, 1), Ships.f64(d, 9), Ships.f64(d, 17), Ships.quat(d, 25));
                p.auto = false;
                Ships.chaseQ = null;
            }
        } else if (op == 11) { // MARKS
            List<Mark> m = parseMarks(d, 1);
            marks = Collections.unmodifiableList(m);
        } else if (op == 12) { // NAV
            navId = str(d, new int[] {1});
        } else {
            return false;
        }
        return true;
    }

    // ---------- отправка ----------

    static byte[] navPacket(String id) {
        byte[] s = id.getBytes(UTF8);
        ByteBuffer b = ByteBuffer.allocate(1 + 5 + s.length);
        b.put((byte) 5);
        int v = s.length;
        while ((v & ~0x7F) != 0) {
            b.put((byte) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        b.put((byte) v);
        b.put(s);
        byte[] out = new byte[b.position()];
        System.arraycopy(b.array(), 0, out, 0, out.length);
        return out;
    }

    // ---------- цель и автопилот ----------

    static Mark target() {
        String id = navId;
        if (id == null || id.isEmpty()) return null;
        for (Mark m : marks) if (m.id.equals(id)) return m;
        return null;
    }

    /** Где автопилот останавливается: солнце/планета — радиус + 300, станция/корабль — 60. */
    static double stopDist(Mark m) {
        return m.kind <= 1 ? m.radius + 300 : 60;
    }

    /** Автопилот на тик: клавиши пилота его выключают, иначе подменяет ввод. Возвращает сообщение для HUD или null. */
    static String autoTick(Pilot p, Pilot.Input in) {
        if (!p.auto) return null;
        if (in.fwd || in.back || in.left || in.right || in.up || in.down) {
            p.auto = false;
            return "Автопилот выключен";
        }
        Mark m = target();
        if (m == null) {
            p.auto = false;
            return "Автопилот: цели нет";
        }
        if (p.steer(in, m.x, m.y, m.z, stopDist(m))) {
            p.auto = false;
            return "Автопилот: прибыли — " + m.name;
        }
        return null;
    }

    /** Мышь пилота при автопилоте: заметное движение (°) — выключить и отдать управление; true — движение съесть. */
    static boolean autoMouse(Pilot p, double dyaw, double dpitch) {
        if (!p.auto) return false;
        if (Math.abs(dyaw) + Math.abs(dpitch) > 1.5) {
            p.auto = false;
            say("Автопилот выключен", 0xFFD060);
            return false;
        }
        return true;
    }

    static boolean nWas, gWas, jWas;

    /** Посадка: клавиши, зажатые в этот момент, — не нажатия. Характеристики прошлого корабля — если STATS уже пришёл. */
    static void startPilot(Pilot p) {
        nWas = gWas = jWas = true;
        double[] s = stats;
        if (s != null) p.apply(s[0], s[1], s[2]);
    }

    /** N — следующая цель, G — автопилот, J — варп (повторно — отмена). По фронту нажатия, при открытом окне — нет. */
    static void pollKeys(Pilot p, boolean free) {
        boolean n = free && Keyboard.isKeyDown(Keyboard.KEY_N);
        boolean g = free && Keyboard.isKeyDown(Keyboard.KEY_G);
        boolean j = free && Keyboard.isKeyDown(Keyboard.KEY_J);
        if (n && !nWas) {
            List<Mark> ms = marks;
            if (ms.isEmpty()) {
                say("Целей нет", 0xFFD060);
            } else {
                int at = -1;
                for (int i = 0; i < ms.size(); i++) if (ms.get(i).id.equals(navId)) at = i;
                // корабль, в котором сидишь, — не цель (его метка у пилота ещё и стоит на старом месте)
                String self = "ship" + p.id;
                Mark m = null;
                for (int k = 1; k <= ms.size() && m == null; k++) {
                    Mark c = ms.get((at + k) % ms.size());
                    if (!c.id.equals(self)) m = c;
                }
                if (m != null) {
                    navId = m.id; // сервер подтвердит NAV-ом
                    Ships.send(navPacket(m.id));
                }
            }
        }
        if (g && !gWas) {
            if (p.auto) {
                p.auto = false;
                say("Автопилот выключен", 0xFFD060);
            } else if (target() == null) {
                say("Нет цели (N — выбрать)", 0xFFD060);
            } else {
                p.auto = true;
            }
        }
        if (j && !jWas) {
            if (chargeNs != 0) { // повторно — отмена (сервер пришлёт WARP_CANCEL)
                chargeSec = 0;
                chargeNs = 0;
            }
            Ships.send(new byte[] {4});
        }
        nWas = n;
        gWas = g;
        jWas = j;
    }

    // ---------- проекция меток ----------

    static final FloatBuffer GLBUF = BufferUtils.createFloatBuffer(16);
    static final float[] MV = new float[16], PR = new float[16];
    /** Камера кадра: ноги наблюдателя, мировые координаты (Y мира). */
    static double camX, camY, camZ;
    static boolean haveCam;

    /** Из Ships.render (конец renderEntities): матрицы камеры мира и её позиция — для меток в HUD. */
    static void capture(float pt) {
        if (!Space.active || marks.isEmpty()) {
            haveCam = false;
            return;
        }
        try {
            GLBUF.clear();
            GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, GLBUF);
            GLBUF.get(MV);
            GLBUF.clear();
            GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, GLBUF);
            GLBUF.get(PR);
            double[] c = Space.camera(pt);
            camX = c[0];
            camY = c[1] + Tall.wy;
            camZ = c[2];
            haveCam = true;
        } catch (Throwable t) {
            haveCam = false;
        }
    }

    /**
     * Точка (относительно камеры, оси мира) → экран w×h (верх-лево — начало). out = {x, y}; код: 0 на экране,
     * 1 впереди, но за краем (прижата к краю), 2 за спиной (прижата к краю). Матрицы — OpenGL, по столбцам.
     */
    static int project(float[] mv, float[] pr, double rx, double ry, double rz, double w, double h, double[] out) {
        double ex = mv[0] * rx + mv[4] * ry + mv[8] * rz + mv[12];
        double ey = mv[1] * rx + mv[5] * ry + mv[9] * rz + mv[13];
        double ez = mv[2] * rx + mv[6] * ry + mv[10] * rz + mv[14];
        double cx = w / 2, cy = h / 2, margin = h / 18.0;
        double dx, dy;
        int code;
        if (ez < -1e-6) {
            double clx = pr[0] * ex + pr[4] * ey + pr[8] * ez + pr[12];
            double cly = pr[1] * ex + pr[5] * ey + pr[9] * ez + pr[13];
            double clw = pr[3] * ex + pr[7] * ey + pr[11] * ez + pr[15];
            double sx = (clx / clw + 1) / 2 * w, sy = (1 - cly / clw) / 2 * h;
            if (sx >= margin && sx <= w - margin && sy >= margin && sy <= h - margin) {
                out[0] = sx;
                out[1] = sy;
                return 0;
            }
            dx = sx - cx;
            dy = sy - cy;
            code = 1;
        } else {
            dx = ex;   // за спиной — в сторону, куда надо повернуться (экранный Y — вниз)
            dy = -ey;
            code = 2;
        }
        if (Math.abs(dx) < 1e-9 && Math.abs(dy) < 1e-9) dy = 1; // ровно за спиной — вниз
        double k = Math.min(Math.abs(dx) > 1e-9 ? (cx - margin) / Math.abs(dx) : Double.MAX_VALUE,
                Math.abs(dy) > 1e-9 ? (cy - margin) / Math.abs(dy) : Double.MAX_VALUE);
        out[0] = cx + dx * k;
        out[1] = cy + dy * k;
        return code;
    }

    static String dist(double d) {
        return d < 1000 ? Math.round(d) + " б" : String.format(Locale.ROOT, "%.1f км", d / 1000);
    }

    /** Расстояние от камеры до метки (до поверхности: минус радиус). */
    static double distTo(Mark m) {
        double dx = m.x - camX, dy = m.y - camY, dz = m.z - camZ;
        return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - m.radius);
    }

    // ---------- рисование (HUD, пиксели экрана, начало — верх-лево) ----------

    /** Метки на экране: значки, стрелки у края, подписи. fr — шрифт игры, sc — масштаб текста. */
    static void drawMarks(Object fr, int w, int h, float sc) throws Exception {
        List<Mark> ms = marks;
        if (!haveCam || !Space.active || ms.isEmpty()) return;
        Pilot pl = Ships.pilot;
        String own = pl != null ? "ship" + pl.id : null;
        String sel = navId;
        double u = h / 54.0, cx = w / 2.0, cy = h / 2.0;
        double[] pos = new double[2];
        List<Object[]> labels = new ArrayList<Object[]>();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        for (Mark m : ms) {
            if (m.id.equals(own)) continue; // свой корабль, в котором сидим
            double rx = m.x - camX, ry = m.y - camY, rz = m.z - camZ;
            if (rx * rx + ry * ry + rz * rz < 64) continue;
            int code = project(MV, PR, rx, ry, rz, w, h, pos);
            boolean isSel = m.id.equals(sel);
            float r = isSel ? 1f : 0.72f, g = isSel ? 0.85f : 0.72f, b = isSel ? 0.2f : 0.72f, a = isSel ? 1f : 0.75f;
            double x = pos[0], y = pos[1];
            GL11.glColor4f(r, g, b, a);
            double s = isSel ? u * 0.85 : u * 0.6;
            if (m.kind <= 1) { // солнце/планета — кружок
                GL11.glBegin(GL11.GL_LINE_LOOP);
                for (int i = 0; i < 20; i++) GL11.glVertex2d(x + Math.cos(i * Math.PI / 10) * s, y + Math.sin(i * Math.PI / 10) * s);
                GL11.glEnd();
            } else { // станция/корабль — ромб
                GL11.glBegin(GL11.GL_LINE_LOOP);
                GL11.glVertex2d(x, y - s);
                GL11.glVertex2d(x + s, y);
                GL11.glVertex2d(x, y + s);
                GL11.glVertex2d(x - s, y);
                GL11.glEnd();
            }
            // точка цветом метки
            GL11.glColor4f((m.color >> 16 & 255) / 255f, (m.color >> 8 & 255) / 255f, (m.color & 255) / 255f, a);
            double q = s * 0.3;
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glVertex2d(x - q, y - q);
            GL11.glVertex2d(x - q, y + q);
            GL11.glVertex2d(x + q, y + q);
            GL11.glVertex2d(x + q, y - q);
            GL11.glEnd();
            if (code != 0) { // у края — стрелка наружу
                double dx = x - cx, dy = y - cy, l = Math.sqrt(dx * dx + dy * dy);
                if (l > 1e-6) {
                    dx /= l;
                    dy /= l;
                    double tx = x + dx * (s + u * 0.9), ty = y + dy * (s + u * 0.9);
                    double bx = x + dx * (s + u * 0.25), by = y + dy * (s + u * 0.25);
                    GL11.glColor4f(r, g, b, a);
                    GL11.glBegin(GL11.GL_TRIANGLES);
                    GL11.glVertex2d(tx, ty);
                    GL11.glVertex2d(bx - dy * u * 0.45, by + dx * u * 0.45);
                    GL11.glVertex2d(bx + dy * u * 0.45, by - dx * u * 0.45);
                    GL11.glEnd();
                }
            }
            boolean near = code == 0 && Math.hypot(x - cx, y - cy) < h * 0.15;
            if (isSel || near) labels.add(new Object[] {m.name + " · " + dist(distTo(m)), x, y + s + 2, isSel ? 0xFFE040 : 0xC8C8C8});
        }
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glPushMatrix();
        GL11.glScalef(sc, sc, 1f);
        for (Object[] l : labels) {
            String t = (String) l[0];
            int tw = (Integer) Ships.mWidth.invoke(fr, t);
            double x = (Double) l[1] / sc - tw / 2.0, y = (Double) l[2] / sc;
            x = Math.max(2, Math.min(w / sc - tw - 2, x));
            y = Math.max(2, Math.min(h / sc - 11, y));
            Ships.mDraw.invoke(fr, t, (float) x, (float) y, (Integer) l[3]);
        }
        GL11.glPopMatrix();
    }

    /** Строка варпа HUD пилота. */
    static String warpLine() {
        double[] st = stats;
        long now = System.nanoTime();
        if (st != null && (st[6] <= 0 || st[5] <= 0)) return "Варп: нет привода";
        if (chargeNs != 0) return "Варп: зарядка " + (int) Math.ceil(Math.max(0, chargeSec - (now - chargeNs) / 1e9)) + " с";
        if (!hasStatus) return st == null ? "Варп: —" : "Варп: готов (J)";
        if (inCombat) return "Варп: в бою";
        double left = warpLeft - (now - statusNs) / 1e9;
        if (left > 0.05) return "Варп: " + (int) Math.ceil(left) + " с";
        return "Варп: готов (J)";
    }

    static void bar(double x, double y, double w, double h, double frac, float r, float g, float b) {
        frac = Math.max(0, Math.min(1, frac));
        GL11.glColor4f(0f, 0f, 0f, 0.45f);
        quad(x - 1, y - 1, w + 2, h + 2);
        GL11.glColor4f(r, g, b, 0.85f);
        quad(x, y, w * frac, h);
    }

    static void quad(double x, double y, double w, double h) {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2d(x, y);
        GL11.glVertex2d(x, y + h);
        GL11.glVertex2d(x + w, y + h);
        GL11.glVertex2d(x + w, y);
        GL11.glEnd();
    }

    /** HUD пилота v2 (внизу слева): скорость, корпус, щит, варп, цель, автопилот, сообщение, «F — выйти»; зарядка и вспышка. */
    static void drawPilot(Pilot p, Object fr, int w, int h, float sc) throws Exception {
        long now = System.nanoTime();
        Method draw = Ships.mDraw;
        double[] st = stats;
        List<String> lines = new ArrayList<String>();
        List<Integer> colors = new ArrayList<Integer>();
        lines.add("Скорость: " + Math.round(p.speed()) + " б/с" + (p.boost ? "  ФОРСАЖ" : ""));
        colors.add(0xFFFFFF);
        int hullRow = lines.size();
        lines.add(hasStatus && st != null ? "Корпус " + Math.round(hull) + "/" + Math.round(st[3]) : "Корпус —");
        colors.add(0xFFFFFF);
        int shieldRow = lines.size();
        lines.add(hasStatus && st != null ? "Щит " + Math.round(shield) + "/" + Math.round(st[4]) : "Щит —");
        colors.add(0xFFFFFF);
        lines.add(warpLine());
        colors.add(0x9FE8FF);
        Mark t = target();
        if (t != null) {
            double d = haveCam ? distTo(t) : Math.max(0, Math.sqrt(Ships.sq(t.x - p.x) + Ships.sq(t.y - p.y) + Ships.sq(t.z - p.z)) - t.radius);
            lines.add("Цель: " + t.name + " — " + dist(d) + " (N — сменить)");
        } else {
            lines.add(marks.isEmpty() ? "Цель: нет" : "Цель: нет (N — выбрать)");
        }
        colors.add(0xFFE040);
        if (p.auto) {
            lines.add("АВТОПИЛОТ (G — выкл.)");
            colors.add(0x60FF60);
        }
        String m = msg;
        if (m != null && now - msgNs < 4_000_000_000L) {
            lines.add(m);
            colors.add(msgColor);
        }
        lines.add("F — выйти");
        colors.add(0xFFD060);

        GL11.glPushMatrix();
        GL11.glScalef(sc, sc, 1f);
        float lh = 11f;
        float y0 = h / sc - 4f - lh * lines.size();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        if (hasStatus && st != null) {
            bar(8, y0 + lh * hullRow, 110, 9, st[3] > 0 ? hull / st[3] : 0, 0.85f, 0.15f, 0.15f);
            bar(8, y0 + lh * shieldRow, 110, 9, st[4] > 0 ? shield / st[4] : 0, 0.25f, 0.75f, 1f);
        }
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        for (int i = 0; i < lines.size(); i++) draw.invoke(fr, lines.get(i), 10f, y0 + lh * i, colors.get(i));
        GL11.glPopMatrix();

        // зарядка варпа — полоска по центру внизу
        if (chargeNs != 0) {
            double k = (now - chargeNs) / 1e9 / chargeSec;
            double bw = w * 0.3, bh = Math.max(6, h / 90.0), bx = (w - bw) / 2, by = h * 0.74;
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            bar(bx, by, bw, bh, k, 0.55f, 0.85f, 1f);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            String s = "Зарядка варпа";
            int tw = (Integer) Ships.mWidth.invoke(fr, s);
            GL11.glPushMatrix();
            GL11.glScalef(sc, sc, 1f);
            draw.invoke(fr, s, (float) (w / sc / 2 - tw / 2.0), (float) (by / sc - 11), 0x9FE8FF);
            GL11.glPopMatrix();
        }
        // прыжок — белая вспышка 0.4 с
        long f = flashNs;
        if (f != 0) {
            double a = 1 - (now - f) / 0.4e9;
            if (a <= 0) {
                flashNs = 0;
            } else {
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL11.glColor4f(1f, 1f, 1f, (float) a);
                quad(0, 0, w, h);
                GL11.glEnable(GL11.GL_TEXTURE_2D);
            }
        }
    }

    private Nav() {}
}
