import mc189.loader.Offhand;
import org.lwjgl.opengl.GL11;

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
            if (model.r) { bfl.b(0, 0.625f, 0); bfl.b(-20, -1, 0, 0); bfl.a(0.5f, 0.5f, 0.5f); }
            model.i.c(0.0625f);
            bfl.b(0.0625f, 0.4375f, 0.0625f);
            if (entity.av()) bfl.b(0, 0.203125f, 0);
            bfl.a(-1, 1, 1);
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
            bfl.c(1, 1, 1, 1);
            avp.a(x, y, 0, 0, 16, 16, 16, 16);
        }
        if (Offhand.id > 0) {
            zw item = zw.b(Offhand.id);
            if (item != null) {
                zx stack = new zx(item, Offhand.count, Offhand.damage);
                ave mc = ave.A();
                avc.b();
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
        int x = screen.a() / 2 - 113, y = screen.b() - 21;
        mc.P().a(new jy("minecraft", "textures/gui/mc189_offhand_hud.png"));
        bfl.c(1, 1, 1, 1);
        avp.a(x - 5, y - 2, 0, 0, 29, 24, 29, 24);
        zx stack = new zx(item, Offhand.count, Offhand.damage);
        avc.b();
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
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushMatrix();
        try {
            avc.b();
            GL11.glColor4f(1, 1, 1, 1);
            GL11.glTranslatef(-0.65f, -0.6f, -1.0f);
            GL11.glRotatef(35, 0, 1, 0);
            GL11.glPushMatrix();
            try {
                Object playerRenderer = mc.af().a((pk) mc.h);
                if (playerRenderer instanceof bln) ((bln) playerRenderer).c(mc.h);
            } finally { GL11.glPopMatrix(); }
            GL11.glTranslatef(0.0f, 0.30f, -0.12f);
            GL11.glScalef(-1, 1, 1);
            GL11.glFrontFace(GL11.GL_CW);
            renderer.a(mc.h, new zx(item, Offhand.count, Offhand.damage), bgr.b.class.getEnumConstants()[2]);
        } catch (Throwable t) {
            System.err.println("[offhand] отрисовка: " + t);
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }
    private Mc189Offhand() {}
}
