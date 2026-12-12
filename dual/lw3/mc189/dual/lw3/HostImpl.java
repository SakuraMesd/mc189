package mc189.dual.lw3;

import mc189.dual.api.Host;
import mc189.dual.api.Sink;
import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.*;
import org.lwjgl.opengl.WGL;
import org.lwjgl.system.JNI;
import org.lwjgl.system.Platform;
import org.lwjgl.system.macosx.ObjCRuntime;
import org.lwjgl.system.windows.User32;

import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.system.MemoryUtil.NULL;

/**
 * Окно GLFW и две игры в нём. У окна два контекста OpenGL: свой (старая графика — 1.8.9) и от невидимого окна-помощника
 * (3.3 core — 1.21.11), который привязывается к поверхности главного окна. Всё — в одном (главном) потоке.
 */
public final class HostImpl implements Host {
    static HostImpl self;

    long win, helper;
    private Sink sink;
    private boolean oldVsync, in21, started;
    private int winX, winY, winW, winH;
    private int lastW, lastH;
    /** обработчики окна от 1.21.11, пока она спит */
    private Object[] theirs;
    private int theirCursor = GLFW_CURSOR_NORMAL;
    private GameLoader game;
    private final List<String> args = new ArrayList<>();
    /** экземпляр Minecraft 1.21.11 после первого запуска */
    Object mc;

    public HostImpl() {
        self = this;
    }

    // ---------- окно ----------

    @Override
    public void create(int w, int h, String title, int samples, Sink sink) {
        this.sink = sink;
        GLFWErrorCallback.createPrint(System.err).set();
        if (!glfwInit()) throw new IllegalStateException("GLFW не запустился");
        hints();
        if (samples > 0) glfwWindowHint(GLFW_SAMPLES, samples);
        glfwWindowHint(GLFW_VISIBLE, Boolean.getBoolean("mc189.dual.hidden") ? GLFW_FALSE : GLFW_TRUE);
        win = glfwCreateWindow(w, h, title, NULL, NULL);
        if (win == NULL) throw new IllegalStateException("окно GLFW не создано");
        glfwMakeContextCurrent(win);
        glfwSwapInterval(0);
        setAll(mine());
    }

    private static void hints() {
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_COCOA_RETINA_FRAMEBUFFER, GLFW_FALSE); // точки окна = пиксели, как в LWJGL 2
        glfwWindowHint(GLFW_DEPTH_BITS, 24);
        glfwWindowHint(GLFW_STENCIL_BITS, 8);
    }

    @Override
    public void poll() {
        glfwPollEvents();
    }

    @Override
    public void swap() {
        glfwSwapBuffers(win);
    }

    @Override
    public boolean shouldClose() {
        return glfwWindowShouldClose(win);
    }

    @Override
    public boolean focused() {
        return glfwGetWindowAttrib(win, GLFW_FOCUSED) == GLFW_TRUE;
    }

    @Override
    public boolean iconified() {
        return glfwGetWindowAttrib(win, GLFW_ICONIFIED) == GLFW_TRUE;
    }

    @Override
    public int[] size() {
        int[] w = new int[1], h = new int[1];
        glfwGetFramebufferSize(win, w, h);
        return new int[] {w[0], h[0]};
    }

    @Override
    public int[] pos() {
        int[] x = new int[1], y = new int[1];
        glfwGetWindowPos(win, x, y);
        return new int[] {x[0], y[0]};
    }

    @Override
    public void setSize(int w, int h) {
        glfwSetWindowSize(win, w, h);
    }

    @Override
    public int[] desktop() {
        if (!glfwInit()) throw new IllegalStateException("GLFW не запустился");
        GLFWVidMode m = glfwGetVideoMode(glfwGetPrimaryMonitor());
        return m == null ? new int[] {1280, 720, 60} : new int[] {m.width(), m.height(), m.refreshRate()};
    }

    @Override
    public int[][] modes() {
        if (!glfwInit()) throw new IllegalStateException("GLFW не запустился");
        GLFWVidMode.Buffer b = glfwGetVideoModes(glfwGetPrimaryMonitor());
        if (b == null) return new int[][] {desktop()};
        int[][] r = new int[b.remaining()][];
        for (int i = 0; i < r.length; i++) {
            GLFWVidMode m = b.get(i);
            r[i] = new int[] {m.width(), m.height(), m.refreshRate()};
        }
        return r;
    }

    /** экран, на котором сейчас окно */
    private long monitor() {
        int[] p = pos(), s = size();
        int cx = p[0] + s[0] / 2, cy = p[1] + s[1] / 2;
        PointerBuffer ms = glfwGetMonitors();
        if (ms != null) for (int i = 0; i < ms.remaining(); i++) {
            int[] x = new int[1], y = new int[1];
            glfwGetMonitorPos(ms.get(i), x, y);
            GLFWVidMode v = glfwGetVideoMode(ms.get(i));
            if (v != null && cx >= x[0] && cy >= y[0] && cx < x[0] + v.width() && cy < y[0] + v.height()) return ms.get(i);
        }
        return glfwGetPrimaryMonitor();
    }

    @Override
    public void fullscreen(boolean on, int w, int h) {
        if (on) {
            int[] p = pos(), s = size();
            winX = p[0];
            winY = p[1];
            winW = s[0];
            winH = s[1];
            long m = monitor();
            GLFWVidMode v = glfwGetVideoMode(m);
            if (v == null) return;
            glfwSetWindowMonitor(win, m, 0, 0, v.width(), v.height(), v.refreshRate());
        } else if (winW > 0) {
            glfwSetWindowMonitor(win, NULL, winX, winY, winW, winH, GLFW_DONT_CARE);
        }
        glfwSwapInterval(oldVsync ? 1 : 0);
    }

    @Override
    public void title(String t) {
        glfwSetWindowTitle(win, t);
    }

    @Override
    public void icon(ByteBuffer[] images) {
        if (Platform.get() == Platform.MACOSX) return; // значок окна на Mac не бывает
        try (GLFWImage.Buffer b = GLFWImage.malloc(images.length)) {
            List<ByteBuffer> keep = new ArrayList<>();
            for (int i = 0; i < images.length; i++) {
                ByteBuffer s = images[i].duplicate();
                int side = (int) Math.sqrt(s.remaining() / 4);
                ByteBuffer d = org.lwjgl.BufferUtils.createByteBuffer(s.remaining());
                d.put(s).flip();
                keep.add(d);
                b.get(i).set(side, side, d);
            }
            glfwSetWindowIcon(win, b);
            java.lang.ref.Reference.reachabilityFence(keep);
        }
    }

    @Override
    public void vsync(boolean on) {
        oldVsync = on;
        glfwSwapInterval(on ? 1 : 0);
    }

    @Override
    public void grab(boolean on) {
        glfwSetInputMode(win, GLFW_CURSOR, on ? GLFW_CURSOR_DISABLED : GLFW_CURSOR_NORMAL);
    }

    @Override
    public void cursorPos(double x, double y) {
        glfwSetCursorPos(win, x, y);
    }

    @Override
    public double[] cursorPos() {
        double[] x = new double[1], y = new double[1];
        glfwGetCursorPos(win, x, y);
        return new double[] {x[0], y[0]};
    }

    @Override
    public void destroy() {
        glfwHideWindow(win); // процесс завершается сразу после этого
    }

    // ---------- обработчики событий ----------

    private Object[] mine() {
        Sink s = sink;
        return new Object[] {
                GLFWKeyCallback.create((w, key, sc, action, mods) -> s.key(key, action)),
                GLFWCharCallback.create((w, c) -> s.character(c)),
                null,
                GLFWMouseButtonCallback.create((w, b, action, mods) -> s.button(b, action != GLFW_RELEASE)),
                GLFWCursorPosCallback.create((w, x, y) -> s.cursor(x, y)),
                GLFWScrollCallback.create((w, dx, dy) -> s.scroll(dy)),
                GLFWCursorEnterCallback.create((w, in) -> s.inside(in)),
                null, null, null, null, null, null, null};
    }


    /** Поставить обработчики, вернуть прежние. */
    private Object[] setAll(Object[] a) {
        return new Object[] {
                glfwSetKeyCallback(win, (GLFWKeyCallback) a[0]),
                glfwSetCharCallback(win, (GLFWCharCallback) a[1]),
                glfwSetCharModsCallback(win, (GLFWCharModsCallback) a[2]),
                glfwSetMouseButtonCallback(win, (GLFWMouseButtonCallback) a[3]),
                glfwSetCursorPosCallback(win, (GLFWCursorPosCallback) a[4]),
                glfwSetScrollCallback(win, (GLFWScrollCallback) a[5]),
                glfwSetCursorEnterCallback(win, (GLFWCursorEnterCallback) a[6]),
                glfwSetFramebufferSizeCallback(win, (GLFWFramebufferSizeCallback) a[7]),
                glfwSetWindowSizeCallback(win, (GLFWWindowSizeCallback) a[8]),
                glfwSetWindowFocusCallback(win, (GLFWWindowFocusCallback) a[9]),
                glfwSetWindowPosCallback(win, (GLFWWindowPosCallback) a[10]),
                glfwSetWindowIconifyCallback(win, (GLFWWindowIconifyCallback) a[11]),
                glfwSetDropCallback(win, (GLFWDropCallback) a[12]),
                glfwSetWindowCloseCallback(win, (GLFWWindowCloseCallback) a[13])};
    }

    // ---------- два контекста OpenGL в одном окне ----------

    private static long objc(String sel) {
        return ObjCRuntime.sel_getUid(sel);
    }

    private static final class Mac {
        static final long SEND = ObjCRuntime.getLibrary().getFunctionAddress("objc_msgSend");

        static long get(long obj, String sel) {
            return JNI.invokePPP(obj, objc(sel), SEND);
        }

        static void run(long obj, String sel) {
            JNI.invokePPV(obj, objc(sel), SEND);
        }

        static void set(long obj, String sel, long arg) {
            JNI.invokePPPV(obj, objc(sel), arg, SEND);
        }

        /** Переставить поверхность окна с одного контекста на другой. */
        static void bind(long win, long from, long to) {
            run(from, "clearDrawable");
            set(to, "setView:", get(GLFWNativeCocoa.glfwGetCocoaWindow(win), "contentView"));
            run(to, "makeCurrentContext");
            run(to, "update");
        }
    }

    /** Контекст 1.21.11 (OpenGL 3.3 core) — на поверхность главного окна. */
    void bindNew() {
        if (helper == NULL) {
            hints();
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            glfwWindowHint(GLFW_OPENGL_FORWARD_COMPAT, GLFW_TRUE);
            helper = glfwCreateWindow(16, 16, "", NULL, NULL);
            if (helper == NULL) throw new IllegalStateException("видеокарта не дала OpenGL 3.3 для 1.21.11");
        }
        switch (Platform.get()) {
            case WINDOWS -> wgl(GLFWNativeWGL.glfwGetWGLContext(helper));
            case MACOSX -> Mac.bind(win, GLFWNativeNSGL.glfwGetNSGLContext(win), GLFWNativeNSGL.glfwGetNSGLContext(helper));
            default -> throw new IllegalStateException("только Windows и macOS");
        }
        lastW = lastH = 0;
    }

    /** Назад — контекст 1.8.9. */
    void bindOld() {
        switch (Platform.get()) {
            case WINDOWS -> wgl(GLFWNativeWGL.glfwGetWGLContext(win));
            case MACOSX -> {
                if (helper != NULL) Mac.bind(win, GLFWNativeNSGL.glfwGetNSGLContext(helper), GLFWNativeNSGL.glfwGetNSGLContext(win));
            }
            default -> {}
        }
    }

    private void wgl(long ctx) {
        long dc = User32.GetDC(GLFWNativeWin32.glfwGetWin32Window(win));
        if (!WGL.wglMakeCurrent(dc, ctx)) throw new IllegalStateException("не переключить контекст OpenGL");
    }

    /** Показ кадра 1.21.11. */
    void swapNew() {
        if (Platform.get() == Platform.MACOSX) {
            long c = GLFWNativeNSGL.glfwGetNSGLContext(helper);
            int[] s = size();
            if (s[0] != lastW || s[1] != lastH) {
                lastW = s[0];
                lastH = s[1];
                Mac.run(c, "update");
            }
            Mac.run(c, "flushBuffer");
        } else {
            glfwSwapBuffers(win); // на Windows показывает поверхность окна, чей бы контекст ни рисовал
        }
    }

    // ---------- 1.21.11 ----------

    private synchronized GameLoader loader() throws Exception {
        if (game == null) {
            List<Path> cp = new ArrayList<>();
            for (String l : Files.readAllLines(Path.of(System.getProperty("mc189.dual.conf")), StandardCharsets.UTF_8)) {
                if (l.startsWith("game=")) cp.add(Path.of(l.substring(5)));
                else if (l.startsWith("arg=")) args.add(l.substring(4));
            }
            game = new GameLoader(cp, HostImpl.class.getClassLoader());
        }
        return game;
    }

    private static final String[] PROPS = {"log4j.configurationFile", "java.awt.headless"};

    private static String[] props() {
        String[] r = new String[PROPS.length];
        for (int i = 0; i < r.length; i++) r[i] = System.getProperty(PROPS[i]);
        return r;
    }

    private static void props(String[] v) {
        for (int i = 0; i < v.length; i++) {
            if (v[i] == null) System.clearProperty(PROPS[i]);
            else System.setProperty(PROPS[i], v[i]);
        }
    }

    @Override
    public void prepare21() throws Throwable {
        if (started) return;
        GameLoader l = loader();
        String[] saved = props();
        PrintStream out = System.out, err = System.err;
        Thread.currentThread().setContextClassLoader(l);
        System.clearProperty("log4j.configurationFile"); // настройки журнала 1.8.9 новой версии не подходят
        try {
            // SharedConstants.tryDetectVersion, Bootstrap.bootStrap (имена 1.21.11)
            Class.forName("w", true, l).getMethod("a").invoke(null);
            Class.forName("amv", true, l).getMethod("a").invoke(null);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        } finally {
            props(saved);
            System.setOut(out);
            System.setErr(err);
        }
    }

    @Override
    public void run21() throws Throwable {
        GameLoader l = loader();
        Thread t = Thread.currentThread();
        ClassLoader ccl = t.getContextClassLoader();
        String name = t.getName();
        int prio = t.getPriority();
        String[] saved = props();
        PrintStream out = System.out, err = System.err;
        in21 = true;
        glfwSetInputMode(win, GLFW_CURSOR, GLFW_CURSOR_NORMAL);
        Object[] old = setAll(theirs != null ? theirs : new Object[14]);
        try {
            t.setContextClassLoader(l);
            System.clearProperty("log4j.configurationFile");
            if (mc == null) {
                if (started) throw new IllegalStateException("1.21.11 в этом запуске уже не стартовала — перезапустите игру");
                started = true;
                int[] s = size();
                List<String> a = new ArrayList<>(args);
                a.add("--width");
                a.add(String.valueOf(s[0]));
                a.add("--height");
                a.add(String.valueOf(s[1]));
                Class.forName("net.minecraft.client.main.Main", true, l).getMethod("main", String[].class).invoke(null, (Object) a.toArray(new String[0]));
            } else {
                bindNew();
                int[] s = size();
                // размер окна мог измениться, пока играли в 1.8.9
                if (theirs != null && theirs[7] instanceof GLFWFramebufferSizeCallback c) c.invoke(win, s[0], s[1]);
                if (theirs != null && theirs[8] instanceof GLFWWindowSizeCallback c) c.invoke(win, s[0], s[1]);
                glfwSetInputMode(win, GLFW_CURSOR, theirCursor);
                Class<?> m = mc.getClass();
                var running = m.getDeclaredField("aZ");
                running.setAccessible(true);
                running.setBoolean(mc, true);
                m.getMethod("j").invoke(mc);
                m.getMethod("r").invoke(mc); // destroy: перехвачен (suspend), сама игра не закрывается
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        } finally {
            in21 = false;
            f9 = true;
            theirCursor = glfwGetInputMode(win, GLFW_CURSOR);
            theirs = setAll(old);
            glfwSetCursor(win, NULL);
            glfwSetInputMode(win, GLFW_CURSOR, GLFW_CURSOR_NORMAL);
            bindOld();
            glfwSwapInterval(oldVsync ? 1 : 0);
            props(saved);
            System.setOut(out);
            System.setErr(err);
            t.setName(name);
            t.setPriority(prio);
            t.setContextClassLoader(ccl);
        }
    }

    /** Minecraft.destroy в 1.21.11: вместо выхода из процесса — сон. true — не закрываться. */
    boolean suspend(Object minecraft) {
        mc = minecraft;
        try { // музыка меню не должна играть дальше: Minecraft.getSoundManager().stop()
            Object snd = minecraft.getClass().getMethod("ap").invoke(minecraft);
            snd.getClass().getMethod("d").invoke(snd);
        } catch (Throwable t) {
            System.err.println("[dual] звук 1.21.11: " + t);
        }
        return true;
    }

    private boolean f9 = true;

    /** F9 внутри 1.21.11 — назад. */
    void polled() {
        if (!in21) return;
        boolean down = glfwGetKey(win, GLFW_KEY_F9) == GLFW_PRESS;
        if (down && !f9) {
            try {
                Class<?> c = Class.forName("gfj", false, game);
                Object m = c.getMethod("V").invoke(null);
                if (m != null) c.getMethod("u").invoke(m); // stop(): цикл 1.21.11 закончится сам
            } catch (Throwable t) {
                System.err.println("[dual] F9: " + t);
            }
        }
        f9 = down;
    }
}
