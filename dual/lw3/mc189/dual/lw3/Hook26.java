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
        return SDLVideo.SDL_GL_MakeCurrent(h() == null ? win : h().win, ctx);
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

    /** SDL_PollEvent игры: заметить закрытие окна (нужно и 1.8.9). */
    public static boolean poll(SDL_Event e) {
        boolean r = org.lwjgl.sdl.SDLEvents.SDL_PollEvent(e);
        if (r && h() != null && (e.type() == org.lwjgl.sdl.SDLEvents.SDL_EVENT_QUIT || e.type() == org.lwjgl.sdl.SDLEvents.SDL_EVENT_WINDOW_CLOSE_REQUESTED)) h().closeRequested();
        return r;
    }

    public static void polled() {
        if (h() != null) h().polled();
    }

    public static String host(String host, int port) {
        return h() == null ? host : h().handshakeHost(host, port);
    }

    private Hook26() {}
}
