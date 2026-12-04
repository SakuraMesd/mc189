/*
 * Свои блоки MC189 — подклассы классов игры 1.8.9. Игра без пакетов (обфусцированные имена в корне),
 * а из именованного пакета их не видно, поэтому эти классы тоже без пакета. Собираются против client.jar 1.8.9
 * (build-loader скачивает его в loader/lib). Имена методов — по таблицам MCP 1.8.9:
 *   afh Block, alz IBlockState, ama BlockState, amm PropertyEnum, amo IProperty, adf EnumWorldBlockLayer,
 *   adq IBlockAccess, adm World, cj BlockPos, cq EnumFacing, arm Material, pr EntityLivingBase, aug AxisAlignedBB.
 */
public class Mc189Block extends afh {
    public boolean opaque = true, glassy;
    /** 0 — сплошной, 1 — с вырезами (листва), 2 — полупрозрачный */
    public int layer;
    public int tint = 0xFFFFFF;

    public Mc189Block(arm m) {
        super(m);
    }

    /** После настройки полей: «полный блок» и непрозрачность для света (конструктор игры спросил их слишком рано). */
    public Mc189Block setup(boolean opaque, int layer, int tint, boolean glassy) {
        this.opaque = opaque;
        this.layer = layer;
        this.tint = tint;
        this.glassy = glassy;
        this.r = opaque;            // fullBlock
        this.s = opaque ? 255 : 0;  // lightOpacity
        return this;
    }

    public boolean c() { return opaque; }                // isOpaqueCube
    public boolean d() { return true; }                  // isFullCube
    public adf m() { return layer == 2 ? adf.d : layer == 1 ? adf.b : adf.a; } // getBlockLayer
    public int H() { return tint; }                      // getBlockColor
    public int h(alz s) { return tint; }                 // getRenderColor (предмет)
    public int a(adq w, cj p, int pass) { return tint; } // colorMultiplier

    /** shouldSideBeRendered: стекло к стеклу того же вида — без грани. p — соседняя клетка. */
    public boolean a(adq w, cj p, cq side) {
        if (glassy && w.p(p).c() == this) return false;
        return super.a(w, p, side);
    }
}
