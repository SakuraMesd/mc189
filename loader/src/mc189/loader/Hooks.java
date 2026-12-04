package mc189.loader;

import mc189.api.Mod;
import java.util.ArrayList;
import java.util.List;

/** Сюда ведут вызовы, вшитые в код Minecraft (HookTransformer). */
public final class Hooks {
    static final List<Mod> MODS = new ArrayList<Mod>();
    private static boolean started;

    public static void gameStarted() {
        if (started) return;
        started = true;
        System.out.println("[loader] игра запущена, модов: " + MODS.size());
        Tall.init();
        for (Mod m : MODS) {
            try { m.onGameStarted(); } catch (Throwable t) { t.printStackTrace(); }
        }
    }

    static void preLaunch() {
        for (Mod m : MODS) {
            try { m.onPreLaunch(); } catch (Throwable t) { t.printStackTrace(); }
        }
    }

    private Hooks() {}
}
