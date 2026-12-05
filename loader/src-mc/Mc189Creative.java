/**
 * Страницы вкладок творческого инвентаря (GuiContainerCreative 1.8.9 = ayu), как в Forge: кнопки «<» «>» над окном
 * и надпись «2/2». На странице 1 — 12 ванильных вкладок, на странице 2+ — свои (Mc189Tab, индекс 12+).
 * Поиск (yz.g, индекс 5) и инвентарь игрока (yz.m, индекс 11) видны на всех страницах (колонка 5 справа).
 * Вставки загрузчика (mc189.loader.HookTransformer.patchCreative) в ayu:
 *   a(yz) drawTab / func_147051_a                   — «if (hidden(tab)) return;»
 *   a(yz,II)Z isMouseOverTab / func_147049_a        — «if (hidden(tab)) return false;» (клик: mouseClicked/Released)
 *   b(yz,II)Z renderCreativeInventoryHoveringText   — «if (hidden(tab)) return false;» (подсказка с именем)
 *   b() initGui                                     — в конце init(this): страница выбранной вкладки, кнопки
 *   a(avs) actionPerformed                          — «if (action(this, button)) return;»
 *   a(IIF) drawScreen                               — после super.drawScreen: drawPage(this) — «2/2»
 * Выбранная вкладка (статический ayu.w) и прокрутка — ванильные: листание страниц вкладку не меняет (как в Forge),
 * список предметов и колесо мыши работают с выбранной вкладкой.
 * Имена 1.8.9: axu.n buttonList, axu.q fontRendererObj, axu.j mc, ayl.i guiLeft, ayl.r guiTop, ayl.f xSize;
 *   avs.k id, avs.l enabled; ave.c playerController, bda.h() isInCreativeMode; ayu.f() selectedTabIndex.
 */
public class Mc189Creative {
    public static final int PREV = 101, NEXT = 102;
    /** текущая страница (с 0), общая для всех окон — как выбранная вкладка у игры */
    public static int page;
    /** счётчики для проверки без окна */
    public static int inits, draws;

    public static int pageOf(yz t) {
        return t == null ? -1 : Mc189Tab.pageOf(t.a());
    }

    public static int pages() {
        int n = 0;
        for (yz t : yz.a) if (t != null) n = Math.max(n, pageOf(t));
        return n + 1;
    }

    /** вкладка не на текущей странице (поиск и инвентарь — на всех) */
    public static boolean hidden(yz t) {
        if (t == null) return true;
        if (t == yz.g || t == yz.m) return false;
        return pageOf(t) != page;
    }

    /** Конец ayu.initGui. */
    public static void init(ayu gui) {
        try {
            if (gui.j == null || gui.j.c == null || !gui.j.c.h()) return; // не творческий — игра откроет обычный инвентарь
            sync(gui);
            addButtons(gui);
            inits++;
        } catch (Throwable t) {
            System.err.println("[creative] страницы вкладок: " + t);
        }
    }

    /** страница — та, где выбранная вкладка (поиск и инвентарь — страница не меняется) */
    public static void sync(ayu gui) {
        int sel = gui.f();
        if (sel >= 0 && sel < yz.a.length) {
            yz t = yz.a[sel];
            if (t != null && t != yz.g && t != yz.m) page = pageOf(t);
        }
        if (page < 0 || page >= pages()) page = 0;
    }

    @SuppressWarnings("unchecked")
    public static void addButtons(ayu gui) {
        if (pages() < 2) return;
        gui.n.add(new avs(PREV, gui.i, gui.r - 50, 20, 20, "<"));
        gui.n.add(new avs(NEXT, gui.i + gui.f - 20, gui.r - 50, 20, 20, ">"));
        update(gui);
    }

    static void update(ayu gui) {
        int last = pages() - 1;
        for (Object o : gui.n) {
            if (!(o instanceof avs)) continue;
            avs b = (avs) o;
            if (b.k == PREV) b.l = page > 0;
            else if (b.k == NEXT) b.l = page < last;
        }
    }

    /** Начало ayu.actionPerformed: свои кнопки — листание, true = кнопку обработали. */
    public static boolean action(ayu gui, avs b) {
        if (b == null || (b.k != PREV && b.k != NEXT)) return false;
        int last = pages() - 1;
        page = b.k == PREV ? Math.max(0, page - 1) : Math.min(last, page + 1);
        update(gui);
        return true;
    }

    static boolean hasButtons(ayu gui) {
        if (gui.n == null) return false;
        for (Object o : gui.n) if (o instanceof avs && ((avs) o).k == PREV) return true;
        return false;
    }

    /** После super.drawScreen в ayu.drawScreen: «2/2» между кнопками. */
    public static void drawPage(ayu gui) {
        if (!hasButtons(gui) || gui.q == null) return;
        String s = (page + 1) + "/" + pages();
        bfl.f(); // disableLighting
        bfl.i(); // disableDepth
        gui.a(gui.q, s, gui.i + gui.f / 2, gui.r - 44, 0xFFFFFF); // drawCenteredString
        bfl.j();
        bfl.e();
        draws++;
    }
}
