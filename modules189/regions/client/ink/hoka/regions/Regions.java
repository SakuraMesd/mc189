package ink.hoka.regions;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import mc189.loader.ClientModule;
import mc189.loader.Kit;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Регионы (docs/REGIONS.md §5): меню /rg и границы в мире. Сервер — modules/regions, канал MC189|Regions: сюда JSON кусками, отсюда — команды /rg. */
public final class Regions implements ClientModule {
    static final String CH = "MC189|Regions";
    private Kit kit;
    private Menu menu;
    private Borders borders;
    private final ByteArrayOutputStream part = new ByteArrayOutputStream();
    /** обновились с открытым меню: открыть снова, когда сервер ответит */
    private String again;

    @Override
    public void enable(Kit k) {
        kit = k;
        borders = new Borders(k);
        menu = new Menu(k, borders);
        k.listen(CH, d -> {
            if (d.length < 2) return;
            if (d[0] == 0) part.reset();
            part.write(d, 2, d.length - 2);
            if ((d[0] & 255) + 1 == (d[1] & 255)) got(new JsonParser().parse(new String(part.toByteArray(), StandardCharsets.UTF_8)).getAsJsonObject());
        });
        k.world((w, h, pt) -> borders.world(pt));
        k.hud((w, h, pt) -> {
            if (kit.current() != menu) borders.hud(w, h, pt);
        });
        menu.send("map"); // модуль обновился на ходу — границы могли быть включены
    }

    private void got(JsonObject o) {
        String op = o.get("op").getAsString();
        if (op.equals("map")) {
            borders.got(o);
            return;
        }
        boolean open = kit.current() == menu;
        menu.got(op, o);
        if (op.equals("open") && !open) {
            if (kit.busy()) return;
            kit.open(menu);
            if (again != null) menu.restore(again);
            again = null;
        } else if (op.equals("msg") && !open) kit.toast(o.get("ok").getAsBoolean() ? "ok" : "no", "Регионы", o.get("msg").getAsString());
    }

    @Override
    public String save() {
        return kit.current() == menu ? menu.save() : "";
    }

    @Override
    public void restore(String state) {
        if (state.isEmpty()) return;
        again = state;
        menu.send("open");
    }

    @Override
    public void disable() {}
}
