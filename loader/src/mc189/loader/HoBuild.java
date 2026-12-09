package mc189.loader;

/** Сервер разрешает режим отдельно для каждого подключения. */
public final class HoBuild {
    public static volatile boolean active;
    public static void reset() { active = false; }
    public static void onPayload(byte[] data) {
        if (data.length == 1 && (data[0] == 0 || data[0] == 1)) active = data[0] == 1;
    }
    public static float reach(float original) { return active ? 100.0f : original; }
    public static int delay(int original) { return active ? 0 : original; }
    private HoBuild() {}
}
