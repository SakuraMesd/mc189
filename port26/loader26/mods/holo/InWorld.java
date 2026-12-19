package honoka.loader26.mods.holo;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import honoka.loader26.kit.GL11;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Голограммы в мире для загрузчика (Panels.world): что и как рисуется — код 1.8.9 (Holo.draw для простых, Render холста
 * модуля holograms для холстов: слои text, shape, image, paint, video, шрифты TTF, теги разметки), тем же GL поверх kit;
 * glBegin…glEnd копятся частями ({@link GL11#beginCapture}), позу мира и порядок подачи ставит загрузчик. Главный поток.
 */
public final class InWorld {
    /** Холст: Board, его картинки и шрифты, рисовальщик. */
    static final class Canvas {
        final Board board;
        final Media media = new Media();
        final Render render = new Render(media);

        Canvas(Board b) {
            board = b;
        }
    }

    /** Из стиля пакета honoka:panel: холст (есть board) или простая голограмма. images — PNG base64 по имени (bg.image, слои). */
    public static Object make(JsonObject style, JsonObject images) {
        Media m;
        Object r;
        if (style.has("board") && style.get("board").isJsonObject()) {
            Canvas c = new Canvas(Board.of(style.getAsJsonObject("board")));
            World.assets(c.media, style);
            if (style.has("online") && style.get("online").isJsonPrimitive() && style.get("online").getAsJsonPrimitive().isNumber()
                && style.get("online").getAsInt() > 0) Text.online = style.get("online").getAsInt();
            m = c.media;
            r = c;
        } else {
            Simple s = Simple.of(style);
            m = s.media;
            r = s;
        }
        if (images != null) for (Map.Entry<String, JsonElement> e : images.entrySet()) {
            try {
                m.sha.putIfAbsent("images/" + e.getKey(), Assets.put(Base64.getDecoder().decode(e.getValue().getAsString())));
            } catch (RuntimeException ex) {
                System.err.println("[holograms] картинка " + e.getKey() + ": " + ex);
            }
        }
        return r;
    }

    /** Страниц у простой голограммы (у холста страницы листает сам Render). */
    public static int pages(Object item) {
        return item instanceof Simple s ? Math.max(1, s.pages.size()) : 1;
    }

    /**
     * Части рисунка на время t (с) с прозрачностью alpha. Простая — в единицах строки (lineBlocks — высота строки в блоках,
     * от неё ширина видео), страница page; холст — в точках холста, угол в начале координат.
     */
    public static List<GL11.Part> paint(Object item, int page, double t, double alpha, double lineBlocks) {
        GL11.beginCapture();
        try {
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            if (item instanceof Simple s) {
                s.L = (float) lineBlocks;
                s.draw(page, (float) t, (float) alpha);
            } else if (item instanceof Canvas c) {
                c.render.t = t;
                c.render.alpha = alpha;
                c.render.board(c.board);
            }
        } catch (RuntimeException e) {
            GL11.endCapture();
            throw e;
        }
        return GL11.endCapture();
    }

    /** Картинки, шрифты и видео всех голограмм — отпустить (смена сервера). */
    public static void free() {
        Media.free();
        Fonts.free();
        Assets.reset();
    }

    private InWorld() {}
}
