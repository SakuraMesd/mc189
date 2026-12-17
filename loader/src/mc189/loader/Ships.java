package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.launchwrapper.Launch;
import org.lwjgl.BufferUtils;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Корабли (порт полёта из HokaOdyssey/vessels): сетка модели из mc189_ships/&lt;вид&gt;.json рисуется всем (display list,
 * один вызов на корабль, в конце RenderGlobal.renderEntities), ПКМ по кораблю — посадка, дальше полёт ({@link Pilot}),
 * камера жёстко на корабле с креном (вшито в начало EntityRenderer.orientCamera), F5 — вид сзади, F — выйти.
 *
 * Каналы (big-endian, строки — varint-длина + UTF-8; позиции — МИРОВЫЕ, Y мира, не окна клиента):
 *   S→C MC189|Ship: 1 SHOW id,вид,x,y,z,q(x y z w),eid пилота | 2 HIDE id | 3 START id,x,y,z,q | 4 END | 5 CORRECT x,y,z,q
 *   C→S MC189|ShipC: 1 POSE x,y,z,q (20 Гц) | 2 BOARD id | 3 EXIT
 * v2 (характеристики, варп, метки, автопилот; операции 6–12 и 4–5) — {@link Nav}, docs/SHIPS-V2.md.
 * Мировой Y → клиентский: минус Tall.wy (при сдвиге окна хранимые мировые координаты не меняются).
 */
public final class Ships {
    // ---------- виды ----------

    static final class Kind {
        String name, title;
        double scale, speed, boost, radius;
        double[] seat = new double[3], half = new double[3];
        float[] tris = new float[0];  // 18 на треугольник: 3×(x,y,z,u,v), нормаль
        float[] hull = new float[0];  // центры клеток корпуса в системе корабля
        int list = -1, tex = -1;      // GL: display list и текстура (создаются на потоке отрисовки)
        boolean glFailed;

        int triangles() {
            return tris.length / 18;
        }
    }

    static final Map<String, Kind> kinds = new HashMap<String, Kind>();
    static boolean kindsLoaded;

    /** mc189_ships.txt: kind;scale;seat;half;speed;boost;title. Сетки подгружаются по требованию. */
    static synchronized Kind kind(String name) {
        if (!kindsLoaded) {
            kindsLoaded = true;
            try {
                InputStream in = Ships.class.getResourceAsStream("/mc189_ships.txt");
                if (in != null) {
                    java.io.BufferedReader r = new java.io.BufferedReader(new InputStreamReader(in, "UTF-8"));
                    for (String line; (line = r.readLine()) != null; ) {
                        line = line.trim();
                        if (line.isEmpty() || line.startsWith("#")) continue;
                        String[] p = line.split(";");
                        Kind k = new Kind();
                        k.name = p[0];
                        k.scale = Double.parseDouble(p[1]);
                        k.seat = vec(p[2]);
                        k.half = vec(p[3]);
                        k.speed = Double.parseDouble(p[4]);
                        k.boost = Double.parseDouble(p[5]);
                        k.title = p.length > 6 ? p[6] : p[0];
                        k.radius = Math.sqrt(k.half[0] * k.half[0] + k.half[1] * k.half[1] + k.half[2] * k.half[2]);
                        kinds.put(k.name, k);
                    }
                    in.close();
                }
            } catch (Throwable t) {
                System.err.println("[ships] список видов: " + t);
            }
        }
        Kind k = kinds.get(name);
        if (k != null && k.tris.length == 0 && !k.glFailed) loadMesh(k);
        return k;
    }

    static double[] vec(String s) {
        String[] p = s.split(",");
        return new double[] {Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2])};
    }

    static void loadMesh(Kind k) {
        try {
            InputStream in = Ships.class.getResourceAsStream("/mc189_ships/" + k.name + ".json");
            if (in == null) {
                k.glFailed = true;
                return;
            }
            JsonObject o = new JsonParser().parse(new InputStreamReader(in, "UTF-8")).getAsJsonObject();
            in.close();
            JsonArray t = o.getAsJsonArray("tris");
            float[] tr = new float[t.size() * 18];
            for (int i = 0; i < t.size(); i++) {
                JsonArray a = t.get(i).getAsJsonArray();
                for (int j = 0; j < 18; j++) tr[i * 18 + j] = a.get(j).getAsFloat();
            }
            JsonArray h = o.getAsJsonArray("hull");
            float[] hu = new float[h.size() * 3];
            for (int i = 0; i < h.size(); i++) {
                JsonArray a = h.get(i).getAsJsonArray();
                for (int j = 0; j < 3; j++) hu[i * 3 + j] = a.get(j).getAsFloat();
            }
            k.tris = tr;
            k.hull = hu;
        } catch (Throwable t) {
            k.glFailed = true;
            System.err.println("[ships] сетка " + k.name + ": " + t);
        }
    }

    // ---------- корабли в мире ----------

    static final class Ship {
        int id, pilotEid = -1;
        Kind kind;
        double x, y, z;            // цель (мир)
        double[] q = Quat.id();
        double fx, fy, fz;         // откуда плавно едем
        double[] fq = Quat.id();
        long t0;

        /** Поза сейчас (между обновлениями ≈3 тика). */
        void pose(long now, double[] pos, double[][] rot) {
            double a = Math.min(1, Math.max(0, (now - t0) / 150e6));
            pos[0] = fx + (x - fx) * a;
            pos[1] = fy + (y - fy) * a;
            pos[2] = fz + (z - fz) * a;
            rot[0] = a >= 1 ? q : Quat.slerp(fq, q, a);
        }
    }

    static final Map<Integer, Ship> ships = new HashMap<Integer, Ship>();
    /** Мы за штурвалом (null — нет). */
    static volatile Pilot pilot;
    public static boolean isPiloting() { return pilot != null; }
    static volatile int shown;

    static void reset() {
        ships.clear();
        pilot = null;
        Nav.reset();
        Drill.reset();
        Screens.reset();
    }

    // ---------- сообщения сервера (главный поток) ----------

    static double f64(byte[] d, int at) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = v << 8 | (d[at + i] & 0xFF);
        return Double.longBitsToDouble(v);
    }

    static float f32(byte[] d, int at) {
        return Float.intBitsToFloat(Tall.i32(d, at));
    }

    static double[] quat(byte[] d, int at) {
        return Quat.norm(new double[] {f32(d, at), f32(d, at + 4), f32(d, at + 8), f32(d, at + 12)});
    }

    /** MC189|Ship от сервера. */
    static void onPayload(byte[] d) {
        if (d.length < 1) return;
        int op = d[0];
        if (op >= 13 && Drill.onPayload(d)) return; // бур корабля: DRILL_INFO, DRILL, BEAM
        if (op >= 6 && Nav.onPayload(d)) return;
        if (op == 1) { // SHOW
            int id = Tall.i32(d, 1);
            int[] at = {5};
            int n = Skins.varint(d, at);
            String kn = new String(d, at[0], n, java.nio.charset.Charset.forName("UTF-8"));
            int p = at[0] + n;
            double x = f64(d, p), y = f64(d, p + 8), z = f64(d, p + 16);
            double[] q = quat(d, p + 24);
            int eid = Tall.i32(d, p + 40);
            Pilot pl = pilot;
            if (pl != null && pl.id == id) return; // своим кораблём правим мы сами
            Ship s = ships.get(id);
            long now = System.nanoTime();
            if (s == null) {
                Kind k = kind(kn);
                if (k == null) return;
                s = new Ship();
                s.id = id;
                s.kind = k;
                s.fx = x; s.fy = y; s.fz = z; s.fq = q;
                ships.put(id, s);
            } else {
                double[][] r = new double[1][];
                double[] pos = new double[3];
                s.pose(now, pos, r);
                s.fx = pos[0]; s.fy = pos[1]; s.fz = pos[2]; s.fq = r[0];
            }
            s.x = x; s.y = y; s.z = z; s.q = q;
            s.t0 = now;
            s.pilotEid = eid;
        } else if (op == 2) { // HIDE
            int id = Tall.i32(d, 1);
            ships.remove(id);
            Drill.beams.remove(id);
            if (pilot != null && pilot.id == id) end(false);
        } else if (op == 3) { // START
            int id = Tall.i32(d, 1);
            Ship s = ships.get(id);
            if (s == null) { // корабля не знаем — отказаться
                send(new byte[] {3});
                return;
            }
            Pilot p = new Pilot(id, s.kind, f64(d, 5), f64(d, 13), f64(d, 21), quat(d, 29));
            Nav.startPilot(p);
            pilot = p;
            chaseView = false;
            chaseQ = null;
            lastView = null;
            lastCamNs = 0;
            exitTick = -100;
            fWas = true; // F, нажатая при посадке, — не выход
            System.out.println("[ships] посадка: корабль " + id + " (" + s.kind.name + ")");
        } else if (op == 4) { // END
            end(true);
        } else if (op == 5) { // CORRECT
            Pilot p = pilot;
            if (p != null) p.correct(f64(d, 1), f64(d, 9), f64(d, 17), quat(d, 25));
        }
    }

    static void end(boolean fromServer) {
        Pilot p = pilot;
        if (p == null) return;
        pilot = null;
        Nav.endPilot();
        Drill.endPilot();
        Ship s = ships.get(p.id);
        if (s != null) { // корабль остаётся там, где стоял
            s.x = s.fx = p.x; s.y = s.fy = p.y; s.z = s.fz = p.z;
            s.q = s.fq = p.q;
            s.pilotEid = -1;
        }
        try { // взгляд — туда же, куда смотрела камера
            if (lastView != null) {
                double[] f = Quat.rotate(lastView, 0, 0, 1);
                float yaw = (float) Math.toDegrees(Math.atan2(-f[0], f[2]));
                float pitch = (float) Math.toDegrees(Math.asin(Pilot.clamp(-f[1], -1, 1)));
                Object pl = Tall.fMcPlayer.get(Tall.fMcInst.get(null));
                if (pl != null) {
                    ensure();
                    fYaw.setFloat(pl, yaw); fPitch.setFloat(pl, pitch);
                    fPYaw.setFloat(pl, yaw); fPPitch.setFloat(pl, pitch);
                    fHead.setFloat(pl, yaw);
                }
            }
        } catch (Throwable t) {
            System.err.println("[ships] взгляд при выходе: " + t);
        }
        System.out.println("[ships] вышли из корабля " + p.id);
    }

    // ---------- отправка ----------

    static void send(byte[] data) {
        try {
            Object h = handler();
            if (h != null) Tall.sendBytes(h, "MC189|ShipC", data);
        } catch (Throwable t) {
            System.err.println("[ships] отправка: " + t);
        }
    }

    static Method mNetHandler;

    static Object handler() throws Exception {
        if (mNetHandler == null) {
            mNetHandler = Tall.cMc.getDeclaredMethod("u");
            mNetHandler.setAccessible(true);
        }
        return mNetHandler.invoke(Tall.fMcInst.get(null));
    }

    static void sendPose(Pilot p) {
        ByteBuffer b = ByteBuffer.allocate(1 + 24 + 16);
        b.put((byte) 1).putDouble(p.x).putDouble(p.y).putDouble(p.z);
        b.putFloat((float) p.q[0]).putFloat((float) p.q[1]).putFloat((float) p.q[2]).putFloat((float) p.q[3]);
        send(b.array());
    }

    // ---------- рефлексия по Minecraft ----------

    static boolean ready, failed;
    static Field fPX, fPY, fPZ, fPrX, fPrY, fPrZ, fMX, fMY, fMZ, fYaw, fPitch, fPYaw, fPPitch, fHead, fFall, fGround;
    static Field fGs, fScreen, fTimer, fPartial, fThird, fFov, fRd, fPick, fFont, fK_fwd, fK_left, fK_back, fK_right, fK_jump, fK_sneak, fK_sprint, fK_attack;
    static Method mSetPos, mKeyDown, mDraw, mWidth, mGetState, mStateBlock, mCollBox, mGetChunk, mChunkEmpty;
    static Field fHitType, fHitVec, fVx, fVy, fVz;

    static void ensure() {
        if (ready) return;
        try {
            ClassLoader cl = Launch.classLoader;
            Class<?> pk = Tall.cEntity, pr = Tall.cLiving, mc = Tall.cMc;
            Class<?> gs = Class.forName("avh", false, cl), kb = Class.forName("avb", false, cl), tm = Class.forName("avl", false, cl);
            Class<?> fr = Class.forName("avn", false, cl), st = Class.forName("alz", false, cl), bl = Class.forName("afh", false, cl);
            Class<?> hit = Class.forName("auh", false, cl), v3 = Class.forName("aui", false, cl), ch = Class.forName("amy", false, cl);
            fPX = f(pk, "s"); fPY = f(pk, "t"); fPZ = f(pk, "u");
            fPrX = f(pk, "p"); fPrY = f(pk, "q"); fPrZ = f(pk, "r");
            fMX = f(pk, "v"); fMY = f(pk, "w"); fMZ = f(pk, "x");
            fYaw = f(pk, "y"); fPitch = f(pk, "z"); fPYaw = f(pk, "A"); fPPitch = f(pk, "B");
            fFall = f(pk, "O"); fGround = f(pk, "C"); fHead = f(pr, "aK");
            fGs = f(mc, "t"); fScreen = f(mc, "m"); fTimer = f(mc, "Y"); fPartial = f(tm, "c"); fPick = f(mc, "s"); fFont = f(mc, "k");
            fThird = f(gs, "aB"); fFov = f(gs, "aI"); fRd = f(gs, "c");
            fK_fwd = f(gs, "Y"); fK_left = f(gs, "Z"); fK_back = f(gs, "aa"); fK_right = f(gs, "ab");
            fK_jump = f(gs, "ac"); fK_sneak = f(gs, "ad"); fK_sprint = f(gs, "ae"); fK_attack = f(gs, "ai");
            mSetPos = pk.getDeclaredMethod("b", double.class, double.class, double.class);
            mKeyDown = kb.getDeclaredMethod("d");
            mDraw = fr.getDeclaredMethod("a", String.class, float.class, float.class, int.class);
            mWidth = fr.getDeclaredMethod("a", String.class);
            mGetState = Tall.cWorld.getDeclaredMethod("p", Tall.cPos);
            mStateBlock = st.getDeclaredMethod("c");
            mCollBox = bl.getDeclaredMethod("a", Tall.cWorld, Tall.cPos, st);
            mGetChunk = Tall.cWorld.getDeclaredMethod("a", int.class, int.class);
            mChunkEmpty = ch.getDeclaredMethod("f");
            fHitType = f(hit, "a"); fHitVec = f(hit, "c");
            fVx = f(v3, "a"); fVy = f(v3, "b"); fVz = f(v3, "c");
            for (Method m : new Method[] {mSetPos, mKeyDown, mDraw, mWidth, mGetState, mStateBlock, mCollBox, mGetChunk, mChunkEmpty}) m.setAccessible(true);
            ready = true;
        } catch (Throwable t) {
            failed = true;
            System.err.println("[ships] имена игры не сошлись, корабли выключены: " + t);
        }
    }

    static Field f(Class<?> c, String n) throws Exception {
        Field f = c.getDeclaredField(n);
        f.setAccessible(true);
        return f;
    }

    static boolean down(Object gs, Field key) throws Exception {
        return (Boolean) mKeyDown.invoke(key.get(gs));
    }

    /** Окно в фокусе: зажатая ЛКМ при Alt+Tab (пауза при потере фокуса выключена) не держит бур включённым. */
    static boolean focused() {
        try {
            return org.lwjgl.opengl.Display.isActive();
        } catch (Throwable t) {
            return true;
        }
    }

    static Object mc() throws Exception {
        return Tall.fMcInst.get(null);
    }

    // ---------- столкновения с блоками мира ----------

    /**
     * Клетки мира: мировой Y → клиентский (минус wy); вне окна — занято. Незагруженный столбец — свободно: на быстром
     * корабле край загруженного был невидимой стеной (корабль вставал на месте); врезаться в ещё не пришедший рельеф
     * нельзя — внутри блоков корабль выходит свободно (Pilot.tick).
     */
    static final class WorldCollider implements Pilot.Collider {
        final Object world;

        WorldCollider(Object world) {
            this.world = world;
        }

        @Override
        public boolean solid(int bx, int by, int bz) {
            try {
                int cy = by - Tall.wy;
                if (cy < 0 || cy >= TallView.H) return true;
                Object chunk = mGetChunk.invoke(world, bx >> 4, bz >> 4);
                if (chunk == null || (Boolean) mChunkEmpty.invoke(chunk)) return false;
                Object pos = Tall.kPos.newInstance(bx, cy, bz);
                Object st = mGetState.invoke(world, pos);
                if (st == null) return false;
                Object blk = mStateBlock.invoke(st);
                return mCollBox.invoke(blk, world, pos, st) != null;
            } catch (Throwable t) {
                return true;
            }
        }
    }

    // ---------- тик пилота (вместо EntityPlayerSP.onUpdate, пока мы за штурвалом) ----------

    static final double EYE = 1.62;
    static boolean fWas;
    static long exitTick = -100;
    static boolean exitReq, chaseView;
    static boolean warned;

    /** Вшито в начало EntityPlayerSP.onUpdate: true — обновление игры пропустить. */
    public static boolean playerTick(Object player) {
        Tall.checkSession(); // вышли с нашего сервера — планета, космос, корабли сброшены
        Screens.tick(); // M — навигатор, H — ангар (docs/UI-V1.md)
        if (Nav.menu != null || Nav.swallowL || Nav.swallowR) Nav.tick(); // меню навигации: окна, отпущенные кнопки
        Planet.tick(); // переход на планету: READY на пике белого
        Pilot p = pilot;
        if (p == null) return false;
        ensure();
        if (failed) return false;
        try {
            Object mc = mc();
            Object world = Tall.fMcWorld.get(mc);
            if (world == null || Tall.fMcPlayer.get(mc) != player) return false;
            Object gs = fGs.get(mc);
            boolean free = fScreen.get(mc) == null;
            // F5 вместо «третьего лица» игры — наш вид сзади
            if (fThird.getInt(gs) != 0) {
                fThird.setInt(gs, 0);
                chaseView = !chaseView;
                chaseQ = null;
            }
            pollExit(free);
            Pilot.Input in = new Pilot.Input();
            if (free) {
                in.fwd = down(gs, fK_fwd);
                in.back = down(gs, fK_back);
                in.left = down(gs, fK_left);
                in.right = down(gs, fK_right);
                in.up = down(gs, fK_jump);
                in.down = down(gs, fK_sneak);
                in.sprint = down(gs, fK_sprint);
            }
            Nav.pollKeys(p, free);
            String am = Nav.autoTick(p, in);
            if (am != null) Nav.say(am, 0xFFD060);
            // бур: зажатая ЛКМ (меню навигации — первое; клик, выполнивший пункт меню, — не бур)
            Drill.tick(p, free && focused() && down(gs, fK_attack), Nav.liveMenu() != null || Nav.swallowL);
            if (Planet.holding()) p.correct(p.x, p.y, p.z, p.q); // переход: сервер держит корабль, ждём COMMIT
            else {
                if (Planet.inputK() < 0.5) in = new Pilot.Input(); // фаза C/L3: клавиши возвращаются с раскадровкой
                p.tick(in, new WorldCollider(world));
            }
            if (exitReq) {
                exitReq = false;
                if (p.tickNo - exitTick >= 10) { // не чаще раза в полсекунды, пока ждём END
                    exitTick = p.tickNo;
                    send(new byte[] {3});
                }
            }
            // игрок — на месте пилота (по нему сервер грузит чанки), сам не двигается
            double[] seat = Quat.rotate(p.q, p.kind.seat[0], p.kind.seat[1], p.kind.seat[2]);
            double ex = p.x + seat[0], ey = p.y + seat[1] - EYE - Tall.wy, ez = p.z + seat[2];
            fPrX.setDouble(player, fPX.getDouble(player));
            fPrY.setDouble(player, fPY.getDouble(player));
            fPrZ.setDouble(player, fPZ.getDouble(player));
            mSetPos.invoke(player, ex, ey, ez);
            fMX.setDouble(player, 0); fMY.setDouble(player, 0); fMZ.setDouble(player, 0);
            fFall.setFloat(player, 0);
            fGround.setBoolean(player, true);
            sendPose(p);
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                System.err.println("[ships] тик пилота: " + t);
                t.printStackTrace();
            }
        }
        return true;
    }

    /** F — выход (по нажатию, не по удержанию). */
    static void pollExit(boolean free) {
        boolean now = free && Keyboard.isKeyDown(Keyboard.KEY_F);
        if (now && !fWas) exitReq = true;
        fWas = now;
    }

    /** Вшито в начало Entity.setAngles(yaw, pitch): мышь пилота ведёт прицел, голова не поворачивается. */
    public static boolean angles(Object entity, float yaw, float pitch) {
        Pilot p = pilot;
        if (p == null) return false;
        try {
            if (Tall.fMcPlayer.get(mc()) != entity) return false;
        } catch (Throwable t) {
            return false;
        }
        if (Nav.autoMouse(p, yaw * 0.15, pitch * 0.15)) return true; // автопилот: мелкое дрожание мыши не мешает
        double k = Planet.inputK(); // переход на планету: мышь забрана и плавно возвращается
        if (k <= 0) return true;
        p.mouse(yaw * 0.15 * k, -pitch * 0.15 * k); // setAngles игры: yaw += x·0.15, pitch −= y·0.15 (пикселей → градусы)
        return true;
    }

    // ---------- камера ----------

    static double[] lastView;       // ориентация камеры (нос = +Z) — для прицела HUD и взгляда при выходе
    static double[] chaseQ;
    static long lastCamNs;
    static double[] lastCamLocal = {0, 0, 0};

    /** Вшито в начало EntityRenderer.orientCamera(partial): true — камеру поставили мы (на корабле, с креном). */
    public static boolean orient(float pt) {
        Pilot p = pilot;
        if (p == null) return false;
        ensure();
        if (failed) return false;
        try {
            Object mc = mc();
            if (Tall.fMcWorld.get(mc) == null || Tall.fMcPlayer.get(mc) == null) {
                pilot = null;
                return false;
            }
            pollExit(fScreen.get(mc) == null);
            double[] pos = new double[3];
            double[][] rot = new double[1][];
            p.poseAt(pt, pos, rot);
            Planet.pose(p, pos, rot); // переход: нос к цели и пике (только картинка)
            double[] o = rot[0];
            double[] cp, view;
            if (!chaseView) {
                double[] s = Quat.rotate(o, p.kind.seat[0], p.kind.seat[1], p.kind.seat[2]);
                cp = new double[] {pos[0] + s[0], pos[1] + s[1], pos[2] + s[2]};
                view = o;
                chaseQ = null;
            } else {
                long now = System.nanoTime();
                double dt = Math.min(0.1, lastCamNs == 0 ? 0.016 : (now - lastCamNs) / 1e9);
                lastCamNs = now;
                if (chaseQ == null) chaseQ = o;
                chaseQ = Quat.slerp(chaseQ, o, 1 - Math.pow(1 - 0.15, dt * 60)); // мягко догоняет поворот корабля
                double back = p.kind.radius * 1.2, up = p.kind.radius * 0.35;
                double pitch = Math.toDegrees(Math.atan2(up, back) * 0.5);
                view = Quat.rot(chaseQ, 0, pitch);
                double[] w = Quat.rotate(chaseQ, 0, up, -back);
                cp = keepOutOfBlocks(pos, new double[] {pos[0] + w[0], pos[1] + w[1], pos[2] + w[2]}, mc);
            }
            Planet.Anim.F fx = Planet.frame();
            if (fx.chase > 0) { // выход на орбиту: вид назад на планету, затем облёт к прежней камере
                double[][] cv = Planet.chaseCam(p.kind.radius, pos, o, cp, view, fx.chase);
                cp = cv[0];
                view = cv[1];
            }
            lastView = view;
            if (fx.shake > 0) view = Planet.shaken(view, fx.shake, Planet.fxTime());
            lastCamNs = lastCamNs == 0 ? System.nanoTime() : lastCamNs;
            // позиция игры, от которой считается весь мир кадра (ноги игрока, между тиками)
            double[] cam = Space.camera(pt);
            double dx = cp[0] - cam[0], dy = cp[1] - Tall.wy - cam[1], dz = cp[2] - cam[2];
            // камера игры смотрит по −Z, нос корабля — +Z; матрица вида — обратная повороту (view·Ry(π))
            double[] cw = Quat.rot(view, 1, 180);
            FloatBuffer m = MAT;
            Quat.matrix(Quat.conj(cw), m);
            GL11.glLoadIdentity();
            // поле зрения перехода: шире в k раз — сжатие X/Y вида (отсечение чанков читает эту же матрицу из GL)
            if (fx.fov != 1) GL11.glScalef((float) (1 / fx.fov), (float) (1 / fx.fov), 1f);
            GL11.glMultMatrix(m);
            GL11.glTranslated(-dx, -dy, -dz);
            return true;
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                System.err.println("[ships] камера: " + t);
                t.printStackTrace();
            }
            return false;
        }
    }

    /** Вид F5 не в блоках: от середины корабля к камере, блок по пути — камера ближе (за 0.3 блока до него). */
    static double[] keepOutOfBlocks(double[] from, double[] to, Object mc) throws Exception {
        Object world = Tall.fMcWorld.get(mc);
        WorldCollider col = new WorldCollider(world);
        double len = Math.sqrt(sq(to[0] - from[0]) + sq(to[1] - from[1]) + sq(to[2] - from[2]));
        if (len < 0.5) return to;
        int steps = (int) Math.ceil(len / 0.25);
        for (int i = 1; i <= steps; i++) {
            double t = (double) i / steps;
            if (col.solid((int) Math.floor(from[0] + (to[0] - from[0]) * t), (int) Math.floor(from[1] + (to[1] - from[1]) * t),
                    (int) Math.floor(from[2] + (to[2] - from[2]) * t))) {
                double k = Math.max(0, t - 0.25 / len - 0.3 / len);
                return new double[] {from[0] + (to[0] - from[0]) * k, from[1] + (to[1] - from[1]) * k, from[2] + (to[2] - from[2]) * k};
            }
        }
        return to;
    }

    static double sq(double v) {
        return v * v;
    }

    static final FloatBuffer MAT = BufferUtils.createFloatBuffer(16);
    static final FloatBuffer LIGHT = BufferUtils.createFloatBuffer(4);

    /** Вшито в начало EntityRenderer.renderHand: руку не рисуем в кабине. */
    public static boolean noHand() {
        return pilot != null;
    }

    /** Вшито в начало EntityRenderer.getMouseOver: в кабине ничего не «под прицелом» игрока. */
    public static boolean noPick() {
        if (pilot == null) return false;
        try {
            ensure();
            if (ready) fPick.set(mc(), null);
        } catch (Throwable ignored) {
        }
        return true;
    }

    // ---------- клики ----------

    /** Вшито в начало Minecraft.clickMouse (ЛКМ): пилот не бьёт и не ломает. */
    public static boolean leftClick() {
        if (Nav.leftClick()) return true; // меню навигации: выполнить пункт
        return pilot != null;
    }

    /** Вшито в начало InventoryPlayer.changeCurrentItem (колесо мыши): при открытом меню навигации — выбор пункта. */
    public static boolean wheel(int d) {
        return Nav.wheel(d);
    }

    /** Вшито в начало Minecraft.displayInGameMenu (Esc): закрыть меню навигации вместо паузы. */
    public static boolean escape() {
        return Nav.escape();
    }

    /** Вшито в начало Minecraft.sendClickBlockToController(held): при меню навигации зажатая ЛКМ не ломает. */
    public static boolean blockClick(boolean held) {
        if (pilot != null) return false; // в корабле ЛКМ — бур (MC189|ShipC DRILL), ванильное копание выключено
        return Nav.blockClick(held);
    }

    /** Вшито в начало Minecraft.rightClickMouse: ПКМ по кораблю (6 блоков) — посадка; true — клик съеден. */
    public static boolean rightClick() {
        if (Nav.rightClick()) return true; // меню навигации по наведённой точке
        if (pilot != null) return true;
        if (ships.isEmpty()) return false;
        ensure();
        if (failed) return false;
        try {
            Object mc = mc();
            Object pl = Tall.fMcPlayer.get(mc);
            if (pl == null || fScreen.get(mc) != null) return false;
            double ex = fPX.getDouble(pl), ey = fPY.getDouble(pl) + EYE, ez = fPZ.getDouble(pl);
            double yaw = Math.toRadians(fYaw.getFloat(pl)), pitch = Math.toRadians(fPitch.getFloat(pl));
            double dx = -Math.sin(yaw) * Math.cos(pitch), dy = -Math.sin(pitch), dz = Math.cos(yaw) * Math.cos(pitch);
            Ship best = null;
            double bt = 6.0;
            long now = System.nanoTime();
            for (Ship s : ships.values()) {
                if (s.pilotEid >= 0) continue; // занят
                double[] pos = new double[3];
                double[][] rot = new double[1][];
                s.pose(now, pos, rot);
                double t = rayBox(ex, ey + Tall.wy, ez, dx, dy, dz, pos, rot[0], s.kind.half);
                if (t >= 0 && t <= bt) {
                    bt = t;
                    best = s;
                }
            }
            if (best == null) return false;
            Object hit = fPick.get(mc); // блок ближе корабля (сундук, дверь) — клик его
            if (hit != null && !"MISS".equals(String.valueOf(fHitType.get(hit)))) {
                Object v = fHitVec.get(hit);
                double h = Math.sqrt(sq(fVx.getDouble(v) - ex) + sq(fVy.getDouble(v) - ey) + sq(fVz.getDouble(v) - ez));
                if (h < bt - 1e-3) return false;
            }
            ByteBuffer b = ByteBuffer.allocate(5);
            b.put((byte) 2).putInt(best.id);
            send(b.array());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Луч (мировые координаты) против ориентированной коробки корабля; расстояние входа или −1. */
    static double rayBox(double ox, double oy, double oz, double dx, double dy, double dz, double[] pos, double[] q, double[] half) {
        double[] c = Quat.conj(q);
        double[] o = Quat.rotate(c, ox - pos[0], oy - pos[1], oz - pos[2]);
        double[] d = Quat.rotate(c, dx, dy, dz);
        double t0 = 0, t1 = Double.MAX_VALUE;
        for (int a = 0; a < 3; a++) {
            if (Math.abs(d[a]) < 1e-12) {
                if (o[a] < -half[a] || o[a] > half[a]) return -1;
            } else {
                double ta = (-half[a] - o[a]) / d[a], tb = (half[a] - o[a]) / d[a];
                if (ta > tb) {
                    double s = ta;
                    ta = tb;
                    tb = s;
                }
                t0 = Math.max(t0, ta);
                t1 = Math.min(t1, tb);
                if (t0 > t1) return -1;
            }
        }
        return t0;
    }

    // ---------- отрисовка кораблей ----------

    static boolean renderFailed;

    /** Вшито в конец RenderGlobal.renderEntities(viewer, camera, partial): камера — матрица вида, мир — от ног наблюдателя. */
    public static void render(float pt) {
        Nav.capture(pt); // матрицы камеры — для меток навигации в HUD
        Cam.world(); // и для пипетки раскраски
        BuilderSelection.render(pt);
        Zone.render(pt); // луч-маяк над живыми ядрами башен ИИ
        Holo.renderGame(pt); // голограммы-панели (docs/HOLO.md)
        SignHooks.render(pt); // текст табличек 26.3 (Mc189Sign)
        if (ClientMods.draws(false)) ClientMods.draw(false, 0, 0, pt); // модули с сервера
        if (renderFailed || (ships.isEmpty() && pilot == null)) return;
        ensure();
        if (failed) return;
        try {
            double[] cam = Space.camera(pt);
            Object gs = fGs.get(mc());
            double maxD = Math.max(16, fRd.getInt(gs)) * 16.0 + 32;
            long now = System.nanoTime();
            List<Ship> list = new ArrayList<Ship>(ships.values());
            Pilot pl = pilot;
            double[] pos = new double[3];
            double[][] rot = new double[1][];
            int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            int unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            boolean tex1 = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
            GL13.glActiveTexture(unit);
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            try {
                setup();
                // свет — по солнцу космоса или сверху-сбоку на земле; направление задаётся в системе камеры (до сдвига/поворота)
                double[] sun = Space.active ? Light.sunDir : new double[] {0.35, 0.85, 0.4};
                double sl = Math.sqrt(sun[0] * sun[0] + sun[1] * sun[1] + sun[2] * sun[2]);
                LIGHT.clear();
                LIGHT.put((float) (sun[0] / sl)).put((float) (sun[1] / sl)).put((float) (sun[2] / sl)).put(0).flip();
                GL11.glLight(GL11.GL_LIGHT0, GL11.GL_POSITION, LIGHT);
                for (Ship s : list) {
                    if (pl != null && pl.id == s.id) continue;
                    s.pose(now, pos, rot);
                    drawShip(s.kind, pos, rot[0], cam, maxD);
                }
                if (pl != null) {
                    pl.poseAt(pt, pos, rot);
                    Planet.pose(pl, pos, rot);
                    drawShip(pl.kind, pos, rot[0], cam, 1e9);
                }
                Drill.render(pt, cam); // лучи буров (аддитивно, после кораблей)
            } finally {
                GL11.glPopAttrib();
                GL13.glActiveTexture(GL13.GL_TEXTURE1);
                if (tex1) GL11.glEnable(GL11.GL_TEXTURE_2D); else GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL13.glActiveTexture(unit);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex); // у игры кэш привязки текстуры
            }
        } catch (Throwable t) {
            renderFailed = true;
            System.err.println("[ships] отрисовка выключена: " + t);
            t.printStackTrace();
        }
    }

    /** Состояние GL для сетки кораблей: текстура, свет сбоку, двусторонний, без тумана неба. */
    static void setup() {
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glEnable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_LIGHT0);
        GL11.glDisable(GL11.GL_LIGHT1);
        GL11.glEnable(GL11.GL_NORMALIZE);
        GL11.glLightModeli(GL11.GL_LIGHT_MODEL_TWO_SIDE, 1);
        LIGHT.clear();
        LIGHT.put(0.42f).put(0.42f).put(0.46f).put(1f).flip();
        GL11.glLightModel(GL11.GL_LIGHT_MODEL_AMBIENT, LIGHT);
        LIGHT.clear();
        LIGHT.put(0.68f).put(0.66f).put(0.62f).put(1f).flip();
        GL11.glLight(GL11.GL_LIGHT0, GL11.GL_DIFFUSE, LIGHT);
        GL11.glColorMaterial(GL11.GL_FRONT_AND_BACK, GL11.GL_AMBIENT_AND_DIFFUSE);
        GL11.glEnable(GL11.GL_COLOR_MATERIAL);
        GL11.glColor4f(1f, 1f, 1f, 1f);
    }

    /** Один корабль: сдвиг от камеры (мировой Y → клиентский), поворот, display list. cam — ноги наблюдателя, клиентские координаты. */
    static void drawShip(Kind k, double[] pos, double[] q, double[] cam, double maxD) {
        if (k == null || k.tris.length == 0) return;
        double dx = pos[0] - cam[0], dy = pos[1] - Tall.wy - cam[1], dz = pos[2] - cam[2];
        if (Math.abs(dx) > maxD || Math.abs(dy) > maxD || Math.abs(dz) > maxD) return;
        if (k.list < 0 && !buildGl(k)) return;
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, k.tex);
        GL11.glPushMatrix();
        GL11.glTranslated(dx, dy, dz);
        Quat.matrix(q, MAT);
        GL11.glMultMatrix(MAT);
        GL11.glCallList(k.list);
        GL11.glPopMatrix();
        shown++;
    }

    /** Текстура и display list вида (на потоке с GL). */
    static boolean buildGl(Kind k) {
        if (k.glFailed) return false;
        try {
            InputStream in = Ships.class.getResourceAsStream("/assets/minecraft/textures/ships/" + k.name + ".png");
            BufferedImage img = ImageIO.read(in);
            in.close();
            int w = img.getWidth(), h = img.getHeight();
            int[] px = img.getRGB(0, 0, w, h, null, 0, w);
            ByteBuffer buf = BufferUtils.createByteBuffer(w * h * 4);
            for (int p : px) buf.put((byte) (p >> 16)).put((byte) (p >> 8)).put((byte) p).put((byte) (p >>> 24));
            buf.flip();
            k.tex = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, k.tex);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, 0x8191, GL11.GL_TRUE); // GL_GENERATE_MIPMAP
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, 0x812F); // CLAMP_TO_EDGE
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, 0x812F);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            k.list = GL11.glGenLists(1);
            GL11.glNewList(k.list, GL11.GL_COMPILE);
            GL11.glBegin(GL11.GL_TRIANGLES);
            float[] t = k.tris;
            for (int i = 0; i < t.length; i += 18) {
                GL11.glNormal3f(t[i + 15], t[i + 16], t[i + 17]);
                for (int v = 0; v < 3; v++) {
                    GL11.glTexCoord2f(t[i + v * 5 + 3], t[i + v * 5 + 4]);
                    GL11.glVertex3f(t[i + v * 5], t[i + v * 5 + 1], t[i + v * 5 + 2]);
                }
            }
            GL11.glEnd();
            GL11.glEndList();
            return true;
        } catch (Throwable t) {
            k.glFailed = true;
            System.err.println("[ships] GL " + k.name + ": " + t);
            return false;
        }
    }

    // ---------- HUD ----------

    /**
     * Вшито в начало GuiIngame.showCrosshair: у пилота рисуем свой прицел (маркер носа + прицел мыши) и текст,
     * ванильный крестик скрыт (true — пилот). Вызывается из renderGameOverlay с матрицами интерфейса.
     */
    public static boolean crosshair() {
        if (Cam.paint) return true; // раскраска: прицел закрывал бы игрока и попадал в пипетку
        Pilot p = pilot;
        if (p == null) {
            if (Nav.navWorld() && Nav.haveCam && !Nav.marks.isEmpty() || Planet.env != null || Planet.active()) marksOnFoot();
            return false;
        }
        ensure();
        if (failed) return true;
        try {
            drawHud(p);
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                System.err.println("[ships] HUD: " + t);
                t.printStackTrace();
            }
        }
        return true;
    }

    static boolean footWarned;
    static Method mGsBind, mGsColor;

    /** Пешему в космосе и на планете — метки навигации поверх, ванильный крестик остаётся (после — вернуть текстуру значков игре). */
    static void marksOnFoot() {
        ensure();
        if (failed) return;
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            int w = Display.getWidth(), h = Display.getHeight();
            if (w <= 0 || h <= 0) return;
            Object fr = fFont.get(mc());
            begin2d(w, h);
            try {
                int sc = Ui.scale(h);
                Nav.drawMarks(fr, w, h, sc);
                Nav.drawMenu(fr, w, h, sc);
                Nav.drawMsg(fr, w, h, sc);
                Planet.hud(fr, w, h, sc); // мир планеты: координаты и высота; белый экран перехода
                Zone.hud(fr, w, h, sc);   // заражённая зона башни ИИ
            } finally {
                end2d();
            }
        } catch (Throwable t) {
            if (!footWarned) {
                footWarned = true;
                System.err.println("[ships] метки: " + t);
                t.printStackTrace();
            }
        } finally {
            restoreGs(prevTex);
        }
    }

    /** Шрифт привязал свою текстуру через кэш GlStateManager — вернуть прежнюю тем же путём (и белый цвет). */
    static void restoreGs(int prevTex) {
        try {
            if (mGsBind == null) {
                Class<?> gsm = Class.forName("bfl", false, Launch.classLoader);
                mGsBind = gsm.getDeclaredMethod("i", int.class);
                mGsColor = gsm.getDeclaredMethod("c", float.class, float.class, float.class, float.class);
                mGsBind.setAccessible(true);
                mGsColor.setAccessible(true);
            }
            mGsBind.invoke(null, prevTex);
            mGsColor.invoke(null, 1f, 1f, 1f, 1f);
        } catch (Throwable ignored) {
        }
    }

    /** 2D в пикселях экрана (начало — верх-лево), без глубины/света/тумана, со смешиванием. */
    static void begin2d(int w, int h) {
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, w, h, 0, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glViewport(0, 0, w, h);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glLineWidth(Math.max(1.5f, h / 540f * 1.5f));
    }

    static void end2d() {
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
    }

    static void drawHud(Pilot p) throws Exception {
        int w = Display.getWidth(), h = Display.getHeight();
        if (w <= 0 || h <= 0) return;
        Object mc = mc();
        float fov = fFov.getFloat(fGs.get(mc));
        double focal = (h / 2.0) / Math.tan(Math.toRadians(fov) / 2) / Planet.frame().fov; // поле зрения перехода
        double[] view = lastView != null ? lastView : p.q;
        // направления в системе камеры (нос = +Z, лево = +X, верх = +Y)
        double[] nose = Quat.rotate(Quat.conj(view), Quat.rotate(p.q, 0, 0, 1)[0], Quat.rotate(p.q, 0, 0, 1)[1], Quat.rotate(p.q, 0, 0, 1)[2]);
        double[] aimLocal = Quat.rotate(Quat.rot(Quat.rot(Quat.id(), 1, -p.offYaw), 0, p.offPitch), 0, 0, 1);
        double[] aimW = Quat.rotate(p.q, aimLocal[0], aimLocal[1], aimLocal[2]);
        double[] aim = Quat.rotate(Quat.conj(view), aimW[0], aimW[1], aimW[2]);

        begin2d(w, h);
        double u = h / 54.0; // единица размера значков
        double cx = w / 2.0, cy = h / 2.0;
        if (nose[2] > 0.05) {
            double nx = cx - focal * nose[0] / nose[2], ny = cy - focal * nose[1] / nose[2];
            GL11.glColor4f(0.45f, 0.9f, 1f, 0.95f);
            GL11.glBegin(GL11.GL_LINE_LOOP); // маркер носа — ромб
            GL11.glVertex2d(nx, ny - u * 0.9);
            GL11.glVertex2d(nx + u * 0.9, ny);
            GL11.glVertex2d(nx, ny + u * 0.9);
            GL11.glVertex2d(nx - u * 0.9, ny);
            GL11.glEnd();
            if (aim[2] > 0.05) {
                double ax = cx - focal * aim[0] / aim[2], ay = cy - focal * aim[1] / aim[2];
                GL11.glColor4f(0.45f, 0.9f, 1f, 0.35f);
                GL11.glBegin(GL11.GL_LINES); // нить от носа к прицелу
                GL11.glVertex2d(nx, ny);
                GL11.glVertex2d(ax, ay);
                GL11.glEnd();
                GL11.glColor4f(1f, 1f, 1f, 0.95f);
                GL11.glBegin(GL11.GL_LINES); // прицел мыши — крестик с зазором
                for (int s = -1; s <= 1; s += 2) {
                    GL11.glVertex2d(ax + s * u * 0.35, ay);
                    GL11.glVertex2d(ax + s * u * 1.1, ay);
                    GL11.glVertex2d(ax, ay + s * u * 0.35);
                    GL11.glVertex2d(ax, ay + s * u * 1.1);
                }
                GL11.glEnd();
            }
        }
        // текст игры (свой шрифт Monocraft подставляет Fonts); масштаб — как у интерфейса игры ×1…
        int sc = Ui.scale(h);
        Object fr = fFont.get(mc);
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            Nav.drawMarks(fr, w, h, sc);       // метки навигации (в космосе)
            Nav.drawPilot(p, fr, w, h, sc);    // скорость, корпус, щит, варп, цель, автопилот; зарядка, вспышка
            Nav.drawMenu(fr, w, h, sc);        // меню действий по точке
            Planet.hud(fr, w, h, sc);          // мир планеты: координаты и высота; белый экран перехода
            Zone.hud(fr, w, h, sc);            // заражённая зона башни ИИ
        } finally {
            end2d();
            restoreGs(prevTex);
        }
    }

    private Ships() {}
}
