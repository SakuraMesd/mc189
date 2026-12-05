package mc189.loader;

/**
 * Свой рендерер по пути Angelica (docs/RENDERER.md). Этап R0: только переключатель и режим в замерах.
 * Включается галочкой «Свой рендерер» в лаунчере (-Dmc189.renderer=1); с OptiFine не работает — выключается сам
 * (оба переписывают одни и те же классы отрисовки).
 */
public final class Render {
    /** попросили в лаунчере */
    public static final boolean REQUESTED = Boolean.getBoolean("mc189.renderer");
    /** включён (попросили и нет OptiFine) — решает Main после твикеров */
    public static volatile boolean active;
    public static volatile boolean optifine;

    static void decide(java.util.List<String> tweakers) {
        optifine = false;
        for (String t : tweakers) if (t.toLowerCase(java.util.Locale.ROOT).contains("optifine")) optifine = true;
        active = REQUESTED && !optifine;
        if (REQUESTED && optifine) System.out.println("[render] свой рендерер выключен: стоит OptiFine (вместе нельзя)");
        else if (active) System.out.println("[render] свой рендерер включён (этап R0: пока рисует игра, только замеры)");
    }

    /** Режим отрисовки — для F7 и отчёта F6. */
    public static String mode() {
        if (optifine) return "OptiFine";
        return active ? "свой (R0)" : "игра (ванильный)";
    }

    private Render() {}
}
