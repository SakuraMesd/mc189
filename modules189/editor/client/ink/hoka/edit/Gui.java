package ink.hoka.edit;

import mc189.loader.Kit;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Детали окна редактора. Области нажатия собираются при рисовании: что видно, то и нажимается; верхняя — последняя. */
final class Gui {
    static final int W = 0xFFFFFF, SOFT = 0xB9CCFF, DIM = 0x7F95CF, GOLD = 0xFFD65A;

    interface Pull {
        void to(double x, double y);
    }

    static final class Area {
        double x, y, w, h;
        Runnable press, alt;
        Pull pull;
        Consumer<Integer> wheel;
        /** не забирать курсор из поля */
        boolean keep;
    }

    final Kit kit;
    final List<Area> areas = new ArrayList<>();
    double mx, my;
    int sc = 2, windowH = 720;
    Pull drag;
    String tip = "";
    /** куда идёт ввод: ключ поля; "" — никуда */
    String focus = "";
    private String typed = "";
    private Consumer<String> typing;
    private int typeMax = 64;
    private String typeOk = "";
    /** видимая часть прокрутки: вне её ничего не нажать */
    private double clipTop = -1e9, clipBottom = 1e9;

    Gui(Kit k) {
        kit = k;
    }

    void begin() {
        areas.clear();
        tip = "";
        noClip();
    }

    Area area(double x, double y, double w, double h) {
        Area a = new Area();
        double top = Math.max(y, clipTop), bottom = Math.min(y + h, clipBottom);
        a.x = x;
        a.y = top;
        a.w = w;
        a.h = Math.max(0, bottom - top);
        areas.add(a);
        return a;
    }

    boolean over(double x, double y, double w, double h) {
        return mx >= x && mx < x + w && my >= Math.max(y, clipTop) && my < Math.min(y + h, clipBottom);
    }

    boolean visible(double y, double h) {
        return y + h > clipTop && y < clipBottom;
    }

    void clip(double x, double y, double w, double h) {
        flush();
        clipTop = y;
        clipBottom = y + h;
        kit.clip(x, y, w, h, sc, windowH);
    }

    void noClip() {
        flush();
        clipTop = -1e9;
        clipBottom = 1e9;
        kit.unclip();
    }

    // ---------- кнопки ----------

    void btn(String t, double x, double y, double w, double h, int style, Runnable r) throws Exception {
        kit.button(t, (int) x, (int) y, (int) w, (int) h, style, drag == null && over(x, y, w, h));
        if (style != Kit.OFF) area(x, y, w, h).press = r;
    }

    /** Несколько вариантов в ряд. */
    void choice(String label, double x, double y, double w, String now, String[] keys, String[] names, Consumer<String> set) throws Exception {
        double lw = label.isEmpty() ? 0 : 58;
        if (lw > 0) kit.text(kit.fit(label, (int) lw - 2), x, y + 3, SOFT);
        // длинному названию — больше места
        double all = 0, at = x + lw;
        for (String n : names) all += kit.width(n) + 8;
        for (int i = 0; i < keys.length; i++) {
            String k = keys[i];
            double bw = (w - lw) * (kit.width(names[i]) + 8) / all;
            btn(names[i], at, y, bw - 1, 13, k.equals(now) ? Kit.PRIMARY : Kit.NORMAL, () -> set.accept(k));
            at += bw;
        }
    }

    void toggle(String t, double x, double y, double w, boolean on, Runnable r) throws Exception {
        kit.well(x, y + 1, 20, 10, over(x, y, w, 12));
        kit.rect(x + 2, y + 3, 16, 6, on ? 0xFF2E7BFF : 0xFF1A2148);
        kit.rect(on ? x + 12 : x + 2, y + 3, 6, 6, on ? 0xFFFFFFFF : 0xFF7F95CF);
        String f = kit.fit(t, (int) w - 24);
        kit.text(f, x + 24, y + 2, on ? W : SOFT);
        if (!f.equals(t) && over(x, y, w, 12)) tip = t;
        area(x, y, w, 12).press = r;
    }

    // ---------- ввод ----------

    static String caret() {
        return System.currentTimeMillis() / 500 % 2 == 0 ? "_" : "";
    }

    /** Начать ввод в поле; set получает текст при каждой правке. */
    void type(String key, String from, int max, String allowed, Consumer<String> set) {
        focus = key;
        typed = from;
        typeMax = max;
        typeOk = allowed;
        typing = set;
    }

    void blur() {
        focus = "";
        typing = null;
    }

    /** Дописать в поле, где курсор. */
    void insert(String t) {
        if (typing == null || typed.length() + t.length() > typeMax) return;
        typed += t;
        typing.accept(typed);
    }

    void field(String key, String v, String hint, double x, double y, double w, int max, Consumer<String> set) throws Exception {
        boolean f = focus.equals(key);
        kit.well(x, y, w, 14, f);
        String t = f ? typed : v;
        while (kit.width(t) > w - 12 && !t.isEmpty()) t = t.substring(1);
        if (v.isEmpty() && !f) kit.text(kit.fit(hint, (int) w - 8), x + 4, y + 3, DIM);
        else kit.text(t + (f ? caret() : ""), x + 4, y + 3, W);
        area(x, y, w, 14).press = () -> type(key, v, max, "", set);
    }

    /** Клавиша в поле: true — забрали. */
    boolean key(char c, int code) {
        if (typing == null || focus.isEmpty()) return false;
        if (code == 1 || code == 28 || code == 156) {
            blur();
            return true;
        }
        String was = typed;
        if (code == 14) typed = kit.ctrl() || typed.isEmpty() ? "" : typed.substring(0, typed.length() - 1);
        else if (code == 47 && kit.ctrl()) typed += kit.clipboard().replaceAll("\\p{Cntrl}", "");
        else if (c >= ' ' && c != 127 && !kit.ctrl()) typed += c == ',' && !typeOk.isEmpty() ? '.' : c;
        else return true;
        if (!typeOk.isEmpty()) typed = typed.chars().filter(q -> typeOk.indexOf(q) >= 0).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        if (typed.length() > typeMax) typed = typed.substring(0, typeMax);
        if (!typed.equals(was)) typing.accept(typed);
        return true;
    }

    /** Прокрутка: ползунок справа. */
    void bar(double x, double y, double h, double at, double max) {
        if (max <= 0) return;
        kit.rect(x, y, 3, h, 0xFF0A1338);
        double s = Math.max(12, h * h / (h + max));
        kit.rect(x, y + (h - s) * at / max, 3, s, 0xFF5C7BE0);
    }

    // ---------- числа и блоки ----------

    static String show(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(Math.round(v * 100) / 100.0);
    }

    /** Число: ползунок, колесо — на шаг, правая кнопка — написать. Занимает 21 по высоте. */
    void num(String key, Opt o, double x, double y, double w) throws Exception {
        boolean f = focus.equals(key);
        String v = f ? typed + caret() : show(o.v);
        int vw = kit.width(v);
        kit.text(kit.fit(o.name, (int) w - vw - 6), x, y, SOFT);
        kit.text(v, x + w - vw, y, f ? GOLD : W);
        kit.well(x, y + 10, w, 7, over(x, y, w, 20));
        double k = o.max > o.min ? (o.v - o.min) / (o.max - o.min) : 0;
        // у больших пределов мелкие значения удобнее: ползунок по корню
        boolean root = o.min >= 0 && o.max - o.min > 60;
        if (root) k = Math.sqrt(k);
        kit.rect(x + 1, y + 11, (w - 2) * k, 5, 0xFF2E7BFF);
        kit.rect(x + (w - 3) * k, y + 10, 3, 7, 0xFFFFFFFF);
        if (over(x, y, w, 20)) tip = o.tip.isEmpty() ? "Колесо — на шаг, правая кнопка — написать число" : o.tip;
        Area a = area(x, y, w, 20);
        a.pull = (px, py) -> {
            double q = Math.max(0, Math.min(1, (px - x) / w));
            o.num(o.min + (root ? q * q : q) * (o.max - o.min));
        };
        a.wheel = d -> o.num(o.v + d * o.step);
        a.alt = () -> type(key, show(o.v), 10, "0123456789.-", s -> {
            try {
                o.num(Double.parseDouble(s));
            } catch (NumberFormatException e) { /* ещё пишут */ }
        });
    }

    private final List<double[]> icons = new ArrayList<>();

    void icon(int id, int damage, double x, double y) {
        if (y + 16 > clipTop && y < clipBottom) icons.add(new double[] {id, damage, -1, 0, x, y});
    }

    /** Нарисовать значки, накопленные icon: до снятия прокрутки. */
    void flush() {
        if (icons.isEmpty()) return;
        double[] l = new double[icons.size() * 6];
        for (int i = 0; i < icons.size(); i++) System.arraycopy(icons.get(i), 0, l, i * 6, 6);
        icons.clear();
        boolean cut = clipBottom < 1e8;
        kit.drawItems(l, 16);
        if (cut) org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_SCISSOR_TEST);
    }

    // ---------- мышь ----------

    /** Нажатие: верхняя область под мышью; true — попали. */
    boolean press(boolean alt) {
        for (int i = areas.size() - 1; i >= 0; i--) {
            Area a = areas.get(i);
            if (a.h <= 0 || mx < a.x || mx >= a.x + a.w || my < a.y || my >= a.y + a.h) continue;
            if (a.press == null && a.pull == null && a.alt == null) continue;
            if (alt) {
                if (a.alt != null) a.alt.run();
                return true;
            }
            if (!focus.isEmpty() && !a.keep) blur();
            if (a.press != null) a.press.run();
            else if (a.pull != null) {
                drag = a.pull;
                drag.to(mx, my);
            }
            return true;
        }
        return false;
    }

    boolean roll(int d) {
        for (int i = areas.size() - 1; i >= 0; i--) {
            Area a = areas.get(i);
            if (a.wheel == null || a.h <= 0 || mx < a.x || mx >= a.x + a.w || my < a.y || my >= a.y + a.h) continue;
            a.wheel.accept(d);
            return true;
        }
        return false;
    }
}
