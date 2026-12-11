package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Положение предметов в руке, слоте и на земле (docs/ITEMS-V1.md §13). Сервер: MC189|Hands — JSON {модель: {вид: [9
 * чисел]}} на всех (при входе и после каждой правки); MC189|HandEd — открыть окно настройки (/hand). Окно —
 * {@link HandEditor}, правка уходит MC189|HandC {loc, pose}. Игровая часть — Mc189Hands.
 */
final class Hands {
    /** порядок как в Mc189Hands */
    static final String[] SLOTS = {"third", "first", "head", "gui", "ground", "fixed"};
    static final int THIRD = 0, FIRST = 1, GUI = 3, GROUND = 4;
    static final Map<String, float[][]> map = new HashMap<String, float[][]>();
    /** реестр моделей (только проверка без окна) */
    static Object testRegistry;

    static Method m(String name, Class<?>... args) throws Exception {
        return Class.forName("Mc189Hands", true, Items.cl()).getMethod(name, args);
    }

    static float[][] get(String loc, boolean original) throws Exception {
        return (float[][]) m("get", Object.class, String.class, boolean.class).invoke(null, testRegistry, loc, original);
    }

    static boolean set(Object registry, String loc, float[][] v) {
        try {
            return (Boolean) m("set", Object.class, String.class, float[][].class).invoke(null, registry != null ? registry : testRegistry, loc, v);
        } catch (Throwable t) {
            System.err.println("[hands] " + loc + ": " + (t.getCause() == null ? t : t.getCause()));
            return false;
        }
    }

    /** Модели загружены заново (Items.inject, registry) или часть заменена на ходу (LiveItems, null). */
    static void loaded(Object registry) {
        if (registry != null) {
            try {
                m("clear").invoke(null);
            } catch (Throwable t) {
                System.err.println("[hands] " + t);
                return;
            }
        }
        for (Map.Entry<String, float[][]> e : map.entrySet()) set(registry, e.getKey(), e.getValue());
    }

    /** Новое подключение: настройки прошлого сервера — долой (этот пришлёт свои). */
    static void reset() {
        for (String loc : map.keySet()) set(null, loc, null);
        map.clear();
    }

    static void onPayload(byte[] d) {
        try {
            JsonObject o = new JsonParser().parse(new String(d, Items.UTF8)).getAsJsonObject();
            Map<String, float[][]> now = new HashMap<String, float[][]>();
            for (Map.Entry<String, JsonElement> e : o.entrySet()) {
                float[][] v = new float[SLOTS.length][];
                for (int i = 0; i < SLOTS.length; i++) {
                    JsonElement a = e.getValue().getAsJsonObject().get(SLOTS[i]);
                    if (a == null || !a.isJsonArray() || a.getAsJsonArray().size() != 9) continue;
                    v[i] = new float[9];
                    for (int k = 0; k < 9; k++) v[i][k] = a.getAsJsonArray().get(k).getAsFloat();
                }
                now.put(e.getKey(), v);
            }
            // то, что сейчас крутят в открытом окне, не трогать: правка не сохранена
            String edited = Screens.current instanceof HandEditor ? HandEditor.INSTANCE.loc : null;
            for (String loc : map.keySet()) if (!now.containsKey(loc) && !loc.equals(edited)) set(null, loc, null);
            for (Map.Entry<String, float[][]> e : now.entrySet()) if (!e.getKey().equals(edited)) set(null, e.getKey(), e.getValue());
            map.clear();
            map.putAll(now);
        } catch (Throwable t) {
            System.err.println("[hands] сообщение: " + t);
        }
    }

    /** Отличия от положений самой модели → JSON для сервера. */
    static JsonObject pose(float[][] cur, float[][] own) {
        JsonObject p = new JsonObject();
        for (int i = 0; i < SLOTS.length; i++) {
            boolean same = true;
            for (int k = 0; k < 9; k++) same &= Math.abs(cur[i][k] - own[i][k]) < 0.0006f;
            if (same) continue;
            JsonArray a = new JsonArray();
            for (float f : cur[i]) a.add(new JsonPrimitive(Math.round(f * 1000) / 1000.0));
            p.add(SLOTS[i], a);
        }
        return p;
    }

    static void send(String loc, float[][] cur, float[][] own) {
        try {
            JsonObject o = new JsonObject();
            o.addProperty("loc", loc);
            o.add("pose", pose(cur, own));
            Object hnd = Tall.session == null ? null : Tall.session.get();
            if (hnd != null) Tall.sendBytes(hnd, "MC189|HandC", o.toString().getBytes(Items.UTF8));
        } catch (Throwable t) {
            System.err.println("[hands] отправка: " + t);
        }
    }

    private Hands() {}
}
