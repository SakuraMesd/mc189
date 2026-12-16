package ink.hoka.regions;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import mc189.loader.Kit;
import mc189.loader.Window;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Окно регионов. Слева — список и создание, справа — выбранный: флаги, люди, границы. Каждая кнопка — команда /rg: проверки на сервере одни
 * и те же, что в чате; ответ приходит новым состоянием.
 */
final class Menu implements Window {
    private static final String GLOBAL = "__global__";
    private static final int GREEN = 0x7BE08A, RED = 0xFF8A8A;
    private static final String[] TABS = {"Флаги", "Люди", "Границы и прочее"};
    private static final String[] GROUPS = {"all", "members", "nonmembers", "owners", "nonowners"}, GROUP_NAMES = {"все", "свои", "чужие", "владельцы", "не владельцы"};

    private final Kit kit;
    private final Gui g;
    private final Borders borders;
    private double uw = 640, uh = 360;

    private JsonObject st;
    private JsonArray flags = new JsonArray(), presets = new JsonArray(), roles = new JsonArray();
    private final List<String> cats = new ArrayList<>();
    private String picked = "", cat = "";
    private int tab;
    private boolean settings;
    /** откуда брать границы нового региона: выделение, вокруг меня, точки */
    private String from = "sel";
    private boolean full;
    private String radius = "10";
    private final Map<String, Double> scroll = new HashMap<>();
    private final Map<String, String> search = new HashMap<>();
    private String note = "";
    private boolean noteBad;
    private long noteAt, sureAt;
    private String sure = "";

    /** Поле, которое правят: отправляется, когда из него вышли или нажали Enter. */
    private String draftKey, draft, draftWas;
    private Consumer<String> draftSend;

    Menu(Kit k, Borders b) {
        kit = k;
        g = new Gui(k);
        borders = b;
    }

    // ---------- связь ----------

    private void send(JsonObject o) {
        kit.send(Regions.CH, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    void send(String op) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        send(o);
    }

    /** Выполнить команду /rg; then — какой регион показать после. */
    private void run(String cmd, String then) {
        JsonObject o = new JsonObject();
        o.addProperty("op", "do");
        o.addProperty("cmd", cmd);
        if (then != null) {
            picked = then.toLowerCase(Locale.ROOT);
            o.addProperty("id", then);
        }
        send(o);
    }

    private void run(String cmd) {
        run(cmd, null);
    }

    private void select(String id) {
        commit();
        picked = id;
        settings = false;
        JsonObject o = new JsonObject();
        o.addProperty("op", "sel");
        o.addProperty("id", id);
        send(o);
    }

    void got(String op, JsonObject o) {
        switch (op) {
            case "open", "state" -> {
                st = o;
                JsonObject s = sent();
                if ((op.equals("open") || picked.isEmpty()) && s != null) picked = str(s, "id");
                if (picked.isEmpty() && s == null && list().size() > 0) select(str(list().get(0).getAsJsonObject(), "id"));
                borders.picked = picked;
            }
            case "defs" -> {
                flags = o.getAsJsonArray("flags");
                presets = o.getAsJsonArray("presets");
                roles = o.getAsJsonArray("groups");
                cats.clear();
                for (JsonElement e : flags) if (!cats.contains(str(e.getAsJsonObject(), "c"))) cats.add(str(e.getAsJsonObject(), "c"));
                if (!cats.contains(cat)) cat = cats.get(0);
            }
            case "here" -> {
                if (st != null) st.add("here", o.get("here"));
            }
            case "msg" -> {
                boolean ok = o.get("ok").getAsBoolean();
                if (!ok && sent() != null) picked = str(sent(), "id"); // не создался или не переименовался — остаёмся где были
                say(o.get("msg").getAsString(), !ok);
            }
            default -> { }
        }
    }

    private JsonArray list() {
        return arr(st, "list");
    }

    /** Подробности выбранного; null — не выбран или ещё не пришли. */
    private JsonObject sel() {
        JsonObject s = sent();
        return s != null && str(s, "id").equals(picked) ? s : null; // ответ о другом регионе — править его под именем этого нельзя
    }

    private JsonObject sent() {
        return st != null && st.has("sel") && st.get("sel").isJsonObject() ? st.getAsJsonObject("sel") : null;
    }

    private boolean me(String k) {
        return st.getAsJsonObject("me").get(k).getAsBoolean();
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    private static JsonArray arr(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
    }

    private String title(String id) {
        for (JsonElement e : list()) if (str(e.getAsJsonObject(), "id").equals(id)) return str(e.getAsJsonObject(), "t");
        return id;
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
        // новое значение ещё едет с сервера — показывать набранное, а не мигать старым
        g.field(key, v, hint, x, y, w, max, t -> {
            if (!key.equals(draftKey)) {
                commit();
                draftKey = key;
                draftWas = v;
                draftSend = send;
            }
            draft = t;
        });
        if (f && g.over(x, y, w, 14)) g.tip = "Enter — сохранить, Esc — оставить как было, пусто — убрать";
    }

    private void commit() {
        String k = draftKey, v = draft, was = draftWas;
        Consumer<String> s = draftSend;
        draftKey = null;
        draft = null;
        if (k != null && v != null && !v.equals(was)) s.accept(v);
    }

    private String query(String key, String hint, double x, double y, double w, int max) throws Exception {
        String v = search.getOrDefault(key, "");
        g.field("?" + key, v, hint, x, y, w, max, t -> {
            search.put(key, t);
            scroll.put(key, 0.0);
        });
        return v.trim();
    }

    private interface Row {
        void draw(int i, double y) throws Exception;
    }

    /** Прокручиваемый список одинаковых строк. */
    private void rows(String key, double x, double y, double w, double h, int n, double rh, Row r) throws Exception {
        double max = Math.max(0, n * rh - h), at = Math.max(0, Math.min(max, scroll.getOrDefault(key, 0.0)));
        scroll.put(key, at);
        g.area(x, y, w, h).wheel = d -> scroll.put(key, Math.max(0, Math.min(max, scroll.getOrDefault(key, 0.0) - d * rh * 2)));
        g.clip(x, y, w, h);
        for (int i = (int) (at / rh); i < n && i * rh - at < h; i++) r.draw(i, y + i * rh - at);
        g.noClip();
        g.bar(x + w - 3, y, h, at, max);
    }

    private void row(double x, double y, double w, double h, boolean on) {
        kit.rect(x, y, w, h, on ? 0xFF050A24 : g.over(x, y, w, h) ? 0xFF223372 : 0xFF101A45);
        if (on) {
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
            left(3, y, 168, h);
            kit.box(174, y, uw - 177, h, 0.95);
            if (settings) options(180, y + 6, uw - 189, h - 12);
            else main(180, y + 6, uw - 189, h - 12);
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
        btn("Топорик", x, 5, 56, false, "Выделить место: ЛКМ по блоку — первый угол, ПКМ — второй. Меню закроется", () -> {
            run("wand");
            kit.close(this);
        });
        x += 60;
        btn("+ точка", x, 5, 52, false, "Угол многоугольника там, где стоишь: обойди место и отметь углы. Отмечено: " + st.getAsJsonObject("pick").get("points").getAsInt(), () -> run("point"));
        x += 60;
        g.toggle("Границы в мире", x, 6, 104, me("show"), () -> run("show"));
        if (g.over(x, 5, 104, 14)) g.tip = "Показывать стены регионов: зелёные — твои, оранжевые — чужие, голубой — выбранный";
        x += 112;
        if (me("bypass")) {
            g.toggle("Обход защиты", x, 6, 98, !me("strict"), () -> run(me("strict") ? "bypass on" : "bypass off"));
            if (g.over(x, 5, 98, 14)) g.tip = "Включён — запреты регионов на тебя не действуют. Выключи, чтобы проверить их на себе";
            x += 106;
        }
        if (me("admin")) btn("Настройки", uw - 88, 5, 62, settings, "Свои регионы игроков, флаги владельцев, ответ на запрет", () -> {
            commit();
            settings = !settings;
        });
        g.btn("×", uw - 21, 4, 16, 16, Kit.NORMAL, () -> kit.close(this));
    }

    private void hint() throws Exception {
        String t = g.tip;
        int c = Gui.SOFT;
        if (t.isEmpty() && System.currentTimeMillis() - noteAt < 6000) {
            t = note;
            c = noteBad ? RED : GREEN;
        } else if (t.isEmpty() && st.has("broken") && !st.get("broken").isJsonNull()) {
            t = "Файл регионов испорчен — правки не сохранятся. Исправь его и набери /rg reload";
            c = RED;
        }
        if (t.isEmpty()) return;
        kit.text(kit.fit(t, (int) uw - 12), 7, uh - 12, c);
    }

    // ---------- слева ----------

    private void left(double x, double y, double w, double h) throws Exception {
        kit.box(x, y, w, h, 0.95);
        double ix = x + 5, iw = w - 10, make = me("admin") || me("claim") ? 66 : 0;
        String q = query("list", "Поиск", ix, y + 5, iw, 32).toLowerCase(Locale.ROOT);
        Set<String> here = new LinkedHashSet<>();
        for (JsonElement e : arr(st, "here")) here.add(e.getAsString());
        // дети — под родителями, со сдвигом
        List<JsonObject> v = new ArrayList<>();
        List<Integer> deep = new ArrayList<>();
        tree(q.isEmpty() ? "" : null, 0, v, deep, q);
        double lh = h - 27 - make;
        rows("list", ix, y + 23, iw, lh, v.size(), 19, (i, ry) -> {
            JsonObject r = v.get(i);
            String id = str(r, "id");
            boolean glob = id.equals(GLOBAL);
            row(ix, ry, iw - 5, 18, id.equals(picked) && !settings);
            double in = 5 + deep.get(i) * 8;
            if (here.contains(id)) kit.rect(ix + in, ry + 7, 4, 4, 0xFF7BE08A);
            kit.text(kit.fit(str(r, "t"), (int) (iw - in - 40)), ix + in + 7, ry + 5, glob ? Gui.GOLD : Gui.W);
            String p = glob ? "" : r.get("p").getAsString();
            kit.text(p, ix + iw - 10 - kit.width(p), ry + 5, Gui.DIM);
            g.area(ix, ry, iw - 5, 18).press = () -> select(id);
            if (g.over(ix, ry, iw - 5, 18)) g.tip = glob ? "Правила там, где нет других регионов" : str(r, "t") + (here.contains(id) ? " — ты здесь." : ".") + " Приоритет " + p + ", флагов " + r.get("f").getAsInt() + (str(r, "o").isEmpty() ? "" : ". Владельцы: " + str(r, "o"));
        });
        if (v.isEmpty()) kit.text(list().size() == 0 ? "Регионов ещё нет" : "Не нашлось", ix + 4, y + 28, Gui.DIM);
        if (make > 0) create(ix, y + h - make + 2, iw);
    }

    private void tree(String parent, int d, List<JsonObject> v, List<Integer> deep, String q) {
        Set<String> ids = new LinkedHashSet<>();
        for (JsonElement e : list()) ids.add(str(e.getAsJsonObject(), "id"));
        for (JsonElement e : list()) {
            JsonObject r = e.getAsJsonObject();
            String up = ids.contains(str(r, "up")) ? str(r, "up") : "";
            if (parent == null ? !str(r, "id").contains(q) : !up.equals(parent)) continue;
            v.add(r);
            deep.add(d);
            if (parent != null && d < 8) tree(str(r, "id"), d + 1, v, deep, q);
        }
        if (d > 0 || !me("admin") || ids.contains(GLOBAL) || parent == null) return;
        JsonObject all = new JsonObject(); // общий регион появится с первым флагом
        all.addProperty("id", GLOBAL);
        all.addProperty("t", "Весь мир");
        all.addProperty("p", 0);
        all.addProperty("f", 0);
        v.add(0, all);
        deep.add(0, 0);
    }

    private String shape() {
        return (from.equals("r") ? " -r " + (radius.isEmpty() ? "10" : radius) : from.equals("poly") ? " --poly" : "") + (full ? " -v" : "");
    }

    private void shapes(double x, double y, double w) throws Exception {
        g.choice("", x, y, w, from, new String[] {"sel", "r", "poly"}, new String[] {"выделение", "вокруг", "точки"}, v -> from = v);
        if (g.over(x, y, w, 13)) g.tip = "Откуда взять границы: выделено топориком, вокруг тебя на столько блоков, по отмеченным точкам";
        g.toggle("во всю высоту", x, y + 16, from.equals("r") ? w - 40 : w, full, () -> full = !full);
        if (from.equals("r")) g.field("radius", radius, "10", x + w - 36, y + 15, 36, 4, v -> radius = v.replaceAll("\\D", ""));
    }

    private void create(double x, double y, double w) throws Exception {
        kit.rect(x, y, w, 1, 0xFF2A3D86);
        shapes(x, y + 4, w);
        String name = query("new", "имя нового региона", x, y + 35, w, 32);
        boolean adm = me("admin");
        btn(adm ? "Создать" : "Занять место", x, y + 51, w, !name.isEmpty(), adm ? "Новый регион" : "Твой регион во всю высоту: до " + st.getAsJsonObject("me").get("area").getAsLong() + " блоков по земле, у тебя " + st.getAsJsonObject("me").get("have").getAsInt() + " из " + st.getAsJsonObject("me").get("max").getAsInt(), () -> {
            if (name.isEmpty()) {
                say("Сначала впиши имя", true);
                return;
            }
            search.put("new", "");
            run((adm ? "define " : "claim ") + name + shape(), name);
        });
    }

    // ---------- справа ----------

    private void main(double x, double y, double w, double h) throws Exception {
        JsonObject s = sel();
        boolean glob = picked.equals(GLOBAL);
        if (s == null && !glob) {
            kit.text(list().size() == 0 ? "Выдели место топориком, впиши имя слева и нажми «Создать»" : "Выбери регион слева", x + 4, y + 6, Gui.DIM);
            return;
        }
        boolean own = s == null ? me("admin") : s.get("own").getAsBoolean();
        kit.text(kit.fit(glob ? "Весь мир" : title(picked), 150), x + 2, y + 3, Gui.GOLD);
        double tx = x + 158;
        for (int i = 0; i < (glob ? 1 : TABS.length); i++) {
            int k = i;
            double bw = kit.width(TABS[i]) + 14;
            btn(TABS[i], tx, y - 1, bw, tab == i || glob, "", () -> {
                commit();
                tab = k;
            });
            tx += bw + 2;
        }
        switch (glob ? 0 : tab) {
            case 0 -> flags(x, y + 18, w, h - 18, s, own);
            case 1 -> people(x, y + 18, w, h - 18, s, own);
            default -> edges(x, y + 18, w, h - 18, s, own);
        }
    }

    /** Может ли этот игрок менять флаг. */
    private boolean can(boolean own, String k) {
        if (me("admin")) return true;
        if (!own) return false;
        for (JsonElement e : arr(st.getAsJsonObject("set"), "owner_flags")) if (e.getAsString().equals(k)) return true;
        return false;
    }

    private void flags(double x, double y, double w, double h, JsonObject s, boolean own) throws Exception {
        String q = query("flag", "Найти флаг", x, y, 96, 24).toLowerCase(Locale.ROOT);
        double cx = x, cy = y + 18, cw = 96;
        JsonObject mine = s == null ? new JsonObject() : s.getAsJsonObject("r").getAsJsonObject("flags"), eff = s == null ? new JsonObject() : s.getAsJsonObject("eff");
        for (String c : cats) {
            int n = 0;
            for (JsonElement e : flags) if (str(e.getAsJsonObject(), "c").equals(c) && mine.has(str(e.getAsJsonObject(), "k"))) n++;
            btn(c + (n > 0 ? " §a" + n : ""), cx, cy, cw, c.equals(cat) && q.isEmpty(), n > 0 ? "Поставлено флагов: " + n : "", () -> {
                commit();
                cat = c;
                search.put("flag", "");
                scroll.put("flags", 0.0);
            });
            cy += 16;
        }
        List<JsonObject> v = new ArrayList<>();
        for (JsonElement e : flags) {
            JsonObject f = e.getAsJsonObject();
            boolean fit = q.isEmpty() ? str(f, "c").equals(cat) : str(f, "k").contains(q) || str(f, "n").toLowerCase(Locale.ROOT).contains(q) || str(f, "d").toLowerCase(Locale.ROOT).contains(q);
            if (fit && (me("admin") || can(own, str(f, "k")) || eff.has(str(f, "k")))) v.add(f);
        }
        boolean later = q.isEmpty() && cat.equals("Ждут механики");
        double lx = x + 102, lw = w - 102, ly = y;
        if (later) {
            kit.text(kit.fit("Этого на сервере пока нет (мобы, огонь, рост…). Флаг сохранится и заработает с механикой", (int) lw), lx, ly + 2, Gui.GOLD);
            ly += 14;
        }
        if (v.isEmpty()) kit.text("Не нашлось", lx + 4, ly + 4, Gui.DIM);
        rows("flags", lx, ly, lw, h - (ly - y), v.size(), 18, (i, ry) -> flag(v.get(i), lx, ry, lw - 5, mine, eff, own));
    }

    private void flag(JsonObject f, double x, double y, double w, JsonObject mine, JsonObject eff, boolean own) throws Exception {
        String k = str(f, "k"), type = str(f, "t");
        boolean set = mine.has(k), may = can(own, k);
        JsonObject q = set ? mine.getAsJsonObject(k) : null;
        kit.rect(x, y, w, 17, set ? 0xFF14245E : g.over(x, y, w, 17) ? 0xFF16225A : 0xFF0D163C);
        if (g.over(x, y, w, 17)) g.tip = k + (str(f, "d").isEmpty() ? "" : " — " + str(f, "d"));
        double right = x + w - 2, gw = 62;
        // имени — всё, что не занято значением
        double vw = type.equals("state") ? 110 : type.equals("num") ? 60 : type.equals("loc") ? 138 : type.equals("choice") ? 190 : Math.max(130, w - 250);
        double vx = right - gw - 4 - vw;
        kit.text(kit.fit(str(f, "n"), (int) (vx - x - 8)), x + 5, y + 5, set ? Gui.W : Gui.SOFT);
        // от родителя
        String now = "";
        if (!set && eff.has(k)) {
            JsonArray a = eff.getAsJsonArray(k);
            now = "от «" + title(a.get(1).getAsString()) + "»: " + show(a.get(0));
            if (g.over(x, y, w, 17)) g.tip = now + ". " + g.tip;
        }
        if (!may) {
            String t = set ? show(q.get("v")) : now;
            kit.text(kit.fit(t, (int) (vw + gw)), vx, y + 5, Gui.SOFT);
            return;
        }
        String cmd = "flag " + picked + " " + k + " ", v = set ? text(q.get("v")) : "";
        switch (type) {
            case "state" -> {
                String[] keys = {"", "allow", "deny"}, names = {"—", "да", "нет"};
                String inherited = !set && eff.has(k) ? eff.getAsJsonArray(k).get(0).getAsBoolean() ? "allow" : "deny" : "";
                for (int i = 0; i < 3; i++) {
                    String key = keys[i];
                    double bw = i == 0 ? 22 : 43, bx = vx + (i == 0 ? 0 : 23 + (i - 1) * 44);
                    boolean on = key.equals(v);
                    g.btn((!on && !key.isEmpty() && key.equals(inherited) ? "(" + names[i] + ")" : names[i]), bx, y + 1, bw, 15, on ? i == 2 ? Kit.DANGER : i == 1 ? Kit.PRIMARY : Kit.NORMAL : Kit.NORMAL, () -> {
                        if (!key.equals(v)) run(cmd + key, picked);
                    });
                    if (on) kit.rect(bx + 2, y + 14, bw - 4, 1, 0xFF2EE6FF);
                    if (g.over(bx, y + 1, bw, 15)) g.tip = (i == 0 ? "не задано" + (now.isEmpty() ? "" : " (" + now + ")") : i == 1 ? "разрешить" : "запретить") + " · " + g.tip;
                }
            }
            case "choice" -> {
                JsonArray o = f.getAsJsonArray("o");
                List<String> keys = new ArrayList<>(), names = new ArrayList<>();
                keys.add("");
                names.add("—");
                for (JsonElement e : o) {
                    keys.add(e.getAsString());
                    names.add(word(e.getAsString()));
                }
                g.choice("", vx, y + 2, vw, v, keys.toArray(new String[0]), names.toArray(new String[0]), t -> {
                    if (!t.equals(v)) run(cmd + t, picked);
                });
            }
            case "loc" -> {
                kit.text(kit.fit(set ? v : "не задано", 78), vx, y + 5, set ? Gui.W : Gui.DIM);
                btn("здесь", vx + 80, y + 1, 40, false, "Точка — где ты стоишь и куда смотришь", () -> run(cmd + "here", picked));
                if (set) btn("×", vx + 122, y + 1, 14, false, "Убрать", () -> run(cmd, picked));
            }
            default -> field("f:" + picked + ":" + k, v, now.isEmpty() ? type.equals("num") ? "число" : str(f, "d") : now, vx, y + 1, vw, 200, t -> run(cmd + t.trim(), picked));
        }
        // на кого действует
        if (!set) return;
        String grp = str(q, "g").isEmpty() ? str(f, "g") : str(q, "g");
        int at = 0;
        for (int i = 0; i < GROUPS.length; i++) if (GROUPS[i].equals(grp)) at = i;
        int next = (at + 1) % GROUPS.length;
        btn(GROUP_NAMES[at], right - gw, y + 1, gw, false, "На кого действует: " + GROUP_NAMES[at] + ". Нажми — «" + GROUP_NAMES[next] + "»", () -> run(cmd + "-g " + GROUPS[next], picked));
    }

    private static String word(String s) {
        return switch (s) {
            case "survival" -> "выж.";
            case "creative" -> "творч.";
            case "adventure" -> "прикл.";
            case "spectator" -> "набл.";
            case "clear" -> "ясно";
            case "rain" -> "дождь";
            default -> s;
        };
    }

    /** Значение так, как его пишут в поле. */
    private static String text(JsonElement v) {
        if (v.isJsonArray()) {
            StringBuilder b = new StringBuilder();
            JsonArray a = v.getAsJsonArray();
            boolean loc = a.size() == 5 && a.get(0).getAsJsonPrimitive().isNumber();
            for (int i = loc ? 1 : 0; i < (loc ? 4 : a.size()); i++) b.append(b.length() == 0 ? "" : loc ? " " : ", ").append(loc ? num(Math.floor(a.get(i).getAsDouble())) : a.get(i).getAsString());
            return b.toString();
        }
        if (v.getAsJsonPrimitive().isBoolean()) return v.getAsBoolean() ? "allow" : "deny";
        return v.getAsJsonPrimitive().isNumber() ? num(v.getAsDouble()) : v.getAsString();
    }

    private static String show(JsonElement v) {
        return v.isJsonPrimitive() && v.getAsJsonPrimitive().isBoolean() ? v.getAsBoolean() ? "да" : "нет" : text(v);
    }

    private static String num(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    // ---------- люди ----------

    private void people(double x, double y, double w, double h, JsonObject s, boolean own) throws Exception {
        double cw = w / 2 - 4;
        side("owner", "Владельцы", "строят и правят регион сами", x, y, cw, h, s.getAsJsonObject("r"), own);
        side("member", "Жители", "строят, открывают двери и сундуки", x + cw + 8, y, cw, h, s.getAsJsonObject("r"), own);
    }

    private void side(String kind, String name, String about, double x, double y, double w, double h, JsonObject r, boolean own) throws Exception {
        kit.text(name, x + 2, y + 2, Gui.GOLD);
        kit.text(kit.fit("— " + about, (int) w - 70), x + 8 + kit.width(name), y + 2, Gui.DIM);
        List<String> v = new ArrayList<>();
        JsonObject p = r.has(kind + "s") ? r.getAsJsonObject(kind + "s") : new JsonObject();
        for (JsonElement e : arr(p, "groups")) v.add("g:" + e.getAsString());
        for (JsonElement e : arr(p, "players")) v.add(e.getAsString());
        double lh = own ? h / 2 - 20 : h - 14;
        rows(kind, x, y + 14, w, lh, v.size(), 17, (i, ry) -> {
            String n = v.get(i);
            row(x, ry, w - 5, 16, false);
            kit.text(kit.fit(n.startsWith("g:") ? "группа " + n.substring(2) : n, (int) w - 34), x + 5, ry + 4, n.startsWith("g:") ? 0x9ED0FF : Gui.W);
            if (own) btn("×", x + w - 22, ry + 1, 15, false, "Убрать: " + n, () -> run("remove" + kind + " " + picked + " " + n, picked));
        });
        if (v.isEmpty()) kit.text("никого", x + 5, y + 18, Gui.DIM);
        if (!own) return;
        double fy = y + 14 + lh + 4;
        String q = query(kind, "ник" + (me("admin") ? " или g:группа" : ""), x, fy, w - 66, 24);
        btn("Добавить", x + w - 63, fy, 60, !q.isEmpty(), "", () -> {
            if (q.isEmpty()) return;
            search.put(kind, "");
            run("add" + kind + " " + picked + " " + q, picked);
        });
        // подсказки: кто в игре и группы ролей
        List<String> hints = new ArrayList<>();
        for (JsonElement e : arr(st, "online")) hints.add(e.getAsString());
        if (me("admin")) for (JsonElement e : roles) hints.add("g:" + e.getAsString());
        hints.removeIf(n -> v.contains(n.toLowerCase(Locale.ROOT)) || !n.toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT)));
        rows(kind + "+", x, fy + 18, w, h - (fy + 18 - y), hints.size(), 15, (i, ry) -> {
            String n = hints.get(i);
            row(x, ry, w - 5, 14, false);
            kit.text("+ " + (n.startsWith("g:") ? "группа " + n.substring(2) : n), x + 5, ry + 3, n.startsWith("g:") ? 0x9ED0FF : Gui.SOFT);
            g.area(x, ry, w - 5, 14).press = () -> run("add" + kind + " " + picked + " " + n, picked);
        });
    }

    // ---------- границы, родитель, наборы ----------

    private void edges(double x, double y, double w, double h, JsonObject s, boolean own) throws Exception {
        JsonObject r = s.getAsJsonObject("r");
        JsonArray a = r.getAsJsonArray("min"), b = r.getAsJsonArray("max");
        boolean adm = me("admin"), all = b.get(1).getAsInt() - a.get(1).getAsInt() > 30000;
        String size = (b.get(0).getAsInt() - a.get(0).getAsInt() + 1) + " × " + (b.get(2).getAsInt() - a.get(2).getAsInt() + 1) + (all ? ", во всю высоту" : ", высота " + (b.get(1).getAsInt() - a.get(1).getAsInt() + 1));
        kit.text((r.has("points") ? "Многоугольник, углов " + r.getAsJsonArray("points").size() + ": " : "Размер: ") + size + ", площадь " + s.get("area").getAsLong(), x + 2, y + 2, Gui.W);
        kit.text("Углы: " + a.get(0) + " " + a.get(1) + " " + a.get(2) + "  …  " + b.get(0) + " " + b.get(1) + " " + b.get(2), x + 2, y + 14, Gui.DIM);
        double ry = y + 28;
        btn("Телепорт", x, ry, 62, false, "К точке из флага «Точка телепорта», иначе в середину", () -> {
            run("tp " + picked);
            kit.close(this);
        });
        if (own) btn("Выделить", x + 65, ry, 62, false, "Поставить точки топорика по углам региона", () -> run("select " + picked));
        if (!adm) {
            if (own) danger("del", "Удалить регион", x, ry + 22, 100, this::remove);
            return;
        }
        double half = w / 2 - 6, rx = x + half + 12;
        // левая половина: границы и имя
        ry += 22;
        kit.text("Новые границы", x + 2, ry, Gui.GOLD);
        shapes(x, ry + 11, half);
        btn("Поменять границы", x, ry + 43, half, false, "Флаги и люди останутся, сменится только место", () -> run("redefine " + picked + shape(), picked));
        ry += 64;
        kit.text("Имя", x + 2, ry + 3, Gui.SOFT);
        field("name:" + picked, title(picked), "", x + 62, ry, half - 62, 32, t -> {
            if (!t.trim().isEmpty()) run("rename " + picked + " " + t.trim(), t.trim());
        });
        ry += 17;
        kit.text("Приоритет", x + 2, ry + 3, Gui.SOFT);
        int p = r.get("priority").getAsInt();
        field("pri:" + picked, String.valueOf(p), "0", x + 62, ry, 50, 6, t -> run("setpriority " + picked + " " + (t.trim().isEmpty() ? "0" : t.trim()), picked));
        btn("−", x + 115, ry, 14, false, "", () -> run("setpriority " + picked + " " + (p - 1), picked));
        btn("+", x + 131, ry, 14, false, "", () -> run("setpriority " + picked + " " + (p + 1), picked));
        if (g.over(x, ry, half, 14) && g.tip.isEmpty()) g.tip = "Где регионы пересекаются, решает тот, у кого приоритет больше";
        ry += 22;
        danger("del", "Удалить регион", x, ry, 100, this::remove);
        // правая половина: родитель и наборы
        double py = y + 28;
        kit.text("Готовый набор флагов", rx + 2, py, Gui.GOLD);
        py += 11;
        for (JsonElement e : presets) {
            String id = e.getAsJsonArray().get(0).getAsString(), t = e.getAsJsonArray().get(1).getAsString();
            btn(kit.fit(t, (int) half - 8), rx, py, half, false, t, () -> run("preset " + picked + " " + id, picked));
            py += 15;
        }
        py += 5;
        kit.text("Родитель", rx + 2, py, Gui.GOLD);
        kit.text(kit.fit("— чего не задано здесь, берётся у него", (int) half - 56), rx + 54, py, Gui.DIM);
        py += 11;
        List<String> v = new ArrayList<>();
        v.add("");
        for (JsonElement e : list()) {
            String id = str(e.getAsJsonObject(), "id");
            if (!id.equals(picked) && !id.equals(GLOBAL)) v.add(id);
        }
        String up = str(r, "parent");
        double at = py;
        rows("parent", rx, py, half, y + h - at, v.size(), 15, (i, qy) -> {
            String id = v.get(i);
            row(rx, qy, half - 5, 14, id.equals(up));
            kit.text(id.isEmpty() ? "нет родителя" : kit.fit(title(id), (int) half - 16), rx + 6, qy + 3, id.isEmpty() ? Gui.DIM : Gui.W);
            g.area(rx, qy, half - 5, 14).press = () -> run(("setparent " + picked + " " + id).trim(), picked);
        });
    }

    private void remove() {
        String id = picked;
        picked = "";
        run("remove " + id);
    }

    // ---------- настройки ----------

    private void options(double x, double y, double w, double h) throws Exception {
        JsonObject o = st.getAsJsonObject("set");
        double half = w / 2 - 6, ry = y;
        kit.text("Свои регионы игроков", x + 2, ry + 2, Gui.GOLD);
        ry += 14;
        for (String t : new String[] {"Право regions.claim — занять место", "самому: /rg claim. Сколько и каких можно:"}) {
            kit.text(kit.fit(t, (int) half), x + 2, ry, Gui.DIM);
            ry += 10;
        }
        ry += 4;
        kit.text("сколько", x + half - 118, ry, Gui.DIM);
        kit.text("площадь", x + half - 72, ry, Gui.DIM);
        ry += 10;
        limit("default", "Все", o.getAsJsonObject("claim"), x, ry, half);
        ry += 17;
        JsonObject gs = o.getAsJsonObject("claim_groups");
        for (Map.Entry<String, JsonElement> e : gs.entrySet()) {
            limit(e.getKey(), "группа " + e.getKey(), e.getValue().getAsJsonObject(), x, ry, half);
            ry += 17;
        }
        String q = query("lim", "группа ролей", x, ry, half - 66, 24);
        btn("Добавить", x + half - 63, ry, 60, !q.isEmpty(), "Свой предел для группы", () -> {
            if (q.isEmpty()) return;
            search.put("lim", "");
            run("limits " + q + " 3 5000");
        });
        ry += 24;
        kit.text("Ответ на запрет", x + 2, ry, Gui.GOLD);
        field("deny", str(o, "deny"), "", x, ry + 11, half, 200, t -> run("deny " + t.trim()));
        kit.text(kit.fit("%what% — что именно запрещено", (int) half), x + 2, ry + 29, Gui.DIM);
        // какие флаги владельцы меняют сами
        double rx = x + half + 12;
        kit.text("Что меняют сами владельцы", rx + 2, y + 2, Gui.GOLD);
        Set<String> on = new LinkedHashSet<>();
        for (JsonElement e : arr(o, "owner_flags")) on.add(e.getAsString());
        rows("owner", rx, y + 14, half, h - 14, flags.size(), 14, (i, qy) -> {
            JsonObject f = flags.get(i).getAsJsonObject();
            String k = str(f, "k");
            g.toggle(str(f, "n") + " §8" + k, rx, qy, half - 6, on.contains(k), () -> run("ownerflag " + k));
        });
    }

    private void limit(String id, String name, JsonObject l, double x, double y, double w) throws Exception {
        long n = l.get("count").getAsLong(), a = l.get("area").getAsLong();
        kit.text(kit.fit(name, (int) w - 124), x + 2, y + 3, Gui.W);
        field("ln:" + id, String.valueOf(n), "0", x + w - 120, y, 42, 4, t -> run("limits " + id + " " + (t.isEmpty() ? "0" : t) + " " + a));
        field("la:" + id, String.valueOf(a), "1", x + w - 75, y, 57, 9, t -> run("limits " + id + " " + n + " " + (t.isEmpty() ? "1" : t)));
        if (!id.equals("default")) btn("×", x + w - 15, y, 14, false, "Как у всех", () -> run("limits " + id + " remove"));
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
        borders.picked = "";
        send("close");
    }

    @Override
    public String id() {
        return "regions";
    }

    // ---------- обновление модуля с открытым меню ----------

    String save() {
        commit();
        JsonObject o = new JsonObject();
        o.addProperty("picked", picked);
        o.addProperty("tab", tab);
        o.addProperty("cat", cat);
        return o.toString();
    }

    void restore(String s) {
        JsonObject o = new com.google.gson.JsonParser().parse(s).getAsJsonObject();
        tab = o.get("tab").getAsInt();
        cat = str(o, "cat");
        if (!str(o, "picked").isEmpty()) select(str(o, "picked"));
    }
}
