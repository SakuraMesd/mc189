package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import net.minecraft.launchwrapper.Launch;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.util.*;

/**
 * Свои предметы с сервера (docs/ITEMS-V1.md §7–8), клиентская часть.
 *  - Пул: в конце Item.registerItems (через Blocks.registerItems) — 1000 предметов Mc189Item (loader/src-mc), id 5000..5999,
 *    имя mc189_item_<id>. Без описания — «Неизвестный предмет», модель-кубик.
 *  - MC189|Hello → C→S MC189|ItemsHave: 32 байта sha256 пакета из кэша (нули — кэша нет).
 *  - S→C MC189|Items: zlib(JSON {"hash","items":[…],"textures":{ключ: base64 PNG}}), или частями MC189|ItemsP:
 *    u16 номер части (с 0), u16 всего частей, байты (склеенные части — тот же zlib-поток; server/src/items.rs).
 *  - Кэш: <папка игры>/mc189-cache/items/items.json (без textures) + textures/<ключ>.png. Подключён ресурс-паком
 *    Mc189ItemPack (вставка в начало Minecraft.refreshResources): текстуры + models/item/mc189_item_<id>.json, чьи
 *    ссылки кладут текстуры в атлас блоков/предметов. Новый пакет с сервера → одна перезагрузка ресурсов (как F3+T).
 *    При запуске игры кэш грузится до первой загрузки ресурсов — перезагрузки нет.
 *  - Модели: в конце ModelBakery.setupModelRegistry (через BBModels.inject) — из mesh (как BBModels.build), повороты
 *    из display .bbmodel (переведены в правила 1.8.9), иначе как у блока / ванильной кирки.
 *  - Рамка редкости и полоска прочности — Mc189Item.overlay (вставка в конец RenderItem.renderItemOverlayIntoGUI).
 */
public final class Items {
    static final int FIRST = 5000, COUNT = 1000;
    static final Charset UTF8 = Charset.forName("UTF-8");

    /** Mc189Item по индексу id − 5000 */
    static Object[] pool;
    static Object meshDef, pack;
    /** описания с сервера: id → объект предмета из пакета */
    static final Map<Integer, JsonObject> defs = new HashMap<Integer, JsonObject>();
    /** hex sha256 текущего пакета (null — нет) */
    static volatile String hash;
    /** папка кэша (проверка подменяет) */
    static File cacheDir;
    static boolean cacheTried;
    /** проверка без окна: не перезагружать ресурсы */
    static boolean noRefresh;
    /** счётчики: принято пакетов, перезагрузок ресурсов, моделей из сетки в последней выпечке */
    static volatile int received, reloads, baked;
    static volatile String lastError;
    static volatile boolean hashOk;

    static ClassLoader cl() {
        return Launch.classLoader != null ? Launch.classLoader : Items.class.getClassLoader();
    }

    static File dir() {
        if (cacheDir != null) return cacheDir;
        File home = Launch.minecraftHome != null ? Launch.minecraftHome : new File(".");
        return new File(home, "mc189-cache" + File.separator + "items");
    }

    // ---------- пул предметов ----------

    /** Вызывается в конце Item.registerItems (Blocks.registerItems). */
    public static void registerItems() {
        try {
            if (pool != null) return;
            Class<?> item = Class.forName("zw", false, cl()), mine = Class.forName("Mc189Item", true, cl());
            Method reg = Blocks.m(item, "a", int.class, String.class, item);
            Constructor<?> k = mine.getConstructor(int.class);
            Object[] p = new Object[COUNT];
            for (int i = 0; i < COUNT; i++) {
                p[i] = k.newInstance(FIRST + i);
                reg.invoke(null, FIRST + i, "mc189_item_" + (FIRST + i), p[i]);
            }
            pool = p;
            System.out.println("[items] пул своих предметов: " + COUNT + " (id " + FIRST + "…" + (FIRST + COUNT - 1) + ")");
            loadCache();
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            System.err.println("[items] пул не зарегистрирован: " + t);
            t.printStackTrace();
        }
    }

    /** Вызывается в конце RenderItem.registerItems (Blocks.registerItemModels): модели по id через ItemMeshDefinition. */
    public static void registerModels(Object renderItem) {
        try {
            if (pool == null) return;
            Class<?> item = Class.forName("zw", false, cl()), mesher = Class.forName("bfo", false, cl());
            Class<?> def = Class.forName("bfp", false, cl()), mrl = Class.forName("bov", false, cl());
            if (meshDef == null) meshDef = Class.forName("Mc189ItemMesh", true, cl()).getConstructor().newInstance();
            Object ms = Blocks.m(renderItem.getClass(), "a").invoke(renderItem);
            Method byDef = Blocks.m(mesher, "a", item, def), byMeta = Blocks.m(mesher, "a", item, int.class, mrl);
            Method loc = meshDef.getClass().getMethod("loc", int.class);
            for (int i = 0; i < COUNT; i++) {
                byDef.invoke(ms, pool[i], meshDef);
                byMeta.invoke(ms, pool[i], 0, loc.invoke(meshDef, FIRST + i));
            }
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            System.err.println("[items] модели предметов не зарегистрированы: " + t);
        }
    }

    /** Ресурс-пак предметов (один на игру). */
    static Object pack() throws Exception {
        if (pack == null) {
            pack = Class.forName("Mc189ItemPack", true, cl()).getConstructor().newInstance();
            rebuildPack();
        }
        return pack;
    }

    /** Вшито в начало Minecraft.refreshResources: кэш (один раз) и свой пак в defaultResourcePacks. */
    @SuppressWarnings("unchecked")
    public static void beforeRefresh(Object mc) {
        Join.boot("перезагрузка ресурсов: начало");
        try {
            loadCache();
            Field f = mc.getClass().getDeclaredField("aA");
            f.setAccessible(true);
            List<Object> packs = (List<Object>) f.get(mc);
            Object p = pack();
            if (packs != null && !packs.contains(p)) packs.add(p);
            Guns.addPack(packs); // домен tacz189 (ассеты оружия из jar загрузчика)
            Blocks.addSoundPack(packs); // домен mc189s (звуки блоков 26.3)
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            System.err.println("[items] пак предметов не подключён: " + t);
        }
    }

    // ---------- кэш ----------

    static void loadCache() {
        if (cacheTried) return;
        cacheTried = true;
        File d = dir(), f = new File(d, "items.json");
        if (!f.isFile()) return;
        try {
            JsonObject o = new JsonParser().parse(new String(read(f), UTF8)).getAsJsonObject();
            Map<String, byte[]> tex = new HashMap<String, byte[]>();
            File td = new File(d, "textures");
            readTextures(td, "", tex);
            apply(o, tex, false);
            System.out.println("[items] кэш: " + defs.size() + " предметов, текстур " + tex.size() + ", hash " + shortHash());
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            System.err.println("[items] кэш не прочитан: " + t);
        }
    }

    static void readTextures(File dir, String prefix, Map<String, byte[]> out) throws Exception {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) readTextures(f, prefix + f.getName() + "/", out);
            else if (f.getName().endsWith(".png")) out.put(prefix + f.getName().substring(0, f.getName().length() - 4), read(f));
        }
    }

    static void writeCache(JsonObject o, Map<String, byte[]> tex) throws Exception {
        File d = dir(), td = new File(d, "textures");
        delete(td);
        td.mkdirs();
        JsonObject meta = new JsonObject();
        for (Map.Entry<String, JsonElement> e : o.entrySet()) if (!e.getKey().equals("textures")) meta.add(e.getKey(), e.getValue());
        File tmp = new File(d, "items.json.tmp");
        write(tmp, meta.toString().getBytes(UTF8));
        for (Map.Entry<String, byte[]> e : tex.entrySet()) {
            if (e.getKey().contains("..")) continue;
            File f = new File(td, e.getKey().replace('/', File.separatorChar) + ".png");
            f.getParentFile().mkdirs();
            write(f, e.getValue());
        }
        File dst = new File(d, "items.json");
        dst.delete();
        if (!tmp.renameTo(dst)) throw new java.io.IOException("не переименовать " + tmp);
    }

    static void delete(File f) {
        File[] fs = f.listFiles();
        if (fs != null) for (File c : fs) delete(c);
        f.delete();
    }

    static byte[] read(File f) throws Exception {
        InputStream in = new FileInputStream(f);
        try {
            return readAll(in);
        } finally {
            in.close();
        }
    }

    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[65536];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        return o.toByteArray();
    }

    static void write(File f, byte[] data) throws Exception {
        f.getParentFile().mkdirs();
        FileOutputStream o = new FileOutputStream(f);
        try {
            o.write(data);
        } finally {
            o.close();
        }
    }

    // ---------- сообщения ----------

    /** C→S MC189|ItemsHave: sha256 пакета из кэша или нули. */
    static byte[] have() {
        byte[] b = new byte[32];
        String h = hash;
        if (h != null && h.length() == 64) {
            for (int i = 0; i < 32; i++) b[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        }
        return b;
    }

    /** На MC189|Hello (главный поток). */
    static void hello(Object handler) {
        try {
            parts = null;
            Tall.sendBytes(handler, "MC189|ItemsHave", have());
        } catch (Throwable t) {
            System.err.println("[items] ItemsHave не отправлен: " + t);
        }
    }

    static byte[][] parts;

    /** MC189|Items / MC189|ItemsP (главный поток). */
    static void onPayload(String ch, byte[] d) {
        try {
            if (ch.equals("MC189|Items")) {
                parts = null;
                receive(d);
            } else if (ch.equals("MC189|ItemsP")) {
                if (d.length < 4) return;
                int idx = (d[0] & 255) << 8 | (d[1] & 255), total = (d[2] & 255) << 8 | (d[3] & 255);
                if (total == 0 || idx >= total) return;
                if (parts == null || parts.length != total) parts = new byte[total][];
                parts[idx] = Arrays.copyOfRange(d, 4, d.length);
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                for (byte[] p : parts) {
                    if (p == null) return; // ждём остальные
                    all.write(p);
                }
                parts = null;
                receive(all.toByteArray());
            }
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            System.err.println("[items] пакет предметов не принят: " + t);
            t.printStackTrace();
        }
    }

    static void receive(byte[] z) throws Exception {
        java.util.zip.Inflater inf = new java.util.zip.Inflater();
        inf.setInput(z);
        ByteArrayOutputStream o = new ByteArrayOutputStream(z.length * 4);
        byte[] b = new byte[65536];
        while (!inf.finished()) {
            int n = inf.inflate(b);
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) throw new java.io.IOException("обрезанный zlib");
            o.write(b, 0, n);
            if (o.size() > 64 << 20) throw new java.io.IOException("пакет больше 64 МБ");
        }
        inf.end();
        String text = new String(o.toByteArray(), UTF8);
        hashOk = checkHash(text);
        JsonObject obj = new JsonParser().parse(text).getAsJsonObject();
        if (!hashOk) System.err.println("[items] хэш пакета не сошёлся (принимаю как есть)");
        Map<String, byte[]> tex = new HashMap<String, byte[]>();
        if (obj.has("textures") && obj.get("textures").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : obj.getAsJsonObject("textures").entrySet()) {
                try {
                    tex.put(e.getKey(), Base64.getDecoder().decode(e.getValue().getAsString()));
                } catch (IllegalArgumentException bad) {
                    System.err.println("[items] текстура " + e.getKey() + ": не base64");
                }
            }
        }
        String old = hash;
        received++;
        apply(obj, tex, true);
        try {
            writeCache(obj, tex);
        } catch (Throwable t) {
            System.err.println("[items] кэш не записан: " + t);
        }
        System.out.println("[items] пакет с сервера: " + defs.size() + " предметов, текстур " + tex.size() + ", hash " + shortHash()
                + (hashOk ? "" : " (хэш НЕ сошёлся)"));
        // новые модели — сразу, на ходу; не вышло — перезагрузка ресурсов
        if (hash != null && !hash.equals(old) && !noRefresh && !LiveItems.update()) refresh();
    }

    /** Хэш по правилу сервера: убрать {"hash":"<64 hex>", и вернуть «{» — sha256 этих байт. */
    static boolean checkHash(String text) throws Exception {
        String pre = "{\"hash\":\"";
        if (!text.startsWith(pre) || text.length() < pre.length() + 65) return false;
        String h = text.substring(pre.length(), pre.length() + 64);
        String rest = text.substring(pre.length() + 65); // после закрывающей кавычки
        if (rest.startsWith(",")) rest = rest.substring(1);
        byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(("{" + rest).getBytes(UTF8));
        return hex(d).equals(h);
    }

    static String hex(byte[] d) {
        StringBuilder s = new StringBuilder();
        for (byte x : d) s.append(String.format("%02x", x & 255));
        return s.toString();
    }

    static String shortHash() {
        String h = hash;
        return h == null ? "—" : h.length() > 12 ? h.substring(0, 12) : h;
    }

    /** Перезагрузка ресурсов игры (как F3+T) на главном потоке. */
    static void refresh() {
        if (noRefresh) return;
        try {
            Class<?> cMc = Class.forName("ave", false, cl());
            Field inst = cMc.getDeclaredField("S");
            inst.setAccessible(true);
            Object mc = inst.get(null);
            if (mc == null) return;
            Method r = cMc.getDeclaredMethod("e");
            r.setAccessible(true);
            reloads++;
            long t0 = System.nanoTime();
            r.invoke(mc);
            System.out.println("[items] ресурсы перезагружены за " + (System.nanoTime() - t0) / 1000000 + " мс");
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            System.err.println("[items] перезагрузка ресурсов: " + t);
        }
    }

    // ---------- применение пакета ----------

    /** Описания предметов, текстуры и модели-описания для пака. */
    static synchronized void apply(JsonObject o, Map<String, byte[]> tex, boolean fromNet) throws Exception {
        Map<Integer, JsonObject> nd = new HashMap<Integer, JsonObject>();
        JsonArray items = o.has("items") && o.get("items").isJsonArray() ? o.getAsJsonArray("items") : new JsonArray();
        for (JsonElement e : items) {
            if (!e.isJsonObject()) continue;
            JsonObject it = e.getAsJsonObject();
            int id = it.has("id") ? it.get("id").getAsInt() : -1;
            if (id < FIRST || id >= FIRST + COUNT - 1) continue;
            nd.put(id, it);
        }
        defs.clear();
        defs.putAll(nd);
        String h = o.has("hash") && o.get("hash").isJsonPrimitive() ? o.get("hash").getAsString() : null;
        hash = null; // пока пакет не применён целиком — «нет кэша» (сервер пришлёт заново)
        textures = tex;
        describeAll();
        rebuildPack();
        // хэш — только если все текстуры моделей на месте и читаются (иначе битый кэш жил бы, пока пакет не сменится)
        hash = texturesComplete() ? h : null;
    }

    static boolean texturesComplete() {
        for (Integer id : defs.keySet()) {
            JsonObject m = mesh(id);
            if (m == null) continue;
            for (JsonElement t : m.getAsJsonArray("tex")) {
                byte[] png = textures.get(t.getAsString());
                try {
                    if (png == null || javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png)) == null) return false;
                } catch (Exception e) {
                    return false;
                }
            }
        }
        return true;
    }

    static Map<String, byte[]> textures = new HashMap<String, byte[]>();

    static void describeAll() throws Exception {
        if (pool == null) return;
        Class<?> item = Class.forName("zw", false, cl()), tabs = Class.forName("yz", true, cl());
        Method describe = pool[0].getClass().getMethod("describe", String.class, int.class, String.class, String.class);
        Method tab = Blocks.m(item, "a", tabs);
        Object tools = Blocks.f(tabs, "i"), mats = Blocks.f(tabs, "l"), tacz = taczTab();
        for (int i = 0; i < COUNT; i++) {
            JsonObject d = defs.get(FIRST + i);
            if (d == null) {
                describe.invoke(pool[i], null, 64, null, null);
                tab.invoke(pool[i], (Object) null);
                continue;
            }
            String kind = str(d, "kind", "material"), tool = str(d, "tool", null);
            boolean isTool = kind.equals("tool") || tool != null;
            int stack = isTool ? 1 : d.has("stack") ? d.get("stack").getAsInt() : 64;
            describe.invoke(pool[i], str(d, "name", "mc189_item_" + (FIRST + i)), stack, kind, tool);
            // "tab":"tacz" — своя вкладка TaCZ (страница 2 творческого инвентаря, loader/src-mc/Mc189Tab.java)
            Object t = "tacz".equals(str(d, "tab", null)) && tacz != null ? tacz : isTool ? tools : mats;
            tab.invoke(pool[i], t);
        }
    }

    /** вкладка TaCZ (Mc189Tab.TACZ) или null, если массив вкладок не расширен */
    static Object taczTab() {
        try {
            return Class.forName("Mc189Tab", true, cl()).getField("TACZ").get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    static String str(JsonObject o, String k, String def) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : def;
    }

    static JsonObject mesh(int id) {
        JsonObject d = defs.get(id);
        if (d == null || !d.has("mesh") || !d.get("mesh").isJsonObject()) return null;
        JsonObject m = d.getAsJsonObject("mesh");
        return m.has("quads") && m.has("tex") && m.getAsJsonArray("tex").size() > 0 ? m : null;
    }

    static boolean isTool(int id) {
        JsonObject d = defs.get(id);
        return d != null && ("tool".equals(str(d, "kind", "")) || d.has("tool"));
    }

    /** Содержимое пака: текстуры, заглушка, models/item/mc189_item_<id>.json на все 1000 id. */
    static void rebuildPack() throws Exception {
        if (pack == null) return;
        Map<String, byte[]> files = new HashMap<String, byte[]>();
        for (Map.Entry<String, byte[]> e : textures.entrySet()) files.put("textures/" + e.getKey() + ".png", e.getValue());
        files.put("textures/items/mc189_unknown.png", unknownPng());
        files.put("textures/" + LiveItems.LIVE + ".png", livePng());
        byte[] unknown = unknownModel().toString().getBytes(UTF8);
        for (int id = FIRST; id < FIRST + COUNT; id++) {
            JsonObject m = mesh(id);
            files.put("models/item/mc189_item_" + id + ".json", m == null ? unknown : itemModel(m, isTool(id)).toString().getBytes(UTF8));
        }
        // последний id — не предмет: его модель держит в атласе запас места под модели на ходу (LiveItems)
        JsonObject live = new JsonObject();
        JsonArray lt = new JsonArray();
        lt.add(new JsonPrimitive(LiveItems.LIVE));
        live.add("tex", lt);
        files.put("models/item/mc189_item_" + (FIRST + COUNT - 1) + ".json", itemModel(live, false).toString().getBytes(UTF8));
        Class.forName("Mc189ItemPack", true, cl()).getField("files").set(null, files);
    }

    static byte[] livePng;

    /** Пустая прозрачная картинка — запас места в атласе. */
    static byte[] livePng() throws Exception {
        if (livePng != null) return livePng;
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(LiveItems.SIZE, LiveItems.SIZE, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", o);
        return livePng = o.toByteArray();
    }

    static byte[] unknownPng;

    /** 16×16: серый кубик с фиолетовым «?» — неизвестный предмет. */
    static byte[] unknownPng() throws Exception {
        if (unknownPng != null) return unknownPng;
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        String[] q = {
                "................", "................", "......####......", ".....##..##.....", ".........##.....", "........##......",
                ".......##.......", ".......##.......", "................", ".......##.......", ".......##.......", "................",
                "................", "................", "................", "................"};
        for (int y = 0; y < 16; y++)
            for (int x = 0; x < 16; x++) {
                boolean edge = x == 0 || y == 0 || x == 15 || y == 15;
                int c = q[y].charAt(x) == '#' ? 0xFFD040FF : edge ? 0xFF3A3A44 : ((x + y) & 1) == 0 ? 0xFF6A6A78 : 0xFF626270;
                img.setRGB(x, y, c);
            }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "png", o);
        return unknownPng = o.toByteArray();
    }

    // повороты в руке по умолчанию (правила 1.8.9): блок — как камень, инструмент — как алмазная кирка
    static final float[][] BLOCK_THIRD = {{10, -45, 170}, {0, 1.5f, -2.75f}, {0.375f, 0.375f, 0.375f}};
    static final float[][] TOOL_THIRD = {{0, 90, -35}, {0, 1.25f, -3.5f}, {0.85f, 0.85f, 0.85f}};
    static final float[][] TOOL_FIRST = {{0, -135, 25}, {0, 4, 2}, {1.7f, 1.7f, 1.7f}};
    /** как у ванильного block.json 1.8 (вид от первого лица) */
    static final float[][] BLOCK_FIRST = {{0, 45, 0}, {0, 0, 0}, {0.4f, 0.4f, 0.4f}};
    /** инструмент в окне — плоско, как у игры (снимает поворот «как у блока»: см. convert) */
    static final float[][] TOOL_GUI = {{-30, 135, 0}, {0, 0, 0}, {1.6f, 1.6f, 1.6f}};

    static JsonObject unknownModel() {
        JsonObject o = new JsonObject();
        o.addProperty("parent", "block/cube_all");
        JsonObject t = new JsonObject();
        t.addProperty("all", "items/mc189_unknown");
        o.add("textures", t);
        JsonObject d = new JsonObject();
        d.add("thirdperson", tr(BLOCK_THIRD));
        o.add("display", d);
        return o;
    }

    /** Модель-описание: на каждую текстуру сетки — пустой элемент (чтобы текстура попала в атлас) и повороты. */
    static JsonObject itemModel(JsonObject mesh, boolean tool) {
        JsonObject o = new JsonObject(), t = new JsonObject();
        JsonArray tex = mesh.getAsJsonArray("tex"), els = new JsonArray();
        for (int i = 0; i < tex.size(); i++) {
            String name = tex.get(i).getAsString();
            if (i == 0) t.addProperty("particle", name);
            t.addProperty("t" + i, name);
            JsonObject el = new JsonObject(), faces = new JsonObject(), face = new JsonObject();
            el.add("from", arr(8, 8, 8));
            el.add("to", arr(8, 8, 8));
            face.addProperty("texture", "#t" + i);
            faces.add("down", face);
            el.add("faces", faces);
            els.add(el);
        }
        o.add("textures", t);
        o.add("elements", els);
        o.add("display", display(mesh.get("display"), tool));
        return o;
    }

    /** display .bbmodel (правила 1.9+) → display 1.8.9; недостающее — по умолчанию. */
    static JsonObject display(JsonElement src, boolean tool) {
        JsonObject out = new JsonObject();
        if (src != null && src.isJsonObject()) {
            JsonObject s = src.getAsJsonObject();
            String[][] keys = {{"head", "head"}, {"gui", "gui"}, {"ground", "ground"}, {"fixed", "fixed"}};
            for (String[] k : keys) {
                if (out.has(k[1]) || !s.has(k[0]) || !s.get(k[0]).isJsonObject()) continue;
                float[][] v = read(s.getAsJsonObject(k[0]));
                out.add(k[1], tr(convert(v, k[1].equals("gui"))));
            }
            // руки (правая, 1-е/3-е лицо): в 1.9+ у поз в руке другие точки отсчёта, простым переводом поворотов
            // их не получить — переводим относительно ванильного handheld: X = H8 · H9⁻¹ · D (hand)
            if (s.has("thirdperson_righthand") && s.get("thirdperson_righthand").isJsonObject())
                out.add("thirdperson", tr(hand(read(s.getAsJsonObject("thirdperson_righthand")), HANDHELD9_THIRD, half(TOOL_THIRD))));
            if (s.has("firstperson_righthand") && s.get("firstperson_righthand").isJsonObject())
                out.add("firstperson", tr(hand(read(s.getAsJsonObject("firstperson_righthand")), HANDHELD9_FIRST, half(TOOL_FIRST))));
        }
        // модель объёмная (isGui3d): ItemRenderer 1.8.9 для таких в руке сам масштабирует ×2 — у поз инструмента
        // (ванильный handheld.json рассчитан на плоский предмет) масштаб и сдвиг делим пополам
        if (!out.has("thirdperson")) out.add("thirdperson", tr(tool ? half(TOOL_THIRD) : BLOCK_THIRD));
        if (!out.has("firstperson")) out.add("firstperson", tr(tool ? half(TOOL_FIRST) : BLOCK_FIRST));
        if (tool && !out.has("gui")) out.add("gui", tr(TOOL_GUI));
        return out;
    }

    /** ванильный item/handheld.json 1.9+ (правая рука) — пара к TOOL_THIRD / TOOL_FIRST 1.8.9 */
    static final float[][] HANDHELD9_THIRD = {{0, -90, 55}, {0, 4, 0.5f}, {0.85f, 0.85f, 0.85f}};
    static final float[][] HANDHELD9_FIRST = {{0, -90, 25}, {1.13f, 3.2f, 1.13f}, {0.68f, 0.68f, 0.68f}};

    /**
     * Поза в руке из .bbmodel (правила 1.9+, d) → 1.8.9. Отрисовка руки у версий разная (P8, P9), но ванильный
     * инструмент выглядит одинаково: P8·h8 ≈ P9·h9. Значит, нужна поза X = h8 · h9⁻¹ · d, где поза — аффинное
     * v → t + R·S·v (сдвиг в пикселях, R 1.9: Rx·Ry·Rz, 1.8.9: Ry·Rx·Rz). При d = h9 выходит ровно h8.
     */
    static float[][] hand(float[][] d, float[][] h9, float[][] h8) {
        double[][] r8 = mul(mul(rot(2, h8[0][1]), rot(1, h8[0][0])), rot(3, h8[0][2]));
        double[][] r9 = mul(mul(rot(1, h9[0][0]), rot(2, h9[0][1])), rot(3, h9[0][2]));
        double[][] rd = mul(mul(rot(1, d[0][0]), rot(2, d[0][1])), rot(3, d[0][2]));
        double[][] r9t = new double[3][3];
        for (int i = 0; i < 3; i++) for (int j = 0; j < 3; j++) r9t[i][j] = r9[j][i];
        double[][] a = mul(r8, r9t); // поворот h8·h9⁻¹
        double k = h8[2][0] / h9[2][0]; // масштабы ванильных поз равные по осям
        double[][] q = mul(a, rd);
        double[] dt = {d[1][0] - h9[1][0], d[1][1] - h9[1][1], d[1][2] - h9[1][2]};
        float[] t = new float[3];
        for (int i = 0; i < 3; i++) t[i] = (float) (h8[1][i] + k * (a[i][0] * dt[0] + a[i][1] * dt[1] + a[i][2] * dt[2]));
        float[] e = euler18(q);
        return new float[][] {e, t, {(float) (d[2][0] * k), (float) (d[2][1] * k), (float) (d[2][2] * k)}};
    }

    /** матрица поворота → углы 1.8.9 (Ry·Rx·Rz) {x, y, z} */
    static float[] euler18(double[][] m) {
        double b = Math.asin(Math.max(-1, Math.min(1, -m[1][2])));
        double a, c;
        if (Math.abs(Math.cos(b)) > 1e-6) {
            a = Math.atan2(m[0][2], m[2][2]);
            c = Math.atan2(m[1][0], m[1][1]);
        } else {
            a = Math.atan2(-m[2][0], m[0][0]);
            c = 0;
        }
        return new float[] {deg(b), deg(a), deg(c)};
    }

    /** поза с масштабом и сдвигом вдвое меньше (поворот тот же) */
    static float[][] half(float[][] v) {
        return new float[][] {v[0].clone(), {v[1][0] / 2, v[1][1] / 2, v[1][2] / 2}, {v[2][0] / 2, v[2][1] / 2, v[2][2] / 2}};
    }

    static float[][] read(JsonObject o) {
        float[][] v = {{0, 0, 0}, {0, 0, 0}, {1, 1, 1}};
        String[] n = {"rotation", "translation", "scale"};
        for (int i = 0; i < 3; i++) {
            if (!o.has(n[i]) || !o.get(n[i]).isJsonArray()) continue;
            JsonArray a = o.getAsJsonArray(n[i]);
            for (int j = 0; j < 3 && j < a.size(); j++) v[i][j] = a.get(j).getAsFloat();
        }
        return v;
    }

    /**
     * Повороты 1.9+ (Rx·Ry·Rz) → 1.8.9 (Ry·Rx·Rz). В окне 1.8.9 у объёмной модели уже стоят масштаб 20, поворот X 210° и
     * Y −135°, а RenderItem.renderItem ещё ×0.5 — итого 10 точек на блок (в 1.9: 16 и отражение по Y) — для gui в начало
     * добавляется C = Ry(135)·Rx(−30) и масштаб 1.6 (сдвиг тоже: он в долях блока до масштаба окна).
     */
    static float[][] convert(float[][] v, boolean gui) {
        double[][] m = mul(mul(rot(1, v[0][0]), rot(2, v[0][1])), rot(3, v[0][2]));
        double k = 1;
        double[] t = {v[1][0], v[1][1], v[1][2]};
        if (gui) {
            double[][] c = mul(rot(2, 135), rot(1, -30));
            m = mul(c, m);
            t = new double[] {c[0][0] * t[0] + c[0][1] * t[1] + c[0][2] * t[2], c[1][0] * t[0] + c[1][1] * t[1] + c[1][2] * t[2],
                    c[2][0] * t[0] + c[2][1] * t[1] + c[2][2] * t[2]};
            k = 1.6;
        }
        double b = Math.asin(Math.max(-1, Math.min(1, -m[1][2])));
        double a, c;
        if (Math.abs(Math.cos(b)) > 1e-6) {
            a = Math.atan2(m[0][2], m[2][2]);
            c = Math.atan2(m[1][0], m[1][1]);
        } else { // вырожденный случай: Z слит с Y
            a = Math.atan2(-m[2][0], m[0][0]);
            c = 0;
        }
        return new float[][] {{deg(b), deg(a), deg(c)}, {(float) (t[0] * k), (float) (t[1] * k), (float) (t[2] * k)},
                {(float) (v[2][0] * k), (float) (v[2][1] * k), (float) (v[2][2] * k)}};
    }

    static float deg(double r) {
        float d = (float) Math.toDegrees(r);
        return Math.abs(d) < 1e-4f ? 0f : Math.round(d * 1000f) / 1000f;
    }

    /** поворот на deg° вокруг оси 1=X, 2=Y, 3=Z (как glRotate) */
    static double[][] rot(int axis, double deg) {
        double r = Math.toRadians(deg), s = Math.sin(r), c = Math.cos(r);
        if (axis == 1) return new double[][] {{1, 0, 0}, {0, c, -s}, {0, s, c}};
        if (axis == 2) return new double[][] {{c, 0, s}, {0, 1, 0}, {-s, 0, c}};
        return new double[][] {{c, -s, 0}, {s, c, 0}, {0, 0, 1}};
    }

    static double[][] mul(double[][] a, double[][] b) {
        double[][] r = new double[3][3];
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++)
                for (int k = 0; k < 3; k++) r[i][j] += a[i][k] * b[k][j];
        return r;
    }

    static JsonObject tr(float[][] v) {
        JsonObject o = new JsonObject();
        o.add("rotation", arr(v[0][0], v[0][1], v[0][2]));
        o.add("translation", arr(v[1][0], v[1][1], v[1][2]));
        o.add("scale", arr(v[2][0], v[2][1], v[2][2]));
        return o;
    }

    static JsonArray arr(float... v) {
        JsonArray a = new JsonArray();
        for (float f : v) a.add(new JsonPrimitive(f));
        return a;
    }

    // ---------- модели из сетки (вызов из BBModels.inject, конец ModelBakery.setupModelRegistry) ----------

    private static Method sprU, sprV;
    private static Constructor<?> kQuad, kModel;
    private static Object[] facings;

    /** Без display модель вписывается в блок: {размер, x, y, z}; null — есть display. */
    static float[] fit(JsonObject m) {
        float[] fit = null;
        JsonElement disp = m.get("display");
        if ((disp == null || !disp.isJsonObject()) && m.has("bounds")) {
            JsonArray b = m.getAsJsonArray("bounds");
            float[] lo = new float[3], hi = new float[3];
            for (int i = 0; i < 3; i++) {
                lo[i] = b.get(0).getAsJsonArray().get(i).getAsFloat();
                hi[i] = b.get(1).getAsJsonArray().get(i).getAsFloat();
            }
            float size = Math.max(hi[0] - lo[0], Math.max(hi[1] - lo[1], hi[2] - lo[2]));
            float s = size > 1e-4f ? 1f / size : 1f;
            fit = new float[] {s, 0.5f - (lo[0] + hi[0]) / 2 * s, 0.5f - (lo[1] + hi[1]) / 2 * s, 0.5f - (lo[2] + hi[2]) / 2 * s};
        }
        return fit;
    }

    /** Готовая модель предмета из сетки mesh, его спрайтов и поворотов. */
    static Object bake(JsonObject m, Object[] sprites, Object transforms) throws Exception {
        if (kModel == null) {
            ClassLoader cl = cl();
            Class<?> cSprite = Class.forName("bmi", false, cl), cFacing = Class.forName("cq", false, cl);
            sprU = cSprite.getMethod("a", double.class);
            sprV = cSprite.getMethod("b", double.class);
            kQuad = Class.forName("bgg", false, cl).getConstructor(int[].class, int.class, cFacing);
            facings = cFacing.getEnumConstants();
            for (Constructor<?> k : Class.forName("Mc189BakedModel", true, cl).getConstructors())
                if (k.getParameterTypes().length == 3) kModel = k;
        }
        List<Object> quads = BBModels.build(m.getAsJsonArray("quads"), sprites, 0, fit(m), sprU, sprV, kQuad, facings);
        return kModel.newInstance(quads, sprites[0], transforms);
    }

    static void inject(Object registry, Object bakery) {
        LiveItems.loaded();
        int n = 0;
        try {
            if (pool == null || defs.isEmpty()) {
                baked = 0;
                return;
            }
            ClassLoader cl = cl();
            Class<?> cBakery = Class.forName("bot", false, cl), cTexMap = Class.forName("bmh", false, cl);
            Class<?> cMrl = Class.forName("bov", false, cl), cReg = Class.forName("db", false, cl);
            Field fTex = cBakery.getDeclaredField("j");
            fTex.setAccessible(true);
            Object texMap = fTex.get(bakery);
            Method getSprite = cTexMap.getMethod("a", String.class);
            Constructor<?> kMrl = cMrl.getConstructor(String.class, String.class);
            Method get = cReg.getMethod("a", Object.class), put = cReg.getMethod("a", Object.class, Object.class);
            Object defaultTransforms = Class.forName("bgr", true, cl).getField("a").get(null);
            for (int id = FIRST; id < FIRST + COUNT; id++) {
                JsonObject m = mesh(id);
                if (m == null) continue;
                try {
                    Object loc = kMrl.newInstance("minecraft:mc189_item_" + id, "inventory");
                    Object base = get.invoke(registry, loc);
                    Object transforms = base != null ? base.getClass().getMethod("f").invoke(base) : defaultTransforms;
                    JsonArray tex = m.getAsJsonArray("tex");
                    Object[] sprites = new Object[tex.size()];
                    for (int i = 0; i < sprites.length; i++) sprites[i] = getSprite.invoke(texMap, "minecraft:" + tex.get(i).getAsString());
                    put.invoke(registry, loc, bake(m, sprites, transforms));
                    n++;
                } catch (Throwable t) {
                    System.err.println("[items] модель " + id + ": " + t);
                }
            }
            if (n > 0) System.out.println("[items] моделей предметов из сетки: " + n);
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            System.err.println("[items] модели предметов не встали: " + t);
            t.printStackTrace();
        }
        baked = n;
        Hands.loaded(registry); // настроенные положения — новым моделям
    }

    private Items() {}
}
