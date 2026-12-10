import mc189.loader.Offhand;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

/** Предварительная отрисовка дополнительной руки после ванильной основной. */
public final class Mc189Offhand {
    public static void renderThird(bjl renderer, pr entity) {
        if (!(entity instanceof wn) || Mc189Gun.isGun(entity.bA())) return;
        ave mc = ave.A();
        int[] item = entity == mc.h && Offhand.available && Offhand.id > 0
                ? new int[] {Offhand.id, Offhand.count, Offhand.damage} : Offhand.others.get(entity.F());
        if (item == null || !(renderer.b() instanceof bbj)) return;
        zw type = zw.b(item[0]);
        if (type == null) return;
        bfl.E();
        try {
            bbj model = (bbj) renderer.b();
            if (model.r) { bfl.b(0f, 0.625f, 0f); bfl.b(-20f, -1f, 0f, 0f); bfl.a(0.5f, 0.5f, 0.5f); }
            model.i.c(0.0625f);
            bfl.b(0.0625f, 0.4375f, 0.0625f);
            if (entity.av()) bfl.b(0f, 0.203125f, 0f);
            bfl.a(-1f, 1f, 1f);
            GL11.glFrontFace(GL11.GL_CW);
            mc.ah().a(entity, new zx(type, item[1], item[2]), bgr.b.class.getEnumConstants()[1]);
        } catch (Throwable t) {
            System.err.println("[offhand] третье лицо: " + t);
        } finally {
            GL11.glFrontFace(GL11.GL_CCW);
            bfl.F();
        }
    }

    /** На фоне окна игрока; координаты за пределами сетки крафта и брони. */
    public static void inventoryDraw(ayl gui) {
        if (!(gui instanceof azc) || !Offhand.available) return;
        int x = gui.i + 77, y = gui.r + 62;
        avp.a(x - 1, y - 1, x + 17, y + 17, 0xff555555);
        avp.a(x, y, x + 16, y + 16, 0xff8b8b8b);
        if (Offhand.id <= 0) {
            ave.A().P().a(new jy("minecraft", "textures/gui/mc189_offhand_slot.png"));
            bfl.c(1f, 1f, 1f, 1f);
            avp.a(x, y, 0, 0, 16, 16, 16, 16);
        }
        if (Offhand.id > 0) {
            zw item = zw.b(Offhand.id);
            if (item != null) {
                zx stack = new zx(item, Offhand.count, Offhand.damage);
                ave mc = ave.A();
                avc.c(); // GUI-освещение, как у ванильного хотбара
                mc.ag().a(stack, x, y);
                mc.ag().a(mc.k, stack, x, y);
                avc.a();
            }
        }
    }

    public static boolean inventoryClick(ayl gui, int mx, int my, int button) {
        if (!(gui instanceof azc) || !Offhand.available) return false;
        int x = gui.i + 77, y = gui.r + 62;
        if (mx < x || mx >= x + 16 || my < y || my >= y + 16) return false;
        boolean shift = org.lwjgl.input.Keyboard.isKeyDown(org.lwjgl.input.Keyboard.KEY_LSHIFT)
                || org.lwjgl.input.Keyboard.isKeyDown(org.lwjgl.input.Keyboard.KEY_RSHIFT);
        Offhand.click(button, shift);
        return true;
    }

    public static boolean inventoryKey(ayl gui, int key) {
        if (!(gui instanceof azc) || !Offhand.available) return false;
        ave mc = ave.A();
        if (mc == null || mc.d <= 0 || mc.e <= 0) return false;
        int mx = org.lwjgl.input.Mouse.getX() * gui.l / mc.d;
        int my = gui.m - org.lwjgl.input.Mouse.getY() * gui.m / mc.e - 1;
        int x = gui.i + 77, y = gui.r + 62;
        if (mx < x || mx >= x + 16 || my < y || my >= y + 16) return false;
        for (int i = 0; i < mc.t.aw.length && i < 9; i++) {
            if (key == mc.t.aw[i].i() && key != 0) { Offhand.slotKey(3, i); return true; }
        }
        if (key == mc.t.ah.i() && key != 0) {
            boolean all = org.lwjgl.input.Keyboard.isKeyDown(org.lwjgl.input.Keyboard.KEY_LCONTROL)
                    || org.lwjgl.input.Keyboard.isKeyDown(org.lwjgl.input.Keyboard.KEY_RCONTROL);
            Offhand.slotKey(4, all ? 1 : 0);
            return true;
        }
        if (Mc189Gun.keyOffhand != null && key == Mc189Gun.keyOffhand.i() && key != 0) {
            Offhand.swap();
            return true;
        }
        return false;
    }

    public static void hud() {
        ave mc = ave.A();
        if (!Offhand.available || mc == null || mc.h == null || Offhand.id <= 0) return;
        zw item = zw.b(Offhand.id);
        if (item == null) return;
        avr screen = new avr(mc);
        // как 1.21: спрайт hotbar_offhand_left 29×24 у (cx-120, h-23), предмет у (cx-117, h-19)
        int x = screen.a() / 2 - 117, y = screen.b() - 19;
        mc.P().a(new jy("minecraft", "textures/gui/mc189_offhand_hud.png"));
        bfl.c(1f, 1f, 1f, 1f);
        avp.a(x - 3, y - 4, 0, 0, 29, 24, 29, 24);
        zx stack = new zx(item, Offhand.count, Offhand.damage);
        avc.c(); // GUI-освещение, как у ванильного хотбара
        mc.ag().a(stack, x, y);
        mc.ag().a(mc.k, stack, x, y);
        avc.a();
    }

    public static void render(bfn renderer, float partialTicks) {
        ave mc = ave.A();
        if (!Offhand.available || Offhand.id <= 0 || mc == null || mc.h == null) return;
        if (Mc189Gun.holding()) return; // собственная двухручная анимация оружия
        zw item = zw.b(Offhand.id);
        if (item == null) return;
        // Как ванильный ItemRenderer.renderItemInFirstPerson для основной руки, только зеркально (левая рука,
        // как firstperson_lefthand в 1.9+). Без glPushAttrib: он ломал кэш состояний bfl (GlStateManager),
        // и после него хотбар рисовался с чужим освещением. Руку под предметом не рисуем — как в новых версиях.
        bew p = mc.h;
        bfl.E();
        try {
            float pitch = p.B + (p.z - p.B) * partialTicks, yaw = p.A + (p.y - p.A) * partialTicks;
            bfl.E();
            bfl.b(pitch, 1, 0, 0);
            bfl.b(yaw, 0, 1, 0);
            avc.b(); // enableStandardItemLighting в повороте камеры, как rotateArroundXAndY
            bfl.F();
            GL11.glEnable(GL12.GL_RESCALE_NORMAL);
            bfl.c(1f, 1f, 1f, 1f);
            bfl.a(-1f, 1f, 1f);                 // зеркало: правая рука -> левая
            GL11.glFrontFace(GL11.GL_CW);
            bfl.b(0.56f, -0.52f, -0.72f);    // transformFirstPersonItem(0, 0)
            bfl.b(45f, 0f, 1f, 0f); // только float: bfl.b(int×4) — это glViewport!
            bfl.a(0.4f, 0.4f, 0.4f);
            renderer.a(p, new zx(item, Offhand.count, Offhand.damage), bgr.b.class.getEnumConstants()[2]);
        } catch (Throwable t) {
            System.err.println("[offhand] отрисовка: " + t);
        } finally {
            GL11.glFrontFace(GL11.GL_CCW);
            GL11.glDisable(GL12.GL_RESCALE_NORMAL);
            avc.a();
            bfl.F();
        }
    }
    private Mc189Offhand() {}
}
