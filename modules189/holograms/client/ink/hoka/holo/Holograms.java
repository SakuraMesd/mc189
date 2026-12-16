package ink.hoka.holo;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import mc189.loader.ClientModule;
import mc189.loader.Kit;

import java.nio.charset.StandardCharsets;

/**
 * Голограммы-холсты и их редактор (docs/HOLO2.md). Забирает у загрузчика каналы MC189|Holo (что показать) и MC189|HoloEd (редактор); прежние
 * голограммы рисует по-прежнему загрузчик. Сервер — modules/holograms.
 */
public final class Holograms implements ClientModule {
    private Kit kit;
    private World world;
    private Editor editor;
    /** обновились с открытым окном: открыть снова, как только сервер ответит */
    private boolean again;

    @Override
    public void enable(Kit k) {
        kit = k;
        world = new World(k);
        editor = new Editor(k, world);
        k.take("MC189|Holo", world::got);
        k.take(Editor.CH, d -> got(new JsonParser().parse(new String(d, StandardCharsets.UTF_8)).getAsJsonObject()));
        k.world((w, h, pt) -> world.draw(pt));
        k.every(editor.stage::tick);
    }

    private void got(JsonObject o) {
        boolean open = kit.current() == editor, want = o.has("op") && o.get("op").getAsString().equals("open");
        if (!open && !want && !again) {
            if (o.has("msg")) kit.toast("info", "Голограммы", o.get("msg").getAsString());
            return;
        }
        if (!open && kit.busy()) return;
        editor.got(o);
        if (open) return;
        editor.opened();
        if (again) kit.toast("ok", "Редактор голограмм обновлён", "Голограмма на месте");
        again = false;
        kit.open(editor);
        kit.log("редактор открыт");
    }

    @Override
    public String save() {
        return kit.current() == editor ? editor.state() : "";
    }

    @Override
    public void restore(String state) {
        if (state.isEmpty()) return;
        JsonObject o = new JsonParser().parse(state).getAsJsonObject();
        again = true;
        editor.panels.tab = o.get("tab").getAsInt();
        String id = o.get("id").getAsString();
        JsonObject q = new JsonObject();
        q.addProperty("op", id.isEmpty() ? "list" : "get");
        q.addProperty("id", id);
        editor.send(q);
    }

    @Override
    public void disable() {
        editor.free();
        world.close();
        Fonts.free();
        Media.free();
    }
}
