package honoka.loader26;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import honoka.loader26.kit.ClientModule;
import honoka.loader26.kit.Keys;
import honoka.loader26.kit.ModKit;
import honoka.loader26.kit.Window;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Модули клиента с сервера (ClientMods 1.8.9; сервер — server26/src/climods.rs; каналы — CHANNELS.md «Модули клиента»): список с
 * подписями ed25519 ключом обновлений (тот же PUBKEY, что у upd26), файлы — кусками по honoka:modsc/honoka:mods в кэш
 * &lt;игра&gt;/mc189/mods26/&lt;sha256&gt;, каждый модуль — в своём загрузчике классов. Новая версия на сервере подхватывается на ходу
 * (save/restore — окно не закрывается, тост «… обновлён»). Без верной подписи не грузим ничего: модуль — это код, а связь с
 * сервером не шифруется. Всё, кроме приёма пакета, — в главном потоке игры.
 */
public final class ClientMods {
    private static final String KEY = "15579be6886c3dd438413a23baa1b2f1cd37402d30d7434b09a269b76372a8e6";
    static final String CH = "mods", CH_C = "modsc";
    /** Подпись: строка-образец (свой «домен», чтобы подпись модуля 1.8.9 или выпуска здесь не годилась). */
    static final String SIGNED = "honoka-mods26\n";
    static final int MAX = 8 << 20;
    /** Проверка без игры (ModsCheck): свой временный открытый ключ. В игре (не headless) не действует. */
    static String testKey;
    /** Проверка без игры: отправленное «канал␟hex» и каталог кэша. */
    static List<String> sink;
    static Path testDir;

    static final class Entry {
        String id, version, sha;
        int size;
    }

    private static final class Loaded {
        Entry entry;
        ClientModule module;
        URLClassLoader loader;
        final Map<String, ModKit.Handler> handlers = new HashMap<>();
        /** каналы, забранные у загрузчика */
        final List<String> taken = new ArrayList<>();
        final List<Runnable> ticks = new ArrayList<>();
        final List<ModKit.Draw> huds = new ArrayList<>(), worlds = new ArrayList<>();
        final Map<Integer, Runnable> keys = new HashMap<>();
        final List<Integer> hooks = new ArrayList<>();
        Window window;
        /** упал вне своего вызова (правка метода): снять в ближайший тик */
        volatile Throwable dead;
        /** вернули после неудачной замены: второй раз не возвращать */
        boolean backup;
    }

    private static final Map<String, Loaded> loaded = new LinkedHashMap<>();
    /** ждут скачивания или закрытия окна */
    private static final List<Entry> wait = new ArrayList<>();
    /** каналы, которые слушают модули (приём идёт не в главном потоке) */
    private static final Set<String> wanted = ConcurrentHashMap.newKeySet();
    /** забранные у загрузчика (Channels.handle молчит) */
    private static final Set<String> takenAll = ConcurrentHashMap.newKeySet();
    /** качается сейчас */
    private static Entry dl;
    private static ByteBuffer dlBuf;
    private static long dlAt;
    private static boolean worldWarned;

    static {
        ModKit.host = new Host();
    }

    // ---------- связь ----------

    static boolean main() {
        return honoka.loader26.kit.Gfx.headless;
    }

    private static void later(Runnable r) {
        if (main()) r.run();
        else Minecraft.getInstance().execute(r);
    }

    /** Правка modsIn: пакет honoka:* с сервера (поток сети). Наш — копия тела в главный поток; поток пакета не трогаем. */
    public static void receive(Identifier id, FriendlyByteBuf buf) {
        if (!"honoka".equals(id.getNamespace())) return;
        String ch = id.getPath();
        if (!ch.equals(CH) && !wanted.contains(ch)) return;
        int n = buf.readableBytes();
        if (n > (1 << 20)) return;
        byte[] b = new byte[n];
        buf.getBytes(buf.readerIndex(), b);
        later(() -> onPayload(ch, b));
    }

    /** Правка modsSkip: канал забрал модуль — встроенный разбор загрузчика (Channels.handle) молчит. */
    public static boolean taken(String ch) {
        return takenAll.contains(ch);
    }

    /** Правка modsOut: honoka:* — тело как есть (как Channels.codec, но для любого канала модуля). */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static StreamCodec codec(StreamCodec fallback, Identifier id) {
        if (!"honoka".equals(id.getNamespace())) return fallback;
        return StreamCodec.<FriendlyByteBuf, CustomPacketPayload>of((buf, payload) -> {
            if (payload instanceof Channels.Raw r && r.id().equals(id) && r.body().length <= 32767) buf.writeBytes(r.body());
            else fallback.encode(buf, payload);
        }, buf -> (CustomPacketPayload) fallback.decode(buf));
    }

    static void send(String ch, byte[] body) {
        if (sink != null) {
            sink.add(ch + "\u241f" + HexFormat.of().formatHex(body));
            return;
        }
        var c = Minecraft.getInstance().getConnection();
        if (c == null || body.length > 32767) {
            Log.often("drop:" + ch, "[модули] -> honoka:" + ch + " НЕ отправлен (" + (c == null ? "нет соединения" : body.length + " байт") + ")");
            return;
        }
        c.send(new ServerboundCustomPayloadPacket(new Channels.Raw(Identifier.fromNamespaceAndPath("honoka", ch), body)));
    }

    /** Правка modsHello (вход в мир): сказать серверу, что модули умеем. */
    public static void hello() {
        later(() -> {
            wait.clear();
            dl = null;
            send(CH_C, new byte[] {1});
        });
    }

    /** Правка modsLeave (соединение закрыто): все модули сняты. */
    public static void leave() {
        later(() -> {
            wait.clear();
            dl = null;
            for (String id : new ArrayList<>(loaded.keySet())) unload(id, false);
        });
    }

    static void onPayload(String ch, byte[] d) {
        if (ch.equals(CH)) {
            if (d.length == 0) return;
            if (d[0] == 1) list(new String(d, 1, d.length - 1, StandardCharsets.UTF_8));
            else if (d[0] == 2) piece(d);
            return;
        }
        for (Loaded l : new ArrayList<>(loaded.values())) {
            ModKit.Handler h = l.handlers.get(ch);
            if (h == null) continue;
            try {
                h.got(d);
            } catch (Throwable t) {
                fail(l, "сообщение", t);
            }
            return;
        }
    }

    // ---------- подпись и список ----------

    static byte[] unhex(String s) {
        return HexFormat.of().parseHex(s);
    }

    static String sha(byte[] d) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(d));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static boolean trusted(String id, String version, String sha, String sig) {
        if (!id.matches("[a-z0-9_-]{1,32}") || !version.matches("[0-9A-Za-z._+-]{1,32}") || !sha.matches("[0-9a-f]{64}") || !sig.matches("[0-9a-f]{128}")) return false;
        String key = testKey != null && main() ? testKey : KEY;
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(unhex("302a300506032b6570032100" + key))));
            s.update((SIGNED + id + "\n" + version + "\n" + sha + "\n").getBytes(StandardCharsets.UTF_8));
            return s.verify(unhex(sig));
        } catch (Exception e) {
            return false;
        }
    }

    private static String s(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    static void list(String json) {
        wait.clear();
        List<String> keep = new ArrayList<>();
        try {
            JsonArray a = JsonParser.parseString(json).getAsJsonArray();
            for (JsonElement x : a) {
                JsonObject o = x.getAsJsonObject();
                Entry e = new Entry();
                e.id = s(o, "id");
                e.version = s(o, "version");
                e.sha = s(o, "sha");
                e.size = o.has("size") ? o.get("size").getAsInt() : 0;
                if (!trusted(e.id, e.version, e.sha, s(o, "sig"))) {
                    Log.line("[модули] подпись не сходится — не беру: " + e.id + " " + e.version);
                    continue;
                }
                keep.add(e.id);
                Loaded l = loaded.get(e.id);
                if (l == null || !l.entry.sha.equals(e.sha)) wait.add(e); // прежняя версия работает, пока не скачалась новая
            }
        } catch (RuntimeException e) {
            Log.line("[модули] список не разобрался: " + e);
            return;
        }
        Log.line("[модули] список: " + keep + ", ждут " + wait.size());
        for (String id : new ArrayList<>(loaded.keySet())) if (!keep.contains(id)) unload(id, false);
        if (dl != null && wait.stream().noneMatch(e -> e.sha.equals(dl.sha))) dl = null;
        pump();
    }

    // ---------- файлы ----------

    static Path dir() {
        Path d = testDir != null ? testDir : Minecraft.getInstance().gameDirectory.toPath().resolve("mc189/mods26");
        try {
            Files.createDirectories(d);
        } catch (IOException ignored) {
        }
        return d;
    }

    /** Файл из кэша, если он цел. */
    static byte[] cached(String sha) {
        try {
            Path f = dir().resolve(sha);
            if (!Files.isRegularFile(f)) return null;
            byte[] d = Files.readAllBytes(f);
            if (sha(d).equals(sha)) return d;
            Files.delete(f); // испорчен — скачать заново
        } catch (IOException ignored) {
        }
        return null;
    }

    private static void ask(Entry e, int off) {
        byte[] h = e.sha.getBytes(StandardCharsets.US_ASCII);
        send(CH_C, ByteBuffer.allocate(70).put((byte) 2).put((byte) 64).put(h).putInt(off).array());
        dlAt = System.currentTimeMillis();
    }

    /** Кусок файла: 2, 64, sha, место, всего, байты. */
    private static void piece(byte[] raw) {
        if (raw.length < 74 || raw[1] != 64 || dl == null) return;
        String sha = new String(raw, 2, 64, StandardCharsets.US_ASCII);
        if (!sha.equals(dl.sha)) return;
        ByteBuffer b = ByteBuffer.wrap(raw, 66, raw.length - 66);
        int off = b.getInt(), total = b.getInt();
        Entry e = dl;
        if (total < 1 || total > MAX || (e.size > 0 && total != e.size) || (off == 0 ? false : dlBuf == null || off != dlBuf.position())) {
            Log.line("[модули] " + e.id + ": кусок " + off + "/" + total + " не тот — бросаю");
            dl = null;
            wait.remove(e);
            return;
        }
        if (off == 0) dlBuf = ByteBuffer.allocate(total);
        if (dlBuf.capacity() != total || b.remaining() > dlBuf.remaining()) {
            dl = null;
            wait.remove(e);
            return;
        }
        dlBuf.put(b);
        if (dlBuf.hasRemaining()) {
            ask(e, dlBuf.position());
            return;
        }
        byte[] d = dlBuf.array();
        dl = null;
        dlBuf = null;
        if (!sha(d).equals(e.sha)) {
            Log.line("[модули] " + e.id + ": sha256 файла не сходится — не беру");
            wait.remove(e);
            return;
        }
        try {
            Files.write(dir().resolve(e.sha), d);
        } catch (IOException x) {
            Log.line("[модули] кэш не записан: " + x);
        }
        Log.line("[модули] скачан " + e.id + " " + e.version + ", " + d.length + " байт");
        pump();
    }

    /** Что в кэше — загрузить; чего нет — качать (по одному). */
    private static void pump() {
        for (int i = 0; i < wait.size(); i++) {
            Entry e = wait.get(i);
            if (dl != null && dl.sha.equals(e.sha)) continue;
            byte[] d = cached(e.sha);
            if (d != null) {
                if (swap(e, d)) wait.remove(i--);
            } else if (dl == null) {
                dl = e;
                dlBuf = null;
                ask(e, 0);
            }
        }
    }

    // ---------- каждый тик ----------

    /** Правка modsTick (Minecraft.tick): что скачалось — загрузить; дела модулей. */
    public static void tick() {
        if (dl != null && System.currentTimeMillis() - dlAt > 15000) {
            Log.line("[модули] " + dl.id + ": сервер не прислал кусок за 15 с — бросаю");
            wait.remove(dl);
            dl = null;
        }
        if (!wait.isEmpty()) pump();
        boolean inWorld = main() || Minecraft.getInstance().player != null;
        for (Loaded l : new ArrayList<>(loaded.values())) {
            if (l.dead != null) {
                fail(l, "правка метода", l.dead);
                continue;
            }
            if (!inWorld) continue;
            try {
                for (Runnable r : new ArrayList<>(l.ticks)) r.run();
            } catch (Throwable t) {
                fail(l, "тик", t);
            }
        }
    }

    /** Правка modsKey: клавиша нажата, экрана нет — модулю (код LWJGL 1.8.9). */
    public static void key(int action, KeyEvent e) {
        if (action != 1 || loaded.isEmpty()) return;
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.gui.screen() != null) return;
        press(Keys.lwjgl(e.key()));
    }

    static void press(int code) {
        if (code == 0) return;
        for (Loaded l : new ArrayList<>(loaded.values())) {
            Runnable r = l.keys.get(code);
            if (r == null) continue;
            try {
                r.run();
            } catch (Throwable t) {
                fail(l, "клавиша", t);
            }
        }
    }

    /** Правка modsHud (Hud.extractRenderState): рисование модулей поверх игры, в пикселях окна. */
    public static void hud(GuiGraphicsExtractor g) {
        if (loaded.isEmpty()) return;
        int w = 854, h = 480;
        float pt = 0;
        if (g != null) {
            var win = Minecraft.getInstance().getWindow();
            w = win.getWidth();
            h = win.getHeight();
            pt = g.partialTicks();
        }
        int fw = w, fh = h;
        float fpt = pt;
        for (Loaded l : new ArrayList<>(loaded.values())) {
            if (l.huds.isEmpty()) continue;
            try {
                ModKit.frame(g, () -> {
                    for (ModKit.Draw d : new ArrayList<>(l.huds)) {
                        try {
                            d.draw(fw, fh, fpt);
                        } catch (Exception x) {
                            throw new IllegalStateException(x);
                        }
                    }
                });
            } catch (Throwable t) {
                fail(l, "рисование поверх игры", t);
            }
        }
    }

    // ---------- замена версии ----------

    /**
     * Заменить модуль новой версией. Открыто его окно, а сохранить работу он не умеет (save) — подождать, пока закроют. Новая не
     * завелась — работает прежняя. false — ещё рано.
     */
    static boolean swap(Entry e, byte[] jar) {
        Loaded old = loaded.get(e.id);
        String state = null;
        if (old != null) {
            try {
                state = old.module.save();
            } catch (Throwable t) {
                report(old, "состояние не сохранилось", t);
            }
            if (state == null && old.window != null && ModKit.shown() == old.window) return false;
        }
        Loaded l = new Loaded();
        l.entry = e;
        try {
            prepare(l, e, jar);
        } catch (Throwable t) {
            report(l, "новая версия не загрузилась" + (old == null ? "" : ", работает прежняя " + old.entry.version), t);
            release(l);
            return true;
        }
        Window oldWin = old == null ? null : old.window;
        if (old != null) unload(e.id, state != null); // с сохранённым состоянием окно не закрываем: его откроет новая
        loaded.put(e.id, l);
        try {
            l.module.enable(new ModKit(e.id));
            if (state != null) l.module.restore(state);
            if (oldWin != null && ModKit.shown() == oldWin) ModKit.shut(oldWin); // новая своё окно не открыла
            Log.line("[модули] " + (old == null ? "загружен " : "обновлён на ходу ") + e.id + " " + e.version);
            if (old != null) toast("info", e.id + " обновлён", e.version);
        } catch (Throwable t) {
            fail(l, "загрузка", t);
            byte[] back = old == null || old.backup ? null : cached(old.entry.sha);
            if (back != null) {
                Log.line("[модули] " + e.id + ": возвращаю " + old.entry.version);
                Loaded o = new Loaded();
                o.entry = old.entry;
                o.backup = true;
                try {
                    prepare(o, o.entry, back);
                    loaded.put(e.id, o);
                    o.module.enable(new ModKit(e.id));
                    if (state != null) o.module.restore(state);
                } catch (Throwable x) {
                    if (loaded.get(e.id) == o) fail(o, "возврат", x);
                    else release(o);
                }
            }
        }
        return true;
    }

    /** Классы модуля из его файла; ещё не включён. */
    private static void prepare(Loaded l, Entry e, byte[] jar) throws Exception {
        String main = null;
        ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(jar));
        for (ZipEntry q; (q = z.getNextEntry()) != null; ) {
            if (!q.getName().equals("client.json")) continue;
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            z.transferTo(o);
            main = JsonParser.parseString(o.toString(StandardCharsets.UTF_8)).getAsJsonObject().get("main").getAsString();
        }
        if (main == null) throw new IllegalStateException("нет client.json");
        Path f = dir().resolve(e.sha);
        if (!Files.isRegularFile(f)) Files.write(f, jar);
        l.loader = new URLClassLoader(new URL[] {f.toUri().toURL()}, ClientMods.class.getClassLoader());
        l.module = (ClientModule) Class.forName(main, true, l.loader).getDeclaredConstructor().newInstance();
    }

    private static void report(Loaded l, String what, Throwable t) {
        Log.error("[модули] " + l.entry.id + " — " + what, t);
    }

    private static void fail(Loaded l, String what, Throwable t) {
        report(l, what, t);
        if (loaded.get(l.entry.id) == l) unload(l.entry.id, false);
    }

    private static void unload(String id, boolean keepWindow) {
        Loaded l = loaded.remove(id);
        if (l == null) return;
        if (!keepWindow && l.window != null && ModKit.shown() == l.window) ModKit.shut(l.window);
        try {
            if (l.module != null) l.module.disable();
        } catch (Throwable t) {
            Log.line("[модули] " + id + " при выгрузке: " + t);
        }
        release(l);
        Log.line("[модули] снят " + id + " " + l.entry.version);
    }

    private static void release(Loaded l) {
        if (!l.hooks.isEmpty()) Hot.remove(l.hooks);
        l.hooks.clear();
        wanted.clear();
        takenAll.clear();
        for (Loaded x : loaded.values()) {
            wanted.addAll(x.handlers.keySet());
            takenAll.addAll(x.taken);
        }
        try {
            if (l.loader != null) l.loader.close();
        } catch (IOException ignored) {
        }
    }

    private static Loaded of(String id) {
        Loaded l = loaded.get(id);
        if (l == null) throw new IllegalStateException("модуль " + id + " уже снят");
        return l;
    }

    static void toast(String kind, String title, String text) {
        try {
            Toasts.add(kind, title, text);
        } catch (RuntimeException | LinkageError ignored) { // проверка без игры
        }
    }

    /** Что умеет загрузчик для ModKit. */
    private static final class Host implements ModKit.Host {
        public void listen(String id, String ch, ModKit.Handler h, boolean take) {
            Loaded l = loaded.get(id);
            if (l == null) return;
            String c = ModKit.channel(ch);
            l.handlers.put(c, h);
            wanted.add(c);
            if (take) {
                l.taken.add(c);
                takenAll.add(c);
            }
        }

        public void send(String ch, byte[] data) {
            ClientMods.send(ch, data);
        }

        public void every(String id, Runnable r) {
            of(id).ticks.add(r);
        }

        public void drawing(String id, boolean hud, ModKit.Draw d) {
            if (!hud && !worldWarned) {
                worldWarned = true;
                Log.line("[модули] " + id + ": рисование в мире на 26.4.1 пока не показывается");
            }
            (hud ? of(id).huds : of(id).worlds).add(d);
        }

        public void key(String id, int code, Runnable r) {
            of(id).keys.put(code, r);
        }

        public Class<?> game(String id, String name) throws Exception {
            return Class.forName(name, true, of(id).loader);
        }

        public void hook(String id, String cls, String method, String desc, ModKit.Before b, ModKit.After a) {
            final Loaded l = of(id);
            l.hooks.add(Hot.add(ClientMods.class.getClassLoader(), cls, method, desc, a != null, q -> {
                if (l.dead != null) return a == null ? null : q[1];
                try {
                    if (a != null) return a.at(q[0], q[1]);
                    Object r = b.at(q[0], (Object[]) q[1]);
                    return r == ModKit.GO ? null : new Object[] {r};
                } catch (Throwable t) { // снять отсюда нельзя: сейчас идёт сам метод — снимет ближайший тик
                    l.dead = t;
                    return a == null ? null : q[1];
                }
            }));
        }

        public boolean canHook() {
            return Hot.can();
        }

        public void opened(String id, Window w) {
            Loaded l = loaded.get(id);
            if (l != null) l.window = w;
        }

        public void toast(String kind, String title, String text) {
            ClientMods.toast(kind, title, text);
        }
    }

    // ---------- проверка ----------

    /** Загружен ли модуль и какой версии (null — нет). */
    static String version(String id) {
        Loaded l = loaded.get(id);
        return l == null ? null : l.entry.version;
    }

    static int hooks(String id) {
        Loaded l = loaded.get(id);
        return l == null ? 0 : l.hooks.size();
    }

    static boolean waiting() {
        return !wait.isEmpty() || dl != null;
    }

    private ClientMods() {}
}
