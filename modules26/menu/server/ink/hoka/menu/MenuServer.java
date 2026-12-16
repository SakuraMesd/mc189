package ink.hoka.menu;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import ink.hoka.modules.api.ServerApi;
import ink.hoka.modules.api.ServerModule;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Меню режимов на 26.3 (docs/MENU26.md): /menu и /modes открывают меню «modes», нарисованное в студии для лобби 1.8.9.
 * Файлы — data/menu/menus/modes.json и data/menu/images/&lt;sha&gt;: копия с главного сервера, обновляется сама (служба mc189-menu-sync).
 */
public final class MenuServer implements ServerModule, Listener {
    private static final String MENU = "modes";
    private ServerApi api;
    private JsonObject doc;
    private long at = -1;
    private final Map<UUID, Long> clicks = new HashMap<>();

    @Override
    public void enable(ServerApi a) {
        api = a;
        a.listen(this);
        for (String c : new String[] {"menu", "modes"}) a.command(c, "выбор режима", true, (who, args) -> {
            if (who instanceof Player p) open(p);
            else who.sendMessage("Команда для игрока");
        });
        a.onReady(p -> { // картинки — заранее, чтобы меню открылось сразу целиком
            JsonObject d = load();
            if (d == null) return;
            JsonArray l = new JsonArray();
            for (String s : images(d)) l.add(new JsonPrimitive(s));
            send(p, 3, l.toString().getBytes(StandardCharsets.UTF_8));
        });
        a.onMessage(this::message);
        a.log().info(load() == null ? "меню ещё нет: " + file() : "меню на месте, картинок " + images(doc).size());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        clicks.remove(e.getPlayer().getUniqueId());
    }

    private Path file() {
        return api.dataDir().resolve("menus/" + MENU + ".json");
    }

    /** Меню с диска; поменялось — перечитать, испорчено — остаёмся на прежнем. */
    private JsonObject load() {
        try {
            long t = Files.getLastModifiedTime(file()).toMillis();
            if (t != at) {
                JsonObject d = new JsonParser().parse(Files.readString(file())).getAsJsonObject();
                if (!d.has("els") || !d.get("els").isJsonArray()) throw new IOException("нет списка els");
                doc = d;
                at = t;
            }
        } catch (Exception e) {
            if (doc != null) api.log().warning("меню не перечитано: " + e);
        }
        return doc;
    }

    private static String str(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e == null || !e.isJsonPrimitive() ? "" : e.getAsString();
    }

    private static Set<String> images(JsonObject d) {
        Set<String> r = new LinkedHashSet<>();
        for (JsonElement e : d.getAsJsonArray("els")) if (e.isJsonObject() && str(e.getAsJsonObject(), "img").matches("[0-9a-f]{64}")) r.add(str(e.getAsJsonObject(), "img"));
        return r;
    }

    private void send(Player p, int op, byte[] d) {
        byte[] b = new byte[d.length + 1];
        b[0] = (byte) op;
        System.arraycopy(d, 0, b, 1, d.length);
        api.send(p, b);
    }

    private void open(Player p) {
        JsonObject d = load();
        if (d == null) {
            p.sendMessage("§cМеню пока не готово. Вернуться в лобби — /hub");
            return;
        }
        JsonObject c = new JsonParser().parse(d.toString()).getAsJsonObject();
        for (JsonElement e : c.getAsJsonArray("els")) {
            if (!e.isJsonObject()) continue;
            String t = str(e.getAsJsonObject(), "text");
            if (t.contains("{")) e.getAsJsonObject().addProperty("text", t.replace("{player}", p.getName()).replace("{online}", String.valueOf(Bukkit.getOnlinePlayers().size())));
        }
        send(p, 1, c.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void message(Player p, byte[] b) {
        if (b.length < 2) return;
        String s = new String(b, 1, b.length - 1, StandardCharsets.UTF_8);
        switch (b[0]) {
            case 1 -> pictures(p, s);
            case 2 -> {
                String[] q = s.split("\n", 2);
                if (q.length == 2 && q[0].equals(MENU)) click(p, q[1]);
            }
            case 3 -> {
                if (s.equals("old")) api.log().info(p.getName() + ": старый клиент — выхожу просто в лобби");
                p.performCommand("hub");
            }
            default -> { }
        }
    }

    private void pictures(Player p, String json) {
        JsonObject d = load();
        if (d == null || json.length() > 20000) return;
        Set<String> mine = images(d);
        JsonElement l;
        try {
            l = new JsonParser().parse(json);
        } catch (RuntimeException e) {
            return;
        }
        if (!l.isJsonArray()) return;
        Set<String> done = new LinkedHashSet<>();
        for (JsonElement e : l.getAsJsonArray()) {
            String sha = e.isJsonPrimitive() ? e.getAsString() : "";
            if (!mine.contains(sha) || !done.add(sha)) continue; // только картинки этого меню
            try {
                byte[] f = Files.readAllBytes(api.dataDir().resolve("images/" + sha));
                if (f.length > 890_000) continue;
                byte[] o = new byte[64 + f.length];
                System.arraycopy(sha.getBytes(StandardCharsets.US_ASCII), 0, o, 0, 64);
                System.arraycopy(f, 0, o, 64, f.length);
                send(p, 2, o);
            } catch (IOException x) {
                api.log().warning("нет картинки " + sha);
            }
        }
    }

    /** Действие — из своего файла, а не от игрока. */
    private void click(Player p, String el) {
        long now = System.currentTimeMillis();
        Long was = clicks.put(p.getUniqueId(), now);
        JsonObject d = load();
        if (d == null || was != null && now - was < 150) return;
        String a = "";
        for (JsonElement e : d.getAsJsonArray("els")) {
            JsonObject o = e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
            if (str(o, "id").equals(el) && !str(o, "enabled").equals("false")) a = str(o, "action");
        }
        if (a.startsWith("msg:")) p.sendMessage(a.substring(4).replace("{player}", p.getName()).replaceAll("&([0-9a-fk-or])", "§$1"));
        if (!a.startsWith("cmd:")) return;
        String c = a.substring(4).trim();
        if (c.startsWith("/")) c = c.substring(1);
        if (c.equals("dual paper")) {
            send(p, 5, new byte[1]);
            p.sendMessage("§7Ты уже в этом режиме");
        } else if (c.equals("hub") || c.equals("spawn")) {
            send(p, 5, new byte[1]);
            p.performCommand("hub");
        } else if (c.matches("server [a-z0-9_-]{1,32}")) {
            send(p, 4, c.getBytes(StandardCharsets.UTF_8));
        } else {
            send(p, 5, new byte[1]);
            p.sendMessage("§7Это работает в лобби: §f/hub");
        }
    }
}
