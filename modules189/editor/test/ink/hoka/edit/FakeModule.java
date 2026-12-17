package ink.hoka.edit;

import mc189.loader.ClientModule;
import mc189.loader.Kit;
import mc189.loader.Window;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;

/** Редактор без игры: рисует игрушечный мир и поверх — настоящее окно. Нужна проверка окна — см. test.txt. */
public final class FakeModule implements ClientModule {
    private final EditorModule m = new EditorModule();
    private Ghost ground;

    @Override
    public void enable(Kit kit) throws Exception {
        m.enable(kit);
        m.ed.can = m.ed.schem = m.ed.known = true;
        m.build.hooks = true;
        Fake f = (Fake) m.ed.game;
        ground = new Ghost(f);
        kit.listen("TEST", d -> {
            String s = new String(d, "UTF-8");
            if (s.equals("menu")) kit.open(wrap(m.menu, f, false));
            else if (s.equals("editor")) kit.open(wrap(m.window, f, true));
            else if (s.equals("build")) kit.open(wrap(null, f, false));
            else if (s.startsWith("cam ")) {
                String[] q = s.split(" ");
                for (int i = 0; i < 5; i++) Fake.cam[i] = Double.parseDouble(q[i + 1]);
            } else if (s.startsWith("tool ")) m.ed.use(m.ed.find(s.substring(5)));
            else if (s.startsWith("cap ")) m.ed.set(s.substring(4), true);
            else if (s.startsWith("states ")) { // снимок имён всех блоков настоящей игры — для EditTest
                java.util.function.IntFunction<String> n = f.call("states");
                StringBuilder o = new StringBuilder();
                for (int b = 16; b < 65536; b++) if (n.apply(b) != null) o.append(b).append(' ').append(n.apply(b)).append('\n');
                java.nio.file.Files.writeString(java.nio.file.Path.of(s.substring(7)), o.toString());
            }
            else if (s.startsWith("load ")) m.ed.loadLocal(new java.io.File(s.substring(5)));
            else if (s.startsWith("swap ")) m.ed.swap(s.split(" ")[1], s.split(" ").length < 3 ? null : (Integer) Integer.parseInt(s.split(" ")[2]));
            else if (s.equals("sim")) new Sim(m, f).run();
            else if (s.startsWith("hand ")) m.build.use(s.substring(5));
            else if (s.startsWith("tab ")) m.window.tabs.tab = Integer.parseInt(s.substring(4));
            else if (s.startsWith("pal ")) {
                m.ed.palette = new Palette();
                for (String q : s.substring(4).split(" ")) m.ed.palette.list.add(new Palette.One(Integer.parseInt(q), 1));
            } else if (s.startsWith("box ")) {
                int[] b = new int[6];
                String[] q = s.split(" ");
                for (int i = 0; i < 6; i++) b[i] = Integer.parseInt(q[i + 1]);
                m.ed.sel = Sel.box(b);
            } else if (s.startsWith("act ")) m.window.tabs.acts.run(m.window.tabs.acts.find(s.substring(4)));
            else if (s.startsWith("do ")) {
                switch (s.substring(3)) {
                    case "left" -> m.build.left();
                    case "right" -> m.build.right();
                    case "middle" -> m.build.middle();
                    case "wheel" -> m.build.wheel(1);
                    default -> m.build.key(s.substring(3));
                }
            }
        });
    }

    private Window wrap(Window in, Fake f, boolean full) {
        return new Window() {
            int w, h;

            public void size(int a, int b) {
                w = a;
                h = b;
                if (in != null) in.size(a, b);
            }

            public void draw(int mx, int my, float pt) {
                // большие правки сервер вернул бы блоками — положить в игрушечный мир
                for (Editor.Sent s : new ArrayList<>(m.ed.sent.values())) f.land.addAll(s.cells);
                m.ed.sent.clear();
                int tex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPushMatrix();
                GL11.glLoadIdentity();
                double n = 0.05, t = n * Math.tan(Math.toRadians(35)), r = t * w / h;
                GL11.glFrustum(-r, r, -t, t, n, 600);
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPushMatrix();
                GL11.glLoadIdentity();
                double[] c = Fake.cam;
                GL11.glRotated(c[4], 1, 0, 0);
                GL11.glRotated(c[3] + 180, 0, 1, 0);
                GL11.glTranslated(0, -c[5], 0);
                GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
                GL11.glEnable(GL11.GL_DEPTH_TEST);
                GL11.glDepthMask(true);
                GL11.glDepthFunc(GL11.GL_LEQUAL);
                GL11.glEnable(GL11.GL_TEXTURE_2D);
                GL11.glEnable(GL11.GL_ALPHA_TEST);
                GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
                GL11.glDisable(GL11.GL_CULL_FACE);
                GL11.glColor4f(1, 1, 1, 1);
                f.call("atlas");
                ground.show(f.land);
                ground.build((x, y, z) -> 0, 60_000);
                ground.draw(0, c);
                GL11.glPopAttrib();
                try { // как делает игра после чужого рисования
                    java.lang.reflect.Method q = Class.forName("mc189.loader.Ships").getDeclaredMethod("restoreGs", int.class);
                    q.setAccessible(true);
                    q.invoke(null, tex);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
                m.view.capture(w, h, c);
                List<double[]> l = new ArrayList<>();
                if (!full) m.build.lines(l);
                m.view.draw(full, full ? null : m.build.ghost(), l);
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopMatrix();
                GL11.glDisable(GL11.GL_DEPTH_TEST);
                try {
                    if (in != null) in.draw(mx, my, pt);
                    else m.build.hud(w, h);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }

            public void click(int x, int y, int b) { if (in != null) in.click(x, y, b); }
            public void drag(int x, int y) { if (in != null) in.drag(x, y); }
            public void release(int x, int y) { if (in != null) in.release(x, y); }
            public void wheel(int x, int y, int d) { if (in != null) in.wheel(x, y, d); }
            public void key(char c, int code) { if (in != null) in.key(c, code); }
            public void close() { if (in != null) in.close(); }
            public boolean dims() { return false; }
            public String id() { return "fake"; }
        };
    }

    @Override
    public void disable() {
        m.disable();
    }
}
