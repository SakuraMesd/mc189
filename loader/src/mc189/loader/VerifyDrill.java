package mc189.loader;

import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

/**
 * Проверка без окна (docs/TOWERS-DRILL-5G.md §10.7): разбор MC189|Ship 13 DRILL_INFO / 14 DRILL / 15 BEAM (старый разбор
 * Nav их не знает — старый клиент пропускает), «шлём ли DRILL» (ЛКМ × бур × меню × автопилот × варп), пакеты DRILL при
 * нажатии, каждые 5 тиков и отпускании, гашение сноса, ванильное копание в корабле выключено, строки HUD, кадр Pbuffer
 * с лучами буров (game/drill-beam-test.png).
 */
final class VerifyDrill {
    static int run() {
        int fail = 0;
        fail += parse();
        fail += input();
        Boolean shot = shot();
        if (shot == Boolean.FALSE) fail++;
        return fail;
    }

    static int parse() {
        int fail = 0;
        try {
            Drill.reset();
            byte[] info = new VerifyPlanet.B().u8(13).u8(1).f32(32f).f32(50f).take();
            boolean old = !Nav.onPayload(info); // прежний разбор (операции 6–12) эту не знает
            Ships.onPayload(info);
            boolean okI = Drill.has && Drill.range == 32 && Drill.cone == 50;
            Ships.onPayload(new VerifyPlanet.B().u8(14).u8(1).i32(3497).i32(37).i32(-106).f32(0.62f).str("Платиновая руда").take());
            boolean okS = Drill.state == 1 && Drill.tx == 3497 && Drill.ty == 37 && Drill.tz == -106 && Math.abs(Drill.progress - 0.62f) < 1e-6
                    && "Платиновая руда".equals(Drill.reason);
            String l1 = Drill.line();
            boolean okL = l1.contains("работает") && l1.contains("Платиновая руда 62 %");
            Ships.onPayload(new VerifyPlanet.B().u8(14).u8(4).i32(0).i32(0).i32(0).f32(0f).str("Тут строили — бур не берёт").take());
            boolean okR = Drill.line().contains("Тут строили") && Drill.color() == 0xFF6060;
            Ships.onPayload(new VerifyPlanet.B().u8(15).i32(7).u8(1).f64(10.5).f64(-3.5).f64(2000.5).take());
            Drill.Beam bm = Drill.beams.get(7);
            boolean okB = bm != null && bm.kind == 1 && bm.x == 10.5 && bm.y == -3.5 && bm.z == 2000.5;
            Ships.onPayload(new VerifyPlanet.B().u8(15).i32(7).u8(0).f64(0).f64(0).f64(0).take());
            boolean okOff = !Drill.beams.containsKey(7);
            boolean bad = false;
            try {
                Drill.onPayload(new VerifyPlanet.B().u8(14).u8(1).i32(1).take());
            } catch (RuntimeException e) {
                bad = true;
            }
            boolean ok = old && okI && okS && okL && okR && okB && okOff && bad;
            System.out.println("VERIFY: бур — разбор DRILL_INFO/DRILL/BEAM (старый разбор пропускает " + old + "), HUD «" + l1 + "»"
                    + (ok ? " — верно" : " — ОШИБКА: info " + okI + ", state " + okS + ", строка " + okL + ", отказ " + okR + ", луч " + okB + "/" + okOff + ", обрезанный " + bad));
            if (!ok) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: бур — разбор: ОШИБКА " + t);
            fail++;
        } finally {
            Drill.reset();
        }
        return fail;
    }

    static int input() {
        int fail = 0;
        Pilot keepPilot = Ships.pilot;
        List<byte[]> keepSink = Nav.sink;
        long keepCharge = Nav.chargeNs;
        try {
            // таблица «шлём ли луч»
            boolean t = Drill.wantBeam(true, true, false, false, false, false);
            boolean f = !Drill.wantBeam(false, true, false, false, false, false) && !Drill.wantBeam(true, false, false, false, false, false)
                    && !Drill.wantBeam(true, true, true, false, false, false) && !Drill.wantBeam(true, true, false, true, false, false)
                    && !Drill.wantBeam(true, true, false, false, true, false) && !Drill.wantBeam(true, true, false, false, false, true);
            // тики: нажатие → DRILL 1; 4 тика тишина; 5-й → повтор; отпускание → DRILL 0
            Ships.Kind k = new Ships.Kind();
            k.name = "test";
            k.half = new double[] {3.5, 1.3, 6.6};
            k.speed = 30;
            k.boost = 50;
            Pilot p = new Pilot(1, k, 0, 100, 0, Quat.id());
            List<byte[]> sink = new ArrayList<byte[]>();
            Nav.sink = sink;
            Nav.chargeNs = 0;
            Drill.reset();
            Drill.has = true;
            Drill.tick(p, true, false);
            int n1 = sink.size();
            boolean dirOk = n1 == 1 && sink.get(0)[0] == 6 && sink.get(0)[1] == 1 && java.nio.ByteBuffer.wrap(sink.get(0), 2, 12).getFloat(10) == 1f;
            for (int i = 0; i < 4; i++) Drill.tick(p, true, false);
            int n5 = sink.size();
            Drill.tick(p, true, false);
            int n6 = sink.size();
            boolean holdOn = p.hold;
            Drill.tick(p, false, false);
            boolean offOk = sink.size() == n6 + 1 && sink.get(sink.size() - 1)[1] == 0 && !p.hold;
            boolean seq = n1 == 1 && n5 == 1 && n6 == 2 && holdOn && offOk && dirOk;
            // автопилот / зарядка варпа / меню — луч не включается; без бура — подсказка, без пакета
            sink.clear();
            p.auto = true;
            Drill.tick(p, true, false);
            Drill.tick(p, false, false);
            p.auto = false;
            Nav.chargeNs = System.nanoTime();
            Drill.tick(p, true, false);
            Drill.tick(p, false, false);
            Nav.chargeNs = 0;
            Drill.tick(p, true, true);
            Drill.tick(p, false, false);
            boolean blocked = sink.isEmpty();
            Drill.has = false;
            Nav.msg = null;
            Drill.tick(p, true, false);
            boolean toast = sink.isEmpty() && Nav.msg != null && Nav.msg.contains("Бур не установлен");
            Drill.tick(p, false, false);
            // прицел вбок: направление в системе корабля (лево +X) — в пакете
            Drill.has = true;
            p.offYaw = 30;
            p.offPitch = 0;
            Drill.tick(p, true, false);
            byte[] pk = sink.get(sink.size() - 1);
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(pk);
            float dx = bb.getFloat(2), dz = bb.getFloat(10);
            boolean aim = Math.abs(dx - (float) -Math.sin(Math.toRadians(30))) < 1e-4 && Math.abs(dz - (float) Math.cos(Math.toRadians(30))) < 1e-4;
            Drill.tick(p, false, false);
            // гашение сноса: та же скорость, без W/S — с буром гаснет быстрее
            Pilot a = new Pilot(2, k, 0, 100, 0, Quat.id()), b = new Pilot(3, k, 0, 100, 0, Quat.id());
            a.vz = b.vz = 1.5;
            b.hold = true;
            Pilot.Collider none = new Pilot.Collider() {
                public boolean solid(int x, int y, int z) {
                    return false;
                }
            };
            for (int i = 0; i < 10; i++) {
                a.tick(new Pilot.Input(), none);
                b.tick(new Pilot.Input(), none);
            }
            boolean damp = Math.abs(b.vz) < Math.abs(a.vz) * 0.6;
            // в корабле ванильное копание выключено, пешком — как раньше
            Ships.pilot = p;
            boolean noDig = !Ships.blockClick(true);
            Ships.pilot = null;
            boolean dig = Ships.blockClick(true);
            boolean ok = t && f && seq && blocked && toast && aim && damp && noDig && dig;
            System.out.println("VERIFY: бур — ЛКМ: шлём DRILL при нажатии/каждые 5 тиков/отпускании " + seq + ", меню/автопилот/варп — нет " + blocked
                    + ", без бура — подсказка " + toast + ", прицел " + aim + ", снос гаснет " + damp + ", копание в корабле выкл " + noDig
                    + (ok ? " — верно" : " — ОШИБКА (таблица " + t + "/" + f + ", пешком копает " + dig + ")"));
            if (!ok) fail++;
        } catch (Throwable e) {
            System.out.println("VERIFY: бур — ввод: ОШИБКА " + e);
            fail++;
        } finally {
            Ships.pilot = keepPilot;
            Nav.sink = keepSink;
            Nav.chargeNs = keepCharge;
            Nav.msg = null;
            Drill.reset();
        }
        return fail;
    }

    static void cube(double x, double y, double z, double h, float r, float g, float b) {
        GL11.glColor4f(r, g, b, 1f);
        GL11.glBegin(GL11.GL_QUADS);
        double[][] f = {{0, 0, 1}, {0, 0, -1}, {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}};
        for (double[] n : f) {
            double[] u = n[0] != 0 ? new double[] {0, 1, 0} : new double[] {1, 0, 0};
            double[] v = {n[1] * u[2] - n[2] * u[1], n[2] * u[0] - n[0] * u[2], n[0] * u[1] - n[1] * u[0]};
            float sh = (float) (0.6 + 0.4 * Math.abs(n[1]) + 0.2 * n[0]);
            GL11.glColor4f(r * sh, g * sh, b * sh, 1f);
            for (int[] c : new int[][] {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}}) {
                GL11.glVertex3d(x + (n[0] + u[0] * c[0] + v[0] * c[1]) * h, y + (n[1] + u[1] * c[0] + v[1] * c[1]) * h, z + (n[2] + u[2] * c[0] + v[2] * c[1]) * h);
            }
        }
        GL11.glEnd();
    }

    /** Кадр: глыбы в пустоте и три луча (режет — оранжевый, отказ — красный, нет цели — серый) → game/drill-beam-test.png. */
    static Boolean shot() {
        try {
            try {
                new org.lwjgl.opengl.Pbuffer(VerifyPlanet.W, VerifyPlanet.H, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null).makeCurrent();
            } catch (Throwable t) {
                System.out.println("VERIFY: бур — кадр пропущен (нет Pbuffer: " + t + ")");
                return null;
            }
            int W = VerifyPlanet.W, H = VerifyPlanet.H;
            GL11.glClearColor(0.02f, 0.02f, 0.05f, 1f);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            VerifyPlanet.camera(0, 0);
            GL11.glLoadIdentity(); // камера в начале координат, взгляд на −Z
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_BLEND);
            cube(-3, -1, -22, 1.5, 0.45f, 0.42f, 0.4f);  // глыба: цель оранжевого луча
            cube(5, 2, -26, 1.5, 0.35f, 0.33f, 0.32f);   // постройка: цель красного
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            double[] nose = {0.6, -1.6, -2.5};
            Drill.drawBeam(nose, new double[] {-3, -1, -20.4}, 1, 1f);
            Drill.drawBeam(new double[] {1.2, -1.4, -3}, new double[] {5, 2, -24.4}, 3, 1f);
            Drill.drawBeam(new double[] {-0.4, -1.8, -3}, new double[] {-14, 6, -32}, 2, 1f);
            GL11.glPopAttrib();
            int[] px = VerifyPlanet.grab();
            java.io.File file = VerifyPlanet.save(px, W, H, "drill-beam-test.png");
            int orange = 0, red = 0, grey = 0;
            for (int p : px) {
                int r = p >> 16 & 255, g = p >> 8 & 255, b = p & 255;
                if (r > 100 && g > r * 0.3 && g < r * 0.8 && b < r * 0.35) orange++;
                else if (r > 90 && g < r * 0.3 && b < r * 0.3) red++;
                else if (r > 60 && Math.abs(r - g) < 25 && b >= r && b - r < 40 && r < 200) grey++;
            }
            boolean ok = orange > 1000 && red > 1000 && grey > 1000;
            System.out.println("VERIFY: бур — кадр " + file.getName() + ": пикселей луча оранжевого " + orange + ", красного " + red + ", серого " + grey + (ok ? " — верно" : " — ОШИБКА"));
            return ok;
        } catch (Throwable t) {
            System.out.println("VERIFY: бур — кадр: ОШИБКА " + t);
            return false;
        }
    }

    private VerifyDrill() {}
}
