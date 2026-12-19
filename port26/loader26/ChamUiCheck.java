package honoka.loader26;

import com.google.gson.JsonParser;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.jar.JarFile;
import javax.imageio.ImageIO;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector2f;
import org.joml.Vector4f;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.util.CheckClassAdapter;

/**
 * Проверка окон «Хамелеона» (W2-cham-ui) без окна: ChamUiCheck <client-26.4.1.jar> <папка снимков>.
 * Правки PatchesChamUi на классах игры (после Agent и PatchesCham) + байткод; пачки PaintC (мазок 200 пикселей — не
 * больше 8 пакетов в секунду, пиксели и цвета совпадают); кисть, заливка, ластик, отмена, HEX; модель на экране против
 * луча pick; луч в своё тело по матрицам 26; пипетка (тень грани и свет); меню поз; тосты (5, ×2, время);
 * тексты панели раунда; кадры окна раскраски, меню поз и тостов — в PNG (снимки юзеру).
 */
final class ChamUiCheck {
    static int ok;

    static void check(boolean c, String what) {
        if (!c) throw new AssertionError(what);
        ok++;
    }

    public static void main(String[] a) throws Exception {
        System.setProperty("joml.nounsafe", "true");
        patches(Path.of(a[0]));
        batches();
        tools();
        model();
        body();
        unshade();
        wheel();
        toasts();
        round();
        shots(Path.of(a[1]));
        System.out.println("ChamUiCheck: проверок " + ok + " — все прошли");
    }

    /** Все правки находят место на client-26.4.1.jar, байткод проходит CheckClassAdapter. */
    static void patches(Path jar) throws Exception {
        var agent = new Agent();
        var cham = new PatchesCham(java.util.Set.of(), false);
        var ui = new PatchesChamUi(java.util.Set.of(), false);
        try (var j = new JarFile(jar.toFile())) {
            for (var e = j.entries(); e.hasMoreElements();) {
                var en = e.nextElement();
                if (!en.getName().endsWith(".class")) continue;
                String name = en.getName().replaceFirst("[.]class$", "");
                if (PatchesChamUi.PATCHES.stream().noneMatch(p -> p.owner().equals(name))) continue;
                byte[] b;
                try (var in = j.getInputStream(en)) { b = in.readAllBytes(); }
                byte[] x = agent.transform(null, name, null, null, b);
                if (x != null) b = x;
                x = cham.transform(null, name, null, null, b);
                if (x != null) b = x;
                byte[] out = ui.transform(null, name, null, null, b);
                check(out != null, "правка не легла: " + name);
                new ClassReader(out).accept(new CheckClassAdapter(new ClassWriter(0), true), ClassReader.EXPAND_FRAMES);
            }
        }
        check(ui.off.isEmpty(), "выключены правки: " + ui.off);
        check(ui.applied.size() == PatchesChamUi.PATCHES.size(), "применено " + ui.applied + " из " + PatchesChamUi.PATCHES.size());
        System.out.println("правки окон: " + ui.applied.size() + " легли на 26.4.1, байткод проверен");
    }

    // ---------- пачки PaintC ----------

    static long now;

    /** Разобрать пачку: пиксель → цвет; null — не пачка пикселей. */
    static Map<Integer, Integer> parse(byte[] b) {
        if (b.length < 3 || b[0] != 1) return null;
        int n = (b[1] & 255) << 8 | b[2] & 255;
        check(b.length == 3 + n * 5 && n <= 1024, "размер пачки " + b.length + " n=" + n);
        Map<Integer, Integer> m = new HashMap<>();
        for (int k = 0; k < n; k++) {
            int o = 3 + k * 5;
            m.put((b[o] & 255) << 8 | b[o + 1] & 255, (b[o + 2] & 255) << 16 | (b[o + 3] & 255) << 8 | b[o + 4] & 255);
        }
        return m;
    }

    static Paint fresh(List<byte[]> sent, List<Long> at) {
        Paint.clock = () -> now;
        Paint.out = b -> {
            sent.add(b);
            at.add(now);
        };
        Paint.allowed = true;
        Paint.until = now + 60_000;
        var p = new Paint();
        p.ensureCanvas();
        return p;
    }

    /** Мазок 200 пикселей за секунду, кадры по 16 мс: пачки не чаще 8 в секунду, пиксели те же (в 26 было — по пакету на пиксель). */
    static void batches() {
        now = 1_000_000;
        List<byte[]> sent = new ArrayList<>();
        List<Long> at = new ArrayList<>();
        Paint p = fresh(sent, at);
        List<Integer> body = new ArrayList<>();
        for (int i = 0; i < Paint.S * Paint.S && body.size() < 200; i++) if (Paint.paintable(i)) body.add(i);
        Map<Integer, Integer> want = new HashMap<>();
        int k = 0;
        for (int f = 0; k < body.size(); f++) {
            for (int j = 0; j < 4 && k < body.size(); j++, k++) {
                int i = body.get(k), c = 0x10000 * (i % 251) + 0x100 * (i % 97) + i % 13;
                p.set(i, c);
                want.put(i, c);
            }
            p.flush(); // кадр окна
            now += 16;
        }
        now += 200;
        p.flush();
        p.flushNow();
        Map<Integer, Integer> got = new HashMap<>();
        int total = 0;
        for (byte[] b : sent) {
            var m = parse(b);
            check(m != null, "не пачка пикселей");
            total += m.size();
            got.putAll(m);
        }
        check(total == 200 && got.equals(want), "пиксели пачек: " + total + " из 200");
        for (int i = 0; i < at.size(); i++) {
            int in = 0;
            for (long t : at) if (t >= at.get(i) && t < at.get(i) + 1000) in++;
            check(in <= 8, "за секунду " + in + " пачек (можно 8)");
        }
        check(sent.size() < 20, "пачек " + sent.size());
        System.out.println("PaintC: мазок 200 пикселей — " + sent.size() + " пачек, не больше 8 в секунду, пиксели и цвета совпали");
        // много сразу: «Всё белое» не в счёт, 2500 правок — пачками по 1000 (сервер берёт до 1024)
        sent.clear();
        int n = 0;
        for (int i = 0; i < Paint.S * Paint.S; i++) if (Paint.paintable(i)) { p.set(i, 0x123456 + n); n++; }
        p.flushNow();
        check(sent.size() == (n + 999) / 1000 && parse(sent.get(0)).size() == 1000, "большая пачка: " + sent.size() + " на " + n);
        sent.clear();
        p.allWhite();
        check(sent.size() == 1 && sent.get(0).length == 1 && sent.get(0)[0] == 2, "«Всё белое» — пакет 2");
    }

    // ---------- инструменты ----------

    static void tools() {
        now = 2_000_000;
        List<byte[]> sent = new ArrayList<>();
        Paint p = fresh(sent, new ArrayList<>());
        int[] front = Paint.faces(Paint.BOX[1])[3]; // перед тела 20,20 8×12
        int cx = front[0] + 3, cy = front[1] + 5;
        p.color = 0xFF112233;
        p.brush = 3;
        p.snapshot();
        p.apply(cx, cy);
        int n = 0;
        for (int i = 0; i < 4096; i++) if (p.canvas[i] == 0xFF112233) n++;
        check(n == 25, "кисть 3 — 5×5: " + n);
        p.apply(front[0], front[1]); // угол грани: не вылезает на соседние
        n = 0;
        for (int i = 0; i < 4096; i++) if (p.canvas[i] == 0xFF112233) n++;
        check(n == 25 + 9, "кисть у края грани — только своя грань (3×3 из 5×5): " + n);
        for (int i = 0; i < 4096; i++) if (p.canvas[i] == 0xFF112233) check(java.util.Arrays.equals(Paint.faceOf(i % 64, i / 64), Paint.faceOf(cx, cy)), "кисть вылезла с грани");
        p.tool = "fill";
        p.color = 0xFF445566;
        p.apply(cx, cy);
        n = 0;
        for (int i = 0; i < 4096; i++) if (p.canvas[i] == 0xFF445566) n++;
        check(n == front[2] * front[3], "заливка грани " + n);
        p.tool = "erase";
        p.brush = 1;
        p.apply(cx, cy);
        check(p.canvas[cy * 64 + cx] == Paint.base()[cy * 64 + cx], "ластик — к белому");
        for (int i = 0; i < 40; i++) p.snapshot();
        check(p.undo.size() == 30, "отмена — 30 шагов");
        // HEX: набор, коротко, Ctrl+V-фильтр
        check(Paint.hexOnly("#a1b2c3zz99").equals("A1B2C3"), "hexOnly");
        p.hexFocus = true;
        p.hex = "";
        for (char c : "f0a".toCharArray()) p.typed(c);
        p.key26(com.mojang.blaze3d.platform.InputConstants.KEY_RETURN, false);
        check((p.color & 0xFFFFFF) == 0xFF00AA && !p.hexFocus, "HEX f0a → FF00AA");
        p.hexFocus = true;
        p.hex = "";
        for (char c : "3a8f3a".toCharArray()) p.typed(c);
        check((p.color & 0xFFFFFF) == 0x3A8F3A, "HEX 6 знаков");
        p.hexFocus = false;
        p.key26(com.mojang.blaze3d.platform.InputConstants.KEY_F, false);
        check(p.tool.equals("fill"), "F — заливка");
        p.key26(com.mojang.blaze3d.platform.InputConstants.KEY_3, false);
        check(p.brush == 3, "3 — кисть 3");
        p.setHsv(0.5f, 1, 1);
        check((p.color & 0xFFFFFF) == 0x00FFFF, "поле цвета: " + Integer.toHexString(p.color));
        p.remember();
        for (int i = 0; i < 20; i++) {
            p.color = 0xFF000000 | i;
            p.remember();
        }
        check(p.recent.size() == 12, "последние цвета — 12");
        // строго: undo возвращает мазок
        Paint q = fresh(sent, new ArrayList<>());
        q.color = 0xFF010203;
        q.dragging = "paint";
        q.snapshot();
        q.apply(cx, cy);
        check(q.canvas[cy * 64 + cx] == 0xFF010203, "мазок");
        q.undoStep();
        check(q.canvas[cy * 64 + cx] == Paint.base()[cy * 64 + cx], "Ctrl+Z вернул");
        System.out.println("инструменты: кисть 1/3/5, заливка грани, ластик, отмена 30, HEX, палитра, последние цвета");
    }

    // ---------- модель: что нарисовано — то и под лучом ----------

    static boolean inTri(double px, double py, float[] xy, int a, int b, int c, double[] w) {
        double ax = xy[2 * a], ay = xy[2 * a + 1], bx = xy[2 * b], by = xy[2 * b + 1], cx = xy[2 * c], cy = xy[2 * c + 1];
        double area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
        if (Math.abs(area) < 1e-12) return false;
        double w0 = ((bx - px) * (cy - py) - (by - py) * (cx - px)) / area, w1 = ((cx - px) * (ay - py) - (cy - py) * (ax - px)) / area, w2 = 1 - w0 - w1;
        if (w0 < 0 || w1 < 0 || w2 < 0) return false;
        w[0] = w0;
        w[1] = w1;
        w[2] = w2;
        return true;
    }

    /** Пиксель развёртки, нарисованный в точке (верхняя грань), −1 — пусто. */
    static int drawnAt(List<Paint.Face> fs, double x, double y) {
        int px = -1;
        double[] w = new double[3];
        for (var f : fs)
            for (int[] t : new int[][] {{0, 1, 2}, {2, 3, 0}})
                if (inTri(x, y, f.xy(), t[0], t[1], t[2], w)) {
                    double u = w[0] * f.uv()[2 * t[0]] + w[1] * f.uv()[2 * t[1]] + w[2] * f.uv()[2 * t[2]];
                    double v = w[0] * f.uv()[2 * t[0] + 1] + w[1] * f.uv()[2 * t[1] + 1] + w[2] * f.uv()[2 * t[2] + 1];
                    px = (int) Math.floor(v * 64) * 64 + (int) Math.floor(u * 64);
                    break;
                }
        return px;
    }

    static void model() {
        Random r = new Random(7);
        int all = 0, same = 0;
        for (float[] yp : new float[][] {{25, 15}, {0, 0}, {120, -30}, {-70, 60}, {200, 10}}) {
            Paint p = new Paint();
            p.yaw = yp[0];
            p.pitch = yp[1];
            List<Paint.Face> fs = Paint.modelFaces(p.modelMatrix(0, 0, 1));
            fs.sort((x, y) -> Double.compare(x.z(), y.z()));
            check(fs.size() >= 6 && fs.size() <= 6 * 3, "видимых граней " + fs.size());
            for (int i = 0; i < 3000; i++) {
                double x = r.nextDouble() * 40 - 20, y = r.nextDouble() * 40 - 20;
                int d = drawnAt(fs, x, y), k = Paint.pick(x, -y, p.yaw, p.pitch);
                if (d < 0 && k < 0) continue;
                all++;
                if (d == k) same++;
            }
        }
        check(all > 1500 && same >= all * 0.97, "модель и луч: совпало " + same + " из " + all);
        System.out.println("модель: видимые грани, нарисованное = под лучом в " + same + " из " + all + " точек");
        // фигурки меню поз строятся для всех поз (у калачика без головы)
        var g = new Gfx(null, true, 1);
        try {
            for (int i = 1; i <= 4; i++) {
                int before = g.rec.size();
                Paint.figure(100, 100, 30, i);
                check(g.rec.size() == before + 1 && g.rec.get(before).xy().length >= 8 * 8, "фигурка позы " + i);
            }
        } finally {
            g.end();
        }
    }

    // ---------- луч в своё тело (матрицы 26.4.1) ----------

    static void body() {
        // камера в начале координат смотрит в −z; игрок в 3 блоках, лицом к камере (bodyRot 0): как LivingEntityRenderer
        Matrix4f vp = new Matrix4f().perspective((float) Math.toRadians(70), 16 / 9f, 0.05f, 100f);
        Matrix4f body = new Matrix4f().translate(0, -0.9f, -3).rotateY((float) Math.toRadians(180)).scale(-1, -1, 1).scale(0.9375f);
        float[][] q = {{0, 0, 0, 0, 0, 0}, {0, 0, 0, 0, 0, 0}, {-5, 2, 0, 0, 0, 0}, {5, 2, 0, 0, 0, 0}, {-1.9f, 12, 0, 0, 0, 0}, {1.9f, 12, 0, 0, 0, 0}};
        int W = 1280, H = 720;
        int hitN = 0;
        for (int i = 0; i < 6; i++) {
            int[] b = Paint.BOX[i], c = Paint.CORNER[i], f = Paint.faces(b)[3];
            // середина пикселя перед-грани (в координатах части: x = угол + tx, y = угол + ty, z = угол — лицо)
            for (int[] t : new int[][] {{1, 1}, {f[2] / 2, f[3] / 2}, {f[2] - 2, f[3] - 2}}) {
                var v = new Vector4f(c[0] + t[0] + 0.5f, c[1] + t[1] + 0.5f, c[2], 1);
                PaintCam.partMatrix(vp, body, q[i]).transform(v);
                double sx = (v.x / v.w + 1) / 2 * W - 0.5, sy = (1 - v.y / v.w) / 2 * H - 0.5;
                int got = PaintCam.pickBody(vp, body, q, false, sx, sy, W, H), want = (f[1] + t[1]) * 64 + f[0] + t[0];
                check(got == want, "луч в часть " + i + " (" + t[0] + "," + t[1] + "): " + got + " ≠ " + want);
                hitN++;
            }
        }
        check(PaintCam.pickBody(vp, body, q, false, 5, 5, W, H) == -1, "мимо тела — −1");
        System.out.println("луч в себя: " + hitN + " пикселей лица попали точно");
    }

    static void unshade() {
        check(PaintCam.unshade(0x643219, 0.5, 1) == 0xC86432, "тень низа");
        check(PaintCam.unshade(0xFFFFFF, 0.6, 0.5) == 0xFFFFFF, "не больше 255");
        check(PaintCam.faceShade(net.minecraft.core.Direction.UP) == 1 && PaintCam.faceShade(net.minecraft.core.Direction.NORTH) == 0.8
            && PaintCam.faceShade(net.minecraft.core.Direction.EAST) == 0.6 && PaintCam.faceShade(net.minecraft.core.Direction.DOWN) == 0.5, "тени граней");
        check(Math.abs(PaintCam.light(15) - 1) < 1e-9 && PaintCam.light(0) == 40 / 255.0 && PaintCam.light(7) < 1, "свет");
    }

    static void wheel() {
        check(PoseWheel.at(0, -100, 2) == 1 && PoseWheel.at(100, 0, 2) == 2 && PoseWheel.at(0, 100, 2) == 3 && PoseWheel.at(-100, 0, 2) == 4, "сектора поз");
        check(PoseWheel.at(10, 10, 2) == 0, "середина — ничего");
        check(PoseWheel.at(80, -60, 2) == 2 && PoseWheel.at(-60, -80, 2) == 1, "углы секторов");
        PoseWheel.open = true;
        PoseWheel.cx = 100;
        PoseWheel.cy = 0;
        check(PoseWheel.button(1, 1) && !PoseWheel.open, "ПКМ — закрыть без выбора");
        check(!PoseWheel.button(0, 1), "закрыто — клик в игру");
        System.out.println("меню поз: 4 сектора, середина, клик");
    }

    static void toasts() {
        Toasts.reset();
        for (int i = 0; i < 7; i++) Toasts.add("info", "n" + i, "");
        check(Toasts.list.size() == 5 && Toasts.list.get(0).title.equals("n2"), "стопка до 5");
        Toasts.reset();
        Toasts.add("good", "Готово", "");
        Toasts.add("good", "Готово", "");
        check(Toasts.list.size() == 1 && Toasts.list.get(0).times == 2, "×2");
        Toasts.add("warn", "a", "x".repeat(300));
        check(Toasts.list.get(1).life == 8.5 && Toasts.list.get(0).life >= 4.5 && Toasts.list.get(0).life < 5, "время 4,5–8,5 с");
        Toasts.busy("Режим", "готовится");
        check(Toasts.list.get(0).busy && Toasts.list.get(0).life == Double.MAX_VALUE, "busy");
        for (int i = 0; i < 6; i++) Toasts.add("info", "z" + i, "");
        check(Toasts.list.size() == 5 && Toasts.list.get(0).busy, "busy не вытесняется");
        Toasts.busy("Режим", null);
        check(Toasts.list.get(0).life < 10, "busy уезжает");
        Toasts.reset();
        System.out.println("тосты: 5 в стопке, ×2, время по длине, busy");
    }

    static String[] t(String json) {
        return Toasts.texts(JsonParser.parseString(json).getAsJsonObject());
    }

    static void round() {
        String[][] want = {
            {"{\"state\":\"lobby\"}", "Хамелеон", "Выбери режим: компас, ПКМ"},
            {"{\"state\":\"wait\",\"n\":2,\"need\":4,\"mode\":\"Классика\"}", "Классика", "Ждём игроков: 2 из 4"},
            {"{\"state\":\"busy\",\"mode\":\"Классика\"}", "Классика", "Карта занята, ждём"},
            {"{\"state\":\"start\",\"left\":9}", "До начала", "info"},
            {"{\"state\":\"prep\",\"role\":\"hider\"}", "Прячься и маскируйся", "hider"},
            {"{\"state\":\"prep\",\"role\":\"hunter\"}", "Прячущиеся маскируются", "hider"},
            {"{\"state\":\"hunt\",\"role\":\"hider\"}", "Охота: не шевелись", "hunter"},
            {"{\"state\":\"hunt\",\"role\":\"hunter\"}", "Охота", "hunter"},
            {"{\"state\":\"end\",\"won\":\"hunters\"}", "Охотники победили", "hunter"},
            {"{\"state\":\"end\",\"won\":\"hiders\"}", "Прячущиеся победили", "hider"},
        };
        for (String[] w : want) {
            String[] g = t(w[0]);
            check(g[0].equals(w[1]) && g[1].equals(w[2]), w[0] + " → " + String.join(" / ", g));
            check(!g[0].matches(".*[a-z].*"), "сырой код в заголовке: " + g[0]);
        }
        // панель — только на арене
        Gfx.headless = true;
        Toasts.reset();
        Toasts.onRound(Channels.utf("{\"state\":\"hunt\",\"left\":7,\"total\":60,\"role\":\"hider\",\"hiders\":3,\"caught\":1}"));
        Toasts.lastState = "hunt";
        Toasts.stateAt = System.currentTimeMillis() - 1000;
        int on, off;
        var g1 = new Gfx(null, true, 1);
        try { Toasts.draw2d(null, 1280, 720, true); } catch (Exception e) { throw new AssertionError(e); } finally { g1.end(); }
        on = g1.rec.size();
        var g2 = new Gfx(null, true, 1);
        try { Toasts.draw2d(null, 1280, 720, false); } catch (Exception e) { throw new AssertionError(e); } finally { g2.end(); }
        off = g2.rec.size();
        check(on > 10 && off == 0, "панель раунда только на арене: " + on + " / " + off);
        Toasts.reset();
        System.out.println("панель раунда: 10 фаз и ролей по-русски, только на арене");
    }

    // ---------- снимки ----------

    /** Кадр (элементы Gfx) в картинку: цвет у каждой вершины, буквы — атлас шрифта, модель — холст. */
    static BufferedImage raster(List<Gfx.Poly> rec, int w, int h, BufferedImage font, BufferedImage canvas) {
        var img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var g = img.createGraphics();
        g.setColor(new java.awt.Color(0x5E, 0x8C, 0x4A)); // «мир»: трава
        g.fillRect(0, 0, w, h);
        g.dispose();
        for (var p : rec) {
            BufferedImage t = p.uv() == null ? null : Paint.MODEL_POLYS.contains(p) ? canvas : font;
            float[] xy = p.xy().clone();
            var v = new Vector2f();
            for (int i = 0; i < xy.length / 2; i++) {
                p.pose().transformPosition(xy[2 * i], xy[2 * i + 1], v);
                xy[2 * i] = v.x;
                xy[2 * i + 1] = v.y;
            }
            var b = p.bounds();
            for (int q = 0; q < xy.length / 8; q++) quad(img, xy, p.uv(), p.col(), q * 4, t, b.left(), b.top(), b.right(), b.bottom());
        }
        return img;
    }

    static void quad(BufferedImage img, float[] xy, float[] uv, int[] col, int o, BufferedImage t, int cx0, int cy0, int cx1, int cy1) {
        for (int[] tri : new int[][] {{0, 1, 2}, {2, 3, 0}}) {
            int a = o + tri[0], b = o + tri[1], c = o + tri[2];
            double ax = xy[2 * a], ay = xy[2 * a + 1], bx = xy[2 * b], by = xy[2 * b + 1], dx = xy[2 * c], dy = xy[2 * c + 1];
            double area = (bx - ax) * (dy - ay) - (by - ay) * (dx - ax);
            if (Math.abs(area) < 1e-9) continue;
            int x0 = (int) Math.max(Math.max(0, cx0), Math.floor(Math.min(ax, Math.min(bx, dx)))), x1 = (int) Math.min(Math.min(img.getWidth(), cx1) - 1, Math.ceil(Math.max(ax, Math.max(bx, dx))));
            int y0 = (int) Math.max(Math.max(0, cy0), Math.floor(Math.min(ay, Math.min(by, dy)))), y1 = (int) Math.min(Math.min(img.getHeight(), cy1) - 1, Math.ceil(Math.max(ay, Math.max(by, dy))));
            for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) {
                double px = x + 0.5, py = y + 0.5;
                double w0 = ((bx - px) * (dy - py) - (by - py) * (dx - px)) / area, w1 = ((dx - px) * (ay - py) - (dy - py) * (ax - px)) / area, w2 = 1 - w0 - w1;
                if (w0 < -1e-9 || w1 < -1e-9 || w2 < -1e-9) continue;
                int cc = 0;
                for (int k = 0; k < 32; k += 8)
                    cc |= Math.min(255, (int) Math.round(w0 * (col[a] >>> k & 255) + w1 * (col[b] >>> k & 255) + w2 * (col[c] >>> k & 255))) << k;
                if (t != null && uv != null) {
                    double u = w0 * uv[2 * a] + w1 * uv[2 * b] + w2 * uv[2 * c], vv = w0 * uv[2 * a + 1] + w1 * uv[2 * b + 1] + w2 * uv[2 * c + 1];
                    int s = t.getRGB((int) Math.max(0, Math.min(t.getWidth() - 1, u * t.getWidth())), (int) Math.max(0, Math.min(t.getHeight() - 1, vv * t.getHeight())));
                    int o2 = 0;
                    for (int k = 0; k < 32; k += 8) o2 |= ((cc >>> k & 255) * (s >>> k & 255) / 255) << k;
                    cc = o2;
                }
                int al = cc >>> 24;
                if (al == 0) continue;
                int d = img.getRGB(x, y), out = 0xFF000000;
                for (int k = 0; k < 24; k += 8) out |= ((cc >> k & 255) * al + (d >> k & 255) * (255 - al)) / 255 << k;
                img.setRGB(x, y, out);
            }
        }
    }

    static void shots(Path dir) throws Exception {
        Gfx.headless = true;
        check(Mono.init(), "шрифт");
        Files.createDirectories(dir);
        BufferedImage font;
        try (var in = Mono.res("mc189_font.png")) { font = ImageIO.read(in); }
        now = 3_000_000;
        Paint p = Paint.INSTANCE;
        Paint.clock = () -> now;
        Paint.out = b -> {};
        Paint.allowed = true;
        Paint.until = now + 47_000;
        Paint.reset();
        Paint.allowed = true;
        p.ensureCanvas();
        // немного раскраски: перед тела, голова
        p.color = 0xFF3A8F3A;
        p.tool = "fill";
        p.apply(21, 21);
        p.apply(9, 9);
        p.color = 0xFF724728;
        p.apply(5, 21);
        p.tool = "brush";
        p.recent.add(0xFF3A8F3A);
        p.recent.add(0xFF724728);
        var canvas = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        canvas.setRGB(0, 0, 64, 64, p.canvas, 0, 64);
        int W = 1280, H = 720;
        Paint.MODEL_POLYS.clear();
        var g = new Gfx(null, true, 1);
        try {
            p.size(W, H);
            p.draw(640, 360, 0);
        } finally {
            g.end();
        }
        check(g.rec.size() > 150, "кадр раскраски: " + g.rec.size());
        check(Paint.MODEL_POLYS.size() == 2, "модель и развёртка с холстом: " + Paint.MODEL_POLYS.size());
        var img = raster(g.rec, W, H, font, canvas);
        int sc = p.sc;
        int u = img.getRGB((p.ux + 21 * p.uk + 1) * sc, (p.uy + 21 * p.uk + 1) * sc);
        check((u & 0xFFFFFF) == 0x3A8F3A, "развёртка показывает холст: " + Integer.toHexString(u));
        ImageIO.write(img, "png", dir.resolve("paint.png").toFile());

        Paint.MODEL_POLYS.clear();
        PoseWheel.hover = 2;
        var g2 = new Gfx(null, true, 1);
        try {
            PoseWheel.frame(W, H, now, true);
        } finally {
            g2.end();
        }
        check(g2.rec.size() > 30 && Paint.MODEL_POLYS.size() == 4, "кадр меню поз: " + g2.rec.size() + ", фигурок " + Paint.MODEL_POLYS.size());
        ImageIO.write(raster(g2.rec, W, H, font, canvas), "png", dir.resolve("pose-wheel.png").toFile());

        Toasts.reset();
        Toasts.add("hider", "Ты прячешься", "60 с, чтобы найти место и раскраситься. Z — краски, X — позы, Shift — слезть со стены.");
        Toasts.add("hunter", "Охота началась", "У охотников 4:00.");
        Toasts.add("good", "Готово", "");
        Toasts.add("good", "Готово", "");
        Toasts.busy("Режим", "Готовится… Пока можно играть здесь");
        for (var t : Toasts.list) t.at -= 1000;
        Toasts.onRound(Channels.utf("{\"state\":\"hunt\",\"left\":7,\"total\":60,\"role\":\"hider\",\"hiders\":3,\"caught\":1}"));
        Toasts.lastState = "hunt";
        Toasts.stateAt = System.currentTimeMillis() - 1000;
        var g3 = new Gfx(null, true, 1);
        try {
            Toasts.draw2d(null, W, H, true);
        } finally {
            g3.end();
        }
        ImageIO.write(raster(g3.rec, W, H, font, canvas), "png", dir.resolve("toasts-round.png").toFile());
        Toasts.reset();
        Paint.reset();
        Gfx.headless = false;
        System.out.println("снимки: " + dir.resolve("paint.png") + ", pose-wheel.png, toasts-round.png");
    }
}
