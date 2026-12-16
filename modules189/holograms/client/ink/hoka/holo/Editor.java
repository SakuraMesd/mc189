package ink.hoka.holo;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import mc189.loader.Kit;
import mc189.loader.Window;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Редактор голограмм (docs/HOLO2.md §4): слева — слои, посередине — холст ({@link Stage}), справа — свойства ({@link Panels}). Правки видны
 * на настоящей голограмме сразу, на сервер уходят через треть секунды после последнего движения. Здесь — что правим: связь с сервером,
 * сохранение, отмена, действия со слоями.
 */
final class Editor implements Window {
    static final String CH = "MC189|HoloEd";
    static final int MAX_JSON = 25000;

    final Kit kit;
    final World world;
    final Gui g;
    final Panels panels;
    final Stage stage;
    final TextBox box;
    private int dh = 720;
    double uw = 640, uh = 360;

    String tag;
    Board board;
    Media media = new Media();
    Render render = new Render(media);
    int page;
    final List<Layer> sel = new ArrayList<>();
    final List<String> ids = new ArrayList<>();
    final Map<String, Double> far = new HashMap<>();
    final Map<String, List<String>> files = new HashMap<>();
    /** место голограммы: мир, x, y, z; null — сервер не прислал */
    double[] place;
    boolean worldView, playing = true;
    private final long born = System.nanoTime();

    private String note = "";
    private long noteAt;
    private boolean noteBad;

    Editor(Kit k, World w) {
        kit = k;
        world = w;
        g = new Gui(k);
        box = new TextBox(k);
        panels = new Panels(this);
        stage = new Stage(this);
    }

    void say(String s, boolean bad) {
        note = s;
        noteBad = bad;
        noteAt = System.currentTimeMillis();
    }

    List<Layer> layers() {
        return board.pages.get(page);
    }

    Layer one() {
        return sel.size() == 1 ? sel.get(0) : null;
    }

    // ---------- связь ----------

    private JsonObject op(String op) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        if (tag != null) o.addProperty("id", tag);
        return o;
    }

    void send(JsonObject o) {
        kit.send(CH, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    void ask(String op) {
        flush();
        send(op(op));
    }

    void ask(String op, String key, String v) {
        flush();
        JsonObject o = op(op);
        o.addProperty(key, v);
        send(o);
    }

    void pick(String id) {
        if (id.equals(tag)) return;
        flush();
        JsonObject o = new JsonObject();
        o.addProperty("op", "get");
        o.addProperty("id", id);
        send(o);
    }

    void create(Board b) {
        flush();
        JsonObject o = new JsonObject(), s = new JsonObject();
        o.addProperty("op", "create");
        s.add("board", (b == null ? Presets.plain() : b).json());
        o.add("style", s);
        send(o);
    }

    void place(double x, double y, double z) {
        if (place == null) return;
        place[1] = x;
        place[2] = y;
        place[3] = z;
        JsonObject o = op("place");
        o.addProperty("x", x);
        o.addProperty("y", y);
        o.addProperty("z", z);
        send(o);
        World.Item i = world.byTag(tag);
        if (i != null) {
            i.x = x;
            i.y = y;
            i.z = z;
        }
    }

    /** Ответ сервера; true — нужно открыть окно. */
    boolean got(JsonObject o) {
        if (o.has("ids")) {
            ids.clear();
            for (JsonElement e : o.getAsJsonArray("ids")) ids.add(e.getAsString());
        }
        if (o.has("far")) {
            far.clear();
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("far").entrySet()) far.put(e.getKey(), e.getValue().getAsDouble());
        }
        if (o.has("assets")) for (String k : new String[] {"fonts", "images", "videos"}) {
            List<String> l = new ArrayList<>();
            if (o.getAsJsonObject("assets").has(k)) for (JsonElement e : o.getAsJsonObject("assets").getAsJsonArray(k)) l.add(e.getAsString());
            files.put(k, l);
        }
        String op = o.has("op") ? o.get("op").getAsString() : "";
        if (op.equals("uploaded")) uploaded(o.get("name").getAsString());
        if (op.equals("state") || op.equals("open") || op.equals("style")) {
            String id = o.has("id") ? o.get("id").getAsString() : null;
            if (o.has("place") && o.get("place").isJsonArray()) {
                JsonArray p = o.getAsJsonArray("place");
                place = new double[] {p.get(0).getAsDouble(), p.get(1).getAsDouble(), p.get(2).getAsDouble(), p.get(3).getAsDouble()};
            }
            if (id == null) load(null, null);
            else if (!id.equals(tag) || board == null) load(id, o.getAsJsonObject("style"));
            else if (o.has("turn")) { // сервер повернул: прижал к стене, развернул лицом
                Board b = boardOf(o.getAsJsonObject("style"));
                board.look = b.look;
                board.yaw = b.yaw;
                board.pitch = b.pitch;
                board.roll = b.roll;
                board.anchor = b.anchor;
            }
        }
        if (o.has("msg") && !o.get("msg").getAsString().isEmpty()) say(o.get("msg").getAsString(), !o.has("ok"));
        return op.equals("open");
    }

    private Board boardOf(JsonObject style) {
        return style.has("board") && style.get("board").isJsonObject() ? Board.of(style.getAsJsonObject("board")) : Old.convert(style, media);
    }

    private void load(String id, JsonObject style) {
        leave();
        tag = id;
        sel.clear();
        undo.clear();
        redo.clear();
        group = "";
        page = 0;
        stage.fitted = false;
        dirty = 0;
        media = new Media();
        render = new Render(media);
        board = null;
        panels.reset();
        if (id == null) return;
        World.Item i = world.byTag(id);
        if (i != null) media.sha.putAll(i.media.sha);
        else Old.assets(id, media);
        board = boardOf(style == null ? new JsonObject() : style);
        for (List<Layer> p : board.pages) for (Layer l : p) if (l.id.isEmpty()) l.id = board.freeId();
        world.editing = id;
        sync();
    }

    /** Показать правку на настоящей голограмме: она рисует холст редактора. */
    private void sync() {
        if (tag == null || board == null) return;
        World.Item i = world.byTag(tag);
        if (i == null) return;
        if (i.board != board) {
            i.board = board;
            i.dropList();
        }
        if (i.media != media) {
            media.sha.putAll(i.media.sha);
            i.media = media;
            i.render = new Render(media);
        }
    }

    /** Отпустить голограмму: дальше её рисует то, что пришло с сервера. */
    private void leave() {
        World.Item i = tag == null ? null : world.byTag(tag);
        if (i != null && i.board == board && board != null) {
            i.board = Board.of(board.json());
            Media m = new Media();
            m.sha.putAll(i.media.sha);
            i.media = m;
            i.render = new Render(m);
            i.dropList();
        }
        for (Paint p : media.live.values()) p.free();
        media.live.clear();
        world.editing = null;
    }

    // ---------- сохранение ----------

    private long dirty;

    void touch() {
        dirty = System.currentTimeMillis();
    }

    private void save(boolean now) {
        if (dirty == 0 || board == null || tag == null || !now && (System.currentTimeMillis() - dirty < 300 || g.drag != null)) return;
        JsonObject o = op("save"), s = new JsonObject();
        s.add("board", board.json());
        o.add("style", s);
        dirty = 0;
        if (o.toString().getBytes(StandardCharsets.UTF_8).length > MAX_JSON) {
            say("Не сохранено: слишком много слоёв или текста, убери часть", true);
            return;
        }
        send(o);
    }

    /** Отправляемый файл: рисунки и картинки уходят частями. */
    private static final class Up {
        String name, data;
        int sent, version;
        Paint paint;
    }

    private final ArrayDeque<Up> ups = new ArrayDeque<>();
    private final Map<String, Integer> saved = new HashMap<>();
    private final Map<String, Long> drawnAt = new HashMap<>();
    private long upAt;
    private String waiting;

    String paintName(Layer l) {
        return "paint_" + tag + "_" + l.id + ".png";
    }

    void drawn(Layer l) {
        drawnAt.put(l.id, System.currentTimeMillis());
    }

    /** Рисунок такой же, как на сервере. */
    void known(Layer l, Paint p) {
        saved.put(tag + "/" + l.id, p.version);
    }

    private void queuePaints(boolean now) {
        if (board == null) return;
        for (List<Layer> p : board.pages)
            for (Layer l : p) {
                Paint q = l.is("paint") ? media.live.get(l.id) : null;
                if (q == null || q.drawing() || saved.getOrDefault(tag + "/" + l.id, 0) == q.version) continue;
                if (!now && System.currentTimeMillis() - drawnAt.getOrDefault(l.id, 0L) < 2000) continue;
                Up u = new Up();
                u.name = paintName(l);
                u.paint = q;
                u.version = q.version;
                saved.put(tag + "/" + l.id, q.version);
                try {
                    u.data = Base64.getEncoder().encodeToString(q.png());
                } catch (java.io.IOException e) {
                    say("Рисунок не сохранился: " + e.getMessage(), true);
                    continue;
                }
                ups.removeIf(x -> x.sent == 0 && x.name.equals(u.name)); // ещё не начатая старая версия не нужна
                ups.add(u);
            }
    }

    /** Картинка с компьютера — на сервер, потом слоем на холст. */
    void upload(String name, byte[] d) {
        if (board == null) return;
        if (d.length > 8 << 20) {
            say("Картинка больше 8 МБ", true);
            return;
        }
        Up u = new Up();
        u.name = name;
        u.data = Base64.getEncoder().encodeToString(d);
        ups.add(u);
        say("Отправляю картинку…", false);
    }

    private static final int PART = 20000;

    private void pump(boolean all) {
        while (!ups.isEmpty() && (all || System.currentTimeMillis() - upAt > 50)) {
            Up u = ups.peek();
            int n = Math.min(PART, u.data.length() - u.sent);
            JsonObject o = new JsonObject();
            o.addProperty("op", "upload");
            o.addProperty("name", u.name);
            o.addProperty("at", u.sent);
            o.addProperty("all", u.data.length());
            o.addProperty("data", u.data.substring(u.sent, u.sent + n));
            send(o);
            u.sent += n;
            upAt = System.currentTimeMillis();
            if (u.sent < u.data.length()) continue;
            ups.poll();
            if (u.paint == null) waiting = u.name;
            else for (List<Layer> p : board.pages) for (Layer l : p) if (media.live.get(l.id) == u.paint && !u.name.equals(l.src)) {
                l.src = u.name; // файл уже на сервере раньше, чем стиль с ним
                touch();
            }
        }
    }

    private void uploaded(String name) {
        List<String> l = files.computeIfAbsent("images", k -> new ArrayList<>());
        if (!l.contains(name)) l.add(name);
        if (!name.equals(waiting) || board == null) return;
        waiting = null;
        addFile("image", name);
        say("Картинка на холсте", false);
    }

    private String uploading() {
        Up u = ups.peek();
        return u == null ? "" : "Отправка: " + (int) (100.0 * u.sent / u.data.length()) + "%";
    }

    // ---------- отмена ----------

    private static final class Step {
        String json;
        final Map<String, int[]> paints = new HashMap<>();
    }

    private final ArrayDeque<Step> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
    String group = "";
    private long groupAt;

    /** Перед правкой: запомнить холст. Подряд идущие правки одной группы (ползунок, набор текста) — один шаг. */
    void edit(String gr) {
        long now = System.currentTimeMillis();
        touch();
        boolean same = !gr.isEmpty() && gr.equals(group) && (g.drag != null || now - groupAt < 900);
        group = gr;
        groupAt = now;
        if (same) return;
        Step s = new Step();
        s.json = board.json().toString();
        push(undo, s);
        redo.clear();
    }

    /** Перед мазком: запомнить и рисунок. */
    void editPaint(Layer l, Paint p) {
        Step s = new Step();
        s.json = board.json().toString();
        s.paints.put(l.id, p.px.clone());
        push(undo, s);
        redo.clear();
        group = "";
        touch();
    }

    private static void push(ArrayDeque<Step> q, Step s) {
        q.push(s);
        int heavy = 0;
        for (Step x : q) heavy += x.paints.size();
        while (q.size() > 100 || heavy > 24) heavy -= q.removeLast().paints.size();
    }

    boolean can(boolean back) {
        return !(back ? undo : redo).isEmpty();
    }

    void step(boolean back) {
        ArrayDeque<Step> a = back ? undo : redo, b = back ? redo : undo;
        if (a.isEmpty() || board == null) return;
        Step s = a.pop(), now = new Step();
        now.json = board.json().toString();
        for (Map.Entry<String, int[]> e : s.paints.entrySet()) {
            Paint p = media.live.get(e.getKey());
            if (p == null || p.px.length != e.getValue().length) continue;
            now.paints.put(e.getKey(), p.px.clone());
            p.set(e.getValue());
            drawnAt.put(e.getKey(), System.currentTimeMillis());
        }
        b.push(now);
        List<String> was = new ArrayList<>();
        for (Layer l : sel) was.add(l.id);
        Board n = Board.of(new JsonParser().parse(s.json).getAsJsonObject());
        // файлы рисунков отмена не трогает: слой помнит, где он лежит
        for (List<Layer> p : n.pages) for (Layer l : p) if (l.is("paint") && l.src.isEmpty() && media.sha.containsKey("images/" + paintName(l))) l.src = paintName(l);
        board = n;
        page = Math.min(page, board.pages.size() - 1);
        sel.clear();
        for (Layer l : layers()) if (was.contains(l.id)) sel.add(l);
        group = "";
        box.focus = false;
        g.blur();
        sync();
        touch();
    }

    // ---------- слои ----------

    Layer add(Layer l) {
        edit("");
        if (layers().size() >= Board.MAX_LAYERS) {
            say("Больше " + Board.MAX_LAYERS + " слоёв на странице нельзя", true);
            return l;
        }
        l.id = board.freeId();
        Layer top = one();
        layers().add(top == null ? layers().size() : layers().indexOf(top) + 1, l);
        sel.clear();
        sel.add(l);
        return l;
    }

    Layer addText(double x, double y) {
        Layer l = new Layer("text");
        l.text = "Текст";
        l.size = Math.max(8, Math.round(board.h / 6));
        add(l);
        render.fitText(l);
        l.x = x - l.w / 2;
        l.y = y - l.h / 2;
        return l;
    }

    /** Видео на голограмме может быть только одно (и повторяться). */
    boolean video(String name) {
        for (List<Layer> p : board.pages) for (Layer l : p) if (l.is("video") && !l.src.isEmpty() && !l.src.equals(name) && !sel.contains(l)) {
            say("На одной голограмме — одно видео. Сначала убери " + l.src, true);
            return false;
        }
        return true;
    }

    void addFile(String type, String name) {
        sel.clear();
        if (type.equals("video") && !video(name)) return;
        Layer l = new Layer(type);
        l.src = name;
        l.fit = "contain";
        l.w = Math.round(board.w * 0.6);
        l.h = Math.round(board.h * 0.6);
        l.x = Math.round((board.w - l.w) / 2);
        l.y = Math.round((board.h - l.h) / 2);
        add(l);
        stage.tool = "select";
    }

    void remove() {
        if (sel.isEmpty()) return;
        edit("");
        layers().removeAll(sel);
        sel.clear();
    }

    /** Переставить выбранное: выше (ближе к зрителю) или ниже. */
    void shift(int d) {
        if (sel.isEmpty()) return;
        edit("");
        List<Layer> l = layers();
        for (int k = 0; k < l.size(); k++) {
            int i = d > 0 ? l.size() - 1 - k : k;
            if (!sel.contains(l.get(i)) || i + d < 0 || i + d >= l.size() || sel.contains(l.get(i + d))) continue;
            Collections.swap(l, i, i + d);
        }
    }

    private static final List<JsonObject> COPIED = new ArrayList<>();
    private static final Map<String, Paint> COPIED_PAINT = new HashMap<>();

    static boolean copied() {
        return !COPIED.isEmpty();
    }

    void copy() {
        if (sel.isEmpty()) return;
        COPIED.clear();
        COPIED_PAINT.clear();
        for (Layer l : layers()) if (sel.contains(l)) {
            COPIED.add(l.json());
            Paint p = l.is("paint") ? stage.paint(l) : null;
            if (p != null) {
                Paint q = new Paint(p.w, p.h);
                q.px = p.px.clone();
                COPIED_PAINT.put(l.id, q);
            }
        }
        say("Скопировано слоёв: " + COPIED.size(), false);
    }

    void paste() {
        if (COPIED.isEmpty() || board == null) return;
        edit("");
        List<Layer> now = new ArrayList<>();
        for (JsonObject o : COPIED) {
            if (layers().size() >= Board.MAX_LAYERS) break;
            Layer l = Layer.of(o);
            Paint p = COPIED_PAINT.get(l.id);
            l.id = board.freeId();
            l.x += stage.gridStep;
            l.y += stage.gridStep;
            if (l.is("paint")) { // у копии рисунка — свой файл
                l.src = "";
                if (p == null) continue;
                Paint q = new Paint(p.w, p.h);
                q.set(p.px);
                media.live.put(l.id, q);
                drawn(l);
            }
            layers().add(l);
            now.add(l);
        }
        sel.clear();
        sel.addAll(now);
    }

    void align(String how) {
        if (sel.isEmpty()) return;
        edit("align");
        // один слой — по холсту, несколько — друг по другу
        double x0 = 0, y0 = 0, x1 = board.w, y1 = board.h;
        if (sel.size() > 1) {
            x0 = y0 = 1e9;
            x1 = y1 = -1e9;
            for (Layer l : sel) {
                x0 = Math.min(x0, l.x);
                y0 = Math.min(y0, l.y);
                x1 = Math.max(x1, l.x + l.w);
                y1 = Math.max(y1, l.y + l.h);
            }
        }
        for (Layer l : sel) switch (how) {
            case "left" -> l.x = x0;
            case "center" -> l.x = (x0 + x1 - l.w) / 2;
            case "right" -> l.x = x1 - l.w;
            case "top" -> l.y = y0;
            case "middle" -> l.y = (y0 + y1 - l.h) / 2;
            default -> l.y = y1 - l.h;
        }
    }

    // ---------- окно ----------

    @Override
    public void size(int w, int h) {
        dh = h;
        g.sc = kit.scale(h);
        g.windowH = h;
        uw = w / (double) g.sc;
        uh = h / (double) g.sc;
    }

    @Override
    public boolean dims() {
        return false;
    }

    @Override
    public String id() {
        return "holograms";
    }

    static final double TOP = 24, LEFT = 136, RIGHT = 178;

    @Override
    public void draw(int x, int y, float pt) {
        g.mx = x / (double) g.sc;
        g.my = y / (double) g.sc;
        sync();
        if (board != null) {
            render.t = playing ? (System.nanoTime() - born) / 1e9 : 0.5;
            queuePaints(false);
        }
        kit.begin(g.sc);
        try {
            g.begin();
            if (board != null && !worldView) stage.draw(dh);
            top();
            if (!worldView) {
                panels.left(3, TOP + 3, LEFT, uh - TOP - 6);
                panels.right(uw - RIGHT - 3, TOP + 3, RIGHT, uh - TOP - 6);
            }
            hint();
            panels.popup();
            stage.sample(x, y, dh);
        } catch (Exception e) {
            kit.log("рисование: " + e + " " + (e.getStackTrace().length > 0 ? e.getStackTrace()[0] : ""));
        } finally {
            kit.unclip();
            kit.end();
        }
        save(false);
        pump(false);
    }

    private void top() throws Exception {
        kit.box(0, 0, uw, TOP, 0.96);
        double x = 4;
        g.btn(kit.fit(tag == null ? "Голограмм нет" : tag, 78), x, 4, 92, 16, Kit.NORMAL, () -> panels.holos(4, 21));
        x += 94;
        g.icon("plus", "Новая голограмма — перед тобой", x, 4, 16, 16, false, true, () -> create(null));
        g.icon("copy", "Ещё такая же", x + 17, 4, 16, 16, false, tag != null, () -> ask("dup"));
        g.icon("trash", panels.sure() ? "Нажми ещё раз — удалить голограмму" : "Удалить голограмму", x + 34, 4, 16, 16, panels.sure(), tag != null, panels::deleteHolo);
        x += 58;
        if (board != null) {
            if (!worldView) {
                String[] t = {"select", "text", "rect", "shape", "line", "image", "video", "brush", "eraser", "fill", "pick"};
                String[] h = {"Выбрать и двигать (V)", "Текст (T)", "Прямоугольник (R)", "Фигура (O)", "Линия (L)", "Картинка", "Видео", "Кисть — рисовать фон (B)", "Ластик (E)", "Заливка (G)", "Пипетка — цвет с экрана (I)"};
                for (int i = 0; i < t.length; i++) {
                    String k = t[i];
                    g.icon(k, h[i], x, 4, 16, 16, stage.tool.equals(k), true, () -> choose(k));
                    x += i == 0 || i == 6 ? 20 : 17;
                }
                x += 4;
            }
            g.icon("undo", "Отменить (Ctrl+Z)", x, 4, 16, 16, false, can(true), () -> step(true));
            g.icon("redo", "Вернуть (Ctrl+Y)", x + 17, 4, 16, 16, false, can(false), () -> step(false));
            x += 40;
            if (!worldView) {
                g.icon("grid", "Сетка", x, 4, 16, 16, stage.grid, true, () -> stage.grid = !stage.grid);
                g.icon("magnet", "Прилипать к краям и слоям", x + 17, 4, 16, 16, stage.snap, true, () -> stage.snap = !stage.snap);
                g.icon("play", playing ? "Остановить анимации" : "Показать анимации", x + 34, 4, 16, 16, playing, true, () -> playing = !playing);
                g.icon("fit", "Весь холст (0)", x + 51, 4, 16, 16, false, true, () -> stage.fitted = false);
                x += 72;
                if (x + 30 < uw - 88) kit.text(Math.round(stage.zoom * 100 * g.sc) + "%", x, 8, Gui.DIM);
            }
            g.btn(worldView ? "К холсту" : "В мире", uw - 84, 4, 60, 16, worldView ? Kit.PRIMARY : Kit.NORMAL, () -> worldView = !worldView);
        }
        g.icon("close", "Закрыть (Esc)", uw - 20, 4, 16, 16, false, true, () -> kit.close(this));
    }

    void choose(String k) {
        panels.picker = null;
        panels.tab = 0;
        switch (k) {
            case "image" -> panels.files("images", 160, 21, n -> addFile("image", n));
            case "video" -> panels.files("videos", 176, 21, n -> addFile("video", n));
            case "shape" -> panels.shapes(120, 21);
            default -> stage.tool = k;
        }
    }

    private void hint() throws Exception {
        String t = uploading();
        boolean fresh = System.currentTimeMillis() - noteAt < 4000 && !note.isEmpty();
        int c = Gui.SOFT;
        if (!g.tip.isEmpty()) t = g.tip;
        else if (fresh) {
            t = note;
            c = noteBad ? 0xFF8A8A : Gui.GOLD;
        } else if (t.isEmpty()) t = board == null ? "Создай голограмму кнопкой «+» или выбери из списка" : worldView ? "Мышью — повернуть, колесом — выше и ниже, стрелки — двигать" : stage.hint();
        double a = worldView ? 0 : LEFT + 6, b = worldView ? uw : uw - RIGHT - 6;
        t = kit.fit(t, (int) (b - a) - 12);
        double w = kit.width(t) + 12, x = (a + b - w) / 2;
        kit.box(x, uh - 17, w, 14, 0.92);
        kit.text(t, x + 6, uh - 13, c);
    }

    private void at(int x, int y) {
        g.mx = x / (double) g.sc;
        g.my = y / (double) g.sc;
    }

    @Override
    public void click(int x, int y, int btn) {
        at(x, y);
        box.focus = false;
        group = "";
        if (btn != 0) {
            stage.pan();
            return;
        }
        if (stage.taking() || g.press(false)) return;
        if (!g.focus.isEmpty()) g.blur();
        if (board == null) return;
        if (worldView) turn();
        else if (stage.over()) stage.down();
    }

    /** «В мире»: мышью — поворот. */
    private void turn() {
        double from = g.mx, yaw = board.yaw;
        if (!board.look.equals("fixed")) {
            say("Голограмма сама смотрит на игрока. Неподвижной её делает вкладка «Место»", false);
            return;
        }
        edit("yaw");
        g.drag = (ux, uy) -> {
            double s = kit.shift() ? 1 : 5;
            board.yaw = wrap(Math.round((yaw + (ux - from) * 1.2) / s) * s);
            touch();
        };
    }

    static double wrap(double a) {
        return ((a + 180) % 360 + 360) % 360 - 180;
    }

    @Override
    public void drag(int x, int y) {
        at(x, y);
        if (g.drag != null) g.drag.to(g.mx, g.my);
    }

    @Override
    public void release(int x, int y) {
        g.drag = null;
        stage.up();
        panels.released();
        group = "";
    }

    @Override
    public void wheel(int x, int y, int d) {
        at(x, y);
        int s = d > 0 ? 1 : -1;
        if (g.roll(s) || board == null) return;
        if (worldView) {
            if (place != null) place(place[1], place[2] + s * (kit.shift() ? 0.01 : 0.1), place[3]);
        } else if (stage.over()) stage.wheel(s);
    }

    @Override
    public void key(char c, int code) {
        if (g.key(c, code)) return;
        Layer l = one();
        if (box.focus && l != null && l.is("text")) {
            if (kit.ctrl() && code == 44) step(true);
            else box.key(c, code, 4000, t -> {
                edit("typing");
                l.text = t;
            });
            return;
        }
        if (code == 1) { // Esc — по шагам: список, палитра, инструмент, выбор, окно
            if (panels.closePopup() || stage.cancel()) return;
            if (worldView) worldView = false;
            else if (!sel.isEmpty()) sel.clear();
            else kit.close(this);
            return;
        }
        if (board == null) return;
        if (kit.ctrl()) {
            switch (code) {
                case 44 -> step(!kit.shift());
                case 21 -> step(false);
                case 46 -> copy();
                case 45 -> {
                    copy();
                    remove();
                }
                case 47 -> {
                    if (copied()) paste();
                    else stage.pasteImage();
                }
                case 32 -> {
                    copy();
                    paste();
                }
                case 30 -> {
                    sel.clear();
                    for (Layer q : layers()) if (!q.lock && !q.hide) sel.add(q);
                }
                case 26 -> shift(-1);
                case 27 -> shift(1);
                default -> { }
            }
            return;
        }
        double s = kit.shift() ? 10 : 1;
        switch (code) {
            case 211, 14 -> remove();
            case 15 -> worldView = !worldView; // Tab
            case 200 -> arrow(0, -s);
            case 208 -> arrow(0, s);
            case 203 -> arrow(-s, 0);
            case 205 -> arrow(s, 0);
            default -> stage.key(code);
        }
    }

    private void arrow(double dx, double dy) {
        if (worldView) {
            if (place == null) return;
            // по экрану: вправо — вдоль голограммы, вверх — выше
            double a = Math.toRadians(board.yaw), k = 0.05;
            place(place[1] - Math.cos(a) * dx * k, place[2] - dy * k, place[3] - Math.sin(a) * dx * k);
            return;
        }
        if (sel.isEmpty()) return;
        edit("arrows");
        for (Layer l : sel) if (!l.lock) {
            l.x += dx;
            l.y += dy;
        }
    }

    // ---------- открыть и закрыть ----------

    void opened() {
        worldView = false;
        g.blur();
        box.focus = false;
        stage.tool = "select";
    }

    @Override
    public void close() {
        g.drag = null;
        stage.up();
        flush();
        leave();
        board = null;
        tag = null;
        place = null;
        sel.clear();
        panels.reset();
    }

    private void flush() {
        queuePaints(true);
        pump(true);
        save(true);
    }

    /** Новой версии модуля: что было открыто. */
    String state() {
        flush();
        JsonObject o = new JsonObject();
        o.addProperty("id", tag == null ? "" : tag);
        o.addProperty("tab", panels.tab);
        return o.toString();
    }

    void free() {
        for (Paint p : media.live.values()) p.free();
        media.live.clear();
    }
}
