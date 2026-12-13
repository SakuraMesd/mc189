package mc189.dual.lw3;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Автонастройка качества 26.3 (docs/DUAL.md «Автонастройка»): раз в 10 с смотрит FPS и ставит одну из шести ступеней.
 * Мало кадров — ступень ниже, большой запас — выше. Настройку, которую игрок поменял сам, больше не трогает.
 * Включает лаунчер (пока jar): -Dmc189.auto=1 (или свои пороги: -Dmc189.auto=60:150 — ниже первого хуже, выше второго лучше).
 */
final class Auto {
    static final String CONF = System.getProperty("mc189.auto", "0");
    static final boolean ON = !"0".equals(CONF);

    static final String[] NAMES = {"Минимум", "Низкое", "Среднее", "Обычное", "Высокое", "Максимум"};
    /** настройки сборки (config.zip) — ступень «Обычное» */
    static final int PACK = 3;
    /** методы Options, дающие OptionInstance, и значения по ступеням. Мипмапы не трогаем: их смена перезагружает ресурсы. */
    static final String[] KEYS = {"renderDistance", "entityDistanceScaling", "cloudStatus", "particles", "biomeBlendRadius", "ambientOcclusion", "cutoutLeaves", "entityShadows"};
    static final String[][] VALUES = {
            {"3", "0.5", "OFF", "MINIMAL", "0", "false", "false", "false"},
            {"4", "0.5", "OFF", "MINIMAL", "0", "false", "false", "false"},
            {"5", "0.5", "OFF", "DECREASED", "0", "true", "false", "false"},
            {"6", "0.5", "OFF", "DECREASED", "1", "true", "true", "false"},
            {"6", "0.75", "FAST", "ALL", "2", "true", "true", "true"},
            {"8", "1.0", "FANCY", "ALL", "2", "true", "true", "true"}};

    // ---------- правило (без игры) ----------

    static final class Rule {
        final double down, up;
        int level, ceiling = VALUES.length - 1;
        /** первый показанный мир за этот запуск: первую минуту Java ещё разгоняется */
        long born = -1;
        private long raisedAt = -1;
        private int bad, good;

        Rule(double down, double up, int level) {
            this.down = down;
            this.up = up;
            this.level = level;
        }

        /**
         * Итог промежутка → ступень. fps — показанные кадры, work — сколько успели бы без ожидания показа, low — худший 1%,
         * cap — предел кадров (настройка игрока или частота экрана).
         */
        int next(double fps, double work, double low, double cap, long nowMs) {
            if (born < 0) born = nowMs;
            long age = nowMs - born;
            double target = Math.min(down, cap * 0.9);
            if (fps < target * (age < 60_000 ? 0.67 : 1)) {
                good = 0;
                boolean awful = fps < target * 0.5;
                if (++bad < (awful ? 1 : 2) || level == 0) return level;
                bad = 0;
                // только что подняли — и не потянул: выше в этом запуске не пробовать
                if (raisedAt >= 0 && nowMs - raisedAt < 120_000) ceiling = level - 1;
                level = Math.max(0, level - (awful ? 2 : 1));
                return level;
            }
            bad = 0;
            double need = level < PACK ? up * 0.6 : up; // до обычного качества возвращаемся охотнее
            if (age > 90_000 && level < ceiling && work >= need && low >= target * 0.8) good++;
            else good = 0;
            if (good < 3) return level;
            good = 0;
            raisedAt = nowMs;
            return ++level;
        }
    }

    /** Худший 1% — средняя частота по самым долгим кадрам. */
    static double low(long[] ns, int n) {
        long[] s = Arrays.copyOf(ns, n);
        Arrays.sort(s);
        int k = Math.max(1, n / 100);
        long sum = 0;
        for (int i = n - k; i < n; i++) sum += s[i];
        return k * 1e9 / sum;
    }

    // ---------- кадры ----------

    private static final long EVERY = 10_000_000_000L;
    private long[] ns = new long[4096];
    private int frames;
    private long last, from, swapNs, quietTill;
    private long checkAt;

    /** Кадр показан; swap — сколько ждали показ. */
    void frame(long now, long swap) {
        if (now < quietTill) {
            last = 0;
            return;
        }
        if (last == 0) {
            last = from = now;
            frames = 0;
            swapNs = 0;
            return;
        }
        if (frames == ns.length) ns = Arrays.copyOf(ns, frames * 2);
        ns[frames++] = now - last;
        swapNs += swap;
        last = now;
    }

    /** Мерить нечего (меню, нет фокуса, игра сама снизила кадры): промежуток — заново, после паузы. */
    private void quiet(long now, long sec) {
        quietTill = now + sec * 1_000_000_000L;
        last = 0;
        frames = 0;
    }

    /** Новый вход в режим: мир ещё грузится. */
    void enter() {
        quiet(System.nanoTime(), 15);
    }

    // ---------- игра ----------

    /** null — из папки игры (Minecraft.gameDirectory) */
    private Path file;
    private Rule rule;
    private Object options;
    /** fresh — галочку в лаунчере включили заново: игрок отдал нам все настройки */
    private boolean broken, fresh;
    /** что мы поставили в последний раз; настройки, которые игрок забрал себе */
    private final Map<String, String> set = new LinkedHashMap<>();
    private final Set<String> own = new TreeSet<>();

    Auto(Path file) {
        this.file = file;
    }

    /** Каждый кадр, пока мир на экране. usable — кадрам можно верить; limits — «260 (NONE)»; vsyncHz — частота экрана при синхронизации, иначе 0. */
    void tick(Object mc, Object player, boolean usable, java.util.function.Supplier<String> limits, java.util.function.DoubleSupplier vsyncHz) {
        if (broken) return;
        long now = System.nanoTime();
        if (usable && rule != null && now < checkAt) return; // дважды в секунду довольно
        checkAt = now + 500_000_000L;
        try {
            if (rule == null) begin(mc);
            String limit = usable ? limits.get() : "";
            if (!limit.endsWith("(NONE)")) {
                quiet(now, 2);
                return;
            }
            if (last == 0 || now - from < EVERY || frames < 10) return;
            double cap = Double.parseDouble(limit.substring(0, limit.indexOf(' ')));
            if (cap >= 260) cap = 1e9;
            double hz = vsyncHz.getAsDouble();
            if (hz > 0) cap = Math.min(cap, hz);
            double sec = (last - from) / 1e9, fps = frames / sec, work = frames / Math.max(1e-6, sec - swapNs / 1e9), low = low(ns, frames);
            int was = rule.level, to = rule.next(fps, hz > 0 ? work : fps, low, cap, now / 1_000_000);
            if (to == was) {
                last = 0;
                return;
            }
            System.out.println(String.format(Locale.ROOT, "[auto] fps %.0f, худший 1%% %.0f: качество «%s» → «%s»", fps, low, NAMES[was], NAMES[to]));
            apply(to, true);
            say(mc, player, "Автонастройка: качество «" + NAMES[to] + "»");
            quiet(System.nanoTime(), 8); // мир перестраивается
        } catch (Throwable t) {
            broken = true; // игра важнее: без автонастройки
            System.err.println("[auto] выключена: " + t);
        }
    }

    private Object option(String key) throws Exception {
        return options.getClass().getMethod(key).invoke(options);
    }

    private static Object get(Object o) throws Exception {
        return o.getClass().getMethod("get").invoke(o);
    }

    static String text(Object v) {
        return v instanceof Enum<?> e ? e.name() : String.valueOf(v);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static Object parse(Object like, String s) {
        if (like instanceof Integer) return Integer.valueOf(s);
        if (like instanceof Double) return Double.valueOf(s);
        if (like instanceof Boolean) return Boolean.valueOf(s);
        if (like instanceof Enum e) return Enum.valueOf(e.getDeclaringClass(), s);
        throw new IllegalArgumentException("настройка вида " + like.getClass());
    }

    /** Первый мир за запуск: прошлая ступень и то, что игрок менял без нас. */
    private void begin(Object mc) throws Exception {
        options = mc.getClass().getField("options").get(mc);
        if (file == null) file = ((java.io.File) mc.getClass().getField("gameDirectory").get(mc)).toPath().resolve(".cadance-auto");
        int level = load();
        for (int i = 0; i < KEYS.length; i++) {
            String cur = text(get(option(KEYS[i]))), pack = VALUES[PACK][i];
            // значение сборки — не выбор игрока: новая сборка переписывает options.txt целиком
            if (!fresh && !cur.equals(set.getOrDefault(KEYS[i], pack)) && !cur.equals(pack)) own.add(KEYS[i]);
            set.put(KEYS[i], cur);
        }
        double down = 60, up = 150;
        if (CONF.contains(":")) {
            down = Double.parseDouble(CONF.substring(0, CONF.indexOf(':')));
            up = Double.parseDouble(CONF.substring(CONF.indexOf(':') + 1));
        }
        rule = new Rule(down, up, level);
        System.out.println("[auto] качество «" + NAMES[level] + "»" + (own.isEmpty() ? "" : ", выбрано игроком и не меняется: " + String.join(", ", own)));
        apply(level, false);
    }

    /** strict — посреди игры: всё, что отличается от поставленного нами, изменил игрок. */
    private void apply(int level, boolean strict) throws Exception {
        boolean changed = false;
        for (int i = 0; i < KEYS.length; i++) {
            String k = KEYS[i];
            if (own.contains(k)) continue;
            Object o = option(k), cur = get(o);
            if (strict && !text(cur).equals(set.get(k))) {
                own.add(k);
                System.out.println("[auto] " + k + " изменил игрок — больше не трогаю");
                continue;
            }
            if (!text(cur).equals(VALUES[level][i])) {
                for (Method m : o.getClass().getMethods()) if (m.getName().equals("set") && m.getParameterCount() == 1) m.invoke(o, parse(cur, VALUES[level][i]));
                changed = true;
            }
            set.put(k, text(get(o)));
        }
        if (changed) options.getClass().getMethod("save").invoke(options); // и на диск, и дальность — серверу
        save(level);
    }

    private static void say(Object mc, Object player, String s) throws Exception {
        Class<?> c = Class.forName("net.minecraft.network.chat.Component", false, mc.getClass().getClassLoader());
        player.getClass().getMethod("sendOverlayMessage", c).invoke(player, c.getMethod("literal", String.class).invoke(null, s));
    }

    // ---------- память между запусками: .cadance-auto (лаунчер показывает ступень; «fresh=1» от него — начать заново) ----------

    int load() {
        int level = PACK;
        try {
            if (Files.isRegularFile(file)) for (String l : Files.readAllLines(file)) {
                int e = l.indexOf('=');
                if (e < 0) continue;
                String k = l.substring(0, e), v = l.substring(e + 1).trim();
                if (k.equals("fresh")) fresh = v.equals("1");
                else if (k.equals("level")) level = Math.max(0, Math.min(VALUES.length - 1, Integer.parseInt(v)));
                else if (k.equals("own")) {
                    for (String s : v.split(",")) if (!s.isEmpty()) own.add(s);
                } else if (Arrays.asList(KEYS).contains(k)) set.put(k, v);
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("[auto] " + file + ": " + e);
            level = PACK;
        }
        return level;
    }

    private void save(int level) {
        StringBuilder s = new StringBuilder("level=" + level + "\nown=" + String.join(",", own) + "\n");
        for (Map.Entry<String, String> e : set.entrySet()) s.append(e.getKey()).append('=').append(e.getValue()).append('\n');
        try {
            Files.writeString(file, s);
        } catch (IOException e) {
            System.err.println("[auto] " + file + ": " + e);
        }
    }
}
