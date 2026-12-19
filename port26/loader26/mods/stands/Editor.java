package honoka.loader26.mods.stands;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import honoka.loader26.kit.Kit;
import honoka.loader26.kit.Window;
import honoka.loader26.kit.GL11;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Окно редактора стоек. Слева — вкладки, справа — фигурка и общие кнопки, посередине виден мир с настоящей стойкой: правки
 * приходят на неё сразу. Мышью по миру — повернуть стойку, колесом — поднять или опустить. Области нажатия собираются при
 * рисовании: что видно, то и нажимается.
 */
final class Editor implements Window {
    private static final String[] TABS = {"Поза", "Позы", "Вещи", "Цвет", "Место", "Вид", "Головы", "В руке"};
    /** порядок вкладок на экране */
    private static final int[] TAB_ORDER = {0, 1, 2, 6, 7, 3, 4, 5};
    private static final int HEADS = 6, HOLD = 7;
    private static final String[] PART_NAMES = {"Голова", "Тело", "Левая рука", "Правая рука", "Левая нога", "Правая нога"};
    private static final String[] SLOT_NAMES = {"Правая рука", "Левая рука", "Голова", "Нагрудник", "Поножи", "Ботинки"};
    /** куда надевается броня этой ячейки (Kit.Item.wear), −1 — годится любой предмет */
    private static final int[] SLOT_WEAR = {-1, -1, -1, 1, 2, 3};
    private static final int[] DYES = {
        0xFFFFFF, 0xC8CCD4, 0x7A7F8C, 0x22252D, 0x7A4A28, 0xC0392B, 0xFF6B3D, 0xFFB020, 0xFFE14D, 0x8ED13F, 0x2E9E4F, 0x2EC4B6, 0x5BC8FF, 0x2F6BFF, 0x7B4DFF, 0xFF5FB2};
    private static final int W = 0xFFFFFF, SOFT = 0xB9CCFF, DIM = 0x7F95CF, GOLD = 0xFFD65A;

    private final Kit kit;
    private int dw = 1280, dh = 720, sc = 2, mx, my;

    private final Game game;

    Editor(Kit k, Game g) {
        kit = k;
        game = g;
    }

    // ---------- состояние ----------

    private int id;
    private Model m;
    private boolean undo, redo;
    private final List<Object[]> mine = new ArrayList<>(), near = new ArrayList<>();
    private String note = "";
    private long noteAt;
    private int tab, part = Figure.RARM, slot = 0, scrollItems, scrollPoses, step = 1;
    private double view = 25;
    private boolean allArmor = true;
    private String focus = "", search = "", poseName = "", hexText = "";
    private double hue = 0.6, sat = 0.7, val = 1;
    private final List<Integer> recent = new ArrayList<>();
    private long deleteAt;
    /** подсказка о том, что под мышью */
    private String tip = "";
    /** скопированная стойка — живёт, пока открыта игра */
    private static Model copied;

    void opened() {
        focus = "";
        deleteAt = 0;
        if (recent.isEmpty()) readRecent();
    }

    /** Что помнит окно — новой версии модуля. */
    String save() {
        flush(true);
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("tab", tab);
        o.addProperty("part", part);
        o.addProperty("slot", slot);
        o.addProperty("view", view);
        o.addProperty("step", step);
        return o.toString();
    }

    void restore(String s) {
        JsonObject o = com.google.gson.JsonParser.parseString(s).getAsJsonObject();
        opened();
        id = o.get("id").getAsInt();
        tab = o.get("tab").getAsInt();
        part = o.get("part").getAsInt();
        slot = o.get("slot").getAsInt();
        view = o.get("view").getAsDouble();
        step = o.get("step").getAsInt();
        send(op("pick"));
    }

    void state(JsonObject o) {
        undo = o.get("undo").getAsBoolean();
        redo = o.get("redo").getAsBoolean();
        String msg = o.has("msg") && !o.get("msg").isJsonNull() ? o.get("msg").getAsString() : "";
        if (!msg.isEmpty()) say(msg);
        mine.clear();
        if (o.has("poses") && o.get("poses").isJsonArray())
            for (JsonElement e : o.getAsJsonArray("poses")) mine.add(new Object[] {e.getAsJsonObject().get("name").getAsString(), Model.pose(e.getAsJsonObject().getAsJsonObject("pose"))});
        near.clear();
        for (JsonElement e : o.getAsJsonArray("near")) near.add(new Object[] {e.getAsJsonObject().get("id").getAsInt(), e.getAsJsonObject().get("name").getAsString()});
        boolean has = o.has("stand") && o.get("stand").isJsonObject();
        int now = has ? o.get("id").getAsInt() : 0;
        // своё движение мышью новее того, что успел ответить сервер
        if (now == id && m != null && has && (drag != null || pending.entrySet().size() > 0)) return;
        id = now;
        m = has ? Model.read(o.getAsJsonObject("stand")) : null;
        pending = new JsonObject();
        pickColor();
    }

    private void say(String s) {
        note = s;
        noteAt = System.currentTimeMillis();
    }

    /** Цвет выбранной кожаной части — в палитру. */
    private void pickColor() {
        Model.Wear w = m == null ? null : m.wear.get(Model.SLOTS[slot]);
        int c = w != null && w.dye() ? w.color >= 0 ? w.color : 0xA06540 : -1;
        if (c >= 0 && c != rgb()) setHsv(c);
        if (!focus.equals("hex")) hexText = String.format("%06X", rgb());
    }

    // ---------- связь ----------

    private JsonObject pending = new JsonObject();
    private long sentAt;
    private int gesture = 1;

    private JsonObject op(String op) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        o.addProperty("id", id);
        return o;
    }

    private void send(JsonObject o) {
        kit.send(Stands.CH, o.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void ask(String op) {
        flush(true);
        send(op(op));
    }

    /** Накопленные правки — не чаще 20 раз в секунду. */
    private void flush(boolean now) {
        if (pending.entrySet().isEmpty() || !now && System.currentTimeMillis() - sentAt < 50) return;
        JsonObject o = op("set");
        o.addProperty("g", gesture);
        o.add("stand", pending);
        pending = new JsonObject();
        sentAt = System.currentTimeMillis();
        send(o);
    }

    private JsonObject sub(String k) {
        if (!pending.has(k)) pending.add(k, new JsonObject());
        return pending.getAsJsonObject(k);
    }

    private void setPart(int p) {
        sub("pose").add(Model.PARTS[p], Model.angles(m.pose[p]));
    }

    private void setPose(double[][] p) {
        m.pose = Figure.copy(p);
        pending.add("pose", Model.poseJson(p));
    }

    private void setWear(String s, Model.Wear w) {
        if (w == null) m.wear.remove(s);
        else m.wear.put(s, w);
        sub("wear").add(s, w == null ? JsonNull.INSTANCE : Model.wearJson(w));
    }

    private void setNum(String k, double v) {
        if (k.equals("x")) m.x = v;
        else if (k.equals("y")) m.y = v;
        else if (k.equals("z")) m.z = v;
        else m.yaw = v;
        pending.addProperty(k, Math.round(v * 1000) / 1000.0);
    }

    private void setFlag(String k, boolean v) {
        m.flags.put(k, v);
        pending.addProperty(k, v);
    }

    private static double wrap(double a) {
        return ((a + 180) % 360 + 360) % 360 - 180;
    }

    // ---------- области нажатия ----------

    private interface Pull {
        void to(double x, double y);
    }

    private static final class Area {
        double x, y, w, h;
        Runnable press;
        Pull pull;
    }

    private final List<Area> areas = new ArrayList<>();
    private Pull drag;
    /** границы панелей — там мир мышью не крутим */
    private double lx, lw, rx, rw, ph;

    private Area area(double x, double y, double w, double h) {
        Area a = new Area();
        a.x = x;
        a.y = y;
        a.w = w;
        a.h = h;
        areas.add(a);
        return a;
    }

    private double ux() {
        return mx / (double) sc;
    }

    private double uy() {
        return my / (double) sc;
    }

    private boolean over(double x, double y, double w, double h) {
        return ux() >= x && ux() < x + w && uy() >= y && uy() < y + h;
    }

    private void btn(String t, double x, double y, double w, double h, int style, Runnable r) throws Exception {
        kit.button(t, (int) x, (int) y, (int) w, (int) h, style, drag == null && over(x, y, w, h));
        if (style != Kit.OFF) area(x, y, w, h).press = r;
    }

    /** Ползунок: v в a…b. */
    private void slider(double x, double y, double w, double v, double a, double b, int color, Consumer<Double> set) {
        kit.well(x, y + 2, w, 8, false);
        double k = Math.max(0, Math.min(1, (v - a) / (b - a))), zero = a < 0 ? -a / (b - a) : 0, px = x + 2 + (w - 4) * k, pz = x + 2 + (w - 4) * zero;
        kit.rect(Math.min(px, pz), y + 4, Math.abs(px - pz), 4, 0xFF000000 | color);
        if (a < 0) kit.rect(pz, y + 3, 1, 6, 0x80FFFFFF);
        kit.rect(px - 3, y, 6, 12, 0xFF050A24);
        kit.rect(px - 2, y + 1, 4, 10, over(x, y, w, 12) ? 0xFFFFFFFF : 0xFFC8DAFF);
        area(x, y, w, 12).pull = (ux, uy) -> set.accept(Math.max(a, Math.min(b, a + (ux - x - 2) / (w - 4) * (b - a))));
    }

    /** Подпись карточки посередине; не влезла — мельче. */
    private void caption(String s, double x, double y, double w, int c) throws Exception {
        double k = Math.min(1, Math.max(0.62, (w - 3) / kit.width(s)));
        String t = kit.fit(s, (int) ((w - 3) / k) + 1);
        GL11.glPushMatrix();
        GL11.glTranslated(x + (w - kit.width(t) * k) / 2, y + 3.5 * (1 - k), 0);
        GL11.glScaled(k, k, 1);
        kit.text(t, 0, 0, c);
        GL11.glPopMatrix();
    }

    private void toggle(String t, double x, double y, double w, boolean on, Runnable r) throws Exception {
        boolean h = over(x, y, w, 14);
        kit.well(x, y + 1, 22, 11, h);
        kit.rect(x + 2, y + 3, 18, 7, on ? 0xFF2E7BFF : 0xFF1A2148);
        kit.rect(on ? x + 13 : x + 2, y + 3, 7, 7, on ? 0xFFFFFFFF : 0xFF7F95CF);
        kit.text(kit.fit(t, (int) w - 28), x + 27, y + 3, on ? W : SOFT);
        area(x, y, w, 14).press = r;
    }

    private void field(String key, String v, String hint, double x, double y, double w) throws Exception {
        boolean f = focus.equals(key);
        kit.well(x, y, w, 15, f);
        String t = v;
        while (kit.width(t) > w - 12 && !t.isEmpty()) t = t.substring(1);
        boolean blink = f && System.currentTimeMillis() / 500 % 2 == 0;
        if (v.isEmpty() && !f) kit.text(kit.fit(hint, (int) w - 10), x + 5, y + 4, DIM);
        else kit.text(t + (blink ? "_" : ""), x + 5, y + 4, W);
        area(x, y, w, 15).press = () -> focus = key;
    }

    // ---------- окно ----------

    @Override
    public void size(int w, int h) {
        dw = w;
        dh = h;
        sc = kit.scale(h);
    }

    @Override
    public boolean dims() {
        return false;
    }

    @Override
    public String id() {
        return "stands";
    }

    @Override
    public void draw(int mouseX, int mouseY, float pt) {
        mx = mouseX;
        my = mouseY;
        areas.clear();
        tip = "";
        double uw = dw / (double) sc, uh = dh / (double) sc;
        lx = 6;
        lw = Math.min(234, uw * 0.42);
        rw = Math.min(156, uw * 0.3);
        rx = uw - rw - 6;
        ph = uh - 12;
        kit.begin(sc);
        try {
            left((int) lx, 6, (int) lw, (int) ph);
            right((int) rx, 6, (int) rw, (int) ph);
            hintLine(uw, uh);
        } catch (Exception e) {
            kit.log("рисование: " + e);
        } finally {
            kit.end();
        }
        flush(false);
    }

    private void hintLine(double uw, double uh) throws Exception {
        boolean fresh = System.currentTimeMillis() - noteAt < 3500 && !note.isEmpty();
        String t = fresh ? note : !tip.isEmpty() ? tip : (tab == HOLD && held() != null ? "Колесом по миру — размер предмета" : "Мышью по миру — повернуть, колесом — выше и ниже");
        double gap = rx - lx - lw - 8;
        if (!fresh && tip.isEmpty() && tab != HOLD && kit.width(t) + 16 > gap) t = "Мышью по миру — повернуть";
        if (gap < 60) return;
        t = kit.fit(t, (int) gap - 16);
        double w = kit.width(t) + 16, x = (lx + lw + rx - w) / 2;
        kit.box(x, uh - 26, w, 17, 0.92);
        kit.text(t, x + 8, uh - 21, fresh ? GOLD : SOFT);
    }

    private void left(int x, int y, int w, int h) throws Exception {
        kit.panel("Стойка", x, y, w, h);
        int ix = x + 13, iw = w - 26, ty = y + 28;
        for (int i = 0; i < 8; i++) {
            int t = TAB_ORDER[i], bw = (iw - 6) / 4;
            btn(TABS[t], ix + i % 4 * (bw + 2), ty + i / 4 * 17, bw, 16, tab == t ? Kit.PRIMARY : Kit.NORMAL, () -> {
                tab = t;
                focus = "";
                if (t == HEADS && slot > 2) slot = 2;
                if (t == HOLD && m != null) for (int k = 0; k < 3 && (slot > 2 || !m.wear.containsKey(Model.SLOTS[slot])); k++) slot = m.wear.containsKey(Model.SLOTS[k]) || k == 2 ? k : 3;
                if (t == 3 && slot < 2) slot = 3;
                pickColor();
            });
        }
        int cy = ty + 39, ch = y + h - 13 - cy;
        if (m == null) {
            kit.text("Рядом нет стойки.", ix + 2, cy + 6, SOFT);
            kit.text("Поставь новую кнопкой справа.", ix + 2, cy + 18, SOFT);
            return;
        }
        switch (tab) {
            case 0 -> posePage(ix, cy, iw, ch);
            case 1 -> presetPage(ix, cy, iw, ch);
            case 2 -> itemPage(ix, cy, iw, ch);
            case 3 -> colorPage(ix, cy, iw, ch);
            case 4 -> placePage(ix, cy, iw, ch);
            case HEADS -> headPage(ix, cy, iw, ch);
            case HOLD -> holdPage(ix, cy, iw, ch);
            default -> viewPage(ix, cy, iw, ch);
        }
    }

    // ---------- поза ----------

    private void posePage(int x, int y, int w, int h) throws Exception {
        int bw = (w - 2) / 2;
        int[] order = {0, 1, 3, 2, 5, 4}; // правая слева — как видно на фигурке
        for (int i = 0; i < 6; i++) {
            int p = order[i];
            btn(PART_NAMES[p], x + i % 2 * (bw + 2), y + i / 2 * 17, bw, 16, part == p ? Kit.PRIMARY : Kit.NORMAL, () -> part = p);
        }
        int sy = y + 58;
        String[] names = {"Вперёд-назад", "Поворот", "В сторону"};
        int[] cols = {0xFF6470, 0x4CD07D, 0x57A8FF};
        for (int a = 0; a < 3; a++) {
            int ax = a;
            double v = m.pose[part][a];
            kit.text(names[a], x + 1, sy, SOFT);
            String t = Math.round(v) + "°";
            kit.text(t, x + w - 34 - kit.width(t), sy, W);
            btn("−", x + w - 31, sy - 3, 15, 13, Kit.NORMAL, () -> angle(ax, m.pose[part][ax] - fine()));
            btn("+", x + w - 15, sy - 3, 15, 13, Kit.NORMAL, () -> angle(ax, m.pose[part][ax] + fine()));
            slider(x, sy + 12, w, v, -180, 180, cols[a], n -> angle(ax, kit.shift() ? n : Math.round(n / 5) * 5));
            sy += 30;
        }
        kit.text("Ползунок — по 5°, Shift — плавно", x + 1, sy, DIM);
        sy += 13;
        btn("Сбросить часть", x, sy, bw, 16, Kit.NORMAL, () -> {
            m.pose[part] = Poses.ALL[0][part].clone();
            setPart(part);
        });
        btn("Сбросить всё", x + bw + 2, sy, bw, 16, Kit.NORMAL, () -> setPose(Poses.ALL[0]));
        btn("Зеркально: левое ↔ правое", x, sy + 18, w, 16, Kit.NORMAL, () -> setPose(Poses.mirror(m.pose)));
    }

    private double fine() {
        return kit.shift() ? 0.5 : 1;
    }

    private void angle(int axis, double v) {
        m.pose[part][axis] = wrap(v);
        if (v == 180) m.pose[part][axis] = 180;
        setPart(part);
    }

    // ---------- готовые позы ----------

    /** значки поз: ключ — углы */
    private final Map<String, Integer> thumbs = new HashMap<>();

    private int thumb(double[][] p) {
        String key = java.util.Arrays.deepToString(p);
        Integer t = thumbs.get(key);
        if (t == null) {
            if (thumbs.size() > 200) freeThumbs();
            int s = Math.max(1, sc);
            Figure f = Figure.draw(p, 25, 44 * s, 48 * s, -1, null);
            thumbs.put(key, t = kit.texture(f.argb, f.w, f.h, false));
        }
        return t;
    }

    private void freeThumbs() {
        for (int t : thumbs.values()) kit.free(t);
        thumbs.clear();
    }

    private void presetPage(int x, int y, int w, int h) throws Exception {
        field("pose", poseName, "Название своей позы", x, y, w - 66);
        boolean can = !poseName.trim().isEmpty();
        btn("Запомнить", x + w - 64, y, 64, 15, can ? Kit.PRIMARY : Kit.OFF, () -> {
            JsonObject o = op("pose_save");
            o.addProperty("name", poseName.trim());
            flush(true);
            send(o);
            poseName = "";
            focus = "";
        });
        int cols = 4, cw = (w - 8) / cols, rh = 60, top = y + 19, vis = h - 19, n = mine.size() + Poses.ALL.length;
        int max = Math.max(0, (n + cols - 1) / cols * rh - vis);
        scrollPoses = Math.max(0, Math.min(max, scrollPoses));
        kit.clip(x, top, w, vis, sc, dh);
        for (int i = 0; i < n; i++) {
            int cx = x + i % cols * cw, cy = top + i / cols * rh - scrollPoses;
            if (cy + rh < top || cy > top + vis) continue;
            boolean own = i < mine.size();
            String name = own ? (String) mine.get(i)[0] : Poses.NAMES[i - mine.size()];
            double[][] p = own ? (double[][]) mine.get(i)[1] : Poses.ALL[i - mine.size()];
            boolean hot = over(cx, Math.max(cy, top), cw - 2, rh - 2) && uy() < top + vis;
            if (hot) tip = name;
            kit.well(cx, cy, cw - 2, rh - 2, hot || same(p, m.pose));
            kit.image(thumb(p), cx + (cw - 2 - 44) / 2.0, cy + 1, 44, 48, 0xFFFFFFFF);
            caption(name, cx, cy + rh - 11, cw - 2, own ? GOLD : hot ? W : SOFT);
            clipped(cx, cy, cw - 2, rh - 2, top, vis, () -> setPose(p));
            if (own && hot) {
                kit.rect(cx + cw - 13, cy + 2, 9, 9, 0xFFC01530);
                kit.text("×", cx + cw - 11, cy + 2, W);
                clipped(cx + cw - 13, cy + 2, 9, 9, top, vis, () -> {
                    JsonObject o = op("pose_del");
                    o.addProperty("name", name);
                    send(o);
                });
            }
        }
        kit.unclip();
        bar(x + w - 4, top, vis, scrollPoses, max);
    }

    private static boolean same(double[][] a, double[][] b) {
        for (int i = 0; i < 6; i++) for (int k = 0; k < 3; k++) if (Math.abs(a[i][k] - b[i][k]) > 0.06) return false;
        return true;
    }

    /** Область в прокрутке: наружу не нажимается. */
    private void clipped(double x, double y, double w, double h, double top, double vis, Runnable r) {
        double a = Math.max(y, top), b = Math.min(y + h, top + vis);
        if (b > a) area(x, a, w, b - a).press = r;
    }

    private void bar(double x, double y, double h, double off, double max) {
        if (max <= 0) return;
        kit.rect(x, y, 3, h, 0xFF0A1338);
        double s = Math.max(14, h * h / (h + max));
        kit.rect(x, y + (h - s) * off / max, 3, s, 0xFF5C7BE0);
    }

    // ---------- вещи ----------

    private List<Kit.Item> shown;
    private String shownFor = "";

    private List<Kit.Item> list() {
        String key = slot + "|" + search;
        if (shown != null && key.equals(shownFor)) return shown;
        List<Kit.Item> a = new ArrayList<>(), b = new ArrayList<>();
        String q = search.trim().toLowerCase(Locale.ROOT);
        int want = SLOT_WEAR[slot];
        for (Kit.Item i : kit.items()) {
            if (want >= 0 && i.wear != want || !q.isEmpty() && !i.name.toLowerCase(Locale.ROOT).contains(q) && !String.valueOf(i.id).equals(q)) continue;
            // голове — сначала шлемы, руке — сначала предметы, а не блоки
            boolean first = slot == 2 ? i.wear == 0 : slot < 2 && i.id >= 256;
            (first ? a : b).add(i);
        }
        a.addAll(b);
        shownFor = key;
        return shown = a;
    }

    private void itemPage(int x, int y, int w, int h) throws Exception {
        List<double[]> icons = new ArrayList<>();
        int cw = w / 6;
        for (int i = 0; i < 6; i++) {
            int s = i;
            int cx = x + i * cw;
            boolean on = slot == i;
            kit.well(cx + 1, y, cw - 3, 24, on || over(cx, y, cw - 2, 24));
            Model.Wear q = m.wear.get(Model.SLOTS[i]);
            if (q != null) icon(icons, q, cx + (cw - 2 - 16) / 2.0, y + 4);
            area(cx + 1, y, cw - 3, 24).press = () -> {
                slot = s;
                scrollItems = 0;
                pickColor();
            };
        }
        draw(icons, 16);
        Model.Wear now = m.wear.get(Model.SLOTS[slot]);
        kit.text(SLOT_NAMES[slot] + ": ", x + 1, y + 28, SOFT);
        int nx = x + 1 + kit.width(SLOT_NAMES[slot] + ": ");
        kit.text(kit.fit(now == null ? "пусто" : title(now), x + w - nx), nx, y + 28, now == null ? DIM : W);
        int by = y + 39, bw = (w - 4) / 3;
        btn("Из руки", x, by, bw, 15, Kit.NORMAL, () -> {
            JsonObject o = op("hand");
            o.addProperty("slot", Model.SLOTS[slot]);
            flush(true);
            send(o);
        });
        btn("Блеск", x + bw + 2, by, bw, 15, now == null ? Kit.OFF : now.glint ? Kit.PRIMARY : Kit.NORMAL, () -> {
            Model.Wear q = m.wear.get(Model.SLOTS[slot]).copy();
            q.glint = !q.glint;
            setWear(Model.SLOTS[slot], q);
        });
        btn("Убрать", x + 2 * bw + 4, by, bw, 15, now == null ? Kit.OFF : Kit.NORMAL, () -> setWear(Model.SLOTS[slot], null));
        // броня целиком: кожа, кольчуга, железо, золото, алмаз
        int sy = by + 19;
        kit.text("Вся броня:", x + 1, sy + 5, SOFT);
        int[] first = {298, 302, 306, 314, 310};
        icons.clear();
        int ax = x + w - 5 * 22;
        for (int i = 0; i < 5; i++) {
            int base = first[i];
            boolean hot = over(ax + i * 22, sy, 21, 18);
            kit.well(ax + i * 22, sy, 21, 18, hot);
            icons.add(new double[] {base + 1, 0, -1, 0, ax + i * 22 + 2.5, sy + 1});
            area(ax + i * 22, sy, 21, 18).press = () -> {
                for (int k = 0; k < 4; k++) setWear(Model.SLOTS[2 + k], new Model.Wear(base + k, 0));
            };
        }
        draw(icons, 16);
        field("search", search, "Найти предмет…", x, sy + 22, w);
        int top = sy + 41, vis = y + h - top - 12, cols = (w - 6) / 20, rows = Math.max(1, vis / 20);
        vis = rows * 20;
        List<Kit.Item> l = list();
        int max = Math.max(0, (l.size() + cols - 1) / cols - rows);
        scrollItems = Math.max(0, Math.min(max, scrollItems));
        icons.clear();
        Kit.Item hover = null;
        for (int i = 0; i < rows * cols && scrollItems * cols + i < l.size(); i++) {
            Kit.Item it = l.get(scrollItems * cols + i);
            int cx = x + i % cols * 20, cy = top + i / cols * 20;
            boolean hot = over(cx, cy, 19, 19), on = now != null && now.id == it.id && now.damage == it.damage;
            kit.rect(cx, cy, 19, 19, on ? 0xFF2E7BFF : hot ? 0xFF2A3F96 : 0xFF0C1640);
            if (hot) hover = it;
            icons.add(new double[] {it.id, it.damage, -1, 0, cx + 1.5, cy + 1.5});
            area(cx, cy, 19, 19).press = () -> {
                Model.Wear q = new Model.Wear(it.id, it.damage), was = m.wear.get(Model.SLOTS[slot]);
                if (q.dye() && was != null && was.dye()) q.color = was.color;
                if (was != null && slot < 3) q.fit = was.fit;
                setWear(Model.SLOTS[slot], q);
            };
        }
        draw(icons, 16);
        bar(x + w - 4, top, vis, scrollItems, max);
        kit.text(hover != null ? kit.fit(hover.name, w) : l.isEmpty() ? "Ничего не нашлось" : "Предметов: " + l.size(), x + 1, top + vis + 3, hover != null ? W : DIM);
    }

    private String title(Model.Wear w) {
        if (w.head != null) return w.label == null || w.label.isEmpty() ? "Голова" : w.label;
        String any = null;
        for (Kit.Item i : kit.items()) {
            if (i.id != w.id) continue;
            if (i.damage == w.damage) return i.name;
            if (any == null) any = i.name;
        }
        return any == null ? "предмет " + w.id : any;
    }

    private void draw(List<double[]> l, double size) {
        double[] a = new double[l.size() * 6];
        for (int i = 0; i < l.size(); i++) System.arraycopy(l.get(i), 0, a, i * 6, 6);
        kit.drawItems(a, size);
        double[] xy = new double[faces.size() * 2];
        for (int i = 0; i < faces.size(); i++) System.arraycopy(faceAt.get(i), 0, xy, i * 2, 2);
        game.heads(faces.toArray(new String[0]), xy, size);
        faces.clear();
        faceAt.clear();
    }

    /** головы с картинкой этого прохода: их рисует Game */
    private final List<String> faces = new ArrayList<>();
    private final List<double[]> faceAt = new ArrayList<>();

    private void icon(List<double[]> l, Model.Wear q, double x, double y) {
        if (q.head != null) face(q.head, x, y);
        else l.add(new double[] {q.id, q.damage, q.color, q.glint ? 1 : 0, x, y});
    }

    private void face(String hash, double x, double y) {
        faces.add(hash);
        faceAt.add(new double[] {x, y});
    }

    /** Куда: правая рука, левая рука, голова. */
    private void targets(int x, int y, int w) throws Exception {
        int bw = (w - 4) / 3;
        for (int i = 0; i < 3; i++) {
            int s = i;
            btn(SLOT_NAMES[i], x + i * (bw + 2), y, bw, 15, slot == i ? Kit.PRIMARY : Kit.NORMAL, () -> slot = s);
        }
    }

    // ---------- головы с картинкой (/heads) ----------

    private final List<String[]> found = new ArrayList<>();
    private final List<String> cats = new ArrayList<>();
    private String headQ = "", headErr = "Загрузка…", headAsked = "";
    private int headCat = -1, headAt, headPages = 1, headTotal;
    private long headTyped, headSent;

    /** Ответ сервера на запрос списка. */
    void heads(JsonObject o) {
        if (!o.has("r") || o.get("r").isJsonNull() || !o.get("r").getAsString().equals(headAsked)) return; // ответ на прошлый запрос
        found.clear();
        headErr = o.has("err") ? o.get("err").getAsString() : "Ничего не нашлось. Названия английские: cat, apple";
        if (o.has("err")) {
            headSent = System.currentTimeMillis() + 1500; // база грузится — спросить ещё раз
            headAsked = "";
            return;
        }
        headAt = o.get("page").getAsInt();
        headPages = o.get("pages").getAsInt();
        headTotal = o.get("total").getAsInt();
        headAsked = headKey(); // сервер мог поправить номер страницы
        for (JsonElement e : o.getAsJsonArray("heads")) found.add(new String[] {e.getAsJsonArray().get(0).getAsString(), e.getAsJsonArray().get(1).getAsString()});
        cats.clear();
        for (JsonElement e : o.getAsJsonArray("cats")) cats.add(e.getAsString());
    }

    private int headCount;

    private String headKey() {
        return headCount + "|" + headCat + "|" + headAt + "|" + headQ.trim();
    }

    private void askHeads() {
        long now = System.currentTimeMillis();
        if (headKey().equals(headAsked) || now - headTyped < 250 || now - headSent < 150) return;
        headAsked = headKey();
        headSent = now;
        JsonObject o = new JsonObject();
        o.addProperty("r", headAsked);
        o.addProperty("q", headQ.trim());
        if (headCat >= 0) o.addProperty("cat", headCat);
        o.addProperty("page", headAt);
        o.addProperty("n", headCount);
        kit.send("MC189|HeadQ", o.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void headPage(int x, int y, int w, int h) throws Exception {
        targets(x, y, w);
        field("head", headQ, "Найти: cat, apple, chest…", x, y + 18, w);
        btn("‹", x, y + 36, 18, 15, Kit.NORMAL, () -> category(-1));
        btn("›", x + w - 18, y + 36, 18, 15, Kit.NORMAL, () -> category(1));
        String c = headCat < 0 || headCat >= cats.size() ? "Все головы" : cats.get(headCat);
        kit.text(c, x + (w - kit.width(c)) / 2.0, y + 40, W);
        int top = y + 55, cols = 8, cw = w / cols, rows = Math.max(1, (h - 55 - 18) / cw);
        headCount = Math.min(120, cols * rows);
        askHeads();
        Model.Wear now = m.wear.get(Model.SLOTS[slot]);
        for (int i = 0; i < found.size() && i < headCount; i++) {
            String[] f = found.get(i);
            int cx = x + i % cols * cw, cy = top + i / cols * cw;
            boolean hot = over(cx, cy, cw - 1, cw - 1), on = now != null && f[0].equals(now.head);
            kit.rect(cx, cy, cw - 1, cw - 1, on ? 0xFF2E7BFF : hot ? 0xFF2A3F96 : 0xFF0C1640);
            if (hot) tip = f[1];
            face(f[0], cx + (cw - 21) / 2.0, cy + (cw - 21) / 2.0);
            area(cx, cy, cw - 1, cw - 1).press = () -> {
                Model.Wear q = new Model.Wear(397, 3), was = m.wear.get(Model.SLOTS[slot]);
                q.head = f[0];
                q.label = f[1];
                if (was != null) q.fit = was.fit;
                setWear(Model.SLOTS[slot], q);
            };
        }
        draw(new ArrayList<>(), 20);
        if (found.isEmpty()) kit.text(kit.fit(headErr, w), x + 1, top + 4, SOFT);
        int by = y + h - 15;
        btn("‹", x, by, 30, 15, headAt > 0 ? Kit.NORMAL : Kit.OFF, () -> headAt--);
        btn("›", x + w - 30, by, 30, 15, headAt + 1 < headPages ? Kit.NORMAL : Kit.OFF, () -> headAt++);
        String t = (headAt + 1) + " из " + headPages + " · голов: " + headTotal;
        if (kit.width(t) > w - 64) t = (headAt + 1) + " из " + headPages;
        kit.text(t, x + (w - kit.width(t)) / 2.0, by + 4, DIM);
    }

    private void category(int d) {
        int n = cats.size() + 1;
        headCat = (headCat + 1 + d + n) % n - 1;
        headAt = 0;
    }

    // ---------- предмет в руке ----------

    private static final String[] FIT_NAMES = {"Влево — вправо", "Ниже — выше", "Назад — вперёд", "Наклон", "Поворот", "Вращение"};

    /** Предмет выбранной руки; null — нечего двигать. */
    private Model.Wear held() {
        return m == null || slot > 2 ? null : m.wear.get(Model.SLOTS[slot]);
    }

    /** Угол части, которая держит предмет. */
    private double[] holder() {
        return m.pose[slot == 0 ? Figure.RARM : slot == 1 ? Figure.LARM : Figure.HEAD];
    }

    private void setFit(int i, double v) {
        Model.Wear q = held();
        if (q == null) return;
        q = q.copy();
        if (q.fit == null) q.fit = new double[] {0, 0, 0, 0, 0, 0, 1};
        q.fit[i] = i < 3 ? Math.max(-3, Math.min(3, v)) : i == 6 ? Math.max(0.1, Math.min(8, v)) : wrap(v);
        if (i > 2 && i < 6 && v == 180) q.fit[i] = 180;
        putFit(q, q.fit);
    }

    private void putFit(Model.Wear q, double[] f) {
        boolean plain = f == null || f.length == 7 && f[6] == 1;
        for (int i = 0; plain && f != null && i < 6; i++) plain = f[i] == 0;
        q.fit = plain ? null : f;
        setWear(Model.SLOTS[slot], q);
    }

    private void holdPage(int x, int y, int w, int h) throws Exception {
        targets(x, y, w);
        Model.Wear q = held();
        int hw = (w - 2) / 2;
        if (q == null) {
            kit.text(slot == 2 ? "На голове пусто." : "В этой руке пусто.", x + 1, y + 24, SOFT);
            btn("Выбрать вещь", x, y + 36, hw, 16, Kit.PRIMARY, () -> tab = 2);
            btn("Выбрать голову", x + hw + 2, y + 36, hw, 16, Kit.PRIMARY, () -> tab = HEADS);
            return;
        }
        if (slot == 2) for (Kit.Item i : kit.items()) if (i.id == q.id && i.wear == 0) {
            kit.text("Шлем на голове не сдвинуть.", x + 1, y + 24, SOFT);
            kit.text("Двигаются головы и блоки.", x + 1, y + 36, SOFT);
            return;
        }
        double[] f = q.fit == null ? new double[] {0, 0, 0, 0, 0, 0, 1} : q.fit;
        int ry = y + 20;
        boolean sh = kit.shift();
        row("Размер", String.format(Locale.ROOT, "×%.2f", f[6]), x, ry, w, Math.log(f[6]) / Math.log(2), -3, 3, GOLD, v -> {
            double z = Math.pow(2, v);
            setFit(6, sh ? z : Math.abs(v) < 0.08 ? 1 : Math.round(z * 20) / 20.0);
        }, d -> setFit(6, f[6] + d * (sh ? 0.01 : 0.1)));
        int[] cols = {0xFF6470, 0x4CD07D, 0x57A8FF};
        for (int i = 0; i < 6; i++) {
            int a = i;
            ry += 23;
            if (i < 3) row(FIT_NAMES[i], String.format(Locale.ROOT, "%.2f", f[i]), x, ry, w, f[i], -2, 2, cols[i], v -> setFit(a, sh ? v : Math.round(v * 20) / 20.0), d -> setFit(a, f[a] + d * (sh ? 0.01 : 0.05)));
            else row(FIT_NAMES[i], Math.round(f[i]) + "°", x, ry, w, f[i], -180, 180, cols[i - 3], v -> setFit(a, sh ? v : Math.round(v / 5) * 5), d -> setFit(a, f[a] + d * (sh ? 1 : 5)));
        }
        ry += 25;
        toggle(slot == 2 ? "Не двигать вместе с головой" : "Не двигать вместе с рукой", x, ry, w, f.length == 10, () -> {
            Model.Wear n = held().copy();
            double[] g = java.util.Arrays.copyOf(f, f.length == 10 ? 7 : 10);
            if (g.length == 10) System.arraycopy(holder(), 0, g, 7, 3);
            putFit(n, g);
        });
        ry += 17;
        btn("Как было", x, ry, hw, 15, q.fit == null ? Kit.OFF : Kit.NORMAL, () -> putFit(held().copy(), null));
        Model.Wear other = slot == 2 ? null : m.wear.get(Model.SLOTS[1 - slot]);
        btn("Как в другой руке", x + hw + 2, ry, hw, 15, other == null ? Kit.OFF : Kit.NORMAL, () -> putFit(held().copy(), other.fit == null ? null : java.util.Arrays.copyOf(other.fit, 7)));
    }

    /** Строка: название, число, «−», «+» и ползунок под ними. */
    private void row(String name, String val, int x, int y, int w, double v, double a, double b, int col, Consumer<Double> set, Consumer<Integer> step) throws Exception {
        kit.text(name, x + 1, y, SOFT);
        kit.text(val, x + w - 34 - kit.width(val), y, W);
        btn("−", x + w - 31, y - 2, 15, 12, Kit.NORMAL, () -> step.accept(-1));
        btn("+", x + w - 15, y - 2, 15, 12, Kit.NORMAL, () -> step.accept(1));
        slider(x, y + 10, w, v, a, b, col, set);
    }

    // ---------- цвет ----------

    static int hsv(double h, double s, double v) {
        double f = (h % 1 + 1) % 1 * 6, c = v * s, x = c * (1 - Math.abs(f % 2 - 1)), b = v - c;
        double[] q = switch ((int) f) {
            case 0 -> new double[] {c, x, 0};
            case 1 -> new double[] {x, c, 0};
            case 2 -> new double[] {0, c, x};
            case 3 -> new double[] {0, x, c};
            case 4 -> new double[] {x, 0, c};
            default -> new double[] {c, 0, x};
        };
        return (int) Math.round((q[0] + b) * 255) << 16 | (int) Math.round((q[1] + b) * 255) << 8 | (int) Math.round((q[2] + b) * 255);
    }

    private int rgb() {
        return hsv(hue, sat, val);
    }

    private void setHsv(int c) {
        double r = (c >> 16 & 255) / 255.0, g = (c >> 8 & 255) / 255.0, b = (c & 255) / 255.0, max = Math.max(r, Math.max(g, b)), d = max - Math.min(r, Math.min(g, b));
        if (d > 0) hue = (max == r ? ((g - b) / d + 6) % 6 : max == g ? (b - r) / d + 2 : (r - g) / d + 4) / 6; // у серого оттенок прежний
        sat = max == 0 ? 0 : d / max;
        val = max;
    }

    /** Покрасить выбранную часть (или всю кожаную броню). */
    private void paint(int c) {
        for (int i = 2; i < 6; i++) {
            if (!allArmor && i != slot) continue;
            Model.Wear w = m.wear.get(Model.SLOTS[i]);
            if (w == null || !w.dye()) continue;
            Model.Wear q = w.copy();
            q.color = c;
            setWear(Model.SLOTS[i], q);
        }
        if (!focus.equals("hex")) hexText = c < 0 ? "" : String.format("%06X", c);
    }

    private void colorPage(int x, int y, int w, int h) throws Exception {
        List<double[]> icons = new ArrayList<>();
        int cw = w / 4;
        boolean any = false;
        for (int i = 2; i < 6; i++) {
            int s = i, cx = x + (i - 2) * cw;
            Model.Wear q = m.wear.get(Model.SLOTS[i]);
            boolean dye = q != null && q.dye();
            any |= dye;
            kit.well(cx + 1, y, cw - 3, 24, dye && (allArmor || slot == i) || over(cx, y, cw - 2, 24));
            if (q != null) icon(icons, q, cx + (cw - 2 - 16) / 2.0, y + 4);
            if (dye) kit.rect(cx + 3, y + 20, cw - 7, 2, 0xFF000000 | (q.color >= 0 ? q.color : 0xA06540));
            area(cx + 1, y, cw - 3, 24).press = () -> {
                slot = s;
                allArmor = false;
                pickColor();
            };
        }
        draw(icons, 16);
        toggle("Красить всю броню сразу", x, y + 27, w, allArmor, () -> allArmor = !allArmor);
        int py = y + 45;
        if (!any) {
            kit.text("Красится только кожаная броня.", x + 1, py + 2, SOFT);
            btn("Надеть кожаную", x, py + 14, w, 16, Kit.PRIMARY, () -> {
                for (int k = 0; k < 4; k++) setWear(Model.SLOTS[2 + k], new Model.Wear(298 + k, 0));
            });
            return;
        }
        int ph = Math.max(50, Math.min(92, h - 45 - 78)), pw = w - 20;
        int pure = 0xFF000000 | hsv(hue, 1, 1);
        kit.rect(x, py, pw, ph, 0xFF050A24);
        kit.quad(x + 1, py + 1, pw - 2, ph - 2, 0xFFFFFFFF, pure, pure, 0xFFFFFFFF);
        kit.quad(x + 1, py + 1, pw - 2, ph - 2, 0, 0, 0xFF000000, 0xFF000000);
        double qx = x + 1 + (pw - 2) * sat, qy = py + 1 + (ph - 2) * (1 - val);
        kit.rect(qx - 4, qy - 1.5, 8, 3, 0xFF000000);
        kit.rect(qx - 1.5, qy - 4, 3, 8, 0xFF000000);
        kit.rect(qx - 3, qy - 0.5, 6, 1, 0xFFFFFFFF);
        kit.rect(qx - 0.5, qy - 3, 1, 6, 0xFFFFFFFF);
        area(x, py, pw, ph).pull = (ux, uy) -> {
            sat = Math.max(0, Math.min(1, (ux - x - 1) / (pw - 2)));
            val = Math.max(0, Math.min(1, 1 - (uy - py - 1) / (ph - 2)));
            paint(rgb());
        };
        int hx = x + w - 15;
        kit.rect(hx - 1, py, 15, ph, 0xFF050A24);
        for (int i = 0; i < 6; i++) {
            int a = 0xFF000000 | hsv(i / 6.0, 1, 1), b = 0xFF000000 | hsv((i + 1) / 6.0, 1, 1);
            kit.quad(hx, py + 1 + (ph - 2) * i / 6.0, 13, (ph - 2) / 6.0, a, a, b, b);
        }
        double hy = py + 1 + (ph - 2) * hue;
        kit.rect(hx - 2, hy - 1.5, 17, 3, 0xFF000000);
        kit.rect(hx - 1, hy - 0.5, 15, 1, 0xFFFFFFFF);
        area(hx - 2, py, 17, ph).pull = (ux, uy) -> {
            hue = Math.max(0, Math.min(0.9999, (uy - py - 1) / (ph - 2)));
            if (sat < 0.02) sat = 1; // из серого оттенком не выйти
            if (val < 0.02) val = 1;
            paint(rgb());
        };
        int fy = py + ph + 4;
        kit.rect(x, fy, 24, 15, 0xFF050A24);
        kit.rect(x + 1, fy + 1, 22, 13, 0xFF000000 | rgb());
        kit.text("#", x + 29, fy + 4, SOFT);
        field("hex", hexText, "RRGGBB", x + 36, fy, 62);
        btn("Без краски", x + w - 72, fy, 72, 15, Kit.NORMAL, () -> paint(-1));
        int sy = fy + 19, sw = (w - 2) / 8;
        for (int i = 0; i < 24; i++) {
            boolean last = i >= 16;
            if (last && i - 16 >= recent.size()) break;
            int c = last ? recent.get(i - 16) : DYES[i], cx = x + 1 + i % 8 * sw, cy = sy + i / 8 * 15 + (last ? 11 : 0);
            kit.rect(cx, cy, sw - 2, 13, over(cx, cy, sw - 2, 13) ? 0xFFFFFFFF : 0xFF050A24);
            kit.rect(cx + 1, cy + 1, sw - 4, 11, 0xFF000000 | c);
            area(cx, cy, sw - 2, 13).press = () -> {
                setHsv(c);
                paint(c);
            };
        }
        if (!recent.isEmpty()) kit.text("Недавние", x + 1, sy + 31, DIM);
    }

    /** Цвет выбран (отпустили мышь, Enter) — в недавние. */
    private void keepColor() {
        int c = rgb();
        for (int d : DYES) if (d == c) return;
        recent.remove((Integer) c);
        recent.add(0, c);
        while (recent.size() > 8) recent.remove(8);
        StringBuilder s = new StringBuilder();
        for (int r : recent) s.append(String.format("%06X\n", r));
        try {
            Files.write(new File(kit.dir(), "colors.txt").toPath(), s.toString().getBytes(StandardCharsets.US_ASCII));
        } catch (java.io.IOException ignored) {
        }
    }

    private void readRecent() {
        try {
            File f = new File(kit.dir(), "colors.txt");
            if (f.isFile()) for (String l : Files.readAllLines(f.toPath())) if (l.matches("[0-9A-F]{6}") && recent.size() < 8) recent.add(Integer.parseInt(l, 16));
        } catch (java.io.IOException ignored) {
        }
    }

    // ---------- место ----------

    private static final double[] STEPS = {0.01, 0.1, 0.5, 1};

    private void placePage(int x, int y, int w, int h) throws Exception {
        kit.text("Шаг", x + 1, y + 4, SOFT);
        int bw = (w - 34) / 4;
        for (int i = 0; i < 4; i++) {
            int s = i;
            btn(STEPS[i] == 1 ? "1" : String.valueOf(STEPS[i]), x + 30 + i * (bw + 1), y, bw, 15, step == i ? Kit.PRIMARY : Kit.NORMAL, () -> step = s);
        }
        String[] keys = {"x", "y", "z"}, names = {"Запад — восток", "Ниже — выше", "Север — юг"};
        int ry = y + 22;
        for (int i = 0; i < 3; i++) {
            String k = keys[i];
            double v = i == 0 ? m.x : i == 1 ? m.y : m.z;
            kit.text(names[i], x + 1, ry + 4, SOFT);
            String t = String.format(Locale.ROOT, "%.2f", v);
            kit.text(t, x + w - 48 - kit.width(t), ry + 4, W);
            btn("−", x + w - 44, ry, 21, 15, Kit.NORMAL, () -> setNum(k, get(k) - STEPS[step]));
            btn("+", x + w - 21, ry, 21, 15, Kit.NORMAL, () -> setNum(k, get(k) + STEPS[step]));
            ry += 18;
        }
        ry += 4;
        kit.text("Поворот", x + 1, ry, SOFT);
        String t = Math.round(m.yaw) + "°";
        kit.text(t, x + w - 2 - kit.width(t), ry, W);
        slider(x, ry + 12, w, m.yaw, -180, 180, 0xFFD65A, n -> setNum("yaw", kit.shift() ? n : Math.round(n / 5) * 5));
        ry += 30;
        int hw = (w - 2) / 2;
        btn("−45°", x, ry, hw, 15, Kit.NORMAL, () -> setNum("yaw", wrap(m.yaw - 45)));
        btn("+45°", x + hw + 2, ry, hw, 15, Kit.NORMAL, () -> setNum("yaw", wrap(m.yaw + 45)));
        btn("Лицом ко мне", x, ry + 17, hw, 15, Kit.NORMAL, () -> ask("face"));
        btn("Сюда, где я", x + hw + 2, ry + 17, hw, 15, Kit.NORMAL, () -> ask("here"));
        btn("В центр блока", x, ry + 34, hw, 15, Kit.NORMAL, () -> ask("center"));
        btn("На землю", x + hw + 2, ry + 34, hw, 15, Kit.NORMAL, () -> ask("ground"));
        kit.text("Стрелки, PgUp, PgDn — двигать", x + 1, ry + 54, DIM);
    }

    private double get(String k) {
        return k.equals("x") ? m.x : k.equals("y") ? m.y : k.equals("z") ? m.z : m.yaw;
    }

    // ---------- вид ----------

    private void viewPage(int x, int y, int w, int h) throws Exception {
        kit.text("Имя над стойкой", x + 1, y, SOFT);
        field("name", m.name, "Без имени", x, y + 11, w);
        int[] cols = {0, 0xAA, 0xAA00, 0xAAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA, 0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};
        double cw = w / 16.0;
        for (int i = 0; i < 16; i++) {
            String code = "&" + Integer.toHexString(i);
            double cx = x + i * cw;
            kit.rect(cx, y + 29, cw - 1, 10, over(cx, y + 29, cw - 1, 10) ? 0xFFFFFFFF : 0xFF050A24);
            kit.rect(cx + 1, y + 30, cw - 3, 8, 0xFF000000 | cols[i]);
            area(cx, y + 29, cw - 1, 10).press = () -> {
                if (m.name.length() + 2 <= 64) name(m.name + code);
                focus = "name";
            };
        }
        int ty = y + 45;
        ty = flag("Показывать имя", "show_name", x, ty, w);
        ty = flag("Руки", "arms", x, ty, w);
        ty = flag("Подставка", "base", x, ty, w);
        ty = flag("Маленькая", "small", x, ty, w);
        ty = flag("Сама невидима, вещи видны", "invisible", x, ty, w);
        ty = flag("Падает, если под ней пусто", "gravity", x, ty, w);
        flag("Не мешает ходить и нажимать", "marker", x, ty, w);
        if (m.flags.get("marker")) kit.text("Открывай её через /stand", x + 1, ty + 18, GOLD);
    }

    private int flag(String t, String k, int x, int y, int w) throws Exception {
        toggle(t, x, y, w, m.flags.get(k), () -> setFlag(k, !m.flags.get(k)));
        return y + 17;
    }

    private void name(String s) {
        m.name = s;
        pending.addProperty("name", s);
        if (!s.isEmpty() && !m.flags.get("show_name")) setFlag("show_name", true); // набрал имя — показать его
    }

    // ---------- справа: фигурка и общее ----------

    private int figTex = -1;
    private String figKey = "";
    private Figure fig;

    private int[] colors() {
        int[] c = {0xE9C9A4, 0x4E7BE8, 0xD9B48C, 0xD9B48C, 0x35509E, 0x35509E};
        int[][] at = {{0}, {1, 2, 3}, {4, 5}};
        for (int i = 0; i < 3; i++) {
            Model.Wear w = m.wear.get(Model.SLOTS[2 + i]);
            if (w == null) continue;
            int v = w.dye() ? w.color >= 0 ? w.color : 0xA06540 : w.id <= 305 ? 0x9AA0AA : w.id <= 309 ? 0xDCE0E6 : w.id <= 313 ? 0x4FE3DA : w.id <= 317 ? 0xF5D94A : -1;
            if (v >= 0 && i > 0) for (int p : at[i]) c[p] = v;
        }
        return c;
    }

    private void right(int x, int y, int w, int h) throws Exception {
        kit.panel("Редактор", x, y, w, h);
        int ix = x + 13, iw = w - 26, fh = Math.min(150, h - 28 - 13 - 138), fy = y + 28;
        kit.well(ix, fy, iw, fh, false);
        if (m != null && fh > 40) {
            int tw = (iw - 4) * sc, th = (fh - 4) * sc;
            int hot = tab == 0 ? part : -1;
            int[] cols = colors();
            String key = java.util.Arrays.deepToString(m.pose) + Math.round(view) + hot + java.util.Arrays.toString(cols) + tw + "x" + th;
            if (!key.equals(figKey)) {
                fig = Figure.draw(m.pose, view, tw, th, hot, cols);
                if (figTex >= 0) kit.free(figTex);
                figTex = kit.texture(fig.argb, tw, th, false);
                figKey = key;
            }
            kit.image(figTex, ix + 2, fy + 2, iw - 4, fh - 4, 0xFFFFFFFF);
            area(ix, fy, iw, fh).pull = new Pull() {
                double px = Double.NaN, py;
                int p = -1;

                @Override
                public void to(double ux, double uy) {
                    if (Double.isNaN(px)) { // взяли: часть тела или пустое место
                        int cx = (int) ((ux - ix - 2) * sc), cy = (int) ((uy - fy - 2) * sc);
                        p = cx >= 0 && cy >= 0 && cx < fig.w && cy < fig.h ? fig.part[cy * fig.w + cx] : -1;
                        if (p >= 0) {
                            part = p;
                            tab = 0;
                        }
                    } else if (p < 0) view = wrap(view + (ux - px) * 2);
                    else if (ux != px || uy != py) {
                        // тянем часть: вверх-вниз — вперёд и назад, вбок — в сторону (голову и тело — поворот)
                        double back = Math.cos(Math.toRadians(view)) < 0 ? -1 : 1, limb = p >= 2 ? 1 : 0.6;
                        m.pose[p][0] = wrap(m.pose[p][0] + (uy - py) * 2 * limb);
                        int a = p >= 2 ? 2 : 1;
                        m.pose[p][a] = wrap(m.pose[p][a] - (ux - px) * 2 * limb * back);
                        setPart(p);
                    }
                    px = ux;
                    py = uy;
                }
            };
            kit.text("Тяни за руки и ноги", ix + 4, fy + fh - 11, DIM);
        }
        int by = fy + fh + 4, bw = (iw - 2) / 2;
        btn("Отменить", ix, by, bw, 15, undo ? Kit.NORMAL : Kit.OFF, () -> ask("undo"));
        btn("Вернуть", ix + bw + 2, by, bw, 15, redo ? Kit.NORMAL : Kit.OFF, () -> ask("redo"));
        int on = m == null ? Kit.OFF : Kit.NORMAL;
        btn("Копировать", ix, by + 17, iw, 15, on, () -> {
            copied = copy(m);
            say("Скопировано: поза, вещи и вид");
        });
        int past = m == null || copied == null ? Kit.OFF : Kit.NORMAL;
        btn("Вставить", ix, by + 34, bw, 15, past, () -> {
            setPose(copied.pose);
            pasteWear();
            for (String f : Model.FLAGS) if (!f.equals("show_name")) setFlag(f, copied.flags.get(f));
        });
        btn("Вещи", ix + bw + 2, by + 34, bw, 15, past, this::pasteWear);
        btn("Ещё такая же", ix, by + 51, iw, 15, on, () -> ask("dup"));
        btn("Новая стойка", ix, by + 68, iw, 15, Kit.PRIMARY, () -> ask("create"));
        boolean sure = System.currentTimeMillis() - deleteAt < 3000;
        btn(sure ? "Точно удалить?" : "Удалить", ix, by + 85, iw, 15, m == null ? Kit.OFF : sure ? Kit.DANGER : Kit.NORMAL, () -> {
            if (System.currentTimeMillis() - deleteAt < 3000) {
                deleteAt = 0;
                ask("delete");
            } else deleteAt = System.currentTimeMillis();
        });
        int ny = by + 104;
        int style = near.size() > (m == null ? 0 : 1) ? Kit.NORMAL : Kit.OFF;
        btn("‹", ix, ny, 18, 15, style, () -> other(-1));
        btn("›", ix + iw - 18, ny, 18, 15, style, () -> other(1));
        String t = kit.fit(m == null ? "не выбрана" : "№ " + id, iw - 40);
        kit.text(t, ix + (iw - kit.width(t)) / 2.0, ny + 4, SOFT);
        btn("Готово", ix, ny + 18, iw, 16, Kit.PRIMARY, () -> kit.close(this));
    }

    private static Model copy(Model m) {
        Model c = new Model();
        c.pose = Figure.copy(m.pose);
        for (Map.Entry<String, Model.Wear> e : m.wear.entrySet()) c.wear.put(e.getKey(), e.getValue().copy());
        c.flags.putAll(m.flags);
        return c;
    }

    private void pasteWear() {
        for (String s : Model.SLOTS) {
            Model.Wear q = copied.wear.get(s);
            if (q != null || m.wear.containsKey(s)) setWear(s, q == null ? null : q.copy());
        }
    }

    /** Другая стойка рядом. */
    private void other(int d) {
        int at = -1;
        for (int i = 0; i < near.size(); i++) if ((Integer) near.get(i)[0] == id) at = i;
        if (near.isEmpty()) return;
        flush(true);
        JsonObject o = op("pick");
        o.addProperty("id", (Integer) near.get(((at + d) % near.size() + near.size()) % near.size())[0]);
        send(o);
    }

    // ---------- ввод ----------

    @Override
    public void click(int x, int y, int btn) {
        if (btn != 0) return;
        mx = x;
        my = y;
        gesture++;
        for (int i = areas.size() - 1; i >= 0; i--) {
            Area a = areas.get(i);
            if (!over(a.x, a.y, a.w, a.h)) continue;
            if (!focus.isEmpty()) focus = "";
            if (a.press != null) a.press.run();
            else {
                drag = a.pull;
                drag.to(ux(), uy());
            }
            return;
        }
        focus = "";
        if (m != null && world()) {
            double from = ux(), yaw = m.yaw;
            drag = (ux, uy) -> setNum("yaw", wrap(Math.round((yaw + (ux - from) * 1.5) / (kit.shift() ? 1 : 5)) * (kit.shift() ? 1 : 5)));
        }
    }

    /** Мышь над миром, а не над панелью. */
    private boolean world() {
        return ux() > lx + lw + 2 && ux() < rx - 2;
    }

    @Override
    public void drag(int x, int y) {
        mx = x;
        my = y;
        if (drag != null && m != null) drag.to(ux(), uy());
    }

    @Override
    public void release(int x, int y) {
        if (drag == null) return;
        drag = null;
        flush(true);
        if (tab == 3 && m != null && over(lx, 70, lw, ph)) keepColor();
    }

    @Override
    public void wheel(int x, int y, int d) {
        mx = x;
        my = y;
        int s = d > 0 ? -1 : 1;
        if (world()) {
            if (tab == HOLD && held() != null) {
                double z = held().fit == null ? 1 : held().fit[6];
                setFit(6, z + (s < 0 ? 1 : -1) * (kit.shift() ? 0.01 : Math.max(0.05, Math.round(z) * 0.1)));
            } else if (m != null) setNum("y", m.y - s * (kit.shift() ? 0.01 : 0.05));
        } else if (ux() < lx + lw) {
            if (tab == 1) scrollPoses += s * 30;
            else if (tab == 2) scrollItems += s;
            else if (tab == HEADS) headAt = Math.max(0, Math.min(headPages - 1, headAt + s));
            else if (tab == 0 && m != null) view = wrap(view + s * 15);
        } else view = wrap(view + s * 15);
    }

    @Override
    public void key(char c, int code) {
        if (code == 1) { // Esc: сначала из поля, потом из окна
            if (focus.isEmpty()) kit.close(this);
            focus = "";
            return;
        }
        if (focus.isEmpty()) {
            hotkey(code);
            return;
        }
        boolean enter = code == 28 || code == 156;
        String t = switch (focus) {
            case "name" -> m == null ? "" : m.name;
            case "search" -> search;
            case "head" -> headQ;
            case "pose" -> poseName;
            default -> hexText;
        };
        String was = t;
        int max = focus.equals("name") ? 64 : focus.equals("hex") ? 7 : 24;
        if (code == 14) t = kit.ctrl() || t.isEmpty() ? "" : t.substring(0, t.length() - 1);
        else if (code == 47 && kit.ctrl()) t = t + kit.clipboard().replaceAll("[\\p{Cntrl}§]", "");
        else if (c >= ' ' && c != 127 && c != '§' && !kit.ctrl()) t += c;
        if (focus.equals("hex")) {
            t = t.toUpperCase(Locale.ROOT).replaceAll("[^0-9A-F]", "");
            max = 6;
        }
        if (t.length() > max) t = t.substring(0, max);
        if (!t.equals(was)) switch (focus) {
            case "name" -> {
                if (m != null) name(t);
            }
            case "search" -> {
                search = t;
                scrollItems = 0;
            }
            case "head" -> {
                headQ = t;
                headAt = 0;
                headTyped = System.currentTimeMillis();
            }
            case "pose" -> poseName = t;
            default -> {
                hexText = t;
                if (t.length() == 6 && m != null) {
                    int v = Integer.parseInt(t, 16);
                    setHsv(v);
                    paint(v);
                }
            }
        }
        if (enter) {
            if (focus.equals("hex") && hexText.length() == 6) keepColor();
            focus = "";
            gesture++;
        }
    }

    private void hotkey(int code) {
        if (kit.ctrl()) {
            if (code == 44 && undo) ask("undo"); // Ctrl+Z
            else if (code == 21 && redo) ask("redo"); // Ctrl+Y
            return;
        }
        if (m == null) return;
        double s = STEPS[step];
        gesture++;
        switch (code) {
            case 200 -> setNum("z", m.z - s);
            case 208 -> setNum("z", m.z + s);
            case 203 -> setNum("x", m.x - s);
            case 205 -> setNum("x", m.x + s);
            case 201 -> setNum("y", m.y + s);
            case 209 -> setNum("y", m.y - s);
            case 211 -> {
                if (System.currentTimeMillis() - deleteAt < 3000) {
                    deleteAt = 0;
                    ask("delete");
                } else deleteAt = System.currentTimeMillis();
            }
            default -> { }
        }
    }

    @Override
    public void close() {
        flush(true);
        drag = null;
        focus = "";
    }

    /** Модуль выгружают — вернуть видеопамять. */
    void free() {
        freeThumbs();
        if (figTex >= 0) kit.free(figTex);
        figTex = -1;
        figKey = "";
    }
}
