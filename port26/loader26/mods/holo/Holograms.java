package honoka.loader26.mods.holo;

import com.google.gson.JsonObject;
import honoka.loader26.kit.Kit;

/**
 * Редактор голограмм-холстов (docs/HOLO2.md) — перенос modules189/holograms 1.8.9 на 26.4.1. Канал honoka:holoed
 * (MC189|HoloEd). Сами голограммы в мире рисует загрузчик (Panels).
 */
public final class Holograms {
    private static final Kit kit = new Kit("holograms");
    private static final World world = new World(kit);
    static final Editor editor = new Editor(kit, world);

    static {
        Kit.ticks.add(Holograms::tick);
    }

    private Holograms() {}

    /**
     * Живая правка (World.sync 1.8.9): тег правимой голограммы и её доска (style.board), null — правка кончилась, дальше —
     * присланное сервером. Подписывается тот, кто рисует голограммы в мире (Panels); не подписан — правка видна после
     * сохранения (0.3 с).
     */
    public static volatile java.util.function.BiConsumer<String, JsonObject> preview;
    private static long previewAt;

    static void live(String tag, Board b) {
        var p = preview;
        if (p == null || tag == null) return;
        long now = System.currentTimeMillis();
        if (b != null && now - previewAt < 50) return;
        previewAt = now;
        p.accept(tag, b == null ? null : b.json());
    }

    public static void got(JsonObject o) {
        boolean open = kit.current() == editor, want = o.has("op") && o.get("op").getAsString().equals("open");
        if (!open && !want) {
            if (o.has("msg")) kit.toast("info", "Голограммы", o.get("msg").getAsString());
            return;
        }
        if (!open && kit.busy()) return;
        editor.got(o);
        if (open) return;
        editor.opened();
        kit.open(editor);
        kit.log("редактор открыт");
    }

    /** 20 раз в секунду, пока открыт редактор (kit.every 1.8.9): держалки «В мире», прилипание. */
    public static void tick() {
        if (kit.current() == editor) editor.stage.tick();
    }

    public static honoka.loader26.kit.Window window() {
        return editor;
    }
}
