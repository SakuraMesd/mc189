package mc189.dual.lw3;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33C;

import java.nio.ByteBuffer;

/** Проверка без игры: второй контекст в том же окне и классы 1.21.11. Зовёт mc189.dual.Check. */
public final class SelfTest {
    private static boolean caps;

    public static String newSide(float g) {
        HostImpl h = HostImpl.self;
        h.bindNew();
        if (!caps) GL.createCapabilities();
        caps = true;
        GL33C.glClearColor(0, g, 0, 1);
        GL33C.glClear(GL33C.GL_COLOR_BUFFER_BIT);
        ByteBuffer b = BufferUtils.createByteBuffer(4);
        GL33C.glReadPixels(5, 5, 1, 1, GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE, b);
        String r = "зелёный " + (b.get(1) & 255) + ", красный " + (b.get(0) & 255) + ", ошибка " + GL33C.glGetError() + ", " + GL33C.glGetString(GL33C.GL_VERSION);
        h.swapNew();
        h.bindOld();
        return r;
    }

    /** Загрузить и проверить байт-код классов, которые мы правим. */
    public static int link() throws Exception {
        var f = HostImpl.class.getDeclaredMethod("loader");
        f.setAccessible(true);
        GameLoader l = (GameLoader) f.invoke(HostImpl.self);
        int n = 0;
        for (String c : new String[] {"gfj", "fyk", "fyc", "fxe", "fyi", "fyf", "fym", "fxx", "com.mojang.blaze3d.platform.GLX", "com.mojang.blaze3d.systems.RenderSystem", "net.minecraft.client.main.Main"}) {
            l.link(c);
            n++;
        }
        return n;
    }
}
