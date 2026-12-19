package honoka.loader26.mods.npc;

import com.google.gson.JsonObject;
import honoka.loader26.kit.Kit;
import honoka.loader26.kit.Window;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.DoubleConsumer;

/** Редактор НПС загрузчика справа и наша панель «Зона нажатия» слева: всё, что не наше, отдаём редактору. */
final class Panel implements Window {
    private static final int W = 184, H = 196, X = 6, Y = 6;
    private static final String[] KEYS = {"w", "h", "d", "x", "y", "z"};
    private static final String[] NAMES = {"Ширина", "Высота", "Глубина", "Сдвиг X", "Сдвиг Y", "Сдвиг Z"};
    private static final String[] TIPS = {"запад — восток", "снизу вверх", "север — юг", "сдвиг на запад или восток", "сдвиг вверх или вниз", "сдвиг на север или юг"};

    private final Npcs m;
    private final Kit kit;
    private int w = 1280, h = 720, sc = 2;
    private double mx, my;
    private DoubleConsumer drag;
    /** нажали на панели: отпускание — тоже наше */
    private boolean mine;
    private String id;
    /** настройка выбранного НПС, как на экране */
    JsonObject hit = new JsonObject();
    private JsonObject from;
    private long dirty;
    private String tip = "";

    private static final class Area {
        double x, y, w, h;
        Runnable press;
        DoubleConsumer pull;
        java.util.function.IntConsumer wheel;
    }

    private final List<Area> areas = new ArrayList<>();

    Panel(Npcs m) {
        this.m = m;
        kit = m.kit;
    }

    boolean editing(String npc) {
        return kit.current() == this && npc.equals(id) && !npc.isEmpty();
    }

    /** Выбрали другого НПС или сервер прислал его заново — взять настройку оттуда. */
    private void sync() {
        String sel = m.selected();
        JsonObject n = m.npc();
        if (sel == null || n == null) {
            flush();
            id = null;
            from = null;
            return;
        }
        if (sel.equals(id) && (n == from || dirty > 0)) return;
        if (!sel.equals(id)) flush();
        id = sel;
        from = n;
        JsonObject q = new JsonObject();
        if (n.has("hit") && n.get("hit").isJsonObject()) for (java.util.Map.Entry<String, com.google.gson.JsonElement> e : n.getAsJsonObject("hit").entrySet()) q.add(e.getKey(), e.getValue());
        if (!q.has("mode")) q.addProperty("mode", "auto");
        hit = q;
    }

    private String mode() {
        return hit.has("mode") ? hit.get("mode").getAsString() : "auto";
    }

    private void changed() {
        dirty = System.currentTimeMillis();
    }

    /** Отправить правку серверу. */
    void flush() {
        if (dirty == 0 || id == null) return;
        dirty = 0;
        JsonObject o = new JsonObject();
        o.addProperty("op", "hit");
        o.addProperty("id", id);
        o.add("hit", hit);
        kit.send(Npcs.ED, o.toString().getBytes(StandardCharsets.UTF_8));
        if (from != null) from.add("hit", com.google.gson.JsonParser.parseString(hit.toString()));
    }

    private void mode(String k) {
        if (k.equals("own") && plain()) fit();
        hit.addProperty("mode", k);
        changed();
    }

    /** Своих размеров ещё не задавали: с сервера пришли обычные. */
    private boolean plain() {
        double[] d = {1, 2, 1, 0, 0, 0};
        for (int i = 0; i < 6; i++) if (Math.abs(Npcs.num(hit, KEYS[i], d[i]) - d[i]) > 1e-6) return false;
        return true;
    }

    /** Свои размеры — с нынешней зоны по модели (нет модели — с тела игрока). */
    private void fit() {
        Npcs.Seen s = id == null ? null : m.byId(id);
        double[] b = s == null || s.model == null ? new double[] {-0.3, 0, -0.3, 0.3, 1.8, 0.3} : s.model;
        double[] v = {b[3] - b[0], b[4] - b[1], b[5] - b[2], (b[0] + b[3]) / 2, b[1], (b[2] + b[5]) / 2};
        for (int i = 0; i < 6; i++) hit.addProperty(KEYS[i], Math.round(v[i] * 20) / 20.0);
        changed();
    }

    // ---------- рисование ----------

    private Area area(double x, double y, double w, double h) {
        Area a = new Area();
        a.x = x;
        a.y = y;
        a.w = w;
        a.h = h;
        areas.add(a);
        return a;
    }

    private boolean over(double x, double y, double w, double h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private void btn(String t, double x, double y, double w, boolean on, String hint, Runnable r) throws Exception {
        kit.button(t, (int) x, (int) y, (int) w, 15, on ? Kit.PRIMARY : Kit.NORMAL, drag == null && over(x, y, w, 15));
        if (over(x, y, w, 15)) tip = hint;
        area(x, y, w, 15).press = r;
    }

    @Override
    public void draw(int px, int py, float pt) {
        m.editor.draw(px, py, pt);
        sync();
        if (dirty > 0 && drag == null && System.currentTimeMillis() - dirty > 250) flush();
        mx = px / (double) sc;
        my = py / (double) sc;
        areas.clear();
        tip = "";
        if (id == null) return;
        kit.begin(sc);
        try {
            boolean own = mode().equals("own");
            int ph = own ? H : 78;
            kit.box(X, Y, W, ph, 0.95);
            double x = X + 8, y = Y + 8, iw = W - 16;
            kit.text("Зона нажатия", x, y, 0xFFD65A);
            y += 14;
            double[] bw = {60, 50, 58};
            String[] k = {"auto", "own", "off"}, n = {"По модели", "Своя", "Обычная"};
            String[] hint = {"Ровно по размеру модели", "Размеры задаёшь сам", "Как у простого игрока"};
            double bx = x;
            for (int i = 0; i < 3; i++) {
                String q = k[i];
                btn(n[i], bx, y, bw[i] - 1, mode().equals(q), hint[i], () -> mode(q));
                bx += bw[i];
            }
            y += 20;
            Npcs.Seen s = m.byId(id);
            if (own) {
                for (int i = 0; i < 6; i++) {
                    row(i, x, y, iw);
                    y += i == 2 ? 22 : 18;
                }
                btn("Взять размер модели", x, y, iw, false, "Начать с размера модели", this::fit);
                y += 20;
            }
            String t = !tip.isEmpty() ? tip : s == null ? "НПС далеко — подойди" : own ? "Голубая рамка — куда нажимать" : mode().equals("auto") && s.model == null ? "Модели нет — как у игрока" : "Голубая рамка — куда нажимать";
            kit.text(kit.fit(t, (int) iw), x, Y + ph - 14, 0x9FB2E6);
        } catch (Exception e) {
            kit.log("панель: " + e);
        } finally {
            kit.end();
        }
    }

    private void row(int i, double x, double y, double w) throws Exception {
        boolean size = i < 3;
        String k = KEYS[i];
        double a = size ? 0.1 : -5, b = size ? 10 : 5, v = Npcs.num(hit, k, size ? 1 : 0), sx = x + 48, sw = w - 48 - 60;
        if (over(x, y, w, 14)) tip = TIPS[i];
        kit.text(NAMES[i], x, y + 3, 0xB9CCFF);
        kit.well(sx, y + 3, sw, 7, false);
        double q = Math.max(0, Math.min(1, (v - a) / (b - a))), zero = size ? 0 : 0.5;
        double px = sx + 2 + (sw - 4) * q, pz = sx + 2 + (sw - 4) * zero;
        kit.rect(Math.min(px, pz), y + 5, Math.abs(px - pz), 3, 0xFF4C8DFF);
        kit.rect(px - 2, y + 1, 4, 11, 0xFF050A24);
        kit.rect(px - 1, y + 2, 2, 9, 0xFFFFFFFF);
        area(sx, y, sw, 14).pull = ux -> set(i, a + Math.max(0, Math.min(1, (ux - sx - 2) / (sw - 4))) * (b - a));
        area(x, y, w, 14).wheel = d -> set(i, v + d * (kit.shift() ? 0.01 : 0.05));
        // кнопки — поверх: точный шаг и больше, чем даёт ползунок
        kit.button("−", (int) (x + w - 57), (int) y, 13, 13, Kit.NORMAL, over(x + w - 57, y, 13, 13));
        area(x + w - 57, y, 13, 13).press = () -> set(i, v - (kit.shift() ? 0.01 : 0.1));
        String t = String.format(Locale.ROOT, "%.2f", v);
        kit.text(t, x + w - 29 - kit.width(t) / 2.0, y + 3, 0xFFFFFF);
        kit.button("+", (int) (x + w - 13), (int) y, 13, 13, Kit.NORMAL, over(x + w - 13, y, 13, 13));
        area(x + w - 13, y, 13, 13).press = () -> set(i, v + (kit.shift() ? 0.01 : 0.1));
    }

    private void set(int i, double v) {
        double s = drag != null && !kit.shift() ? 0.05 : 0.01;
        v = Math.round(v / s) * s;
        v = i < 3 ? Math.max(0.1, Math.min(24, v)) : Math.max(-24, Math.min(24, v));
        hit.addProperty(KEYS[i], Math.round(v * 100) / 100.0);
        changed();
    }

    // ---------- мышь и клавиши ----------

    private boolean panel() {
        return id != null && over(X, Y, W, mode().equals("own") ? H : 78);
    }

    @Override
    public void size(int w, int h) {
        this.w = w;
        this.h = h;
        sc = kit.scale(h);
        m.editor.size(w, h);
    }

    @Override
    public void click(int px, int py, int btn) {
        mx = px / (double) sc;
        my = py / (double) sc;
        mine = panel();
        if (!mine) {
            // крестик редактора закрывает окно загрузчика, а открыто наше
            int ux = px / sc, uy = py / sc, right = w / sc;
            if (btn == 0 && ux >= right - 20 && ux < right - 6 && uy >= 5 && uy < 19) kit.close(this);
            else m.editor.click(px, py, btn);
            return;
        }
        if (btn != 0) return;
        for (int i = areas.size() - 1; i >= 0; i--) {
            Area a = areas.get(i);
            if (!over(a.x, a.y, a.w, a.h) || a.press == null && a.pull == null) continue;
            if (a.press != null) a.press.run();
            else {
                drag = a.pull;
                drag.accept(mx);
            }
            return;
        }
    }

    @Override
    public void drag(int px, int py) {
        if (!mine) m.editor.drag(px, py);
        else if (drag != null) drag.accept(px / (double) sc);
    }

    @Override
    public void release(int px, int py) {
        if (!mine) m.editor.release(px, py);
        mine = false;
        drag = null;
    }

    @Override
    public void wheel(int px, int py, int d) {
        mx = px / (double) sc;
        my = py / (double) sc;
        if (!panel()) {
            m.editor.wheel(px, py, d);
            return;
        }
        for (int i = areas.size() - 1; i >= 0; i--) {
            Area a = areas.get(i);
            if (a.wheel == null || !over(a.x, a.y, a.w, a.h)) continue;
            a.wheel.accept(d > 0 ? 1 : -1);
            return;
        }
    }

    @Override
    public void key(char c, int code) {
        if (code == 1) kit.close(this);
        else m.editor.key(c, code);
    }

    @Override
    public void close() {
        flush();
        drag = null;
        m.editor.close();
    }

    @Override
    public boolean dims() {
        return false;
    }

    @Override
    public String id() {
        return m.editor.id();
    }
}
