package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Голограммы-панели (docs/HOLO.md): сервер шлёт MC189|Holo 1 SHOW i32 id, f64 x y z (мир), строка JSON стиля;
 * 2 HIDE id. Рисуем сами в конце RenderGlobal.renderEntities (Ships.render): текст с разметкой ({@link HoloText}),
 * шрифты/картинки/видео с сервера ({@link Assets}), фон, поворот к игроку или фиксированный, прозрачность,
 * анимации. Только «сырой» GL внутри glPushAttrib/glPopAttrib — кэш GlStateManager игры не трогаем.
 */
public final class Holo {
    static final Charset UTF8 = Charset.forName("UTF-8");

    public static final class Anim {
        String type;
        float speed = 1, amount = 1;
    }

    public static final class Panel {
        public final int id;
        /** id голограммы в модуле (для редактора) */
        public String tag;
        public double x, y, z;
        public String json;
        // стиль
        List<List<String>> pages = new ArrayList<List<String>>();
        float pageTime = 4f, size = 1f, opacity = 1f, spacing = 1f, yaw, pitch, bgAlpha = 0.25f, bgImageAlpha = 1f, pad = 0.25f, video_w = 2f, border = 0;
        /** ошибки отрисовки этой панели подряд: после многих — панель не рисуется (остальные — да) */
        int errors;
        int align, color = 0xFFFFFF, bg = 0x000000, borderColor = 0xFFFFFF;
        String billboard = "full", font, bgImage, video, videoPos = "top", anchor = "bottom";
        boolean shadow = true, through, bgOn = true, videoLoop = true;
        List<Anim> anims = new ArrayList<Anim>();
        Map<String, String> assets = new HashMap<String, String>();
        long t0 = System.nanoTime();
        List<List<List<HoloText.Ch>>> parsed;
        /** последняя раскладка (для выбора лучом в редакторе): ширина и высота в блоках, центр по Y над точкой */
        public float lastW, lastH, lastCy;

        Panel(int id) {
            this.id = id;
        }
    }

    public static final Map<Integer, Panel> panels = new ConcurrentHashMap<Integer, Panel>();
    /** предпросмотр редактора: id → JSON (рисуется вместо серверного, пока сервер не прислал новое) */
    public static final Map<Integer, String> preview = new ConcurrentHashMap<Integer, String>();
    static boolean failed;
    static final Random rnd = new Random();

    static float f(JsonObject o, String k, float d) {
        try {
            return o.has(k) ? o.get(k).getAsFloat() : d;
        } catch (Throwable t) {
            return d;
        }
    }

    static String s(JsonObject o, String k, String d) {
        try {
            return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : d;
        } catch (Throwable t) {
            return d;
        }
    }

    static boolean b(JsonObject o, String k, boolean d) {
        try {
            return o.has(k) ? o.get(k).getAsBoolean() : d;
        } catch (Throwable t) {
            return d;
        }
    }

    static int col(JsonObject o, String k, int d) {
        int c = HoloText.hex(s(o, k, ""));
        return c >= 0 ? c : d;
    }

    static List<String> strings(JsonElement e) {
        List<String> l = new ArrayList<String>();
        if (e != null && e.isJsonArray()) for (JsonElement x : e.getAsJsonArray()) l.add(x.isJsonNull() ? "" : x.getAsString());
        return l;
    }

    /** Разобрать стиль в панель (ошибка — поля по умолчанию). */
    public static void style(Panel p, String json) {
        p.json = json;
        p.parsed = null;
        JsonObject o = new JsonParser().parse(json).getAsJsonObject();
        p.tag = s(o, "tag", null);
        p.pages.clear();
        if (o.has("pages") && o.get("pages").isJsonArray()) for (JsonElement pg : o.getAsJsonArray("pages")) p.pages.add(strings(pg));
        if (p.pages.isEmpty()) p.pages.add(strings(o.get("lines")));
        p.pageTime = Math.max(0.5f, f(o, "page_time", 4f));
        p.size = Math.max(0.05f, Math.min(20f, f(o, "size", 1f)));
        p.opacity = Math.max(0f, Math.min(1f, f(o, "opacity", 1f)));
        p.spacing = Math.max(0.5f, Math.min(4f, f(o, "line_spacing", 1f)));
        String al = s(o, "align", "center");
        p.align = al.equals("left") ? -1 : al.equals("right") ? 1 : 0;
        p.color = col(o, "color", 0xFFFFFF);
        p.billboard = s(o, "billboard", "full");
        p.yaw = f(o, "yaw", 0);
        p.pitch = f(o, "pitch", 0);
        p.anchor = s(o, "anchor", "bottom");
        p.shadow = b(o, "shadow", true);
        p.through = b(o, "see_through", false);
        p.font = s(o, "font", null);
        JsonObject bg = o.has("bg") && o.get("bg").isJsonObject() ? o.getAsJsonObject("bg") : new JsonObject();
        p.bgOn = b(bg, "on", true);
        p.bg = col(bg, "color", 0x000000);
        p.bgAlpha = Math.max(0f, Math.min(1f, f(bg, "alpha", 0.25f)));
        p.pad = Math.max(0f, Math.min(4f, f(bg, "padding", 0.25f)));
        p.bgImage = s(bg, "image", null);
        // картинка фона непрозрачная, если прозрачность не задана явно (по умолчанию фон 25% — фото выглядело «нет»)
        p.bgImageAlpha = bg.has("image_alpha") ? Math.max(0f, Math.min(1f, f(bg, "image_alpha", 1f))) : bg.has("alpha") ? p.bgAlpha : 1f;
        p.border = Math.max(0f, Math.min(1f, f(bg, "border", 0f)));
        p.borderColor = col(bg, "border_color", 0xFFFFFF);
        p.anims.clear();
        JsonElement an = o.get("anim");
        List<JsonObject> list = new ArrayList<JsonObject>();
        if (an != null && an.isJsonObject()) list.add(an.getAsJsonObject());
        if (an != null && an.isJsonArray()) for (JsonElement e : an.getAsJsonArray()) if (e.isJsonObject()) list.add(e.getAsJsonObject());
        for (JsonObject a : list) {
            Anim x = new Anim();
            x.type = s(a, "type", "none");
            x.speed = f(a, "speed", 1f);
            x.amount = f(a, "amount", 1f);
            if (!x.type.equals("none")) p.anims.add(x);
        }
        JsonObject v = o.has("video") && o.get("video").isJsonObject() ? o.getAsJsonObject("video") : new JsonObject();
        p.video = s(v, "src", null);
        p.video_w = Math.max(0.2f, Math.min(32f, f(v, "width", 2f)));
        p.videoPos = s(v, "position", "top");
        p.videoLoop = b(v, "loop", true);
        p.assets.clear();
        if (o.has("assets") && o.get("assets").isJsonObject())
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("assets").entrySet()) p.assets.put(e.getKey(), e.getValue().getAsString());
    }

    // ---------- сообщения ----------

    static int i32(byte[] d, int p) {
        return (d[p] & 255) << 24 | (d[p + 1] & 255) << 16 | (d[p + 2] & 255) << 8 | (d[p + 3] & 255);
    }

    static double f64(byte[] d, int p) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = v << 8 | (d[p + i] & 255);
        return Double.longBitsToDouble(v);
    }

    public static void onPayload(byte[] d) {
        try {
            int id = i32(d, 1);
            if (d[0] == 2) {
                panels.remove(id);
                preview.remove(id);
                return;
            }
            if (d[0] != 1) return;
            Panel p = panels.get(id);
            if (p == null) p = new Panel(id);
            p.x = f64(d, 5);
            p.y = f64(d, 13);
            p.z = f64(d, 21);
            int at = 29, n = 0, sh = 0;
            while (true) { // varint длины строки
                int b = d[at++] & 255;
                n |= (b & 0x7F) << sh;
                if ((b & 0x80) == 0) break;
                sh += 7;
            }
            String json = new String(d, at, n, UTF8);
            if (!json.equals(p.json)) style(p, json);
            preview.remove(id);
            panels.put(id, p);
        } catch (Throwable t) {
            System.err.println("[holo] сообщение: " + t);
        }
    }

    public static void reset() {
        panels.clear();
        preview.clear();
        failed = false;
    }

    // ---------- ресурсы ----------

    static final Map<String, int[]> images = new HashMap<String, int[]>(); // sha → {tex, w, h}

    /** Текстура картинки {tex, w, h} или null (качается). */
    static int[] image(Panel p, String name) {
        String sha = p.assets.get("images/" + name);
        if (sha == null) return null;
        int[] t = images.get(sha);
        if (t != null) return t[0] < 0 ? null : t;
        byte[] d = Assets.get(sha);
        if (d == null) return null;
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(d));
            t = new int[] {HoloText.upload(img, true), img.getWidth(), img.getHeight()};
        } catch (Throwable e) {
            System.err.println("[holo] картинка " + name + ": " + e);
            t = new int[] {-1, 1, 1};
        }
        images.put(sha, t);
        return t[0] < 0 ? null : t;
    }

    static HoloText.Font font(Panel p, String name, boolean bold) {
        if (name != null && !name.isEmpty() && !name.equals("default")) {
            String sha = p.assets.get("fonts/" + name);
            byte[] d = sha == null ? null : Assets.get(sha);
            if (d != null) {
                HoloText.Font f = HoloText.fromBytes(sha, d, bold);
                if (f != null) return f;
            }
        }
        return HoloText.builtin();
    }

    // ---------- видео (.mjv: "MJV1", i32 w, i32 h, f32 кадров/с, i32 n, n × i32 размер, JPEG подряд) ----------

    static final class Video {
        int w, h, n, tex = -1, shown = -1, texW, texH;
        float fps;
        int[] off, len;
        byte[] d;
    }

    static final Map<String, Video> videos = new HashMap<String, Video>();

    static Video video(Panel p) {
        String sha = p.video == null ? null : p.assets.get("videos/" + p.video);
        if (sha == null) return null;
        Video v = videos.get(sha);
        if (v != null) return v.n > 0 ? v : null;
        byte[] d = Assets.get(sha);
        if (d == null) return null;
        v = new Video();
        try {
            if (d[0] != 'M' || d[1] != 'J' || d[2] != 'V' || d[3] != '1') throw new IllegalArgumentException("не MJV1");
            v.w = i32(d, 4);
            v.h = i32(d, 8);
            v.fps = Float.intBitsToFloat(i32(d, 12));
            v.n = i32(d, 16);
            v.off = new int[v.n];
            v.len = new int[v.n];
            int at = 20 + 4 * v.n;
            for (int i = 0; i < v.n; i++) {
                v.len[i] = i32(d, 20 + 4 * i);
                v.off[i] = at;
                at += v.len[i];
            }
            if (at > d.length || v.fps <= 0 || v.w <= 0 || v.h <= 0) throw new IllegalArgumentException("испорчен");
            v.d = d;
        } catch (Throwable e) {
            System.err.println("[holo] видео " + p.video + ": " + e);
            v.n = 0;
        }
        videos.put(sha, v);
        return v.n > 0 ? v : null;
    }

    /** Текстура кадра на время t (с); декодирование JPEG — только когда кадр сменился. */
    static int frame(Video v, float t, boolean loop) {
        int k = (int) (t * v.fps);
        k = loop ? k % v.n : Math.min(k, v.n - 1);
        if (k != v.shown) {
            try {
                BufferedImage img = HoloText.fit(ImageIO.read(new ByteArrayInputStream(v.d, v.off[k], v.len[k])));
                if (v.tex >= 0 && (img.getWidth() != v.texW || img.getHeight() != v.texH)) {
                    GL11.glDeleteTextures(v.tex); // кадр другого размера — новая текстура
                    v.tex = -1;
                }
                if (v.tex < 0) {
                    v.tex = HoloText.upload(img, true);
                    v.texW = img.getWidth();
                    v.texH = img.getHeight();
                } else {
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, v.tex);
                    GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, img.getWidth(), img.getHeight(), GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, HoloText.rgba(img, 0, 0, img.getWidth(), img.getHeight()));
                }
                v.shown = k;
            } catch (Throwable e) {
                v.shown = k; // битый кадр — показываем прошлый
            }
        }
        return v.tex;
    }

    // ---------- отрисовка ----------

    static Anim find(Panel p, String type) {
        for (Anim a : p.anims) if (a.type.equals(type)) return a;
        return null;
    }

    /** Ширина строки в высотах строки. */
    static float width(Panel p, List<HoloText.Ch> line) {
        float w = 0;
        for (HoloText.Ch c : line) {
            if (c.img != null) {
                int[] t = image(p, c.img);
                w += c.imgH * (t == null ? 1f : (float) t[1] / t[2]) + 0.1f;
            } else {
                float a = font(p, c.font, (c.fx & HoloText.B) != 0).adv(c.cp);
                w += a + ((c.fx & HoloText.B) != 0 ? 0.06f : 0);
            }
        }
        return w;
    }

    static float lineH(Panel p, List<HoloText.Ch> line) {
        float h = 1f;
        for (HoloText.Ch c : line) if (c.img != null) h = Math.max(h, c.imgH);
        return h * p.spacing;
    }

    /**
     * Вызывается из Ships.render (конец renderEntities). cam — камера (координаты окна клиента), viewYaw/viewPitch —
     * поворот камеры, wy — низ окна высокого мира.
     */
    public static void render(double[] cam, float viewYaw, float viewPitch, int wy) {
        if (failed || (panels.isEmpty())) return;
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        boolean tex1 = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_TEXTURE_2D); // карта освещения: голограммы светятся сами
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 0.004f);
            // цвет — без записи глубины (слои в одной плоскости: фон, картинка, видео, тень, текст — с записью
            // глубины они «дрались» друг с другом: текст рябил и мерцал, картинки и видео пропадали). Глубину панели
            // пишет отдельный невидимый проход в конце draw(): облака и прозрачное игра рисует позже — сквозь не видны.
            GL11.glDepthMask(false);
            GL11.glDepthFunc(GL11.GL_LEQUAL);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            for (Panel p : panels.values()) {
                String pv = preview.get(p.id);
                if (pv != null && !pv.equals(p.json)) {
                    try {
                        style(p, pv);
                    } catch (Throwable ignored) {
                    }
                }
                if (p.errors > 20) continue; // сломалась насовсем — только она, остальные рисуются
                int depth = GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH);
                try {
                    draw(p, cam[0], cam[1], cam[2], viewYaw, viewPitch, wy);
                } catch (Throwable t) {
                    // ошибки копятся (не сбрасываются удачными кадрами): падающая через раз панель тоже выключится
                    if (p.errors++ == 0) System.err.println("[holo] панель " + p.tag + ": " + t);
                    // состояние — как до панели: матрица (иначе остальной кадр рисуется со сдвигом), глубина, смещение
                    while (GL11.glGetInteger(GL11.GL_MODELVIEW_STACK_DEPTH) > depth) GL11.glPopMatrix();
                    GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
                    GL11.glPolygonOffset(0f, 0f);
                    GL11.glEnable(GL11.GL_TEXTURE_2D);
                    GL11.glDepthMask(false);
                    GL11.glColorMask(true, true, true, true);
                }
            }
        } catch (Throwable t) {
            failed = true;
            System.err.println("[holo] отрисовка выключена: " + t);
            t.printStackTrace();
        } finally {
            GL11.glPopAttrib();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex);
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            if (tex1) GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL13.glActiveTexture(unit);
        }
    }

    static void draw(Panel p, double cx, double cy, double cz, float viewYaw, float viewPitch, int wy) {
        double dx = p.x - cx, dy = p.y - wy - cy, dz = p.z - cz;
        if (dx * dx + dy * dy + dz * dz > 160 * 160) return;
        float t = (System.nanoTime() - p.t0) / 1e9f;
        float alpha = p.opacity, scale = 1f, extraYaw = 0, bob = 0;
        for (Anim a : p.anims) {
            float w = t * a.speed;
            if (a.type.equals("bob")) bob += (float) Math.sin(w * Math.PI) * 0.12f * a.amount;
            else if (a.type.equals("spin")) extraYaw += w * 90f;
            else if (a.type.equals("sway")) extraYaw += (float) Math.sin(w * Math.PI * 0.5) * 20f * a.amount;
            else if (a.type.equals("pulse")) scale *= 1f + (float) Math.sin(w * Math.PI) * 0.06f * a.amount;
            else if (a.type.equals("fade")) alpha *= 0.6f + 0.4f * (float) Math.sin(w * Math.PI);
            else if (a.type.equals("flicker")) alpha *= rnd.nextFloat() < 0.04f * a.amount ? 0.3f : 1f;
        }
        // страницы: смена с затуханием 0,3 с
        int page = 0;
        if (p.pages.size() > 1) {
            float cyc = t / p.pageTime;
            page = (int) cyc % p.pages.size();
            float fr = (cyc - (float) Math.floor(cyc)) * p.pageTime;
            alpha *= Math.min(1f, Math.min(fr / 0.3f, (p.pageTime - fr) / 0.3f));
        }
        if (alpha <= 0.004f) return;
        if (p.parsed == null) {
            p.parsed = new ArrayList<List<List<HoloText.Ch>>>();
            for (List<String> pg : p.pages) {
                List<List<HoloText.Ch>> ls = new ArrayList<List<HoloText.Ch>>();
                for (String l : pg) ls.add(HoloText.parse(l, p.color));
                p.parsed.add(ls);
            }
        }
        List<List<HoloText.Ch>> lines = p.parsed.get(Math.min(page, p.parsed.size() - 1));
        // печатная машинка: видно первые N символов (по всем строкам), цикл с паузой 2 с
        int reveal = Integer.MAX_VALUE;
        Anim tw = find(p, "typewriter");
        if (tw != null) {
            int total = 0;
            for (List<HoloText.Ch> l : lines) total += l.size();
            float cps = 18f * tw.speed;
            float cyc = total / cps + 2f;
            reveal = (int) ((t % cyc) * cps);
        }
        float L = 0.25f * p.size * scale; // высота строки в блоках
        float W = 0, H = 0;
        float[] lw = new float[lines.size()], lh = new float[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            lw[i] = width(p, lines.get(i));
            lh[i] = lineH(p, lines.get(i));
            W = Math.max(W, lw[i]);
            H += lh[i];
        }
        Video v = video(p);
        float vw = 0, vh = 0;
        if (v != null) {
            vw = p.video_w / L;
            vh = vw * v.h / v.w;
            W = Math.max(W, vw);
        }
        float total = H + (v != null && !p.videoPos.equals("back") ? vh + (H > 0 ? 0.3f : 0) : 0);
        p.lastW = (W + 2 * p.pad) * L;
        p.lastH = (total + 2 * p.pad) * L;
        float top = p.anchor.equals("center") ? -total / 2 : -total; // верх в единицах строки (y вниз)
        p.lastCy = -(top + total / 2) * L;
        GL11.glPushMatrix();
        GL11.glTranslated(dx, dy + bob, dz);
        if (p.billboard.equals("full")) {
            GL11.glRotatef(-viewYaw, 0, 1, 0);
            GL11.glRotatef(viewPitch, 1, 0, 0);
        } else if (p.billboard.equals("y")) {
            GL11.glRotatef(-viewYaw, 0, 1, 0);
        } else {
            GL11.glRotatef(-p.yaw, 0, 1, 0);
            GL11.glRotatef(p.pitch, 1, 0, 0);
        }
        if (extraYaw != 0) GL11.glRotatef(extraYaw, 0, 1, 0);
        GL11.glScalef(-L, -L, L);
        if (p.through) GL11.glDisable(GL11.GL_DEPTH_TEST);
        else GL11.glEnable(GL11.GL_DEPTH_TEST);
        // панель без фона: невидимого прямоугольника глубины нет — глубину пишут сами буквы и картинки, а слои
        // разнесены смещением глубины (картинка < тень < буква), чтобы не «драться» в одной плоскости
        boolean ownDepth = !p.through && !p.bgOn;
        if (ownDepth) {
            GL11.glDepthMask(true);
            GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glPolygonOffset(0f, 0f); // своё начало: не наследовать смещение прошлой панели
        }
        // фон
        float x0 = -W / 2 - p.pad, x1 = W / 2 + p.pad, y0 = top - p.pad, y1 = top + total + p.pad;
        if (p.bgOn) {
            int[] bi = p.bgImage == null ? null : image(p, p.bgImage);
            if (bi != null) {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, bi[0]);
                quad(x0, y0, x1, y1, 0, 0, 1, 1, 0xFFFFFF, alpha * p.bgImageAlpha);
            } else if (p.bgAlpha > 0) {
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                quad(x0, y0, x1, y1, 0, 0, 0, 0, p.bg, p.bgAlpha * alpha);
                GL11.glEnable(GL11.GL_TEXTURE_2D);
            }
            if (p.border > 0) {
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                float b = p.border;
                quad(x0 - b, y0 - b, x1 + b, y0, 0, 0, 0, 0, p.borderColor, alpha);
                quad(x0 - b, y1, x1 + b, y1 + b, 0, 0, 0, 0, p.borderColor, alpha);
                quad(x0 - b, y0, x0, y1, 0, 0, 0, 0, p.borderColor, alpha);
                quad(x1, y0, x1 + b, y1, 0, 0, 0, 0, p.borderColor, alpha);
                GL11.glEnable(GL11.GL_TEXTURE_2D);
            }
        }
        float y = top;
        // видео сверху (или фоном — растянуто на панель)
        if (v != null) {
            int tex = frame(v, t, p.videoLoop);
            boolean ok = tex >= 0; // кадр не раскодировался — не рисуем белый квадрат
            if (ok) GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            if (ownDepth) GL11.glPolygonOffset(0f, 0f);
            if (p.videoPos.equals("back")) {
                if (ok) quad(x0, y0, x1, y1, 0, 0, 1, 1, 0xFFFFFF, alpha);
            } else if (p.videoPos.equals("bottom")) {
                if (ok) quad(-vw / 2, top + H + 0.3f, vw / 2, top + H + 0.3f + vh, 0, 0, 1, 1, 0xFFFFFF, alpha);
            } else {
                if (ok) quad(-vw / 2, y, vw / 2, y + vh, 0, 0, 1, 1, 0xFFFFFF, alpha);
                y += vh + (H > 0 ? 0.3f : 0);
            }
        }
        int shown = 0;
        for (int i = 0; i < lines.size(); i++) {
            List<HoloText.Ch> line = lines.get(i);
            float x = p.align < 0 ? -W / 2 : p.align > 0 ? W / 2 - lw[i] : -lw[i] / 2;
            float base = y + (lh[i] - p.spacing); // строки с картинками выше — текст по низу
            for (int k = 0; k < line.size(); k++) {
                if (shown++ >= reveal) break;
                HoloText.Ch c = line.get(k);
                if (c.img != null) {
                    int[] im = image(p, c.img);
                    float iw = c.imgH * (im == null ? 1f : (float) im[1] / im[2]);
                    if (im != null) {
                        if (ownDepth) GL11.glPolygonOffset(-1f, -1f);
                        GL11.glBindTexture(GL11.GL_TEXTURE_2D, im[0]);
                        quad(x, y + lh[i] - c.imgH * p.spacing, x + iw, y + lh[i] - c.imgH * p.spacing + c.imgH, 0, 0, 1, 1, 0xFFFFFF, alpha);
                    }
                    x += iw + 0.1f;
                    continue;
                }
                boolean bold = (c.fx & HoloText.B) != 0;
                HoloText.Font fnt = font(p, c.font, bold);
                if (fnt == null) continue;
                int cp = c.cp;
                if ((c.fx & HoloText.OBF) != 0 && cp > ' ') cp = 'A' + rnd.nextInt(26);
                HoloText.Glyph g = fnt.glyph(cp);
                int rgb = c.argb & 0xFFFFFF;
                if ((c.fx & HoloText.RAINBOW) != 0) rgb = HoloText.rainbow(t * 0.5f * c.rainbowSpeed + k * 0.05f);
                float ox = 0, oy = 0;
                if ((c.fx & HoloText.WAVE) != 0) oy = (float) Math.sin(t * 6 + k * 0.6) * 0.08f;
                if ((c.fx & HoloText.SHAKE) != 0) {
                    ox = (rnd.nextFloat() - 0.5f) * 0.06f;
                    oy += (rnd.nextFloat() - 0.5f) * 0.06f;
                }
                float sk = (c.fx & HoloText.I) != 0 ? 0.18f : 0f;
                if (g != null && cp != ' ') {
                    int tex = fnt.texture();
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                    float gx = x + g.x0 + ox, gy = base + g.y0 + oy;
                    if (ownDepth) GL11.glPolygonOffset(-1f, -2f);
                    if (p.shadow) glyph(g, gx + 0.08f, gy + 0.08f, sk, shade(rgb), alpha);
                    if (ownDepth) GL11.glPolygonOffset(-1f, -4f);
                    glyph(g, gx, gy, sk, rgb, alpha);
                    if (bold && fnt.fakeBold()) glyph(g, gx + 0.07f, gy, sk, rgb, alpha);
                }
                float adv = (g == null ? 0.5f : g.adv) + (bold ? 0.06f : 0);
                if ((c.fx & (HoloText.U | HoloText.S)) != 0) {
                    GL11.glDisable(GL11.GL_TEXTURE_2D);
                    if ((c.fx & HoloText.U) != 0) quad(x, base + 0.9f, x + adv, base + 0.97f, 0, 0, 0, 0, rgb, alpha);
                    if ((c.fx & HoloText.S) != 0) quad(x, base + 0.45f, x + adv, base + 0.52f, 0, 0, 0, 0, rgb, alpha);
                    GL11.glEnable(GL11.GL_TEXTURE_2D);
                }
                x += adv;
            }
            y += lh[i];
        }
        if (ownDepth) {
            GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
            GL11.glDepthMask(false);
        }
        // глубина панели — одним невидимым прямоугольником (облака и прозрачное игры позже не просвечивают)
        float seen = Math.max(p.bgAlpha, p.bgImage != null ? p.bgImageAlpha : 0f) * alpha;
        if (!p.through && p.bgOn && seen >= 0.05f) { // невидимый фон не вырезает дыру в облаках
            float b = p.border;
            GL11.glColorMask(false, false, false, false);
            GL11.glDepthMask(true);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            quad(x0 - b, y0 - b, x1 + b, y1 + b, 0, 0, 0, 0, 0, 1f);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glDepthMask(false);
            GL11.glColorMask(true, true, true, true);
        }
        GL11.glPopMatrix();
    }

    static int shade(int rgb) {
        return ((rgb >> 16 & 255) / 4) << 16 | ((rgb >> 8 & 255) / 4) << 8 | (rgb & 255) / 4;
    }

    static void glyph(HoloText.Glyph g, float x, float y, float skew, int rgb, float a) {
        GL11.glColor4f((rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(g.u0, g.v0);
        GL11.glVertex3f(x + skew, y, 0);
        GL11.glTexCoord2f(g.u0, g.v1);
        GL11.glVertex3f(x - skew, y + g.h, 0);
        GL11.glTexCoord2f(g.u1, g.v1);
        GL11.glVertex3f(x + g.w - skew, y + g.h, 0);
        GL11.glTexCoord2f(g.u1, g.v0);
        GL11.glVertex3f(x + g.w + skew, y, 0);
        GL11.glEnd();
    }

    static void quad(float x0, float y0, float x1, float y1, float u0, float v0, float u1, float v1, int rgb, float a) {
        GL11.glColor4f((rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u0, v0);
        GL11.glVertex3f(x0, y0, 0);
        GL11.glTexCoord2f(u0, v1);
        GL11.glVertex3f(x0, y1, 0);
        GL11.glTexCoord2f(u1, v1);
        GL11.glVertex3f(x1, y1, 0);
        GL11.glTexCoord2f(u1, v0);
        GL11.glVertex3f(x1, y0, 0);
        GL11.glEnd();
    }

    static java.lang.reflect.Field fYaw, fPitch, fPYaw, fPPitch;

    /** Поворот камеры {yaw, pitch} (вид спереди F5 — развёрнут). */
    static float[] view(float pt) throws Exception {
        Object e = Tall.fMcView.get(Tall.fMcInst.get(null));
        if (e == null) return null;
        if (fYaw == null) {
            Class<?> c = Class.forName("pk", false, net.minecraft.launchwrapper.Launch.classLoader);
            fYaw = c.getDeclaredField("y");
            fPitch = c.getDeclaredField("z");
            fPYaw = c.getDeclaredField("A");
            fPPitch = c.getDeclaredField("B");
            for (java.lang.reflect.Field f : new java.lang.reflect.Field[] {fYaw, fPitch, fPYaw, fPPitch}) f.setAccessible(true);
        }
        float yaw = fPYaw.getFloat(e) + (fYaw.getFloat(e) - fPYaw.getFloat(e)) * pt;
        float pitch = fPPitch.getFloat(e) + (fPitch.getFloat(e) - fPPitch.getFloat(e)) * pt;
        Ships.ensure();
        if (Ships.fThird != null && Ships.fThird.getInt(Ships.fGs.get(Ships.mc())) == 2) {
            yaw += 180;
            pitch = -pitch;
        }
        return new float[] {yaw, pitch};
    }

    /** Из Ships.render (конец renderEntities): камера, её поворот, окно высоты. */
    public static void renderGame(float pt) {
        if (failed || panels.isEmpty()) return;
        try {
            float[] v = view(pt);
            if (v != null) render(Space.camera(pt), v[0], v[1], Tall.wy);
        } catch (Throwable t) {
            failed = true;
            System.err.println("[holo] выключено: " + t);
        }
    }

    /** Панель под взглядом (луч из глаз, мировые координаты окна клиента): id или −1. */
    public static int pick(double[] eye, double[] dir, int wy) {
        int best = -1;
        double bd = 64;
        for (Panel p : panels.values()) {
            double cx = p.x - eye[0], cy = p.y - wy + p.lastCy - eye[1], cz = p.z - eye[2];
            double t = cx * dir[0] + cy * dir[1] + cz * dir[2];
            if (t < 0 || t > bd) continue;
            double ex = cx - dir[0] * t, ey = cy - dir[1] * t, ez = cz - dir[2] * t;
            double r = Math.max(0.4, Math.max(p.lastW, p.lastH) / 2);
            if (ex * ex + ey * ey + ez * ez <= r * r) {
                bd = t;
                best = p.id;
            }
        }
        return best;
    }

    private Holo() {}
}
