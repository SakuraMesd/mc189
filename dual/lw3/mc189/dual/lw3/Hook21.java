package mc189.dual.lw3;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWImage;

/** Сюда попадают вызовы GLFW из 1.21.11 (GameLoader меняет владельца вызова): окно у неё — наше, закрыть или переименовать его нельзя. */
public final class Hook21 {
    public static boolean suspend(Object minecraft) {
        return HostImpl.self.suspend(minecraft);
    }

    /** Адрес рукопожатия (ClientIntentionPacket, docs/DUAL.md): пропуск на сервер режима. */
    public static String host(String h, int port) {
        return HostImpl.self == null ? h : HostImpl.self.handshakeHost(h, port);
    }

    public static boolean glfwInit() {
        return true;
    }

    public static long glfwCreateWindow(int w, int h, CharSequence title, long monitor, long share) {
        return HostImpl.self.win;
    }

    public static void glfwMakeContextCurrent(long w) {
        HostImpl.self.bindNew();
    }

    public static void glfwSwapBuffers(long w) {
        HostImpl.self.swapNew();
    }

    public static void glfwPollEvents() {
        GLFW.glfwPollEvents();
        HostImpl.self.polled();
    }

    public static void glfwWaitEventsTimeout(double t) {
        GLFW.glfwWaitEventsTimeout(t);
        HostImpl.self.polled();
    }

    public static void glfwSetWindowTitle(long w, CharSequence t) {}

    public static void glfwSetWindowIcon(long w, GLFWImage.Buffer b) {}

    public static void glfwDestroyWindow(long w) {}

    public static void glfwTerminate() {}

    private Hook21() {}
}
