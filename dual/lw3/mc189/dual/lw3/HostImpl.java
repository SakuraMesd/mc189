package mc189.dual.lw3;

import mc189.dual.api.Host;
import mc189.dual.api.Sink;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.sdl.*;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.Platform;

import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;

import static org.lwjgl.sdl.SDLEvents.*;
import static org.lwjgl.sdl.SDLInit.*;
import static org.lwjgl.sdl.SDLKeyboard.*;
import static org.lwjgl.sdl.SDLMouse.*;
import static org.lwjgl.sdl.SDLVideo.*;

/**
 * Одно окно SDL3 и две игры в нём (docs/DUAL.md). У окна два контекста OpenGL: свой (старая графика — 1.8.9) и тот,
 * что создаёт себе 26.3 (её окно SDL подменено нашим, см. Hook26 и мод honoka-dual). 26.3 запускается через Fabric
 * (Knot) в своём загрузчике классов; LWJGL 3 — общая, у нас. Всё — в одном (главном) потоке.
 */
public final class HostImpl implements Host {
    static HostImpl self;

    long win, ctxOld, ctxNew;
    /**
     * Невидимое окно для 26.3, пока она работает в фоне: в видимом рисует только 1.8.9. Два контекста разных потоков на
     * одном окне NVIDIA терпит, а на AMD игроки видели мерцание (14 дек). 0 — не получилось, тогда оба на win.
     */
    long back;
    private int samples;
    private Sink sink;
    private boolean oldVsync, closing, started;
    volatile boolean in21;
    /** внутри обработчика Hook26: свои вызовы SDL — напрямую */
    boolean inHook;
    private long winX, winY;
    private int winW, winH;
    /** курсор в захвате (относительный режим SDL): копим смещения, как «виртуальное» место у GLFW */
    private boolean grabbed;
    private double vx, vy, mx, my;
    /** размер, о котором 26.3 знает (при входе — сообщить новый) */
    private int seenW, seenH;
    /** размер окна в пикселях — для запуска 26.3 из фонового потока (SDL — только в главном) */
    private volatile int curW = 1280, curH = 720;
    /** экземпляр Minecraft 26.3 после первого запуска */
    Object mc;
    /** куда войти (docs/DUAL.md): сервер, пропуск, название режима */
    String tHost, tTicket, tName;
    int tPort;
    private String reason;
    private Cover cover;
    /** заставка поверх 26.3: пока она грузится и входит */
    volatile boolean covering;
    private long runAt, loadedAt;
    /** вертикальная синхронизация 26.3 к моменту выхода: вернуть при следующем входе */
    private int newInterval;
    private boolean connected, sawConnect, leaving, connectAsked;
    private int stable;
    private final Probe probe = new Probe();
    private final Bench bench = Bench.ON ? new Bench() : null;
    private final Auto auto = Auto.ON ? new Auto(null) : null;

    public HostImpl() {
        self = this;
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new IllegalStateException(what + ": " + SDLError.SDL_GetError());
    }

    // ---------- окно ----------

    @Override
    public void create(int w, int h, String title, int samples, Sink sink) {
        this.sink = sink;
        this.samples = samples;
        check(SDL_Init(SDL_INIT_VIDEO | SDL_INIT_EVENTS), "SDL не запустился");
        SDLHints.SDL_SetHint(SDLHints.SDL_HINT_MOUSE_RELATIVE_MODE_CENTER, "1");
        glAttrs(samples);
        // старая графика 1.8.9: контекст «совместимости» 2.1
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_PROFILE_MASK, SDL_GL_CONTEXT_PROFILE_COMPATIBILITY);
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_MAJOR_VERSION, 2);
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_MINOR_VERSION, 1);
        SDL_GL_SetAttribute(SDL_GL_CONTEXT_FLAGS, 0);
        long flags = SDL_WINDOW_OPENGL | SDL_WINDOW_RESIZABLE | (Boolean.getBoolean("mc189.dual.hidden") ? SDL_WINDOW_HIDDEN : 0);
        win = SDL_CreateWindow(title, w, h, flags);
        check(win != 0, "окно SDL не создано");
        ctxOld = SDL_GL_CreateContext(win);
        check(ctxOld != 0, "контекст OpenGL для 1.8.9 не создан");
        check(SDL_GL_MakeCurrent(win, ctxOld), "контекст OpenGL 1.8.9");
        SDL_GL_SetSwapInterval(0);
        SDL_StartTextInput(win);
        int[] s = size();
        curW = s[0];
        curH = s[1];
    }

    private static void glAttrs(int samples) {
        SDL_GL_SetAttribute(SDL_GL_DOUBLEBUFFER, 1);
        SDL_GL_SetAttribute(SDL_GL_DEPTH_SIZE, 24);
        SDL_GL_SetAttribute(SDL_GL_STENCIL_SIZE, 8);
        SDL_GL_SetAttribute(SDL_GL_MULTISAMPLEBUFFERS, samples > 0 ? 1 : 0);
        SDL_GL_SetAttribute(SDL_GL_MULTISAMPLESAMPLES, Math.max(0, samples));
    }

    @Override
    public void poll() {
        for (Runnable r; (r = onMain.poll()) != null; ) r.run();
        try (MemoryStack st = MemoryStack.stackPush()) {
            SDL_Event e = SDL_Event.malloc(st);
            while (SDL_PollEvent(e)) handle(e);
        }
    }

    /** События окна → 1.8.9 (коды клавиш — как у GLFW: их ждут наши Keyboard и Mouse). */
    private void handle(SDL_Event e) {
        Sink s = sink;
        int t = e.type();
        if (back != 0 && t >= SDL_EVENT_WINDOW_FIRST && t <= SDL_EVENT_WINDOW_LAST && e.window().windowID() == SDL_GetWindowID(back)) return;
        if (t == SDL_EVENT_QUIT || t == SDL_EVENT_WINDOW_CLOSE_REQUESTED) {
            closing = true;
        } else if (t == SDL_EVENT_KEY_DOWN || t == SDL_EVENT_KEY_UP) {
            SDL_KeyboardEvent k = e.key();
            int g = Keys.glfw(k.scancode());
            if (g >= 0) s.key(g, !k.down() ? 0 : k.repeat() ? 2 : 1);
        } else if (t == SDL_EVENT_TEXT_INPUT) {
            String str = e.text().textString();
            if (str != null) str.codePoints().forEach(s::character);
        } else if (t == SDL_EVENT_MOUSE_MOTION) {
            SDL_MouseMotionEvent m = e.motion();
            mx = m.x();
            my = m.y();
            if (grabbed) {
                vx += m.xrel();
                vy += m.yrel();
                s.cursor(vx, vy);
            } else {
                s.cursor(mx, my);
            }
        } else if (t == SDL_EVENT_MOUSE_BUTTON_DOWN || t == SDL_EVENT_MOUSE_BUTTON_UP) {
            int b = e.button().button() & 255; // SDL: 1 левая, 2 средняя, 3 правая → GLFW 0, 2, 1
            int g = b == 1 ? 0 : b == 2 ? 2 : b == 3 ? 1 : b - 1;
            s.button(g, t == SDL_EVENT_MOUSE_BUTTON_DOWN);
        } else if (t == SDL_EVENT_MOUSE_WHEEL) {
            s.scroll(e.wheel().y());
        } else if (t == SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED) {
            curW = e.window().data1();
            curH = e.window().data2();
        } else if (t == SDL_EVENT_WINDOW_MOUSE_ENTER) {
            s.inside(true);
        } else if (t == SDL_EVENT_WINDOW_MOUSE_LEAVE) {
            s.inside(false);
        }
    }

    @Override
    public void swap() {
        SDL_GL_SwapWindow(win);
    }

    @Override
    public boolean shouldClose() {
        return closing;
    }

    /** Hook26: игрок закрыл окно, пока шла 26.3. */
    void closeRequested() {
        closing = true;
    }

    @Override
    public boolean focused() {
        return (SDL_GetWindowFlags(win) & SDL_WINDOW_INPUT_FOCUS) != 0;
    }

    @Override
    public boolean iconified() {
        return (SDL_GetWindowFlags(win) & SDL_WINDOW_MINIMIZED) != 0;
    }

    @Override
    public int[] size() {
        try (MemoryStack st = MemoryStack.stackPush()) {
            IntBuffer w = st.mallocInt(1), h = st.mallocInt(1);
            SDL_GetWindowSizeInPixels(win, w, h);
            return new int[] {w.get(0), h.get(0)};
        }
    }

    @Override
    public int[] pos() {
        try (MemoryStack st = MemoryStack.stackPush()) {
            IntBuffer x = st.mallocInt(1), y = st.mallocInt(1);
            SDL_GetWindowPosition(win, x, y);
            return new int[] {x.get(0), y.get(0)};
        }
    }

    @Override
    public void setSize(int w, int h) {
        SDL_SetWindowSize(win, w, h);
    }

    private int display() {
        int d = win == 0 ? 0 : SDL_GetDisplayForWindow(win);
        return d != 0 ? d : SDL_GetPrimaryDisplay();
    }

    @Override
    public int[] desktop() {
        if (SDL_WasInit(SDL_INIT_VIDEO) == 0) check(SDL_Init(SDL_INIT_VIDEO | SDL_INIT_EVENTS), "SDL не запустился");
        SDL_DisplayMode m = SDL_GetDesktopDisplayMode(display());
        return m == null ? new int[] {1280, 720, 60} : new int[] {m.w(), m.h(), Math.round(m.refresh_rate())};
    }

    @Override
    public int[][] modes() {
        if (SDL_WasInit(SDL_INIT_VIDEO) == 0) check(SDL_Init(SDL_INIT_VIDEO | SDL_INIT_EVENTS), "SDL не запустился");
        PointerBuffer b = SDL_GetFullscreenDisplayModes(display());
        if (b == null || b.remaining() == 0) return new int[][] {desktop()};
        int[][] r = new int[b.remaining()][];
        for (int i = 0; i < r.length; i++) {
            SDL_DisplayMode m = SDL_DisplayMode.create(b.get(i));
            r[i] = new int[] {m.w(), m.h(), Math.round(m.refresh_rate())};
        }
        return r;
    }

    @Override
    public void fullscreen(boolean on, int w, int h) {
        if (Platform.get() == Platform.WINDOWS) borderless(on);
        else SDL_SetWindowFullscreen(win, on); // «рабочий стол» на весь экран: без смены режима монитора
        SDL_GL_SetSwapInterval(oldVsync ? 1 : 0);
        int[] s = size(), d = desktop();
        System.out.println("[dual] полный экран " + (on ? "включён" : "выключен") + ": окно " + s[0] + "x" + s[1] + ", экран " + d[0] + "x" + d[1] + " " + d[2] + " Гц, верт. синхронизация " + (oldVsync ? "да" : "нет"));
    }

    /** 1.8.9 во весь экран (Windows); окно до этого: x, y, ширина, высота, развёрнуто ли */
    private boolean full;
    private int[] before;

    /**
     * Во весь экран на Windows — окно без рамки на пиксель шире монитора, как делает сама 26.3 (Window.BORDERLESS_FULLSCREEN_PADDING).
     * Окну ровно в размер экрана драйвер включает прямой показ, минуя рабочий стол; у игроков на AMD в нём мигал экран (14 дек).
     * Лишний столбец — за правым краем; высота прежняя, мышь и картинка не сдвигаются.
     */
    private void borderless(boolean on) {
        if (on == full) return;
        if (on) {
            try (MemoryStack st = MemoryStack.stackPush()) {
                SDL_Rect r = SDL_Rect.malloc(st);
                if (!SDL_GetDisplayBounds(display(), r)) {
                    SDL_SetWindowFullscreen(win, true);
                    return;
                }
                boolean max = (SDL_GetWindowFlags(win) & SDL_WINDOW_MAXIMIZED) != 0;
                SDL_RestoreWindow(win); // развёрнутому окну размер не задать
                SDL_SyncWindow(win);
                IntBuffer a = st.mallocInt(1), b = st.mallocInt(1), c = st.mallocInt(1), d = st.mallocInt(1);
                SDL_GetWindowPosition(win, a, b);
                SDL_GetWindowSize(win, c, d);
                before = new int[] {a.get(0), b.get(0), c.get(0), d.get(0), max ? 1 : 0};
                full = true;
                cover(r.x(), r.y(), r.w() + 1, r.h(), false);
            }
        } else {
            full = false;
            cover(before[0], before[1], before[2], before[3], true);
            if (before[4] != 0) SDL_MaximizeWindow(win);
        }
        SDL_SyncWindow(win);
    }

    private void cover(int x, int y, int w, int h, boolean border) {
        SDL_SetWindowFullscreen(win, false);
        SDL_SetWindowBordered(win, border);
        SDL_SetWindowSize(win, w, h);
        SDL_SetWindowPosition(win, x, y);
        SDL_SyncWindow(win);
    }

    /** 26.3 показана: её Window должна знать, что окно уже во весь экран (или нет), и куда вернуться по F11. */
    private void tellFull() throws Exception {
        if (Platform.get() != Platform.WINDOWS) return;
        Object w = mc.getClass().getMethod("getWindow").invoke(mc);
        for (String n : new String[] {"borderlessFullscreen", "fullscreen", "fullscreenRequested"}) field(w, n).setBoolean(w, full);
        if (!full) return;
        String[] n = {"windowedX", "windowedY", "windowedWidth", "windowedHeight"};
        for (int i = 0; i < n.length; i++) field(w, n[i]).setInt(w, before[i]);
    }

    /** Вышли из 26.3: там могли нажать F11, а 1.8.9 помнит своё — вернуть окно к её виду. */
    private void sameFull() {
        if (Platform.get() != Platform.WINDOWS || mc == null) return;
        try {
            Object w = mc.getClass().getMethod("getWindow").invoke(mc);
            boolean now = field(w, "borderlessFullscreen").getBoolean(w) || (SDL_GetWindowFlags(win) & SDL_WINDOW_FULLSCREEN) != 0;
            if (now == full) return;
            if (full) { // окно уже обычное: запомнить его и снова на весь экран
                full = false;
                borderless(true);
            } else {
                String[] n = {"windowedX", "windowedY", "windowedWidth", "windowedHeight"};
                before = new int[5];
                for (int i = 0; i < n.length; i++) before[i] = field(w, n[i]).getInt(w);
                full = true;
                borderless(false);
            }
        } catch (Throwable e) {
            System.err.println("[dual] полный экран после 26.3: " + e);
        }
    }

    private static Field field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @Override
    public void title(String t) {
        SDL_SetWindowTitle(win, t);
    }

    @Override
    public void icon(ByteBuffer[] images) {
        if (Platform.get() == Platform.MACOSX || images.length == 0) return; // значок окна на Mac не бывает
        ByteBuffer best = images[0];
        for (ByteBuffer b : images) if (b.remaining() > best.remaining()) best = b;
        ByteBuffer s = best.duplicate();
        int side = (int) Math.sqrt(s.remaining() / 4);
        ByteBuffer d = org.lwjgl.BufferUtils.createByteBuffer(s.remaining());
        d.put(s).flip();
        SDL_Surface sf = SDLSurface.SDL_CreateSurfaceFrom(side, side, SDLPixels.SDL_PIXELFORMAT_RGBA32, d, side * 4);
        if (sf == null) return;
        SDL_SetWindowIcon(win, sf);
        SDLSurface.SDL_DestroySurface(sf);
    }

    @Override
    public void vsync(boolean on) {
        oldVsync = on;
        SDL_GL_SetSwapInterval(on ? 1 : 0);
    }

    @Override
    public void grab(boolean on) {
        grabbed = on;
        vx = mx;
        vy = my;
        SDL_SetWindowRelativeMouseMode(win, on);
    }

    @Override
    public void cursorPos(double x, double y) {
        SDL_WarpMouseInWindow(win, (float) x, (float) y);
        mx = vx = x;
        my = vy = y;
    }

    @Override
    public double[] cursorPos() {
        if (grabbed) return new double[] {vx, vy};
        try (MemoryStack st = MemoryStack.stackPush()) {
            FloatBuffer x = st.mallocFloat(1), y = st.mallocFloat(1);
            SDL_GetMouseState(x, y);
            mx = x.get(0);
            my = y.get(0);
            return new double[] {mx, my};
        }
    }

    @Override
    public void destroy() {
        if (preloading) mark(false); // закрыли окно сами — это не сбой загрузки
        SDL_HideWindow(win); // процесс завершается сразу после этого
    }

    // ---------- 26.3 (Fabric) ----------

    private URLClassLoader fabric;
    private ClassLoader knot;
    private Object provider;
    private final List<String> args = new ArrayList<>(), gameCp = new ArrayList<>();

    private synchronized URLClassLoader fabric() throws Exception {
        if (fabric == null) {
            args.clear();
            gameCp.clear();
            List<URL> fab = new ArrayList<>();
            for (String l : Files.readAllLines(Path.of(System.getProperty("mc189.dual.conf")), StandardCharsets.UTF_8)) {
                if (l.startsWith("fab=")) fab.add(Path.of(l.substring(4)).toUri().toURL());
                else if (l.startsWith("game=")) gameCp.add(l.substring(5));
                else if (l.startsWith("arg=")) args.add(l.substring(4));
            }
            System.setProperty("fabric.modsFolder", folder.toString()); // набор с панели (Mods) или из system/, не из папки игрока
            // Fabric и его ASM/Mixin — отдельно; LWJGL и мы (Hook26) — у родителя: игра видит их оттуда
            fabric = new URLClassLoader(fab.toArray(new URL[0]), HostImpl.class.getClassLoader());
        }
        return fabric;
    }

    // ---------- моды режима с панели сервера (docs/MODS26.md) ----------

    private Mods mods;
    /** какой набор стоит (null — 26.3 ещё не готовили), его папка и набор, на котором игра не завелась */
    private volatile Mods.Set set;
    private Path folder;
    private String bad;
    private volatile long checkedAt;
    private volatile boolean stale;
    private volatile Thread checking;
    private int renewed;
    private static final int RENEW_MAX = 6;
    private static final String TIRED = "Моды режима менялись много раз — перезапусти игру, и они встанут";

    private synchronized Mods mods() throws java.io.IOException {
        if (mods == null) {
            Path base = home().resolve("mods");
            for (String l : Files.readAllLines(Path.of(System.getProperty("mc189.dual.conf")), StandardCharsets.UTF_8)) if (l.startsWith("mods=")) base = Path.of(l.substring(5));
            mods = new Mods(base, home());
        }
        return mods;
    }

    /** Игрок в лобби: раз в полминуты узнать, не сменились ли моды на сервере. true — сменились, 26.3 пора поднять заново. */
    @Override
    public boolean stale() {
        long now = System.currentTimeMillis();
        if (set != null && checking == null && now - checkedAt > 30000) {
            checkedAt = now;
            Thread t = new Thread("моды: проверка") {
                @Override
                public void run() {
                    try {
                        Mods.Set w = mods().want();
                        if (renewed < RENEW_MAX && !w.key().equals(set.key()) && !w.key().equals(bad)) stale = true;
                    } catch (Throwable e) {
                        System.err.println("[моды] проверка: " + e);
                    } finally {
                        checking = null;
                    }
                }
            };
            t.setDaemon(true);
            checking = t;
            t.start();
        }
        return stale;
    }

    /** Поставить набор, который сейчас на сервере; сменился, а 26.3 уже загружена — убрать её: дальше поднимется с новыми модами. */
    private void refresh() throws Exception {
        stage = "Проверяем моды режима";
        Mods.Set w = mods().want();
        checkedAt = System.currentTimeMillis();
        stale = false;
        if (w.key().equals(bad)) w = mods().good();
        if (set != null && w.key().equals(set.key())) return;
        // от каждой прежней игры в памяти остаётся ~400 МБ (классы, реестры): без конца в одном процессе менять нельзя
        if (renewed >= RENEW_MAX) throw new IllegalStateException(TIRED);
        Path f;
        try {
            f = mods().install(w, s -> stage = s);
        } catch (java.io.IOException e) {
            System.err.println("[моды] " + e.getMessage());
            if (set != null) return; // не скачались — играем с прежними
            w = mods().good(); // новое не скачалось, а прошлое на диске есть
            f = mods().install(w, s -> stage = s);
        }
        System.out.println("[моды] набор " + (set == null ? "" : set.key() + " → ") + w.key() + ": " + (w.files() == null ? "от лаунчера" : w.files().size() + " шт."));
        if (set != null) {
            stage = "Перезапускаем режим с новыми модами";
            renew();
        }
        mods().clean(w, mods().good());
        set = w;
        folder = f;
    }

    /** 26.3 с этим набором не поднялась: взять тот, с которым уже работала. false — нечего. */
    private boolean back(Throwable e) throws Exception {
        Mods.Set g = mods().good();
        if (set == null || g.key().equals(set.key())) return false;
        System.err.println("[моды] с новым набором 26.3 не запустилась (" + e + ") — возвращаю прежний");
        bad = set.key();
        renew();
        folder = mods().install(g, s -> stage = s);
        set = g;
        return true;
    }

    /**
     * Убрать загруженную 26.3 целиком: закрыть игру (видеопамять, звук, потоки), её контекст OpenGL и загрузчик классов. Не в главном потоке:
     * контекст удаляет он, по просьбе. Следующая подготовка поднимет её с нуля.
     */
    private void renew() throws Exception {
        long t0 = System.currentTimeMillis();
        if (mc != null && ctxNew != 0) {
            Thread t = Thread.currentThread();
            ClassLoader ccl = t.getContextClassLoader();
            preloading = closingGame = true;
            try {
                t.setContextClassLoader(knot);
                take();
                mc.getClass().getMethod("close").invoke(mc); // SDL_Quit и окно перехвачены модом
            } catch (Throwable e) {
                System.err.println("[моды] прежняя 26.3 закрылась с ошибкой: " + (e.getCause() == null ? e : e.getCause()));
            } finally {
                GL.setCapabilities(null);
                SDL_GL_MakeCurrent(0, 0);
                preloading = closingGame = false;
                t.setContextClassLoader(ccl);
            }
        }
        long ctx = ctxNew;
        if (ctx != 0) {
            FutureTask<Void> f = new FutureTask<>(() -> {
                SDL_GL_DestroyContext(ctx);
                return null;
            });
            onMain.add(f);
            f.get();
        }
        if (knot != null) leftovers(knot);
        ctxNew = 0;
        capsNew = null;
        mc = null;
        owner = null;
        started = false;
        knot = null;
        provider = null;
        fLevel = fPlayer = fGui = fScreen = fOverlay = fDetails = fReason = null;
        cDisc = cTitle = cJoin = cConnect = null;
        calm = 0;
        if (fabric != null) fabric.close();
        fabric = null;
        renewed++;
        System.out.println("[моды] прежняя 26.3 убрана за " + (System.currentTimeMillis() - t0) + " мс (раз за запуск: " + renewed + ")");
    }

    /** Что ещё держит прежнюю игру в памяти: её задание на выключение процесса и забытые потоки (сеть, моды). */
    private static void leftovers(ClassLoader old) {
        try {
            Field h = Class.forName("java.lang.ApplicationShutdownHooks").getDeclaredField("hooks");
            h.setAccessible(true);
            synchronized (Class.forName("java.lang.ApplicationShutdownHooks")) {
                ((java.util.Map<?, ?>) h.get(null)).keySet().removeIf(t -> of(old, (Thread) t));
            }
        } catch (Throwable e) {
            System.out.println("[моды] задания на выключение: " + e);
        }
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t == Thread.currentThread() || !of(old, t)) continue;
            t.interrupt();
            t.setContextClassLoader(null);
        }
    }

    private static boolean of(ClassLoader old, Thread t) {
        for (ClassLoader l = t.getContextClassLoader(); l != null; l = l.getParent()) if (l == old) return true;
        return t.getClass().getClassLoader() == old;
    }

    /** идёт уборка прежней 26.3 */
    private volatile boolean closingGame;

    private static final String[] PROPS = {"log4j.configurationFile", "java.awt.headless", "java.class.path", "fabric.debug.disableClassPathIsolation"};

    // ---------- 26.3 заранее, в фоне (docs/DUAL.md «Загрузка заранее») ----------

    /** 26.3 грузится в фоновом потоке, в окне — 1.8.9: окно, мышь и события не трогать, кадры не показывать */
    volatile boolean preloading;
    private volatile boolean hurry;
    /** функции OpenGL контекста 26.3: у LWJGL они свои на каждый поток */
    private GLCapabilities capsNew;
    private int calm;
    private long askedAt;
    private final ConcurrentLinkedQueue<Runnable> onMain = new ConcurrentLinkedQueue<>();

    private static Path home;

    /** Папка игры 26.3 — из настроек лаунчера (--gameDir): у старых и новых лаунчеров она в разных местах. */
    private static synchronized Path home() {
        if (home == null) {
            Path conf = Path.of(System.getProperty("mc189.dual.conf"));
            home = conf.resolveSibling("game-26.3");
            try {
                List<String> l = Files.readAllLines(conf, StandardCharsets.UTF_8);
                int i = l.indexOf("arg=--gameDir");
                if (i >= 0 && i + 1 < l.size()) home = Path.of(l.get(i + 1).substring(4));
            } catch (java.io.IOException e) { /* прежнее место */ }
        }
        return home;
    }

    private static Path mark(String n) {
        return home().resolve(n);
    }

    /** Метка «загрузка заранее идёт»: осталась — в прошлый раз на ней всё упало. Два раза подряд — больше не пробуем. */
    private static int mark(boolean begin) {
        Path p = mark(".cadance-preload");
        try {
            if (Files.isRegularFile(p) && System.currentTimeMillis() - Files.getLastModifiedTime(p).toMillis() > 7L * 86400000) Files.delete(p); // через неделю — ещё попытка
            int n = Files.isRegularFile(p) ? Integer.parseInt(Files.readString(p).trim()) : 0;
            if (!begin) Files.deleteIfExists(p);
            else if (n < 2) Files.writeString(p, String.valueOf(n + 1));
            return n;
        } catch (Exception e) {
            return begin ? 2 : 0;
        }
    }

    @Override
    public boolean visited() {
        return Files.isRegularFile(mark(".cadance-visited"));
    }

    @Override
    public void hurry() {
        hurry = true;
        askedAt = System.currentTimeMillis();
    }

    /** адрес сервера режима, найденный заранее (имя внутри есть — обратного DNS не будет) */
    private volatile java.net.InetAddress known;

    InetSocketAddress address(String host, int port) {
        if (!in21 && !joining || port != tPort || !host.equals(tHost)) return null;
        try {
            long t0 = System.currentTimeMillis();
            java.net.InetAddress a = known;
            if (a == null || !a.getHostName().equals(host)) a = saved(host);
            if (a == null) a = java.net.InetAddress.getByName(host);
            known = a;
            System.out.println("[dual] адрес сервера режима за " + (System.currentTimeMillis() - t0) + " мс");
            return new InetSocketAddress(a, port);
        } catch (java.net.UnknownHostException e) {
            return null; // игра попробует сама и покажет свою ошибку
        }
    }

    /** Адрес из прошлого входа (.cadance-visited: «имя адрес»): у игрока с плохим DNS поиск имени занимал 5 с. null — нет. */
    private static java.net.InetAddress saved(String host) {
        try {
            String[] v = Files.readString(mark(".cadance-visited")).trim().split(" ");
            if (v.length != 2 || !v[0].equals(host) || !v[1].matches("\\d{1,3}(\\.\\d{1,3}){3}")) return null;
            return java.net.InetAddress.getByAddress(host, java.net.InetAddress.getByName(v[1]).getAddress());
        } catch (Exception e) {
            return null;
        }
    }

    /** Сервер по запомненному адресу не ответил: в следующий раз искать заново. */
    private void lost() {
        known = null;
        try {
            if (tHost != null && visited()) Files.writeString(mark(".cadance-visited"), tHost);
        } catch (java.io.IOException e) { /* поищем и так */ }
    }

    /** Имя сервера из прошлого раза — найти свежий адрес, пока игрок в лобби: DNS у него может думать секундами. */
    private void lookup() {
        try {
            String h = Files.readString(mark(".cadance-visited")).trim().split(" ")[0];
            if (h.contains(".")) known = java.net.InetAddress.getByName(h);
        } catch (Exception e) { /* найдём при входе */ }
    }

    /** Почему не грузить заранее; null — можно. */
    private String refuse() {
        String o = System.getProperty("mc189.dual.preload", "");
        if (o.equals("0")) return "выключена";
        if (Platform.get() != Platform.WINDOWS) return "только Windows"; // на Mac окно и контексты живут в главном потоке
        if (hurry) return "игрок уже ждёт";
        if (o.equals("1")) return null;
        long free = ((com.sun.management.OperatingSystemMXBean) java.lang.management.ManagementFactory.getOperatingSystemMXBean()).getFreeMemorySize() >> 20;
        return free < 2500 ? "мало свободной памяти: " + free + " МБ" : null;
    }

    /**
     * Запустить 26.3 целиком в этом (фоновом) потоке и усыпить, как после выхода из режима: потом run21 разбудит её в
     * главном. Поток в 26.3 помнят Minecraft.gameThread (run() ставит сам) и RenderSystem.renderThread (ставим мы).
     */
    @Override
    public boolean preload() throws Throwable {
        ready21();
        if (mc != null || started) return false;
        String no = refuse();
        if (no == null && mark(true) >= 2) no = "дважды не удалась";
        if (no != null) {
            System.out.println("[dual] загрузка 26.3 заранее: нет (" + no + ")");
            return false;
        }
        lookup();
        try {
            background();
            if (mc == null) throw new IllegalStateException("26.3 закрылась во время загрузки заранее");
        } catch (Throwable e) {
            if (!back(e)) throw e;
            ready21();
            background();
        }
        if (mc == null) throw new IllegalStateException("26.3 закрылась во время загрузки заранее");
        mark(false);
        mods().proven(set);
        return true;
    }

    /** Крутить 26.3 в этом (фоновом) потоке — запустить или разбудить — пока её не остановят prePolled или polled. */
    private void background() throws Throwable {
        Thread t = Thread.currentThread();
        ClassLoader ccl = t.getContextClassLoader();
        String[] saved = props();
        PrintStream out = System.out, err = System.err;
        preloading = true;
        try {
            t.setContextClassLoader(knot);
            System.clearProperty("log4j.configurationFile");
            System.setProperty("fabric.debug.disableClassPathIsolation", "true");
            if (mc == null) {
                if (started) throw new IllegalStateException("26.3 в этом запуске уже не стартовала — перезапустите игру");
                started = true;
                owner = t;
                seenW = curW;
                seenH = curH;
                Class.forName("net.fabricmc.loader.impl.game.GameProvider", false, fabric).getMethod("launch", ClassLoader.class).invoke(provider, knot);
            } else {
                take();
                loop();
            }
            capsNew = GL.getCapabilities();
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        } finally {
            GL.setCapabilities(null);
            SDL_GL_MakeCurrent(0, 0); // контекст свободен — его возьмёт другой поток
            props(saved);
            System.setOut(out);
            System.setErr(err);
            t.setContextClassLoader(ccl);
            preloading = false;
        }
    }

    /** Главный цикл спавшей 26.3. */
    private void loop() throws Exception {
        Field running = mc.getClass().getDeclaredField("running");
        running.setAccessible(true);
        running.setBoolean(mc, true);
        culling();
        mc.getClass().getMethod("run").invoke(mc);
    }

    // ---------- вход без заставки (docs/DUAL.md «Переход без заставки») ----------

    /** фоновый вход: 26.3 подключается и строит мир; joined — мир готов, показать его осталось главному потоку */
    private volatile boolean joining;
    private boolean joined;
    /** мир показан: картинка растворяется с этого времени */
    private long revealAt;
    private static final long REVEAL = 250;
    private long readyAt;

    @Override
    public boolean seamless() {
        return Platform.get() == Platform.WINDOWS && !"0".equals(System.getProperty("mc189.dual.seamless"));
    }

    private void fresh() {
        reason = null;
        connected = sawConnect = leaving = connectAsked = joined = false;
        stable = 0;
        loadedAt = readyAt = 0;
        runAt = System.currentTimeMillis();
        revealAt = 0;
    }

    @Override
    public String join() throws Throwable {
        stage = "Запускаем Minecraft 26.3";
        prepare21();
        fresh();
        workers(false);
        joining = true;
        stage = mc == null ? "Запускаем Minecraft 26.3" : "Подключаемся к серверу";
        try {
            background();
        } catch (Throwable e) {
            if (connected || !back(e)) throw e; // игра падала уже в мире — моды, скорее всего, ни при чём
            fresh();
            ready21();
            background();
        } finally {
            joining = false;
            stage = null;
            tTicket = null; // пропуск одноразовый
        }
        if (joined) mods().proven(set);
        return joined ? null : reason != null ? reason : "Не удалось войти в режим";
    }

    /** Мир виден 26.3: подождать, пока построятся видимые куски (не дольше 2,5 с), — и остановиться до показа. */
    private void settle(Object m, long now) throws Exception {
        stage = "Строим мир вокруг тебя";
        if (stable < 5) return;
        if (readyAt == 0) readyAt = now;
        String busy = Hook26.modules();
        if (busy != null && now - readyAt < 30000) { // модули режима докачиваются — показать мир уже с ними
            stage = busy;
            return;
        }
        Object lr = m.getClass().getField("levelRenderer").get(m);
        boolean all = now - readyAt > 300 && (Boolean) lr.getClass().getMethod("hasRenderedAllSections").invoke(lr);
        if (!all && now - readyAt < 2500) return;
        joined = true;
        System.out.println("[dual] мир готов в фоне за " + (now - runAt) + " мс" + (all ? "" : " (не все куски)"));
        m.getClass().getMethod("stop").invoke(m);
    }

    /** Мышь 26.3 «взяла» ещё в фоне, по-настоящему её держала 1.8.9: взять заново. */
    private void regrab() throws Exception {
        Object mh = mc.getClass().getField("mouseHandler").get(mc);
        mh.getClass().getMethod("releaseMouse").invoke(mh);
        active(mc, focused()); // не в фокусе — не возьмёт, возьмёт сама по щелчку
        if (fScreen.get(fGui.get(mc)) == null) mh.getClass().getMethod("grabMouse").invoke(mh);
    }

    /** Window.focused 26.3 (обычно — из событий окна): в фоне считать, что окно в фокусе, — иначе она встанет на паузу. */
    private static void active(Object m, boolean on) throws Exception {
        Object w = m.getClass().getMethod("getWindow").invoke(m);
        Field f = w.getClass().getDeclaredField("focused");
        f.setAccessible(true);
        f.setBoolean(w, on);
    }

    /** Что сейчас делает фоновый вход — игроку в уведомление. */
    private volatile String stage;

    @Override
    public String stage() {
        return stage;
    }

    /** Режим кончился: мира уже нет — её «Отключено» и меню не показывать, вместо них наша картинка. */
    private boolean gone() {
        try {
            return connected && fLevel.get(Class.forName("net.minecraft.client.Minecraft", false, knot).getMethod("getInstance").invoke(null)) == null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** поток, который 26.3 считает своим главным */
    private Thread owner;

    /** Контекст и «главный поток» 26.3 теперь — этот поток. */
    private void take() throws Exception {
        check(SDL_GL_MakeCurrent(surface(), ctxNew), "контекст OpenGL 26.3");
        if (capsNew != null) GL.setCapabilities(capsNew);
        Thread now = Thread.currentThread();
        if (owner == now) return;
        Field f = Class.forName("com.mojang.blaze3d.systems.RenderSystem", false, knot).getDeclaredField("renderThread");
        f.setAccessible(true);
        f.set(null, now);
        System.out.println("[dual] главный поток 26.3 — «" + now.getName() + "»: " + rethread(mc, owner, now, knot));
        owner = now;
    }

    /**
     * Все поля Thread, где 26.3 помнит прежний главный поток: у самой Minecraft и у того, до чего от неё два шага
     * (PacketProcessor.runningThread — иначе «Ошибка сетевого протокола», Level.thread — его сверяет Lithium…).
     */
    static List<String> rethread(Object root, Thread was, Thread now, ClassLoader game) throws Exception {
        List<String> done = new ArrayList<>();
        java.util.Set<Object> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        List<Object> step = List.of(root);
        for (int depth = 0; depth <= 2; depth++) {
            List<Object> next = new ArrayList<>();
            for (Object o : step) {
                if (!seen.add(o)) continue;
                for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                    if (c.getClassLoader() != game) continue;
                    for (Field f : c.getDeclaredFields()) {
                        if (java.lang.reflect.Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) continue;
                        f.setAccessible(true);
                        Object v = f.get(o);
                        if (v == null) continue;
                        if (v == was) {
                            f.set(o, now);
                            done.add(c.getSimpleName() + "." + f.getName());
                        } else if (v.getClass().getClassLoader() == game) {
                            next.add(v);
                        }
                    }
                }
            }
            step = next;
        }
        return done;
    }

    /** Entity Culling гасит свой поток, когда игра «закрывается» (у нас — засыпает): при пробуждении запустить снова. */
    private void culling() {
        try {
            Class<?> c = Class.forName("dev.tr7zw.entityculling.EntityCullingModBase", false, knot);
            Object mod = c.getField("instance").get(null);
            Field f = c.getSuperclass().getDeclaredField("cullThread");
            f.setAccessible(true);
            Thread was = mod == null ? null : (Thread) f.get(mod);
            if (was == null || was.isAlive()) return; // жив — не заметил короткой остановки и работает дальше
            Thread t = new Thread((Runnable) c.getField("cullTask").get(mod), "CullThread");
            t.setDaemon(true);
            t.setUncaughtExceptionHandler((th, e) -> System.err.println("[dual] Entity Culling: " + e));
            f.set(mod, t);
            t.start();
        } catch (ClassNotFoundException e) { /* мода нет */
        } catch (Throwable e) {
            System.err.println("[dual] Entity Culling не перезапущен: " + e);
        }
    }

    /** Потоки, рождённые в фоновой подготовке, унаследовали низший приоритет; low — держать таким, иначе вернуть обычный. */
    private static void workers(boolean low) {
        Thread[] a = new Thread[Thread.activeCount() + 64];
        int n = Thread.enumerate(a);
        for (int i = 0; i < n; i++) {
            String s = a[i].getName();
            if (!s.startsWith("Worker-") && !s.startsWith("IO-Worker-") && !s.startsWith("Download-")) continue;
            int p = a[i].getPriority();
            if (low ? p > Thread.MIN_PRIORITY : p < Thread.NORM_PRIORITY) a[i].setPriority(low ? Thread.MIN_PRIORITY : Thread.NORM_PRIORITY);
        }
    }

    /** Опрос событий 26.3 при загрузке заранее: дошла до своего меню — усыпить. */
    private void prePolled() {
        try {
            Thread.currentThread().setPriority(hurry ? Thread.NORM_PRIORITY : Thread.MIN_PRIORITY); // run() ставит высший
            workers(!hurry);
            names();
            Object m = Class.forName("net.minecraft.client.Minecraft", false, knot).getMethod("getInstance").invoke(null);
            Object gui = m == null ? null : fGui.get(m);
            if (gui == null) return;
            calm = fOverlay.get(gui) == null && fScreen.get(gui) != null ? calm + 1 : 0;
            if (calm == 5) m.getClass().getMethod("stop").invoke(m);
        } catch (Throwable e) {
            System.err.println("[dual] загрузка заранее: " + e);
        }
    }

    /** GlSurface.configure: при загрузке заранее в окне 1.8.9 — её синхронизацию не менять, просьбу запомнить. */
    boolean swapInterval(int i) {
        if (!preloading) return SDL_GL_SetSwapInterval(i);
        newInterval = i;
        return true;
    }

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

    /**
     * Заранее, в фоне: Fabric (Knot) находит игру и моды, готовит Mixin; затем начальная подготовка игры. Запуск самой
     * игры (окно, главный цикл) — в run21, в главном потоке.
     */
    @Override
    public synchronized void prepare21() throws Throwable {
        refresh();
        ready21();
    }

    /** То же, но моды не проверять: они уже выбраны. С новыми не вышло — с прежними. */
    private synchronized void ready21() throws Throwable {
        if (set == null) refresh();
        try {
            build21();
        } catch (Throwable e) {
            if (!back(e)) throw e;
            build21();
        }
    }

    private void build21() throws Throwable {
        if (knot != null) return;
        URLClassLoader l = fabric();
        String[] saved = props();
        PrintStream out = System.out, err = System.err;
        Thread t = Thread.currentThread();
        ClassLoader ccl = t.getContextClassLoader();
        try {
            System.clearProperty("log4j.configurationFile"); // настройки журнала 1.8.9 новой версии не подходят
            System.setProperty("java.class.path", String.join(File.pathSeparator, gameCp)); // Knot ищет игру здесь
            System.setProperty("fabric.debug.disableClassPathIsolation", "true"); // LWJGL и Hook26 — у родителя
            t.setContextClassLoader(l);
            Class<?> knotC = Class.forName("net.fabricmc.loader.impl.launch.knot.Knot", true, l);
            Class<?> env = Class.forName("net.fabricmc.api.EnvType", true, l);
            @SuppressWarnings({"unchecked", "rawtypes"}) Object client = Enum.valueOf((Class) env, "CLIENT");
            Object k = knotC.getConstructor(env).newInstance(client);
            ClassLoader cl = (ClassLoader) knotC.getMethod("init", String[].class).invoke(k, (Object) launchArgs(curW, curH)); // размер — как у окна: иначе 26.3 его поменяет
            Field pf = knotC.getDeclaredField("provider");
            pf.setAccessible(true);
            provider = pf.get(k);
            knot = cl;
            // SharedConstants.tryDetectVersion, Bootstrap.bootStrap — через загрузчик игры (с правками Mixin)
            Class.forName("net.minecraft.SharedConstants", true, cl).getMethod("tryDetectVersion").invoke(null);
            Class.forName("net.minecraft.server.Bootstrap", true, cl).getMethod("bootStrap").invoke(null);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        } finally {
            props(saved);
            System.setOut(out);
            System.setErr(err);
            t.setContextClassLoader(ccl);
        }
    }

    private String[] launchArgs(int w, int h) {
        List<String> a = new ArrayList<>(args);
        a.add("--width");
        a.add(String.valueOf(w));
        a.add("--height");
        a.add(String.valueOf(h));
        return a.toArray(new String[0]);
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

    /** Для самопроверки: как будто идёт 26.3. Возвращает прежнее. */
    boolean in21Test(boolean v) {
        boolean was = in21;
        in21 = v;
        return was;
    }

    /**
     * Адрес рукопожатия (Hook26 из ClientIntentionPacket): на наш сервер режима — пропуск вместо адреса. Сверяем по порту:
     * строку адреса игра может взять из обратного DNS (у IP-адреса это имя хостера, а не то, что мы дали).
     */
    String handshakeHost(String h, int port) {
        if ((in21 || joining) && tTicket != null && port == tPort) return tTicket;
        return h;
    }

    @Override
    public void run21() throws Throwable {
        ready21();
        workers(false);
        Thread t = Thread.currentThread();
        ClassLoader ccl = t.getContextClassLoader();
        String name = t.getName();
        int prio = t.getPriority();
        String[] saved = props();
        PrintStream out = System.out, err = System.err;
        boolean wasGrabbed = grabbed;
        boolean ready = joined; // мир уже построен в фоне (join) — показать сразу
        fresh();
        in21 = true;
        covering = cover != null;
        if (ready) {
            connected = connectAsked = true;
            stable = 4; // на следующем опросе событий — «мир на экране»
            loadedAt = runAt;
        }
        probe.begin();
        if (auto != null) auto.enter();
        if (grabbed) SDL_SetWindowRelativeMouseMode(win, false);
        try {
            t.setContextClassLoader(knot);
            System.clearProperty("log4j.configurationFile");
            System.setProperty("fabric.debug.disableClassPathIsolation", "true");
            if (mc == null) {
                if (started) throw new IllegalStateException("26.3 в этом запуске уже не стартовала — перезапустите игру");
                started = true;
                owner = t;
                int[] s = size();
                seenW = s[0];
                seenH = s[1];
                // MinecraftGameProvider.launch: Main.main 26.3 через Knot — крутится здесь, пока игрок не выйдет
                Class.forName("net.fabricmc.loader.impl.game.GameProvider", false, fabric).getMethod("launch", ClassLoader.class).invoke(provider, knot);
            } else {
                if (ctxNew != 0) {
                    take();
                    // синхронизацию 26.3 задаёт один раз (GlSurface.configure), а 1.8.9 поставила в то же окно свою
                    SDL_GL_SetSwapInterval(newInterval);
                }
                tellFull();
                tellSize();
                tellState();
                if (ready) regrab();
                loop();
                mc.getClass().getMethod("exitWorldAndClose").invoke(mc); // перехвачен (suspend): сама игра не закрывается
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        } finally {
            if (ctxNew != 0) {
                try {
                    capsNew = GL.getCapabilities();
                } catch (IllegalStateException e) { /* до OpenGL 26.3 не дошла */ }
                try (MemoryStack st = MemoryStack.stackPush()) {
                    IntBuffer i = st.mallocInt(1);
                    if (SDL_GL_GetSwapInterval(i)) newInterval = i.get(0);
                }
            }
            in21 = false;
            covering = false;
            tTicket = null; // пропуск одноразовый
            SDL_SetWindowRelativeMouseMode(win, false);
            SDL_SetCursor(SDL_GetDefaultCursor());
            SDL_ShowCursor();
            SDL_StartTextInput(win);
            SDL_GL_MakeCurrent(win, ctxOld);
            sameFull();
            SDL_GL_SetSwapInterval(oldVsync ? 1 : 0);
            SDL_SetWindowTitle(win, "Cadance");
            grabbed = false;
            if (wasGrabbed) grab(true);
            props(saved);
            System.setOut(out);
            System.setErr(err);
            t.setName(name);
            t.setPriority(prio);
            t.setContextClassLoader(ccl);
        }
    }

    /** Размер окна мог измениться, пока шла 1.8.9 (её события 26.3 не видела): сообщить. */
    private void tellSize() {
        int[] s = size();
        if (s[0] == seenW && s[1] == seenH) return;
        seenW = s[0];
        seenH = s[1];
        try (MemoryStack st = MemoryStack.stackPush()) {
            SDL_Event e = SDL_Event.calloc(st);
            e.window().type(SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED).windowID(SDL_GetWindowID(win)).data1(s[0]).data2(s[1]);
            SDL_PushEvent(e);
            SDL_Event r = SDL_Event.calloc(st);
            r.window().type(SDL_EVENT_WINDOW_RESIZED).windowID(SDL_GetWindowID(win)).data1(s[0]).data2(s[1]);
            SDL_PushEvent(r);
        }
    }

    /**
     * Фокус, курсор над окном, свёрнуто — 26.3 и её моды (Dynamic FPS: не в фокусе — 30, курсор над окном — 60 кадров)
     * знают об этом только из событий, а события между входами съела 1.8.9. Повторить нынешнее состояние.
     */
    private void tellState() {
        long f = SDL_GetWindowFlags(win);
        push((f & SDL_WINDOW_MINIMIZED) != 0 ? SDL_EVENT_WINDOW_MINIMIZED : SDL_EVENT_WINDOW_RESTORED);
        push((f & SDL_WINDOW_INPUT_FOCUS) != 0 ? SDL_EVENT_WINDOW_FOCUS_GAINED : SDL_EVENT_WINDOW_FOCUS_LOST);
        push((f & SDL_WINDOW_MOUSE_FOCUS) != 0 ? SDL_EVENT_WINDOW_MOUSE_ENTER : SDL_EVENT_WINDOW_MOUSE_LEAVE);
    }

    /** Счёт бездействия 26.3 (без ввода минуту — 30 кадров, десять — 10): вход в режим — тоже ввод. */
    private void input(Object m) throws Exception {
        Object t = m.getClass().getMethod("getFramerateLimitTracker").invoke(m);
        t.getClass().getMethod("onInputReceived").invoke(t);
    }

    /** Для замера: предел кадров, который 26.3 (и Dynamic FPS) применяет сейчас, и почему. */
    String limit() {
        try {
            Object m = Class.forName("net.minecraft.client.Minecraft", false, knot).getMethod("getInstance").invoke(null);
            Object t = m.getClass().getMethod("getFramerateLimitTracker").invoke(m);
            return t.getClass().getMethod("getFramerateLimit").invoke(t) + " (" + t.getClass().getMethod("getThrottleReason").invoke(t) + ")";
        } catch (Throwable e) {
            return "? " + e;
        }
    }

    /** Частота экрана, если 26.3 ждёт его (вертикальная синхронизация), иначе 0. */
    private double vsyncHz() {
        try (MemoryStack st = MemoryStack.stackPush()) {
            IntBuffer i = st.mallocInt(1);
            return SDL_GL_GetSwapInterval(i) && i.get(0) != 0 ? desktop()[2] : 0;
        }
    }

    private void push(int type) {
        try (MemoryStack st = MemoryStack.stackPush()) {
            SDL_Event e = SDL_Event.calloc(st);
            e.window().type(type).windowID(SDL_GetWindowID(win));
            SDL_PushEvent(e);
        }
    }

    // ---------- то, что зовёт мод через Hook26 ----------

    /** SDL_GL_CreateContext от 26.3: настоящий (на нашем окне) — один раз, дальше тот же. */
    long createContext(long w) {
        if (preloading) { // создаёт главный поток (там живёт окно), а пользуется им пока фоновый
            FutureTask<Long> f = new FutureTask<>(() -> {
                try {
                    newContext();
                    hidden();
                } finally {
                    SDL_GL_MakeCurrent(win, ctxOld);
                }
                return ctxNew;
            });
            onMain.add(f);
            try {
                f.get();
            } catch (Exception e) {
                throw new IllegalStateException("контекст OpenGL для 26.3", e);
            }
        } else {
            newContext();
        }
        check(SDL_GL_MakeCurrent(surface(), ctxNew), "контекст OpenGL 26.3");
        return ctxNew;
    }

    /** Где контексту 26.3 быть сейчас: в фоне — на невидимом окне, показана — на настоящем. */
    long surface() {
        return preloading && back != 0 ? back : win;
    }

    /** Невидимое окно с тем же форматом пикселей, что у настоящего (иначе контекст на нём не включить). Только в главном потоке. */
    private void hidden() {
        if (back != 0) return;
        int[] keys = {SDL_GL_DOUBLEBUFFER, SDL_GL_DEPTH_SIZE, SDL_GL_STENCIL_SIZE, SDL_GL_MULTISAMPLEBUFFERS, SDL_GL_MULTISAMPLESAMPLES}, was = new int[keys.length];
        try (MemoryStack st = MemoryStack.stackPush()) {
            IntBuffer v = st.mallocInt(1);
            for (int i = 0; i < keys.length; i++) was[i] = SDL_GL_GetAttribute(keys[i], v) ? v.get(0) : -1;
        }
        glAttrs(samples);
        long w = SDL_CreateWindow("Cadance", 64, 64, SDL_WINDOW_OPENGL | SDL_WINDOW_HIDDEN);
        if (w != 0 && SDL_GL_MakeCurrent(w, ctxNew)) back = w;
        else {
            System.err.println("[dual] второе окно для фоновой 26.3 не подошло: " + SDLError.SDL_GetError());
            if (w != 0) SDL_DestroyWindow(w);
        }
        for (int i = 0; i < keys.length; i++) if (was[i] >= 0) SDL_GL_SetAttribute(keys[i], was[i]);
    }

    private void newContext() {
        if (ctxNew == 0) {
            // сглаживание окна могла попросить 1.8.9 (OptiFine); 26.3 рисует в свой буфер — ей оно только лишняя работа
            SDL_GL_SetAttribute(SDL_GL_MULTISAMPLEBUFFERS, 0);
            SDL_GL_SetAttribute(SDL_GL_MULTISAMPLESAMPLES, 0);
            ctxNew = SDL_GL_CreateContext(win);
            check(ctxNew != 0, "контекст OpenGL для 26.3 не создан");
        }
    }

    /** Показ кадра 26.3 (пока идёт вход — вместо него заставка из 1.8.9). */
    boolean swapNew() {
        if (preloading) { // в окне — 1.8.9; лишние кадры под неё не рисовать
            java.util.concurrent.locks.LockSupport.parkNanos(joining ? 8_000_000L : hurry ? 0 : 30_000_000L);
            return true;
        }
        long ms = System.currentTimeMillis();
        boolean back = cover != null && !covering && gone();
        float a = cover == null ? 0 : covering || back ? 1 : revealAt == 0 ? 0 : 1 - (ms - revealAt) / (float) REVEAL;
        if (a > 0) { // наша картинка поверх кадра 26.3: рисует 1.8.9 своим контекстом в то же окно
            SDL_GL_MakeCurrent(win, ctxOld);
            try {
                cover.draw((ms - runAt) / 1000f, a, back);
            } catch (Throwable t) {
                System.err.println("[dual] заставка: " + t);
                cover = null;
            }
            boolean r = SDL_GL_SwapWindow(win);
            SDL_GL_MakeCurrent(win, ctxNew);
            return r;
        }
        revealAt = 0;
        long t0 = System.nanoTime();
        boolean r = SDL_GL_SwapWindow(win);
        long t1 = System.nanoTime();
        probe.frame(win, t1 - t0);
        if (bench != null) bench.frame(t1);
        if (auto != null) auto.frame(t1, t1 - t0);
        return r;
    }

    /** Minecraft.exitWorldAndClose в 26.3: вместо выхода из процесса — сон. true — не закрываться. */
    boolean suspend(Object minecraft) {
        mc = minecraft;
        try { // музыка меню не должна играть дальше: Minecraft.getSoundManager().stop()
            Object snd = minecraft.getClass().getMethod("getSoundManager").invoke(minecraft);
            snd.getClass().getMethod("stop").invoke(snd);
        } catch (Throwable t) {
            System.err.println("[dual] звук 26.3: " + t);
        }
        return true;
    }

    /** ConnectScreen.startConnecting(new TitleScreen(), mc, new ServerAddress(host, port), new ServerData(...), false, null). */
    private void connect(Object m) throws Exception {
        ClassLoader l = knot;
        Class<?> screen = Class.forName("net.minecraft.client.gui.screens.Screen", false, l), mcC = Class.forName("net.minecraft.client.Minecraft", false, l);
        Class<?> addr = Class.forName("net.minecraft.client.multiplayer.resolver.ServerAddress", false, l);
        Class<?> data = Class.forName("net.minecraft.client.multiplayer.ServerData", false, l);
        Class<?> type = Class.forName("net.minecraft.client.multiplayer.ServerData$Type", false, l);
        Object title = Class.forName("net.minecraft.client.gui.screens.TitleScreen", true, l).getConstructor().newInstance();
        Object a = addr.getConstructor(String.class, int.class).newInstance(tHost, tPort);
        @SuppressWarnings({"unchecked", "rawtypes"}) Object other = Enum.valueOf((Class) type, "OTHER");
        Object d = data.getConstructor(String.class, String.class, type).newInstance(tName == null ? "Режим" : tName, tHost + ":" + tPort, other);
        Class.forName("net.minecraft.client.gui.screens.ConnectScreen", true, l)
                .getMethod("startConnecting", screen, mcC, addr, data, boolean.class, Class.forName("net.minecraft.client.multiplayer.TransferState", false, l))
                .invoke(null, title, m, a, d, false, null);
    }

    private Field fLevel, fPlayer, fGui, fScreen, fOverlay, fDetails, fReason;
    private Class<?> cDisc, cTitle, cJoin, cConnect;

    private void names() throws Exception {
        if (fLevel != null) return;
        ClassLoader l = knot;
        Class<?> m = Class.forName("net.minecraft.client.Minecraft", false, l), gui = Class.forName("net.minecraft.client.gui.Gui", false, l);
        fLevel = m.getDeclaredField("level");
        fPlayer = m.getDeclaredField("player");
        fGui = m.getDeclaredField("gui");
        fScreen = gui.getDeclaredField("screen");
        fOverlay = gui.getDeclaredField("overlay");
        cDisc = Class.forName("net.minecraft.client.gui.screens.DisconnectedScreen", false, l);
        fDetails = cDisc.getDeclaredField("details");
        fReason = Class.forName("net.minecraft.network.DisconnectionDetails", false, l).getDeclaredField("reason");
        cTitle = Class.forName("net.minecraft.client.gui.screens.TitleScreen", false, l);
        cJoin = Class.forName("net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen", false, l);
        cConnect = Class.forName("net.minecraft.client.gui.screens.ConnectScreen", false, l);
        for (Field f : new Field[] {fLevel, fPlayer, fGui, fScreen, fOverlay, fDetails, fReason}) f.setAccessible(true);
    }

    /** Выйти из 26.3 назад в 1.8.9: Minecraft.stop() — её цикл закончится сам. */
    private void leave(Object m, String why) throws Exception {
        if (leaving) return;
        leaving = true;
        reason = why;
        System.out.println("[dual] выход из режима" + (why == null ? "" : ": " + why));
        m.getClass().getMethod("stop").invoke(m);
    }

    /** После каждого опроса событий в 26.3: зайти на сервер, убрать заставку, заметить отключение (назад в 1.8.9). */
    void polled() {
        if (preloading && !joining) {
            prePolled();
            return;
        }
        if (!in21 && !joining || knot == null) return;
        try {
            names();
            if (joining && Thread.currentThread().getPriority() > Thread.NORM_PRIORITY) Thread.currentThread().setPriority(Thread.NORM_PRIORITY); // в окне играет 1.8.9
            Object m = Class.forName("net.minecraft.client.Minecraft", false, knot).getMethod("getInstance").invoke(null);
            if (m == null) return;
            if (bench != null && !joining) bench.early(m);
            if (joining) active(m, true);
            Object gui = fGui.get(m);
            if (gui == null) return;
            Object level = fLevel.get(m), player = fPlayer.get(m), screen = fScreen.get(gui), overlay = fOverlay.get(gui);
            long now = System.currentTimeMillis();
            if (overlay == null && loadedAt == 0) loadedAt = now;
            // загрузилась (или проснулась) — сразу на сервер режима, минуя меню (оно под заставкой)
            if (!connectAsked && overlay == null && tHost != null && level == null && !cConnect.isInstance(screen)) {
                connectAsked = true;
                if (joining) stage = "Подключаемся к серверу";
                connect(m);
                return;
            }
            if (cConnect.isInstance(screen)) sawConnect = true;
            if (level != null && player != null) {
                connected = true;
                stable = screen == null && overlay == null ? stable + 1 : 0;
                if (joining) {
                    if (!joined) settle(m, now);
                    return;
                }
                if (stable == 5) {
                    if (askedAt != 0) System.out.println("[dual] мир виден через " + (System.currentTimeMillis() - askedAt) + " мс после выбора");
                    askedAt = 0; // дальше — закрытые меню, не вход
                    java.net.InetAddress a = known;
                    if (tHost != null) Files.writeString(mark(".cadance-visited"), a instanceof java.net.Inet4Address ? tHost + " " + a.getHostAddress() : tHost);
                    tellState(); // загрузка могла идти долго: состояние окна — заново, уже всем модам
                    input(m);
                }
                if (stable == 10 || stable == 600) culling(); // поток мог доумирать, когда проверяли в первый раз
                if (stable >= 5 && covering) { // мир на экране — картинку растворить
                    covering = false;
                    revealAt = now;
                }
                if (auto != null && !covering) auto.tick(m, player, screen == null && overlay == null && focused() && !iconified(), this::limit, this::vsyncHz);
                if (bench != null && !covering) {
                    if (bench.needInput(now)) input(m);
                    if (bench.tick(m, gui, player, level, screen, now)) {
                        System.out.println("[pilot] конец");
                        closing = true; // вернёмся в 1.8.9 — и она закроется, как от крестика
                        leave(m, null);
                    }
                }
                return;
            }
            if (cDisc.isInstance(screen)) {
                if (!connected) lost(); // и до сервера могли не достучаться по старому адресу
                Object det = fDetails.get(screen);
                Object c = det == null ? null : fReason.get(det);
                String why = c == null ? "" : (String) c.getClass().getMethod("getString").invoke(c);
                leave(m, "mc189:hub".equals(why.trim()) ? null : why.isEmpty() ? "Отключено от сервера" : why);
            } else if (connected && overlay == null && (cTitle.isInstance(screen) || cJoin.isInstance(screen))) {
                leave(m, null); // «Отключиться» в меню
            } else if (!connected && sawConnect && overlay == null && (cTitle.isInstance(screen) || cJoin.isInstance(screen))) {
                lost(); // сервер мог переехать
                leave(m, "Не удалось подключиться к режиму");
            } else if (!connected && loadedAt != 0 && now - loadedAt > 60000) {
                lost();
                leave(m, "Сервер режима не ответил");
            }
        } catch (Throwable e) {
            System.err.println("[dual] слежение за входом: " + e);
        }
    }

    /** Для самопроверки: загрузчик игры после prepare21. */
    ClassLoader knot() {
        return knot;
    }
}
