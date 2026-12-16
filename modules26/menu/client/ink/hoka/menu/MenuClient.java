package ink.hoka.menu;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import ink.hoka.client.api.ClientApi;
import ink.hoka.client.api.ClientModule;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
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
 * Меню режимов на 26.3 — то же, что в лобби 1.8.9 (docs/MENU26.md). Сообщения, первый байт — вид.
 * Сервер: 1 открыть (json) | 2 картинка (64 знака sha, байты) | 3 какие картинки понадобятся (json-список) |
 *         4 уйти в режим 1.8.9 («server cham») | 5 закрыть.
 * Клиент: 1 каких картинок нет | 2 нажали кнопку (id меню, перевод строки, id кнопки) | 3 клиент старый — просто в лобби.
 */
public final class MenuClient implements ClientModule {
    private ClientApi api;
    private Path dir;
    private final Map<String, BufferedImage> images = new HashMap<>();
    private final Set<String> asked = new HashSet<>();
    private final Map<String, Identifier> textures = new HashMap<>();
    private MenuScreen open;
    /** открытое меню, как прислал сервер */
    private String json;

    @Override
    public void enable(ClientApi a) {
        api = a;
        dir = a.dataDir();
        a.onMessage(this::message);
    }

    @Override
    public void disable() {
        close();
        clearTextures();
    }

    @Override
    public String save() {
        return open != null && api.game().gui.screen() == open ? json : "";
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
                for (JsonElement e : new JsonParser().parse(new String(d, StandardCharsets.UTF_8)).getAsJsonArray()) all.add(e.getAsString());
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
        api.send(b);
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
            api.log("картинка не записана: " + e);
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
            api.log("картинка " + sha.substring(0, 8) + ": " + e);
            return false;
        }
    }

    /** Текстура картинки; smooth — сразу в размер на экране: при мелком показе не рябит. */
    private Identifier texture(String sha, boolean smooth, int w, int h) {
        BufferedImage im = images.get(sha);
        if (im == null) return null;
        boolean fit = smooth && w > 0 && h > 0 && w <= 4096 && h <= 4096 && (w != im.getWidth() || h != im.getHeight());
        String key = sha.substring(0, 32) + (fit ? "_" + w + "_" + h : "");
        Identifier id = textures.get(key);
        if (id != null) return id;
        BufferedImage p = fit ? Scale.to(im, w, h) : im;
        NativeImage n = new NativeImage(p.getWidth(), p.getHeight(), false);
        for (int y = 0; y < p.getHeight(); y++) for (int x = 0; x < p.getWidth(); x++) n.setPixel(x, y, p.getRGB(x, y));
        id = Identifier.fromNamespaceAndPath("honoka", "menu/" + key);
        api.game().getTextureManager().register(id, new DynamicTexture(() -> "honoka menu", n));
        textures.put(key, id);
        return id;
    }

    private void clearTextures() {
        for (Identifier i : textures.values()) api.game().getTextureManager().release(i);
        textures.clear();
    }

    // ---------- окно ----------

    private void open(String json) {
        Canvas c = Canvas.parse(json);
        want(c.images());
        Minecraft mc = api.game();
        if (mc.gui.screen() != null && mc.gui.screen() != open) return; // открыт инвентарь, чат — не выбивать
        open = new MenuScreen(c);
        this.json = json;
        mc.gui.setScreen(open);
    }

    private void close() {
        Minecraft mc = api.game();
        if (open != null && mc.gui.screen() == open) mc.gui.setScreen(null);
        open = null;
    }

    /** В режим на 1.8.9: запомнить команду — её выполнит лобби (Switch.after), и выйти в лобби. */
    private void go(String command) {
        close();
        try {
            Class.forName("mc189.dual.lw3.Hook26").getMethod("after", String.class).invoke(null, command);
            send(3, "hub");
        } catch (ReflectiveOperationException e) {
            send(3, "old");
        }
    }

    private final class MenuScreen extends Screen {
        final Canvas c;

        MenuScreen(Canvas c) {
            super(Component.literal("Меню"));
            this.c = c;
        }

        @Override
        public void extractBackground(GuiGraphicsExtractor g, int mx, int my, float pt) {
            // размытия и затемнения игры нет — фон рисует само меню, как в 1.8.9
        }

        @Override
        public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float pt) {
            if (textures.size() > 300) clearTextures(); // размер окна меняли много раз; в начале кадра — ими ещё не рисовали
            Window w = minecraft.getWindow();
            double s = w.getGuiScale();
            double px = minecraft.mouseHandler.xpos() * w.getWidth() / Math.max(1, w.getScreenWidth());
            double py = minecraft.mouseHandler.ypos() * w.getHeight() / Math.max(1, w.getScreenHeight());
            g.pose().pushMatrix();
            g.pose().scale((float) (1 / s), (float) (1 / s));
            try {
                c.draw(new Gui26(g), w.getWidth(), w.getHeight(), px, py, System.nanoTime(), false);
            } finally {
                g.pose().popMatrix();
            }
        }

        @Override
        public boolean mouseClicked(MouseButtonEvent e, boolean twice) {
            if (e.button() != 0) return true;
            double s = minecraft.getWindow().getGuiScale();
            String r = c.click(e.x() * s, e.y() * s, System.nanoTime());
            if ("close".equals(r)) onClose();
            else if (r != null) send(2, c.id + "\n" + r);
            return true;
        }

        @Override
        public void onClose() {
            MenuClient.this.close();
        }

        @Override
        public boolean isPauseScreen() {
            return false;
        }
    }

    /** Рисование в 26.3: координаты у игры целые — место и размер задаём сдвигом и масштабом. */
    private final class Gui26 implements Painter {
        final GuiGraphicsExtractor g;

        Gui26(GuiGraphicsExtractor g) {
            this.g = g;
        }

        private void at(double x, double y, double kx, double ky, Runnable r) {
            g.pose().pushMatrix();
            g.pose().translate((float) x, (float) y);
            g.pose().scale((float) kx, (float) ky);
            try {
                r.run();
            } finally {
                g.pose().popMatrix();
            }
        }

        @Override
        public void rect(double x, double y, double w, double h, int top, int bottom) {
            at(x, y, w, h, () -> {
                if (top == bottom) g.fill(0, 0, 1, 1, top);
                else g.fillGradient(0, 0, 1, 1, top, bottom);
            });
        }

        @Override
        public int[] size(String sha) {
            BufferedImage im = images.get(sha);
            return im == null ? null : new int[] {im.getWidth(), im.getHeight()};
        }

        @Override
        public void image(String sha, boolean smooth, double x, double y, double w, double h, int tw, int th, int color) {
            Identifier t = texture(sha, smooth, tw, th);
            if (t == null) return;
            at(x, y, w, h, () -> g.blit(RenderPipelines.GUI_TEXTURED, t, 0, 0, 0, 0, 1, 1, 1, 1, color));
        }

        @Override
        public void text(String s, double x, double y, double k, int color) {
            at(x, y, k, k, () -> g.text(api.game().font, s, 0, 0, color, false));
        }

        @Override
        public double width(String s) {
            return api.game().font.width(s);
        }
    }
}
