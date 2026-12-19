package ink.hoka.menu;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import honoka.loader26.kit.ClientModule;
import honoka.loader26.kit.ModKit;
import honoka.loader26.kit.Window;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/**
 * Меню режимов (modules26/menu на ModKit, docs/MENU26.md) — то же, что в лобби 1.8.9. Канал honoka:menu, первый байт — вид.
 * Сервер: 1 открыть (json) | 2 картинка (64 знака sha, байты) | 3 какие картинки понадобятся (json-список) |
 *         4 уйти в режим 1.8.9 («server cham») | 5 закрыть.
 * Клиент: 1 каких картинок нет | 2 нажали кнопку (id меню, перевод строки, id кнопки) | 3 клиент старый — просто в лобби.
 * Окно — Window загрузчика (рисование Kit), картинки — текстуры Kit; при обновлении модуля открытое меню переходит в новую версию.
 */
public final class MenuClient implements ClientModule {
    static final String CH = "honoka:menu";
    private ModKit kit;
    private Path dir;
    private final Map<String, BufferedImage> images = new HashMap<>();
    private final Set<String> asked = new HashSet<>();
    private final Map<String, Integer> textures = new HashMap<>();
    private MenuWindow open;
    /** открытое меню, как прислал сервер */
    private String json;

    @Override
    public void enable(ModKit k) {
        kit = k;
        File d = k.dir();
        dir = d.toPath();
        k.listen(CH, this::message);
    }

    @Override
    public void disable() {
        close();
        clearTextures();
    }

    @Override
    public String save() {
        return open != null && kit.current() == open ? json : "";
    }

    @Override
    public void restore(String state) {
        if (!state.isEmpty()) open(state);
    }

    private void message(byte[] b) {
        if (b.length == 0) return;
        byte[] d = Arrays.copyOfRange(b, 1, b.length);
        switch (b[0]) {
            case 1 -> open(new String(d, StandardCharsets.UTF_8));
            case 2 -> picture(d);
            case 3 -> {
                Set<String> all = new HashSet<>();
                for (JsonElement e : JsonParser.parseString(new String(d, StandardCharsets.UTF_8)).getAsJsonArray()) all.add(e.getAsString());
                want(all);
            }
            case 4 -> go(new String(d, StandardCharsets.UTF_8));
            case 5 -> close();
            default -> { }
        }
    }

    private void send(int op, String s) {
        byte[] t = s.getBytes(StandardCharsets.UTF_8), b = new byte[t.length + 1];
        b[0] = (byte) op;
        System.arraycopy(t, 0, b, 1, t.length);
        kit.send(CH, b);
    }

    // ---------- картинки ----------

    private void want(Set<String> all) {
        JsonArray need = new JsonArray();
        for (String s : all) {
            if (!s.matches("[0-9a-f]{64}") || images.containsKey(s) || disk(s) || !asked.add(s)) continue;
            need.add(new com.google.gson.JsonPrimitive(s));
        }
        if (need.size() > 0) send(1, need.toString());
    }

    private boolean disk(String sha) {
        try {
            Path f = dir.resolve(sha);
            return Files.isRegularFile(f) && add(sha, Files.readAllBytes(f));
        } catch (IOException e) {
            return false;
        }
    }

    private void picture(byte[] d) {
        if (d.length < 65) return;
        String sha = new String(d, 0, 64, StandardCharsets.US_ASCII);
        byte[] b = Arrays.copyOfRange(d, 64, d.length);
        if (!asked.remove(sha) || !add(sha, b)) return;
        try {
            Files.write(dir.resolve(sha), b);
        } catch (IOException e) {
            kit.log("картинка не записана: " + e);
        }
    }

    private boolean add(String sha, byte[] b) {
        try {
            if (!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)).equals(sha)) return false;
            BufferedImage im = ImageIO.read(new ByteArrayInputStream(b));
            if (im == null || im.getWidth() > 4096 || im.getHeight() > 4096) return false;
            images.put(sha, im);
            return true;
        } catch (Exception e) {
            kit.log("картинка " + sha.substring(0, 8) + ": " + e);
            return false;
        }
    }

    /** Текстура картинки; smooth — сразу в размер на экране: при мелком показе не рябит. 0 — картинки нет. */
    private int texture(String sha, boolean smooth, int w, int h) {
        BufferedImage im = images.get(sha);
        if (im == null) return 0;
        boolean fit = smooth && w > 0 && h > 0 && w <= 4096 && h <= 4096 && (w != im.getWidth() || h != im.getHeight());
        String key = sha.substring(0, 32) + (fit ? "_" + w + "_" + h : "");
        Integer id = textures.get(key);
        if (id != null) return id;
        BufferedImage p = fit ? Scale.to(im, w, h) : im;
        int t = kit.texture(p.getRGB(0, 0, p.getWidth(), p.getHeight(), null, 0, p.getWidth()), p.getWidth(), p.getHeight(), smooth);
        textures.put(key, t);
        return t;
    }

    private void clearTextures() {
        for (int t : textures.values()) kit.free(t);
        textures.clear();
    }

    // ---------- окно ----------

    private void open(String json) {
        Canvas c = Canvas.parse(json);
        want(c.images());
        if (kit.busy()) return; // открыт инвентарь, чат — не выбивать
        open = new MenuWindow(c);
        this.json = json;
        kit.open(open);
    }

    private void close() {
        MenuWindow w = open;
        open = null;
        if (w != null && kit.current() == w) kit.close(w);
    }

    /** В режим на 1.8.9: в 26.4.1 перехода нет — сервер просто вернёт в лобби. */
    private void go(String command) {
        close();
        send(3, "old");
    }

    private final class MenuWindow implements Window {
        final Canvas c;
        int w = 854, h = 480;

        MenuWindow(Canvas c) {
            this.c = c;
        }

        @Override
        public void size(int w, int h) {
            this.w = w;
            this.h = h;
        }

        @Override
        public void draw(int mx, int my, float pt) {
            if (textures.size() > 300) clearTextures(); // размер окна меняли много раз; в начале кадра — ими ещё не рисовали
            kit.begin(1); // точки окна
            try {
                c.draw(painter, w, h, mx, my, System.nanoTime(), false);
            } finally {
                kit.end();
            }
        }

        @Override
        public void click(int mx, int my, int btn) {
            if (btn != 0) return;
            String r = c.click(mx, my, System.nanoTime());
            if ("close".equals(r)) MenuClient.this.close();
            else if (r != null) send(2, c.id + "\n" + r);
        }

        @Override
        public void drag(int mx, int my) {
        }

        @Override
        public void release(int mx, int my) {
        }

        @Override
        public void wheel(int mx, int my, int d) {
        }

        @Override
        public void key(char ch, int code) {
            if (code == 1) MenuClient.this.close(); // Esc
        }

        @Override
        public void close() {
            if (open == this) open = null;
        }

        @Override
        public boolean dims() {
            return false; // фон рисует само меню, как в 1.8.9
        }

        @Override
        public String id() {
            return "menu";
        }
    }

    /** Рисование через Kit: точки окна, цвета ARGB. */
    private final Painter painter = new Painter() {
        @Override
        public void rect(double x, double y, double w, double h, int top, int bottom) {
            if (top == bottom) kit.rect(x, y, w, h, top);
            else kit.quad(x, y, w, h, top, top, bottom, bottom);
        }

        @Override
        public int[] size(String sha) {
            BufferedImage im = images.get(sha);
            return im == null ? null : new int[] {im.getWidth(), im.getHeight()};
        }

        @Override
        public void image(String sha, boolean smooth, double x, double y, double w, double h, int tw, int th, int color) {
            int t = texture(sha, smooth, tw, th);
            if (t != 0) kit.image(t, x, y, w, h, color);
        }

        @Override
        public void text(String s, double x, double y, double k, int color) {
            kit.push();
            try {
                kit.translate(x, y);
                kit.scaleBy(k);
                kit.text(s, 0, 0, color & 0xFFFFFF);
            } finally {
                kit.pop();
            }
        }

        @Override
        public double width(String s) {
            return kit.width(s);
        }
    };
}
