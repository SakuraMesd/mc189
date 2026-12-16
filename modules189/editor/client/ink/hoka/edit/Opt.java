package ink.hoka.edit;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.function.BooleanSupplier;

/** Настройка инструмента: окно рисует её само по виду. */
final class Opt {
    static final int NUM = 0, BOOL = 1, CHOICE = 2, TEXT = 3, BLOCKS = 4, ACT = 5;

    final int type;
    final String key, name, tip;
    double v, min, max, step;
    boolean on;
    String text = "";
    String[] keys, names;
    Palette blocks = new Palette();
    Runnable act;
    /** показывать ли сейчас */
    BooleanSupplier when = () -> true;
    /** сменилась: пересчитать предпросмотр */
    Runnable changed = () -> { };

    private Opt(int type, String key, String name, String tip) {
        this.type = type;
        this.key = key;
        this.name = name;
        this.tip = tip;
    }

    static Opt num(String key, String name, double v, double min, double max, double step, String tip) {
        Opt o = new Opt(NUM, key, name, tip);
        o.v = v;
        o.min = min;
        o.max = max;
        o.step = step;
        return o;
    }

    static Opt bool(String key, String name, boolean on, String tip) {
        Opt o = new Opt(BOOL, key, name, tip);
        o.on = on;
        return o;
    }

    static Opt choice(String key, String name, String[] keys, String[] names, String tip) {
        Opt o = new Opt(CHOICE, key, name, tip);
        o.keys = keys;
        o.names = names;
        o.text = keys[0];
        return o;
    }

    static Opt text(String key, String name, String v, String tip) {
        Opt o = new Opt(TEXT, key, name, tip);
        o.text = v;
        return o;
    }

    static Opt blocks(String key, String name, String tip) {
        return new Opt(BLOCKS, key, name, tip);
    }

    static Opt act(String name, String tip, Runnable r) {
        Opt o = new Opt(ACT, "", name, tip);
        o.act = r;
        return o;
    }

    Opt when(BooleanSupplier w) {
        when = w;
        return this;
    }

    int i() {
        return (int) Math.round(v);
    }

    boolean is(String k) {
        return text.equals(k);
    }

    void num(double n) {
        double q = Math.max(min, Math.min(max, Math.round(n / step) * step));
        if (q == v) return;
        v = Math.round(q * 1000) / 1000.0;
        changed.run();
    }

    void text(String t) {
        if (t.equals(text)) return;
        text = t;
        changed.run();
    }

    void flip() {
        on = !on;
        changed.run();
    }

    void save(JsonObject o) {
        if (type == NUM) o.addProperty(key, v);
        else if (type == BOOL) o.addProperty(key, on);
        else if (type == BLOCKS) o.add(key, blocks.save());
        else if (type != ACT) o.addProperty(key, text);
    }

    void load(JsonObject o) {
        JsonElement e = o.get(key);
        if (e == null || type == ACT) return;
        try {
            if (type == NUM) v = Math.max(min, Math.min(max, e.getAsDouble()));
            else if (type == BOOL) on = e.getAsBoolean();
            else if (type == BLOCKS) blocks = Palette.load(e);
            else if (type == TEXT || java.util.Arrays.asList(keys).contains(e.getAsString())) text = e.getAsString();
        } catch (RuntimeException x) { /* прежнее значение другого вида — забыть */ }
    }
}
