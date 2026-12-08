import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Только для проверки без окна (mc189.loader.VerifyCreative): вкладка TaCZ и страницы творческого инвентаря.
 * Окно GuiContainerCreative (ayu) создаётся без конструктора (Unsafe.allocateInstance — конструктору нужен игрок
 * в мире), нужные поля ставятся руками; вызываются настоящие (пропатченные загрузчиком) методы игры.
 */
public class Mc189CreativeTest {
    static Object unsafe;

    static Object alloc(Class<?> c) throws Exception {
        if (unsafe == null) {
            Field f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            f.setAccessible(true);
            unsafe = f.get(null);
        }
        return unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, c);
    }

    static void set(Class<?> c, Object o, String name, Object v) throws Exception {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, v);
    }

    static Object get(Class<?> c, Object o, String name) throws Exception {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    /** Окно без конструктора: размер 195×136 как у игры, левый верх (left, top), пустой список кнопок. */
    public static ayu gui(int left, int top) throws Exception {
        ayu g = (ayu) alloc(ayu.class);
        g.f = 195;
        g.g = 136;
        g.i = left;
        g.r = top;
        g.n = new ArrayList<avs>();
        return g;
    }

    static void selected(int idx) throws Exception {
        set(ayu.class, null, "w", idx);
    }

    static avs button(ayu g, int id) {
        for (Object o : g.n) if (o instanceof avs && ((avs) o).k == id) return (avs) o;
        return null;
    }

    static int ok(List<String> out, boolean good, String line) {
        out.add(line + (good ? " — верно" : " — НЕВЕРНО"));
        return good ? 0 : 1;
    }

    /** Массив вкладок, предметы во вкладке, иконка, страницы, клик/подсказка/листание. Возвращает число ошибок. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static int logic(List<String> out) throws Exception {
        int fail = 0;
        yz[] a = yz.a;
        boolean arr = a.length == 14, vanilla = true;
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < a.length; i++) {
            if (a[i] == null || a[i].a() != i) arr = false;
            if (a[i] != null) names.append(i == 0 ? "" : " ").append(a[i].b());
            if (i < 12 && (a[i] == null || a[i] instanceof Mc189Tab || a[i].l() != i % 6 || a[i].m() != i < 6)) vanilla = false;
        }
        Mc189Tab t = Mc189Tab.TACZ;
        fail += ok(out, arr && vanilla && t != null && a.length > 12 && a[12] == t && "tacz".equals(t.b()) && "TaCZ".equals(t.c()),
                "массив вкладок " + a.length + " [" + names + "], ванильные 0..11 на местах " + vanilla + ", [12] = "
                        + (t == null ? "нет" : t.getClass().getName() + " «" + t.c() + "»"));
        // вкладка «Cadance» (индекс 13): свои блоки проекта mc189_*, вторая колонка верхнего ряда 2-й страницы
        Mc189Tab bt = Mc189Tab.BLOCKS;
        List<zx> own = new ArrayList<zx>();
        if (bt != null) bt.a(own);
        int build = 0;
        for (zx st : own) {
            int id = zw.b(st.b());
            if (id >= 1043 && id <= 1047) build++;
        }
        fail += ok(out, bt != null && a.length > 13 && a[13] == bt && "cadance".equals(bt.b()) && "Cadance".equals(bt.c())
                        && Mc189Creative.pageOf(bt) == 1 && bt.l() == 1 && bt.m() && build == 5 && own.size() >= 5
                        && bt.d() != null && zw.b(bt.d().b()) == Mc189Tab.BLOCKS_ICON,
                "вкладка Cadance: [13] = " + (bt == null ? "нет" : "«" + bt.c() + "»") + ", своих блоков в ней " + own.size()
                        + " (обшивка 1043..1047: " + build + "), значок — блок " + (bt == null || bt.d() == null ? -1 : zw.b(bt.d().b())));
        int pg = t == null ? -1 : Mc189Creative.pageOf(t);
        boolean firstPage = true;
        for (int i = 0; i < 12; i++) if (Mc189Creative.pageOf(a[i]) != 0) firstPage = false;
        fail += ok(out, t != null && pg == 1 && firstPage && Mc189Creative.pages() == 2 && t.l() == 0 && t.m(),
                "страниц " + Mc189Creative.pages() + ": ванильные на 1-й " + firstPage + ", TaCZ на " + (pg + 1) + "-й, колонка "
                        + (t == null ? -1 : t.l()) + ", верхний ряд " + (t != null && t.m()));
        if (t == null) return fail + 1;

        // предметы: 5200/5201 с "tab":"tacz" — во вкладке TaCZ, остальные как раньше
        zw ak = zw.b(5200), ammo = zw.b(5201), mat = zw.b(5000), tool = zw.b(5100);
        List<zx> list = new ArrayList<zx>();
        t.a(list); // displayAllReleventItems
        StringBuilder ids = new StringBuilder();
        for (zx s : list) ids.append(ids.length() == 0 ? "" : ",").append(zw.b(s.b())).append(" ").append(s.q());
        fail += ok(out, ak.c() == t && ammo.c() == t && mat.c() == yz.l && tool.c() == yz.i && list.size() == 2
                        && zw.b(list.get(0).b()) == 5200 && zw.b(list.get(1).b()) == 5201,
                "предметы во вкладке TaCZ: [" + ids + "]; 5000 → " + tab(mat) + ", 5100 → " + tab(tool));

        // иконка: 5200, а без описания с сервера — ванильный 418
        int icon = zw.b(t.d().b());
        Mc189Item ai = (Mc189Item) ak;
        String title = ai.title, kind = ai.kind, tl = ai.tool;
        int stack = ai.h; // maxStackSize
        ai.describe(null, 64, null, null);
        int fallback = zw.b(t.d().b());
        ai.describe(title, stack, kind, tl);
        int again = zw.b(t.d().b());
        fail += ok(out, icon == 5200 && fallback == 418 && again == 5200, "иконка вкладки " + icon + ", без описания 5200 → " + fallback + ", снова " + again);

        // окно: клик по вкладке (isMouseOverTab), подсказка, листание кнопками
        ayu g = gui(100, 60);
        Mc189Creative.page = 0;
        Mc189Creative.addButtons(g);
        avs prev = button(g, Mc189Creative.PREV), next = button(g, Mc189Creative.NEXT);
        boolean btn = prev != null && next != null && g.n.size() == 2 && !prev.l && next.l && prev.h == 100 && prev.i == 10
                && next.h == 100 + 195 - 20 && "<".equals(prev.j) && ">".equals(next.j);
        fail += ok(out, btn, "кнопки: «" + (prev == null ? "?" : prev.j) + "» (" + (prev == null ? "" : prev.h + "," + prev.i + " вкл " + prev.l)
                + "), «" + (next == null ? "?" : next.j) + "» (" + (next == null ? "" : next.h + "," + next.i + " вкл " + next.l) + ")");
        if (!btn) return fail;
        // точки (относительно окна): колонка 0 сверху — стройматериалы / TaCZ, колонка 5 сверху — поиск, снизу — инвентарь
        int[] col0 = {14, -16}, search = {183, -16}, inv = {183, 136 + 16};
        String p1 = over(g, t, col0) + "/" + over(g, yz.b, col0) + "/" + over(g, yz.g, search) + "/" + over(g, yz.m, inv);
        boolean page1 = !over(g, t, col0) && over(g, yz.b, col0) && over(g, yz.g, search) && over(g, yz.m, inv);
        g.a(next); // actionPerformed (вставка: листание)
        boolean turned = Mc189Creative.page == 1 && prev.l && !next.l;
        String p2 = over(g, t, col0) + "/" + over(g, yz.b, col0) + "/" + over(g, yz.g, search) + "/" + over(g, yz.m, inv);
        boolean page2 = over(g, t, col0) && !over(g, yz.b, col0) && over(g, yz.g, search) && over(g, yz.m, inv);
        // подсказка скрытой вкладки: без вставки игра полезла бы рисовать текст (шрифта нет — ошибка)
        boolean hoverHidden = !g.b(yz.b, g.i + col0[0], g.r + col0[1]);
        g.a(next); // на последней странице — остаётся
        boolean stay = Mc189Creative.page == 1;
        g.a(prev);
        boolean back = Mc189Creative.page == 0 && !prev.l && next.l;
        fail += ok(out, page1 && turned && page2 && hoverHidden && stay && back,
                "под мышью TaCZ/стройматериалы/поиск/инвентарь: стр.1 " + p1 + ", «>» → стр." + (turned ? 2 : -1) + " " + p2
                        + "; подсказка скрытой вкладки " + !hoverHidden + "; «>» на последней остаётся " + stay + ", «<» → стр.1 " + back);
        // выбранная вкладка при открытии окна: TaCZ → страница 2, поиск — страница не меняется
        selected(12);
        Mc189Creative.sync(g);
        int s12 = Mc189Creative.page;
        selected(5);
        Mc189Creative.sync(g);
        int s5 = Mc189Creative.page;
        selected(0);
        Mc189Creative.sync(g);
        int s0 = Mc189Creative.page;
        fail += ok(out, s12 == 1 && s5 == 1 && s0 == 0, "открытие окна: выбрана TaCZ → стр." + (s12 + 1) + ", поиск → стр." + (s5 + 1) + " (как была), стройматериалы → стр." + (s0 + 1));
        return fail;
    }

    static String tab(zw it) {
        yz t = it.c();
        return t == null ? "нет" : t.b();
    }

    static boolean over(ayu g, yz t, int[] p) {
        return g.a(t, p[0], p[1]);
    }

    /**
     * Окно на странице 2 с выбранной TaCZ настоящей отрисовкой игры (фон и вкладки — drawGuiContainerBackgroundLayer,
     * заголовок — drawGuiContainerForegroundLayer, кнопки — GuiButton.drawButton, «2/2» — Mc189Creative.drawPage),
     * предметы вкладки — в слотах. Нужен текущий GL-контекст размера W×H = (w·s)×(h·s). Возвращает {окно, точек вкладок}.
     */
    public static Object[] draw(Object riObj, Object tmObj, Object frObj, int w, int h) throws Exception {
        bjh ri = (bjh) riObj;
        avn fr = (avn) frObj;
        if (get(bnq.class, null, "a") == null) bnq.a(new bnt()); // I18n без языка (без окна): ключ вернётся как есть
        ave mc = (ave) alloc(ave.class);
        set(ave.class, mc, "R", tmObj);
        mc.k = fr;
        ayu g = gui((w - 195) / 2, (h - 136) / 2 + 12);
        g.j = mc;
        g.k = ri;
        g.q = fr;
        g.l = w;
        g.m = h;
        avw search = new avw(0, fr, g.i + 82, g.r + 6, 89, fr.a);
        search.f(15);
        search.a(false);
        search.e(false);
        search.g(16777215);
        set(ayu.class, g, "A", search);
        List<zx> items = new ArrayList<zx>();
        Mc189Tab.TACZ.a(items);
        Object cont = alloc(Class.forName("ayu$a"));
        set(cont.getClass(), cont, "a", items);
        g.h = (xi) cont;
        selected(12);
        Mc189Creative.page = 1;
        Mc189Creative.addButtons(g);

        Mc189ItemTest.reset();
        bfl.w(); // enableTexture2D (reset оставляет выключенной)
        bfl.c(1f, 1f, 1f, 1f);
        Method bg = ayu.class.getDeclaredMethod("a", float.class, int.class, int.class);
        bg.setAccessible(true);
        bg.invoke(g, 0f, 0, 0); // фон окна и вкладки (скрытые — не рисуются)
        // предметы вкладки в слотах 9×5 (как GuiContainer: слот (9 + 18·x, 18 + 18·y))
        int n = Math.min(45, items.size());
        zx[] st = new zx[n];
        int[] xs = new int[n], ys = new int[n];
        for (int k = 0; k < n; k++) {
            st[k] = items.get(k);
            xs[k] = g.i + 9 + (k % 9) * 18;
            ys[k] = g.r + 18 + (k / 9) * 18;
        }
        if (n > 0) Mc189ItemTest.draw(ri, fr, st, xs, ys);
        bfl.E(); // pushMatrix
        bfl.b((float) g.i, (float) g.r, 0f); // translate
        bfl.f();
        bfl.i();
        Method fg = ayu.class.getDeclaredMethod("b", int.class, int.class);
        fg.setAccessible(true);
        fg.invoke(g, 0, 0); // заголовок «TaCZ»
        bfl.F(); // popMatrix
        bfl.c(1f, 1f, 1f, 1f);
        for (Object o : g.n) ((avs) o).a(mc, 0, 0); // drawButton
        Mc189Creative.drawPage(g);
        return new Object[] {g};
    }
}
