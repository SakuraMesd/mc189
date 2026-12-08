/**
 * Своя вкладка творческого инвентаря (наследник CreativeTabs 1.8.9 = yz), без пакета, как Mc189Item.
 * Вкладки с индексом 12+ живут на страницах 2, 3… (как в Forge: страница = (индекс − 12) / 10 + 1, на странице до
 * 10 вкладок: 5 сверху, 5 снизу, колонки 0..4; колонка 5 — поиск и инвентарь, они на всех страницах).
 * Массив вкладок yz.a загрузчик расширяет с 12 до 14 (HookTransformer.patchTabs, yz.<clinit>), а в конце <clinit>
 * вызывает init() — так 12 ванильных вкладок остаются на своих местах, TaCZ получает индекс 12, а «Cadance»
 * (свои блоки проекта, имена mc189_*; см. Blocks.java) — индекс 13.
 * Страницы и кнопки «<» «>» — Mc189Creative (вставки в GuiContainerCreative = ayu).
 * Имена по MCP 1.8.9: a() getTabIndex, b() getTabLabel, c() getTranslatedTabLabel, d() getIconItemStack,
 *   e() getTabIconItem, f() getIconItemDamage, l() getTabColumn, m() isTabInFirstRow; zw.b(int) getItemById.
 */
public class Mc189Tab extends yz {
    /** иконка TaCZ — АК-47 (если сервер ещё не описал предмет — ванильный 418) */
    public static final int ICON = 5200, FALLBACK = 418;
    /** иконка «Cadance» — железная обшивка (блок 1043); запасная — камень */
    public static final int BLOCKS_ICON = 1043, BLOCKS_FALLBACK = 1;
    /** вкладка TaCZ (индекс 12, страница 2); без начального значения — чтобы <clinit> класса её не сбросил */
    public static Mc189Tab TACZ;
    /** вкладка «Cadance» со своими блоками проекта (индекс 13, страница 2) */
    public static Mc189Tab BLOCKS;

    private final String title;
    private final int iconId, fallbackId;
    private zx icon;

    public Mc189Tab(int index, String label, String title) {
        this(index, label, title, ICON, FALLBACK);
    }

    public Mc189Tab(int index, String label, String title, int iconId, int fallbackId) {
        super(index, label);
        this.title = title;
        this.iconId = iconId;
        this.fallbackId = fallbackId;
    }

    /** Вшито в конец yz.<clinit> (массив уже расширен). */
    public static void init() {
        if (TACZ == null && a.length > 12 && a[12] == null) TACZ = new Mc189Tab(12, "tacz", "TaCZ");
        if (BLOCKS == null && a.length > 13 && a[13] == null) BLOCKS = new Mc189Tab(13, "cadance", "Cadance", BLOCKS_ICON, BLOCKS_FALLBACK);
    }

    /** страница вкладки с индексом i (0 — первая, ванильная) */
    public static int pageOf(int i) {
        return i < 12 ? 0 : (i - 12) / 10 + 1;
    }

    public zw e() { // getTabIconItem
        zw it = zw.b(iconId);
        // свой предмет с сервера годится, только когда сервер его уже описал; блок — как только зарегистрирован
        if (it != null && (!(it instanceof Mc189Item) || ((Mc189Item) it).known())) return it;
        return zw.b(fallbackId);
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
