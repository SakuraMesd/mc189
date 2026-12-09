package mc189.loader;

import org.lwjgl.opengl.GL11;

import java.nio.FloatBuffer;

/**
 * Проверка без окна (docs/TOWERS-DRILL-5G.md §7): разбор MC189|Zone (ZONES/STATE/INSIDE), сила по расстоянию
 * (центр 1, край 0, шов, высота), смешивание цвета и конца тумана (k = 0 — побайтно прежнее: Edge/купол/двойник),
 * кадр Pbuffer неба планеты в зоне с лучом-маяком (game/zone-fog-test.png).
 */
final class VerifyZone {
    static int run() {
        int fail = 0;
        fail += parse();
        fail += mixing();
        Boolean shot = shot();
        if (shot == Boolean.FALSE) fail++;
        return fail;
    }

    static VerifyPlanet.B zone(String id, int cls, double x, double z, int g, int cy, float r, boolean alive) {
        return new VerifyPlanet.B().str(id).u8(cls).f64(x).f64(z).i32(g).i32(cy).f32(r).u8(alive ? 1 : 0);
    }

    static int parse() {
        int fail = 0;
        Zone.Z[] keep = Zone.zones;
        try {
            Zone.reset();
            byte[] a = zone("t1_0_8", 1, 180.5, 4273.5, 405, 407, 64f, true).take();
            byte[] b = zone("t2_2_0", 2, 1446.5, 67.5, 400, 402, 96f, false).take();
            byte[] zs = new VerifyPlanet.B().u8(0).u16(2).raw(a).raw(b).take();
            Zone.onPayload(zs);
            Zone.Z[] z = Zone.zones;
            boolean okZ = z.length == 2 && "t1_0_8".equals(z[0].id) && z[0].cls == 1 && z[0].x == 180.5 && z[0].z == 4273.5 && z[0].ground == 405
                    && z[0].coreY == 407 && z[0].r == 64f && z[0].alive && !z[1].alive && z[1].cls == 2;
            boolean badZ = false;
            try {
                byte[] cut = java.util.Arrays.copyOf(zs, zs.length - 3);
                Zone.onPayload(cut);
            } catch (RuntimeException ex) {
                badZ = true;
            }
            boolean keptZ = Zone.zones.length == 2; // обрезанный ZONES не ломает прежний список
            Zone.onPayload(new VerifyPlanet.B().u8(2).str("t1_0_8").f32(0.82f).take());
            boolean okIn = "t1_0_8".equals(Zone.insideId) && Math.abs(Zone.insideK - 0.82f) < 1e-6;
            Zone.onPayload(new VerifyPlanet.B().u8(1).str("t1_0_8").f32(40f).f32(150f).u8(1).u8(2).take());
            boolean okSt = "t1_0_8".equals(Zone.stateId) && Zone.hp == 40f && Zone.hpMax == 150f && Zone.nodesLeft == 1 && Zone.nodesAll == 2;
            // зачистка той зоны, где стоим: ZONES с alive 0 → «ЗОНА ОЧИЩЕНА»
            Zone.onPayload(new VerifyPlanet.B().u8(0).u16(1).raw(zone("t1_0_8", 1, 180.5, 4273.5, 405, 407, 64f, false).take()).take());
            boolean okClr = Zone.clearedUntil > System.currentTimeMillis();
            Zone.onPayload(new VerifyPlanet.B().u8(2).str("").f32(0f).take());
            boolean okOut = Zone.insideId.isEmpty() && Zone.insideK == 0;
            Zone.onWorld(1);
            boolean okW = Zone.zones.length == 0;
            boolean ok = okZ && badZ && keptZ && okIn && okSt && okClr && okOut && okW;
            System.out.println("VERIFY: зоны башен — разбор ZONES/STATE/INSIDE" + (ok ? " — верно" : " — ОШИБКА: zones " + okZ + ", обрезанный " + badZ + "/" + keptZ
                    + ", inside " + okIn + ", state " + okSt + ", очищена " + okClr + ", вне " + okOut + ", смена мира " + okW));
            if (!ok) fail++;

            // сила: центр 1, край 0, середина 0.5; через шов (x + W) — то же; по высоте −64…+192
            Zone.Z q = new Zone.Z();
            q.id = "t";
            q.x = 10.5;
            q.z = 20.5;
            q.r = 64;
            q.ground = 400;
            q.alive = true;
            int w = 2560;
            boolean okK = Math.abs(Zone.kAt(q, 10.5, 400, 20.5, w) - 1) < 1e-9 && Zone.kAt(q, 10.5 + 64.1, 400, 20.5, w) == 0
                    && Math.abs(Zone.kAt(q, 10.5 + 32, 400, 20.5, w) - 0.5) < 1e-9
                    && Math.abs(Zone.kAt(q, 10.5 - 20 + w, 410, 20.5 - 3 * w, w) - Zone.kAt(q, 10.5 - 20, 410, 20.5, w)) < 1e-9
                    && Zone.kAt(q, w - 5.0, 400, 20.5, w) > 0.7 && Zone.kAt(q, 10.5, 335, 20.5, w) == 0 && Zone.kAt(q, 10.5, 591, 20.5, w) > 0
                    && Zone.kAt(q, 10.5, 593, 20.5, w) == 0 && Zone.kAt(q, Double.NaN, 400, 20.5, w) == 0;
            System.out.println("VERIFY: зоны башен — сила по расстоянию (центр 1, край 0, шов, высота)" + (okK ? " — верно" : " — ОШИБКА"));
            if (!okK) fail++;
            String line = Zone.line(z[0], 85.4);
            boolean okL = line.contains("ЗАРАЖЁННАЯ ЗОНА") && line.contains("класс 1") && line.contains("до ядра 85 б");
            System.out.println("VERIFY: зоны башен — строка HUD «" + line + "»" + (okL ? " — верно" : " — ОШИБКА"));
            if (!okL) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: зоны башен — разбор: ОШИБКА " + t);
            fail++;
        } finally {
            Zone.reset();
            Zone.zones = keep;
        }
        return fail;
    }

    static float[] fb(FloatBuffer b) {
        return new float[] {b.get(0), b.get(1), b.get(2), b.get(3)};
    }

    static int mixing() {
        int fail = 0;
        Planet.Env keepEnv = Planet.env;
        Planet.PMap[] keepMaps = Planet.maps.clone();
        float keepK = Zone.kSmooth;
        try {
            Planet.Env e = Planet.parseEnv(VerifyPlanet.envMsg(1, "Верда", 0, 4608, 384, 40, 0x3A6FD8, 0xA8C8F0, 0xC0D8F0));
            Planet.env = e;
            Zone.kSmooth = 0;
            float[] c0 = fb(Planet.fogColor());
            boolean same = Planet.tinted(e) == e && Zone.tint(0xC0D8F0, 0) == 0xC0D8F0 && Zone.fogEnd(1600f, 0) == 1600f;
            // без зоны: туман края, купол и двойник — побайтно как без модуля зон
            java.util.Arrays.fill(Planet.maps, null);
            float endNo = Planet.fogEnd(256f);
            Zone.kSmooth = 1;
            float[] c1 = fb(Planet.fogColor());
            float end1 = Planet.fogEnd(256f);
            Planet.Env t = Planet.tinted(e);
            Zone.kSmooth = 0;
            float[] c2 = fb(Planet.fogColor());
            boolean back = java.util.Arrays.equals(c0, c2) && Planet.fogEnd(256f) == endNo;
            boolean red = c1[0] < c0[0] && c1[2] < c0[2] && Math.abs(c1[0] - c1[2]) < Math.abs(c0[0] - c0[2]) + 0.2f;
            boolean tint = t != e && t.fog == Zone.tint(e.fog, 1) && t.zenith == Zone.tint(e.zenith, 1) && t.rank == e.rank && t.w == e.w;
            boolean near = end1 == Zone.FOG_NEAR && endNo == 256f * Edge.END;
            // начало тумана не дальше конца (иначе LINEAR перевёрнут); без зоны — прежнее 0.5 края
            float st1 = Edge.fogStart(256f * Edge.START, end1), st0 = Edge.fogStart(256f * Edge.START, endNo);
            boolean order = st1 < end1 && st0 == 256f * Edge.START && Edge.fogStart(Edge.START * 192f, Zone.fogEnd(192f * Edge.END, 1)) < Zone.FOG_NEAR;
            // сглаживание: первый кадр после сброса — без прыжка, после паузы 5 с — шаг не больше 0.1
            String keepId = Zone.insideId;
            float keepIn = Zone.insideK;
            long keepAt = Zone.insideAt;
            Zone.kSmooth = 0;
            Zone.kAt = 0; // как после Zone.reset()
            Zone.insideId = "t";
            Zone.insideK = 1;
            Zone.insideAt = System.currentTimeMillis();
            float a0 = Zone.k();
            Zone.kAt = System.nanoTime() - 5000000000L;
            float a1 = Zone.k();
            boolean smooth = a0 == 0 && a1 > 0 && a1 <= 0.11f;
            Zone.kAt = 0;
            Zone.insideId = keepId;
            Zone.insideK = keepIn;
            Zone.insideAt = keepAt;
            boolean ok = same && back && red && tint && near && order && smooth;
            System.out.println("VERIFY: зоны башен — туман и небо: k = 0 побайтно прежние " + (same && back) + ", k = 1 цвет заражения " + (red && tint)
                    + ", конец тумана " + endNo + " → " + end1 + ", начало " + st0 + " → " + st1 + " (раньше конца " + order + ")"
                    + ", сглаживание без прыжка " + smooth + " (" + a0 + ", " + a1 + ")" + (ok ? " — верно" : " — ОШИБКА"));
            if (!ok) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: зоны башен — смешивание: ОШИБКА " + t);
            fail++;
        } finally {
            Planet.env = keepEnv;
            System.arraycopy(keepMaps, 0, Planet.maps, 0, keepMaps.length);
            Zone.kSmooth = keepK;
        }
        return fail;
    }

    /** Кадр неба планеты в зоне (k = 1) и луч-маяк вблизи и вдали — в Pbuffer, game/zone-fog-test.png. */
    static Boolean shot() {
        Planet.Env keepEnv = Planet.env;
        Planet.PMap[] keepMaps = Planet.maps.clone();
        int keepList = Space.list, keepGlow = Space.glowTex, keepCloud = Space.cloudTex;
        float keepK = Zone.kSmooth;
        try {
            try {
                new org.lwjgl.opengl.Pbuffer(VerifyPlanet.W, VerifyPlanet.H, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null).makeCurrent();
            } catch (Throwable t) {
                System.out.println("VERIFY: зоны башен — кадр пропущен (нет Pbuffer: " + t + ")");
                return null;
            }
            int W = VerifyPlanet.W, H = VerifyPlanet.H;
            Planet.sync = true;
            Planet.resetGl();
            Space.list = -1;
            Space.glowTex = -1;
            Space.cloudTex = -1;
            java.util.Arrays.fill(Planet.maps, null);
            Planet.Env e = Planet.parseEnv(VerifyPlanet.envMsg(1, "Верда", 0, 4608, 384, 40, 0x3A6FD8, 0xA8C8F0, 0xC0D8F0));
            float dayAng = (float) (Math.acos(Math.sin(Math.toRadians(20))) / (2 * Math.PI));
            double camY = 384 + 60;
            Zone.kSmooth = 0;
            VerifyPlanet.camera(-90, 4);
            Planet.drawSky(e, 100.5, camY, 200.5, dayAng, 256f);
            int[] clean = VerifyPlanet.grab();
            Zone.kSmooth = 1;
            VerifyPlanet.camera(-90, 4);
            Planet.drawSky(e, 100.5, camY, 200.5, dayAng, 256f);
            // луч-маяк: вблизи (проход мира) и уменьшенной копией вдали — как Zone.render
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glPushMatrix();
            GL11.glTranslated(-40, -10, -6);
            Zone.beam(1f);
            GL11.glPopMatrix();
            double s = 0.8 * 256 / 1200.0;
            GL11.glPushMatrix();
            GL11.glTranslated(-1200 * s, -10 * s, 300 * s);
            GL11.glScaled(s, s, s);
            Zone.beam(0.5f);
            GL11.glPopMatrix();
            int[] zone = VerifyPlanet.grab();
            java.io.File f = VerifyPlanet.save(zone, W, H, "zone-fog-test.png");
            // низ кадра (туман/двойник) краснее, чем без зоны; луч — яркая красная полоса
            double rc = 0, rz = 0;
            for (int y = H - 60; y < H; y++)
                for (int x = 0; x < W; x++) {
                    int a = clean[y * W + x], b = zone[y * W + x];
                    rc += (a >> 16 & 255) - (a & 255);
                    rz += (b >> 16 & 255) - (b & 255);
                }
            int beam = 0;
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++) {
                    int p = zone[y * W + x];
                    if ((p >> 16 & 255) > 200 && (p >> 16 & 255) > (p >> 8 & 255) + 80) beam++;
                }
            boolean ok = rz > rc + W * 60 * 10 && beam > 30;
            System.out.println("VERIFY: зоны башен — кадр " + f.getName() + ": туман краснее " + (rz > rc + W * 60 * 10) + ", пикселей луча " + beam + (ok ? " — верно" : " — ОШИБКА"));
            return ok;
        } catch (Throwable t) {
            System.out.println("VERIFY: зоны башен — кадр: ОШИБКА " + t);
            return false;
        } finally {
            Planet.env = keepEnv;
            System.arraycopy(keepMaps, 0, Planet.maps, 0, keepMaps.length);
            Space.list = keepList;
            Space.glowTex = keepGlow;
            Space.cloudTex = keepCloud;
            Zone.kSmooth = keepK;
        }
    }

    private VerifyZone() {}
}
