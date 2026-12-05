/**
 * Свой предмет с сервера (docs/ITEMS-V1.md §8) — подкласс Item 1.8.9 (zw), без пакета, как Mc189Block. Пул из 1000
 * таких (id 5000..5999, имя mc189_item_<id>) регистрирует загрузчик (mc189.loader.Items); описание (название, стопка,
 * вид) приходит с сервера в MC189|Items и ставится через describe(). Без описания — «Неизвестный предмет».
 * Свойства конкретного экземпляра — в NBT слота: mc189 { r, x, spd, dmax, kind }.
 * Имена по таблицам MCP 1.8.9:
 *   a(zx) getItemStackDisplayName, a(zx,afh) getStrVsBlock, b(afh) canHarvestBlock, a(zw,yz,List) getSubItems,
 *   h maxStackSize; ItemStack: o() getTagCompound, h() getItemDamage; NBTTagCompound: b(String,int) hasKey(тип),
 *   c(String) hasKey, m getCompoundTag, h getFloat, f getInteger, d getByte; Block.t() getMaterial.
 */
public class Mc189Item extends zw {
    public static final int FIRST = 5000, COUNT = 1000;
    /** цвет рамки по редкости 0..5 (у обычного рамки нет) */
    public static final int[] FRAME = {0, 0x55FF55, 0x5555FF, 0xAA00AA, 0xFFAA00, 0xFF5555};

    public final int id;
    /** описание с сервера (null — неизвестный предмет) */
    public volatile String title;
    /** "material" | "tool" (с сервера), null — неизвестный */
    public volatile String kind;
    /** "drill" | "hammer" у инструментов */
    public volatile String tool;

    public Mc189Item(int id) {
        this.id = id;
        c("mc189_item_" + id); // setUnlocalizedName
    }

    /** Описание с сервера (title null — сбросить в «неизвестный»). */
    public void describe(String title, int stack, String kind, String tool) {
        this.title = title;
        this.kind = kind;
        this.tool = tool;
        this.h = Math.max(1, Math.min(64, stack)); // maxStackSize
    }

    public boolean known() {
        return title != null;
    }

    public String a(zx stack) { // getItemStackDisplayName (если в NBT нет display.Name)
        return title != null ? title : "Неизвестный предмет";
    }

    /** mc189 { … } из NBT слота или null. */
    public static dn tag(zx stack) {
        if (stack == null) return null;
        dn t = stack.o();
        return t != null && t.b("mc189", 10) ? t.m("mc189") : null;
    }

    /** камень, руда, металл, наковальня, земля, песок, глина — то, что берёт бур/кирка-молот */
    public static boolean effective(afh block) {
        if (block == null) return false;
        arm m = block.t();
        return m == arm.e || m == arm.f || m == arm.g || m == arm.c || m == arm.b || m == arm.p || m == arm.B; // + трава/мицелий (как молот сервера)
    }

    public boolean isTool() {
        return "tool".equals(kind) || "drill".equals(tool) || "hammer".equals(tool);
    }

    public float a(zx stack, afh block) { // getStrVsBlock
        if (!effective(block)) return 1f;
        dn t = tag(stack);
        if (t == null || !t.c("spd")) return 1f;
        float s = t.h("spd");
        return s > 0f ? s : 1f;
    }

    public boolean b(afh block) { // canHarvestBlock — как алмазная кирка для своих материалов
        return isTool() && effective(block);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public void a(zw item, yz tab, java.util.List list) { // getSubItems: в творческом — только описанные сервером
        if (known()) list.add(new zx(item, 1, 0));
    }

    // ---------- рамка редкости и полоска прочности (вшито в конец RenderItem.renderItemOverlayIntoGUI) ----------

    /** Счётчик вызовов (проверка без окна). */
    public static volatile int overlays, frames, bars;

    public static void overlay(zx stack, int x, int y) {
        if (stack == null || !(stack.b() instanceof Mc189Item)) return;
        overlays++;
        dn t = tag(stack);
        if (t == null) return;
        int r = t.c("r") ? t.d("r") : -1;
        int dmax = t.c("dmax") ? t.f("dmax") : 0;
        int dmg = stack.h();
        boolean bar = dmax > 0 && dmg > 0;
        boolean frame = r >= 1 && r < FRAME.length;
        if (!bar && !frame) return;
        bfl.f(); // disableLighting
        bfl.i(); // disableDepth
        bfl.x(); // disableTexture2D
        bfl.c(); // disableAlpha
        bfl.k(); // disableBlend
        bfx tes = bfx.a();
        bfd wr = tes.c();
        if (frame) {
            int c = FRAME[r];
            int cr = c >> 16 & 255, cg = c >> 8 & 255, cb = c & 255;
            rect(tes, wr, x, y, 16, 1, cr, cg, cb);
            rect(tes, wr, x, y + 15, 16, 1, cr, cg, cb);
            rect(tes, wr, x, y + 1, 1, 14, cr, cg, cb);
            rect(tes, wr, x + 15, y + 1, 1, 14, cr, cg, cb);
            frames++;
        }
        if (bar) { // как у игры: 13 точек, цвет от зелёного к красному
            double f = Math.min(1.0, dmg / (double) dmax);
            int j = (int) Math.round(13.0 - f * 13.0);
            int i = (int) Math.round(255.0 - f * 255.0);
            rect(tes, wr, x + 2, y + 13, 13, 2, 0, 0, 0);
            rect(tes, wr, x + 2, y + 13, 12, 1, (255 - i) / 4, 64, 0);
            rect(tes, wr, x + 2, y + 13, j, 1, 255 - i, i, 0);
            bars++;
        }
        bfl.l(); // enableBlend
        bfl.d(); // enableAlpha
        bfl.w(); // enableTexture2D
        bfl.e(); // enableLighting
        bfl.j(); // enableDepth
    }

    static void rect(bfx tes, bfd wr, int x, int y, int w, int h, int r, int g, int b) {
        if (w <= 0 || h <= 0) return;
        wr.a(7, bms.f); // begin(QUADS, POSITION_COLOR)
        wr.b(x, y, 0.0).b(r, g, b, 255).d();
        wr.b(x, y + h, 0.0).b(r, g, b, 255).d();
        wr.b(x + w, y + h, 0.0).b(r, g, b, 255).d();
        wr.b(x + w, y, 0.0).b(r, g, b, 255).d();
        tes.b();
    }
}
