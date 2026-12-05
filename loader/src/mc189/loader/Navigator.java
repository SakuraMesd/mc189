package mc189.loader;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Навигатор (окно клиента "navigator", docs/UI-V1.md §4): все точки из MARKS списком — вкладки Все · Планеты
 * (солнце и планеты) · Станции · Корабли · Точки, сортировка по расстоянию от камеры (каждый кадр), выбранная как
 * маршрут — с меткой «МАРШРУТ». Справа подробности и кнопки: маршрут вкл/выкл, автопилот и варп в сторону
 * (только пилоту; автопилот и варп закрывают окно). Те же действия, что у меню по ПКМ ({@link Nav#toggleRoute} и др.).
 * Открывается клавишей M в космосе и сервером (NATIVE "navigator", команда /nav без аргументов).
 */
final class Navigator extends ListWindow {
    static final String[][] TABS = {{"all", "Все"}, {"planets", "Планеты"}, {"stations", "Станции"}, {"ships", "Корабли"}, {"points", "Точки"}};
    static final String B_ROUTE = "route", B_AUTO = "auto", B_WARP = "warp";

    String tab = "all";
    boolean first = true;

    @Override
    public String id() {
        return "navigator";
    }

    static boolean inTab(String tab, Nav.Mark m) {
        switch (tab) {
            case "planets": return m.kind <= 1;
            case "stations": return m.kind == 2;
            case "ships": return m.kind == 3;
            case "points": return m.kind == 4;
            default: return true;
        }
    }

    static String icon(int kind) {
        switch (kind) {
            case 0: return "star";
            case 1: return "planet";
            case 2: return "station";
            case 3: return "ship";
            default: return "point";
        }
    }

    /** Точки, которые показываем: все, кроме корабля, в котором сидишь. */
    static List<Nav.Mark> marks() {
        Pilot p = Ships.pilot;
        String own = p != null ? "ship" + p.id : null;
        List<Nav.Mark> out = new ArrayList<Nav.Mark>();
        for (Nav.Mark m : Nav.marks) if (!m.id.equals(own)) out.add(m);
        return out;
    }

    static String coords(Nav.Mark m) {
        return Math.round(m.x) + " " + Math.round(m.y) + " " + Math.round(m.z);
    }

    @Override
    void refresh() {
        setModel(build());
    }

    UiModel build() {
        UiModel u = new UiModel();
        u.id = "navigator";
        u.title = "Навигатор";
        List<Nav.Mark> all = marks();
        String nav = Nav.navId;
        Nav.Mark route = null;
        for (Nav.Mark m : all) if (m.id.equals(nav)) route = m;
        u.subtitle = "Точек: " + all.size() + (route != null ? " · Маршрут: " + route.name : "");
        boolean space = Space.active && !all.isEmpty();
        if (space) {
            for (String[] t : TABS) {
                int n = 0;
                for (Nav.Mark m : all) if (inTab(t[0], m)) n++;
                UiModel.Tab tb = new UiModel.Tab();
                tb.id = t[0];
                tb.label = t[1] + " " + n;
                tb.active = t[0].equals(tab);
                u.tabs.add(tb);
            }
        }
        List<Nav.Mark> list = new ArrayList<Nav.Mark>();
        final java.util.Map<Nav.Mark, Double> dist = new java.util.IdentityHashMap<Nav.Mark, Double>();
        if (space) for (Nav.Mark m : all) if (inTab(tab, m)) {
            list.add(m);
            dist.put(m, Nav.distTo(m));
        }
        Collections.sort(list, new Comparator<Nav.Mark>() {
            public int compare(Nav.Mark a, Nav.Mark b) {
                return Double.compare(dist.get(a), dist.get(b));
            }
        });
        for (Nav.Mark m : list) {
            UiModel.Item it = new UiModel.Item();
            it.key = m.id;
            it.icon = icon(m.kind);
            it.title = m.name;
            it.sub = Nav.kindName(m.kind);
            it.right = Nav.dist(dist.get(m));
            it.color = m.kind == 2 || m.kind == 4 ? -1 : m.color;
            if (m.id.equals(nav)) it.badge = "Маршрут";
            u.items.add(it);
        }
        u.empty = space ? "В этой вкладке точек нет" : "Навигация работает в космосе";
        // выбор по умолчанию: маршрут, иначе ближайшая
        if (first && route != null && u.indexOf(route.id) >= 0) {
            selKey = route.id;
            wantVisible = true;
        }
        first = false;
        u.selected = u.items.isEmpty() ? null : u.items.get(0).key;
        Nav.Mark sel = null;
        String sk = selKey != null && u.indexOf(selKey) >= 0 ? selKey : u.selected;
        for (Nav.Mark m : list) if (m.id.equals(sk)) sel = m;
        if (sel != null) {
            UiModel.Detail d = new UiModel.Detail();
            d.title = sel.name;
            d.subtitle = Nav.kindName(sel.kind);
            row(d, "Расстояние", Nav.dist(dist.get(sel)), Ui.TEXT);
            row(d, "Радиус", sel.radius >= 1 ? Math.round(sel.radius) + " км" : "—", Ui.TEXT);
            row(d, "Координаты", coords(sel), Ui.TEXT);
            if (sel.id.equals(nav)) row(d, "Сейчас", "маршрут", Ui.ROUTE);
            d.text = sel.info == null || sel.info.isEmpty() ? "Описания нет." : sel.info;
            u.detail = d;
        }
        boolean pilot = Ships.pilot != null;
        boolean isRoute = sel != null && sel.id.equals(nav);
        button(u, B_ROUTE, isRoute ? "Снять маршрут" : "Проложить маршрут", "primary", sel != null);
        button(u, B_AUTO, "Автопилот", "normal", sel != null && pilot);
        button(u, B_WARP, "Варп в сторону", "normal", sel != null && Nav.warpDrive());
        button(u, "close", "Закрыть", "normal", true);
        u.hint = "Стрелки, колесо — выбор · Enter — маршрут · Tab — вкладка · M / Esc — закрыть"
                + (pilot ? "" : " · автопилот и варп — в корабле");
        return u;
    }

    static void row(UiModel.Detail d, String k, String v, int color) {
        UiModel.Row r = new UiModel.Row();
        r.key = k;
        r.value = v;
        r.color = color;
        d.rows.add(r);
    }

    static void button(UiModel u, String id, String label, String style, boolean on) {
        UiModel.Button b = new UiModel.Button();
        b.id = id;
        b.label = label;
        b.style = style;
        b.enabled = on;
        u.buttons.add(b);
    }

    @Override
    void onSelect(String key) {
        // выбор — только у нас; маршрут прокладывает кнопка
    }

    @Override
    void onTab(String id) {
        tab = id;
        setModel(build());
    }

    @Override
    void onButton(String id, String key) {
        Nav.Mark m = Nav.find(key);
        if (m == null) return;
        if (id.equals(B_ROUTE)) {
            Nav.toggleRoute(m);
        } else if (id.equals(B_AUTO)) {
            if (Nav.autoTo(m)) requestClose();
        } else if (id.equals(B_WARP)) {
            if (Nav.warpDrive() && Nav.warpTo(m)) requestClose();
        }
    }

    /** M закрывает навигатор (той же клавишей, что открыла). */
    @Override
    boolean extraKey(char c, int code) {
        if (code == 50) { // M
            requestClose();
            return true;
        }
        return false;
    }

    @Override
    public void close() {}
}
