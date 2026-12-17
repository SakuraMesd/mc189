package ink.hoka.speed;

import mc189.loader.Kit;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Свой HUD (Canvas.drawHud): картинка меняется, только когда сменился слот, здоровье или размер окна, — до тех пор рисуется одним куском.
 * Куски собирает OpenGL: загрузчик рисует HUD как всегда, но в режиме обратной связи — вместо точек на экране приходят готовые
 * многоугольники с цветами. Надписи, картинки и анимации — мимо: им нужны текстуры.
 */
final class Hud {
    private static final int ROOM = 1 << 20;

    private final Method draw;
    private final Field els, type, anim;
    private Object canvas, list0;
    private boolean plain;
    /** загрузчик рисует сам: идёт запись (или сравнение в проверке) */
    boolean writing;
    private double[] was;
    private int list;

    Hud() throws Exception {
        Class<?> c = Class.forName("mc189.loader.Canvas"), e = Class.forName("mc189.loader.Canvas$El");
        draw = c.getDeclaredMethod("drawHud", Object.class, double.class, double.class, double.class, Map.class);
        draw.setAccessible(true);
        els = open(c.getDeclaredField("els"));
        type = open(e.getDeclaredField("type"));
        anim = open(e.getDeclaredField("anim"));
    }

    static Field open(Field f) {
        f.setAccessible(true);
        return f;
    }

    private boolean simple(List<?> l) throws Exception {
        for (Object e : l) {
            String t = (String) type.get(e);
            if (!(t.equals("rect") || t.equals("pixels") || t.equals("line") || t.equals("bar")) || !((String) anim.get(e)).isEmpty()) return false;
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    Object at(Object self, Object[] a) throws Exception {
        if (writing) return Kit.GO;
        List<?> l = (List<?>) els.get(self);
        if (self != canvas || l != list0) {
            canvas = self;
            list0 = l;
            plain = simple(l);
            was = null;
        }
        if (!plain) return Kit.GO;
        Map<String, Double> v = (Map<String, Double>) a[4];
        double[] now = new double[v.size() + 3];
        int n = 0;
        for (int i = 1; i < 4; i++) now[n++] = (Double) a[i];
        for (Map.Entry<String, Double> q : v.entrySet()) if (!q.getKey().startsWith("screen_")) now[n++] = q.getValue();
        if (was == null || !Arrays.equals(now, was)) {
            if (!write(self, a)) {
                plain = false;
                return Kit.GO;
            }
            was = now;
        }
        GL11.glCallList(list);
        return null;
    }

    private boolean write(Object self, Object[] a) throws Exception {
        if (GL11.glGetInteger(GL11.GL_LIST_INDEX) != 0 || GL11.glGetInteger(GL11.GL_RENDER_MODE) != GL11.GL_RENDER) return false;
        IntBuffer port = BufferUtils.createIntBuffer(16);
        GL11.glGetInteger(GL11.GL_VIEWPORT, port);
        FloatBuffer b = BufferUtils.createFloatBuffer(ROOM);
        GL11.glFeedbackBuffer(GL11.GL_3D_COLOR, b);
        GL11.glRenderMode(GL11.GL_FEEDBACK);
        writing = true;
        int n;
        try {
            draw.invoke(self, a);
        } finally {
            writing = false;
            n = GL11.glRenderMode(GL11.GL_RENDER);
        }
        if (n < 0) return false; // не поместилось — рисовать как раньше
        if (list == 0) list = GL11.glGenLists(1);
        if (list == 0) return false;
        double s = (Double) a[3], h = port.get(3), x0 = port.get(0), y0 = port.get(1);
        GL11.glNewList(list, GL11.GL_COMPILE);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glBegin(GL11.GL_TRIANGLES);
        for (int i = 0; i < n; ) {
            int t = (int) b.get(i++);
            if (t != GL11.GL_POLYGON_TOKEN) { // линий и точек в этих фигурах нет
                i += t == GL11.GL_LINE_TOKEN || t == GL11.GL_LINE_RESET_TOKEN ? 14 : t == GL11.GL_PASS_THROUGH_TOKEN ? 1 : 7;
                continue;
            }
            int k = (int) b.get(i++);
            for (int q = 1; q + 1 < k; q++) for (int w : new int[] {0, q, q + 1}) {
                int o = i + w * 7;
                GL11.glColor4f(b.get(o + 3), b.get(o + 4), b.get(o + 5), b.get(o + 6));
                GL11.glVertex2d((b.get(o) - x0) / s, (h - (b.get(o + 1) - y0)) / s);
            }
            i += k * 7;
        }
        GL11.glEnd();
        GL11.glShadeModel(GL11.GL_FLAT);
        GL11.glEndList();
        return true;
    }

    void clear() {
        if (list != 0) GL11.glDeleteLists(list, 1);
        list = 0;
        was = null;
        canvas = list0 = null;
    }
}
