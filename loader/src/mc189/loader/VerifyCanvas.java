package mc189.loader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.Socket;
import java.nio.file.Files;
import java.util.Base64;
import org.lwjgl.opengl.GL11;

/** Проверка холста и входа для плагина без игры (docs/GPT-MENU.md): картинка game/ui-canvas-test.png. Зовёт VerifyUi.shots. */
final class VerifyCanvas {
    static String demo() throws Exception {
        InputStream in = VerifyCanvas.class.getResourceAsStream("/mc189_gui/canvas_demo.json");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] t = new byte[8192];
        for (int n; (n = in.read(t)) > 0; ) o.write(t, 0, n);
        in.close();
        return new String(o.toByteArray(), Nav.UTF8);
    }

    static boolean expansion() {
        Canvas c = Canvas.parse("{'tab':'list','els':["
                + "{'id':'tile','type':'button','w':60,'h':90,'action':'tab:detail'},"
                + "{'id':'panel','tab':'detail','anim':'expand','x':120,'y':60,'w':300,'h':140},"
                + "{'id':'go','type':'button','tab':'detail','action':'tab:list'}]}", false);
        Canvas.El tile = find(c, "tile"), panel = find(c, "panel");
        Canvas.Expansion e = new Canvas.Expansion(tile, panel, 0);
        c.switchTab(tile, 0);
        return c.tab.equals("detail") && c.born.containsKey("go")
                && e.x + e.dx == 30 && e.y + e.dy == 45 && e.initial == 0.2
                && e.remaining(0) == 1 && e.remaining(130000000) == 0.125
                && e.remaining(260000000) == 0 && e.remaining(500000000) == 0;
    }

    static boolean run(int W, int H) throws Exception {
        if (!expansion()) return false;
        boolean ok = true;
        Screens.current = null;
        Screens.sink.clear();
        Canvas c = Canvas.parse(demo(), false);
        // вкладка, кнопка меню, «закрыть»
        c.size(W, H);
        Canvas.show(c);
        Canvas.El armor = find(c, "tab_armor"), buy = find(c, "buy1"), close = find(c, "close");
        press(c, armor);
        ok &= c.tab.equals("armor") && !c.visible(buy);
        press(c, find(c, "tab_guns"));
        press(c, buy);
        String sent = Screens.sink.size() == 1 ? new String(Screens.sink.get(0), 1, Screens.sink.get(0).length - 1, Nav.UTF8) : "";
        ok &= sent.contains("\"el\":\"buy1\"") && Screens.sink.get(0)[0] == 2;
        // SHOW того же меню — обновление на месте, вкладка остаётся
        press(c, armor);
        Canvas.onPayload(packet(1, demo()));
        ok &= Screens.current == c && c.tab.equals("armor");
        c.tab = "guns";
        // картинка через вход плагина, потом кадр
        File dir = Files.createTempDirectory("mc189-studio").toFile();
        Studio.file = new File(dir, "studio.json");
        File keepDir = Assets.dir;
        Assets.dir = new File(dir, "assets");
        JsonObject[] got = new JsonObject[3];
        String bad = studio(got);
        ok &= bad.isEmpty();
        ok &= got[1] != null && Screens.current instanceof Canvas && ((Canvas) Screens.current).draft;
        Canvas d = (Canvas) Screens.current;
        Canvas.El pic = new Canvas.El();
        pic.id = "pic";
        pic.type = "image";
        pic.img = got[0] == null ? "" : Canvas.s(got[0], "sha", "");
        pic.x = 560;
        pic.y = 12;
        pic.w = pic.h = 24;
        pic.color = -1;
        pic.radius = 6;
        d.els.add(pic);
        Canvas.El b1 = find(d, "buy1");
        d.size(W, H);
        VerifyUi.frame(W, H, d, (int) (d.ox + (b1.x + 10) * d.sc), (int) (d.oy + (b1.y + 8) * d.sc), 3);
        int[] px = VerifyUi.save(W, H, "ui-canvas-test.png");
        ok &= px != null;
        press(d, close);
        ok &= Screens.current == null;
        Studio.enable(false);
        ok &= !Studio.file.exists();
        Studio.file = null;
        Assets.dir = keepDir;
        ok &= hud(W, H);
        System.out.println("VERIFY: холст меню (вкладки, клик, обновление, вход плагина" + (bad.isEmpty() ? "" : ": " + bad) + ") → game/ui-canvas-test.png — " + (ok ? "верно" : "НЕВЕРНО"));
        return ok;
    }

    /** HUD: выражения, повтор, условие, привязка к краю; картинка game/ui-hud-test.png. */
    static boolean hud(int W, int H) throws Exception {
        java.util.Map<String, Double> v = new java.util.HashMap<String, Double>();
        v.put("health", 13.0);
        v.put("max_health", 20.0);
        v.put("slot", 3.0);
        v.put("survival", 1.0);
        boolean ok = Expr.parse("-92+{slot}*20").eval(v) == -32 && Expr.parse("{survival}==1 and {health}>6*2").eval(v) == 1
                && Expr.parse("({health}+1)/2 >= 7").eval(v) == 1 && Expr.parse("{нет}").eval(v) == 0
                && Expr.fill("{health} / {max_health} hp, {x}", v).equals("13 / 20 hp, {x}");
        try {
            Expr.parse("1 +");
            ok = false;
        } catch (IllegalArgumentException expected) {
        }
        @SuppressWarnings("unchecked") java.util.Set<String>[] hide = new java.util.Set[1];
        String doc = "{\"hide\":[\"health\",\"hotbar\"],\"els\":["
                + "{\"id\":\"bar\",\"type\":\"rect\",\"x\":-92,\"y\":-24,\"w\":184,\"h\":24,\"radius\":6,\"color\":\"#B0101018\",\"border\":1,\"border_color\":\"#FF2E9F\"},"
                + "{\"id\":\"sel\",\"type\":\"rect\",\"x\":\"-92+{slot}*20+1\",\"y\":-23,\"w\":22,\"h\":22,\"radius\":5,\"color\":\"#00000000\",\"border\":2,\"border_color\":\"#FFFFFF\",\"glow\":\"#90FF2E9F\",\"glow_size\":4},"
                + "{\"id\":\"heart\",\"type\":\"icon\",\"icon\":\"star\",\"x\":\"-91+{i}*9\",\"y\":-36,\"size\":8,\"repeat\":10,\"show_if\":\"{health}>{i}*2\",\"color\":\"#FF3B5C\"},"
                + "{\"id\":\"hp\",\"type\":\"text\",\"anchor\":\"top_left\",\"x\":6,\"y\":6,\"text\":\"{health} / {max_health}\",\"shadow\":true}]}";
        Canvas c = HudLayer.parse(doc, hide);
        ok &= c.hud && hide[0].contains("hotbar") && hide[0].contains("health") && !hide[0].contains("xp");
        HudLayer.parse("", hide);
        ok &= hide[0].equals(HudLayer.DEFAULT_HIDE);
        // кадр: экран интерфейса 427×240 (как 1280×720 с масштабом 3)
        VerifyUi.frame(W, H, new Window() {
            public void size(int w, int h) {}
            public void draw(int mx, int my, float pt) {
                GL11.glPushMatrix();
                GL11.glScaled(3, 3, 1);
                try {
                    c.drawHud(Screens.testFont, 427, 240, 3, v);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                GL11.glPopMatrix();
            }
            public void click(int mx, int my, int b) {}
            public void drag(int mx, int my) {}
            public void release(int mx, int my) {}
            public void wheel(int mx, int my, int d) {}
            public void key(char ch, int code) {}
            public void close() {}
            public String id() { return "hud"; }
        }, 0, 0, 4);
        VerifyUi.save(W, H, "ui-hud-test.png");
        Canvas.El sel = find(c, "sel"), last = find(c, "heart");
        ok &= sel.x == -31 && last.x == -91 + 6 * 9 && find(c, "hp").text.equals("13 / 20");
        System.out.println("VERIFY: HUD (выражения, повтор, условие, края) → game/ui-hud-test.png — " + (ok ? "верно" : "НЕВЕРНО"));
        return ok;
    }

    /** Чужой ключ — сразу отказ; свой — картинка, черновик, ошибка разбора. "" — всё верно. */
    static String studio(final JsonObject[] got) throws Exception {
        Studio.enable(true);
        final JsonObject f = new JsonParser().parse(new String(Files.readAllBytes(Studio.file().toPath()), Nav.UTF8)).getAsJsonObject();
        final String[] err = {null};
        Thread t = new Thread("verify-studio") {
            @Override
            public void run() {
                try {
                    int port = f.get("port").getAsInt();
                    Socket x = new Socket("127.0.0.1", port);
                    x.getOutputStream().write("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n".getBytes("UTF-8"));
                    int eof;
                    try {
                        eof = x.getInputStream().read();
                    } catch (java.io.IOException reset) {
                        eof = -1;
                    }
                    x.close();
                    if (eof != -1) throw new Exception("чужому ответили");
                    Socket s = new Socket("127.0.0.1", port);
                    s.getOutputStream().write((f.get("token").getAsString() + "\n").getBytes("UTF-8"));
                    BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), "UTF-8"));
                    BufferedImage im = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
                    for (int i = 0; i < 1024; i++) im.setRGB(i % 32, i / 32, 0xFF000000 | (i / 32 * 8) << 16 | (i % 32 * 8) << 8 | 160);
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    javax.imageio.ImageIO.write(im, "png", o);
                    got[0] = ask(s, r, "{\"op\":\"image\",\"data\":\"" + Base64.getEncoder().encodeToString(o.toByteArray()) + "\"}");
                    got[1] = ask(s, r, "{\"op\":\"show\",\"doc\":" + demo().replace('\n', ' ').replace('\r', ' ') + "}");
                    got[2] = ask(s, r, "{\"op\":\"нет такого\"}");
                    s.close();
                    if (!got[0].get("ok").getAsBoolean() || !got[1].get("ok").getAsBoolean() || got[2].get("ok").getAsBoolean()) throw new Exception(got[0] + " " + got[1] + " " + got[2]);
                    err[0] = "";
                } catch (Exception e) {
                    err[0] = e.toString();
                }
            }
        };
        t.start();
        while (t.isAlive()) { // «главный поток игры»
            Studio.tick();
            Thread.sleep(5);
        }
        return err[0] == null ? "оборвалось" : err[0];
    }

    private static JsonObject ask(Socket s, BufferedReader r, String q) throws Exception {
        s.getOutputStream().write((q + "\n").getBytes("UTF-8"));
        return new JsonParser().parse(r.readLine()).getAsJsonObject();
    }

    static byte[] packet(int op, String s) {
        byte[] b = s.getBytes(Nav.UTF8), d = new byte[b.length + 1];
        d[0] = (byte) op;
        System.arraycopy(b, 0, d, 1, b.length);
        return d;
    }

    static Canvas.El find(Canvas c, String id) {
        for (Canvas.El e : c.els) if (e.id.equals(id)) return e;
        throw new IllegalStateException("нет элемента " + id);
    }

    static void press(Canvas c, Canvas.El e) {
        c.click((int) (c.ox + (e.x + e.w / 2) * c.sc), (int) (c.oy + (e.y + e.h / 2) * c.sc), 0);
    }

    private VerifyCanvas() {}
}
