package mc189.loader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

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
 * Вход для плагина GPT (docs/GPT-MENU.md, tools/gpt-menu): плагин работает на этом же компьютере и рисует черновик меню
 * прямо в игре. Открыт только тому, кому сервер разрешил (право canvas и /ui studio on), только на 127.0.0.1; порт и
 * одноразовый ключ — в файле &lt;игра&gt;/mc189/studio.json. Протокол: первая строка — ключ, дальше по строке JSON
 * {op, …} → строка JSON {ok, …}. Без верной первой строки соединение закрывается: страница в браузере не достучится.
 */
final class Studio {
    static final int MAX_LINE = 24 << 20, MAX_IMAGE = 1_500_000, CHUNK = 30_000;
    private static volatile ServerSocket srv;
    private static volatile String token;
    /** дела для главного потока игры */
    private static final Queue<FutureTask<?>> todo = new ConcurrentLinkedQueue<FutureTask<?>>();
    /** ждут снимка холста */
    private static final Queue<ArrayBlockingQueue<byte[]>> shots = new ConcurrentLinkedQueue<ArrayBlockingQueue<byte[]>>();
    /** номер запроса к серверу → ждущий ответа */
    private static final Map<Integer, ArrayBlockingQueue<String>> waits = new ConcurrentHashMap<Integer, ArrayBlockingQueue<String>>();
    private static final AtomicInteger seq = new AtomicInteger(1);

    /** Файл с портом и ключом (проверка без игры задаёт свой). */
    static File file;

    static File file() {
        return file != null ? file : new File(net.minecraft.launchwrapper.Launch.minecraftHome, "mc189/studio.json");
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
                HudLayer.closePreview();
                System.out.println("[studio] вход для плагина закрыт");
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
            Files.write(f.toPath(), o.toString().getBytes(Nav.UTF8));
            f.deleteOnExit();
            daemon("studio", new Runnable() {
                public void run() {
                    while (srv == s) {
                        try {
                            final Socket c = s.accept();
                            daemon("studio-client", new Runnable() {
                                public void run() {
                                    serve(c);
                                }
                            });
                        } catch (IOException e) {
                            return;
                        }
                    }
                }
            });
            System.out.println("[studio] вход для плагина открыт: 127.0.0.1:" + s.getLocalPort());
        } catch (Throwable e) {
            System.err.println("[studio] " + e);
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
        return new String(o.toByteArray(), Nav.UTF8).trim();
    }

    private static void serve(Socket c) {
        try {
            c.setSoTimeout(5000);
            InputStream in = new BufferedInputStream(c.getInputStream(), 65536);
            OutputStream out = c.getOutputStream();
            String t = token, got = line(in, 200);
            if (t == null || got == null || !MessageDigest.isEqual(t.getBytes(Nav.UTF8), got.getBytes(Nav.UTF8))) return;
            c.setSoTimeout(0);
            for (String l; t.equals(token) && (l = line(in, MAX_LINE)) != null; ) {
                JsonObject r;
                try {
                    r = handle(new JsonParser().parse(l).getAsJsonObject());
                    if (!r.has("ok")) r.addProperty("ok", true);
                } catch (Throwable e) {
                    Throwable q = e;
                    while (q instanceof ExecutionException && q.getCause() != null) q = q.getCause();
                    r = new JsonObject();
                    r.addProperty("ok", false);
                    r.addProperty("error", q.getMessage() == null ? q.toString() : q.getMessage());
                }
                out.write((r + "\n").getBytes(Nav.UTF8));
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

    /** Выполнить в главном потоке игры (тик или кадр). */
    private static void main(Callable<Object> c) throws Exception {
        FutureTask<Object> f = new FutureTask<Object>(c);
        todo.add(f);
        try {
            f.get(8, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            f.cancel(false);
            throw new IOException("игра не отвечает: возможно, грузит мир или открыт режим 26.3");
        }
    }

    /** Из тика игрока и кадра холста (главный поток). */
    static void tick() {
        for (FutureTask<?> f; (f = todo.poll()) != null; ) f.run();
    }

    static JsonObject handle(final JsonObject q) throws Exception {
        final JsonObject r = new JsonObject();
        String op = Canvas.s(q, "op", "");
        if (op.equals("status")) {
            main(new Callable<Object>() {
                public Object call() {
                    r.addProperty("screen_w", org.lwjgl.opengl.Display.getWidth());
                    r.addProperty("screen_h", org.lwjgl.opengl.Display.getHeight());
                    r.addProperty("open", Screens.current == null ? "" : Screens.current.id());
                    return null;
                }
            });
        } else if (op.equals("show")) {
            final Canvas c = Canvas.parse(q.get("doc").toString(), true);
            main(new Callable<Object>() {
                public Object call() throws Exception {
                    if (!Screens.headless && Screens.playerDead()) throw new IOException("игрок мёртв — сначала возродитесь");
                    Window w = Screens.current;
                    // поверх готового меню: сервер должен узнать, что оно закрыто
                    if (w instanceof Canvas && !((Canvas) w).draft) Screens.close(w);
                    Canvas.show(c);
                    return null;
                }
            });
        } else if (op.equals("close")) {
            main(new Callable<Object>() {
                public Object call() {
                    Window w = Screens.current;
                    if (w instanceof Canvas && ((Canvas) w).draft) Screens.close(w);
                    return null;
                }
            });
        } else if (op.equals("hud")) { // черновик HUD: видит только автор
            final String doc = q.get("doc").toString();
            main(new Callable<Object>() {
                public Object call() {
                    HudLayer.preview(doc);
                    return null;
                }
            });
        } else if (op.equals("hud_close")) {
            HudLayer.closePreview();
        } else if (op.equals("shot") && Canvas.b(q, "hud", false)) {
            Thread.sleep((long) Math.max(0, Math.min(3000, Canvas.n(q, "wait", 0))));
            ArrayBlockingQueue<byte[]> s = new ArrayBlockingQueue<byte[]>(1);
            hudShots.add(s);
            byte[] png = s.poll(8, TimeUnit.SECONDS);
            hudShots.remove(s);
            if (png == null) throw new IOException("снимок не получился: игрок не в мире, игра свёрнута или HUD скрыт (F1)");
            r.addProperty("png", Base64.getEncoder().encodeToString(png));
        } else if (op.equals("shot")) {
            Thread.sleep((long) Math.max(0, Math.min(3000, Canvas.n(q, "wait", 0)))); // дать элементам появиться
            if (!(Screens.current instanceof Canvas)) throw new IOException("меню сейчас не открыто: его закрыли в игре");
            ArrayBlockingQueue<byte[]> s = new ArrayBlockingQueue<byte[]>(1);
            shots.add(s);
            byte[] png = s.poll(8, TimeUnit.SECONDS);
            if (png == null) throw new IOException("снимок не получился: игра свёрнута?");
            r.addProperty("png", Base64.getEncoder().encodeToString(png));
        } else if (op.equals("image")) {
            byte[] d = image(Base64.getDecoder().decode(q.get("data").getAsString()), r);
            r.addProperty("sha", Assets.keep(d));
        } else if (op.equals("upload")) { // картинка черновика — на сервер
            String sha = Canvas.s(q, "sha", "");
            byte[] d = Assets.local(sha);
            if (d == null) throw new IOException("картинки " + sha + " нет на этом компьютере — добавьте её заново");
            return new JsonParser().parse(request(1, d)).getAsJsonObject();
        } else if (op.equals("server")) {
            return new JsonParser().parse(request(0, q.get("req").toString().getBytes(Nav.UTF8))).getAsJsonObject();
        } else {
            throw new IOException("не знаю действия «" + op + "»");
        }
        return r;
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

    /** Запрос модулю canvas на сервере частями; ответ — его JSON. */
    static String request(int kind, byte[] d) throws Exception {
        int id = seq.getAndIncrement();
        ArrayBlockingQueue<String> w = new ArrayBlockingQueue<String>(1);
        waits.put(id, w);
        try {
            for (int at = 0; at < d.length; at += CHUNK) {
                int n = Math.min(CHUNK, d.length - at);
                ByteBuffer b = ByteBuffer.allocate(13 + n);
                b.put((byte) kind).putInt(id).putInt(at).putInt(d.length).put(d, at, n);
                Canvas.send(4, b.array());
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

    /** Снимок для Dot (через сервер): кадр меню или HUD → MC189|CanvasC 6 частями. */
    static void remoteShot(final int req, final boolean hud) {
        if (!hud && !(Screens.current instanceof Canvas)) {
            shotFail(req, "меню на экране не открыто: игрок его закрыл");
            return;
        }
        final ArrayBlockingQueue<byte[]> q = new ArrayBlockingQueue<byte[]>(1);
        (hud ? hudShots : shots).add(q);
        daemon("studio-remote-shot", new Runnable() {
            public void run() {
                try {
                    byte[] png = q.poll(8, TimeUnit.SECONDS);
                    if (png == null) {
                        (hud ? hudShots : shots).remove(q);
                        shotFail(req, hud ? "снимок не получился: игрок не в мире или HUD скрыт (F1)" : "снимок не получился: игра свёрнута?");
                        return;
                    }
                    for (int at = 0; at < png.length; at += CHUNK) {
                        int n = Math.min(CHUNK, png.length - at);
                        ByteBuffer b = ByteBuffer.allocate(12 + n);
                        b.putInt(req).putInt(at).putInt(png.length).put(png, at, n);
                        Canvas.send(6, b.array());
                    }
                } catch (InterruptedException ignored) {
                }
            }
        });
    }

    private static void shotFail(int req, String why) {
        byte[] t = why.getBytes(Nav.UTF8);
        ByteBuffer b = ByteBuffer.allocate(12 + t.length);
        b.putInt(req).putInt(0).putInt(0).put(t);
        Canvas.send(6, b.array());
    }

    /** Текст — в буфер обмена (GuiScreen.setClipboardString) и оповещение. */
    static void copy(String text) {
        try {
            if (!Screens.headless) Class.forName("axu", false, net.minecraft.launchwrapper.Launch.classLoader).getMethod("e", String.class).invoke(null, text);
            lastCopy = text;
            Notices.add("good", "Скопировано", "Вставьте в чат Dot (Ctrl+V)");
        } catch (Throwable t) {
            System.err.println("[studio] буфер обмена: " + t);
        }
    }

    /** что последним положили в буфер (для проверки без игры) */
    static volatile String lastCopy;

    /** Подсказка автору черновика: что сделает кнопка после сохранения. */
    static void note(String s) {
        Notices.add("info", "Черновик", s + ". Сработает после сохранения");
    }

    /** ждут снимка HUD */
    private static final Queue<ArrayBlockingQueue<byte[]>> hudShots = new ConcurrentLinkedQueue<ArrayBlockingQueue<byte[]>>();

    static boolean wantsHudShot() {
        return !hudShots.isEmpty();
    }

    static void afterHud(int w, int h) {
        ArrayBlockingQueue<byte[]> s = hudShots.poll();
        if (s != null && w > 0 && h > 0) snap(s, w, h);
    }

    /** Кадр холста готов: снять его тому, кто ждёт (буфер кадра ещё привязан). */
    static void afterDraw(final int w, final int h) {
        tick();
        if (shots.isEmpty() || w <= 0 || h <= 0) return;
        snap(shots.poll(), w, h);
    }

    private static void snap(final ArrayBlockingQueue<byte[]> s, final int w, final int h) {
        final ByteBuffer b = BufferUtils.createByteBuffer(w * h * 4);
        int pack = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, w, h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, pack);
        daemon("studio-shot", new Runnable() { // сжатие — не в кадре игры
            public void run() {
                try {
                    BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
                    int[] row = new int[w];
                    for (int y = 0; y < h; y++) {
                        for (int x = 0; x < w; x++) {
                            int i = ((h - 1 - y) * w + x) * 4;
                            row[x] = (b.get(i) & 255) << 16 | (b.get(i + 1) & 255) << 8 | b.get(i + 2) & 255;
                        }
                        im.setRGB(0, y, w, 1, row, 0, w);
                    }
                    double k = Math.min(1, 1280.0 / w);
                    BufferedImage o = new BufferedImage((int) (w * k), Math.max(1, (int) (h * k)), BufferedImage.TYPE_INT_RGB);
                    Graphics2D g = o.createGraphics();
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.drawImage(im, 0, 0, o.getWidth(), o.getHeight(), null);
                    g.dispose();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    ImageIO.write(o, "png", out);
                    s.offer(out.toByteArray());
                } catch (Exception e) {
                    System.err.println("[studio] снимок: " + e);
                }
            }
        });
    }

    private Studio() {}
}
