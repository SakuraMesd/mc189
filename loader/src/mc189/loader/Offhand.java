package mc189.loader;

/** Сервер остаётся единственным владельцем содержимого дополнительной руки. */
public final class Offhand {
    public static final java.util.Map<Integer, int[]> others = new java.util.concurrent.ConcurrentHashMap<Integer, int[]>();
    public static volatile int id = -1, count, damage;
    public static volatile long properties;
    public static volatile boolean available;

    public static void reset(Object handler) {
        id = -1; count = damage = 0; properties = 0; available = false; others.clear();
        try { Tall.sendBytes(handler, "MC189|OffHand", new byte[] {0}); }
        catch (Exception e) { System.err.println("[offhand] запрос: " + e); }
    }

    public static void onOther(byte[] d) {
        if (d.length < 6) return;
        int eid = (d[0] & 255) << 24 | (d[1] & 255) << 16 | (d[2] & 255) << 8 | (d[3] & 255);
        int item = (short)(((d[4] & 255) << 8) | (d[5] & 255));
        if (item == -1 && d.length == 6) others.remove(eid);
        else if (item > 0 && d.length == 17 && (d[6] & 255) > 0 && others.size() < 4096)
            others.put(eid, new int[] {item, d[6] & 255, (short)(((d[7] & 255) << 8) | (d[8] & 255))});
    }

    public static void onPayload(byte[] d) {
        if (d.length < 2) return;
        int nextId = (short)(((d[0] & 255) << 8) | (d[1] & 255));
        if (nextId == -1 && d.length == 2) {
            id = -1; count = damage = 0; properties = 0; available = true;
        } else if (nextId > 0 && d.length == 13 && (d[2] & 255) > 0) {
            int nextDamage = (short)(((d[3] & 255) << 8) | (d[4] & 255));
            long nextProperties = 0;
            for (int i = 5; i < 13; i++) nextProperties = (nextProperties << 8) | (d[i] & 255L);
            count = d[2] & 255; damage = nextDamage; properties = nextProperties; id = nextId; available = true;
        }
    }

    public static void swap() {
        if (!available || Ships.isPiloting()) return;
        try {
            Object handler = Ships.handler();
            if (handler != null) Tall.sendBytes(handler, "MC189|OffHand", new byte[] {1});
        } catch (Exception e) { System.err.println("[offhand] обмен: " + e); }
    }
    public static void click(int button, boolean shift) {
        if (!available || button < 0 || button > 1) return;
        try {
            Object handler = Ships.handler();
            if (handler != null) Tall.sendBytes(handler, "MC189|OffHand", new byte[] {2, (byte)button, (byte)(shift ? 1 : 0)});
        } catch (Exception e) { System.err.println("[offhand] клик: " + e); }
    }
    public static void slotKey(int action, int value) {
        if (!available) return;
        try {
            Object handler = Ships.handler();
            if (handler != null) Tall.sendBytes(handler, "MC189|OffHand", new byte[] {(byte)action, (byte)value});
        } catch (Exception e) { System.err.println("[offhand] клавиша: " + e); }
    }
    private Offhand() {}
}
