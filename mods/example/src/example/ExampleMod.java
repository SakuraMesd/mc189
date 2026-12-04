package example;

import mc189.api.Loader;
import mc189.api.Mod;
import org.lwjgl.opengl.Display;

/** Пример: пишет в лог и меняет заголовок окна, когда игра запустилась. */
public class ExampleMod implements Mod {
    @Override
    public void onPreLaunch() {
        System.out.println("[example] до запуска игры, загрузчик " + Loader.VERSION);
    }

    @Override
    public void onGameStarted() {
        Display.setTitle("Minecraft 1.8.9 · mc189-loader " + Loader.VERSION + " · модов: " + Loader.mods().size());
        System.out.println("[example] игра запущена, Java " + System.getProperty("java.version"));
    }
}
