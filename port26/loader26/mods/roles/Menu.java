package honoka.loader26.mods.roles;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import honoka.loader26.kit.Kit;
import honoka.loader26.kit.Window;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Окно ролей. Слева — список (группы или игроки), справа — выбранное: вид, права, группы. Каждая кнопка — команда /lp: проверки и журнал на
 * сервере одни и те же, что в чате; ответ приходит новым состоянием.
 */
final class Menu implements Window {
    private static final String[] PAGES = {"Группы", "Игроки", "Лестницы", "Чат", "Журнал"};
    private static final int[] TIMES = {0, 3600, 86400, 7 * 86400, 30 * 86400, 90 * 86400};
    private static final String[] TIME_NAMES = {"навсегда", "1 час", "1 день", "7 дней", "30 дней", "90 дней"}, TIME_ARGS = {"", "1h", "1d", "7d", "30d", "90d"};
    private static final String[] SERVERS = {"", "sao", "cham"}, SERVER_NAMES = {"везде", "лобби", "«Хамелеон»"};
    private static final int GREEN = 0x7BE08A, RED = 0xFF8A8A;

    private final Kit kit;
    private final Gui g;
    private double uw = 640, uh = 360;

    private JsonObject st;
    private JsonArray catalog = new JsonArray(), log = new JsonArray();
    private final TreeSet<String> seen = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    private long logNow;
    private int page;
    /** что выбрано на страницах групп, игроков и лестниц */
    private final String[] picked = {"", "", ""};
    private int tab;
    private final Map<String, Double> scroll = new HashMap<>(), scrollMax = new HashMap<>();
    private final Map<String, String> search = new HashMap<>();
    private int time, server, filter;
    private String note = "";
    private boolean noteBad;
    private long noteAt, sureAt;
    private String sure = "";

    /** Поле, которое правят: отправляется, когда из него вышли или нажали Enter. */
    private String draftKey, draft, draftWas;
    private Consumer<String> draftSend;

    Menu(Kit k) {
        kit = k;
        g = new Gui(k);
    }

    // ---------- связь ----------

    private void send(JsonObject o) {
        kit.send(Roles.CH, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    void send(String op) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        send(o);
    }

    /** Выполнить команду /lp. */
    private void run(String cmd) {
        JsonObject o = new JsonObject();
        o.addProperty("op", "do");
        o.addProperty("cmd", cmd);
        send(o);
    }

    private void select(int pg, String id) {
        commit();
        picked[pg] = id;
        if (pg > 1) return;
        JsonObject o = new JsonObject();
        o.addProperty("op", "sel");
        o.addProperty("kind", pg == 0 ? "group" : "user");
        o.addProperty("id", id);
        send(o);
    }

    void got(String op, JsonObject o) {
        switch (op) {
            case "open", "state" -> {
                st = o;
                // выбранную группу удалили или переименовали
                if (!picked[0].isEmpty() && !groups().has(picked[0])) picked[0] = "";
                if (!picked[2].isEmpty() && !st.getAsJsonObject("tracks").has(picked[2])) picked[2] = "";
                if (picked[0].isEmpty() && page == 0) select(0, "default");
                else if (op.equals("open") && page < 2 && !picked[page].isEmpty()) select(page, picked[page]);
                if (page == 4) send("log");
            }
            case "catalog" -> {
                catalog = o.getAsJsonArray("list");
                seen.clear();
                for (JsonElement e : o.getAsJsonArray("seen")) seen.add(e.getAsString());
            }
            case "log" -> {
                log = o.getAsJsonArray("log");
                logNow = o.get("now").getAsLong();
            }
            case "msg" -> {
                note = o.get("msg").getAsString();
                noteBad = !o.get("ok").getAsBoolean();
                noteAt = System.currentTimeMillis();
            }
            default -> { }
        }
    }

    private JsonObject groups() {
        return st.getAsJsonObject("groups");
    }

    /** Подробности выбранного; null — ещё не пришли. */
    private JsonObject sel() {
        JsonObject s = st != null && st.has("sel") && st.get("sel").isJsonObject() ? st.getAsJsonObject("sel") : null;
        return s != null && page < 2 && s.get("kind").getAsString().equals(page == 0 ? "group" : "user") && s.get("id").getAsString().equalsIgnoreCase(picked[page]) ? s : null;
    }

    private boolean root() {
        return st.getAsJsonObject("me").get("root").getAsBoolean();
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    private static JsonArray arr(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
    }

    private static String meta(JsonObject h, String k) {
        return h.has("meta") && h.getAsJsonObject("meta").has(k) ? str(h.getAsJsonObject("meta").getAsJsonObject(k), "v") : "";
    }

    private static long until(JsonObject n) {
        return n.has("until") ? n.get("until").getAsLong() : 0;
    }

    private String left(long until) {
        long s = until - st.get("now").getAsLong();
        if (s >= 86400) return s / 86400 + " д";
        return s >= 3600 ? s / 3600 + " ч" : Math.max(1, s / 60) + " мин";
    }

    // ---------- цвета ----------

    private static final int[] MC = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA, 0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};

    /** «&a» и «&#RRGGBB» → цвета игры, как делает сервер (data.rs paint). */
    static String paint(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); ) {
            char c = s.charAt(i);
            int h = c == '#' ? i + 1 : c == '&' && i + 1 < s.length() && s.charAt(i + 1) == '#' ? i + 2 : -1;
            if (h >= 0 && h + 6 <= s.length() && s.substring(h, h + 6).matches("[0-9a-fA-F]{6}")) {
                int v = Integer.parseInt(s.substring(h, h + 6), 16), best = 15, far = Integer.MAX_VALUE;
                for (int k = 0; k < 16; k++) {
                    int r = (v >> 16 & 255) - (MC[k] >> 16 & 255), q = (v >> 8 & 255) - (MC[k] >> 8 & 255), w = (v & 255) - (MC[k] & 255), d = r * r + q * q + w * w;
                    if (d < far) {
                        far = d;
                        best = k;
                    }
                }
                b.append('§').append(Integer.toHexString(best));
                i = h + 6;
            } else {
                b.append(c == '&' && i + 1 < s.length() && "0123456789abcdefklmnor".indexOf(Character.toLowerCase(s.charAt(i + 1))) >= 0 ? '§' : c);
                i++;
            }
        }
        return b.toString();
    }

    private static String bare(String s) {
        return s.replaceAll("§.", "");
    }

    // ---------- детали ----------

    private void say(String s, boolean bad) {
        note = s;
        noteBad = bad;
        noteAt = System.currentTimeMillis();
    }

    private void btn(String t, double x, double y, double w, boolean on, String hint, Runnable r) throws Exception {
        g.btn(t, x, y, w, 14, on ? Kit.PRIMARY : Kit.NORMAL, r);
        if (!hint.isEmpty() && g.over(x, y, w, 14)) g.tip = hint;
    }

    /** Опасное — со второго нажатия. */
    private void danger(String key, String t, double x, double y, double w, Runnable r) throws Exception {
        boolean now = sure.equals(key) && System.currentTimeMillis() - sureAt < 3000;
        g.btn(now ? "Точно?" : t, x, y, w, 14, Kit.DANGER, () -> {
            if (now) {
                sure = "";
                r.run();
            } else {
                sure = key;
                sureAt = System.currentTimeMillis();
            }
        });
    }

    /** Поле с отправкой при выходе из него. */
    private void field(String key, String v, String hint, double x, double y, double w, int max, Consumer<String> send) throws Exception {
        boolean f = g.focus.equals(key);
        g.field(key, v, hint, x, y, w, max, t -> {
            if (!key.equals(draftKey)) {
                commit();
                draftKey = key;
                draftWas = v;
                draftSend = send;
            }
            draft = t;
        });
        if (f && g.over(x, y, w, 14)) g.tip = "Enter — сохранить";
    }

    private void commit() {
        String k = draftKey, v = draft, was = draftWas;
        Consumer<String> s = draftSend;
        draftKey = null;
        draft = null;
        if (k != null && v != null && !v.equals(was)) s.accept(v);
    }

    private String query(String key, String hint, double x, double y, double w) throws Exception {
        String v = search.getOrDefault(key, "");
        g.field("?" + key, v, hint, x, y, w, 40, t -> {
            search.put(key, t);
            scroll.put(key, 0.0);
        });
        return v.toLowerCase(Locale.ROOT).trim();
    }

    private interface Row {
        void draw(int i, double y) throws Exception;
    }

    /** Прокручиваемый список одинаковых строк. */
    private void rows(String key, double x, double y, double w, double h, int n, double rh, Row r) throws Exception {
        double max = Math.max(0, n * rh - h), at = Math.max(0, Math.min(max, scroll.getOrDefault(key, 0.0)));
        scroll.put(key, at);
        scrollMax.put(key, max);
        g.area(x, y, w, h).wheel = d -> scroll.put(key, Math.max(0, Math.min(max, scroll.getOrDefault(key, 0.0) - d * rh * 2)));
        g.clip(x, y, w, h);
        for (int i = (int) (at / rh); i < n && i * rh - at < h; i++) r.draw(i, y + i * rh - at);
        g.noClip();
        g.bar(x + w - 3, y, h, at, max);
    }

    private void row(double x, double y, double w, double h, boolean on) {
        kit.rect(x, y, w, h, on ? 0xFF050A24 : g.over(x, y, w, h) ? 0xFF223372 : 0xFF101A45);
        if (on) { // тёмное, с чертой: на синем пропадали бы синие роли
            kit.rect(x, y, 2, h, 0xFF2EE6FF);
            kit.rect(x, y + h - 1, w, 1, 0xFF2EE6FF);
        }
    }

    // ---------- окно ----------

    @Override
    public void size(int w, int h) {
        g.sc = kit.scale(h);
        g.windowH = h;
        uw = w / (double) g.sc;
        uh = h / (double) g.sc;
    }

    @Override
    public void draw(int px, int py, float pt) {
        g.mx = px / (double) g.sc;
        g.my = py / (double) g.sc;
        if (draftKey != null && !g.focus.equals(draftKey)) commit();
        kit.drawItems(new double[] {-1, 0, -1, 0, 0, 0}, 1); // ничего не рисует: сверяет память игры о текстурах — иначе шрифт может взять чужую
        kit.begin(g.sc);
        try {
            g.begin();
            if (st == null) return;
            top();
            double y = 27, h = uh - y - 18;
            switch (page) {
                case 0, 1 -> {
                    left(3, y, 158, h);
                    main(164, y, uw - 167, h);
                }
                case 2 -> tracks(3, y, uw - 6, h);
                case 3 -> chat(3, y, uw - 6, h);
                default -> journal(3, y, uw - 6, h);
            }
            hint();
        } catch (Exception e) {
            kit.log("меню: " + e + " " + (e.getStackTrace().length > 0 ? e.getStackTrace()[0] : ""));
        } finally {
            kit.unclip();
            kit.end();
        }
    }

    private void top() throws Exception {
        kit.box(0, 0, uw, 24, 0.97);
        double x = 5;
        for (int i = 0; i < PAGES.length; i++) {
            int k = i;
            double w = kit.width(PAGES[i]) + 16;
            g.btn(PAGES[i], x, 4, w, 16, page == i ? Kit.PRIMARY : Kit.NORMAL, () -> {
                commit();
                page = k;
                if (k < 2 && !picked[k].isEmpty()) select(k, picked[k]);
                else if (k == 0) select(0, "default");
                if (k == 4) send("log");
            });
            x += w + 2;
        }
        String me = root() ? "ты — оператор" : "правишь только младших";
        if (x + kit.width(me) + 40 < uw) kit.text(me, uw - 30 - kit.width(me), 8, Gui.DIM);
        g.btn("×", uw - 21, 4, 16, 16, Kit.NORMAL, () -> kit.close(this));
    }

    private void hint() throws Exception {
        String t = g.tip;
        int c = Gui.SOFT;
        if (t.isEmpty() && System.currentTimeMillis() - noteAt < 5000) {
            t = note;
            c = noteBad ? RED : GREEN;
        } else if (t.isEmpty() && st.has("broken") && !st.get("broken").isJsonNull()) {
            t = "Файл ролей испорчен — правки не сохранятся. Исправь его и набери /lp reload";
            c = RED;
        }
        if (t.isEmpty()) return;
        kit.text(kit.fit(t, (int) uw - 12), 7, uh - 12, c);
    }

    // ---------- слева: группы или игроки ----------

    private void left(double x, double y, double w, double h) throws Exception {
        kit.box(x, y, w, h, 0.95);
        double ix = x + 5, iw = w - 10;
        if (page == 0) {
            List<String> ids = byWeight();
            rows("groups", ix, y + 5, iw, h - 27, ids.size(), 19, (i, ry) -> {
                String id = ids.get(i);
                JsonObject q = groups().getAsJsonObject(id);
                row(ix, ry, iw - 5, 18, id.equals(picked[0]));
                String p = paint(meta(q, "color")) + (meta(q, "prefix").isEmpty() ? str(q, "title") : paint(meta(q, "prefix")).trim());
                kit.text(kit.fit(p, (int) iw - 44), ix + 5, ry + 5, Gui.W);
                String wt = q.has("weight") ? q.get("weight").getAsString() : "0";
                kit.text(wt, ix + iw - 11 - kit.width(wt), ry + 5, Gui.DIM);
                g.area(ix, ry, iw - 5, 18).press = () -> select(0, id);
                if (g.over(ix, ry, iw - 5, 18)) g.tip = id + " — «" + str(q, "title") + "», вес " + wt + ": чем больше, тем главнее";
            });
            String name = search.getOrDefault("new", "");
            g.field("?new", name, "id новой группы", ix, y + h - 19, iw - 52, 24, t -> search.put("new", t.toLowerCase(Locale.ROOT)));
            btn("Создать", ix + iw - 50, y + h - 19, 50, !name.isEmpty(), "Группа латиницей: vip, builder", () -> {
                if (name.isEmpty()) {
                    say("Сначала впиши id группы латиницей", true);
                    return;
                }
                run("creategroup " + name);
                search.remove("new");
                picked[0] = name;
                JsonObject o = new JsonObject();
                o.addProperty("op", "sel");
                o.addProperty("kind", "group");
                o.addProperty("id", name);
                send(o);
            });
            return;
        }
        String q = query("users", "Ник", ix, y + 5, iw);
        Map<String, JsonObject> own = new HashMap<>();
        for (JsonElement e : arr(st, "users")) own.put(e.getAsJsonObject().get("id").getAsString(), e.getAsJsonObject());
        // в игре — первыми, потом те, у кого есть роль, потом все, кто заходил
        List<String> l = new ArrayList<>();
        TreeSet<String> was = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (JsonElement e : arr(st, "online")) if (was.add(e.getAsString())) l.add(e.getAsString());
        int online = l.size();
        for (JsonObject o : own.values()) if (was.add(str(o, "n"))) l.add(str(o, "n"));
        for (String s : seen) if (was.add(s)) l.add(s);
        String raw = search.getOrDefault("users", "").trim();
        List<String> f = new ArrayList<>();
        List<Boolean> on = new ArrayList<>();
        for (int i = 0; i < l.size(); i++) if (l.get(i).toLowerCase(Locale.ROOT).contains(q)) {
            f.add(l.get(i));
            on.add(i < online);
        }
        boolean add = raw.matches("[A-Za-z0-9_]{1,16}") && !was.contains(raw);
        if (add) {
            f.add(0, raw);
            on.add(0, false);
        }
        rows("users", ix, y + 23, iw, h - 28, f.size(), 17, (i, ry) -> {
            String n = f.get(i);
            row(ix, ry, iw - 5, 16, n.equalsIgnoreCase(picked[1]));
            kit.rect(ix + 4, ry + 6, 4, 4, on.get(i) ? 0xFF58D86A : 0xFF3A4678);
            JsonObject u = own.get(n.toLowerCase(Locale.ROOT));
            String role = "", c = "";
            if (u != null) {
                int best = -1;
                for (JsonElement e : arr(u, "g")) {
                    JsonObject gr = groups().has(e.getAsString()) ? groups().getAsJsonObject(e.getAsString()) : null;
                    int wt = gr == null ? -1 : gr.has("weight") ? gr.get("weight").getAsInt() : 0;
                    if (wt <= best) continue;
                    best = wt;
                    role = paint(meta(gr, "color")) + str(gr, "title");
                    c = paint(meta(gr, "color"));
                }
            }
            String r = kit.fit(role, 62);
            kit.text(kit.fit(add && i == 0 ? "Открыть: " + n : c + n, (int) iw - 22 - kit.width(r)), ix + 12, ry + 4, Gui.W);
            kit.text(r, ix + iw - 9 - kit.width(r), ry + 4, Gui.SOFT);
            g.area(ix, ry, iw - 5, 16).press = () -> select(1, n);
        });
    }

    private List<String> byWeight() {
        List<String> ids = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : groups().entrySet()) ids.add(e.getKey());
        ids.sort((a, b) -> Integer.compare(weight(b), weight(a)));
        return ids;
    }

    private int weight(String id) {
        JsonObject q = groups().getAsJsonObject(id);
        return q != null && q.has("weight") ? q.get("weight").getAsInt() : 0;
    }

    // ---------- справа: выбранное ----------

    private void main(double x, double y, double w, double h) throws Exception {
        kit.box(x, y, w, h, 0.95);
        JsonObject s = sel();
        if (s == null) {
            kit.text(picked[page].isEmpty() ? page == 1 ? "Выбери игрока слева или впиши ник" : "Выбери группу слева" : "Загружаю…", x + 10, y + 12, Gui.SOFT);
            return;
        }
        boolean user = page == 1;
        JsonObject hd = s.getAsJsonObject("h"), look = s.getAsJsonObject("style");
        String id = s.get("id").getAsString(), who = (user ? "user " : "group ") + id + " ";
        double ix = x + 8, iw = w - 16;
        // как выглядит: список игроков, над головой, чат
        kit.text(user ? str(hd, "title") : str(hd, "title") + " §8" + id, ix, y + 8, Gui.GOLD);
        String over = str(look, "pre") + (user ? str(hd, "title") : "Игрок") + str(look, "suf");
        kit.well(ix, y + 20, iw, 28, false);
        kit.text("Чат", ix + 5, y + 24, Gui.DIM);
        kit.text(kit.fit(str(look, "chat").replace("{msg}", "Всем привет!"), (int) iw - 60), ix + 50, y + 24, Gui.W);
        kit.text("Над ником", ix + 5, y + 36, Gui.DIM);
        kit.text(kit.fit(over, (int) iw / 2 - 66), ix + 64, y + 36, Gui.W);
        kit.text("Tab", ix + iw / 2 + 6, y + 36, Gui.DIM);
        kit.text(kit.fit(str(look, "tab"), (int) iw / 2 - 36), ix + iw / 2 + 30, y + 36, Gui.W);
        double ty = y + 52;
        String[] t = user ? new String[] {"Группы", "Права", "Вид", "Итог"} : new String[] {"Вид", "Права", "Наследует", "Игроки"};
        double tw = iw / 4;
        for (int i = 0; i < 4; i++) {
            int k = i;
            g.btn(t[i], ix + i * tw, ty, tw - 2, 15, tab == i ? Kit.PRIMARY : Kit.NORMAL, () -> {
                commit();
                tab = k;
            });
        }
        double cy = ty + 20, ch = y + h - cy - 5;
        switch (t[tab]) {
            case "Вид" -> look(who, hd, user, ix, cy, iw, ch);
            case "Права" -> perms(who, s, hd, ix, cy, iw, ch);
            case "Группы", "Наследует" -> parents(who, s, hd, user, ix, cy, iw, ch);
            case "Игроки" -> members(s, id, ix, cy, iw, ch);
            default -> result(who, s, id, ix, cy, iw, ch);
        }
    }

    /** На сколько и где действует то, что сейчас выдадут. */
    private void terms(double x, double y, double w) throws Exception {
        kit.text("Выдать", x, y + 3, Gui.DIM);
        btn(TIME_NAMES[time], x + 40, y, 62, time > 0, "На сколько выдавать — нажимай, чтобы сменить", () -> time = (time + 1) % TIMES.length);
        btn(SERVER_NAMES[server], x + 104, y, 70, server > 0, "На каком режиме действует", () -> server = (server + 1) % SERVERS.length);
    }

    private String at() {
        return server == 0 ? "" : " server=" + SERVERS[server];
    }

    // ---------- вид ----------

    private void look(String who, JsonObject hd, boolean user, double x, double y, double w, double h) throws Exception {
        double ry = y, fx = x + 78, fw = w - 78;
        if (!user) {
            kit.text("Название", x, ry + 3, Gui.SOFT);
            field("title" + who, str(hd, "title"), "как называется", fx, ry, fw - 96, 32, v -> run(who + "setdisplayname " + v));
            kit.text("Вес", x + w - 90, ry + 3, Gui.SOFT);
            field("weight" + who, hd.has("weight") ? hd.get("weight").getAsString() : "0", "0", x + w - 64, ry, 64, 3, v -> run(who + "setweight " + v.trim()));
            if (g.over(x + w - 90, ry, 90, 14)) g.tip = "От 0 до 499: чьи права и приставка главнее и кто выше в списке игроков";
            ry += 18;
        }
        String[] k = {"prefix", "suffix", "color", "tag"};
        String[] n = {"Приставка", "Окончание", "Цвет ника", "Над головой"};
        String[] hint = {"&c[Админ] ", " &e★", "&c или &#FF5050", "короткая: &c[А] "};
        String[] tip = {"Перед ником в чате и списке игроков. Пробел в конце — отступ от ника", "После ника", "Цвет ника: &c, вместе с &l — жирный", "Перед ником над головой: вместе с цветом до 16 знаков. Пусто — обычная, если влезет"};
        for (int i = 0; i < 4; i++) {
            String key = k[i];
            kit.text(n[i], x, ry + 3, Gui.SOFT);
            field(key + who, meta(hd, key), hint[i], fx, ry, fw - 96, 48, v -> run(v.isEmpty() ? who + "meta clear " + key : who + "meta set" + key + " \"" + v + "\""));
            String p = paint(meta(hd, key));
            kit.text(kit.fit(key.equals("color") && !p.isEmpty() ? p + "Ник" : p, 88), x + w - 90, ry + 3, Gui.W);
            if (g.over(x, ry, w, 14) && !g.focus.equals(key + who)) g.tip = tip[i];
            ry += 18;
        }
        // палитра: вставляет цвет в поле, где стоит курсор
        kit.text("Цвета", x, ry + 4, Gui.SOFT);
        String codes = "0123456789abcdef";
        for (int i = 0; i < 16; i++) {
            String c = "&" + codes.charAt(i);
            double sx = fx + i * 15;
            boolean hot = g.over(sx, ry, 14, 14);
            kit.rect(sx, ry, 14, 14, hot ? 0xFFFFFFFF : 0xFF050A24);
            kit.rect(sx + 1, ry + 1, 12, 12, 0xFF000000 | MC[i]);
            code(sx, ry, 14, c, "Вставить " + c + " в поле, где курсор");
        }
        ry += 17;
        String[][] f = {{"&l", "§lЖ"}, {"&o", "§oК"}, {"&n", "§nЧ"}, {"&m", "§mЗ"}, {"&r", "Сброс"}};
        double bx = fx;
        for (String[] q : f) {
            double bw = kit.width(bare(q[1])) + 12;
            kit.button(q[1], (int) bx, (int) ry, (int) bw, 14, Kit.NORMAL, g.over(bx, ry, bw, 14));
            code(bx, ry, bw, q[0], "Вставить " + q[0]);
            bx += bw + 2;
        }
        kit.text("Точный цвет — &#RRGGBB", bx + 6, ry + 3, Gui.DIM);
        ry += 20;
        kit.text("Картинка", x, ry + 3, Gui.DIM);
        kit.text("появится позже: место под неё уже есть", fx, ry + 3, Gui.DIM);
        ry += 20;
        if (user) return;
        String id = picked[0];
        if (!id.equals("default")) {
            danger("del" + id, "Удалить группу", x, ry, 100, () -> {
                run("deletegroup " + id);
                picked[0] = "default";
            });
        }
        String to = search.getOrDefault("copy", "");
        g.field("?copy", to, "id копии", x + w - 160, ry, 80, 24, v -> search.put("copy", v.toLowerCase(Locale.ROOT)));
        btn("Копировать", x + w - 78, ry, 78, !to.isEmpty(), "Такая же группа под другим id", () -> {
            if (to.isEmpty()) say("Впиши id для копии", true);
            else run(who + "clone " + to);
            search.remove("copy");
        });
    }

    /** Кнопка цвета не забирает курсор из поля. */
    private void code(double x, double y, double w, String c, String hint) {
        if (g.over(x, y, w, 14)) g.tip = hint;
        Gui.Area a = g.area(x, y, w, 14);
        a.keep = true;
        a.press = () -> {
            if (g.focus.isEmpty() || g.focus.startsWith("?")) say("Сначала нажми на поле: приставку, окончание или цвет", true);
            else g.insert(c);
        };
    }

    // ---------- права ----------

    private void perms(String who, JsonObject s, JsonObject hd, double x, double y, double w, double h) throws Exception {
        String q = query("perms", "Найти или вписать право", x, y, w - 298);
        String[] fn = {"Все", "Здесь"};
        for (int i = 0; i < 2; i++) {
            int k = i;
            btn(fn[i], x + w - 294 + i * 46, y, 45, filter == i, i == 0 ? "Все права, какие есть" : "Только заданные прямо здесь", () -> filter = k);
        }
        terms(x + w - 196, y, 190);
        // своё: право → узлы (бывает и постоянное, и временное, и для одного режима)
        Map<String, List<JsonObject>> own = new HashMap<>();
        for (JsonElement e : arr(hd, "nodes")) own.computeIfAbsent(str(e.getAsJsonObject(), "k"), k -> new ArrayList<>()).add(e.getAsJsonObject());
        Map<String, JsonArray> all = new HashMap<>();
        for (JsonElement e : arr(s, "perms")) all.put(e.getAsJsonArray().get(0).getAsString(), e.getAsJsonArray());
        Map<String, String[]> rows = new java.util.TreeMap<>();
        for (JsonElement e : catalog) {
            JsonArray a = e.getAsJsonArray();
            rows.put(a.get(0).getAsString(), new String[] {a.get(1).getAsString(), a.get(2).getAsBoolean() ? "1" : ""});
        }
        for (String k : own.keySet()) rows.putIfAbsent(k, new String[] {"", ""});
        for (String k : all.keySet()) rows.putIfAbsent(k, new String[] {"", ""});
        List<String> l = new ArrayList<>();
        for (Map.Entry<String, String[]> e : rows.entrySet())
            if ((filter == 0 || own.containsKey(e.getKey())) && (e.getKey().contains(q) || e.getValue()[0].toLowerCase(Locale.ROOT).contains(q))) l.add(e.getKey());
        if (q.matches("[\\p{L}0-9._*:-]+") && !rows.containsKey(q) && q.contains(".")) l.add(0, q);
        if (l.isEmpty()) kit.text(filter == 1 ? "Своих прав здесь нет — всё от групп" : "Не нашлось. Впиши право целиком, например edit.copy", x, y + 22, Gui.DIM);
        rows("perms", x, y + 18, w, h - 18, l.size(), 22, (i, ry) -> {
            String k = l.get(i);
            String[] d = rows.getOrDefault(k, new String[] {"нет в списке — можно выдать", ""});
            List<JsonObject> mine = own.getOrDefault(k, List.of());
            JsonArray r = resolve(all, k);
            row(x, ry, w - 5, 21, false);
            boolean yes = r != null && r.get(1).getAsBoolean(), open = !d[1].isEmpty();
            kit.rect(x, ry, 3, 21, r == null ? open ? 0xFF3C7A49 : 0xFF3A4678 : yes ? 0xFF58D86A : 0xFFE05050);
            kit.text(kit.fit(k, (int) w - 190), x + 8, ry + 2, Gui.W);
            kit.text(kit.fit(d[0], (int) w - 190), x + 8, ry + 11, Gui.DIM);
            // откуда сейчас взялось
            String from;
            if (!mine.isEmpty()) {
                JsonObject n = mine.get(0);
                from = "здесь" + (until(n) > 0 ? ", " + left(until(n)) : "") + (str(n, "server").isEmpty() ? "" : ", " + str(n, "server")) + (mine.size() > 1 ? " +" + (mine.size() - 1) : "");
            } else if (r != null) from = r.get(0).getAsString().equals(k) ? "от " + r.get(2).getAsString() : "по " + r.get(0).getAsString();
            else from = open ? "есть у всех" : "нет";
            String ft = kit.fit(from, 84);
            kit.text(ft, x + w - 94 - kit.width(ft), ry + 7, r == null ? Gui.DIM : yes ? GREEN : RED);
            double bx = x + w - 88;
            boolean has = !mine.isEmpty(), on = has && (!mine.get(0).has("v") || mine.get(0).get("v").getAsBoolean());
            small("да", bx, ry + 4, 24, has && on, "Разрешить: " + k, () -> set(who, k, true));
            small("нет", bx + 25, ry + 4, 28, has && !on, "Запретить, даже если группа разрешает: " + k, () -> set(who, k, false));
            small("—", bx + 54, ry + 4, 24, !has, "Убрать отсюда: решат группы", () -> {
                for (JsonObject n : mine) run(who + "permission unset " + k + (str(n, "server").isEmpty() ? "" : " server=" + str(n, "server")));
            });
        });
    }

    private void set(String who, String k, boolean v) {
        run(who + "permission " + (time > 0 ? "settemp " : "set ") + k + " " + v + (time > 0 ? " " + TIME_ARGS[time] : "") + at());
    }

    private void small(String t, double x, double y, double w, boolean on, String hint, Runnable r) throws Exception {
        g.btn(t, x, y, w, 13, on ? Kit.PRIMARY : Kit.NORMAL, r);
        if (g.over(x, y, w, 13)) g.tip = hint;
    }

    /** Как решит сервер: точное право, потом ветка длиннее, потом «*». */
    private static JsonArray resolve(Map<String, JsonArray> all, String k) {
        if (all.containsKey(k)) return all.get(k);
        String p = k;
        for (int i = p.lastIndexOf('.'); i >= 0; i = p.lastIndexOf('.')) {
            p = p.substring(0, i);
            if (all.containsKey(p + ".*")) return all.get(p + ".*");
        }
        return all.get("*");
    }

    // ---------- группы ----------

    private void parents(String who, JsonObject s, JsonObject hd, boolean user, double x, double y, double w, double h) throws Exception {
        terms(x, y, 190);
        double top = y + 18;
        if (user) {
            // лестницы: повысить и понизить
            double bx = x + w;
            for (Map.Entry<String, JsonElement> e : st.getAsJsonObject("tracks").entrySet()) {
                String t = e.getKey();
                double bw = kit.width(t) + 34;
                bx -= bw + 4;
                if (bx < x + 182) break;
                kit.text(t, bx + 16, y + 3, Gui.SOFT);
                small("−", bx, y, 14, false, "Понизить по лестнице " + t, () -> run(who + "demote " + t));
                small("+", bx + bw - 16, y, 14, false, "Повысить по лестнице " + t, () -> run(who + "promote " + t));
            }
        }
        List<String> has = new ArrayList<>();
        for (JsonElement e : arr(s, "groups")) has.add(e.getAsString());
        Map<String, List<JsonObject>> own = new HashMap<>();
        for (JsonElement e : arr(hd, "parents")) own.computeIfAbsent(str(e.getAsJsonObject(), "k"), k -> new ArrayList<>()).add(e.getAsJsonObject());
        List<String> l = byWeight();
        l.remove(user ? "default" : picked[0]);
        rows("parents", x, top, w, h - 18, l.size(), 20, (i, ry) -> {
            String id = l.get(i);
            JsonObject q = groups().getAsJsonObject(id);
            List<JsonObject> mine = own.getOrDefault(id, List.of());
            boolean on = !mine.isEmpty();
            row(x, ry, w - 5, 19, on);
            kit.text(kit.fit(paint(meta(q, "color")) + str(q, "title") + " §8" + id, (int) w - 190), x + 8, ry + 5, Gui.W);
            String t = "";
            if (on) {
                JsonObject n = mine.get(0);
                t = (until(n) > 0 ? "ещё " + left(until(n)) : "навсегда") + (str(n, "server").isEmpty() ? "" : ", " + str(n, "server"));
            } else if (has.contains(id)) t = "через другую группу";
            kit.text(t, x + w - 78 - kit.width(t), ry + 5, on ? Gui.W : Gui.DIM);
            if (on && time == 0) small("Убрать", x + w - 72, ry + 3, 62, false, "Забрать группу " + id, () -> {
                for (JsonObject n : mine) run(who + "parent remove " + id + (str(n, "server").isEmpty() ? "" : " server=" + str(n, "server")));
            });
            else small(on ? "Продлить" : "Выдать", x + w - 72, ry + 3, 62, false, (user ? "Дать группу " : "Получать всё от группы ") + id + " " + TIME_NAMES[time], () ->
                run(who + "parent " + (time > 0 ? "addtemp " + id + " " + TIME_ARGS[time] : "add " + id) + at()));
        });
    }

    private void members(JsonObject s, String id, double x, double y, double w, double h) throws Exception {
        JsonArray m = arr(s, "members");
        if (id.equals("default")) {
            kit.text("Эта группа — у всех игроков: права, которые есть по умолчанию", x, y + 3, Gui.SOFT);
            return;
        }
        String n = search.getOrDefault("give", "");
        g.field("?give", n, "Ник", x, y, 110, 16, v -> search.put("give", v));
        btn("Выдать группу", x + 112, y, 90, !n.isEmpty(), "Дать группу " + id + " " + TIME_NAMES[time], () -> {
            if (n.isEmpty()) {
                say("Впиши ник", true);
                return;
            }
            run("user " + n + " parent " + (time > 0 ? "addtemp " + id + " " + TIME_ARGS[time] : "add " + id) + at());
            search.remove("give");
        });
        terms(x + w - 180, y, 180);
        if (m.size() == 0) kit.text("Пока никого", x, y + 24, Gui.DIM);
        rows("members", x, y + 18, w, h - 18, m.size(), 18, (i, ry) -> {
            JsonArray u = m.get(i).getAsJsonArray();
            String nick = u.get(0).getAsString();
            long end = u.get(1).getAsLong();
            row(x, ry, w - 5, 17, false);
            kit.text(nick, x + 8, ry + 5, Gui.W);
            kit.text(end > 0 ? "ещё " + left(end) : "навсегда", x + 130, ry + 5, Gui.DIM);
            small("Открыть", x + w - 134, ry + 2, 60, false, "Показать игрока", () -> {
                page = 1;
                tab = 0;
                select(1, nick);
            });
            small("Убрать", x + w - 72, ry + 2, 62, false, "Забрать группу у " + nick, () -> run("user " + nick + " parent remove " + id));
        });
    }

    /** Итог у игрока: все права, откуда каждое, и действия с ним. */
    private void result(String who, JsonObject s, String id, double x, double y, double w, double h) throws Exception {
        String title = str(s.getAsJsonObject("h"), "title");
        boolean op = false;
        for (JsonElement e : arr(st, "ops")) op |= e.getAsString().equalsIgnoreCase(id);
        boolean now = op;
        if (root()) {
            if (op) danger("op" + id, "Снять оператора", x, y, 106, () -> op(title, false));
            else danger("op" + id, "Сделать оператором", x, y, 120, () -> op(title, true));
            if (g.over(x, y, 120, 14)) g.tip = "Оператору можно всё, группы ему не указ. Действует на этом режиме";
        }
        String to = search.getOrDefault("clone", "");
        g.field("?clone", to, "Ник", x + 126, y, 84, 16, v -> search.put("clone", v));
        btn("Скопировать на него", x + 212, y, 116, !to.isEmpty(), "Другой игрок получит те же группы, права и вид", () -> {
            if (to.isEmpty()) say("Впиши ник, кому скопировать", true);
            else run(who + "clone " + to);
            search.remove("clone");
        });
        danger("clear" + id, "Сбросить всё", x + w - 84, y, 84, () -> run(who + "clear"));
        StringBuilder b = new StringBuilder();
        for (JsonElement e : arr(s, "groups")) b.append(b.length() > 0 ? " → " : "").append(e.getAsString());
        kit.text(kit.fit((now ? "§eОператор — можно всё. §r" : "") + "Группы по старшинству: " + b, (int) w), x, y + 20, Gui.SOFT);
        JsonArray p = arr(s, "perms");
        rows("result", x, y + 32, w, h - 32, p.size(), 13, (i, ry) -> {
            JsonArray a = p.get(i).getAsJsonArray();
            boolean v = a.get(1).getAsBoolean();
            kit.text((v ? "да   " : "нет  ") + a.get(0).getAsString(), x + 4, ry + 2, v ? GREEN : RED);
            String f = a.get(2).getAsString();
            kit.text(f.isEmpty() ? "своё" : "от " + f, x + w / 2, ry + 2, Gui.DIM);
        });
    }

    private void op(String nick, boolean on) {
        JsonObject o = new JsonObject();
        o.addProperty("op", "op");
        o.addProperty("nick", nick);
        o.addProperty("on", on);
        send(o);
        // список операторов ядро меняет чуть позже ответа
        select(1, nick);
    }

    // ---------- лестницы ----------

    private void tracks(double x, double y, double w, double h) throws Exception {
        kit.box(x, y, 158, h, 0.95);
        kit.box(x + 161, y, w - 161, h, 0.95);
        JsonObject all = st.getAsJsonObject("tracks");
        List<String> ids = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : all.entrySet()) ids.add(e.getKey());
        if (picked[2].isEmpty() && !ids.isEmpty()) picked[2] = ids.get(0);
        rows("tracks", x + 5, y + 5, 148, h - 27, ids.size(), 19, (i, ry) -> {
            String id = ids.get(i);
            row(x + 5, ry, 143, 18, id.equals(picked[2]));
            kit.text(id, x + 10, ry + 5, Gui.W);
            String n = String.valueOf(all.getAsJsonArray(id).size());
            kit.text(n, x + 142 - kit.width(n), ry + 5, Gui.DIM);
            g.area(x + 5, ry, 143, 18).press = () -> picked[2] = id;
        });
        String name = search.getOrDefault("newtrack", "");
        g.field("?newtrack", name, "id лестницы", x + 5, y + h - 19, 96, 24, v -> search.put("newtrack", v.toLowerCase(Locale.ROOT)));
        btn("Создать", x + 103, y + h - 19, 50, !name.isEmpty(), "Лестница — порядок групп, по которому повышают", () -> {
            if (name.isEmpty()) say("Впиши id лестницы латиницей", true);
            else run("createtrack " + name);
            search.remove("newtrack");
        });
        double ix = x + 170, iw = w - 178;
        if (picked[2].isEmpty() || !all.has(picked[2])) {
            kit.text("Лестниц нет — создай слева", ix, y + 12, Gui.SOFT);
            return;
        }
        String id = picked[2];
        JsonArray steps = all.getAsJsonArray(id);
        kit.text("Лестница " + id, ix, y + 10, Gui.GOLD);
        kit.text("Повышают снизу вверх: /lp user <ник> promote " + id, ix, y + 22, Gui.DIM);
        danger("track" + id, "Удалить", ix + iw - 64, y + 6, 64, () -> run("deletetrack " + id));
        double half = iw / 2 - 4;
        List<String> in = new ArrayList<>();
        for (JsonElement e : steps) in.add(e.getAsString());
        kit.text("Ступени", ix, y + 38, Gui.SOFT);
        rows("steps", ix, y + 50, half, h - 56, in.size(), 20, (i, ry) -> {
            int at = in.size() - 1 - i; // верхняя ступень — сверху
            String gr = in.get(at);
            row(ix, ry, half - 5, 19, false);
            kit.text((at + 1) + ".", ix + 6, ry + 5, Gui.DIM);
            kit.text(kit.fit(name(gr), (int) half - 86), ix + 22, ry + 5, Gui.W);
            small("▲", ix + half - 60, ry + 3, 16, false, "Выше", () -> run("track " + id + " insert " + gr + " " + Math.min(in.size(), at + 2)));
            small("▼", ix + half - 43, ry + 3, 16, false, "Ниже", () -> run("track " + id + " insert " + gr + " " + Math.max(1, at)));
            small("×", ix + half - 26, ry + 3, 16, false, "Убрать с лестницы", () -> run("track " + id + " remove " + gr));
        });
        List<String> out = byWeight();
        out.removeAll(in);
        out.remove("default");
        double rx = ix + half + 8;
        kit.text("Добавить", rx, y + 38, Gui.SOFT);
        rows("addstep", rx, y + 50, half, h - 56, out.size(), 20, (i, ry) -> {
            String gr = out.get(i);
            row(rx, ry, half - 5, 19, false);
            kit.text(kit.fit(name(gr), (int) half - 40), rx + 6, ry + 5, Gui.W);
            small("+", rx + half - 26, ry + 3, 16, false, "На верхнюю ступень", () -> run("track " + id + " append " + gr));
        });
    }

    private String name(String gr) {
        JsonObject q = groups().has(gr) ? groups().getAsJsonObject(gr) : new JsonObject();
        return paint(meta(q, "color")) + str(q, "title") + " §8" + gr;
    }

    // ---------- чат ----------

    private void chat(double x, double y, double w, double h) throws Exception {
        kit.box(x, y, w, h, 0.95);
        JsonObject s = st.getAsJsonObject("settings");
        double ix = x + 10, iw = w - 20, ry = y + 10;
        String[] k = {"chat", "tab", "join", "quit"}, n = {"Строка чата", "Список игроков (Tab)", "Когда зашёл", "Когда вышел"};
        String[] hint = {"", "", "пусто — «Ник зашёл на сервер», «-» — молча", "пусто — «Ник вышел», «-» — молча"};
        for (int i = 0; i < 4; i++) {
            String key = k[i], v = str(s, key);
            kit.text(n[i], ix, ry, Gui.GOLD);
            field("set" + key, v, hint[i], ix, ry + 11, iw - 60, 160, t -> run("settings " + key + " " + (t.isEmpty() ? "default" : "\"" + t + "\"")));
            btn("Обычно", ix + iw - 56, ry + 11, 56, false, "Вернуть, как было сначала", () -> run("settings " + key + " default"));
            String p = v.isEmpty() ? "" : v.equals("-") ? "§8(молча)" : paint(v).replace("{prefix}", "§c[Админ] ").replace("{suffix}", "").replace("{name}", "§cНик§r").replace("{player}", "Ник").replace("{group}", "Админ").replace("{msg}", "Всем привет!");
            kit.text(kit.fit(p, (int) iw), ix + 4, ry + 28, Gui.W);
            ry += 44;
        }
        for (String t : new String[] {"{prefix} и {suffix} — приставка и окончание роли, {name} — ник её цветом, {player} — просто ник,", "{group} — название главной группы, {msg} — сообщение. Цвета: &a, &l, &#RRGGBB"}) {
            kit.text(kit.fit(t, (int) iw), ix, ry, Gui.DIM);
            ry += 11;
        }
    }

    // ---------- журнал ----------

    private void journal(double x, double y, double w, double h) throws Exception {
        kit.box(x, y, w, h, 0.95);
        if (log.size() == 0) kit.text("Правок ещё не было", x + 10, y + 10, Gui.DIM);
        rows("log", x + 6, y + 6, w - 12, h - 12, log.size(), 13, (i, ry) -> {
            JsonObject l = log.get(i).getAsJsonObject();
            long ago = Math.max(0, logNow - l.get("t").getAsLong());
            kit.text(ago < 60 ? "только что" : ago < 3600 ? ago / 60 + " мин" : ago < 86400 ? ago / 3600 + " ч" : ago / 86400 + " д", x + 10, ry + 2, Gui.DIM);
            kit.text(kit.fit(str(l, "by"), 96), x + 76, ry + 2, Gui.GOLD);
            kit.text(kit.fit(str(l, "what").replace("§", ""), (int) w - 194), x + 178, ry + 2, Gui.W);
        });
    }

    // ---------- мышь и клавиши ----------

    @Override
    public void click(int px, int py, int btn) {
        g.mx = px / (double) g.sc;
        g.my = py / (double) g.sc;
        if (btn != 0) return;
        if (!g.press(false) && !g.focus.isEmpty()) g.blur();
    }

    @Override
    public void drag(int px, int py) {
        if (g.drag != null) g.drag.to(px / (double) g.sc, py / (double) g.sc);
    }

    @Override
    public void release(int px, int py) {
        g.drag = null;
    }

    @Override
    public void wheel(int px, int py, int d) {
        g.mx = px / (double) g.sc;
        g.my = py / (double) g.sc;
        g.roll(d > 0 ? 1 : -1);
    }

    @Override
    public void key(char c, int code) {
        if (code == 1 && !g.focus.isEmpty()) { // Esc в поле — не сохранять набранное
            draftKey = null;
            g.blur();
        } else if (!g.key(c, code) && code == 1) kit.close(this);
    }

    @Override
    public void close() {
        commit();
        g.blur();
        send("close");
    }

    @Override
    public String id() {
        return "roles";
    }

    // ---------- обновление модуля с открытым меню ----------

    String save() {
        commit();
        JsonObject o = new JsonObject();
        o.addProperty("page", page);
        o.addProperty("tab", tab);
        for (int i = 0; i < 3; i++) o.addProperty("p" + i, picked[i]);
        return o.toString();
    }

    void restore(String s) {
        JsonObject o = com.google.gson.JsonParser.parseString(s).getAsJsonObject();
        page = o.get("page").getAsInt();
        tab = o.get("tab").getAsInt();
        for (int i = 0; i < 3; i++) picked[i] = o.get("p" + i).getAsString();
        if (page < 2 && !picked[page].isEmpty()) select(page, picked[page]);
        if (page == 4) send("log");
    }
}
