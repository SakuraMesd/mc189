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
        Boolean shots = shots();
        if (shots == Boolean.FALSE) fail++;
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

            // переход: START → белый растёт → READY на пике → COMMIT ставит корабль → ARRIVED → белый гаснет; ABORT
            List<byte[]> sent = new ArrayList<byte[]>();
            Planet.sink = sent;
            Pilot p = new Pilot(7, Ships.kind("corabll"), 100, 200, 300, Quat.id());
            p.auto = true;
            p.vx = 1;
            Ships.pilot = p;
            long t0 = 1_000_000_000_000L;
            Planet.clock = t0;
            Planet.onPayload(new B().u8(1).u8(0).u8(0).f32(2.6f).f64(1).f64(2).f64(3).take());
            boolean s1 = Planet.holding() && !p.auto && Planet.transit.secs == 2.6f && Planet.transit.lz == 3;
            Planet.clock = t0 + 1_300_000_000L;
            double wMid = Planet.white();
            Planet.tick();
            boolean noReady = sent.isEmpty();
            Planet.clock = t0 + 2_700_000_000L;
            Planet.tick();
            boolean ready = sent.size() == 1 && sent.get(0).length == 1 && sent.get(0)[0] == 1 && Planet.white() == 1;
            Planet.tick();
            ready &= sent.size() == 1; // READY — один раз
            Planet.onPayload(new B().u8(2).f64(2560.5).f64(864).f64(2560.5).f32(0).f32(0).f32(0).f32(1).take());
            boolean commit = p.x == 2560.5 && p.y == 864 && p.z == 2560.5 && p.vx == 0 && Planet.white() == 1;
            Planet.onPayload(new byte[] {3});
            boolean arrived = !Planet.holding();
            Planet.clock = t0 + 2_700_000_000L + 400_000_000L;
            double wFade = Planet.white();
            Planet.clock = t0 + 2_700_000_000L + 900_000_000L;
            arrived &= Math.abs(wFade - 0.5) < 1e-6 && Planet.white() == 0;
            // выход на орбиту: World 1 приходит до COMMIT — переход держится до ARRIVED
            Planet.onPayload(new B().u8(1).u8(1).u8(0).f32(2.4f).f64(0).f64(0).f64(0).take());
            Planet.onWorld(1);
            boolean outHold = Planet.holding();
            Planet.onPayload(new B().u8(2).f64(-15000).f64(-3000).f64(12000).f32(0).f32(0).f32(0).f32(1).take());
            outHold &= Planet.holding() && p.x == -15000 && Planet.white() == 1;
            Planet.onPayload(new byte[] {3});
            outHold &= !Planet.holding() && Planet.white() == 1; // гаснет с ARRIVED
            arrived &= outHold;
            // ABORT до COMMIT: отпустить, строка причины
            Planet.onPayload(new B().u8(1).u8(1).u8(0).f32(2.4f).f64(0).f64(0).f64(0).take());
            Planet.onPayload(new B().u8(4).str("Переход отменён").take());
            boolean abort = !Planet.holding() && "Переход отменён".equals(Nav.msg);
            // без ARRIVED клиент отпускает сам
            Planet.onPayload(new B().u8(1).u8(0).u8(0).f32(2.6f).f64(0).f64(0).f64(0).take());
            Planet.clock += (long) ((2.6 + Planet.WAIT_MAX + 0.1) * 1e9);
            Planet.tick();
            abort &= !Planet.holding();
            // обрезанные START/COMMIT не ломают состояние
            Planet.onPayload(new byte[] {1, 0, 0});
            Planet.onPayload(new byte[] {2, 0});
            abort &= !Planet.holding() && p.x == -15000;
            boolean okTr = s1 && wMid > 0.2 && wMid < 0.3 && noReady && ready && commit && arrived && abort;
            System.out.println("VERIFY: планеты — переход: START держит корабль " + s1 + ", белый в 1.3 с " + String.format(Locale.ROOT, "%.2f", wMid)
                    + ", READY в 2.6 с один раз " + (noReady && ready) + ", COMMIT ставит корабль " + commit + ", ARRIVED → белый гаснет (и на выходе World 1 до COMMIT) " + arrived
                    + ", ABORT/таймаут/обрезанные " + abort + (okTr ? " — верно" : " — НЕВЕРНО"));
            if (!okTr) fail++;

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
            Planet.fadeNs = 0;
            System.arraycopy(keepMaps, 0, Planet.maps, 0, keepMaps.length);
            Ships.pilot = keepPilot;
            Space.active = keepSpace;
            Nav.reset();
            Nav.msg = null;
        }
        return fail;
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
