package mc189.loader;

import net.minecraft.launchwrapper.Launch;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GLContext;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Плавный край мира вместо резкого обрыва чанков: после игрового тумана (EntityRenderer.setupFog)
 * ставим свой — круговой (на NVIDIA), линейный от половины дальности до самого края.
 * Квадратная граница прорисовки уходит в цвет неба целиком, по бокам экрана тоже.
 * Вода, лава, облака (у игры туман EXP), слепота (LINEAR, но близкий) и выключенный в настройках туман не трогаются —
 * ни дальность, ни цвет.
 */
public final class Edge {
    /** доли дальности: начало и конец растворения */
    static final float START = 0.5f, END = 0.97f;

    static Method setStart, setEnd, setMode;
    static Field fGameSettings, fRenderDistance;
    static boolean ready, failed;
    static Boolean radial;
    /** дальность края в блоках (последний кадр) и включён ли туман — для двойников астероидов (Space) */
    static volatile float lastR;
    static volatile boolean lastFog;

    /** Вшито в конец EntityRenderer.setupFog(startCoords, partialTicks). */
    public static void fog(int startCoords) {
        if (startCoords != 0 || failed) return; // 0 — мир; -1 — небо
        try {
            if (!ready) {
                ClassLoader cl = Launch.classLoader;
                Class<?> gl = Class.forName("bfl", false, cl);
                setStart = gl.getDeclaredMethod("b", float.class);
                setEnd = gl.getDeclaredMethod("c", float.class);
                setMode = gl.getDeclaredMethod("d", int.class);
                fGameSettings = Class.forName("ave", false, cl).getDeclaredField("t");
                fRenderDistance = Class.forName("avh", false, cl).getDeclaredField("c");
                for (java.lang.reflect.AccessibleObject a : new java.lang.reflect.AccessibleObject[] {setStart, setEnd, setMode, fGameSettings, fRenderDistance})
                    a.setAccessible(true);
                radial = GLContext.getCapabilities().GL_NV_fog_distance;
                ready = true;
            }
            Object gs = fGameSettings.get(Tall.fMcInst.get(null));
            int rd = fRenderDistance.getInt(gs);
            if (TallView.VRD > 0) rd = Math.min(rd, TallView.VRD); // край — по меньшей из дальностей
            float r = rd * 16f;
            lastR = r;
            lastFog = GL11.glIsEnabled(GL11.GL_FOG);
            if (!lastFog) return; // туман выключен в настройках — не включаем
            // вода, лава, облака — EXP с плотностью (FOG_END игра не трогает), слепота — близкий LINEAR: свой туман и свой цвет
            if (!owns(GL11.glGetInteger(GL11.GL_FOG_MODE), GL11.glGetFloat(GL11.GL_FOG_END), r)) return;
            if (Space.active) GL11.glFog(GL11.GL_FOG_COLOR, Space.fogColor()); // в космосе — растворение в тьму
            boolean planet = !Space.active && Planet.env != null;
            if (planet) Zone.k(); // сила заражённой зоны (сглаживание — раз в кадр): цвет и конец тумана (Planet.tinted/fogEnd)
            if (planet) GL11.glFog(GL11.GL_FOG_COLOR, Planet.fogColor()); // на планете — цвет ENV × свет дня
            setMode.invoke(null, GL11.GL_LINEAR);
            // в космосе туман тянется до двойников астероидов (Space.fogEnd): у блоков и двойников он один,
            // и загрузка настоящих блоков поверх двойника незаметна
            // на планете с двойником поверхности — так же до него (Planet.fogEnd)
            float start = r * START, end = Space.active ? Space.fogEnd(r) : planet ? Planet.fogEnd(r) : r * END;
            if (planet) { // вход в атмосферу (Planet.Anim): облака — туман от 0.6 блока, расходится до обычного
                float fe = Planet.fxFogEnd();
                if (fe < end) {
                    end = Math.max(0.5f, fe);
                    start = Math.min(start, end * 0.05f);
                }
            }
            start = fogStart(start, end);
            setStart.invoke(null, start);
            setEnd.invoke(null, end);
            if (radial) GL11.glFogi(0x855A, 0x855B); // NV_fog_distance: EYE_RADIAL — по расстоянию, а не по глубине
        } catch (Throwable t) {
            failed = true;
            System.err.println("[edge] туман края выключен: " + t);
        }
    }

    /**
     * Начало тумана не дальше 0.6 конца: заражённая зона тянет конец к 80 блокам, а начало (0.5 края) при дальности
     * 11+ чанков оказалось бы дальше конца — LINEAR-туман тогда перевёрнут (близкое в цвет тумана, дальнее видно).
     * Обычный туман (конец 0.97 края, с двойником ещё дальше) не меняется.
     */
    static float fogStart(float start, float end) {
        return Math.min(start, end * 0.6f);
    }

    /** Туман игры — обычный (LINEAR до края), его можно заменить своим: не вода/лава/облака (EXP) и не слепота. */
    static boolean owns(int mode, float end, float r) {
        return mode == GL11.GL_LINEAR && end >= r * 0.4f; // NaN — не трогать
    }

    private Edge() {}
}
