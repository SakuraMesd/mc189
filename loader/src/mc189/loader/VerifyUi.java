package mc189.loader;

import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * Проверка окон интерфейса v1 без окна игры (docs/UI-V1.md §5): разбор JSON окна в модель, Mc189Screen загружается и
 * передаёт события, колесо/стрелки/вкладки меняют выбор, кнопки шлют правильные пакеты, SHOW/CLOSE/NATIVE сервера,
 * навигатор (вкладки, маршрут, варп, автопилот); картинки game/ui-hangar-test.png и game/ui-navigator-test.png.
 */
final class VerifyUi {
    /** Картинки: null — не делали (с OptiFine), true/false — получились ли. */
    static Boolean shotOk;

    /** Пример ангара с двумя кораблями (как пришлёт сервер). */
    static String hangarJson(String selected, boolean second) {
        return "{\"id\":\"hangar\",\"type\":\"list\",\"title\":\"Ангар\",\"subtitle\":\"Кораблей: " + (second ? 2 : 1) + "\","
                + "\"tabs\":[{\"id\":\"all\",\"label\":\"Все\",\"active\":true},{\"id\":\"world\",\"label\":\"В мире\"}],"
                + "\"items\":[{\"key\":\"ship11\",\"icon\":\"ship\",\"title\":\"Корабль 11\",\"sub\":\"В мире · 420 км\",\"right\":\"88%\",\"color\":\"#9FB4FF\",\"dim\":false}"
                + (second ? ",{\"key\":\"ship12\",\"icon\":\"ship\",\"title\":\"Корабль 12\",\"sub\":\"Уничтожен · ещё 42 с\",\"right\":\"0%\",\"color\":\"#9FB4FF\",\"dim\":true}" : "")
                + "],\"selected\":\"" + selected + "\",\"empty\":\"Кораблей нет. Стартовый корабль выдаётся при первом входе\","
                + "\"detail\":{\"title\":\"Corabll\",\"subtitle\":\"Корвет · боевой\","
                + "\"rows\":[[\"Состояние\",\"В мире\"],[\"Место\",\"Космос · 1520 64 -830\"],[\"Скорость\",\"30 км/с · форсаж 50\"],[\"Поворот\",\"×1.0\"],[\"Варп\",\"готов · зарядка 5 с\"]],"
                + "\"bars\":[{\"label\":\"Корпус\",\"value\":350,\"max\":400,\"color\":\"#E04848\"},{\"label\":\"Щит\",\"value\":100,\"max\":100,\"color\":\"#48A8E8\"}],"
                + "\"slots\":[{\"label\":\"Двигатель\",\"value\":\"Двигатель I\",\"dim\":false},{\"label\":\"Варп\",\"value\":\"Варп-привод I\",\"dim\":false},"
                + "{\"label\":\"Защита\",\"value\":\"Щит I\",\"dim\":false},{\"label\":\"Оружие\",\"value\":\"Лазер I\",\"dim\":false},"
                + "{\"label\":\"Оружие\",\"value\":\"— пусто —\",\"dim\":true},{\"label\":\"Отсек\",\"value\":\"Трюм I\",\"dim\":false}],"
                + "\"text\":\"Стартовый корвет. Модули пока ставит оператор (/ship fit).\",\"unknown\":42},"
                + "\"buttons\":[{\"id\":\"call\",\"label\":\"Вызвать\",\"style\":\"primary\",\"enabled\":true},"
                + "{\"id\":\"store\",\"label\":\"Убрать в ангар\",\"style\":\"normal\",\"enabled\":true},"
                + "{\"id\":\"route\",\"label\":\"Маршрут к кораблю\",\"style\":\"normal\",\"enabled\":false},"
                + "{\"id\":\"close\",\"label\":\"Закрыть\",\"style\":\"normal\",\"enabled\":true}],"
                + "\"hint\":\"Стрелки — выбор · Enter — вызвать · H / Esc — закрыть\"}";
    }

    /** Окно навыков как его шлёт сервер (docs/SKILLS.md §5) — для проверки и картинки. */
    static String skillsJson() {
        String[][] sk = {{"melee", "Ближний бой", "Скоро", "1", "true"}, {"endurance", "Выносливость", "Уровень 27 · 40 %", "27", "false"},
                {"plasma", "Плазменное оружие", "Скоро", "1", "true"}, {"piloting", "Пилотирование", "Уровень 41 · 12 %", "41", "false"},
                {"ship_weapons", "Корабельное оружие", "Скоро", "1", "true"}, {"navigation", "Навигация", "Уровень 33 · 77 %", "33", "false"},
                {"mining", "Шахтёрство", "Уровень 52 · 63 %", "52", "false"}, {"gathering", "Сбор растений", "Уровень 18 · 5 %", "18", "false"},
                {"hunting", "Охота", "Скоро", "1", "true"}, {"engineering", "Инженерия", "Скоро", "1", "true"},
                {"gunsmith", "Оружейник", "Скоро", "1", "true"}, {"cooking", "Кулинария", "Скоро", "1", "true"}, {"chemistry", "Химия", "Скоро", "1", "true"}};
        StringBuilder it = new StringBuilder();
        for (String[] k : sk)
            it.append(it.length() > 0 ? "," : "").append("{\"key\":\"").append(k[0]).append("\",\"icon\":\"").append(k[0]).append("\",\"title\":\"").append(k[1])
                    .append("\",\"sub\":\"").append(k[2]).append("\",\"right\":\"").append(k[3]).append("\",\"dim\":").append(k[4]).append("}");
        return "{\"id\":\"skills\",\"type\":\"list\",\"title\":\"Навыки\",\"subtitle\":\"Общий уровень 187 · опыт 1 284 330\","
                + "\"tabs\":[{\"id\":\"all\",\"label\":\"Все\",\"active\":true},{\"id\":\"combat\",\"label\":\"Боевые\"},{\"id\":\"pilot\",\"label\":\"Пилотирование\"},"
                + "{\"id\":\"gather\",\"label\":\"Добыча\"},{\"id\":\"craft\",\"label\":\"Ремёсла\"}],"
                + "\"items\":[" + it + "],\"selected\":\"mining\","
                + "\"detail\":{\"title\":\"Шахтёрство\",\"subtitle\":\"Добыча\","
                + "\"rows\":[[\"Уровень\",\"52\"],[\"Опыт\",\"113 405\"],[\"До следующего\",\"4 377\"],[\"Откуда опыт\",\"ломать руду и камень\"]],"
                + "\"bars\":[{\"label\":\"До уровня 53\",\"value\":7510,\"max\":11887,\"color\":\"#4C6EF5\"}],"
                + "\"slots_title\":\"Бонусы\","
                + "\"slots\":[{\"label\":\"Двойная добыча\",\"value\":\"26 %\",\"dim\":false},{\"label\":\"Спешка I\",\"value\":\"с 40 ур.\",\"dim\":false},"
                + "{\"label\":\"Спешка II\",\"value\":\"на 80 ур.\",\"dim\":true},{\"label\":\"Мастер\",\"value\":\"на 99 ур.\",\"dim\":true}],"
                + "\"text\":\"Руды дают больше опыта, чем камень. За блоки, поставленные игроками, опыта нет.\"},"
                + "\"buttons\":[{\"id\":\"close\",\"label\":\"Закрыть\",\"style\":\"normal\",\"enabled\":true}],"
                + "\"hint\":\"Стрелки — выбор · Tab — ветка · K / Esc — закрыть\"}";
    }

    /** Пакет MC189|UiC → «ОП арг арг» (пустая строка — ""). */
    static String show(byte[] b) {
        String[] ops = {"?", "OPEN", "SELECT", "BUTTON", "CLOSED"};
        StringBuilder s = new StringBuilder(b[0] >= 1 && b[0] <= 4 ? ops[b[0]] : "op" + b[0]);
        int[] at = {1};
        while (at[0] < b.length) {
            String a = Nav.str(b, at);
            s.append(' ').append(a.isEmpty() ? "\"\"" : a);
        }
        return s.toString();
    }

    static String all(List<byte[]> l) {
        StringBuilder s = new StringBuilder();
        for (byte[] b : l) s.append(s.length() > 0 ? ", " : "").append(b.length > 0 && b[0] == 5 ? Verify.pk(b) : b.length == 1 && b[0] == 4 ? "WARP" : show(b));
        return s.toString();
    }

    static byte[] srv(int op, String s) {
        return Screens.packet(op, s);
    }

    /** Точки для навигатора: солнце, 9 планет, станция, точка (12). Камера в нуле. */
    static List<Nav.Mark> twelve() {
        List<Nav.Mark> l = new ArrayList<Nav.Mark>();
        l.add(Verify.mark("sun", "Солнце", 30000, 2000, -52000, 1200, 0xFFD040, 0, "Звезда системы. Радиус 1200 км."));
        String[] pn = {"Зелёная", "Пустынная", "Марс", "Ледяная", "Грибная", "Океан", "Вулканическая", "Энд", "Газовый гигант"};
        int[] pc = {0x40C040, 0xE0C070, 0xD05030, 0xA0E0FF, 0xC060C0, 0x3070E0, 0xFF6020, 0xE0E0A0, 0xE0A060};
        for (int i = 0; i < pn.length; i++) {
            double a = i * 0.7, r = 2500 + i * 6100;
            l.add(Verify.mark("planet" + i, pn[i], Math.cos(a) * r, 64, Math.sin(a) * r, 150 + i * 40, pc[i], 1,
                    "Планета: " + pn[i] + ". Радиус " + (150 + i * 40) + " км."));
        }
        l.get(1).info = "Планета: Зелёная. Радиус 150 км. Леса, реки и мягкий климат — лучшее место для первой базы.";
        l.add(Verify.mark("hub", "Станция", 350, 120, 480, 0, 0xFFFFFF, 2, "Станция-хаб: торговля, верфь, обучение."));
        l.add(Verify.mark("p_belt", "Пояс астероидов", -9000, 80, 4000, 600, 0xB0B0B0, 4, "Руда и лёд. Опасно: метеоры."));
        return l;
    }

    static int run(ClassLoader lcl) {
        int fail = 0;
        Pilot keepP = Ships.pilot;
        boolean keepSpace = Space.active;
        List<byte[]> sent = new ArrayList<byte[]>();
        try {
            byte[] selection = {1, 0,0,0,1, (byte)0xff,(byte)0xfe,(byte)0xa0,0x60, 0,0,0,3, 0};
            BuilderSelection.clear();
            BuilderSelection.onPayload(selection);
            boolean okSelection = Arrays.equals(BuilderSelection.first, new int[] {1, -90016, 3}) && BuilderSelection.second == null;
            BuilderSelection.onPayload(new byte[] {1, 0}); // неполный пакет не должен повредить прежнее выделение
            okSelection &= Arrays.equals(BuilderSelection.first, new int[] {1, -90016, 3});
            BuilderSelection.onPayload(new byte[] {0, 0});
            okSelection &= BuilderSelection.first == null && BuilderSelection.second == null;
            System.out.println("VERIFY: рамка редактора: координаты, неполный пакет, очистка" + (okSelection ? " — верно" : " — НЕВЕРНО"));
            if (!okSelection) fail++;
            // 1. JSON → модель
            UiModel m = UiModel.parse(hangarJson("ship11", true));
            boolean okJson = m.id.equals("hangar") && m.title.equals("Ангар") && m.tabs.size() == 2 && m.tabs.get(0).active
                    && m.items.size() == 2 && m.items.get(1).dim && m.items.get(0).color == 0x9FB4FF && "ship11".equals(m.selected)
                    && m.detail != null && m.detail.rows.size() == 5 && m.detail.bars.size() == 2 && m.detail.bars.get(0).max == 400
                    && m.detail.bars.get(0).color == 0xE04848 && m.detail.slots.size() == 6 && m.detail.slots.get(4).dim
                    && m.buttons.size() == 4 && !m.buttons.get(2).enabled && "primary".equals(m.buttons.get(0).style);
            UiModel bare = UiModel.parse("{\"id\":\"x\"}");
            okJson &= bare.items.isEmpty() && bare.detail == null && bare.selected == null && bare.type.equals("list");
            System.out.println("VERIFY: ui JSON окна → модель: строк " + m.items.size() + ", вкладок " + m.tabs.size() + ", подробности "
                    + (m.detail == null ? "нет" : m.detail.rows.size() + "/" + m.detail.bars.size() + "/" + m.detail.slots.size()) + ", кнопок "
                    + m.buttons.size() + (okJson ? " — верно" : " — НЕВЕРНО"));
            if (!okJson) fail++;

            // 2. Mc189Screen: загружается, создаётся, события доходят, игра не на паузе
            final List<String> evs = new ArrayList<String>();
            Function<Object[], Object> fn = new Function<Object[], Object>() {
                public Object apply(Object[] e) {
                    evs.add(String.valueOf(e[0]) + (e.length > 1 ? ":" + e[1] : ""));
                    return null;
                }
            };
            Class<?> cs = Class.forName("Mc189Screen", true, lcl);
            Object scr = cs.getConstructor(Function.class).newInstance(fn);
            boolean sub = Class.forName("axu", false, lcl).isInstance(scr);
            boolean pause = (Boolean) cs.getMethod("d").invoke(scr);
            java.lang.reflect.Method key = cs.getDeclaredMethod("a", char.class, int.class);
            key.setAccessible(true);
            key.invoke(scr, 'm', 50);
            java.lang.reflect.Method clk = cs.getDeclaredMethod("a", int.class, int.class, int.class);
            clk.setAccessible(true);
            clk.invoke(scr, 10, 10, 0);
            cs.getMethod("a", int.class, int.class, float.class).invoke(scr, 1, 2, 0.5f);
            cs.getMethod("m").invoke(scr);
            boolean okScr = sub && !pause && evs.toString().equals("[key:m, click:0, draw:0.5, closed]");
            System.out.println("VERIFY: ui Mc189Screen загружен и создан: GuiScreen " + sub + ", пауза " + pause + ", события " + evs
                    + (okScr ? " — верно" : " — НЕВЕРНО"));
            if (!okScr) fail++;

            // 3. окно сервера: SHOW → окно; стрелки, колесо, клик, вкладка, Enter, кнопки, крестик
            Screens.reset();
            Screens.headless = true;
            Screens.testFont = null;
            Screens.sink = sent;
            Nav.sink = sent;
            Screens.onPayload(srv(Screens.S_SHOW, hangarJson("ship11", true)));
            ServerWindow sw = Screens.current instanceof ServerWindow ? (ServerWindow) Screens.current : null;
            boolean opened = sw != null && sw.id().equals("hangar") && "ship11".equals(sw.selKey);
            StringBuilder sel = new StringBuilder();
            if (sw != null) {
                sw.size(1280, 720);
                sw.key('\0', 208);                    // ↓ → ship12
                sel.append(sw.selKey);
                sw.key('\0', 208);                    // ↓ на последней — без изменений
                sw.wheel(0, 0, 120);                  // колесо вверх (над списком) → ship11
                sel.append(' ').append(sw.selKey);
                sw.layout();
                int sc = sw.sc;
                sw.click((sw.lx + 30) * sc, (sw.ly + 3 + (ListWindow.RH + ListWindow.RG) + 10) * sc, 0); // клик по 2-й строке
                sel.append(' ').append(sw.selKey);
                sw.key('\t', 15);                     // Tab → вкладка «В мире»
                sw.key('\r', 28);                     // Enter → «Вызвать»
                List<int[]> br = sw.buttonRects(null);
                int[] r2 = br.get(2), r1 = br.get(1);
                sw.click((r2[0] + 4) * sc, (r2[1] + 4) * sc, 0); // недоступная — ничего
                sw.click((r1[0] + 4) * sc, (r1[1] + 4) * sc, 0); // «Убрать в ангар»
                int[] cb = sw.closeBox();
                sw.click((cb[0] + 4) * sc, (cb[1] + 4) * sc, 0); // крестик → CLOSED
            }
            boolean closed = Screens.current == null;
            String p1 = all(sent);
            boolean okSrv = opened && closed && sel.toString().equals("ship12 ship11 ship12")
                    && p1.equals("SELECT hangar ship12, SELECT hangar ship11, SELECT hangar ship12, BUTTON hangar tab:world ship12, "
                    + "BUTTON hangar call ship12, BUTTON hangar store ship12, CLOSED hangar");
            System.out.println("VERIFY: ui окно сервера: выбор " + sel + ", пакеты: " + p1 + (okSrv ? " — верно" : " — НЕВЕРНО"));
            if (!okSrv) fail++;

            // 4. обновление SHOW сохраняет выбор, если ключ есть; CLOSE сервера — без CLOSED; кнопка «Закрыть» — без запроса
            sent.clear();
            // запоздалый SHOW только что закрытого окна (без нового запроса) — не открывается, серверу CLOSED
            Screens.onPayload(srv(Screens.S_SHOW, hangarJson("ship11", true)));
            boolean late = Screens.current == null && all(sent).equals("CLOSED hangar");
            sent.clear();
            Screens.reqId = "hangar"; // игрок снова попросил окно (H)
            Screens.reqNs = System.nanoTime();
            Screens.onPayload(srv(Screens.S_SHOW, hangarJson("ship11", true)));
            sw = (ServerWindow) Screens.current;
            sw.size(1280, 720);
            sw.key('\0', 208); // → ship12 (SELECT)
            Screens.onPayload(srv(Screens.S_SHOW, hangarJson("ship11", true)));
            boolean keep1 = Screens.current == sw && "ship12".equals(sw.selKey);
            Screens.onPayload(srv(Screens.S_SHOW, hangarJson("ship11", false)));
            boolean keep2 = Screens.current == sw && "ship11".equals(sw.selKey);
            Screens.onPayload(srv(Screens.S_CLOSE, "other"));
            boolean keep3 = Screens.current == sw;
            Screens.onPayload(srv(Screens.S_CLOSE, "hangar"));
            boolean gone = Screens.current == null;
            Screens.reqNs = System.nanoTime(); // снова попросил
            Screens.onPayload(srv(Screens.S_SHOW, hangarJson("ship11", true)));
            sw = (ServerWindow) Screens.current;
            sw.press(sw.m.button("close"));
            boolean gone2 = Screens.current == null;
            Screens.onPayload(srv(Screens.S_NATIVE, "navigator"));
            boolean nat = Screens.current instanceof Navigator;
            Screens.close(Screens.current);
            String p2 = all(sent);
            boolean okUpd = late && keep1 && keep2 && keep3 && gone && gone2 && nat && Screens.current == null
                    && p2.equals("SELECT hangar ship12, CLOSED hangar");
            System.out.println("VERIFY: ui SHOW-обновление: выбор сохранён " + keep1 + ", пропал → из JSON " + keep2 + "; CLOSE чужого id "
                    + keep3 + ", CLOSE hangar " + gone + "; «Закрыть» " + gone2 + "; NATIVE navigator " + nat + "; пакеты: " + p2
                    + (okUpd ? " — верно" : " — НЕВЕРНО"));
            if (!okUpd) fail++;
            // OPEN (клавиша H)
            sent.clear();
            Screens.send(Screens.C_OPEN, "hangar");
            byte[] op = sent.get(0);
            boolean okOpen = Arrays.equals(op, new byte[] {1, 6, 'h', 'a', 'n', 'g', 'a', 'r'});
            System.out.println("VERIFY: ui OPEN «hangar»: " + op.length + " байт" + (okOpen ? " — верно" : " — НЕВЕРНО"));
            if (!okOpen) fail++;
            // навыки: окно из JSON, K закрывает, значки веток распознаются
            sent.clear();
            Screens.reqId = "skills";
            Screens.reqNs = System.nanoTime();
            Screens.onPayload(srv(Screens.S_SHOW, skillsJson()));
            ServerWindow ks = Screens.current instanceof ServerWindow ? (ServerWindow) Screens.current : null;
            boolean kOpen = ks != null && ks.id().equals("skills") && ks.m.items.size() == 13 && "mining".equals(ks.selKey);
            if (ks != null) {
                ks.size(1280, 720);
                ks.key('k', 37);
            }
            boolean kClosed = Screens.current == null && all(sent).equals("CLOSED skills");
            boolean icons = Ui.iconByName("mining") == Ui.ICON_PICK && Ui.iconByName("gathering") == Ui.ICON_LEAF
                    && Ui.iconByName("melee") == Ui.ICON_SWORD && Ui.iconByName("engineering") == Ui.ICON_HAMMER;
            boolean okSk = kOpen && kClosed && icons;
            System.out.println("VERIFY: ui навыки: окно из JSON (13 навыков, выбран mining) " + kOpen + ", K закрывает " + kClosed + ", значки веток " + icons
                    + (okSk ? " — верно" : " — НЕВЕРНО"));
            if (!okSk) fail++;

            // 5. навигатор: 12 точек, вкладки, сортировка, маршрут; пилоту — варп и автопилот закрывают окно
            sent.clear();
            Space.active = true;
            Nav.reset();
            Nav.camX = Nav.camY = Nav.camZ = 0;
            Nav.marks = twelve();
            Ships.pilot = null;
            Navigator nv = new Navigator();
            Screens.open(nv);
            nv.size(1280, 720);
            nv.refresh();
            String first = nv.m.items.isEmpty() ? "—" : nv.m.items.get(0).key;
            StringBuilder tabs = new StringBuilder();
            for (UiModel.Tab t : nv.m.tabs) tabs.append(tabs.length() > 0 ? ", " : "").append(t.label);
            boolean sorted = true;
            for (int i = 1; i < nv.m.items.size(); i++)
                sorted &= Nav.distTo(Nav.find(nv.m.items.get(i - 1).key)) <= Nav.distTo(Nav.find(nv.m.items.get(i).key));
            boolean offPilot = !nv.m.button(Navigator.B_AUTO).enabled && !nv.m.button(Navigator.B_WARP).enabled;
            nv.key('\t', 15); // → Планеты
            nv.refresh();
            int planets = nv.m.items.size();
            String psel = nv.selKey;
            nv.key('\0', 208);
            String psel2 = nv.selKey;
            nv.key('\r', 28); // Enter → маршрут к выбранной
            nv.refresh();
            boolean routed = psel2 != null && psel2.equals(Nav.navId) && nv.m.items.get(nv.m.indexOf(psel2)).badge != null
                    && nv.m.button(Navigator.B_ROUTE).label.equals("Снять маршрут");
            nv.key('\r', 28); // ещё раз → снять
            boolean unrouted = Nav.navId.isEmpty();
            // пилот с приводом: варп → NAV + WARP, окно закрыто; автопилот → NAV + автопилот, окно закрыто
            Pilot pp = new Pilot(5, Ships.kind("corabll"), 0, 50, 0, Quat.id());
            Ships.pilot = pp;
            Nav.stats = new double[] {38, 62, 1.1, 400, 200, 4, 40};
            nv.refresh();
            boolean onPilot = nv.m.button(Navigator.B_AUTO).enabled && nv.m.button(Navigator.B_WARP).enabled;
            nv.press(nv.m.button(Navigator.B_WARP));
            boolean warpClosed = Screens.current == null;
            Navigator nv2 = new Navigator();
            Screens.open(nv2);
            nv2.size(1280, 720);
            nv2.refresh();
            nv2.select(nv2.m.indexOf("hub"), true);
            nv2.refresh();
            nv2.press(nv2.m.button(Navigator.B_AUTO));
            boolean autoClosed = Screens.current == null && pp.auto;
            nv2.key('m', 50);
            String p3 = all(sent);
            boolean okNav = nv.m.tabs.size() == 5 && tabs.toString().equals("Все 12, Планеты 10, Станции 1, Корабли 0, Точки 1") && sorted
                    && first.equals("hub") && offPilot && planets == 10 && psel != null && routed && unrouted && onPilot && warpClosed && autoClosed
                    && p3.equals("NAV «" + psel2 + "», NAV «», NAV «" + psel2 + "», WARP, NAV «hub»");
            System.out.println("VERIFY: ui навигатор: вкладки [" + tabs + "], ближайшая " + first + ", по расстоянию " + sorted + ", планет " + planets
                    + ", Enter — маршрут " + routed + "/снят " + unrouted + ", пешком варп/автопилот недоступны " + offPilot + ", пилоту доступны " + onPilot
                    + ", варп закрыл окно " + warpClosed + ", автопилот " + autoClosed + "; пакеты: " + p3 + (okNav ? " — верно" : " — НЕВЕРНО"));
            if (!okNav) fail++;
            // без точек (Земля)
            Space.active = false;
            Nav.marks = java.util.Collections.emptyList();
            Navigator nv3 = new Navigator();
            nv3.refresh();
            boolean earth = nv3.m.items.isEmpty() && nv3.m.empty.equals("Навигация работает в космосе") && nv3.m.tabs.isEmpty();
            System.out.println("VERIFY: ui навигатор на Земле: «" + nv3.m.empty + "»" + (earth ? " — верно" : " — НЕВЕРНО"));
            if (!earth) fail++;
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: ui — ошибка: " + t);
            t.printStackTrace(System.out);
        } finally {
            Screens.reset();
            Screens.headless = false;
            Screens.sink = null;
            Nav.sink = null;
            Ships.pilot = keepP;
            Space.active = keepSpace;
            Nav.reset();
        }
        return fail;
    }

    // ---------- картинки ----------

    /** Фон «космос»: градиент, звёзды, планета, солнце. */
    static void space(int W, int H, long seed) {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glColor4f(0.02f, 0.03f, 0.06f, 1f);
        GL11.glVertex2d(0, 0);
        GL11.glColor4f(0.06f, 0.08f, 0.16f, 1f);
        GL11.glVertex2d(0, H);
        GL11.glVertex2d(W, H);
        GL11.glColor4f(0.02f, 0.03f, 0.06f, 1f);
        GL11.glVertex2d(W, 0);
        GL11.glEnd();
        java.util.Random rnd = new java.util.Random(seed);
        for (int i = 0; i < 500; i++) {
            float b = 0.4f + rnd.nextFloat() * 0.6f;
            int sz = rnd.nextInt(9) == 0 ? 2 : 1;
            Ui.rect(rnd.nextInt(W), rnd.nextInt(H), sz, sz, (int) (b * 255) << 24 | 0xFFFFFF);
        }
        Verify.disc(W * 0.86, H * 0.14, 60, 0x30FFD040);
        Verify.disc(W * 0.86, H * 0.14, 34, 0xFFFFE6A0);
        Verify.disc(W * 0.12, H * 0.82, 92, 0x403C8CFF);
        Verify.disc(W * 0.12, H * 0.82, 82, 0xFF2E7D3A);
        Verify.disc(W * 0.12 - 18, H * 0.82 - 20, 52, 0xFF3F9C4A);
    }

    /** Кадр Pbuffer → PNG в папке игры; считает пиксели синего выбранного и фона панели. */
    static int[] save(int W, int H, String name) throws Exception {
        java.nio.ByteBuffer buf = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
        GL11.glReadPixels(0, 0, W, H, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_RGB);
        int blue = 0, panel = 0;
        for (int y = 0; y < H; y++)
            for (int x = 0; x < W; x++) {
                int o = ((H - 1 - y) * W + x) * 4;
                int rgb = (buf.get(o) & 255) << 16 | (buf.get(o + 1) & 255) << 8 | (buf.get(o + 2) & 255);
                img.setRGB(x, y, rgb);
                if (rgb == (Ui.SEL & 0xFFFFFF)) blue++;
                if (Math.abs((rgb >> 16 & 255) - 0x12) <= 2 && Math.abs((rgb >> 8 & 255) - 0x15) <= 2 && Math.abs((rgb & 255) - 0x1D) <= 2) panel++;
            }
        java.io.File out = new java.io.File(net.minecraft.launchwrapper.Launch.minecraftHome, name);
        javax.imageio.ImageIO.write(img, "png", out);
        return new int[] {blue, panel};
    }

    static void frame(int W, int H, Window w, int mx, int my, long seed) {
        GL11.glViewport(0, 0, W, H);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        GL11.glOrtho(0, W, H, 0, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        space(W, H, seed);
        Ui.flat();
        Ui.rect(0, 0, W, H, 0x66060810); // затемнение мира, как в игре
        w.size(W, H);
        w.draw(mx, my, 0f);
    }

    /** Ангар (пример JSON с двумя кораблями) и навигатор (12 точек, выбранная планета с маршрутом) — настоящими шрифтами. */
    static Boolean shots(ClassLoader lcl, Object resManager) {
        Pilot keepP = Ships.pilot;
        boolean keepSpace = Space.active;
        try {
            int W = 1280, H = 720;
            new org.lwjgl.opengl.Pbuffer(W, H, new org.lwjgl.opengl.PixelFormat(8, 8, 0), null).makeCurrent();
            Object fr = Verify.newFont(lcl, resManager);
            Screens.headless = true;
            Screens.testFont = fr;
            Screens.sink = new ArrayList<byte[]>();
            // ангар: наведена кнопка «Убрать в ангар»
            ServerWindow sw = new ServerWindow(UiModel.parse(hangarJson("ship11", true)));
            sw.size(W, H);
            sw.layout();
            List<int[]> br = sw.buttonRects(fr);
            int[] hb = br.get(1);
            int sc = sw.sc;
            frame(W, H, sw, (hb[0] + 10) * sc, (hb[1] + 6) * sc, 3);
            int[] a = save(W, H, "ui-hangar-test.png");
            ServerWindow kw = new ServerWindow(UiModel.parse(skillsJson()));
            kw.size(W, H);
            kw.layout();
            frame(W, H, kw, (kw.lx + 40) * kw.sc, (kw.ly + 3 + 3 * (ListWindow.RH + ListWindow.RG) + 8) * kw.sc, 3);
            save(W, H, "ui-skills-test.png");
            // навигатор: пилот с приводом, выбрана «Зелёная», по ней маршрут; мышь над строкой «Станция»
            Space.active = true;
            Nav.reset();
            Nav.camX = Nav.camY = Nav.camZ = 0;
            Nav.marks = twelve();
            Nav.navId = "planet0";
            Ships.pilot = new Pilot(5, Ships.kind("corabll"), 0, 50, 0, Quat.id());
            Nav.stats = new double[] {38, 62, 1.1, 400, 200, 4, 40};
            Navigator nv = new Navigator();
            nv.size(W, H);
            nv.refresh();
            nv.layout();
            int hub = nv.m.indexOf("hub");
            frame(W, H, nv, (nv.lx + 40) * nv.sc, (nv.ly + 3 + hub * (ListWindow.RH + ListWindow.RG) + 8) * nv.sc, 5);
            boolean selOk = "planet0".equals(nv.selKey) && nv.listOver();
            int[] b = save(W, H, "ui-navigator-test.png");
            // меню выбора режима (docs/MODES-MENU.md): наведена вторая карточка; потом список длиннее окна — прокрутка
            ModeSelect ms = ModeSelect.INSTANCE;
            ms.load(new com.google.gson.JsonParser().parse(modesJson(10)).getAsJsonObject());
            ms.opened();
            ms.openedAt -= 5000;
            ms.size(W, H);
            ms.layout();
            int[] c1 = ms.cardPos(1);
            frame(W, H, ms, (c1[0] + 30) * ms.sc, (c1[1] + 40) * ms.sc, 9);
            int[] m1 = save(W, H, "ui-modes-test.png");
            Screens.sink.clear();
            Screens.current = ms;
            ms.click((c1[0] + 30) * ms.sc, (c1[1] + 40) * ms.sc, 0);
            boolean picked = Screens.sink.size() == 1 && new String(Screens.sink.get(0), "UTF-8").equals("bedwars");
            int[] cl = ms.cardPos(3);
            Screens.current = ms;
            ms.click((cl[0] + 30) * ms.sc, (cl[1] + 40) * ms.sc, 0); // закрытый режим — не выбирается
            boolean lockedOk = Screens.sink.size() == 1;
            ms.load(new com.google.gson.JsonParser().parse(modesJson(17)).getAsJsonObject());
            ms.opened();
            ms.openedAt -= 5000;
            ms.size(W, H);
            ms.layout();
            ms.wheel(0, 0, -120);
            ms.scroll = ms.scrollTo;
            boolean scrolls = ms.maxScroll() > 0 && ms.scroll > 0;
            frame(W, H, ms, 0, 0, 9);
            save(W, H, "ui-modes-scroll.png");
            Screens.current = null;
            boolean modesOk = ModeSelect.tex >= 0 && ModeSelect.SPR.size() == 26 && picked && lockedOk && scrolls && m1[1] >= 0;
            System.out.println("VERIFY: меню режимов нарисовано → game/ui-modes-test.png, ui-modes-scroll.png (картинок в атласе "
                    + ModeSelect.SPR.size() + ", клик → «" + (Screens.sink.isEmpty() ? "" : new String(Screens.sink.get(0), "UTF-8"))
                    + "», закрытый не выбран " + lockedOk + ", прокрутка " + scrolls + ")" + (modesOk ? " — верно" : " — НЕВЕРНО"));
            // редактор голограмм (docs/HOLO.md §5): вкладки «Текст», «Стиль», «Аним», «Медиа» — картинками
            HoloEditor ed = HoloEditor.INSTANCE;
            ed.ids.clear();
            ed.ids.add("lobby");
            ed.fonts.clear();
            ed.fonts.add("Mono.ttf");
            ed.images.clear();
            ed.images.add("logo.png");
            ed.videos.clear();
            ed.videos.add("intro.mjv");
            ed.sel = "lobby";
            ed.style = new com.google.gson.JsonParser().parse("{\"lines\":[\"<gradient:#ff4fd8:#2ee6ff><b>SAO: Bullet Ascension</b></gradient>\",\"&#FFD54FЛобби &7| онлайн {online}\",\"<rainbow>радуга</rainbow> <wave>волна</wave>\"],"
                    + "\"size\":1.4,\"opacity\":0.9,\"billboard\":\"fixed\",\"yaw\":30,\"bg\":{\"alpha\":0.4,\"border\":0.05},\"anim\":[{\"type\":\"bob\",\"speed\":1,\"amount\":1}],\"video\":{\"src\":\"intro.mjv\",\"width\":3}}").getAsJsonObject();
            String[] tabs = {"text", "style", "anim", "media"};
            int[] tabIx = {0, 1, 3, 4};
            int edPx = 0;
            for (int k = 0; k < tabs.length; k++) {
                ed.tab = tabIx[k];
                frame(W, H, ed, W - 200, 300, 7);
                edPx += save(W, H, "ui-holoedit-" + tabs[k] + ".png")[1];
            }
            ed.changedAt = 0;
            ed.sel = null;
            ed.style = null;
            Holo.preview.clear();
            System.out.println("VERIFY: редактор голограмм нарисован → game/ui-holoedit-{text,style,anim,media}.png (подложки " + edPx + ")");
            // редактор НПС (docs/LOBBY.md §5): все вкладки картинками; «Убрать подпись» → «Вернуть»
            NpcEditor ne = NpcEditor.INSTANCE;
            ne.ids.clear();
            ne.ids.add("guide");
            ne.ids.add("lika");
            ne.models.clear();
            ne.models.add("halo");
            ne.models.add("lika");
            ne.skins.clear();
            ne.skins.add("guide.png");
            ne.skins.add("skins/Steve.png");
            ne.anims.clear();
            ne.anims.put("lika", java.util.Arrays.asList("idle", "wave", "dance"));
            ne.anims.put("halo", java.util.Arrays.asList("spin"));
            ne.load("lika", new com.google.gson.JsonParser().parse("{\"world\":0,\"x\":12.5,\"y\":64,\"z\":-3.25,\"yaw\":90,"
                    + "\"lines\":[\"&d&lЛика\",\"&7Кликни, чтобы открыть кейс\",\"&eонлайн-гид &f| &aSAO\"],\"skin_player\":\"\",\"skin_file\":\"skins/Steve.png\","
                    + "\"slim\":true,\"look\":true,\"model\":\"lika\",\"model_scale\":1.5,\"model_anim\":\"wave\",\"hand\":276,"
                    + "\"actions\":[\"msg:&aПривет, {player}!\",\"cmd:case open common\",\"console:credits give {player} 5\"]}").getAsJsonObject());
            ne.act.set("spawn");
            String[] ntabs = {"caption", "look", "model", "actions"};
            int nePx = 0;
            for (int k = 0; k < ntabs.length; k++) {
                ne.tab = k;
                ne.focus = k == 1 ? "nick" : k == 3 ? "act" : "text";
                frame(W, H, ne, W - 200, 300, 7);
                nePx += save(W, H, "ui-npcedit-" + ntabs[k] + ".png")[1];
            }
            ne.tab = 0;
            ne.clearCaption();
            frame(W, H, ne, W - 200, 300, 7);
            nePx += save(W, H, "ui-npcedit-nocaption.png")[1];
            boolean capOk = ne.noCaption() && ne.lastLines.get("lika") != null;
            ne.restoreCaption();
            capOk &= !ne.noCaption() && NpcEditor.colored("&aЛ&&x").equals("§aЛ&&x");
            ne.changedAt = 0;
            ne.sel = null;
            ne.npc = null;
            ne.lastLines.clear();
            boolean npcEdOk = nePx > 20000 && capOk;
            System.out.println("VERIFY: редактор НПС нарисован → game/ui-npcedit-{caption,look,model,actions,nocaption}.png (подложки " + nePx
                    + ", убрать/вернуть подпись " + capOk + ")" + (npcEdOk ? " — верно" : " — НЕВЕРНО"));
            // оповещения и панель раунда «Хамелеона»; меню его режимов
            ms.load(new com.google.gson.JsonParser().parse("{\"title\":\"Хамелеон\",\"modes\":[{\"id\":\"cham:4\",\"name\":\"На 4 игроков\",\"icon\":\"sword\",\"color\":\"#3FD0A0\",\"online\":3,\"badge\":\"new\",\"badge_text\":\"Ты здесь\",\"desc\":\"До 4 игроков: 1 охотник, маленькая карта\"},"
                    + "{\"id\":\"cham:8\",\"name\":\"На 8 игроков\",\"icon\":\"rifle\",\"color\":\"#5A8CFF\",\"online\":6,\"badge\":\"event\",\"badge_text\":\"Идёт раунд\"},{\"id\":\"cham:16\",\"name\":\"На 16 игроков\",\"icon\":\"party\",\"color\":\"#B05AFF\",\"online\":0},{\"id\":\"cham:leave\",\"name\":\"В лобби\",\"icon\":\"bed\",\"color\":\"#C0392B\"}]}").getAsJsonObject());
            ms.opened();
            ms.openedAt -= 5000;
            ms.size(W, H);
            ms.layout();
            frame(W, H, ms, (ms.cardPos(0)[0] + 30) * ms.sc, (ms.cardPos(0)[1] + 40) * ms.sc, 9);
            save(W, H, "ui-cham-modes.png");
            Notices.reset();
            Notices.add("hider", "Ты прячешься", "60 с, чтобы найти место и раскраситься. Z — краски, X — позы, Shift — слезть со стены.");
            Notices.add("hunter", "Охота началась", "У охотников 4:00.");
            Notices.add("warn", "BotA пойман", "Нашёл Takuyamov");
            Notices.add("good", "Попал!", "1 из 3, +2 сердца.");
            Notices.add("good", "Попал!", "1 из 3, +2 сердца.");
            Notices.add("bad", "Тебя поймали", "");
            for (Notices.N n : Notices.list) n.at -= 1500;
            final String[] rounds = {"{\"state\":\"hunt\",\"left\":187,\"total\":240,\"role\":\"hider\",\"hiders\":5,\"caught\":2,\"mode\":\"На 8 игроков\"}",
                    "{\"state\":\"wait\",\"left\":-1,\"n\":2,\"need\":3,\"mode\":\"На 4 игроков\"}", "{\"state\":\"prep\",\"left\":7,\"total\":60,\"role\":\"hunter\",\"hiders\":3,\"caught\":0}",
                    "{\"state\":\"end\",\"left\":8,\"total\":10,\"role\":\"hider\",\"won\":\"hiders\",\"hiders\":1,\"caught\":2}"};
            int notePx = 0;
            for (int k = 0; k < rounds.length; k++) {
                Notices.onRound(rounds[k].getBytes("UTF-8"));
                Notices.lastState = ModeSelect.str(Notices.round, "state", "");
                Notices.stateAt = 0;
                Notices.roundAt -= 600;
                Arena.on = true;
                final Object f0 = Screens.testFont;
                frame(W, H, new Window() {
                    public void size(int w, int h) {}
                    public void draw(int mx, int my, float pt) {
                        GL11.glPushMatrix();
                        try {
                            Notices.draw2d(f0, 1280, 720);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                        GL11.glPopMatrix();
                    }
                    public void click(int mx, int my, int b) {}
                    public void drag(int mx, int my) {}
                    public void release(int mx, int my) {}
                    public void wheel(int mx, int my, int d) {}
                    public void key(char c, int code) {}
                    public void close() {}
                    public String id() { return "n"; }
                }, 0, 0, 7);
                Arena.on = false;
                save(W, H, "ui-notices-" + k + ".png");
                notePx += Notices.list.size();
            }
            boolean twice = Notices.list.get(3).times == 2;
            // режим готовится: крутится и не пропадает сам
            Notices.reset();
            Notices.round = null;
            Notices.busy("Paper 26.3", "Строим мир вокруг тебя… Пока можно играть здесь");
            Notices.list.get(0).at -= 600_000; // десять минут — всё ещё висит
            final Object f1 = Screens.testFont;
            frame(W, H, new Window() {
                public void size(int w, int h) {}
                public void draw(int mx, int my, float pt) {
                    GL11.glPushMatrix();
                    try {
                        Notices.draw2d(f1, 1280, 720);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                    GL11.glPopMatrix();
                }
                public void click(int mx, int my, int b) {}
                public void drag(int mx, int my) {}
                public void release(int mx, int my) {}
                public void wheel(int mx, int my, int d) {}
                public void key(char c, int code) {}
                public void close() {}
                public String id() { return "n"; }
            }, 0, 0, 7);
            save(W, H, "ui-notice-busy.png");
            boolean busyOk = Notices.list.size() == 1;
            Notices.busy("", null);
            busyOk &= Notices.list.get(0).life < 1000;
            System.out.println("VERIFY: уведомление «режим готовится» → game/ui-notice-busy.png — " + (busyOk ? "верно" : "НЕВЕРНО"));
            Notices.list.clear();
            System.out.println("VERIFY: оповещения и панель раунда нарисованы → game/ui-notices-{0..3}.png, ui-cham-modes.png — " + (notePx == 20 && twice ? "верно" : "НЕВЕРНО"));
            Notices.reset();
            // окно раскраски «Хамелеона»: модель и развёртка с пятнами краски
            Paint pa = Paint.INSTANCE;
            pa.canvas = Paint.base().clone();
            pa.setColor(0xFF2E7D32);
            pa.tool = "fill";
            pa.apply(12, 12);
            pa.apply(24, 26);
            pa.setColor(0xFFC62828);
            pa.apply(46, 26);
            pa.setColor(0xFF1565C0);
            pa.apply(4, 26);
            pa.pending.clear();
            pa.texDirty = true;
            Paint.allowed = true;
            Paint.until = System.currentTimeMillis() + 42000;
            frame(W, H, pa, W / 4, H / 2, 7);
            int paPx = save(W, H, "ui-paint.png")[1];
            Paint.allowed = false;
            pa.canvas = null;
            // круглое меню поз: наведено вправо (звезда)
            pa.canvas = Paint.base().clone();
            pa.texDirty = true;
            PoseWheel pw = new PoseWheel();
            frame(W, H, pw, W * 3 / 4, H / 2 + 20, 7);
            save(W, H, "ui-pose.png");
            boolean wheelOk = pw.hover == 2 && pw.at(W / 2, 10) == 1 && pw.at(W / 2, H - 10) == 3 && pw.at(10, H / 2) == 4 && pw.at(W / 2 + 3, H / 2) == 0;
            pa.canvas = null;
            System.out.println("VERIFY: меню поз нарисовано → game/ui-pose.png — " + (wheelOk ? "верно" : "НЕВЕРНО"));
            // окно «Предмет в руке»: тянем ползунок, крутим колесом, вводим число; закрытие без сохранения возвращает
            HandEditor he = HandEditor.INSTANCE;
            he.loc = "test";
            he.title = "Турбо-картинг";
            he.own = new float[6][];
            for (int k = 0; k < 6; k++) he.own[k] = new float[] {0, 175, 0, -3, 3, 0, 0.9f, 0.9f, 0.9f};
            he.cur = HandEditor.copy(he.own);
            he.start = HandEditor.copy(he.own);
            he.tab = 0;
            he.size(W, H);
            frame(W, H, he, (he.px() + 80) * he.sc, (he.py() + 100) * he.sc, 7);
            save(W, H, "ui-hands.png");
            int hx = (he.px() + HandEditor.SX + HandEditor.SW / 2) * he.sc, hy = (he.py() + HandEditor.ROWS[0][1] + 5) * he.sc;
            he.click(hx, hy, 0);
            he.release(hx, hy);
            boolean handOk = Math.abs(he.v()[3]) < 0.3;
            he.wheel(W - 5, H / 2, 120);
            handOk &= he.v()[6] > 0.93 && he.v()[8] > 0.93;
            he.click((he.px() + HandEditor.VX + 5) * he.sc, (he.py() + HandEditor.ROWS[4][1] + 5) * he.sc, 0);
            for (char c : "-12,5".toCharArray()) he.key(c, 0);
            he.key('\r', org.lwjgl.input.Keyboard.KEY_RETURN);
            handOk &= he.v()[1] == -12.5f && he.changed() && Hands.pose(he.cur, he.own).has("first") && !Hands.pose(he.cur, he.own).has("gui");
            he.close();
            handOk &= !he.changed() && he.v()[1] == 175;
            System.out.println("VERIFY: окно «Предмет в руке» → game/ui-hands.png — " + (handOk ? "верно" : "НЕВЕРНО"));
            wheelOk &= handOk;
            boolean paintOk = paPx >= 0 && wheelOk;
            System.out.println("VERIFY: окно раскраски нарисовано → game/ui-paint.png (подложки " + paPx + ")" + (paintOk ? " — верно" : " — НЕВЕРНО"));
            boolean ok = a[0] > 300 && a[1] > 20000 && b[0] > 300 && b[1] > 20000 && selOk && edPx > 20000 && modesOk && npcEdOk && paintOk & VerifyCanvas.run(W, H);
            System.out.println("VERIFY: ui окна нарисованы → game/ui-hangar-test.png (синих " + a[0] + ", подложки " + a[1] + "), game/ui-navigator-test.png (синих "
                    + b[0] + ", подложки " + b[1] + ", выбрана «" + nv.selKey + "», прокрутка " + nv.listOver() + ")" + (ok ? " — верно" : " — НЕВЕРНО"));
            return ok;
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("VERIFY: ui окна — картинку не сделать: " + c);
            c.printStackTrace(System.out);
            return false;
        } finally {
            Screens.reset();
            Screens.headless = false;
            Screens.testFont = null;
            Screens.sink = null;
            Ships.pilot = keepP;
            Space.active = keepSpace;
            Nav.reset();
        }
    }

    /** Пример меню режимов: n карточек по кругу из 12 значков; 4-я — закрытая, у первых — ярлыки. */
    static String modesJson(int n) {
        String[][] m = {{"microfarm", "MicroFarm", "farm", "#7FC03A", "new"}, {"bedwars", "BedWars", "bed", "#C0392B", "popular"},
                {"csc", "CSC", "sword", "#E07A3A", ""}, {"murder", "Murder", "pistol", "#4A5470", ""},
                {"buildbattle", "BuildBattle", "crafting", "#2E8B57", ""}, {"colorcontrol", "ColorControl", "cubes", "#3A80FF", ""},
                {"blockparty", "BlockParty", "party", "#E6B422", "event"}, {"tntrun", "TNT Run", "tnt", "#7B3FC4", ""},
                {"prison", "Prison", "pickaxe", "#8E6CEB", ""}, {"skywars", "SkyWars", "island", "#2A2E66", ""},
                {"sao", "SAO: Bullet Ascension", "rifle", "#0C34D2", "new"}, {"soon", "Скоро", "soon", "", ""}};
        StringBuilder b = new StringBuilder("{\"title\":\"Выбор режима\",\"currency\":1250,\"online\":37,\"modes\":[");
        for (int i = 0; i < n; i++) {
            String[] r = m[i % m.length];
            if (i > 0) b.append(',');
            b.append("{\"id\":\"").append(r[0]).append(i >= m.length ? "" + i : "").append("\",\"name\":\"").append(r[1])
                    .append("\",\"icon\":\"").append(r[2]).append("\",\"color\":\"").append(r[3]).append("\",\"badge\":\"").append(r[4])
                    .append("\",\"online\":").append((i * 7) % 23).append(",\"desc\":\"Режим ").append(r[1]).append(" — описание с сервера\"")
                    .append(i == 3 || r[0].equals("soon") ? ",\"locked\":true" : "").append('}');
        }
        return b.append("]}").toString();
    }

    private VerifyUi() {}
}
