package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * Редактор голограмм (docs/HOLO.md §5): панель справа поверх мира (мир не затемняется), правки сразу видны на самой
 * голограмме (Holo.preview) и через полсекунды уходят на сервер (модуль holograms сохраняет и показывает всем).
 * Связь — MC189|HoloEd, JSON в обе стороны: C→S list/get/save/create/delete/movehere/nudge/face; S→C open/state/style/msg.
 */
final class HoloEditor implements Window {
    static final Charset UTF8 = Charset.forName("UTF-8");
    static final HoloEditor INSTANCE = new HoloEditor();
    static final String[] TABS = {"Текст", "Стиль", "Фон", "Аним", "Медиа", "Место"};
    static final String[] ANIMS = {"bob", "spin", "sway", "pulse", "fade", "flicker", "typewriter"};
    static final String[] ANIM_NAMES = {"Покачивание", "Вращение", "Маятник", "Пульс", "Мерцание", "Мигание", "Печать"};

    // данные с сервера
    final List<String> ids = new ArrayList<String>();
    final List<String> fonts = new ArrayList<String>(), images = new ArrayList<String>(), videos = new ArrayList<String>();
    String sel, msg = "";
    long msgAt;
    JsonObject style;
    String savedJson; // последнее, что сервер подтвердил/прислал
    long changedAt; // >0 — ждёт отправки
    // состояние окна
    int tab, page, line, col, scroll, w = 1, h = 1, sc = 2, delConfirm;
    int colorA = 0xFF55FF, colorB = 0x55FFFF;
    String hex = "FF55FF", focus = "text"; // text | hex
    int fontPick, imagePick;
    String dragKey;
    float dragMin, dragMax;
    int dragX0, dragW;

    // ---------- связь ----------

    static void send(JsonObject o) {
        try {
            Object hnd = Tall.session == null ? null : Tall.session.get();
            if (hnd != null) Tall.sendBytes(hnd, "MC189|HoloEd", o.toString().getBytes(UTF8));
        } catch (Throwable t) {
            System.err.println("[holoed] отправка: " + t);
        }
    }

    static JsonObject op(String op) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        return o;
    }

    static void onPayload(byte[] d) {
        try {
            JsonObject o = new JsonParser().parse(new String(d, UTF8)).getAsJsonObject();
            String op = o.has("op") ? o.get("op").getAsString() : "";
            HoloEditor e = INSTANCE;
            if (o.has("ids")) {
                e.ids.clear();
                for (JsonElement x : o.getAsJsonArray("ids")) e.ids.add(x.getAsString());
            }
            if (o.has("assets")) {
                JsonObject a = o.getAsJsonObject("assets");
                fill(e.fonts, a.get("fonts"));
                fill(e.images, a.get("images"));
                fill(e.videos, a.get("videos"));
            }
            if (o.has("msg")) {
                e.msg = o.get("msg").getAsString();
                e.msgAt = System.currentTimeMillis();
            }
            if (o.has("id") && o.has("style") && o.get("style").isJsonObject()) {
                String id = o.get("id").getAsString();
                if (!id.equals(e.sel) || e.changedAt == 0) {
                    e.sel = id;
                    e.style = o.getAsJsonObject("style");
                    e.savedJson = e.style.toString();
                    e.page = Math.min(e.page, Math.max(0, e.pages().size() - 1));
                    e.line = 0;
                    e.col = 0;
                }
            } else if (o.has("sel") && !o.get("sel").isJsonNull()) {
                e.select(o.get("sel").getAsString());
            }
            if (op.equals("open")) Screens.open(e);
        } catch (Throwable t) {
            System.err.println("[holoed] сообщение: " + t);
        }
    }

    static void fill(List<String> l, JsonElement e) {
        l.clear();
        if (e != null && e.isJsonArray()) for (JsonElement x : e.getAsJsonArray()) l.add(x.getAsString());
    }

    void select(String id) {
        flush();
        sel = id;
        style = null;
        JsonObject o = op("get");
        o.addProperty("id", id);
        send(o);
    }

    /** Изменили стиль: предпросмотр сразу, на сервер — через 0,5 с тишины. */
    void changed() {
        changedAt = System.currentTimeMillis();
        int pid = panelId();
        if (pid >= 0) {
            Holo.Panel p = Holo.panels.get(pid);
            JsonObject pv = new JsonParser().parse(style.toString()).getAsJsonObject();
            if (p != null) {
                JsonObject am = new JsonObject();
                for (java.util.Map.Entry<String, String> en : p.assets.entrySet()) am.addProperty(en.getKey(), en.getValue());
                pv.add("assets", am);
            }
            pv.addProperty("tag", sel);
            Holo.preview.put(pid, pv.toString());
        }
    }

    void flush() {
        if (changedAt == 0 || sel == null || style == null) return;
        changedAt = 0;
        JsonObject o = op("save");
        o.addProperty("id", sel);
        o.add("style", style);
        send(o);
    }

    int panelId() {
        for (Holo.Panel p : Holo.panels.values()) if (sel != null && sel.equals(p.tag)) return p.id;
        return -1;
    }

    // ---------- стиль: доступ ----------

    List<JsonArray> pagesRaw() {
        List<JsonArray> l = new ArrayList<JsonArray>();
        if (style.has("pages") && style.get("pages").isJsonArray()) for (JsonElement e : style.getAsJsonArray("pages")) l.add(e.getAsJsonArray());
        return l;
    }

    List<List<String>> pages() {
        List<List<String>> out = new ArrayList<List<String>>();
        if (style == null) return out;
        if (style.has("pages") && style.get("pages").isJsonArray()) {
            for (JsonElement e : style.getAsJsonArray("pages")) out.add(Holo.strings(e));
        }
        if (out.isEmpty()) out.add(Holo.strings(style.get("lines")));
        return out;
    }

    void setPages(List<List<String>> ps) {
        if (ps.size() <= 1) {
            style.remove("pages");
            JsonArray a = new JsonArray();
            for (String s : ps.isEmpty() ? new ArrayList<String>() : ps.get(0)) a.add(new com.google.gson.JsonPrimitive(s));
            style.add("lines", a);
        } else {
            JsonArray all = new JsonArray();
            for (List<String> p : ps) {
                JsonArray a = new JsonArray();
                for (String s : p) a.add(new com.google.gson.JsonPrimitive(s));
                all.add(a);
            }
            style.add("pages", all);
            style.add("lines", all.get(0));
        }
        changed();
    }

    List<String> lines() {
        List<List<String>> ps = pages();
        if (ps.isEmpty()) return new ArrayList<String>();
        page = Math.max(0, Math.min(page, ps.size() - 1));
        List<String> l = ps.get(page);
        if (l.isEmpty()) l.add("");
        return l;
    }

    void setLines(List<String> l) {
        List<List<String>> ps = pages();
        if (ps.isEmpty()) ps.add(l);
        else ps.set(Math.min(page, ps.size() - 1), l);
        setPages(ps);
    }

    JsonObject obj(String k) {
        if (!style.has(k) || !style.get(k).isJsonObject()) style.add(k, new JsonObject());
        return style.getAsJsonObject(k);
    }

    float num(JsonObject o, String k, float d) {
        return Holo.f(o, k, d);
    }

    void put(JsonObject o, String k, Object v) {
        if (v instanceof Number) o.addProperty(k, (Number) v);
        else if (v instanceof Boolean) o.addProperty(k, (Boolean) v);
        else if (v == null) o.remove(k);
        else o.addProperty(k, v.toString());
        changed();
    }

    JsonObject anim(String type) {
        JsonArray a = style.has("anim") && style.get("anim").isJsonArray() ? style.getAsJsonArray("anim") : null;
        if (a == null) return null;
        for (JsonElement e : a) if (e.isJsonObject() && type.equals(Holo.s(e.getAsJsonObject(), "type", ""))) return e.getAsJsonObject();
        return null;
    }

    void toggleAnim(String type) {
        if (!style.has("anim") || !style.get("anim").isJsonArray()) style.add("anim", new JsonArray());
        JsonArray a = style.getAsJsonArray("anim");
        JsonArray n = new JsonArray();
        boolean had = false;
        for (JsonElement e : a) {
            if (e.isJsonObject() && type.equals(Holo.s(e.getAsJsonObject(), "type", ""))) had = true;
            else n.add(e);
        }
        if (!had) {
            JsonObject x = new JsonObject();
            x.addProperty("type", type);
            x.addProperty("speed", 1);
            x.addProperty("amount", 1);
            n.add(x);
        }
        style.add("anim", n);
        changed();
    }

    // ---------- окно ----------

    public String id() {
        return "holoedit";
    }

    public void size(int w, int h) {
        this.w = w;
        this.h = h;
        sc = Ui.windowScale(h);
    }

    public void close() {
        flush();
        dragKey = null;
    }

    /** Кнопки и поля этого кадра: прямоугольник (единицы окна) и действие. */
    static final class Hit {
        final int x, y, w, h;
        final Runnable click, right;
        final String slider;

        Hit(int x, int y, int w, int h, Runnable click, Runnable right, String slider) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.click = click;
            this.right = right;
            this.slider = slider;
        }
    }

    final List<Hit> hits = new ArrayList<Hit>();
    Object fr;
    int mx, my, PX, PW = 236, cursorY;
    int textX, textY, textW, lineH = 11;

    boolean hover(int x, int y, int ww, int hh) {
        return mx >= x && mx < x + ww && my >= y && my < y + hh;
    }

    void btn(int x, int y, int ww, int hh, String label, int st, Runnable r) throws Exception {
        Ui.flat();
        Ui.button(x, y, ww, hh, st, hover(x, y, ww, hh));
        Ui.line(fr, label, x, y + (hh - 8) / 2, ww, 0.5, ww - 4, 0xFF000000 | Ui.buttonText(st), 0);
        hits.add(new Hit(x, y, ww, hh, r, null, null));
    }

    void label(String s, int x, int y, int c) throws Exception {
        int w = PX + PW - 6 - x; // не дальше рамки окна
        Ui.line(fr, s, x, y, w, 0, w, 0xFF000000 | c, 0);
    }

    /** Ползунок: значение obj[key] в [min,max]. */
    void slider(String title, final JsonObject o, final String key, float min, float max, float def, int x, int y, int ww) throws Exception {
        float v = num(o, key, def);
        label(title, x, y, Ui.DIM);
        String vs = (Math.abs(v - Math.round(v)) < 1e-3 ? String.valueOf(Math.round(v)) : String.format(java.util.Locale.ROOT, "%.2f", v));
        label(vs, x + ww - Ui.width(fr, vs), y, Ui.TEXT);
        int by = y + 10;
        Ui.flat();
        Ui.bar(x, by, ww, 6, (v - min) / (max - min), 0xFF4C6EF5);
        final String k = System.identityHashCode(o) + ":" + key;
        hits.add(new Hit(x, by - 2, ww, 10, null, null, k));
        if (k.equals(dragKey)) {
            dragMin = min;
            dragMax = max;
            dragX0 = x;
            dragW = ww;
            dragObj = o;
            dragField = key;
        }
        sliderDefs.add(new Object[] {k, o, key, min, max, x, ww});
    }

    JsonObject dragObj;
    String dragField;
    final List<Object[]> sliderDefs = new ArrayList<Object[]>();

    void cycle(String title, String value, int x, int y, int ww, Runnable next) throws Exception {
        label(title, x, y + 3, Ui.DIM);
        int bx = x + ww / 2;
        btn(bx, y, ww - ww / 2, 14, value, Ui.B_NORMAL, next);
    }

    void toggle(String title, boolean on, int x, int y, int ww, Runnable r) throws Exception {
        btn(x, y, ww, 14, (on ? "✔ " : "✘ ") + title, on ? Ui.B_PRIMARY : Ui.B_NORMAL, r);
    }

    static String hex6(int c) {
        return String.format("%06X", c & 0xFFFFFF);
    }

    static final int[] PALETTE = buildPalette();

    static int[] buildPalette() {
        int[] p = new int[48];
        System.arraycopy(HoloText.MC, 0, p, 0, 16);
        for (int i = 0; i < 16; i++) p[16 + i] = java.awt.Color.HSBtoRGB(i / 16f, 0.85f, 1f) & 0xFFFFFF;
        for (int i = 0; i < 16; i++) p[32 + i] = java.awt.Color.HSBtoRGB(i / 16f, 0.45f, 1f) & 0xFFFFFF;
        return p;
    }

    void palette(int x, int y, int ww) throws Exception {
        int cell = (ww - 2) / 16;
        Ui.flat();
        for (int i = 0; i < PALETTE.length; i++) {
            final int c = PALETTE[i];
            int cx = x + (i % 16) * cell, cy = y + (i / 16) * cell;
            Ui.rect(cx, cy, cell - 1, cell - 1, 0xFF000000 | c);
            hits.add(new Hit(cx, cy, cell - 1, cell - 1, new Runnable() {
                public void run() {
                    colorA = c;
                    hex = hex6(c);
                }
            }, new Runnable() {
                public void run() {
                    colorB = c;
                }
            }, null));
        }
        int py = y + 3 * cell + 3;
        Ui.rect(x, py, 12, 12, 0xFF000000 | colorA);
        Ui.rect(x + 14, py, 12, 12, 0xFF000000 | colorB);
        Ui.well(x + 30, py - 1, 54, 14);
        label("#" + hex + ("hex".equals(focus) && (System.currentTimeMillis() / 400) % 2 == 0 ? "_" : ""), x + 33, py + 2, "hex".equals(focus) ? 0xFFFFFF : Ui.ACCENT);
        hits.add(new Hit(x + 30, py - 1, 54, 14, new Runnable() {
            public void run() {
                focus = "hex";
            }
        }, null, null));
        label("ЛКМ — цвет A, ПКМ — B", x + 88, py + 2, Ui.OFF);
    }

    public void draw(int pmx, int pmy, float pt) {
        try {
            fr = Screens.font();
            if (changedAt > 0 && System.currentTimeMillis() - changedAt > 500) flush();
            GL11.glPushMatrix();
            GL11.glScalef(sc, sc, 1);
            int W = w / sc, H = h / sc;
            mx = pmx / sc;
            my = pmy / sc;
            PX = W - PW;
            hits.clear();
            sliderDefs.clear();
            Ui.flat();
            Ui.panel(PX, 0, PW, H);
            int x = PX + 8, y = 8, iw = PW - 16;
            Ui.header(fr, "Голограммы", x, y, Ui.TEXT);
            btn(PX + PW - 20, 5, 14, 14, "×", Ui.B_NORMAL, new Runnable() {
                public void run() {
                    Screens.close(HoloEditor.this);
                }
            });
            y += 14;
            // выбор голограммы
            btn(x, y, 14, 14, "<", Ui.B_NORMAL, new Runnable() {
                public void run() {
                    step(-1);
                }
            });
            Ui.flat();
            Ui.well(x + 16, y, iw - 32, 14);
            label(Ui.fit(fr, sel == null ? "(нет)" : sel, iw - 38), x + 19, y + 3, Ui.ACCENT);
            btn(x + iw - 14, y, 14, 14, ">", Ui.B_NORMAL, new Runnable() {
                public void run() {
                    step(1);
                }
            });
            y += 16;
            int bw = (iw - 4) / 3;
            btn(x, y, bw, 14, "Новая", Ui.B_PRIMARY, new Runnable() {
                public void run() {
                    JsonObject o = op("create");
                    send(o);
                }
            });
            btn(x + bw + 2, y, bw, 14, "Прицел", Ui.B_NORMAL, new Runnable() {
                public void run() {
                    pickLooked();
                }
            });
            btn(x + 2 * (bw + 2), y, bw, 14, delConfirm > 0 ? "Точно?" : "Удалить", Ui.B_DANGER, new Runnable() {
                public void run() {
                    if (sel == null) return;
                    if (delConfirm == 0) {
                        delConfirm = 1;
                        return;
                    }
                    delConfirm = 0;
                    JsonObject o = op("delete");
                    o.addProperty("id", sel);
                    send(o);
                    changedAt = 0;
                    sel = null;
                    style = null;
                }
            });
            y += 18;
            // вкладки
            int tw = (iw + 2) / TABS.length;
            for (int i = 0; i < TABS.length; i++) {
                final int k = i;
                btn(x + i * tw, y, tw - 2, 14, TABS[i], tab == i ? Ui.B_PRIMARY : Ui.B_NORMAL, new Runnable() {
                    public void run() {
                        tab = k;
                        focus = k == 0 ? "text" : focus;
                    }
                });
            }
            y += 18;
            if (style == null) {
                label(sel == null ? "Выбери или создай голограмму" : "Загружаю…", x, y, Ui.DIM);
            } else {
                switch (tab) {
                    case 0: tabText(x, y, iw, H); break;
                    case 1: tabStyle(x, y, iw); break;
                    case 2: tabBg(x, y, iw); break;
                    case 3: tabAnim(x, y, iw); break;
                    case 4: tabMedia(x, y, iw); break;
                    default: tabPlace(x, y, iw);
                }
            }
            String st = changedAt > 0 ? "● изменено…" : "✔ сохранено";
            if (System.currentTimeMillis() - msgAt < 5000 && !msg.isEmpty()) st = msg;
            label(Ui.fit(fr, st, iw), x, H - 12, changedAt > 0 ? 0xFFD060 : Ui.DIM);
            GL11.glPopMatrix();
        } catch (Throwable t) {
            Screens.warn("редактор голограмм", t);
        }
    }

    void step(int d) {
        if (ids.isEmpty()) return;
        int i = sel == null ? -1 : ids.indexOf(sel);
        i = ((i + d) % ids.size() + ids.size()) % ids.size();
        select(ids.get(i));
    }

    /** Голограмма под прицелом. */
    void pickLooked() {
        try {
            double[] cam = Space.camera(1f);
            float[] v = Holo.view(1f);
            if (v == null) return;
            float yaw = v[0], pitch = v[1];
            double yr = Math.toRadians(yaw), pr = Math.toRadians(pitch);
            double[] dir = {-Math.sin(yr) * Math.cos(pr), -Math.sin(pr), Math.cos(yr) * Math.cos(pr)};
            int id = Holo.pick(cam, dir, Tall.wy);
            Holo.Panel p = id < 0 ? null : Holo.panels.get(id);
            if (p == null || p.tag == null) {
                msg = "Под прицелом голограммы нет";
                msgAt = System.currentTimeMillis();
                return;
            }
            select(p.tag);
        } catch (Throwable t) {
            msg = "Прицел: " + t;
            msgAt = System.currentTimeMillis();
        }
    }

    // ---------- вкладки ----------

    void tabText(int x, int y, int iw, int H) throws Exception {
        final List<List<String>> ps = pages();
        // страницы
        label("Стр. " + (page + 1) + "/" + ps.size(), x, y + 3, Ui.DIM);
        btn(x + 52, y, 14, 14, "<", Ui.B_NORMAL, new Runnable() {
            public void run() {
                page = Math.max(0, page - 1);
                line = col = 0;
            }
        });
        btn(x + 68, y, 14, 14, ">", Ui.B_NORMAL, new Runnable() {
            public void run() {
                page = Math.min(pages().size() - 1, page + 1);
                line = col = 0;
            }
        });
        btn(x + 86, y, 40, 14, "+ стр.", Ui.B_NORMAL, new Runnable() {
            public void run() {
                List<List<String>> l = pages();
                List<String> np = new ArrayList<String>();
                np.add("");
                l.add(page + 1, np);
                page++;
                line = col = 0;
                setPages(l);
            }
        });
        btn(x + 128, y, 40, 14, "− стр.", Ui.B_NORMAL, new Runnable() {
            public void run() {
                List<List<String>> l = pages();
                if (l.size() <= 1) return;
                l.remove(page);
                page = Math.max(0, page - 1);
                line = col = 0;
                setPages(l);
            }
        });
        y += 18;
        // поле текста
        List<String> ls = lines();
        int areaH = Math.max(60, Math.min(14 * lineH + 4, H - y - 150));
        Ui.flat();
        Ui.well(x, y, iw, areaH);
        textX = x + 3;
        textY = y + 3;
        textW = iw - 6;
        int rows = (areaH - 6) / lineH;
        line = Math.max(0, Math.min(line, ls.size() - 1));
        col = Math.max(0, Math.min(col, ls.get(line).length()));
        if (line < scroll) scroll = line;
        if (line >= scroll + rows) scroll = line - rows + 1;
        for (int i = scroll; i < ls.size() && i < scroll + rows; i++) {
            String s = ls.get(i).replace('§', '&');
            int ly = textY + (i - scroll) * lineH;
            // строка длиннее поля — показываем хвост у курсора
            int off = 0;
            if (i == line) while (Ui.width(fr, s.substring(off, Math.min(col, s.length()))) > textW - 6 && off < col) off++;
            String vis = Ui.fit(fr, s.substring(off), textW);
            label(vis, textX, ly, i == line ? 0xFFFFFF : 0xB8C0D0);
            if (i == line && "text".equals(focus) && (System.currentTimeMillis() / 400) % 2 == 0) {
                int cx = textX + Ui.width(fr, s.substring(off, Math.min(col, s.length())));
                Ui.flat();
                Ui.rect(cx, ly - 1, 1, 10, 0xFFFFFFFF);
            }
            final int li = i, lyy = ly, offF = off;
            hits.add(new Hit(textX, ly, textW, lineH, new Runnable() {
                public void run() {
                    focus = "text";
                    line = li;
                    String s2 = lines().get(li);
                    int c = offF;
                    try {
                        while (c < s2.length() && textX + Ui.width(fr, s2.substring(offF, c + 1)) <= mx + 2) c++;
                    } catch (Exception ignored) {
                    }
                    col = c;
                }
            }, null, null));
        }
        hits.add(new Hit(x, y, iw, areaH, new Runnable() {
            public void run() {
                focus = "text";
            }
        }, null, null));
        y += areaH + 4;
        // теги
        String[][] tags = {{"Ж", "<b>"}, {"К", "<i>"}, {"Ч", "<u>"}, {"З", "<s>"}, {"Радуга", "<rainbow>"}, {"Волна", "<wave>"}, {"Тряска", "<shake>"}, {"Сброс", "<reset>"}};
        int tx = x;
        for (final String[] t : tags) {
            int ww = Ui.width(fr, t[0]) + 8;
            if (tx + ww > x + iw) {
                tx = x;
                y += 16;
            }
            btn(tx, y, ww, 14, t[0], Ui.B_NORMAL, new Runnable() {
                public void run() {
                    insert(t[1]);
                }
            });
            tx += ww + 2;
        }
        y += 18;
        int hb = (iw - 4) / 3;
        btn(x, y, hb, 14, "Вставить A", Ui.B_PRIMARY, new Runnable() {
            public void run() {
                insert("<#" + hex6(colorA) + ">");
            }
        });
        btn(x + hb + 2, y, hb, 14, "Градиент A→B", Ui.B_NORMAL, new Runnable() {
            public void run() {
                List<String> l = lines();
                l.set(line, "<gradient:#" + hex6(colorA) + ":#" + hex6(colorB) + ">" + l.get(line) + "</gradient>");
                setLines(l);
            }
        });
        btn(x + 2 * (hb + 2), y, hb, 14, "Цвет текста", Ui.B_NORMAL, new Runnable() {
            public void run() {
                put(style, "color", "#" + hex6(colorA));
            }
        });
        y += 18;
        palette(x, y, iw);
        y += 3 * ((iw - 2) / 16) + 20;
        label("Enter — строка, Ctrl+V — вставить", x, y, Ui.OFF);
    }

    void insert(String s) {
        List<String> l = lines();
        String cur = l.get(line);
        col = Math.min(col, cur.length());
        l.set(line, cur.substring(0, col) + s + cur.substring(col));
        col += s.length();
        setLines(l);
    }

    void tabStyle(int x, int y, int iw) throws Exception {
        slider("Размер", style, "size", 0.2f, 5f, 1f, x, y, iw);
        y += 20;
        slider("Прозрачность", style, "opacity", 0f, 1f, 1f, x, y, iw);
        y += 20;
        slider("Межстрочный интервал", style, "line_spacing", 0.6f, 2.5f, 1f, x, y, iw);
        y += 22;
        final String al = Holo.s(style, "align", "center");
        cycle("Выравнивание", al.equals("left") ? "слева" : al.equals("right") ? "справа" : "по центру", x, y, iw, new Runnable() {
            public void run() {
                put(style, "align", al.equals("center") ? "left" : al.equals("left") ? "right" : "center");
            }
        });
        y += 16;
        final String bb = Holo.s(style, "billboard", "full");
        cycle("Поворот", bb.equals("y") ? "к игроку по гориз." : bb.equals("fixed") ? "неподвижно" : "к игроку", x, y, iw, new Runnable() {
            public void run() {
                put(style, "billboard", bb.equals("full") ? "y" : bb.equals("y") ? "fixed" : "full");
            }
        });
        y += 16;
        if (bb.equals("fixed")) {
            slider("Поворот (yaw)", style, "yaw", -180f, 180f, 0f, x, y, iw);
            y += 20;
            slider("Наклон (pitch)", style, "pitch", -90f, 90f, 0f, x, y, iw);
            y += 20;
        }
        final String an = Holo.s(style, "anchor", "bottom");
        cycle("Точка", an.equals("center") ? "центр" : "низ", x, y, iw, new Runnable() {
            public void run() {
                put(style, "anchor", an.equals("center") ? "bottom" : "center");
            }
        });
        y += 16;
        final List<String> fl = new ArrayList<String>();
        fl.add("default");
        fl.addAll(fonts);
        final String cf = Holo.s(style, "font", "default");
        cycle("Шрифт", cf, x, y, iw, new Runnable() {
            public void run() {
                int i = fl.indexOf(cf);
                put(style, "font", fl.get((i + 1) % fl.size()));
            }
        });
        y += 18;
        int hw = (iw - 2) / 2;
        toggle("Тень", Holo.b(style, "shadow", true), x, y, hw, new Runnable() {
            public void run() {
                put(style, "shadow", !Holo.b(style, "shadow", true));
            }
        });
        toggle("Сквозь стены", Holo.b(style, "see_through", false), x + hw + 2, y, hw, new Runnable() {
            public void run() {
                put(style, "see_through", !Holo.b(style, "see_through", false));
            }
        });
        y += 18;
        label("Цвет текста по умолчанию: #" + Holo.s(style, "color", "#FFFFFF").replace("#", ""), x, y, Ui.DIM);
        y += 12;
        palette(x, y, iw);
        y += 3 * ((iw - 2) / 16) + 20;
        btn(x, y, iw, 14, "Цвет текста = A", Ui.B_NORMAL, new Runnable() {
            public void run() {
                put(style, "color", "#" + hex6(colorA));
            }
        });
    }

    void tabBg(int x, int y, int iw) throws Exception {
        final JsonObject bg = obj("bg");
        toggle("Фон", Holo.b(bg, "on", true), x, y, iw, new Runnable() {
            public void run() {
                put(bg, "on", !Holo.b(bg, "on", true));
            }
        });
        y += 18;
        slider("Прозрачность фона", bg, "alpha", 0f, 1f, 0.25f, x, y, iw);
        y += 20;
        slider("Отступ", bg, "padding", 0f, 2f, 0.25f, x, y, iw);
        y += 20;
        slider("Рамка", bg, "border", 0f, 0.5f, 0f, x, y, iw);
        y += 22;
        final List<String> il = new ArrayList<String>();
        il.add("нет");
        il.addAll(images);
        final String ci = Holo.s(bg, "image", "нет");
        cycle("Картинка фона", ci, x, y, iw, new Runnable() {
            public void run() {
                int i = il.indexOf(ci);
                String n = il.get((i + 1) % il.size());
                if (n.equals("нет")) put(bg, "image", null);
                else {
                    put(bg, "image", n);
                    if (Holo.f(bg, "alpha", 0.25f) < 0.5f) put(bg, "alpha", 1f);
                }
            }
        });
        y += 18;
        label("Фон: #" + Holo.s(bg, "color", "#000000").replace("#", "") + "   рамка: #" + Holo.s(bg, "border_color", "#FFFFFF").replace("#", ""), x, y, Ui.DIM);
        y += 12;
        palette(x, y, iw);
        y += 3 * ((iw - 2) / 16) + 20;
        int hw = (iw - 2) / 2;
        btn(x, y, hw, 14, "Фон = A", Ui.B_NORMAL, new Runnable() {
            public void run() {
                put(bg, "color", "#" + hex6(colorA));
            }
        });
        btn(x + hw + 2, y, hw, 14, "Рамка = A", Ui.B_NORMAL, new Runnable() {
            public void run() {
                put(bg, "border_color", "#" + hex6(colorA));
            }
        });
    }

    void tabAnim(int x, int y, int iw) throws Exception {
        for (int i = 0; i < ANIMS.length; i++) {
            final String t = ANIMS[i];
            JsonObject a = anim(t);
            toggle(ANIM_NAMES[i], a != null, x, y, 90, new Runnable() {
                public void run() {
                    toggleAnim(t);
                }
            });
            if (a != null) {
                slider("скорость", a, "speed", 0.1f, 5f, 1f, x + 96, y - 2, iw - 96);
                y += 18;
                if (!t.equals("spin") && !t.equals("typewriter")) {
                    slider("сила", a, "amount", 0.1f, 4f, 1f, x + 96, y - 4, iw - 96);
                    y += 18;
                }
            } else {
                y += 18;
            }
        }
        y += 4;
        if (pages().size() > 1) slider("Смена страниц, с", style, "page_time", 1f, 20f, 4f, x, y, iw);
        else label("Страницы добавляются на вкладке «Текст»", x, y, Ui.OFF);
    }

    void tabMedia(int x, int y, int iw) throws Exception {
        final JsonObject v = obj("video");
        final List<String> vl = new ArrayList<String>();
        vl.add("нет");
        vl.addAll(videos);
        final String cv = Holo.s(v, "src", "нет");
        cycle("Видео", cv, x, y, iw, new Runnable() {
            public void run() {
                int i = vl.indexOf(cv);
                String n = vl.get((i + 1) % vl.size());
                put(v, "src", n.equals("нет") ? null : n);
            }
        });
        y += 18;
        if (!cv.equals("нет")) {
            slider("Ширина видео, блоков", v, "width", 0.5f, 16f, 2f, x, y, iw);
            y += 22;
            final String pos = Holo.s(v, "position", "top");
            cycle("Где", pos.equals("bottom") ? "под текстом" : pos.equals("back") ? "фоном" : "над текстом", x, y, iw, new Runnable() {
                public void run() {
                    put(v, "position", pos.equals("top") ? "bottom" : pos.equals("bottom") ? "back" : "top");
                }
            });
            y += 16;
            toggle("По кругу", Holo.b(v, "loop", true), x, y, iw, new Runnable() {
                public void run() {
                    put(v, "loop", !Holo.b(v, "loop", true));
                }
            });
            y += 18;
        }
        y += 6;
        label("Картинка в текст (в позицию курсора):", x, y, Ui.DIM);
        y += 12;
        if (!images.isEmpty()) {
            imagePick = Math.min(imagePick, images.size() - 1);
            cycle("", images.get(imagePick), x, y, iw, new Runnable() {
                public void run() {
                    imagePick = (imagePick + 1) % images.size();
                }
            });
            y += 16;
            btn(x, y, iw, 14, "Вставить картинку", Ui.B_PRIMARY, new Runnable() {
                public void run() {
                    insert("<img:" + images.get(imagePick) + ":2>");
                }
            });
            y += 18;
        } else {
            label("(папка images на сервере пуста)", x, y, Ui.OFF);
            y += 14;
        }
        label("Шрифт для части текста:", x, y, Ui.DIM);
        y += 12;
        if (!fonts.isEmpty()) {
            fontPick = Math.min(fontPick, fonts.size() - 1);
            cycle("", fonts.get(fontPick), x, y, iw, new Runnable() {
                public void run() {
                    fontPick = (fontPick + 1) % fonts.size();
                }
            });
            y += 16;
            btn(x, y, iw, 14, "Вставить <font:…>", Ui.B_NORMAL, new Runnable() {
                public void run() {
                    insert("<font:" + fonts.get(fontPick) + ">");
                }
            });
            y += 18;
        } else {
            label("(папка fonts на сервере пуста)", x, y, Ui.OFF);
            y += 14;
        }
        y += 6;
        label("Файлы: module/holograms/fonts|images|videos", x, y, Ui.OFF);
        y += 10;
        label("Видео → .mjv: tools/holo_video.py", x, y, Ui.OFF);
    }

    void tabPlace(int x, int y, int iw) throws Exception {
        String[] ax = {"x", "y", "z"};
        float[] steps = {-1f, -0.1f, 0.1f, 1f};
        String[] sl = {"−1", "−.1", "+.1", "+1"};
        for (final String a : ax) {
            label(a.toUpperCase(), x, y + 3, Ui.ACCENT);
            for (int k = 0; k < 4; k++) {
                final float st = steps[k];
                btn(x + 14 + k * ((iw - 14) / 4), y, (iw - 14) / 4 - 2, 14, sl[k], Ui.B_NORMAL, new Runnable() {
                    public void run() {
                        JsonObject o = op("nudge");
                        o.addProperty("id", sel);
                        o.addProperty("d" + a, st);
                        send(o);
                    }
                });
            }
            y += 16;
        }
        y += 4;
        btn(x, y, iw, 14, "Перенести ко мне", Ui.B_PRIMARY, new Runnable() {
            public void run() {
                JsonObject o = op("movehere");
                o.addProperty("id", sel);
                send(o);
            }
        });
        y += 16;
        btn(x, y, iw, 14, "Повернуть ко мне (неподвижно)", Ui.B_NORMAL, new Runnable() {
            public void run() {
                JsonObject o = op("face");
                o.addProperty("id", sel);
                send(o);
            }
        });
        y += 20;
        int pid = panelId();
        Holo.Panel p = pid < 0 ? null : Holo.panels.get(pid);
        if (p != null) label(String.format(java.util.Locale.ROOT, "%.2f  %.2f  %.2f", p.x, p.y, p.z), x, y, Ui.DIM);
    }

    // ---------- ввод ----------

    public void click(int pmx, int pmy, int btn) {
        mx = pmx / sc;
        my = pmy / sc;
        if (mx < PX) return; // мимо панели — мир
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit h = hits.get(i);
            if (mx < h.x || mx >= h.x + h.w || my < h.y || my >= h.y + h.h) continue;
            if (h.slider != null && btn == 0) {
                dragKey = h.slider;
                drag(pmx, pmy);
                return;
            }
            Runnable r = btn == 1 ? h.right : h.click;
            if (r != null) {
                int before = delConfirm;
                r.run();
                if (before == 1 && delConfirm == 1) delConfirm = 0; // «Удалить» ждёт второго клика именно по себе
                return;
            }
        }
        delConfirm = 0;
    }

    public void drag(int pmx, int pmy) {
        if (dragKey == null) return;
        for (Object[] d : sliderDefs) {
            if (!dragKey.equals(d[0])) continue;
            JsonObject o = (JsonObject) d[1];
            float min = (Float) d[3], max = (Float) d[4];
            int x0 = (Integer) d[5], ww = (Integer) d[6];
            float f = Math.max(0, Math.min(1, (pmx / (float) sc - x0) / ww));
            float v = min + (max - min) * f;
            float stp = (max - min) > 20 ? 1f : 0.01f;
            v = Math.round(v / stp) * stp;
            o.addProperty((String) d[2], v);
            changed();
        }
    }

    public void release(int pmx, int pmy) {
        dragKey = null;
    }

    public void wheel(int pmx, int pmy, int d) {
        scroll = Math.max(0, scroll + (d > 0 ? -1 : 1));
    }

    public void key(char c, int code) {
        if (code == Keyboard.KEY_ESCAPE) {
            Screens.close(this);
            return;
        }
        if (style == null) return;
        boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
        if ("hex".equals(focus)) {
            if (code == Keyboard.KEY_BACK && hex.length() > 0) hex = hex.substring(0, hex.length() - 1);
            else if (code == Keyboard.KEY_RETURN) focus = "text";
            else if (Character.digit(c, 16) >= 0 && hex.length() < 6) hex += Character.toUpperCase(c);
            if (hex.length() == 6) colorA = HoloText.hex(hex);
            return;
        }
        if (tab != 0) return;
        List<String> l = lines();
        line = Math.max(0, Math.min(line, l.size() - 1));
        String cur = l.get(line);
        col = Math.max(0, Math.min(col, cur.length()));
        if (ctrl && code == Keyboard.KEY_V) {
            String clip = org.lwjgl.Sys.getClipboard();
            if (clip != null) {
                String[] parts = clip.replace("\r", "").split("\n", -1);
                String tail = cur.substring(col);
                l.set(line, cur.substring(0, col) + parts[0]);
                for (int k = 1; k < parts.length && l.size() < 32; k++) l.add(line + k, parts[k]);
                line += parts.length - 1;
                col = l.get(line).length();
                l.set(line, l.get(line) + tail);
                setLines(l);
            }
            return;
        }
        switch (code) {
            case Keyboard.KEY_LEFT: col = Math.max(0, col - 1); return;
            case Keyboard.KEY_RIGHT: col = Math.min(cur.length(), col + 1); return;
            case Keyboard.KEY_UP: line = Math.max(0, line - 1); return;
            case Keyboard.KEY_DOWN: line = Math.min(l.size() - 1, line + 1); return;
            case Keyboard.KEY_HOME: col = 0; return;
            case Keyboard.KEY_END: col = cur.length(); return;
            case Keyboard.KEY_RETURN:
                if (l.size() >= 32) return;
                l.set(line, cur.substring(0, col));
                l.add(line + 1, cur.substring(col));
                line++;
                col = 0;
                setLines(l);
                return;
            case Keyboard.KEY_BACK:
                if (col > 0) {
                    l.set(line, cur.substring(0, col - 1) + cur.substring(col));
                    col--;
                } else if (line > 0) {
                    String prev = l.get(line - 1);
                    l.set(line - 1, prev + cur);
                    l.remove(line);
                    line--;
                    col = prev.length();
                } else return;
                setLines(l);
                return;
            case Keyboard.KEY_DELETE:
                if (col < cur.length()) l.set(line, cur.substring(0, col) + cur.substring(col + 1));
                else if (line + 1 < l.size()) {
                    l.set(line, cur + l.get(line + 1));
                    l.remove(line + 1);
                } else return;
                setLines(l);
                return;
            default:
        }
        if (c >= ' ' && c != 127 && cur.length() < 256) {
            l.set(line, cur.substring(0, col) + c + cur.substring(col));
            col++;
            setLines(l);
        }
    }
}
