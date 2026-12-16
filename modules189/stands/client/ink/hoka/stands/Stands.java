package ink.hoka.stands;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import mc189.loader.ClientModule;
import mc189.loader.Kit;

import java.nio.charset.StandardCharsets;

/** Редактор стоек для брони в лобби 1.8.9 (docs/STANDS.md). Сервер — modules/stands, канал MC189|StandEd, JSON. */
public final class Stands implements ClientModule {
    static final String CH = "MC189|StandEd";
    private Kit kit;
    private Editor editor;
    private Game game;
    /** обновились с открытым окном: открыть снова, как только сервер ответит */
    private boolean again;

    @Override
    public void enable(Kit k) {
        kit = k;
        game = new Game(k);
        editor = new Editor(k, game);
        k.listen("MC189|HeadL", d -> editor.heads(new JsonParser().parse(new String(d, StandardCharsets.UTF_8)).getAsJsonObject()));
        k.listen(CH, d -> {
            JsonObject o = new JsonParser().parse(new String(d, StandardCharsets.UTF_8)).getAsJsonObject();
            boolean open = kit.current() == editor;
            if ((o.get("op").getAsString().equals("open") || again) && !open) {
                boolean was = again;
                again = false;
                if (kit.busy()) return;
                if (!was) editor.opened();
                editor.state(o);
                kit.open(editor);
                kit.log("редактор открыт");
            } else if (open) editor.state(o);
        });
    }

    @Override
    public String save() {
        return kit.current() == editor ? editor.save() : "";
    }

    @Override
    public void restore(String state) {
        if (state.isEmpty()) return;
        again = true;
        editor.restore(state);
        kit.log("обновился с открытым окном: " + state);
        kit.toast("ok", "Редактор стоек обновлён", "Стойка и вкладка на месте");
    }

    @Override
    public void disable() {
        editor.free();
        game.close();
    }
}
