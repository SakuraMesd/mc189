package honoka.loader26.mods.holo;

import honoka.loader26.kit.Kit;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

    void clip(double x, double y, double w, double h) {
        clipTop = y;
        clipBottom = y + h;
        kit.clip(x, y, w, h, sc, windowH);
    }

    void noClip() {
        clipTop = -1e9;
        clipBottom = 1e9;
        kit.unclip();
    }

    // ---------- кнопки ----------

    void btn(String t, double x, double y, double w, double h, int style, Runnable r) throws Exception {
        kit.button(t, (int) x, (int) y, (int) w, (int) h, style, drag == null && over(x, y, w, h));
        if (style != Kit.OFF) area(x, y, w, h).press = r;
    }

    /** Кнопка-значок с подсказкой. */
    void icon(String icon, String hint, double x, double y, double w, double h, boolean on, boolean can, Runnable r) throws Exception {
        boolean hot = over(x, y, w, h);
        kit.button("", (int) x, (int) y, (int) w, (int) h, !can ? Kit.OFF : on ? Kit.PRIMARY : Kit.NORMAL, drag == null && hot);
        Icons.draw(kit, icon, x + (w - 9) / 2, y + (h - 9) / 2, can ? 0xFFFFFFFF : 0xFF54639A);
        if (hot) tip = hint;
        Area a = area(x, y, w, h);
        a.press = can ? r : () -> { };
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

    void icons(double x, double y, double w, String now, String[] keys, String[] pics, String[] hints, Consumer<String> set) throws Exception {
        double bw = w / keys.length;
        for (int i = 0; i < keys.length; i++) {
            String k = keys[i];
            icon(pics[i], hints[i], x + i * bw, y, bw - 1, 14, k.equals(now), true, () -> set.accept(k));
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

    // ---------- числа ----------

    static String num(double v) {
        if (Math.abs(v - Math.rint(v)) < 0.005) return String.valueOf(Math.round(v));
        return String.format(Locale.ROOT, Math.abs(v) < 10 ? "%.2f" : "%.1f", v);
    }

    /** Строка «название — ползунок — число»; по числу можно кликнуть и набрать, колесо над строкой — шаг. Высота 14. */
    void number(String key, String label, double x, double y, double w, double v, double a, double b, double step, Consumer<Double> set) throws Exception {
        double lw = 58, vw = 34, sx = x + lw, sw = w - lw - vw - 4;
        boolean hot = over(x, y, w, 13);
        String f = kit.fit(label, (int) lw - 3);
        kit.text(f, x, y + 3, hot ? W : SOFT);
        if (hot && !f.equals(label)) tip = label;
        kit.well(sx, y + 3, sw, 7, false);
        double k = Math.max(0, Math.min(1, (v - a) / (b - a))), zero = a < 0 ? -a / (b - a) : 0, px = sx + 2 + (sw - 4) * k, pz = sx + 2 + (sw - 4) * zero;
        kit.rect(Math.min(px, pz), y + 5, Math.abs(px - pz), 3, 0xFF4C8DFF);
        kit.rect(px - 2, y + 1, 4, 11, 0xFF050A24);
        kit.rect(px - 1, y + 2, 2, 9, hot ? 0xFFFFFFFF : 0xFFC8DAFF);
        area(sx, y, sw, 13).pull = (ux, uy) -> {
            double q = Math.max(a, Math.min(b, a + (ux - sx - 2) / (sw - 4) * (b - a))), s = kit.shift() ? step / 10 : step;
            set.accept(Math.max(a, Math.min(b, Math.round(q / s) * s)));
        };
        boolean edit = focus.equals("#" + key);
        kit.well(x + w - vw, y, vw, 13, edit);
        kit.text(edit ? typed + caret() : kit.fit(num(v), (int) vw - 4), x + w - vw + 4, y + 3, edit ? GOLD : W);
        area(x + w - vw, y, vw, 13).press = () -> type("#" + key, num(v), 9, "0123456789.-", t -> {
            try {
                set.accept(Double.parseDouble(t)); // руками — и за пределы ползунка
            } catch (NumberFormatException ignored) {
            }
        });
        Area q = area(x, y, lw, 13);
        q.wheel = d -> set.accept(Math.max(a, Math.min(b, v + d * (kit.shift() ? step / 10 : step))));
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

    // ---------- цвет ----------

    /** Шахматка под прозрачное. */
    void checker(double x, double y, double w, double h, double cell) {
        kit.rect(x, y, w, h, 0xFF2A2F45);
        for (int j = 0; j * cell < h; j++)
            for (int i = j & 1; i * cell < w; i += 2) kit.rect(x + i * cell, y + j * cell, Math.min(cell, w - i * cell), Math.min(cell, h - j * cell), 0xFF3A4160);
    }

    void swatch(int argb, double x, double y, double w, double h, boolean on, Runnable r) {
        kit.rect(x, y, w, h, on ? 0xFFFFFFFF : over(x, y, w, h) ? 0xFFB9CCFF : 0xFF050A24);
        if (argb >>> 24 < 255) checker(x + 1, y + 1, w - 2, h - 2, 3);
        kit.rect(x + 1, y + 1, w - 2, h - 2, argb);
        area(x, y, w, h).press = r;
    }

    /** Прокрутка: ползунок справа. */
    void bar(double x, double y, double h, double at, double max) {
        if (max <= 0) return;
        kit.rect(x, y, 3, h, 0xFF0A1338);
        double s = Math.max(12, h * h / (h + max));
        kit.rect(x, y + (h - s) * at / max, 3, s, 0xFF5C7BE0);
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
            if (!focus.isEmpty()) blur();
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
