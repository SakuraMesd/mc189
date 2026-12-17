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
    private Method clear;
    /** HokaText — для проверки */
    Class<?> text;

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
        // первые минуты — настоящий FPS в журнал: видно, что дало
        long[] f = {0, 0, 0}; // кадров, с какого мига, сколько раз написали
        k.world((w, h, pt) -> {
            long now = System.nanoTime();
            if (f[2] >= 8) return;
            if (f[0]++ == 0) f[1] = now;
            else if (now - f[1] > 20_000_000_000L) {
                k.log("кадров в секунду: " + Math.round((f[0] - 1) * 1e9 / (now - f[1])));
                f[0] = 0;
                f[2]++;
            }
        });
        part(k, "видео", () -> {
            clips = new Clips();
            k.before("mc189/loader/Holo", "frame", "(Lmc189/loader/Holo$Video;FZ)I", (self, a) -> clips.frame(a[0], (Float) a[1], (Boolean) a[2]));
        });
        part(k, "HUD", () -> {
            hud = new Hud();
            k.before("mc189/loader/Canvas", "drawHud", "(Ljava/lang/Object;DDDLjava/util/Map;)V", (self, a) -> hud.at(self, a));
        });
        part(k, "надписи", () -> {
            Class<?> t = text = k.game("HokaText");
            t.getMethod("init").invoke(null);
            Method draw = t.getMethod("draw", Object.class, String.class, float.class, float.class, int.class, boolean.class), tick = t.getMethod("tick");
            clear = t.getMethod("clear");
            java.lang.invoke.MethodHandle h = java.lang.invoke.MethodHandles.lookup().unreflect(draw);
            k.before("avn", "a", "(Ljava/lang/String;FFIZ)I", (self, a) -> {
                Integer r = (Integer) h.invokeExact(self, (String) a[0], (float) (Float) a[1], (float) (Float) a[2], (int) (Integer) a[3], (boolean) (Boolean) a[4]);
                return r == null ? Kit.GO : r;
            });
            part(k, "таблички", () -> {
                Class<?> g = Class.forName("Mc189Sign", true, t.getClassLoader());
                t.getMethod("signsInit", Class.class).invoke(null, g);
                java.lang.invoke.MethodHandle s = java.lang.invoke.MethodHandles.lookup().unreflect(t.getMethod("signs", double[].class));
                k.before("Mc189Sign", "render", "([D)V", (self, a) -> (boolean) s.invokeExact((double[]) a[0]) ? null : Kit.GO);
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
            if (clear != null) clear.invoke(null);
        } catch (ReflectiveOperationException ignored) { // списки уйдут вместе с игрой
        }
    }
}
