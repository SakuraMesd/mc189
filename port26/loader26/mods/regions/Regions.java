package honoka.loader26.mods.regions;

import com.google.gson.JsonObject;
import honoka.loader26.kit.Kit;

/**
 * Регионы (docs/REGIONS.md §5): меню /rg — перенос modules189/regions 1.8.9 на 26.4.1. Сервер — modules/regions, канал
 * honoka:regions (MC189|Regions): куски склеивает Admin.decode, сюда — готовый JSON. Границы в мире рисует RegionMap.
 */
public final class Regions {
    static final String CH = "MC189|Regions";
    private static final Kit kit = new Kit("regions");
    public static final Borders borders = new Borders();
    static final Menu menu = new Menu(kit, borders);

    private Regions() {}

    /** Всё с сервера, кроме map (его берёт RegionMap). */
    public static void got(JsonObject o) {
        String op = o.get("op").getAsString();
        boolean open = kit.current() == menu;
        menu.got(op, o);
        if (op.equals("open") && !open) {
            if (kit.busy()) return;
            kit.open(menu);
        } else if (op.equals("msg") && !open) kit.toast(o.get("ok").getAsBoolean() ? "ok" : "no", "Регионы", o.get("msg").getAsString());
    }

    /** Меню открыто — строка «Регион: …» над игрой не нужна. */
    public static boolean menuOpen() {
        return kit.current() == menu;
    }

    public static honoka.loader26.kit.Window window() {
        return menu;
    }
}
