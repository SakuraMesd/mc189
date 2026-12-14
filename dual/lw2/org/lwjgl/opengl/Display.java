package org.lwjgl.opengl;

import mc189.dual.Boot;
import mc189.dual.Switch;
import mc189.dual.api.Host;
import mc189.dual.api.Sink;
import org.lwjgl.LWJGLException;
import org.lwjgl.Sys;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

import java.nio.ByteBuffer;

/**
 * Замена Display из LWJGL 2: окно держит GLFW (mc189.dual.api.Host), рисует по-прежнему LWJGL 2 —
 * GLContext.useContext подхватывает контекст, который уже текущий в потоке.
 */
public final class Display {
    private static Host host;
    private static boolean created, fullscreen, resized;
    private static int w, h;
    private static DisplayMode mode;
    private static String title = "Cadance";
    private static boolean vsync;
    private static final Object KEY = new Object();

    private static Host h() {
        if (host == null) host = Boot.host();
        return host;
    }

    public static DisplayMode getDesktopDisplayMode() {
        int[] d = h().desktop();
        return new DisplayMode(d[0], d[1], 32, d[2]);
    }

    public static DisplayMode[] getAvailableDisplayModes() {
        int[][] m = h().modes();
        DisplayMode[] r = new DisplayMode[m.length];
        for (int i = 0; i < r.length; i++) r[i] = new DisplayMode(m[i][0], m[i][1], 32, m[i][2]);
        return r;
    }

    public static DisplayMode getDisplayMode() {
        if (mode == null) mode = getDesktopDisplayMode();
        return mode;
    }

    public static void setDisplayMode(DisplayMode m) {
        mode = m;
        if (created && !fullscreen && !m.isFullscreenCapable()) h().setSize(m.getWidth(), m.getHeight());
    }

    public static void setFullscreen(boolean on) {
        if (on == fullscreen) return;
        fullscreen = on;
        if (created) {
            h().fullscreen(on, getDisplayMode().getWidth(), getDisplayMode().getHeight());
            refresh();
        }
    }

    public static void setDisplayModeAndFullscreen(DisplayMode m) {
        mode = m;
        setFullscreen(m.isFullscreenCapable());
    }

    public static boolean isFullscreen() { return fullscreen; }

    public static void create() throws LWJGLException { create(new PixelFormat()); }

    public static void create(PixelFormat pf, ContextAttribs a) throws LWJGLException { create(pf); }

    public static void create(PixelFormat pf, Drawable d) throws LWJGLException { create(pf); }

    public static void create(PixelFormat pf) throws LWJGLException {
        if (created) return;
        Sys.initialize();
        DisplayMode m = mode != null ? mode : new DisplayMode(1280, 720);
        if (mode == null) mode = m;
        Host o = h();
        o.create(m.getWidth(), m.getHeight(), title, pf == null ? 0 : pf.getSamples(), new Sink() {
            public void key(int k, int action) { Keyboard.onKey(k, action); }
            public void character(int c) { Keyboard.onChar(c); }
            public void button(int b, boolean down) { Mouse.onButton(b, down); }
            public void cursor(double x, double y) { Mouse.onMove(x, y); }
            public void scroll(double dy) { Mouse.onScroll(dy); }
            public void inside(boolean in) { Mouse.onInside(in); }
        });
        GLContext.useContext(KEY);
        created = true;
        o.vsync(vsync);
        if (fullscreen) o.fullscreen(true, m.getWidth(), m.getHeight());
        int[] s = o.size();
        w = s[0];
        h = s[1];
        resized = w != m.getWidth() || h != m.getHeight();
        System.out.println("[dual] окно " + w + "x" + h + ", OpenGL 1.8.9: " + GL11.glGetString(GL11.GL_VERSION) + ", " + GL11.glGetString(GL11.GL_RENDERER));
    }

    public static boolean isCreated() { return created; }

    public static void destroy() {
        if (!created) return;
        created = false;
        h().destroy();
    }

    private static void refresh() {
        int[] s = h().size();
        if (s[0] > 0 && s[1] > 0 && (s[0] != w || s[1] != h)) {
            w = s[0];
            h = s[1];
            resized = true;
        }
    }

    public static void update() { update(true); }

    public static void update(boolean process) {
        if (!created) throw new IllegalStateException("Display not created");
        resized = false;
        Host o = h();
        Switch.hold(o);
        o.swap();
        if (process) o.poll();
        Switch.tick(o);
        refresh();
    }

    public static void processMessages() { if (created) h().poll(); }

    public static void swapBuffers() { h().swap(); }

    public static void sync(int fps) { Sync.sync(fps); }

    public static boolean isCloseRequested() { return created && h().shouldClose(); }
    public static boolean isVisible() { return created && !h().iconified(); }
    public static boolean isActive() { return created && h().focused(); }
    public static boolean isDirty() { return false; }
    public static boolean wasResized() { return resized; }
    public static boolean isResizable() { return true; }
    public static void setResizable(boolean b) {}
    public static void setInitialBackground(float r, float g, float b) {}
    public static void setDisplayConfiguration(float g, float b, float c) {}
    public static void setLocation(int x, int y) {}
    public static void makeCurrent() {}
    public static void releaseContext() {}
    public static boolean isCurrent() { return created; }
    public static String getTitle() { return title; }
    public static String getAdapter() { return null; }
    public static String getVersion() { return null; }

    /** Заголовок окна всегда один — у обеих версий. */
    public static void setTitle(String t) {}

    public static int setIcon(ByteBuffer[] icons) {
        if (created && icons != null) h().icon(icons);
        return icons == null ? 0 : icons.length;
    }

    public static void setVSyncEnabled(boolean b) {
        vsync = b;
        if (created) h().vsync(b);
    }

    public static void setSwapInterval(int i) { setVSyncEnabled(i > 0); }

    public static int getX() { return h().pos()[0]; }
    public static int getY() { return h().pos()[1]; }
    public static int getWidth() { return w; }
    public static int getHeight() { return h; }
    public static float getPixelScaleFactor() { return 1; }

    /** Нужна только Pbuffer — снимкам без окна в проверке загрузчика (--verify); в игре не вызывается. */
    private static DisplayImplementation impl;

    public static Drawable getDrawable() { return null; }

    static DisplayImplementation getImplementation() {
        if (impl == null) impl = org.lwjgl.LWJGLUtil.getPlatform() == org.lwjgl.LWJGLUtil.PLATFORM_WINDOWS ? new WindowsDisplay() : null;
        return impl;
    }

    private Display() {}
}
