package honoka.loader26;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.Lighting;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.util.CheckClassAdapter;

/**
 * Проверка «Хамелеона» (W2-cham-world) без окна: ChamCheck <client-26.4.1.jar> <loader/src/mc189/loader/Pose.java 1.8.9>.
 * Правки PatchesCham на всех классах игры (после Agent, как в игре) + проверка байткода, таблицы поз против 1.8.9,
 * вплотную к стене (fit), движение (Move) на модели тела, затенение light.glsl, пакет posec, рост и камера.
 */
final class ChamCheck {
    static int ok;

    static void check(boolean c, String what) {
        if (!c) throw new AssertionError(what);
        ok++;
    }

    public static void main(String[] a) throws Exception {
        System.setProperty("joml.nounsafe", "true");
        patches(Path.of(a[0]));
        tables(Path.of(a[1]));
        fit();
        move();
        shade(Path.of(a[0]));
        net();
        scale();
        System.out.println("ChamCheck: проверок " + ok + " — все прошли");
    }

    /** Все правки находят место на client-26.4.1.jar, байткод проходит CheckClassAdapter. */
    static void patches(Path jar) throws Exception {
        var agent = new Agent();
        var cham = new PatchesCham(java.util.Set.of(), false);
        int changed = 0;
        try (var j = new JarFile(jar.toFile())) {
            for (var e = j.entries(); e.hasMoreElements();) {
                var en = e.nextElement();
                if (!en.getName().endsWith(".class")) continue;
                String name = en.getName().replaceFirst("[.]class$", "");
                byte[] b;
                try (var in = j.getInputStream(en)) { b = in.readAllBytes(); }
                byte[] first = agent.transform(null, name, null, null, b);
                byte[] out = cham.transform(null, name, null, null, first == null ? b : first);
                if (out == null) continue;
                changed++;
                new ClassReader(out).accept(new CheckClassAdapter(new ClassWriter(0), true), ClassReader.EXPAND_FRAMES);
            }
        }
        for (var p : PatchesCham.PATCHES) {
            check(cham.applied.contains(p.id()), "правка не применилась: " + p.id() + " (" + p.owner() + "." + p.method() + ")");
            System.out.println("правка " + p.id() + ": " + p.owner() + "." + p.method() + " — применена");
        }
        check(cham.off.isEmpty(), "выключены " + cham.off);
        System.out.println("классов изменено: " + changed);
    }

    /** Числа поля name из исходника 1.8.9 подряд (null пропускаются). */
    static List<Double> numbers(String src, String name) {
        Matcher m = Pattern.compile("\\b" + name + "\\s*=\\s*\\{(.*?)\\};", Pattern.DOTALL).matcher(src);
        if (!m.find()) throw new AssertionError("в Pose.java 1.8.9 нет " + name);
        List<Double> v = new ArrayList<>();
        Matcher n = Pattern.compile("-?\\d+(?:\\.\\d+)?").matcher(m.group(1));
        while (n.find()) v.add(Double.parseDouble(n.group()));
        return v;
    }

    static List<Double> flat(Object o) {
        List<Double> v = new ArrayList<>();
        if (o == null) return v;
        if (o instanceof float[] f) for (float x : f) v.add((double) x);
        else if (o instanceof double[] d) for (double x : d) v.add(x);
        else for (Object x : (Object[]) o) v.addAll(flat(x));
        return v;
    }

    static void same(String src, String name, Object ours) {
        List<Double> want = numbers(src, name), got = flat(ours);
        check(want.size() == got.size(), name + ": чисел " + got.size() + " ≠ " + want.size());
        for (int i = 0; i < want.size(); i++)
            check(Math.abs(want.get(i) - got.get(i)) < 1e-6, name + "[" + i + "]: " + got.get(i) + " ≠ " + want.get(i));
    }

    /** Углы и точки частей, размеры фигур, наклон тела, рост в позе — как в mc189.loader.Pose. */
    static void tables(Path pose189) throws Exception {
        String src = Files.readString(pose189, StandardCharsets.UTF_8);
        same(src, "ANGLES", Pose.ANGLES);
        same(src, "STAND", Pose.STAND);
        same(src, "FRONT", Pose.FRONT);
        same(src, "HALF", Pose.HALF);
        same(src, "HIGH", Pose.HIGH);
        same(src, "CUBE", Pose.CUBE);
        same(src, "BODY", Pose.BODY);
        same(src, "TALL", Pose.TALL);
        check(src.contains("PX = 0.9375 / 16") && Pose.PX == 0.9375 / 16, "PX");
        check(src.contains("PULL = 0.12, MOVE = 0.4, GAP = 0.001") && Pose.PULL == 0.12 && Pose.MOVE == 0.4 && Pose.GAP == 0.001, "PULL/MOVE/GAP");
        check(Pose.place(4, false) == Pose.CUBE && Pose.place(1, true) == Pose.FRONT && Pose.place(3, false) == Pose.STAND, "place");
        System.out.println("позы: таблицы совпадают с 1.8.9");
    }

    /** Вплотную к стене: притянуть, отодвинуть, не влезает, далеко. */
    static void fit() {
        List<double[]> wall = List.of(new double[] {1, -1, 2, 2}); // стена x 1..2
        double[] f = Pose.fit(wall, 0.85, 0.5, 0.1, 0.1, 0.1);
        check(f != null && Math.abs(f[0] - (1 - 0.1 - 0.001)) < 1e-9 && f[1] == 0.5 && f[2] == 2, "притянуть к +x");
        f = Pose.fit(wall, 0.95, 0.5, 0.2, 0.1, 0.05); // широкая фигура заходит в стену — отодвинуть
        check(f != null && Math.abs(f[0] - 0.799) < 1e-9 && f[2] == 2, "отодвинуть от стены");
        f = Pose.fit(wall, 0.0, 0.5, 0.1, 0.1, 0.1);
        check(f != null && f[0] == 0.0 && f[2] == 0, "стена далеко — стоит");
        f = Pose.fit(List.of(new double[] {-1, -1, 0, 2}, new double[] {0.3, -1, 1, 2}), 0.15, 0.5, 0.2, 0.1, 0.05);
        check(f == null, "в щель не влезает");
        f = Pose.fit(List.of(new double[] {-1, 0, 2, 1}), 0.5, -0.1, 0.1, 0.3, 0.1); // стена z 0..1, фигура толщиной 0,6
        check(f != null && Math.abs(f[1] - (-0.301)) < 1e-9 && f[2] == 8, "к +z");
    }

    /** Движение на модели тела: вход — скорость, стена, клавиши; выход — висит / прыжок. */
    static void move() {
        Move.reset();
        Move.hider = true;
        var b = new Move.Body();
        // земля не загрузилась — висит
        b.vy = -0.5;
        b.fall = 3;
        check(Move.before(b, -0.5, true, true) && b.vy == 0 && b.fall == 0, "висит, пока нет земли");
        // вне арены — ничего
        b = air(-0.3);
        b.jump = true;
        check(!Move.before(b, -0.3, false, false) && b.vy == -0.3, "вне арены — как в игре");
        // двойной прыжок: один раз до земли
        Move.reset();
        b = air(-0.2);
        b.jump = true;
        check(!Move.before(b, -0.2, true, false) && Math.abs((b.vy - 0.08) * 0.98 - 0.42) < 1e-12, "второй прыжок = 0,42");
        b = air(0.3);
        b.jump = false;
        Move.before(b, 0.3, true, false);
        b.jump = true;
        Move.before(b, 0.3, true, false);
        check(b.vy == 0.3, "третьего прыжка нет");
        b = air(0);
        b.onGround = true;
        b.jump = false;
        Move.before(b, 0, true, false); // земля — снова можно
        b = air(-0.1);
        b.jump = true;
        Move.before(b, -0.1, true, false);
        check(b.vy > 0.4, "после земли — снова двойной");
        // прилипание: падает, жмёт вперёд, упёрся
        Move.reset();
        b = air(-0.3);
        Move.before(b, -0.3, true, false);
        b.moving = true;
        b.wall = true;
        Move.after(b, true);
        check(Move.stuck && b.vy == 0, "прилип на спуске");
        b = air(-0.08);
        b.x = Move.atX;
        b.y = Move.atY;
        b.z = Move.atZ;
        b.onGround = true;
        check(Move.before(b, -0.08, true, false) && b.vy == 0 && !b.onGround, "висит на стене");
        // слезть — Shift; снова не липнет до земли
        b = air(-0.08);
        b.shift = true;
        check(!Move.before(b, -0.08, true, false) && !Move.stuck && Move.slid, "Shift — слез");
        b = air(-0.3);
        b.moving = b.wall = true;
        Move.before(b, -0.3, true, false);
        Move.after(b, true);
        check(!Move.stuck, "после Shift не липнет до земли");
        // на подъёме не липнет
        Move.reset();
        b = air(0.3);
        b.moving = b.wall = true;
        Move.before(b, 0.3, true, false);
        Move.after(b, true);
        check(!Move.stuck, "на подъёме не липнет");
        // второй прыжок у стены — это взлёт: не липнет в этот тик
        Move.reset();
        b = air(-0.2);
        b.jump = b.moving = b.wall = true;
        Move.before(b, -0.2, true, false);
        Move.after(b, true);
        check(!Move.stuck, "прыжок — не липнет");
        // охотник не липнет, прыгает
        Move.reset();
        Move.hider = false;
        b = air(-0.3);
        b.moving = b.wall = true;
        Move.before(b, -0.3, true, false);
        Move.after(b, true);
        check(!Move.stuck, "охотник не липнет");
        // унесло (телепорт) — отлип
        Move.reset();
        Move.hider = true;
        b = air(-0.3);
        b.moving = b.wall = true;
        Move.before(b, -0.3, true, false);
        Move.after(b, true);
        b = air(-0.1);
        b.x = Move.atX + 3;
        check(!Move.before(b, -0.1, true, false) && !Move.stuck, "телепорт — отлип");
        Move.reset();
        Move.hider = false;
        System.out.println("движение: двойной прыжок, прилипание, Shift, подъём, висит без земли — как Mc189Move");
    }

    static Move.Body air(double vy) {
        var b = new Move.Body();
        b.vy = vy;
        b.x = 10;
        b.y = 70;
        b.z = 10;
        return b;
    }

    /** light.glsl игры: своя minecraft_compute_light встаёт, грани — как у блоков, свет мира особый только на арене. */
    static void shade(Path jar) throws Exception {
        String src;
        try (var j = new JarFile(jar.toFile()); var in = j.getInputStream(j.getEntry("assets/minecraft/shaders/include/light.glsl"))) {
            src = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        String out = Arena.include(src, Identifier.withDefaultNamespace("shaders/include/light.glsl"));
        check(!out.equals(src) && out.contains("lightDir0.y < -1.5") && out.contains("minecraft_mix_light_separate"), "light.glsl не правится");
        check(out.chars().allMatch(c -> c < 128), "в шейдере не-ASCII");
        check(Arena.include("x", Identifier.withDefaultNamespace("shaders/include/fog.glsl")).equals("x"), "чужой файл");
        // тот же расчёт, что в шейдере: mix = min(1, max(0, (f−0,4)/0,6)·0,6 + 0,4) = f
        double[][] faces = {{0, 1, 0, 1}, {0, -1, 0, 0.5}, {0, 0, 1, 0.8}, {0, 0, -1, 0.8}, {1, 0, 0, 0.6}, {-1, 0, 0, 0.6}};
        for (double[] n : faces) {
            double f = n[0] * n[0] * 0.6 + n[2] * n[2] * 0.8 + n[1] * n[1] * (n[1] > 0 ? 1 : 0.5);
            double mix = Math.min(1, Math.max(0, (f - 0.4) / 0.6) * 0.6 + 0.4);
            check(Math.abs(mix - n[3]) < 1e-9, "грань " + n[0] + "," + n[1] + "," + n[2]);
        }
        var v = new org.joml.Vector3f(0.2f, 1, -0.7f);
        Arena.set(true);
        check(Arena.light(Lighting.Entry.LEVEL, v, 0).y() < -1.5 && Arena.light(Lighting.Entry.LEVEL, v, 1) == v
            && Arena.light(Lighting.Entry.ITEMS_3D, v, 0) == v, "свет на арене");
        check(Arena.gamma(0.3f) == 1f && !Arena.ao(true) && Arena.noDust() && Arena.keepOptions(), "правила арены");
        Arena.set(false);
        check(Arena.light(Lighting.Entry.LEVEL, v, 0) == v && Arena.gamma(0.3f) == 0.3f && Arena.ao(true) && !Arena.noDust(), "вне арены — как в игре");
        System.out.println("арена: light.glsl правится, грани 1/0,8/0,6/0,5, яркость, без мягкого света и пыли");
    }

    /** honoka:posec как читает модуль chameleon (pose_parse), honoka:pose с местом и стеной. */
    static void net() {
        byte[] p = Pose.packet(3, 90f, 1.25, -7.5, true);
        var bb = ByteBuffer.wrap(p);
        check(p.length == 22 && bb.get() == 3 && bb.getFloat() == 90f && bb.getDouble() == 1.25 && bb.getDouble() == -7.5 && bb.get() == 1, "posec 22 байта");
        check(Pose.packet(0, 10f, Double.NaN, 0, false).length == 5, "posec 5 байт");
        Pose.reset();
        Pose.onPayload(JsonParser.parseString("{\"name\":\"Bob\",\"pose\":4,\"yaw\":180,\"front\":true,\"x\":1.5,\"z\":2.5}").getAsJsonObject());
        var q = Pose.of("bob");
        check(q != null && q.pose == 4 && q.yaw == 180 && q.front && q.x == 1.5 && q.z == 2.5, "pose с местом");
        Pose.onPayload(JsonParser.parseString("{\"name\":\"Bob\",\"pose\":0,\"yaw\":0}").getAsJsonObject());
        check(Pose.of("bob") == null, "встал");
        Pose.reset();
    }

    /** Рост: ближняя граница, отвод F5, качание, выталкивание. */
    static void scale() {
        Scale.localScale = 1f;
        check(Scale.near(0.05f) == 0.05f && Scale.zoom(4f) == 4f && !Scale.noBob(), "обычный рост");
        Scale.localScale = 0.35f;
        check(Math.abs(Scale.near(0.05f) - 0.0175f) < 1e-7 && Scale.zoom(1.4f) == 1.6f && Scale.zoom(4f) == 4f && Scale.noBob(), "маленький");
        Scale.localScale = 0.1f;
        check(Math.abs(Scale.near(0.05f) - 0.01f) < 1e-7, "ближняя граница не меньше 0,2 от обычной");
        Scale.localScale = 1f;
        check(Pose.TALL[Pose.CURL] == 0.47f && Pose.TALL[3] == 0.35f, "рост в позе");
        System.out.println("рост: ближняя граница, F5 ≥ 1,6, без качания");
    }
}
