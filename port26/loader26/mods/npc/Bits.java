package honoka.loader26.mods.npc;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;

/** Мелочи загрузчика 1.8.9, которыми пользуется NpcEditor (Holo, HoloEditor, HoloText, Screens, Keyboard) — дословно. */
final class Holo {
    static float f(JsonObject o, String k, float d) {
        try {
            return o.has(k) ? o.get(k).getAsFloat() : d;
        } catch (Throwable t) {
            return d;
        }
    }

    static String s(JsonObject o, String k, String d) {
        try {
            return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : d;
        } catch (Throwable t) {
            return d;
        }
    }

    static boolean b(JsonObject o, String k, boolean d) {
        try {
            return o.has(k) ? o.get(k).getAsBoolean() : d;
        } catch (Throwable t) {
            return d;
        }
    }

    static List<String> strings(JsonElement e) {
        List<String> l = new ArrayList<String>();
        if (e != null && e.isJsonArray()) for (JsonElement x : e.getAsJsonArray()) l.add(x.isJsonNull() ? "" : x.getAsString());
        return l;
    }
}

final class HoloEditor {
    static void fill(List<String> l, JsonElement e) {
        l.clear();
        if (e != null && e.isJsonArray()) for (JsonElement x : e.getAsJsonArray()) l.add(x.getAsString());
    }

    static final class Hit {
        final int x, y, w, h;
        final Runnable click, right;
        final String slider;

        Hit(int x, int y, int w, int h, Runnable click, Runnable right, String slider) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.click = click;
            this.right = right;
            this.slider = slider;
        }
    }
}

final class HoloText {
    static final int[] MC = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
            0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};
}

final class Screens {
    static void open(NpcEditor e) {
        Npcs.open();
    }

    static void close(NpcEditor e) {
        Npcs.close();
    }

    static Object font() {
        return null;
    }

    static void warn(String what, Throwable t) {
        Npcs.kit.log(what + ": " + t);
    }
}

/** Коды клавиш LWJGL2 (их шлёт WindowScreen). */
final class Keyboard {
    static final int KEY_ESCAPE = 1, KEY_BACK = 14, KEY_RETURN = 28, KEY_NUMPADENTER = 156, KEY_V = 47, KEY_LEFT = 203, KEY_RIGHT = 205,
            KEY_UP = 200, KEY_DOWN = 208, KEY_HOME = 199, KEY_END = 207, KEY_DELETE = 211, KEY_LCONTROL = 29, KEY_RCONTROL = 157;

    static boolean isKeyDown(int k) {
        return (k == KEY_LCONTROL || k == KEY_RCONTROL) && Npcs.kit.ctrl();
    }

    static String clipboard() {
        return Npcs.kit.clipboard();
    }
}
