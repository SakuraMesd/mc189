package honoka.loader26.mods.holo;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.function.Consumer;
import javax.imageio.ImageIO;

/**
 * Буфер обмена системы (Clip 1.8.9 брал AWT Toolkit; в 26 AWT без окна — headless). Текст — через игру, картинка —
 * SDL3 игры (image/png или image/bmp; ImageIO работает и без окна). Главный поток: SDL просит его.
 */
final class Clip {
    static void text(String s) {
        try {
            net.minecraft.client.Minecraft.getInstance().keyboardHandler.setClipboard(s);
        } catch (RuntimeException | Error e) {
            System.err.println("[holograms] буфер обмена: " + e);
        }
    }

    /** Картинка из буфера (null — её там нет). */
    static void image(Consumer<BufferedImage> got) {
        BufferedImage r = null;
        for (String mime : new String[] {"image/png", "image/bmp"}) {
            try {
                Class<?> c = Class.forName("org.lwjgl.sdl.SDLClipboard");
                ByteBuffer b = (ByteBuffer) c.getMethod("SDL_GetClipboardData", CharSequence.class).invoke(null, mime);
                if (b == null) continue;
                byte[] d = new byte[b.remaining()];
                b.get(d);
                Class.forName("org.lwjgl.sdl.SDLStdinc").getMethod("SDL_free", ByteBuffer.class).invoke(null, b);
                r = ImageIO.read(new java.io.ByteArrayInputStream(d));
                if (r != null) break;
            } catch (Exception | Error ignored) {
            }
        }
        got.accept(r);
    }

    private Clip() {}
}
