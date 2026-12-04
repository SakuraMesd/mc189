package mc189.loader;

import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

/** Подмена вызовов отрисовки GL11 в коде игры: считаем команды и передаём дальше. */
public final class GLCount {
    public static void glCallList(int list) { Perf.draws++; GL11.glCallList(list); }
    public static void glCallLists(IntBuffer lists) { Perf.draws += lists.remaining(); GL11.glCallLists(lists); }
    public static void glDrawArrays(int mode, int first, int count) { Perf.draws++; GL11.glDrawArrays(mode, first, count); }
    public static void glBegin(int mode) { Perf.draws++; GL11.glBegin(mode); }
    public static void glDrawElements(int mode, int count, int type, long offset) { Perf.draws++; GL11.glDrawElements(mode, count, type, offset); }
    public static void glDrawElements(int mode, IntBuffer idx) { Perf.draws++; GL11.glDrawElements(mode, idx); }
    public static void glDrawElements(int mode, ShortBuffer idx) { Perf.draws++; GL11.glDrawElements(mode, idx); }
    public static void glDrawElements(int mode, ByteBuffer idx) { Perf.draws++; GL11.glDrawElements(mode, idx); }

    static boolean handles(String name, String desc) {
        if (name.equals("glCallList")) return desc.equals("(I)V");
        if (name.equals("glCallLists")) return desc.equals("(Ljava/nio/IntBuffer;)V");
        if (name.equals("glDrawArrays")) return desc.equals("(III)V");
        if (name.equals("glBegin")) return desc.equals("(I)V");
        if (name.equals("glDrawElements")) {
            return desc.equals("(IIIJ)V") || desc.equals("(ILjava/nio/IntBuffer;)V")
                    || desc.equals("(ILjava/nio/ShortBuffer;)V") || desc.equals("(ILjava/nio/ByteBuffer;)V");
        }
        return false;
    }

    private GLCount() {}
}
