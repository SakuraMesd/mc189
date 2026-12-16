package ink.hoka.stands;

import mc189.loader.Kit;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.net.URLClassLoader;

/** Мост к HokaStand: классы игры видны только из её загрузчика, модуль же грузится поверх загрузчика лаунчера. */
final class Game {
    private final Kit kit;
    private URLClassLoader loader;
    private Class<?> game;
    private boolean warned;

    Game(Kit kit) {
        this.kit = kit;
        try {
            URL jar = Game.class.getProtectionDomain().getCodeSource().getLocation();
            ClassLoader mc = net.minecraft.launchwrapper.Launch.classLoader;
            loader = new URLClassLoader(new URL[] {jar}, mc != null ? mc : Kit.class.getClassLoader());
            game = Class.forName("HokaStand", true, loader);
            game.getMethod("install").invoke(null);
        } catch (Throwable t) {
            fail("предметы стоек — обычные", t);
        }
    }

    private void fail(String what, Throwable t) {
        if (!warned) kit.log(what + ": " + (t instanceof InvocationTargetException ? t.getCause() : t));
        warned = true;
    }

    /** Значки голов; масштаб окна — как у kit.drawItems. */
    void heads(String[] hashes, double[] xy, double size) {
        if (hashes.length == 0 || game == null) return;
        try {
            Field f = Kit.class.getDeclaredField("testRender");
            f.setAccessible(true);
            game.getMethod("heads", Object.class, String[].class, double[].class, double.class).invoke(null, f.get(null), hashes, xy, size);
        } catch (Throwable t) {
            fail("головы не нарисовать", t);
        }
        kit.drawItems(new double[] {-1, 0, -1, 0, 0, 0}, size); // ничего не рисует — приводит кэш состояний в порядок
    }

    void close() {
        try {
            if (game != null) game.getMethod("remove").invoke(null);
            if (loader != null) loader.close();
        } catch (Exception e) {
            fail("выгрузка", e);
        }
    }
}
