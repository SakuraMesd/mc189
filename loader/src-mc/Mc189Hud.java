import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import javax.imageio.ImageIO;

/** Original pixel art for the 1.8.9 GUI. Keep the rest of each local atlas intact. */
public final class Mc189Hud {
    private static final String WIDGETS = "textures/gui/widgets.png";

    private static class Cache {
        static final byte[] widgets = make(WIDGETS);
    }

    /** Часть HUD игры: рисовать, если сервер её не скрыл (HookTransformer.patchHud). */
    public static void part(avo gui, int x, int y, int u, int v, int w, int h, String name) {
        if (mc189.loader.HudLayer.shown(name)) gui.b(x, y, u, v, w, h);
    }

    public static void xp(avo gui, avr sr, int x) {
        if (mc189.loader.HudLayer.shown("xp")) gui.b(sr, x);
    }

    public static void jump(avo gui, avr sr, int x) {
        if (mc189.loader.HudLayer.shown("jump")) gui.a(sr, x);
    }

    static byte[] texture(String path) {
        if (WIDGETS.equals(path)) return Cache.widgets;
        return null;
    }

    private static byte[] make(String path) {
        try (InputStream in = Mc189Hud.class.getResourceAsStream("/assets/minecraft/" + path)) {
            if (in == null) return null;
            BufferedImage src = ImageIO.read(in);
            if (src == null || src.getWidth() != 256 || src.getHeight() != 256) return null;
            BufferedImage img = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
            img.setRGB(0, 0, 256, 256, src.getRGB(0, 0, 256, 256, null, 0, 256), 0, 256);
            hotbar(img);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (ImageIO.write(img, "png", bytes)) return bytes.toByteArray();
        } catch (IOException e) {
            System.err.println("[hud] " + path + ": " + e);
        }
        return null;
    }

    private static void hotbar(BufferedImage img) {
        // Nine slots on a 20px pitch, with 16px of unobstructed space for each item.
        for (int y = 0; y < 22; y++) for (int x = 0; x < 182; x++) {
            int u = (x + 19) % 20;
            int dx = Math.min(u, 18 - u), dy = Math.min(y - 1, 20 - y);
            int c = 0;
            if (dx >= 0 && dy >= 0 && dx + dy >= 2) {
                c = y < 18 ? 0x68171717 : 0x84111111;
                if (dx == 0 || dy == 0 || dx + dy == 2)
                    c = dy == 0 && y > 10 ? 0xbf606060 : 0x96d6d6d6;
            }
            img.setRGB(x, y, c);
        }
        // Selection is drawn a pixel above and left of the bar.
        for (int y = 0; y < 22; y++) for (int x = 0; x < 24; x++) {
            // Center a 22px frame in the 24px sprite. Leave the 16px item area clear.
            int dx = Math.min(x - 1, 22 - x), dy = Math.min(y, 21 - y);
            int edge = Math.min(dx, dy), corner = dx + dy;
            int c = 0;
            if (edge >= 0 && corner >= 3) {
                if (edge == 0 || corner == 3) c = 0xf51a1a1a;
                else if (edge == 1 || corner == 4) c = 0xffffffff;
                else if (edge == 2) c = corner <= 7 ? 0xffeeeeee : 0xff969696;
                else c = 0x30ffffff;
            }
            img.setRGB(x, 22 + y, c);
        }
    }
}
