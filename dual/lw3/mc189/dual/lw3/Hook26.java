package mc189.dual.lw3;

import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Event;

/**
 * Сюда зовёт мод honoka-dual (Mixin в 26.3, Fabric): окно и контексты у игры — наши, закрыть их нельзя, вместо выхода —
 * сон, в рукопожатие — пропуск. Вне режима (HostImpl нет) — как было бы без нас.
 */
public final class Hook26 {
    private static HostImpl h() {
        return HostImpl.self;
    }

    public static long createWindow(CharSequence title, int w, int h, long flags) {
        return h() == null ? SDLVideo.SDL_CreateWindow(title, w, h, flags) : h().win;
    }

    public static long createContext(long win) {
        return h() == null ? SDLVideo.SDL_GL_CreateContext(win) : h().createContext(win);
    }

    public static boolean makeCurrent(long win, long ctx) {
        return SDLVideo.SDL_GL_MakeCurrent(h() == null ? win : h().surface(), ctx);
    }

    public static boolean swap(long win) {
        return h() == null ? SDLVideo.SDL_GL_SwapWindow(win) : h().swapNew();
    }

    public static void destroyWindow(long win) {
        if (h() == null) SDLVideo.SDL_DestroyWindow(win);
    }

    public static boolean destroyContext(long ctx) {
        return h() == null ? SDLVideo.SDL_GL_DestroyContext(ctx) : true;
    }

    /** SDL_GL_LoadLibrary: в режиме библиотека уже загружена (окно с OpenGL) — да. */
    public static boolean loadLibrary(CharSequence path) {
        return h() != null || SDLVideo.SDL_GL_LoadLibrary(path);
    }

    /** Окно для Vulkan: в режиме нельзя (было бы второе окно) — пусть игра остаётся на OpenGL. */
    public static long vulkanWindow(CharSequence title, int w, int h, long flags) {
        if (h() == null) return SDLVideo.SDL_CreateWindow(title, w, h, flags);
        System.err.println("[dual] 26.3 хотела Vulkan в отдельном окне — запрещено, только OpenGL");
        return 0;
    }

    public static void unloadLibrary() {
        if (h() == null) SDLVideo.SDL_GL_UnloadLibrary();
    }

    public static void quit() {
        if (h() == null) org.lwjgl.sdl.SDLInit.SDL_Quit();
    }

    /** Minecraft.exitWorldAndClose: true — не закрываться (сон до следующего входа в режим). */
    public static boolean suspend(Object minecraft) {
        return h() != null && h().suspend(minecraft);
    }

    /** Сторож выключения после выхода из Main: в режиме не нужен (процесс живёт дальше). */
    public static boolean skipWatchdog() {
        return h() != null;
    }

    /** 26.3 грузится заранее, в окне — 1.8.9: окно, мышь, ввод текста не трогать. */
    public static boolean preloading() {
        return h() != null && h().preloading;
    }

    public static boolean swapInterval(int i) {
        return h() == null ? SDLVideo.SDL_GL_SetSwapInterval(i) : h().swapInterval(i);
    }

    /** SDL_PollEvent игры: заметить закрытие окна (нужно и 1.8.9). */
    public static boolean poll(SDL_Event e) {
        if (preloading()) return false; // события — 1.8.9
        boolean r = org.lwjgl.sdl.SDLEvents.SDL_PollEvent(e);
        if (r && h() != null && (e.type() == org.lwjgl.sdl.SDLEvents.SDL_EVENT_QUIT || e.type() == org.lwjgl.sdl.SDLEvents.SDL_EVENT_WINDOW_CLOSE_REQUESTED)) h().closeRequested();
        return r;
    }

    public static void polled() {
        if (h() != null) h().polled();
    }

    /** Адрес нашего сервера режима; null — сервер чужой, пусть игра ищет сама. */
    public static java.net.InetSocketAddress address(String host, int port) {
        return h() == null ? null : h().address(host, port);
    }

    public static String host(String host, int port) {
        return h() == null ? host : h().handshakeHost(host, port);
    }

    /** Модули режима (docs/MODULES26.md): докачиваются — что показать игроку, null — готово. Мир пока не показываем. */
    private static volatile String modules;

    public static void modules(String busy) {
        modules = busy;
    }

    static String modules() {
        return modules;
    }

    /** Куда из лобби 1.8.9 после выхода отсюда: «server cham» (модуль menu). Выполнит загрузчик 1.8.9 (Dual.pump). */
    public static void after(String command) {
        mc189.dual.Switch.after(command);
    }

    private Hook26() {}
}
