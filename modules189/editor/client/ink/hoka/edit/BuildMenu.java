package ink.hoka.edit;

import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import mc189.loader.Kit;
import mc189.loader.Window;

/** Меню строителя (Alt): возможности, инструменты в мире, запасные хотбары. */
final class BuildMenu implements Window {
    private static final int W = 440, H = 276, ROWS = 9;
    private final Kit kit;
    private final Editor ed;
    private final Build build;
    private final Keys keys;
    private final Runnable editor;
    private final Gui g;
    private int uw, uh;
    /** когда открыли; клавишу с тех пор не отпускали */
    private long since;
    private boolean held;

    BuildMenu(Kit k, Editor e, Build b, Keys ks, Runnable editor) {
        kit = k;
        ed = e;
        build = b;
        keys = ks;
        this.editor = editor;
        g = new Gui(k);
    }

    void opened() {
        since = System.currentTimeMillis();
        held = keys.down("menu");
    }

    @Override
    public void size(int w, int h) {
        g.sc = kit.scale(h);
        g.windowH = h;
        uw = w / g.sc;
        uh = h / g.sc;
    }

    @Override
    public void draw(int mx, int my, float pt) {
        g.mx = (double) mx / g.sc;
        g.my = (double) my / g.sc;
        if (held && !keys.down("menu")) {
            held = false;
            if (System.currentTimeMillis() - since > 350) {
                kit.close(this);
                return;
            }
        }
        kit.begin(g.sc);
        try {
            g.begin();
            int x = (uw - W) / 2, y = (uh - H) / 2;
            kit.panel("Меню строителя", x, y, W, H);
            double a = x + 14, top = y + 30;
            kit.text("Возможности", a, top, Gui.SOFT);
            double yy = top + 13;
            for (String[] c : Build.CAPS) {
                g.toggle(c[1], a, yy, 128, build.on(c[0]), () -> ed.set(c[0], !build.on(c[0])));
                if (g.over(a, yy, 128, 12)) g.tip = c[2];
                yy += 15;
            }
            yy += 4;
            yy = num("reach", "Дальность, блоков", 128, 8, 512, 8, a, yy, 128);
            yy = num("fly", "Скорость полёта", 1, 0.2, 10, 0.1, a, yy, 128);
            kit.text("Ctrl и колесо — в полёте", a, yy, Gui.DIM);

            double b = a + 142;
            kit.text("Инструмент в руке", b, top, Gui.SOFT);
            yy = top + 12;
            for (String[] t : Build.TOOLS) {
                g.btn(t[1], b, yy, 108, 15, build.tool.equals(t[0]) ? Kit.PRIMARY : Kit.NORMAL, () -> {
                    build.use(t[0]);
                    kit.close(this);
                });
                if (g.over(b, yy, 108, 15)) g.tip = t[2];
                yy += 17;
            }
            yy += 5;
            g.btn("Открыть редактор", b, yy, 108, 18, Kit.PRIMARY, editor);
            if (g.over(b, yy, 108, 18)) g.tip = "Кисти, фигуры, постройки: " + Keys.name(keys.code("open"));
            yy += 22;
            g.btn(ed.sym.on ? "Симметрия: вкл" : "Симметрия: выкл", b, yy, 108, 15, ed.sym.on ? Kit.PRIMARY : Kit.NORMAL, () -> {
                if (ed.sym.on) ed.sym.on = false;
                else if (ed.sym.cx == 0 && ed.sym.cz == 0) {
                    build.use("sym");
                    kit.close(this);
                } else ed.sym.on = true;
            });

            double c = b + 122;
            kit.text("Запасные хотбары", c, top, Gui.SOFT);
            yy = top + 12;
            JsonArray all = ed.list("hotbars");
            while (all.size() < ROWS) all.add(new JsonArray());
            int now = (int) ed.get("hotbar", 0);
            int[] bar = ed.game.call("hotbar");
            for (int i = 0; i < ROWS; i++) {
                int n = i;
                boolean over = g.over(c, yy, 148, 18);
                kit.well(c, yy, 148, 18, over || i == now);
                if (i == now) kit.rect(c + 1, yy + 1, 146, 16, 0x602E7BFF);
                JsonArray r = all.get(i).getAsJsonArray();
                for (int k = 0; k < 9; k++) {
                    int id = i == now ? bar[k * 3] : r.size() == 27 ? r.get(k * 3).getAsInt() : -1;
                    if (id >= 0) g.icon(id, i == now ? bar[k * 3 + 1] : r.get(k * 3 + 1).getAsInt(), c + 2 + k * 16, yy + 1);
                }
                if (over) g.tip = i == now ? "Сейчас в руках" : "Клик — взять этот хотбар; нынешний останется в списке";
                g.area(c, yy, 148, 18).press = () -> swap(n, now, bar);
                yy += 20;
            }
            g.flush();
            kit.rect(x + 12, y + H - 24, W - 24, 1, 0xFF33489A);
            kit.text(kit.fit(g.tip.isEmpty() ? "Держи Alt или нажми коротко. Стройка — только в творческом режиме" : g.tip, W - 30), x + 14, y + H - 17, Gui.DIM);
        } catch (Exception e) {
            kit.log("меню строителя: " + e);
        } finally {
            kit.end();
        }
    }

    private double num(String key, String n, double def, double min, double max, double step, double x, double y, double w) throws Exception {
        Opt o = Opt.num(key, n, ed.get(key, def), min, max, step, "");
        o.changed = () -> ed.set(key, o.v);
        g.num(key, o, x, y, w);
        return y + 23;
    }

    private void swap(int to, int now, int[] bar) {
        if (to == now) return;
        JsonArray all = ed.list("hotbars"), next = new JsonArray(), r = all.get(to).getAsJsonArray();
        for (int i = 0; i < ROWS; i++) {
            if (i != now) next.add(all.get(i));
            else {
                JsonArray q = new JsonArray();
                for (int v : bar) q.add(new JsonPrimitive(v));
                next.add(q);
            }
        }
        ed.extra.add("hotbars", next);
        for (int k = 0; k < 9; k++) {
            int id = r.size() == 27 ? r.get(k * 3).getAsInt() : -1;
            ed.game.call("slot", k, id, id < 0 ? 0 : r.get(k * 3 + 1).getAsInt(), id < 0 ? 0 : r.get(k * 3 + 2).getAsInt());
        }
        ed.set("hotbar", to);
    }

    @Override
    public void click(int mx, int my, int btn) {
        g.mx = (double) mx / g.sc;
        g.my = (double) my / g.sc;
        g.press(btn == 1);
    }

    @Override
    public void drag(int mx, int my) {
        if (g.drag != null) g.drag.to((double) mx / g.sc, (double) my / g.sc);
    }

    @Override
    public void release(int mx, int my) {
        g.drag = null;
    }

    @Override
    public void wheel(int mx, int my, int d) {
        g.mx = (double) mx / g.sc;
        g.my = (double) my / g.sc;
        g.roll(d > 0 ? 1 : -1);
    }

    @Override
    public void key(char c, int code) {
        if (g.key(c, code)) return;
        if (code == 1 || keys.is("menu", code) && !held) kit.close(this);
        else if (keys.is("open", code)) editor.run();
    }

    @Override
    public void close() {
        g.blur();
        ed.save();
    }

    @Override
    public String id() {
        return "builder";
    }
}
