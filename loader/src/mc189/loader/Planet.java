package mc189.loader;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/**
 * Планеты v3, клиент: окружение мира планеты и модель планеты вблизи (docs/PLANETS-V3.md F.1, F.2, D.3, E.4).
 *
 *   S→C MC189|Planet: 0 ENV u8 ранг, string название, u8 вид, i32 W, i32 Y0, i32 A, i32 Y_OUT, i32 небо-зенит,
 *                     i32 небо-горизонт, i32 туман | 1 START u8 направление, u8 ранг, f32 секунд до белого, f64×3 цель
 *                     взгляда | 2 COMMIT f64 x,y,z, f32 q×4 | 3 ARRIVED | 4 ABORT string | 5 MAP u8 ранг, u16 n,
 *                     zlib(n·n·4: R, G, B, высота; строки по Z, в строке по X)
 *   C→S MC189|PlanetC: 1 READY
 *
 * Мир планеты замкнут с периодом W (координаты игрока неограниченны): HUD показывает канонические X/Z и высоту над Y0,
 * метки берутся в ближайшем образе. Небо — купол с градиентом зенит/горизонт и яркостью по времени мира, солнце по
 * углу времени, ночью звёзды космоса; у живых планет облака на высоте Y0 + A + 150; туман края — цвета ENV;
 * двойник поверхности — плоскость Y0 − 0.6A с картой 256², плиткой по W (настоящие чанки ложатся поверх).
 * В космосе модель планеты — с текстурой карты (64², ближе 5000 — 256²), сетка плотнее, когда она крупная на экране,
 * и ореол атмосферы. Переход (START…ARRIVED) здесь — простой: белый экран, READY на пике, COMMIT ставит корабль;
 * раскадровка F.3 — этап 7. Только неподвижный конвейер GL 1.x (Mac GL 2.1).
 */
final class Planet {
    // ---------- ENV ----------

    static final class Env {
        int rank, type, w, y0, a, yOut, zenith, horizon, fog;
        String name;
    }

    /** Окружение мира планеты; null — не на планете (или клиент не получил ENV). */
    static volatile Env env;

    /** Разбор ENV (d — сообщение целиком, с байтом операции). Неверное — исключение. */
    static Env parseEnv(byte[] d) {
        Env e = new Env();
        e.rank = d[1] & 0xFF;
        int[] at = {2};
        e.name = Nav.str(d, at);
        int p = at[0];
        e.type = d[p] & 0xFF;
        e.w = Tall.i32(d, p + 1);
        e.y0 = Tall.i32(d, p + 5);
        e.a = Tall.i32(d, p + 9);
        e.yOut = Tall.i32(d, p + 13);
        e.zenith = Tall.i32(d, p + 17) & 0xFFFFFF;
        e.horizon = Tall.i32(d, p + 21) & 0xFFFFFF;
        e.fog = Tall.i32(d, p + 25) & 0xFFFFFF;
        if (p + 29 != d.length || e.w < 512 || e.w > 1 << 20 || e.a < 0 || e.rank >= COUNT) throw new IllegalArgumentException("ENV");
        return e;
    }

    /**
     * MC189|World: не 100 + ранг текущего ENV — окружения больше нет (ENV приходит после World). Переход не трогаем:
     * при выходе на орбиту World 1 приходит до COMMIT (отмена — только ABORT).
     */
    static void onWorld(int v) {
        Env e = env;
        if (e != null && v != 100 + e.rank) env = null;
    }

    /** Новое подключение. */
    static void reset() {
        env = null;
        transit = null;
        fadeNs = 0;
    }

    /** Ближайшая к нулю разность по X/Z в мире планеты (в незамкнутом — как есть). */
    static double wrapD(double d) {
        Env e = env;
        if (e == null || !(Math.abs(d) < 1e12)) return d;
        return d - e.w * Math.floor(d / e.w + 0.5);
    }

    /** Каноническая координата [0, W). */
    static long canon(double v, int w) {
        long f = (long) Math.floor(v);
        return Math.floorMod(f, (long) w);
    }

    // ---------- сообщения ----------

    /** MC189|Planet от сервера (главный поток). */
    static void onPayload(byte[] d) {
        if (d.length < 1) return;
        try {
            switch (d[0]) {
                case 0:
                    env = parseEnv(d);
                    break;
                case 1:
                    onStart(d);
                    break;
                case 2:
                    onCommit(d);
                    break;
                case 3:
                    onArrived();
                    break;
                case 4:
                    onAbort(Nav.str(d, new int[] {1}));
                    break;
                case 5:
                    onMap(d);
                    break;
                default:
            }
        } catch (RuntimeException ex) {
            System.err.println("[planet] сообщение " + d[0] + ": " + ex);
        }
    }

    // ---------- переход (простой; раскадровка — этап 7) ----------

    static final class Transit {
        int dir, rank;
        float secs;
        double lx, ly, lz;
        long t0;
        boolean readySent, committed;
    }

    static volatile Transit transit;
    /** ARRIVED: с этого момента белый гаснет. */
    static volatile long fadeNs;
    static final double FADE_OUT = 0.8;
    /** Клиент держит белый не дольше: «секунд» + столько (сервер сам продолжает через «секунд + 1.5»). */
    static final double WAIT_MAX = 8;
    /** Проверка без игры: пакеты C→S сюда. */
    static java.util.List<byte[]> sink;
    /** Часы (проверка без игры подменяет). */
    static long nowNs() {
        return clock != 0 ? clock : System.nanoTime();
    }
    static long clock;

    static void onStart(byte[] d) {
        if (d.length != 1 + 2 + 4 + 24) throw new IllegalArgumentException("START");
        Transit t = new Transit();
        t.dir = d[1] & 0xFF;
        t.rank = d[2] & 0xFF;
        t.secs = Math.max(0.2f, Math.min(10f, Ships.f32(d, 3)));
        t.lx = Ships.f64(d, 7);
        t.ly = Ships.f64(d, 15);
        t.lz = Ships.f64(d, 23);
        t.t0 = nowNs();
        transit = t;
        fadeNs = 0;
        Nav.say(t.dir == 0 ? "Вход в атмосферу" : "Выход на орбиту", 0x9FE8FF);
        Pilot p = Ships.pilot;
        if (p != null) p.auto = false;
    }

    static void onCommit(byte[] d) {
        if (d.length != 1 + 24 + 16) throw new IllegalArgumentException("COMMIT");
        Transit t = transit;
        if (t != null) t.committed = true;
        Pilot p = Ships.pilot;
        if (p != null) {
            p.correct(Ships.f64(d, 1), Ships.f64(d, 9), Ships.f64(d, 17), Ships.quat(d, 25));
            p.auto = false;
            Ships.chaseQ = null;
        }
    }

    static void onArrived() {
        if (transit != null) fadeNs = nowNs();
        transit = null;
    }

    static void onAbort(String why) {
        transitClear(true);
        Nav.say(why.isEmpty() ? "Переход отменён" : why, 0xFF6060);
    }

    static void transitClear(boolean fade) {
        if (transit != null && fade) fadeNs = nowNs();
        transit = null;
    }

    /** Пока идёт переход — корабль стоит (сервер его держит), управления нет. */
    static boolean holding() {
        return transit != null;
    }

    /** Каждый тик игрока: READY на пике белого; слишком долго нет ARRIVED — отпустить. */
    static void tick() {
        Transit t = transit;
        if (t == null) return;
        double el = (nowNs() - t.t0) / 1e9;
        if (!t.readySent && el >= t.secs) {
            t.readySent = true;
            sendC(new byte[] {1});
        }
        if (el > t.secs + WAIT_MAX) {
            transitClear(true);
            System.err.println("[planet] ARRIVED не пришёл — переход отпущен");
        }
    }

    static void sendC(byte[] b) {
        java.util.List<byte[]> s = sink;
        if (s != null) {
            s.add(b);
            return;
        }
        try {
            Object h = Ships.handler();
            if (h != null) Tall.sendBytes(h, "MC189|PlanetC", b);
        } catch (Throwable ex) {
            System.err.println("[planet] отправка: " + ex);
        }
    }

    /** Белый экран перехода, 0…1: до READY нарастает, до ARRIVED держится, потом гаснет. */
    static double white() {
        long now = nowNs();
        Transit t = transit;
        if (t != null) {
            if (t.committed || t.readySent) return 1;
            double k = Math.min(1, (now - t.t0) / 1e9 / t.secs);
            return k * k;
        }
        long f = fadeNs;
        if (f == 0) return 0;
        double k = 1 - (now - f) / 1e9 / FADE_OUT;
        if (k <= 0) {
            fadeNs = 0;
            return 0;
        }
        return k;
    }

    // ---------- карты (MAP) ----------

    static final int COUNT = 9;

    static final class PMap {
        int rank, n;
        /** n·n·4: R, G, B, высота */
        byte[] rgbh;
    }

    /** Лучшая пришедшая карта каждой планеты. */
    static final PMap[] maps = new PMap[COUNT];
    /** Номер поколения карт планеты: текстура пересобирается, когда он сменился. */
    static final int[] mapGen = new int[COUNT];

    static PMap parseMap(byte[] d) {
        if (d.length < 5) throw new IllegalArgumentException("MAP");
        int rank = d[1] & 0xFF, n = (d[2] & 0xFF) << 8 | (d[3] & 0xFF);
        if (rank >= COUNT || n < 2 || n > 1024 || (n & (n - 1)) != 0) throw new IllegalArgumentException("MAP: ранг " + rank + ", n " + n);
        java.util.zip.Inflater inf = new java.util.zip.Inflater();
        byte[] raw = new byte[n * n * 4];
        try {
            inf.setInput(d, 4, d.length - 4);
            int got = 0;
            while (got < raw.length) {
                int k = inf.inflate(raw, got, raw.length - got);
                if (k == 0 && (inf.finished() || inf.needsInput() || inf.needsDictionary())) break;
                got += k;
            }
            if (got != raw.length || !inf.finished()) throw new IllegalArgumentException("MAP: " + got + " байт вместо " + raw.length);
        } catch (java.util.zip.DataFormatException ex) {
            throw new IllegalArgumentException("MAP: zlib " + ex.getMessage());
        } finally {
            inf.end();
        }
        PMap m = new PMap();
        m.rank = rank;
        m.n = n;
        m.rgbh = raw;
        return m;
    }

    /** Проверка без игры: разбор и сборка сеток — сразу, без фонового потока. */
    static boolean sync;

    static void onMap(final byte[] d) {
        if (sync) {
            putMap(parseMap(d));
            return;
        }
        Space.rockBuilder.execute(new Runnable() {
            public void run() {
                try {
                    putMap(parseMap(d));
                } catch (RuntimeException ex) {
                    System.err.println("[planet] карта: " + ex);
                }
            }
        });
    }

    static synchronized void putMap(PMap m) {
        PMap old = maps[m.rank];
        if (old != null && old.n > m.n) return; // большая уже есть
        maps[m.rank] = m;
        mapGen[m.rank]++;
    }

    // ---------- GL: текстуры карт ----------

    static final int[] tex = {-1, -1, -1, -1, -1, -1, -1, -1, -1};
    static final int[] texGen = new int[COUNT];

    /** Текстура карты планеты (на потоке с GL); −1 — карты нет. */
    static int texture(int rank) {
        if (rank < 0 || rank >= COUNT) return -1;
        PMap m;
        int g;
        synchronized (Planet.class) {
            m = maps[rank];
            g = mapGen[rank];
        }
        if (m == null) return -1;
        if (tex[rank] >= 0 && texGen[rank] == g) return tex[rank];
        ByteBuffer buf = BufferUtils.createByteBuffer(m.n * m.n * 4);
        for (int i = 0; i < m.n * m.n; i++) buf.put(m.rgbh[i * 4]).put(m.rgbh[i * 4 + 1]).put(m.rgbh[i * 4 + 2]).put((byte) 255);
        buf.flip();
        if (tex[rank] < 0) tex[rank] = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex[rank]);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, 0x8191, GL11.GL_TRUE); // GL_GENERATE_MIPMAP (GL 1.4)
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR_MIPMAP_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT); // мир замкнут: шов и плитка
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, m.n, m.n, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        texGen[rank] = g;
        return tex[rank];
    }

    /** Проверка без игры: новый контекст GL — старые номера текстур и списков недействительны. */
    static void resetGl() {
        java.util.Arrays.fill(tex, -1);
        java.util.Arrays.fill(texGen, 0);
        haloTex = -1;
        meshes.clear();
    }

    // ---------- небо мира планеты ----------

    static final float R = Space.R;
    static Method mCelestial;
    /** Дневной свет последнего кадра неба (0 — ночь, 1 — день): им же темнеет туман. */
    static volatile float lastDay = 1;

    /** Вшито через Space.sky (начало renderSky): true — небо планеты нарисовано. */
    static boolean sky(float partial) {
        Env e = env;
        if (e == null) return false;
        try {
            double[] cam = Space.camera(partial);
            drawSky(e, cam[0], cam[1] + Tall.wy, cam[2], celestial(partial), Edge.lastR > 0 ? Edge.lastR : 256f);
        } catch (Throwable t) {
            System.err.println("[planet] небо: " + t);
        }
        return true;
    }

    /** Угол времени мира (World.getCelestialAngle): 0 — полдень, 0.5 — полночь. */
    static float celestial(float partial) {
        try {
            Object w = Tall.fMcWorld.get(Tall.fMcInst.get(null));
            if (w == null) return 0;
            if (mCelestial == null) {
                mCelestial = Tall.cWorld.getDeclaredMethod("c", float.class);
                mCelestial.setAccessible(true);
            }
            return (Float) mCelestial.invoke(w, partial);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Дневной свет по углу времени (как солнце игры): 1 днём, 0 ночью, плавно на закате. */
    static float daylight(float ang) {
        float f = (float) Math.cos(ang * Math.PI * 2) * 2 + 0.5f;
        return Math.max(0, Math.min(1, f));
    }

    /** Множитель яркости неба/тумана: ночью не в ноль. */
    static float bright(float day) {
        return 0.07f + 0.93f * day;
    }

    /** Направление на солнце (мир): восход на +X, закат на −X, как у игры. */
    static double[] sunDir(float ang) {
        double t = ang * Math.PI * 2;
        return new double[] {-Math.sin(t), Math.cos(t), 0};
    }

    static float cr(int rgb) { return (rgb >> 16 & 255) / 255f; }
    static float cg(int rgb) { return (rgb >> 8 & 255) / 255f; }
    static float cb(int rgb) { return (rgb & 255) / 255f; }

    static final FloatBuffer FOG = BufferUtils.createFloatBuffer(4);

    /** Цвет тумана края на планете (Edge.fog): цвет ENV × свет дня. */
    static FloatBuffer fogColor() {
        Env e = env;
        float k = bright(lastDay);
        FOG.clear();
        if (e == null) FOG.put(0.7f).put(0.8f).put(1f).put(1f);
        else FOG.put(cr(e.fog) * k).put(cg(e.fog) * k).put(cb(e.fog) * k).put(1f);
        FOG.flip();
        return FOG;
    }

    /** Двойник поверхности есть (карта планеты пришла) — туман края тянется до него (Edge). */
    static boolean hasDouble() {
        Env e = env;
        return e != null && maps[e.rank] != null;
    }

    /** Конец тумана края на планете: с двойником — не ближе DOUBLE_FADE (как у двойников глыб в космосе). */
    static final float DOUBLE_FADE = 1600f;

    static float fogEnd(float edge) {
        return hasDouble() ? Math.max(edge * Edge.END, DOUBLE_FADE) : edge * Edge.END;
    }

    /** Облака: только у живых планет. */
    static boolean noClouds() {
        Env e = env;
        return e != null && e.type != 0;
    }

    /** Высота облаков (мировая) у живой планеты; NaN — не на планете. */
    static float cloudY() {
        Env e = env;
        return e == null ? Float.NaN : e.y0 + e.a + 150;
    }

    static final FloatBuffer MV = BufferUtils.createFloatBuffer(16);
    static final int DOME_SEG = 32, DOME_RINGS = 24;

    /**
     * Небо планеты из точки (x, y, z) мира при угле времени ang; edge — дальность края (блоки). Не зависит от игры
     * (проверка без окна рисует его в Pbuffer).
     */
    static void drawSky(Env e, double camX, double camY, double camZ, float ang, float edge) {
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        float day = daylight(ang);
        lastDay = day;
        float k = bright(day);
        GL11.glClearColor(cr(e.fog) * k, cg(e.fog) * k, cb(e.fog) * k, 1f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glPushMatrix();
        // как Space.drawSky: сдвиг матрицы камеры (глаза, покачивание) — в положение камеры, матрица — только поворот
        MV.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MV);
        float c0 = MV.get(12), c1 = MV.get(13), c2 = MV.get(14);
        camX -= MV.get(0) * c0 + MV.get(1) * c1 + MV.get(2) * c2;
        camY -= MV.get(4) * c0 + MV.get(5) * c1 + MV.get(6) * c2;
        camZ -= MV.get(8) * c0 + MV.get(9) * c1 + MV.get(10) * c2;
        MV.put(12, 0).put(13, 0).put(14, 0);
        GL11.glLoadMatrix(MV);
        // 1. звёзды космоса (ночью; поворачиваются с небом)
        float night = 1 - day;
        if (night > 0.02f) {
            if (Space.list < 0) Space.build();
            GL11.glPushMatrix();
            GL11.glRotatef(-90, 0, 1, 0);
            GL11.glRotatef(ang * 360, 1, 0, 0);
            GL11.glCallList(Space.list);
            GL11.glPopMatrix();
        }
        // 2. купол: ниже горизонта — цвет тумана, у горизонта — горизонт, выше — к зениту; ночью полупрозрачный
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        double[] sd = sunDir(ang);
        float sunset = (float) Math.max(0, 1 - Math.abs(sd[1]) * 3.5); // солнце у горизонта
        GL11.glBegin(GL11.GL_QUADS);
        for (int i = 0; i < DOME_RINGS; i++) {
            for (int j = 0; j < DOME_SEG; j++) {
                int[][] c = {{i, j}, {i + 1, j}, {i + 1, j + 1}, {i, j + 1}};
                for (int[] q : c) {
                    double el = -Math.PI / 2 + Math.PI * q[0] / DOME_RINGS, az = Math.PI * 2 * q[1] / DOME_SEG;
                    double x = Math.cos(el) * Math.cos(az), y = Math.sin(el), z = Math.cos(el) * Math.sin(az);
                    float[] col = domeColor(e, y, x * sd[0] + z * sd[2], sunset, k, night);
                    GL11.glColor4f(col[0], col[1], col[2], col[3]);
                    GL11.glVertex3d(x * R, y * R, z * R);
                }
            }
        }
        GL11.glEnd();
        // 3. солнце (сложение света) и луна
        if (Space.glowTex < 0) {
            Space.cloudTex = Space.texture(Space.cloud(128, 7));
            Space.glowTex = Space.texture(Space.glow(128));
        }
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, Space.glowTex);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        float sunVis = (float) Math.max(0, Math.min(1, (sd[1] + 0.06) / 0.12));
        if (sunVis > 0) {
            float warm = sunset;
            sprite(sd, 0.55, 1f, 0.85f - 0.25f * warm, 0.6f - 0.35f * warm, 0.55f * sunVis);
            sprite(sd, 0.16, 1f, 0.97f - 0.2f * warm, 0.85f - 0.4f * warm, 1f * sunVis);
            sprite(sd, 0.07, 1f, 1f, 0.95f, 1f * sunVis);
        }
        double[] md = {-sd[0], -sd[1], -sd[2]};
        float moonVis = (float) Math.max(0, Math.min(1, (md[1] + 0.06) / 0.12)) * night;
        if (moonVis > 0) {
            sprite(md, 0.22, 0.6f, 0.7f, 0.9f, 0.35f * moonVis);
            sprite(md, 0.05, 0.92f, 0.94f, 1f, 1f * moonVis);
        }
        // 4. двойник поверхности
        drawDouble(e, camX, camY, camZ, edge, k);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
        GL13.glActiveTexture(unit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex); // у игры кэш привязки текстуры
    }

    /** Цвет купола в направлении с высотой y (синус угла над горизонтом), к солнцу toSun (по горизонтали). */
    static float[] domeColor(Env e, double y, double toSun, float sunset, float k, float night) {
        float r, g, b;
        if (y <= 0) {
            r = cr(e.fog);
            g = cg(e.fog);
            b = cb(e.fog);
        } else {
            double h = Math.min(1, y / 0.12);           // туман → горизонт у самой кромки
            double t = Math.pow(Math.min(1, y), 0.55);  // горизонт → зенит
            r = (float) (cr(e.fog) + (cr(e.horizon) - cr(e.fog)) * h);
            g = (float) (cg(e.fog) + (cg(e.horizon) - cg(e.fog)) * h);
            b = (float) (cb(e.fog) + (cb(e.horizon) - cb(e.fog)) * h);
            r += (float) ((cr(e.zenith) - r) * t);
            g += (float) ((cg(e.zenith) - g) * t);
            b += (float) ((cb(e.zenith) - b) * t);
        }
        // закат: тёплая полоса у горизонта со стороны солнца
        double w = sunset * Math.max(0, toSun) * Math.max(0, 1 - Math.abs(y) / 0.35);
        r += (float) ((1.0f - r) * w * 0.8);
        g += (float) ((0.55f - g) * w * 0.6);
        b += (float) ((0.3f - b) * w * 0.6);
        float a = y <= 0 ? 1f : 1f - night * 0.72f * (float) Math.min(1, y / 0.15 + 0.2);
        return new float[] {r * k, g * k, b * k, a};
    }

    /** Квадрат со свечением в направлении d (угловой размер size, радианы). */
    static void sprite(double[] d, double size, float r, float g, float b, float a) {
        double[] up = Math.abs(d[1]) > 0.9 ? new double[] {1, 0, 0} : new double[] {0, 1, 0};
        double[] u = Space.norm(Space.cross(up, d)), v = Space.cross(d, u);
        double h = Math.tan(size / 2) * R;
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
        double[][] corner = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};
        for (double[] c : corner) {
            GL11.glTexCoord2d((c[0] + 1) / 2, (c[1] + 1) / 2);
            GL11.glVertex3d(d[0] * R + (u[0] * c[0] + v[0] * c[1]) * h, d[1] * R + (u[1] * c[0] + v[1] * c[1]) * h, d[2] * R + (u[2] * c[0] + v[2] * c[1]) * h);
        }
        GL11.glEnd();
    }

    /** Уровень двойника поверхности (мировой Y). */
    static double doubleY(Env e) {
        return e.y0 - 0.6 * e.a;
    }

    static final int PLANE_N = 32;

    /**
     * Двойник поверхности: плоскость Y0 − 0.6A с картой 256² плиткой по W вокруг камеры, в уменьшенном масштабе и
     * с тем же туманом, что у края (Edge, конец fogEnd). Настоящие чанки рисуются поверх.
     */
    static void drawDouble(Env e, double camX, double camY, double camZ, float edge, float k) {
        if (camY < doubleY(e) + 8) return; // под плоскостью (пещеры) — не закрывать небо
        int t = texture(e.rank);
        if (t < 0) return;
        float end = fogEnd(edge);
        double s = Space.D / end;
        double half = end * 1.02, dy = (doubleY(e) - camY) * s;
        double ux = canon(camX, e.w) + (camX - Math.floor(camX)), uz = canon(camZ, e.w) + (camZ - Math.floor(camZ));
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_FOG);
        GL11.glFogi(GL11.GL_FOG_MODE, GL11.GL_LINEAR);
        GL11.glFog(GL11.GL_FOG_COLOR, fogColor0(e, k));
        GL11.glFogf(GL11.GL_FOG_START, (float) (edge * Edge.START * s));
        GL11.glFogf(GL11.GL_FOG_END, (float) (end * s));
        if (Boolean.TRUE.equals(Edge.radial)) GL11.glFogi(0x855A, 0x855B);
        GL11.glColor4f(k, k, k, 1f);
        GL11.glBegin(GL11.GL_QUADS);
        double step = 2 * half / PLANE_N;
        for (int i = 0; i < PLANE_N; i++) {
            for (int j = 0; j < PLANE_N; j++) {
                double[][] c = {{i, j}, {i, j + 1}, {i + 1, j + 1}, {i + 1, j}};
                for (double[] q : c) {
                    double dx = -half + q[0] * step, dz = -half + q[1] * step;
                    GL11.glTexCoord2d((ux + dx) / e.w, (uz + dz) / e.w);
                    GL11.glVertex3d(dx * s, dy, dz * s);
                }
            }
        }
        GL11.glEnd();
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
    }

    static FloatBuffer fogColor0(Env e, float k) {
        FloatBuffer b = BufferUtils.createFloatBuffer(4);
        b.put(cr(e.fog) * k).put(cg(e.fog) * k).put(cb(e.fog) * k).put(1f).flip();
        return b;
    }

    // ---------- HUD ----------

    /** Строка HUD на планете: название, канонические X/Z, высота над Y0. Мировые координаты ног. */
    static String hudLine(Env e, double x, double y, double z) {
        return e.name + "  ·  X " + canon(x, e.w) + "  Z " + canon(z, e.w) + "  ·  высота " + ((long) Math.floor(y) - e.y0);
    }

    /** Из Ships.crosshair (2D в пикселях экрана): строка планеты и белый экран перехода. */
    static void hud(Object fr, int w, int h, int sc) throws Exception {
        double wh = white();
        if (wh > 0) {
            Ui.flat();
            Ui.rect(0, 0, w, h, (int) Math.round(Math.min(1, wh) * 255) << 24 | 0xFFFFFF);
        }
        Env e = env;
        if (e == null) return;
        double x, y, z;
        Ships.ensure();
        if (!Ships.ready) return;
        Pilot p = Ships.pilot;
        if (p != null) {
            x = p.x;
            y = p.y;
            z = p.z;
        } else {
            Object pl = Tall.fMcPlayer.get(Ships.mc());
            if (pl == null) return;
            x = Ships.fPX.getDouble(pl);
            y = Ships.fPY.getDouble(pl) + Tall.wy;
            z = Ships.fPZ.getDouble(pl);
        }
        String s = hudLine(e, x, y, z);
        if (!(Math.abs(x) < 1e9 && Math.abs(z) < 1e9)) return;
        GL11.glPushMatrix();
        GL11.glScalef(sc, sc, 1f);
        int tw = Ui.width(fr, s);
        int tx = (w / sc - tw) / 2, ty = 3;
        Ui.flat();
        Ui.rect(tx - 4, ty - 2, tw + 8, Ui.LINE + 3, 0x70000000);
        Ui.text(fr, s, tx, ty, 0xE8F0FF);
        GL11.glPopMatrix();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    // ---------- автопилот (D.4) ----------

    /** Автопилот к планете останавливается на s = STOP_S от модели. */
    static final double STOP_S = 450;
    static final String HINT = "Подлети ближе — вход в атмосферу";

    /** Длина единичного направления в метрике модели (|x|⁶+|y|⁶+|z|⁶ = 1, как у сервера space::shell_norm). */
    static double shellNorm(double x, double y, double z) {
        return Math.pow(Math.pow(x, 6) + Math.pow(y, 6) + Math.pow(z, 6), 1.0 / 6);
    }

    /** s(p): расстояние до поверхности модели (центр c, радиус r). */
    static double shellS(double cx, double cy, double cz, double r, double px, double py, double pz) {
        return r * (shellNorm((px - cx) / r, (py - cy) / r, (pz - cz) / r) - 1);
    }

    /** Расстояние от центра модели до точки s = STOP_S в направлении на (px, py, pz). */
    static double stopDist(double cx, double cy, double cz, double r, double px, double py, double pz) {
        double dx = px - cx, dy = py - cy, dz = pz - cz, l = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (!(l > 1e-6)) return r + STOP_S;
        return (r + STOP_S) / shellNorm(dx / l, dy / l, dz / l);
    }

    // ---------- модель планеты в космосе (D.3) ----------

    /** Готовая сетка модели (собирается в фоне): позиция f32×3, текстура f32×2, цвет света RGBA. */
    static final class Mesh {
        int n, verts, list = -1;
        float[] pos, uv;
        int[] col;
    }

    /** ключ (ранг, плотность) → сетка; BUILDING — строится в фоне */
    static final java.util.Map<Long, Mesh> meshes = new java.util.concurrent.ConcurrentHashMap<Long, Mesh>();
    static final Mesh BUILDING = new Mesh();

    /** Плотность сетки по угловому радиусу (радианы): крупная на экране — 64 на грань, иначе 24. */
    static int meshN(double angular) {
        return angular > 0.2 ? 64 : 24;
    }

    /** Ранг планеты тела (порядок MC189|Bodies без солнца), −1 — солнце или неизвестно. */
    static int rankOf(Space.Body b) {
        Space.Body[] bs = Space.bodies;
        int r = 0;
        for (Space.Body x : bs) {
            if (x == b) return x.kind == 0 ? -1 : r;
            if (x.kind != 0) r++;
        }
        return -1;
    }

    /** Сетка скруглённого куба n×n на грань с текстурными координатами по E.3 и светом от солнца l. */
    static Mesh buildMesh(int n, double[] l) {
        double[][][] faces = {
                {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}}, {{-1, 0, 0}, {0, 0, 1}, {0, 1, 0}},
                {{0, 1, 0}, {0, 0, 1}, {1, 0, 0}}, {{0, -1, 0}, {1, 0, 0}, {0, 0, 1}},
                {{0, 0, 1}, {1, 0, 0}, {0, 1, 0}}, {{0, 0, -1}, {0, 1, 0}, {1, 0, 0}}};
        Mesh m = new Mesh();
        m.n = n;
        m.verts = 6 * n * n * 4;
        m.pos = new float[m.verts * 3];
        m.uv = new float[m.verts * 2];
        m.col = new int[m.verts];
        int v = 0;
        double[] us = new double[4];
        for (double[][] f : faces) {
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    double[][] uv = {{i, j}, {i + 1, j}, {i + 1, j + 1}, {i, j + 1}};
                    int v0 = v;
                    for (int k = 0; k < 4; k++) {
                        double u = uv[k][0] / n * 2 - 1, w = uv[k][1] / n * 2 - 1;
                        double[] c = {f[0][0] + u * f[1][0] + w * f[2][0], f[0][1] + u * f[1][1] + w * f[2][1], f[0][2] + u * f[1][2] + w * f[2][2]};
                        double mm = shellNorm(c[0], c[1], c[2]);
                        double[] p = {c[0] / mm, c[1] / mm, c[2] / mm};
                        double[] nn = Space.norm(new double[] {Math.pow(p[0], 5), Math.pow(p[1], 5), Math.pow(p[2], 5)});
                        double[] dir = Space.norm(p);
                        // E.3: X = (lon/2π + 0.5)·W, Z = (lat/π + 0.5)·W → s = X/W, t = Z/W
                        double lon = Math.atan2(dir[2], dir[0]), lat = Math.asin(Math.max(-1, Math.min(1, dir[1])));
                        us[k] = lon / (2 * Math.PI) + 0.5;
                        m.uv[v * 2 + 1] = (float) (lat / Math.PI + 0.5);
                        double light = 0.17 + 0.83 * Math.max(0, nn[0] * l[0] + nn[1] * l[1] + nn[2] * l[2]);
                        int g = (int) Math.round(Math.min(1, light) * 255);
                        m.col[v] = 0xFF << 24 | g << 16 | g << 8 | g;
                        m.pos[v * 3] = (float) p[0];
                        m.pos[v * 3 + 1] = (float) p[1];
                        m.pos[v * 3 + 2] = (float) p[2];
                        v++;
                    }
                    // шов долготы: четырёхугольник через ±π — к одной стороне (текстура повторяется)
                    double lo = Math.min(Math.min(us[0], us[1]), Math.min(us[2], us[3])), hi = Math.max(Math.max(us[0], us[1]), Math.max(us[2], us[3]));
                    for (int k = 0; k < 4; k++) {
                        double s = us[k];
                        if (hi - lo > 0.5 && s < 0.5) s += 1;
                        m.uv[(v0 + k) * 2] = (float) s;
                    }
                }
            }
        }
        return m;
    }

    /** Display list сетки (на потоке с GL). */
    static int listOf(Mesh m) {
        if (m.list >= 0) return m.list;
        m.list = GL11.glGenLists(1);
        GL11.glNewList(m.list, GL11.GL_COMPILE);
        GL11.glBegin(GL11.GL_QUADS);
        for (int v = 0; v < m.verts; v++) {
            int c = m.col[v];
            GL11.glColor4ub((byte) (c >> 16), (byte) (c >> 8), (byte) c, (byte) 255);
            GL11.glTexCoord2f(m.uv[v * 2], m.uv[v * 2 + 1]);
            GL11.glVertex3f(m.pos[v * 3], m.pos[v * 3 + 1], m.pos[v * 3 + 2]);
        }
        GL11.glEnd();
        GL11.glEndList();
        m.pos = null;
        m.uv = null;
        m.col = null;
        return m.list;
    }

    /** Сетка планеты rank нужной плотности (свет — от солнца sun); пока строится — более грубая готовая или null. */
    static Mesh mesh(int rank, final Space.Body b, final Space.Body sun, int n) {
        final long key = (long) rank << 16 | n;
        Mesh m = meshes.get(key);
        if (m != null && m != BUILDING) return m;
        if (m == null) {
            final double[] l = sun != null && sun != b ? Space.norm(new double[] {sun.x - b.x, sun.y - b.y, sun.z - b.z}) : new double[] {0, 1, 0};
            if (sync) {
                Mesh built = buildMesh(n, l);
                meshes.put(key, built);
                return built;
            }
            meshes.put(key, BUILDING);
            final int fn = n;
            Space.rockBuilder.execute(new Runnable() {
                public void run() {
                    meshes.put(key, buildMesh(fn, l));
                }
            });
        }
        if (n != 24) return mesh(rank, b, sun, 24);
        return null;
    }

    static int haloTex = -1;
    /** Полуразмер квадрата ореола в радиусах тела; кромка тела — на 1/HALO от центра текстуры. */
    static final double HALO = 1.8;

    /** Текстура ореола: внутри кромки — полная, за кромкой мягко спадает (атмосфера у края диска). */
    static byte[] halo(int n) {
        byte[] px = new byte[n * n * 4];
        double edge = 1 / HALO;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                double dx = (x + 0.5) / n * 2 - 1, dy = (y + 0.5) / n * 2 - 1;
                double r = Math.sqrt(dx * dx + dy * dy);
                double a = (r <= edge ? 1 : Math.exp(-Math.pow((r - edge) / 0.16, 2))) * Math.max(0, Math.min(1, (1 - r) / 0.2));
                Space.put(px, (y * n + x) * 4, a);
            }
        }
        return px;
    }

    /** Цвет и сила ореола: от цветов тела; бледным и серым (лёд, ИИ) — слабый. */
    static float[] haloColor(Space.Body b) {
        float r = ((b.rgbA >> 16 & 255) + (b.rgbB >> 16 & 255)) / 510f, g = ((b.rgbA >> 8 & 255) + (b.rgbB >> 8 & 255)) / 510f,
                bl = ((b.rgbA & 255) + (b.rgbB & 255)) / 510f;
        float mx = Math.max(r, Math.max(g, bl)), mn = Math.min(r, Math.min(g, bl));
        float sat = mx > 0 ? (mx - mn) / mx : 0;
        // к небесно-голубому (свет, рассеянный атмосферой), но со своим оттенком
        float hr = r * 0.45f + 0.55f * 0.62f, hg = g * 0.45f + 0.55f * 0.80f, hb = bl * 0.45f + 0.55f * 1f;
        return new float[] {hr, hg, hb, 0.18f + 0.5f * Math.min(1, sat * 1.6f)};
    }

    /**
     * Модель планеты (вызывается из Space.drawBodies; матрица уже сдвинута к телу и масштабирована на радиус).
     * dir — единичное направление от тела к камере, angular — угловой радиус (радианы).
     */
    static void drawModel(Space.Body b, Space.Body sun, double[] dir, double angular) {
        // ореол атмосферы — за телом, сложением света
        float[] hc = haloColor(b);
        if (haloTex < 0) haloTex = Space.texture(halo(128));
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, haloTex);
        GL11.glDisable(GL11.GL_CULL_FACE);
        double[] up = Math.abs(dir[1]) > 0.9 ? new double[] {1, 0, 0} : new double[] {0, 1, 0};
        double[] u = Space.norm(Space.cross(up, dir)), v = Space.cross(dir, u);
        GL11.glBegin(GL11.GL_QUADS);
        for (double[] g : new double[][] {{HALO, hc[3]}}) {
            GL11.glColor4f(hc[0], hc[1], hc[2], (float) g[1]);
            double[][] corner = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};
            for (double[] c : corner) {
                GL11.glTexCoord2d((c[0] + 1) / 2, (c[1] + 1) / 2);
                GL11.glVertex3d((u[0] * c[0] + v[0] * c[1]) * g[0], (u[1] * c[0] + v[1] * c[1]) * g[0], (u[2] * c[0] + v[2] * c[1]) * g[0]);
            }
        }
        GL11.glEnd();
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_CULL_FACE);
        int rank = rankOf(b);
        int t = texture(rank);
        Mesh m = t >= 0 ? mesh(rank, b, sun, meshN(angular)) : null;
        if (m == null) { // карты ещё нет — прежний цветной вид
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            if (b.list < 0) b.list = Space.bodyList(b, sun);
            GL11.glCallList(b.list);
            return;
        }
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
        GL11.glTexEnvi(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        GL11.glCallList(listOf(m));
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        lastMeshN = m.n;
    }

    /** Плотность последней нарисованной текстурной сетки (проверка без окна). */
    static int lastMeshN;

    private Planet() {}
}
