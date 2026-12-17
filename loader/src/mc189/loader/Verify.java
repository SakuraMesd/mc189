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
        int ok = 0, fail = VerifyHot.run();
        HoBuild.reset();
        boolean hoOk = HoBuild.reach(4.5f) == 4.5f && HoBuild.delay(4) == 4;
        HoBuild.onPayload(new byte[] {1});
        hoOk &= HoBuild.reach(4.5f) == 100f && HoBuild.delay(4) == 0;
        HoBuild.onPayload(new byte[] {2});
        hoOk &= HoBuild.active;
        HoBuild.reset();
        if (!hoOk) fail++;
        Offhand.onPayload(new byte[] {0x13, (byte)0xec, 2, 0, 7, (byte)0x80, 0, 0, 0, 0, 0, 0, 1});
        boolean offhandOk = Offhand.available && Offhand.id == 5100 && Offhand.count == 2
                && Offhand.damage == 7 && Offhand.properties == 0x8000000000000001L;
        Offhand.onPayload(new byte[] {1}); // повреждённое сообщение не меняет состояние
        offhandOk &= Offhand.id == 5100;
        Offhand.onPayload(new byte[] {(byte)0xff, (byte)0xff});
        offhandOk &= Offhand.id == -1;
        Offhand.onOther(new byte[] {0, 0, 0, 7, 0, 1, 5, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0});
        offhandOk &= Offhand.others.containsKey(7) && Offhand.others.get(7)[1] == 5;
        Offhand.onOther(new byte[] {0, 0, 0, 7, (byte)0xff, (byte)0xff});
        offhandOk &= !Offhand.others.containsKey(7);
        System.out.println("VERIFY: протокол дополнительной руки " + (offhandOk ? "— верно" : "— ОШИБКА"));
        if (!offhandOk) fail++;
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
        if (!HookTransformer.hoReach || !HookTransformer.hoDelay || !HookTransformer.hoClip || !HookTransformer.hoPush) {
            System.out.println("VERIFY: вставки HoBuild отсутствуют");
            fail++;
        } else System.out.println("VERIFY: вставки HoBuild — верно");
        if (!HookTransformer.offhandDrawHook || !HookTransformer.offhandClickHook || !HookTransformer.offhandKeyHook) {
            System.out.println("VERIFY: вставки слота второй руки отсутствуют");
            fail++;
        } else System.out.println("VERIFY: вставки слота второй руки — верно");
        System.out.println("VERIFY: классов загружено " + ok + ", ошибок " + fail);
        System.out.println("VERIFY: хук startGame вшит: " + HookTransformer.injectedGameStarted);
        System.out.println("VERIFY: хук смены кадра вшит: " + HookTransformer.injectedSwap);
        System.out.println("VERIFY: профайлер вшит: " + HookTransformer.injectedProfiler);
        System.out.println("VERIFY: отметки времени слушателей ресурсов вшиты: " + HookTransformer.injectedReload);
        if (HookTransformer.injectedReload < 2) fail++; // оба вызова слушателей в SimpleReloadableResourceManager (docs/FAST-START.md З4)
        System.out.println("VERIFY: вызовы отрисовки подменены: " + HookTransformer.sites());
        // НПС с моделью Blockbench: вставка в RenderPlayer.doRender и разбор оснастки (docs/LOBBY.md §7)
        try {
            Class.forName("bln", false, lcl); // загрузить (вставка), без статической инициализации — без окна она падает
            String rig = "{\"v\":1,\"tex\":[\"iVBORw0KGgo=\"],\"bones\":[{\"n\":\"head\",\"p\":-1,\"o\":[0,24,0],\"r\":[0,0,0]}],"
                    + "\"tris\":[[0,0,0,0,0,0,0,1,0,0,1,0,0,1,0,1,1,0,0,1]],\"anims\":[{\"n\":\"idle\",\"loop\":1,\"len\":2,"
                    + "\"ch\":[[0,0,[[0,0,0,0,0],[1,10,0,0,1]]]]}],\"lo\":[0,0,0],\"hi\":[1,1,0]}";
            Rig r = Rig.parse(rig);
            float rx = r.pose(r.anim("idle"), 1f)[0][0];
            boolean good = HookTransformer.injectedNpc && r.triangles == 1 && r.bones.get(0).head && Math.abs(rx - 10f) < 1e-3;
            System.out.println("VERIFY: НПС-модели: вставка в RenderPlayer " + HookTransformer.injectedNpc + ", оснастка и анимация — " + (good ? "верно" : "ОШИБКА rx=" + rx));
            if (!good) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: НПС-модели — ОШИБКА " + t);
            fail++;
        }
        // анимация по клику (MC189|Model 5 PLAY): привязка запоминает её поверх обычной
        try {
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            java.io.DataOutputStream d = new java.io.DataOutputStream(o);
            String sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
            d.writeByte(3); d.writeInt(77001); d.writeByte(64); d.write(sha.getBytes("UTF-8")); d.writeFloat(1f); d.writeByte(4); d.write("idle".getBytes("UTF-8"));
            NpcModels.onPayload(null, o.toByteArray());
            o.reset();
            d.writeByte(5); d.writeInt(77001); d.writeByte(4); d.write("open".getBytes("UTF-8"));
            NpcModels.onPayload(null, o.toByteArray());
            NpcModels.Bind b = NpcModels.bound(77001);
            boolean good = b != null && "open".equals(b.once) && b.onceT0 > 0 && "idle".equals(b.anim);
            NpcModels.reset();
            System.out.println("VERIFY: анимация НПС по клику (PLAY) — " + (good ? "верно" : "ОШИБКА"));
            if (!good) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: анимация НПС по клику — ОШИБКА " + t);
            fail++;
        }
        // маленькие игроки «Хамелеона»: вставки в RenderPlayer.preRenderCallback и EntityPlayer.getEyeHeight
        try {
            Class.forName("bln", false, Items.cl()); // загрузить (вставки), без запуска статики игры
            Class.forName("wn", false, Items.cl());
            Class.forName("bew", false, Items.cl());
            Class.forName("bfk", false, Items.cl());
            Scale.onPayload("{\"name\":\"Hider\",\"scale\":0.28}".getBytes("UTF-8"));
            boolean good = Scale.hookRender && Scale.hookEye && Scale.hookPush && Scale.hookDrawn && Scale.hookOrient && Scale.hookBob && Scale.hookNear >= 5 && Math.abs(Scale.byName.get("hider") - 0.28f) < 1e-6;
            Scale.onPayload("{\"name\":\"Hider\",\"scale\":1}".getBytes("UTF-8"));
            good &= Scale.byName.isEmpty();
            System.out.println("VERIFY: маленькие игроки (вставки модели и глаз) — " + (good ? "верно" : "ОШИБКА render=" + Scale.hookRender + " eye=" + Scale.hookEye + " push=" + Scale.hookPush + " drawn=" + Scale.hookDrawn + " orient=" + Scale.hookOrient + " bob=" + Scale.hookBob + " near=" + Scale.hookNear));
            if (!good) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: маленькие игроки — ОШИБКА " + t);
            fail++;
        }
        // правила мини-игры: вставки (яркость, мягкий свет, паки, пыль; с OptiFine — ещё его свет)
        try {
            for (String c : new String[] {"ave", "bfk", "pk", "bnm", "bbj"}) Class.forName(c, false, Items.cl());
            boolean of = true;
            try {
                Class.forName("Config", false, Items.cl());
            } catch (ClassNotFoundException e) {
                of = false;
            }
            Arena.onPayload(new byte[] {1});
            boolean good = Arena.hooks.containsAll(java.util.Arrays.asList("gamma", "ao", "packs", "dust", "pose")) && (!of || Arena.hooks.contains("aoLevel") && Arena.hooks.contains("dynamic"))
                    && ArenaShade.hooked && Arena.gamma(0.2f) == 1f && !Arena.ao(true) && Arena.noDust() && Arena.packs(new java.util.ArrayList<Object>(java.util.Arrays.asList("x"))).isEmpty() && !Arena.dynamic(true);
            Arena.onPayload(new byte[] {0});
            good &= Arena.gamma(0.2f) == 0.2f && Arena.ao(true) && !Arena.noDust() && Arena.dynamic(true);
            Class.forName("Mc189Arena", false, Items.cl()).getMethod("apply", boolean.class);
            System.out.println("VERIFY: правила мини-игры (свет, паки, пыль) — " + (good ? "верно" : "ОШИБКА " + Arena.hooks));
            if (!good) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: правила мини-игры — ОШИБКА " + t);
            fail++;
        }
        // раскраска «Хамелеона» (docs/CHAMELEON-MODE.md §2): луч в модель попадает в нужный пиксель развёртки,
        // кисть не вылезает за грань, второй слой не красится
        try {
            int S = 64;
            boolean good = Paint.pick(0, 12, 0, 0) == 12 * S + 12      // лицо, середина
                    && Paint.pick(0, 12, 180, 0) == 12 * S + 28           // затылок (зеркально)
                    && Paint.pick(0, 2, 0, 0) == 26 * S + 24              // грудь
                    && Paint.pick(-6, 2, 0, 0) == 26 * S + 46             // правая рука (у смотрящего слева)
                    && Paint.pick(0, 40, 0, 0) == -1                      // над головой — мимо
                    && Paint.pick(0, 0, 0, 90) >= 0 && Paint.pick(0, 0, 0, 90) / S < 8; // сверху — верх головы
            Paint p = new Paint();
            p.canvas = Paint.base().clone();
            p.color = 0xFFFF0000;
            p.brush = 3;
            p.apply(8, 8); // угол лица: кисть 3 только по лицу
            good &= p.canvas[8 * S + 8] == 0xFFFF0000 && p.canvas[7 * S + 8] != 0xFFFF0000 && p.canvas[9 * S + 7] != 0xFFFF0000;
            good &= !Paint.paintable(2 * S + 60) && p.pending.size() == 9; // кисть «3» — 5×5, в углу лица остаётся 3×3
            p.tool = "fill";
            p.setColor(0xFF123456);
            good &= p.color == 0xFF123456 && p.hex.equals("123456") && Paint.hexOnly("#ff8800 x").equals("FF8800");
            p.hex = "F80";
            p.hexTyped(); // коротко
            good &= p.color == 0xFFFF8800;
            p.setHsv(0, 1, 1);
            good &= p.color == 0xFFFF0000;
            p.apply(20, 25); // грудь целиком
            good &= p.canvas[20 * S + 20] == 0xFFFF0000 && p.canvas[31 * S + 27] == 0xFFFF0000 && p.canvas[19 * S + 20] != 0xFFFF0000;
            System.out.println("VERIFY: раскраска (луч в модель, кисть, грань) — " + (good ? "верно" : "ОШИБКА"));
            if (!good) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: раскраска — ОШИБКА " + t);
            fail++;
        }
        // переход между режимами (docs/BRIDGE.md): разбор MC189|Transfer и класс переподключения (классы игры сходятся)
        try {
            boolean good = "cham".equals(Transfer.parse("{\"server\":\"cham\"}".getBytes("UTF-8")))
                    && Transfer.parse("{\"server\":\"../x\"}".getBytes("UTF-8")) == null
                    && Transfer.parse("мусор".getBytes("UTF-8")) == null;
            Class<?> k = Class.forName("Mc189Transfer", true, Items.cl());
            good &= k.getMethod("reconnect", String.class, int.class) != null && k.getMethod("address", Object.class) != null;
            good &= java.util.Map.class.isAssignableFrom(Class.forName("bcy", false, Items.cl()).getDeclaredField("i").getType())
                    && "Хамелеон".equals(Transfer.name("{\"server\":\"cham\",\"name\":\"Хамелеон\"}".getBytes("UTF-8"), "cham"));
            // заставка: закрывает экран, держится до мира, потом тает
            Transfer.target = "cham";
            Transfer.start = 1000;
            good &= Transfer.cover(1000) == 0 && Transfer.cover(1070) == 0.5 && Transfer.cover(5000) == 1;
            Transfer.target = null;
            Transfer.gone = 5000;
            good &= Transfer.cover(5000) == 1 && Transfer.cover(6000) == 0;
            Transfer.gone = 0;
            // телепорт: вставка после 0x08 и растворение прошлого кадра
            Class.forName("bcy", true, Items.cl());
            good &= HookTransformer.injectedPlaced && Class.forName("Mc189Tp", true, Items.cl()).getMethod("placed") != null;
            Fade.have = true;
            Fade.shotAt = System.currentTimeMillis();
            Fade.placed();
            good &= Fade.alpha(Fade.start) == 1 && Fade.alpha(Fade.start + 160) < 0.9 && Fade.alpha(Fade.start + 400) == 0;
            Fade.start = 0;
            System.out.println("VERIFY: переход между режимами (Transfer) — " + (good ? "верно" : "ОШИБКА"));
            if (!good) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: переход между режимами — ОШИБКА " + t);
            fail++;
        }
        // таблички 26.3: вставка в handleUpdateSign и разбор пакета 0x33 (мира нет — текст просто запоминается)
        try {
            ClassLoader cl = net.minecraft.launchwrapper.Launch.classLoader;
            Class.forName("bcy", true, cl);
            Class<?> cj = Class.forName("cj", true, cl), eu = Class.forName("eu", true, cl), fa = Class.forName("fa", true, cl);
            Object pos = cj.getConstructor(int.class, int.class, int.class).newInstance(5, 70, -3);
            Object lines = java.lang.reflect.Array.newInstance(eu, 4);
            String[] want = {"Привет", "", "Cadance", "4"};
            for (int i = 0; i < 4; i++) java.lang.reflect.Array.set(lines, i, fa.getConstructor(String.class).newInstance(want[i]));
            Class<?> hw = Class.forName("hw", true, cl);
            Object pkt = hw.getConstructor(Class.forName("adm", false, cl), cj, lines.getClass()).newInstance(null, pos, lines);
            Class<?> sign = Class.forName("Mc189Sign", true, cl);
            boolean took = (Boolean) sign.getMethod("update", hw).invoke(null, pkt);
            long key = (Long) cj.getMethod("g").invoke(pos);
            String[] got = (String[]) ((java.util.Map<?, ?>) sign.getDeclaredField("TEXT").get(null)).get(Long.valueOf(key));
            boolean good = HookTransformer.injectedSign && took && got != null && java.util.Arrays.equals(got, want) && SignHooks.render != null;
            SignHooks.reset();
            System.out.println("VERIFY: таблички 26.3: вставка в handleUpdateSign " + HookTransformer.injectedSign + ", текст "
                    + (got == null ? "нет" : java.util.Arrays.toString(got)) + " — " + (good ? "верно" : "ОШИБКА"));
            if (!good) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: таблички 26.3 — ОШИБКА " + (t instanceof java.lang.reflect.InvocationTargetException ? t.getCause() : t));
            if (t.getCause() != null) t.getCause().printStackTrace(System.out);
            fail++;
        }
        // звуки блоков 26.3 (make_modern_sounds.py): тип звука, пак домена mc189s, sounds.json, файлы от лаунчера
        try {
            Object snd = Class.forName("Mc189Sound", true, lcl).getConstructor(String.class).newInstance("copper");
            String br = (String) snd.getClass().getMethod("a").invoke(snd), pl = (String) snd.getClass().getMethod("b").invoke(snd);
            Object pack = Class.forName("Mc189ModernPack", true, lcl).getConstructor().newInstance();
            Class<?> cLoc = Class.forName("jy", false, lcl);
            java.lang.reflect.Constructor<?> kLoc = cLoc.getConstructor(String.class, String.class);
            boolean json = (Boolean) pack.getClass().getMethod("b", cLoc).invoke(pack, kLoc.newInstance("mc189s", "sounds.json"));
            com.google.gson.JsonObject sj = new com.google.gson.JsonParser().parse(new java.io.InputStreamReader(
                    (java.io.InputStream) pack.getClass().getMethod("a", cLoc).invoke(pack, kLoc.newInstance("mc189s", "sounds.json")), "UTF-8")).getAsJsonObject();
            com.google.gson.JsonArray cp = sj.getAsJsonObject("block.copper.place").getAsJsonArray("sounds");
            String first = cp.get(0).getAsJsonObject().get("name").getAsString();
            boolean ogg = (Boolean) pack.getClass().getMethod("b", cLoc).invoke(pack, kLoc.newInstance("mc189s", "sounds/" + first + ".ogg"));
            boolean good = br.equals("mc189s:block.copper.break") && pl.equals("mc189s:block.copper.place") && json && sj.entrySet().size() > 100;
            System.out.println("VERIFY: звуки блоков 26.3: событий " + sj.entrySet().size() + ", медь «" + pl + "», файл " + first + ".ogg " + (ogg ? "скачан" : "НЕ скачан (лаунчер ещё не качал)") + (good ? " — верно" : " — НЕВЕРНО"));
            if (!good) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: звуки блоков 26.3 — ОШИБКА " + t);
            fail++;
        }
        // проверка Mojang «запрещённых серверов» выключена: checkAddress сразу null, без DNS и скачивания списка
        try {
            Class<?> bs = Class.forName("io.netty.bootstrap.Bootstrap", true, lcl);
            java.lang.reflect.Method ca = bs.getDeclaredMethod("checkAddress", java.net.SocketAddress.class);
            ca.setAccessible(true);
            long t0 = System.nanoTime();
            Object r = ca.invoke(bs.getConstructor().newInstance(),
                    new java.net.InetSocketAddress(java.net.InetAddress.getByAddress(new byte[] {2, (byte) 152, 87, 39}), 25591));
            long ms = (System.nanoTime() - t0) / 1_000_000;
            boolean good = HookTransformer.injectedNoBlocklist && r == null && ms < 50;
            System.out.println("VERIFY: проверка запрещённых серверов Mojang (DNS при входе) выключена: " + good + ", " + ms + " мс");
            if (!good) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: проверка запрещённых серверов Mojang — ОШИБКА " + t);
            fail++;
        }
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
            fail += skyLight(lcl); // режим sao: настоящий свет неба (docs/SAO-MODE.md §3, §5)
            fail += VerifyGun.run(lcl); // оружие TACZ: вставки, домен tacz189, модель, GunFx
            fail += VerifyGun.real(lcl); // 3-е лицо настоящим путём RenderPlayer (и с OptiFine)
            fail += VerifyItems.run(lcl); // свои предметы: пакет, кэш, подсказка, скорость копания (до выпечки моделей)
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
        patched.addAll(java.util.Arrays.asList("adm", "amy", "adv", "bff", "bdb", "bfr", "bga", "bfk", "zw", "bjh", "bnt", "pk", "bew", "avo", "bfk", "wm", "yz", "ayu", "bfn", "bky", "bbj", "avh", "bnn", "bot"));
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
            // сдвиг окна: «ждёт ли кусок перестройки» — по статусу задачи (у построенного куска задача DONE остаётся в поле)
            Class<?> cTask = Class.forName("bhn", false, lcl), cStatus = Class.forName("bhn$a", false, lcl);
            Object task = cTask.getConstructor(Class.forName("bht", false, lcl), Class.forName("bhn$b", false, lcl)).newInstance(null, null);
            int s0 = ((Enum<?>) (Object) TallView.TASK_STATUS.invoke(task)).ordinal();
            cTask.getMethod("a", cStatus).invoke(task, cStatus.getEnumConstants()[TallView.DONE]);
            int s1 = ((Enum<?>) (Object) TallView.TASK_STATUS.invoke(task)).ordinal();
            boolean okStatus = s0 == 0 && s1 == TallView.DONE && cStatus.getEnumConstants().length == 4;
            System.out.println("VERIFY: сдвиг окна — статус задачи куска: новая " + s0 + ", готовая " + s1
                    + (okStatus ? " — построенные куски сохраняют геометрию" : " — НЕ ТОТ СТАТУС"));
            if (!okStatus) fail++;
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: TallView НЕ собрался: " + t);
        }
        System.out.println("VERIFY: скины из лаунчера (методов NetworkPlayerInfo): " + HookTransformer.injectedSkins + " из 3");
        System.out.println("VERIFY: Display.setResizable → Hooks (Mac + Java 9+ не падает): вызовов " + HookTransformer.injectedResizable
                + (Hooks.SKIP_RESIZABLE ? " (здесь пропускается)" : ""));
        if (HookTransformer.injectedResizable < 1) fail++;
        System.out.println("VERIFY: свой шрифт вшит в FontRenderer (методов): " + HookTransformer.injectedFont + " (без OptiFine 2, с ним 3)");
        if (HookTransformer.injectedFont < 2) fail++;
        System.out.println("VERIFY: длинные надписи кнопок игры ужимаются (мест): " + HookTransformer.injectedButton + (HookTransformer.injectedButton == 1 ? " — верно" : " — НЕВЕРНО"));
        if (HookTransformer.injectedButton != 1) fail++;
        if (!miss.isEmpty() || !HookTransformer.injectedPayload || !HookTransformer.injectedClouds || HookTransformer.injectedSkins != 3) fail++;
        fail += ships();
        fail += shipsV2();
        fail += navV2();
        if (navShotOk == Boolean.FALSE) fail++;
        fail += VerifyUi.run(lcl);
        fail += VerifyBoot.run(lcl);
        fail += VerifySplash.run();
        if (VerifyUi.shotOk == Boolean.FALSE) fail++;
        if (VerifyItems.shotOk == Boolean.FALSE) fail++;
        if (VerifyCreative.shotOk == Boolean.FALSE) fail++;
        if (VerifyGun.shotOk == Boolean.FALSE) fail++;
        fail += VerifyPlanet.run(); // планеты v3: MC189|Planet, Hi 3, небо и модель вблизи (свой Pbuffer — после всех кадров)
        if (!Quality.verify(lcl)) fail++;
        fail += VerifyZone.run(); // башни ИИ: MC189|Zone, туман и небо зоны, луч-маяк (свой Pbuffer)
        fail += VerifyDrill.run(); // бур корабля: DRILL_INFO/DRILL/BEAM, ЛКМ в корабле, луч (свой Pbuffer)
        // правка секции по отличиям (Tall.applyDiff): состояние из секции → Block.getStateById → то же состояние
        try {
            java.lang.reflect.Method byState = Class.forName("afh", false, lcl).getMethod("d", int.class);
            Class<?> cBlock = Class.forName("afh", false, lcl), cState = Class.forName("alz", false, lcl);
            java.lang.reflect.Method idOf = cBlock.getMethod("a", cBlock), blockOf = cState.getMethod("c"), metaOf = cBlock.getMethod("c", cState);
            int[][] cases = {{35, 14}, {1, 0}, {44, 3}, {159, 11}};
            StringBuilder bad = new StringBuilder();
            for (int[] c : cases) {
                Object st = byState.invoke(null, Tall.stateId(c[0] << 4 | c[1]));
                Object b = blockOf.invoke(st);
                int id = (Integer) idOf.invoke(null, b), meta = (Integer) metaOf.invoke(b, st);
                if (id != c[0] || meta != c[1]) bad.append(" ").append(c[0]).append(':').append(c[1]).append("→").append(id).append(':').append(meta);
            }
            System.out.println("VERIFY: смена блока по отличиям: красная шерсть, камень, плита, глина — " + (bad.length() == 0 ? "верно" : "НЕВЕРНО" + bad));
            if (bad.length() > 0) fail++;
        } catch (Throwable t) {
            System.out.println("VERIFY: смена блока по отличиям — ОШИБКА " + t);
            fail++;
        }
        System.out.println("VERIFY: модов " + mods.size() + ", точек входа " + Hooks.MODS.size());
        System.out.println("VERIFY: трансформеров " + lcl.getTransformers().size());
        return fail == 0 && HookTransformer.injectedGameStarted;
    }

    /** Свет неба по колонкам (SkyLight): непрозрачность из игры, флаг MC189|World, слои плоского мира, навес, листва. */
    static int skyLight(ClassLoader lcl) {
        int fail = 0;
        try {
            SkyLight.init(lcl);
            int[] o = SkyLight.opacity;
            boolean okOp = o[0] == 0 && o[1] == 255 && o[2] == 255 && o[7] == 255 && o[20] == 0 && o[18] == 1 && o[9] == 3
                    && SkyLight.mCheck != null && "SKY".equals(((Enum<?>) SkyLight.sky).name());
            System.out.println("VERIFY: свет неба — непрозрачность воздух/камень/трава/бедрок/стекло/листва/вода " + o[0] + "/" + o[1] + "/" + o[2]
                    + "/" + o[7] + "/" + o[20] + "/" + o[18] + "/" + o[9] + ", checkLightFor(" + SkyLight.sky + ")" + (okOp ? " — верно" : " — НЕВЕРНО"));
            if (!okOp) fail++;
            // флаг: 4 байта — выкл (старый сервер, космос), 8 байт с битом 0 — вкл и пересчёт пришедших, сброс при входе
            SkyLight.reset();
            SkyLight.onWorld(new byte[] {0, 0, 0, 0});
            boolean f1 = SkyLight.enabled;
            SkyLight.onWorld(new byte[] {0, 0, 0, 0, 0, 0, 0, 1});
            boolean f2 = SkyLight.enabled && SkyLight.redoAll;
            SkyLight.onWorld(new byte[] {0, 0, 0, 1, 0, 0, 0, 2});
            boolean f3 = SkyLight.enabled;
            SkyLight.onWorld(new byte[] {0, 0, 0, 0, 0, 0, 0, 1});
            SkyLight.reset();
            // лобби: бит 1 — без теней от блоков (углы не темнеют), имена таблицы яркости на месте
            SkyLight.onWorld(new byte[] {0, 0, 0, 0, 0, 0, 0, 3});
            boolean lobby = SkyLight.flat && SkyLight.enabled && !Arena.ao(true) && Arena.aoLevel(1f) == 0f
                    && Class.forName("anm", false, Items.cl()).getMethod("p").getReturnType() == float[].class
                    && Class.forName("adm", false, Items.cl()).getField("t") != null;
            SkyLight.reset();
            boolean okFlag = !f1 && f2 && !f3 && !SkyLight.enabled && lobby && !SkyLight.flat;
            System.out.println("VERIFY: свет неба — флаг MC189|World: 4 байта " + f1 + ", флаги 1 " + f2 + ", флаги 2 " + f3 + ", после сброса "
                    + SkyLight.enabled + (okFlag ? " — верно" : " — НЕВЕРНО"));
            if (!okFlag) fail++;
            // столбец: секция 0 — плоский мир (бедрок, 2 земли, трава), 1 — нет, 2 — навес из камня над x 0..7 на y 40
            // и лист над (10, 0), 3 — пустая
            char[][] data = new char[4][];
            byte[][] sky = new byte[4][];
            for (int i = 0; i < 4; i++) sky[i] = new byte[2048];
            data[0] = new char[4096];
            data[2] = new char[4096];
            data[3] = new char[4096];
            for (int c = 0; c < 256; c++) {
                data[0][c] = (char) (7 << 4);
                data[0][1 << 8 | c] = (char) (3 << 4);
                data[0][2 << 8 | c] = (char) (3 << 4);
                data[0][3 << 8 | c] = (char) (2 << 4);
                if ((c & 15) < 8) data[2][8 << 8 | c] = (char) (1 << 4);
            }
            data[2][8 << 8 | 10] = (char) (18 << 4);
            int[] h = new int[256];
            SkyLight.columns(data, sky, o, h);
            boolean top = true;
            for (byte b : sky[3]) top &= b == (byte) 0xFF;
            int open = nib(sky[2], 12, 4, 5), roof = nib(sky[2], 3, 7, 5), leaf = nib(sky[2], 10, 7, 0), grassUp = nib(sky[0], 12, 4, 5),
                    grass = nib(sky[0], 12, 3, 5), under = nib(sky[0], 3, 5, 5);
            boolean okCol = top && open == 15 && roof == 0 && leaf == 13 && grassUp == 15 && grass == 0 && under == 0
                    && h[5 << 4 | 12] == 4 && h[5 << 4 | 3] == 41 && h[10] == 41;
            System.out.println("VERIFY: свет неба — столбец: верх 15 " + top + ", открыто " + open + ", под навесом " + roof + ", под листом " + leaf
                    + ", над травой " + grassUp + ", трава " + grass + ", у земли под навесом " + under + ", высоты " + h[5 << 4 | 12] + "/" + h[5 << 4 | 3]
                    + "/" + h[10] + (okCol ? " — верно" : " — НЕВЕРНО"));
            if (!okCol) fail++;
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: свет неба — ошибка: " + t);
            t.printStackTrace(System.out);
        }
        return fail;
    }

    static int nib(byte[] s, int x, int y, int z) {
        int j = y << 8 | z << 4 | x;
        return (s[j >> 1] >> ((j & 1) << 2)) & 15;
    }

    /**
     * Модели своих блоков так, как их грузит игра (ModelBakery 1.8.9, без окна и без OpenGL): каждый вариант
     * blockstate и предмет должны испечься. Ошибки JSON новых версий видны тут, а не фиолетовыми кубами в игре.
     */
    /** Сколько граней модели берут текстуру из спрайта-заглушки (UV внутри его прямоугольника). */
    static int missingQuads(Object m, float u0, float u1, float v0, float v1) throws Exception {
        if (m == null) return 0;
        java.util.List<Object> qs = new java.util.ArrayList<Object>();
        java.util.List<?> g = (java.util.List<?>) m.getClass().getMethod("a").invoke(m);
        if (g != null) qs.addAll(g);
        for (Object f : Class.forName("cq", false, m.getClass().getClassLoader()).getEnumConstants()) {
            java.util.List<?> l = (java.util.List<?>) m.getClass().getMethod("a", f.getClass()).invoke(m, f);
            if (l != null) qs.addAll(l);
        }
        int n = 0;
        for (Object q : qs) {
            int[] d = (int[]) q.getClass().getMethod("a").invoke(q);
            float u = Float.intBitsToFloat(d[4]), v = Float.intBitsToFloat(d[5]);
            if (u >= u0 && u <= u1 && v >= v0 && v <= v1) n++;
        }
        return n;
    }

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
            Object serializer = ms.getConstructor().newInstance();
            // разборщики .mcmeta как у игры (Minecraft.<init>): texture, font, animation, pack, language — иначе текстуры
            // с .mcmeta (анимации, у 26.3 ещё и «texture») не грузятся и проверка видит ложные «missingno»
            java.lang.reflect.Method regMs = ms.getMethod("a", Class.forName("bnx", false, lcl), Class.class);
            for (String[] pr : new String[][] {{"boo", "bon"}, {"boe", "bod"}, {"bob", "boa"}, {"bok", "boj"}, {"boh", "bog"}})
                regMs.invoke(serializer, Class.forName(pr[0], true, lcl).getConstructor().newInstance(), Class.forName(pr[1], false, lcl));
            Object res = rm.getConstructor(ms).newInstance(serializer);
            rm.getMethod("a", Class.forName("bnk", false, lcl)).invoke(res, pack.getConstructor(java.util.Map.class).newInstance(new java.util.HashMap<String, java.io.File>()));
            rm.getMethod("a", Class.forName("bnk", false, lcl)).invoke(res, Items.pack()); // свои предметы (VerifyItems)
            rm.getMethod("a", Class.forName("bnk", false, lcl)).invoke(res, Guns.pack()); // домен tacz189 (VerifyGun)
            Object tex = tm.getConstructor(String.class).newInstance("textures");
            Object man = mm.getConstructor(tm).newInstance(tex);
            Object shapes = mm.getMethod("c").invoke(man);
            Object mb = bakery.getConstructor(Class.forName("bni", false, lcl), tm, Class.forName("bgc", false, lcl)).newInstance(res, tex, shapes);
            long bake0 = System.nanoTime();
            Object baked = bakery.getMethod("a").invoke(mb);
            System.out.println("VERIFY: старт — модели испечены за " + (System.nanoTime() - bake0) / 1000000 + " мс");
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
            // грани с текстурой «missingno» (фиолетово-чёрные): UV внутри спрайта-заглушки атласа. Модели предметов своих
            // блоков — поимённо, все запечённые модели игры — числом
            {
                Object missing = tex.getClass().getMethod("f").invoke(tex);
                float mu0 = (Float) missing.getClass().getMethod("e").invoke(missing), mu1 = (Float) missing.getClass().getMethod("f").invoke(missing);
                float mv0 = (Float) missing.getClass().getMethod("g").invoke(missing), mv1 = (Float) missing.getClass().getMethod("h").invoke(missing);
                StringBuilder miss = new StringBuilder();
                int nMiss = 0, nAll = 0;
                for (Blocks.Def d : Blocks.defs) {
                    Object im = get.invoke(baked, loc.newInstance("minecraft:" + d.name, "inventory"));
                    if (im == null) continue;
                    nAll++;
                    if (missingQuads(im, mu0, mu1, mv0, mv1) > 0) {
                        nMiss++;
                        if (miss.length() < 1500) miss.append(" ").append(d.name);
                    }
                }
                int allBad = 0, allModels = 0;
                for (Object m : (Iterable<?>) baked) {
                    allModels++;
                    if (missingQuads(m, mu0, mu1, mv0, mv1) > 0) allBad++;
                }
                // предметы свежей версии (make_modern_items.py): зарегистрированы, модель есть, текстура слоя на месте
                int mAll = 0, mMiss = 0, mNo = 0;
                StringBuilder mBad = new StringBuilder();
                for (ModernItems.Def d : ModernItems.defs) {
                    mAll++;
                    Object im = get.invoke(baked, loc.newInstance("minecraft:" + d.name, "inventory"));
                    if (im == null || d.item == null) {
                        mNo++;
                        if (mBad.length() < 600) mBad.append(" нет:").append(d.name);
                    } else if (missingQuads(im, mu0, mu1, mv0, mv1) > 0) {
                        mMiss++;
                        if (mBad.length() < 600) mBad.append(" ").append(d.name);
                    }
                }
                System.out.println("VERIFY: предметы 26.3: " + mAll + ", без модели " + mNo + ", без текстуры " + mMiss + (mBad.length() > 0 ? ":" + mBad : "") + (mNo + mMiss == 0 && mAll > 300 ? " — верно" : " — НЕВЕРНО"));
                if (mNo + mMiss > 0) ok--;
                System.out.println("VERIFY: фиолетово-чёрные грани: предметы своих блоков " + nMiss + " из " + nAll + (nMiss > 0 ? ":" + miss : "")
                        + "; всех моделей игры с такими гранями " + allBad + " из " + allModels + (nMiss == 0 ? " — верно" : " — НЕВЕРНО"));
                if (nMiss > 0) ok--;
            }
            int itemFail = VerifyItems.models(baked, get, loc);
            fontShot(lcl, res);
            shipShot();
            navShotOk = navShot(lcl, res);
            VerifyUi.shotOk = VerifyUi.shots(lcl, res);
            VerifyItems.shotOk = VerifyItems.shot(lcl, res);
            VerifyModule.run(); // окно модуля с сервера — картинками (docs/CLIENT-MODULES.md)
            VerifyCreative.shotOk = VerifyCreative.shot(lcl, VerifyItems.pbuffer, VerifyItems.renderer, VerifyItems.font);
            VerifyGun.shotOk = VerifyGun.shot(lcl, VerifyItems.pbuffer, VerifyItems.renderer, VerifyItems.font, res);
            return (ok == all ? 0 : 1) + itemFail;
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
            Object fr = newFont(lcl, resManager);
            Class<?> cFr = Class.forName("avn", true, lcl);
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
            // кнопки 150 шириной, как в настройках: длинная надпись — мельче
            String[] long2 = {"Сложность: Мирная", "Расширенные настройки графики...", "Параметры производительности видео...", "Звук и музыка"};
            for (int i = 0; i < long2.length; i++) {
                int bx = 4 + i % 2 * 155, by = 66 + i / 2 * 16;
                Ui.rect(bx, by, 150, 14, 0xFF6A6A6A);
                org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
                Fonts.button(null, fr, long2[i], bx + 75, by + 3, 0xE0E0E0, 150);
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

    /** FontRenderer игры в текущем GL-контексте (свой TextureManager — текстуры контекстов не общие). */
    static Object newFont(ClassLoader lcl, Object resManager) throws Exception {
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
        return fr;
    }

    /** Корабли: вставки в игру, сетка из ресурсов, полёт без GL (разгон, форсаж, стена, крен). */
    static int ships() {
        int fail = 0;
        String[] want = {"render", "orient", "hand", "pick", "angles", "tick", "hud", "left", "right", "wheel", "esc", "hold"};
        StringBuilder miss = new StringBuilder();
        for (String w : want) if (!HookTransformer.injectedShips.containsKey(w)) miss.append(" ").append(w);
        System.out.println("VERIFY: корабли, вставки в игру: " + HookTransformer.injectedShips.size() + "/" + want.length
                + (miss.length() > 0 ? " НЕТ:" + miss : " — отрисовка, камера, рука, мышь, тик, HUD, клики, колесо, Esc, зажатая ЛКМ"));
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
            // корабль внутри блоков (рельеф пришёл, когда он был в незагруженном столбце) — выходит, не застревает
            Pilot sk = new Pilot(10, k, 0, 50, 320, Quat.id());
            Pilot.Input si = new Pilot.Input();
            si.back = true;
            for (int i = 0; i < 40; i++) sk.tick(si, world);
            System.out.println("VERIFY: полёт: внутри стены (z 320) назад 2 с → z " + String.format(java.util.Locale.ROOT, "%.1f", sk.z)
                    + (sk.z < 318 ? " — вышел" : " — ЗАСТРЯЛ"));
            if (!(sk.z < 318)) fail++;
            // нос в стене (рельеф пришёл вокруг): вперёд на форсаже 10 с — глубже не идёт, выталкивается наружу
            double z0 = 300 - k.half[2] + 2;
            Pilot nz = new Pilot(11, k, 0, 50, z0, Quat.id());
            Pilot.Input ni = new Pilot.Input();
            ni.fwd = true;
            ni.sprint = true;
            double zmax = nz.z;
            for (int i = 0; i < 200; i++) {
                nz.tick(ni, world);
                zmax = Math.max(zmax, nz.z);
            }
            boolean out = !nz.hits(world, nz.x, nz.y, nz.z, nz.q);
            System.out.println("VERIFY: полёт: нос в стене (z " + String.format(java.util.Locale.ROOT, "%.1f", z0) + ") вперёд 10 с → z не дальше "
                    + String.format(java.util.Locale.ROOT, "%.1f", zmax) + ", конец z " + String.format(java.util.Locale.ROOT, "%.1f", nz.z)
                    + (zmax <= z0 + 1e-6 && out ? " — сквозь не прошёл, вытолкнут" : " — ПРОШЁЛ ВГЛУБЬ или застрял"));
            if (!(zmax <= z0 + 1e-6) || !out) fail++;
            Pilot r =new Pilot(2, k, 0, 50, 0, Quat.id());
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

    /** Запись MARKS; info == null — старая запись без описания (до NAV-V2). */
    static void putMark(java.io.ByteArrayOutputStream o, String id, String name, double x, double y, double z, float r, int color, int kind, String info) throws Exception {
        putStr(o, id);
        putStr(o, name);
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(33);
        b.putDouble(x).putDouble(y).putDouble(z).putFloat(r).putInt(color).put((byte) kind);
        o.write(b.array());
        if (info != null) putStr(o, info);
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
            // старая запись MARKS (без описания) — разбирается запасным путём
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            o.write(11);
            o.write(0);
            o.write(2);
            putMark(o, "sun", "Солнце", -20000, 400, 15000, 1200, 0xFFD040, 0, null);
            putMark(o, "hub", "Станция", 350, 120, 480, 0, 0xFFFFFF, 2, null);
            Ships.onPayload(o.toByteArray());
            boolean okOld = Nav.marks.size() == 2 && Nav.marks.get(1).id.equals("hub") && Nav.marks.get(1).info.isEmpty();
            // MARKS (NAV-V2 §4): u16 n, n × (string id, string название, f64 x,y,z, f32 радиус, i32 цвет, u8 вид, string описание)
            o = new java.io.ByteArrayOutputStream();
            o.write(11);
            o.write(0);
            o.write(5);
            putMark(o, "sun", "Солнце", -20000, 400, 15000, 1200, 0xFFD040, 0, "Звезда системы. Радиус 1200 км.");
            putMark(o, "planet0", "Зелёная", -200, 50, -900, 150, 0x40C040, 1, "Планета: Зелёная. Радиус 150 км.");
            putMark(o, "hub", "Станция", 350, 120, 480, 0, 0xFFFFFF, 2, "Станция-хаб: торговля, верфь, обучение.");
            putMark(o, "ship5", "Мой корабль 5", 1e6, -3.5, 2.25, 0, 0x80C0FF, 3, "Корпус 350/400, щит 37/200");
            putMark(o, "gate", "Врата", 9000, 64, 9000, 20, 0xA0FFA0, 4, "");
            Ships.onPayload(o.toByteArray());
            java.util.List<Nav.Mark> ms = Nav.marks;
            Nav.Mark m1 = ms.size() == 5 ? ms.get(1) : null, m3 = ms.size() == 5 ? ms.get(3) : null;
            boolean okMarks = m1 != null && m1.id.equals("planet0") && m1.name.equals("Зелёная") && m1.x == -200 && m1.z == -900 && m1.radius == 150
                    && m1.color == 0x40C040 && m1.kind == 1 && m3.id.equals("ship5") && m3.name.equals("Мой корабль 5") && m3.x == 1e6 && m3.y == -3.5
                    && m3.z == 2.25 && m3.kind == 3 && ms.get(0).kind == 0 && ms.get(2).radius == 0
                    && m1.info.equals("Планета: Зелёная. Радиус 150 км.") && ms.get(2).info.startsWith("Станция-хаб") && ms.get(4).kind == 4
                    && ms.get(4).info.isEmpty() && okOld;
            System.out.println("VERIFY: v2 MARKS: меток " + ms.size() + (m1 != null ? ", [1] " + m1.id + " «" + m1.name + "» r " + m1.radius + " вид " + m1.kind
                    + " «" + m1.info + "», [3] " + m3.id + " «" + m3.name + "» вид " + m3.kind + ", [4] вид " + ms.get(4).kind : "")
                    + ", старая запись без описания: " + (okOld ? "да" : "НЕТ") + (okMarks ? " — верно" : " — НЕВЕРНО"));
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

    // ---------- навигация v2 (docs/NAV-V2.md): единицы, видимость, меню, картинка меню ----------

    /** Картинка меню: null — не делали (с OptiFine), true/false — получилась ли. */
    static Boolean navShotOk;

    static Nav.Mark mark(String id, String name, double x, double y, double z, float r, int color, int kind, String info) {
        Nav.Mark m = new Nav.Mark();
        m.id = id;
        m.name = name;
        m.x = x;
        m.y = y;
        m.z = z;
        m.radius = r;
        m.color = color;
        m.kind = kind;
        m.info = info;
        return m;
    }

    static String pk(byte[] b) {
        if (b.length == 1) return "WARP";
        return "NAV «" + new String(b, 2, b.length - 2, java.nio.charset.Charset.forName("UTF-8")) + "»";
    }

    static int navV2() {
        int fail = 0;
        Pilot keep = Ships.pilot;
        boolean keepSpace = Space.active;
        try {
            Nav.reset();
            // единицы: в космосе км / св. годы, на Земле — блоки
            Space.active = true;
            String u1 = Nav.dist(420), u2 = Nav.dist(39700), u3 = Nav.dist(999.4), u4 = Nav.dist(1000), sp = Nav.speedUnit();
            String e1 = Nav.dist(420, false), e2 = Nav.dist(12300, false);
            boolean okUnits = u1.equals("420 км") && u2.equals("39,7 св. лет") && u3.equals("999 км") && u4.equals("1,0 св. лет")
                    && sp.equals("км/с") && e1.equals("420 б") && e2.equals("12.3 км");
            System.out.println("VERIFY: nav2 единицы: «" + u1 + "», «" + u2 + "», «" + u3 + "», «" + u4 + "», скорость «" + sp + "»; Земля «" + e1 + "», «" + e2 + "»"
                    + (okUnits ? " — верно" : " — НЕВЕРНО"));
            if (!okUnits) fail++;
            // видимость: круг 9% высоты вокруг центра, прямая видимость, выбранная — всегда
            int W = 1920, H = 1080;
            boolean c0 = Nav.inCircle(0, W / 2 + 50, H / 2 + 30, W, H), c1 = Nav.inCircle(0, W / 2 + 120, H / 2, W, H), c2 = Nav.inCircle(2, W / 2, H / 2, W, H);
            boolean v0 = Nav.shown(false, c0, true), v1 = Nav.shown(false, c1, true), v2 = Nav.shown(false, c0, false), v3 = Nav.shown(true, c1, false);
            Nav.Opaque wall = new Nav.Opaque() {
                public boolean at(int x, int y, int z) {
                    return x == 10 || x == 300;
                }
            };
            boolean l0 = Nav.clear(0.5, 64.5, 0.5, 100, 70, 3, 256, wall), l1 = Nav.clear(0.5, 64.5, 0.5, 8, 65, 0, 256, wall);
            boolean l2 = Nav.clear(20.5, 64.5, 0.5, 5000, 64.5, 0.5, 256, wall), l3 = Nav.clear(20.5, 64.5, 0.5, 200, 64.5, 0.5, 256, wall);
            boolean okVis = c0 && !c1 && !c2 && v0 && !v1 && !v2 && v3 && !l0 && l1 && l2 && l3;
            System.out.println("VERIFY: nav2 видимость: в круге " + c0 + ", за кругом " + c1 + ", за спиной " + c2 + "; видна в круге " + v0 + ", за кругом " + v1
                    + ", за блоком " + v2 + ", выбранная за кругом и за блоком " + v3 + "; луч через стену " + l0 + ", до стены " + l1
                    + ", стена дальше 256 " + l2 + ", без стен " + l3 + (okVis ? " — верно" : " — НЕВЕРНО"));
            if (!okVis) fail++;
            // меню: пешком варп/автопилот недоступны и колесом пропускаются; пункты → пакеты
            Nav.Mark pm = mark("planet0", "Зелёная", -200, 50, -900, 150, 0x40C040, 1, "Планета: Зелёная. Радиус 150 км.");
            Nav.Mark hub = mark("hub", "Станция", 350, 120, 480, 0, 0xFFFFFF, 2, "Станция-хаб: торговля, верфь, обучение.");
            Nav.marks = java.util.Arrays.asList(pm, hub);
            java.util.List<byte[]> sent = new java.util.ArrayList<byte[]>();
            Nav.sink = sent;
            Ships.pilot = null;
            Nav.drawnNs = System.nanoTime() + 3_600_000_000_000L; // HUD «рисуется» — меню видно (без окна HUD нет)
            Nav.openMenu(pm);
            boolean[] on = Nav.menuOn(pm);
            StringBuilder seq = new StringBuilder().append(Nav.menuSel);
            Nav.menuSel = 1;
            int[] wh = {-1, 1, 1, 1};
            seq.append(" 1");
            for (int d : wh) {
                Nav.wheel(d);
                seq.append(" ").append(Nav.menuSel);
            }
            boolean okWheel = on[0] && on[1] && !on[2] && !on[3] && on[4] && seq.toString().equals("0 1 4 1 0 4");
            // «Проложить маршрут» → NAV planet0, меню закрыто; повторно «Снять маршрут» → NAV ""
            Nav.menuSel = 0;
            boolean ate = Nav.leftClick();
            boolean r1 = ate && Nav.menu == null && "planet0".equals(Nav.navId) && Nav.swallowL && !Nav.blockClick(true);
            Nav.swallowL = false;
            Nav.openMenu(pm);
            String lab = Nav.menuLabels(pm)[0];
            Nav.activate();
            boolean r2 = lab.equals("Снять маршрут") && "".equals(Nav.navId);
            // «Информация» не закрывает меню; Esc — сначала её, потом меню
            Nav.openMenu(pm);
            Nav.menuSel = 1;
            Nav.activate();
            boolean i1 = Nav.menuInfo && Nav.menu == pm;
            boolean esc1 = Nav.escape(), i2 = !Nav.menuInfo && Nav.menu == pm, esc2 = Nav.escape(), i3 = Nav.menu == null && !Nav.escape();
            boolean okInfo = i1 && esc1 && i2 && esc2 && i3;
            // пилот с варп-приводом: «Варп в сторону точки» → NAV hub + WARP; «Автопилот к точке» → NAV planet0 + автопилот
            Pilot pp = new Pilot(5, Ships.kind("corabll"), 0, 50, 0, Quat.id());
            Ships.pilot = pp;
            Nav.stats = new double[] {38, 62, 1.1, 400, 200, 4, 40};
            Nav.openMenu(hub);
            boolean[] on2 = Nav.menuOn(hub);
            Nav.menuSel = 2;
            Nav.activate();
            Nav.openMenu(pm);
            Nav.menuSel = 3;
            Nav.activate();
            // ПКМ, когда взгляд ушёл с точки (наведённой нет) — меню закрывается
            Nav.openMenu(pm);
            Nav.hovered = null;
            Nav.swallowR = false;
            boolean rc = Nav.rightClick() && Nav.menu == null;
            Nav.swallowR = false;
            StringBuilder ps = new StringBuilder();
            for (byte[] b : sent) ps.append(ps.length() > 0 ? ", " : "").append(pk(b));
            boolean okPk = ps.toString().equals("NAV «planet0», NAV «», NAV «hub», WARP, NAV «planet0»") && pp.auto && on2[2] && on2[3];
            boolean okMenu = okWheel && r1 && r2 && okInfo && okPk && rc;
            // невидимое меню (F1 / HUD не рисуется) не ловит колесо и клики — закрывается
            Nav.openMenu(pm);
            Nav.drawnNs = System.nanoTime() - 1_000_000_000L;
            boolean hiddenOk = !Nav.wheel(1) && Nav.menu == null;
            Nav.drawnNs = System.nanoTime() + 3_600_000_000_000L;
            if (!hiddenOk) fail++;
            System.out.println("VERIFY: nav2 меню при скрытом HUD (F1) закрывается и не ловит колесо: " + hiddenOk);
            System.out.println("VERIFY: nav2 меню: пешком колесо " + seq + " (варп/автопилот пропущены " + okWheel + "), маршрут вкл/выкл " + (r1 && r2)
                    + ", «Информация» и Esc " + okInfo + ", ПКМ мимо закрывает " + rc + "; пакеты: " + ps + ", автопилот " + pp.auto
                    + (okMenu ? " — верно" : " — НЕВЕРНО"));
            if (!okMenu) fail++;
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: навигация v2 — ошибка: " + t);
            t.printStackTrace(System.out);
        } finally {
            Nav.sink = null;
            Nav.swallowL = Nav.swallowR = false;
            Ships.pilot = keep;
            Space.active = keepSpace;
            Nav.reset();
        }
        return fail;
    }

    /**
     * Меню навигации настоящей отрисовкой (Ui + FontRenderer игры со шрифтами) над картинкой-фоном «космос с планетой»
     * → game/nav-menu-test.png: наведённая планета, меню с открытой «Информацией», выбранная цель у края, HUD пилота.
     */
    static Boolean navShot(ClassLoader lcl, Object resManager) {
        Pilot keep = Ships.pilot;
        boolean keepSpace = Space.active;
        try {
            int W = 1280, H = 720;
            new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 8, 0), null).makeCurrent();
            Object fr = newFont(lcl, resManager);
            org.lwjgl.opengl.GL11.glViewport(0, 0, W, H);
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
            org.lwjgl.opengl.GL11.glLoadIdentity();
            org.lwjgl.opengl.GL11.glOrtho(0, W, H, 0, -1, 1);
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
            org.lwjgl.opengl.GL11.glLoadIdentity();
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_DEPTH_TEST);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_CULL_FACE);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
            org.lwjgl.opengl.GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
            org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_ALPHA_TEST);
            org.lwjgl.opengl.GL11.glAlphaFunc(org.lwjgl.opengl.GL11.GL_GREATER, 0.1f);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            // фон: космос (градиент, звёзды), планета по центру, солнце справа вверху
            org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
            org.lwjgl.opengl.GL11.glColor4f(0.02f, 0.03f, 0.06f, 1f);
            org.lwjgl.opengl.GL11.glVertex2d(0, 0);
            org.lwjgl.opengl.GL11.glColor4f(0.06f, 0.08f, 0.16f, 1f);
            org.lwjgl.opengl.GL11.glVertex2d(0, H);
            org.lwjgl.opengl.GL11.glVertex2d(W, H);
            org.lwjgl.opengl.GL11.glColor4f(0.02f, 0.03f, 0.06f, 1f);
            org.lwjgl.opengl.GL11.glVertex2d(W, 0);
            org.lwjgl.opengl.GL11.glEnd();
            java.util.Random rnd = new java.util.Random(7);
            for (int i = 0; i < 500; i++) {
                float b = 0.4f + rnd.nextFloat() * 0.6f;
                int sz = rnd.nextInt(9) == 0 ? 2 : 1;
                Ui.rect(rnd.nextInt(W), rnd.nextInt(H), sz, sz, (int) (b * 255) << 24 | 0xFFFFFF);
            }
            disc(W * 0.741, H * 0.179, 60, 0x30FFD040);
            disc(W * 0.741, H * 0.179, 34, 0xFFFFE6A0);
            disc(W / 2.0 + 2, H / 2.0 + 2, 82, 0x403C8CFF);
            disc(W / 2.0, H / 2.0, 72, 0xFF2E7D3A);
            disc(W / 2.0 - 16, H / 2.0 - 18, 46, 0xFF3F9C4A);
            disc(W / 2.0 - 26, H / 2.0 - 28, 20, 0xFF58B862);
            // состояние: камера в нуле, взгляд −Z; планета прямо впереди (39,7 св. лет), станция — выбранная цель справа
            Space.active = true;
            Nav.reset();
            float[] pr = new float[16];
            double fy = 1 / Math.tan(Math.toRadians(70) / 2), near = 0.05, far = 4096;
            pr[0] = (float) (fy / ((double) W / H));
            pr[5] = (float) fy;
            pr[10] = (float) ((far + near) / (near - far));
            pr[11] = -1;
            pr[14] = (float) (2 * far * near / (near - far));
            System.arraycopy(pr, 0, Nav.PR, 0, 16);
            java.util.Arrays.fill(Nav.MV, 0f);
            Nav.MV[0] = Nav.MV[5] = Nav.MV[10] = Nav.MV[15] = 1f;
            Nav.camX = Nav.camY = Nav.camZ = 0;
            Nav.haveCam = true;
            double ex = (0.2 * 2 - 1) / pr[0] * 3000, ey = 0.6 / pr[5] * 3000;
            Nav.Mark pm = mark("planet0", "Зелёная", 0, 0, -(39700 + 150), 150, 0x40C040, 1,
                    "Планета: Зелёная. Радиус 150 км. Леса, реки и мягкий климат — лучшее место для первой базы.");
            Nav.marks = java.util.Arrays.asList(mark("sun", "Солнце", 0.6 * 40000, 0.45 * 40000, -40000, 1200, 0xFFD040, 0, "Звезда системы."),
                    pm, mark("hub", "Станция", ex, ey, -3000, 0, 0xFFFFFF, 2, "Станция-хаб: торговля, верфь, обучение."));
            Nav.navId = "hub";
            Pilot p = new Pilot(5, Ships.kind("corabll"), 0, 0, 0, Quat.id());
            Ships.pilot = p;
            Nav.stats = new double[] {38, 62, 1.1, 400, 200, 4, 40};
            Nav.hasStatus = true;
            Nav.hull = 350;
            Nav.shield = 120;
            Nav.warpLeft = 0;
            Nav.statusNs = System.nanoTime();
            Nav.say("Маршрут: Станция", Ui.ACCENT);
            Nav.openMenu(pm);
            Nav.menuSel = 1;
            Nav.menuInfo = true;
            int sc = Ui.scale(H);
            org.lwjgl.opengl.GL11.glLineWidth(Math.max(1.5f, H / 540f * 1.5f));
            Nav.drawMarks(fr, W, H, sc);
            Nav.drawPilot(p, fr, W, H, sc);
            Nav.drawMenu(fr, W, H, sc);
            Ui.flat();
            Ui.rect(W / 2 - 1, H / 2 - 9, 2, 18, 0xE0FFFFFF); // ванильный крестик — для масштаба
            Ui.rect(W / 2 - 9, H / 2 - 1, 18, 2, 0xE0FFFFFF);
            boolean hovered = Nav.hovered == pm;
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
            org.lwjgl.opengl.GL11.glReadPixels(0, 0, W, H, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_RGB);
            int blue = 0, panel = 0;
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++) {
                    int o = ((H - 1 - y) * W + x) * 4;
                    int rgb = (buf.get(o) & 255) << 16 | (buf.get(o + 1) & 255) << 8 | (buf.get(o + 2) & 255);
                    img.setRGB(x, y, rgb);
                    if (rgb == (Ui.SEL & 0xFFFFFF)) blue++;
                    if (x < W / 2 && Math.abs((rgb >> 16 & 255) - 0x1A) <= 3 && Math.abs((rgb >> 8 & 255) - 0x1E) <= 3 && Math.abs((rgb & 255) - 0x28) <= 4) panel++;
                }
            java.io.File out = new java.io.File(net.minecraft.launchwrapper.Launch.minecraftHome, "nav-menu-test.png");
            javax.imageio.ImageIO.write(img, "png", out);
            boolean ok = hovered && Nav.menu == pm && blue > 200 && panel > 2000;
            System.out.println("VERIFY: nav2 меню нарисовано → " + out + ", наведена «" + (Nav.hovered == null ? "—" : Nav.hovered.name)
                    + "», пикселей выбранного пункта " + blue + ", панели " + panel + (ok ? " — верно" : " — НЕВЕРНО"));
            return ok;
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("VERIFY: nav2 меню — картинку не сделать: " + c);
            c.printStackTrace(System.out);
            return false;
        } finally {
            Ships.pilot = keep;
            Space.active = keepSpace;
            Nav.reset();
        }
    }

    static void disc(double x, double y, double r, int argb) {
        Ui.color(argb);
        org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_TRIANGLE_FAN);
        org.lwjgl.opengl.GL11.glVertex2d(x, y);
        for (int i = 0; i <= 48; i++) org.lwjgl.opengl.GL11.glVertex2d(x + Math.cos(i * Math.PI / 24) * r, y + Math.sin(i * Math.PI / 24) * r);
        org.lwjgl.opengl.GL11.glEnd();
    }
}
