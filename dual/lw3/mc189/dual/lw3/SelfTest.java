package mc189.dual.lw3;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.sdl.SDLVideo;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.List;

/** Проверка без игры (зовёт mc189.dual.Check): второй контекст в том же окне, Fabric и правки Mixin в 26.3. */
public final class SelfTest {
    private static GLCapabilities caps;

    /** Контекст 26.3 (3.2 core) в том же окне: очистить зелёным, прочитать, вернуть контекст 1.8.9. */
    public static String newSide(float g) {
        HostImpl h = HostImpl.self;
        if (h.ctxNew == 0) {
            SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_PROFILE_MASK, SDLVideo.SDL_GL_CONTEXT_PROFILE_CORE);
            SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MAJOR_VERSION, 3);
            SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MINOR_VERSION, 2);
        }
        h.createContext(h.win);
        if (caps == null) caps = GL.createCapabilities();
        GL.setCapabilities(caps);
        GL33C.glClearColor(0, g, 0, 1);
        GL33C.glClear(GL33C.GL_COLOR_BUFFER_BIT);
        ByteBuffer b = BufferUtils.createByteBuffer(4);
        GL33C.glReadPixels(5, 5, 1, 1, GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE, b);
        String r = "зелёный " + (b.get(1) & 255) + ", красный " + (b.get(0) & 255) + ", ошибка " + GL33C.glGetError() + ", " + GL33C.glGetString(GL33C.GL_VERSION);
        SDLVideo.SDL_GL_SwapWindow(h.win);
        SDLVideo.SDL_GL_MakeCurrent(h.win, h.ctxOld);
        GL.setCapabilities(null);
        return r;
    }

    private static volatile String bg;
    private static int fbo;

    /** Загрузка заранее: контекст 26.3 создаёт главный поток по просьбе фонового, тот рисует в свой буфер, пока главный рисует 1.8.9. */
    public static Thread background() {
        HostImpl h = HostImpl.self;
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_PROFILE_MASK, SDLVideo.SDL_GL_CONTEXT_PROFILE_CORE);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MAJOR_VERSION, 3);
        SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MINOR_VERSION, 3);
        h.preloading = true;
        Thread t = new Thread("проверка") {
            @Override
            public void run() {
                try {
                    h.createContext(h.win);
                    caps = GL.createCapabilities();
                    int tex = GL33C.glGenTextures();
                    GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, tex);
                    GL33C.glTexImage2D(GL33C.GL_TEXTURE_2D, 0, GL33C.GL_RGBA8, 64, 64, 0, GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
                    fbo = GL33C.glGenFramebuffers();
                    GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, fbo);
                    GL33C.glFramebufferTexture2D(GL33C.GL_FRAMEBUFFER, GL33C.GL_COLOR_ATTACHMENT0, GL33C.GL_TEXTURE_2D, tex, 0);
                    for (int i = 0; i < 2000; i++) {
                        GL33C.glClearColor(0, 0, i / 1999f, 1);
                        GL33C.glClear(GL33C.GL_COLOR_BUFFER_BIT);
                        if (i % 100 == 0) GL33C.glFinish();
                    }
                    bg = "ошибка " + GL33C.glGetError();
                } catch (Throwable e) {
                    bg = String.valueOf(e);
                } finally {
                    GL.setCapabilities(null);
                    SDLVideo.SDL_GL_MakeCurrent(0, 0);
                    h.preloading = false;
                }
            }
        };
        t.start();
        return t;
    }

    /** Главный поток забрал контекст: картинка фонового на месте. */
    public static String adopted() {
        HostImpl h = HostImpl.self;
        boolean got = SDLVideo.SDL_GL_MakeCurrent(h.win, h.ctxNew);
        GL.setCapabilities(caps);
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, fbo);
        ByteBuffer b = BufferUtils.createByteBuffer(4);
        GL33C.glReadPixels(5, 5, 1, 1, GL33C.GL_RGBA, GL33C.GL_UNSIGNED_BYTE, b);
        GL33C.glBindFramebuffer(GL33C.GL_FRAMEBUFFER, 0);
        if (h.back == 0) got = false; // фоновая 26.3 должна жить на своём невидимом окне
        String r = "контекст " + got + ", фон: " + bg + ", синий " + (b.get(2) & 255) + ", ошибка " + GL33C.glGetError();
        SDLVideo.SDL_GL_MakeCurrent(h.win, h.ctxOld);
        GL.setCapabilities(null);
        return r;
    }

    /**
     * Fabric (Knot) с модом honoka-dual: загрузить классы, которые правит Mixin (ошибка правки — исключение здесь),
     * и проверить пропуск в рукопожатии. Возвращает число проверенных классов.
     */
    public static int link() throws Throwable {
        HostImpl h = HostImpl.self;
        h.prepare21();
        ClassLoader l = h.knot();
        String[] patched = {"com.mojang.renderpearl.backend.opengl.GlBackend", "com.mojang.renderpearl.backend.opengl.GlDevice",
                "com.mojang.renderpearl.backend.opengl.GlSurface", "com.mojang.renderpearl.backend.vulkan.VulkanBackend", "com.mojang.blaze3d.platform.Window", "net.minecraft.client.Minecraft",
                "com.mojang.blaze3d.platform.ClientShutdownWatchdog", "com.mojang.blaze3d.platform.SDLEventHandler",
                "net.minecraft.network.protocol.handshake.ClientIntentionPacket", "net.minecraft.client.gui.screens.ConnectScreen",
                "net.minecraft.client.gui.screens.DisconnectedScreen", "net.minecraft.client.gui.screens.TitleScreen",
                "net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen", "net.minecraft.client.gui.Gui",
                "com.mojang.blaze3d.platform.InputConstants", "com.mojang.blaze3d.platform.cursor.CursorType", "com.mojang.blaze3d.platform.TextInputManager"};
        for (String c : patched) Class.forName(c, true, l);
        // модули режима (docs/MODULES26.md): вход мода с настоящим Fabric API
        Object start = Class.forName("ink.hoka.client.ClientStart", true, l).getDeclaredConstructor().newInstance();
        start.getClass().getMethod("onInitializeClient").invoke(start);
        Class<?> net = Class.forName("net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking", true, l);
        if (!String.valueOf(net.getMethod("getGlobalReceivers").invoke(null)).contains("honoka:modules")) throw new IllegalStateException("модули 26.3 не слушают сервер");
        // мод применился: в Minecraft есть метод из MinecraftMixin
        boolean mixed = false;
        for (var m : Class.forName("net.minecraft.client.Minecraft", false, l).getDeclaredMethods()) mixed |= m.getName().contains("honoka$suspend");
        if (!mixed) throw new IllegalStateException("мод honoka-dual не применился (нет его правки в Minecraft)");
        // то, что ищем по именам при входе без заставки
        Class<?> mcC = Class.forName("net.minecraft.client.Minecraft", false, l);
        mcC.getField("levelRenderer").getType().getMethod("hasRenderedAllSections");
        for (String n : new String[] {"releaseMouse", "grabMouse"}) mcC.getField("mouseHandler").getType().getMethod(n);
        mcC.getDeclaredField("running");
        mcC.getMethod("getWindow").getReturnType().getDeclaredField("focused");
        Class.forName("com.mojang.blaze3d.systems.RenderSystem", false, l).getDeclaredField("renderThread");
        // главный поток меняется: каждый Thread, который помнит игра, должен смениться (PacketProcessor — иначе рвёт связь)
        Class<?> pp = Class.forName("net.minecraft.network.PacketProcessor", true, l);
        if (mcC.getDeclaredField("packetProcessor").getType() != pp) throw new IllegalStateException("Minecraft.packetProcessor — не тот");
        Class.forName("net.minecraft.world.level.Level", false, l).getDeclaredField("thread");
        Thread other = new Thread("чужой");
        Object proc = pp.getConstructor(Thread.class).newInstance(other);
        List<String> moved = HostImpl.rethread(proc, other, Thread.currentThread(), l);
        if (!(Boolean) pp.getMethod("isSameThread").invoke(proc)) throw new IllegalStateException("PacketProcessor держит старый поток: " + moved);
        try {
            Class<?> ec = Class.forName("dev.tr7zw.entityculling.EntityCullingModBase", false, l);
            ec.getSuperclass().getDeclaredField("cullThread");
            if (!Runnable.class.isAssignableFrom(ec.getField("cullTask").getType())) throw new IllegalStateException("CullTask — не Runnable");
        } catch (ClassNotFoundException e) { /* мода нет */ }
        // OpenGL 26.3 в нашем окне: библиотека уже загружена окном — loadLibrary не падает, окно — наше
        Object gb = Class.forName("com.mojang.renderpearl.backend.opengl.GlBackend", true, l).getConstructor().newInstance();
        gb.getClass().getMethod("loadLibrary").invoke(gb);
        try {
            long w = (Long) gb.getClass().getMethod("createWindow", String.class, int.class, int.class, long.class).invoke(gb, "26.3", 854, 480, 0L);
            if (w != h.win) throw new IllegalStateException("GlBackend.createWindow дал не наше окно: " + w);
        } catch (java.lang.reflect.InvocationTargetException e) {
            // Sodium читает свои настройки до окна — без запущенной игры их нет; окно тогда проверяется по правке ниже
            if (!String.valueOf(e.getCause().getMessage()).contains("Config not yet available")) throw e;
            System.out.println("[dual] createWindow без игры не вызвать (Sodium) — проверяю, что правка окна наша");
        }
        boolean ours = false;
        for (var m : gb.getClass().getDeclaredMethods()) ours |= m.getName().contains("honoka$window");
        if (!ours) throw new IllegalStateException("правка окна honoka-dual в GlBackend не применилась (её перебил другой мод)");
        Object vb = Class.forName("com.mojang.renderpearl.backend.vulkan.VulkanBackend", true, l).getConstructor().newInstance();
        long vw = (Long) vb.getClass().getMethod("createWindow", String.class, int.class, int.class, long.class).invoke(vb, "26.3", 854, 480, 0L);
        if (vw != 0) throw new IllegalStateException("Vulkan открыл своё окно: " + vw);
        // адрес нашего сервера — без списка Mojang и без сети (DNS здесь — только «localhost»)
        h.target("localhost", 25593, "hk1~x~1~y", "т");
        h.in21Test(true);
        long t0 = System.currentTimeMillis();
        Class<?> rc = Class.forName("net.minecraft.client.multiplayer.resolver.ServerNameResolver", true, l), sa = Class.forName("net.minecraft.client.multiplayer.resolver.ServerAddress", true, l);
        Object found = rc.getMethod("resolveAddress", sa).invoke(rc.getField("DEFAULT").get(null), sa.getConstructor(String.class, int.class).newInstance("localhost", 25593));
        long ms = System.currentTimeMillis() - t0;
        h.in21Test(false);
        if (!((java.util.Optional<?>) found).isPresent()) throw new IllegalStateException("адрес режима не найден");
        Field real = null;
        for (Field f : rc.getDeclaredFields()) if (f.getName().equals("addressCheck")) real = f;
        real.setAccessible(true);
        Object lazy = real.get(rc.getField("DEFAULT").get(null));
        Field list = lazy.getClass().getDeclaredField("real");
        list.setAccessible(true);
        if (list.get(lazy) != null) throw new IllegalStateException("список Mojang скачан ради нашего сервера");
        System.out.println("адрес сервера режима: " + ms + " мс, список Mojang не качали — верно");
        // рукопожатие: пропуск подставляется в адрес (сверка по порту)
        h.target("1.2.3.4", 25593, "hk1~x~1~y", "т");
        Class<?> pc = Class.forName("net.minecraft.network.protocol.handshake.ClientIntentionPacket", true, l);
        Object pk = null;
        for (var c : pc.getConstructors()) {
            if (c.getParameterCount() == 4 && c.getParameterTypes()[1] == String.class) {
                Object intent = c.getParameterTypes()[3].getEnumConstants()[0];
                boolean was = h.in21Test(true);
                pk = c.newInstance(777, "vm-1-2-3-4.hoster.example", 25593, intent); // имя из обратного DNS — всё равно пропуск
                h.in21Test(was);
            }
        }
        String host = (String) pc.getMethod("hostName").invoke(pk);
        if (!"hk1~x~1~y".equals(host)) throw new IllegalStateException("пропуск не попал в рукопожатие: " + host);
        h.target(null, 0, null, null);
        return patched.length;
    }
}
