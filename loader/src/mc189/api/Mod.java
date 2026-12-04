package mc189.api;

/**
 * Точка входа мода. Класс указывается в mod.json полем "entry".
 * Все методы необязательные.
 */
public interface Mod {
    /** До запуска игры: классы Minecraft ещё не загружены. */
    default void onPreLaunch() {}

    /** Игра запущена: окно, OpenGL и ресурсы готовы (конец Minecraft.startGame). */
    default void onGameStarted() {}
}
