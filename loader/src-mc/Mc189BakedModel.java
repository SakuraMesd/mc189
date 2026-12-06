/**
 * Запечённая модель из Blockbench: готовые четырёхугольники, рисуются в сетке чанка (boq — IBakedModel).
 * Грани, лежащие на краю клетки, — в списках по сторонам: игра их не рисует, если сосед с той стороны непрозрачный.
 */
@SuppressWarnings({"unchecked", "rawtypes"})
public class Mc189BakedModel implements boq {
    static final java.util.List<bgg> NONE = java.util.Collections.emptyList();
    final java.util.List<bgg> quads;
    final java.util.List<bgg>[] sides;
    final bmi particle;
    final bgr transforms;
    /** -Dmc189.bb.itemcache=1 (Mc189ItemCache): модель-предмет Blockbench — рисовать списком отображения; itemList: 0 — ещё нет, >0 — номер, <0 — нельзя */
    public boolean itemCache;
    public int itemList;

    public Mc189BakedModel(java.util.List<bgg> quads, bmi particle, bgr transforms) {
        this(quads, null, particle, transforms);
    }

    public Mc189BakedModel(java.util.List<bgg> quads, java.util.List<bgg>[] sides, bmi particle, bgr transforms) {
        this.quads = quads;
        this.sides = sides;
        this.particle = particle;
        this.transforms = transforms;
    }

    public java.util.List<bgg> a(cq face) { // getFaceQuads
        if (sides == null) return NONE;
        java.util.List<bgg> l = sides[face.a()];
        return l != null ? l : NONE;
    }
    public java.util.List<bgg> a() { return quads; }   // getGeneralQuads
    public boolean b() { return false; }                // isAmbientOcclusion: наклонные грани — без сглаживания
    public boolean c() { return true; }                 // isGui3d
    public boolean d() { return false; }                // isBuiltInRenderer
    public bmi e() { return particle; }                 // getParticleTexture
    public bgr f() { return transforms; }               // getItemCameraTransforms
}
