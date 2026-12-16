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

    @Override
    public void enable(Kit k) {
        kit = k;
        game = new Game(k);
        editor = new Editor(k, game);
        k.listen("MC189|HeadL", d -> editor.heads(new JsonParser().parse(new String(d, StandardCharsets.UTF_8)).getAsJsonObject()));
        k.listen(CH, d -> {
            JsonObject o = new JsonParser().parse(new String(d, StandardCharsets.UTF_8)).getAsJsonObject();
            boolean open = kit.current() == editor;
            if (o.get("op").getAsString().equals("open") && !open) {
                if (kit.busy()) return;
                editor.opened();
                editor.state(o);
                kit.open(editor);
            } else if (open) editor.state(o);
        });
    }

    @Override
    public void disable() {
        editor.free();
        game.close();
    }
}
