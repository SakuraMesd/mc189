package ink.hoka.holo;

import mc189.loader.Kit;

import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleFunction;

/** Левая и правая панели редактора: слои, образцы, свойства слоя, анимации, холст, место; палитра и всплывающие списки. */
final class Panels {
    private final Editor e;
    private final Kit kit;
    private final Gui g;
    int tab;
    private int leftTab;
    private double scroll, scrollMax, leftScroll, leftMax;
    /** краски: основная и вторая (перелив) */
    int color = 0xFF2E5BFF, color2 = 0xFF7A3CFF;
    double brush = 14, hard = 0.8, flow = 1;
    int tolerance = 32;
    private String kind = "round";
    private boolean mirrorX, mirrorY;
    private static final List<Integer> RECENT = new ArrayList<>();
    private static final int[] COLORS = {
        0xFFFFFFFF, 0xFFC8CCD4, 0xFF7A7F8C, 0xFF22252D, 0xFF000000, 0xFF7A4A28, 0xFFC0392B, 0xFFFF3B3B, 0xFFFF6B3D, 0xFFFFB020, 0xFFFFE14D, 0xFF8ED13F,
        0xFF2E9E4F, 0xFF2EC4B6, 0xFF2EE6FF, 0xFF5BC8FF, 0xFF2F6BFF, 0xFF3A3FD0, 0xFF7B4DFF, 0xFFB44DFF, 0xFFFF5FB2, 0xFFFFB3D9, 0xFFFFE6C7, 0xFFC9F2D0};

    Panels(Editor e) {
        this.e = e;
        kit = e.kit;
        g = e.g;
    }

    void reset() {
        picker = null;
        popup = null;
        scroll = leftScroll = 0;
    }

    void released() {
        if (picker != null && picked) remember(picker.get());
        picked = false;
    }

    void remember(int c) {
        for (int q : COLORS) if (q == c) return;
        RECENT.remove((Integer) c);
        RECENT.add(0, c);
        while (RECENT.size() > 12) RECENT.remove(12);
    }

    /** Настроить кисть рисунка. */
    void dress(Paint p, boolean erase) {
        p.color = color;
        p.hard = hard;
        p.flow = flow;
        p.erase = erase;
        p.square = kind.equals("square");
        p.spray = kind.equals("spray");
        p.mirrorX = mirrorX;
        p.mirrorY = mirrorY;
    }

    // ---------- слева ----------

    void left(double x, double y, double w, double h) throws Exception {
        kit.box(x, y, w, h, 0.95);
        String[] t = {"Слои", "Шаблоны"};
        for (int i = 0; i < 2; i++) {
            int k = i;
            g.btn(t[i], x + 5 + i * (w - 10) / 2, y + 5, (w - 10) / 2 - 1, 14, leftTab == i ? Kit.PRIMARY : Kit.NORMAL, () -> {
                leftTab = k;
                leftScroll = 0;
            });
        }
        double top = y + 22, bottom = y + h - 5;
        if (leftTab == 1) {
            presets(x + 5, top, w - 10, bottom - top);
            return;
        }
        if (e.board == null) return;
        Board b = e.board;
        pages(x + 5, bottom - 15, w - 10);
        double by = bottom - 33;
        boolean any = !e.sel.isEmpty();
        double bw = (w - 10) / 5;
        g.icon("up", "Выше — ближе к зрителю (Ctrl+])", x + 5, by, bw - 1, 15, false, any, () -> e.shift(1));
        g.icon("down", "Ниже (Ctrl+[)", x + 5 + bw, by, bw - 1, 15, false, any, () -> e.shift(-1));
        g.icon("copy", "Копия слоя (Ctrl+D)", x + 5 + bw * 2, by, bw - 1, 15, false, any, () -> {
            e.copy();
            e.paste();
        });
        g.icon("trash", "Удалить слой (Delete)", x + 5 + bw * 3, by, bw - 1, 15, false, any, e::remove);
        g.icon("brush", "Новый рисунок: слой, по которому рисуют кистью", x + 5 + bw * 4, by, bw - 1, 15, false, true, () -> {
            e.stage.newPaint();
            e.stage.tool = "brush";
            tab = 0;
        });
        double vis = by - 4 - top;
        List<Layer> l = e.layers();
        leftMax = Math.max(0, l.size() * 16 - vis);
        leftScroll = Layer.clamp(leftScroll, 0, leftMax);
        g.area(x, top, w, vis).wheel = d -> leftScroll = Layer.clamp(leftScroll - d * 16, 0, leftMax);
        if (l.isEmpty()) {
            kit.text("Пусто. Добавь слой", x + 8, top + 6, Gui.DIM);
            kit.text("инструментом сверху", x + 8, top + 17, Gui.DIM);
        }
        g.clip(x + 4, top, w - 8, vis);
        for (int i = 0; i < l.size(); i++) {
            Layer q = l.get(l.size() - 1 - i);
            double ry = top + i * 16 - leftScroll;
            if (ry + 16 < top || ry > top + vis) continue;
            boolean on = e.sel.contains(q), hot = g.over(x + 5, ry, w - 14, 15);
            kit.rect(x + 5, ry, w - 14, 15, on ? 0xFF2E5BFF : hot ? 0xFF223372 : 0xFF101A45);
            String pic = q.is("shape") ? q.shape.equals("rect") ? "rect" : "shape" : q.is("paint") ? "brush" : q.type;
            Icons.draw(kit, pic, x + 8, ry + 3, q.hide ? 0x80FFFFFF : 0xFFFFFFFF);
            kit.text(kit.fit(q.title(), (int) w - 60), x + 21, ry + 4, q.hide ? Gui.DIM : Gui.W);
            g.area(x + 5, ry, w - 42, 15).press = () -> {
                picker = null;
                if (kit.shift()) {
                    if (!e.sel.remove(q)) e.sel.add(q);
                } else {
                    e.sel.clear();
                    e.sel.add(q);
                }
                tab = Math.min(tab, 1);
            };
            double ix = x + w - 35;
            Icons.draw(kit, q.lock ? "lock" : "open", ix, ry + 3, q.lock ? 0xFFFFD65A : 0x60FFFFFF);
            g.area(ix - 2, ry, 12, 15).press = () -> {
                e.edit("");
                q.lock = !q.lock;
            };
            Icons.draw(kit, q.hide ? "shut" : "eye", ix + 13, ry + 3, q.hide ? 0x60FFFFFF : 0xFFB9CCFF);
            g.area(ix + 11, ry, 12, 15).press = () -> {
                e.edit("");
                q.hide = !q.hide;
            };
            if (g.over(ix - 2, ry, 12, 15)) g.tip = q.lock ? "Открепить слой" : "Закрепить: мышью не сдвинуть";
            else if (g.over(ix + 11, ry, 12, 15)) g.tip = q.hide ? "Показать слой" : "Спрятать слой";
        }
        g.noClip();
        g.bar(x + w - 8, top, vis, leftScroll, leftMax);
    }

    private void pages(double x, double y, double w) throws Exception {
        Board b = e.board;
        kit.text("Стр.", x, y + 3, Gui.SOFT);
        double bx = x + 24;
        int n = b.pages.size(), from = Math.max(0, Math.min(e.page - 2, n - 4));
        for (int i = from; i < n && i < from + 4; i++) {
            int k = i;
            g.btn(String.valueOf(i + 1), bx, y, 14, 14, e.page == i ? Kit.PRIMARY : Kit.NORMAL, () -> {
                e.page = k;
                e.sel.clear();
            });
            bx += 15;
        }
        g.icon("plus", "Новая страница: они сменяют друг друга", x + w - 42, y, 13, 14, false, n < Board.MAX_PAGES, () -> {
            e.edit("");
            List<Layer> l = new ArrayList<>();
            b.pages.add(e.page + 1, l);
            e.page++;
            e.sel.clear();
        });
        g.icon("copy", "Страница с теми же слоями", x + w - 28, y, 13, 14, false, n < Board.MAX_PAGES, () -> {
            e.edit("");
            List<Layer> l = new ArrayList<>();
            b.pages.add(e.page + 1, l);
            for (Layer q : b.pages.get(e.page)) {
                Layer c = q.copy();
                c.id = b.freeId();
                if (c.is("paint")) { // рисунок — свой файл у каждого слоя
                    Paint p = e.stage.paint(q);
                    if (p == null) continue;
                    Paint r = new Paint(p.w, p.h);
                    r.set(p.px);
                    e.media.live.put(c.id, r);
                    c.src = "";
                }
                l.add(c);
            }
            e.page++;
            e.sel.clear();
        });
        g.icon("trash", "Удалить страницу", x + w - 14, y, 13, 14, false, n > 1, () -> {
            e.edit("");
            b.pages.remove(e.page);
            e.page = Math.max(0, e.page - 1);
            e.sel.clear();
        });
    }

    private String tplName = "", sureTpl = "";
    private long sureTplAt;

    private void presets(double x, double y, double w, double h) throws Exception {
        e.askTpls();
        if (e.board != null) { // сохранить эту голограмму
            g.field("tpl", tplName, "Название шаблона", x, y, w, 32, s -> tplName = s);
            boolean named = !tplName.trim().isEmpty(), same = e.tpls != null && e.tpls.contains(tplName.trim());
            g.btn(same ? "Заменить шаблон" : "Сохранить шаблон", x, y + 16, w, 14, !named ? Kit.OFF : same ? Kit.DANGER : Kit.PRIMARY, () -> {
                e.saveTpl(tplName);
                tplName = "";
                g.blur();
            });
            if (g.over(x, y + 16, w, 14)) g.tip = same ? "Такой шаблон уже есть: запишется поверх" : "Запомнить весь вид голограммы — пригодится для новых";
            y += 34;
            h -= 34;
        }
        List<Presets.Item> l = Presets.all();
        List<String> own = e.tpls == null ? List.of() : e.tpls;
        double rh = 62, below = 14 + Math.max(own.size() * rh, 14);
        leftMax = Math.max(0, below + l.size() * rh + 24 - h);
        leftScroll = Layer.clamp(leftScroll, 0, leftMax);
        g.area(x, y, w, h).wheel = d -> leftScroll = Layer.clamp(leftScroll - d * 24, 0, leftMax);
        g.clip(x, y, w, h);
        kit.text("Свои", x + 2, y + 3 - leftScroll, Gui.SOFT);
        if (own.isEmpty()) kit.text(kit.fit(e.tpls == null ? "загружаю…" : "пока пусто", (int) w - 6), x + 4, y + 16 - leftScroll, Gui.DIM);
        for (int i = 0; i < own.size(); i++) {
            String n = own.get(i);
            double ry = y + 14 + i * rh - leftScroll;
            if (ry + rh < y || ry > y + h) continue;
            boolean hot = g.over(x, ry, w - 6, rh - 2);
            kit.well(x, ry, w - 6, rh - 2, hot);
            Board b = e.tpl(n);
            if (b != null) e.stage.preview(b, x + 3, ry + 3, w - 12, rh - 18);
            else kit.text("…", x + w / 2, ry + 20, Gui.DIM);
            kit.text(kit.fit(n, (int) w - 42), x + 4, ry + rh - 12, hot ? Gui.W : Gui.SOFT);
            if (hot) g.tip = e.board == null ? "Нажми — новая голограмма перед тобой" : "Нажми — эта голограмма станет такой; место останется";
            g.area(x, ry, w - 6, rh - 2).press = () -> {
                e.useTpl(n, false);
                leftTab = 0;
            };
            g.icon("plus", "Новая голограмма из шаблона — перед тобой", x + w - 35, ry + rh - 16, 13, 13, false, true, () -> {
                e.useTpl(n, true);
                leftTab = 0;
            });
            boolean sure = n.equals(sureTpl) && System.currentTimeMillis() - sureTplAt < 3000;
            g.icon("trash", sure ? "Нажми ещё раз — удалить шаблон" : "Удалить шаблон", x + w - 21, ry + rh - 16, 13, 13, sure, true, () -> {
                if (sure) {
                    sureTpl = "";
                    e.dropTpl(n);
                } else {
                    sureTpl = n;
                    sureTplAt = System.currentTimeMillis();
                }
            });
        }
        y += below;
        kit.text(kit.fit("Готовые", (int) w - 6), x + 2, y + 3 - leftScroll, Gui.SOFT);
        for (int i = 0; i < l.size(); i++) {
            Presets.Item p = l.get(i);
            double ry = y + 14 + i * rh - leftScroll;
            if (ry + rh < y - below || ry > y - below + h) continue;
            boolean hot = g.over(x, ry, w - 6, rh - 2);
            kit.well(x, ry, w - 6, rh - 2, hot);
            e.stage.preview(p.board(), x + 3, ry + 3, w - 12, rh - 18);
            kit.text(kit.fit(p.name(), (int) w - 12), x + 4, ry + rh - 12, hot ? Gui.W : Gui.SOFT);
            g.area(x, ry, w - 6, rh - 2).press = () -> {
                if (e.board == null) {
                    e.create(p.board());
                    return;
                }
                e.edit("");
                Board b = Board.of(p.board().json());
                e.board.w = b.w;
                e.board.h = b.h;
                e.board.pages.clear();
                e.board.pages.addAll(b.pages);
                e.page = 0;
                e.sel.clear();
                e.stage.fitted = false;
                leftTab = 0;
                e.say("Образец на холсте. Прежнее вернёт «Отменить»", false);
            };
        }
        g.noClip();
        g.bar(x + w - 3, y - below, h, leftScroll, leftMax);
    }

    // ---------- справа ----------

    private double x, y, w;

    void right(double px, double py, double pw, double ph) throws Exception {
        kit.box(px, py, pw, ph, 0.95);
        String[] t = {"Слой", "Ход", "Холст", "Место"};
        double all = 0;
        for (String s : t) all += kit.width(s) + 8;
        double tx = px + 5;
        for (int i = 0; i < 4; i++) {
            int k = i;
            double bw = (kit.width(t[i]) + 8) * (pw - 10) / all;
            g.btn(t[i], tx, py + 5, bw - 1, 14, tab == i && picker == null ? Kit.PRIMARY : Kit.NORMAL, () -> {
                tab = k;
                picker = null;
                scroll = 0;
            });
            tx += bw;
        }
        double top = py + 23, h = ph - 28;
        x = px + 7;
        w = pw - 18;
        if (e.board == null) {
            kit.text("Голограмма не выбрана", x, top + 4, Gui.SOFT);
            return;
        }
        if (picker != null) {
            y = top;
            palette(h);
            return;
        }
        scroll = Layer.clamp(scroll, 0, scrollMax);
        g.area(px, top, pw, h).wheel = d -> scroll = Layer.clamp(scroll - d * 20, 0, scrollMax);
        g.clip(px + 3, top, pw - 6, h);
        y = top - scroll;
        switch (tab) {
            case 0 -> layerTab();
            case 1 -> moveTab();
            case 2 -> boardTab();
            default -> placeTab();
        }
        scrollMax = Math.max(0, y + scroll - top - h + 4);
        g.noClip();
        g.bar(px + pw - 8, top, h, scroll, scrollMax);
    }

    private void head(String s) throws Exception {
        y += 3;
        kit.text(s, x, y + 1, Gui.GOLD);
        kit.rect(x + kit.width(s) + 5, y + 4, w - kit.width(s) - 5, 1, 0xFF26336B);
        y += 13;
    }

    private void num(String key, String label, double v, double a, double b, double step, DoubleConsumer set) throws Exception {
        g.number(key, label, x, y, w, v, a, b, step, q -> {
            e.edit(key);
            set.accept(q);
        });
        y += 14;
    }

    private void tog(String label, boolean on, Consumer<Boolean> set) throws Exception {
        g.toggle(label, x, y, w, on, () -> {
            e.edit("");
            set.accept(!on);
        });
        y += 14;
    }

    private void pickOne(String label, String now, String[] keys, String[] names, Consumer<String> set) throws Exception {
        g.choice(label, x, y, w, now, keys, names, k -> {
            e.edit("");
            set.accept(k);
        });
        y += 15;
    }

    private void paint(String label, int c, Consumer<Integer> set) throws Exception {
        kit.text(kit.fit(label, 56), x, y + 3, Gui.SOFT);
        g.swatch(c, x + 58, y, 40, 13, false, () -> pick(label, () -> c, set));
        kit.text(String.format("#%06X", c & 0xFFFFFF), x + 103, y + 3, Gui.DIM);
        y += 15;
    }

    private interface Change {
        void on(Layer l);
    }

    /** Правка всех выбранных слоёв. */
    private void each(String key, Change c) {
        e.edit(key);
        for (Layer l : e.sel) c.on(l);
    }

    private void lnum(String key, String label, double v, double a, double b, double step, java.util.function.BiConsumer<Layer, Double> set) throws Exception {
        g.number(key, label, x, y, w, v, a, b, step, q -> each(key, l -> set.accept(l, q)));
        y += 14;
    }

    private void lpaint(String label, java.util.function.ToIntFunction<Layer> get, java.util.function.BiConsumer<Layer, Integer> set) throws Exception {
        Layer f = e.sel.get(0);
        paintRow(label, get.applyAsInt(f), () -> e.sel.isEmpty() ? 0 : get.applyAsInt(e.sel.get(0)), c -> each("color", l -> set.accept(l, c)));
    }

    private void paintRow(String label, int c, java.util.function.IntSupplier get, Consumer<Integer> set) throws Exception {
        kit.text(kit.fit(label, 56), x, y + 3, Gui.SOFT);
        g.swatch(c, x + 58, y, 40, 13, false, () -> pick(label, get, set));
        kit.text(String.format("#%06X", c & 0xFFFFFF), x + 103, y + 3, Gui.DIM);
        y += 15;
    }

    private void ltog(String label, boolean on, java.util.function.BiConsumer<Layer, Boolean> set) throws Exception {
        g.toggle(label, x, y, w, on, () -> each("", l -> set.accept(l, !on)));
        y += 14;
    }

    private void lone(String label, String now, String[] keys, String[] names, java.util.function.BiConsumer<Layer, String> set) throws Exception {
        g.choice(label, x, y, w, now, keys, names, k -> each("", l -> set.accept(l, k)));
        y += 15;
    }

    // ---------- вкладка «Слой» ----------

    private void layerTab() throws Exception {
        String tool = e.stage.tool;
        if (tool.equals("brush") || tool.equals("eraser") || tool.equals("fill") || tool.equals("pick")) {
            brushTab(tool);
            return;
        }
        if (e.sel.isEmpty()) {
            kit.text("Слой не выбран", x, y + 2, Gui.SOFT);
            y += 14;
            kit.text("Нажми на него на холсте", x, y + 2, Gui.DIM);
            y += 18;
            g.btn("+ Текст", x, y, w / 2 - 1, 15, Kit.PRIMARY, () -> e.stage.startText(e.addText(e.board.w / 2, e.board.h / 2)));
            g.btn("+ Картинка", x + w / 2, y, w / 2, 15, Kit.NORMAL, () -> e.choose("image"));
            y += 17;
            g.btn("+ Рисунок", x, y, w / 2 - 1, 15, Kit.NORMAL, () -> {
                e.stage.newPaint();
                e.stage.tool = "brush";
            });
            g.btn("+ Фигура", x + w / 2, y, w / 2, 15, Kit.NORMAL, () -> e.choose("shape"));
            y += 17;
            g.btn("Фон на весь холст", x, y, w, 15, Kit.NORMAL, () -> {
                Layer l = new Layer("shape");
                l.w = e.board.w;
                l.h = e.board.h;
                l.radius = Math.min(l.w, l.h) * 0.08;
                l.fill = "linear";
                l.fillColor = color;
                l.fill2Color = color2;
                e.add(l);
                e.layers().remove(l);
                e.layers().add(0, l);
            });
            y += 17;
            return;
        }
        Layer l = e.sel.get(0);
        if (e.sel.size() > 1) {
            kit.text("Выбрано слоёв: " + e.sel.size(), x, y + 2, Gui.SOFT);
            y += 14;
        } else {
            g.field("name", l.name, l.title(), x, y, w, 40, s -> {
                e.edit("name");
                l.name = s;
            });
            y += 17;
        }
        g.icons(x, y, w, "", new String[] {"left", "center", "right", "top", "middle", "bottom"}, new String[] {"left", "center", "right", "top", "middle", "bottom"},
            new String[] {"К левому краю", "По середине", "К правому краю", "К верхнему краю", "По середине высоты", "К нижнему краю"}, e::align);
        y += 17;
        boolean same = true;
        for (Layer q : e.sel) same &= q.type.equals(l.type);
        if (same) switch (l.type) {
            case "text" -> textProps(l);
            case "shape" -> shapeProps(l);
            default -> pictureProps(l);
        }
        head("Место на холсте");
        double bw = e.board.w, bh = e.board.h;
        if (e.sel.size() == 1) {
            lnum("x", "Слева", l.x, -bw / 2, bw * 1.5, 1, (q, v) -> q.x = v);
            lnum("y", "Сверху", l.y, -bh / 2, bh * 1.5, 1, (q, v) -> q.y = v);
            if (!l.is("text") || !l.auto) {
                lnum("w", "Ширина", l.w, 1, bw * 1.5, 1, (q, v) -> q.w = Math.max(1, v));
                lnum("h", "Высота", l.h, 1, bh * 1.5, 1, (q, v) -> q.h = Math.max(1, v));
            }
        }
        lnum("rot", "Поворот °", l.rot, -180, 180, 5, (q, v) -> q.rot = v);
        lnum("alpha", "Видна, %", l.alpha * 100, 0, 100, 5, (q, v) -> q.alpha = Layer.clamp(v / 100, 0, 1));
    }

    private void textProps(Layer l) throws Exception {
        if (e.sel.size() == 1) {
            e.box.set(l.text);
            e.box.draw(x, y, w, 58, "Текст…");
            double bx = x, by = y;
            g.area(x, y, w, 58).pull = new Gui.Pull() {
                boolean begun;

                @Override
                public void to(double ux, double uy) {
                    e.box.focus = true;
                    e.box.at = e.box.find(ux, uy);
                    if (!begun && !kit.shift()) e.box.from = e.box.at;
                    begun = true;
                }
            };
            g.area(bx, by, w, 58).wheel = e.box::wheel;
            y += 61;
            String[][] tags = {{"Ж", "<b>", "</b>", "Жирный"}, {"К", "<i>", "</i>", "Наклонный"}, {"Ч", "<u>", "</u>", "Подчёркнутый"}, {"З", "<s>", "</s>", "Зачёркнутый"},
                {"~", "<wave>", "</wave>", "Волна"}, {"*", "<shake>", "</shake>", "Дрожь"}, {"?", "<obf>", "</obf>", "Бегущие буквы"}};
            double tw = w / tags.length;
            for (int i = 0; i < tags.length; i++) {
                String[] t = tags[i];
                tagBtn(t[0], t[3] + " — на выделенное", x + i * tw, y, tw - 1, l, () -> t[1], t[2]);
            }
            y += 15;
            tagBtn("Радуга", "Переливается всеми цветами", x, y, w / 3 - 1, l, () -> "<rainbow>", "</rainbow>");
            tagBtn("Цвет", "Основной краской — на выделенное", x + w / 3, y, w / 3 - 1, l, () -> String.format("<#%06X>", color & 0xFFFFFF), "</c>");
            tagBtn("Перелив", "От первой краски ко второй", x + w * 2 / 3, y, w / 3, l, () -> String.format("<gradient:#%06X:#%06X>", color & 0xFFFFFF, color2 & 0xFFFFFF), "</gradient>");
            y += 15;
            kit.text("Краски", x, y + 3, Gui.SOFT);
            g.swatch(color, x + 58, y, 24, 13, false, () -> pick("Краска 1", () -> color, c -> color = c));
            g.swatch(color2, x + 84, y, 24, 13, false, () -> pick("Краска 2", () -> color2, c -> color2 = c));
            g.btn("Вставка", x + 110, y, w - 110, 13, Kit.NORMAL, () -> list(x + 60, y, 108, Arrays.asList("{online} — игроков онлайн", "{player} — ник игрока", "{time} — время", "{date} — дата"),
                s -> insert(l, s.substring(0, s.indexOf('}') + 1))));
            y += 16;
        }
        head("Вид текста");
        lnum("tsize", "Размер", l.size, 4, 200, 1, (q, v) -> q.size = Layer.clamp(v, 2, 1000));
        kit.text("Шрифт", x, y + 3, Gui.SOFT);
        g.btn(kit.fit(l.font.isEmpty() ? "Игры" : l.font, (int) w - 66), x + 58, y, w - 58, 13, Kit.NORMAL, () -> files("fonts", x, y, n -> each("", q -> q.font = n)));
        y += 15;
        lpaint("Цвет", q -> q.textColor, (q, c) -> q.textColor = c);
        g.icons(x + 58, y, (w - 58) / 2, l.align, new String[] {"left", "center", "right"}, new String[] {"left", "center", "right"}, new String[] {"Влево", "По середине", "Вправо"}, k -> each("", q -> q.align = k));
        g.icons(x + 60 + (w - 58) / 2, y, (w - 60) / 2, l.valign, new String[] {"top", "middle", "bottom"}, new String[] {"top", "middle", "bottom"}, new String[] {"Вверх", "По середине", "Вниз"}, k -> each("", q -> q.valign = k));
        kit.text("В рамке", x, y + 3, Gui.SOFT);
        y += 17;
        ltog("Рамка по тексту", l.auto, (q, v) -> q.auto = v);
        lnum("spacing", "Интервал", l.spacing, 0.5, 3, 0.05, (q, v) -> q.spacing = Layer.clamp(v, 0.3, 5));
        ltog("Тень", l.shadow, (q, v) -> q.shadow = v);
        if (l.shadow) {
            lpaint("Цвет тени", q -> q.shadowColor, (q, c) -> q.shadowColor = c);
            lnum("shx", "Тень вбок", l.shadowX, -12, 12, 0.5, (q, v) -> q.shadowX = v);
            lnum("shy", "Тень вниз", l.shadowY, -12, 12, 0.5, (q, v) -> q.shadowY = v);
        }
        lnum("outline", "Обводка", l.outline, 0, 12, 0.5, (q, v) -> q.outline = Math.max(0, v));
        if (l.outline > 0) lpaint("Цвет обв.", q -> q.outlineColor, (q, c) -> q.outlineColor = c);
    }

    private interface Str {
        String get();
    }

    private void insert(Layer l, String s) {
        e.box.focus = true;
        e.box.tag(s, "", 4000, t -> {
            e.edit("");
            l.text = t;
        });
    }

    private void tagBtn(String t, String hint, double bx, double by, double bw, Layer l, Str open, String close) throws Exception {
        g.btn(t, bx, by, bw, 14, Kit.NORMAL, () -> {
            e.box.tag(open.get(), close, 4000, s -> {
                e.edit("");
                l.text = s;
            });
            e.box.focus = true;
        });
        if (g.over(bx, by, bw, 14)) g.tip = hint;
    }

    private void shapeProps(Layer l) throws Exception {
        kit.text("Фигура", x, y + 3, Gui.SOFT);
        g.btn(kit.fit(Shapes.title(l.shape), (int) w - 66), x + 58, y, w - 58, 13, Kit.NORMAL, () -> list(x + 58, y, w - 58, Arrays.asList(Shapes.NAMES), s -> {
            String k = Shapes.ALL[Arrays.asList(Shapes.NAMES).indexOf(s)];
            each("", q -> q.shape = k);
        }));
        y += 15;
        lone("", l.fill, new String[] {"solid", "linear", "radial", "none"}, new String[] {"Цвет", "Перелив", "Круг", "Нет"}, (q, k) -> q.fill = k);
        if (!l.fill.equals("none")) lpaint("Цвет", q -> q.fillColor, (q, c) -> q.fillColor = c);
        if (l.fill.equals("linear") || l.fill.equals("radial")) lpaint("Второй", q -> q.fill2Color, (q, c) -> q.fill2Color = c);
        if (l.fill.equals("linear")) lnum("angle", "Угол °", l.angle, 0, 360, 15, (q, v) -> q.angle = v);
        if (l.shape.equals("rect") || l.shape.equals("bubble")) lnum("radius", "Углы", l.radius, 0, Math.max(4, Math.min(l.w, l.h) / 2), 1, (q, v) -> q.radius = Math.max(0, v));
        lnum("soft", "Мягкость", l.soft, 0, Math.max(4, Math.min(l.w, l.h) / 2), 1, (q, v) -> q.soft = Math.max(0, v));
        rim(l);
    }

    /** Рамка и свечение — у фигур и картинок. */
    private void rim(Layer l) throws Exception {
        lnum("border", "Рамка", l.border, 0, 24, 0.5, (q, v) -> q.border = Math.max(0, v));
        if (l.border > 0) lpaint("Цвет рамки", q -> q.borderColor, (q, c) -> q.borderColor = c);
        lnum("glow", "Свечение", l.glow, 0, 60, 1, (q, v) -> q.glow = Math.max(0, v));
        if (l.glow > 0) lpaint("Цвет свеч.", q -> q.glowColor, (q, c) -> q.glowColor = c);
    }

    private void pictureProps(Layer l) throws Exception {
        if (l.is("paint")) {
            g.btn("Рисовать", x, y, w, 15, Kit.PRIMARY, () -> e.stage.tool = "brush");
            y += 17;
            effects(l);
        } else {
            kit.text("Файл", x, y + 3, Gui.SOFT);
            g.btn(kit.fit(l.src.isEmpty() ? "Выбрать…" : l.src, (int) w - 66), x + 58, y, w - 58, 13, l.src.isEmpty() ? Kit.PRIMARY : Kit.NORMAL,
                () -> files(l.is("video") ? "videos" : "images", x, y, n -> {
                    if (!l.is("video") || e.video(n)) each("", q -> q.src = n);
                }));
            y += 15;
            lone("В рамке", l.fit, new String[] {"contain", "cover", "stretch"}, new String[] {"Целиком", "Заполн.", "Растян."}, (q, k) -> q.fit = k);
        }
        if (l.is("video")) ltog("По кругу", l.loop, (q, v) -> q.loop = v);
        ltog("Чёткие пиксели", l.pixel, (q, v) -> q.pixel = v);
        g.icon("flipx", "Отразить по горизонтали", x + 58, y, 20, 14, l.flipX, true, () -> each("", q -> q.flipX = !q.flipX));
        g.icon("flipy", "Отразить по вертикали", x + 80, y, 20, 14, l.flipY, true, () -> each("", q -> q.flipY = !q.flipY));
        kit.text("Отразить", x, y + 3, Gui.SOFT);
        y += 16;
        lpaint("Оттенок", q -> q.tintColor, (q, c) -> q.tintColor = c);
        lnum("radius", "Углы", l.radius, 0, Math.max(4, Math.min(l.w, l.h) / 2), 1, (q, v) -> q.radius = Math.max(0, v));
        rim(l);
    }

    private void effects(Layer l) throws Exception {
        String[] t = {"Размыть", "Зерно", "Перелив", "Стереть"};
        double bw = w / 2, y0 = y;
        for (int i = 0; i < 4; i++) {
            int k = i;
            y = y0 + i / 2 * 15;
            g.btn(t[i], x + i % 2 * bw, y, bw - 1, 14, Kit.NORMAL, () -> {
                Paint p = e.stage.paint(l);
                if (p == null) return;
                e.editPaint(l, p);
                if (k == 0) p.blur();
                else if (k == 1) p.noise(10);
                else if (k == 2) p.gradient(color, color2, 90);
                else p.clear();
                e.drawn(l);
            });
            if (g.over(x + i % 2 * bw, y, bw - 1, 14)) g.tip = new String[] {"Смягчить весь рисунок", "Добавить зернистость, как у камня", "Залить весь рисунок переливом двух красок", "Стереть весь рисунок"}[i];
        }
        y += 16;
    }

    private void brushTab(String tool) throws Exception {
        head(tool.equals("eraser") ? "Ластик" : tool.equals("fill") ? "Заливка" : "Кисть");
        kit.text("Краска", x, y + 3, Gui.SOFT);
        g.swatch(color, x + 58, y, 40, 14, false, () -> pick("Краска 1", () -> color, c -> color = c));
        g.swatch(color2, x + 100, y, 24, 14, false, () -> pick("Краска 2", () -> color2, c -> color2 = c));
        g.btn("↔", x + 127, y, w - 127, 14, Kit.NORMAL, () -> {
            int c = color;
            color = color2;
            color2 = c;
        });
        y += 17;
        swatches(false);
        if (!tool.equals("fill")) {
            DoubleFunction<Double> keep = v -> v;
            g.number("brush", "Размер", x, y, w, brush, 1, 120, 1, v -> brush = Layer.clamp(keep.apply(v), 1, 300));
            y += 14;
            g.number("hard", "Чёткость", x, y, w, hard * 100, 0, 100, 5, v -> hard = Layer.clamp(v / 100, 0, 1));
            y += 14;
        }
        g.number("flow", "Нажим %", x, y, w, flow * 100, 1, 100, 5, v -> flow = Layer.clamp(v / 100, 0.01, 1));
        y += 14;
        if (tool.equals("fill")) {
            g.number("tol", "Разброс", x, y, w, tolerance, 0, 255, 4, v -> tolerance = (int) Layer.clamp(v, 0, 255));
            y += 14;
        } else {
            g.choice("Вид", x, y, w, kind, new String[] {"round", "square", "spray"}, new String[] {"Круг", "Пикс.", "Спрей"}, k -> kind = k);
            y += 15;
            g.toggle("Зеркально: левое ↔ правое", x, y, w, mirrorX, () -> mirrorX = !mirrorX);
            y += 14;
            g.toggle("Зеркально: верх ↔ низ", x, y, w, mirrorY, () -> mirrorY = !mirrorY);
            y += 14;
        }
        Layer l = e.one();
        head("Рисунок");
        if (l != null && l.is("paint")) {
            kit.text(kit.fit("Слой: " + l.title(), (int) w), x, y + 2, Gui.SOFT);
            y += 13;
            effects(l);
        } else {
            kit.text("Появится с первым мазком", x, y + 2, Gui.DIM);
            y += 14;
        }
        String r = e.stage.resolution < 0.5 ? "p" : e.stage.resolution > 1.5 ? "h" : "n";
        g.choice("", x, y, w, r, new String[] {"p", "n", "h"}, new String[] {"Пиксели", "Обычный", "Чёткий"}, k -> e.stage.resolution = k.equals("p") ? 0.125 : k.equals("h") ? 2 : 1);
        if (g.over(x, y, w, 14)) g.tip = "Для нового рисунка: крупные пиксели, обычный или высокий";
        y += 16;
        g.btn("Новый рисунок", x, y, w, 15, Kit.NORMAL, () -> e.stage.newPaint());
        y += 17;
    }

    // ---------- вкладка «Движение» ----------

    private static final String[][] ANIMS = {
        {"bob", "Плавает вверх-вниз"}, {"sway", "Качается"}, {"spin", "Крутится"}, {"pulse", "Дышит"}, {"fade", "Мягко мигает"}, {"blink", "Мигает резко"},
        {"hue", "Меняет цвет"}, {"slide", "Выезжает"}, {"type", "Печатается"}, {"marquee", "Бегущая строка"}};

    private void moveTab() throws Exception {
        if (e.sel.isEmpty()) {
            kit.text("Выбери слой — здесь", x, y + 2, Gui.SOFT);
            kit.text("включаются его движения.", x, y + 13, Gui.SOFT);
            kit.text("Движение всей голограммы —", x, y + 30, Gui.DIM);
            kit.text("на вкладке «Холст».", x, y + 41, Gui.DIM);
            y += 56;
            return;
        }
        Layer f = e.sel.get(0);
        for (String[] a : ANIMS) {
            if ((a[0].equals("type") || a[0].equals("marquee")) && !f.is("text")) continue;
            Layer.Anim on = f.anim(a[0]);
            g.toggle(a[1], x, y, w, on != null, () -> each("", l -> {
                Layer.Anim was = l.anim(a[0]);
                if (on != null) l.anims.remove(was);
                else if (was == null) {
                    Layer.Anim n = new Layer.Anim();
                    n.type = a[0];
                    l.anims.add(n);
                }
            }));
            y += 14;
            if (on == null) continue;
            anim(a[0], "speed", "Скорость", on.speed, 0.1, 5, 0.1, (n, v) -> n.speed = v);
            if (!a[0].equals("spin") && !a[0].equals("hue") && !a[0].equals("type") && !a[0].equals("marquee")) anim(a[0], "amount", "Сила", on.amount, 0, 5, 0.1, (n, v) -> n.amount = v);
            anim(a[0], "delay", "Пауза, с", on.delay, 0, 10, 0.1, (n, v) -> n.delay = v);
            y += 3;
        }
    }

    private void anim(String type, String key, String label, double v, double a, double b, double step, java.util.function.BiConsumer<Layer.Anim, Double> set) throws Exception {
        g.number(type + key, label, x + 6, y, w - 6, v, a, b, step, q -> each(type + key, l -> {
            Layer.Anim n = l.anim(type);
            if (n != null) set.accept(n, q);
        }));
        y += 14;
    }

    // ---------- вкладка «Холст» ----------

    private void boardTab() throws Exception {
        Board b = e.board;
        head("Размер");
        num("bw", "Ширина", b.w, 20, 1000, 10, v -> size(v, b.h));
        num("bh", "Высота", b.h, 20, 1000, 10, v -> size(b.w, v));
        num("ppb", "В мире, бл.", b.w / b.ppb, 0.2, 20, 0.1, v -> b.ppb = Layer.clamp(b.w / Math.max(0.05, v), 5, 2000));
        g.btn("По содержимому", x, y, w, 14, Kit.NORMAL, this::crop);
        y += 17;
        g.number("grid", "Шаг сетки", x, y, w, e.stage.gridStep, 1, 50, 1, v -> e.stage.gridStep = Layer.clamp(v, 1, 500));
        y += 14;
        tog("Обрезать по краю холста", b.clip, v -> b.clip = v);
        head("Как видна");
        num("balpha", "Видна, %", b.alpha * 100, 0, 100, 5, v -> b.alpha = Layer.clamp(v / 100, 0, 1));
        tog("Видна сквозь стены", b.through, v -> b.through = v);
        num("range", "Видна с, бл.", b.range, 4, 64, 1, v -> b.range = Layer.clamp(v, 2, 64));
        pickOne("Сзади", b.back, new String[] {"read", "mirror", "none"}, new String[] {"Текст", "Зерк.", "Нет"}, k -> b.back = k);
        head("Движение всей голограммы");
        String[] k = {"none", "bob", "sway"}, n = {"Стоит", "Плавает", "Качается"};
        pickOne("", b.move, k, n, v -> b.move = v);
        pickOne("", b.move, new String[] {"spin", "pulse"}, new String[] {"Крутится", "Дышит"}, v -> b.move = v);
        if (!b.move.equals("none")) {
            num("mspeed", "Скорость", b.moveSpeed, 0.1, 5, 0.1, v -> b.moveSpeed = v);
            if (!b.move.equals("spin")) num("mamount", "Сила", b.moveAmount, 0, 5, 0.1, v -> b.moveAmount = v);
        }
        head("Страницы: " + b.pages.size());
        if (b.pages.size() > 1) {
            num("ptime", "Секунд", b.pageTime, 1, 30, 0.5, v -> b.pageTime = Layer.clamp(v, 0.5, 600));
            pickOne("Смена", b.pageFx, new String[] {"fade", "slide", "none"}, new String[] {"Тает", "Едет", "Сразу"}, v -> b.pageFx = v);
        } else {
            kit.text("Добавить — слева внизу", x, y + 2, Gui.DIM);
            y += 14;
        }
    }

    /** Размер холста: фон на весь холст тянется вместе с ним. */
    private void size(double nw, double nh) {
        Board b = e.board;
        nw = Layer.clamp(nw, 8, 4000);
        nh = Layer.clamp(nh, 8, 4000);
        for (List<Layer> p : b.pages) for (Layer l : p) if (!l.is("text") && l.rot == 0 && Math.abs(l.x) < 1 && Math.abs(l.y) < 1 && Math.abs(l.w - b.w) < 1 && Math.abs(l.h - b.h) < 1) {
            l.w = nw;
            l.h = nh;
        }
        b.w = nw;
        b.h = nh;
        e.stage.fitted = false;
    }

    private void crop() {
        double x0 = 1e9, y0 = 1e9, x1 = -1e9, y1 = -1e9;
        for (List<Layer> p : e.board.pages) for (Layer l : p) {
            if (l.hide) continue;
            double m = l.is("shape") || l.is("image") ? l.glow : 0;
            x0 = Math.min(x0, l.x - m);
            y0 = Math.min(y0, l.y - m);
            x1 = Math.max(x1, l.x + l.w + m);
            y1 = Math.max(y1, l.y + l.h + m);
        }
        if (x1 < x0) return;
        e.edit("");
        for (List<Layer> p : e.board.pages) for (Layer l : p) {
            l.x -= x0;
            l.y -= y0;
        }
        e.board.w = Layer.clamp(Math.ceil(x1 - x0), 8, 4000);
        e.board.h = Layer.clamp(Math.ceil(y1 - y0), 8, 4000);
        e.stage.fitted = false;
    }

    // ---------- вкладка «Место» ----------

    static final double[] STEPS = {0.01, 0.1, 0.5, 1};
    int step = 1;

    private void placeTab() throws Exception {
        Board b = e.board;
        head("Как стоит");
        pickOne("", b.look, new String[] {"fixed", "full", "y"}, new String[] {"Статична", "К игроку", "По кругу"}, k -> b.look = k);
        kit.text(kit.fit(b.look.equals("fixed") ? "Стоит неподвижно, как вывеска" : b.look.equals("full") ? "Всегда лицом к каждому игроку" : "Поворачивается, но не наклоняется", (int) w), x, y + 1, Gui.DIM);
        y += 13;
        if (b.look.equals("fixed")) {
            num("yaw", "Поворот °", b.yaw, -180, 180, 5, v -> b.yaw = Editor.wrap(v));
            num("pitch", "Наклон °", b.pitch, -90, 90, 5, v -> b.pitch = Layer.clamp(v, -90, 90));
        }
        num("roll", "Крен °", b.roll, -180, 180, 5, v -> b.roll = Editor.wrap(v));
        head("Поставить");
        half("К стене", "К стене, полу или потолку, куда смотрит прицел", () -> e.put("wall"), "Передо мной", "В двух блоках перед тобой, лицом к тебе", () -> e.put("front"));
        half("Лицом ко мне", "Повернуть, не сдвигая", () -> e.put("face"), "К голограмме", "Перенести тебя к ней", () -> e.ask("goto"));
        if (e.place == null) return;
        head("Координаты");
        double bw = (w - 34) / 4;
        kit.text("Шаг", x, y + 3, Gui.SOFT);
        for (int i = 0; i < 4; i++) {
            int k = i;
            g.btn(i == 3 ? "1" : String.valueOf(STEPS[i]), x + 34 + i * bw, y, bw - 1, 13, step == i ? Kit.PRIMARY : Kit.NORMAL, () -> step = k);
        }
        y += 16;
        String[] n = {"Запад-восток", "Ниже-выше", "Север-юг"};
        for (int i = 0; i < 3; i++) {
            int k = i + 1;
            kit.text(n[i], x, y + 3, Gui.SOFT);
            String t = String.format(Locale.ROOT, "%.2f", e.place[k]);
            kit.text(t, x + w - 34 - kit.width(t), y + 3, Gui.W);
            g.btn("−", x + w - 31, y, 15, 13, Kit.NORMAL, () -> nudge(k, -STEPS[step]));
            g.btn("+", x + w - 15, y, 15, 13, Kit.NORMAL, () -> nudge(k, STEPS[step]));
            y += 15;
        }
        pickOne("Точка", b.anchor, new String[] {"center", "bottom"}, new String[] {"Центр", "Низ"}, v -> b.anchor = v);
        head("Название");
        g.field("rename", renaming == null ? e.tag : renaming, "", x, y, w - 46, 32, s -> renaming = s);
        g.btn("Сменить", x + w - 45, y, 45, 14, renaming != null && !renaming.equals(e.tag) ? Kit.PRIMARY : Kit.OFF, () -> {
            e.ask("rename", "to", renaming);
            renaming = null;
        });
        y += 18;
    }

    private String renaming;

    private void half(String a, String ha, Runnable ra, String b, String hb, Runnable rb) throws Exception {
        g.btn(a, x, y, w / 2 - 1, 14, Kit.NORMAL, ra);
        g.btn(b, x + w / 2, y, w / 2, 14, Kit.NORMAL, rb);
        if (g.over(x, y, w / 2 - 1, 14)) g.tip = ha;
        if (g.over(x + w / 2, y, w / 2, 14)) g.tip = hb;
        y += 16;
    }

    private void nudge(int k, double d) {
        e.editPlace("nudge");
        double[] p = e.place.clone();
        p[k] += d;
        e.place(p[1], p[2], p[3]);
    }

    private long sureAt;

    boolean sure() {
        return System.currentTimeMillis() - sureAt < 3000;
    }

    void deleteHolo() {
        if (sure()) {
            sureAt = 0;
            e.ask("delete");
        } else sureAt = System.currentTimeMillis();
    }

    // ---------- палитра ----------

    static final class Picker {
        String title;
        java.util.function.IntSupplier get;
        Consumer<Integer> set;
        double h, s, v, a;
        int shown;

        int get() {
            return get.getAsInt();
        }
    }

    Picker picker;
    private boolean picked;

    void pick(String title, java.util.function.IntSupplier get, Consumer<Integer> set) {
        Picker p = new Picker();
        p.title = title;
        p.get = get;
        p.set = set;
        p.h = 0.6;
        read(p, get.getAsInt());
        picker = p;
    }

    private static void read(Picker p, int c) {
        float[] q = java.awt.Color.RGBtoHSB(c >> 16 & 255, c >> 8 & 255, c & 255, null);
        if (q[1] > 0 && q[2] > 0) p.h = q[0]; // у серого оттенок прежний
        p.s = q[1];
        p.v = q[2];
        p.a = (c >>> 24) / 255.0;
        p.shown = c;
    }

    private void use(int c) {
        picker.shown = c;
        picker.set.accept(c);
        picked = true;
    }

    private int mix(Picker p) {
        return (int) Math.round(p.a * 255) << 24 | java.awt.Color.HSBtoRGB((float) p.h, (float) p.s, (float) p.v) & 0xFFFFFF;
    }

    private void palette(double h) throws Exception {
        Picker p = picker;
        if (p.get() != p.shown) read(p, p.get());
        int c = p.get();
        g.btn("‹ Назад", x, y, 46, 14, Kit.NORMAL, () -> picker = null);
        kit.text(kit.fit(p.title, (int) w - 78), x + 51, y + 3, Gui.GOLD);
        g.icon("pick", "Взять цвет с экрана", x + w - 18, y, 18, 14, false, true, () -> e.stage.startSample(q -> use(q & 0xFFFFFF | c & 0xFF000000)));
        y += 18;
        double sh = Math.min(92, h - 150), sw = w - 18;
        int pure = 0xFF000000 | java.awt.Color.HSBtoRGB((float) p.h, 1, 1);
        kit.rect(x, y, sw, sh, 0xFF050A24);
        kit.quad(x + 1, y + 1, sw - 2, sh - 2, 0xFFFFFFFF, pure, pure, 0xFFFFFFFF);
        kit.quad(x + 1, y + 1, sw - 2, sh - 2, 0, 0, 0xFF000000, 0xFF000000);
        double px = x + 1 + (sw - 2) * p.s, py = y + 1 + (sh - 2) * (1 - p.v), y0 = y;
        kit.rect(px - 3, py - 1, 6, 2, 0xFF000000);
        kit.rect(px - 1, py - 3, 2, 6, 0xFF000000);
        kit.rect(px - 2.5, py - 0.5, 5, 1, 0xFFFFFFFF);
        kit.rect(px - 0.5, py - 2.5, 1, 5, 0xFFFFFFFF);
        g.area(x, y, sw, sh).pull = (ux, uy) -> {
            p.s = Layer.clamp((ux - x - 1) / (sw - 2), 0, 1);
            p.v = Layer.clamp(1 - (uy - y0 - 1) / (sh - 2), 0, 1);
            use(mix(p));
        };
        double hx = x + w - 14;
        kit.rect(hx - 1, y, 14, sh, 0xFF050A24);
        for (int i = 0; i < 6; i++) {
            int a = 0xFF000000 | java.awt.Color.HSBtoRGB(i / 6f, 1, 1), b = 0xFF000000 | java.awt.Color.HSBtoRGB((i + 1) / 6f, 1, 1);
            kit.quad(hx, y + 1 + (sh - 2) * i / 6.0, 12, (sh - 2) / 6.0, a, a, b, b);
        }
        kit.rect(hx - 2, y + (sh - 2) * p.h, 16, 3, 0xFF000000);
        kit.rect(hx - 1, y + 1 + (sh - 2) * p.h, 14, 1, 0xFFFFFFFF);
        g.area(hx - 2, y, 16, sh).pull = (ux, uy) -> {
            p.h = Layer.clamp((uy - y0 - 1) / (sh - 2), 0, 0.9999);
            if (p.s < 0.02) p.s = 1; // из серого оттенком не выйти
            if (p.v < 0.02) p.v = 1;
            use(mix(p));
        };
        y += sh + 4;
        // непрозрачность
        g.checker(x, y, w, 10, 5);
        kit.quad(x, y, w, 10, c & 0xFFFFFF, c | 0xFF000000, c | 0xFF000000, c & 0xFFFFFF);
        kit.rect(x + (w - 3) * p.a, y - 1, 3, 12, 0xFF000000);
        kit.rect(x + 1 + (w - 3) * p.a, y, 1, 10, 0xFFFFFFFF);
        g.area(x, y - 1, w, 12).pull = (ux, uy) -> {
            p.a = Layer.clamp((ux - x - 1) / (w - 3), 0, 1);
            use(mix(p));
        };
        if (g.over(x, y - 1, w, 12)) g.tip = "Непрозрачность";
        y += 14;
        g.swatch(c, x, y, 30, 14, false, () -> { });
        kit.text("#", x + 34, y + 3, Gui.SOFT);
        g.field("hex", String.format("%06X", c & 0xFFFFFF), "RRGGBB", x + 41, y, 52, 7, s -> {
            String t = s.replace("#", "").trim();
            if (t.matches("[0-9a-fA-F]{6}")) use(Integer.parseInt(t, 16) | (int) Math.round(p.a * 255) << 24);
        });
        g.number("pa", "", x + 40, y, w - 40, Math.round(p.a * 100), 0, 100, 1, v -> {
            p.a = Layer.clamp(v / 100, 0, 1);
            use(mix(p));
        });
        y += 18;
        swatches(true);
    }

    /** Готовые и недавние цвета; palette — для открытой палитры, иначе меняют основную краску. */
    private void swatches(boolean palette) {
        double s = w / 12;
        List<Integer> l = new ArrayList<>();
        for (int c : COLORS) l.add(c);
        l.addAll(RECENT);
        for (int i = 0; i < l.size(); i++) {
            int c = l.get(i);
            double sx = x + i % 12 * s, sy = y + i / 12 * 13 + (i >= 24 ? 3 : 0);
            g.swatch(c, sx, sy, s - 1, 12, !palette && c == color, () -> {
                if (palette) use(c & 0xFFFFFF | (c >>> 24 == 255 ? picker.get() & 0xFF000000 : c & 0xFF000000));
                else color = c;
            });
        }
        y += (l.size() + 11) / 12 * 13 + 5;
    }

    // ---------- всплывающие списки ----------

    private static final class Popup {
        double x, y, w, scroll;
        List<String> items;
        Consumer<String> pick;
        boolean shapes;
    }

    private Popup popup;

    boolean closePopup() {
        boolean was = popup != null || picker != null;
        if (popup != null) popup = null;
        else picker = null;
        return was;
    }

    private void list(double px, double py, double pw, List<String> items, Consumer<String> pick) {
        popup = new Popup();
        popup.x = px;
        popup.y = py;
        popup.w = pw;
        popup.items = items;
        popup.pick = pick;
    }

    void holos(double px, double py) {
        List<String> l = new ArrayList<>(e.ids);
        l.sort((a, b) -> Double.compare(e.far.getOrDefault(a, 1e9), e.far.getOrDefault(b, 1e9)));
        if (l.isEmpty()) {
            e.say("Голограмм ещё нет — создай кнопкой «+»", false);
            return;
        }
        List<String> t = new ArrayList<>();
        for (String s : l) t.add(e.far.containsKey(s) ? s + "  · " + Math.round(e.far.get(s)) + " бл." : s);
        World.Item aim = e.world.aim(1);
        if (aim != null && !aim.tag.equals(e.tag)) t.add(0, "В прицеле: " + aim.tag);
        list(px, py, 150, t, s -> e.pick(s.startsWith("В прицеле: ") ? s.substring(11) : s.contains("  · ") ? s.substring(0, s.indexOf("  · ")) : s));
    }

    private static final String PASTE = "Из буфера обмена (Ctrl+V)", FOLDER = "Открыть папку с картинками…", LOCAL = "С компьютера: ";

    void files(String kind, double px, double py, Consumer<String> pick) {
        List<String> l = new ArrayList<>();
        if (kind.equals("fonts")) l.add("Шрифт игры");
        File dir = e.stage.folder();
        if (kind.equals("images")) {
            l.add(PASTE);
            File[] f = dir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).matches(".*\\.(png|jpe?g)"));
            if (f != null) for (File q : f) l.add(LOCAL + q.getName());
            l.add(FOLDER);
        }
        for (String s : e.files.getOrDefault(kind, List.of())) if (!s.startsWith("paint_")) l.add(s);
        if (l.isEmpty()) {
            e.say("Видео нет: положи .mjv в папку videos на сервере", true);
            return;
        }
        list(px, py, 190, l, s -> {
            if (s.equals("Шрифт игры")) pick.accept("");
            else if (s.equals(PASTE)) e.stage.pasteImage();
            else if (s.equals(FOLDER)) org.lwjgl.Sys.openURL(dir.toURI().toString());
            else if (s.startsWith(LOCAL)) {
                File f = new File(dir, s.substring(LOCAL.length()));
                try {
                    byte[] d = Files.readAllBytes(f.toPath());
                    e.upload("pic_" + clean(f.getName(), d), d);
                } catch (java.io.IOException x) {
                    e.say("Не читается: " + x.getMessage(), true);
                }
            } else pick.accept(s);
        });
    }

    /** Имя файла для сервера: латиница, цифры, точка. */
    private static String clean(String n, byte[] d) {
        String ext = n.toLowerCase(Locale.ROOT).endsWith(".png") ? ".png" : ".jpg", s = n.substring(0, n.lastIndexOf('.')).replaceAll("[^A-Za-z0-9_-]+", "_");
        if (s.replace("_", "").isEmpty()) s = Integer.toHexString(n.hashCode());
        // разные картинки с одним названием не перезапишут друг друга
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(d);
        return s.substring(0, Math.min(40, s.length())) + "_" + Long.toHexString(c.getValue()) + ext;
    }

    void shapes(double px, double py) {
        list(px, py, 112, Arrays.asList(Shapes.NAMES), s -> {
            e.stage.newShape = Shapes.ALL[Arrays.asList(Shapes.NAMES).indexOf(s)];
            e.stage.tool = "shape";
        });
        popup.shapes = true;
    }

    void popup() throws Exception {
        Popup p = popup;
        if (p == null) return;
        g.areas.clear(); // под списком ничего не нажать
        g.area(0, 0, e.uw, e.uh).press = () -> popup = null;
        double rh = p.shapes ? 17 : 14, vis = Math.min(p.items.size(), (int) ((e.uh - 40) / rh)), h = vis * rh + 8;
        double px = Math.max(2, Math.min(p.x, e.uw - p.w - 4)), py = Math.max(2, Math.min(p.y, e.uh - h - 4)), max = (p.items.size() - vis) * rh;
        p.scroll = Layer.clamp(p.scroll, 0, max);
        kit.box(px, py, p.w, h, 1);
        g.area(px, py, p.w, h).press = () -> { };
        g.area(px, py, p.w, h).wheel = d -> p.scroll = Layer.clamp(p.scroll - d * rh * 2, 0, max);
        g.clip(px + 3, py + 4, p.w - 6, vis * rh);
        g.tip = "";
        for (int i = 0; i < p.items.size(); i++) {
            String s = p.items.get(i);
            double ry = py + 4 + i * rh - p.scroll;
            if (ry + rh < py || ry > py + h) continue;
            boolean hot = g.over(px + 3, ry, p.w - 6, rh);
            if (hot) {
                kit.rect(px + 3, ry, p.w - 6, rh, 0xFF2E5BFF);
                g.tip = s;
            }
            double tx = px + 7;
            if (p.shapes) {
                e.stage.mini(Shapes.ALL[i], tx, ry + 2, 13, 13);
                tx += 18;
            }
            kit.text(kit.fit(s, (int) (p.w - 14 - (tx - px - 7))), tx, ry + (rh - 8) / 2, hot ? Gui.W : Gui.SOFT);
            g.area(px + 3, ry, p.w - 6, rh).press = () -> {
                popup = null;
                p.pick.accept(s);
            };
        }
        g.noClip();
        g.bar(px + p.w - 5, py + 4, vis * rh, p.scroll, max);
    }
}
