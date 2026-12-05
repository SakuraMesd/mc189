package mc189.loader;

/**
 * Свой рендерер по пути Angelica (docs/RENDERER.md). Этап R1: свой менеджер секций (mc189.render, перенос из
 * Celeritas под LGPL-3.0) вместо RenderGlobal.setupTerrain/renderBlockLayer/updateChunks игры; сборка секций в пуле
 * потоков, по VBO на секцию и слой. Включается галочкой «Свой рендерер» в лаунчере (-Dmc189.renderer=1); с OptiFine
 * не работает — выключается сам (оба переписывают одни и те же классы отрисовки). Выключен — игра рисует как раньше:
 * вставки (TallTransformer.patchRenderer) не делаются вовсе.
 */
public final class Render {
    /** попросили в лаунчере */
    public static final boolean REQUESTED = on(System.getProperty("mc189.renderer"));

    /** лаунчеры передают -Dmc189.renderer=1 (Boolean.getBoolean понимает только "true" — в R0 галочка не включалась) */
    static boolean on(String v) {
        return v != null && (v.equals("1") || v.equalsIgnoreCase("true") || v.equalsIgnoreCase("yes"));
    }
    /** включён (попросили и нет OptiFine) — решает Main после твикеров, до загрузки классов игры */
    public static volatile boolean active;
    public static volatile boolean optifine;

    /** Связь с рендерером (класс Mc189Render грузится загрузчиком игры, сюда — через этот интерфейс). */
    public interface Listener {
        /** Tall.shift: окно сдвинуто на k секций (клиентские Y −16k) — секции переезжают с геометрией. */
        void shift(int k);

        /** строка для F7 (латиница, как остальной оверлей) */
        String status();

        /** строка для отчёта F6 */
        String report();
    }

    public static volatile Listener listener;

    static void decide(java.util.List<String> tweakers) {
        optifine = false;
        for (String t : tweakers) if (t.toLowerCase(java.util.Locale.ROOT).contains("optifine")) optifine = true;
        active = REQUESTED && !optifine;
        if (REQUESTED && optifine) System.out.println("[render] свой рендерер выключен: стоит OptiFine (вместе нельзя)");
        else if (active) System.out.println("[render] свой рендерер включён (этап R1: менеджер секций, сборка в потоках, VBO на секцию)");
    }

    /** Режим отрисовки — для F7 и отчёта F6. */
    public static String mode() {
        if (optifine) return "OptiFine";
        if (!active) return "игра (ванильный)";
        Listener l = listener;
        return "свой (R2)" + (l != null ? ", " + l.report() : "");
    }

    /** Строка для оверлея F7 или null. */
    static String status() {
        Listener l = listener;
        if (!active || l == null) return null;
        try {
            return l.status();
        } catch (Throwable t) {
            return "R1 STATUS ERROR " + t;
        }
    }

    private Render() {}
}
