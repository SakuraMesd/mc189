package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

/**
 * Проверка своих предметов без окна (docs/ITEMS-V1.md §8): поддельный пакет MC189|Items (материал и инструмент, частями
 * MC189|ItemsP) → кэш → описания, стопки, подсказка из NBT, скорость копания; без OptiFine ещё модели из сетки в реестре
 * и картинка слотов настоящей отрисовкой игры (game/items-test.png) — с рамками редкости и полосками прочности.
 */
final class VerifyItems {
    static Boolean shotOk;
    /** GL-контекст, RenderItem/ModelManager/TextureManager и шрифт картинки предметов — для картинки окна (VerifyCreative) */
    static Object pbuffer, font;
    static Object[] renderer;
    static final int MAT = 5000, TOOL = 5100, UNKNOWN = 5050;
    static int matQuads, toolQuads;

    static void p(String s) {
        System.out.println("VERIFY: предметы: " + s);
    }

    static Class<?> t(ClassLoader lcl) throws Exception {
        return Class.forName("Mc189ItemTest", true, lcl);
    }

    /** После начальной загрузки игры (Bootstrap), до выпечки моделей. */
    static int run(ClassLoader lcl) {
        int fail = 0;
        p("вставки: рамка/полоска в RenderItem.renderItemOverlayIntoGUI " + HookTransformer.injectedItemOverlay
                + ", пак в Minecraft.refreshResources " + HookTransformer.injectedRefresh);
        if (!HookTransformer.injectedItemOverlay || !HookTransformer.injectedRefresh) fail++;
        try {
            Class<?> item = Class.forName("zw", false, lcl), mine = Class.forName("Mc189Item", false, lcl), t = t(lcl);
            Method byId = item.getMethod("b", int.class);
            int n = 0;
            for (int id = Items.FIRST; id < Items.FIRST + Items.COUNT; id++) if (mine.isInstance(byId.invoke(null, id))) n++;
            p("пул " + n + "/" + Items.COUNT + " (Mc189Item, id 5000..5999)");
            if (n != Items.COUNT) return fail + 1;
            Method plain = t.getMethod("plain", int.class, int.class, int.class), name = t.getMethod("name", Class.forName("zx", false, lcl));
            String unk0 = (String) name.invoke(null, plain.invoke(null, UNKNOWN, 1, 0));
            p("без описания: «" + unk0 + "»");
            if (!"Неизвестный предмет".equals(unk0)) fail++;

            // поддельный пакет — как пишет сервер (server/src/items.rs bundle_text)
            File home = net.minecraft.launchwrapper.Launch.minecraftHome != null ? net.minecraft.launchwrapper.Launch.minecraftHome : new File(".");
            Items.cacheDir = new File(home, "mc189-cache" + File.separator + "items-verify");
            Items.delete(Items.cacheDir);
            Items.noRefresh = true;
            Items.pack();
            JsonObject content = bundle();
            String c = content.toString();
            String hex = Items.hex(java.security.MessageDigest.getInstance("SHA-256").digest(c.getBytes(Items.UTF8)));
            String text = "{\"hash\":\"" + hex + "\"," + c.substring(1);
            java.util.zip.Deflater def = new java.util.zip.Deflater();
            def.setInput(text.getBytes(Items.UTF8));
            def.finish();
            ByteArrayOutputStream zo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            while (!def.finished()) zo.write(buf, 0, def.deflate(buf));
            byte[] z = zo.toByteArray();
            int half = z.length / 2;
            int before = Items.received;
            Items.onPayload("MC189|ItemsP", part(1, 2, z, half, z.length)); // части могут прийти в любом порядке
            boolean waited = Items.received == before;
            Items.onPayload("MC189|ItemsP", part(0, 2, z, 0, half));
            boolean got = Items.received == before + 1;
            p("MC189|ItemsP 2 части (" + z.length + " байт zlib, " + text.length() + " символов): после 1-й ждёт " + waited + ", после 2-й принят " + got
                    + ", хэш верный " + Items.hashOk + ", описаний " + Items.defs.size());
            if (!waited || !got || !Items.hashOk || Items.defs.size() != 4 || !hex.equals(Items.hash)) fail++;
            boolean haveOk = Items.hex(Items.have()).equals(hex);
            p("MC189|ItemsHave = хэш пакета: " + haveOk);
            if (!haveOk) fail++;
            File cj = new File(Items.cacheDir, "items.json"), ct = new File(Items.cacheDir, "textures/items/test_ore_0.png"),
                    ct2 = new File(Items.cacheDir, "textures/items/test_drill_1.png");
            p("кэш " + Items.cacheDir + ": items.json " + cj.length() + " байт, текстуры " + ct.isFile() + "/" + ct2.isFile());
            if (!cj.isFile() || !ct.isFile() || !ct2.isFile()) fail++;
            Map<?, ?> files = (Map<?, ?>) Class.forName("Mc189ItemPack", true, lcl).getField("files").get(null);
            boolean packOk = files.containsKey("textures/items/test_ore_0.png") && files.containsKey("models/item/mc189_item_5100.json")
                    && files.containsKey("models/item/mc189_item_5999.json") && files.containsKey("textures/items/mc189_unknown.png");
            String toolJson = new String((byte[]) files.get("models/item/mc189_item_5100.json"), Items.UTF8);
            p("ресурс-пак: файлов " + files.size() + (packOk ? " — текстуры и модели-описания на месте" : " — НЕ ВСЁ"));
            if (!packOk) fail++;
            p("модель-описание инструмента: " + toolJson.substring(toolJson.indexOf("\"display\"")));

            // повороты 1.9+ → 1.8.9: матрицы совпадают
            double err = 0;
            java.util.Random rnd = new java.util.Random(7);
            for (int i = 0; i < 200; i++) {
                float[][] v = {{rnd.nextInt(360) - 180, rnd.nextInt(360) - 180, rnd.nextInt(360) - 180}, {0, 0, 0}, {1, 1, 1}};
                float[][] r = Items.convert(v, false);
                double[][] a = Items.mul(Items.mul(Items.rot(1, v[0][0]), Items.rot(2, v[0][1])), Items.rot(3, v[0][2]));
                double[][] b = Items.mul(Items.mul(Items.rot(2, r[0][1]), Items.rot(1, r[0][0])), Items.rot(3, r[0][2]));
                for (int x = 0; x < 3; x++) for (int y = 0; y < 3; y++) err = Math.max(err, Math.abs(a[x][y] - b[x][y]));
            }
            p("повороты display 1.9+ → 1.8.9 (Rx·Ry·Rz → Ry·Rx·Rz), 200 случайных: погрешность " + String.format(java.util.Locale.ROOT, "%.1e", err));
            if (err > 1e-3) fail++;
            // поза в руке из .bbmodel: X = h8·h9⁻¹·d; d = ванильный handheld 1.9 → ровно поза 1.8.9; углы раскладываются верно
            double herr = 0;
            float[][][][] pairs = {{Items.HANDHELD9_THIRD, Items.half(Items.TOOL_THIRD)}, {Items.HANDHELD9_FIRST, Items.half(Items.TOOL_FIRST)}};
            for (float[][][] pr : pairs) {
                float[][] x = Items.hand(pr[0], pr[0], pr[1]);
                double[][] a = Items.mul(Items.mul(Items.rot(2, x[0][1]), Items.rot(1, x[0][0])), Items.rot(3, x[0][2]));
                double[][] b = Items.mul(Items.mul(Items.rot(2, pr[1][0][1]), Items.rot(1, pr[1][0][0])), Items.rot(3, pr[1][0][2]));
                for (int i = 0; i < 3; i++) {
                    herr = Math.max(herr, Math.abs(x[1][i] - pr[1][1][i]) + Math.abs(x[2][i] - pr[1][2][i]));
                    for (int j = 0; j < 3; j++) herr = Math.max(herr, Math.abs(a[i][j] - b[i][j]));
                }
                for (int rn = 0; rn < 100; rn++) {
                    float[][] d = {{rnd.nextInt(360) - 180, rnd.nextInt(360) - 180, rnd.nextInt(360) - 180}, {0, 0, 0}, {1, 1, 1}};
                    float[][] y = Items.hand(d, pr[0], pr[1]);
                    double[][] r9 = Items.mul(Items.mul(Items.rot(1, pr[0][0][0]), Items.rot(2, pr[0][0][1])), Items.rot(3, pr[0][0][2]));
                    double[][] r9t = new double[3][3];
                    for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) r9t[i][j] = r9[j][i];
                    double[][] want = Items.mul(Items.mul(b, r9t), Items.mul(Items.mul(Items.rot(1, d[0][0]), Items.rot(2, d[0][1])), Items.rot(3, d[0][2])));
                    double[][] gotM = Items.mul(Items.mul(Items.rot(2, y[0][1]), Items.rot(1, y[0][0])), Items.rot(3, y[0][2]));
                    for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) herr = Math.max(herr, Math.abs(want[i][j] - gotM[i][j]));
                }
            }
            String akJson = new String((byte[]) files.get("models/item/mc189_item_5200.json"), Items.UTF8);
            boolean akHand = akJson.contains("\"thirdperson\"") && !akJson.contains("[10.0,-45.0,170.0]"); // не поза блока
            p("поза в руке из display .bbmodel (h8·h9⁻¹·d): ванильный handheld → поза 1.8.9 и 200 случайных, погрешность "
                    + String.format(java.util.Locale.ROOT, "%.1e", herr) + "; АК-47 (material, display как у tacz_ak47.bbmodel): "
                    + akJson.substring(akJson.indexOf("\"display\"")) + (akHand ? " — верно" : " — НЕВЕРНО"));
            if (herr > 1e-3 || !akHand) fail++;

            Class<?> zx = Class.forName("zx", false, lcl);
            Method stack = t.getMethod("stack", int.class, int.class, int.class, int.class, long.class, float.class, int.class, String.class, String.class, String[].class);
            Method tip = t.getMethod("tooltip", zx), str = t.getMethod("strVs", zx, int.class), harv = t.getMethod("harvest", zx, int.class);
            Method max = t.getMethod("maxStack", zx);
            Object mat = plain.invoke(null, MAT, 1, 0), unk = plain.invoke(null, UNKNOWN, 1, 0);
            Object tool = stack.invoke(null, TOOL, 1, 873, 3, (1L << 63) | 3, 17.5f, 1380, "drill", "§5Тестовый бур",
                    new String[] {"§5Эпический", "§7Скорость добычи +24 %", "§8Прочность 507 / 1380"});
            String nm = (String) name.invoke(null, mat), nu = (String) name.invoke(null, unk);
            int sm = (Integer) max.invoke(null, mat), st = (Integer) max.invoke(null, tool);
            p("названия: «" + nm + "», неизвестный «" + nu + "»; стопка материала " + sm + ", инструмента " + st);
            if (!"Тестовая руда".equals(nm) || !"Неизвестный предмет".equals(nu) || sm != 16 || st != 1) fail++;
            List<?> lines = (List<?>) tip.invoke(null, tool);
            boolean tipOk = lines.size() == 4 && "§5Тестовый бур".equals(String.valueOf(lines.get(0)).replace("§r", "").replace("§o", ""))
                    && String.valueOf(lines.get(2)).contains("Скорость добычи +24 %");
            p("подсказка из NBT: " + lines + (tipOk ? " — верно" : " — НЕВЕРНО"));
            if (!tipOk) fail++;
            // 1 камень, 49 обсидиан, 15 железная руда, 3 земля, 12 песок, 5 доски, 18 листва
            float sStone = (Float) str.invoke(null, tool, 1), sOre = (Float) str.invoke(null, tool, 15), sDirt = (Float) str.invoke(null, tool, 3),
                    sSand = (Float) str.invoke(null, tool, 12), sWood = (Float) str.invoke(null, tool, 5), sMat = (Float) str.invoke(null, mat, 1);
            boolean hStone = (Boolean) harv.invoke(null, tool, 1), hObs = (Boolean) harv.invoke(null, tool, 49), hMat = (Boolean) harv.invoke(null, mat, 1);
            boolean hOur = false;
            Blocks.Def ore = null;
            for (Blocks.Def d : Blocks.defs) if (d.id == 208) ore = d;
            float sOur = ore != null ? (Float) str.invoke(null, tool, ore.id) : -1;
            if (ore != null) hOur = (Boolean) harv.invoke(null, tool, ore.id);
            p("getStrVsBlock = spd 17.5: камень " + sStone + ", руда " + sOre + ", земля " + sDirt + ", песок " + sSand + ", космическая руда 208 " + sOur
                    + ", доски " + sWood + ", материал по камню " + sMat + "; canHarvest камень/обсидиан/208 " + hStone + "/" + hObs + "/" + hOur + ", материал " + hMat);
            if (sStone != 17.5f || sOre != 17.5f || sDirt != 17.5f || sSand != 17.5f || sWood != 1f || sMat != 1f || !hStone || !hObs || hMat
                    || (ore != null && (sOur != 17.5f || !hOur))) fail++;

            fail += VerifyCreative.run(lcl); // вкладка TaCZ: предметы 5200/5201 с "tab":"tacz", страницы окна

            // следующий запуск: всё из кэша, без сети
            Items.defs.clear();
            Items.hash = null;
            Items.textures = new java.util.HashMap<String, byte[]>();
            Items.cacheTried = false;
            Items.loadCache();
            String nm2 = (String) name.invoke(null, plain.invoke(null, MAT, 1, 0));
            Map<?, ?> files2 = (Map<?, ?>) Class.forName("Mc189ItemPack", true, lcl).getField("files").get(null);
            boolean again = hex.equals(Items.hash) && "Тестовая руда".equals(nm2) && files2.size() == files.size()
                    && java.util.Arrays.equals((byte[]) files2.get("textures/items/test_drill_1.png"), (byte[]) files.get("textures/items/test_drill_1.png"));
            p("повторный запуск из кэша: хэш, описания и пак те же — " + again);
            if (!again) fail++;
            if (REAL != null) fail += real();
        } catch (Throwable e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            p("ОШИБКА " + c);
            c.printStackTrace(System.out);
            fail++;
        }
        return fail;
    }

    /** Настоящий пакет с сервера (mc189-server --items-bundle <файл>): MC189_ITEMS_BUNDLE=<файл>. */
    static final String REAL = System.getenv("MC189_ITEMS_BUNDLE");
    static boolean real;
    static final java.util.TreeMap<Integer, Integer> realQuads = new java.util.TreeMap<Integer, Integer>();

    /** Вместо поддельного — пакет сервера: принят, хэш верный, у каждого предмета сетка и все её текстуры. */
    static int real() throws Exception {
        byte[] z = Items.read(new File(REAL));
        Items.defs.clear();
        Items.hash = null;
        int before = Items.received;
        Items.onPayload("MC189|Items", z);
        boolean got = Items.received == before + 1;
        int bad = 0;
        StringBuilder names = new StringBuilder();
        for (Map.Entry<Integer, com.google.gson.JsonObject> e : new java.util.TreeMap<Integer, JsonObject>(Items.defs).entrySet()) {
            JsonObject m = Items.mesh(e.getKey());
            if (m == null) { bad++; continue; }
            realQuads.put(e.getKey(), m.getAsJsonArray("quads").size());
            for (com.google.gson.JsonElement tx : m.getAsJsonArray("tex")) if (!Items.textures.containsKey(tx.getAsString())) bad++;
            if (names.length() < 300) names.append(names.length() == 0 ? "" : ", ").append(e.getKey()).append(" ").append(Items.str(e.getValue(), "name", "?"));
        }
        real = true;
        p("НАСТОЯЩИЙ пакет " + REAL + " (" + z.length + " байт zlib): принят " + got + ", хэш верный " + Items.hashOk + " " + Items.shortHash()
                + ", предметов " + Items.defs.size() + ", без сетки/текстуры " + bad + ": " + names + "…");
        return got && Items.hashOk && !Items.defs.isEmpty() && bad == 0 ? 0 : 1;
    }

    static byte[] part(int idx, int total, byte[] z, int from, int to) {
        byte[] r = new byte[4 + to - from];
        r[0] = (byte) (idx >> 8);
        r[1] = (byte) idx;
        r[2] = (byte) (total >> 8);
        r[3] = (byte) total;
        System.arraycopy(z, from, r, 4, to - from);
        return r;
    }

    /** Пакет: материал (кубик-самородок) и инструмент (рукоять + голова, две текстуры, свой display с gui). */
    static JsonObject bundle() throws Exception {
        JsonObject o = new JsonObject(), tex = new JsonObject();
        JsonArray items = new JsonArray();
        JsonObject mat = new JsonObject();
        mat.addProperty("id", MAT);
        mat.addProperty("key", "test_ore");
        mat.addProperty("name", "Тестовая руда");
        mat.addProperty("stack", 16);
        mat.addProperty("kind", "material");
        mat.addProperty("desc", "Проверка");
        JsonArray mq = new JsonArray();
        box(mq, 0, 0.3f, 0.3f, 0.3f, 0.7f, 0.65f, 0.7f);
        box(mq, 0, 0.35f, 0.65f, 0.4f, 0.6f, 0.75f, 0.6f);
        matQuads = mq.size();
        mat.add("mesh", mesh(new String[] {"items/test_ore_0"}, mq, null));
        items.add(mat);
        JsonObject tool = new JsonObject();
        tool.addProperty("id", TOOL);
        tool.addProperty("key", "test_drill");
        tool.addProperty("name", "Тестовый бур");
        tool.addProperty("stack", 1);
        tool.addProperty("kind", "tool");
        tool.addProperty("tool", "drill");
        tool.addProperty("durability", 1200);
        tool.addProperty("speed", 14.0);
        JsonArray tq = new JsonArray();
        box(tq, 0, 0.44f, 0f, 0.44f, 0.56f, 0.6f, 0.56f);   // рукоять
        box(tq, 1, 0.3f, 0.6f, 0.38f, 0.7f, 0.95f, 0.62f);  // корпус
        box(tq, 1, 0.7f, 0.72f, 0.45f, 0.95f, 0.83f, 0.55f); // сопло
        toolQuads = tq.size();
        JsonObject disp = new JsonObject();
        disp.add("thirdperson_righthand", tr(0, -90, 55, 0, 4, 0.5f, 0.85f));
        disp.add("firstperson_righthand", tr(0, -90, 25, 1.13f, 3.2f, 1.13f, 0.68f));
        disp.add("gui", tr(0, 0, -45, 0, 0, 0, 1f));
        tool.add("mesh", mesh(new String[] {"items/test_drill_0", "items/test_drill_1"}, tq, disp));
        items.add(tool);
        // оружие TaCZ: "tab":"tacz" → своя вкладка на 2-й странице творческого инвентаря (VerifyCreative)
        JsonObject ak = new JsonObject();
        ak.addProperty("id", 5200);
        ak.addProperty("key", "ak47");
        ak.addProperty("name", "АК-47");
        ak.addProperty("stack", 1);
        ak.addProperty("kind", "material");
        ak.addProperty("tab", "tacz");
        JsonArray aq = new JsonArray();
        box(aq, 1, 0.05f, 0.45f, 0.45f, 0.95f, 0.6f, 0.55f);  // ствол и ствольная коробка
        box(aq, 0, 0.0f, 0.4f, 0.44f, 0.3f, 0.58f, 0.56f);    // приклад
        box(aq, 1, 0.5f, 0.2f, 0.46f, 0.6f, 0.45f, 0.54f);    // магазин
        JsonObject akd = new JsonObject(); // как в server/items/models/tacz_ak47.bbmodel
        akd.add("thirdperson_righthand", tr(0, -90, 0, 0, 2.5f, 1.5f, 0.85f));
        akd.add("firstperson_righthand", tr(0, -90, 5, 1.13f, 3.2f, 1.13f, 0.68f));
        akd.add("gui", tr(0, 180, 0, 0, 0, 0, 1f));
        akd.add("ground", tr(0, 0, 0, 0, 2, 0, 0.5f));
        ak.add("mesh", mesh(new String[] {"items/test_drill_0", "items/test_drill_1"}, aq, akd));
        items.add(ak);
        JsonObject ammo = new JsonObject();
        ammo.addProperty("id", 5201);
        ammo.addProperty("key", "ammo_762x39");
        ammo.addProperty("name", "Патрон 7.62×39");
        ammo.addProperty("stack", 64);
        ammo.addProperty("kind", "material");
        ammo.addProperty("tab", "tacz");
        JsonArray pq = new JsonArray();
        box(pq, 0, 0.42f, 0.1f, 0.42f, 0.58f, 0.75f, 0.58f);
        box(pq, 1, 0.45f, 0.75f, 0.45f, 0.55f, 0.9f, 0.55f);
        ammo.add("mesh", mesh(new String[] {"items/test_ore_0", "items/test_drill_1"}, pq, null));
        items.add(ammo);
        o.add("items", items);
        tex.addProperty("items/test_ore_0", png(0xFFC07A3A, 0xFFE8A060));
        tex.addProperty("items/test_drill_0", png(0xFF5A4030, 0xFF7A5A40));
        tex.addProperty("items/test_drill_1", png(0xFF8090A0, 0xFF40D0FF));
        o.add("textures", tex);
        return o;
    }

    static JsonObject tr(float rx, float ry, float rz, float tx, float ty, float tz, float s) {
        return Items.tr(new float[][] {{rx, ry, rz}, {tx, ty, tz}, {s, s, s}});
    }

    static JsonObject mesh(String[] tex, JsonArray quads, JsonObject display) {
        JsonObject m = new JsonObject();
        JsonArray t = new JsonArray();
        for (String s : tex) t.add(new JsonPrimitive(s));
        m.add("tex", t);
        m.add("quads", quads);
        float[] lo = {9, 9, 9}, hi = {-9, -9, -9};
        for (int i = 0; i < quads.size(); i++) {
            JsonArray q = quads.get(i).getAsJsonArray();
            for (int k = 0; k < 4; k++)
                for (int a = 0; a < 3; a++) {
                    float v = q.get(1 + k * 5 + a).getAsFloat();
                    lo[a] = Math.min(lo[a], v);
                    hi[a] = Math.max(hi[a], v);
                }
        }
        JsonArray b = new JsonArray();
        b.add(Items.arr(lo));
        b.add(Items.arr(hi));
        m.add("bounds", b);
        m.add("display", display == null ? com.google.gson.JsonNull.INSTANCE : display);
        return m;
    }

    /** 6 граней коробки в формате mc189_bb: [текстура, (x y z u v)×4, nx ny nz], обход наружу. */
    static void box(JsonArray out, int tex, float x0, float y0, float z0, float x1, float y1, float z1) {
        float[][] n = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};
        for (float[] nn : n) {
            float[][] v = new float[4][];
            int axis = nn[0] != 0 ? 0 : nn[1] != 0 ? 1 : 2;
            float fixed = (nn[axis] < 0) ? (axis == 0 ? x0 : axis == 1 ? y0 : z0) : (axis == 0 ? x1 : axis == 1 ? y1 : z1);
            int a1 = (axis + 1) % 3, a2 = (axis + 2) % 3;
            float[] lo = {x0, y0, z0}, hi = {x1, y1, z1};
            float[][] uv = {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
            for (int k = 0; k < 4; k++) {
                float[] p = new float[3];
                p[axis] = fixed;
                p[a1] = uv[k][0] == 0 ? lo[a1] : hi[a1];
                p[a2] = uv[k][1] == 0 ? lo[a2] : hi[a2];
                v[k] = p;
            }
            // нормаль обхода (как BBModels.side): (v1−v0)×(v3−v0) — наружу, иначе развернуть
            float[] d1 = {v[1][0] - v[0][0], v[1][1] - v[0][1], v[1][2] - v[0][2]}, d3 = {v[3][0] - v[0][0], v[3][1] - v[0][1], v[3][2] - v[0][2]};
            float[] cr = {d1[1] * d3[2] - d1[2] * d3[1], d1[2] * d3[0] - d1[0] * d3[2], d1[0] * d3[1] - d1[1] * d3[0]};
            if (cr[0] * nn[0] + cr[1] * nn[1] + cr[2] * nn[2] < 0) {
                float[] tmp = v[1];
                v[1] = v[3];
                v[3] = tmp;
                float[] tu = uv[1];
                uv[1] = uv[3];
                uv[3] = tu;
            }
            JsonArray q = new JsonArray();
            q.add(new JsonPrimitive(tex));
            for (int k = 0; k < 4; k++) {
                for (int a = 0; a < 3; a++) q.add(new JsonPrimitive(v[k][a]));
                q.add(new JsonPrimitive(uv[k][0]));
                q.add(new JsonPrimitive(uv[k][1]));
            }
            for (float f : nn) q.add(new JsonPrimitive(f));
            out.add(q);
        }
    }

    static String png(int a, int b) throws Exception {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) img.setRGB(x, y, ((x / 4 + y / 4) & 1) == 0 ? a : b);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "png", o);
        return java.util.Base64.getEncoder().encodeToString(o.toByteArray());
    }

    /** В Verify.bakeModels (без OptiFine), после выпечки: модели из сетки в реестре. */
    static int models(Object baked, Method get, java.lang.reflect.Constructor<?> loc) {
        if (real) try {
            int ok = 0;
            StringBuilder bad = new StringBuilder();
            for (Map.Entry<Integer, Integer> e : realQuads.entrySet()) {
                Object m = get.invoke(baked, loc.newInstance("minecraft:mc189_item_" + e.getKey(), "inventory"));
                int q = quads(m);
                if (m != null && m.getClass().getName().equals("Mc189BakedModel") && q == e.getValue()) ok++;
                else bad.append(" ").append(e.getKey()).append(":").append(cls(m)).append(" ").append(q).append("/").append(e.getValue());
            }
            boolean good = ok == realQuads.size() && Items.baked == realQuads.size();
            p("модели НАСТОЯЩИХ предметов в реестре: " + ok + "/" + realQuads.size() + ", из сетки " + Items.baked + (bad.length() > 0 ? " НЕТ:" + bad : "") + (good ? " — верно" : " — НЕВЕРНО"));
            return good ? 0 : 1;
        } catch (Throwable e) {
            p("модели — ошибка " + e);
            return 1;
        }
        try {
            Object m = get.invoke(baked, loc.newInstance("minecraft:mc189_item_" + MAT, "inventory"));
            Object t = get.invoke(baked, loc.newInstance("minecraft:mc189_item_" + TOOL, "inventory"));
            Object u = get.invoke(baked, loc.newInstance("minecraft:mc189_item_" + UNKNOWN, "inventory"));
            int qm = quads(m), qt = quads(t), qu = quads(u);
            boolean ok = m != null && t != null && u != null && m.getClass().getName().equals("Mc189BakedModel") && t.getClass().getName().equals("Mc189BakedModel")
                    && !u.getClass().getName().equals("Mc189BakedModel") && qm == matQuads && qt == toolQuads && qu > 0 && Items.baked == 4;
            p("модели в реестре: материал " + cls(m) + " " + qm + "/" + matQuads + " граней, инструмент " + cls(t) + " " + qt + "/" + toolQuads
                    + ", неизвестный " + cls(u) + " (кубик, " + qu + " граней), из сетки " + Items.baked + (ok ? " — верно" : " — НЕВЕРНО"));
            return ok ? 0 : 1;
        } catch (Throwable e) {
            p("модели — ошибка " + e);
            return 1;
        }
    }

    static String cls(Object o) {
        return o == null ? "нет" : o.getClass().getSimpleName();
    }

    static int quads(Object m) throws Exception {
        if (m == null) return -1;
        int n = ((List<?>) m.getClass().getMethod("a").invoke(m)).size();
        for (Object f : Class.forName("cq", false, Items.cl()).getEnumConstants())
            n += ((List<?>) m.getClass().getMethod("a", f.getClass()).invoke(m, f)).size();
        return n;
    }

    /**
     * Слоты настоящей отрисовкой (RenderItem игры, невидимый GL-контекст, масштаб окна 4) → game/items-test.png:
     * материал ×37, бур эпический (износ 40 %), бур мифический, бур обычный (износ 90 %), неизвестный, алмазная кирка.
     */
    static Boolean shot(ClassLoader lcl, Object res) {
        if (real) return realShot(lcl, res);
        try {
            final int S = 4, N = 6, W = (4 + N * 20) * S, H = 24 * S;
            pbuffer = new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null);
            ((org.lwjgl.opengl.Pbuffer) pbuffer).makeCurrent();
            Class<?> t = t(lcl), zx = Class.forName("zx", false, lcl);
            Object[] r = (Object[]) t.getMethod("renderer", Class.forName("bni", false, lcl)).invoke(null, res);
            Object fr = Verify.newFont(lcl, res);
            renderer = r;
            font = fr;
            Method stack = t.getMethod("stack", int.class, int.class, int.class, int.class, long.class, float.class, int.class, String.class, String.class, String[].class);
            Method plain = t.getMethod("plain", int.class, int.class, int.class);
            Object[] stacks = {
                    stack.invoke(null, MAT, 37, 0, -1, 0L, 0f, 0, "material", "§fТестовая руда", new String[] {"§7Проверка"}),
                    stack.invoke(null, TOOL, 1, 400, 3, (1L << 63) | 3, 17.5f, 1000, "drill", "§5Тестовый бур", new String[0]),
                    stack.invoke(null, TOOL, 1, 0, 5, (1L << 63) | 5, 20f, 1500, "drill", "§cТестовый бур", new String[0]),
                    stack.invoke(null, TOOL, 1, 900, 0, 1L << 63, 14f, 1000, "drill", "§fТестовый бур", new String[0]),
                    plain.invoke(null, UNKNOWN, 1, 0),
                    plain.invoke(null, 278, 1, 500)};
            Object arr = java.lang.reflect.Array.newInstance(zx, N);
            int[] xs = new int[N], ys = new int[N];
            for (int i = 0; i < N; i++) {
                java.lang.reflect.Array.set(arr, i, stacks[i]);
                xs[i] = 4 + i * 20;
                ys[i] = 4;
            }
            Method model = t.getMethod("model", Object.class, zx);
            String mTool = cls(model.invoke(null, r[0], stacks[1])), mMat = cls(model.invoke(null, r[0], stacks[0])), mUnk = cls(model.invoke(null, r[0], stacks[4]));
            p("модель для слота (ItemModelMesher, бур с износом 400): бур " + mTool + ", материал " + mMat + ", неизвестный " + mUnk);
            boolean meshOk = mTool.equals("Mc189BakedModel") && mMat.equals("Mc189BakedModel") && !mUnk.equals("Mc189BakedModel");
            org.lwjgl.opengl.GL11.glViewport(0, 0, W, H);
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
            org.lwjgl.opengl.GL11.glLoadIdentity();
            org.lwjgl.opengl.GL11.glOrtho(0, W / (double) S, H / (double) S, 0, 1000, 3000);
            org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
            org.lwjgl.opengl.GL11.glLoadIdentity();
            org.lwjgl.opengl.GL11.glTranslatef(0, 0, -2000);
            org.lwjgl.opengl.GL11.glClearColor(0.776f, 0.776f, 0.776f, 1f); // фон окна инвентаря C6C6C6
            org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT | org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT);
            org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
            for (int i = 0; i < N; i++) { // слот как у игры: 18×18, тёмный верх-лево, светлый низ-право, серый 8B8B8B
                rect(xs[i] - 1, ys[i] - 1, 18, 18, 0x373737);
                rect(xs[i], ys[i], 17, 17, 0xFFFFFF);
                rect(xs[i], ys[i], 16, 16, 0x8B8B8B);
            }
            org.lwjgl.opengl.GL11.glColor4f(1, 1, 1, 1);
            Class<?> mine = Class.forName("Mc189Item", false, lcl);
            int ov0 = mine.getField("overlays").getInt(null), fr0 = mine.getField("frames").getInt(null), bar0 = mine.getField("bars").getInt(null);
            t.getMethod("draw", Object.class, Object.class, arr.getClass(), int[].class, int[].class).invoke(null, r[0], fr, arr, xs, ys);
            int ov = mine.getField("overlays").getInt(null) - ov0, frm = mine.getField("frames").getInt(null) - fr0, bars = mine.getField("bars").getInt(null) - bar0;
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
            org.lwjgl.opengl.GL11.glReadPixels(0, 0, W, H, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < H; y++)
                for (int x = 0; x < W; x++) {
                    int o = ((H - 1 - y) * W + x) * 4;
                    img.setRGB(x, y, (buf.get(o) & 255) << 16 | (buf.get(o + 1) & 255) << 8 | (buf.get(o + 2) & 255));
                }
            File out = new File(net.minecraft.launchwrapper.Launch.minecraftHome, "items-test.png");
            javax.imageio.ImageIO.write(img, "png", out);
            // пиксели: рамка (левый край слота), полоска (x+2.5, y+13.5) — первая точка, она цветная при любом износе, предмет — сколько точек не фон в середине слота
            int[] frameAt = new int[N], barAt = new int[N], itemPx = new int[N];
            for (int i = 0; i < N; i++) {
                frameAt[i] = img.getRGB(xs[i] * S + 1, (ys[i] + 8) * S + 1) & 0xFFFFFF;
                barAt[i] = img.getRGB((xs[i] + 2) * S + 1, (ys[i] + 13) * S + 1) & 0xFFFFFF;
                for (int y = (ys[i] + 2) * S; y < (ys[i] + 12) * S; y++)
                    for (int x = (xs[i] + 2) * S; x < (xs[i] + 14) * S; x++) if ((img.getRGB(x, y) & 0xFFFFFF) != 0x8B8B8B) itemPx[i]++;
            }
            boolean frames = frameAt[1] == 0xAA00AA && frameAt[2] == 0xFF5555 && !isFrame(frameAt[0]) && !isFrame(frameAt[3]) && !isFrame(frameAt[4]) && !isFrame(frameAt[5]);
            boolean barsOk = isBar(barAt[1]) && isBar(barAt[3]) && barAt[2] != barAt[1] && (barAt[3] >> 16 & 255) > (barAt[3] >> 8 & 255);
            int min = Integer.MAX_VALUE;
            for (int i = 0; i < N; i++) min = Math.min(min, itemPx[i]);
            boolean drawn = min > 40 * S * S / 4;
            StringBuilder px = new StringBuilder();
            for (int i = 0; i < N; i++) px.append(i == 0 ? "" : ",").append(itemPx[i]);
            p("слоты нарисованы → " + out + ": вызовов overlay " + ov + ", рамок " + frm + ", полосок " + bars + "; рамка эпич./миф. "
                    + String.format("%06X/%06X", frameAt[1], frameAt[2]) + ", полоска 40 %/90 % " + String.format("%06X/%06X", barAt[1], barAt[3])
                    + ", точек предмета " + px + (frames && barsOk && drawn && meshOk && ov == N - 1 && frm == 2 && bars == 2 ? " — верно" : " — НЕВЕРНО"));
            boolean live = live(lcl, t, r, fr, arr, xs, ys, plain, model, W, H, S);
            return live && frames && barsOk && drawn && meshOk && ov == N - 1 && frm == 2 && bars == 2;
        } catch (Throwable e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            p("картинку слотов не сделать: " + c);
            c.printStackTrace(System.out);
            return Boolean.FALSE;
        }
    }

    /** Пиксели под слотом i. */
    static int[] slotPx(int W, int H, int S, int sx, int sy) {
        java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
        org.lwjgl.opengl.GL11.glReadPixels(0, 0, W, H, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
        int red = 0, green = 0;
        for (int y = sy * S; y < (sy + 16) * S; y++)
            for (int x = sx * S; x < (sx + 16) * S; x++) {
                int o = ((H - 1 - y) * W + x) * 4, cr = buf.get(o) & 255, cg = buf.get(o + 1) & 255, cb = buf.get(o + 2) & 255;
                if (cr > 90 && cg < 40 && cb < 40) red++;
                if (cg > 90 && cr < 40 && cb < 40) green++;
            }
        return new int[] {red, green};
    }

    static byte[] solid(int rgb, int size) throws Exception {
        java.awt.image.BufferedImage im = new java.awt.image.BufferedImage(size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < size; y++) for (int x = 0; x < size; x++) im.setRGB(x, y, 0xFF000000 | rgb);
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(im, "png", o);
        return o.toByteArray();
    }

    /** Предмет, появившийся на ходу (LiveItems): красный куб → та же модель зелёной → другой размер текстуры → убран. */
    static boolean live(ClassLoader lcl, Class<?> t, Object[] r, Object fr, Object arr, int[] xs, int[] ys, Method plain, Method model, int W, int H, int S) throws Exception {
        int id = 5501, n = xs.length;
        JsonObject d = new JsonObject();
        d.addProperty("id", id);
        d.addProperty("name", "На ходу");
        JsonArray q = new JsonArray();
        box(q, 0, 0.1f, 0.1f, 0.1f, 0.9f, 0.9f, 0.9f);
        d.add("mesh", mesh(new String[] {"items/live_0"}, q, null));
        boolean ok = true;
        StringBuilder log = new StringBuilder();
        for (int step = 0; step < 4; step++) {
            if (step < 3) {
                Items.defs.put(id, d);
                Items.textures.put("items/live_0", solid(step == 1 ? 0x00FF00 : 0xFF0000, step == 2 ? 40 : 16));
            } else {
                Items.defs.remove(id);
                Items.textures.remove("items/live_0");
            }
            Items.describeAll();
            boolean up = LiveItems.update(r[0], r[1], r[2] == null ? null : Class.forName("bou", false, lcl).getMethod("b").invoke(r[1]));
            org.lwjgl.opengl.GL11.glDepthMask(true);
            org.lwjgl.opengl.GL11.glClearColor(0.3f, 0.3f, 0.3f, 1f);
            org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT | org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT);
            Object st = plain.invoke(null, id, 1, 0);
            Object one = java.lang.reflect.Array.newInstance(st.getClass(), n);
            java.lang.reflect.Array.set(one, 0, st);
            t.getMethod("draw", Object.class, Object.class, arr.getClass(), int[].class, int[].class).invoke(null, r[0], fr, one, xs, ys);
            int[] px = slotPx(W, H, S, xs[0], ys[0]);
            boolean mine = cls(model.invoke(null, r[0], st)).equals("Mc189BakedModel");
            boolean good = up && (step == 3 ? !mine && px[0] + px[1] < 50 : mine && (step == 1 ? px[1] > 300 && px[0] == 0 : px[0] > 300 && px[1] == 0));
            log.append(step == 0 ? "" : ", ").append(new String[] {"новый красный ", "зелёный ", "красный 40×40 ", "убран "}[step]).append(px[0]).append("/").append(px[1]).append(good ? "" : " (НЕ ТО)");
            ok &= good;
        }
        // предмет с анимацией (ItemRigs): вместо красной сетки — зелёная оснастка
        JsonObject anim = new com.google.gson.JsonParser().parse("{\"v\":1,\"tex\":[\"" + java.util.Base64.getEncoder().encodeToString(solid(0x00FF00, 16))
                + "\"],\"bones\":[{\"n\":\"b\",\"p\":-1,\"o\":[8,8,8],\"r\":[0,0,0]}],\"tris\":[[0,0,2,2,8,0,0,14,2,8,1,0,14,14,8,1,1,0,0,1],[0,0,2,2,8,0,0,14,14,8,1,1,2,14,8,0,1,0,0,1]],"
                + "\"anims\":[{\"n\":\"spin\",\"loop\":1,\"len\":2,\"ch\":[[0,0,[[0,0,0,0,0],[2,0,0,360,0]]]]}],\"lo\":[2,2,8],\"hi\":[14,14,8]}").getAsJsonObject();
        d.add("rig", anim);
        Items.defs.put(id, d);
        Items.textures.put("items/live_0", solid(0xFF0000, 16));
        Items.describeAll();
        boolean animOk = HookTransformer.injectedItemAnim && LiveItems.update(r[0], r[1], Class.forName("bou", false, lcl).getMethod("b").invoke(r[1]));
        org.lwjgl.opengl.GL11.glDepthMask(true);
        org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT | org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT);
        Object ast = plain.invoke(null, id, 1, 0), aone = java.lang.reflect.Array.newInstance(ast.getClass(), n);
        java.lang.reflect.Array.set(aone, 0, ast);
        java.lang.reflect.Array.set(aone, 1, plain.invoke(null, TOOL, 1, 0)); // следующий предмет — снова из атласа
        t.getMethod("draw", Object.class, Object.class, arr.getClass(), int[].class, int[].class).invoke(null, r[0], fr, aone, xs, ys);
        int[] apx = slotPx(W, H, S, xs[0], ys[0]);
        ItemRigs.Item ai = ItemRigs.get(id);
        animOk &= apx[1] > 200 && apx[0] == 0 && ai != null && ai.anim.name.equals("spin") && Math.abs(ai.rig.pose(ai.anim, 2.5f)[0][2] - 90) < 1;
        Items.defs.remove(id);
        Items.textures.remove("items/live_0");
        Items.describeAll();
        LiveItems.update(r[0], r[1], Class.forName("bou", false, lcl).getMethod("b").invoke(r[1]));
        p("предмет с анимацией: точек сетки/оснастки " + apx[0] + "/" + apx[1] + (animOk ? " — верно" : " — НЕВЕРНО"));
        ok &= animOk;
        // положение предмета (Hands): слот у модели — вдвое меньше, потом обратно
        Object mm = r[1];
        java.lang.reflect.Field fReg = mm.getClass().getDeclaredField("a");
        fReg.setAccessible(true);
        Hands.testRegistry = fReg.get(mm);
        String loc = "minecraft:mc189_item_" + TOOL + "#inventory";
        int[] seen = new int[3];
        float[][] was = Hands.get(loc, false);
        for (int step = 0; step < 3; step++) {
            if (step == 1) Hands.onPayload(("{\"" + loc + "\":{\"gui\":[0,0,0,0,0,0,0.5,0.5,0.5]}}").getBytes("UTF-8"));
            if (step == 2) Hands.onPayload("{}".getBytes("UTF-8"));
            org.lwjgl.opengl.GL11.glDepthMask(true);
            org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT | org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT);
            Object st = plain.invoke(null, TOOL, 1, 0);
            Object one = java.lang.reflect.Array.newInstance(st.getClass(), n);
            java.lang.reflect.Array.set(one, 0, st);
            t.getMethod("draw", Object.class, Object.class, arr.getClass(), int[].class, int[].class).invoke(null, r[0], fr, one, xs, ys);
            java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
            org.lwjgl.opengl.GL11.glReadPixels(0, 0, W, H, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
            int bg = buf.getInt(0);
            for (int k = 0; k < W * H; k++) if (buf.getInt(k * 4) != bg) seen[step]++;
        }
        boolean hands = seen[1] > 0 && seen[1] < seen[0] / 2 && seen[2] == seen[0] && java.util.Arrays.deepEquals(was, Hands.get(loc, false));
        Hands.testRegistry = null;
        p("положение предмета на ходу: точек " + seen[0] + " → меньше " + seen[1] + " → обратно " + seen[2] + (hands ? " — верно" : " — НЕВЕРНО"));
        ok &= hands;
        p("модель на ходу, без перезагрузки ресурсов: " + log + (ok ? " — верно" : " — НЕВЕРНО"));
        return ok;
    }

    /**
     * Все настоящие предметы в слотах (game/items-real.png, масштаб 4): материалы ×64, инструменты по редкостям 0..5
     * с износом 0/20/40/60/80/100 %, плюс крупно (масштаб 12) первые предметы каждого вида — game/items-real-big.png.
     */
    static Boolean realShot(ClassLoader lcl, Object res) {
        try {
            Class<?> t = t(lcl), zx = Class.forName("zx", false, lcl);
            Method stack = t.getMethod("stack", int.class, int.class, int.class, int.class, long.class, float.class, int.class, String.class, String.class, String[].class);
            java.util.List<Object> list = new java.util.ArrayList<Object>();
            String[] col = {"§f", "§a", "§9", "§5", "§6", "§c"};
            for (Map.Entry<Integer, JsonObject> e : new java.util.TreeMap<Integer, JsonObject>(Items.defs).entrySet()) {
                JsonObject d = e.getValue();
                String nm = Items.str(d, "name", "?");
                if (Items.isTool(e.getKey())) {
                    int dmax = d.has("durability") ? d.get("durability").getAsInt() : 1000;
                    for (int r = 0; r <= 5; r++)
                        list.add(stack.invoke(null, e.getKey(), 1, dmax * r / 5, r, (1L << 63) | r, 10f, dmax, Items.str(d, "tool", "drill"), col[r] + nm, new String[0]));
                } else list.add(stack.invoke(null, e.getKey(), 64, 0, -1, 0L, 0f, 0, "material", "§f" + nm, new String[0]));
            }
            // один GL-контекст на обе картинки (атлас текстур живёт в нём)
            pbuffer = new org.lwjgl.opengl.Pbuffer(2400, 600, new org.lwjgl.opengl.PixelFormat(8, 24, 0), null);
            ((org.lwjgl.opengl.Pbuffer) pbuffer).makeCurrent();
            Object[] r = (Object[]) t.getMethod("renderer", Class.forName("bni", false, lcl)).invoke(null, res);
            Object fr = Verify.newFont(lcl, res);
            renderer = r;
            font = fr;
            boolean a = grid(t, zx, r[0], fr, list, 10, 4, "items-real.png");
            java.util.List<Object> big = new java.util.ArrayList<Object>();
            for (Object o : list) if (big.size() < 8) big.add(o);
            if (!list.isEmpty()) big.add(list.get(list.size() - 1));
            boolean b = grid(t, zx, r[0], fr, big, big.size(), 12, "items-real-big.png");
            return a && b;
        } catch (Throwable e) {
            Throwable c = e;
            while (c.getCause() != null) c = c.getCause();
            p("картинку настоящих предметов не сделать: " + c);
            c.printStackTrace(System.out);
            return Boolean.FALSE;
        }
    }

    static boolean grid(Class<?> t, Class<?> zx, Object ri, Object fr, java.util.List<Object> list, int cols, int S, String file) throws Exception {
        int n = list.size(), rows = (n + cols - 1) / cols, W = (4 + cols * 20) * S, H = (4 + rows * 20) * S;
        if (W > 2400 || H > 600) throw new IllegalStateException("картинка " + W + "×" + H + " больше буфера");
        Object arr = java.lang.reflect.Array.newInstance(zx, n);
        int[] xs = new int[n], ys = new int[n];
        for (int i = 0; i < n; i++) {
            java.lang.reflect.Array.set(arr, i, list.get(i));
            xs[i] = 4 + (i % cols) * 20;
            ys[i] = 4 + (i / cols) * 20;
        }
        org.lwjgl.opengl.GL11.glViewport(0, 0, W, H);
        org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_PROJECTION);
        org.lwjgl.opengl.GL11.glLoadIdentity();
        org.lwjgl.opengl.GL11.glOrtho(0, W / (double) S, H / (double) S, 0, 1000, 3000);
        org.lwjgl.opengl.GL11.glMatrixMode(org.lwjgl.opengl.GL11.GL_MODELVIEW);
        org.lwjgl.opengl.GL11.glLoadIdentity();
        org.lwjgl.opengl.GL11.glTranslatef(0, 0, -2000);
        org.lwjgl.opengl.GL11.glClearColor(0.776f, 0.776f, 0.776f, 1f);
        org.lwjgl.opengl.GL11.glClear(org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT | org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT);
        org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        for (int i = 0; i < n; i++) {
            rect(xs[i] - 1, ys[i] - 1, 18, 18, 0x373737);
            rect(xs[i], ys[i], 17, 17, 0xFFFFFF);
            rect(xs[i], ys[i], 16, 16, 0x8B8B8B);
        }
        org.lwjgl.opengl.GL11.glColor4f(1, 1, 1, 1);
        t.getMethod("draw", Object.class, Object.class, arr.getClass(), int[].class, int[].class).invoke(null, ri, fr, arr, xs, ys);
        java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
        org.lwjgl.opengl.GL11.glReadPixels(0, 0, W, H, org.lwjgl.opengl.GL11.GL_RGBA, org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, buf);
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int o = ((H - 1 - y) * W + x) * 4;
                img.setRGB(x, y, (buf.get(o) & 255) << 16 | (buf.get(o + 1) & 255) << 8 | (buf.get(o + 2) & 255));
            }
        File out = new File(net.minecraft.launchwrapper.Launch.minecraftHome, file);
        javax.imageio.ImageIO.write(img, "png", out);
        int empty = 0, minPx = Integer.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            int px = 0;
            for (int y = (ys[i] + 2) * S; y < (ys[i] + 12) * S; y++)
                for (int x = (xs[i] + 2) * S; x < (xs[i] + 14) * S; x++) if ((img.getRGB(x, y) & 0xFFFFFF) != 0x8B8B8B) px++;
            minPx = Math.min(minPx, px);
            if (px < 30 * S * S / 4) empty++;
        }
        p("настоящие предметы нарисованы → " + out + ": слотов " + n + ", пустых " + empty + ", мин. точек " + minPx + (empty == 0 ? " — верно" : " — НЕВЕРНО"));
        return empty == 0;
    }

    static boolean isFrame(int c) {
        for (int f : new int[] {0x55FF55, 0x5555FF, 0xAA00AA, 0xFFAA00, 0xFF5555}) if (c == f) return true;
        return false;
    }

    static boolean isBar(int c) {
        return c != 0x8B8B8B && (c & 255) == 0 && ((c >> 8 & 255) > 0 || (c >> 16 & 255) > 0);
    }

    static void rect(int x, int y, int w, int h, int rgb) {
        org.lwjgl.opengl.GL11.glColor4f((rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f, 1f);
        org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        org.lwjgl.opengl.GL11.glVertex3f(x, y, 0);
        org.lwjgl.opengl.GL11.glVertex3f(x, y + h, 0);
        org.lwjgl.opengl.GL11.glVertex3f(x + w, y + h, 0);
        org.lwjgl.opengl.GL11.glVertex3f(x + w, y, 0);
        org.lwjgl.opengl.GL11.glEnd();
    }

    private VerifyItems() {}
}
