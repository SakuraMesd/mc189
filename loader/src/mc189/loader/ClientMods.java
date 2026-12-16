package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.lwjgl.opengl.GL11;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Модули клиента с сервера (docs/CLIENT-MODULES.md, сервер — clientmods.rs): список с подписями, файлы — через Assets (кэш по
 * SHA-256), каждый модуль — в своём загрузчике классов. Новая версия на сервере подхватывается на ходу. Без верной подписи нашим
 * ключом (тот же, что у обновлений) не грузим ничего: модуль — это код, а связь с сервером не шифруется.
 */
final class ClientMods {
    private static final String KEY = "15579be6886c3dd438413a23baa1b2f1cd37402d30d7434b09a269b76372a8e6";
    static final String CH = "MC189|Mods", CH_C = "MC189|ModsC";

    private static final class Entry {
        String id, version, sha;
    }

    private static final class Loaded {
        Entry entry;
        ClientModule module;
        URLClassLoader loader;
        final Map<String, Kit.Handler> handlers = new HashMap<String, Kit.Handler>();
        /** каналы, забранные у загрузчика */
        final List<String> taken = new ArrayList<String>();
        final List<Runnable> ticks = new ArrayList<Runnable>();
        final List<Kit.Draw> huds = new ArrayList<Kit.Draw>(), worlds = new ArrayList<Kit.Draw>();
        final Map<Integer, Runnable> keys = new HashMap<Integer, Runnable>();
        final java.util.Set<Integer> down = new java.util.HashSet<Integer>();
        final List<Integer> hooks = new ArrayList<Integer>();
        final List<URLClassLoader> loaders = new ArrayList<URLClassLoader>();
        Window window;
        /** упал вне своего вызова (правка метода): снять в ближайший тик */
        volatile Throwable dead;
        /** вернули после неудачной замены: второй раз не возвращать */
        boolean backup;
    }

    private static final Map<String, Loaded> loaded = new LinkedHashMap<String, Loaded>();
    /** ждут скачивания */
    private static final List<Entry> wait = new ArrayList<Entry>();

    /** Новое подключение: сказать серверу, что модули умеем. */
    static void hello(Object handler) throws Exception {
        wait.clear();
        Tall.sendBytes(handler, CH_C, new byte[] {1});
    }

    /** Сообщение на канале модуля или список; true — наше. */
    static boolean onPayload(String ch, byte[] d) {
        if (ch.equals(CH)) {
            list(new String(d, Nav.UTF8));
            return true;
        }
        for (Loaded l : new ArrayList<Loaded>(loaded.values())) {
            Kit.Handler h = l.handlers.get(ch);
            if (h == null) continue;
            try {
                h.got(d);
            } catch (Throwable t) {
                fail(l, "сообщение", t);
            }
            return true;
        }
        return false;
    }

    /** Канал загрузчика, который забрал модуль (Kit.take): сообщение — ему. */
    static boolean taken(String ch) {
        for (Loaded l : loaded.values()) if (l.taken.contains(ch)) return true;
        return false;
    }

    static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    static boolean trusted(String id, String version, String sha, String sig) {
        if (!id.matches("[a-z0-9_-]{1,32}") || !version.matches("[0-9A-Za-z._+-]{1,32}") || !Assets.validSha(sha) || !sig.matches("[0-9a-f]{128}")) return false;
        try {
            Signature s = Signature.getInstance("Ed25519"); // Java 15+; на запасной Java 8 модулей нет
            s.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(unhex("302a300506032b6570032100" + KEY))));
            s.update(("honoka-module189\n" + id + "\n" + version + "\n" + sha + "\n").getBytes(Nav.UTF8));
            return s.verify(unhex(sig));
        } catch (Exception e) {
            return false;
        }
    }

    private static void list(String json) {
        wait.clear();
        List<String> keep = new ArrayList<String>();
        try {
            JsonArray a = new JsonParser().parse(json).getAsJsonArray();
            for (JsonElement x : a) {
                JsonObject o = x.getAsJsonObject();
                Entry e = new Entry();
                e.id = Canvas.s(o, "id", "");
                e.version = Canvas.s(o, "version", "");
                e.sha = Canvas.s(o, "sha", "");
                if (!trusted(e.id, e.version, e.sha, Canvas.s(o, "sig", ""))) {
                    System.err.println("[модули] подпись не сходится — не беру: " + e.id);
                    continue;
                }
                keep.add(e.id);
                Loaded l = loaded.get(e.id);
                if (l == null || !l.entry.sha.equals(e.sha)) wait.add(e); // прежняя версия работает, пока не скачалась новая
            }
        } catch (RuntimeException e) {
            System.err.println("[модули] список не разобрался: " + e);
            return;
        }
        for (String id : new ArrayList<String>(loaded.keySet())) if (!keep.contains(id)) unload(id);
        tick();
    }

    /** Каждый тик: что скачалось — загрузить; дела модулей. */
    static void tick() {
        for (int i = 0; i < wait.size(); i++) {
            Entry e = wait.get(i);
            byte[] d = Assets.get(e.sha);
            if (d != null && swap(e, d)) wait.remove(i--);
        }
        boolean free = !Screens.headless && Screens.current == null && !Screens.otherScreen();
        for (Loaded l : new ArrayList<Loaded>(loaded.values())) {
            if (l.dead != null) {
                fail(l, "правка метода", l.dead);
                continue;
            }
            try {
                for (Runnable r : new ArrayList<Runnable>(l.ticks)) r.run();
                for (Map.Entry<Integer, Runnable> k : new ArrayList<Map.Entry<Integer, Runnable>>(l.keys.entrySet())) {
                    boolean on = org.lwjgl.input.Keyboard.isCreated() && org.lwjgl.input.Keyboard.isKeyDown(k.getKey());
                    if (!on) l.down.remove(k.getKey());
                    else if (l.down.add(k.getKey()) && free) k.getValue().run();
                }
            } catch (Throwable t) {
                fail(l, "тик", t);
            }
        }
    }

    /** Нарисовать поверх игры (hud) или в мире. */
    static void draw(boolean hud, int w, int h, float pt) {
        if (loaded.isEmpty()) return;
        for (Loaded l : new ArrayList<Loaded>(loaded.values())) {
            List<Kit.Draw> q = hud ? l.huds : l.worlds;
            if (q.isEmpty()) continue;
            int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            boolean ok = false;
            if (hud) Ships.begin2d(w, h);
            else {
                GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
                GL11.glPushMatrix();
            }
            try {
                for (Kit.Draw d : new ArrayList<Kit.Draw>(q)) d.draw(w, h, pt);
                ok = true;
            } catch (Throwable t) {
                fail(l, hud ? "рисование поверх игры" : "рисование в мире", t);
            } finally {
                if (hud) Ships.end2d();
                else {
                    GL11.glPopMatrix();
                    GL11.glPopAttrib();
                }
                Ships.restoreGs(prev);
            }
            if (!ok) return;
        }
    }

    static boolean draws(boolean hud) {
        for (Loaded l : loaded.values()) if (!(hud ? l.huds : l.worlds).isEmpty()) return true;
        return false;
    }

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
            if (state == null && old.window != null && Screens.current == old.window) return false;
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
        if (old != null) unload(e.id);
        loaded.put(e.id, l);
        try {
            l.module.enable(new Kit(e.id));
            if (state != null) l.module.restore(state);
            System.out.println("[модули] " + (old == null ? "загружен " : "обновлён на ходу ") + e.id + " " + e.version);
        } catch (Throwable t) {
            fail(l, "загрузка", t);
            byte[] back = old == null || old.backup ? null : Assets.get(old.entry.sha);
            if (back != null) {
                System.err.println("[модули] " + e.id + ": возвращаю " + old.entry.version);
                Loaded o = new Loaded();
                o.entry = old.entry;
                o.backup = true;
                try {
                    prepare(o, o.entry, back);
                    loaded.put(e.id, o);
                    o.module.enable(new Kit(e.id));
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
            byte[] t = new byte[4096];
            for (int n; (n = z.read(t)) > 0; ) o.write(t, 0, n);
            main = new JsonParser().parse(new String(o.toByteArray(), Nav.UTF8)).getAsJsonObject().get("main").getAsString();
        }
        if (main == null) throw new IllegalStateException("нет client.json");
        File f = new File(Assets.dir(), e.sha);
        if (!f.isFile()) Files.write(f.toPath(), jar);
        l.loader = new URLClassLoader(new URL[] {f.toURI().toURL()}, ClientMods.class.getClassLoader());
        l.module = (ClientModule) Class.forName(main, true, l.loader).newInstance();
    }

    private static void report(Loaded l, String what, Throwable t) {
        System.err.println("[модули] " + l.entry.id + " — " + what + ": " + t);
        t.printStackTrace();
    }

    private static void fail(Loaded l, String what, Throwable t) {
        report(l, what, t);
        if (loaded.get(l.entry.id) == l) unload(l.entry.id);
    }

    private static void unload(String id) {
        Loaded l = loaded.remove(id);
        if (l == null) return;
        if (l.window != null && Screens.current == l.window) Screens.close(l.window);
        try {
            if (l.module != null) l.module.disable();
        } catch (Throwable t) {
            System.err.println("[модули] " + id + " при выгрузке: " + t);
        }
        release(l);
    }

    private static void release(Loaded l) {
        if (!l.hooks.isEmpty()) Hot.remove(l.hooks);
        l.loaders.add(l.loader);
        for (URLClassLoader c : l.loaders) try {
            if (c != null) c.close();
        } catch (java.io.IOException ignored) {
        }
    }

    private static Loaded of(String id) {
        Loaded l = loaded.get(id);
        if (l == null) throw new IllegalStateException("модуль " + id + " уже снят");
        return l;
    }

    static void take(String id, String ch, Kit.Handler h) {
        of(id).handlers.put(ch, h);
        of(id).taken.add(ch);
    }

    static void every(String id, Runnable r) {
        of(id).ticks.add(r);
    }

    static void drawing(String id, boolean hud, Kit.Draw d) {
        (hud ? of(id).huds : of(id).worlds).add(d);
    }

    static void key(String id, int code, Runnable r) {
        of(id).keys.put(code, r);
        of(id).down.add(code); // уже зажата — не считать нажатием
    }

    /** Класс модуля, которому нужны классы игры: он без пакета и грузится поверх игрового загрузчика. */
    static Class<?> game(String id, String name) throws Exception {
        Loaded l = of(id);
        if (l.loaders.isEmpty()) l.loaders.add(new URLClassLoader(l.loader.getURLs(), Items.cl()));
        return Class.forName(name, true, l.loaders.get(0));
    }

    static void hook(String id, String cls, String method, String desc, final Kit.Before b, final Kit.After a) {
        final Loaded l = of(id);
        l.hooks.add(Hot.add(Items.cl(), cls, method, desc, a != null, new java.util.function.Function<Object[], Object>() {
            @Override
            public Object apply(Object[] q) {
                if (l.dead != null) return a == null ? null : q[1];
                try {
                    if (a != null) return a.at(q[0], q[1]);
                    Object r = b.at(q[0], (Object[]) q[1]);
                    return r == Kit.GO ? null : new Object[] {r};
                } catch (Throwable t) { // снять отсюда нельзя: сейчас идёт сам метод
                    l.dead = t;
                    return a == null ? null : q[1];
                }
            }
        }));
    }

    static void listen(String id, String ch, Kit.Handler h) {
        Loaded l = loaded.get(id);
        if (l != null) l.handlers.put(ch, h);
    }

    static void opened(String id, Window w) {
        Loaded l = loaded.get(id);
        if (l != null) l.window = w;
    }

    /** Проверка без игры (VerifyModule): модуль из файла, без подписи. */
    static void testLoad(String id, String version, byte[] jar) throws Exception {
        Assets.keep(jar);
        Entry e = new Entry();
        e.id = id;
        e.version = version;
        e.sha = Assets.hex(jar);
        Assets.dir().mkdirs();
        swap(e, jar);
    }

    private ClientMods() {}
}
