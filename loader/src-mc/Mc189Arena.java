import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Правила мини-игры «Хамелеон» в игре (mc189.loader.Arena): выключить ресурс-паки и шейдеры, перестроить мир, если у
 * игрока был другой свет. Имена 1.8.9: ave.R() — ResourcePackRepository (bnm: b() — все паки, c() — включённые,
 * a(список) — включить), bnm$a.d() — имя, ave.e() — перечитать ресурсы, ave.t.k — включённые в настройках,
 * ave.g.a() — перестроить чанки, avh.j — мягкий свет.
 */
public final class Mc189Arena {
    static String shaders;
    static boolean was;

    /** Раз в секунду, пока мини-игра идёт, и один раз — когда кончилась. */
    public static void apply(boolean on) {
        ave mc = ave.A();
        if (mc == null || mc.t == null) return;
        boolean first = on != was;
        was = on;
        boolean rebuild = first && (mc.t.j == 0 || option(mc.t, "ofAoLevel", 1f) != 1f || option(mc.t, "ofDynamicLights", 3f) != 3f);
        if (on) {
            String s = shaderName();
            if (s != null) {
                shaders = s;
                rebuild |= shader("OFF");
                tell(mc, "§7В мини-игре шейдеры выключены — вернутся, когда выйдешь.");
            }
            if (!mc.R().c().isEmpty()) {
                tell(mc, "§7В мини-игре ресурспаки выключены — вернутся, когда выйдешь.");
                mc.R().a(new ArrayList<bnm.a>());
                mc.e();
                rebuild = false; // перечитывание ресурсов мир уже перестроило
            }
        } else {
            if (shaders != null) rebuild |= shader(shaders);
            shaders = null;
            List<bnm.a> back = new ArrayList<bnm.a>();
            for (String n : mc.t.k) for (bnm.a e : mc.R().b()) if (e.d().equals(n)) back.add(e);
            if (!back.isEmpty() && !back.equals(mc.R().c())) {
                mc.R().a(back);
                mc.e();
                rebuild = false;
            }
        }
        if (rebuild && mc.g != null && mc.f != null) mc.g.a();
    }

    static void tell(ave mc, String s) {
        try {
            if (mc.h != null) ((pk) mc.h).a((eu) new fa(s));
        } catch (Throwable ignored) {
        }
    }

    /** Число из настроек OptiFine (нет OptiFine — def). */
    static float option(Object t, String name, float def) {
        try {
            return ((Number) t.getClass().getField(name).get(t)).floatValue();
        } catch (Throwable e) {
            return def;
        }
    }

    static Class<?> sh() throws Exception {
        return Class.forName("net.optifine.shaders.Shaders");
    }

    /** Имя включённых шейдеров; null — выключены или OptiFine нет. */
    static String shaderName() {
        try {
            if (!(Boolean) Class.forName("Config").getMethod("isShaders").invoke(null)) return null;
            return (String) sh().getMethod("getShaderPackName").invoke(null);
        } catch (Throwable e) {
            return null;
        }
    }

    static boolean shader(String name) {
        try {
            sh().getMethod("setShaderPack", String.class).invoke(null, name);
            sh().getMethod("uninit").invoke(null);
            return true;
        } catch (Throwable e) {
            System.err.println("[arena] шейдеры: " + e);
            return false;
        }
    }
}
