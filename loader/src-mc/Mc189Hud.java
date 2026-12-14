import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import javax.imageio.ImageIO;

/** Original pixel art for the 1.8.9 GUI. Keep the rest of each local atlas intact. */
final class Mc189Hud {
    private static final String WIDGETS = "textures/gui/widgets.png";

    private static class Cache {
        static final byte[] widgets = make(WIDGETS);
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
            int dx = Math.min(x - 1, 21 - x), dy = Math.min(y - 1, 21 - y);
            int c = 0;
            if (dx >= 0 && dy >= 0 && dx + dy >= 2) {
                c = 0x2afafafa;
                if (dx == 0 || dy == 0 || dx + dy == 2) c = 0xff505050;
                if (dx + dy <= 6 && (dx <= 1 || dy <= 1))
                    c = dx + dy <= 3 ? 0xffffffff : 0xffe1e1e1;
                if (dy == 0 && dx >= 9) c = 0xfff5f5f5;
            }
            img.setRGB(x, 22 + y, c);
        }
    }
}
