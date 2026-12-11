package mc189.loader;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Map;

/**
 * Проверка оружия TACZ без окна (docs/TACZ-CLIENT.md): вставки в игру, домен ресурсов tacz189 (пак из jar загрузчика,
 * sounds.json и все звуки и текстуры по нему), geo/анимации, разбор поддельных MC189|GunFx; без OptiFine — картинки
 * настоящей отрисовкой: game/gun-fp-test.png (1-е лицо: покой с трассером, прицел, перезарядка, выстрел) и
 * game/gun-3p-test.png (игрок с автоматом сбоку и спереди).
 */
final class VerifyGun {
    static Boolean shotOk;

    static void p(String s) {
        System.out.println("VERIFY: оружие: " + s);
    }

    static Class<?> t(ClassLoader lcl) throws Exception {
        return Class.forName("Mc189GunTest", true, lcl);
    }

    /** Без GL: после начальной загрузки игры. */
    static int run(ClassLoader lcl) {
        int fail = 0;
        StringBuilder miss = new StringBuilder();
        for (String h : HookTransformer.GUN_HOOKS) if (!Boolean.TRUE.equals(HookTransformer.injectedGun.get(h))) miss.append(" ").append(h);
        p("вставки " + (HookTransformer.GUN_HOOKS.length - (miss.length() == 0 ? 0 : miss.toString().trim().split(" ").length)) + "/"
                + HookTransformer.GUN_HOOKS.length + (miss.length() == 0 ? " (1-е лицо, FOV, камера, кадр, мышь, ЛКМ, ПКМ, блок, тик, трассеры, "
                + "поза рук, модель в руке 3-го лица, прицел, HUD, клавиши)" : " НЕТ:" + miss));
        if (miss.length() > 0) fail++;
        try {
            Class<?> t = t(lcl);
            p((String) t.getMethod("keys").invoke(null));
            Object pack = t.getMethod("pack").invoke(null);
            Method has = t.getMethod("has", Object.class, String.class), open = t.getMethod("open", Object.class, String.class);
            // sounds.json домена и все звуки по нему
            java.io.InputStream in = (java.io.InputStream) open.invoke(null, pack, "sounds.json");
            JsonObject snd = new JsonParser().parse(new java.io.InputStreamReader(in, "UTF-8")).getAsJsonObject();
            in.close();
            int ev = 0, files = 0, missing = 0;
            StringBuilder ms = new StringBuilder();
            for (Map.Entry<String, JsonElement> e : snd.entrySet()) {
                ev++;
                for (JsonElement s : e.getValue().getAsJsonObject().getAsJsonArray("sounds")) {
                    String name = s.isJsonObject() ? s.getAsJsonObject().get("name").getAsString() : s.getAsString();
                    String path = "sounds/" + name.substring(name.indexOf(':') + 1) + ".ogg";
                    files++;
                    if (!(Boolean) has.invoke(null, pack, path)) {
                        missing++;
                        ms.append(" ").append(path);
                    }
                }
            }
            String[] need = {"ak47.shoot", "ak47.shoot_3p", "ak47.reload_tactical", "ak47.reload_empty", "ak47.draw", "ak47.dry", "hit", "headshot", "kill"};
            StringBuilder nm = new StringBuilder();
            for (String n : need) if (!snd.has(n)) nm.append(" ").append(n);
            p("домен tacz189 (Mc189TaczPack): sounds.json — событий " + ev + ", звуков " + files + ", нет файлов " + missing + ms
                    + (nm.length() > 0 ? ", НЕТ событий:" + nm : ", нужные события на месте"));
            if (missing > 0 || nm.length() > 0) fail++;
            String[] tex = {"textures/gun/ak47.png", "textures/hud/ak47.png", "textures/gun/slot/ak47.png", "textures/crosshair/normal/cross_1.png",
                    "textures/crosshair/hit/hit_marker.png", "geo/ak47_geo.json", "animations/ak47.animation.json", "animations/rifle_default.animation.json"};
            StringBuilder tm = new StringBuilder();
            for (String s : tex) if (!(Boolean) has.invoke(null, pack, s)) tm.append(" ").append(s);
            boolean bad = (Boolean) has.invoke(null, pack, "../minecraft/textures/entity/steve.png");
            p("текстуры и модель в паке: " + (tm.length() == 0 ? tex.length + "/" + tex.length : "НЕТ" + tm) + (bad ? ", «..» НЕ ОТСЕЧЕНО" : ""));
            if (tm.length() > 0 || bad) fail++;
            // модель и анимации
            boolean ok = Guns.load();
            GunModel m = Guns.model;
            String[] bones = {"root", "idle_view", "iron_view", "lefthand_pos", "righthand_pos", "muzzle_pos", "muzzle_flash", "thirdperson_hand", "camera", "magazine"};
            StringBuilder bm = new StringBuilder();
            if (m != null) for (String b : bones) if (!m.byName.containsKey(b)) bm.append(" ").append(b);
            String[] an = {"static_idle", "idle", "shoot", "reload_tactical", "reload_empty", "draw", "run", "walk_forward"};
            StringBuilder am = new StringBuilder();
            for (String a : an) if (!Guns.anims.containsKey(a)) am.append(" ").append(a);
            p("geo АК: " + (m == null ? "НЕ ЗАГРУЖЕН " + Guns.loadError : "костей " + Guns.geo.bones.size() + ", граней " + m.quads
                    + ", текстура " + Guns.geo.texW + "×" + Guns.geo.texH + (bm.length() == 0 ? ", кости видов/рук/дула на месте" : ", НЕТ костей:" + bm))
                    + "; анимаций " + Guns.anims.size() + (am.length() == 0 ? " (static_idle, idle, shoot, reload_*, draw, run, walk)" : ", НЕТ:" + am));
            if (!ok || bm.length() > 0 || am.length() > 0) fail++;
            if (m != null) { // камера в точке idle_view: обратная матрица переводит точку кости в начало
                double[] inv = GunModel.mul(GunModel.mul(GunModel.trans(0, 1.5, 0), m.viewInverse("idle_view")), GunModel.trans(0, -1.5, 0));
                double[] fw = m.forward("idle_view", null);
                double[] pt = GunModel.apply(GunModel.mul(GunModel.mul(GunModel.trans(0, 1.5, 0), GunModel.rot(2, 180)), inv), fw[12], fw[13], fw[14]);
                double e = Math.abs(pt[0]) + Math.abs(pt[1]) + Math.abs(pt[2]);
                p("вид idle_view: точка кости → камера, погрешность " + String.format(java.util.Locale.ROOT, "%.1e", e));
                if (e > 1e-4) fail++;
            }
            fail += packets();
        } catch (Throwable e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            p("ОШИБКА " + c);
            c.printStackTrace(System.out);
            fail++;
        }
        return fail;
    }

    /** Поддельные MC189|GunFx (как пишет modules/tacz189) → состояние. */
    static int packets() {
        int fail = 0;
        Guns.reset();
        Guns.noSend = true;
        Guns.myEid = 77;
        Guns.onFx(ByteBuffer.allocate(6).put((byte) 1).putInt(77).put((byte) 0).array());
        Guns.onFx(ByteBuffer.allocate(6).put((byte) 1).putInt(12).put((byte) 0).array());
        boolean shot = Guns.shotNs != 0 && Guns.shots.containsKey(12) && !Guns.shots.containsKey(77);
        Guns.onFx(bullet(12, 501, 0, 64, 0, 25, 64, 0, 0));
        Guns.onFx(bullet(12, 501, 25, 64, 0, 50, 63.9, 0, 1 | 4));
        Guns.Bullet b = Guns.bullets.get(501);
        boolean bul = b != null && b.pts.size() == 3 && b.ended && (b.flags & 4) != 0 && Math.abs(b.pts.get(2)[0] - 50) < 1e-9 && Math.abs(b.pts.get(1)[1] - 64) < 1e-9;
        Guns.onFx(ByteBuffer.allocate(8).put((byte) 3).put((byte) 1).put((byte) 2).putInt(2600).put((byte) 1).array());
        boolean st = Guns.mode == 1 && Guns.reload == 2 && Guns.reloadTotalMs == 2600 && Guns.aimServer && Guns.reloadProgress() >= 0;
        Guns.onFx(new byte[] {4, 1, 0});
        boolean hit = Guns.hitNs != 0 && Guns.hitHead && !Guns.hitKill && "headshot".equals(Guns.pendingSound);
        Guns.onFx(new byte[] {5});
        boolean dry = Guns.dryNs != 0;
        Guns.onFx(new byte[] {9});
        p("поддельные GunFx: SHOT свой/чужой " + shot + ", BULLET 2 отрезка (конец, в блок) " + bul + ", STATE semi/пустая 2600 мс/прицел " + st
                + ", HIT в голову " + hit + ", DRY " + dry + ", неизвестный тип отброшен " + (Guns.nBad == 1)
                + (shot && bul && st && hit && dry ? " — верно" : " — НЕВЕРНО"));
        if (!shot || !bul || !st || !hit || !dry) fail++;
        Guns.send(Guns.RELOAD);
        p("отправка MC189|Gun: последнее действие " + Guns.lastSent + " (2 — перезарядка)");
        if (Guns.lastSent != 2) fail++;
        Guns.reset();
        Guns.pendingSound = null;
        return fail;
    }

    static byte[] bullet(int eid, int id, double x0, double y0, double z0, double x1, double y1, double z1, int fl) {
        return ByteBuffer.allocate(58).put((byte) 2).putInt(eid).putInt(id).putDouble(x0).putDouble(y0).putDouble(z0)
                .putDouble(x1).putDouble(y1).putDouble(z1).put((byte) fl).array();
    }

    /** Картинки (без OptiFine): контекст общий с картинкой предметов (атлас, шрифт, TextureManager). */
    static Boolean shot(ClassLoader lcl, Object pbuffer, Object[] r, Object fr, Object res) {
        if (r == null || r.length < 3 || fr == null) return null;
        try {
            Class<?> t = t(lcl);
            p("менеджер ресурсов игры: " + t.getMethod("viaManager", Object.class, String.class).invoke(null, res, "sounds.json"));
            final int W = 640, H = 360, N = 4;
            new org.lwjgl.opengl.Pbuffer(W * 2, H * 2, new org.lwjgl.opengl.PixelFormat(8, 24, 0), (org.lwjgl.opengl.Drawable) pbuffer).makeCurrent();
            // трассер чужой пули мимо камеры: отрезок за тик, голова — на середине
            Guns.reset();
            Guns.myEid = 1;
            Guns.onFx(bullet(5, 900, 0.7, -0.35, -1.5, 2.2, 0.1, -16, 0));
            long t0 = Guns.bullets.get(900).at.get(1);
            t.getField("tracerAt").setLong(null, t0 + 50_000_000L - 15_000_000L);
            Method fp = t.getMethod("fp", Object.class, Object.class, int.class, int.class, int.class, int.class);
            File out1 = new File(net.minecraft.launchwrapper.Launch.minecraftHome, "gun-fp-test.png");
            int[] modelPx = new int[N];
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(W * 2, H * 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int i = 0; i < N; i++) {
                fp.invoke(null, r[2], fr, 0, W, H, i);
                read(img, W, H, (i % 2) * W, (i / 2) * H);
                modelPx[i] = notBg(img, (i % 2) * W, (i / 2) * H, W, H);
            }
            double[] eye = (double[]) t.getField("lastEye").get(null);
            javax.imageio.ImageIO.write(img, "png", out1);
            int tr = Class.forName("Mc189Gun", true, lcl).getField("nTracers").getInt(null);
            boolean fpOk = modelPx[0] > W * H / 50 && modelPx[1] > W * H / 50 && eye != null && tr > 0;
            p("1-е лицо → " + out1 + ": точек не фона (покой/прицел/перезарядка/выстрел) " + java.util.Arrays.toString(modelPx)
                    + ", дуло в пространстве глаза " + (eye == null ? "НЕТ" : String.format(java.util.Locale.ROOT, "(%.2f, %.2f, %.2f)", eye[0], eye[1], eye[2]))
                    + ", трассеров " + tr + (fpOk ? " — нарисовано" : " — НЕВЕРНО"));
            // отладка: сборка 1-го лица сбоку и сверху (покой и перезарядка) — game/gun-rig-test.png
            Method rig = t.getMethod("rig", Object.class, int.class, int.class, float.class, int.class);
            java.awt.image.BufferedImage img3 = new java.awt.image.BufferedImage(W * 2, H * 2, java.awt.image.BufferedImage.TYPE_INT_RGB);
            float[] ry = {90, 90, 30, 160};
            int[] rs = {0, 2, 0, 0};
            for (int i = 0; i < 4; i++) {
                rig.invoke(null, r[2], W, H, ry[i], rs[i]);
                read(img3, W, H, (i % 2) * W, (i / 2) * H);
            }
            javax.imageio.ImageIO.write(img3, "png", new File(net.minecraft.launchwrapper.Launch.minecraftHome, "gun-rig-test.png"));
            Guns.reset();
            // 3-е лицо
            Method tp = t.getMethod("tp", Object.class, int.class, int.class, int.class, float.class, boolean.class);
            java.awt.image.BufferedImage img2 = new java.awt.image.BufferedImage(W * 2, H, java.awt.image.BufferedImage.TYPE_INT_RGB);
            int[] px = new int[2];
            float[] yaws = {-90, 35};
            for (int i = 0; i < 2; i++) {
                tp.invoke(null, r[2], 0, W, H, yaws[i], i == 1);
                read(img2, W, H, i * W, 0);
                px[i] = notBg(img2, i * W, 0, W, H);
            }
            File out2 = new File(net.minecraft.launchwrapper.Launch.minecraftHome, "gun-3p-test.png");
            javax.imageio.ImageIO.write(img2, "png", out2);
            boolean tpOk = px[0] > 2000 && px[1] > 2000;
            p("3-е лицо → " + out2 + ": точек не фона (сбоку/спереди) " + px[0] + "/" + px[1] + (tpOk ? " — нарисовано" : " — НЕВЕРНО"));
            return fpOk && tpOk;
        } catch (Throwable e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            p("картинки не сделать: " + c);
            c.printStackTrace(System.out);
            return Boolean.FALSE;
        }
    }

    /**
     * 3-е лицо НАСТОЯЩИМ путём (с OptiFine — его классы): RenderManager → RenderPlayer игрока с АК в руке, вид спереди,
     * сзади, сбоку (свой, тонкие руки) и чужой (широкие) → game/gun-3p-real[-of]-*.png; руки должны быть подняты.
     */
    static int real(ClassLoader lcl) {
        boolean of;
        try {
            Class.forName("Config", false, lcl);
            of = true;
        } catch (ClassNotFoundException e) {
            of = false;
        }
        String tag = of ? "-of" : "";
        try {
            final int W = 480, H = 480;
            new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null).makeCurrent();
            Class<?> mcc = Class.forName("ave", true, lcl);
            java.lang.reflect.Field inst = mcc.getDeclaredField("S"), settings = mcc.getDeclaredField("t");
            inst.setAccessible(true);
            settings.setAccessible(true);
            if (inst.get(null) == null) {
                Class<?> uc = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object mc = uc.getMethod("allocateInstance", Class.class).invoke(uf.get(null), mcc);
                settings.set(mc, Class.forName("avh", true, lcl).getConstructor().newInstance());
                inst.set(null, mc);
            }
            try {
                java.lang.reflect.Field gs = Class.forName("Config", true, lcl).getDeclaredField("gameSettings");
                gs.setAccessible(true);
                if (gs.get(null) == null) gs.set(null, settings.get(inst.get(null)));
                java.lang.reflect.Field cm = Class.forName("Config", true, lcl).getDeclaredField("minecraft");
                cm.setAccessible(true);
                if (cm.get(null) == null) cm.set(null, inst.get(null));
            } catch (ClassNotFoundException noOptiFine) {
            }
            Class<?> ms = Class.forName("bny", true, lcl), rmc = Class.forName("bnn", true, lcl), pack = Class.forName("bna", true, lcl);
            Object res = rmc.getConstructor(ms).newInstance(ms.getConstructor().newInstance());
            Method add = rmc.getMethod("a", Class.forName("bnk", false, lcl));
            Object defPack = pack.getConstructor(Map.class).newInstance(new java.util.HashMap<String, File>());
            add.invoke(res, defPack);
            add.invoke(res, Items.pack());
            add.invoke(res, Guns.pack());
            java.lang.reflect.Field fRm = mcc.getDeclaredField("ay"); // OptiFine берёт ресурсы через Minecraft.getResourceManager()
            fRm.setAccessible(true);
            fRm.set(inst.get(null), res);
            java.lang.reflect.Field fRep = mcc.getDeclaredField("aC"); // и список ресурс-паков (пустой)
            fRep.setAccessible(true);
            if (fRep.get(inst.get(null)) == null) {
                File rp = new File(net.minecraft.launchwrapper.Launch.minecraftHome, "mc189-cache" + File.separator + "rp-verify");
                fRep.set(inst.get(null), Class.forName("bnm", true, lcl).getConstructor(File.class, File.class, Class.forName("bnk", false, lcl), ms,
                        Class.forName("avh", false, lcl)).newInstance(rp, rp, defPack, ms.getConstructor().newInstance(), settings.get(inst.get(null))));
            }
            Class<?> t = Class.forName("Mc189GunReal", true, lcl);
            Object[] r = (Object[]) t.getMethod("renderer", Object.class).invoke(null, res);
            Object fr = Verify.newFont(lcl, res);
            String[] views = {"front", "back", "side", "other"};
            float[] yaw = {0, 180, 90, 30};
            int fail = 0;
            // свой — тонкие руки, чужой — широкие
            p("настоящий путь" + (of ? " (OptiFine)" : "") + ": " + t.getMethod("setup", Object.class, Object.class, Object.class, Object.class, boolean.class)
                    .invoke(null, res, r[2], r[0], fr, true));
            for (int i = 0; i < views.length; i++) {
                t.getMethod("frame", Object.class, int.class, int.class, float.class, boolean.class, float.class)
                        .invoke(null, fr, W, H, yaw[i], i == 3, i == 2 ? 20f : 0f);
                String last = (String) t.getField("last").get(null);
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_RGB);
                read(img, W, H, 0, 0);
                File out = new File(net.minecraft.launchwrapper.Launch.minecraftHome, "gun-3p-real" + tag + "-" + views[i] + ".png");
                javax.imageio.ImageIO.write(img, "png", out);
                // руки подняты (X около −π/2 ± наклон головы), модель в руке нарисована
                java.util.regex.Matcher mm = java.util.regex.Pattern.compile("правая рука X (-?[0-9.]+).*левая X (-?[0-9.]+).*модель в руке ([0-9]+).*правая ([0-9.]+) px, левая ([0-9.]+) px").matcher(last);
                boolean ok = mm.find() && Math.abs(Double.parseDouble(mm.group(1)) + 1.57) < 0.6 && Math.abs(Double.parseDouble(mm.group(2)) + 1.57) < 0.6
                        && Integer.parseInt(mm.group(3)) > 0 && Double.parseDouble(mm.group(4)) < 1.5 && Double.parseDouble(mm.group(5)) < 6;
                p("doRender " + views[i] + (i == 3 ? " (чужой, широкие руки)" : " (свой, тонкие руки)") + ": " + last + " → " + out.getName()
                        + (ok ? " — руки подняты, АК в обеих руках" : " — НЕВЕРНО"));
                if (!ok) fail++;
            }
            fail += paint(t, res, r, fr, of);
            Guns.model.resetLists(); // списки остались в этом контексте — дальше картинки в другом
            return fail;
        } catch (Throwable e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            p("настоящий путь 3-го лица не прошёл: " + c);
            if (Guns.model != null) Guns.model.resetLists();
            c.printStackTrace(System.out);
            return 1;
        }
    }

    /**
     * Раскраска «Хамелеона» по своему персонажу в мире: настоящий RenderPlayer рисует маленького игрока с текстурой-
     * разметкой; номер пикселя, который виден на экране, должен совпасть с тем, что выбирает мышь (Cam.pickBody).
     */
    static int paint(Class<?> t, Object res, Object[] r, Object fr, boolean of) {
        try {
            t.getMethod("setup", Object.class, Object.class, Object.class, Object.class, boolean.class).invoke(null, res, r[2], r[0], fr, false);
            java.awt.image.BufferedImage ids = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < 4096; i++) if (Paint.paintable(i)) ids.setRGB(i % 64, i / 64, 0xFF000000 | (i % 64 * 4 + 2) << 16 | (i / 64 * 4 + 2) << 8 | 128);
            Scale.local = t.getMethod("self").invoke(null);
            Scale.byName.put("guntest", 0.35f);
            Cam.paint = true;
            float[][] v = {{180, 12, 0, 0}, {0, 0, 0, 0}, {120, 30, 40, 25}, {250, -20, 300, -40}, {90, 60, 10, 10}, {200, -60, 0, 60}};
            int all = 0, good = 0, seen = 0, W2 = 480, H2 = 360, flush = 0;
            for (int vi = 0; vi < v.length * 6; vi++) { // последние — снова обычная, после калачика
                float[] q = v[vi % v.length];
                Pose.set("guntest", vi / v.length % 5, q[2]); // обычная и четыре позы
                int[] out = (int[]) t.getMethod("paintFrame", Object.class, Object.class, java.awt.image.BufferedImage.class, int.class, int.class, float.class,
                        float.class, float.class, float.class, int.class).invoke(null, r[2], fr, ids, W2, H2, q[0], q[1], q[2], q[3], 2);
                if (vi % v.length == 2 && !of) {
                    java.awt.image.BufferedImage shot = new java.awt.image.BufferedImage(W2, H2, java.awt.image.BufferedImage.TYPE_INT_RGB);
                    read(shot, W2, H2, 0, 0);
                    javax.imageio.ImageIO.write(shot, "png", new File(net.minecraft.launchwrapper.Launch.minecraftHome, "pose-" + vi / v.length + ".png"));
                }
                if (vi % v.length == 0 && vi / v.length % 5 > 0) flush += flush(vi / v.length % 5, q[0], q[1]);
                int cw = W2 / 2, ch = H2 / 2;
                for (int y = 1; y < ch - 1; y++)
                    for (int x = 1; x < cw - 1; x++) {
                        int real = out[y * cw + x], mine = Cam.pickBody(x * 2, y * 2, W2, H2);
                        if (real < 0 && mine < 0) continue;
                        all++;
                        if (real >= 0) seen++;
                        if (real == mine) good++;
                    }
            }
            Pose.reset();
            // мини-игра: белый игрок затенён, как блоки: верх 255, перед 204 (юг), бок 153 (восток/запад)
            java.awt.image.BufferedImage white = new java.awt.image.BufferedImage(64, 64, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < 4096; i++) if (Paint.paintable(i)) white.setRGB(i % 64, i / 64, 0xFFFFFFFF);
            Arena.on = true;
            t.getMethod("paintFrame", Object.class, Object.class, java.awt.image.BufferedImage.class, int.class, int.class, float.class,
                    float.class, float.class, float.class, int.class).invoke(null, r[2], fr, white, W2, H2, 140f, 30f, 0f, 0f, 2);
            Arena.on = false;
            java.nio.ByteBuffer sb = org.lwjgl.BufferUtils.createByteBuffer(W2 * H2 * 4);
            org.lwjgl.opengl.GL11.glReadPixels(0, 0, W2, H2, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, sb);
            int top = 0, front = 0, side = 0, prog = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL20.GL_CURRENT_PROGRAM);
            for (int i = 0; i < W2 * H2; i++) {
                int c = sb.get(i * 4 + 1) & 255;
                if (c > 252) top++;
                else if (Math.abs(c - 204) < 3) front++;
                else if (Math.abs(c - 153) < 3) side++;
            }
            boolean shade = ArenaShade.prog > 0 && prog == 0 && top > 300 && front > 1000 && side > 300;
            p("тени игрока как у блоков" + (of ? " (OptiFine)" : "") + ": верх " + top + ", перед " + front + ", бок " + side + " точек" + (shade ? " — верно" : " — НЕВЕРНО"));
            boolean ok = seen > 5000 && good > all * 0.98;
            p("раскраска по персонажу в мире" + (of ? " (OptiFine)" : "") + ": точек " + all + ", попали в свой пиксель " + good + (ok ? " — верно" : " — НЕВЕРНО"));
            boolean moves = moves(t);
            boolean fits = flush == 4 && fits();
            p("позы вплотную к полу и стенам: " + flush + " из 4" + (fits ? " — верно" : " — НЕВЕРНО"));
            return ok && shade && fits && moves ? 0 : 1;
        } catch (Throwable e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            p("раскраска по персонажу в мире — ОШИБКА " + c);
            c.printStackTrace(System.out);
            return 1;
        } finally {
            Cam.paint = Arena.on = false;
            Pose.reset();
            Scale.local = null;
            Scale.byName.remove("guntest");
        }
    }

    /** Фигура в позе (тело к +z): низ на полу, по бокам достаёт ровно до Pose.HALF. */
    static int flush(int pose, float camYaw, float camPitch) {
        double[] cam = Cam.mul(Cam.mul(Cam.mul(Cam.move(0, 0, -1.2f), Cam.turn(Math.toRadians(camPitch), 0)), Cam.turn(Math.toRadians(camYaw + 180), 1)), Cam.move(0, -0.31f, 0));
        double[] inv = Cam.inverse(cam), lo = {9, 9, 9}, hi = {-9, -9, -9};
        for (int i = pose == Pose.CURL ? 1 : 0; i < 6; i++) {
            double[] m = Cam.mul(inv, Cam.partMatrix(Cam.parts[i]));
            int[] b = Paint.BOX[i], c = Cam.CORNER[i];
            for (int k = 0; k < 8; k++) {
                double[] w = Cam.apply(m, c[0] + (k & 1) * b[2], c[1] + (k >> 1 & 1) * b[3], c[2] + (k >> 2 & 1) * b[4], 1);
                for (int a = 0; a < 3; a++) {
                    lo[a] = Math.min(lo[a], w[a]);
                    hi[a] = Math.max(hi[a], w[a]);
                }
            }
        }
        double u = Pose.PX * 0.35, hx = Pose.HALF[pose][0] * u, hz = Pose.HALF[pose][1] * u, e = 0.003;
        boolean ok = Math.abs(lo[1]) < e && Math.abs(hi[1] - Pose.HIGH[pose] * u) < 0.02 && Math.abs(lo[0] + hx) < e && Math.abs(hi[0] - hx) < e
                && Math.abs(lo[2] + hz) < e && Math.abs(hi[2] - hz) < e;
        if (!ok) p("поза " + pose + ": x " + lo[0] + ".." + hi[0] + " (ждали ±" + hx + "), y " + lo[1] + ".." + hi[1] + ", z " + lo[2] + ".." + hi[2] + " (ждали ±" + hz + ")");
        return ok ? 1 : 0;
    }

    /** Настоящая физика игры (Entity.moveEntity): от стены, к которой прижался, в неё не пройти; прилипание; двойной прыжок. */
    static boolean moves(Class<?> t) throws Exception {
        try {
            Cam.paint = false;
            Arena.on = Paint.allowed = true;
            String r = (String) t.getMethod("moves", Runnable.class, java.util.function.IntConsumer.class).invoke(null, new Runnable() {
                public void run() {
                    Scale.pump();
                    Pose.pump();
                }
            }, (java.util.function.IntConsumer) pose -> Pose.set("guntest", pose % 10, pose / 10 * 37f));
            p("стены, прилипание, двойной прыжок: " + r);
            return r.endsWith("верно");
        } finally {
            Arena.on = Paint.allowed = false;
            Pose.reset();
        }
    }

    /** Pose.fit: к стене, от стены, угол, щель, далеко. */
    static boolean fits() {
        java.util.List<double[]> w = new java.util.ArrayList<double[]>();
        w.add(new double[] {1, 0, 2, 1});
        double[] a = Pose.fit(w, 0.9, 0.5, 0.164, 0.082, 0.082), b = Pose.fit(w, 0.75, 0.5, 0.164, 0.082, 0.082), c = Pose.fit(w, 0.3, 0.5, 0.164, 0.082, 0.082);
        boolean ok = a != null && Math.abs(a[0] - 0.835) < 1e-6 && a[2] == 2 && b != null && Math.abs(b[0] - 0.835) < 1e-6 && c != null && c[2] == 0 && c[0] == 0.3;
        w.add(new double[] {0, 1, 1, 2}); // угол: лёжа вдоль z
        double[] d = Pose.fit(w, 0.91, 0.91, 0.164, 0.328, 0.082);
        ok &= d != null && Math.abs(d[0] - 0.835) < 1e-6 && Math.abs(d[1] - 0.671) < 1e-6 && d[2] == 10;
        w.add(new double[] {0, 0, 0.7, 1}); // щель уже фигуры
        ok &= Pose.fit(w, 0.85, 0.5, 0.164, 0.082, 0.082) == null;
        return ok;
    }

    static void read(java.awt.image.BufferedImage img, int W, int H, int ox, int oy) {
        java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
        org.lwjgl.opengl.GL11.glReadPixels(0, 0, W, H, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int o = ((H - 1 - y) * W + x) * 4;
                img.setRGB(ox + x, oy + y, (buf.get(o) & 255) << 16 | (buf.get(o + 1) & 255) << 8 | (buf.get(o + 2) & 255));
            }
    }

    /** точек не цвета неба/земли */
    static int notBg(java.awt.image.BufferedImage img, int ox, int oy, int W, int H) {
        int n = 0;
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int c = img.getRGB(ox + x, oy + y);
                int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
                boolean sky = Math.abs(r - 140) < 6 && Math.abs(g - 184) < 6 && Math.abs(b - 242) < 6;
                boolean ground = Math.abs(r - 92) < 6 && Math.abs(g - 140) < 6 && Math.abs(b - 66) < 6;
                if (!sky && !ground) n++;
            }
        return n;
    }

    private VerifyGun() {}
}
