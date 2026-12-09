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
 * и ореол атмосферы. Переход (START…ARRIVED) — раскадровка F.3: чистая функция времени {@link Anim#at} (поле
 * зрения, тряска, жар, белый, дымка, туман, полосы, управление, поза), картинка — Ships.orient (поза, вид назад,
 * тряска, glScalef поля зрения), Space.drawSky (дымка), drawSky (купол), Edge (туман), hud (наложения 2D);
 * READY — на пике белого, COMMIT ставит корабль, после ARRIVED и столбцов — фаза C/L3. Звук — как у оружия.
 * Только неподвижный конвейер GL 1.x (Mac GL 2.1), без шейдеров.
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

    // ---------- переход: состояние (E.5); раскадровка — Anim (F.3), картинка — Fx ----------

    static final class Transit {
        int dir, rank;
        float secs;
        double lx, ly, lz;
        long t0;
        boolean readySent, committed;
        /** моменты (nanoTime; 0 — не было): READY отправлен, ARRIVED пришёл, начались фазы C/L3, отмена */
        long readyNs, arrivedNs, releaseNs, abortNs;
        /** отмена: кадр, от которого эффекты плавно гаснут */
        Anim.F frozen;
        /** звуки: до какого времени раскадровки сыграны; треск плазмы в ожидании */
        double cueT = -1;
        long crackleNs;
        /** полосы скорости: фаза (растёт быстрее, когда полосы гуще) */
        double phase;
        long phaseNs;
        /** фаза A: нос к цели и пике — только картинка (сервер держит корабль) */
        boolean poseReady;
        double[] lookQ, way;
        double dist;
        String name = "";
    }

    static volatile Transit transit;
    /** Клиент держит белый не дольше: «секунд» + столько (сервер сам продолжает через «секунд + 1.5»). */
    static final double WAIT_MAX = 8;
    /** Ожидание B: белый не меньше WAIT_MIN после READY; после ARRIVED — пока идут столбцы, но не дольше QUEUE_MAX. */
    static final double WAIT_MIN = 0.3, QUEUE_MAX = 4;
    /** Отмена (ABORT, нет ARRIVED): эффекты гаснут за столько секунд. */
    static final double ABORT_FADE = 0.6;
    /** Проверка без игры: пакеты C→S сюда; звуки — сюда («имя@высота»). */
    static java.util.List<byte[]> sink;
    static java.util.List<String> soundSink;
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
        if (t.dir > 1) throw new IllegalArgumentException("START: направление " + t.dir);
        float secs = Ships.f32(d, 3);
        t.secs = secs >= 0.2f && secs <= 10f ? secs : (float) Anim.ta(t.dir); // NaN и мусор — по раскадровке
        t.lx = Ships.f64(d, 7);
        t.ly = Ships.f64(d, 15);
        t.lz = Ships.f64(d, 23);
        t.t0 = nowNs();
        t.phaseNs = t.t0;
        t.name = nameOf(t.rank);
        transit = t;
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
        Transit t = transit;
        if (t != null && t.arrivedNs == 0 && t.abortNs == 0) t.arrivedNs = nowNs();
    }

    static void onAbort(String why) {
        Transit t = transit;
        if (t != null) abort(t, nowNs());
        Nav.say(why.isEmpty() ? "Переход отменён" : why, 0xFF6060);
    }

    /** Отмена: всё, что на экране, плавно гаснет (корабль на картинке возвращается на место). */
    static void abort(Transit t, long now) {
        if (t.abortNs != 0) return;
        t.frozen = frame(t, now);
        t.abortNs = now;
    }

    /** Пока идёт переход до фазы C/L3 — корабль стоит (сервер его держит), управления нет. */
    static boolean holding() {
        Transit t = transit;
        return t != null && t.releaseNs == 0 && t.abortNs == 0;
    }

    /** Идёт переход или его эффекты (рисовать наложения). */
    static boolean active() {
        return transit != null || fxOverride != null;
    }

    /** Время раскадровки: фаза A по часам (растянута под «секунд до белого» сервера), в ожидании стоит на ta, дальше C. */
    static double animT(Transit t, long now) {
        double ta = Anim.ta(t.dir);
        if (t.releaseNs != 0) return ta + (now - t.releaseNs) / 1e9;
        return Math.max(0, Math.min(ta, (now - t.t0) / 1e9 * ta / t.secs));
    }

    /** Проверка без окна: кадр эффектов задан снаружи (null — по переходу). */
    static Anim.F fxOverride;
    static int fxDir, fxRank;
    static double fxTime, fxPhase;

    /** Кадр эффектов сейчас (без перехода — покой). */
    static Anim.F frame() {
        Anim.F o = fxOverride;
        if (o != null) return o;
        Transit t = transit;
        return t == null ? Anim.IDLE : frame(t, nowNs());
    }

    static Anim.F frame(Transit t, long now) {
        if (t.abortNs != 0) {
            double k = (now - t.abortNs) / 1e9 / ABORT_FADE;
            if (k >= 1) {
                if (transit == t) transit = null;
                return Anim.IDLE;
            }
            return Anim.mix(t.frozen, Anim.IDLE, Anim.sm(0, 1, k));
        }
        double a = animT(t, now);
        if (a >= Anim.end(t.dir)) {
            if (transit == t) transit = null;
            return Anim.IDLE;
        }
        return Anim.at(t.dir, a);
    }

    /** Белый экран перехода, 0…1. */
    static double white() {
        return frame().white;
    }

    /** Доля управления у пилота (0 — забрано переходом). */
    static double inputK() {
        return frame().input;
    }

    /**
     * Каждый тик игрока: READY на пике белого; конец ожидания (ARRIVED, столбцы дошли, не меньше 0.3 с после READY) —
     * фаза C/L3 и толчок кораблю по носу; слишком долго нет ARRIVED — отпустить; звуки по раскадровке.
     */
    static void tick() {
        Transit t = transit;
        if (t == null) return;
        long now = nowNs();
        frame(t, now); // кончилась — снимается
        if (transit != t || t.abortNs != 0) return;
        double el = (now - t.t0) / 1e9;
        if (!t.readySent && el >= t.secs) {
            t.readySent = true;
            t.readyNs = now;
            sendC(new byte[] {1});
        }
        if (t.releaseNs == 0) {
            boolean columns = !Tall.queue.isEmpty() && (now - t.arrivedNs) / 1e9 < QUEUE_MAX;
            if (t.arrivedNs != 0 && t.readySent && (now - t.readyNs) / 1e9 >= WAIT_MIN && !columns) {
                release(t, now);
            } else if (el > t.secs + WAIT_MAX) {
                System.err.println("[planet] ARRIVED не пришёл — переход отпущен");
                if (t.committed) release(t, now);
                else abort(t, now);
                return;
            }
        }
        cues(t, now);
    }

    /** Начало фаз C/L3: управление возвращается по раскадровке, корабль — с ходом по носу (спуск с наклоном / уход от планеты). */
    static void release(Transit t, long now) {
        t.releaseNs = now;
        Pilot p = Ships.pilot;
        if (p == null || !t.committed) return;
        double v = (t.dir == 0 ? 0.55 : 0.6) * p.topSpeed / 20;
        double[] f = Quat.rotate(p.q, 0, 0, 1);
        p.vx = f[0] * v;
        p.vy = f[1] * v;
        p.vz = f[2] * v;
    }

    /** Звуки раскадровки: каждый — один раз, когда время его прошло; в ожидании — треск плазмы. */
    static void cues(Transit t, long now) {
        double a = animT(t, now);
        for (Anim.Cue c : t.dir == 0 ? Anim.IN_CUES : Anim.OUT_CUES)
            if (c.t > t.cueT && c.t <= a) sound(c.name, c.pitch);
        if (a > t.cueT) t.cueT = a;
        if (t.releaseNs == 0 && t.readySent && now - t.readyNs > 350_000_000L && now - t.crackleNs > 1_300_000_000L) {
            t.crackleNs = now;
            sound("fire.fire", t.dir == 0 ? 0.55f : 0.7f);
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

    // ---------- звук: тот же вызов, что у оружия (Mc189Gun.hud: mc.W().a(bpf.a(new jy(...), высота))) ----------

    static Method mSoundHandler, mSoundCreate, mSoundPlay;
    static java.lang.reflect.Constructor<?> cSoundLoc;
    static boolean soundFailed;

    /** Найти методы звука игры (SoundHandler.playSound, PositionedSoundRecord.create, ResourceLocation); ошибка — исключение. */
    static void soundInit() throws Exception {
        if (mSoundPlay != null) return;
        ClassLoader cl = net.minecraft.launchwrapper.Launch.classLoader;
        Class<?> loc = Class.forName("jy", false, cl), rec = Class.forName("bpf", false, cl), snd = Class.forName("bpj", false, cl);
        cSoundLoc = loc.getConstructor(String.class);
        mSoundCreate = rec.getMethod("a", loc, float.class);
        mSoundHandler = Class.forName("ave", false, cl).getMethod("W");
        mSoundPlay = mSoundHandler.getReturnType().getMethod("a", snd);
    }

    /** Ванильный звук локально, без места (как у оружия: громкость 0.25, высота pitch). */
    static void sound(String name, float pitch) {
        java.util.List<String> s = soundSink;
        if (s != null) {
            s.add(name + "@" + pitch);
            return;
        }
        if (soundFailed) return;
        try {
            soundInit();
            Object mc = Tall.fMcInst.get(null);
            if (mc == null) return;
            mSoundPlay.invoke(mSoundHandler.invoke(mc), mSoundCreate.invoke(null, cSoundLoc.newInstance(name), pitch));
        } catch (Throwable ex) {
            soundFailed = true;
            System.err.println("[planet] звук выключен: " + ex);
        }
    }

    /** Название планеты для строк перехода: ENV, иначе точка навигации planetN, иначе «планета». */
    static String nameOf(int rank) {
        Env e = env;
        if (e != null && e.rank == rank) return e.name;
        for (Nav.Mark m : Nav.marks) if (("planet" + rank).equals(m.id) && m.name != null && !m.name.isEmpty()) return m.name;
        return "планета";
    }

    // ---------- раскадровка (F.3): чистая функция времени ----------

    /**
     * Anim.at(dir, t) — кадр перехода: dir 0 — вход (A0 захват, A1 пике, A2 вспышка, ожидание, C1 облака, C2 прорыв),
     * 1 — взлёт (L0, L1 форсаж, L2 вспышка, ожидание, L3 вид назад). t — секунды раскадровки: фаза A от START
     * (0…ta), ожидание стоит на ta, после него C/L3 — ta + время с конца ожидания. Значения непрерывны во времени
     * (на ta совпадают обе стороны; поза — поворот/пике фазы A и вид назад L3 — меняется только под белым экраном),
     * после end — покой: все эффекты 0, управление 1.
     */
    static final class Anim {
        static final double IN_A = 2.6, IN_C = 2.4, OUT_A = 2.4, OUT_C = 2.6;
        /** Конец тумана перехода: «нет» (дальше обычного) и самый плотный (экран целиком цвета тумана). */
        static final double FOG_FAR = 4096, FOG_NEAR = 0.6;

        static final class F {
            /** поле зрения (×), тряска (амплитуда, °), жар краёв, белый, дымка цвета неба, конец тумана (блоки), полосы, управление */
            double fov = 1, shake, glow, white, haze, fogEnd = FOG_FAR, streaks, input = 1;
            /** поза: нос к цели, доля пике, вид назад (L3) */
            double turn, travel, chase;
            /** купол неба гаснет до звёзд, синяя кромка снизу, плазма под белым, купол в цвет тумана, клочья облаков, строки */
            double space, rim, plasma, veil, clouds, title, arrival;

            double[] vals() {
                return new double[] {fov, shake, glow, white, haze, fogEnd, streaks, input, turn, travel, chase, space, rim, plasma, veil, clouds, title, arrival};
            }

            static F of(double[] v) {
                F f = new F();
                f.fov = v[0]; f.shake = v[1]; f.glow = v[2]; f.white = v[3]; f.haze = v[4]; f.fogEnd = v[5]; f.streaks = v[6]; f.input = v[7];
                f.turn = v[8]; f.travel = v[9]; f.chase = v[10]; f.space = v[11]; f.rim = v[12]; f.plasma = v[13]; f.veil = v[14];
                f.clouds = v[15]; f.title = v[16]; f.arrival = v[17];
                return f;
            }
        }

        static final String[] NAMES = {"fov", "shake", "glow", "white", "haze", "fogEnd", "streaks", "input", "turn", "travel", "chase",
                "space", "rim", "plasma", "veil", "clouds", "title", "arrival"};
        /** номера полей позы и конца тумана в vals() */
        static final int FOG = 5, TURN = 8, TRAVEL = 9, CHASE = 10;
        static final F IDLE = new F();

        static double ta(int dir) {
            return dir == 0 ? IN_A : OUT_A;
        }

        static double end(int dir) {
            return ta(dir) + (dir == 0 ? IN_C : OUT_C);
        }

        /** плавный шаг (производная 0 на краях) */
        static double sm(double a, double b, double x) {
            if (x <= a) return 0;
            if (x >= b) return 1;
            double u = (x - a) / (b - a);
            return u * u * (3 - 2 * u);
        }

        /** ещё плавнее (и вторая производная 0 на краях) — для поворота носа */
        static double ss(double a, double b, double x) {
            if (x <= a) return 0;
            if (x >= b) return 1;
            double u = (x - a) / (b - a);
            return u * u * u * (u * (6 * u - 15) + 10);
        }

        /** толчок: гаусс шириной w в момент c */
        static double bump(double x, double c, double w) {
            double u = (x - c) / w;
            return Math.exp(-0.5 * u * u);
        }

        /** a → b по логарифму (для конца тумана: от 0.6 до 4096 блоков — равномерно на глаз) */
        static double logLerp(double a, double b, double k) {
            return a * Math.pow(b / a, k);
        }

        static F at(int dir, double t) {
            if (!(t >= 0)) t = 0;
            if (t >= end(dir)) return IDLE;
            double ta = ta(dir);
            F f = new F();
            if (dir == 0) {
                if (t <= ta) {
                    f.input = 1 - sm(0, 0.4, t);                           // A0: управление уходит
                    f.turn = ss(0, 0.4, t);                                 //     нос к центру планеты
                    f.title = sm(0, 0.25, t) * (1 - sm(1.6, 2.1, t));       //     «ВХОД В АТМОСФЕРУ · ГЕЯ»
                    f.travel = t <= 0.4 ? 0 : Math.pow((t - 0.4) / (ta - 0.4), 3); // A1: пике, кубический разгон
                    f.fov = 1 + 0.25 * sm(0.4, 2.2, t);
                    f.streaks = sm(0.4, 2.0, t);
                    f.haze = 0.5 * sm(0.4, 2.2, t);
                    f.glow = 0.8 * sm(0.6, 2.0, t);
                    f.shake = 0.6 * sm(0.5, 2.2, t) + 0.35 * sm(2.2, ta, t); // A2: тряска на пике
                    f.white = Math.pow(sm(2.15, ta, t), 1.5);
                    f.fogEnd = logLerp(FOG_FAR, FOG_NEAR, sm(2.2, ta, t));  // под белым: мир планеты встретит туманом
                    f.veil = sm(2.2, ta, t);
                    f.plasma = sm(2.3, ta, t);
                    f.clouds = sm(2.2, ta, t);
                } else {
                    double c = t - ta;
                    f.white = 1 - sm(0, 0.7, c);                            // C1: белый → цвет тумана
                    f.plasma = 1 - sm(0, 0.5, c);
                    f.fov = 1 + 0.25 * (1 - sm(0, 0.8, c));
                    f.glow = c <= 0.8 ? 0.3 + 0.5 * (1 - sm(0, 0.8, c)) : 0.3 * (1 - sm(0.8, 2.0, c));
                    f.fogEnd = logLerp(FOG_NEAR, FOG_FAR, 1 - Math.pow(1 - c / IN_C, 1.6)); // ≈40 в 0.8, ≈900 в 1.6
                    f.veil = 1 - sm(0.5, 2.0, c);                           // C2: туман расходится, открывается поверхность
                    f.clouds = 1 - sm(0.6, 1.8, c);
                    f.haze = 0.5 * (1 - sm(0, 1.6, c));
                    f.streaks = 1 - sm(0, 2.0, c);
                    f.shake = 0.95 * (1 - sm(0, 2.0, c)) + 0.55 * bump(c, 1.0, 0.05) + 0.4 * bump(c, 1.42, 0.05) + 0.25 * bump(c, 1.85, 0.05);
                    f.input = sm(1.6, 2.4, c);                              //     управление за 1.6–2.4
                    f.arrival = sm(0.8, 1.2, c) * (1 - sm(2.0, 2.4, c));    //     «Гея · высота 400»
                }
            } else {
                if (t <= ta) {
                    f.input = 1 - sm(0, 0.3, t);                            // L0: «ВЫХОД НА ОРБИТУ», нос вверх до 70°
                    f.turn = ss(0, 0.5, t);
                    f.title = sm(0, 0.2, t) * (1 - sm(1.4, 1.9, t));
                    f.travel = t <= 0.3 ? 0 : Math.pow((t - 0.3) / (ta - 0.3), 3); // L1: форсаж вверх
                    f.fov = 1 + 0.15 * sm(0.3, 2.0, t);
                    f.streaks = sm(0.3, 1.6, t);
                    f.shake = 0.3 * sm(0.3, 1.2, t);
                    f.glow = 0.25 * sm(0.3, 1.0, t) * (1 - sm(1.2, 2.0, t));
                    f.space = sm(0.5, 2.0, t);                              //     купол гаснет, звёзды проступают
                    f.rim = sm(0.6, 1.6, t);                                //     синяя кромка атмосферы внизу
                    f.white = sm(2.0, ta, t);                               // L2: мягкая голубоватая вспышка
                    f.plasma = 0.4 * sm(2.1, ta, t);
                } else {
                    double c = t - ta;
                    f.white = 1 - sm(0, 0.6, c);                            // L3: вспышка гаснет
                    f.plasma = 0.4 * (1 - sm(0, 0.4, c));
                    f.space = 1 - sm(0, 0.6, c);
                    f.fov = 1 + 0.15 * (1 - sm(0, 1.0, c));
                    f.streaks = 1 - sm(0, 1.0, c);
                    f.shake = 0.3 * (1 - sm(0, 1.0, c));
                    f.rim = 1 - sm(0, 1.0, c);
                    f.chase = 1 - sm(1.4, 2.5, c);                          //     вид назад на планету, потом прежний
                    f.input = sm(1.6, 2.6, c);
                    f.arrival = sm(0.3, 0.7, c) * (1 - sm(1.6, 2.1, c));    //     «Орбита · Гея»
                }
            }
            return f;
        }

        /** a → b на долю k (конец тумана — по логарифму). */
        static F mix(F a, F b, double k) {
            double[] x = a.vals(), y = b.vals(), r = new double[x.length];
            for (int i = 0; i < x.length; i++) r[i] = i == FOG ? logLerp(x[i], y[i], k) : x[i] + (y[i] - x[i]) * k;
            return F.of(r);
        }

        static final class Cue {
            final double t;
            final String name;
            final float pitch;

            Cue(double t, String name, float pitch) {
                this.t = t;
                this.name = name;
                this.pitch = pitch;
            }
        }

        /** Звуки входа: зажигание, гул и треск нарастают, хлопок на вспышке; на прорыве — ветер и три толчка. */
        static final Cue[] IN_CUES = {
                new Cue(0.0, "fireworks.launch", 0.5f), new Cue(0.45, "mob.enderdragon.wings", 0.5f), new Cue(1.1, "fire.fire", 0.6f),
                new Cue(1.5, "mob.enderdragon.wings", 0.62f), new Cue(1.95, "mob.blaze.breathe", 0.5f), new Cue(2.42, "random.explode", 0.55f),
                new Cue(IN_A + 0.05, "mob.enderdragon.wings", 1.0f), new Cue(IN_A + 1.0, "fireworks.blast_far", 0.55f),
                new Cue(IN_A + 1.42, "fireworks.blast_far", 0.65f), new Cue(IN_A + 1.85, "fireworks.blast_far", 0.75f)};
        /** Звуки взлёта: зажигание, форсаж, мягкий хлопок; на орбите — звон и разворот камеры. */
        static final Cue[] OUT_CUES = {
                new Cue(0.0, "fireworks.launch", 0.7f), new Cue(0.3, "mob.enderdragon.wings", 0.75f), new Cue(1.1, "mob.enderdragon.wings", 0.9f),
                new Cue(2.05, "fireworks.largeBlast_far", 0.75f), new Cue(OUT_A + 0.1, "fireworks.twinkle_far", 0.6f),
                new Cue(OUT_A + 1.45, "mob.enderdragon.wings", 1.4f)};

        private Anim() {}
    }

    // ---------- картинка перехода: поза, камера, небо ----------

    /** Кватернион «нос по f, верх ближе к up» (нос = +Z, левый борт = +X, верх = +Y). */
    static double[] look(double[] f, double[] up) {
        f = Space.norm(f);
        double[] l = Space.cross(up, f);
        double ll = Math.sqrt(l[0] * l[0] + l[1] * l[1] + l[2] * l[2]);
        if (!(ll > 1e-6)) l = Space.cross(Math.abs(f[1]) < 0.9 ? new double[] {0, 1, 0} : new double[] {1, 0, 0}, f);
        l = Space.norm(l);
        double[] u = Space.cross(f, l);
        // матрица по столбцам [l u f] → кватернион
        double m00 = l[0], m10 = l[1], m20 = l[2], m01 = u[0], m11 = u[1], m21 = u[2], m02 = f[0], m12 = f[1], m22 = f[2];
        double tr = m00 + m11 + m22, x, y, z, w;
        if (tr > 0) {
            double s = Math.sqrt(tr + 1) * 2;
            w = 0.25 * s; x = (m21 - m12) / s; y = (m02 - m20) / s; z = (m10 - m01) / s;
        } else if (m00 > m11 && m00 > m22) {
            double s = Math.sqrt(1 + m00 - m11 - m22) * 2;
            w = (m21 - m12) / s; x = 0.25 * s; y = (m01 + m10) / s; z = (m02 + m20) / s;
        } else if (m11 > m22) {
            double s = Math.sqrt(1 + m11 - m00 - m22) * 2;
            w = (m02 - m20) / s; x = (m01 + m10) / s; y = 0.25 * s; z = (m12 + m21) / s;
        } else {
            double s = Math.sqrt(1 + m22 - m00 - m11) * 2;
            w = (m10 - m01) / s; x = (m02 + m20) / s; y = (m12 + m21) / s; z = 0.25 * s;
        }
        return Quat.norm(new double[] {x, y, z, w});
    }

    /** Тело планеты ранга rank в космосе (MC189|Bodies), null — нет. */
    static Space.Body bodyOf(int rank) {
        for (Space.Body b : Space.bodies) if (b.kind != 0 && rankOf(b) == rank) return b;
        return null;
    }

    /** Глубина пике у поверхности: остаётся столько блоков до модели. */
    static final double DIVE_LEFT = 40, CLIMB = 260, CLIMB_DEG = 70;

    /** Цель позы фазы A по кораблю, каким его держит сервер: вход — нос к центру и путь до s = 40; взлёт — нос на 70° вверх. */
    static void preparePose(Transit t, double x, double y, double z, double[] q) {
        double[] up = Quat.rotate(q, 0, 1, 0);
        if (t.dir == 0) {
            double[] d = {t.lx - x, t.ly - y, t.lz - z};
            double l = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2]);
            if (!(l > 1e-6) || !(l < 1e9)) d = Quat.rotate(q, 0, 0, 1);
            t.way = Space.norm(d);
            t.lookQ = look(t.way, up);
            t.dist = 0;
            Space.Body b = bodyOf(t.rank);
            if (b != null && l < 1e9) { // путь до s = 40 по лучу (s вдоль луча убывает монотонно — деление пополам)
                double lo = 0, hi = l;
                if (shellS(b.x, b.y, b.z, b.r, x, y, z) > DIVE_LEFT) {
                    for (int i = 0; i < 60; i++) {
                        double m = (lo + hi) / 2;
                        if (shellS(b.x, b.y, b.z, b.r, x + t.way[0] * m, y + t.way[1] * m, z + t.way[2] * m) > DIVE_LEFT) lo = m;
                        else hi = m;
                    }
                    t.dist = lo;
                }
            }
        } else {
            double[] f = Quat.rotate(q, 0, 0, 1);
            double[] h = {f[0], 0, f[2]};
            double hl = Math.sqrt(h[0] * h[0] + h[2] * h[2]);
            h = hl > 1e-6 ? new double[] {h[0] / hl, 0, h[2] / hl} : new double[] {1, 0, 0};
            double a = Math.toRadians(CLIMB_DEG), c = Math.cos(a), s = Math.sin(a);
            t.way = new double[] {h[0] * c, s, h[2] * c};
            t.lookQ = look(t.way, new double[] {-h[0] * s, c, -h[2] * s});
            t.dist = CLIMB;
        }
        t.poseReady = true;
    }

    /** Вшито после Pilot.poseAt (камера и корабль пилота): фаза A — нос к цели и пике; только картинка. */
    static void pose(Pilot p, double[] pos, double[][] rot) {
        Transit t = transit;
        if (t == null || t.committed) return; // после COMMIT корабль уже на новом месте
        Anim.F f = frame();
        if (f.turn <= 0 && f.travel <= 0) return;
        if (!t.poseReady) preparePose(t, p.x, p.y, p.z, p.q);
        rot[0] = Quat.slerp(rot[0], t.lookQ, Math.min(1, f.turn));
        double k = f.travel * t.dist;
        pos[0] += t.way[0] * k;
        pos[1] += t.way[1] * k;
        pos[2] += t.way[2] * k;
    }

    /**
     * Камера L3: вид назад. chase = 1 — впереди и выше корабля, смотрит на него (за кормой планета); дальше облёт сбоку
     * назад и подлёт к обычной камере (cp, view) — к сиденью или виду F5. Возвращает {позиция, поворот}.
     */
    static double[][] chaseCam(double radius, double[] pos, double[] o, double[] cp, double[] view, double chase) {
        double ro = radius * 2.4, hh = radius * 0.65;
        double[] up = Quat.rotate(o, 0, 1, 0);
        double u = 1 - Math.max(0, Math.min(1, chase));
        double[] aim = {pos[0] + up[0] * radius * 0.15, pos[1] + up[1] * radius * 0.15, pos[2] + up[2] * radius * 0.15};
        double th = Math.PI * Math.min(1, u / 0.7);
        double[] loc = Quat.rotate(o, Math.sin(th) * ro, hh, Math.cos(th) * ro);
        double[] orbit = {pos[0] + loc[0], pos[1] + loc[1], pos[2] + loc[2]};
        double[] orbitView = look(new double[] {aim[0] - orbit[0], aim[1] - orbit[1], aim[2] - orbit[2]}, up);
        if (u <= 0.7) return new double[][] {orbit, orbitView};
        double w = Anim.sm(0.7, 1, u);
        return new double[][] {{orbit[0] + (cp[0] - orbit[0]) * w, orbit[1] + (cp[1] - orbit[1]) * w, orbit[2] + (cp[2] - orbit[2]) * w},
                Quat.slerp(orbitView, view, w)};
    }

    /** Тряска: сумма трёх синусов разных частот по рысканью, тангажу и крену (амплитуда amp°, время time с). */
    static double[] shaken(double[] view, double amp, double time) {
        double y = amp * (0.55 * Math.sin(2 * Math.PI * 7.3 * time) + 0.3 * Math.sin(2 * Math.PI * 13.1 * time + 1.3) + 0.15 * Math.sin(2 * Math.PI * 23.7 * time + 2.1));
        double p = amp * (0.55 * Math.sin(2 * Math.PI * 6.1 * time + 0.7) + 0.3 * Math.sin(2 * Math.PI * 11.7 * time + 2.6) + 0.15 * Math.sin(2 * Math.PI * 19.9 * time + 0.4));
        double r = amp * 0.6 * (0.6 * Math.sin(2 * Math.PI * 4.3 * time + 1.9) + 0.4 * Math.sin(2 * Math.PI * 9.7 * time));
        return Quat.rot(Quat.rot(Quat.rot(view, 1, y), 0, p), 2, r);
    }

    /** Время эффектов (шум, тряска), секунды от START. */
    static double fxTime() {
        if (fxOverride != null) return fxTime;
        Transit t = transit;
        return t == null ? 0 : (nowNs() - t.t0) / 1e9;
    }

    /** Фаза полос скорости: копится по кадрам, скорость — от густоты полос (без рывков, когда густота меняется). */
    static double streakPhase(Anim.F f) {
        if (fxOverride != null) return fxPhase;
        Transit t = transit;
        if (t == null) return 0;
        long now = nowNs();
        double dt = Math.max(0, Math.min(0.1, (now - t.phaseNs) / 1e9));
        t.phaseNs = now;
        t.phase += dt * (0.25 + 0.9 * f.streaks);
        return t.phase;
    }

    static int fxDirNow() {
        if (fxOverride != null) return fxDir;
        Transit t = transit;
        return t == null ? 0 : t.dir;
    }

    static int fxRankNow() {
        if (fxOverride != null) return fxRank;
        Transit t = transit;
        return t == null ? 0 : t.rank;
    }

    /** Конец тумана перехода для Edge (на планете: C1 — 0.6…24 блока, C2 — до обычного). */
    static float fxFogEnd() {
        return (float) frame().fogEnd;
    }

    /** Цвет атмосферы: на планете — горизонт ENV со светом дня, в космосе — ореол тела. */
    static float[] atmColor() {
        Env e = env;
        if (e != null && !Space.active) {
            float k = bright(lastDay);
            return new float[] {cr(e.horizon) * k, cg(e.horizon) * k, cb(e.horizon) * k};
        }
        Space.Body b = bodyOf(fxRankNow());
        if (b != null) {
            float[] h = haloColor(b);
            return new float[] {h[0], h[1], h[2]};
        }
        return new float[] {0.6f, 0.78f, 1f};
    }

    /**
     * Вшито в Space.drawSky после звёзд: дымка входа (A1) — небо космоса затягивает цветом атмосферы, звёзды гаснут
     * (модель планеты рисуется поверх).
     */
    static void skyTint() {
        Anim.F f = frame();
        if (f.haze <= 0.002) return;
        float[] c = atmColor();
        boolean tex = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glColor4f(c[0] * 0.55f, c[1] * 0.55f, c[2] * 0.6f, (float) Math.min(1, f.haze * 1.8));
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex3f(-1, -1, 0);
        GL11.glVertex3f(1, -1, 0);
        GL11.glVertex3f(1, 1, 0);
        GL11.glVertex3f(-1, 1, 0);
        GL11.glEnd();
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        if (tex) GL11.glEnable(GL11.GL_TEXTURE_2D);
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
        noiseTex = -1;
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
        Env e = tinted(env);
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
        float end = hasDouble() ? Math.max(edge * Edge.END, DOUBLE_FADE) : edge * Edge.END;
        return Zone.fogEnd(end, Zone.kNow()); // заражённая зона: ближе к 80 блокам (после DOUBLE_FADE)
    }

    /** Окружение с цветами, смешанными с цветом заражённой зоны (Zone, 0.7·k); k = 0 — то же самое окружение. */
    private static Env tintFor, tintOut;
    private static float tintK = Float.NaN;

    static Env tinted(Env e) {
        float k = Zone.kNow();
        if (e == null || !(k > 0)) return e;
        if (e == tintFor && k == tintK) return tintOut; // в кадре зовут много раз (туман, небо) — одна копия
        Env t = new Env();
        t.rank = e.rank;
        t.type = e.type;
        t.w = e.w;
        t.y0 = e.y0;
        t.a = e.a;
        t.yOut = e.yOut;
        t.name = e.name;
        t.zenith = Zone.tint(e.zenith, k);
        t.horizon = Zone.tint(e.horizon, k);
        t.fog = Zone.tint(e.fog, k);
        tintFor = e;
        tintK = k;
        tintOut = t;
        return t;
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
        e = tinted(e); // заражённая зона: купол, туман двойника и фон — в цвет заражения
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        float day = daylight(ang);
        lastDay = day;
        float k = bright(day);
        // переход (Anim): взлёт — купол гаснет до космоса (space), вход — купол в цвет тумана (veil), туман ближе (fogEnd)
        Anim.F fx = frame();
        float sp = (float) Math.max(0, Math.min(1, fx.space)), veil = (float) Math.max(0, Math.min(1, fx.veil));
        GL11.glClearColor(cr(e.fog) * k + (Space.BG_R - cr(e.fog) * k) * sp, cg(e.fog) * k + (Space.BG_G - cg(e.fog) * k) * sp,
                cb(e.fog) * k + (Space.BG_B - cb(e.fog) * k) * sp, 1f);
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
        // (и масштаб поля зрения перехода)
        MV.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MV);
        double[] eye = Space.eyeOffset(MV);
        camX -= eye[0];
        camY -= eye[1];
        camZ -= eye[2];
        MV.put(12, 0).put(13, 0).put(14, 0);
        GL11.glLoadMatrix(MV);
        // 1. звёзды космоса (ночью; поворачиваются с небом)
        float night = 1 - day;
        if (night > 0.02f || sp > 0.02f) {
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
                    if (veil > 0) for (int ch = 0; ch < 3; ch++) col[ch] += (fogCh(e, ch) * k - col[ch]) * veil;
                    GL11.glColor4f(col[0], col[1], col[2], col[3] * (1 - sp));
                    GL11.glVertex3d(x * R, y * R, z * R);
                }
            }
        }
        GL11.glEnd();
        // 3. солнце (сложение света) и луна
        if (Space.glowTex < 0) Space.glowTex = Space.texture(Space.glow(128));
        cloudTex();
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
        drawDouble(e, camX, camY, camZ, edge, k, (float) fx.fogEnd);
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
    static void drawDouble(Env e, double camX, double camY, double camZ, float edge, float k, float fxEnd) {
        if (camY < doubleY(e) + 8) return; // под плоскостью (пещеры) — не закрывать небо
        int t = texture(e.rank);
        if (t < 0) return;
        float base = fogEnd(edge), end = base, start = edge * Edge.START;
        if (fxEnd < end) { // переход: туман облаков (как у чанков в Edge)
            end = Math.max(0.5f, fxEnd);
            start = Math.min(start, end * 0.05f);
        }
        start = Edge.fogStart(start, end); // зона тянет конец к 80 — начало не дальше конца
        double s = Space.D / base;
        double half = base * 1.02, dy = (doubleY(e) - camY) * s;
        double ux = canon(camX, e.w) + (camX - Math.floor(camX)), uz = canon(camZ, e.w) + (camZ - Math.floor(camZ));
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, t);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_FOG);
        GL11.glFogi(GL11.GL_FOG_MODE, GL11.GL_LINEAR);
        GL11.glFog(GL11.GL_FOG_COLOR, fogColor0(e, k));
        GL11.glFogf(GL11.GL_FOG_START, (float) (start * s));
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

    static float fogCh(Env e, int ch) {
        return ch == 0 ? cr(e.fog) : ch == 1 ? cg(e.fog) : cb(e.fog);
    }

    static FloatBuffer fogColor0(Env e, float k) {
        FloatBuffer b = BufferUtils.createFloatBuffer(4);
        b.put(cr(e.fog) * k).put(cg(e.fog) * k).put(cb(e.fog) * k).put(1f).flip();
        return b;
    }

    // ---------- наложения перехода (2D, пиксели экрана; только GL 1.x) ----------

    static int noiseTex = -1;

    /** Замкнутый по краям шум (fbm на периодической решётке): плитка без шва для бегущего жара и плазмы. */
    static byte[] tileNoise(int n, long seed) {
        byte[] px = new byte[n * n * 4];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                double v = 0, amp = 0.5, sum = 0;
                int per = 4;
                for (int o = 0; o < 5; o++) {
                    v += pnoise(x * per / (double) n, y * per / (double) n, per, seed + o) * amp;
                    sum += amp;
                    amp *= 0.5;
                    per *= 2;
                }
                double a = Math.max(0, Math.min(1, (v / sum - 0.22) / 0.6));
                Space.put(px, (y * n + x) * 4, Math.pow(a, 1.3));
            }
        }
        return px;
    }

    static double pnoise(double x, double y, int per, long seed) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        double fx = x - xi, fy = y - yi;
        fx = fx * fx * (3 - 2 * fx);
        fy = fy * fy * (3 - 2 * fy);
        int x0 = Math.floorMod(xi, per), x1 = Math.floorMod(xi + 1, per), y0 = Math.floorMod(yi, per), y1 = Math.floorMod(yi + 1, per);
        double a = Space.hash(x0, y0, seed), b = Space.hash(x1, y0, seed), c = Space.hash(x0, y1, seed), d = Space.hash(x1, y1, seed);
        return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fy;
    }

    static int noise() {
        if (noiseTex >= 0) return noiseTex;
        byte[] px = tileNoise(128, 4242);
        ByteBuffer buf = BufferUtils.createByteBuffer(px.length);
        buf.put(px).flip();
        noiseTex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, noiseTex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 128, 128, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        return noiseTex;
    }

    static int cloudTex() {
        if (Space.cloudTex < 0) Space.cloudTex = Space.texture(Space.cloud(128, 7));
        return Space.cloudTex;
    }

    static double frac(double v) {
        return v - Math.floor(v);
    }

    /**
     * Все наложения кадра f поверх мира и HUD (пиксели экрана, начало — верх-лево; состояние — как у Ships.begin2d).
     * time — секунды от START (шум), phase — фаза полос, dir — вход/взлёт; fr == null (проверка без окна) — без строк.
     */
    static void drawFx(Object fr, int w, int h, int sc, Anim.F f, int dir, double time, double phase, String name, long alt) throws Exception {
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        if (f.haze > 0.002) {                       // дымка цвета неба
            float[] c = atmColor();
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            quad(0, 0, w, h, c[0], c[1], c[2], (float) (f.haze * 0.6));
        }
        if (f.clouds > 0.002) puffs(w, h, f.clouds, time);
        if (f.streaks > 0.002) streaks(w, h, f.streaks, phase, dir);
        if (f.glow > 0.002) glow(w, h, f.glow, time);
        if (f.rim > 0.002) rim(w, h, f.rim);
        if (f.white > 0.002) whiteOut(w, h, f.white, f.plasma, dir, time);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(1f, 1f, 1f, 1f);
        if (fr == null) return;
        if (f.title > 0.02) bigText(fr, w, h, sc, (dir == 0 ? "Вход в атмосферу · " + name : "Выход на орбиту").toUpperCase(java.util.Locale.ROOT), f.title, 0xFFE4C4);
        if (f.arrival > 0.02) bigText(fr, w, h, sc, dir == 0 ? name + " · высота " + alt : "Орбита · " + name, f.arrival, 0xE6F2FF);
    }

    static void quad(double x, double y, double w, double h, float r, float g, float b, float a) {
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2d(x, y);
        GL11.glVertex2d(x, y + h);
        GL11.glVertex2d(x + w, y + h);
        GL11.glVertex2d(x + w, y);
        GL11.glEnd();
    }

    /**
     * Жар по краям: четыре полосы от бело-жёлтой кромки к оранжевому и в прозрачное; поверх — два слоя бегущего
     * шума (плазма срывается наружу), сложением света.
     */
    static void glow(int w, int h, double g, double time) {
        double d = Math.min(w, h) * (0.14 + 0.22 * g), d1 = d * 0.3;
        float a = (float) Math.min(1, g);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        int tex = noise();
        for (int layer = 0; layer < 3; layer++) {
            float k = layer == 0 ? 0.5f : 0.75f;
            double scale = layer == 1 ? 1.0 : 2.3, flow = time * (layer == 1 ? 0.45 : 1.1);
            if (layer == 0) GL11.glDisable(GL11.GL_TEXTURE_2D);
            else {
                GL11.glEnable(GL11.GL_TEXTURE_2D);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            }
            GL11.glBegin(GL11.GL_QUADS);
            for (int e = 0; e < 4; e++) {
                double len = e < 2 ? h : w;
                band(e, w, h, len, 0, d1, 1f, 0.93f, 0.7f, a * k, 1f, 0.5f, 0.14f, a * k * 0.85f, scale, flow);
                band(e, w, h, len, d1, d, 1f, 0.5f, 0.14f, a * k * 0.85f, 1f, 0.3f, 0.05f, 0f, scale, flow);
            }
            GL11.glEnd();
        }
        GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    /** Полоса края e (0 лево, 1 право, 2 верх, 3 низ) от глубины q0 до q1; шум течёт к краю. */
    static void band(int e, int w, int h, double len, double q0, double q1, float r0, float g0, float b0, float a0,
                     float r1, float g1, float b1, float a1, double scale, double flow) {
        double unit = h * 0.5;
        double[][] v = {{0, q0}, {len, q0}, {len, q1}, {0, q1}};
        for (double[] s : v) {
            boolean in = s[1] == q0;
            GL11.glColor4f(in ? r0 : r1, in ? g0 : g1, in ? b0 : b1, in ? a0 : a1);
            GL11.glTexCoord2d(s[0] / unit * scale + e * 0.37, s[1] / unit * scale + flow);
            double x = e == 0 ? s[1] : e == 1 ? w - s[1] : s[0], y = e == 0 || e == 1 ? s[0] : e == 2 ? s[1] : h - s[1];
            GL11.glVertex2d(x, y);
        }
    }

    /** Полосы скорости из точки схода (середина экрана): голова яркая, хвост прозрачный, длина ∝ скорости. */
    static void streaks(int w, int h, double s, double phase, int dir) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        double cx = w / 2.0, cy = h / 2.0, R = Math.hypot(cx, cy), px = h / 540.0;
        float cr = dir == 0 ? 1f : 0.8f, cg = dir == 0 ? 0.92f : 0.9f, cb = dir == 0 ? 0.8f : 1f;
        GL11.glBegin(GL11.GL_QUADS);
        for (int i = 0; i < 140; i++) {
            double ang = 2 * Math.PI * Space.unit(Space.h3(i, 1, 0, 77)), v = 0.6 + 0.8 * Space.unit(Space.h3(i, 2, 0, 77));
            double z = frac(phase * v + Space.unit(Space.h3(i, 3, 0, 77)));
            double r0 = R * (0.06 + 1.1 * z * z), len = R * (0.015 + 0.3 * s * v) * (0.35 + z);
            double a = s * 0.55 * Anim.sm(0, 0.18, z) * (1 - Anim.sm(0.8, 1, z));
            if (a < 0.004) continue;
            double ux = Math.cos(ang), uy = Math.sin(ang), wd = px * (0.5 + 1.8 * z), nx = -uy, ny = ux;
            double hx = cx + ux * (r0 + len), hy = cy + uy * (r0 + len), tx = cx + ux * r0, ty = cy + uy * r0;
            GL11.glColor4f(cr, cg, cb, 0f);
            GL11.glVertex2d(tx - nx * wd * 0.3, ty - ny * wd * 0.3);
            GL11.glVertex2d(tx + nx * wd * 0.3, ty + ny * wd * 0.3);
            GL11.glColor4f(cr, cg, cb, (float) a);
            GL11.glVertex2d(hx + nx * wd, hy + ny * wd);
            GL11.glVertex2d(hx - nx * wd, hy - ny * wd);
        }
        GL11.glEnd();
    }

    /** Клочья облаков при прорыве (C): мягкие пятна разлетаются из точки схода и растут — корабль проходит сквозь слой. */
    static void puffs(int w, int h, double k, double time) {
        Env e = env;
        float lb = bright(lastDay);
        float r = e != null ? (cr(e.fog) * 0.6f + 0.4f) * lb : 0.95f, g = e != null ? (cg(e.fog) * 0.6f + 0.4f) * lb : 0.95f,
                b = e != null ? (cb(e.fog) * 0.6f + 0.4f) * lb : 0.97f;
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, cloudTex());
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        double cx = w / 2.0, cy = h * 0.55, R = Math.hypot(w / 2.0, h / 2.0);
        GL11.glBegin(GL11.GL_QUADS);
        for (int i = 0; i < 18; i++) {
            double ang = 2 * Math.PI * Space.unit(Space.h3(i, 4, 0, 91)), ph = Space.unit(Space.h3(i, 5, 0, 91));
            double z = frac(time * 0.55 + ph);
            double rr = R * (0.05 + 0.95 * z * z), size = h * (0.25 + 1.1 * z);
            float a = (float) (k * 0.75 * Anim.sm(0, 0.25, z) * (1 - Anim.sm(0.75, 1, z)));
            if (a < 0.004) continue;
            double x = cx + Math.cos(ang) * rr, y = cy + Math.sin(ang) * rr * 0.8;
            GL11.glColor4f(r, g, b, a);
            GL11.glTexCoord2d(0, 0);
            GL11.glVertex2d(x - size, y - size);
            GL11.glTexCoord2d(0, 1);
            GL11.glVertex2d(x - size, y + size);
            GL11.glTexCoord2d(1, 1);
            GL11.glVertex2d(x + size, y + size);
            GL11.glTexCoord2d(1, 0);
            GL11.glVertex2d(x + size, y - size);
        }
        GL11.glEnd();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    /** Синяя кромка атмосферы внизу экрана (взлёт): дуга огромного круга, под ней — тёмная сторона планеты. */
    static void rim(int w, int h, double k) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        double R = w * 1.3, cx = w / 2.0, top = h * (1.04 - 0.16 * k), cy = top + R, band = h * 0.07;
        double half = Math.asin(Math.min(1, (w * 0.5 + h * 0.2) / R));
        int n = 96;
        float a = (float) k;
        // тёмная сторона: под кромкой
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        arc(cx, cy, R - h * 0.7, R - band * 1.4, half, n, 0.02f, 0.05f, 0.14f, a * 0.55f, 0.06f, 0.16f, 0.38f, a * 0.45f);
        // свечение кромки: сложением, к ярко-голубой линии и наружу в прозрачное
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        arc(cx, cy, R - band * 1.4, R, half, n, 0.1f, 0.3f, 0.9f, 0f, 0.55f, 0.82f, 1f, a * 0.9f);
        arc(cx, cy, R, R + band, half, n, 0.55f, 0.82f, 1f, a * 0.9f, 0.3f, 0.55f, 1f, 0f);
    }

    /** Кольцо от радиуса r0 до r1 вокруг (cx, cy) в секторе ±half от верха; цвета по радиусу. */
    static void arc(double cx, double cy, double r0, double r1, double half, int n, float ra, float ga, float ba, float aa,
                    float rb, float gb, float bb, float ab) {
        GL11.glBegin(GL11.GL_QUAD_STRIP);
        for (int i = 0; i <= n; i++) {
            double th = -half + 2 * half * i / n, sx = Math.sin(th), sy = -Math.cos(th);
            GL11.glColor4f(ra, ga, ba, aa);
            GL11.glVertex2d(cx + sx * r0, cy + sy * r0);
            GL11.glColor4f(rb, gb, bb, ab);
            GL11.glVertex2d(cx + sx * r1, cy + sy * r1);
        }
        GL11.glEnd();
    }

    /** Белый экран (у взлёта — голубоватый) и под ним медленная «плазма» — два слоя шума, тёплый и розовый. */
    static void whiteOut(int w, int h, double wh, double pl, int dir, double time) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        float a = (float) Math.min(1, wh);
        if (dir == 0) quad(0, 0, w, h, 1f, 1f, 1f, a);
        else quad(0, 0, w, h, 0.88f, 0.94f, 1f, a);
        double k = pl * a;
        if (k <= 0.002) return;
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, noise());
        double unit = h * 0.8;
        float[][] tint = dir == 0 ? new float[][] {{1f, 0.8f, 0.6f}, {1f, 0.74f, 0.84f}} : new float[][] {{0.72f, 0.84f, 1f}, {0.85f, 0.8f, 1f}};
        double[][] drift = {{0.05, 0.03, 1.3}, {-0.04, 0.06, 2.1}};
        GL11.glBegin(GL11.GL_QUADS);
        for (int l = 0; l < 2; l++) {
            GL11.glColor4f(tint[l][0], tint[l][1], tint[l][2], (float) (k * (dir == 0 ? 0.16 : 0.12)));
            double ox = time * drift[l][0], oy = time * drift[l][1], sc = drift[l][2];
            double[][] c = {{0, 0}, {0, h}, {w, h}, {w, 0}};
            for (double[] p : c) {
                GL11.glTexCoord2d(p[0] / unit * sc + ox, p[1] / unit * sc + oy);
                GL11.glVertex2d(p[0], p[1]);
            }
        }
        GL11.glEnd();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    /** Крупная строка перехода по центру сверху с тонкими линиями по бокам; alpha — прозрачность. */
    static void bigText(Object fr, int w, int h, int sc, String s, double alpha, int rgb) throws Exception {
        int a = (int) Math.round(Math.max(0, Math.min(1, alpha)) * 255);
        if (a < 6) return;
        int k = Math.max(1, sc * 2);
        while (k > 1 && Ui.width(fr, s) * k > w * 0.8) k--;
        int tw = Ui.width(fr, s);
        double x = (w / (double) k - tw) / 2, y = h * 0.2 / k;
        GL11.glPushMatrix();
        GL11.glScalef(k, k, 1f);
        Ui.flat();
        Ui.rect(x - 34, y + 3, 26, 1, (a * 6 / 10) << 24 | rgb);
        Ui.rect(x + tw + 8, y + 3, 26, 1, (a * 6 / 10) << 24 | rgb);
        Ui.textA(fr, s, x, y, a << 24 | rgb);
        GL11.glPopMatrix();
        GL11.glDisable(GL11.GL_TEXTURE_2D);
    }

    // ---------- HUD ----------

    /** Строка HUD на планете: название, канонические X/Z, высота над Y0. Мировые координаты ног. */
    static String hudLine(Env e, double x, double y, double z) {
        return e.name + "  ·  X " + canon(x, e.w) + "  Z " + canon(z, e.w) + "  ·  высота " + ((long) Math.floor(y) - e.y0);
    }

    /** Из Ships.crosshair (2D в пикселях экрана): наложения перехода и строка планеты. */
    static void hud(Object fr, int w, int h, int sc) throws Exception {
        Transit t = transit;
        Anim.F f = frame();
        if (t != null) {
            Env e = env;
            Pilot p = Ships.pilot;
            long alt = e != null && p != null ? (long) Math.floor(p.y) - e.y0 : 0;
            String name = e != null && e.rank == t.rank ? e.name : t.name;
            drawFx(fr, w, h, sc, f, t.dir, fxTime(), streakPhase(f), name, alt);
        }
        Env e = env;
        if (e == null || f.white > 0.3 || f.title > 0.05 || f.arrival > 0.05) return; // строка перехода вместо строки HUD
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
