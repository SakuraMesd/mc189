package mc189.launcher;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Режимы в правой панели (docs/LAUNCHER-MODES.md): имена, описания и онлайн приходят с сервера — меняются без выпуска
 * лаунчера. Сервера не слышно — прошлый ответ, а его нет — вшитый список (без онлайна).
 */
final class Modes {
    static final class Mode {
        String id, name, desc, image, server, go;
        /** -1 — неизвестно или не отвечает */
        int online = -1;
    }

    static final int MAX = 3;

    private static Mode mode(String id, String name, String desc, String image, String server, String go) {
        Mode m = new Mode();
        m.id = id;
        m.name = name;
        m.desc = desc;
        m.image = image;
        m.server = server;
        m.go = go;
        return m;
    }

    static List<Mode> builtin() {
        List<Mode> l = new ArrayList<Mode>();
        l.add(mode("sao", "Лобби", "Все режимы в одном месте", "odyssey", "play.mc-ru.org:25565", ""));
        l.add(mode("cham", "Хамелеон", "Прятки с раскраской", "nebula", "cham.mc-ru.org:25565", ""));
        l.add(mode("paper", "Призон", "На новом Minecraft 26.3", "outpost", "play.mc-ru.org:25565", "paper"));
        return l;
    }

    private static String str(JsonObject o, String k, String re) {
        String s = Install.optStr(o, k);
        if (s == null) return "";
        s = s.trim();
        return s.matches(re) ? s : "";
    }

    /** Ответ сервера → режимы; непонятный режим — пропустить. Пусто — ответ негодный. */
    static List<Mode> parse(JsonObject r, boolean live) {
        List<Mode> l = new ArrayList<Mode>();
        JsonArray a = r.has("modes") && r.get("modes").isJsonArray() ? r.getAsJsonArray("modes") : new JsonArray();
        for (JsonElement e : a) {
            if (!e.isJsonObject() || l.size() == MAX) continue;
            JsonObject o = e.getAsJsonObject();
            Mode m = mode(str(o, "id", "[a-z0-9_-]{1,32}"), str(o, "name", "[^\\p{Cntrl}]{1,40}"), str(o, "desc", "[^\\p{Cntrl}]{0,60}"),
                    str(o, "image", "[a-z0-9_-]{1,32}"), str(o, "server", "[A-Za-z0-9.-]{1,64}:[0-9]{1,5}"), str(o, "go", "[a-z0-9_-]{0,32}"));
            if (m.id.isEmpty() || m.name.isEmpty() || m.server.isEmpty()) continue;
            if (live && o.has("online") && o.get("online").isJsonPrimitive()) m.online = Math.max(0, o.get("online").getAsInt());
            l.add(m);
        }
        return l;
    }

    private static File cache() {
        return new File(SelfUpdate.dir(), "modes.json");
    }

    /** Что показать сразу, пока сервер не ответил. */
    static List<Mode> start() {
        try {
            List<Mode> l = parse(Install.json(Install.read(cache())), false);
            if (!l.isEmpty()) return l;
        } catch (Exception ignored) { /* первый запуск */
        }
        return builtin();
    }

    /** Спросить сервер (не в потоке окна); null — не ответил. */
    static List<Mode> ask() {
        for (String u : Accounts.URLS) {
            List<Mode> l = ask(u + "status");
            if (l != null) return l;
        }
        return null;
    }

    private static List<Mode> ask(String url) {
        try {
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", "mc189-launcher");
            if (c.getResponseCode() != 200) return null;
            java.io.InputStream in = c.getInputStream();
            byte[] b;
            try { b = Install.readAll(in); } finally { in.close(); }
            List<Mode> l = parse(Install.json(b), true);
            if (l.isEmpty()) return null;
            try {
                Install.write(cache(), b);
            } catch (Exception ignored) {
            }
            return l;
        } catch (Exception e) {
            return null;
        }
    }

    /** Выбранный режим; такого больше нет — первый. */
    static Mode pick(List<Mode> l, String id) {
        for (Mode m : l) if (m.id.equals(id)) return m;
        return l.isEmpty() ? builtin().get(0) : l.get(0);
    }

    static List<Mode> offline(List<Mode> l) {
        for (Mode m : l) m.online = -1;
        return Collections.unmodifiableList(l);
    }

    private Modes() {}
}
