package honoka.loader26;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Студия GPT без клиента (W3-studio, как VerifyCanvas.studio 1.8.9): вход открывается/закрывается по honoka:canvas op 3,
 * studio.json с портом и ключом, сокет только на 127.0.0.1 и только с верным ключом, черновик меню разбирается тем же
 * CanvasView, черновик HUD, картинка ужимается и хранится по sha256, запросы к серверу частями (op 4) и ответ,
 * снимок для Dot (op 7 → canvasc 6), буфер обмена (op 10), уборка черновиков (op 9).
 */
public final class StudioCheck {
    static int n;

    static void ok(boolean c, String what) {
        if (!c) throw new AssertionError(what);
        n++;
        System.out.println("ok " + what);
    }

    static final class Conn implements Closeable {
        final Socket s;
        final BufferedReader in;
        final Writer out;

        Conn(int port, String key) throws IOException {
            s = new Socket(InetAddress.getByName("127.0.0.1"), port);
            s.setSoTimeout(15000);
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            out = new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8);
            out.write(key + "\n");
            out.flush();
        }

        JsonObject ask(String json) throws IOException {
            out.write(json + "\n");
            out.flush();
            String l = in.readLine();
            return l == null ? null : JsonParser.parseString(l).getAsJsonObject();
        }

        public void close() throws IOException {s.close();}
    }

    public static void main(String[] args) throws Exception {
        Gfx.headless = true;
        Path dir = Files.createTempDirectory("studio26");
        Studio.file = dir.resolve("mc189/studio.json").toFile();
        CanvasImages.dir = dir.resolve("mc189/assets");
        List<byte[]> sink = Collections.synchronizedList(new ArrayList<>());
        CanvasView.sink = sink;
        // главный поток игры: дела студии
        Thread pump = new Thread(() -> {
            while (true) {
                Studio.tick();
                try {Thread.sleep(5);} catch (InterruptedException e) {return;}
            }
        }, "check-main");
        pump.setDaemon(true);
        pump.start();
        try {
            ok(!Studio.file.exists() && !Studio.open(), "без разрешения сервера входа нет");
            Channels.handle("canvas", new byte[] {3, 1});
            ok(Studio.open() && Studio.file.isFile(), "canvas op 3 [1]: вход открыт, studio.json записан");
            JsonObject f = JsonParser.parseString(Files.readString(Studio.file.toPath())).getAsJsonObject();
            int port = f.get("port").getAsInt();
            String key = f.get("token").getAsString();
            ok(key.matches("[0-9a-f]{48}") && port > 0, "в studio.json порт и одноразовый ключ (48 hex)");

            // неверный ключ: соединение закрывается без ответа
            try (Conn c = new Conn(port, "0".repeat(48))) {
                ok(c.ask("{\"op\":\"status\"}") == null, "неверный ключ — закрыто без ответа");
            }
            try (Conn c = new Conn(port, "GET /studio HTTP/1.1")) {
                ok(c.ask("{\"op\":\"status\"}") == null, "запрос браузера — закрыто без ответа");
            }
            // не с 127.0.0.1: сокет слушает только петлю
            InetAddress outside = null;
            for (var ni : Collections.list(NetworkInterface.getNetworkInterfaces()))
                if (ni.isUp() && !ni.isLoopback())
                    for (var a : Collections.list(ni.getInetAddresses()))
                        if (a instanceof Inet4Address && !a.isLoopbackAddress()) outside = a;
            if (outside == null) System.out.println("skip: нет внешнего адреса для проверки «не с 127.0.0.1»");
            else {
                boolean refused = false;
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(outside, port), 2000);
                } catch (IOException e) {
                    refused = true;
                }
                ok(refused, "с адреса " + outside.getHostAddress() + " (не петля) подключиться нельзя");
            }

            try (Conn c = new Conn(port, key)) {
                JsonObject r = c.ask("{\"op\":\"status\"}");
                ok(r != null && r.get("ok").getAsBoolean() && r.has("screen_w") && r.get("open").getAsString().isEmpty(), "верный ключ: status");

                // черновик меню — тот же разбор CanvasView
                String doc = """
                    {"id":"shop","w":320,"h":200,"els":[{"type":"rect","w":320,"h":200,"color":"#202530"},
                     {"id":"buy","type":"button","x":10,"y":10,"text":"Купить","action":"cmd:shop buy"},
                     {"id":"t","type":"text","x":10,"y":50,"text":"Магазин","size":12}]}""".replace("\n", ""); // протокол — строка на запрос
                r = c.ask("{\"op\":\"show\",\"doc\":" + doc + "}");
                ok(r.get("ok").getAsBoolean(), "show: черновик показан " + r);
                CanvasView shown = Studio.lastShown, same = CanvasView.parse(doc, false);
                ok(shown != null && shown.draft && shown.id.equals("shop") && shown.els.size() == same.els.size()
                        && shown.els.get(1).action.equals(same.els.get(1).action) && shown.w == same.w, "черновик разобран тем же кодом холста");
                r = c.ask("{\"op\":\"show\",\"doc\":{\"els\":[" + "{},".repeat(600) + "{}]}}");
                ok(!r.get("ok").getAsBoolean() && r.get("error").getAsString().contains("500"), "битый черновик — ошибка автору: " + r.get("error").getAsString());
                // клик по кнопке черновика: серверу ничего (подсказка автору — Studio.note)
                sink.clear();
                shown.size(1280, 720);
                CanvasView.El hit = shown.press((int) (shown.ox + 60 * shown.sc), (int) (shown.oy + 22 * shown.sc));
                ok(hit != null && hit.id.equals("buy") && sink.isEmpty(), "клик по кнопке черновика не шлёт CLICK");

                // черновик HUD
                r = c.ask("{\"op\":\"hud\",\"doc\":{\"els\":[{\"type\":\"rect\",\"w\":10,\"h\":10}]}}");
                ok(r.get("ok").getAsBoolean() && HudCanvas.preview != null && HudCanvas.current() == HudCanvas.preview
                        && !HudCanvas.shown("health") && HudCanvas.shown("hotbar"), "hud: черновик поверх HUD сервера, части по умолчанию");
                r = c.ask("{\"op\":\"hud_close\"}");
                ok(r.get("ok").getAsBoolean() && HudCanvas.preview == null && HudCanvas.shown("health"), "hud_close");

                // картинка: ужимается до 1024, хранится по sha256
                BufferedImage big = new BufferedImage(2000, 1000, BufferedImage.TYPE_INT_ARGB);
                for (int y = 0; y < 1000; y += 7) for (int x = 0; x < 2000; x++) big.setRGB(x, y, 0xFF000000 | x * 977 ^ y * 131);
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                ImageIO.write(big, "png", png);
                r = c.ask("{\"op\":\"image\",\"data\":\"" + Base64.getEncoder().encodeToString(png.toByteArray()) + "\"}");
                String sha = r.get("sha").getAsString();
                byte[] keptBytes = CanvasImages.local(sha);
                ok(r.get("w").getAsInt() == 1024 && r.get("h").getAsInt() == 512 && keptBytes != null
                        && CanvasImages.sha(keptBytes).equals(sha) && Files.isRegularFile(CanvasImages.dir.resolve(sha)), "image: 2000×1000 → 1024×512, sha256 " + sha.substring(0, 12));

                // запрос к серверу частями (op 4) — ответ модуля (canvas op 4 «номер json»)
                Thread server = answer(sink);
                String big2 = "x".repeat(70_000);
                r = c.ask("{\"op\":\"server\",\"req\":{\"op\":\"save\",\"pad\":\"" + big2 + "\"}}");
                server.join(5000);
                ok(r.get("ok").getAsBoolean() && r.get("got").getAsInt() == ("{\"op\":\"save\",\"pad\":\"" + big2 + "\"}").length()
                        && r.get("parts").getAsInt() == 3 && r.get("kind").getAsInt() == 0, "server: 3 части по 30000, ответ модуля дошёл");
                server = answer(sink);
                r = c.ask("{\"op\":\"upload\",\"sha\":\"" + sha + "\"}");
                server.join(5000);
                ok(r.get("ok").getAsBoolean() && r.get("kind").getAsInt() == 1 && r.get("got").getAsInt() == keptBytes.length, "upload: картинка черновика ушла серверу");
                r = c.ask("{\"op\":\"upload\",\"sha\":\"" + "a".repeat(64) + "\"}");
                ok(!r.get("ok").getAsBoolean(), "upload чужой картинки — ошибка");

                r = c.ask("{\"op\":\"shot\"}");
                ok(!r.get("ok").getAsBoolean() && r.get("error").getAsString().contains("не открыто"), "shot без открытого меню — ошибка");
                r = c.ask("{\"op\":\"fly\"}");
                ok(!r.get("ok").getAsBoolean() && r.get("error").getAsString().contains("fly"), "неизвестное действие — ошибка");
                r = c.ask("{\"op\":\"close\"}");
                ok(r.get("ok").getAsBoolean(), "close");
            }

            // снимок для Dot: op 7 → canvasc 6 (меню закрыто — отказ текстом)
            sink.clear();
            Channels.handle("canvas", ByteBuffer.allocate(6).put((byte) 7).putInt(77).put((byte) 0).array());
            byte[] s6 = sink.isEmpty() ? new byte[0] : sink.get(0);
            ByteBuffer sb = ByteBuffer.wrap(s6);
            ok(s6.length > 13 && sb.get() == 6 && sb.getInt() == 77 && sb.getInt() == 0 && sb.getInt() == 0
                    && new String(s6, 13, s6.length - 13, StandardCharsets.UTF_8).contains("не открыто"), "op 7: отказ снимка → canvasc 6 (номер 77, всего 0, текст)");
            // PNG снимка: ширина до 1280, цвета на месте
            int[] px = new int[2560 * 4];
            Arrays.fill(px, 0xFF336699);
            BufferedImage shot = ImageIO.read(new ByteArrayInputStream(Studio.png(px, 2560, 4)));
            ok(shot.getWidth() == 1280 && shot.getHeight() == 2 && (shot.getRGB(5, 1) & 0xFFFFFF) == 0x336699, "снимок: PNG до 1280 точек");

            // буфер обмена (op 10), черновик HUD с сервера (op 8), уборка (op 9)
            Channels.handle("canvas", Channels.canvas(10, "Привет, Dot: меню shop"));
            ok("Привет, Dot: меню shop".equals(Studio.lastCopy), "op 10: текст в буфер обмена");
            Channels.handle("canvas", Channels.canvas(8, "{\"hide\":[\"hotbar\"],\"els\":[]}"));
            ok(HudCanvas.preview != null && !HudCanvas.shown("hotbar") && HudCanvas.shown("health"), "op 8: черновик HUD с сервера");
            Channels.handle("canvas", Channels.canvas(8, "{broken"));
            ok(HudCanvas.preview != null, "op 8: битый черновик HUD не роняет");
            Channels.handle("canvas", new byte[] {9});
            ok(HudCanvas.preview == null, "op 9: черновики убраны");

            // закрыть вход: файл удалён, порт закрыт; новое включение — новый ключ
            Channels.handle("canvas", new byte[] {3, 0});
            boolean closed = false;
            try (Socket s = new Socket("127.0.0.1", port)) {
                s.setSoTimeout(2000);
                closed = s.getInputStream().read() < 0;
            } catch (IOException e) {
                closed = true;
            }
            ok(!Studio.open() && !Studio.file.exists() && closed, "canvas op 3 [0]: вход закрыт, studio.json удалён");
            Channels.handle("canvas", new byte[] {3, 1});
            String key2 = JsonParser.parseString(Files.readString(Studio.file.toPath())).getAsJsonObject().get("token").getAsString();
            ok(!key2.equals(key), "новое включение — новый ключ");
            Channels.clear();
            ok(!Studio.open() && !Studio.file.exists(), "новое подключение (Channels.clear) закрывает вход");
            System.out.println("StudioCheck: " + n + " проверок прошли");
        } finally {
            Studio.enable(false);
            Gfx.headless = false;
            CanvasView.sink = null;
            Studio.file = null;
            CanvasImages.dir = null;
            pump.interrupt();
        }
    }

    /** Модуль canvas сервера: собрать части op 4 и ответить «номер {got, parts, kind}» через honoka:canvas op 4. */
    static Thread answer(List<byte[]> sink) {
        sink.clear();
        Thread t = new Thread(() -> {
            long end = System.currentTimeMillis() + 5000;
            int parts = 0, got = 0;
            while (System.currentTimeMillis() < end) {
                byte[] p;
                synchronized (sink) {p = sink.isEmpty() ? null : sink.remove(0);}
                if (p == null) {
                    try {Thread.sleep(2);} catch (InterruptedException e) {return;}
                    continue;
                }
                ByteBuffer b = ByteBuffer.wrap(p);
                if (b.get() != 4) continue;
                int kind = b.get(), id = b.getInt(), at = b.getInt(), total = b.getInt();
                if (at != got || p.length - 14 > Studio.CHUNK) throw new AssertionError("часть " + at + "/" + got);
                got += p.length - 14;
                parts++;
                if (got == total) {
                    Channels.handle("canvas", Channels.canvas(4, id + " {\"ok\":true,\"got\":" + got + ",\"parts\":" + parts + ",\"kind\":" + kind + "}"));
                    return;
                }
            }
        }, "check-server");
        t.start();
        return t;
    }
}
