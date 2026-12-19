package honoka.loader26.mods.roles;

import com.google.gson.JsonObject;
import honoka.loader26.kit.Kit;

/**
 * Меню ролей и прав (docs/ROLES.md §6): /lp — перенос modules189/roles 1.8.9 на 26.4.1. Сервер — modules/roles, канал
 * honoka:roles (MC189|Roles): куски склеивает Admin.decode, сюда — готовый JSON.
 */
public final class Roles {
    static final String CH = "MC189|Roles";
    private static final Kit kit = new Kit("roles");
    static final Menu menu = new Menu(kit);

    private Roles() {}

    public static void got(JsonObject o) {
        String op = o.get("op").getAsString();
        boolean open = kit.current() == menu;
        menu.got(op, o);
        if (op.equals("open") && !open) {
            if (kit.busy()) return;
            kit.open(menu);
        } else if (op.equals("msg") && !open) kit.toast(o.get("ok").getAsBoolean() ? "ok" : "no", "Роли", o.get("msg").getAsString());
    }

    /** Проверка без окна. */
    public static honoka.loader26.kit.Window window() {
        return menu;
    }
}
