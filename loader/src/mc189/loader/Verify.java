package mc189.loader;

import mc189.api.ModInfo;
import net.minecraft.launchwrapper.LaunchClassLoader;

import java.io.File;
import java.net.URL;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Проверка без окна: все классы client.jar грузятся через наш загрузчик на текущей Java. */
final class Verify {
    static boolean run(LaunchClassLoader lcl, List<ModInfo> mods) throws Exception {
        File client = null;
        for (URL u : lcl.getSources()) {
            String p = u.getPath();
            if (p.endsWith("/1.8.9.jar")) client = new File(u.toURI());
        }
        if (client == null) {
            System.out.println("VERIFY: client jar не найден в classpath");
            return false;
        }
        int ok = 0, fail = 0;
        ZipFile z = new ZipFile(client);
        Enumeration<? extends ZipEntry> en = z.entries();
        while (en.hasMoreElements()) {
            String n = en.nextElement().getName();
            if (!n.endsWith(".class")) continue;
            String cls = n.substring(0, n.length() - 6).replace('/', '.');
            try {
                Class.forName(cls, false, lcl);
                ok++;
            } catch (Throwable t) {
                fail++;
                if (fail <= 15) System.out.println("VERIFY: не загрузился " + cls + ": " + t);
            }
        }
        z.close();
        System.out.println("VERIFY: классов загружено " + ok + ", ошибок " + fail);
        System.out.println("VERIFY: хук startGame вшит: " + HookTransformer.injectedGameStarted);
        System.out.println("VERIFY: хук смены кадра вшит: " + HookTransformer.injectedSwap);
        System.out.println("VERIFY: профайлер вшит: " + HookTransformer.injectedProfiler);
        System.out.println("VERIFY: вызовы отрисовки подменены: " + HookTransformer.sites());
        // свои блоки: начальная загрузка игры (как у выделенного сервера, без графики) и проверка
        try {
            Class<?> boot = Class.forName("kb", true, lcl);
            java.lang.reflect.Method reg = boot.getDeclaredMethod("c");
            reg.setAccessible(true);
            reg.invoke(null);
            Class<?> block = Class.forName("afh", false, lcl), item = Class.forName("zw", false, lcl);
            java.lang.reflect.Method byId = block.getDeclaredMethod("c", int.class), state = block.getDeclaredMethod("d", int.class);
            java.lang.reflect.Method uname = block.getDeclaredMethod("a"), toItem = item.getDeclaredMethod("a", block);
            int good = 0;
            StringBuilder bad = new StringBuilder();
            for (Blocks.Def d : Blocks.defs) {
                Object b = byId.invoke(null, d.id);
                Object st = state.invoke(null, d.id); // id | meta << 12, meta 0
                Object it = toItem.invoke(null, b);
                String n = (String) uname.invoke(b);
                if (n.equals("tile." + d.name) && st != null && it != null) good++;
                else bad.append(" ").append(d.id).append("=").append(n).append(st == null ? "/нет состояния" : "").append(it == null ? "/нет предмета" : "");
            }
            System.out.println("VERIFY: свои блоки " + good + "/" + Blocks.defs.size() + (bad.length() > 0 ? " ОШИБКИ:" + bad : " — блок, состояние и предмет на месте"));
            if (good != Blocks.defs.size()) fail++;
            // каждое состояние (meta 0..15) → вариант в blockstates/<имя>.json, и meta туда-обратно сходится
            java.lang.reflect.Method fromMeta = block.getDeclaredMethod("a", int.class), toMeta = block.getDeclaredMethod("c", Class.forName("alz", false, lcl));
            java.lang.reflect.Method props = Class.forName("alz", false, lcl).getMethod("b");
            java.lang.reflect.Method pname = Class.forName("amo", false, lcl).getMethod("a"), vname = Class.forName("amo", false, lcl).getMethod("a", Comparable.class);
            int states = 0;
            StringBuilder vbad = new StringBuilder();
            for (Blocks.Def d : Blocks.defs) {
                Object b = byId.invoke(null, d.id);
                java.io.InputStream in = lcl.getResourceAsStream("assets/minecraft/blockstates/" + d.name + ".json");
                if (in == null) { vbad.append(" ").append(d.name).append(":нет json"); continue; }
                com.google.gson.JsonObject vs = new com.google.gson.JsonParser().parse(new java.io.InputStreamReader(in, "UTF-8")).getAsJsonObject().getAsJsonObject("variants");
                in.close();
                for (int meta = 0; meta < 16; meta++) {
                    Object st = fromMeta.invoke(b, meta);
                    int back = (Integer) toMeta.invoke(b, st);
                    if (fromMeta.invoke(b, back) != st) vbad.append(" ").append(d.name).append(":meta").append(meta);
                    StringBuilder key = new StringBuilder();
                    java.util.TreeMap<String, String> sorted = new java.util.TreeMap<String, String>();
                    for (java.util.Map.Entry<?, ?> e : ((java.util.Map<?, ?>) props.invoke(st)).entrySet())
                        sorted.put((String) pname.invoke(e.getKey()), (String) vname.invoke(e.getKey(), e.getValue()));
                    for (java.util.Map.Entry<String, String> e : sorted.entrySet())
                        key.append(key.length() > 0 ? "," : "").append(e.getKey()).append("=").append(e.getValue());
                    String k = key.length() == 0 ? "normal" : key.toString();
                    if (!vs.has(k)) vbad.append(" ").append(d.name).append(":нет варианта ").append(k);
                    else states++;
                }
            }
            System.out.println("VERIFY: варианты моделей для состояний: " + states + (vbad.length() > 0 ? " ОШИБКИ:" + vbad.substring(0, Math.min(vbad.length(), 600)) : " — все на месте"));
            if (vbad.length() > 0) fail++;
            // свет блоков: таблица светящихся (для досчёта света в пришедших секциях) и поиск в секции
            try {
                char[] sec = new char[4096];
                sec[0] = (char) (89 << 4);    // светокамень
                sec[100] = (char) (169 << 4); // морской фонарь
                Tall.lightQueue.clear();
                Tall.findEmitters(sec, 0, 0, 0);
                int n = 0;
                for (boolean b : Tall.emits) if (b) n++;
                StringBuilder ours = new StringBuilder();
                for (Blocks.Def d : Blocks.defs) if (d.id < 4096 && Tall.emits[d.id] && ours.length() < 120) ours.append(" ").append(d.name);
                System.out.println("VERIFY: светящихся блоков " + n + ", в тестовой секции найдено " + Tall.lightQueue.size() + "/2; наши:" + ours);
                if (Tall.lightQueue.size() != 2) fail++;
                Tall.lightQueue.clear();
            } catch (Throwable t) {
                fail++;
                System.out.println("VERIFY: свет блоков — таблица не строится: " + t);
            }
            fail += bakeModels(lcl, byId, fromMeta, props, pname, vname);
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: свои блоки НЕ зарегистрированы: " + t);
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("VERIFY:   причина: " + c);
            for (StackTraceElement e : c.getStackTrace()) {
                if (e.toString().length() > 0) System.out.println("VERIFY:     at " + e);
                if (e.getClassName().equals("kb")) break;
            }
        }
        // проверка байткода JVM (VerifyError) у пропатченных классов: инициализируем их
        java.util.Set<String> patched = new java.util.TreeSet<String>(HookTransformer.sites().keySet());
        patched.add("ave");
        patched.add("nt");
        patched.add("bcy");
        patched.add("anm");
        patched.addAll(java.util.Arrays.asList("adm", "amy", "adv", "bff", "bdb", "bfr", "bga", "bfk", "zw", "bjh", "bnt", "pk", "bew", "avo", "bfk"));
        int verr = 0;
        for (String c : patched) {
            try {
                Class.forName(c, true, lcl);
            } catch (VerifyError e) {
                verr++;
                System.out.println("VERIFY: ОШИБКА БАЙТКОДА " + c + ": " + e);
            } catch (Throwable e) {
                // статическая инициализация без окна может падать — это не наша правка
                Throwable r = e;
                while (r.getCause() != null) r = r.getCause();
                if (r instanceof VerifyError) {
                    verr++;
                    System.out.println("VERIFY: ОШИБКА БАЙТКОДА " + c + ": " + r);
                }
            }
        }
        System.out.println("VERIFY: ошибок байткода " + verr + " из " + patched.size() + " пропатченных классов");
        fail += verr;
        if (!HookTransformer.injectedSwap || !HookTransformer.injectedProfiler) fail++;
        System.out.println("VERIFY: вставка сообщений сервера: " + HookTransformer.injectedPayload + ", облака: " + HookTransformer.injectedClouds);
        java.util.List<String> miss = Tall.resolve(lcl);
        System.out.println("VERIFY: сдвиг окна — имена " + (miss.isEmpty() ? "все на месте" : "НЕ НАЙДЕНЫ: " + miss));
        System.out.println("VERIFY: OptiFine — облака: " + (Tall.mResetClouds != null) + ", регионы: " + (Tall.mVboRegion != null));
        System.out.println("VERIFY: высокий мир — правок " + TallTransformer.applied.size() + ":");
        for (java.util.Map.Entry<String, Integer> e : new java.util.TreeMap<String, Integer>(TallTransformer.applied).entrySet())
            System.out.println("VERIFY:   " + e.getKey() + " ×" + e.getValue());
        // быстрый слой отрисовки: MethodHandle-ы собираются без ошибок
        try {
            Class.forName("mc189.loader.TallView", true, Verify.class.getClassLoader());
            System.out.println("VERIFY: TallView готов, слоёв при дальности 16/32: " + TallView.countY(16) + "/" + TallView.countY(32));
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: TallView НЕ собрался: " + t);
        }
        System.out.println("VERIFY: скины из лаунчера (методов NetworkPlayerInfo): " + HookTransformer.injectedSkins + " из 3");
        System.out.println("VERIFY: свой шрифт вшит в FontRenderer (методов): " + HookTransformer.injectedFont + " (без OptiFine 2, с ним 3)");
        if (HookTransformer.injectedFont < 2) fail++;
        if (!miss.isEmpty() || !HookTransformer.injectedPayload || !HookTransformer.injectedClouds || HookTransformer.injectedSkins != 3) fail++;
        fail += ships();
        fail += shipsV2();
        System.out.println("VERIFY: модов " + mods.size() + ", точек входа " + Hooks.MODS.size());
        System.out.println("VERIFY: трансформеров " + lcl.getTransformers().size());
        return fail == 0 && HookTransformer.injectedGameStarted;
    }

    /**
     * Модели своих блоков так, как их грузит игра (ModelBakery 1.8.9, без окна и без OpenGL): каждый вариант
     * blockstate и предмет должны испечься. Ошибки JSON новых версий видны тут, а не фиолетовыми кубами в игре.
     */
    static int bakeModels(ClassLoader lcl, java.lang.reflect.Method byId, java.lang.reflect.Method fromMeta, java.lang.reflect.Method props,
                          java.lang.reflect.Method pname, java.lang.reflect.Method vname) {
        try {
            try {
                Class.forName("Config", false, lcl);
                System.out.println("VERIFY: модели своих блоков — пропущено (с OptiFine печь модели без окна нельзя; "
                        + "запусти проверку без него: MC189-Launcher.jar --prepare-only --verify --no-optifine)");
                return 0;
            } catch (ClassNotFoundException noOptiFine) {
            }
            // загрузка текстур трогает OpenGL — невидимый контекст
            new org.lwjgl.opengl.Pbuffer(16, 16, new org.lwjgl.opengl.PixelFormat(), null).makeCurrent();
            // и спрашивает настройки у Minecraft.getMinecraft(): пустой экземпляр без конструктора + настройки по умолчанию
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
            try { // OptiFine читает настройки игры (их нет без окна) — пустые по умолчанию
                java.lang.reflect.Field gs = Class.forName("Config", true, lcl).getDeclaredField("gameSettings");
                gs.setAccessible(true);
                if (gs.get(null) == null) gs.set(null, Class.forName("avh", true, lcl).getConstructor().newInstance());
            } catch (ClassNotFoundException noOptiFine) {
            }
            Class<?> ms = Class.forName("bny", true, lcl), rm = Class.forName("bnn", true, lcl), pack = Class.forName("bna", true, lcl);
            Class<?> tm = Class.forName("bmh", true, lcl), mm = Class.forName("bou", true, lcl), bakery = Class.forName("bot", true, lcl);
            Class<?> mrl = Class.forName("bov", true, lcl), reg = Class.forName("db", true, lcl);
            Object res = rm.getConstructor(ms).newInstance(ms.getConstructor().newInstance());
            rm.getMethod("a", Class.forName("bnk", false, lcl)).invoke(res, pack.getConstructor(java.util.Map.class).newInstance(new java.util.HashMap<String, java.io.File>()));
            Object tex = tm.getConstructor(String.class).newInstance("textures");
            Object man = mm.getConstructor(tm).newInstance(tex);
            Object shapes = mm.getMethod("c").invoke(man);
            Object mb = bakery.getConstructor(Class.forName("bni", false, lcl), tm, Class.forName("bgc", false, lcl)).newInstance(res, tex, shapes);
            Object baked = bakery.getMethod("a").invoke(mb);
            java.lang.reflect.Method get = reg.getMethod("a", Object.class);
            java.lang.reflect.Constructor<?> loc = mrl.getConstructor(String.class, String.class);
            int ok = 0, all = 0;
            StringBuilder bad = new StringBuilder();
            for (Blocks.Def d : Blocks.defs) {
                Object b = byId.invoke(null, d.id);
                java.util.Set<String> keys = new java.util.TreeSet<String>();
                keys.add("inventory");
                for (int meta = 0; meta < 16; meta++) {
                    java.util.TreeMap<String, String> sorted = new java.util.TreeMap<String, String>();
                    for (java.util.Map.Entry<?, ?> e : ((java.util.Map<?, ?>) props.invoke(fromMeta.invoke(b, meta))).entrySet())
                        sorted.put((String) pname.invoke(e.getKey()), (String) vname.invoke(e.getKey(), e.getValue()));
                    StringBuilder k = new StringBuilder();
                    for (java.util.Map.Entry<String, String> e : sorted.entrySet()) k.append(k.length() > 0 ? "," : "").append(e.getKey()).append("=").append(e.getValue());
                    keys.add(k.length() == 0 ? "normal" : k.toString());
                }
                for (String k : keys) {
                    all++;
                    if (get.invoke(baked, loc.newInstance("minecraft:" + d.name, k)) != null) ok++;
                    else if (bad.length() < 600) bad.append(" ").append(d.name).append("#").append(k);
                }
            }
            System.out.println("VERIFY: модели своих блоков испеклись: " + ok + "/" + all + (bad.length() > 0 ? " НЕТ:" + bad : ""));
            // модели Blockbench: в реестре — наши запечённые, на 4 поворота и предмет
            int bbOk = 0, bbAll = 0, quads = 0, edge = 0;
            for (Blocks.Def d : Blocks.defs) {
                if (!"model".equals(d.kind)) continue;
                for (String k : new String[] {"facing=north", "facing=east", "facing=south", "facing=west", "inventory"}) {
                    bbAll++;
                    Object mdl = get.invoke(baked, loc.newInstance("minecraft:" + d.name, k));
                    if (mdl != null && mdl.getClass().getName().equals("Mc189BakedModel")) {
                        bbOk++;
                        if (k.equals("facing=north")) {
                            quads += ((java.util.List<?>) mdl.getClass().getMethod("a").invoke(mdl)).size();
                            for (Object f : Class.forName("cq", false, lcl).getEnumConstants()) {
                                int n = ((java.util.List<?>) mdl.getClass().getMethod("a", f.getClass()).invoke(mdl, f)).size();
                                quads += n;
                                edge += n;
                            }
                        }
                    }
                }
            }
            System.out.println("VERIFY: модели Blockbench в реестре: " + bbOk + "/" + bbAll + ", четырёхугольников " + quads + " (на краю клетки, прячутся за соседом: " + edge + ")");
            if (bbOk != bbAll) return 1;
            fontShot(lcl, res);
            shipShot();
            return ok == all ? 0 : 1;
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("VERIFY: модели своих блоков — проверка не прошла: " + c);
            c.printStackTrace(System.out);
            return 1;
        }
    }

    /**
     * Свой шрифт настоящим FontRenderer игры (невидимый GL-контекст): строки → PNG в папке игры (font-test.png).
     * Глазами проверить вид без запуска игры; в журнал — ширина строк (она же идёт на раскладку меню).
     */
    static void fontShot(ClassLoader lcl, Object resManager) {
        try {
            int W = 640, H = 200;
            new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 8, 0), null).makeCurrent();
            Class<?> cTm = Class.forName("bmj", true, lcl), cFr = Class.forName("avn", true, lcl), cLoc = Class.forName("jy", true, lcl);
            Class<?> cRm = Class.forName("bni", false, lcl), cGs = Class.forName("avh", true, lcl);
            // FontRenderer читает ресурсы через Minecraft.getMinecraft().getResourceManager()
            Class<?> cMc = Class.forName("ave", true, lcl);
            java.lang.reflect.Field fInst = cMc.getDeclaredField("S"), fRm = cMc.getDeclaredField("ay");
            fInst.setAccessible(true);
            fRm.setAccessible(true);
            if (fInst.get(null) != null) fRm.set(fInst.get(null), resManager);
            Object tm = cTm.getConstructor(cRm).newInstance(resManager);
            Object gs = cGs.getConstructor().newInstance();
            Object fr = cFr.getConstructor(cGs, cLoc, cTm, boolean.class).newInstance(gs, cLoc.getConstructor(String.class).newInstance("textures/font/ascii.png"), tm, false);
            cFr.getMethod("a", cRm).invoke(fr, resManager);
            java.lang.reflect.Method draw = cFr.getMethod("a", String.class, float.class, float.class, int.class, boolean.class);
            java.lang.reflect.Method width = cFr.getMethod("a", String.class);
            org.lwjgl.opengl.GL11.glViewport(0, 0, W, H);
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
            org.lwjgl.opengl.GL11.glLoadIdentity();
            org.lwjgl.opengl.GL11.glOrtho(0, W / 2.0, H / 2.0, 0, -1, 1); // масштаб интерфейса 2
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
            org.lwjgl.opengl.GL11.glLoadIdentity();
            org.lwjgl.opengl.GL11.glClearColor(0.16f, 0.17f, 0.2f, 1f);
            org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
            org.lwjgl.opengl.GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
            org.lwjgl.opengl.GL11.glAlphaFunc(org.lwjgl.opengl.GL11.GL_GREATER, 0.1f);
            String[] lines = {"Привет, мир! Hello World 123", "§eЖёлтый §cкрасный §lжирный §r§oкурсив", "Одиночная игра  Настройки  Выход", "§7Космическая железная руда (#0208)", "Unicode: ☺ ∞ — «кавычки» №5"};
            StringBuilder ws = new StringBuilder();
            for (int i = 0; i < lines.length; i++) {
                draw.invoke(fr, lines[i], 4f, 4f + i * 12f, 0xFFFFFF, true);
                ws.append(" ").append(width.invoke(fr, lines[i]));
            }
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
            org.lwjgl.opengl.GL11.glReadPixels(0, 0, W, H, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++) {
                    int o = ((H - 1 - y) * W + x) * 4;
                    img.setRGB(x, y, (buf.get(o) & 255) << 16 | (buf.get(o + 1) & 255) << 8 | (buf.get(o + 2) & 255));
                }
            java.io.File out = new java.io.File(net.minecraft.launchwrapper.Launch.minecraftHome, "font-test.png");
            javax.imageio.ImageIO.write(img, "png", out);
            System.out.println("VERIFY: шрифт: строки нарисованы → " + out + ", ширины:" + ws);
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("VERIFY: шрифт — картинку не сделать: " + c);
        }
    }

    /** Корабли: вставки в игру, сетка из ресурсов, полёт без GL (разгон, форсаж, стена, крен). */
    static int ships() {
        int fail = 0;
        String[] want = {"render", "orient", "hand", "pick", "angles", "tick", "hud", "left", "right"};
        StringBuilder miss = new StringBuilder();
        for (String w : want) if (!HookTransformer.injectedShips.containsKey(w)) miss.append(" ").append(w);
        System.out.println("VERIFY: корабли, вставки в игру: " + HookTransformer.injectedShips.size() + "/" + want.length
                + (miss.length() > 0 ? " НЕТ:" + miss : " — отрисовка, камера, рука, мышь, тик, HUD, клики"));
        if (miss.length() > 0) fail++;
        try {
            Ships.Kind k = Ships.kind("corabll");
            if (k == null || k.triangles() == 0) {
                System.out.println("VERIFY: корабли — сетка не загрузилась");
                return fail + 1;
            }
            System.out.println("VERIFY: корабль " + k.name + ": треугольников " + k.triangles() + ", клеток корпуса " + k.hull.length / 3
                    + ", скорость/форсаж " + k.speed + "/" + k.boost + ", радиус " + String.format(java.util.Locale.ROOT, "%.2f", k.radius));
            if (k.triangles() != 3328) fail++;
            // полёт без графики: мир — пол на y<0 и стена z>=300
            Pilot.Collider world = new Pilot.Collider() {
                public boolean solid(int bx, int by, int bz) {
                    return by < 0 || bz >= 300;
                }
            };
            Pilot p = new Pilot(1, k, 0, 50, 0, Quat.id());
            Pilot.Input in = new Pilot.Input();
            in.fwd = true;
            for (int i = 0; i < 80; i++) p.tick(in, world);
            double v1 = p.speed();
            in.sprint = true;
            for (int i = 0; i < 80; i++) p.tick(in, world);
            double v2 = p.speed(), z2 = p.z;
            System.out.println("VERIFY: полёт: W 4 с → " + String.format(java.util.Locale.ROOT, "%.1f", v1) + " б/с (цель 30), Ctrl+W ещё 4 с → "
                    + String.format(java.util.Locale.ROOT, "%.1f", v2) + " б/с (цель 50), z " + String.format(java.util.Locale.ROOT, "%.0f", z2));
            if (Math.abs(v1 - 30) > 0.5 || Math.abs(v2 - 50) > 0.5) fail++;
            for (int i = 0; i < 200; i++) p.tick(in, world);
            double reach = p.z + k.half[2];
            System.out.println("VERIFY: полёт: стена на z=300 → корабль остановился на z " + String.format(java.util.Locale.ROOT, "%.1f", p.z) + ", скорость "
                    + String.format(java.util.Locale.ROOT, "%.1f", p.speed()) + (p.z < 300 ? " — не прошёл" : " — ПРОШЁЛ СКВОЗЬ СТЕНУ"));
            if (p.z >= 300 || !(p.z > 250)) fail++;
            Pilot r = new Pilot(2, k, 0, 50, 0, Quat.id());
            Pilot.Input ri = new Pilot.Input();
            ri.right = true;
            for (int i = 0; i < 20; i++) r.tick(ri, world); // 1 с крена вправо
            double[] up = Quat.rotate(r.q, 0, 1, 0);
            double roll = Math.toDegrees(Math.atan2(up[0], up[1]));
            System.out.println("VERIFY: полёт: D 1 с → крен " + String.format(java.util.Locale.ROOT, "%.0f", Math.abs(roll)) + "° (до 120°/с с разгоном 480°/с²)");
            if (Math.abs(roll) < 90 || Math.abs(roll) > 125) fail++;
            Pilot m = new Pilot(3, k, 0, 50, 0, Quat.id());
            for (int i = 0; i < 60; i++) {
                m.mouse(2, 0); // мышь вправо — прицел до предела 35°, нос идёт к нему
                m.tick(new Pilot.Input(), world);
            }
            double[] nose = Quat.rotate(m.q, 0, 0, 1);
            System.out.println("VERIFY: полёт: мышь вправо 3 с → нос повернул на " + String.format(java.util.Locale.ROOT, "%.0f", Math.toDegrees(Math.atan2(-nose[0], nose[2])))
                    + "° вправо, прицел " + String.format(java.util.Locale.ROOT, "%.1f", m.offYaw) + "°");
            if (!(nose[0] < -0.2)) fail++; // вправо = −X корабля
            // камера: матрица вида, которую ставит orientCamera, переводит нос корабля в −Z, верх корабля в +Y, левый борт в −X (игра смотрит по −Z)
            double[] vq = Quat.norm(new double[] {0.3, -0.5, 0.2, 0.8});
            java.nio.FloatBuffer mb = org.lwjgl.BufferUtils.createFloatBuffer(16);
            Quat.matrix(Quat.conj(Quat.rot(vq, 1, 180)), mb);
            double[][] dirs = {{0, 0, 1}, {0, 1, 0}, {1, 0, 0}};
            double[][] want2 = {{0, 0, -1}, {0, 1, 0}, {-1, 0, 0}};
            double err = 0;
            for (int i = 0; i < 3; i++) {
                double[] w = Quat.rotate(vq, dirs[i][0], dirs[i][1], dirs[i][2]);
                for (int r2 = 0; r2 < 3; r2++) {
                    double c = mb.get(r2) * w[0] + mb.get(4 + r2) * w[1] + mb.get(8 + r2) * w[2]; // столбцы GL
                    err = Math.max(err, Math.abs(c - want2[i][r2]));
                }
            }
            System.out.println("VERIFY: матрица камеры корабля: нос→−Z, верх→+Y, борт→−X, погрешность " + String.format(java.util.Locale.ROOT, "%.1e", err));
            if (err > 1e-5) fail++;
            double[] box = {3.522, 1.284, 6.613};
            double t = Ships.rayBox(0, 50, -20, 0, 0, 1, new double[] {0, 50, 0}, Quat.id(), box);
            System.out.println("VERIFY: луч в коробку корабля: вход на " + String.format(java.util.Locale.ROOT, "%.2f", t) + " (ждём 13.39)");
            if (Math.abs(t - 13.387) > 0.01 || Ships.rayBox(0, 60, -20, 0, 0, 1, new double[] {0, 50, 0}, Quat.id(), box) >= 0) fail++;
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: корабли — ошибка: " + t);
            t.printStackTrace(System.out);
        }
        return fail;
    }

    // ---------- корабли v2 (docs/SHIPS-V2.md): разбор, автопилот, проекция меток ----------

    static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    /** Строка протокола: varint-длина + UTF-8 (как Buf::string сервера). */
    static void putStr(java.io.ByteArrayOutputStream o, String s) throws Exception {
        byte[] b = s.getBytes("UTF-8");
        int v = b.length;
        while ((v & ~0x7F) != 0) {
            o.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        o.write(v);
        o.write(b);
    }

    static void putMark(java.io.ByteArrayOutputStream o, String id, String name, double x, double y, double z, float r, int color, int kind) throws Exception {
        putStr(o, id);
        putStr(o, name);
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(33);
        b.putDouble(x).putDouble(y).putDouble(z).putFloat(r).putInt(color).put((byte) kind);
        o.write(b.array());
    }

    static int shipsV2() {
        int fail = 0;
        Pilot keep = Ships.pilot;
        try {
            Ships.Kind k = Ships.kind("corabll");
            Nav.reset();
            // STATS: 7 × f32 (двигатель II, щит II, варп II)
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(1 + 28);
            b.put((byte) 6).putFloat(38).putFloat(62).putFloat(1.1f).putFloat(400).putFloat(200).putFloat(4).putFloat(40);
            Pilot p = new Pilot(7, k, 0, 50, 0, Quat.id());
            Ships.pilot = p;
            Ships.onPayload(b.array());
            double[] st = Nav.stats;
            boolean okStats = st != null && st[0] == 38 && st[1] == 62 && Math.abs(st[2] - 1.1) < 1e-6 && st[3] == 400 && st[4] == 200
                    && st[5] == 4 && st[6] == 40 && p.topSpeed == 38 && p.topBoost == 62 && Math.abs(p.turnMul - 1.1) < 1e-6;
            System.out.println("VERIFY: v2 STATS: скорость/форсаж/поворот пилота " + p.topSpeed + "/" + p.topBoost + "/" + fmt(p.turnMul)
                    + ", корпус " + (st == null ? "?" : st[3] + ", щит " + st[4] + ", варп " + st[5] + "/" + st[6]) + (okStats ? " — верно" : " — НЕВЕРНО"));
            if (!okStats) fail++;
            // STATUS: f32 hull, f32 shield, f32 warp_left, u8 бой
            b = java.nio.ByteBuffer.allocate(1 + 13);
            b.put((byte) 7).putFloat(350).putFloat(0).putFloat(12.5f).put((byte) 1);
            Ships.onPayload(b.array());
            String w1 = Nav.warpLine();
            b = java.nio.ByteBuffer.allocate(1 + 13);
            b.put((byte) 7).putFloat(350).putFloat(37).putFloat(12.5f).put((byte) 0);
            Ships.onPayload(b.array());
            String w2 = Nav.warpLine();
            boolean okStatus = Nav.hasStatus && Nav.hull == 350 && Nav.shield == 37 && !Nav.inCombat && Math.abs(Nav.warpLeft - 12.5) < 1e-6
                    && w1.equals("Варп: в бою") && w2.equals("Варп: 13 с");
            System.out.println("VERIFY: v2 STATUS: корпус " + Nav.hull + ", щит " + Nav.shield + ", «" + w1 + "» → «" + w2 + "»" + (okStatus ? " — верно" : " — НЕВЕРНО"));
            if (!okStatus) fail++;
            // MARKS: u16 n, n × (string id, string название, f64 x,y,z, f32 радиус, i32 цвет, u8 вид)
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            o.write(11);
            o.write(0);
            o.write(4);
            putMark(o, "sun", "Солнце", -20000, 400, 15000, 1200, 0xFFD040, 0);
            putMark(o, "planet0", "Зелёная", -200, 50, -900, 150, 0x40C040, 1);
            putMark(o, "hub", "Станция", 350, 120, 480, 0, 0xFFFFFF, 2);
            putMark(o, "ship5", "Мой корабль 5", 1e6, -3.5, 2.25, 0, 0x80C0FF, 3);
            Ships.onPayload(o.toByteArray());
            java.util.List<Nav.Mark> ms = Nav.marks;
            Nav.Mark m1 = ms.size() == 4 ? ms.get(1) : null, m3 = ms.size() == 4 ? ms.get(3) : null;
            boolean okMarks = m1 != null && m1.id.equals("planet0") && m1.name.equals("Зелёная") && m1.x == -200 && m1.z == -900 && m1.radius == 150
                    && m1.color == 0x40C040 && m1.kind == 1 && m3.id.equals("ship5") && m3.name.equals("Мой корабль 5") && m3.x == 1e6 && m3.y == -3.5
                    && m3.z == 2.25 && m3.kind == 3 && ms.get(0).kind == 0 && ms.get(2).radius == 0;
            System.out.println("VERIFY: v2 MARKS: меток " + ms.size() + (m1 != null ? ", [1] " + m1.id + " «" + m1.name + "» r " + m1.radius + " вид " + m1.kind
                    + ", [3] " + m3.id + " «" + m3.name + "» вид " + m3.kind : "") + (okMarks ? " — верно" : " — НЕВЕРНО"));
            if (!okMarks) fail++;
            // NAV и пакет NAV клиента
            o = new java.io.ByteArrayOutputStream();
            o.write(12);
            putStr(o, "hub");
            Ships.onPayload(o.toByteArray());
            byte[] np = Nav.navPacket("planet0");
            boolean okNav = "hub".equals(Nav.navId) && Nav.target() == ms.get(2) && np.length == 9 && np[0] == 5 && np[1] == 7 && np[2] == 'p';
            System.out.println("VERIFY: v2 NAV: цель «" + Nav.navId + "», пакет NAV клиента " + np.length + " байт" + (okNav ? " — верно" : " — НЕВЕРНО"));
            if (!okNav) fail++;
            // автопилот: станция (стоп 60) впереди-сбоку и планета за спиной (стоп радиус+300), ≤ 30 с модельного времени
            Pilot.Collider empty = new Pilot.Collider() {
                public boolean solid(int bx, int by, int bz) {
                    return false;
                }
            };
            String[] goals = {"hub", "planet0"};
            for (String g : goals) {
                Nav.navId = g;
                Nav.Mark t = Nav.target();
                Pilot a = new Pilot(8, k, 0, 50, 0, Quat.id());
                a.apply(38, 62, 1.1);
                a.auto = true;
                int arrived = -1;
                String said = null;
                for (int i = 0; i < 600; i++) {
                    Pilot.Input in = new Pilot.Input();
                    String sm = Nav.autoTick(a, in);
                    if (sm != null && said == null) said = sm;
                    if (!a.auto && arrived < 0) arrived = i;
                    a.tick(in, empty);
                }
                double d = Math.sqrt(Ships.sq(t.x - a.x) + Ships.sq(t.y - a.y) + Ships.sq(t.z - a.z)), stop = Nav.stopDist(t);
                boolean ok = arrived >= 0 && d <= stop + 1 && d >= stop - 60 && a.speed() < 3 && said != null && said.startsWith("Автопилот: прибыли");
                System.out.println("VERIFY: v2 автопилот к «" + t.name + "»: выключился на " + (arrived < 0 ? "—" : fmt(arrived / 20.0) + " с")
                        + ", через 30 с до центра " + fmt(d) + " (стоп " + fmt(stop) + "), скорость " + fmt(a.speed()) + " б/с" + (ok ? " — верно" : " — НЕВЕРНО"));
                if (!ok) fail++;
            }
            // ручное управление выключает автопилот
            Pilot a2 = new Pilot(9, k, 0, 50, 0, Quat.id());
            a2.auto = true;
            Pilot.Input wIn = new Pilot.Input();
            wIn.fwd = true;
            String off = Nav.autoTick(a2, wIn);
            boolean okOff = !a2.auto && wIn.fwd && "Автопилот выключен".equals(off) && !Nav.autoMouse(a2, 5, 0);
            Pilot a3 = new Pilot(10, k, 0, 50, 0, Quat.id());
            a3.auto = true;
            okOff &= Nav.autoMouse(a3, 0.3, 0.2) && a3.auto && !Nav.autoMouse(a3, 4, 0) && !a3.auto;
            System.out.println("VERIFY: v2 автопилот: W и движение мыши выключают его, мелкое дрожание — нет" + (okOff ? " — верно" : " — НЕВЕРНО"));
            if (!okOff) fail++;
            // WARP_CHARGE / WARP_CANCEL / WARP_JUMP
            b = java.nio.ByteBuffer.allocate(5);
            b.put((byte) 8).putFloat(4);
            Ships.onPayload(b.array());
            String wc = Nav.warpLine();
            o = new java.io.ByteArrayOutputStream();
            o.write(9);
            putStr(o, "Урон — варп сорван");
            Ships.onPayload(o.toByteArray());
            boolean cancelled = Nav.chargeNs == 0 && "Урон — варп сорван".equals(Nav.msg);
            p.vx = 1;
            p.auto = true;
            b = java.nio.ByteBuffer.allocate(1 + 24 + 16);
            b.put((byte) 10).putDouble(1234.5).putDouble(-77).putDouble(42).putFloat(0).putFloat(1).putFloat(0).putFloat(0);
            Ships.onPayload(b.array());
            boolean okWarp = wc.equals("Варп: зарядка 4 с") && cancelled && p.x == 1234.5 && p.y == -77 && p.z == 42 && p.vx == 0 && !p.auto
                    && Math.abs(Quat.rotate(p.q, 0, 0, 1)[2] + 1) < 1e-6 && Nav.flashNs != 0;
            System.out.println("VERIFY: v2 варп: «" + wc + "», отмена «" + Nav.msg + "», прыжок → " + p.x + "," + p.y + "," + p.z + " нос −Z, вспышка"
                    + (okWarp ? " — верно" : " — НЕВЕРНО"));
            if (!okWarp) fail++;
            // проекция: камера как у orientCamera (вид·Ry(π))⁻¹ + перспектива игры; точка впереди → центр экрана
            int W = 1920, H = 1080;
            double[] vq = Quat.norm(new double[] {0.3, -0.5, 0.2, 0.8});
            java.nio.FloatBuffer mb = org.lwjgl.BufferUtils.createFloatBuffer(16);
            Quat.matrix(Quat.conj(Quat.rot(vq, 1, 180)), mb);
            float[] mv = new float[16], pr = new float[16];
            mb.get(mv);
            double fy = 1 / Math.tan(Math.toRadians(70) / 2), near = 0.05, far = 4096;
            pr[0] = (float) (fy / ((double) W / H));
            pr[5] = (float) fy;
            pr[10] = (float) ((far + near) / (near - far));
            pr[11] = -1;
            pr[14] = (float) (2 * far * near / (near - far));
            double[] fw = Quat.rotate(vq, 0, 0, 1), lf = Quat.rotate(vq, 1, 0, 0);
            double[] s0 = new double[2], s1 = new double[2], s2 = new double[2];
            int c0 = Nav.project(mv, pr, fw[0] * 5000, fw[1] * 5000, fw[2] * 5000, W, H, s0);
            int c1 = Nav.project(mv, pr, fw[0] * 100 + lf[0] * 20, fw[1] * 100 + lf[1] * 20, fw[2] * 100 + lf[2] * 20, W, H, s1);
            int c2 = Nav.project(mv, pr, -fw[0] * 100 + lf[0] * 20, -fw[1] * 100 + lf[1] * 20, -fw[2] * 100 + lf[2] * 20, W, H, s2);
            boolean okProj = c0 == 0 && Math.abs(s0[0] - W / 2.0) < 0.5 && Math.abs(s0[1] - H / 2.0) < 0.5
                    && c1 == 0 && s1[0] < W / 2.0 - 50 && Math.abs(s1[1] - H / 2.0) < 1
                    && c2 == 2 && s2[0] < W * 0.1;
            System.out.println("VERIFY: v2 проекция меток: впереди → " + fmt(s0[0]) + "," + fmt(s0[1]) + " (центр " + W / 2 + "," + H / 2 + "), левее → x "
                    + fmt(s1[0]) + ", за спиной слева → край x " + fmt(s2[0]) + " код " + c2 + (okProj ? " — верно" : " — НЕВЕРНО"));
            if (!okProj) fail++;
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: корабли v2 — ошибка: " + t);
            t.printStackTrace(System.out);
        } finally {
            Ships.pilot = keep;
            Nav.reset();
        }
        return fail;
    }

    /** Корабль настоящей отрисовкой (Ships.buildGl + setup) в невидимый GL-контекст → game/ship-test.png: вид сзади-сбоку и спереди-сверху. */
    static void shipShot() {
        try {
            int W = 1000, H = 500;
            new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null).makeCurrent();
            Ships.Kind k = Ships.kind("corabll");
            org.lwjgl.opengl.GL11 gl = null;
            org.lwjgl.opengl.GL11.glClearColor(0.45f, 0.62f, 0.85f, 1f);
            org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT | org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT);
            float[][] views = {{150f, -22f}, {-35f, 38f}};
            for (int v = 0; v < 2; v++) {
                org.lwjgl.opengl.GL11.glViewport(v * W / 2, 0, W / 2, H);
                org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
                org.lwjgl.opengl.GL11.glLoadIdentity();
                double n = 0.1, tn = Math.tan(Math.toRadians(25)) * n, asp = (W / 2.0) / H;
                org.lwjgl.opengl.GL11.glFrustum(-tn * asp, tn * asp, -tn, tn, n, 200);
                org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
                org.lwjgl.opengl.GL11.glLoadIdentity();
                org.lwjgl.opengl.GL11.glPushAttrib(org.lwjgl.opengl.GL11.GL_ALL_ATTRIB_BITS);
                Ships.setup();
                org.lwjgl.opengl.GL11.glTranslatef(0, 0, -26f);
                org.lwjgl.opengl.GL11.glRotatef(views[v][1], 1, 0, 0);
                org.lwjgl.opengl.GL11.glRotatef(views[v][0], 0, 1, 0);
                Ships.LIGHT.clear();
                Ships.LIGHT.put(0.35f).put(0.85f).put(0.4f).put(0f).flip();
                org.lwjgl.opengl.GL11.glLight(org.lwjgl.opengl.GL11.GL_LIGHT0, org.lwjgl.opengl.GL11.GL_POSITION, Ships.LIGHT);
                if (k.list < 0 && !Ships.buildGl(k)) throw new IllegalStateException("не собрался display list");
                org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, k.tex);
                org.lwjgl.opengl.GL11.glCallList(k.list);
                org.lwjgl.opengl.GL11.glPopAttrib();
            }
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
            org.lwjgl.opengl.GL11.glReadPixels(0, 0, W, H, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_RGB);
            long nonBg = 0;
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++) {
                    int o = ((H - 1 - y) * W + x) * 4;
                    int rgb = (buf.get(o) & 255) << 16 | (buf.get(o + 1) & 255) << 8 | (buf.get(o + 2) & 255);
                    img.setRGB(x, y, rgb);
                    if (Math.abs((rgb >> 16 & 255) - 115) + Math.abs((rgb >> 8 & 255) - 158) + Math.abs((rgb & 255) - 217) > 30) nonBg++;
                }
            java.io.File out = new java.io.File(net.minecraft.launchwrapper.Launch.minecraftHome, "ship-test.png");
            javax.imageio.ImageIO.write(img, "png", out);
            System.out.println("VERIFY: корабль нарисован настоящей отрисовкой игры → " + out + ", пикселей корабля " + nonBg);
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("VERIFY: корабль — картинку не сделать: " + c);
            c.printStackTrace(System.out);
        }
    }
}
