import mc189.loader.ItemRigs;
import mc189.loader.Rig;
import org.lwjgl.opengl.GL11;

/**
 * Предмет с анимацией (mc189.loader.ItemRigs): вставка в начало RenderItem.renderItem (bjh.a(zx, boq)) — сюда сходится
 * всё: рука, слот, земля, рамка; повороты вида (display) уже сделаны. true — нарисовали сами.
 */
public final class Mc189ItemAnim {
    public static int drawn;
    static boolean warned;

    public static boolean render(zx s, boq m) {
        if (s == null || !(s.b() instanceof Mc189Item)) return false;
        ItemRigs.Item it = ItemRigs.get(((Mc189Item) s.b()).id);
        if (it == null) return false;
        Rig.binder = BIND;
        Rig.ownCull = false;
        int tex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean norm = GL11.glIsEnabled(GL11.GL_NORMALIZE);
        bfl.E(); // pushMatrix
        bfl.p(); // отсечение граней — выкл
        GL11.glEnable(GL11.GL_NORMALIZE); // масштаб 1/16 — нормали к единичной длине
        try {
            bfl.a(0.5f, 0.5f, 0.5f);
            bfl.b(-0.5f, -0.5f, -0.5f);
            if (it.fit != null) {
                bfl.b(it.fit[1], it.fit[2], it.fit[3]);
                bfl.a(it.fit[0], it.fit[0], it.fit[0]);
            }
            bfl.a(1 / 16f, 1 / 16f, 1 / 16f);
            bfl.b(it.off[0], it.off[1], it.off[2]);
            bfl.c(1f, 1f, 1f, 1f);
            it.rig.render(it.rig.pose(it.anim, (float) (System.nanoTime() / 1000000L % 100000000L / 1000.0)), 0, 0);
            drawn++;
        } catch (Throwable t) {
            if (!warned) System.err.println("[items] анимация: " + t);
            warned = true;
        } finally {
            if (!norm) GL11.glDisable(GL11.GL_NORMALIZE);
            bfl.o();
            bfl.F();
            bfl.i(tex); // обратно атлас: игра рисует дальше им
        }
        return true;
    }

    static final Rig.Binder BIND = new Rig.Binder() {
        public void bind(int tex) {
            bfl.i(tex);
        }
    };

    private Mc189ItemAnim() {}
}
