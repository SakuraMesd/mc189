import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import javax.imageio.ImageIO;

/** Original pixel art for the 1.8.9 GUI. Keep the rest of each local atlas intact. */
final class Mc189Hud {
    private static final String WIDGETS = "textures/gui/widgets.png";
    private static final String ICONS = "textures/gui/icons.png";

    private static class Cache {
        static final byte[] widgets = make(WIDGETS);
        static final byte[] icons = make(ICONS);
    }

    static byte[] texture(String path) {
        if (WIDGETS.equals(path)) return Cache.widgets;
        if (ICONS.equals(path)) return Cache.icons;
        return null;
    }

    private static byte[] make(String path) {
        try (InputStream in = Mc189Hud.class.getResourceAsStream("/assets/minecraft/" + path)) {
            if (in == null) return null;
            BufferedImage src = ImageIO.read(in);
            if (src == null || src.getWidth() != 256 || src.getHeight() != 256) return null;
            BufferedImage img = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
            img.setRGB(0, 0, 256, 256, src.getRGB(0, 0, 256, 256, null, 0, 256), 0, 256);
            if (WIDGETS.equals(path)) hotbar(img);
            else indicators(img);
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
                c = y < 18 ? 0x68101c33 : 0x84101b30;
                if (dx == 0 || dy == 0 || dx + dy == 2)
                    c = dy == 0 && y > 10 ? 0xbf48627e : 0x96bad9ec;
            }
            img.setRGB(x, y, c);
        }
        // Selection is drawn a pixel above and left of the bar.
        for (int y = 0; y < 22; y++) for (int x = 0; x < 24; x++) {
            int dx = Math.min(x - 1, 21 - x), dy = Math.min(y - 1, 21 - y);
            int c = 0;
            if (dx >= 0 && dy >= 0 && dx + dy >= 2) {
                c = 0x2837edec;
                if (dx == 0 || dy == 0 || dx + dy == 2) c = 0xff11687d;
                if (dx + dy <= 6 && (dx <= 1 || dy <= 1))
                    c = dx + dy <= 3 ? 0xffedffff : 0xff54ffed;
                if (dy == 0 && dx >= 9) c = 0xff86ffed;
            }
            img.setRGB(x, 22 + y, c);
        }
    }

    private static final String[] HEART = {
        "..##.##..", ".#hh#hh#.", "#hwmmmhb#", "#hmmmmmb#", "#mmmmmlb#",
        ".#mmmlb#.", "..#mlb#..", "...#b#...", "....#...."
    };

    private static void heart(BufferedImage img, int x, int y, int width, int edge,
                              int base, int shadow, int light) {
        for (int j = 0; j < 9; j++) for (int i = 0; i < 9; i++) {
            char p = HEART[j].charAt(i);
            int c = 0;
            if (i < width && p != '.') {
                if (p == '#') c = edge;
                else if (base == 0) c = 0x99627b94;
                else if (p == 'w') c = 0xfffff5eb;
                else if (p == 'h') c = light;
                else if (p == 'b' || p == 'l') c = shadow;
                else c = base;
                if (y == 45 && j == 3 && (i == 2 || i == 6)) c = edge;
            }
            img.setRGB(x + i, y + j, c);
        }
    }

    private static void indicators(BufferedImage img) {
        // Empty, flash, normal, poison, wither and absorption. Each pair is full/half.
        int[][] colors = {
            {0xffff465e, 0xffbb2149, 0xffff94a0}, {0xffffacbb, 0xffff6577, 0xffffe8dd},
            {0xff9fdf43, 0xff538838, 0xffddff87}, {0xffdafa93, 0xff90bc47, 0xfffaffce},
            {0xff5b527d, 0xff392f53, 0xffa097ca}, {0xffb7abd9, 0xff756898, 0xffe6dfff},
            {0xffffcd41, 0xffe07b29, 0xffffef89}
        };
        for (int y : new int[]{0, 45}) {
            heart(img, 16, y, 9, 0xe50a1124, 0, 0, 0);
            heart(img, 25, y, 9, 0xffffffff, 0, 0, 0);
            for (int k = 0; k < colors.length; k++) {
                int[] rgb = colors[k];
                for (int half = 0; half <= 1; half++)
                    heart(img, 34 + k * 18 + half * 9, y, half == 0 ? 9 : 5,
                          0xff21162e, rgb[0], rgb[1], rgb[2]);
            }
        }
        // The game clips the filled row to the player's exact progress.
        for (int x = 0; x < 182; x++) for (int y = 0; y < 5; y++) {
            boolean gap = x == 0 || x == 181 || (x < 180 && x % 10 == 0);
            boolean edge = y == 0 || y == 4;
            int track = gap || edge ? 0xcf08152a : 0x94355267;
            img.setRGB(x, 64 + y, track);
            img.setRGB(x, 69 + y, gap || edge ? track :
                       y == 1 ? 0xffbcffe2 : y == 2 ? 0xff4cf5cb : 0xff12adac);
        }
    }
}
