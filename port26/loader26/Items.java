package honoka.loader26;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.client.resources.model.cuboid.ItemTransforms;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import org.joml.Vector3f;

/**
 * Свои предметы с сервера 5000–5999 (пакет W3-items-hands; перенос loader Items.java + Mc189Item/Mc189ItemPack 1.8.9,
 * docs/ITEMS-V1.md §7–8). Своего реестра нет: сервер (server26 items.rs) даёт бумагу с компонентами — item_model
 * honoka:item_&lt;id&gt;, имя, описание, стопка, прочность (полоска — у игры) и custom_data mc189 {id,r,x,spd,dmax,kind}.
 * <ul>
 * <li>Вход в мир (handleLogin) → honoka:itemshave: 32 байта sha256 пакета из кэша (нули — кэша нет), как MC189|ItemsHave.</li>
 * <li>honoka:items — zlib(JSON {"hash","items":[…],"textures":{ключ: base64 PNG}}), или частями honoka:itemsp: u16 номер,
 *     u16 всего, байты (склеенные — тот же поток). Разбор — в своём потоке, применение — в потоке игры.</li>
 * <li>Кэш: &lt;игра&gt;/mc189/items26/items.json (без textures) + textures/&lt;ключ&gt;.png; при входе читается до ответа серверу.</li>
 * <li>Модель: ModelManager.getItemModel(honoka:item_&lt;id&gt;) → своя модель LiveItems (сетка из .bbmodel со своими текстурами,
 *     или оснастка с анимацией — ItemRigs) — новый пакет встаёт сразу, без перезагрузки ресурсов. Повороты display .bbmodel
 *     (правила 1.9+ — родные для 26), без них — как у блока (материал) или как у инструмента (handheld).</li>
 * <li>Рамка редкости r 1..5 — поверх значка (GuiGraphicsExtractor.itemDecorations), как Mc189Item.overlay.</li>
 * </ul>
 */
public final class Items {
    static final int FIRST = 5000, COUNT = 1000;
    /** цвет рамки по редкости 0..5 (у обычного рамки нет) — Mc189Item.FRAME */
    static final int[] FRAME = {0, 0x55FF55, 0x5555FF, 0xAA00AA, 0xFFAA00, 0xFF5555};

    /** описания с сервера: id → объект предмета из пакета */
    static volatile Map<Integer, JsonObject> defs = Map.of();
    /** ключ текстуры → PNG */
    static volatile Map<String, byte[]> textures = Map.of();
    /** hex sha256 текущего пакета (null — нет) */
    static volatile String hash;
    /** папка кэша (проверка подменяет) */
    static Path cacheDir;
    static boolean cacheTried;
    /** счётчики: принято пакетов, применено, кадров рамок */
    static volatile int received, applied, overlays, frames;
    static volatile String lastError;
    static volatile boolean hashOk;
    static byte[][] parts;
    static final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "Honoka items");
        t.setDaemon(true);
        return t;
    });

    static Path dir() {
        if (cacheDir != null) return cacheDir;
        return Minecraft.getInstance().gameDirectory.toPath().resolve("mc189/items26");
    }

    // ---------- правки (PatchesItems) ----------

    /** ModelManager.getItemModel: свои honoka:item_&lt;id&gt; — своя модель, прочие — как у игры. */
    public static ItemModel model(ItemModel orig, Identifier id) {
        if (id == null || !"honoka".equals(id.getNamespace()) || !id.getPath().startsWith("item_")) return orig;
        try {
            int n = Integer.parseInt(id.getPath().substring(5));
            if (n < FIRST || n >= FIRST + COUNT) return orig;
            loadCache();
            ItemModel m = LiveItems.model(n);
            return m != null ? m : orig;
        } catch (RuntimeException e) {
            Log.often("items:model", "[items] модель " + id + ": " + e);
            return orig;
        }
    }

    /** Вход в мир (ClientPacketListener.handleLogin): кэш и honoka:itemshave. */
    public static void hello() {
        parts = null;
        loadCache();
        ClientMods.send("itemshave", have());
    }

    /** Соединение закрыто: недособранные части — забыть. */
    public static void leave() {
        parts = null;
    }

    /** Приём honoka:items / honoka:itemsp (поток сети): копия тела → свой поток. */
    public static void receive(Identifier id, FriendlyByteBuf buf) {
        if (!"honoka".equals(id.getNamespace())) return;
        String ch = id.getPath();
        if (!ch.equals("items") && !ch.equals("itemsp")) return;
        int n = buf.readableBytes();
        if (n > (2 << 20)) return;
        byte[] b = new byte[n];
        buf.getBytes(buf.readerIndex(), b);
        worker.execute(() -> onPayload(ch, b));
    }

    // ---------- сообщения ----------

    /** sha256 пакета из кэша или нули. */
    static byte[] have() {
        byte[] b = new byte[32];
        String h = hash;
        if (h != null && h.length() == 64) for (int i = 0; i < 32; i++) b[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    static synchronized void onPayload(String ch, byte[] d) {
        try {
            if (ch.equals("items")) {
                parts = null;
                receive(d);
            } else {
                if (d.length < 4) return;
                int idx = (d[0] & 255) << 8 | (d[1] & 255), total = (d[2] & 255) << 8 | (d[3] & 255);
                if (total == 0 || idx >= total) return;
                if (parts == null || parts.length != total) parts = new byte[total][];
                parts[idx] = Arrays.copyOfRange(d, 4, d.length);
                var all = new ByteArrayOutputStream();
                for (byte[] p : parts) {
                    if (p == null) return; // ждём остальные
                    all.write(p);
                }
                parts = null;
                receive(all.toByteArray());
            }
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            Log.error("[items] пакет предметов не принят", t);
        }
    }

    /** zlib → JSON → описания, текстуры, кэш; в игре — применить в её потоке (модели на ходу). */
    static void receive(byte[] z) throws Exception {
        var inf = new java.util.zip.Inflater();
        inf.setInput(z);
        var o = new ByteArrayOutputStream(z.length * 4);
        byte[] b = new byte[65536];
        while (!inf.finished()) {
            int n = inf.inflate(b);
            if (n == 0 && (inf.needsInput() || inf.needsDictionary())) throw new IOException("обрезанный zlib");
            o.write(b, 0, n);
            if (o.size() > 64 << 20) throw new IOException("пакет больше 64 МБ");
        }
        inf.end();
        String text = o.toString(StandardCharsets.UTF_8);
        boolean ok = checkHash(text);
        JsonObject obj = JsonParser.parseString(text).getAsJsonObject();
        if (!ok) Log.line("[items] хэш пакета не сошёлся (принимаю как есть)");
        Map<String, byte[]> tex = new HashMap<>();
        if (obj.has("textures") && obj.get("textures").isJsonObject())
            for (var e : obj.getAsJsonObject("textures").entrySet()) {
                try {
                    tex.put(e.getKey(), Base64.getDecoder().decode(e.getValue().getAsString()));
                } catch (IllegalArgumentException bad) {
                    Log.line("[items] текстура " + e.getKey() + ": не base64");
                }
            }
        received++;
        try {
            writeCache(obj, tex);
        } catch (Throwable t) {
            Log.line("[items] кэш не записан: " + t);
        }
        Runnable go = () -> {
            hashOk = ok;
            apply(obj, tex);
            Log.line("[items] пакет с сервера: " + defs.size() + " предметов, текстур " + tex.size() + ", hash " + shortHash() + (ok ? "" : " (хэш НЕ сошёлся)"));
        };
        if (cacheDir != null) go.run(); // проверка без игры
        else Minecraft.getInstance().execute(go);
    }

    /** Хэш по правилу сервера: убрать {"hash":"&lt;64 hex&gt;", и вернуть «{» — sha256 этих байт. */
    static boolean checkHash(String text) throws Exception {
        String pre = "{\"hash\":\"";
        if (!text.startsWith(pre) || text.length() < pre.length() + 65) return false;
        String h = text.substring(pre.length(), pre.length() + 64);
        String rest = text.substring(pre.length() + 65);
        if (rest.startsWith(",")) rest = rest.substring(1);
        byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(("{" + rest).getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(d).equals(h);
    }

    static String shortHash() {
        String h = hash;
        return h == null ? "—" : h.length() > 12 ? h.substring(0, 12) : h;
    }

    // ---------- кэш ----------

    static synchronized void loadCache() {
        if (cacheTried) return;
        cacheTried = true;
        Path d = dir(), f = d.resolve("items.json");
        if (!Files.isRegularFile(f)) return;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
            Map<String, byte[]> tex = new HashMap<>();
            Path td = d.resolve("textures");
            if (Files.isDirectory(td)) try (var s = Files.walk(td, 6)) {
                for (Path p : s.filter(p -> p.toString().endsWith(".png")).toList()) {
                    String k = td.relativize(p).toString().replace('\\', '/');
                    tex.put(k.substring(0, k.length() - 4), Files.readAllBytes(p));
                }
            }
            apply(o, tex);
            Log.line("[items] кэш: " + defs.size() + " предметов, текстур " + tex.size() + ", hash " + shortHash());
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            Log.line("[items] кэш не прочитан: " + t);
        }
    }

    static void writeCache(JsonObject o, Map<String, byte[]> tex) throws IOException {
        Path d = dir(), td = d.resolve("textures");
        delete(td);
        Files.createDirectories(td);
        var meta = new JsonObject();
        for (var e : o.entrySet()) if (!e.getKey().equals("textures")) meta.add(e.getKey(), e.getValue());
        Path tmp = d.resolve("items.json.tmp");
        Files.writeString(tmp, meta.toString());
        for (var e : tex.entrySet()) {
            if (e.getKey().contains("..") || e.getKey().contains(":")) continue;
            Path f = td.resolve(e.getKey() + ".png");
            Files.createDirectories(f.getParent());
            Files.write(f, e.getValue());
        }
        Files.move(tmp, d.resolve("items.json"), StandardCopyOption.REPLACE_EXISTING);
    }

    static void delete(Path p) throws IOException {
        if (!Files.exists(p)) return;
        try (var s = Files.walk(p)) {
            for (Path x : s.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(x);
        }
    }

    // ---------- применение ----------

    /** Описания и текстуры; модели — заново на ходу (LiveItems.update). Поток игры (или проверка). */
    static synchronized void apply(JsonObject o, Map<String, byte[]> tex) {
        Map<Integer, JsonObject> nd = new HashMap<>();
        JsonArray items = o.has("items") && o.get("items").isJsonArray() ? o.getAsJsonArray("items") : new JsonArray();
        for (JsonElement e : items) {
            if (!e.isJsonObject()) continue;
            JsonObject it = e.getAsJsonObject();
            int id = it.has("id") ? it.get("id").getAsInt() : -1;
            if (id < FIRST || id >= FIRST + COUNT) continue;
            nd.put(id, it);
        }
        String h = o.has("hash") && o.get("hash").isJsonPrimitive() ? o.get("hash").getAsString() : null;
        hash = null; // пока пакет не применён целиком — «нет кэша» (сервер пришлёт заново)
        defs = Map.copyOf(nd);
        textures = Map.copyOf(tex);
        applied++;
        LiveItems.update();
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
                    if (png == null || javax.imageio.ImageIO.read(new ByteArrayInputStream(png)) == null) return false;
                } catch (IOException e) {
                    return false;
                }
            }
        }
        return true;
    }

    static String str(JsonObject o, String k, String def) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : def;
    }

    /** Сетка предмета id или null (нет описания или модели). */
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

    /** Без display модель вписывается в блок: {размер, x, y, z}; null — есть display (как 1.8.9). */
    static float[] fit(JsonObject m) {
        JsonElement disp = m.get("display");
        if ((disp != null && disp.isJsonObject()) || !m.has("bounds")) return null;
        JsonArray b = m.getAsJsonArray("bounds");
        float[] lo = new float[3], hi = new float[3];
        for (int i = 0; i < 3; i++) {
            lo[i] = b.get(0).getAsJsonArray().get(i).getAsFloat();
            hi[i] = b.get(1).getAsJsonArray().get(i).getAsFloat();
        }
        float size = Math.max(hi[0] - lo[0], Math.max(hi[1] - lo[1], hi[2] - lo[2]));
        float s = size > 1e-4f ? 1f / size : 1f;
        return new float[] {s, 0.5f - (lo[0] + hi[0]) / 2 * s, 0.5f - (lo[1] + hi[1]) / 2 * s, 0.5f - (lo[2] + hi[2]) / 2 * s};
    }

    // ---------- повороты (display) ----------

    /** {rotation, translation (точки), scale} — как в JSON моделей 1.9+. */
    record Pose(float[] r, float[] t, float[] s) {
        static Pose of(float... v) {
            return new Pose(new float[] {v[0], v[1], v[2]}, new float[] {v[3], v[4], v[5]}, new float[] {v[6], v[7], v[8]});
        }
    }

    // ванильные block/block.json и item/handheld.json (26.4.1): материал — как блок, инструмент — как кирка
    static final Map<String, Pose> BLOCK = Map.of(
        "gui", Pose.of(30, 225, 0, 0, 0, 0, .625f, .625f, .625f),
        "ground", Pose.of(0, 0, 0, 0, 3, 0, .25f, .25f, .25f),
        "fixed", Pose.of(0, 0, 0, 0, 0, 0, .5f, .5f, .5f),
        "thirdperson_righthand", Pose.of(75, 45, 0, 0, 2.5f, 0, .375f, .375f, .375f),
        "firstperson_righthand", Pose.of(0, 45, 0, 0, 0, 0, .4f, .4f, .4f),
        "firstperson_lefthand", Pose.of(0, 225, 0, 0, 0, 0, .4f, .4f, .4f));
    static final Map<String, Pose> TOOL = Map.of(
        "ground", Pose.of(0, 0, 0, 0, 2, 0, .5f, .5f, .5f),
        "head", Pose.of(0, 180, 0, 0, 13, 7, 1, 1, 1),
        "fixed", Pose.of(0, 180, 0, 0, 0, 0, 1, 1, 1),
        "thirdperson_righthand", Pose.of(0, -90, 55, 0, 4, .5f, .85f, .85f, .85f),
        "thirdperson_lefthand", Pose.of(0, 90, -55, 0, 4, .5f, .85f, .85f, .85f),
        "firstperson_righthand", Pose.of(0, -90, 25, 1.13f, 3.2f, 1.13f, .68f, .68f, .68f),
        "firstperson_lefthand", Pose.of(0, 90, -25, 1.13f, 3.2f, 1.13f, .68f, .68f, .68f));

    static Pose read(JsonObject o) {
        float[][] v = {{0, 0, 0}, {0, 0, 0}, {1, 1, 1}};
        String[] n = {"rotation", "translation", "scale"};
        for (int i = 0; i < 3; i++) {
            if (!o.has(n[i]) || !o.get(n[i]).isJsonArray()) continue;
            JsonArray a = o.getAsJsonArray(n[i]);
            for (int j = 0; j < 3 && j < a.size(); j++) v[i][j] = a.get(j).getAsFloat();
        }
        return new Pose(v[0], v[1], v[2]);
    }

    /** Поза вида: из display .bbmodel, левая рука — как правая (как читает игра), иначе по умолчанию. */
    static Pose pose(JsonElement display, boolean tool, String key) {
        JsonObject d = display != null && display.isJsonObject() ? display.getAsJsonObject() : null;
        String[] keys = key.endsWith("_lefthand") ? new String[] {key, key.replace("_lefthand", "_righthand")} : new String[] {key};
        if (d != null) for (String k : keys) if (d.has(k) && d.get(k).isJsonObject()) return read(d.getAsJsonObject(k));
        var def = tool ? TOOL : BLOCK;
        for (String k : keys) if (def.containsKey(k)) return def.get(k);
        return null;
    }

    /** Как ItemTransform.Deserializer: сдвиг в точках /16 (до ±5 блоков), масштаб до ±4. */
    static ItemTransform transform(Pose p) {
        if (p == null) return ItemTransform.NO_TRANSFORM;
        var t = new Vector3f(p.t()[0], p.t()[1], p.t()[2]).mul(1 / 16f);
        t.set(Math.clamp(t.x, -5f, 5f), Math.clamp(t.y, -5f, 5f), Math.clamp(t.z, -5f, 5f));
        var s = new Vector3f(Math.clamp(p.s()[0], -4f, 4f), Math.clamp(p.s()[1], -4f, 4f), Math.clamp(p.s()[2], -4f, 4f));
        return new ItemTransform(new Vector3f(p.r()[0], p.r()[1], p.r()[2]), t, s);
    }

    static ItemTransforms transforms(JsonElement display, boolean tool) {
        var fixed = transform(pose(display, tool, "fixed"));
        return new ItemTransforms(transform(pose(display, tool, "thirdperson_lefthand")), transform(pose(display, tool, "thirdperson_righthand")),
            transform(pose(display, tool, "firstperson_lefthand")), transform(pose(display, tool, "firstperson_righthand")),
            transform(pose(display, tool, "head")), transform(pose(display, tool, "gui")), transform(pose(display, tool, "ground")), fixed, fixed);
    }

    // ---------- рамка редкости (GuiGraphicsExtractor.itemDecorations) ----------

    /** mc189 { … } из custom_data или null. */
    public static float speed(float original, ItemStack stack, net.minecraft.world.level.block.state.BlockState state) {
        if (!stack.is(net.minecraft.world.item.Items.PAPER)) return original;
        var t = tag(stack);
        if (t == null || !isTool(t.getIntOr("id", -1))) return original;
        float spd = t.getFloatOr("spd", 1f);
        if (!Float.isFinite(spd) || spd <= 0) return 1f;
        return state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE)
            || state.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_SHOVEL) ? spd : 1f;
    }

    static ItemStack creativeStack(int id, JsonObject d) {
        var stack = new ItemStack(net.minecraft.world.item.Items.PAPER);
        stack.set(DataComponents.ITEM_MODEL, Identifier.parse("honoka:item_" + id));
        stack.set(DataComponents.ITEM_NAME, net.minecraft.network.chat.Component.literal(str(d,"name","Предмет " + id)));
        var root = new net.minecraft.nbt.CompoundTag();
        var mc = new net.minecraft.nbt.CompoundTag();
        mc.putInt("id",id);
        mc.putByte("r",(byte)0);
        mc.putLong("x",0L);
        mc.putString("kind",str(d,"tool","material"));
        int count = Math.clamp(d.has("stack") ? d.get("stack").getAsInt() : 64, 1, 99);
        if ("tool".equals(str(d,"kind",""))) {
            int max = Math.clamp(d.get("durability").getAsInt(),1,1000000);
            mc.putInt("dmax",max);
            mc.putFloat("spd",d.get("speed").getAsFloat());
            count = 1;
            stack.set(DataComponents.MAX_DAMAGE,max);
            stack.set(DataComponents.DAMAGE,0);
        }
        stack.set(DataComponents.MAX_STACK_SIZE,count);
        root.put("mc189",mc);
        stack.set(DataComponents.CUSTOM_DATA,net.minecraft.world.item.component.CustomData.of(root));
        return stack;
    }

    public static Collection<ItemStack> creative(Collection<ItemStack> src, net.minecraft.world.item.CreativeModeTab tab) {
        var snapshot = defs;
        if (snapshot.isEmpty() || tab != net.minecraft.core.registries.BuiltInRegistries.CREATIVE_MODE_TAB.getValue(Own.TAB)) return src;
        var out = new ArrayList<>(src);
        for (var entry : new TreeMap<>(snapshot).entrySet()) {
            try { out.add(creativeStack(entry.getKey(),entry.getValue())); }
            catch (RuntimeException bad) { Log.often("creative-item","Предмет " + entry.getKey() + ": " + bad); }
        }
        return out;
    }

    static net.minecraft.nbt.CompoundTag tag(ItemStack s) {
        if (s == null || s.isEmpty()) return null;
        var cd = s.get(DataComponents.CUSTOM_DATA);
        if (cd == null) return null;
        return cd.copyTag().getCompound("mc189").orElse(null);
    }

    /** Цвет рамки предмета (0 — без рамки). */
    static int frame(ItemStack s) {
        return frameOf(tag(s));
    }

    static int frameOf(net.minecraft.nbt.CompoundTag t) {
        if (t == null) return 0;
        int r = t.getByteOr("r", (byte) -1);
        return r >= 1 && r < FRAME.length ? FRAME[r] : 0;
    }

    public static void overlay(GuiGraphicsExtractor g, ItemStack s, int x, int y) {
        int c = frame(s);
        if (c == 0) return;
        overlays++;
        c |= 0xFF000000;
        g.fill(x, y, x + 16, y + 1, c);
        g.fill(x, y + 15, x + 16, y + 16, c);
        g.fill(x, y + 1, x + 1, y + 15, c);
        g.fill(x + 15, y + 1, x + 16, y + 15, c);
        frames++;
    }

    // ---------- «неизвестный предмет» ----------

    static byte[] unknownPng;

    /** 16×16: серый кубик с фиолетовым «?» (как mc189_unknown 1.8.9). */
    static byte[] unknownPng() {
        if (unknownPng != null) return unknownPng;
        var img = new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        String[] q = {
            "................", "................", "......####......", ".....##..##.....", ".........##.....", "........##......",
            ".......##.......", ".......##.......", "................", ".......##.......", ".......##.......", "................",
            "................", "................", "................", "................"};
        for (int y = 0; y < 16; y++)
            for (int x = 0; x < 16; x++) {
                boolean edge = x == 0 || y == 0 || x == 15 || y == 15;
                img.setRGB(x, y, q[y].charAt(x) == '#' ? 0xFFD040FF : edge ? 0xFF3A3A44 : ((x + y) & 1) == 0 ? 0xFF6A6A78 : 0xFF626270);
            }
        try {
            var o = new ByteArrayOutputStream();
            javax.imageio.ImageIO.write(img, "png", o);
            return unknownPng = o.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Items() {}
}
