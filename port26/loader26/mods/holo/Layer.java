package honoka.loader26.mods.holo;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** Слой холста (docs/HOLO2.md §2): место — в точках холста, x и y — левый верхний угол, поворот — вокруг середины. */
final class Layer extends Bean {
    /** text, shape, image, paint, video */
    String type = "shape", id = "", name = "";
    double x, y, w = 100, h = 40, rot, alpha = 1;
    boolean hide, lock;

    // ---------- текст ----------
    String text = "", font = "", align = "center", valign = "middle";
    /** высота строки в точках */
    double size = 24, spacing = 1;
    int textColor = 0xFFFFFFFF;
    /** рамка подгоняется под текст; иначе — перенос слов по ширине */
    boolean auto = true;
    boolean shadow = true;
    int shadowColor = 0xC0000000;
    double shadowX = 2, shadowY = 2;
    double outline;
    int outlineColor = 0xFF000000;

    // ---------- фигура ----------
    /** rect, ellipse, triangle, diamond, hexagon, star, heart, arrow, bubble */
    String shape = "rect";
    /** none, solid, linear, radial */
    String fill = "solid";
    int fillColor = 0xFF2E5BFF, fill2Color = 0xFF7A3CFF;
    double angle = 90;
    double radius;
    double border;
    int borderColor = 0xFFFFFFFF;
    /** свечение вокруг (у фигур и картинок) и мягкость края */
    double glow, soft;
    int glowColor = 0xA02EE6FF;

    // ---------- картинка, рисунок, видео ----------
    String src = "";
    /** stretch, contain, cover */
    String fit = "stretch";
    int tintColor = 0xFFFFFFFF;
    boolean flipX, flipY, pixel;
    boolean loop = true;

    final transient List<Anim> anims = new ArrayList<>();
    /** разметка текста, посчитанная заранее; null — текст меняли */
    transient Text.Laid laid;

    static final class Anim extends Bean {
        /** bob, sway, spin, pulse, fade, blink, hue, slide, marquee, type */
        String type = "bob";
        double speed = 1, amount = 1, delay;
    }

    Layer() {}

    Layer(String type) {
        this.type = type;
    }

    JsonObject json() {
        JsonObject o = write();
        o.addProperty("type", type);
        if (!anims.isEmpty()) {
            JsonArray a = new JsonArray();
            for (Anim n : anims) {
                JsonObject q = n.write();
                q.addProperty("type", n.type);
                a.add(q);
            }
            o.add("anims", a);
        }
        return o;
    }

    static Layer of(JsonObject o) {
        Layer l = new Layer();
        l.read(o);
        JsonElement a = o.get("anims");
        if (a != null && a.isJsonArray()) for (JsonElement e : a.getAsJsonArray()) if (e.isJsonObject() && l.anims.size() < 8) {
            Anim n = new Anim();
            n.read(e.getAsJsonObject());
            l.anims.add(n);
        }
        l.alpha = clamp(l.alpha, 0, 1);
        l.size = clamp(l.size, 2, 1000);
        return l;
    }

    Layer copy() {
        return of(json());
    }

    static double clamp(double v, double a, double b) {
        return Math.max(a, Math.min(b, v));
    }

    boolean is(String t) {
        return type.equals(t);
    }

    Anim anim(String t) {
        for (Anim a : anims) if (a.type.equals(t)) return a;
        return null;
    }

    /** Название в списке слоёв. */
    String title() {
        if (!name.isEmpty()) return name;
        return switch (type) {
            case "text" -> {
                String t = Text.plain(text).trim();
                yield t.isEmpty() ? "Текст" : t;
            }
            case "image" -> src.isEmpty() ? "Картинка" : src;
            case "paint" -> "Рисунок";
            case "video" -> src.isEmpty() ? "Видео" : src;
            default -> Shapes.title(shape);
        };
    }
}
