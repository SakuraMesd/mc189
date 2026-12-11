package mc189.loader;

import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.util.Locale;

/**
 * Окно «Предмет в руке» (/hand, docs/ITEMS-V1.md §13): сдвиг, поворот и размер предмета, который держишь, — отдельно от
 * первого лица, от третьего, в слоте и на земле. Всё видно сразу; «Сохранить всем» — на сервер. Мышью по миру:
 * левая — двигать, правая — крутить, колесо — размер.
 */
final class HandEditor implements Window {
    static final HandEditor INSTANCE = new HandEditor();
    static final String[] TABS = {"В руке", "Со стороны", "В слоте", "На земле"};
    static final int[] SLOT = {Hands.FIRST, Hands.THIRD, Hands.GUI, Hands.GROUND};
    static final String[] AXIS = {"X", "Y", "Z"};
    static final int PW = 190, PH = 316, ROW = 14;
    /** строки: {число (0..2 поворот, 3..5 сдвиг, 6..8 размер, 9 — общий размер), y} */
    static final int[][] ROWS = {{3, 80}, {4, 94}, {5, 108}, {0, 138}, {1, 152}, {2, 166}, {9, 196}, {6, 210}, {7, 224}, {8, 238}};
    static float[] clip;

    String loc, title = "", note = "";
    long noteAt;
    boolean gun;
    /** сейчас; при открытии (или после сохранения); у самой модели */
    float[][] cur, start, own;
    int tab, w = 1, h = 1, sc = 2, view;
    /** что тянут: номер строки, −2 — двигать по миру, −3 — крутить, −1 — ничего */
    int drag = -1;
    int lx, ly, focus = -1;
    String typed = "";

    static void open() {
        try {
            String l = (String) Hands.m("held").invoke(null);
            if (l == null) {
                Notices.add("warn", "Возьми предмет", "Держи в руке предмет, который хочешь настроить.");
                return;
            }
            HandEditor e = INSTANCE;
            if (Screens.current == e) Screens.close(e);
            e.load(l, (String) Hands.m("title").invoke(null), (Integer) Hands.m("id").invoke(null) == 5200);
            e.view = (Integer) Hands.m("view").invoke(null);
            Screens.open(e);
            e.camera();
        } catch (Throwable t) {
            System.err.println("[hands] окно: " + (t.getCause() == null ? t : t.getCause()));
        }
    }

    void load(String l, String name, boolean gun) throws Exception {
        loc = l;
        title = name == null ? "" : name.replaceAll("§.", "");
        this.gun = gun;
        cur = Hands.get(l, false);
        own = Hands.get(l, true);
        start = copy(cur);
        tab = 0;
        focus = drag = -1;
        note = "";
    }

    static float[][] copy(float[][] v) {
        float[][] r = new float[v.length][];
        for (int i = 0; i < v.length; i++) r[i] = v[i].clone();
        return r;
    }

    /** «Со стороны» — камера спереди, чтобы видеть себя. */
    void camera() {
        if (Screens.headless) return;
        try {
            Hands.m("view", int.class).invoke(null, tab == 1 ? 2 : 0);
        } catch (Throwable ignored) {
        }
    }

    void apply() {
        Hands.set(null, loc, cur);
    }

    void say(String s) {
        note = s;
        noteAt = System.currentTimeMillis();
    }

    float[] v() {
        return cur[SLOT[tab]];
    }

    boolean changed() {
        return Hands.pose(cur, start).entrySet().size() > 0;
    }

    // ---------- числа ----------

    float value(int n) {
        return n == 9 ? (v()[6] + v()[7] + v()[8]) / 3 : v()[n];
    }

    void value(int n, double x) {
        float[] v = v();
        if (n < 3) {
            while (x > 180) x -= 360;
            while (x < -180) x += 360;
            v[n] = (float) x;
        } else if (n < 6) v[n] = (float) Math.max(-80, Math.min(80, x));
        else if (n < 9) v[n] = (float) Math.max(0.01, Math.min(8, x));
        else {
            // общий размер: пропорции по осям сохраняются
            double k = Math.max(0.01, Math.min(8, x)) / Math.max(0.001, value(9));
            for (int i = 6; i < 9; i++) v[i] = (float) Math.max(0.01, Math.min(8, v[i] * k));
        }
        apply();
    }

    static double lo(int n) {
        return n < 3 ? -180 : n < 6 ? -24 : 0.05;
    }

    static double hi(int n) {
        return n < 3 ? 180 : n < 6 ? 24 : 3;
    }

    static double step(int n) {
        return n < 3 ? 1 : n < 6 ? 0.25 : 0.02;
    }

    static String fmt(int n, float x) {
        return n < 3 ? String.format(Locale.ROOT, "%.1f°", x) : n < 6 ? String.format(Locale.ROOT, "%.2f", x) : String.format(Locale.ROOT, "x%.2f", x);
    }

    // ---------- окно ----------

    public String id() {
        return "hands";
    }

    public void size(int w, int h) {
        this.w = w;
        this.h = h;
        sc = Ui.windowScale(h);
    }

    int px() {
        return 8;
    }

    int py() {
        return Math.max(4, (h / sc - PH) / 2);
    }

    static final int SX = 40, SW = 90, VX = 136, VW = 44;

    /** Строка под точкой (единицы окна) или −1. */
    int row(double x, double y) {
        if (x < 8 || x > PW - 8) return -1;
        for (int i = 0; i < ROWS.length; i++) if (y >= ROWS[i][1] && y < ROWS[i][1] + ROW) return i;
        return -1;
    }

    static boolean inside(double x, double y) {
        return x >= 0 && y >= 0 && x < PW && y < PH;
    }

    /** Кнопки: {x, y, ширина, высота}. */
    static final int[] B_SAVE = {10, 258, 170, 18}, B_RESET = {10, 279, 54, 15}, B_COPY = {68, 279, 54, 15}, B_PASTE = {126, 279, 54, 15};

    static int[] tabBox(int i) {
        return new int[] {10 + (i % 2) * 87, 35 + i / 2 * 16, 83, 14};
    }

    static boolean hit(int[] b, double x, double y) {
        return x >= b[0] && y >= b[1] && x < b[0] + b[2] && y < b[1] + b[3];
    }

    void button(Object fr, String s, int[] b, int style, double mx, double my) throws Exception {
        Look.button(fr, s, b[0], b[1], b[2], b[3], style, hit(b, mx, my));
    }

    public void draw(int pmx, int pmy, float pt) {
        GL11.glPushMatrix();
        try {
            Object fr = Screens.font();
            GL11.glScalef(sc, sc, 1);
            GL11.glTranslatef(px(), py(), 0);
            double mx = pmx / (double) sc - px(), my = pmy / (double) sc - py();
            Look.panel(fr, "Предмет в руке", 0, 0, PW, PH);
            Look.center(fr, Ui.fit(fr, title, PW - 24), PW / 2.0, 23, Look.GOLD, 1);
            for (int i = 0; i < TABS.length; i++) button(fr, TABS[i], tabBox(i), tab == i ? Ui.B_PRIMARY : Ui.B_NORMAL, mx, my);
            head(fr, "Положение", 69);
            head(fr, "Поворот", 127);
            head(fr, "Размер", 185);
            int hov = drag >= 0 ? drag : drag == -1 ? row(mx, my) : -1;
            for (int i = 0; i < ROWS.length; i++) row(fr, i, hov == i);
            button(fr, changed() ? "Сохранить всем" : "Сохранено", B_SAVE, changed() ? Ui.B_PRIMARY : Ui.B_OFF, mx, my);
            button(fr, "Сбросить", B_RESET, Ui.B_NORMAL, mx, my);
            button(fr, "Копия", B_COPY, Ui.B_NORMAL, mx, my);
            button(fr, "Вставить", B_PASTE, clip == null ? Ui.B_OFF : Ui.B_NORMAL, mx, my);
            String s = System.currentTimeMillis() - noteAt < 2500 && !note.isEmpty() ? note
                    : tab == 3 ? "Брось предмет, чтобы видеть" : gun && tab < 2 ? "Автомат в руке рисуется отдельно" : "ЛКМ — двигать, ПКМ — крутить";
            Look.center(fr, Ui.fit(fr, s, PW - 12), PW / 2.0, 298, Look.SOFT, 1);
            Ui.flat();
        } catch (Exception e) {
            throw new RuntimeException(e);
        } finally {
            GL11.glPopMatrix();
        }
    }

    void head(Object fr, String s, int y) throws Exception {
        Look.text(fr, s, 12, y, Look.GLOW, 1);
        Ui.flat();
        int x = 16 + Ui.width(fr, s);
        Ui.rect(x, y + 4, PW - 12 - x, 1, Look.a(Look.EDGE, 0.5));
    }

    void row(Object fr, int i, boolean hov) throws Exception {
        int n = ROWS[i][0], y = ROWS[i][1];
        Ui.flat();
        if (hov) Ui.rect(8, y, PW - 16, ROW, Look.a(Look.EDGE, 0.18));
        Look.text(fr, n == 9 ? "Весь" : AXIS[n % 3], 12, y + 3, n == 9 ? Look.TEXT : new int[] {0xFF8080, 0x80FF90, 0x80B0FF}[n % 3], 1);
        Ui.flat();
        double k = (value(n) - lo(n)) / (hi(n) - lo(n)), zero = ((n < 6 ? 0 : 1) - lo(n)) / (hi(n) - lo(n));
        k = Math.max(0, Math.min(1, k));
        Ui.rect(SX, y + 5, SW, 4, Look.a(Look.DARK, 0.9));
        Ui.rect(SX + SW * Math.min(k, zero), y + 5, SW * Math.abs(k - zero), 4, 0xFF000000 | Look.EDGE);
        Ui.rect(SX + SW * zero, y + 4, 1, 6, Look.a(Look.SOFT, 0.5));
        Look.shape(SX + SW * k - 3, y + 2, 7, 10, 0xFF000000 | (hov ? 0xFFFFFF : Look.GLOW), 0xFF000000 | Look.EDGE);
        Look.well(VX, y + 1, VW, ROW - 2, focus == i);
        String s = focus == i ? typed + (System.currentTimeMillis() / 400 % 2 == 0 ? "_" : "") : fmt(n, value(n));
        Look.text(fr, s, focus == i ? VX + 4 : VX + VW - 4 - Ui.width(fr, s), y + 3, Look.TEXT, 1);
        Ui.flat();
    }

    void commit() {
        if (focus < 0) return;
        int n = ROWS[focus][0];
        focus = -1;
        try {
            if (!typed.trim().isEmpty()) value(n, Double.parseDouble(typed.trim().replace(',', '.')));
        } catch (NumberFormatException e) {
            say("Нужно число");
        }
    }

    public void click(int pmx, int pmy, int btn) {
        double mx = pmx / (double) sc - px(), my = pmy / (double) sc - py();
        commit();
        lx = pmx;
        ly = pmy;
        if (!inside(mx, my)) {
            drag = btn == 0 ? -2 : btn == 1 ? -3 : -1;
            return;
        }
        for (int i = 0; i < TABS.length; i++) {
            if (hit(tabBox(i), mx, my)) {
                tab = i;
                camera();
                return;
            }
        }
        if (hit(B_SAVE, mx, my)) {
            if (changed()) {
                Hands.send(loc, cur, own);
                start = copy(cur);
            }
        } else if (hit(B_RESET, mx, my)) {
            cur[SLOT[tab]] = own[SLOT[tab]].clone();
            apply();
            say("Как у самой модели");
        } else if (hit(B_COPY, mx, my)) {
            clip = v().clone();
            say("Скопировано: вставь другому");
        } else if (hit(B_PASTE, mx, my)) {
            if (clip != null) {
                cur[SLOT[tab]] = clip.clone();
                apply();
            }
        } else {
            int r = row(mx, my);
            if (r < 0) return;
            if (btn == 1) { // правой по строке — вернуть это число
                int n = ROWS[r][0];
                if (n == 9) System.arraycopy(own[SLOT[tab]], 6, v(), 6, 3);
                else v()[n] = own[SLOT[tab]][n];
                apply();
            } else if (mx >= VX) {
                focus = r;
                typed = "";
            } else if (mx >= SX - 4) {
                drag = r;
                slide(mx);
            }
        }
    }

    void slide(double mx) {
        int n = ROWS[drag][0];
        double k = Math.max(0, Math.min(1, (mx - SX) / SW)), st = step(n);
        value(n, Math.round((lo(n) + (hi(n) - lo(n)) * k) / st) * st);
    }

    public void drag(int pmx, int pmy) {
        double dx = (pmx - lx) / (double) sc, dy = (pmy - ly) / (double) sc;
        lx = pmx;
        ly = pmy;
        if (drag >= 0) slide(pmx / (double) sc - px());
        else if (drag == -2) {
            double k = 0.08;
            // от первого лица рука повёрнута на 45°: вправо по экрану — это поровну X и Z
            double a = tab == 0 ? Math.sqrt(0.5) : 1, b = tab == 0 ? Math.sqrt(0.5) : 0;
            value(3, v()[3] + dx * k * a);
            value(5, v()[5] + dx * k * b);
            value(4, v()[4] - dy * k);
        } else if (drag == -3) {
            value(1, v()[1] + dx * 0.7);
            value(0, v()[0] + dy * 0.7);
        }
    }

    public void release(int mx, int my) {
        drag = -1;
    }

    public void wheel(int pmx, int pmy, int d) {
        double mx = pmx / (double) sc - px(), my = pmy / (double) sc - py();
        int dir = d > 0 ? 1 : -1;
        if (!inside(mx, my)) {
            value(9, value(9) * (dir > 0 ? 1.04 : 1 / 1.04));
            return;
        }
        int r = row(mx, my);
        if (r < 0) return;
        int n = ROWS[r][0];
        boolean big = !Screens.headless && (Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT));
        value(n, value(n) + dir * step(n) * (big ? 10 : 1));
    }

    public void key(char c, int code) {
        if (code == Keyboard.KEY_ESCAPE) {
            if (focus >= 0) focus = -1;
            else Screens.close(this);
            return;
        }
        if (focus < 0) return;
        if (code == Keyboard.KEY_RETURN || code == Keyboard.KEY_NUMPADENTER) commit();
        else if (code == Keyboard.KEY_TAB) {
            int next = (focus + 1) % ROWS.length;
            commit();
            focus = next;
            typed = "";
        } else if (code == Keyboard.KEY_BACK) {
            if (!typed.isEmpty()) typed = typed.substring(0, typed.length() - 1);
        } else if ((c >= '0' && c <= '9' || c == '-' || c == '.' || c == ',') && typed.length() < 7) typed += c;
    }

    /** Закрыли: несохранённое — вернуть, камеру — тоже. */
    public void close() {
        if (changed()) {
            cur = copy(start);
            apply();
        }
        drag = focus = -1;
        if (Screens.headless) return;
        try {
            Hands.m("view", int.class).invoke(null, view);
        } catch (Throwable ignored) {
        }
    }
}
