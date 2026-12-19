package honoka.loader26;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.material.FogType;

/**
 * Плавный край мира (Edge 1.8.9): после тумана игры (конец FogRenderer.setupFog) туман дальности — свой, от половины
 * дальности до 0.97 её. У 26.4.1 туман края уже круговой (fog_cylindrical_distance в fog.glsl), но узкий:
 * последние r/10 (4…64 блока) — обрыв чанков заметен; в 1.8.9 растворение начиналось с половины.
 * Вода, лава, снег (туман камеры не NONE), слепота и тьма не трогаются; выключенный туман (F3) игра и так не рисует.
 * Выключить: {"edgeFog":false} в honoka-perf.json; -Dhonoka.ab=edgeFog — сравнить «с/без» в первую минуту.
 */
public final class Edge {
    /** доли дальности: начало и конец растворения */
    static final float START = 0.5f, END = 0.97f;
    static volatile boolean failed;

    /** Вшито перед возвратом FogRenderer.setupFog: data — туман этого кадра. */
    public static void fog(FogData data, Camera camera) {
        if (failed || data == null || !PerfFlags.on("edgeFog")) return;
        try {
            if (camera.getFogType() != FogType.NONE) return;
            if (camera.entity() instanceof LivingEntity e && (e.hasEffect(MobEffects.BLINDNESS) || e.hasEffect(MobEffects.DARKNESS))) return;
            float[] v = range(data.renderDistanceStart, data.renderDistanceEnd);
            if (v == null) return;
            data.renderDistanceStart = v[0];
            data.renderDistanceEnd = v[1];
        } catch (RuntimeException | LinkageError t) {
            failed = true;
            Log.error("туман края выключен", t);
        }
    }

    /**
     * Туман дальности игры (start, end = дальность в блоках) → свой: [0.5 r, 0.97 r]. null — не наш случай
     * (owns 1.8.9: конец не дальность — значит его уже поменяли, NaN — не трогать).
     */
    static float[] range(float start, float r) {
        if (!owns(start, r)) return null;
        float end = r * END;
        return new float[] {fogStart(r * START, end), end};
    }

    /** Ванильный туман края: начинается до конца и не раньше r − 64 − 1. */
    static boolean owns(float start, float r) {
        return r > 0 && Float.isFinite(r) && Float.isFinite(start) && start < r && start >= r - 65f;
    }

    /** Начало не дальше 0.6 конца (fogStart 1.8.9): перевёрнутого тумана не бывает. */
    static float fogStart(float start, float end) {
        return Math.min(start, end * 0.6f);
    }

    /** Доля тумана на расстоянии d (linear_fog_value из fog.glsl) — для проверки без игры. */
    static float value(float d, float start, float end) {
        if (d <= start) return 0;
        if (d >= end) return 1;
        return (d - start) / (end - start);
    }

    private Edge() {}
}
