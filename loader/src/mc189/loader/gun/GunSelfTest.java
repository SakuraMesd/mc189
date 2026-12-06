package mc189.loader.gun;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.HashMap;
import java.util.Map;

/**
 * Самопроверка пакета gun без игры: java -cp loader/build/classes;loader/lib/gson-2.2.4.jar mc189.loader.gun.GunSelfTest
 * [папка assets/tacz189]. Печатает кости модели, анимации с длинами и пример sample; ошибка — код выхода 1.
 */
public final class GunSelfTest {
    private static int fails;

    public static void main(String[] args) throws Exception {
        File dir = new File(args.length > 0 ? args[0] : "loader/res/assets/tacz189");
        Geo ak = geo(new File(dir, "geo/ak47_geo.json"));
        System.out.println("ak47_geo: текстура " + ak.texW + "x" + ak.texH + ", костей " + ak.bones.size() + ", кубов " + cubes(ak));
        check(ak.bones.size() > 0, "у АК есть кости");
        int roots = 0, uvFaces = 0;
        for (Geo.Bone b : ak.bones) {
            if (b.parent == null) roots++;
            for (Geo.Cube c : b.cubes) for (float[] f : c.faceUv) if (f != null) uvFaces++;
        }
        System.out.println("  корней " + roots + ", граней с UV " + uvFaces + ", root=" + ak.bone("root") + ", muzzle_pos=" + ak.bone("muzzle_pos"));
        Geo ammo = geo(new File(dir, "geo/762x39.json"));
        System.out.println("762x39: текстура " + ammo.texW + "x" + ammo.texH + ", костей " + ammo.bones.size() + ", кубов " + cubes(ammo));

        for (String f : new String[]{"ak47.animation.json", "rifle_default.animation.json"}) {
            Map<String, Anim> m = anims(new File(dir, "animations/" + f));
            StringBuilder sb = new StringBuilder();
            for (Anim a : m.values()) {
                sb.append("\n  ").append(a.name).append(' ').append(String.format(java.util.Locale.ROOT, "%.4f", a.length)).append("s loop=").append(a.loop);
                if (!a.soundNames.isEmpty()) sb.append(" звуков ").append(a.soundNames.size());
            }
            System.out.println(f + ": анимаций " + m.size() + sb);
            check(!m.isEmpty(), f + " не пуст");
        }
        Map<String, Anim> ak47 = anims(new File(dir, "animations/ak47.animation.json"));
        Anim shoot = ak47.get("shoot");
        check(shoot != null, "есть shoot");
        if (shoot != null) {
            Map<String, float[]> out = new HashMap<String, float[]>();
            shoot.sample(0.05f, out);
            float[] bolt = out.get("bolt");
            System.out.println("shoot.sample(0.05): костей " + out.size() + ", bolt=" + fmt(bolt) + ", root=" + fmt(out.get("root")));
            // в файле: bolt position "0.05": [0, 0, 6] (linear)
            check(bolt != null && Math.abs(bolt[5] - 6f) < 1e-4, "bolt pz=6 в кадре 0.05");
            out.clear();
            shoot.sample(0.0667f, out);
            check(Math.abs(out.get("bolt")[5] - 3f) < 0.05f, "bolt pz≈3 между кадрами (linear)");
        }
        Anim rt = ak47.get("reload_tactical");
        if (rt != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < rt.soundNames.size(); i++) sb.append(' ').append(rt.soundTimes.get(i)[0]).append('=').append(rt.soundNames.get(i));
            System.out.println("reload_tactical звуки:" + sb);
        }
        // catmullrom проходит через точки, на краях — значения кадров
        check(Math.abs(Anim.catmull(0, 1, 2, 3, 0f) - 1f) < 1e-6 && Math.abs(Anim.catmull(0, 1, 2, 3, 1f) - 2f) < 1e-6, "catmullrom в узлах");
        check(Math.abs(Anim.catmull(0, 1, 2, 3, 0.5f) - 1.5f) < 1e-6, "catmullrom на прямой");
        // разбор вручную: строка-число, molang, pre/post, масштаб
        String js = "{\"animations\":{\"t\":{\"loop\":true,\"animation_length\":2,\"bones\":{\"b\":{"
                + "\"position\":{\"0\":[0,\"1.5\",0],\"1\":{\"pre\":[2,2,2],\"post\":[4,4,4]},\"2\":[\"query.x*2\",0,0]},"
                + "\"scale\":2}}}}}";
        int mol = Anim.MOLANG_SKIPPED.get();
        Anim t = Anim.load(new java.io.StringReader(js)).get("t");
        Map<String, float[]> o = new HashMap<String, float[]>();
        t.sample(0.5f, o);
        float[] b = o.get("b");
        check(Math.abs(b[3] - 1f) < 1e-5 && Math.abs(b[4] - 1.75f) < 1e-5 && b[6] == 2f, "linear к pre: " + fmt(b));
        o.clear();
        t.sample(1.5f, o);
        check(Math.abs(o.get("b")[3] - 2f) < 1e-5, "от post к molang(0): " + fmt(o.get("b")));
        o.clear();
        t.sample(2.5f, o); // loop: 0.5
        check(Math.abs(o.get("b")[4] - 1.75f) < 1e-5, "loop");
        check(Anim.MOLANG_SKIPPED.get() == mol + 1, "molang посчитан");
        System.out.println("molang-выражений заменено на 0: " + Anim.MOLANG_SKIPPED.get());
        if (fails > 0) {
            System.out.println("ОШИБОК: " + fails);
            System.exit(1);
        }
        System.out.println("GunSelfTest: ОК");
    }

    private static int cubes(Geo g) {
        int n = 0;
        for (Geo.Bone b : g.bones) n += b.cubes.size();
        return n;
    }

    private static Geo geo(File f) throws Exception {
        Reader r = new InputStreamReader(new FileInputStream(f), "UTF-8");
        try {
            return Geo.load(r);
        } finally {
            r.close();
        }
    }

    private static Map<String, Anim> anims(File f) throws Exception {
        Reader r = new InputStreamReader(new FileInputStream(f), "UTF-8");
        try {
            return Anim.load(r);
        } finally {
            r.close();
        }
    }

    private static String fmt(float[] v) {
        if (v == null) return "null";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) sb.append(i > 0 ? "," : "").append(String.format(java.util.Locale.ROOT, "%.3f", v[i]));
        return sb.append(']').toString();
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            fails++;
            System.out.println("НЕ ТАК: " + what);
        }
    }
}
