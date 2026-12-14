package mc189.loader;

import net.minecraft.launchwrapper.Launch;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Автонастройка качества 1.8.9 (docs/PERF-189.md): мало кадров — дальность, листва, облака, тени и частицы скромнее, есть запас —
 * назад. Верхняя ступень — то, что выбрал игрок: выше не поднимаем. Настройку, которую он поменял сам, больше не трогаем.
 * Раз в 30 с — строка «[fps]» в журнал: кадры и на что они уходят. Выключить: -Dmc189.auto=0 (галочка в jar-лаунчере).
 */
final class Quality {
    static final String CONF = System.getProperty("mc189.auto", "1");
    static final boolean ON = !"0".equals(CONF);
    static final int TOP = 5;
    static final String[] NAMES = {"Минимум", "Низкое", "Среднее", "Обычное", "Высокое", "Как выбрал игрок"};
    static final String[] KEYS = {"renderDistance", "fancyGraphics", "renderClouds", "particles", "entityShadows", "smartAnimations"};
    private static final int[] DIST = {4, 6, 8, 10, 12, 99}, PART = {2, 2, 1, 1, 0, 0};

    /** Значение настройки i на ступени: не лучше, чем у игрока (base). of — есть OptiFine (облака: 0 как графика, 1 быстрые, 2 красивые, 3 нет). */
    static int value(int i, int level, int base, boolean of) {
        if (level >= TOP) return base;
        switch (i) {
            case 0: return Math.min(base, DIST[level]);
            case 1: return level <= 2 ? 0 : base;
            case 2: return of ? (level <= 3 ? 3 : base == 3 ? 3 : 1) : level <= 3 ? 0 : Math.min(base, 1);
            case 3: return Math.max(base, PART[level]);
            case 4: return 0;
            default: return 1; // анимировать только те текстуры, что видно
        }
    }

    // ---------- правило (без игры) ----------

    static final class Rule {
        final double down, up;
        int level, ceiling = TOP, bad, good;
        long born = -1, raisedAt = -1;

        Rule(double down, double up, int level) {
            this.down = down;
            this.up = up;
            this.level = level;
        }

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
            // упёрлись в предел — запаса не видно: пробуем, если кадры ровные
            boolean spare = fps >= up || cap < up && fps >= cap * 0.97;
            good = age > 60000 && level < ceiling && spare && low >= target * 0.7 ? good + 1 : 0;
            if (good < 3) return level;
            good = 0;
            raisedAt = ms;
            return ++level;
        }
    }

    // ---------- кадры ----------

    private static final long EVERY = 10_000_000_000L, LOG = 30_000_000_000L;
    private static long[] ns = new long[4096];
    private static int frames, logFrames;
    private static long sum, quietTill, logNs, logWorst, checkAt;
    private static boolean broken, usable;

    private static Rule rule;
    private static Object options, mc;
    private static Field[] fields;
    private static Field fClouds, fMax, fVsync, fScreen;
    private static boolean optifine;
    private static File file;
    private static final int[] base = new int[KEYS.length], set = new int[KEYS.length];
    private static final Set<String> own = new TreeSet<String>();

    private static void quiet(long now, long sec) {
        quietTill = Math.max(quietTill, now + sec * 1_000_000_000L);
        frames = 0;
        sum = 0;
    }

    /** Каждый кадр 1.8.9 (Perf.beforeSwap): ft — сколько он длился. */
    static void frame(long now, long ft) {
        if (broken) return;
        try {
            if (now >= checkAt) {
                checkAt = now + 250_000_000L;
                usable = playing();
                if (!usable) quiet(now, 2);
            }
            if (!usable || now < quietTill) return;
            if (frames == ns.length) ns = Arrays.copyOf(ns, frames * 2);
            ns[frames++] = ft;
            sum += ft;
            logFrames++;
            logNs += ft;
            logWorst = Math.max(logWorst, ft);
            if (logNs >= LOG) log();
            if (sum < EVERY || frames < 10 || !ON || AutoBench.on() || Perf.benching) return;
            if (rule == null) begin();
            double cap = fMax.getInt(options);
            if (cap >= 260) cap = 1e9;
            if (fVsync.getBoolean(options)) cap = Math.min(cap, Math.max(30, org.lwjgl.opengl.Display.getDesktopDisplayMode().getFrequency()));
            double fps = frames * 1e9 / sum, low = low(ns, frames);
            int was = rule.level, to = rule.next(fps, low, cap, now / 1_000_000);
            frames = 0;
            sum = 0;
            if (to == was) return;
            System.out.println(String.format(Locale.ROOT, "[auto189] fps %.0f, худший 1%% %.0f: «%s» → «%s»", fps, low, NAMES[was], NAMES[to]));
            if (apply(to)) Notices.add("info", "Автонастройка", to < was ? "Качество ниже, чтобы не тормозило: «" + NAMES[to] + "»" : "Есть запас, качество выше: «" + NAMES[to] + "»");
            quiet(now, 8); // мир перестраивается
        } catch (Throwable t) {
            broken = true; // игра важнее
            System.err.println("[auto189] выключена: " + t);
        }
    }

    /** Кадрам можно верить: мир на экране, окно в фокусе, рядом не грузится 26.3, карта не подменяет настройки. */
    private static boolean playing() throws Exception {
        if (Tall.fMcInst == null || Tall.mcWorld() == null || !org.lwjgl.opengl.Display.isActive() || Arena.on || Dual.heavy()) return false;
        mc = Tall.fMcInst.get(null);
        if (fScreen == null) fScreen = field(mc.getClass(), "m");
        return fScreen.get(mc) == null;
    }

    static double low(long[] a, int n) {
        long[] s = Arrays.copyOf(a, n);
        Arrays.sort(s);
        int k = Math.max(1, n / 100);
        long t = 0;
        for (int i = n - k; i < n; i++) t += s[i];
        return k * 1e9 / t;
    }

    private static void log() throws Exception {
        if (fields == null) bind(field(mc.getClass(), "t").get(mc));
        StringBuilder s = new StringBuilder(String.format(Locale.ROOT, "[fps] 1.8.9: %.0f, кадр %.1f мс, самый долгий %.0f, окно %dx%d;", logFrames * 1e9 / logNs,
                logNs / 1e6 / logFrames, logWorst / 1e6, org.lwjgl.opengl.Display.getWidth(), org.lwjgl.opengl.Display.getHeight()));
        for (int i = 0; i < KEYS.length; i++) if (fields[i] != null) s.append(' ').append(KEYS[i]).append('=').append(get(i));
        System.out.println(s.append("; мс: ").append(Perf.top(logFrames)));
        logFrames = 0;
        logNs = logWorst = 0;
    }

    // ---------- настройки игры: avh ----------

    static Field field(Class<?> c, String n) throws Exception {
        Field f = c.getDeclaredField(n);
        f.setAccessible(true);
        return f;
    }

    /** c дальность, i красивая графика, h облака (0 нет, 1 быстрые, 2 красивые), aM частицы (0 все … 2 минимум), W тени, g предел кадров, t синхронизация. */
    static void bind(Object gs) throws Exception {
        Class<?> c = gs.getClass();
        options = gs;
        Field of = null, smart = null;
        try {
            of = field(c, "ofClouds");
            smart = field(c, "ofSmartAnimations");
        } catch (NoSuchFieldException noOptiFine) { /* обычные облака */
        }
        optifine = of != null;
        fClouds = field(c, "h");
        fMax = field(c, "g");
        fVsync = field(c, "t");
        fields = new Field[] {field(c, "c"), field(c, "i"), optifine ? of : fClouds, field(c, "aM"), field(c, "W"), smart};
    }

    static int get(int i) throws Exception {
        Field f = fields[i];
        return f == null ? 1 : f.getType() == boolean.class ? f.getBoolean(options) ? 1 : 0 : f.getInt(options);
    }

    private static void put(int i, int v) throws Exception {
        Field f = fields[i];
        if (f == null) return;
        if (f.getType() == boolean.class) f.setBoolean(options, v != 0);
        else f.setInt(options, v);
    }

    private static void begin() throws Exception {
        bind(field(mc.getClass(), "t").get(mc));
        file = new File(Launch.minecraftHome, ".cadance-auto");
        int level = load();
        double down = 60, up = 110;
        if (CONF.contains(":")) {
            down = Double.parseDouble(CONF.substring(0, CONF.indexOf(':')));
            up = Double.parseDouble(CONF.substring(CONF.indexOf(':') + 1));
        }
        rule = new Rule(down, up, level);
        System.out.println("[auto189] качество «" + NAMES[level] + "»" + (own.isEmpty() ? "" : ", выбрано игроком и не меняется: " + own));
        apply(level);
    }

    /** Поставить ступень; то, что отличается от поставленного нами, изменил игрок. true — что-то поменялось. */
    private static boolean apply(int level) throws Exception {
        boolean rebuild = false, changed = false;
        for (int i = 0; i < KEYS.length; i++) {
            int cur = get(i);
            if (cur != set[i]) {
                base[i] = cur;
                if (own.add(KEYS[i])) System.out.println("[auto189] " + KEYS[i] + " изменил игрок — больше не трогаю");
            }
            int v = own.contains(KEYS[i]) ? cur : value(i, level, base[i], optifine);
            if (v != cur) {
                put(i, v);
                changed = true;
                rebuild |= i == 1;
            }
            set[i] = v;
        }
        if (changed) {
            if (optifine) { // «как графика» и свои значения облаков → поле, по которому рисует игра
                Method m = options.getClass().getDeclaredMethod("updateRenderClouds");
                m.setAccessible(true);
                m.invoke(options);
            }
            if (mc != null) {
                options.getClass().getMethod("b").invoke(options); // saveOptions: на диск и дальность — серверу
                if (rebuild) { // листва зашита в чанки; при новой дальности игра перестраивает сама
                    Object rg = field(mc.getClass(), "g").get(mc);
                    rg.getClass().getMethod("a").invoke(rg);
                }
            }
        }
        if (file != null) save(level);
        return changed;
    }

    // ---------- память между запусками: game/.cadance-auto ----------

    private static int load() throws Exception {
        int level = TOP;
        for (int i = 0; i < KEYS.length; i++) base[i] = set[i] = get(i);
        if (!file.isFile()) return level;
        try {
            Map<String, String> m = new LinkedHashMap<String, String>();
            for (String l : Files.readAllLines(file.toPath(), Charset.forName("UTF-8"))) {
                int e = l.indexOf('=');
                if (e > 0) m.put(l.substring(0, e), l.substring(e + 1).trim());
            }
            level = Math.max(0, Math.min(TOP, Integer.parseInt(m.get("level"))));
            for (String s : m.get("own").split(",")) if (!s.isEmpty()) own.add(s);
            for (int i = 0; i < KEYS.length; i++) {
                base[i] = Integer.parseInt(m.get("base." + KEYS[i]));
                set[i] = Integer.parseInt(m.get("set." + KEYS[i]));
            }
        } catch (RuntimeException e) {
            System.err.println("[auto189] " + file + ": " + e);
            own.clear();
            for (int i = 0; i < KEYS.length; i++) base[i] = set[i] = get(i);
            return TOP;
        }
        return level;
    }

    private static void save(int level) {
        StringBuilder s = new StringBuilder("level=" + level + "\nown=");
        for (String o : own) s.append(o).append(',');
        for (int i = 0; i < KEYS.length; i++) s.append("\nbase.").append(KEYS[i]).append('=').append(base[i]).append("\nset.").append(KEYS[i]).append('=').append(set[i]);
        try {
            Files.write(file.toPath(), s.append('\n').toString().getBytes(Charset.forName("UTF-8")));
        } catch (java.io.IOException e) {
            System.err.println("[auto189] " + file + ": " + e);
        }
    }

    // ---------- проверка без игры (--mc189-verify) ----------

    static boolean verify(ClassLoader cl) {
        StringBuilder s = new StringBuilder();
        boolean ok = true;
        try {
            // слабый ПК: FPS растёт, чем ниже ступень, — остановиться там, где хватает, и не скакать
            double[] weak = {95, 78, 64, 52, 45, 35};
            Rule r = new Rule(60, 110, TOP);
            int moves = 0;
            for (int i = 0; i < 200; i++) {
                int was = r.level;
                if (r.next(weak[was], weak[was] * 0.8, 1e9, i * 10000L) != was) moves++;
            }
            ok &= r.level == 2 && moves <= 3;
            s.append("слабый ПК → «").append(NAMES[r.level]).append("» за ").append(moves).append(" шага");
            // сильный — ни шагу
            r = new Rule(60, 110, TOP);
            for (int i = 0; i < 50; i++) r.next(400, 200, 1e9, i * 10000L);
            ok &= r.level == TOP;
            // 60 Гц с синхронизацией: 60 кадров — это хорошо
            r = new Rule(60, 110, TOP);
            for (int i = 0; i < 50; i++) r.next(59.8, 55, 60, i * 10000L);
            ok &= r.level == TOP;
            // временная просадка: потом — обратно к выбору игрока
            r = new Rule(60, 110, TOP);
            for (int i = 0; i < 4; i++) r.next(40, 30, 1e9, 40000 + i * 10000L);
            int low = r.level;
            for (int i = 4; i < 80; i++) r.next(200, 150, 1e9, 40000 + i * 10000L);
            ok &= low < TOP && r.level == TOP;
            // настоящие настройки игры: вниз до минимума, назад — всё как было; тронутое игроком не меняется
            Object gs = Class.forName("avh", true, cl).getConstructor().newInstance();
            Object keepO = options;
            bind(gs);
            mc = null;
            file = null;
            put(0, 16);
            put(1, 1);
            int[] was = new int[KEYS.length];
            for (int i = 0; i < KEYS.length; i++) base[i] = set[i] = was[i] = get(i);
            apply(0);
            boolean down = get(0) == 4 && get(1) == 0 && get(3) == 2 && get(4) == 0 && fClouds.getInt(gs) == 0;
            apply(TOP);
            boolean back = true;
            for (int i = 0; i < KEYS.length; i++) back &= get(i) == was[i];
            put(0, 14); // игрок
            apply(1);
            boolean mine = get(0) == 14 && own.contains("renderDistance") && get(1) == 0;
            ok &= down && back && mine;
            s.append("; настройки игры: вниз ").append(down).append(", назад ").append(back).append(", выбор игрока цел ").append(mine).append(", OptiFine ").append(optifine);
            own.clear();
            fields = null;
            options = keepO;
        } catch (Throwable t) {
            ok = false;
            s.append(' ').append(t);
            t.printStackTrace();
        }
        System.out.println("VERIFY: автонастройка 1.8.9: " + s + (ok ? " — верно" : " — НЕВЕРНО"));
        return ok;
    }

    private Quality() {}
}
