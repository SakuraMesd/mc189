import mc189.loader.NpcModels;
import mc189.loader.Rig;
import org.lwjgl.opengl.GL11;

/**
 * НПС с моделью Blockbench (docs/LOBBY.md §7): вставка в начало RenderPlayer.doRender (bln). Есть привязка и модель
 * загружена — рисуем её (тело по renderYawOffset, голова доворачивается взглядом, анимация idle по кругу) и
 * ванильного игрока не рисуем. Нет — false, игра рисует как обычно (скин НПС).
 */
public final class Mc189Npc {
    static {
        // текстуры — через GlStateManager (его кэш привязки должен знать, что привязано); отсечение граней — тоже он
        Rig.binder = new Rig.Binder() {
            public void bind(int tex) {
                bfl.i(tex);
            }
        };
        Rig.ownCull = false;
    }

    public static boolean render(bet e, double x, double y, double z, float yaw, float pt) {
        if (e.v()) return true; // наблюдатель: игра рисовала бы его голову
        NpcModels.Bind b = NpcModels.bound(e.F());
        if (b == null) return false;
        Rig rig = NpcModels.rig(b.sha);
        if (rig == null || rig.failed()) return false; // модель ещё едет или не рисуется — обычный игрок со скином НПС
        float body = e.aJ + (e.aI - e.aJ) * pt;
        float head = e.aL + (e.aK - e.aL) * pt;
        float pitch = e.B + (e.z - e.B) * pt;
        float dy = head - body;
        while (dy < -180) dy += 360;
        while (dy >= 180) dy -= 360;
        Rig.Anim an = b.anim.isEmpty() ? rig.anim("idle") : rig.anim(b.anim);
        if (an == null) for (Rig.Anim a : rig.anims) if (a.loop == 1) { an = a; break; }
        float t = (System.nanoTime() - b.t0) / 1e9f;
        // анимация по клику: пока идёт — она, потом снова обычная
        String once = b.once;
        if (once != null) {
            Rig.Anim oa = rig.anim(once);
            float ot = (System.nanoTime() - b.onceT0) / 1e9f;
            if (oa != null && ot < oa.len) {
                an = oa;
                t = ot;
            } else {
                b.once = null;
            }
        }
        bfl.E();
        bfl.p(); // отсечение граней — выкл (как ванильный doRender)
        GL11.glEnable(GL11.GL_NORMALIZE); // масштаб 1/16 — нормали к единичной длине (GlStateManager это не кэширует)
        try {
            bfl.b((float) x, (float) y, (float) z);
            bfl.b(180f - body, 0f, 1f, 0f); // лицо модели — на север (−Z), как в Blockbench
            float s = b.scale / 16f;
            bfl.a(s, s, s);
            bfl.c(1f, 1f, 1f, 1f);
            rig.render(rig.pose(an, t), -Math.max(-75f, Math.min(75f, dy)), -pitch);
        } catch (Throwable t1) {
            System.err.println("[npc] отрисовка: " + t1);
        } finally {
            GL11.glDisable(GL11.GL_NORMALIZE);
            bfl.o();
            bfl.F();
        }
        return !rig.failed(); // сломалась в этом кадре — пусть игра нарисует игрока
    }

    private Mc189Npc() {}
}
