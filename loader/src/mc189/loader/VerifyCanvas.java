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

    static boolean run(int W, int H) throws Exception {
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
        System.out.println("VERIFY: холст меню (вкладки, клик, обновление, вход плагина" + (bad.isEmpty() ? "" : ": " + bad) + ") → game/ui-canvas-test.png — " + (ok ? "верно" : "НЕВЕРНО"));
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
