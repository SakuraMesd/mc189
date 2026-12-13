package mc189.dual.lw3;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Locale;

/**
 * Прогон замера без человека (docs/PILOT.md), только с -Dmc189.pilot="settle=20,still=90,turn=60": игрок стоит на месте,
 * взгляд задан — сперва неподвижный, потом ровный круг. Итог — строки [pilot] в журнале, снимок экрана, выход из игры.
 * Управляет взглядом игры изнутри, мышь и клавиатура ПК не участвуют.
 */
final class Bench {
    static final String CONF = System.getProperty("mc189.pilot");
    static final boolean ON = CONF != null;
    private static final String[] NAMES = {"прогрев", "стою", "круг"};
    private final long[] len = {sec("settle", 20), sec("still", 90), sec("turn", 60)};

    private int phase = -1, frames;
    private long phaseAt, last, inputAt, doneAt;
    private float yaw0;
    private long[] ns = new long[1 << 16];
    private boolean early, finished;

    static long sec(String k, long def) {
        if (CONF != null) for (String s : CONF.split(",")) if (s.startsWith(k + "=")) return Long.parseLong(s.substring(k.length() + 1));
        return def;
    }

    /** Показан кадр. */
    void frame(long now) {
        if (phase < 0 || finished) return;
        if (last != 0) {
            if (frames == ns.length) ns = Arrays.copyOf(ns, frames * 2);
            ns[frames++] = now - last;
        }
        last = now;
    }

    private static Object call(Object o, String m) throws Exception {
        return o.getClass().getMethod(m).invoke(o);
    }

    private static void set(Object o, String m, float v) throws Exception {
        o.getClass().getMethod(m, float.class).invoke(o, v);
    }

    /** Как только игра создана: без фокуса не ставить паузу (окно могло открыться под другим). */
    void early(Object mc) throws Exception {
        if (early) return;
        Object opt = mc.getClass().getField("options").get(mc);
        if (opt == null) return;
        early = true;
        opt.getClass().getField("pauseOnLostFocus").setBoolean(opt, false);
    }

    /** Мир на экране, каждый кадр. true — прогон закончен, пора выходить. */
    boolean tick(Object mc, Object gui, Object player, Object level, Object screen, long now) throws Exception {
        if (finished) return now - doneAt > 2500; // снимок экрана пишется в фоне
        if ((Boolean) call(player, "isDeadOrDying")) {
            if (now - inputAt > 1000) {
                inputAt = now;
                System.out.println("[pilot] игрок погиб — возрождаю (место другое, замер сравнивать нельзя)");
                call(player, "respawn");
            }
            return false;
        }
        if (screen != null) gui.getClass().getMethod("setScreen", Class.forName("net.minecraft.client.gui.screens.Screen", false, mc.getClass().getClassLoader())).invoke(gui, (Object) null);
        if (phase < 0) {
            yaw0 = 0;
            start(0, now);
            System.out.println(String.format(Locale.ROOT, "[pilot] в режиме: место %.1f %.1f %.1f, существ %s", (Double) call(player, "getX"), (Double) call(player, "getY"), (Double) call(player, "getZ"), call(level, "getEntityCount")));
        }
        long t = now - phaseAt;
        if (t >= len[phase] * 1000) {
            System.out.println(result(NAMES[phase], Arrays.copyOf(ns, frames)) + ", существ " + call(level, "getEntityCount"));
            if (phase + 1 == len.length) {
                finished = true;
                doneAt = now;
                Class<?> s = Class.forName("net.minecraft.client.Screenshot", true, mc.getClass().getClassLoader());
                for (Method m : s.getMethods()) if (m.getName().equals("grab") && m.getParameterCount() == 2) m.invoke(null, mc, false);
                return false;
            }
            start(phase + 1, now);
            t = 0;
        }
        float yaw = phase == 2 ? yaw0 + t * 360f / 30000f : yaw0; // круг за 30 секунд
        set(player, "setYRot", yaw);
        set(player, "setXRot", 5);
        player.getClass().getField("yRotO").setFloat(player, yaw);
        player.getClass().getField("xRotO").setFloat(player, 5);
        return false;
    }

    /** Раз в 5 секунд 26.3 надо напомнить, что игрок не ушёл (без ввода она снижает кадры). */
    boolean needInput(long now) {
        if (now - inputAt < 5000) return false;
        inputAt = now;
        return true;
    }

    private void start(int p, long now) {
        phase = p;
        phaseAt = now;
        frames = 0;
        last = 0;
    }

    /** «[pilot] итог стою: fps 48.2, худший 1% 30.1, …». Худший 1% — средняя частота по самым долгим кадрам. */
    static String result(String name, long[] ns) {
        if (ns.length == 0) return "[pilot] итог " + name + ": кадров нет";
        long sum = 0;
        int slow = 0;
        for (long n : ns) {
            sum += n;
            if (n > 33_000_000L) slow++;
        }
        long[] s = ns.clone();
        Arrays.sort(s);
        int k = Math.max(1, s.length / 100);
        long bad = 0;
        for (int i = s.length - k; i < s.length; i++) bad += s[i];
        return String.format(Locale.ROOT, "[pilot] итог %s: fps %.1f, худший 1%% %.1f, обычный кадр %.1f мс, самый долгий %.0f мс, дольше 33 мс: %d из %d",
                name, s.length * 1e9 / sum, k * 1e9 / bad, s[s.length / 2] / 1e6, s[s.length - 1] / 1e6, slow, s.length);
    }
}
