package honoka.loader26.mods.stands;

import com.google.gson.JsonObject;
import honoka.loader26.kit.Kit;

/**
 * Редактор стоек для брони (docs/STANDS.md) — перенос modules189/stands 1.8.9 на 26.4.1. Сервер — modules/stands, канал
 * honoka:standed (MC189|StandEd), головы — honoka:headq/headl.
 */
public final class Stands {
    static final String CH = "MC189|StandEd";
    private static final Kit kit = new Kit("stands");
    static final Editor editor = new Editor(kit, new Game(kit));

    private Stands() {}

    public static void got(JsonObject o) {
        boolean open = kit.current() == editor;
        if (o.has("op") && o.get("op").getAsString().equals("open") && !open) {
            if (kit.busy()) return;
            editor.opened();
            editor.state(o);
            kit.open(editor);
            kit.log("редактор открыт");
        } else if (open) editor.state(o);
        else if (o.has("msg")) kit.toast("info", "Стойки", o.get("msg").getAsString());
    }

    public static void heads(JsonObject o) {
        editor.heads(o);
    }

    public static honoka.loader26.kit.Window window() {
        return editor;
    }
}
