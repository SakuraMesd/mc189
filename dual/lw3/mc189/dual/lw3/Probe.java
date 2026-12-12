package mc189.dual.lw3;

import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.MemoryStack;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Замер режима 26.3 (docs/DUAL.md «Скорость в игре»): раз в 10 с — строка «[dual] замер» в журнале игры: FPS и самый
 * долгий кадр, фокус окна, вертикальная синхронизация, память и сборка мусора, какие потоки сколько ядра заняли.
 * Кадр стоит два чтения часов; сама сводка считается в отдельном потоке. Выключить: -Dmc189.dual.probe=0.
 */
final class Probe {
    static final long EVERY = 10_000_000_000L;
    private static final boolean ON = !"0".equals(System.getProperty("mc189.dual.probe"));

    private long start, last, worst, swapNs;
    private int frames, slow;
    private boolean first = true;
    private Thread render;
    /** прошлые значения счётчиков (читает и пишет только поток сводки) */
    private final Map<Long, Long> cpu = new HashMap<>();
    private long gcMs, gcN;
    private volatile boolean busy;

    /** Новый вход в режим. */
    void begin() {
        start = last = 0;
        first = true;
    }

    /** Кадр показан; swap — сколько ждали показ (драйвер, видеокарта, синхронизация). */
    void frame(long win, long swap) {
        if (!ON) return;
        long now = System.nanoTime();
        if (start == 0) {
            start = last = now;
            frames = slow = 0;
            worst = swapNs = 0;
            return;
        }
        long d = now - last;
        last = now;
        frames++;
        swapNs += swap;
        if (d > worst) worst = d;
        if (d > 33_000_000L) slow++;
        if (now - start < EVERY || busy) return;
        double sec = (now - start) / 1e9;
        long flags = SDLVideo.SDL_GetWindowFlags(win);
        int interval = 0, w = 0, h = 0;
        try (MemoryStack st = MemoryStack.stackPush()) {
            IntBuffer a = st.mallocInt(1), b = st.mallocInt(1);
            if (SDLVideo.SDL_GL_GetSwapInterval(a)) interval = a.get(0);
            SDLVideo.SDL_GetWindowSizeInPixels(win, a, b);
            w = a.get(0);
            h = b.get(0);
        }
        String head = String.format(Locale.ROOT, "fps %.0f, кадр в среднем %.1f мс (показ %.1f), самый долгий %.0f, дольше 33 мс: %d; окно %dx%d, фокус %s, курсор над окном %s, синхронизация %d, предел кадров %s",
                frames / sec, sec * 1000 / Math.max(1, frames), swapNs / 1e6 / Math.max(1, frames), worst / 1e6, slow, w, h,
                yes(flags & SDLVideo.SDL_WINDOW_INPUT_FOCUS), yes(flags & SDLVideo.SDL_WINDOW_MOUSE_FOCUS), interval, HostImpl.self.limit());
        start = now;
        frames = slow = 0;
        worst = swapNs = 0;
        render = Thread.currentThread();
        boolean f = first;
        first = false;
        busy = true;
        Thread t = new Thread(() -> {
            try {
                report(head, sec, f);
            } catch (Throwable e) {
                System.err.println("[dual] замер: " + e);
            } finally {
                busy = false;
            }
        }, "замер 26.3");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static String yes(long v) {
        return v != 0 ? "да" : "НЕТ";
    }

    private void report(String head, double sec, boolean skip) {
        ThreadMXBean tm = ManagementFactory.getThreadMXBean();
        List<Object[]> top = new ArrayList<>();
        Map<Long, Long> now = new HashMap<>();
        for (long id : tm.getAllThreadIds()) {
            long c = tm.getThreadCpuTime(id);
            if (c < 0) continue;
            now.put(id, c);
            Long was = cpu.get(id);
            var i = tm.getThreadInfo(id);
            if (i != null && was != null) top.add(new Object[] {(c - was) / 1e7 / sec, i.getThreadName() + (render != null && render.threadId() == id ? "*" : "")});
        }
        cpu.clear();
        cpu.putAll(now);
        long ms = 0, n = 0;
        StringBuilder gcs = new StringBuilder();
        for (GarbageCollectorMXBean g : ManagementFactory.getGarbageCollectorMXBeans()) {
            ms += Math.max(0, g.getCollectionTime());
            n += Math.max(0, g.getCollectionCount());
            gcs.append(gcs.length() == 0 ? "" : "/").append(g.getName());
        }
        long dms = ms - gcMs, dn = n - gcN;
        gcMs = ms;
        gcN = n;
        Runtime r = Runtime.getRuntime();
        double all = -1;
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) all = os.getProcessCpuLoad() * r.availableProcessors() * 100;
        if (skip) { // первая сводка — загрузка и вход: счётчики потоков ещё не с чем сравнить
            System.out.println("[dual] замер (вход): " + head + "; сборщик " + gcs + ", ядер " + r.availableProcessors());
            return;
        }
        top.sort((a, b) -> Double.compare((Double) b[0], (Double) a[0]));
        StringBuilder s = new StringBuilder("[dual] замер: ").append(head);
        s.append(String.format(Locale.ROOT, "; память %d из %d (потолок %d) МБ, сборок %d на %d мс; процессор %.0f%% ядра: ",
                (r.totalMemory() - r.freeMemory()) >> 20, r.totalMemory() >> 20, r.maxMemory() >> 20, dn, dms, all));
        for (int i = 0; i < Math.min(8, top.size()); i++) s.append(i == 0 ? "" : ", ").append(top.get(i)[1]).append(String.format(Locale.ROOT, " %.0f%%", (Double) top.get(i)[0]));
        System.out.println(s);
    }
}
