package honoka.loader26;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/**
 * Перенос UiModel.java 1.8.9 без изменений. Модель окна-списка (docs/UI-V1.md §2): заголовок, вкладки, строки списка, подробности выбранной строки, кнопки,
 * подсказка. Сервер присылает её JSON-ом в MC189|Ui SHOW; навигатор собирает её сам каждый кадр.
 * Неизвестные поля игнорируются, отсутствующие — значения по умолчанию.
 */
final class UiModel {
    static final class Tab {
        String id = "", label = "";
        boolean active;
    }

    static final class Item {
        String key = "", icon = "", title = "", sub = "", right = "";
        /** RGB значка; −1 — акцентный. */
        int color = -1;
        boolean dim;
        /** Метка справа под right (навигатор: «МАРШРУТ»), null — нет. */
        String badge;
    }

    static final class Bar {
        String label = "";
        double value, max;
        int color = 0x4C6EF5;
    }

    static final class Slot {
        String label = "", value = "";
        boolean dim;
    }

    static final class Row {
        String key = "", value = "";
        int color = Ui.TEXT;
    }

    static final class Detail {
        String title = "", subtitle = "", text = "";
        /** заголовок блока слотов (необязательное поле "slots_title"; навыки — «Бонусы») */
        String slotsTitle = "Слоты";
        final List<Row> rows = new ArrayList<Row>();
        final List<Bar> bars = new ArrayList<Bar>();
        final List<Slot> slots = new ArrayList<Slot>();
    }

    static final class Button {
        String id = "", label = "", style = "normal";
        boolean enabled = true;
    }

    String id = "", type = "list", title = "", subtitle = "", empty = "", hint = "";
    /** Ключ выбранной строки по мнению сервера (null — не задан). */
    String selected;
    final List<Tab> tabs = new ArrayList<Tab>();
    final List<Item> items = new ArrayList<Item>();
    Detail detail;
    final List<Button> buttons = new ArrayList<Button>();

    int indexOf(String key) {
        if (key == null) return -1;
        for (int i = 0; i < items.size(); i++) if (items.get(i).key.equals(key)) return i;
        return -1;
    }

    Button button(String id) {
        for (Button b : buttons) if (b.id.equals(id)) return b;
        return null;
    }

    // ---------- разбор JSON ----------

    static String s(JsonObject o, String k, String def) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        return e.getAsString();
    }

    static boolean b(JsonObject o, String k, boolean def) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try {
            return e.getAsBoolean();
        } catch (RuntimeException x) {
            return def;
        }
    }

    static double d(JsonObject o, String k, double def) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) return def;
        try {
            return e.getAsDouble();
        } catch (RuntimeException x) {
            return def;
        }
    }

    static JsonArray arr(JsonObject o, String k) {
        JsonElement e = o.get(k);
        return e != null && e.isJsonArray() ? e.getAsJsonArray() : new JsonArray();
    }

    static JsonObject obj(JsonElement e) {
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    /** JSON окна → модель; не объект — исключение. */
    static UiModel parse(String json) {
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        UiModel m = new UiModel();
        m.id = s(o, "id", "");
        m.type = s(o, "type", "list");
        m.title = s(o, "title", "");
        m.subtitle = s(o, "subtitle", "");
        m.empty = s(o, "empty", "");
        m.hint = s(o, "hint", "");
        m.selected = s(o, "selected", null);
        if (m.selected != null && m.selected.isEmpty()) m.selected = null;
        for (JsonElement e : arr(o, "tabs")) {
            JsonObject t = obj(e);
            if (t == null) continue;
            Tab tab = new Tab();
            tab.id = s(t, "id", "");
            tab.label = s(t, "label", tab.id);
            tab.active = b(t, "active", false);
            m.tabs.add(tab);
        }
        for (JsonElement e : arr(o, "items")) {
            JsonObject t = obj(e);
            if (t == null) continue;
            Item it = new Item();
            it.key = s(t, "key", "");
            it.icon = s(t, "icon", "");
            it.title = s(t, "title", "");
            it.sub = s(t, "sub", "");
            it.right = s(t, "right", "");
            it.color = Ui.parseColor(s(t, "color", null), -1);
            it.dim = b(t, "dim", false);
            String badge = s(t, "badge", null);
            it.badge = badge == null || badge.isEmpty() ? null : badge;
            m.items.add(it);
        }
        JsonObject dt = obj(o.get("detail"));
        if (dt != null) {
            Detail d = new Detail();
            d.title = s(dt, "title", "");
            d.subtitle = s(dt, "subtitle", "");
            d.text = s(dt, "text", "");
            for (JsonElement e : arr(dt, "rows")) {
                if (!e.isJsonArray() || e.getAsJsonArray().size() < 2) continue;
                JsonArray a = e.getAsJsonArray();
                Row r = new Row();
                r.key = a.get(0).isJsonNull() ? "" : a.get(0).getAsString();
                r.value = a.get(1).isJsonNull() ? "" : a.get(1).getAsString();
                if (a.size() > 2 && a.get(2).isJsonPrimitive()) r.color = Ui.parseColor(a.get(2).getAsString(), Ui.TEXT);
                d.rows.add(r);
            }
            for (JsonElement e : arr(dt, "bars")) {
                JsonObject t = obj(e);
                if (t == null) continue;
                Bar bar = new Bar();
                bar.label = s(t, "label", "");
                bar.value = d(t, "value", 0);
                bar.max = d(t, "max", 0);
                bar.color = Ui.parseColor(s(t, "color", null), 0x4C6EF5);
                d.bars.add(bar);
            }
            d.slotsTitle = s(dt, "slots_title", "Слоты");
            for (JsonElement e : arr(dt, "slots")) {
                JsonObject t = obj(e);
                if (t == null) continue;
                Slot sl = new Slot();
                sl.label = s(t, "label", "");
                sl.value = s(t, "value", "");
                sl.dim = b(t, "dim", false);
                d.slots.add(sl);
            }
            m.detail = d;
        }
        for (JsonElement e : arr(o, "buttons")) {
            JsonObject t = obj(e);
            if (t == null) continue;
            Button bt = new Button();
            bt.id = s(t, "id", "");
            bt.label = s(t, "label", bt.id);
            bt.style = s(t, "style", "normal");
            bt.enabled = b(t, "enabled", true);
            m.buttons.add(bt);
        }
        return m;
    }
}
