package ink.hoka.roles;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import mc189.loader.ClientModule;
import mc189.loader.Kit;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Меню ролей и прав (docs/ROLES.md §6): /lp. Сервер — modules/roles, канал MC189|Roles: сюда JSON кусками, отсюда — команды /lp. */
public final class Roles implements ClientModule {
    static final String CH = "MC189|Roles";
    private Kit kit;
    private Menu menu;
    private final ByteArrayOutputStream part = new ByteArrayOutputStream();
    /** обновились с открытым меню: открыть снова, когда сервер ответит */
    private String again;

    @Override
    public void enable(Kit k) {
        kit = k;
        menu = new Menu(k);
        k.listen(CH, d -> {
            if (d.length < 2) return;
            if (d[0] == 0) part.reset();
            part.write(d, 2, d.length - 2);
            if ((d[0] & 255) + 1 == (d[1] & 255)) got(new JsonParser().parse(new String(part.toByteArray(), StandardCharsets.UTF_8)).getAsJsonObject());
        });
    }

    private void got(JsonObject o) {
        String op = o.get("op").getAsString();
        boolean open = kit.current() == menu;
        menu.got(op, o);
        if (op.equals("open") && !open) {
            if (kit.busy()) return;
            kit.open(menu);
            if (again != null) menu.restore(again);
            again = null;
        } else if (op.equals("msg") && !open) kit.toast(o.get("ok").getAsBoolean() ? "ok" : "no", "Роли", o.get("msg").getAsString());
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
