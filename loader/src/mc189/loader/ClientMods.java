package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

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
        Window window;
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

    /** Каждый тик: что скачалось — загрузить. */
    static void tick() {
        for (int i = 0; i < wait.size(); i++) {
            Entry e = wait.get(i);
            byte[] d = Assets.get(e.sha);
            if (d == null) continue;
            wait.remove(i--);
            unload(e.id);
            load(e, d);
        }
    }

    static void load(Entry e, byte[] jar) {
        Loaded l = new Loaded();
        l.entry = e;
        try {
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
            loaded.put(e.id, l);
            l.module.enable(new Kit(e.id));
            System.out.println("[модули] загружен " + e.id + " " + e.version);
        } catch (Throwable t) {
            loaded.put(e.id, l);
            fail(l, "загрузка", t);
        }
    }

    private static void fail(Loaded l, String what, Throwable t) {
        System.err.println("[модули] " + l.entry.id + " — " + what + ": " + t);
        t.printStackTrace();
        unload(l.entry.id);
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
        try {
            if (l.loader != null) l.loader.close();
        } catch (java.io.IOException ignored) {
        }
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
    static void testLoad(String id, byte[] jar) throws Exception {
        Entry e = new Entry();
        e.id = id;
        e.version = "test";
        e.sha = Assets.hex(jar);
        Assets.dir().mkdirs();
        load(e, jar);
    }

    private ClientMods() {}
}
