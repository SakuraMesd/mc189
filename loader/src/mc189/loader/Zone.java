package mc189.loader;

import org.lwjgl.opengl.GL11;

/**
 * Заражённые зоны башен ИИ на клиенте (docs/TOWERS-DRILL-5G.md §6–§7). Сообщения MC189|Zone (сервер → клиент,
 * big-endian, строка — varint + UTF-8):
 *   0 ZONES  u16 n × (string id, u8 класс, f64 x, f64 z, i32 ground, i32 core_y, f32 R, u8 alive)
 *   1 STATE  string id, f32 hp, f32 hp_max, u8 узлов цело, u8 всего
 *   2 INSIDE string id ("" — вне), f32 k
 * Картинка (только неподвижный конвейер GL 1.x): туман края, купол неба и дальний двойник мира планеты смешиваются
 * с цветом заражения на 0.7·k, конец тумана тянется к 80 блокам (Planet.tinted / Planet.fogEnd); туман выключен —
 * полупрозрачная заливка экрана в HUD. Над живыми ядрами — луч-маяк. HUD: «ЗАРАЖЁННАЯ ЗОНА · класс N · до ядра 85 б»,
 * у ядра — полоса прочности и узлы, после зачистки 3 с «ЗОНА ОЧИЩЕНА».
 */
final class Zone {
    /** Цвет заражения (туман, небо, заливка). */
    static final int TINT = 0x4A0E2A;
    /** Конец тумана в центре зоны (k = 1). */
    static final float FOG_NEAR = 80f;

    static final class Z {
        String id;
        int cls, ground, coreY;
        double x, z;
        float r;
        boolean alive;
    }

    static volatile Z[] zones = new Z[0];
    /** INSIDE: id зоны и сила; когда пришло. */
    static volatile String insideId = "";
    static volatile float insideK;
    static volatile long insideAt;
    /** STATE ближайшего ядра. */
    static volatile String stateId = "";
    static volatile float hp, hpMax;
    static volatile int nodesLeft, nodesAll;
    static volatile long stateAt;
    /** «ЗОНА ОЧИЩЕНА» до этого момента (мс). */
    static volatile long clearedUntil;
    /** Сглаженная сила (за 1 с), кадр за кадром. */
    static float kSmooth;
    static long kAt;

    static void reset() {
        zones = new Z[0];
        insideId = "";
        insideK = 0;
        stateId = "";
        kSmooth = 0;
        kAt = 0;
        clearedUntil = 0;
    }

    /** MC189|World: не мир планеты — зон нет. */
    static void onWorld(int v) {
        if (v < 100) reset();
    }

    /** MC189|Zone (главный поток). Неверное сообщение — исключение (ловит вызывающий). */
    static void onPayload(byte[] d) {
        if (d.length < 1) return;
        switch (d[0]) {
            case 0: {
                Z[] old = zones;
                Z[] z = parseZones(d);
                for (Z n : z)
                    for (Z o : old)
                        if (o.id.equals(n.id) && o.alive && !n.alive && (o.id.equals(insideId) || o.id.equals(stateId)))
                            clearedUntil = System.currentTimeMillis() + 3000;
                zones = z;
                break;
            }
            case 1: {
                int[] at = {1};
                String id = Nav.str(d, at);
                int p = at[0];
                if (p + 10 != d.length) throw new IllegalArgumentException("STATE");
                hp = Ships.f32(d, p);
                hpMax = Ships.f32(d, p + 4);
                nodesLeft = d[p + 8] & 0xFF;
                nodesAll = d[p + 9] & 0xFF;
                stateId = id;
                stateAt = System.currentTimeMillis();
                break;
            }
            case 2: {
                int[] at = {1};
                String id = Nav.str(d, at);
                if (at[0] + 4 != d.length) throw new IllegalArgumentException("INSIDE");
                float k = Ships.f32(d, at[0]);
                insideK = id.isEmpty() || !(k >= 0) ? 0 : Math.min(1, k);
                insideId = id;
                insideAt = System.currentTimeMillis();
                break;
            }
            default:
        }
    }

    static Z[] parseZones(byte[] d) {
        int n = Nav.u16(d, 1);
        int[] at = {3};
        Z[] out = new Z[n];
        for (int i = 0; i < n; i++) {
            Z z = new Z();
            z.id = Nav.str(d, at);
            int p = at[0];
            z.cls = d[p] & 0xFF;
            z.x = Ships.f64(d, p + 1);
            z.z = Ships.f64(d, p + 9);
            z.ground = Tall.i32(d, p + 17);
            z.coreY = Tall.i32(d, p + 21);
            z.r = Ships.f32(d, p + 25);
            z.alive = d[p + 29] != 0;
            at[0] = p + 30;
            out[i] = z;
        }
        if (at[0] != d.length) throw new IllegalArgumentException("ZONES: лишние байты");
        return out;
    }

    /** Сила зоны по расстоянию (как у сервера): край 0, центр 1; w — период мира (0 — не замкнут). */
    static double kAt(Z z, double x, double y, double zz, int w) {
        double dx = x - z.x, dz = zz - z.z;
        if (w > 0) {
            dx -= w * Math.floor(dx / w + 0.5);
            dz -= w * Math.floor(dz / w + 0.5);
        }
        double d = Math.sqrt(dx * dx + dz * dz);
        if (!(d < z.r) || y < z.ground - 64 || y > z.ground + 192) return 0;
        return Math.max(0, Math.min(1, 1 - d / z.r));
    }

    /** Текущая сила для картинки: INSIDE (свежий, на планете), сглаженная за 1 с. */
    static float k() {
        long now = System.nanoTime();
        float target = Planet.env != null && System.currentTimeMillis() - insideAt < 3000 && !insideId.isEmpty() ? insideK : 0;
        // шаг не больше 0.1 с: после паузы (вода, лава, слепота — туман не наш, свёрнутое окно) и первого кадра
        // (вход, смена мира) сила плавно доходит до цели, а не прыгает
        float dt = kAt == 0 ? 0 : Math.min(0.1f, (now - kAt) / 1e9f);
        kAt = now;
        kSmooth += (target - kSmooth) * dt;
        if (Math.abs(kSmooth - target) < 0.002f) kSmooth = target;
        return kSmooth;
    }

    /** Последнее значение без шага сглаживания (небо и двойник в том же кадре). */
    static float kNow() {
        return kSmooth;
    }

    /** Цвет, смешанный с цветом заражения на 0.7·k (k = 0 — тот же цвет). */
    static int tint(int rgb, float k) {
        if (!(k > 0)) return rgb;
        float f = Math.min(1, 0.7f * k);
        int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
        r = Math.round(r + ((TINT >> 16 & 255) - r) * f);
        g = Math.round(g + ((TINT >> 8 & 255) - g) * f);
        b = Math.round(b + ((TINT & 255) - b) * f);
        return r << 16 | g << 8 | b;
    }

    /** Конец тумана: от обычного к FOG_NEAR по k (после ограничения DOUBLE_FADE). */
    static float fogEnd(float end, float k) {
        if (!(k > 0)) return end;
        return end + (Math.min(end, FOG_NEAR) - end) * Math.min(1, k);
    }

    // ---------- луч-маяк над живыми ядрами (проход мира, после сущностей) ----------

    static boolean beamFailed;

    /** Из Ships.render: камера — матрица вида, мир — от ног наблюдателя (как корабли). */
    static void render(float pt) {
        Z[] zs = zones;
        Planet.Env e = Planet.env;
        if (beamFailed || zs.length == 0 || e == null) return;
        try {
            double[] cam = Space.camera(pt);
            float rd = Edge.lastR > 0 ? Edge.lastR : 256f;
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            try {
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL11.glDisable(GL11.GL_LIGHTING);
                GL11.glDisable(GL11.GL_FOG);
                GL11.glDisable(GL11.GL_CULL_FACE);
                GL11.glDisable(GL11.GL_ALPHA_TEST);
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE); // аддитивно
                GL11.glEnable(GL11.GL_DEPTH_TEST);
                GL11.glDepthMask(false);
                for (Z z : zs) {
                    if (!z.alive) continue;
                    double dx = Planet.wrapD(z.x - cam[0]), dz = Planet.wrapD(z.z - cam[2]);
                    double dy = z.coreY + 1 - Tall.wy - cam[1];
                    double d = Math.sqrt(dx * dx + dz * dz);
                    if (d > 1500) continue;
                    // дальше 0.8 дальности — уменьшенная копия на этом расстоянии (тот же угловой размер)
                    double lim = 0.8 * rd, s = d > lim ? lim / d : 1;
                    float a = (float) Math.max(0.25, Math.min(1, 1.2 - d / 1500));
                    GL11.glPushMatrix();
                    GL11.glTranslated(dx * s, dy * s, dz * s);
                    GL11.glScaled(s, s, s);
                    beam(a);
                    GL11.glPopMatrix();
                }
            } finally {
                GL11.glPopAttrib();
            }
        } catch (Throwable t) {
            beamFailed = true;
            System.err.println("[zone] луч выключен: " + t);
        }
    }

    /** Луч от ядра вверх на 300 блоков: линии толщиной 3 и полупрозрачная крестовая полоса. */
    static void beam(float a) {
        GL11.glLineWidth(3f);
        GL11.glBegin(GL11.GL_LINES);
        GL11.glColor4f(1f, 0.25f, 0.4f, 0.9f * a);
        GL11.glVertex3d(0, 0, 0);
        GL11.glColor4f(1f, 0.25f, 0.4f, 0f);
        GL11.glVertex3d(0, 300, 0);
        GL11.glEnd();
        GL11.glBegin(GL11.GL_QUADS);
        for (int i = 0; i < 2; i++) {
            double ux = i == 0 ? 0.9 : 0, uz = i == 0 ? 0 : 0.9;
            GL11.glColor4f(1f, 0.2f, 0.35f, 0.35f * a);
            GL11.glVertex3d(-ux, 0, -uz);
            GL11.glVertex3d(ux, 0, uz);
            GL11.glColor4f(1f, 0.2f, 0.35f, 0f);
            GL11.glVertex3d(ux, 300, uz);
            GL11.glVertex3d(-ux, 300, -uz);
        }
        GL11.glEnd();
        GL11.glLineWidth(1f);
    }

    // ---------- HUD ----------

    /** Ближайшая живая зона к точке (с силой); null — вне зон. */
    static Z nearest(double x, double y, double z, int w) {
        Z best = null;
        double bk = 0;
        for (Z q : zones) {
            if (!q.alive) continue;
            double k = kAt(q, x, y, z, w);
            if (k > bk) {
                bk = k;
                best = q;
            }
        }
        return best;
    }

    static int ringColor(float k) {
        return k >= 0.7f ? 0xFF4060 : k >= 0.3f ? 0xFF9040 : 0xFFD060;
    }

    /** Строка панели (для проверки без окна). */
    static String line(Z z, double dist) {
        return "ЗАРАЖЁННАЯ ЗОНА  ·  класс " + z.cls + "  ·  до ядра " + Math.round(dist) + " б";
    }

    /** Из Ships (вместе с Planet.hud): матрица интерфейса в пикселях экрана. */
    static void hud(Object fr, int w, int h, int sc) throws Exception {
        Planet.Env e = Planet.env;
        long now = System.currentTimeMillis();
        boolean cleared = now < clearedUntil;
        float k = k(); // раз в кадр всегда (и когда туман не наш — вода, лава, слепота): сглаживание не замирает
        if (e == null || (k <= 0.001f && !cleared && (insideId.isEmpty() || now - insideAt > 3000))) return;
        GL11.glPushMatrix();
        Ui.flat();
        // туман выключен (OptiFine/настройки) — заливка экрана цветом заражения
        if ((!Edge.lastFog || Edge.failed) && k > 0) Ui.rect(0, 0, w, h, Math.round(0.25f * k * 255) << 24 | TINT);
        GL11.glScalef(sc, sc, 1f);
        int cx = w / sc / 2, ty = 18;
        if (cleared) {
            String s = "ЗОНА ОЧИЩЕНА";
            int tw = Ui.width(fr, s);
            Ui.rect(cx - tw / 2 - 6, ty - 2, tw + 12, Ui.LINE + 3, 0x80000000);
            Ui.text(fr, s, cx - tw / 2, ty, 0x60FF90);
        } else if (!insideId.isEmpty() && now - insideAt < 3000) {
            Z z = null;
            for (Z q : zones) if (q.id.equals(insideId)) z = q;
            if (z != null) {
                double[] p = feet();
                double dist = p == null ? 0 : Math.hypot(Planet.wrapD(z.x - p[0]), Planet.wrapD(z.z - p[2]));
                String s = line(z, dist);
                int tw = Ui.width(fr, s);
                Ui.rect(cx - tw / 2 - 6, ty - 2, tw + 12, Ui.LINE + 3, 0x80000000);
                Ui.text(fr, s, cx - tw / 2, ty, ringColor(insideK));
                // у ядра (STATE свежий) — полоса прочности и узлы
                if (z.id.equals(stateId) && now - stateAt < 2500 && hpMax > 0) {
                    int bw = 120, by = ty + Ui.LINE + 4;
                    float f = Math.max(0, Math.min(1, hp / hpMax));
                    Ui.rect(cx - bw / 2 - 1, by - 1, bw + 2, 7, 0xA0000000);
                    Ui.rect(cx - bw / 2, by, Math.round(bw * f), 5, 0xE0FF3355);
                    String n = "ядро " + Math.round(Math.max(0, hp)) + "/" + Math.round(hpMax) + "  ·  узлы " + nodesLeft + "/" + nodesAll;
                    int nw = Ui.width(fr, n);
                    Ui.text(fr, n, cx - nw / 2, by + 8, 0xE8D0D8);
                }
            }
        }
        GL11.glPopMatrix();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
    }

    /** Мировые координаты ног (пилот — корабль). */
    static double[] feet() {
        try {
            Ships.ensure();
            if (!Ships.ready) return null;
            Pilot p = Ships.pilot;
            if (p != null) return new double[] {p.x, p.y, p.z};
            Object pl = Tall.fMcPlayer.get(Ships.mc());
            if (pl == null) return null;
            return new double[] {Ships.fPX.getDouble(pl), Ships.fPY.getDouble(pl) + Tall.wy, Ships.fPZ.getDouble(pl)};
        } catch (Throwable t) {
            return null;
        }
    }

    private Zone() {}
}
