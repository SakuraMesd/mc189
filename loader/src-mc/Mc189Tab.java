/**
 * Своя вкладка творческого инвентаря (наследник CreativeTabs 1.8.9 = yz), без пакета, как Mc189Item.
 * Вкладки с индексом 12+ живут на страницах 2, 3… (как в Forge: страница = (индекс − 12) / 10 + 1, на странице до
 * 10 вкладок: 5 сверху, 5 снизу, колонки 0..4; колонка 5 — поиск и инвентарь, они на всех страницах).
 * Массив вкладок yz.a загрузчик расширяет с 12 до 13 (HookTransformer.patchTabs, yz.<clinit>), а в конце <clinit>
 * вызывает init() — так 12 ванильных вкладок остаются на своих местах, а TaCZ получает индекс 12.
 * Страницы и кнопки «<» «>» — Mc189Creative (вставки в GuiContainerCreative = ayu).
 * Имена по MCP 1.8.9: a() getTabIndex, b() getTabLabel, c() getTranslatedTabLabel, d() getIconItemStack,
 *   e() getTabIconItem, f() getIconItemDamage, l() getTabColumn, m() isTabInFirstRow; zw.b(int) getItemById.
 */
public class Mc189Tab extends yz {
    /** иконка — АК-47 (если сервер ещё не описал предмет — ванильный 418) */
    public static final int ICON = 5200, FALLBACK = 418;
    /** вкладка TaCZ (индекс 12, страница 2); без начального значения — чтобы <clinit> класса её не сбросил */
    public static Mc189Tab TACZ;

    private final String title;
    private zx icon;

    public Mc189Tab(int index, String label, String title) {
        super(index, label);
        this.title = title;
    }

    /** Вшито в конец yz.<clinit> (массив уже расширен). */
    public static void init() {
        if (TACZ == null && a.length > 12 && a[12] == null) TACZ = new Mc189Tab(12, "tacz", "TaCZ");
    }

    /** страница вкладки с индексом i (0 — первая, ванильная) */
    public static int pageOf(int i) {
        return i < 12 ? 0 : (i - 12) / 10 + 1;
    }

    public zw e() { // getTabIconItem
        zw it = zw.b(ICON);
        if (it instanceof Mc189Item && ((Mc189Item) it).known()) return it;
        return zw.b(FALLBACK);
    }

    public zx d() { // getIconItemStack: игра запоминает первый — у нас иконка меняется, когда придёт описание с сервера
        zw it = e();
        if (icon == null || icon.b() != it) icon = new zx(it, 1, f());
        return icon;
    }

    public String c() { // getTranslatedTabLabel: I18n без перевода вернёт строку как есть
        return title;
    }

    public int l() { // getTabColumn
        return ((a() - 12) % 10) % 5;
    }

    public boolean m() { // isTabInFirstRow
        return (a() - 12) % 10 < 5;
    }
}
