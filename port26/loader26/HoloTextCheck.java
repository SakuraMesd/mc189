package honoka.loader26;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import honoka.loader26.kit.GL11;
import honoka.loader26.mods.holo.Assets;
import honoka.loader26.mods.holo.InWorld;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;

/**
 * Голограммы без окна (как Holo/World 1.8.9): разбор всех тегов разметки и слоёв, рисунок тем же кодом, что в мире
 * (InWorld → части GL), растеризуется в картинку; снимки — в папку args[0]. Ресурсы: картинки из пакета, TTF и видео
 * по sha (assets), докачка частями honoka:assetc/asset, мип-уровни, кадры видео из своего потока.
 */
final class HoloTextCheck {
    static Path shots;
    static int n;

    public static void main(String[] args) throws Exception {
        System.setProperty("joml.nounsafe", "true");
        honoka.loader26.kit.Gfx.headless = true;
        shots = Path.of(args.length > 0 ? args[0] : "holo-shots");
        Files.createDirectories(shots);
        Path cache = Files.createTempDirectory("holo-assets");
        Assets.dir = cache.toFile();
        List<byte[]> sent = new ArrayList<>();
        Assets.out = (ch, b) -> {
            if (!ch.equals("assetc")) throw new AssertionError("канал " + ch);
            sent.add(b);
        };
        String ttf = Assets.hex(Files.readAllBytes(Path.of(args.length > 1 ? args[1] : "../launcher26/assets/ui/fonts/Monocraft.ttf")));
        Assets.put(Files.readAllBytes(Path.of(args.length > 1 ? args[1] : "../launcher26/assets/ui/fonts/Monocraft.ttf")));
        String red = b64(img(8, 4, 0xFFFF0000)), mjv = Assets.put(video(new int[] {0xFFFF0000, 0xFF0000FF}, 1f));

        // 1. Цвета, градиент, жирный, тень, подчёркивание, зачёркивание; фон и рамка
        var a = simple("{\"lines\":[\"&aЗелёный <b>жир</b> <u>под</u> <s>зач</s>\",\"<gradient:#ff0000:#0000ff>ГРАДИЕНТ</gradient>\"],"
            + "\"bg\":{\"color\":\"#102030\",\"alpha\":1,\"border\":0.1,\"border_color\":\"#ffffff\"}}", null);
        var p = InWorld.paint(a, 0, 0, 1, .25);
        BufferedImage im = shot("01-colors", p, 40);
        need(has(im, c -> c == 0xFF55FF55), "&a зелёный");
        need(has(im, c -> c == 0xFF153F15), "тень цвет/4");
        need(has(im, c -> r(c) > 200 && g(c) < 60 && b(c) < 60) && has(im, c -> b(c) > 200 && r(c) < 60 && g(c) < 60), "градиент");
        need(has(im, c -> c == 0xFF102030) && has(im, c -> c == 0xFFFFFFFF), "фон и рамка");

        // 2. <img:имя[:высота]> в строке: картинка из пакета, высота 2 строки, ширина по пропорции (8×4 → 4 строки)
        var b = simple("{\"lines\":[\"x<img:red.png:2>y\"],\"bg\":{\"on\":false}}", "{\"red.png\":\"" + red + "\"}");
        p = InWorld.paint(b, 0, 0, 1, .25);
        float[] box = null;
        for (var q : p) if (q.tex() != 0 && texW(q.tex()) == 8) box = bounds(List.of(q));
        need(box != null && Math.abs(box[2] - box[0] - 4) < 1e-4 && Math.abs(box[3] - box[1] - 2) < 1e-4, "<img:red.png:2> 4×2 строки: " + Arrays.toString(box));
        need(has(shot("02-img", p, 40), c -> c == 0xFFFF0000), "<img> красный");

        // 3. <font:имя> — TTF с сервера (по sha): свои глифы, не атлас игры; мип-уровни у шрифта
        var f = simple("{\"lines\":[\"Атлас <font:Mono.ttf>Monocraft TTF</font> атлас\"],\"assets\":{\"fonts/Mono.ttf\":\"" + ttf + "\"}}", null);
        p = InWorld.paint(f, 0, 0, 1, .25);
        Set<Integer> texs = new HashSet<>();
        for (var q : p) if (q.tex() != 0) texs.add(q.tex());
        need(texs.size() == 2, "<font> — две текстуры (атлас и TTF): " + texs);
        for (int t : texs) need(GL11.mipLevels(t) > 1 && GL11.mipLevels(t) <= 5, "мип-уровни шрифта: " + GL11.mipLevels(t));
        shot("03-font-ttf", p, 40);

        // 4. rainbow — цвет по времени; wave — волна по времени; shake, obf — случайно каждый кадр
        var rb = simple("{\"lines\":[\"<rainbow:2>РАДУГА</rainbow>\"],\"shadow\":false,\"bg\":{\"on\":false}}", null);
        int c0 = glyphColor(InWorld.paint(rb, 0, 0, 1, .25)), c1 = glyphColor(InWorld.paint(rb, 0, .3, 1, .25));
        need(c0 != c1 && c0 != 0xFFFFFFFF, "rainbow меняет цвет: " + Integer.toHexString(c0) + " " + Integer.toHexString(c1));
        shot("04-rainbow", InWorld.paint(rb, 0, .3, 1, .25), 40);
        var wv = simple("{\"lines\":[\"<wave>ВОЛНА</wave>\"],\"shadow\":false,\"bg\":{\"on\":false}}", null);
        need(bounds(InWorld.paint(wv, 0, 0, 1, .25))[1] != bounds(InWorld.paint(wv, 0, .2, 1, .25))[1], "wave двигает буквы");
        shot("05-wave", InWorld.paint(wv, 0, .2, 1, .25), 40);
        var sh = simple("{\"lines\":[\"<shake>ДРОЖЬ</shake>\"],\"shadow\":false,\"bg\":{\"on\":false}}", null);
        need(!Arrays.equals(InWorld.paint(sh, 0, 1, 1, .25).get(0).v(), InWorld.paint(sh, 0, 1, 1, .25).get(0).v()), "shake трясёт");
        var ob = simple("{\"lines\":[\"<obf>ТАЙНАЯСТРОКА</obf> &kещё\"],\"shadow\":false,\"bg\":{\"on\":false}}", null);
        need(!uvs(InWorld.paint(ob, 0, 1, 1, .25)).equals(uvs(InWorld.paint(ob, 0, 1, 1, .25))), "obf меняет буквы");
        shot("06-obf", InWorld.paint(ob, 0, 1, 1, .25), 40);

        // 5. печатная машинка: 18·speed знаков в секунду, цикл с паузой 2 с
        var tw = simple("{\"lines\":[\"ПЕЧАТНАЯ МАШИНКА\"],\"shadow\":false,\"bg\":{\"on\":false},\"anim\":[{\"type\":\"typewriter\",\"speed\":1}]}", null);
        int few = glyphs(InWorld.paint(tw, 0, .25, 1, .25)), all = glyphs(InWorld.paint(tw, 0, 1.5, 1, .25));
        need(few == 4 && all == 15, "typewriter: " + few + " / " + all);
        shot("07-typewriter", InWorld.paint(tw, 0, .25, 1, .25), 40);

        // 6. видео .mjv: кадры раскодирует свой поток (Clips 1.8.9), 1 кадр/с: красный, потом синий; ширина 2 блока
        var vd = simple("{\"lines\":[\"Видео\"],\"video\":{\"src\":\"v.mjv\",\"width\":2},\"assets\":{\"videos/v.mjv\":\"" + mjv + "\"}}", null);
        need(waitColor(vd, .5, RED), "видео: кадр 1 красный");
        need(waitColor(vd, 1.5, c -> b(c) > 235 && r(c) < 20 && g(c) < 20), "видео: кадр 2 синий");
        shot("08-video", InWorld.paint(vd, 0, 1.5, 1, .25), 40);

        // 7. ресурса нет в кэше — докачка частями: assetc 1 GET (64, sha, смещение), asset 2 PART; хэш, кэш на диске
        byte[] png = img(4, 4, 0xFF00FF00);
        String sha = Assets.hex(png);
        var dl = simple("{\"lines\":[\"<img:g.png>\"],\"bg\":{\"on\":false},\"assets\":{\"images/g.png\":\"" + sha + "\"}}", null);
        InWorld.paint(dl, 0, 0, 1, .25);
        need(sent.size() == 1 && sent.get(0).length == 70 && sent.get(0)[0] == 1 && sent.get(0)[1] == 64
            && new String(sent.get(0), 2, 64, StandardCharsets.US_ASCII).equals(sha) && ByteBuffer.wrap(sent.get(0), 66, 4).getInt() == 0, "запрос assetc");
        int half = png.length / 2;
        need(Assets.part(chunk(sha, 0, png.length, Arrays.copyOfRange(png, 0, half))), "кусок 1");
        need(sent.size() == 2 && ByteBuffer.wrap(sent.get(1), 66, 4).getInt() == half, "следующий кусок по смещению");
        need(Assets.part(chunk(sha, half, png.length, Arrays.copyOfRange(png, half, png.length))), "кусок 2");
        need(Files.exists(cache.resolve(sha)) && has(shot("09-download", InWorld.paint(dl, 0, 0, 1, .25), 40), c -> c == 0xFF00FF00), "докачано и нарисовано");
        need(!Assets.part(chunk("0".repeat(64), 0, 1, new byte[1])), "чужой кусок — картинке меню");

        // 8. холст: слои shape (заливка, градиент, рамка), image, text (TTF, тень), video; страницы, alpha
        String board = "{\"board\":{\"w\":300,\"h\":160,\"pages\":[[" +
            "{\"type\":\"shape\",\"x\":0,\"y\":0,\"w\":300,\"h\":160,\"fillColor\":\"#FF203040\"}," +
            "{\"type\":\"shape\",\"shape\":\"ellipse\",\"x\":10,\"y\":10,\"w\":80,\"h\":60,\"fill\":\"linear\",\"fillColor\":\"#FFFF0000\",\"fill2Color\":\"#FF0000FF\",\"border\":3}," +
            "{\"type\":\"image\",\"src\":\"red.png\",\"x\":110,\"y\":10,\"w\":80,\"h\":40,\"pixel\":true}," +
            "{\"type\":\"video\",\"src\":\"v.mjv\",\"x\":210,\"y\":10,\"w\":80,\"h\":60}," +
            "{\"type\":\"text\",\"text\":\"<rainbow>Холст</rainbow> <font:Mono.ttf>TTF</font>\",\"x\":20,\"y\":100,\"w\":260,\"h\":40,\"size\":30,\"font\":\"Mono.ttf\",\"auto\":false}" +
            "],[{\"type\":\"text\",\"text\":\"стр. 2\",\"x\":0,\"y\":0,\"w\":300,\"h\":160}]]}," +
            "\"opacity\":0,\"pages\":[[],[\"<img:red.png>\",\"<font:Mono.ttf>\"]],\"video\":{\"src\":\"v.mjv\"}," +
            "\"assets\":{\"fonts/Mono.ttf\":\"" + ttf + "\",\"videos/v.mjv\":\"" + mjv + "\"}}";
        var bd = InWorld.make(JsonParser.parseString(board).getAsJsonObject(), JsonParser.parseString("{\"red.png\":\"" + red + "\"}").getAsJsonObject());
        long until = System.currentTimeMillis() + 3000;
        List<GL11.Part> bp;
        do {
            bp = InWorld.paint(bd, 0, .5, 1, 0);
            Thread.sleep(20);
        } while (!videoReady(bp) && System.currentTimeMillis() < until);
        bp = InWorld.paint(bd, 0, .5, 1, 0);
        im = shot("10-board", bp, 2);
        need(im.getRGB(2 * 150, 2 * 85) == 0xFF203040, "слой shape: заливка");
        need(r(im.getRGB(2 * 50, 2 * 16)) > 180 && b(im.getRGB(2 * 50, 2 * 64)) > 180, "слой shape: градиент в эллипсе");
        need(im.getRGB(2 * 150, 2 * 30) == 0xFFFF0000, "слой image");
        need(RED.test(im.getRGB(2 * 250, 2 * 40)), "слой video");
        Set<Integer> bt = new HashSet<>();
        for (var q : bp) bt.add(q.tex());
        need(bt.size() == 4 && bt.contains(0), "холст: фигуры, картинка, видео, TTF — " + bt);
        im = shot("11-board-page2", InWorld.paint(bd, 0, 7.5, 1, 0), 2);
        need(has(im, c -> c == 0xFFFFFFFF), "страница 2 холста");
        // прозрачность всего холста — в цветах вершин
        for (var q : InWorld.paint(bd, 0, .5, .5, 0)) for (int c : q.c()) need((c >>> 24) <= 128, "alpha холста");
        System.out.println("HoloTextCheck: <img>, <font> TTF, rainbow, wave, shake, obf, typewriter, video (свой поток), докачка assetc, "
            + "мип-уровни, слои shape/image/text/video, страницы холста OK — снимков " + n + " в " + shots.toAbsolutePath());
        System.exit(0); // поток видео — демон, но не ждать
    }

    static Object simple(String style, String images) {
        return InWorld.make(JsonParser.parseString(style).getAsJsonObject(), images == null ? null : JsonParser.parseString(images).getAsJsonObject());
    }

    static void need(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    static int r(int c) {
        return c >> 16 & 255;
    }

    static int g(int c) {
        return c >> 8 & 255;
    }

    static int b(int c) {
        return c & 255;
    }

    static boolean has(BufferedImage im, java.util.function.IntPredicate p) {
        for (int y = 0; y < im.getHeight(); y++) for (int x = 0; x < im.getWidth(); x++) if (p.test(im.getRGB(x, y))) return true;
        return false;
    }

    static float[] bounds(List<GL11.Part> parts) {
        float[] r = {Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (var q : parts) for (int i = 0; i < q.n(); i++) {
            r[0] = Math.min(r[0], q.v()[4 * i]);
            r[1] = Math.min(r[1], q.v()[4 * i + 1]);
            r[2] = Math.max(r[2], q.v()[4 * i]);
            r[3] = Math.max(r[3], q.v()[4 * i + 1]);
        }
        return r;
    }

    /** Рисунок в картинку: k точек на единицу, поле 10 точек, фон тёмно-серый. */
    static BufferedImage shot(String name, List<GL11.Part> parts, double k) throws Exception {
        float[] bb = bounds(parts);
        boolean board = k <= 2;
        double x0 = board ? 0 : bb[0], y0 = board ? 0 : bb[1];
        int w = board ? (int) (300 * k) : (int) Math.ceil((bb[2] - bb[0]) * k) + 20, h = board ? (int) (160 * k) : (int) Math.ceil((bb[3] - bb[1]) * k) + 20;
        var im = new BufferedImage(Math.max(1, w), Math.max(1, h), BufferedImage.TYPE_INT_ARGB);
        var gg = im.createGraphics();
        gg.setColor(new java.awt.Color(0x2A2A2A));
        gg.fillRect(0, 0, im.getWidth(), im.getHeight());
        gg.dispose();
        double off = board ? 0 : 10;
        GL11.raster(parts, im, new double[] {k, 0, 0, k, off - x0 * k, off - y0 * k});
        ImageIO.write(im, "png", shots.resolve(name + ".png").toFile());
        n++;
        return im;
    }

    static int texW(int tex) {
        try {
            var f = GL11.class.getDeclaredField("textures");
            f.setAccessible(true);
            Object t = ((Map<?, ?>) f.get(null)).get(tex);
            var w = t.getClass().getDeclaredField("w");
            w.setAccessible(true);
            return w.getInt(t);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static int glyphColor(List<GL11.Part> parts) {
        for (var q : parts) if (q.tex() != 0) return q.c()[0];
        return 0;
    }

    static int glyphs(List<GL11.Part> parts) {
        int k = 0;
        for (var q : parts) if (q.tex() != 0) k++;
        return k;
    }

    static List<Float> uvs(List<GL11.Part> parts) {
        List<Float> l = new ArrayList<>();
        for (var q : parts) if (q.tex() != 0) l.add(q.v()[2]);
        return l;
    }

    static boolean videoReady(List<GL11.Part> parts) {
        for (var q : parts) if (q.tex() != 0 && texW(q.tex()) == 64) return true;
        return false;
    }

    /** кадр JPEG: красный с точностью сжатия */
    static final java.util.function.IntPredicate RED = c -> r(c) > 235 && g(c) < 20 && b(c) < 20;

    static boolean waitColor(Object item, double t, java.util.function.IntPredicate want) throws Exception {
        long until = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < until) {
            var p = InWorld.paint(item, 0, t, 1, .25);
            if (videoReady(p) && has(shot("08-video", p, 40), want)) return true;
            Thread.sleep(20);
        }
        return false;
    }

    static byte[] img(int w, int h, int argb) throws Exception {
        var i = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) i.setRGB(x, y, argb);
        var o = new ByteArrayOutputStream();
        ImageIO.write(i, "png", o);
        return o.toByteArray();
    }

    static String b64(byte[] d) {
        return Base64.getEncoder().encodeToString(d);
    }

    /** .mjv: «MJV1», ширина, высота, кадров/с, число, размеры, JPEG подряд (кадры 64×32 одного цвета). */
    static byte[] video(int[] colors, float fps) throws Exception {
        List<byte[]> frames = new ArrayList<>();
        for (int c : colors) {
            var i = new BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < 32; y++) for (int x = 0; x < 64; x++) i.setRGB(x, y, c);
            var o = new ByteArrayOutputStream();
            ImageIO.write(i, "jpg", o);
            frames.add(o.toByteArray());
        }
        var o = new ByteArrayOutputStream();
        var d = new DataOutputStream(o);
        d.writeBytes("MJV1");
        d.writeInt(64);
        d.writeInt(32);
        d.writeInt(Float.floatToIntBits(fps));
        d.writeInt(frames.size());
        for (byte[] f : frames) d.writeInt(f.length);
        for (byte[] f : frames) d.write(f);
        return o.toByteArray();
    }

    static byte[] chunk(String sha, int off, int total, byte[] part) {
        return ByteBuffer.allocate(74 + part.length).put((byte) 2).put((byte) 64).put(sha.getBytes(StandardCharsets.US_ASCII))
            .putInt(off).putInt(total).put(part).array();
    }
}
