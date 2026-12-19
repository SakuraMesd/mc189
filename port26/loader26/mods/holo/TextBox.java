package honoka.loader26.mods.holo;

import honoka.loader26.kit.Kit;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Многострочное поле: курсор, выделение мышью и Shift со стрелками, буфер обмена, обернуть выделенное тегом. */
final class TextBox {
    private final Kit kit;
    String text = "";
    int at, from;
    boolean focus;
    private int scroll;
    /** показанные строки: {начало, конец} в тексте */
    private final List<int[]> rows = new ArrayList<>();
    private double bx, by, bw, bh;
    static final int LINE = 10;

    TextBox(Kit k) {
        kit = k;
    }

    void set(String s) {
        if (s.equals(text)) return;
        text = s;
        at = Math.min(at, s.length());
        from = Math.min(from, s.length());
    }

    private void wrap() throws Exception {
        rows.clear();
        int start = 0, space = -1;
        for (int i = 0; i <= text.length(); i++) {
            if (i == text.length() || text.charAt(i) == '\n') {
                rows.add(new int[] {start, i});
                start = i + 1;
                space = -1;
                continue;
            }
            if (text.charAt(i) == ' ') space = i;
            if (kit.width(text.substring(start, i + 1)) > bw - 14 && i > start) {
                int cut = space > start ? space + 1 : i;
                rows.add(new int[] {start, cut});
                start = cut;
                space = -1;
            }
        }
    }

    private int row(int p) {
        for (int i = rows.size() - 1; i >= 0; i--) if (p >= rows.get(i)[0]) return i;
        return 0;
    }

    void draw(double x, double y, double w, double h, String hint) throws Exception {
        bx = x;
        by = y;
        bw = w;
        bh = h;
        kit.well(x, y, w, h, focus);
        wrap();
        int vis = (int) ((h - 6) / LINE), cur = row(at);
        if (focus) scroll = Math.max(cur - vis + 1, Math.min(cur, scroll));
        scroll = Math.max(0, Math.min(scroll, rows.size() - vis));
        if (text.isEmpty() && !focus) kit.text(kit.fit(hint, (int) w - 10), x + 5, y + 4, Gui.DIM);
        int a = Math.min(at, from), b = Math.max(at, from);
        for (int i = 0; i < vis && scroll + i < rows.size(); i++) {
            int[] r = rows.get(scroll + i);
            double ty = y + 4 + i * LINE;
            String s = text.substring(r[0], r[1]);
            if (focus && b > a && b > r[0] && a <= r[1]) {
                int p = Math.max(a, r[0]) - r[0], q = Math.min(b, r[1]) - r[0];
                double x0 = x + 5 + kit.width(s.substring(0, p)), x1 = x + 5 + kit.width(s.substring(0, q));
                kit.rect(x0, ty - 1, Math.max(2, x1 - x0), LINE, 0xFF2E5BFF);
            }
            kit.text(s, x + 5, ty, Gui.W);
            if (focus && scroll + i == cur && System.currentTimeMillis() / 500 % 2 == 0) kit.rect(x + 5 + kit.width(s.substring(0, Math.min(s.length(), at - r[0]))), ty - 1, 1, LINE, 0xFFFFD65A);
        }
    }

    int find(double mx, double my) {
        if (rows.isEmpty()) return 0;
        int[] r = rows.get(Math.max(0, Math.min(rows.size() - 1, scroll + (int) Math.floor((my - by - 4) / LINE))));
        int p = r[0];
        try {
            while (p < r[1] && bx + 5 + kit.width(text.substring(r[0], p)) + kit.width(text.substring(p, p + 1)) / 2.0 < mx) p++;
        } catch (Exception ignored) { // шрифта ещё нет — начало строки
        }
        return p;
    }

    void wheel(int d) {
        scroll = Math.max(0, scroll - d);
    }

    String selected() {
        return text.substring(Math.min(at, from), Math.max(at, from));
    }

    private void put(String s, int max, Consumer<String> set) {
        int a = Math.min(at, from), b = Math.max(at, from);
        if (text.length() - (b - a) + s.length() > max) return;
        text = text.substring(0, a) + s + text.substring(b);
        at = from = a + s.length();
        set.accept(text);
    }

    /** Обернуть выделенное (нет выделения — весь текст) в open…close; close пустой — вставить в место курсора. */
    void tag(String open, String close, int max, Consumer<String> set) {
        if (close.isEmpty()) {
            put(open, max, set);
            return;
        }
        int a = Math.min(at, from), b = Math.max(at, from);
        if (a == b) {
            a = 0;
            b = text.length();
        }
        if (text.length() + open.length() + close.length() > max) return;
        text = text.substring(0, a) + open + text.substring(a, b) + close + text.substring(b);
        from = a + open.length();
        at = b + open.length();
        set.accept(text);
    }

    /** true — клавиша наша. */
    boolean key(char c, int code, int max, Consumer<String> set) {
        boolean sh = kit.shift(), ctrl = kit.ctrl();
        int to = -1, r = row(at);
        switch (code) {
            case 1 -> {
                focus = false;
                return true;
            }
            case 28, 156 -> put("\n", max, set);
            case 14 -> {
                if (at == from && at > 0) from = ctrl ? Math.max(0, text.lastIndexOf(' ', at - 2) + 1) : at - 1;
                put("", max, set);
            }
            case 211 -> {
                if (at == from && at < text.length()) from = at + 1;
                put("", max, set);
            }
            case 203 -> to = at != from && !sh ? Math.min(at, from) : Math.max(0, at - 1);
            case 205 -> to = at != from && !sh ? Math.max(at, from) : Math.min(text.length(), at + 1);
            case 199 -> to = rows.get(r)[0];
            case 207 -> to = rows.get(r)[1];
            case 200, 208 -> {
                int n = r + (code == 200 ? -1 : 1);
                to = n < 0 ? 0 : n >= rows.size() ? text.length() : Math.min(rows.get(n)[1], rows.get(n)[0] + at - rows.get(r)[0]);
            }
            default -> {
                if (ctrl && code == 30) { // A
                    from = 0;
                    at = text.length();
                } else if (ctrl && (code == 46 || code == 45)) { // C, X
                    if (at != from) Clip.text(selected());
                    if (code == 45 && at != from) put("", max, set);
                } else if (ctrl && code == 47) put(kit.clipboard().replace("\r", "").replace('\t', ' ').replaceAll("[\\p{Cntrl}&&[^\n]]", ""), max, set);
                else if (!ctrl && c >= ' ' && c != 127) put(String.valueOf(c), max, set);
                else return false;
            }
        }
        if (to >= 0) {
            at = to;
            if (!sh) from = to;
        }
        return true;
    }
}
