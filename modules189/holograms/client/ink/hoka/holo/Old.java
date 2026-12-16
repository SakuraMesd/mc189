package ink.hoka.holo;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import mc189.loader.Holo;

import java.util.ArrayList;
import java.util.List;

/** Прежняя голограмма (строки друг под другом, docs/HOLO.md) → холст: выглядит так же, но дальше правится по слоям. */
final class Old {
    /** Карта файлов прежней панели: её рисует загрузчик. */
    static void assets(String tag, Media m) {
        for (Holo.Panel p : Holo.panels.values()) if (tag.equals(p.tag) && p.json != null) World.assets(m, new JsonParser().parse(p.json).getAsJsonObject());
    }

    private static double num(JsonObject o, String k, double d) {
        try {
            return o.has(k) ? o.get(k).getAsDouble() : d;
        } catch (RuntimeException e) {
            return d;
        }
    }

    private static String str(JsonObject o, String k, String d) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : d;
    }

    private static boolean yes(JsonObject o, String k, boolean d) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsBoolean() : d;
    }

    private static JsonObject sub(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonObject() ? o.getAsJsonObject(k) : new JsonObject();
    }

    static Board convert(JsonObject o, Media m) {
        Board b = new Board();
        double line = 25 * num(o, "size", 1); // строка — четверть блока, в блоке 100 точек
        JsonObject bg = sub(o, "bg"), v = sub(o, "video");
        double pad = num(bg, "padding", 0.25) * line, border = num(bg, "border", 0) * line;
        List<String> pages = new ArrayList<>();
        if (o.has("pages") && o.get("pages").isJsonArray()) for (JsonElement p : o.getAsJsonArray("pages")) pages.add(join(p));
        if (pages.isEmpty()) pages.add(join(o.get("lines")));
        b.pages.clear();
        Render r = new Render(m);
        double w = 0, h = 0;
        List<Layer> texts = new ArrayList<>();
        for (String t : pages) {
            Layer l = new Layer("text");
            l.text = t;
            l.size = line;
            l.font = str(o, "font", "default").equals("default") ? "" : str(o, "font", "");
            l.align = str(o, "align", "center");
            l.textColor = Bean.color(str(o, "color", "#FFFFFF"), 0xFFFFFFFF);
            l.spacing = num(o, "line_spacing", 1);
            l.shadow = yes(o, "shadow", true);
            l.shadowX = l.shadowY = line * 0.08;
            l.shadowColor = 0xC0202020;
            r.fitText(l);
            w = Math.max(w, l.w);
            h = Math.max(h, l.h);
            texts.add(l);
        }
        String at = str(v, "position", "top");
        boolean video = !str(v, "src", "").isEmpty(), back = video && at.equals("back");
        double vw = video ? num(v, "width", 2) * 100 : 0, vh = vw * 9 / 16;
        Media.Video q = video ? m.video(str(v, "src", "")) : null;
        if (q != null) vh = vw * q.h / q.w;
        double content = Math.max(w, vw), total = h + (video && !back ? vh + line * 0.3 : 0);
        b.w = Math.ceil(Layer.clamp(content + 2 * (pad + border), 20, 4000));
        b.h = Math.ceil(Layer.clamp(total + 2 * (pad + border), 20, 4000));
        b.alpha = num(o, "opacity", 1);
        b.look = str(o, "billboard", "full");
        b.yaw = num(o, "yaw", 0);
        b.pitch = num(o, "pitch", 0);
        b.anchor = str(o, "anchor", "bottom");
        b.through = yes(o, "see_through", false);
        b.pageTime = num(o, "page_time", 4);
        if (o.has("anim") && o.get("anim").isJsonArray()) for (JsonElement e : o.getAsJsonArray("anim")) {
            if (!e.isJsonObject()) continue;
            JsonObject a = e.getAsJsonObject();
            String t = str(a, "type", "");
            if (t.equals("bob") || t.equals("spin") || t.equals("sway") || t.equals("pulse")) {
                b.move = t;
                b.moveSpeed = num(a, "speed", 1);
                b.moveAmount = num(a, "amount", 1);
            } else for (Layer l : texts) {
                Layer.Anim n = new Layer.Anim();
                n.type = t.equals("typewriter") ? "type" : t.equals("flicker") ? "blink" : "fade";
                n.speed = num(a, "speed", 1);
                n.amount = num(a, "amount", 1);
                l.anims.add(n);
            }
        }
        for (Layer t : texts) {
            List<Layer> p = new ArrayList<>();
            b.pages.add(p);
            if (yes(bg, "on", true)) {
                Layer f = new Layer(str(bg, "image", "").isEmpty() ? "shape" : "image");
                f.src = str(bg, "image", "");
                f.w = b.w;
                f.h = b.h;
                f.alpha = f.is("image") ? num(bg, "image_alpha", num(bg, "alpha", 1)) : 1;
                f.fillColor = Bean.color(str(bg, "color", "#000000"), 0xFF000000) & 0xFFFFFF | (int) Math.round(255 * Layer.clamp(num(bg, "alpha", 0.25), 0, 1)) << 24;
                f.border = border;
                f.borderColor = Bean.color(str(bg, "border_color", "#FFFFFF"), 0xFFFFFFFF);
                add(b, p, f);
            }
            double top = pad + border;
            if (video) {
                Layer f = new Layer("video");
                f.src = str(v, "src", "");
                f.loop = yes(v, "loop", true);
                f.w = back ? b.w : vw;
                f.h = back ? b.h : vh;
                f.x = (b.w - f.w) / 2;
                f.y = back ? 0 : at.equals("bottom") ? top + h + line * 0.3 : top;
                if (!back && !at.equals("bottom")) top += vh + line * 0.3;
                add(b, p, f);
            }
            if (Text.plain(t.text).trim().isEmpty() && !t.text.contains("<img:")) continue;
            t.x = t.align.equals("left") ? (b.w - content) / 2 : t.align.equals("right") ? (b.w + content) / 2 - t.w : (b.w - t.w) / 2;
            t.y = top;
            t.valign = "top";
            add(b, p, t);
        }
        return b;
    }

    private static void add(Board b, List<Layer> p, Layer l) {
        l.id = b.freeId();
        p.add(l);
    }

    private static String join(JsonElement e) {
        if (e == null || !e.isJsonArray()) return "";
        StringBuilder s = new StringBuilder();
        JsonArray a = e.getAsJsonArray();
        for (int i = 0; i < a.size(); i++) s.append(i > 0 ? "\n" : "").append(a.get(i).isJsonNull() ? "" : a.get(i).getAsString());
        return s.toString();
    }

    private Old() {}
}
