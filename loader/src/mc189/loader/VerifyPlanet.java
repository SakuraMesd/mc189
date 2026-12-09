package mc189.loader;

import org.lwjgl.opengl.GL11;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Проверка без окна (docs/PLANETS-V3.md F.4, этап 6): разбор MC189|Planet (ENV, START/COMMIT/ARRIVED/ABORT, MAP),
 * Hi версии 3, замыкание координат и HUD, остановка автопилота на s = 450; кадры неба планеты и модели вблизи в PNG
 * (game/planet-sky-day.png, planet-sky-night.png, planet-sky-types.png, planet-model-450.png, planet-model-far.png).
 */
final class VerifyPlanet {
    static final Charset UTF8 = Charset.forName("UTF-8");

    static int run() {
        int fail = 0;
        fail += parse();
        fail += anim();
        Boolean shots = shots();
        if (shots == Boolean.FALSE) fail++;
        Boolean anim = animShots();
        if (anim == Boolean.FALSE) fail++;
        return fail;
    }

    // ---------- байты сообщений (как у сервера: proto::Buf, big-endian, строка — varint + UTF-8) ----------

    static final class B {
        final ByteArrayOutputStream o = new ByteArrayOutputStream();

        B u8(int v) {
            o.write(v);
            return this;
        }

        B u16(int v) {
            return u8(v >> 8).u8(v);
        }

        B i32(int v) {
            return u8(v >>> 24).u8(v >>> 16).u8(v >>> 8).u8(v);
        }

        B f32(float v) {
            return i32(Float.floatToIntBits(v));
        }

        B f64(double v) {
            long l = Double.doubleToLongBits(v);
            return i32((int) (l >>> 32)).i32((int) l);
        }

        B str(String s) {
            byte[] b = s.getBytes(UTF8);
            int v = b.length;
            while ((v & ~0x7F) != 0) {
                u8((v & 0x7F) | 0x80);
                v >>>= 7;
            }
            u8(v);
            o.write(b, 0, b.length);
            return this;
        }

        B raw(byte[] b) {
            o.write(b, 0, b.length);
            return this;
        }

        byte[] take() {
            return o.toByteArray();
        }
    }

    /** ENV Геи (цвета — как у сервера для живой планеты). */
    static byte[] envMsg(int rank, String name, int type, int w, int y0, int a, int zen, int hor, int fog) {
        return new B().u8(0).u8(rank).str(name).u8(type).i32(w).i32(y0).i32(a).i32(y0 + a + 600).i32(zen).i32(hor).i32(fog).take();
    }

    /** Синтетическая карта: материки, океаны, горы (RGB + высота), периодична по обеим осям (как мир планеты). */
    static byte[] synthMap(int n, long seed) {
        byte[] raw = new byte[n * n * 4];
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < n; i++) {
                double u = (double) i / n, v = (double) j / n;
                double h = 0;
                for (int o = 1; o <= 5; o++) {
                    double f = 1 << o;
                    h += Math.sin(2 * Math.PI * (u * f + Space.unit(Space.h3(o, 1, 0, seed)))) * Math.cos(2 * Math.PI * (v * f * 0.5 + Space.unit(Space.h3(o, 2, 0, seed))) + 3 * Math.sin(2 * Math.PI * u)) / f;
                }
                h = Math.max(-1, Math.min(1, h * 1.4));
                int r, g, b;
                if (h < -0.05) { r = 30; g = 70 + (int) (h * 30); b = 160 + (int) (h * 40); }
                else if (h < 0.35) { r = 60 + (int) (h * 80); g = 140 - (int) (h * 40); b = 50; }
                else { r = 120 + (int) (h * 90); g = 110 + (int) (h * 90); b = 100 + (int) (h * 100); }
                double pole = Math.abs(v - 0.5) * 2;
                if (pole > 0.85) r = g = b = 235;
                int at = (j * n + i) * 4;
                raw[at] = (byte) Math.max(0, Math.min(255, r));
                raw[at + 1] = (byte) Math.max(0, Math.min(255, g));
                raw[at + 2] = (byte) Math.max(0, Math.min(255, b));
                raw[at + 3] = (byte) (int) ((h + 1) * 127.5);
            }
        }
        return raw;
    }

    static byte[] mapMsg(int rank, int n, byte[] raw) {
        java.util.zip.Deflater def = new java.util.zip.Deflater();
        def.setInput(raw);
        def.finish();
        ByteArrayOutputStream z = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        while (!def.finished()) z.write(buf, 0, def.deflate(buf));
        def.end();
        return new B().u8(5).u8(rank).u16(n).raw(z.toByteArray()).take();
    }

    // ---------- разбор и логика ----------

    static int parse() {
        int fail = 0;
        Planet.Env keepEnv = Planet.env;
        Pilot keepPilot = Ships.pilot;
        boolean keepSpace = Space.active;
        Planet.PMap[] keepMaps = Planet.maps.clone();
        try {
            Planet.sync = true;
            // Hi версии 3
            boolean hi = Tall.VERSION == 3;
            System.out.println("VERIFY: планеты — MC189|Hi версии " + Tall.VERSION + (hi ? " — верно" : " — НЕВЕРНО (ждали 3)"));
            if (!hi) fail++;

            // ENV: поля, мир 100 + ранг держит, другой мир снимает; обрезанный — не принимается
            Planet.reset();
            byte[] env = envMsg(0, "Гея", 0, 5120, 384, 40, 0x3A6FD8, 0xA8C8F0, 0xC0D8F0);
            Planet.onPayload(env);
            Planet.Env e = Planet.env;
            boolean okEnv = e != null && e.rank == 0 && "Гея".equals(e.name) && e.type == 0 && e.w == 5120 && e.y0 == 384 && e.a == 40
                    && e.yOut == 1024 && e.zenith == 0x3A6FD8 && e.horizon == 0xA8C8F0 && e.fog == 0xC0D8F0;
            Planet.onWorld(100);
            boolean keep = Planet.env == e;
            Planet.onWorld(1);
            boolean gone = Planet.env == null;
            Planet.onPayload(java.util.Arrays.copyOf(env, env.length - 3));
            boolean bad = Planet.env == null;
            Planet.onPayload(new B().raw(env).u8(7).take()); // лишний байт
            bad &= Planet.env == null;
            Planet.onPayload(envMsg(4, "Кратер", 3, 2560, 384, 60, 0x301818, 0x8A3A20, 0x5A2A20));
            boolean other = Planet.env != null && Planet.env.rank == 4 && Planet.noClouds() && Planet.cloudY() == 384 + 60 + 150;
            Planet.onPayload(env);
            boolean living = !Planet.noClouds() && Planet.cloudY() == 384 + 40 + 150;
            okEnv &= keep && gone && bad && other && living;
            System.out.println("VERIFY: планеты — ENV (Гея, W 5120, Y0 384, A 40, Y_OUT 1024, цвета): " + okEnv + ", мир 100 держит " + keep
                    + ", мир 1 снимает " + gone + ", обрезанный/с лишним байтом отвергнут " + bad + ", облака только у живой " + (other && living)
                    + (okEnv ? " — верно" : " — НЕВЕРНО"));
            if (!okEnv) fail++;

            // замыкание: ближайший образ и канонические координаты в HUD
            double w1 = Planet.wrapD(5000), w2 = Planet.wrapD(-2561), w3 = Planet.wrapD(12.5);
            String line = Planet.hudLine(Planet.env, 5121.5, 800.2, -3.5);
            boolean okWrap = w1 == -120 && w2 == 2559 && w3 == 12.5 && Planet.canon(-1, 5120) == 5119 && Planet.canon(10241, 5120) == 1
                    && line.equals("Гея  ·  X 1  Z 5116  ·  высота 416");
            Nav.camX = 10.0;
            Nav.camZ = 5100.0;
            Nav.Mark mk = Verify.mark("p", "Точка", 5130.0, 400, 30.0, 0, 0xFFFFFF, 4, "");
            boolean okMark = Math.abs(Nav.relX(mk) - 0) < 1e-9 && Math.abs(Nav.relZ(mk) - 50) < 1e-9;
            okWrap &= okMark;
            System.out.println("VERIFY: планеты — замыкание: разности " + w1 + ", " + w2 + ", " + w3 + "; HUD «" + line + "»; метка в ближайшем образе "
                    + okMark + (okWrap ? " — верно" : " — НЕВЕРНО"));
            if (!okWrap) fail++;

            // MAP: разбор, большая заменяет малую, малая большую — нет, испорченная — не принимается
            java.util.Arrays.fill(Planet.maps, null);
            byte[] m64 = synthMap(64, 5), m256 = synthMap(256, 5);
            Planet.onPayload(mapMsg(2, 64, m64));
            boolean okMap = Planet.maps[2] != null && Planet.maps[2].n == 64 && java.util.Arrays.equals(Planet.maps[2].rgbh, m64);
            byte[] big = mapMsg(2, 256, m256);
            Planet.onPayload(big);
            okMap &= Planet.maps[2].n == 256 && java.util.Arrays.equals(Planet.maps[2].rgbh, m256);
            Planet.onPayload(mapMsg(2, 64, m64));
            okMap &= Planet.maps[2].n == 256;
            byte[] broken = big.clone();
            for (int i = 40; i < 80; i++) broken[i] ^= 0x5A;
            Planet.onPayload(broken);
            Planet.onPayload(java.util.Arrays.copyOf(big, big.length / 2));
            Planet.onPayload(mapMsg(9, 64, m64)); // нет такой планеты
            Planet.onPayload(new B().u8(5).u8(1).u16(100).raw(new byte[] {1, 2, 3}).take()); // n не степень двойки
            okMap &= Planet.maps[2].n == 256 && java.util.Arrays.equals(Planet.maps[2].rgbh, m256) && Planet.maps[1] == null;
            System.out.println("VERIFY: планеты — MAP: 64² и 256² разобраны (" + big.length + " байт сжато), большая не заменяется малой, "
                    + "испорченные отвергнуты: " + okMap + (okMap ? " — верно" : " — НЕВЕРНО"));
            if (!okMap) fail++;

            // переход по часам, тик игрока 20 Гц (как игра): START → фаза A → READY на пике белого (один раз) → COMMIT →
            // ARRIVED → столбцы дошли и ≥ 0.3 с после READY → фаза C с ходом по носу → конец: эффекты 0, управление 1
            List<byte[]> sent = new ArrayList<byte[]>();
            List<String> snd = new ArrayList<String>();
            Planet.sink = sent;
            Planet.soundSink = snd;
            Tall.queue.clear();
            Pilot p = new Pilot(7, Ships.kind("corabll"), 100, 200, 300, Quat.id());
            p.auto = true;
            p.vx = 1;
            Ships.pilot = p;
            long t0 = 1_000_000_000_000L;
            Planet.clock = t0;
            Planet.onPayload(new B().u8(1).u8(0).u8(0).f32(2.6f).f64(1).f64(2).f64(3).take());
            boolean s1 = Planet.holding() && !p.auto && Planet.transit.secs == 2.6f && Planet.transit.lz == 3 && Planet.inputK() == 1;
            int readyAt = -1, releaseAt = -1, endAt = -1, readyCount = 0;
            boolean readyWhite = false, hold = true, commit = false, pureA = false, fadeC = false;
            double maxJump = 0;
            String maxField = "";
            double[] vel = null;
            Planet.Anim.F prev = null;
            for (int ms = 0; ms <= 7000; ms += 50) {
                Planet.clock = t0 + ms * 1_000_000L;
                if (ms == 2750) {
                    Planet.onPayload(new B().u8(2).f64(2560.5).f64(864).f64(2560.5).f32(0).f32(0).f32(0).f32(1).take());
                    commit = p.x == 2560.5 && p.y == 864 && p.z == 2560.5 && p.vx == 0 && Planet.white() == 1 && Planet.holding();
                }
                if (ms == 2800) {
                    Planet.onPayload(new byte[] {3});
                    Tall.queue.add(new Tall.Pending(Tall.Pending.UNL, new byte[8], 0, Tall.epoch)); // столбцы ещё идут
                }
                if (ms == 3200) Tall.queue.clear();
                int before = sent.size();
                Planet.tick();
                if (sent.size() > before) {
                    readyCount += sent.size() - before;
                    if (readyAt < 0) {
                        readyAt = ms;
                        readyWhite = Planet.white() == 1 && Planet.inputK() == 0 && sent.get(0).length == 1 && sent.get(0)[0] == 1;
                    }
                }
                if (releaseAt < 0 && Planet.transit != null && Planet.transit.releaseNs != 0) {
                    releaseAt = ms;
                    vel = new double[] {p.vx, p.vy, p.vz};
                }
                if (endAt < 0 && Planet.transit == null) endAt = ms;
                if (releaseAt < 0 && ms >= 2600 && !Planet.holding()) hold = false;
                Planet.Anim.F f = Planet.frame();
                if (ms == 1300) pureA = maxDiff(f, Planet.Anim.at(0, 1.3)) < 1e-6 && f.white == 0 && f.input == 0 && f.travel > 0 && f.glow > 0;
                if (releaseAt > 0 && ms == releaseAt + 350) fadeC = Math.abs(f.white - 0.5) < 1e-9;
                if (prev != null) { // поза сменяется на тике конца ожидания и следующем (новое место после COMMIT)
                    double j = jump(prev, f, releaseAt > 0 && ms - releaseAt <= 50);
                    if (j > maxJump) {
                        maxJump = j;
                        maxField = jumpField;
                    }
                }
                prev = f;
            }
            double v0 = 0.55 * p.topSpeed / 20;
            boolean okRun = s1 && pureA && readyAt == 2600 && readyCount == 1 && readyWhite && commit && hold && releaseAt == 3200
                    && vel != null && Math.abs(vel[2] - v0) < 1e-9 && vel[0] == 0 && fadeC && endAt == 5600 && Planet.inputK() == 1 && !Planet.active()
                    && maxJump < 0.35;
            List<String> want = new ArrayList<String>();
            for (Planet.Anim.Cue c : Planet.Anim.IN_CUES) {
                if (c.t > Planet.Anim.IN_A && !want.contains("fire.fire@0.55")) want.add("fire.fire@0.55"); // треск плазмы в ожидании
                want.add(c.name + "@" + c.pitch);
            }
            boolean okSnd = snd.equals(want);
            // выход на орбиту: World 1 приходит до COMMIT — переход держится; после ARRIVED — вид назад (L3)
            snd.clear();
            sent.clear();
            long t1 = t0 + 100_000_000_000L;
            int outRelease = -1, outEnd = -1;
            boolean outHold = true, chaseOk = false;
            for (int ms = 0; ms <= 6000; ms += 50) {
                Planet.clock = t1 + ms * 1_000_000L;
                if (ms == 0) Planet.onPayload(new B().u8(1).u8(1).u8(0).f32(2.4f).f64(0).f64(0).f64(0).take());
                if (ms == 2500) Planet.onWorld(1);
                if (ms == 2550) Planet.onPayload(new B().u8(2).f64(-15000).f64(-3000).f64(12000).f32(0).f32(0).f32(0).f32(1).take());
                if (ms == 2600) Planet.onPayload(new byte[] {3});
                Planet.tick();
                if (outRelease < 0 && Planet.transit != null && Planet.transit.releaseNs != 0) outRelease = ms;
                if (outEnd < 0 && Planet.transit == null) outEnd = ms;
                if (outRelease < 0 && ms >= 2400 && !Planet.holding()) outHold = false;
                if (outRelease > 0 && ms == outRelease + 600) chaseOk = Planet.frame().chase == 1 && Planet.inputK() == 0 && Planet.white() == 0;
            }
            int outSnd = snd.size(), outReady = sent.size();
            boolean okOut = outHold && sent.size() == 1 && outRelease >= 2700 && outRelease <= 2750 && chaseOk && outEnd == outRelease + 2600 && p.x == -15000
                    && snd.size() == Planet.Anim.OUT_CUES.length;
            // ABORT: эффекты гаснут за 0.6 с (корабль на картинке возвращается), строка причины
            Planet.clock = t1 + 50_000_000_000L;
            Planet.onPayload(new B().u8(1).u8(1).u8(0).f32(2.4f).f64(0).f64(0).f64(0).take());
            Planet.clock += 1_000_000_000L;
            Planet.tick();
            Planet.Anim.F fr0 = Planet.Anim.at(1, 1.0);
            Planet.onPayload(new B().u8(4).str("Переход отменён").take());
            boolean abort = !Planet.holding() && Planet.active() && "Переход отменён".equals(Nav.msg);
            Planet.clock += 300_000_000L;
            abort &= Math.abs(Planet.frame().streaks - fr0.streaks * 0.5) < 1e-6 && Math.abs(Planet.frame().turn - fr0.turn * 0.5) < 1e-6;
            Planet.clock += 350_000_000L;
            Planet.tick();
            abort &= !Planet.active() && Planet.inputK() == 1;
            // без ARRIVED: до COMMIT — отмена, после COMMIT — фаза C
            Planet.onPayload(new B().u8(1).u8(0).u8(0).f32(2.6f).f64(0).f64(0).f64(0).take());
            Planet.clock += (long) ((2.6 + Planet.WAIT_MAX + 0.1) * 1e9);
            Planet.tick();
            abort &= !Planet.holding() && Planet.transit != null && Planet.transit.abortNs != 0;
            Planet.clock += 700_000_000L;
            Planet.tick();
            abort &= Planet.transit == null;
            Planet.onPayload(new B().u8(1).u8(0).u8(0).f32(2.6f).f64(0).f64(0).f64(0).take());
            Planet.onPayload(new B().u8(2).f64(-15000).f64(-3000).f64(12000).f32(0).f32(0).f32(0).f32(1).take());
            Planet.clock += (long) ((2.6 + Planet.WAIT_MAX + 0.1) * 1e9);
            Planet.tick();
            abort &= !Planet.holding() && Planet.transit != null && Planet.transit.releaseNs != 0;
            Planet.transit = null;
            // обрезанные START/COMMIT и мусорные «секунды» не ломают состояние
            Planet.onPayload(new byte[] {1, 0, 0});
            Planet.onPayload(new byte[] {2, 0});
            abort &= !Planet.holding() && p.x == -15000;
            Planet.onPayload(new B().u8(1).u8(0).u8(0).f32(Float.NaN).f64(0).f64(0).f64(0).take());
            abort &= Planet.transit != null && Planet.transit.secs == (float) Planet.Anim.IN_A;
            Planet.onPayload(new B().u8(1).u8(7).u8(0).f32(2.6f).f64(0).f64(0).f64(0).take()); // направления 7 нет
            abort &= Planet.transit.dir == 0;
            Planet.transit = null;
            boolean okTr = okRun && okSnd && okOut && abort;
            System.out.println("VERIFY: планеты — переход по часам (тик 20 Гц): START держит корабль " + s1 + ", в 1.3 с кадр = Anim.at " + pureA
                    + ", READY в " + readyAt + " мс один раз при белом 1 и управлении 0 " + (readyCount == 1 && readyWhite) + ", COMMIT ставит корабль " + commit
                    + ", ждём ARRIVED и столбцы → фаза C в " + releaseAt + " мс (ход по носу " + (vel == null ? "—" : String.format(Locale.ROOT, "%.3f", vel[2])) + "), белый 0.5 через 0.35 с " + fadeC
                    + ", конец в " + endAt + " мс, наибольший скачок за тик " + String.format(Locale.ROOT, "%.3f", maxJump) + " (" + maxField + "); звуки по раскадровке " + okSnd
                    + "; взлёт: World 1 до COMMIT держит " + outHold + ", READY " + outReady + ", фаза L3 в " + outRelease + " мс, вид назад " + chaseOk + ", конец в " + outEnd + " мс, звуков " + outSnd + " " + okOut
                    + "; ABORT (гаснет за 0.6 с), нет ARRIVED, обрезанные " + abort + (okTr ? " — верно" : " — НЕВЕРНО"));
            if (!okTr) {
                fail++;
                System.out.println("VERIFY: планеты — звуки входа: " + snd + " / ждали " + want);
            }

            // автопилот: стоп на s = 450 по направлению корабля, подсказка
            Planet.env = null;
            Space.active = true;
            Nav.Mark pm = Verify.mark("planet0", "Гея", 1000, 2000, 3000, 2500, 0x40C040, 1, "");
            Pilot q = new Pilot(8, Ships.kind("corabll"), 1000 + 6000, 2000 + 6000, 3000 - 6000, Quat.id());
            double sd = Nav.stopDist(pm, q);
            double l = Math.sqrt(3) * 6000, k = sd / l;
            double sAt = Planet.shellS(1000, 2000, 3000, 2500, 1000 + 6000 * k, 2000 + 6000 * k, 3000 - 6000 * k);
            Pilot ax = new Pilot(9, Ships.kind("corabll"), 1000 + 9000, 2000, 3000, Quat.id());
            double sdAx = Nav.stopDist(pm, ax);
            Space.active = false;
            double sdEarth = Nav.stopDist(pm, q);
            Space.active = true;
            // у самой точки остановки — прибыли с подсказкой
            q.x = 1000 + 6000 * k * 0.999;
            q.y = 2000 + 6000 * k * 0.999;
            q.z = 3000 - 6000 * k * 0.999;
            q.auto = true;
            Nav.navId = "planet0";
            Nav.marks = java.util.Collections.singletonList(pm);
            String am = Nav.autoTick(q, new Pilot.Input());
            boolean okAuto = Math.abs(sAt - 450) < 1e-6 && Math.abs(sdAx - 2950) < 1e-6 && sdEarth == 2800 && sd > 2950
                    && am != null && am.contains(Planet.HINT) && !q.auto;
            System.out.println("VERIFY: планеты — автопилот: стоп по диагонали на " + String.format(Locale.ROOT, "%.1f", sd) + " от центра (s = "
                    + String.format(Locale.ROOT, "%.3f", sAt) + "), по оси " + sdAx + ", вне космоса " + sdEarth + "; «" + am + "»"
                    + (okAuto ? " — верно" : " — НЕВЕРНО"));
            if (!okAuto) fail++;

            // туман края: свой только поверх обычного LINEAR; вода и лава (EXP, FOG_END игра не трогает) и слепота — нет
            float rr = 256f;
            boolean fogOwn = Edge.owns(GL11.GL_LINEAR, rr * 0.75f, rr) && Edge.owns(GL11.GL_LINEAR, rr, rr);
            boolean fogMedium = !Edge.owns(0x0800 /* GL_EXP: вода, лава, облака */, 1f, rr) && !Edge.owns(0x0800, rr, rr)
                    && !Edge.owns(0x0801 /* GL_EXP2 */, rr, rr) && !Edge.owns(GL11.GL_LINEAR, 5f, rr) && !Edge.owns(GL11.GL_LINEAR, Float.NaN, rr);
            boolean okFog = fogOwn && fogMedium;
            System.out.println("VERIFY: планеты — туман края: обычный " + fogOwn + ", вода/лава (EXP) и слепота не трогаются (ни цвет, ни дальность) " + fogMedium
                    + (okFog ? " — верно" : " — НЕВЕРНО"));
            if (!okFog) fail++;

            // выход с нашего сервера (другое соединение: одиночная игра, чужой сервер) — окружение, переход, космос сброшены
            Object ours = new Object(), foreign = new Object();
            Planet.onPayload(env);
            Space.active = false;
            Tall.session = new java.lang.ref.WeakReference<Object>(ours);
            Tall.onConn(ours);
            Tall.onConn(null);
            boolean stays = Planet.env != null && Tall.session != null;
            Planet.onPayload(new B().u8(1).u8(0).u8(0).f32(2.6f).f64(0).f64(0).f64(0).take()); // START
            boolean started = Planet.transit != null;
            Space.active = true;
            Tall.onConn(foreign);
            boolean cleared = Planet.env == null && Planet.transit == null && !Space.active && Tall.session == null && Planet.white() == 0;
            Planet.onPayload(env);
            Tall.onConn(new Object()); // сессии нет — больше ничего не трогает
            boolean once = Planet.env != null;
            boolean okSess = stays && started && cleared && once;
            System.out.println("VERIFY: планеты — выход с сервера: своё соединение держит " + stays + ", чужое сбрасывает ENV/переход/космос " + (started && cleared)
                    + ", один раз " + once + (okSess ? " — верно" : " — НЕВЕРНО"));
            if (!okSess) fail++;
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: планеты — разбор: ошибка " + t);
            t.printStackTrace(System.out);
        } finally {
            Planet.sink = null;
            Planet.clock = 0;
            Planet.sync = false;
            Planet.env = keepEnv;
            Planet.transit = null;
            Planet.soundSink = null;
            Tall.session = null;
            Tall.queue.clear();
            System.arraycopy(keepMaps, 0, Planet.maps, 0, keepMaps.length);
            Ships.pilot = keepPilot;
            Space.active = keepSpace;
            Nav.reset();
            Nav.msg = null;
        }
        return fail;
    }

    /** Наибольшая разница полей двух кадров (конец тумана — по логарифму). */
    static double maxDiff(Planet.Anim.F a, Planet.Anim.F b) {
        double[] x = a.vals(), y = b.vals();
        double m = 0;
        for (int i = 0; i < x.length; i++) m = Math.max(m, i == Planet.Anim.FOG ? Math.abs(Math.log(x[i] / y[i])) : Math.abs(x[i] - y[i]));
        return m;
    }

    /** Скачок между соседними тиками: поля 0…1 и поле зрения (без тумана и тряски — их проверяет anim() мелким шагом); поза — кроме смены места. */
    static double jump(Planet.Anim.F a, Planet.Anim.F b, boolean placeChanged) {
        double[] x = a.vals(), y = b.vals();
        double m = 0;
        for (int i = 0; i < x.length; i++) {
            if (i == Planet.Anim.FOG || i == 1) continue;
            if (placeChanged && (i == Planet.Anim.TURN || i == Planet.Anim.TRAVEL || i == Planet.Anim.CHASE)) continue;
            double d = Math.abs(x[i] - y[i]);
            if (d > m) {
                m = d;
                jumpField = Planet.Anim.NAMES[i];
            }
        }
        return m;
    }

    static String jumpField = "";

    // ---------- раскадровка (F.3, F.4): чистая функция времени, поза, звук ----------

    static int anim() {
        int fail = 0;
        Space.Body[] keepBodies = Space.bodies;
        try {
            for (int dir = 0; dir < 2; dir++) {
                double ta = Planet.Anim.ta(dir), end = Planet.Anim.end(dir), dt = 1e-3;
                String[] nm = Planet.Anim.NAMES;
                double[] slope = new double[nm.length];
                boolean bounds = true, joint = true;
                Planet.Anim.F prev = Planet.Anim.at(dir, 0);
                double prevT = 0;
                double startJump = maxDiff(prev, Planet.Anim.IDLE);
                int steps = (int) Math.round((end + 0.3) / dt);
                for (int i = 1; i <= steps; i++) {
                    double t = i * dt;
                    Planet.Anim.F f = Planet.Anim.at(dir, t);
                    double[] a = prev.vals(), b = f.vals();
                    boolean atTa = prevT <= ta && t > ta;
                    for (int j = 0; j < b.length; j++) {
                        double d = j == Planet.Anim.FOG ? Math.abs(Math.log(b[j] / a[j])) : Math.abs(b[j] - a[j]);
                        if (atTa && (j == Planet.Anim.TURN || j == Planet.Anim.TRAVEL || j == Planet.Anim.CHASE)) {
                            if (f.white < 0.999 || prev.white < 0.999) joint = false; // поза меняется только под белым экраном
                            continue;
                        }
                        slope[j] = Math.max(slope[j], d / dt);
                        boolean unit = j != 0 && j != 1 && j != Planet.Anim.FOG;
                        if (unit && (b[j] < 0 || b[j] > 1) || !(b[j] == b[j])) bounds = false;
                    }
                    if (f.fov < 1 || f.fov > 1.3 || f.shake < 0 || f.shake > 1.3 || f.fogEnd < 0.5 || f.fogEnd > Planet.Anim.FOG_FAR) bounds = false;
                    prev = f;
                    prevT = t;
                }
                // пределы скорости: поля 0…1 — 8/с, поле зрения — 1/с, тряска — 8°/с, туман — 40/с по логарифму
                boolean smooth = true;
                StringBuilder sl = new StringBuilder();
                for (int j = 0; j < nm.length; j++) {
                    double lim = j == 0 ? 1 : j == Planet.Anim.FOG ? 40 : 8;
                    if (slope[j] > lim) smooth = false;
                    if (slope[j] > 0) sl.append(sl.length() > 0 ? ", " : "").append(nm[j]).append(' ').append(String.format(Locale.ROOT, "%.2f", slope[j]));
                }
                Planet.Anim.F r = Planet.Anim.at(dir, ta), e1 = Planet.Anim.at(dir, end - 1e-6);
                boolean ready = r.white == 1 && r.input == 0;
                boolean fin = Planet.Anim.at(dir, end) == Planet.Anim.IDLE && Planet.Anim.at(dir, end + 5) == Planet.Anim.IDLE && maxDiff(e1, Planet.Anim.IDLE) < 1e-3
                        && Planet.Anim.IDLE.input == 1 && Planet.Anim.IDLE.white == 0 && Planet.Anim.IDLE.fov == 1;
                boolean nan = Planet.Anim.at(dir, Double.NaN).input == 1 && Planet.Anim.at(dir, -3).white == 0;
                boolean ok = bounds && joint && smooth && ready && fin && nan && startJump < 1e-12;
                System.out.println("VERIFY: планеты — раскадровка " + (dir == 0 ? "входа" : "взлёта") + String.format(Locale.ROOT, " (%.1f с + ожидание)", end)
                        + ": в пределах " + bounds + ", начало = покой " + (startJump < 1e-12) + ", READY (ta = " + ta + "): белый 1, управление 0 " + ready
                        + ", конец: эффекты 0, управление 1 " + fin + ", поза меняется только под белым " + joint + ", мусор во времени " + nan
                        + "; наибольшая скорость полей (шаг 1 мс, без разрывов) " + smooth + ": " + sl + (ok ? " — верно" : " — НЕВЕРНО"));
                if (!ok) fail++;
            }

            // поза: нос по направлению; пике до s = 40; взлёт — 70° вверх; вид назад — впереди корабля, без рывков, в конце — обычная камера
            double lookErr = 0;
            double[][] dirs = {{1, 0, 0}, {0.3, -0.8, 0.52}, {-0.2, 0.1, -1}, {0, 1, 0.001}, {0, -1, 0}};
            for (double[] d : dirs) {
                double[] q = Planet.look(d, new double[] {0, 1, 0}), n = Quat.rotate(q, 0, 0, 1), dn = Space.norm(d);
                lookErr = Math.max(lookErr, Math.abs(n[0] - dn[0]) + Math.abs(n[1] - dn[1]) + Math.abs(n[2] - dn[2]));
            }
            Space.bodies = new Space.Body[] {body(0, -40000, 15000, 20000, 1200, 0xFFE07A, 0xFFB43A), body(1, 20000, 0, 0, 2500, 0x3F9C4A, 0x2E5AA0)};
            Planet.Transit tin = new Planet.Transit();
            tin.dir = 0;
            tin.lx = 20000;
            double[] q0 = Planet.look(new double[] {0.9, 0, 0.42}, new double[] {0, 1, 0});
            Planet.preparePose(tin, 17200, 600, -200, q0);
            double sEnd = Planet.shellS(20000, 0, 0, 2500, 17200 + tin.way[0] * tin.dist, 600 + tin.way[1] * tin.dist, -200 + tin.way[2] * tin.dist);
            double[] nIn = Quat.rotate(tin.lookQ, 0, 0, 1);
            boolean okIn = Math.abs(sEnd - Planet.DIVE_LEFT) < 0.01 && Math.abs(nIn[0] - tin.way[0]) + Math.abs(nIn[1] - tin.way[1]) + Math.abs(nIn[2] - tin.way[2]) < 1e-9;
            Planet.Transit tout = new Planet.Transit();
            tout.dir = 1;
            Planet.preparePose(tout, 2560, 1024, 2560, Planet.look(new double[] {0.5, 0.2, -0.8}, new double[] {0, 1, 0}));
            double climb = Math.toDegrees(Math.asin(tout.way[1]));
            double[] upOut = Quat.rotate(tout.lookQ, 0, 1, 0);
            boolean okOut = Math.abs(climb - Planet.CLIMB_DEG) < 1e-9 && tout.dist == Planet.CLIMB && upOut[1] > 0;
            double rad = 3;
            double[] pos = {0, 0, 0}, o = Quat.id(), cp = {0, 0.6, 1.2}, view = Quat.id();
            double[][] c1 = Planet.chaseCam(rad, pos, o, cp, view, 1), c0 = Planet.chaseCam(rad, pos, o, cp, view, 0);
            double[] lookDir = Quat.rotate(c1[1], 0, 0, 1);
            boolean front = c1[0][2] > rad * 2 && c1[0][1] > 0 && lookDir[2] < -0.9;
            boolean back = Math.abs(c0[0][0] - cp[0]) + Math.abs(c0[0][1] - cp[1]) + Math.abs(c0[0][2] - cp[2]) < 1e-9 && Math.abs(Quat.rotate(c0[1], 0, 0, 1)[2] - 1) < 1e-9;
            double maxStep = 0, maxTurn = 0;
            double[][] pc = c1;
            for (int i = 999; i >= 0; i--) {
                double[][] c = Planet.chaseCam(rad, pos, o, cp, view, i / 1000.0);
                maxStep = Math.max(maxStep, Math.sqrt(sq(c[0][0] - pc[0][0]) + sq(c[0][1] - pc[0][1]) + sq(c[0][2] - pc[0][2])));
                double[] a = Quat.rotate(c[1], 0, 0, 1), b = Quat.rotate(pc[1], 0, 0, 1);
                maxTurn = Math.max(maxTurn, Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, a[0] * b[0] + a[1] * b[1] + a[2] * b[2])))));
                pc = c;
            }
            boolean okChase = front && back && maxStep < rad * 0.02 && maxTurn < 0.5;
            double[] sh0 = Planet.shaken(view, 0, 1.234);
            boolean okShake = Math.abs(sh0[3] - 1) < 1e-12;
            double[] sh1 = Planet.shaken(view, 0.95, 0.37), n1 = Quat.rotate(sh1, 0, 0, 1);
            double shakeDeg = Math.toDegrees(Math.acos(Math.min(1, n1[2])));
            okShake &= shakeDeg > 0.05 && shakeDeg < 2;
            boolean okPose = lookErr < 1e-9 && okIn && okOut && okChase && okShake;
            System.out.println(String.format(Locale.ROOT, "VERIFY: планеты — поза перехода: нос по направлению (ошибка %.1e), пике до s = %.3f (путь %.1f), "
                    + "взлёт %.1f° вверх, вид назад: впереди корабля %b, в конце — обычная камера %b, шаг облёта %.3f блока и %.2f° на 0.001, тряска %.2f°%s",
                    lookErr, sEnd, tin.dist, climb, front, back, maxStep, maxTurn, shakeDeg, okPose ? " — верно" : " — НЕВЕРНО"));
            if (!okPose) fail++;

            // звук: тот же вызов, что у оружия (методы игры есть), имена — в sounds.json игры
            String sm;
            boolean okSound;
            try {
                Planet.soundInit();
                sm = "вызов SoundHandler.a(bpf.a(jy, высота)) найден";
                okSound = true;
            } catch (Throwable t) {
                sm = "вызова нет: " + t;
                okSound = false;
            }
            java.util.Set<String> names = new java.util.TreeSet<String>();
            for (Planet.Anim.Cue c : Planet.Anim.IN_CUES) names.add(c.name);
            for (Planet.Anim.Cue c : Planet.Anim.OUT_CUES) names.add(c.name);
            names.add("fire.fire");
            com.google.gson.JsonObject sj = vanillaSounds();
            if (sj == null) sm += "; sounds.json игры не найден — имена не проверены";
            else {
                List<String> miss = new ArrayList<String>();
                for (String n : names) if (!sj.has(n)) miss.add(n);
                sm += "; имён " + names.size() + ", нет в sounds.json: " + miss;
                okSound &= miss.isEmpty();
            }
            System.out.println("VERIFY: планеты — звук перехода: " + sm + (okSound ? " — верно" : " — НЕВЕРНО"));
            if (!okSound) fail++;
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: планеты — раскадровка: ошибка " + t);
            t.printStackTrace(System.out);
        } finally {
            Space.bodies = keepBodies;
        }
        return fail;
    }

    static double sq(double v) {
        return v * v;
    }

    /** sounds.json игры из индекса ассетов (Launch.assetsDir); null — не нашли. */
    static com.google.gson.JsonObject vanillaSounds() {
        try {
            File dir = net.minecraft.launchwrapper.Launch.assetsDir;
            File[] idx = dir == null ? null : new File(dir, "indexes").listFiles();
            if (idx == null) return null;
            for (File f : idx) {
                if (!f.getName().endsWith(".json")) continue;
                java.io.Reader r = new java.io.InputStreamReader(new java.io.FileInputStream(f), UTF8);
                com.google.gson.JsonObject o;
                try {
                    o = new com.google.gson.JsonParser().parse(r).getAsJsonObject().getAsJsonObject("objects");
                } finally {
                    r.close();
                }
                if (o == null || !o.has("minecraft/sounds.json")) continue;
                String h = o.getAsJsonObject("minecraft/sounds.json").get("hash").getAsString();
                java.io.Reader s = new java.io.InputStreamReader(new java.io.FileInputStream(new File(dir, "objects/" + h.substring(0, 2) + "/" + h)), UTF8);
                try {
                    return new com.google.gson.JsonParser().parse(s).getAsJsonObject();
                } finally {
                    s.close();
                }
            }
        } catch (Throwable t) {
            System.out.println("VERIFY: планеты — sounds.json: " + t);
        }
        return null;
    }

    // ---------- кадры ----------

    static final int W = 640, H = 360;
    static final double FOV = 70;

    static void camera(double yawDeg, double pitchUp) {
        GL11.glViewport(0, 0, W, H);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        double n = 0.05, tn = Math.tan(Math.toRadians(FOV / 2)) * n, asp = (double) W / H;
        GL11.glFrustum(-tn * asp, tn * asp, -tn, tn, n, 512);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        GL11.glRotatef((float) -pitchUp, 1, 0, 0);
        GL11.glRotatef((float) yawDeg, 0, 1, 0); // −90 — взгляд на −X (запад, туда садится солнце)
        GL11.glTranslatef(0.1f, -0.2f, 0.05f);    // сдвиг глаз (небо его убирает)
    }

    static int[] grab() {
        ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
        GL11.glReadPixels(0, 0, W, H, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        int[] px = new int[W * H];
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int o = ((H - 1 - y) * W + x) * 4;
                px[y * W + x] = (buf.get(o) & 255) << 16 | (buf.get(o + 1) & 255) << 8 | (buf.get(o + 2) & 255);
            }
        return px;
    }

    static File save(int[] px, int w, int h, String name) throws Exception {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
        img.setRGB(0, 0, w, h, px, 0, w);
        File out = new File(net.minecraft.launchwrapper.Launch.minecraftHome, name);
        javax.imageio.ImageIO.write(img, "png", out);
        return out;
    }

    static double lum(int rgb) {
        return 0.299 * (rgb >> 16 & 255) + 0.587 * (rgb >> 8 & 255) + 0.114 * (rgb & 255);
    }

    /** Средняя яркость и разброс в прямоугольнике. */
    static double[] stats(int[] px, int x0, int y0, int x1, int y1) {
        double s = 0, s2 = 0;
        int n = 0;
        for (int y = y0; y < y1; y++)
            for (int x = x0; x < x1; x++) {
                double l = lum(px[y * W + x]);
                s += l;
                s2 += l * l;
                n++;
            }
        double m = s / n;
        return new double[] {m, Math.sqrt(Math.max(0, s2 / n - m * m))};
    }

    static Boolean shots() {
        Planet.Env keepEnv = Planet.env;
        Space.Body[] keepBodies = Space.bodies;
        Planet.PMap[] keepMaps = Planet.maps.clone();
        int keepList = Space.list, keepGlow = Space.glowTex, keepCloud = Space.cloudTex;
        try {
            try {
                new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null).makeCurrent();
            } catch (Throwable t) {
                System.out.println("VERIFY: планеты — кадры пропущены (нет Pbuffer: " + t + ")");
                return null;
            }
            Planet.sync = true;
            Planet.resetGl();
            Space.list = -1;
            Space.glowTex = -1;
            Space.cloudTex = -1;
            java.util.Arrays.fill(Planet.maps, null);
            Planet.onPayload(mapMsg(0, 256, synthMap(256, 11)));
            Planet.Env gea = Planet.parseEnv(envMsg(0, "Гея", 0, 5120, 384, 40, 0x3A6FD8, 0xA8C8F0, 0xC0D8F0));
            Planet.env = gea;
            double camY = 384 + 40 + 400; // Y_IN
            StringBuilder files = new StringBuilder();

            // день: взгляд на запад, солнце на 20° над горизонтом, внизу — двойник поверхности
            float dayAng = (float) (Math.acos(Math.sin(Math.toRadians(20))) / (2 * Math.PI));
            camera(-90, 4);
            Planet.drawSky(gea, 1234.5, camY, 4000.25, dayAng, 256f);
            int[] day = grab();
            files.append(save(day, W, H, "planet-sky-day.png").getName());
            double[] top = stats(day, W / 2 - 20, 0, W / 2 + 20, 10), low = stats(day, 0, H - 60, W, H);
            int zen = day[5 * W + W / 2];
            boolean blueTop = (zen & 255) > (zen >> 16 & 255) + 20;
            int sunMax = 0;
            for (int y = 0; y < H / 2; y++)
                for (int x = W / 2 - 60; x < W / 2 + 60; x++) sunMax = Math.max(sunMax, (int) lum(day[y * W + x]));
            double dayMean = stats(day, 0, 0, W, H)[0];
            boolean okDay = blueTop && sunMax > 235 && low[1] > 3 && top[0] > 60;

            // ночь: взгляд вверх, звёзды сквозь тёмный купол
            camera(0, 35);
            Planet.drawSky(gea, 1234.5, camY, 4000.25, 0.5f, 256f);
            int[] night = grab();
            files.append(", ").append(save(night, W, H, "planet-sky-night.png").getName());
            double nightMean = stats(night, 0, 0, W, H)[0];
            int stars = 0;
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++) if (lum(night[y * W + x]) > 70) stars++;
            boolean okNight = nightMean < dayMean * 0.35 && stars >= 25;

            // лист: шесть видов планет днём (цвета ENV, как у сервера), 3×2
            int[][] cols = {{0x3A6FD8, 0xA8C8F0, 0xC0D8F0}, {0x6A8FC8, 0xE8D8B0, 0xE0D0A8}, {0x5A80C0, 0xDDE8F5, 0xE8F0F8},
                    {0x301818, 0x8A3A20, 0x5A2A20}, {0x4A6A20, 0xB0C060, 0x9AB050}, {0x202838, 0x606878, 0x505868}};
            int[] sheet = new int[W * H];
            for (int t = 0; t < 6; t++) {
                Planet.Env ev = Planet.parseEnv(envMsg(0, "вид " + t, t, 5120, 384, 40, cols[t][0], cols[t][1], cols[t][2]));
                camera(-90, 4);
                Planet.drawSky(ev, 1234.5, camY, 4000.25, dayAng, 256f);
                int[] f = grab();
                int ox = (t % 3) * (W / 3), oy = (t / 3) * (H / 2);
                for (int y = 0; y < H / 2; y++)
                    for (int x = 0; x < W / 3; x++) sheet[(oy + y) * W + ox + x] = f[(y * 2) * W + x * 3];
            }
            files.append(", ").append(save(sheet, W, H, "planet-sky-types.png").getName());
            Planet.env = null;

            // модель Геи вблизи (s = 450) и издалека: космос, солнце, тело с картой 256²
            Space.Body sun = body(0, -40000, 15000, 20000, 1200, 0xFFE07A, 0xFFB43A); // свет — со стороны камеры
            Space.Body pb = body(1, 20000, 0, 0, 2500, 0x3F9C4A, 0x2E5AA0);
            Space.bodies = new Space.Body[] {sun, pb};
            camera(-90 + 180, 0); // взгляд на +X
            double near = 20000 - 2500 - 450;
            Planet.lastMeshN = 0;
            Space.drawSky(near, 0, 0);
            int[] close = grab();
            int closeN = Planet.lastMeshN;
            files.append(", ").append(save(close, W, H, "planet-model-450.png").getName());
            double[] mid = stats(close, 0, 0, W, H); // тело на весь экран: суша и вода карты, без дыр в космос
            int dark = 0;
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++) if (lum(close[y * W + x]) < 8) dark++;
            boolean okClose = closeN == 64 && mid[1] > 6 && mid[0] > 25 && dark == 0;

            camera(90, 0);
            double far = 20000 - 2500 - 12000;
            Planet.lastMeshN = 0;
            Space.drawSky(far, 0, 0);
            int[] fr = grab();
            int farN = Planet.lastMeshN;
            files.append(", ").append(save(fr, W, H, "planet-model-far.png").getName());
            double focal = (H / 2.0) / Math.tan(Math.toRadians(FOV / 2));
            double rp = focal * 2500 / 14500.0; // радиус диска на экране (по оси)
            double halo = 0, bg = 0;
            int hn = 0, bn = 0;
            for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
                for (double f = 1.08; f <= 1.25; f += 0.04) {
                    int x = (int) Math.round(W / 2.0 + d[0] * rp * f), y = (int) Math.round(H / 2.0 + d[1] * rp * f);
                    halo += lum(fr[y * W + x]);
                    hn++;
                }
                int x = (int) Math.round(W / 2.0 + d[0] * rp * 2.6), y = (int) Math.round(H / 2.0 + d[1] * rp * 2.6);
                bg += lum(fr[y * W + x]);
                bn++;
            }
            halo /= hn;
            bg /= bn;
            double disc = stats(fr, W / 2 - (int) (rp * 0.5), H / 2 - (int) (rp * 0.5), W / 2 + (int) (rp * 0.5), H / 2 + (int) (rp * 0.5))[1];
            boolean okFar = farN == 24 && halo > bg + 12 && disc > 4;
            boolean ok = okDay && okNight && okClose && okFar;
            System.out.println("VERIFY: планеты — кадры → " + net.minecraft.launchwrapper.Launch.minecraftHome + File.separator + "{" + files + "}");
            System.out.println(String.format(Locale.ROOT, "VERIFY: планеты — небо днём: зенит синий %b, солнце %d, низ (двойник поверхности) разброс %.1f; "
                    + "ночью яркость %.1f против %.1f днём, звёзд %d; модель вблизи: сетка %d, разброс %.1f, дыр %d; издалека: сетка %d, ореол %.1f над фоном %.1f%s",
                    blueTop, sunMax, low[1], nightMean, dayMean, stars, closeN, mid[1], dark, farN, halo, bg, ok ? " — верно" : " — НЕВЕРНО"));
            return ok;
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("VERIFY: планеты — кадры не сделать: " + c);
            c.printStackTrace(System.out);
            return false;
        } finally {
            Planet.sync = false;
            Planet.env = keepEnv;
            Space.bodies = keepBodies;
            System.arraycopy(keepMaps, 0, Planet.maps, 0, keepMaps.length);
            Planet.resetGl();
            Space.list = keepList;
            Space.glowTex = keepGlow;
            Space.cloudTex = keepCloud;
        }
    }

    // ---------- кадры перехода (F.4) ----------

    /** Корабль кадров перехода. */
    static Ships.Kind shipKind;

    /**
     * Кадр перехода: сцена (космос — Space.drawSky, мир планеты — Planet.drawSky), свой корабль (Ships.setup + display
     * list), поза и камера как в Ships.orient (поворот, пике, вид назад, тряска, glScalef поля зрения), наложения 2D
     * (Planet.drawFx). fx = false — тот же кадр без перехода совсем.
     */
    static int[] animFrame(int dir, double t, boolean planetScene, Pilot ship, boolean committed, Planet.Env e, float ang, double time, boolean fx) {
        Planet.Anim.F f = fx ? Planet.Anim.at(dir, t) : Planet.Anim.IDLE;
        Planet.fxOverride = f;
        Planet.fxDir = dir;
        Planet.fxRank = 0;
        Planet.fxTime = time;
        Planet.fxPhase = time * 0.9;
        Planet.Transit tr = new Planet.Transit();
        tr.dir = dir;
        tr.lx = 20000;
        tr.committed = committed;
        Planet.transit = tr;
        Planet.env = planetScene ? e : null;
        Space.active = !planetScene;
        Ships.Kind k = shipKind;
        double[] pos = {ship.x, ship.y, ship.z};
        double[][] rot = {ship.q};
        Planet.pose(ship, pos, rot);
        double[] o = rot[0], s = Quat.rotate(o, k.seat[0], k.seat[1], k.seat[2]);
        double[] cp = {pos[0] + s[0], pos[1] + s[1], pos[2] + s[2]}, view = o;
        if (f.chase > 0) {
            double[][] cv = Planet.chaseCam(k.radius, pos, o, cp, view, f.chase);
            cp = cv[0];
            view = cv[1];
        }
        if (f.shake > 0) view = Planet.shaken(view, f.shake, time);
        GL11.glViewport(0, 0, W, H);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        double n = 0.05, tn = Math.tan(Math.toRadians(FOV / 2)) * n, asp = (double) W / H;
        GL11.glFrustum(-tn * asp, tn * asp, -tn, tn, n, 512);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        if (f.fov != 1) GL11.glScalef((float) (1 / f.fov), (float) (1 / f.fov), 1f);
        Quat.matrix(Quat.conj(Quat.rot(view, 1, 180)), Ships.MAT);
        GL11.glMultMatrix(Ships.MAT);
        if (planetScene) Planet.drawSky(e, cp[0], cp[1], cp[2], ang, 256f);
        else Space.drawSky(cp[0], cp[1], cp[2]);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        Ships.setup();
        Ships.LIGHT.clear();
        Ships.LIGHT.put(-0.6f).put(0.5f).put(0.4f).put(0f).flip();
        GL11.glLight(GL11.GL_LIGHT0, GL11.GL_POSITION, Ships.LIGHT);
        if (k.list < 0 && !Ships.buildGl(k)) throw new IllegalStateException("корабль: не собрался display list");
        GL11.glPushMatrix();
        GL11.glTranslated(pos[0] - cp[0], pos[1] - cp[1], pos[2] - cp[2]);
        Quat.matrix(o, Ships.MAT);
        GL11.glMultMatrix(Ships.MAT);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, k.tex);
        GL11.glCallList(k.list);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
        if (fx) {
            Ships.begin2d(W, H);
            try {
                Planet.drawFx(null, W, H, 1, f, dir, time, Planet.fxPhase, "Гея", 400);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            } finally {
                Ships.end2d();
            }
        }
        return grab();
    }

    /** Средняя «краснота» (R − B) в прямоугольнике. */
    static double red(int[] px, int x0, int y0, int x1, int y1) {
        double s = 0;
        int c = 0;
        for (int y = y0; y < y1; y++)
            for (int x = x0; x < x1; x++) {
                int p = px[y * W + x];
                s += (p >> 16 & 255) - (p & 255);
                c++;
            }
        return s / c;
    }

    /** Средняя разница двух кадров по каналам, доля от 255. */
    static double diff(int[] a, int[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++)
            for (int sh = 0; sh <= 16; sh += 8) s += Math.abs((a[i] >> sh & 255) - (b[i] >> sh & 255));
        return s / (a.length * 3.0 * 255);
    }

    /**
     * Отсечение чанков игры (ClippingHelperImpl, читает матрицы из GL) при поле зрения перехода: сжатие X/Y вида
     * k = 1/1.25 = 0.8 показывает больше кусков, и все видимые при k = 1 остаются видимыми. null — класса нет.
     */
    static Boolean fovCull(StringBuilder msg) {
        java.lang.reflect.Method inst, in;
        try {
            ClassLoader cl = net.minecraft.launchwrapper.Launch.classLoader;
            inst = Class.forName("bib", true, cl).getMethod("a");
            in = Class.forName("bid", true, cl).getMethod("b", double.class, double.class, double.class, double.class, double.class, double.class);
        } catch (Throwable t) {
            msg.append("отсечение игры не найдено (").append(t).append(") — пропущено");
            return null;
        }
        try {
            boolean[][] vis = new boolean[2][];
            int[] cnt = new int[2];
            double[] ks = {1, 0.8};
            for (int v = 0; v < 2; v++) {
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glLoadIdentity();
                double n = 0.05, tn = Math.tan(Math.toRadians(FOV / 2)) * n, asp = 16 / 9.0;
                GL11.glFrustum(-tn * asp, tn * asp, -tn, tn, n, 256);
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glLoadIdentity();
                GL11.glScalef((float) ks[v], (float) ks[v], 1f);
                GL11.glRotatef(12, 1, 0, 0);
                GL11.glRotatef(30, 0, 1, 0);
                Object ch = inst.invoke(null);
                vis[v] = new boolean[16 * 16 * 16];
                int i = 0;
                for (int cx = -8; cx < 8; cx++)
                    for (int cy = -8; cy < 8; cy++)
                        for (int cz = -8; cz < 8; cz++, i++) {
                            vis[v][i] = (Boolean) in.invoke(ch, cx * 16.0, cy * 16.0, cz * 16.0, cx * 16.0 + 16, cy * 16.0 + 16, cz * 16.0 + 16);
                            if (vis[v][i]) cnt[v]++;
                        }
            }
            boolean superset = true;
            for (int i = 0; i < vis[0].length; i++) if (vis[0][i] && !vis[1][i]) superset = false;
            msg.append("отсечение чанков игры по матрицам GL: видимых кусков при k = 1 — ").append(cnt[0]).append(", при k = 0.8 — ").append(cnt[1])
                    .append(", прежние видны все ").append(superset);
            return cnt[1] > cnt[0] * 1.15 && superset;
        } catch (Throwable t) {
            msg.append("отсечение: ошибка ").append(t);
            return false;
        }
    }

    static Boolean animShots() {
        Planet.Env keepEnv = Planet.env;
        Space.Body[] keepBodies = Space.bodies;
        Planet.PMap[] keepMaps = Planet.maps.clone();
        boolean keepSpace = Space.active;
        int keepList = Space.list, keepGlow = Space.glowTex, keepCloud = Space.cloudTex;
        try {
            try {
                new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null).makeCurrent();
            } catch (Throwable t) {
                System.out.println("VERIFY: планеты — кадры перехода пропущены (нет Pbuffer: " + t + ")");
                return null;
            }
            Planet.sync = true;
            Planet.resetGl();
            Space.list = -1;
            Space.glowTex = -1;
            Space.cloudTex = -1;
            StringBuilder fm = new StringBuilder();
            Boolean okFov = fovCull(fm);
            System.out.println("VERIFY: планеты — поле зрения перехода (glScalef в матрице вида): " + fm + (okFov == null ? "" : okFov ? " — верно" : " — НЕВЕРНО"));

            java.util.Arrays.fill(Planet.maps, null);
            Planet.onPayload(mapMsg(0, 256, synthMap(256, 11)));
            Planet.Env gea = Planet.parseEnv(envMsg(0, "Гея", 0, 5120, 384, 40, 0x3A6FD8, 0xA8C8F0, 0xC0D8F0));
            Space.bodies = new Space.Body[] {body(0, -40000, 15000, 20000, 1200, 0xFFE07A, 0xFFB43A), body(1, 20000, 0, 0, 2500, 0x3F9C4A, 0x2E5AA0)};
            shipKind = Ships.kind("corabll");
            shipKind.list = -1; // display list и текстура прошлых кадров — в другом контексте GL
            shipKind.tex = -1;
            shipKind.glFailed = false;
            double[] up = {0, 1, 0};
            double a20 = Math.toRadians(20), a25 = Math.toRadians(25);
            Pilot approach = new Pilot(21, shipKind, 17200, 600, -200, Planet.look(new double[] {0.9, 0, 0.42}, up));
            Pilot landed = new Pilot(22, shipKind, 2560.5, 384 + 40 + 400, 2560.5, Planet.look(new double[] {Math.cos(a20), -Math.sin(a20), 0}, up));
            Pilot rising = new Pilot(23, shipKind, 2560.5, 384 + 40 + 600, 2560.5, Planet.look(new double[] {Math.cos(a25), Math.sin(a25), 0}, up));
            Pilot orbit = new Pilot(24, shipKind, 20000 - 2500 - 500, 0, 0, Planet.look(new double[] {-1, 0, 0}, up));
            float ang = 0.08f;
            double tin = Planet.Anim.IN_A, tout = Planet.Anim.OUT_A;
            String[] names = {"planet-in-0.3", "planet-in-1.5", "planet-in-2.5", "planet-in-wait", "planet-in-c0.4", "planet-in-c1.6",
                    "planet-out-0.5", "planet-out-1.8", "planet-out-l3"};
            int[][] fr = new int[9][];
            fr[0] = animFrame(0, 0.3, false, approach, false, gea, ang, 0.3, true);
            fr[1] = animFrame(0, 1.5, false, approach, false, gea, ang, 1.5, true);
            fr[2] = animFrame(0, 2.5, false, approach, false, gea, ang, 2.5, true);
            fr[3] = animFrame(0, tin, false, approach, false, gea, ang, tin + 1.0, true);
            fr[4] = animFrame(0, tin + 0.4, true, landed, true, gea, ang, tin + 1.6, true);
            fr[5] = animFrame(0, tin + 1.6, true, landed, true, gea, ang, tin + 2.8, true);
            fr[6] = animFrame(1, 0.5, true, rising, false, gea, ang, 0.5, true);
            fr[7] = animFrame(1, 1.8, true, rising, false, gea, ang, 1.8, true);
            fr[8] = animFrame(1, tout + 0.6, false, orbit, true, gea, ang, tout + 1.4, true);
            StringBuilder files = new StringBuilder();
            for (int i = 0; i < 9; i++) files.append(i > 0 ? ", " : "").append(save(fr[i], W, H, names[i] + ".png").getName());
            // последний кадр с переходом (за 0.02 с до конца) и тот же без перехода
            double endIn = Planet.Anim.end(0) - 0.02, endOut = Planet.Anim.end(1) - 0.02;
            int[] lastIn = animFrame(0, endIn, true, landed, true, gea, ang, endIn + 1, true), plainIn = animFrame(0, endIn, true, landed, true, gea, ang, endIn + 1, false);
            int[] lastOut = animFrame(1, endOut, false, orbit, true, gea, ang, endOut + 1, true), plainOut = animFrame(1, endOut, false, orbit, true, gea, ang, endOut + 1, false);
            double dIn = diff(lastIn, plainIn), dOut = diff(lastOut, plainOut);

            // сводный лист 3×3 с подписями
            int cw = W / 2, chh = H / 2, lab = 18;
            java.awt.image.BufferedImage sheet = new java.awt.image.BufferedImage(cw * 3, (chh + lab) * 3, java.awt.image.BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D g = sheet.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            String[] labels = {"вход 0.3 — захват", "вход 1.5 — пике", "вход 2.5 — вспышка", "ожидание — плазма", "C 0.4 — облака",
                    "C 1.6 — прорыв", "взлёт 0.5", "взлёт 1.8 — звёзды", "L3 — вид назад"};
            for (int i = 0; i < 9; i++) {
                int ox = (i % 3) * cw, oy = (i / 3) * (chh + lab);
                java.awt.image.BufferedImage im = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_RGB);
                im.setRGB(0, 0, W, H, fr[i], 0, W);
                g.drawImage(im, ox, oy + lab, cw, chh, null);
                g.setColor(new java.awt.Color(0x10, 0x14, 0x20));
                g.fillRect(ox, oy, cw, lab);
                g.setColor(new java.awt.Color(0xE8, 0xF0, 0xFF));
                g.drawString(labels[i], ox + 6, oy + 13);
            }
            g.dispose();
            File sheetF = new File(net.minecraft.launchwrapper.Launch.minecraftHome, "planet-anim.png");
            javax.imageio.ImageIO.write(sheet, "png", sheetF);
            files.append(", ").append(sheetF.getName());

            // пиксельные проверки
            double readyLum = stats(fr[3], 0, 0, W, H)[0] / 255;
            int bw = W / 12;
            double edgeRed = (red(fr[1], 0, 0, bw, H) + red(fr[1], W - bw, 0, W, H)) / 2, midRed = red(fr[1], W * 2 / 5, H * 2 / 5, W * 3 / 5, H * 3 / 5);
            double fogLow = stats(fr[4], 0, H / 2, W, H)[1], openLow = stats(fr[5], 0, H / 2, W, H)[1];
            double skyDay = stats(fr[6], 0, 0, W, H / 3)[0], skyHigh = stats(fr[7], 0, 0, W, H / 3)[0];
            double rimB = 0, rimR = 0;
            for (int y = H - H / 8; y < H; y++)
                for (int x = 0; x < W; x++) {
                    rimB += fr[7][y * W + x] & 255;
                    rimR += fr[7][y * W + x] >> 16 & 255;
                }
            double l3 = stats(fr[8], 0, 0, W, H)[1];
            boolean okReady = readyLum > 0.95, okRed = edgeRed > midRed + 25, okLast = dIn < 0.01 && dOut < 0.01;
            boolean okOpen = openLow > fogLow + 3, okSpace = skyHigh < skyDay * 0.6 && rimB > rimR * 1.15, okL3 = l3 > 8;
            boolean ok = okReady && okRed && okLast && okOpen && okSpace && okL3 && okFov != Boolean.FALSE;
            System.out.println("VERIFY: планеты — кадры перехода → " + net.minecraft.launchwrapper.Launch.minecraftHome + File.separator + "{" + files + "}");
            System.out.println(String.format(Locale.ROOT, "VERIFY: планеты — кадры перехода: READY яркость %.3f (> 0.95) %b; пике: края краснее середины %.1f против %.1f %b; "
                    + "облака → прорыв: разброс низа %.1f → %.1f %b; взлёт: небо %.1f → %.1f, синяя кромка %b %b; вид назад: разброс %.1f %b; "
                    + "последний кадр против кадра без перехода: вход %.4f, взлёт %.4f (< 1%%) %b%s",
                    readyLum, okReady, edgeRed, midRed, okRed, fogLow, openLow, okOpen, skyDay, skyHigh, rimB > rimR * 1.15, okSpace, l3, okL3,
                    dIn, dOut, okLast, ok ? " — верно" : " — НЕВЕРНО"));
            return ok;
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("VERIFY: планеты — кадры перехода не сделать: " + c);
            c.printStackTrace(System.out);
            return false;
        } finally {
            Planet.sync = false;
            Planet.fxOverride = null;
            Planet.transit = null;
            Planet.env = keepEnv;
            Space.active = keepSpace;
            Space.bodies = keepBodies;
            System.arraycopy(keepMaps, 0, Planet.maps, 0, keepMaps.length);
            Planet.resetGl();
            if (shipKind != null) {
                shipKind.list = -1; // контекст GL кадров больше не нужен — игра соберёт свой
                shipKind.tex = -1;
            }
            Space.list = keepList;
            Space.glowTex = keepGlow;
            Space.cloudTex = keepCloud;
        }
    }

    static Space.Body body(int kind, int x, int y, int z, int r, int a, int b) {
        Space.Body o = new Space.Body();
        o.kind = kind;
        o.x = x;
        o.y = y;
        o.z = z;
        o.r = r;
        o.rgbA = a;
        o.rgbB = b;
        return o;
    }

    private VerifyPlanet() {}
}
