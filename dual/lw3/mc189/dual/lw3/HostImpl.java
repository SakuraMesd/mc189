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
    /** куда войти (docs/DUAL.md): сервер, пропуск, название режима */
    String tHost, tTicket, tName;
    int tPort;
    private String reason;
    private Cover cover;
    /** заставка поверх 1.21.11: пока она грузится и входит */
    private boolean covering;
    private long runAt, loadedAt;
    private boolean connected, sawConnect, leaving;
    private int stable;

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

    /** Показ кадра 1.21.11 (пока идёт вход — вместо него заставка из 1.8.9). */
    void swapNew() {
        if (covering && cover != null) {
            bindOld();
            try {
                cover.draw((System.currentTimeMillis() - runAt) / 1000f);
            } catch (Throwable t) {
                System.err.println("[dual] заставка: " + t);
                covering = false;
            }
            glfwSwapBuffers(win);
            bindNew();
            return;
        }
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
    public void target(String host, int port, String ticket, String name) {
        tHost = host;
        tPort = port;
        tTicket = ticket;
        tName = name;
    }

    @Override
    public String reason() {
        return reason;
    }

    @Override
    public void cover(Cover c) {
        cover = c;
    }

    /** Для самопроверки: как будто идёт 1.21.11. Возвращает прежнее. */
    boolean in21Test(boolean v) {
        boolean was = in21;
        in21 = v;
        return was;
    }

    /**
     * Адрес рукопожатия (Hook21 из ClientIntentionPacket): на наш сервер режима — пропуск вместо адреса. Сверяем по порту:
     * строку адреса игра может взять из обратного DNS (у IP-адреса это имя хостера, а не то, что мы дали).
     */
    String handshakeHost(String h, int port) {
        if (in21 && tTicket != null && port == tPort) return tTicket;
        return h;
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
        reason = null;
        connected = sawConnect = leaving = false;
        stable = 0;
        loadedAt = 0;
        covering = cover != null;
        runAt = System.currentTimeMillis();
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
                if (tHost != null) { // сразу на сервер режима, минуя главное меню
                    a.add("--quickPlayMultiplayer");
                    a.add(tHost + ":" + tPort);
                }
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
                if (tHost != null) connect(l);
                m.getMethod("j").invoke(mc);
                m.getMethod("r").invoke(mc); // destroy: перехвачен (suspend), сама игра не закрывается
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        } finally {
            in21 = false;
            covering = false;
            tTicket = null; // пропуск одноразовый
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

    /** ConnectScreen.startConnecting(new TitleScreen(), mc, new ServerAddress(host, port), new ServerData(...), false, null). */
    private void connect(GameLoader l) throws Exception {
        Class<?> screen = Class.forName("gsb", false, l), gfj = Class.forName("gfj", false, l);
        Class<?> addr = Class.forName("hjw", false, l), data = Class.forName("hit", false, l), type = Class.forName("hit$c", false, l);
        Object title = Class.forName("gsd", true, l).getConstructor().newInstance();
        Object a = addr.getConstructor(String.class, int.class).newInstance(tHost, tPort);
        Object other = type.getField("c").get(null);
        Object d = data.getConstructor(String.class, String.class, type).newInstance(tName == null ? "Режим" : tName, tHost + ":" + tPort, other);
        Class.forName("grb", true, l).getMethod("a", screen, gfj, addr, data, boolean.class, Class.forName("hix", false, l))
                .invoke(null, title, mc, a, d, false, null);
    }

    private java.lang.reflect.Field fLevel, fPlayer, fScreen, fOverlay, fDetails, fReason;
    private Class<?> cDisc, cTitle, cJoin, cConnect;

    private void names() throws Exception {
        if (fLevel != null) return;
        Class<?> m = Class.forName("gfj", false, game);
        fLevel = m.getDeclaredField("r");
        fPlayer = m.getDeclaredField("s");
        fScreen = m.getDeclaredField("x");
        fOverlay = m.getDeclaredField("aW");
        cDisc = Class.forName("grj", false, game);
        fDetails = cDisc.getDeclaredField("f");
        fReason = Class.forName("ww", false, game).getDeclaredField("a");
        cTitle = Class.forName("gsd", false, game);
        cJoin = Class.forName("gvp", false, game);
        cConnect = Class.forName("grb", false, game);
        for (var f : new java.lang.reflect.Field[] {fLevel, fPlayer, fScreen, fOverlay, fDetails, fReason}) f.setAccessible(true);
    }

    /** Выйти из 1.21.11 назад в 1.8.9: Minecraft.stop() — её цикл закончится сам. */
    private void leave(Object m, String why) throws Exception {
        if (leaving) return;
        leaving = true;
        reason = why;
        System.out.println("[dual] выход из режима" + (why == null ? "" : ": " + why));
        m.getClass().getMethod("u").invoke(m);
    }

    /** Каждый опрос окна в 1.21.11: вошли ли на сервер (убрать заставку), не отключились ли (назад в 1.8.9). */
    void polled() {
        if (!in21 || game == null || tHost == null && mc == null) return;
        try {
            names();
            Object m = Class.forName("gfj", false, game).getMethod("V").invoke(null);
            if (m == null) return;
            Object level = fLevel.get(m), player = fPlayer.get(m), screen = fScreen.get(m), overlay = fOverlay.get(m);
            long now = System.currentTimeMillis();
            if (overlay == null && loadedAt == 0) loadedAt = now;
            if (cConnect.isInstance(screen)) sawConnect = true;
            if (level != null && player != null) {
                connected = true;
                stable = screen == null && overlay == null ? stable + 1 : 0;
                if (stable >= 5) covering = false; // мир на экране — заставку долой
                return;
            }
            if (cDisc.isInstance(screen)) {
                Object det = fDetails.get(screen);
                Object c = det == null ? null : fReason.get(det);
                String why = c == null ? "" : (String) c.getClass().getMethod("getString").invoke(c);
                leave(m, "mc189:hub".equals(why.trim()) ? null : why.isEmpty() ? "Отключено от сервера" : why);
            } else if (connected && overlay == null && (cTitle.isInstance(screen) || cJoin.isInstance(screen))) {
                leave(m, null); // «Отключиться» в меню
            } else if (!connected && sawConnect && overlay == null && (cTitle.isInstance(screen) || cJoin.isInstance(screen))) {
                leave(m, "Не удалось подключиться к режиму");
            } else if (!connected && loadedAt != 0 && now - loadedAt > 60000) {
                leave(m, "Сервер режима не ответил");
            }
        } catch (Throwable e) {
            System.err.println("[dual] слежение за входом: " + e);
        }
    }
}
