package mc189.loader;

/**
 * Связка с loader/src-mc/Mc189Sign.java (тексты табличек 26.3): тот класс собирается после загрузчика,
 * поэтому сам вписывает сюда свою отрисовку и сброс при первой загрузке (первый текст от сервера).
 */
public final class SignHooks {
    /** (partialTicks, камера x y z) — в конце RenderGlobal.renderEntities, из Ships.render */
    public static volatile Render render;
    /** новое подключение или другой мир: тексты прошлых табличек забыть */
    public static volatile Runnable reset;

    public interface Render {
        void render(float pt, double[] cam);
    }

    static void render(float pt) {
        Render r = render;
        if (r == null) return;
        try {
            r.render(pt, Space.camera(pt));
        } catch (Throwable t) {
            render = null;
            System.err.println("[signs] отрисовка текста выключена: " + t);
        }
    }

    static void reset() {
        Runnable r = reset;
        if (r != null) r.run();
    }

    private SignHooks() {}
}
