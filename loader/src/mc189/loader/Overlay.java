package mc189.loader;

import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Оверлей замера: свой пиксельный шрифт 5×7, рисуется чистым OpenGL поверх кадра,
 * без классов Minecraft. Геометрия собирается в display list раз в секунду, в кадре — один вызов.
 */
final class Overlay {
    private static final String CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ.:%/-+()[]=_,<>#|*?";
    /** 7 строк по 5 бит на символ, hex. */
    private static final String DATA = "0E11131519110E040C040404040E0E11010204081F1F02040201110E02060A121F02021F101E0101110E0608101E11110E1F0102040808080E11110E11110E0E11110F01020C0E11111F1111111E11111E11111E0E11101010110E1C12111111121C1F10101E10101F1F10101E1010100E11101711110F1111111F1111110E04040404040E0702020202120C111214181412111010101010101F111B1515111111111119151311110E11111111110E1E11111E1010100E11111115120D1E11111E1412110F10100E01011E1F0404040404041111111111110E11111111110A041111111515150A11110A040A11111111110A0404041F01020408101F00000000000C0C000C0C000C0C0018190204081303000102040810000000001F0000000004041F04040002040808080402080402020204080E08080808080E0E02020202020E00001F001F00000000000000001F000000000C040802040810080402080402010204080A0A1F0A1F0A0A040404040404040004150E1504000E110102040004";
    private static final Map<Character, int[]> GLYPHS = new HashMap<Character, int[]>();

    static {
        for (int i = 0; i < CHARS.length(); i++) {
            int[] rows = new int[7];
            for (int r = 0; r < 7; r++) {
                int at = i * 14 + r * 2;
                rows[r] = Integer.parseInt(DATA.substring(at, at + 2), 16);
            }
            GLYPHS.put(CHARS.charAt(i), rows);
        }
    }

    private static int list = -1;
    private static List<String[]> built;
    private static int builtW, builtH;

    static void draw(List<String[]> lines) {
        int w = Display.getWidth(), h = Display.getHeight();
        if (w <= 0 || h <= 0 || lines == null || lines.isEmpty()) return;
        int px = Math.max(1, h / 540); // размер «пикселя» шрифта

        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, w, h, 0, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glViewport(0, 0, w, h);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);

        if (lines != built || w != builtW || h != builtH || list < 0) {
            if (list < 0) list = GL11.glGenLists(1);
            GL11.glNewList(list, GL11.GL_COMPILE);
            build(lines, px);
            GL11.glEndList();
            built = lines;
            builtW = w;
            builtH = h;
        }
        GL11.glCallList(list);

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
    }

    private static void build(List<String[]> lines, int px) {
        int lineH = 9 * px, maxLen = 0;
        for (String[] l : lines) maxLen = Math.max(maxLen, l[1].length());
        int x0 = 4 * px, y0 = 4 * px;
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glColor4f(0f, 0f, 0f, 0.55f);
        quad(x0 - 3 * px, y0 - 3 * px, maxLen * 6 * px + 5 * px, lines.size() * lineH + 4 * px);
        int y = y0;
        for (String[] l : lines) {
            color(l[0]);
            int x = x0;
            String s = l[1];
            for (int i = 0; i < s.length(); i++) {
                int[] g = GLYPHS.get(Character.toUpperCase(s.charAt(i)));
                if (g != null) {
                    for (int r = 0; r < 7; r++) {
                        int bits = g[r], c = 0;
                        while (c < 5) { // горизонтальные отрезки одним прямоугольником
                            if ((bits & (0x10 >> c)) != 0) {
                                int start = c;
                                while (c < 5 && (bits & (0x10 >> c)) != 0) c++;
                                quad(x + start * px, y + r * px, (c - start) * px, px);
                            } else {
                                c++;
                            }
                        }
                    }
                }
                x += 6 * px;
            }
            y += lineH;
        }
        GL11.glEnd();
    }

    private static void color(String c) {
        if ("e".equals(c)) GL11.glColor4f(0.45f, 0.85f, 1f, 1f);
        else if ("y".equals(c)) GL11.glColor4f(1f, 0.85f, 0.3f, 1f);
        else if ("r".equals(c)) GL11.glColor4f(1f, 0.4f, 0.4f, 1f);
        else if ("g".equals(c)) GL11.glColor4f(0.5f, 1f, 0.5f, 1f);
        else GL11.glColor4f(1f, 1f, 1f, 1f);
    }

    private static void quad(int x, int y, int w, int h) {
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x, y + h);
        GL11.glVertex2f(x + w, y + h);
        GL11.glVertex2f(x + w, y);
    }

    private Overlay() {}
}
