/** Запечённая модель из Blockbench: готовые четырёхугольники, рисуются в сетке чанка (boq — IBakedModel). */
public class Mc189BakedModel implements boq {
    final java.util.List<bgg> quads;
    final bmi particle;
    final bgr transforms;

    public Mc189BakedModel(java.util.List<bgg> quads, bmi particle, bgr transforms) {
        this.quads = quads;
        this.particle = particle;
        this.transforms = transforms;
    }

    public java.util.List<bgg> a(cq face) { return java.util.Collections.emptyList(); } // getFaceQuads: прятать нечего
    public java.util.List<bgg> a() { return quads; }   // getGeneralQuads
    public boolean b() { return false; }                // isAmbientOcclusion: наклонные грани — без сглаживания
    public boolean c() { return true; }                 // isGui3d
    public boolean d() { return false; }                // isBuiltInRenderer
    public bmi e() { return particle; }                 // getParticleTexture
    public bgr f() { return transforms; }               // getItemCameraTransforms
}
