package honoka.loader26;

import java.lang.management.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.render.TextureSetup;

/**
 * Экран показателей (Perf + Overlay + GLCount 1.8.9): секции профайлера игры, вызовы отрисовки и смены состояния,
 * память и GC. F7 — показать/скрыть на ходу, F10 (и F6, как в 1.8.9) — замер в файл (Bench). Шрифт 5×7 из 1.8.9;
 * геометрия собирается раз в секунду, в кадре — один элемент интерфейса (в 1.8.9 — display list).
 * Всё считается только в потоке отрисовки. Здесь же автосравнение «с/без» первой минуты (Speed 1.8.9, PerfFlags.ab).
 */
public final class Overlay {
    // ---------- дерево секций (Perf.Node 1.8.9) ----------
    static final class Node {
        final String name;
        final Node parent;
        final HashMap<String, Node> kids = new HashMap<>();
        long total, start, lastTotal, logStart;
        int depth;
        Node(String name, Node parent) { this.name = name; this.parent = parent; depth = parent == null ? 0 : parent.depth + 1; }
    }

    static final Node ROOT = new Node("frame", null);
    static Node cur = ROOT;
    static volatile Thread renderThread;

    /** Вшито в начало InactiveProfiler.push(String). */
    public static void start(String name) {
        if (Thread.currentThread() != renderThread || name == null) return;
        Node n = cur.kids.get(name);
        if (n == null) cur.kids.put(name, n = new Node(name, cur));
        n.start = System.nanoTime();
        cur = n;
    }
    public static void start(java.util.function.Supplier<String> name) {
        if (Thread.currentThread() == renderThread && name != null) start(name.get());
    }
    /** Вшито в начало InactiveProfiler.pop(). */
    public static void end() {
        if (Thread.currentThread() != renderThread) return;
        Node n = cur;
        if (n == ROOT) return;
        n.total += System.nanoTime() - n.start;
        cur = n.parent;
    }
    public static void swap(String name) { end(); start(name); }
    public static void swap(java.util.function.Supplier<String> name) { end(); start(name); }

    // ---------- вызовы отрисовки (GLCount 1.8.9) ----------
    static int draws, states;
    /** с начала игры — для отчёта Bench */
    static long totalDraws, totalStates, totalFrames;
    /** Вшито перед RenderPassBackend.draw…, multiDraw… (FrontendRenderPass). */
    public static void draw() { draws++; }
    /** Вшито перед setPipeline, setUniform, set*Buffer, scissor, viewport, pushConstants. */
    public static void state() { states++; }

    // ---------- кадр ----------
    static long lastFrame, secStart, drawsSec, statesSec;
    static int frames;
    static long[] secTimes = new long[4096];
    /** панель у игрока скрыта, F7 — показать; -Dhonoka.perf=1 — сразу */
    static volatile boolean shown = "1".equals(System.getProperty("honoka.perf"));
    static volatile List<String[]> lines = List.of();
    static String lastReport = "";

    static ThreadMXBean threads;
    static long lastAlloc, lastGcCount, lastGcTime;

    /** Вшито в начало Minecraft.renderFrame — время прошлого кадра целиком. */
    public static void frame() {
        long now = System.nanoTime();
        if (renderThread == null) {
            renderThread = Thread.currentThread();
            lastFrame = secStart = now;
            initBeans();
            return;
        }
        if (cur.depth > 64) cur = ROOT; // профайлер сменили посреди секции — не копить
        long ft = now - lastFrame;
        lastFrame = now;
        if (frames == secTimes.length) secTimes = Arrays.copyOf(secTimes, frames * 2);
        secTimes[frames++] = ft;
        drawsSec += draws; statesSec += states;
        totalDraws += draws; totalStates += states; totalFrames++;
        draws = states = 0;
        try {
            Quality.frame(now, ft);
            ab(now);
            Bench.Pilot.frame(now);
        } catch (Throwable t) { Log.often("perf", "замер кадра: " + t); }
        if (now - secStart >= 1_000_000_000L) second(now);
    }

    static void initBeans() {
        try {
            threads = ManagementFactory.getThreadMXBean();
            lastAlloc = alloc();
        } catch (Throwable t) { threads = null; }
        long[] g = gc();
        lastGcCount = g[0];
        lastGcTime = g[1];
    }

    static long alloc() {
        try {
            if (threads instanceof com.sun.management.ThreadMXBean t && renderThread != null) return t.getThreadAllocatedBytes(renderThread.threadId());
        } catch (Throwable ignored) {}
        return 0;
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
        var sb = new StringBuilder();
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) sb.append(b.getName()).append(' ');
        String n = sb.toString().toUpperCase(Locale.ROOT);
        if (n.contains("ZGC")) return "ZGC";
        if (n.contains("G1")) return "G1";
        if (n.contains("SHENANDOAH")) return "SHENANDOAH";
        if (n.contains("PS ") || n.contains("PARALLEL")) return "PARALLEL";
        return n.length() > 20 ? n.substring(0, 20) : n.trim();
    }

    /** Раз в секунду: строки панели (Perf.second 1.8.9). */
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
        var out = new ArrayList<String[]>();
        out.add(new String[] {"e", "HONOKA PERF   F7 HIDE   F10/F6 BENCH " + Bench.KEY_SECONDS + "S"});
        out.add(new String[] {"w", String.format(Locale.ROOT, "FPS %d   AVG %.2fMS   1%%LOW %d   MAX %.1fMS",
            Math.round(n / secs), avgMs, p99 > 0 ? Math.round(1000 / p99) : 0, max)});
        out.add(new String[] {"w", String.format(Locale.ROOT, "DRAW %d/FRAME   STATE %d/FRAME",
            n == 0 ? 0 : drawsSec / n, n == 0 ? 0 : statesSec / n)});
        out.add(new String[] {"w", String.format(Locale.ROOT, "ALLOC %.0f MB/S   GC %d (%dMS)/S", allocMb, gcC, gcT)});
        out.add(new String[] {"w", String.format(Locale.ROOT, "HEAP %d/%d MB   JAVA %s   %s",
            (rt.totalMemory() - rt.freeMemory()) >> 20, rt.maxMemory() >> 20, System.getProperty("java.specification.version"), shortGc())});
        var run = Bench.active;
        if (run != null) out.add(new String[] {"r", String.format(Locale.ROOT, "BENCH %d/%d S  - NE TROGAI MYSH", run.elapsed / 1_000_000_000L, run.duration / 1_000_000_000L)});
        else if (!lastReport.isEmpty()) out.add(new String[] {"g", "BENCH -> " + lastReport.toUpperCase(Locale.ROOT)});
        String q = Quality.status();
        if (q != null) out.add(new String[] {"g", q});
        out.add(new String[] {"e", "MS PER FRAME"});
        var tree = new ArrayList<String[]>();
        sections(ROOT, 0, n, tree);
        out.addAll(tree.subList(0, Math.min(tree.size(), 22)));
        lines = out;
        frames = 0;
        drawsSec = statesSec = 0;
        secStart = now;
    }

    /** Секции: дельта за секунду, на кадр, по убыванию; глубина до 5. */
    static void sections(Node node, int depth, int frames, List<String[]> out) {
        var kids = new ArrayList<>(node.kids.values());
        var d = new HashMap<Node, Long>();
        for (Node k : kids) { d.put(k, k.total - k.lastTotal); k.lastTotal = k.total; }
        kids.sort((a, b) -> Long.compare(d.get(b), d.get(a)));
        for (Node k : kids) {
            double ms = frames == 0 ? 0 : d.get(k) / (double) frames / 1e6;
            if (ms >= 0.02 && depth < 5)
                out.add(new String[] {depth == 0 ? "y" : "w", String.format(Locale.ROOT, "%s%s %.2f", "  ".repeat(depth), k.name.toUpperCase(Locale.ROOT), ms)});
            sections(k, depth + 1, frames, out); // всегда — чтобы обновить lastTotal
        }
    }

    /** Для строки «[fps]»: самые дорогие секции с прошлого вызова, своё время в мс на кадр. */
    static String top(int frames) {
        var all = new ArrayList<Object[]>();
        collect(ROOT, "", Math.max(1, frames), all);
        all.sort((a, b) -> Double.compare((Double) b[1], (Double) a[1]));
        var s = new StringBuilder();
        for (int i = 0; i < Math.min(8, all.size()); i++) s.append(i == 0 ? "" : ", ").append(String.format(Locale.ROOT, "%s %.2f", all.get(i)[0], all.get(i)[1]));
        return s.toString();
    }
    private static void collect(Node n, String path, int frames, List<Object[]> out) {
        long own = n.total - n.logStart;
        for (Node k : n.kids.values()) {
            own -= k.total - k.logStart;
            collect(k, n == ROOT || n.parent == ROOT ? k.name : n.name + "/" + k.name, frames, out);
        }
        n.logStart = n.total;
        if (n != ROOT && own > 0) out.add(new Object[] {path, own / 1e6 / frames});
    }

    // ---------- автосравнение «с/без» (Speed 1.8.9: первые 60 с — по 3 с с правкой и без) ----------
    static long abStart, abLast;
    static final long[] abN = new long[2], abD = new long[2];
    static boolean abDone;

    static void ab(long now) {
        if (abDone || PerfFlags.ab.isEmpty()) return;
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        abStep(now);
    }
    /** Шаг сравнения; true — закончено (строка в журнале). */
    static boolean abStep(long now) {
        if (abStart == 0) abStart = now;
        long at = (now - abStart) / 1_000_000;
        int i = (int) (at / 3000 % 2);
        if (at % 3000 > 400 && abLast != 0 && now - abLast < 100_000_000) { // сразу после смены — не в счёт
            abN[i]++;
            abD[i] += now - abLast;
        }
        abLast = now;
        PerfFlags.abOff = i == 0;
        if (at <= 60_000) return false;
        PerfFlags.abOff = false;
        abDone = true;
        String s = "[ab] " + String.join(",", PerfFlags.ab) + ": кадров в секунду без " + abFps(0) + ", с ними " + abFps(1);
        System.out.println(s);
        Log.line(s);
        return true;
    }
    static long abFps(int i) { return Math.round(abN[i] * 1e9 / Math.max(1, abD[i])); }

    // ---------- рисование: шрифт 5×7 (Overlay 1.8.9) ----------
    private static final String CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ.:%/-+()[]=_,<>#|*?";
    /** 7 строк по 5 бит на символ, hex. */
    private static final String DATA = "0E11131519110E040C040404040E0E11010204081F1F02040201110E02060A121F02021F101E0101110E0608101E11110E1F0102040808080E11110E11110E0E11110F01020C0E11111F1111111E11111E11111E0E11101010110E1C12111111121C1F10101E10101F1F10101E1010100E11101711110F1111111F1111110E04040404040E0702020202120C111214181412111010101010101F111B1515111111111119151311110E11111111110E1E11111E1010100E11111115120D1E11111E1412110F10100E01011E1F0404040404041111111111110E11111111110A041111111515150A11110A040A11111111110A0404041F01020408101F00000000000C0C000C0C000C0C0018190204081303000102040810000000001F0000000004041F04040002040808080402080402020204080E08080808080E0E02020202020E00001F001F00000000000000001F000000000C040802040810080402080402010204080A0A1F0A1F0A0A040404040404040004150E1504000E110102040004";
    private static final Map<Character, int[]> GLYPHS = new HashMap<>();
    static {
        for (int i = 0; i < CHARS.length(); i++) {
            int[] rows = new int[7];
            for (int r = 0; r < 7; r++) rows[r] = Integer.parseInt(DATA.substring(i * 14 + r * 2, i * 14 + r * 2 + 2), 16);
            GLYPHS.put(CHARS.charAt(i), rows);
        }
    }

    /** готовая геометрия: четвёрки вершин в пикселях окна */
    static float[] xy;
    static int[] col;
    private static List<String[]> built;
    private static int builtH;

    /** Вшито в конец Gui.extractRenderState — поверх интерфейса и экранов. */
    public static void draw(GuiGraphicsExtractor g) {
        if (!shown) return;
        try {
            var win = Minecraft.getInstance().getWindow();
            int h = win.getHeight();
            var l = lines;
            if (h <= 0 || l.isEmpty()) return;
            if (l != built || h != builtH) { build(l, Math.max(1, h / 540)); built = l; builtH = h; }
            g.nextStratum();
            var gx = new Gfx(g, true);
            try { gx.add(GuiPipeline.DEFAULT, TextureSetup.noTexture(), xy, null, col); }
            finally { gx.end(); }
        } catch (Throwable t) { Log.often("overlay", "экран показателей: " + t); }
    }

    /** Overlay.build 1.8.9: подложка и буквы отрезками строк одним прямоугольником. */
    static void build(List<String[]> lines, int px) {
        var q = new ArrayList<float[]>();
        var c = new ArrayList<Integer>();
        int lineH = 9 * px, maxLen = 0;
        for (String[] l : lines) maxLen = Math.max(maxLen, l[1].length());
        int x0 = 4 * px, y0 = 4 * px;
        q.add(new float[] {x0 - 3 * px, y0 - 3 * px, maxLen * 6 * px + 5 * px, lines.size() * lineH + 4 * px});
        c.add(0x8C000000);
        int y = y0;
        for (String[] l : lines) {
            int color = color(l[0]), x = x0;
            String s = l[1];
            for (int i = 0; i < s.length(); i++) {
                int[] gl = GLYPHS.get(Character.toUpperCase(s.charAt(i)));
                if (gl != null) for (int r = 0; r < 7; r++) {
                    int bits = gl[r], k = 0;
                    while (k < 5) {
                        if ((bits & (0x10 >> k)) == 0) { k++; continue; }
                        int from = k;
                        while (k < 5 && (bits & (0x10 >> k)) != 0) k++;
                        q.add(new float[] {x + from * px, y + r * px, (k - from) * px, px});
                        c.add(color);
                    }
                }
                x += 6 * px;
            }
            y += lineH;
        }
        float[] v = new float[q.size() * 8];
        int[] cc = new int[q.size() * 4];
        for (int i = 0; i < q.size(); i++) {
            float[] r = q.get(i);
            float ax = r[0], ay = r[1], bx = r[0] + r[2], by = r[1] + r[3];
            float[] p = {ax, ay, ax, by, bx, by, bx, ay};
            System.arraycopy(p, 0, v, i * 8, 8);
            Arrays.fill(cc, i * 4, i * 4 + 4, c.get(i));
        }
        xy = v;
        col = cc;
    }

    static int color(String c) {
        return switch (c) {
            case "e" -> 0xFF73D9FF;
            case "y" -> 0xFFFFD94D;
            case "r" -> 0xFFFF6666;
            case "g" -> 0xFF80FF80;
            default -> 0xFFFFFFFF;
        };
    }

    static void toggle() {
        shown = !shown;
        Log.line("экран показателей " + (shown ? "показан" : "скрыт"));
    }

    private Overlay() {}
}
