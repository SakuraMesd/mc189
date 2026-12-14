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
 * Следом — две строки «кадр»: на что уходит время потока игры (снимки его стека), по ним виден виновный мод.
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

    /** разбор потока игры: снимки стека раз в SAMPLE мс — что он делает чаще всего (и чей это код: мод виден в имени) */
    private static final int SAMPLE = 20;
    private final Map<String, Integer> self = new HashMap<>(), deep = new HashMap<>();
    private int samples;
    private volatile long seen;
    private volatile boolean sampling;
    private long jitMs;

    private void sample(Thread game) {
        sampling = true;
        Thread t = new Thread(() -> {
            try {
                while (System.nanoTime() - seen < 2_000_000_000L) {
                    Thread.sleep(SAMPLE);
                    add(game.getStackTrace());
                }
            } catch (InterruptedException ignored) {
            } finally {
                sampling = false;
            }
        }, "замер 26.3: стек");
        t.setDaemon(true);
        t.start();
    }

    private static String name(StackTraceElement e) {
        String c = e.getClassName();
        return c.substring(c.lastIndexOf('.') + 1) + "." + e.getMethodName();
    }

    /** Один снимок: верх стека (где именно стоит) и все методы под Minecraft.runTick (внутри чего). */
    void add(StackTraceElement[] st) {
        if (st.length == 0) return;
        String leaf = name(st[0]);
        for (StackTraceElement e : st) { // чей это вызов: первый метод не из Java и не из LWJGL
            String c = e.getClassName();
            if (c.startsWith("java.") || c.startsWith("jdk.") || c.startsWith("sun.") || c.startsWith("org.lwjgl.")) continue;
            if (e != st[0]) leaf += " < " + name(e);
            break;
        }
        java.util.Set<String> in = new java.util.HashSet<>();
        for (StackTraceElement e : st) {
            if (e.getMethodName().equals("runTick")) break;
            in.add(name(e));
        }
        synchronized (self) {
            samples++;
            self.merge(leaf, 1, Integer::sum);
            for (String s : in) deep.merge(s, 1, Integer::sum);
        }
    }

    private static String top(Map<String, Integer> m, int all, int n) {
        List<Map.Entry<String, Integer>> l = new ArrayList<>(m.entrySet());
        l.sort((a, b) -> b.getValue() - a.getValue());
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(n, l.size()); i++) {
            int p = Math.round(l.get(i).getValue() * 100f / all);
            if (p < 1) break;
            s.append(i == 0 ? "" : ", ").append(l.get(i).getKey()).append(' ').append(p).append('%');
        }
        return s.toString();
    }

    /** Две строки «где время кадра» за прошедший промежуток; счёт — заново. */
    String stacks() {
        synchronized (self) {
            if (samples == 0) return null;
            String r = "[dual] кадр, внутри чего (" + samples + " снимков): " + top(deep, samples, 40)
                    + "\n[dual] кадр, где стоит: " + top(self, samples, 25);
            samples = 0;
            self.clear();
            deep.clear();
            return r;
        }
    }

    /** Java ещё переводит код в машинный (первые минуты — медленно)? Занят ли процессор кем-то ещё? */
    private String machine(double sec) {
        long jit = 0;
        var c = ManagementFactory.getCompilationMXBean();
        if (c != null && c.isCompilationTimeMonitoringSupported()) jit = c.getTotalCompilationTime();
        long d = jit - jitMs;
        jitMs = jit;
        long code = 0;
        for (var p : ManagementFactory.getMemoryPoolMXBeans()) if (p.getName().contains("Code")) code += p.getUsage().getUsed();
        double sys = -1;
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os)
            sys = os.getCpuLoad() * Runtime.getRuntime().availableProcessors() * 100;
        return String.format(Locale.ROOT, "; весь ПК %.0f%% ядра, компилятор Java %.0f%%, машинного кода %d МБ", sys, d / 10.0 / sec, code >> 20);
    }

    /** Новый вход в режим. */
    void begin() {
        start = last = 0;
        first = true;
    }

    /** Кадр показан; swap — сколько ждали показ (драйвер, видеокарта, синхронизация). */
    void frame(long win, long swap) {
        if (!ON) return;
        long now = System.nanoTime();
        seen = now;
        if (!sampling) sample(Thread.currentThread());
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
        String pc = machine(sec), st = stacks();
        if (skip) { // первая сводка — загрузка и вход: счётчики потоков ещё не с чем сравнить
            System.out.println("[dual] замер (вход): " + head + "; сборщик " + gcs + ", ядер " + r.availableProcessors());
            return;
        }
        top.sort((a, b) -> Double.compare((Double) b[0], (Double) a[0]));
        StringBuilder s = new StringBuilder("[dual] замер: ").append(head);
        s.append(String.format(Locale.ROOT, "; память %d из %d (потолок %d) МБ, сборок %d на %d мс; процессор %.0f%% ядра: ",
                (r.totalMemory() - r.freeMemory()) >> 20, r.totalMemory() >> 20, r.maxMemory() >> 20, dn, dms, all));
        for (int i = 0; i < Math.min(8, top.size()); i++) s.append(i == 0 ? "" : ", ").append(top.get(i)[1]).append(String.format(Locale.ROOT, " %.0f%%", (Double) top.get(i)[0]));
        System.out.println(s.append(pc));
        if (st != null) System.out.println(st);
    }
}
