package ink.hoka.speed;

import mc189.loader.ClientModule;
import mc189.loader.Kit;

import java.lang.reflect.Method;

/**
 * Ускорение кадра (docs/PERF-189.md «Модуль speed»), вид не меняется: надписи и HUD — готовыми списками, видео на голограммах распаковывает
 * отдельный поток. Каждая часть сама по себе: не завелась — остальные работают, а эту рисует игра, как раньше.
 * Выключить у себя: -Dmc189.speed=0.
 */
public final class Speed implements ClientModule {
    private Hud hud;
    private Clips clips;
    private Method clear, thaw;
    private java.lang.reflect.Field same;
    private boolean on = true;
    /** HokaText — для проверки */
    Class<?> text;

    private int count() {
        try {
            return same.getInt(null);
        } catch (IllegalAccessException e) {
            return -1;
        }
    }

    private interface Part {
        void on() throws Exception;
    }

    private void part(Kit k, String name, Part p) {
        try {
            p.on();
        } catch (Throwable e) {
            k.log(name + " — без ускорения: " + e);
        }
    }

    @Override
    public void enable(Kit k) throws Exception {
        if (!k.canHook() || "0".equals(System.getProperty("mc189.speed"))) {
            k.log("выключено" + (k.canHook() ? "" : ": нужен лаунчер выпуска 42"));
            return;
        }
        // первая минута — сравнение в журнал: по 3 секунды с ускорением и без, на том же виде
        long[] f = {0, 0}, n = {0, 0}, d = {0, 0}; // начало, прошлый кадр; кадров и времени: без, с
        k.world((w, h, pt) -> {
            if (f[0] < 0) return;
            long now = System.nanoTime();
            if (f[0] == 0) f[0] = now;
            long at = (now - f[0]) / 1_000_000;
            int i = (int) (at / 3000 % 2);
            if (at % 3000 > 400 && now - f[1] < 100_000_000) { // сразу после смены — не в счёт
                n[i]++;
                d[i] += now - f[1];
            }
            f[1] = now;
            on = i == 1;
            if (at > 60_000) {
                on = true;
                f[0] = -1;
                k.log("кадров в секунду: без ускорения " + Math.round(n[0] * 1e9 / Math.max(1, d[0])) + ", с ним " + Math.round(n[1] * 1e9 / Math.max(1, d[1])) + (same == null ? "" : "; заморожено " + count()));
            }
        });
        part(k, "стойки и головы", () -> {
            Class<?> z = k.game("HokaFreeze");
            java.lang.invoke.MethodHandles.Lookup l = java.lang.invoke.MethodHandles.lookup();
            java.lang.invoke.MethodHandle stand = l.unreflect(z.getMethod("stand", Object.class, Object.class, double.class, double.class, double.class, float.class, float.class));
            java.lang.invoke.MethodHandle skull = l.unreflect(z.getMethod("skull", Object.class, Object.class, double.class, double.class, double.class, float.class, int.class));
            Method tick = z.getMethod("tick", boolean.class);
            thaw = z.getMethod("clear");
            same = z.getField("same");
            k.before("bjl", "a", "(Lpr;DDDFF)V", (self, a) -> on && (boolean) stand.invokeExact(self, a[0], (double) (Double) a[1], (double) (Double) a[2], (double) (Double) a[3], (float) (Float) a[4], (float) (Float) a[5]) ? null : Kit.GO);
            k.before("bhk", "a", "(Lalo;DDDFI)V", (self, a) -> on && (boolean) skull.invokeExact(self, a[0], (double) (Double) a[1], (double) (Double) a[2], (double) (Double) a[3], (float) (Float) a[4], (int) (Integer) a[5]) ? null : Kit.GO);
            k.every(() -> {
                try {
                    tick.invoke(null, k.current() != null);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e.getCause() == null ? e : e.getCause());
                }
            });
        });
        part(k, "видео", () -> {
            clips = new Clips();
            k.before("mc189/loader/Holo", "frame", "(Lmc189/loader/Holo$Video;FZ)I", (self, a) -> on ? clips.frame(a[0], (Float) a[1], (Boolean) a[2]) : Kit.GO);
        });
        part(k, "HUD", () -> {
            hud = new Hud();
            k.before("mc189/loader/Canvas", "drawHud", "(Ljava/lang/Object;DDDLjava/util/Map;)V", (self, a) -> on ? hud.at(self, a) : Kit.GO);
        });
        part(k, "надписи", () -> {
            Class<?> t = text = k.game("HokaText");
            t.getMethod("init").invoke(null);
            Method draw = t.getMethod("draw", Object.class, String.class, float.class, float.class, int.class, boolean.class), tick = t.getMethod("tick");
            clear = t.getMethod("clear");
            java.lang.invoke.MethodHandle h = java.lang.invoke.MethodHandles.lookup().unreflect(draw);
            k.before("avn", "a", "(Ljava/lang/String;FFIZ)I", (self, a) -> {
                if (!on) return Kit.GO;
                Integer r = (Integer) h.invokeExact(self, (String) a[0], (float) (Float) a[1], (float) (Float) a[2], (int) (Integer) a[3], (boolean) (Boolean) a[4]);
                return r == null ? Kit.GO : r;
            });
            part(k, "таблички", () -> {
                Class<?> g = Class.forName("Mc189Sign", true, t.getClassLoader());
                t.getMethod("signsInit", Class.class).invoke(null, g);
                java.lang.invoke.MethodHandle s = java.lang.invoke.MethodHandles.lookup().unreflect(t.getMethod("signs", double[].class));
                k.before("Mc189Sign", "render", "([D)V", (self, a) -> on && (boolean) s.invokeExact((double[]) a[0]) ? null : Kit.GO);
            });
            k.every(() -> {
                try {
                    tick.invoke(null);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e.getCause() == null ? e : e.getCause());
                }
            });
        });
    }

    @Override
    public void disable() {
        if (clips != null) clips.stop();
        if (hud != null) hud.clear();
        try {
            if (thaw != null) thaw.invoke(null);
            if (clear != null) clear.invoke(null);
        } catch (ReflectiveOperationException ignored) { // списки уйдут вместе с игрой
        }
    }
}
