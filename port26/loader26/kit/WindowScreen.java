package honoka.loader26.kit;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Хозяин окна 1.8.9 — как Mc189Screen/Screens.Host: мышь в пикселях окна, клавиши кодами LWJGL2, мир за окном не
 * размывается (затемнение 0x66060810 — только если dims()), без паузы, закрывается при смерти. Символ и клавиша в 26
 * приходят раздельно: keyPressed → key('\0', код), charTyped → key(символ, 0).
 */
public final class WindowScreen extends Screen {
    Window win;

    WindowScreen(Window w) {
        super(Component.literal(w.id()));
        win = w;
    }

    // ---------- открыть / закрыть (Screens.open/close 1.8.9) ----------

    static void open(Window w) {
        Window old = Kit.current;
        if (old == w) return;
        Kit.current = w;
        if (Gfx.headless) {
            if (old != null) old.close();
            return;
        }
        var gui = Minecraft.getInstance().gui;
        if (gui.screen() instanceof WindowScreen s) { // наш экран уже показан — подменить окно
            s.win = w;
            if (old != null) old.close();
            return;
        }
        gui.setScreen(new WindowScreen(w));
        if (old != null) old.close();
    }

    static void close(Window w) {
        if (Kit.current != w || w == null) return;
        if (!Gfx.headless && Minecraft.getInstance().gui.screen() instanceof WindowScreen s && s.win == w) {
            Minecraft.getInstance().gui.setScreen(null); // → removed() → w.close()
            return;
        }
        Kit.current = null;
        w.close();
    }

    // ---------- экран ----------

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false; // Esc решает окно
    }

    private int px(double gui) {
        return (int) Math.floor(gui * minecraft.getWindow().getGuiScale());
    }

    private void size() {
        var w = minecraft.getWindow();
        win.size(w.getWidth(), w.getHeight());
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g) {
        if (win.dims()) g.fill(0, 0, width, height, 0x66060810); // без размытия, как 1.8.9
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        Window w = win;
        Gfx.begin(g);
        try {
            size();
            var wd = minecraft.getWindow();
            int mx = px(minecraft.mouseHandler.getScaledXPos(wd)), my = px(minecraft.mouseHandler.getScaledYPos(wd));
            w.draw(mx, my, g.partialTicks());
        } catch (Throwable t) {
            Kit.warn("кадр окна " + w.id(), t);
        } finally {
            Gfx.end();
        }
    }

    /** Ошибка в обработчике окна не роняет игру (26.4.1 превращает её в краш): в журнал, окно живёт дальше. */
    private void safe(String what, Runnable r) {
        try {
            size();
            r.run();
        } catch (Throwable t) {
            Kit.warn(what + " окна " + win.id(), t);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent e, boolean twice) {
        size();
        safe("клик", () -> win.click(px(e.x()), px(e.y()), e.isRightMouse() ? 1 : e.isMiddleMouse() ? 2 : e.isLeftMouse() ? 0 : e.button()));
        return true;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent e, double dx, double dy) {
        size();
        safe("перетаскивание", () -> win.drag(px(e.x()), px(e.y())));
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent e) {
        size();
        safe("отпускание", () -> win.release(px(e.x()), px(e.y())));
        return true;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (dy != 0) {
            size();
            safe("колесо", () -> win.wheel(px(x), px(y), dy > 0 ? 120 : -120));
        }
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent e) {
        int code = Keys.lwjgl(e.key());
        if (code == 0 || e.key() >= 58 && e.key() <= 69) return false; // F1…F12 — игре (снимок, полный экран, отладка)
        size();
        safe("клавиша", () -> win.key('\0', code));
        return true;
    }

    @Override
    public boolean charTyped(CharacterEvent e) {
        int c = e.codepoint();
        if (c < 32 || c >= 0x10000 || c == 127) return false;
        size();
        safe("символ", () -> win.key((char) c, 0));
        return true;
    }

    @Override
    public void tick() {
        var p = minecraft.player;
        if (p == null || p.isDeadOrDying()) {
            close(win); // смерть: окно закрыть, экран смерти откроет игра
            return;
        }
        for (Runnable r : Kit.ticks) {
            try {
                r.run();
            } catch (RuntimeException e) {
                Kit.warn("тик окна", e);
            }
        }
    }

    @Override
    public void removed() {
        Window w = win;
        if (Kit.current == w) Kit.current = null;
        win = DEAD;
        if (w != DEAD) w.close();
    }

    /** окно после закрытия: события в пустоту */
    private static final Window DEAD = new Window() {
        public void size(int w, int h) {}

        public void draw(int mx, int my, float pt) {}

        public void click(int mx, int my, int btn) {}

        public void drag(int mx, int my) {}

        public void release(int mx, int my) {}

        public void wheel(int mx, int my, int d) {}

        public void key(char c, int code) {}

        public void close() {}

        public String id() {
            return "";
        }
    };
}
