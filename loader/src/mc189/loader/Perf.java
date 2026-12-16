package mc189.loader;

import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;

/**
 * Замер кадра: секции профайлера игры (вшиты в nt.startSection/endSection), команды отрисовки,
 * память/GC. F7 — показать/скрыть, F6 — записать замер 30 с в game/bench/.
 * Всё считается только в потоке отрисовки.
 */
public final class Perf {
    // ---------- дерево секций ----------
    static final class Node {
        final String name;
        final Node parent;
        final HashMap<String, Node> kids = new HashMap<String, Node>();
        long total, start, lastTotal, benchStart, logStart;

        Node(String name, Node parent) { this.name = name; this.parent = parent; }
    }

    static final Node ROOT = new Node("frame", null);
    static Node cur = ROOT;
    static Thread renderThread;

    /** Вшито в начало Profiler.startSection(String). */
    public static void start(String name) {
        if (Thread.currentThread() != renderThread || name == null) return;
        Node n = cur.kids.get(name);
        if (n == null) {
            n = new Node(name, cur);
            cur.kids.put(name, n);
        }
        n.start = System.nanoTime();
        cur = n;
    }

    /** Вшито в начало Profiler.endSection(). */
    public static void end() {
        if (Thread.currentThread() != renderThread) return;
        Node n = cur;
        if (n == ROOT) return;
        n.total += System.nanoTime() - n.start;
        cur = n.parent;
    }

    // ---------- кадр ----------
    static int draws;
    static long lastFrame, secStart;
    static int frames;
    static long drawsSec;
    static long[] secTimes = new long[4096];

    /** панель замера: у игрока скрыта, F7 — показать */
    static boolean overlay = "1".equals(System.getProperty("mc189.perf")), f7Was, f6Was;
    static List<String[]> lines = new ArrayList<String[]>();

    // память / GC
    static Method allocMethod;
    static Object threadBean;
    static long lastAlloc, lastGcCount, lastGcTime;

    // запись замера
    static final long BENCH_NS = 30_000_000_000L;
    static boolean benching;
    static long benchBegin;
    static long[] benchTimes = new long[1 << 16];
    static int[] benchDraws = new int[1 << 16];
    static int benchN;
    static long benchAlloc0, benchGcCount0, benchGcTime0;
    static String lastReport = "";

    /** Вшито перед Display.update() в Minecraft.updateDisplay(). */
    public static void beforeSwap() {
        long now = System.nanoTime();
        if (renderThread == null) {
            renderThread = Thread.currentThread();
            lastFrame = secStart = now;
            initBeans();
            return;
        }
        long ft = now - lastFrame;
        lastFrame = now;
        if (frames == secTimes.length) secTimes = Arrays.copyOf(secTimes, frames * 2);
        secTimes[frames++] = ft;
        drawsSec += draws;
        if (benching) {
            if (benchN == benchTimes.length) {
                benchTimes = Arrays.copyOf(benchTimes, benchN * 2);
                benchDraws = Arrays.copyOf(benchDraws, benchN * 2);
            }
            benchTimes[benchN] = ft;
            benchDraws[benchN++] = draws;
            if (now - benchBegin >= BENCH_NS) finishBench();
        }
        draws = 0;
        Quality.frame(now, ft);
        if (now - secStart >= 1_000_000_000L) second(now);
        keys();
        Tall.pump(); // новые секции после сдвига окна — понемногу
        if (overlay) Overlay.draw(lines);
        Fade.frame(); // телепорт: прошлый кадр растворяется в новом месте
        Transfer.draw(); // заставка перехода между серверами — поверх всего
        Splash.frame(); // экран загрузки — пока не покажется лобби
    }

    static void keys() {
        if (!Keyboard.isCreated()) return;
        boolean f7 = Keyboard.isKeyDown(Keyboard.KEY_F7), f6 = Keyboard.isKeyDown(Keyboard.KEY_F6);
        if (f7 && !f7Was) overlay = !overlay;
        if (f6 && !f6Was && !benching) startBench();
        f7Was = f7;
        f6Was = f6;
    }

    static void initBeans() {
        try {
            threadBean = ManagementFactory.getThreadMXBean();
            allocMethod = Class.forName("com.sun.management.ThreadMXBean").getMethod("getThreadAllocatedBytes", long.class);
            lastAlloc = alloc();
        } catch (Throwable t) {
            allocMethod = null;
        }
        long[] g = gc();
        lastGcCount = g[0];
        lastGcTime = g[1];
    }

    static long alloc() {
        if (allocMethod == null) return 0;
        try {
            return (Long) allocMethod.invoke(threadBean, renderThread.getId());
        } catch (Throwable t) {
            return 0;
        }
    }

    static long[] gc() {
        long c = 0, t = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            c += Math.max(0, b.getCollectionCount());
            t += Math.max(0, b.getCollectionTime());
        }
        return new long[] {c, t};
    }

    static String shortGc() {
        String n = gcNames().toUpperCase(Locale.ROOT);
        if (n.contains("ZGC")) return "ZGC";
        if (n.contains("G1")) return "G1";
        if (n.contains("SHENANDOAH")) return "SHENANDOAH";
        if (n.contains("PS ") || n.contains("PARALLEL")) return "PARALLEL";
        return n.length() > 20 ? n.substring(0, 20) : n;
    }

    static String gcNames() {
        StringBuilder sb = new StringBuilder();
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(b.getName());
        }
        return sb.toString();
    }

    /** Раз в секунду: пересчёт строк оверлея. */
    static void second(long now) {
        double secs = (now - secStart) / 1e9;
        int n = frames;
        long[] t = Arrays.copyOf(secTimes, n);
        Arrays.sort(t);
        long sum = 0;
        for (long x : t) sum += x;
        double avgMs = n == 0 ? 0 : sum / (double) n / 1e6;
        double p99 = n == 0 ? 0 : t[Math.min(n - 1, (int) (n * 0.99))] / 1e6;
        double max = n == 0 ? 0 : t[n - 1] / 1e6;
        long a = alloc();
        double allocMb = (a - lastAlloc) / secs / (1 << 20);
        lastAlloc = a;
        long[] g = gc();
        long gcC = g[0] - lastGcCount, gcT = g[1] - lastGcTime;
        lastGcCount = g[0];
        lastGcTime = g[1];
        Runtime rt = Runtime.getRuntime();

        List<String[]> out = new ArrayList<String[]>();
        out.add(new String[] {"e", "MC189 PERF   F7 HIDE   F6 BENCH 30S"});
        out.add(new String[] {"w", String.format(Locale.ROOT, "FPS %d   AVG %.2fMS   1%%LOW %d   MAX %.1fMS",
                Math.round(n / secs), avgMs, p99 > 0 ? Math.round(1000 / p99) : 0, max)});
        out.add(new String[] {"w", String.format(Locale.ROOT, "DRAW %d/FRAME   ALLOC %.0f MB/S   GC %d (%dMS)/S",
                n == 0 ? 0 : drawsSec / n, allocMb, gcC, gcT)});
        out.add(new String[] {"w", String.format(Locale.ROOT, "HEAP %d/%d MB   JAVA %s   %s",
                (rt.totalMemory() - rt.freeMemory()) >> 20, rt.maxMemory() >> 20,
                System.getProperty("java.specification.version"), shortGc())});
        if (benching) {
            out.add(new String[] {"r", String.format(Locale.ROOT, "BENCH %d/30 S  - NE TROGAI MYSH", (now - benchBegin) / 1_000_000_000L)});
        } else if (!lastReport.isEmpty()) {
            out.add(new String[] {"g", "BENCH -> " + lastReport.toUpperCase(Locale.ROOT)});
        }
        String tall = Tall.status();
        if (tall != null) out.add(new String[] {"g", tall});
        out.add(new String[] {"e", "MS PER FRAME"});
        List<String[]> tree = new ArrayList<String[]>();
        sections(ROOT, 0, n, tree);
        out.addAll(tree.subList(0, Math.min(tree.size(), 22)));
        lines = out;

        frames = 0;
        drawsSec = 0;
        secStart = now;
    }

    /** Секции: дельта за секунду, на кадр, по убыванию; глубина до 5. */
    static void sections(Node node, int depth, int frames, List<String[]> out) {
        List<Node> kids = new ArrayList<Node>(node.kids.values());
        final Map<Node, Long> d = new HashMap<Node, Long>();
        for (Node k : kids) {
            d.put(k, k.total - k.lastTotal);
            k.lastTotal = k.total;
        }
        Collections.sort(kids, new Comparator<Node>() {
            public int compare(Node a, Node b) { return Long.compare(d.get(b), d.get(a)); }
        });
        for (Node k : kids) {
            double ms = frames == 0 ? 0 : d.get(k) / (double) frames / 1e6;
            if (ms >= 0.02 && depth < 5) {
                StringBuilder pad = new StringBuilder();
                for (int i = 0; i < depth; i++) pad.append("  ");
                out.add(new String[] {depth == 0 ? "y" : "w", String.format(Locale.ROOT, "%s%s %.2f", pad, k.name.toUpperCase(Locale.ROOT), ms)});
            }
            sections(k, depth + 1, frames, out); // всегда — чтобы обновить lastTotal
        }
    }

    /** Для строки «[fps]»: самые дорогие секции с прошлого вызова, мс на кадр (без общих обёрток). */
    static String top(int frames) {
        final List<Object[]> all = new ArrayList<Object[]>();
        collect(ROOT, "", Math.max(1, frames), all);
        Collections.sort(all, new Comparator<Object[]>() {
            public int compare(Object[] a, Object[] b) { return Double.compare((Double) b[1], (Double) a[1]); }
        });
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(8, all.size()); i++) s.append(i == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%s %.2f", all.get(i)[0], all.get(i)[1]));
        return s.toString();
    }

    /** Своё время секции — без вложенных: видно, где именно. */
    private static void collect(Node n, String path, int frames, List<Object[]> out) {
        long own = n.total - n.logStart;
        for (Node k : n.kids.values()) {
            own -= k.total - k.logStart;
            collect(k, n == ROOT || n.parent == ROOT ? k.name : n.name + "/" + k.name, frames, out);
        }
        n.logStart = n.total;
        if (n != ROOT && own > 0) out.add(new Object[] {path, own / 1e6 / frames});
    }

    // ---------- запись замера ----------

    static void startBench() {
        benching = true;
        benchBegin = System.nanoTime();
        benchN = 0;
        benchAlloc0 = alloc();
        long[] g = gc();
        benchGcCount0 = g[0];
        benchGcTime0 = g[1];
        markBench(ROOT);
        System.out.println("[perf] замер 30 с начат");
    }

    static void markBench(Node n) {
        n.benchStart = n.total;
        for (Node k : n.kids.values()) markBench(k);
    }

    static void finishBench() {
        benching = false;
        try {
            File dir = new File(net.minecraft.launchwrapper.Launch.minecraftHome, "bench");
            dir.mkdirs();
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
            File f = new File(dir, "bench-" + stamp + ".txt");
            Writer w = new OutputStreamWriter(new FileOutputStream(f), Charset.forName("UTF-8"));
            try {
                w.write(report());
            } finally {
                w.close();
            }
            lastReport = "bench/" + f.getName();
            System.out.println("[perf] замер записан: " + f.getAbsolutePath());
        } catch (Throwable t) {
            lastReport = "ошибка: " + t;
            t.printStackTrace();
        }
    }

    static String report() {
        int n = benchN;
        long[] t = Arrays.copyOf(benchTimes, n);
        long sum = 0, dsum = 0;
        for (int i = 0; i < n; i++) {
            sum += benchTimes[i];
            dsum += benchDraws[i];
        }
        Arrays.sort(t);
        double secs = sum / 1e9;
        StringBuilder sb = new StringBuilder();
        sb.append("MC189 замер кадра\n");
        sb.append("время: ").append(new Date()).append('\n');
        sb.append("java: ").append(System.getProperty("java.version")).append(" (").append(System.getProperty("java.vm.name")).append(")\n");
        sb.append("gc: ").append(gcNames()).append('\n');
        sb.append("jvm: ").append(ManagementFactory.getRuntimeMXBean().getInputArguments().toString().replaceAll("-cp, [^,]*,", "")).append('\n');
        sb.append("cpu потоков: ").append(Runtime.getRuntime().availableProcessors()).append('\n');
        try {
            String gpu = GL11.glGetString(GL11.GL_RENDERER) + " / " + GL11.glGetString(GL11.GL_VERSION);
            sb.append("gpu: ").append(gpu).append('\n');
        } catch (Throwable ignored) {
            sb.append("gpu: ?\n");
        }
        sb.append("окно: ").append(Display.getWidth()).append('x').append(Display.getHeight()).append(Display.isFullscreen() ? " fullscreen" : " windowed").append('\n');
        sb.append("твикеры: ").append(net.minecraft.launchwrapper.Launch.blackboard.get("TweakClasses")).append('\n');
        sb.append("рендерер: ").append(Render.mode()).append('\n');
        sb.append("моды: ").append(mc189.api.Loader.mods().size()).append('\n');
        appendOptions(sb, "options.txt", "renderDistance", "maxFps", "enableVsync", "fancyGraphics", "ao", "particles", "renderClouds", "mipmapLevels", "useVbo", "guiScale");
        appendOptions(sb, "optionsof.txt", "ofFastRender", "ofFastMath", "ofSmoothFps", "ofChunkUpdates", "ofSmartAnimations", "ofDynamicLights", "ofRenderRegions", "ofAaLevel", "ofAfLevel");
        sb.append('\n');
        sb.append(String.format(Locale.ROOT, "кадров: %d за %.1f с\n", n, secs));
        if (n > 0) {
            sb.append(String.format(Locale.ROOT, "FPS средний: %.0f\n", n / secs));
            sb.append(String.format(Locale.ROOT, "FPS 1%% low: %.0f   0.1%% low: %.0f\n",
                    1e9 / t[Math.min(n - 1, (int) (n * 0.99))], 1e9 / t[Math.min(n - 1, (int) (n * 0.999))]));
            sb.append(String.format(Locale.ROOT, "кадр, мс: средний %.3f  медиана %.3f  p99 %.3f  max %.3f\n",
                    sum / (double) n / 1e6, t[n / 2] / 1e6, t[Math.min(n - 1, (int) (n * 0.99))] / 1e6, t[n - 1] / 1e6));
            sb.append(String.format(Locale.ROOT, "команд отрисовки на кадр: %.0f\n", dsum / (double) n));
        }
        long a = alloc() - benchAlloc0;
        long[] g = gc();
        sb.append(String.format(Locale.ROOT, "выделение памяти (поток отрисовки): %.1f МБ/с, %.1f КБ/кадр\n",
                a / secs / (1 << 20), n == 0 ? 0 : a / (double) n / 1024));
        sb.append(String.format(Locale.ROOT, "GC: %d сборок, %d мс всего\n", g[0] - benchGcCount0, g[1] - benchGcTime0));
        sb.append("\nсекции (мс на кадр):\n");
        benchSections(ROOT, 0, n, sb);
        return sb.toString();
    }

    static void benchSections(Node node, int depth, int frames, StringBuilder sb) {
        List<Node> kids = new ArrayList<Node>(node.kids.values());
        Collections.sort(kids, new Comparator<Node>() {
            public int compare(Node a, Node b) { return Long.compare(b.total - b.benchStart, a.total - a.benchStart); }
        });
        for (Node k : kids) {
            double ms = frames == 0 ? 0 : (k.total - k.benchStart) / (double) frames / 1e6;
            if (ms < 0.001) continue;
            for (int i = 0; i < depth; i++) sb.append("  ");
            sb.append(String.format(Locale.ROOT, "%-28s %8.3f\n", k.name, ms));
            benchSections(k, depth + 1, frames, sb);
        }
    }

    static void appendOptions(StringBuilder sb, String file, String... keys) {
        File f = new File(net.minecraft.launchwrapper.Launch.minecraftHome, file);
        if (!f.exists()) return;
        try {
            Set<String> want = new HashSet<String>(Arrays.asList(keys));
            StringBuilder line = new StringBuilder(file).append(": ");
            for (String l : Files.readAllLines(f.toPath(), Charset.forName("UTF-8"))) {
                int c = l.indexOf(':');
                if (c > 0 && want.contains(l.substring(0, c))) line.append(l).append("  ");
            }
            sb.append(line).append('\n');
        } catch (Throwable ignored) {}
    }

    private Perf() {}
}
