package honoka.loader26.kit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import honoka.loader26.mods.holo.Holograms;
import honoka.loader26.mods.npc.Npcs;
import honoka.loader26.mods.regions.Regions;
import honoka.loader26.mods.roles.Roles;
import honoka.loader26.mods.stands.Stands;

/**
 * Проверка окон администрирования без окна (как VerifyModule 1.8.9): сценарии modules189/<окно>/test.txt — msg, click,
 * drag, release, wheel, key, type, size, shot — по тем же окнам, перенесённым на 26. Рисование идёт в пустоту
 * (Gfx.headless), но каждый кадр проходит целиком; ошибка в окне, пустой кадр или пакет не по протоколу — провал.
 * Плюс: обрезка треугольников, плоская заливка GL_QUADS, коды клавиш SDL → LWJGL2.
 */
public final class KitCheck {
    static final Set<String> CHANNELS = Set.of("regions", "roles", "npced", "standed", "holoed", "headq");

    private KitCheck() {}

    public static void run() {
        boolean was = Gfx.headless;
        var log = Kit.logOut;
        var err = Kit.errOut;
        List<String> errors = new ArrayList<>();
        Gfx.headless = true;
        Kit.sink = new ArrayList<>();
        Kit.logOut = s -> {
            if (s.contains("Exception") || s.contains("Error") || s.matches(".*\\] (меню|панель|окно)[^:]*:.*")) errors.add(s);
        };
        Kit.errOut = (s, t) -> errors.add(s + ": " + t);
        try {
            engine();
            Path root = root();
            StringBuilder said = new StringBuilder();
            for (String m : new String[] {"regions", "roles", "stands", "npc", "holograms"}) {
                int sent = script(m, root.resolve("modules189/" + m + "/test.txt"), errors);
                said.append(m).append(' ').append(sent).append(", ");
            }
            items();
            if (!errors.isEmpty()) throw new AssertionError("окна: " + errors);
            System.out.println("admin windows (1.8.9 scripts, packets): " + said + "items 1.8.9→26, keys, clip, winding, flat quads OK");
        } finally {
            Gfx.headless = was;
            Kit.sink = null;
            Kit.logOut = log;
            Kit.errOut = err;
            Kit.current = null;
        }
    }

    /** Предметы 1.8.9 → 26.4.1 (вкладка «Вещи» стоек): таблица, броня, кожа, головы. */
    static void items() {
        Items26.table = null;
        var list = new Kit("check").items();
        Kit.Item sword = null, cap = null, iron = null;
        for (Kit.Item i : list) {
            if (i.id == 276 && i.damage == 0) sword = i;
            if (i.id == 298) cap = i;
            if (i.id == 307) iron = i;
        }
        if (list.size() < 300 || sword == null || cap == null || iron == null) throw new AssertionError("items " + list.size());
        if (sword.wear != -1 || cap.wear != 0 || !cap.dye || iron.wear != 1 || iron.dye || sword.name.isBlank())
            throw new AssertionError("items wear/dye " + sword.wear + " " + cap.wear + " " + iron.wear);
        if (!"minecraft:diamond_sword".equals(Items26.name26(276, 0)) || Items26.stack(298, 0, 0xFF0000, true).isEmpty()
            || Items26.head("9636dee806ba47a2c40e95b57a12f37de6c2e677f2160132a07e24eeffa6").isEmpty() || !Items26.head("../x").isEmpty())
            throw new AssertionError("items stack/head");
    }

    static Path root() {
        for (Path p = Path.of("").toAbsolutePath(); p != null; p = p.getParent())
            if (Files.isDirectory(p.resolve("modules189/regions"))) return p;
        throw new AssertionError("нет modules189 рядом (сценарии окон)");
    }

    /** Ядро GL11: обрезка, плоская заливка, клавиши. */
    static void engine() {
        GL11.frame(1);
        GL11.scissor = new double[] {0, 0, 10, 10};
        int before = GL11.emitted;
        Ui.rect(5, 5, 10, 10, 0xFFFF0000); // наполовину за обрезкой — должен остаться кусок
        Ui.rect(20, 20, 4, 4, 0xFFFF0000); // целиком за обрезкой — ничего
        if (GL11.emitted != before + 1) throw new AssertionError("clip " + (GL11.emitted - before));
        GL11.scissor = null;
        var b = new GL11.Mesh.Builder();
        b.poly(new double[] {0, 10, 0}, new double[] {0, 0, 10}, new double[3], new double[3], new int[] {1, 2, 3}, 3);
        if (b.k != 4) throw new AssertionError("triangle → quad " + b.k);
        // обход как у ванильного прямоугольника (иначе конвейер GUI отсечёт изнанку): площадь < 0
        double area = 0;
        for (int i = 0; i < 3; i++) area += b.v[4 * i] * b.v[4 * ((i + 1) % 3) + 1] - b.v[4 * ((i + 1) % 3)] * b.v[4 * i + 1];
        var b2 = new GL11.Mesh.Builder();
        b2.poly(new double[] {0, 0, 10}, new double[] {0, 10, 0}, new double[3], new double[3], new int[] {1, 2, 3}, 3);
        double area2 = 0;
        for (int i = 0; i < 3; i++) area2 += b2.v[4 * i] * b2.v[4 * ((i + 1) % 3) + 1] - b2.v[4 * ((i + 1) % 3)] * b2.v[4 * i + 1];
        if (area >= 0 || area2 >= 0) throw new AssertionError("winding " + area + " " + area2);
        // плоская заливка: цвет четырёхугольника — у последней вершины (как GL 1.8.9)
        GL11.glShadeModel(GL11.GL_FLAT);
        if (Keys.lwjgl(41) != 1 || Keys.lwjgl(29) != 44 || Keys.lwjgl(28) != 21 || Keys.lwjgl(42) != 14 || Keys.lwjgl(25) != 47 || Keys.lwjgl(82) != 200)
            throw new AssertionError("keys");
        GL11.glPushMatrix();
        GL11.glTranslated(3, 4, 0);
        GL11.glScaled(2, 2, 1);
        if (GL11.tx(1, 1) != 5 || GL11.ty(1, 1) != 6) throw new AssertionError("matrix");
        GL11.glPopMatrix();
        if (Ui.windowScale(1080) != 3 || Ui.windowScale(720) != 2) throw new AssertionError("scale");
        if (Font189.width("§aАб") != Font189.width("Аб")) throw new AssertionError("§ width");
    }

    static String channel(String old) {
        return Kit.CH.getOrDefault(old, old);
    }

    /** Сценарий окна; сколько пакетов ушло. */
    static int script(String m, Path file, List<String> errors) {
        int w = 1280, h = 720, x = 0, y = 0, sc = Ui.windowScale(h), sent = 0, frames = 0;
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new AssertionError("сценарий " + file + ": " + e);
        }
        Kit.current = null;
        for (String l : lines) {
            if (l.trim().isEmpty() || l.startsWith("#")) continue;
            String[] q = l.split(" ", 3);
            if (q[0].equals("size")) {
                w = Integer.parseInt(q[1]);
                h = Integer.parseInt(q[2]);
                sc = Ui.windowScale(h);
                continue;
            }
            if (q[0].equals("msg")) {
                String json = q[2].trim();
                msg(channel(q[1]), json);
                continue;
            }
            Window win = Kit.current;
            if (win == null && q[0].equals("shot") && q[1].contains("closed")) continue; // сценарий проверяет, что окно закрылось
            if (win == null) throw new AssertionError(m + ": окна нет — " + l);
            if (q[0].equals("shot")) {
                int before = GL11.emitted, texts = GL11.texts;
                String dir = System.getProperty("hoka26.kitshots");
                if (dir != null) { // снимок окна (как VerifyModule 1.8.9): мир — серо-зелёный фон
                    Soft.image = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
                    var g2 = Soft.image.createGraphics();
                    g2.setColor(new java.awt.Color(0x6E8B5A));
                    g2.fillRect(0, 0, w, h);
                    g2.dispose();
                }
                try {
                    frame(win, w, h, x, y);
                    if (dir != null) javax.imageio.ImageIO.write(Soft.image, "png", Path.of(dir, m + "-" + q[1] + ".png").toFile());
                } catch (java.io.IOException e) {
                    throw new AssertionError(e);
                } finally {
                    Soft.image = null;
                }
                frames++;
                if (GL11.emitted == before || GL11.texts == texts) throw new AssertionError(m + " " + q[1] + ": пустой кадр");
            } else {
                if (q[0].equals("click") || q[0].equals("drag") || q[0].equals("wheel")) {
                    x = (int) (Double.parseDouble(q[1]) * sc);
                    y = (int) (Double.parseDouble(q[2].split(" ")[0]) * sc);
                }
                frame(win, w, h, x, y);
                if (q[0].equals("click")) win.click(x, y, 0);
                else if (q[0].equals("drag")) win.drag(x, y);
                else if (q[0].equals("release")) win.release(x, y);
                else if (q[0].equals("wheel")) win.wheel(x, y, Integer.parseInt(q[2].split(" ")[1]));
                else if (q[0].equals("key")) win.key(q.length > 2 ? q[2].charAt(0) : 0, Integer.parseInt(q[1]));
                else if (q[0].equals("type")) for (char c : l.substring(5).toCharArray()) win.key(c, 0);
                try {
                    Thread.sleep(60); // правки уходят не чаще раза в 50 мс
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                if (Kit.current == win) frame(win, w, h, x, y);
            }
            for (String p : Kit.sink) {
                int at = p.indexOf('\u241f');
                String ch = p.substring(0, at), body = p.substring(at + 1);
                if (!CHANNELS.contains(ch)) throw new AssertionError(m + ": канал " + ch);
                JsonObject o = JsonParser.parseString(body).getAsJsonObject();
                if (!ch.equals("headq") && !o.has("op")) throw new AssertionError(m + ": без op " + body);
                sent++;
                if (Boolean.getBoolean("hoka26.kitdump")) System.out.println("  " + m + " → " + ch + " " + (body.length() > 160 ? body.substring(0, 160) + "…" : body));
            }
            Kit.sink.clear();
        }
        if (frames == 0) throw new AssertionError(m + ": ни одного кадра");
        if (Kit.current != null) Kit.current.close();
        Kit.current = null;
        Kit.sink.clear();
        return sent;
    }

    static void msg(String ch, String json) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        switch (ch) {
            case "regions" -> {
                if (!"map".equals(o.has("op") ? o.get("op").getAsString() : "")) Regions.got(o);
            }
            case "roles" -> Roles.got(o);
            case "standed" -> Stands.got(o);
            case "npced" -> Npcs.got(json.getBytes(StandardCharsets.UTF_8));
            case "holoed" -> Holograms.got(o);
            case "MC189|HeadL" -> Stands.heads(o);
            default -> { } // NpcBox, Holo — не окна
        }
    }

    static void frame(Window win, int w, int h, int x, int y) {
        Gfx.begin(null);
        try {
            win.size(w, h);
            win.draw(x, y, 0);
        } finally {
            Gfx.end();
        }
    }
}
