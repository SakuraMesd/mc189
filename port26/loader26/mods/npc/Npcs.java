package honoka.loader26.mods.npc;

import com.google.gson.JsonObject;
import honoka.loader26.kit.Kit;
import java.nio.charset.StandardCharsets;

/**
 * Редактор НПС 1.8.9 на 26.4.1: справа — NpcEditor загрузчика 1.8.9, слева — панель «Зона нажатия» модуля npc (Panel),
 * обе дословно. Канал honoka:npced (MC189|NpcEd). Моделей Blockbench у НПС в 26 пока нет — размер «по модели» берётся с
 * тела игрока, как в 1.8.9 при модели «нет».
 */
public final class Npcs {
    static final String ED = "MC189|NpcEd";
    static final Kit kit = new Kit("npc");
    static final Npcs self = new Npcs();
    final NpcEditor editor = NpcEditor.INSTANCE;
    final Panel panel;

    /** НПС в мире: где стоит и какая у него зона (модуль npc 1.8.9). */
    static final class Seen {
        String id = "";
        double x, y, z;
        double[] model;
        double[] box;
    }

    private Npcs() {
        panel = new Panel(this);
    }

    /** Ответ сервера: редактор разбирает, открывается вместе с панелью. */
    public static void got(byte[] d) {
        NpcEditor.onPayload(d);
    }

    /** NpcEditor просит показать себя — показываем с панелью (как модуль npc 1.8.9). */
    static void open() {
        if (kit.current() == self.panel) return;
        if (kit.busy()) return;
        kit.open(self.panel);
    }

    static void close() {
        if (kit.current() != null) kit.close(kit.current());
    }

    String selected() {
        return editor.sel;
    }

    JsonObject npc() {
        return editor.npc;
    }

    /** НПС рядом: в 26 положение моделей не известно — нет (зона берётся с тела игрока). */
    Seen byId(String id) {
        return null;
    }

    static double num(JsonObject o, String k, double d) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsDouble() : d;
    }

    static JsonObject json(byte[] d) {
        return com.google.gson.JsonParser.parseString(new String(d, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    public static honoka.loader26.kit.Window window() {
        return self.panel;
    }
}
