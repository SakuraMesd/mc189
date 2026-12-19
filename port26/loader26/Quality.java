package honoka.loader26;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.server.level.ParticleStatus;

/**
 * Автонастройка качества (Quality 1.8.9, docs/PERF-189.md): мало кадров — дальность, листва, облака, тени и частицы
 * скромнее, есть запас — назад. Верхняя ступень — то, что выбрал игрок: выше не поднимаем. Настройку, которую он поменял
 * сам, больше не трогаем. Раз в 30 с — строка «[fps]» в журнал: кадры и на что они уходят.
 * Ключ лаунчера -Dhonoka.auto: 0 — выключена, 1 — включена (по умолчанию), 60:110 — свои пороги. Файл game/.cadance-auto —
 * память между запусками; строка auto=0 в нём тоже выключает, fresh=1 — подобрать с чистого листа (галочка лаунчера).
 * Под 26.4.1: листва — cutoutLeaves (fancyGraphics 1.8.9 меняла листву), дальность симуляции — вместе с дальностью
 * (не ниже 5), smartAnimations OptiFine нет. Пресет графики не трогаем — он переписал бы всё, что выбрал игрок.
 */
final class Quality {
    static final String CONF = System.getProperty("honoka.auto", "1");
    static final int TOP = 5;
    static final String[] NAMES = {"Минимум", "Низкое", "Среднее", "Обычное", "Высокое", "Как выбрал игрок"};
    static final String[] KEYS = {"renderDistance", "simulationDistance", "graphics", "clouds", "particles", "entityShadows"};
    private static final int[] DIST = {4, 6, 8, 10, 12, 99}, PART = {2, 2, 1, 1, 0, 0};

    /** Значение настройки i на ступени, не лучше, чем у игрока (base). Облака: 0 нет, 1 быстрые, 2 красивые; частицы: 0 все … 2 минимум. */
    static int value(int i, int level, int base) {
        if (level >= TOP) return base;
        return switch (i) {
            case 0 -> Math.min(base, DIST[level]);
            case 1 -> Math.min(base, Math.max(5, DIST[level]));
            case 2 -> level <= 2 ? 0 : base;
            case 3 -> level <= 3 ? 0 : Math.min(base, 1);
            case 4 -> Math.max(base, PART[level]);
            default -> 0;
        };
    }

    // ---------- правило (без игры), как в 1.8.9 ----------

    static final class Rule {
        final double down, up;
        int level, ceiling = TOP, bad, good;
        long born = -1, raisedAt = -1;

        Rule(double down, double up, int level) { this.down = down; this.up = up; this.level = level; }

        /** Итог промежутка → ступень. cap — предел кадров (настройка или экран при синхронизации). */
        int next(double fps, double low, double cap, long ms) {
            if (born < 0) born = ms;
            long age = ms - born;
            double target = Math.min(down, cap * 0.9);
            if (fps < target * (age < 30000 ? 0.67 : 1)) { // первые полминуты Java ещё разгоняется
                good = 0;
                boolean awful = fps < target * 0.6;
                if (++bad < (awful ? 1 : 2) || level == 0) return level;
                bad = 0;
                if (raisedAt >= 0 && ms - raisedAt < 120000) ceiling = level - 1; // подняли — не потянул: больше не пробовать
                return level = Math.max(0, level - (awful ? 2 : 1));
            }
            bad = 0;
            boolean spare = fps >= up || cap < up && fps >= cap * 0.97; // упёрлись в предел — пробуем, если кадры ровные
            good = age > 60000 && level < ceiling && spare && low >= target * 0.7 ? good + 1 : 0;
            if (good < 3) return level;
            good = 0;
            raisedAt = ms;
            return ++level;
        }
    }

    // ---------- настройки ----------

    /** Настройки в числах (порядок KEYS). Игра — {@link Game}, проверка — массив. */
    interface Opts {
        int get(int i);
        void put(int i, int v);
        default void save() {}
    }

    static final class Game implements Opts {
        final Options o;
        Game(Options o) { this.o = o; }
        public int get(int i) {
            return switch (i) {
                case 0 -> o.renderDistance().get();
                case 1 -> o.simulationDistance().get();
                case 2 -> o.cutoutLeaves().get() ? 1 : 0;
                case 3 -> switch (o.cloudStatus().get()) { case OFF -> 0; case FAST -> 1; default -> 2; };
                case 4 -> o.particles().get().ordinal();
                default -> o.entityShadows().get() ? 1 : 0;
            };
        }
        public void put(int i, int v) {
            switch (i) {
                case 0 -> o.renderDistance().set(v);
                case 1 -> o.simulationDistance().set(v);
                case 2 -> o.cutoutLeaves().set(v != 0);
                case 3 -> o.cloudStatus().set(v <= 0 ? CloudStatus.OFF : v == 1 ? CloudStatus.FAST : CloudStatus.FANCY);
                case 4 -> o.particles().set(ParticleStatus.values()[Math.clamp(v, 0, 2)]);
                default -> o.entityShadows().set(v != 0);
            }
        }
        public void save() { o.save(); } // на диск; дальность — серверу (как saveOptions 1.8.9)
    }

    /** Подбор: правило, настройки, память. Без игры — в BenchCheck. */
    static final class Auto {
        final Opts opts;
        final Path file;
        final boolean on;
        final Rule rule;
        final int[] base = new int[KEYS.length], set = new int[KEYS.length];
        final Set<String> own = new TreeSet<>();
        final List<String> said = new ArrayList<>();

        Auto(Opts opts, Path file, String conf) {
            this.opts = opts;
            this.file = file;
            var m = read(file);
            on = !"0".equals(conf) && !"0".equals(m.get("auto"));
            double down = 60, up = 110;
            if (conf.contains(":")) {
                down = Double.parseDouble(conf.substring(0, conf.indexOf(':')));
                up = Double.parseDouble(conf.substring(conf.indexOf(':') + 1));
            }
            rule = new Rule(down, up, load(m));
        }

        void say(String s) { said.add(s); }

        /** Итог промежутка (10 с кадров); true — ступень сменилась. */
        boolean step(double fps, double low, double cap, long ms) {
            if (!on) return false;
            int was = rule.level, to = rule.next(fps, low, cap, ms);
            if (to == was) return false;
            say(String.format(Locale.ROOT, "[auto] fps %.0f, худший 1%% %.0f: «%s» → «%s»", fps, low, NAMES[was], NAMES[to]));
            return apply(to);
        }

        /** Поставить ступень; то, что отличается от поставленного нами, изменил игрок. true — что-то поменялось. */
        boolean apply(int level) {
            boolean changed = false;
            for (int i = 0; i < KEYS.length; i++) {
                int cur = opts.get(i);
                if (cur != set[i]) {
                    base[i] = cur;
                    if (own.add(KEYS[i])) say("[auto] " + KEYS[i] + " изменил игрок — больше не трогаю");
                }
                int v = own.contains(KEYS[i]) ? cur : value(i, level, base[i]);
                if (v != cur) { opts.put(i, v); changed = true; }
                set[i] = opts.get(i); // игра могла поправить значение под свои пределы
            }
            if (changed) opts.save();
            save(level);
            return changed;
        }

        static Map<String, String> read(Path file) {
            var m = new LinkedHashMap<String, String>();
            try {
                if (file != null && Files.isRegularFile(file))
                    for (String l : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                        int e = l.indexOf('=');
                        if (e > 0) m.put(l.substring(0, e).trim(), l.substring(e + 1).trim());
                    }
            } catch (IOException e) { System.err.println("[auto] " + file + ": " + e); }
            return m;
        }

        /** Память game/.cadance-auto: ступень, выбранное игроком, его значения и наши. fresh=1 или порча — заново. */
        int load(Map<String, String> m) {
            for (int i = 0; i < KEYS.length; i++) base[i] = set[i] = opts.get(i);
            if (m.isEmpty() || "1".equals(m.get("fresh")) || !m.containsKey("level")) return TOP;
            try {
                int level = Math.max(0, Math.min(TOP, Integer.parseInt(m.get("level"))));
                var o = new TreeSet<String>();
                for (String s : m.getOrDefault("own", "").split(",")) if (!s.isEmpty()) o.add(s);
                int[] b = new int[KEYS.length], st = new int[KEYS.length];
                for (int i = 0; i < KEYS.length; i++) {
                    b[i] = Integer.parseInt(m.get("base." + KEYS[i]));
                    st[i] = Integer.parseInt(m.get("set." + KEYS[i]));
                }
                own.addAll(o);
                System.arraycopy(b, 0, base, 0, b.length);
                System.arraycopy(st, 0, set, 0, st.length);
                return level;
            } catch (RuntimeException e) {
                say("[auto] " + file + ": " + e);
                return TOP;
            }
        }

        void save(int level) {
            if (file == null) return;
            var s = new StringBuilder("level=" + level + "\nown=" + String.join(",", own));
            if (!on) s.append("\nauto=0");
            for (int i = 0; i < KEYS.length; i++) s.append("\nbase.").append(KEYS[i]).append('=').append(base[i]).append("\nset.").append(KEYS[i]).append('=').append(set[i]);
            try { Files.writeString(file, s.append('\n'), StandardCharsets.UTF_8); }
            catch (IOException e) { System.err.println("[auto] " + file + ": " + e); }
        }
    }

    // ---------- кадры (в потоке отрисовки, из Overlay.frame) ----------

    private static final long EVERY = 10_000_000_000L, LOG = 30_000_000_000L;
    private static long[] ns = new long[4096];
    private static int frames, logFrames;
    private static long sum, quietTill, logNs, logWorst, checkAt;
    private static boolean broken, usable;
    static Auto auto;

    private static void quiet(long now, long sec) {
        quietTill = Math.max(quietTill, now + sec * 1_000_000_000L);
        frames = 0;
        sum = 0;
    }

    static void frame(long now, long ft) {
        if (broken) return;
        try {
            var mc = Minecraft.getInstance();
            if (now >= checkAt) {
                checkAt = now + 250_000_000L;
                usable = mc.level != null && mc.player != null && mc.isWindowActive() && mc.gui.screen() == null && !Arena.on;
                if (!usable) quiet(now, 2);
            }
            if (!usable || now < quietTill) return;
            if (frames == ns.length) ns = Arrays.copyOf(ns, frames * 2);
            ns[frames++] = ft;
            sum += ft;
            logFrames++;
            logNs += ft;
            logWorst = Math.max(logWorst, ft);
            if (logNs >= LOG) log(mc);
            if (sum < EVERY || frames < 10 || Bench.Pilot.ON || Bench.active != null) return;
            if (auto == null) {
                auto = new Auto(new Game(mc.options), mc.gameDirectory.toPath().resolve(".cadance-auto"), CONF);
                auto.say(auto.on ? "[auto] качество «" + NAMES[auto.rule.level] + "»" + (auto.own.isEmpty() ? "" : ", выбрано игроком и не меняется: " + auto.own)
                    : "[auto] выключена (-Dhonoka.auto=0 или auto=0 в .cadance-auto)");
                if (auto.on) auto.apply(auto.rule.level);
                flush();
            }
            double cap = mc.options.framerateLimit().get();
            if (cap >= 260) cap = 1e9;
            if (mc.options.enableVsync().get()) cap = Math.min(cap, Math.max(30, refresh(mc)));
            double fps = frames * 1e9 / sum, low = low(ns, frames);
            int was = auto.rule.level;
            boolean changed = auto.step(fps, low, cap, now / 1_000_000);
            frames = 0;
            sum = 0;
            flush();
            int to = auto.rule.level;
            if (to == was) return;
            if (changed) Toasts.add("info", "Автонастройка", to < was ? "Качество ниже, чтобы не тормозило: «" + NAMES[to] + "»" : "Есть запас, качество выше: «" + NAMES[to] + "»");
            quiet(now, 8); // мир перестраивается
        } catch (Throwable t) {
            broken = true; // игра важнее
            Log.error("автонастройка выключена", t);
        }
    }

    static void flush() {
        for (String s : auto.said) { System.out.println(s); Log.line(s); }
        auto.said.clear();
    }

    static double refresh(Minecraft mc) {
        try {
            var m = mc.getWindow().findBestMonitor();
            if (m != null) return m.currentMode().getRefreshRate();
        } catch (RuntimeException ignored) {}
        return 60;
    }

    /** Строка на экране показателей. */
    static String status() {
        var a = auto;
        if (a == null) return null;
        return a.on ? "AUTO " + a.rule.level + "/" + TOP : "AUTO OFF";
    }

    static double low(long[] a, int n) {
        long[] s = Arrays.copyOf(a, n);
        Arrays.sort(s);
        int k = Math.max(1, n / 100);
        long t = 0;
        for (int i = n - k; i < n; i++) t += s[i];
        return k * 1e9 / t;
    }

    private static void log(Minecraft mc) {
        var w = mc.getWindow();
        var s = new StringBuilder(String.format(Locale.ROOT, "[fps] 26.4.1: %.0f, кадр %.1f мс, самый долгий %.0f, окно %dx%d;",
            logFrames * 1e9 / logNs, logNs / 1e6 / logFrames, logWorst / 1e6, w.getWidth(), w.getHeight()));
        var g = new Game(mc.options);
        for (int i = 0; i < KEYS.length; i++) s.append(' ').append(KEYS[i]).append('=').append(g.get(i));
        String line = s.append("; мс: ").append(Overlay.top(logFrames)).toString();
        System.out.println(line);
        Log.line(line);
        logFrames = 0;
        logNs = logWorst = 0;
    }

    private Quality() {}
}
