package mc189.loader;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Правила мини-игры «Хамелеон» у всех одинаковые (docs/CHAMELEON-MODE.md): сервер шлёт MC189|Arena (1 байт: 1 — да,
 * 0 — нет). Пока да: без теней под игроками, игрок затенён как блоки (ArenaShade), яркость одна у всех и без мягкого света
 * (он темнит углы у блоков, а на игроке его нет — выдавал бы), без шейдеров и динамического света
 * OptiFine, без своих ресурс-паков (выключаются, поставить нельзя) и без пыли под ногами. Настройки игрока не
 * меняются: вставки подменяют их только на время (игровая часть — Mc189Arena); вышел — всё как было.
 */
public final class Arena {
    public static volatile boolean on;
    /** новое подключение: если сервер за это время не скажет снова «мини-игра» — выключить */
    static volatile long offAt;
    static boolean applied;
    static long checkedAt, noWorldAt;
    static Method mApply;
    /** что вшито (проверка без окна) */
    public static final Set<String> hooks = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());

    static void onPayload(byte[] d) {
        on = d.length > 0 && d[0] == 1;
        offAt = 0;
    }

    /** Новое подключение (MC189|Hello): правила прошлого сервера — до ответа нового (чтобы не грузить паки дважды). */
    static void reset() {
        if (on) offAt = System.currentTimeMillis() + 5000;
    }

    /** Каждый кадр. */
    static void pump() {
        if (!on && !applied) return;
        long now = System.currentTimeMillis();
        if (on) {
            if (offAt > 0 && now > offAt) on = false;
            boolean world = Tall.mcWorld() != null;
            if (world) noWorldAt = 0;
            else if (noWorldAt == 0) noWorldAt = now;
            else if (now - noWorldAt > 15000) on = false; // вышел в меню
        }
        if (on == applied && (!on || now - checkedAt < 1000)) return;
        checkedAt = now;
        applied = on;
        try {
            if (mApply == null) mApply = Class.forName("Mc189Arena", true, Items.cl()).getMethod("apply", boolean.class);
            mApply.invoke(null, on);
        } catch (Throwable t) {
            System.err.println("[arena] " + t);
        }
    }

    // ---------- вшито в игру ----------

    /** Яркость из настроек (EntityRenderer.updateLightmap): у всех полная. */
    public static float gamma(float v) {
        return on ? 1f : v;
    }

    /** Мягкое освещение (Minecraft.isAmbientOcclusionEnabled): выключено у всех. */
    public static boolean ao(boolean v) {
        return !on && !SkyLight.flat && v;
    }

    /** Сила мягкого света OptiFine. */
    public static float aoLevel(float v) {
        return on || SkyLight.flat ? 0f : v;
    }

    /** Динамический свет OptiFine. */
    public static boolean dynamic(boolean v) {
        return !on && v;
    }

    /** Ресурс-паки, которые хотят поставить (ResourcePackRepository.setRepositories). */
    public static List<Object> packs(List<Object> l) {
        return on ? new ArrayList<Object>() : l;
    }

    /** Пыль под ногами бегущего (Entity.createRunningParticles). */
    public static boolean noDust() {
        return on;
    }

    private Arena() {}
}
