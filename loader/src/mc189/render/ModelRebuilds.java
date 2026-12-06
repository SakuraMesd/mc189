/*
 * Своё (MC189): пересборки секций с моделями Blockbench — счётчики и ограничение частоты (-Dmc189.bb.rebuild=1).
 *
 * This file is part of the mc189-render module and is licensed under the GNU Lesser General Public License,
 * version 3 (see LICENSE-LGPL-3.0.txt in this directory).
 */
package mc189.render;

/**
 * -Dmc189.bb.rebuild=1: секция, в которой при последней сборке были модели Blockbench (Mc189Model), собирается заново
 * не чаще раза в {@link #FRAMES} кадров (кадр — вызов setupTerrain): пометка «грязная» не теряется, сборка лишь ждёт
 * (секция остаётся в списке грязных), итоговая картинка та же. Первая пересборка после затишья — сразу.
 * Счётчики: пересборок секций с моделями за последнюю секунду (всего и наибольшее у одной секции), сколько раз сборка
 * отложена — строка F7 (R2); секция чаще {@link #WARN} раз/с — строка в лог (не чаще раза в секунду).
 * -Dmc189.bb.rebuild.frames=0 — только счётчики, без задержки (для сравнения «сразу» и «с задержкой»).
 * По умолчанию вкл. (docs/RENDERER-R2.md «Модели Blockbench: сравнение»); -Dmc189.bb.rebuild=0 — выкл., не делается ничего
 * (менеджер и сборка — как раньше).
 */
public final class ModelRebuilds {
    public static final boolean ON = !"0".equals(System.getProperty("mc189.bb.rebuild"));
    /** не чаще раза в столько кадров на секцию с моделями; 0 — без задержки */
    public static final int FRAMES = Math.max(0, Integer.getInteger("mc189.bb.rebuild.frames", 8));
    /** порог строки в лог: пересборок одной секции с моделями за секунду */
    public static final int WARN = Math.max(1, Integer.getInteger("mc189.bb.rebuild.warn", 10));

    /** кадров (вызовов setupTerrain) с начала */
    int tick;
    /** секунда счёта (nanoTime / 1e9) и счёт в ней: всего, наибольшее у секции; итоги прошлой секунды */
    long second = Long.MIN_VALUE;
    int secBuilds, secMax, rate, rateMax;
    long lastWarn = Long.MIN_VALUE;
    /** всего с начала: пересборок секций с моделями, отложено (секция·кадр), строк в лог пропущено */
    public long total, held, suppressed;

    void frame() {
        tick++;
        roll(System.nanoTime() / 1_000_000_000L);
    }

    void roll(long sec) {
        if (sec == second) return;
        // прошлая секунда — итог; если пропущено больше секунды — ноль
        if (sec == second + 1) {
            rate = secBuilds;
            rateMax = secMax;
        } else {
            rate = 0;
            rateMax = 0;
        }
        second = sec;
        secBuilds = 0;
        secMax = 0;
    }

    /** Сборку секции отложить (собрана недавно, в ней модели). */
    boolean hold(RenderSection s) {
        if (FRAMES == 0 || s.models == 0 || !s.built || tick - s.mdlTick >= FRAMES) return false;
        held++;
        return true;
    }

    /** Секция собрана (загружена): models — моделей в новой сборке. */
    void built(RenderSection s, int models) {
        boolean had = s.models > 0;
        s.models = models;
        if (models == 0 && !had) return;
        s.mdlTick = tick;
        long now = System.nanoTime(), sec = now / 1_000_000_000L;
        roll(sec);
        total++;
        secBuilds++;
        if (s.mdlSecond != sec) {
            s.mdlSecond = sec;
            s.mdlCount = 0;
        }
        int c = ++s.mdlCount;
        if (c > secMax) secMax = c;
        if (c == WARN + 1) {
            if (now - lastWarn >= 1_000_000_000L) {
                lastWarn = now;
                System.out.println("[render] секция " + s.x + "," + s.y + "," + s.z + " с моделями Blockbench (" + models
                        + ") перестраивается чаще " + WARN + " раз/с" + (suppressed > 0 ? " (ещё таких строк пропущено " + suppressed + ")" : ""));
                suppressed = 0;
            } else {
                suppressed++;
            }
        }
    }

    /** для F7 (латиница) */
    String status() {
        roll(System.nanoTime() / 1_000_000_000L);
        return String.format(java.util.Locale.ROOT, "  MDL %d/S MAX %d HOLD %d", rate, rateMax, held);
    }
}
