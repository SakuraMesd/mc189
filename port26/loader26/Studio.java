package honoka.loader26;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Перенос Studio.java 1.8.9 (docs/GPT-MENU.md, docs/DOT-STUDIO.md): вход для плагина GPT на этом же компьютере — он рисует
 * черновик меню и HUD прямо в игре. Открыт только тому, кому сервер разрешил (право canvas и /ui studio on → honoka:canvas
 * op 3), только на 127.0.0.1; порт и одноразовый ключ — в файле &lt;игра&gt;/mc189/studio.json. Протокол: первая строка — ключ,
 * дальше по строке JSON {op, …} → строка JSON {ok, …}. Без верной первой строки соединение закрывается.
 * Снимки для Dot — honoka:canvasc op 6 частями; сообщение для Dot — в буфер обмена (honoka:canvas op 10).
 * Отличие 26.4.1: кадр снимается из главной цели отрисовки (Screenshot.takeScreenshot) — последний готовый кадр с меню и HUD,
 * а не glReadPixels сразу после кадра холста; дела для главного потока — через Minecraft.execute.
 */
final class Studio {
    static final int MAX_LINE = 24 << 20, MAX_IMAGE = 1_500_000, CHUNK = 30_000;
    private static volatile ServerSocket srv;
    private static volatile String token;
    /** дела для главного потока игры */
    private static final Queue<FutureTask<?>> todo = new ConcurrentLinkedQueue<>();
    /** номер запроса к серверу → ждущий ответа */
    private static final Map<Integer, ArrayBlockingQueue<String>> waits = new ConcurrentHashMap<>();
    private static final AtomicInteger seq = new AtomicInteger(1);

    /** Файл с портом и ключом (проверка без игры задаёт свой). */
    static File file;

    static File file() {
        return file != null ? file : new File(Minecraft.getInstance().gameDirectory, "mc189/studio.json");
    }

    static boolean open() {
        return srv != null;
    }

    static synchronized void enable(boolean on) {
        if (on == (srv != null)) return;
        try {
            if (!on) {
                ServerSocket s = srv;
                srv = null;
                token = null;
                s.close();
                file().delete();
                Log.line("[studio] вход для плагина закрыт");
                return;
            }
            byte[] r = new byte[24];
            new SecureRandom().nextBytes(r);
            StringBuilder t = new StringBuilder();
            for (byte b : r) t.append(String.format("%02x", b & 255));
            token = t.toString();
            final ServerSocket s = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
            srv = s;
            JsonObject o = new JsonObject();
            o.addProperty("port", s.getLocalPort());
            o.addProperty("token", token);
            File f = file();
            f.getParentFile().mkdirs();
            Files.write(f.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
            f.deleteOnExit();
            daemon("studio", () -> {
                while (srv == s) {
                    try {
                        final Socket c = s.accept();
                        daemon("studio-client", () -> serve(c));
                    } catch (IOException e) {
                        return;
                    }
                }
            });
            Log.line("[studio] вход для плагина открыт: 127.0.0.1:" + s.getLocalPort());
        } catch (Throwable e) {
            Log.line("[studio] " + e);
            srv = null;
        }
    }

    private static void daemon(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    private static String line(InputStream in, int max) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0) return null;
            if (o.size() >= max) throw new IOException("строка слишком длинная");
            o.write(c);
        }
        return o.toString(StandardCharsets.UTF_8).trim();
    }

    private static void serve(Socket c) {
        try {
            c.setSoTimeout(5000);
            InputStream in = new BufferedInputStream(c.getInputStream(), 65536);
            OutputStream out = c.getOutputStream();
            String t = token, got = line(in, 200);
            if (t == null || got == null || !MessageDigest.isEqual(t.getBytes(StandardCharsets.UTF_8), got.getBytes(StandardCharsets.UTF_8))) return;
            c.setSoTimeout(0);
            for (String l; t.equals(token) && (l = line(in, MAX_LINE)) != null; ) {
                JsonObject r;
                try {
                    r = handle(JsonParser.parseString(l).getAsJsonObject());
                    if (!r.has("ok")) r.addProperty("ok", true);
                } catch (Throwable e) {
                    Throwable q = e;
                    while (q instanceof ExecutionException && q.getCause() != null) q = q.getCause();
                    r = new JsonObject();
                    r.addProperty("ok", false);
                    r.addProperty("error", q.getMessage() == null ? q.toString() : q.getMessage());
                }
                out.write((r + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (IOException ignored) {
        } finally {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Выполнить в главном потоке игры. */
    private static void main(Callable<Object> c) throws Exception {
        FutureTask<Object> f = new FutureTask<>(c);
        todo.add(f);
        if (!Gfx.headless) Minecraft.getInstance().execute(Studio::tick);
        try {
            f.get(8, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            f.cancel(false);
            throw new IOException("игра не отвечает: возможно, грузит мир");
        }
    }

    /** Главный поток (Minecraft.execute; проверка без игры зовёт сама). */
    static void tick() {
        for (FutureTask<?> f; (f = todo.poll()) != null; ) f.run();
    }

    static String s(JsonObject o, String k, String d) {
        return Channels.get(o, k, d);
    }

    static double n(JsonObject o, String k, double d) {
        try {
            return o.has(k) ? o.get(k).getAsDouble() : d;
        } catch (RuntimeException e) {
            return d;
        }
    }

    static boolean b(JsonObject o, String k, boolean d) {
        try {
            return o.has(k) ? o.get(k).getAsBoolean() : d;
        } catch (RuntimeException e) {
            return d;
        }
    }

    /** последний показанный черновик меню (проверка без окна) */
    static volatile CanvasView lastShown;

    static JsonObject handle(final JsonObject q) throws Exception {
        final JsonObject r = new JsonObject();
        String op = s(q, "op", "");
        if (op.equals("status")) {
            main(() -> {
                var w = Gfx.headless ? null : Minecraft.getInstance().getWindow();
                r.addProperty("screen_w", w == null ? 0 : w.getWidth());
                r.addProperty("screen_h", w == null ? 0 : w.getHeight());
                Win cur = ModuleScreen.currentWin();
                r.addProperty("open", cur == null ? "" : cur.id());
                return null;
            });
        } else if (op.equals("show")) {
            final CanvasView c = CanvasView.parse(q.get("doc").toString(), true);
            main(() -> {
                if (playerDead()) throw new IOException("игрок мёртв — сначала возродитесь");
                // поверх готового меню: сервер должен узнать, что оно закрыто
                if (ModuleScreen.currentWin() instanceof CanvasView w && !w.draft) ModuleScreen.closeWin(w);
                lastShown = c;
                ModuleScreen.showCanvas(c);
                return null;
            });
        } else if (op.equals("close")) {
            main(() -> {
                closeDraft();
                return null;
            });
        } else if (op.equals("hud")) { // черновик HUD: видит только автор
            final String doc = q.get("doc").toString();
            main(() -> {
                HudCanvas.preview(doc);
                return null;
            });
        } else if (op.equals("hud_close")) {
            HudCanvas.closePreview();
        } else if (op.equals("shot")) {
            boolean hud = b(q, "hud", false);
            Thread.sleep((long) Math.max(0, Math.min(3000, n(q, "wait", 0)))); // дать элементам появиться
            if (!hud && !(ModuleScreen.currentWin() instanceof CanvasView))
                throw new IOException("меню сейчас не открыто: его закрыли в игре");
            ArrayBlockingQueue<byte[]> s = new ArrayBlockingQueue<>(1);
            main(() -> {
                grab(hud, s);
                return null;
            });
            byte[] png = s.poll(8, TimeUnit.SECONDS);
            if (png == null || png.length == 0)
                throw new IOException(hud ? "снимок не получился: игрок не в мире, игра свёрнута или HUD скрыт (F1)" : "снимок не получился: игра свёрнута?");
            r.addProperty("png", Base64.getEncoder().encodeToString(png));
        } else if (op.equals("image")) {
            byte[] d = image(Base64.getDecoder().decode(q.get("data").getAsString()), r);
            r.addProperty("sha", CanvasImages.keep(d));
        } else if (op.equals("upload")) { // картинка черновика — на сервер
            String sha = s(q, "sha", "");
            byte[] d = CanvasImages.local(sha);
            if (d == null) throw new IOException("картинки " + sha + " нет на этом компьютере — добавьте её заново");
            return JsonParser.parseString(request(1, d)).getAsJsonObject();
        } else if (op.equals("server")) {
            return JsonParser.parseString(request(0, q.get("req").toString().getBytes(StandardCharsets.UTF_8))).getAsJsonObject();
        } else {
            throw new IOException("не знаю действия «" + op + "»");
        }
        return r;
    }

    static boolean playerDead() {
        if (Gfx.headless) return false;
        var p = Minecraft.getInstance().player;
        return p != null && p.isDeadOrDying();
    }

    static void closeDraft() {
        if (ModuleScreen.currentWin() instanceof CanvasView w && w.draft) ModuleScreen.closeWin(w);
    }

    /**
     * honoka:canvas с сервера (главный поток; Canvas.onPayload 1.8.9): 3 STUDIO байт вкл | 4 ответ «номер json» |
     * 7 SHOT i32 номер, байт hud | 8 HUD-черновик json (пусто — убрать) | 9 убрать черновики | 10 COPY текст. true — разобрано.
     */
    static boolean onPayload(int op, byte[] d, String s) {
        switch (op) {
            case 3 -> enable(d.length > 1 && d[1] == 1);
            case 4 -> result(s);
            case 7 -> {
                if (d.length >= 6) remoteShot(ByteBuffer.wrap(d, 1, 4).getInt(), d[5] == 1);
            }
            case 8 -> {
                if (s.isEmpty()) HudCanvas.closePreview();
                else {
                    try {
                        HudCanvas.preview(s);
                    } catch (RuntimeException e) {
                        Log.line("[canvas] HUD не разобрался: " + e);
                    }
                }
            }
            case 9 -> {
                HudCanvas.closePreview();
                closeDraft();
            }
            case 10 -> copy(s);
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Привести картинку к разумному размеру: до 1024 точек, PNG (большая непрозрачная — JPEG). */
    static byte[] image(byte[] d, JsonObject info) throws IOException {
        BufferedImage im = ImageIO.read(new ByteArrayInputStream(d));
        if (im == null) throw new IOException("картинка не разобралась: нужны PNG или JPG");
        double k = Math.min(1, 1024.0 / Math.max(im.getWidth(), im.getHeight()));
        for (int step = 0; ; step++) {
            int w = Math.max(1, (int) Math.round(im.getWidth() * k)), h = Math.max(1, (int) Math.round(im.getHeight() * k));
            boolean jpg = step % 2 == 1 && !im.getColorModel().hasAlpha();
            BufferedImage o = new BufferedImage(w, h, jpg ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = o.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(im, 0, 0, w, h, null);
            g.dispose();
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            ImageIO.write(o, jpg ? "jpg" : "png", b);
            if (b.size() <= MAX_IMAGE) {
                info.addProperty("w", w);
                info.addProperty("h", h);
                return b.toByteArray();
            }
            if (step % 2 == 1) k *= 0.75;
        }
    }

    /** Запрос модулю canvas на сервере частями (honoka:canvasc op 4); ответ — его JSON. */
    static String request(int kind, byte[] d) throws Exception {
        int id = seq.getAndIncrement();
        ArrayBlockingQueue<String> w = new ArrayBlockingQueue<>(1);
        waits.put(id, w);
        try {
            for (int at = 0; at < d.length; at += CHUNK) {
                int n = Math.min(CHUNK, d.length - at);
                ByteBuffer b = ByteBuffer.allocate(13 + n);
                b.put((byte) kind).putInt(id).putInt(at).putInt(d.length).put(d, at, n);
                CanvasView.sendRaw(4, b.array());
            }
            String s = w.poll(20, TimeUnit.SECONDS);
            if (s == null) throw new IOException("сервер не ответил");
            return s;
        } finally {
            waits.remove(id);
        }
    }

    /** Ответ сервера: «номер json». */
    static void result(String s) {
        int i = s.indexOf(' ');
        if (i < 0) return;
        try {
            ArrayBlockingQueue<String> w = waits.get(Integer.parseInt(s.substring(0, i)));
            if (w != null) w.offer(s.substring(i + 1));
        } catch (NumberFormatException ignored) {
        }
    }

    /** Снимок для Dot (через сервер): кадр меню или HUD → honoka:canvasc 6 частями. */
    static void remoteShot(final int req, final boolean hud) {
        if (!hud && !(ModuleScreen.currentWin() instanceof CanvasView)) {
            shotFail(req, "меню на экране не открыто: игрок его закрыл");
            return;
        }
        final ArrayBlockingQueue<byte[]> q = new ArrayBlockingQueue<>(1);
        grab(hud, q);
        daemon("studio-remote-shot", () -> {
            try {
                byte[] png = q.poll(8, TimeUnit.SECONDS);
                if (png == null || png.length == 0) {
                    shotFail(req, hud ? "снимок не получился: игрок не в мире или HUD скрыт (F1)" : "снимок не получился: игра свёрнута?");
                    return;
                }
                for (int at = 0; at < png.length; at += CHUNK) {
                    int n = Math.min(CHUNK, png.length - at);
                    ByteBuffer b = ByteBuffer.allocate(12 + n);
                    b.putInt(req).putInt(at).putInt(png.length).put(png, at, n);
                    CanvasView.sendRaw(6, b.array());
                }
            } catch (InterruptedException ignored) {
            }
        });
    }

    static void shotFail(int req, String why) {
        byte[] t = why.getBytes(StandardCharsets.UTF_8);
        ByteBuffer b = ByteBuffer.allocate(12 + t.length);
        b.putInt(req).putInt(0).putInt(0).put(t);
        CanvasView.sendRaw(6, b.array());
    }

    /** что последним положили в буфер (для проверки без игры) */
    static volatile String lastCopy;

    /** Текст — в буфер обмена (KeyboardHandler.setClipboard) и оповещение. */
    static void copy(String text) {
        try {
            if (!Gfx.headless) Minecraft.getInstance().keyboardHandler.setClipboard(text);
            lastCopy = text;
            Toasts.add("good", "Скопировано", "Вставьте в чат Dot (Ctrl+V)");
        } catch (Throwable t) {
            Log.line("[studio] буфер обмена: " + t);
        }
    }

    /** Подсказка автору черновика: что сделает кнопка после сохранения. */
    static void note(String s) {
        Toasts.add("info", "Черновик", s + ". Сработает после сохранения");
    }

    /**
     * Снять кадр (главный поток): последний готовый кадр главной цели — мир, HUD и окно холста, как их видит игрок.
     * Готовый PNG (до 1280 точек в ширину) — в s; не вышло — пустой массив.
     */
    static void grab(boolean hud, ArrayBlockingQueue<byte[]> s) {
        if (Gfx.headless) {
            s.offer(new byte[0]);
            return;
        }
        var mc = Minecraft.getInstance();
        if (hud && (mc.player == null || mc.level == null)) {
            s.offer(new byte[0]);
            return;
        }
        try {
            net.minecraft.client.Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), img -> {
                int w, h;
                int[] px;
                try (NativeImage n = img) {
                    w = n.getWidth();
                    h = n.getHeight();
                    px = n.getPixels(); // ARGB, строки сверху вниз
                } catch (Throwable e) {
                    Log.line("[studio] снимок: " + e);
                    s.offer(new byte[0]);
                    return;
                }
                daemon("studio-shot", () -> s.offer(png(px, w, h))); // сжатие — не в кадре игры
            });
        } catch (Throwable e) {
            Log.line("[studio] снимок: " + e);
            s.offer(new byte[0]);
        }
    }

    /** Пиксели ARGB w×h → PNG шириной до 1280 (как Studio.snap 1.8.9); ошибка — пустой массив. */
    static byte[] png(int[] px, int w, int h) {
        try {
            if (w <= 0 || h <= 0) return new byte[0];
            BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            im.setRGB(0, 0, w, h, px, 0, w);
            double k = Math.min(1, 1280.0 / w);
            BufferedImage o = new BufferedImage(Math.max(1, (int) (w * k)), Math.max(1, (int) (h * k)), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = o.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(im, 0, 0, o.getWidth(), o.getHeight(), null);
            g.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(o, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            Log.line("[studio] снимок: " + e);
            return new byte[0];
        }
    }

    private Studio() {}
}
