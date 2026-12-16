package mc189.loader;

import mc189.api.Mod;
import java.util.ArrayList;
import java.util.List;

/** Сюда ведут вызовы, вшитые в код Minecraft (HookTransformer). */
public final class Hooks {
    /** Mac + Java новее 8: растягиваемость окна не трогаем (иначе AppKit роняет игру), см. HookTransformer.patchResizable. */
    static final boolean SKIP_RESIZABLE;

    static {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        String v = System.getProperty("java.specification.version", "1.8");
        SKIP_RESIZABLE = (os.contains("mac") || os.contains("darwin")) && !v.startsWith("1.");
    }

    public static void setResizable(boolean b) {
        if (SKIP_RESIZABLE) return;
        org.lwjgl.opengl.Display.setResizable(b);
    }

    static final List<Mod> MODS = new ArrayList<Mod>();
    private static boolean started;

    public static void gameStarted() {
        if (started) return;
        started = true;
        System.out.println("[loader] игра запущена, модов: " + MODS.size());
        Join.boot("игра запущена (конец startGame)");
        Tall.init();
        Splash.started();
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
