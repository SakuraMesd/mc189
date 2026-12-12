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
        // имена 1.21.11, на которые опирается вход в режим (HostImpl.connect/polled, docs/DUAL.md)
        Class<?> m = l.loadClass("gfj");
        for (String fn : new String[] {"r", "s", "x", "aW", "aZ"}) m.getDeclaredField(fn);
        m.getMethod("V");
        m.getMethod("u");
        l.loadClass("grj").getDeclaredField("f");
        l.loadClass("ww").getDeclaredField("a");
        Class<?> addr = l.loadClass("hjw"), data = l.loadClass("hit"), type = l.loadClass("hit$c");
        addr.getConstructor(String.class, int.class);
        data.getConstructor(String.class, String.class, type);
        type.getField("c");
        l.loadClass("gsd").getConstructor();
        l.loadClass("grb").getMethod("a", l.loadClass("gsb"), m, addr, data, boolean.class, l.loadClass("hix"));
        l.loadClass("gvp");
        // рукопожатие: пропуск подставляется в адрес
        HostImpl.self.target("1.2.3.4", 1, "hk1~x~1~y", "т");
        Object pk = null;
        for (var c : l.loadClass("akj").getConstructors()) {
            if (c.getParameterCount() == 4 && c.getParameterTypes()[1] == String.class) {
                Object intent = c.getParameterTypes()[3].getEnumConstants()[0];
                boolean was = HostImpl.self.in21Test(true);
                pk = c.newInstance(774, "vm-1-2-3-4.hoster.example", 1, intent); // имя из обратного DNS — всё равно пропуск
                HostImpl.self.in21Test(was);
            }
        }
        String host = (String) l.loadClass("akj").getMethod("e").invoke(pk);
        if (!"hk1~x~1~y".equals(host)) throw new IllegalStateException("пропуск не попал в рукопожатие: " + host);
        HostImpl.self.target(null, 0, null, null);
        n += 14;
        for (String c : new String[] {"gfj", "fyk", "fyc", "fxe", "fyi", "fyf", "fym", "fxx", "com.mojang.blaze3d.platform.GLX", "com.mojang.blaze3d.systems.RenderSystem", "net.minecraft.client.main.Main"}) {
            l.link(c);
            n++;
        }
        return n;
    }
}
