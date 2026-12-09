package mc189.loader;

import net.minecraft.launchwrapper.Launch;
import org.lwjgl.BufferUtils;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Корабли v2, клиент (docs/SHIPS-V2.md, разделы 3–4): характеристики (STATS), состояние (STATUS), варп, метки навигации
 * (MARKS/NAV), автопилот, клавиши N/G/J, метки на экране и дополнения HUD пилота.
 *
 *   S→C MC189|Ship: 6 STATS f32×7 | 7 STATUS f32 hull, f32 shield, f32 warp_left, u8 бой | 8 WARP_CHARGE f32 с |
 *                   9 WARP_CANCEL string | 10 WARP_JUMP f64 x,y,z, f32 q×4 | 11 MARKS u16 n, n×(string id, string название,
 *                   f64 x,y,z, f32 радиус, i32 цвет, u8 вид, string описание) | 12 NAV string id
 *   C→S MC189|ShipC: 4 WARP | 5 NAV string id
 * Навигация v2 (docs/NAV-V2.md): точки видны только в круге наведения вокруг прицела и в прямой видимости (выбранная —
 * всегда), ПКМ по наведённой — меню действий слева от прицела (колесо — выбор, ЛКМ/ПКМ — выполнить), в космосе
 * расстояния в км / световых годах. Окна — {@link Ui}.
 */
final class Nav {
    static final Charset UTF8 = Charset.forName("UTF-8");

    /** Цель навигации. Координаты — мировые (Y мира). Вид: 0 солнце, 1 планета, 2 станция, 3 корабль, 4 точка. */
    static final class Mark {
        String id, name, info = "";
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
        menu = null;
        menuInfo = false;
        hovered = null;
        losCache.clear();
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

    /**
     * MARKS (без байта операции — с позиции at): запись v2 с описанием в конце (NAV-V2 §4). Не сошлось по длине —
     * разбираем старую запись v1/v2 без описания (сервер ещё не обновлён).
     */
    static List<Mark> parseMarks(byte[] d, int at) {
        try {
            List<Mark> m = parseMarks(d, at, true);
            if (m != null) return m;
        } catch (RuntimeException ignored) {
        }
        return parseMarks(d, at, false);
    }

    static List<Mark> parseMarks(byte[] d, int at, boolean withInfo) {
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
            if (withInfo) m.info = str(d, p);
            out.add(m);
        }
        if (withInfo && p[0] != d.length) return null; // лишние/недостающие байты — не тот формат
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
            losCache.clear();
        } else if (op == 12) { // NAV
            navId = str(d, new int[] {1});
        } else {
            return false;
        }
        return true;
    }

    // ---------- отправка ----------

    /** Проверка без игры (Verify): пакеты складываются сюда вместо отправки. */
    static List<byte[]> sink;

    static void send(byte[] b) {
        List<byte[]> s = sink;
        if (s != null) s.add(b);
        else Ships.send(b);
    }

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

    /** Где автопилот останавливается: солнце — радиус + 300, станция/корабль/точка — 60. */
    static double stopDist(Mark m) {
        return m.kind <= 1 ? m.radius + 300 : 60;
    }

    /**
     * То же от места корабля: у планеты (в космосе) — s = 450 от поверхности модели в направлении корабля (вход
     * срабатывает на s = 300, docs/PLANETS-V3.md D.4), а не «радиус + 300» по шару.
     */
    static double stopDist(Mark m, Pilot p) {
        if (m.kind == 1 && m.radius >= 1 && Space.active) return Planet.stopDist(m.x, m.y, m.z, m.radius, p.x, p.y, p.z);
        return stopDist(m);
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
        if (p.steer(in, m.x, m.y, m.z, stopDist(m, p))) {
            p.auto = false;
            if (m.kind == 1 && Space.active) return "Автопилот: " + m.name + ". " + Planet.HINT;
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
                    send(navPacket(m.id));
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
            send(new byte[] {4});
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
        if (!navWorld() || marks.isEmpty()) {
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

    // ---------- единицы (NAV-V2 §2) ----------

    /** Расстояние: в космосе 1 блок = 1 км, от 1000 блоков — световые годы («39,7 св. лет»); на Земле — блоки, как раньше. */
    static String dist(double d) {
        return dist(d, Space.active);
    }

    static String dist(double d, boolean space) {
        if (!space) return d < 1000 ? Math.round(d) + " б" : String.format(Locale.ROOT, "%.1f км", d / 1000);
        long r = Math.round(d);
        if (r < 1000) return r + " км";
        return String.format(Locale.ROOT, "%.1f", d / 1000).replace('.', ',') + " св. лет";
    }

    /** Скорость: в космосе км/с, на Земле б/с. */
    static String speedUnit() {
        return Space.active ? "км/с" : "б/с";
    }

    static String kindName(int kind) {
        switch (kind) {
            case 0: return "Звезда";
            case 1: return "Планета";
            case 2: return "Станция";
            case 3: return "Корабль";
            default: return "Точка";
        }
    }

    /** Метки видны: в космосе и в мире планеты (планеты v3). */
    static boolean navWorld() {
        return Space.active || Planet.env != null;
    }

    /** Разность «метка − камера» по X/Z: в замкнутом мире планеты — до ближайшего образа метки. */
    static double relX(Mark m) {
        return Planet.wrapD(m.x - camX);
    }

    static double relZ(Mark m) {
        return Planet.wrapD(m.z - camZ);
    }

    /** Расстояние от камеры до метки (до поверхности: минус радиус). */
    static double distTo(Mark m) {
        double dx = relX(m), dy = m.y - camY, dz = relZ(m);
        return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - m.radius);
    }

    // ---------- видимость точек (NAV-V2 §5) ----------

    /** Радиус круга наведения вокруг центра экрана — доля высоты экрана (круг не рисуется). */
    static final double HOVER_R = 0.09;
    /** Прямая видимость проверяется на столько блоков (дальше чанков нет — считаем видно). */
    static final double LOS_MAX = 256;

    /** Проекция (код project: 0 — на экране) внутри круга наведения? */
    static boolean inCircle(int code, double sx, double sy, double w, double h) {
        return code == 0 && Math.hypot(sx - w / 2, sy - h / 2) <= HOVER_R * h;
    }

    /** Рисовать ли точку: выбранная (или с открытым меню) — всегда, иначе — в круге и в прямой видимости. */
    static boolean shown(boolean selected, boolean inCircle, boolean los) {
        return selected || inCircle && los;
    }

    /** Непрозрачный блок мира (мировые целые координаты). */
    interface Opaque {
        boolean at(int bx, int by, int bz);
    }

    /**
     * Луч от (ox,oy,oz) к (tx,ty,tz) по клеткам (Amanatides–Woo) не дальше maxD: true — ни одна клетка не занята.
     * Клетка глаз не проверяется, последние 1.5 блока перед целью — тоже (точка может стоять в блоке).
     */
    static boolean clear(double ox, double oy, double oz, double tx, double ty, double tz, double maxD, Opaque o) {
        double dx = tx - ox, dy = ty - oy, dz = tz - oz;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-6) return true;
        dx /= len;
        dy /= len;
        dz /= len;
        double end = Math.min(len - 1.5, maxD);
        if (end <= 0) return true;
        int x = (int) Math.floor(ox), y = (int) Math.floor(oy), z = (int) Math.floor(oz);
        int sx = dx > 0 ? 1 : -1, sy = dy > 0 ? 1 : -1, sz = dz > 0 ? 1 : -1;
        double inf = Double.MAX_VALUE;
        double tdx = Math.abs(dx) > 1e-12 ? 1 / Math.abs(dx) : inf;
        double tdy = Math.abs(dy) > 1e-12 ? 1 / Math.abs(dy) : inf;
        double tdz = Math.abs(dz) > 1e-12 ? 1 / Math.abs(dz) : inf;
        double tmx = tdx == inf ? inf : (dx > 0 ? x + 1 - ox : ox - x) * tdx;
        double tmy = tdy == inf ? inf : (dy > 0 ? y + 1 - oy : oy - y) * tdy;
        double tmz = tdz == inf ? inf : (dz > 0 ? z + 1 - oz : oz - z) * tdz;
        for (int i = 0; i < 4096; i++) {
            double t;
            if (tmx < tmy && tmx < tmz) {
                x += sx;
                t = tmx;
                tmx += tdx;
            } else if (tmy < tmz) {
                y += sy;
                t = tmy;
                tmy += tdy;
            } else {
                z += sz;
                t = tmz;
                tmz += tdz;
            }
            if (t > end) return true;
            if (o.at(x, y, z)) return false;
        }
        return true;
    }

    static Method mMaterial, mBlocksMove;

    /** Клетки мира клиента: мировой Y → окна (минус wy); вне окна и незагруженное — прозрачно; трава/вода — прозрачны. */
    static final class WorldOpaque implements Opaque {
        final Object world;
        int lcx = Integer.MIN_VALUE, lcz;
        boolean lEmpty;

        WorldOpaque(Object world) {
            this.world = world;
        }

        @Override
        public boolean at(int bx, int by, int bz) {
            try {
                int cy = by - Tall.wy;
                if (cy < 0 || cy >= TallView.H) return false;
                int cx = bx >> 4, cz = bz >> 4;
                if (cx != lcx || cz != lcz) {
                    Object chunk = Ships.mGetChunk.invoke(world, cx, cz);
                    lEmpty = chunk == null || (Boolean) Ships.mChunkEmpty.invoke(chunk);
                    lcx = cx;
                    lcz = cz;
                }
                if (lEmpty) return false;
                Object st = Ships.mGetState.invoke(world, Tall.kPos.newInstance(bx, cy, bz));
                if (st == null) return false;
                Object blk = Ships.mStateBlock.invoke(st);
                if (mMaterial == null) {
                    Method a = Class.forName("afh", false, Launch.classLoader).getDeclaredMethod("t");
                    Method b = Class.forName("arm", false, Launch.classLoader).getDeclaredMethod("c");
                    a.setAccessible(true);
                    b.setAccessible(true);
                    mBlocksMove = b;
                    mMaterial = a;
                }
                return (Boolean) mBlocksMove.invoke(mMaterial.invoke(blk)); // Material.blocksMovement: воздух/трава/вода — нет
            } catch (Throwable t) {
                return false;
            }
        }
    }

    /** id → {когда, видно ли}: лучи пересчитываются не чаще раза в 150 мс. */
    static final Map<String, long[]> losCache = new java.util.concurrent.ConcurrentHashMap<String, long[]>();

    /** Прямая видимость метки от глаз камеры (без мира — видно). */
    static boolean los(Mark m) {
        long now = System.nanoTime();
        long[] c = losCache.get(m.id);
        if (c != null && now - c[0] < 150_000_000L) return c[1] != 0;
        boolean v = true;
        try {
            Ships.ensure();
            Object world = Ships.ready ? Tall.fMcWorld.get(Ships.mc()) : null;
            if (world != null) v = clear(camX, camY + Ships.EYE, camZ, camX + relX(m), m.y, camZ + relZ(m), LOS_MAX, new WorldOpaque(world));
        } catch (Throwable t) {
            v = true;
        }
        losCache.put(m.id, new long[] {now, v ? 1 : 0});
        return v;
    }

    /** Угол (°) между взглядом камеры и направлением на метку — по матрице вида кадра. */
    static double viewAngle(Mark m) {
        double rx = relX(m), ry = m.y - camY, rz = relZ(m);
        float[] mv = MV;
        double ex = mv[0] * rx + mv[4] * ry + mv[8] * rz + mv[12];
        double ey = mv[1] * rx + mv[5] * ry + mv[9] * rz + mv[13];
        double ez = mv[2] * rx + mv[6] * ry + mv[10] * rz + mv[14];
        double l = Math.sqrt(ex * ex + ey * ey + ez * ez);
        if (l < 1e-9) return 0;
        return Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, -ez / l))));
    }

    /** Наведённая точка (ближайшая к центру из видимых в круге) и когда посчитана (кадр HUD). */
    static volatile Mark hovered;
    static volatile long hoverNs;

    static Mark hoverFresh() {
        Mark h = hovered;
        return h != null && System.nanoTime() - hoverNs < 250_000_000L ? h : null;
    }

    // ---------- меню действий (NAV-V2 §6) ----------

    static final int I_ROUTE = 0, I_INFO = 1, I_WARP = 2, I_AUTO = 3, I_CLOSE = 4;
    static final String[][] ICONS = {Ui.ICON_ROUTE, Ui.ICON_INFO, Ui.ICON_WARP, Ui.ICON_AUTO, Ui.ICON_CLOSE};
    /** Отвод взгляда от точки больше этого (°) — меню закрывается. */
    static final double MENU_LOOK = 25;

    static volatile Mark menu;
    static int menuSel;
    static boolean menuInfo;
    /** Клик, открывший/выполнивший меню, ещё зажат: повтор ПКМ, ломание ЛКМ — не пускаем, пока не отпустят. */
    static volatile boolean swallowL, swallowR;

    static String[] menuLabels(Mark m) {
        return new String[] {m.id.equals(navId) ? "Снять маршрут" : "Проложить маршрут", "Информация", "Варп в сторону точки",
                "Автопилот к точке", "Закрыть"};
    }

    /** Есть ли у пилота варп-привод (по STATS). */
    static boolean warpDrive() {
        double[] st = stats;
        return Ships.pilot != null && st != null && st[5] > 0 && st[6] > 0;
    }

    static boolean[] menuOn(Mark m) {
        boolean pilot = Ships.pilot != null;
        return new boolean[] {true, true, warpDrive(), pilot, true};
    }

    static void openMenu(Mark m) {
        menu = m;
        menuInfo = false;
        menuSel = Ui.first(menuOn(m));
    }

    static void closeMenu() {
        menu = null;
        menuInfo = false;
    }

    /** Когда HUD с меню рисовался последний раз (F1 прячет HUD — меню тогда не должно ловить клики). */
    static volatile long drawnNs;

    /** Открытое меню, если его сейчас видно; невидимое (F1, окно) — закрыть. */
    static Mark liveMenu() {
        if (menu != null && System.nanoTime() - drawnNs > 300_000_000L) closeMenu();
        return menu;
    }

    static Mark find(String id) {
        for (Mark m : marks) if (m.id.equals(id)) return m;
        return null;
    }

    /** Колесо мыши: при открытом меню двигает выбор (вверх — к первому пункту), хотбар не листается. */
    static boolean wheel(int d) {
        Mark m = liveMenu();
        if (m == null || d == 0) return false;
        menuSel = Ui.step(menuSel, d > 0 ? -1 : 1, menuOn(m));
        return true;
    }

    /** Выполнить выбранный пункт. */
    static void activate() {
        Mark m = menu;
        if (m == null) return;
        boolean[] on = menuOn(m);
        int i = menuSel;
        if (i < 0 || i >= on.length || !on[i]) return;
        if (i == I_INFO) {
            menuInfo = !menuInfo;
            return;
        }
        closeMenu();
        if (i == I_ROUTE) toggleRoute(m);
        else if (i == I_WARP) warpTo(m);
        else if (i == I_AUTO) autoTo(m);
    }

    // ---------- действия с точкой (меню ПКМ и навигатор, docs/UI-V1.md §4) ----------

    /** Проложить маршрут к точке или снять его, если она уже выбрана (NAV id / NAV ""). */
    static void toggleRoute(Mark m) {
        if (m.id.equals(navId)) {
            navId = "";
            send(navPacket(""));
            say("Маршрут снят", Ui.DIM);
        } else {
            navId = m.id; // сервер подтвердит NAV-ом
            send(navPacket(m.id));
            say("Маршрут: " + m.name, Ui.ACCENT);
        }
    }

    /** Варп в сторону точки (пилоту с приводом): NAV id, если не выбрана, + WARP. false — не начали. */
    static boolean warpTo(Mark m) {
        if (chargeNs != 0) {
            say("Варп уже заряжается (J — отмена)", 0xFFD060);
            return false;
        }
        if (!m.id.equals(navId)) {
            navId = m.id;
            send(navPacket(m.id));
        }
        send(new byte[] {4});
        say("Варп в сторону: " + m.name, 0x9FE8FF);
        return true;
    }

    /** Автопилот к точке (пилоту): NAV id, если не выбрана, + автопилот. false — не пилот. */
    static boolean autoTo(Mark m) {
        Pilot p = Ships.pilot;
        if (p == null) return false;
        if (!m.id.equals(navId)) {
            navId = m.id;
            send(navPacket(m.id));
        }
        p.auto = true;
        say("Автопилот: " + m.name, 0x60FF60);
        return true;
    }

    /** ЛКМ (из Ships.leftClick): при открытом меню — выполнить пункт; true — клик съеден. */
    static boolean leftClick() {
        if (liveMenu() == null) return false;
        swallowL = true;
        activate();
        return true;
    }

    /**
     * ПКМ (из Ships.rightClick, пешком и в корабле): открыть меню по наведённой точке; при открытом — выполнить пункт,
     * если взгляд всё ещё на этой точке, иначе закрыть; при открытой «Информации» — закрыть её. true — клик съеден.
     */
    static boolean rightClick() {
        if (swallowR) return true; // повтор зажатой ПКМ
        Mark m = liveMenu();
        if (m != null) {
            swallowR = true;
            Mark h = hoverFresh();
            if (menuInfo) menuInfo = false;
            else if (h != null && h.id.equals(m.id)) activate();
            else closeMenu();
            return true;
        }
        if (!navWorld()) return false;
        Mark h = hoverFresh();
        if (h == null) return false;
        if (Ships.pilot == null && pickBlocked()) return false; // пешком перед блоком/существом ПКМ — игре
        openMenu(h);
        swallowR = true;
        return true;
    }

    /** Пешком: прицел игры на блоке или существе (ПКМ тогда — игре). */
    static boolean pickBlocked() {
        try {
            Ships.ensure();
            if (!Ships.ready) return false;
            Object hit = Ships.fPick.get(Ships.mc());
            return hit != null && !"MISS".equals(String.valueOf(Ships.fHitType.get(hit)));
        } catch (Throwable t) {
            return false;
        }
    }

    /** Esc (вместо меню паузы): закрыть «Информацию», затем меню; true — паузу не открывать. */
    static boolean escape() {
        if (liveMenu() == null) return false;
        if (menuInfo) menuInfo = false;
        else closeMenu();
        return true;
    }

    /** Ломание блока зажатой ЛКМ: пока меню открыто или выполнивший его клик не отпущен — нет. */
    static boolean blockClick(boolean held) {
        return held && liveMenu() == null && !swallowL;
    }

    static Field fKUse, fKAtt;

    /** Тик игрока (любого, не только пилота): отпущенные кнопки, меню при открытом окне/вне космоса/без точки — закрыть. */
    static void tick() {
        try {
            Ships.ensure();
            if (!Ships.ready) return;
            Object mc = Ships.mc();
            Object gs = Ships.fGs.get(mc);
            if (fKUse == null) {
                fKUse = Ships.f(gs.getClass(), "ag");
                fKAtt = Ships.f(gs.getClass(), "ai");
            }
            if (swallowR && !Ships.down(gs, fKUse)) swallowR = false;
            if (swallowL && !Ships.down(gs, fKAtt)) swallowL = false;
            Mark m = menu;
            if (m == null) return;
            if (Ships.fScreen.get(mc) != null || !navWorld()) {
                closeMenu();
                return;
            }
            Mark cur = find(m.id); // MARKS обновились — та же точка новым объектом
            if (cur == null) closeMenu();
            else if (cur != m) menu = cur;
        } catch (Throwable t) {
            // не мешаем игре
        }
    }

    // ---------- рисование (HUD, пиксели экрана, начало — верх-лево) ----------

    /**
     * Метки на экране: выбранная — всегда (вне экрана — у края со стрелкой), остальные — только в круге наведения и в
     * прямой видимости; наведённая — крупнее, с расстоянием и подсказкой. Считает {@link #hovered}. sc — масштаб интерфейса.
     */
    static void drawMarks(Object fr, int w, int h, int sc) throws Exception {
        drawnNs = System.nanoTime();
        List<Mark> ms = marks;
        if (!haveCam || !navWorld() || ms.isEmpty()) {
            hovered = null;
            return;
        }
        Pilot pl = Ships.pilot;
        String own = pl != null ? "ship" + pl.id : null;
        String sel = navId;
        Mark mn = menu;
        if (mn != null && viewAngle(mn) > MENU_LOOK) { // отвели взгляд от точки меню
            closeMenu();
            mn = null;
        }
        double u = h / 54.0, cx = w / 2.0, cy = h / 2.0;
        List<Object[]> vis = new ArrayList<Object[]>(); // {метка, x, y, код, выбрана?, в круге?}
        Mark hov = null;
        double hovD = Double.MAX_VALUE;
        for (Mark m : ms) {
            if (m.id.equals(own)) continue; // свой корабль, в котором сидим
            double rx = relX(m), ry = m.y - camY, rz = relZ(m);
            if (rx * rx + ry * ry + rz * rz < 64) continue;
            boolean isSel = m.id.equals(sel) || mn != null && m.id.equals(mn.id);
            // пешком у своего корабля: ПКМ по нему — посадка, а не меню (метка близкого корабля не наводится)
            if (pl == null && m.kind == 3 && !isSel && rx * rx + ry * ry + rz * rz < 40 * 40) continue;
            double[] pos = new double[2];
            int code = project(MV, PR, rx, ry, rz, w, h, pos);
            boolean inC = inCircle(code, pos[0], pos[1], w, h);
            boolean los = inC && los(m); // лучи — только для точек в круге
            if (!shown(isSel, inC, los)) continue;
            if (inC && los) {
                double dc = Math.hypot(pos[0] - cx, pos[1] - cy);
                if (dc < hovD) {
                    hovD = dc;
                    hov = m;
                }
            }
            vis.add(new Object[] {m, pos[0], pos[1], code, isSel && m.id.equals(sel), inC && los});
        }
        hovered = hov;
        hoverNs = System.nanoTime();
        boolean hint = mn == null && (pl != null || !pickBlocked());

        Ui.flat();
        for (Object[] v : vis) {
            Mark m = (Mark) v[0];
            double x = (Double) v[1], y = (Double) v[2];
            int code = (Integer) v[3];
            boolean isSel = (Boolean) v[4], isHov = m == hov || mn != null && m.id.equals(mn.id);
            float r = isSel ? 1f : isHov ? 0.62f : 0.72f, g = isSel ? 0.85f : isHov ? 0.71f : 0.72f, b = isSel ? 0.2f : isHov ? 1f : 0.72f;
            float a = isSel || isHov ? 1f : 0.8f;
            double s = isHov ? u * 0.95 : isSel ? u * 0.8 : u * 0.6;
            GL11.glColor4f(r, g, b, a);
            if (m.kind <= 1) { // солнце/планета — кружок
                GL11.glBegin(GL11.GL_LINE_LOOP);
                for (int i = 0; i < 20; i++) GL11.glVertex2d(x + Math.cos(i * Math.PI / 10) * s, y + Math.sin(i * Math.PI / 10) * s);
                GL11.glEnd();
            } else { // станция/корабль/точка — ромб
                GL11.glBegin(GL11.GL_LINE_LOOP);
                GL11.glVertex2d(x, y - s);
                GL11.glVertex2d(x + s, y);
                GL11.glVertex2d(x, y + s);
                GL11.glVertex2d(x - s, y);
                GL11.glEnd();
            }
            if (isHov) { // уголки-скобки вокруг наведённой
                double k = s + u * 0.45, e = u * 0.4;
                GL11.glBegin(GL11.GL_LINES);
                for (int sxn = -1; sxn <= 1; sxn += 2)
                    for (int syn = -1; syn <= 1; syn += 2) {
                        GL11.glVertex2d(x + sxn * k, y + syn * k);
                        GL11.glVertex2d(x + sxn * (k - e), y + syn * k);
                        GL11.glVertex2d(x + sxn * k, y + syn * k);
                        GL11.glVertex2d(x + sxn * k, y + syn * (k - e));
                    }
                GL11.glEnd();
            }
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
        }
        // подписи — в пикселях интерфейса
        GL11.glPushMatrix();
        GL11.glScalef(sc, sc, 1f);
        int gw = w / sc, gh = h / sc;
        for (Object[] v : vis) {
            Mark m = (Mark) v[0];
            boolean isSel = (Boolean) v[4], isHov = m == hov || mn != null && m.id.equals(mn.id);
            if (mn != null && m.id.equals(mn.id)) continue; // название и расстояние — в шапке меню
            double s = (isHov ? u * 0.95 : isSel ? u * 0.8 : u * 0.6) / sc;
            String main = isHov || isSel ? m.name + " · " + dist(distTo(m)) : m.name;
            String sub = isHov && m == hov && hint ? "ПКМ — действия" : null;
            int tw = Ui.width(fr, main), sw = sub != null ? Ui.width(fr, sub) : 0, bw = Math.max(tw, sw) + 6;
            int bh = sub != null ? 2 * Ui.LINE + 4 : Ui.LINE + 3;
            int x = (int) Math.round((Double) v[1] / sc - bw / 2.0), y = (int) Math.round((Double) v[2] / sc + s + 3);
            x = Math.max(2, Math.min(gw - bw - 2, x));
            y = Math.max(2, Math.min(gh - bh - 2, y));
            Ui.flat();
            Ui.rect(x, y, bw, bh, 0xB00B0D12);
            int col = isSel ? 0xFFE040 : isHov ? Ui.TEXT : 0xC8C8C8;
            Ui.text(fr, main, x + 3, y + 2, col);
            if (sub != null) Ui.text(fr, sub, x + 3 + (bw - 6 - sw) / 2.0, y + 2 + Ui.LINE + 1, Ui.DIM);
        }
        GL11.glPopMatrix();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    /** Меню действий слева от прицела и «Информация» справа (если открыты). */
    static void drawMenu(Object fr, int w, int h, int sc) throws Exception {
        Mark m = menu;
        if (m == null) return;
        String[] labels = menuLabels(m);
        boolean[] on = menuOn(m);
        if (menuSel < 0 || menuSel >= on.length || !on[menuSel]) menuSel = Ui.step(menuSel, 1, on);
        GL11.glPushMatrix();
        GL11.glScalef(sc, sc, 1f);
        int gh = h / sc;
        final int pad = 6, ih = 16, gap = 2;
        String head = "Навигация";
        String sub = dist(distTo(m));
        String hint = "Колесо — выбор · ЛКМ — выполнить";
        int cw = Math.max(Ui.headerWidth(fr, head), Ui.width(fr, m.name) + 6 + Ui.width(fr, sub));
        for (String l : labels) cw = Math.max(cw, 8 + 6 + Ui.width(fr, l) + 10);
        cw = Math.max(cw, Ui.width(fr, hint));
        int mw = Math.max(132, cw + 2 * pad + 2);
        int mh = pad + 8 + 5 + Ui.LINE + 6 + labels.length * (ih + gap) - gap + 6 + Ui.LINE + pad - 1;
        int right = (int) Math.floor((w / 2.0 - 0.03 * w) / sc);
        int x = right - mw, y = gh / 2 - mh / 2;
        Ui.flat();
        Ui.panel(x, y, mw, mh);
        int cy = y + pad;
        Ui.header(fr, head, x + pad + 1, cy, Ui.ACCENT);
        cy += 8 + 5;
        Ui.text(fr, m.name, x + pad + 1, cy, Ui.TEXT);
        Ui.text(fr, sub, x + pad + 1 + Ui.width(fr, m.name) + 6, cy, Ui.DIM);
        cy += Ui.LINE + 6;
        for (int i = 0; i < labels.length; i++) {
            boolean s = i == menuSel, en = on[i];
            Ui.flat();
            Ui.item(x + pad, cy, mw - 2 * pad, ih, s && en);
            int tc = !en ? Ui.OFF : s ? Ui.TEXT : 0xD5DAE6;
            Ui.icon(ICONS[i], x + pad + 5, cy + 4, 0xFF000000 | (!en ? Ui.OFF : s ? Ui.TEXT : Ui.ACCENT));
            Ui.text(fr, labels[i], x + pad + 5 + 8 + 6, cy + 4, tc);
            cy += ih + gap;
        }
        cy += 6 - gap;
        Ui.text(fr, hint, x + pad + 1, cy, Ui.DIM);
        if (menuInfo) drawInfo(fr, m, (int) Math.ceil((w / 2.0 + 0.03 * w) / sc), y, mh);
        GL11.glPopMatrix();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    /** Панель «Информация» (пиксели интерфейса): заголовок — название, вид, расстояние, радиус, описание с переносами. */
    static void drawInfo(Object fr, Mark m, int x, int menuY, int menuH) throws Exception {
        final int pad = 6, iw = 176, inner = iw - 2 * pad - 2;
        String[][] rows = {{"Вид", kindName(m.kind)}, {"Расстояние", dist(distTo(m))},
                {"Радиус", m.radius >= 1 ? Math.round(m.radius) + (Space.active ? " км" : " б") : "—"}};
        String info = m.info == null || m.info.isEmpty() ? "Описания нет." : m.info;
        List<String> desc = Ui.wrap(fr, info, inner);
        String head = m.name; // длинное название в одну строку заголовка не влезет — режем с «…»
        while (Ui.headerWidth(fr, head) > inner && head.length() > 1) head = head.substring(0, head.length() - 1);
        if (!head.equals(m.name)) head = head.substring(0, Math.max(1, head.length() - 1)) + "…";
        int ih = pad + 8 + 6 + rows.length * (Ui.LINE + 2) + 4 + 1 + 5 + desc.size() * (Ui.LINE + 1) + 4 + Ui.LINE + pad - 1;
        int y = Math.max(2, menuY + menuH / 2 - ih / 2);
        Ui.flat();
        Ui.panel(x, y, iw, ih);
        int cy = y + pad;
        Ui.header(fr, head, x + pad + 1, cy, Ui.ACCENT);
        cy += 8 + 6;
        for (String[] r : rows) {
            Ui.text(fr, r[0], x + pad + 1, cy, Ui.DIM);
            Ui.text(fr, r[1], x + iw - pad - 1 - Ui.width(fr, r[1]), cy, Ui.TEXT);
            cy += Ui.LINE + 2;
        }
        cy += 2;
        Ui.flat();
        Ui.rect(x + pad, cy, iw - 2 * pad, 1, Ui.EDGE);
        cy += 1 + 5;
        for (String l : desc) {
            Ui.text(fr, l, x + pad + 1, cy, 0xD5DAE6);
            cy += Ui.LINE + 1;
        }
        cy += 4;
        Ui.text(fr, "ПКМ / Esc — скрыть", x + pad + 1, cy, Ui.DIM);
    }

    /** Пешему: сообщение действия (маршрут, варп) — небольшая плашка под прицелом. */
    static void drawMsg(Object fr, int w, int h, int sc) throws Exception {
        String m = msg;
        if (m == null || System.nanoTime() - msgNs > 3_000_000_000L) return;
        GL11.glPushMatrix();
        GL11.glScalef(sc, sc, 1f);
        int tw = Ui.width(fr, m), bw = tw + 14, bh = Ui.LINE + 10;
        int x = (w / sc - bw) / 2, y = (int) (h * 0.62 / sc);
        Ui.flat();
        Ui.panel(x, y, bw, bh);
        Ui.text(fr, m, x + 7, y + 5, msgColor);
        GL11.glPopMatrix();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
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

    static void quad(double x, double y, double w, double h) {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2d(x, y);
        GL11.glVertex2d(x, y + h);
        GL11.glVertex2d(x + w, y + h);
        GL11.glVertex2d(x + w, y);
        GL11.glEnd();
    }

    /**
     * HUD пилота (внизу слева, панель в стиле Ui): скорость, корпус и щит полосками, варп, цель, автопилот, сообщение,
     * клавиши; зарядка варпа — панель с полоской по центру внизу; прыжок — белая вспышка.
     */
    static void drawPilot(Pilot p, Object fr, int w, int h, int sc) throws Exception {
        long now = System.nanoTime();
        double[] st = stats;
        boolean stat = hasStatus && st != null;
        List<String[]> rows = new ArrayList<String[]>(); // {вид, левый текст, правый текст, цвет}
        rows.add(new String[] {"kv", "Скорость", Math.round(p.speed()) + " " + speedUnit() + (p.boost ? "  ФОРСАЖ" : ""), "FFFFFF"});
        rows.add(new String[] {"bar", "Корпус", stat ? Math.round(hull) + "/" + Math.round(st[3]) : "—", "D94848"});
        rows.add(new String[] {"bar", "Щит", stat ? Math.round(shield) + "/" + Math.round(st[4]) : "—", "4CA8F5"});
        rows.add(new String[] {"t", warpLine(), null, "9FE8FF"});
        String dl = Drill.line(); // бур корабля (docs/TOWERS-DRILL-5G.md §10.7)
        if (dl != null) rows.add(new String[] {"t", dl, null, Integer.toHexString(Drill.color())});
        Mark t = target();
        if (t != null) {
            double d = haveCam ? distTo(t) : Math.max(0, Math.sqrt(Ships.sq(t.x - p.x) + Ships.sq(t.y - p.y) + Ships.sq(t.z - p.z)) - t.radius);
            rows.add(new String[] {"t", "Цель: " + t.name + " — " + dist(d) + " (N)", null, "FFE040"});
        } else {
            rows.add(new String[] {"t", marks.isEmpty() ? "Цель: нет" : "Цель: нет (N — выбрать)", null, "FFE040"});
        }
        if (p.auto) rows.add(new String[] {"t", "АВТОПИЛОТ (G — выкл.)", null, "60FF60"});
        String m = msg;
        if (m != null && now - msgNs < 4_000_000_000L) rows.add(new String[] {"t", m, null, Integer.toHexString(msgColor & 0xFFFFFF)});
        rows.add(new String[] {"t", Drill.has ? "ЛКМ — бур · G — автопилот · F — выйти" : "G — автопилот · F — выйти", null, Integer.toHexString(Ui.DIM)});

        GL11.glPushMatrix();
        GL11.glScalef(sc, sc, 1f);
        int gw = w / sc, gh = h / sc;
        final int pad = 6, rh = Ui.LINE + 3, barW = 64;
        int cw = Ui.headerWidth(fr, "Корабль"), lc = 0; // lc — колонка значений после подписей
        for (String[] r : rows) if (!r[0].equals("t")) lc = Math.max(lc, Ui.width(fr, r[1]) + 6);
        for (String[] r : rows) {
            int lw = Ui.width(fr, r[1]);
            if (r[0].equals("kv")) lw = lc + Ui.width(fr, r[2]);
            else if (r[0].equals("bar")) lw = lc + barW + 6 + Ui.width(fr, r[2]);
            cw = Math.max(cw, lw);
        }
        int pw = cw + 2 * pad + 2, ph = pad + 8 + 6 + rows.size() * rh + pad - 3;
        int x = 4, y = gh - 4 - ph;
        Ui.flat();
        Ui.panel(x, y, pw, ph);
        int cy = y + pad;
        Ui.header(fr, "Корабль", x + pad + 1, cy, Ui.ACCENT);
        cy += 8 + 6;
        for (String[] r : rows) {
            int col = Integer.parseInt(r[3], 16);
            if (r[0].equals("kv")) {
                Ui.text(fr, r[1], x + pad + 1, cy, Ui.DIM);
                Ui.text(fr, r[2], x + pad + 1 + lc, cy, Ui.TEXT);
            } else if (r[0].equals("bar")) {
                Ui.text(fr, r[1], x + pad + 1, cy, Ui.DIM);
                double frac = !stat ? 0 : r[1].equals("Корпус") ? (st[3] > 0 ? hull / st[3] : 0) : (st[4] > 0 ? shield / st[4] : 0);
                Ui.flat();
                Ui.bar(x + pad + 1 + lc, cy, barW, 8, frac, 0xFF000000 | col);
                Ui.text(fr, r[2], x + pad + 1 + lc + barW + 6, cy, Ui.TEXT);
            } else {
                Ui.text(fr, r[1], x + pad + 1, cy, col);
            }
            cy += rh;
        }
        // зарядка варпа — панель с полоской по центру внизу
        if (chargeNs != 0) {
            double k = (now - chargeNs) / 1e9 / chargeSec;
            int bw = Math.max(120, gw * 3 / 10), bx = (gw - bw) / 2, by = (int) (gh * 0.72);
            Ui.flat();
            Ui.panel(bx - 8, by - 18, bw + 16, 34);
            Ui.header(fr, "Зарядка варпа", bx, by - 12, Ui.ACCENT);
            Ui.flat();
            Ui.bar(bx, by, bw, 9, k, 0xFF4C6EF5);
        }
        GL11.glPopMatrix();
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
            }
        }
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    private Nav() {}
}
