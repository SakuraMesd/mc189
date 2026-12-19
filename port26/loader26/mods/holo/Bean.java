package honoka.loader26.mods.holo;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/** Поля объекта ↔ JSON: пишется только то, что отличается от умолчания; поля цвета (…Color) — «#AARRGGBB». */
abstract class Bean {
    JsonObject write() {
        JsonObject o = new JsonObject();
        try {
            Bean d = getClass().getDeclaredConstructor().newInstance();
            for (Field f : getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || Modifier.isTransient(f.getModifiers())) continue;
                Class<?> t = f.getType();
                if (t != double.class && t != int.class && t != boolean.class && t != String.class) continue;
                Object v = f.get(this);
                if (v == null || v.equals(f.get(d))) continue;
                if (t == double.class) o.add(f.getName(), new JsonPrimitive(Math.round((Double) v * 1000) / 1000.0));
                else if (t == boolean.class) o.addProperty(f.getName(), (Boolean) v);
                else if (t == String.class) o.addProperty(f.getName(), (String) v);
                else if (f.getName().endsWith("Color")) o.addProperty(f.getName(), String.format("#%08X", (Integer) v));
                else o.addProperty(f.getName(), (Integer) v);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    void read(JsonObject o) {
        for (Field f : getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || Modifier.isTransient(f.getModifiers())) continue;
            JsonElement e = o.get(f.getName());
            if (e == null || !e.isJsonPrimitive()) continue;
            Class<?> t = f.getType();
            try {
                if (t == double.class) {
                    double v = e.getAsDouble();
                    if (!Double.isNaN(v) && Math.abs(v) < 1e6) f.setDouble(this, v);
                } else if (t == boolean.class) f.setBoolean(this, e.getAsBoolean());
                else if (t == String.class) f.set(this, e.getAsString());
                else if (t == int.class) f.setInt(this, f.getName().endsWith("Color") ? color(e.getAsString(), f.getInt(this)) : e.getAsInt());
            } catch (ReflectiveOperationException | RuntimeException ignored) { // чужая запись — остаётся умолчание
            }
        }
    }

    /** «#RRGGBB» или «#AARRGGBB» → ARGB. */
    static int color(String s, int d) {
        String t = s.startsWith("#") ? s.substring(1) : s;
        try {
            if (t.length() == 6) return 0xFF000000 | Integer.parseInt(t, 16);
            if (t.length() == 8) return (int) Long.parseLong(t, 16);
        } catch (NumberFormatException ignored) {
        }
        return d;
    }
}
