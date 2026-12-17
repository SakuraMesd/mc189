package mc189.loader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Редактор НПС (docs/LOBBY.md §5): панель справа поверх мира, как у редактора голограмм. Подпись над головой
 * (сменить/убрать/вернуть), скин, модель Blockbench, действия по клику. Правки через полсекунды уходят на сервер
 * (модуль npc проверяет, сохраняет и показывает всем). Связь — MC189|NpcEd, JSON в обе стороны:
 * C→S list/get/save/create/delete/movehere/face/nudge/hand; S→C open/state/npc/msg.
 */
final class NpcEditor implements Window {
    static final Charset UTF8 = Charset.forName("UTF-8");
    static final NpcEditor INSTANCE = new NpcEditor();
    static final String[] TABS = {"Подпись", "Вид", "Модель", "Действия"};
    static final int MAX_LINES = 8, MAX_LINE = 64, MAX_ACTIONS = 16, MAX_ACTION = 200;

    // данные с сервера
    final List<String> ids = new ArrayList<String>();
    final List<String> models = new ArrayList<String>(), skins = new ArrayList<String>();
    final Map<String, List<String>> anims = new HashMap<String, List<String>>();
    /** последняя непустая подпись каждого НПС за этот заход — для «Вернуть» */
    final Map<String, List<String>> lastLines = new HashMap<String, List<String>>();
    String sel, msg = "";
    long msgAt;
    JsonObject npc;
    long changedAt; // >0 — ждёт отправки
    // состояние окна
    int tab, line, col, scroll, actScroll, w = 1, h = 1, sc = 2, delConfirm;
    String focus = "text"; // text | nick | act
    final Field nick = new Field(16), act = new Field(MAX_ACTION);
    String dragKey;

    /** Однострочное поле: текст и курсор. */
    static final class Field {
        String s = "";
        int caret, max;

        Field(int max) {
            this.max = max;
        }

        void set(String v) {
            s = v == null ? "" : v;
            caret = s.length();
        }

        /** Клавиша; true — Enter. */
        boolean key(char c, int code, boolean ctrl) {
            caret = Math.max(0, Math.min(caret, s.length()));
            if (ctrl && code == Keyboard.KEY_V) {
                String clip = org.lwjgl.Sys.getClipboard();
                if (clip != null) {
                    String t = clip.replace("\r", "").replace("\n", " ");
                    t = t.substring(0, Math.max(0, Math.min(t.length(), max - s.length())));
                    s = s.substring(0, caret) + t + s.substring(caret);
                    caret += t.length();
                }
                return false;
            }
            switch (code) {
                case Keyboard.KEY_RETURN:
                case Keyboard.KEY_NUMPADENTER: return true;
                case Keyboard.KEY_LEFT: caret = Math.max(0, caret - 1); return false;
                case Keyboard.KEY_RIGHT: caret = Math.min(s.length(), caret + 1); return false;
                case Keyboard.KEY_HOME: caret = 0; return false;
                case Keyboard.KEY_END: caret = s.length(); return false;
                case Keyboard.KEY_BACK:
                    if (caret > 0) {
                        s = s.substring(0, caret - 1) + s.substring(caret);
                        caret--;
                    }
                    return false;
                case Keyboard.KEY_DELETE:
                    if (caret < s.length()) s = s.substring(0, caret) + s.substring(caret + 1);
                    return false;
                default:
            }
            if (c >= ' ' && c != 127 && s.length() < max) {
                s = s.substring(0, caret) + c + s.substring(caret);
                caret++;
            }
            return false;
        }
    }

    // ---------- связь ----------

    static void send(JsonObject o) {
        try {
            Object hnd = Tall.session == null ? null : Tall.session.get();
            if (hnd != null) Tall.sendBytes(hnd, "MC189|NpcEd", o.toString().getBytes(UTF8));
        } catch (Throwable t) {
            System.err.println("[npced] отправка: " + t);
        }
    }

    static JsonObject op(String op) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        return o;
    }

    JsonObject opSel(String op) {
        JsonObject o = op(op);
        o.addProperty("id", sel);
        return o;
    }

    static void onPayload(byte[] d) {
        try {
            JsonObject o = new JsonParser().parse(new String(d, UTF8)).getAsJsonObject();
            String op = o.has("op") ? o.get("op").getAsString() : "";
            NpcEditor e = INSTANCE;
            if (o.has("ids")) HoloEditor.fill(e.ids, o.get("ids"));
            if (o.has("assets") && o.get("assets").isJsonObject()) {
                JsonObject a = o.getAsJsonObject("assets");
                HoloEditor.fill(e.models, a.get("models"));
                HoloEditor.fill(e.skins, a.get("skins"));
                e.anims.clear();
                if (a.has("anims") && a.get("anims").isJsonObject())
                    for (Map.Entry<String, JsonElement> en : a.getAsJsonObject("anims").entrySet()) e.anims.put(en.getKey(), Holo.strings(en.getValue()));
            }
            if (o.has("msg")) {
                e.msg = o.get("msg").getAsString();
                e.msgAt = System.currentTimeMillis();
            }
            if (o.has("id") && o.has("npc") && o.get("npc").isJsonObject()) {
                String id = o.get("id").getAsString();
                JsonObject n = o.getAsJsonObject("npc");
                if (!id.equals(e.sel) || e.changedAt == 0 || e.npc == null) e.load(id, n);
                else for (String k : new String[] {"world", "x", "y", "z", "yaw", "hand"}) if (n.has(k)) e.npc.add(k, n.get(k)); // правка ещё не ушла — только место
            } else if ((op.equals("state") || op.equals("open")) && !o.has("id")) {
                e.sel = null;
                e.npc = null;
            }
            if (op.equals("open")) Screens.open(e);
        } catch (Throwable t) {
            System.err.println("[npced] сообщение: " + t);
        }
    }

    void load(String id, JsonObject n) {
        boolean other = !id.equals(sel);
        sel = id;
        npc = n;
        changedAt = 0;
        List<String> l = Holo.strings(n.get("lines"));
        if (!l.isEmpty()) lastLines.put(id, l);
        if (other) {
            line = col = scroll = actScroll = 0;
            nick.set(Holo.s(n, "skin_player", ""));
            act.set("");
        }
    }

    void select(String id) {
        flush();
        sel = id;
        npc = null;
        JsonObject o = op("get");
        o.addProperty("id", id);
        send(o);
    }

    /** Изменили НПС: на сервер — через 0,5 с тишины. */
    void changed() {
        changedAt = System.currentTimeMillis();
    }

    void flush() {
        if (changedAt == 0 || sel == null || npc == null) return;
        changedAt = 0;
        JsonObject e = new JsonObject();
        for (String k : new String[] {"skin_player", "skin_file", "slim", "look", "model", "model_scale", "model_anim", "click_anim", "actions"})
            if (npc.has(k)) e.add(k, npc.get(k));
        List<String> l = new ArrayList<String>(Holo.strings(npc.get("lines")));
        while (!l.isEmpty() && l.get(l.size() - 1).trim().isEmpty()) l.remove(l.size() - 1); // пустой хвост — не строка
        e.add("lines", arr(l));
        JsonObject o = opSel("save");
        o.add("npc", e);
        send(o);
    }

    static JsonArray arr(List<String> l) {
        JsonArray a = new JsonArray();
        for (String s : l) a.add(new JsonPrimitive(s));
        return a;
    }

    // ---------- подпись ----------

    /** Строки подписи для правки (пустая подпись — одна пустая строка). */
    List<String> lines() {
        List<String> l = Holo.strings(npc.get("lines"));
        if (l.isEmpty()) l.add("");
        return l;
    }

    boolean noCaption() {
        for (String s : Holo.strings(npc.get("lines"))) if (!s.trim().isEmpty()) return false;
        return true;
    }

    void setLines(List<String> l) {
        npc.add("lines", arr(l));
        boolean any = false;
        for (String s : l) any |= !s.trim().isEmpty();
        if (any) lastLines.put(sel, new ArrayList<String>(l));
        changed();
    }

    void clearCaption() {
        List<String> l = Holo.strings(npc.get("lines"));
        if (!noCaption()) lastLines.put(sel, l);
        npc.add("lines", new JsonArray());
        line = col = 0;
        changed();
    }

    void restoreCaption() {
        List<String> l = lastLines.get(sel);
        if (l == null || l.isEmpty()) return;
        npc.add("lines", arr(l));
        line = col = 0;
        changed();
    }

    void insert(String s) {
        List<String> l = lines();
        line = Math.max(0, Math.min(line, l.size() - 1));
        String cur = l.get(line);
        col = Math.max(0, Math.min(col, cur.length()));
        if (cur.length() + s.length() > MAX_LINE) return;
        l.set(line, cur.substring(0, col) + s + cur.substring(col));
        col += s.length();
        focus = "text";
        setLines(l);
    }

    void put(String k, Object v) {
        if (v instanceof Number) npc.addProperty(k, (Number) v);
        else if (v instanceof Boolean) npc.addProperty(k, (Boolean) v);
        else npc.addProperty(k, v == null ? "" : v.toString());
        changed();
    }

    // ---------- окно ----------

    public String id() {
        return "npcedit";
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

    final List<HoloEditor.Hit> hits = new ArrayList<HoloEditor.Hit>();
    Object fr;
    int mx, my, PX, PW = 236;
    int textX, lineH = 11;
    int slX, slW;

    boolean hover(int x, int y, int ww, int hh) {
        return mx >= x && mx < x + ww && my >= y && my < y + hh;
    }

    void hit(int x, int y, int ww, int hh, Runnable r) {
        hits.add(new HoloEditor.Hit(x, y, ww, hh, r, null, null));
    }

    void btn(int x, int y, int ww, int hh, String label, int st, Runnable r) throws Exception {
        Ui.flat();
        Ui.button(x, y, ww, hh, st, hover(x, y, ww, hh) && st != Ui.B_OFF);
        Ui.line(fr, label, x, y + (hh - 8) / 2, ww, 0.5, ww - 4, 0xFF000000 | Ui.buttonText(st), 0);
        if (st != Ui.B_OFF) hit(x, y, ww, hh, r);
    }

    void label(String s, int x, int y, int c) throws Exception {
        int w = PX + PW - 6 - x; // не дальше рамки окна
        Ui.line(fr, s, x, y, w, 0, w, 0xFF000000 | c, 0);
    }

    void cycle(String title, String value, int x, int y, int ww, Runnable next) throws Exception {
        label(title, x, y + 3, Ui.DIM);
        int bx = x + ww / 2;
        btn(bx, y, ww - ww / 2, 14, value, Ui.B_NORMAL, next);
    }

    void toggle(String title, boolean on, int x, int y, int ww, Runnable r) throws Exception {
        btn(x, y, ww, 14, (on ? "✔ " : "✘ ") + title, on ? Ui.B_PRIMARY : Ui.B_NORMAL, r);
    }

    /** Однострочное поле с курсором; клик — фокус и курсор под мышью. */
    void field(final Field f, final String name, String hint, int x, int y, int ww) throws Exception {
        Ui.flat();
        Ui.well(x, y, ww, 14);
        final int tx = x + 3, tw = ww - 6;
        boolean on = name.equals(focus);
        String s = f.s;
        f.caret = Math.max(0, Math.min(f.caret, s.length()));
        int off = 0;
        while (Ui.width(fr, s.substring(off, f.caret)) > tw - 4 && off < f.caret) off++;
        if (s.isEmpty()) label(Ui.fit(fr, hint, tw - 4), tx + 3, y + 3, Ui.OFF);
        else label(Ui.fit(fr, s.substring(off), tw), tx, y + 3, on ? 0xFFFFFF : 0xB8C0D0);
        if (on && (System.currentTimeMillis() / 400) % 2 == 0) {
            int cx = tx + Ui.width(fr, s.substring(off, f.caret));
            Ui.flat();
            Ui.rect(cx, y + 2, 1, 10, 0xFFFFFFFF);
        }
        final int offF = off;
        hit(x, y, ww, 14, new Runnable() {
            public void run() {
                focus = name;
                int c = offF;
                try {
                    while (c < f.s.length() && tx + Ui.width(fr, f.s.substring(offF, c + 1)) <= mx + 2) c++;
                } catch (Exception ignored) {
                }
                f.caret = c;
            }
        });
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
            slW = 0;
            Ui.flat();
            Ui.panel(PX, 0, PW, H);
            int x = PX + 8, y = 8, iw = PW - 16;
            Ui.header(fr, "НПС", x, y, Ui.TEXT);
            btn(PX + PW - 20, 5, 14, 14, "×", Ui.B_NORMAL, new Runnable() {
                public void run() {
                    Screens.close(NpcEditor.this);
                }
            });
            y += 14;
            // выбор НПС
            btn(x, y, 14, 14, "<", Ui.B_NORMAL, new Runnable() {
                public void run() {
                    step(-1);
                }
            });
            Ui.flat();
            Ui.well(x + 16, y, iw - 32, 14);
            String title = sel == null ? "(нет)" : sel + (ids.isEmpty() ? "" : "  " + (ids.indexOf(sel) + 1) + "/" + ids.size());
            label(Ui.fit(fr, title, iw - 38), x + 19, y + 3, Ui.ACCENT);
            btn(x + iw - 14, y, 14, 14, ">", Ui.B_NORMAL, new Runnable() {
                public void run() {
                    step(1);
                }
            });
            y += 16;
            int hw = (iw - 2) / 2;
            btn(x, y, hw, 14, "Новый", Ui.B_PRIMARY, new Runnable() {
                public void run() {
                    flush();
                    send(op("create"));
                }
            });
            boolean has = npc != null;
            btn(x + hw + 2, y, hw, 14, delConfirm > 0 ? "Точно удалить?" : "Удалить", has ? Ui.B_DANGER : Ui.B_OFF, new Runnable() {
                public void run() {
                    if (sel == null) return;
                    if (delConfirm == 0) {
                        delConfirm = 1;
                        return;
                    }
                    delConfirm = 0;
                    send(opSel("delete"));
                    changedAt = 0;
                    sel = null;
                    npc = null;
                }
            });
            y += 16;
            btn(x, y, hw, 14, "Сюда", has ? Ui.B_NORMAL : Ui.B_OFF, new Runnable() {
                public void run() {
                    flush(); // не ушедшие правки — сначала (ответ сервера иначе вернул бы старое)
                    send(opSel("movehere"));
                }
            });
            btn(x + hw + 2, y, hw, 14, "Ко мне лицом", has ? Ui.B_NORMAL : Ui.B_OFF, new Runnable() {
                public void run() {
                    flush();
                    send(opSel("face"));
                }
            });
            y += 16;
            // сдвиг по осям
            label("Сдвиг", x, y + 3, Ui.DIM);
            String[] ax = {"x", "y", "z"};
            int nw = (iw - 32) / 6;
            for (int i = 0; i < 6; i++) {
                final String a = ax[i / 2];
                final float st = i % 2 == 0 ? -0.1f : 0.1f;
                btn(x + 32 + i * nw, y, nw - 2, 14, a.toUpperCase() + (st < 0 ? "−" : "+"), has ? Ui.B_NORMAL : Ui.B_OFF, new Runnable() {
                    public void run() {
                        flush();
                        JsonObject o = opSel("nudge");
                        o.addProperty("d" + a, st);
                        send(o);
                    }
                });
            }
            y += 17;
            // поворот: по часовой — плюс (как yaw игры: 0 юг, 90 запад)
            label("Поворот", x, y + 3, Ui.DIM);
            final float[] turns = {-45f, -15f, 15f, 45f, 180f};
            String[] tl = {"−45°", "−15°", "+15°", "+45°", "180°"};
            int rw = (iw - 44) / turns.length;
            for (int i = 0; i < turns.length; i++) {
                final float dy = turns[i];
                btn(x + 44 + i * rw, y, rw - 2, 14, tl[i], has ? Ui.B_NORMAL : Ui.B_OFF, new Runnable() {
                    public void run() {
                        flush();
                        JsonObject o = opSel("turn");
                        o.addProperty("dyaw", dy);
                        send(o);
                    }
                });
            }
            y += 17;
            if (has) {
                String pos = String.format(java.util.Locale.ROOT, "мир %d   %.1f  %.1f  %.1f   поворот %.0f°", (int) Holo.f(npc, "world", 0),
                        Holo.f(npc, "x", 0), Holo.f(npc, "y", 0), Holo.f(npc, "z", 0), Holo.f(npc, "yaw", 0));
                label(Ui.fit(fr, pos, iw), x, y, Ui.OFF);
            }
            y += 12;
            // вкладки
            int tw = (iw + 2) / TABS.length;
            for (int i = 0; i < TABS.length; i++) {
                final int k = i;
                btn(x + i * tw, y, tw - 2, 14, TABS[i], tab == i ? Ui.B_PRIMARY : Ui.B_NORMAL, new Runnable() {
                    public void run() {
                        tab = k;
                        focus = k == 0 ? "text" : k == 1 ? "nick" : k == 3 ? "act" : focus;
                    }
                });
            }
            y += 19;
            if (npc == null) {
                label(sel == null ? (ids.isEmpty() ? "НПС нет — нажми «Новый»" : "Выбери НПС стрелками") : "Загружаю…", x, y, Ui.DIM);
            } else {
                switch (tab) {
                    case 0: tabCaption(x, y, iw); break;
                    case 1: tabLook(x, y, iw); break;
                    case 2: tabModel(x, y, iw); break;
                    default: tabActions(x, y, iw, H);
                }
            }
            String st = changedAt > 0 ? "● изменено…" : "✔ сохранено";
            if (System.currentTimeMillis() - msgAt < 5000 && !msg.isEmpty()) st = msg;
            label(Ui.fit(fr, st, iw), x, H - 12, changedAt > 0 ? 0xFFD060 : Ui.DIM);
            GL11.glPopMatrix();
        } catch (Throwable t) {
            Screens.warn("редактор НПС", t);
        }
    }

    void step(int d) {
        if (ids.isEmpty()) return;
        int i = sel == null ? -1 : ids.indexOf(sel);
        i = ((i + d) % ids.size() + ids.size()) % ids.size();
        select(ids.get(i));
    }

    // ---------- вкладки ----------

    static final String[][] FORMATS = {{"Ж", "&l"}, {"К", "&o"}, {"Ч", "&n"}, {"З", "&m"}, {"Сброс", "&r"}};

    void tabCaption(int x, int y, int iw) throws Exception {
        label("Подпись над головой: до 8 строк, & — цвет", x, y, Ui.DIM);
        y += 12;
        // поле текста
        List<String> ls = lines();
        int areaH = MAX_LINES * lineH + 6;
        Ui.flat();
        Ui.well(x, y, iw, areaH);
        textX = x + 3;
        int textY = y + 3, textW = iw - 6;
        line = Math.max(0, Math.min(line, ls.size() - 1));
        col = Math.max(0, Math.min(col, ls.get(line).length()));
        boolean empty = noCaption();
        hit(x, y, iw, areaH, new Runnable() {
            public void run() {
                focus = "text";
            }
        });
        for (int i = 0; i < ls.size() && i < MAX_LINES; i++) {
            String s = ls.get(i).replace('§', '&');
            int ly = textY + i * lineH;
            int off = 0;
            if (i == line) while (Ui.width(fr, s.substring(off, Math.min(col, s.length()))) > textW - 6 && off < col) off++;
            label(Ui.fit(fr, s.substring(off), textW), textX, ly, i == line ? 0xFFFFFF : 0xB8C0D0);
            if (i == line && "text".equals(focus) && (System.currentTimeMillis() / 400) % 2 == 0) {
                int cx = textX + Ui.width(fr, s.substring(off, Math.min(col, s.length())));
                Ui.flat();
                Ui.rect(cx, ly - 1, 1, 10, 0xFFFFFFFF);
            }
            final int li = i, offF = off;
            hit(textX, ly, textW, lineH, new Runnable() {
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
            });
        }
        if (empty && !"text".equals(focus)) label("(подписи нет)", textX, textY, Ui.OFF);
        y += areaH + 4;
        // цвета &0..&f и оформление
        int cell = (iw + 1) / 16;
        Ui.flat();
        for (int i = 0; i < 16; i++) {
            final String code = "&" + Integer.toHexString(i);
            int cx = x + i * cell;
            Ui.rect(cx, y, cell - 1, 11, 0xFF000000 | HoloText.MC[i]);
            if (hover(cx, y, cell - 1, 11)) Ui.border(cx, y, cell - 1, 11, 1, 0xFFFFFFFF);
            hit(cx, y, cell - 1, 11, new Runnable() {
                public void run() {
                    insert(code);
                }
            });
        }
        y += 14;
        int tx = x;
        for (final String[] f : FORMATS) {
            int ww = Ui.width(fr, f[0]) + 10;
            btn(tx, y, ww, 14, f[0], Ui.B_NORMAL, new Runnable() {
                public void run() {
                    insert(f[1]);
                }
            });
            tx += ww + 2;
        }
        label("← в позицию курсора", tx + 2, y + 3, Ui.OFF);
        y += 18;
        // убрать / вернуть
        int hw = (iw - 2) / 2;
        List<String> back = lastLines.get(sel);
        btn(x, y, hw, 16, "Убрать подпись", empty ? Ui.B_OFF : Ui.B_DANGER, new Runnable() {
            public void run() {
                clearCaption();
            }
        });
        btn(x + hw + 2, y, hw, 16, "Вернуть", empty && back != null ? Ui.B_PRIMARY : Ui.B_OFF, new Runnable() {
            public void run() {
                restoreCaption();
            }
        });
        y += 21;
        // как увидят игроки
        label("Над головой:", x, y, Ui.DIM);
        y += 11;
        List<String> shown = new ArrayList<String>();
        for (String s : Holo.strings(npc.get("lines"))) shown.add(s);
        while (!shown.isEmpty() && shown.get(shown.size() - 1).trim().isEmpty()) shown.remove(shown.size() - 1);
        int ph = Math.max(1, shown.size()) * 10 + 6;
        Ui.flat();
        Ui.rect(x, y, iw, ph, 0x66000000);
        if (shown.isEmpty()) {
            String t = "(пусто — над НПС ничего)";
            label(t, x + (iw - Ui.width(fr, t)) / 2, y + 4, Ui.OFF);
        }
        for (int i = 0; i < shown.size(); i++) {
            String s = colored(shown.get(i));
            String t = Ui.fit(fr, s, iw - 6);
            label(t, x + (iw - Ui.width(fr, t)) / 2, y + 4 + i * 10, 0xFFFFFF);
        }
        y += ph + 5;
        label("Enter — новая строка, Ctrl+V — вставить", x, y, Ui.OFF);
    }

    /** &-коды → § (как сервер делает для подписи). */
    static String colored(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char n = i + 1 < s.length() ? Character.toLowerCase(s.charAt(i + 1)) : 0;
            b.append(c == '&' && (Character.digit(n, 16) >= 0 || "klmnor".indexOf(n) >= 0) && n != 0 ? '§' : c);
        }
        return b.toString();
    }

    void tabLook(int x, int y, int iw) throws Exception {
        String sp = Holo.s(npc, "skin_player", ""), sf = Holo.s(npc, "skin_file", "");
        label("Скин сейчас:", x, y, Ui.DIM);
        String now = !sf.isEmpty() ? "файл " + sf : !sp.isEmpty() ? "игрока " + sp : "обычный";
        label(Ui.fit(fr, now, iw - 76), x + 76, y, Ui.ACCENT);
        y += 14;
        label("Скин игрока по нику:", x, y, Ui.DIM);
        y += 11;
        field(nick, "nick", "ник, Enter — применить", x, y, iw - 66);
        btn(x + iw - 64, y, 64, 14, "Применить", Ui.B_PRIMARY, new Runnable() {
            public void run() {
                applyNick();
            }
        });
        y += 16;
        label("Скин запомнится, когда игрок зайдёт", x, y, Ui.OFF);
        y += 14;
        final List<String> fl = new ArrayList<String>();
        fl.add("нет");
        fl.addAll(skins);
        final String cf = sf.isEmpty() ? "нет" : sf;
        cycle("Файл скина", cf, x, y, iw, new Runnable() {
            public void run() {
                int i = fl.indexOf(cf);
                String n = fl.get((i + 1) % fl.size());
                if (n.equals("нет")) put("skin_file", "");
                else {
                    put("skin_file", n);
                    put("skin_player", "");
                }
            }
        });
        y += 18;
        toggle("Тонкие руки (slim)", Holo.b(npc, "slim", false), x, y, iw, new Runnable() {
            public void run() {
                put("slim", !Holo.b(npc, "slim", false));
            }
        });
        y += 16;
        toggle("Смотрит на игрока рядом", Holo.b(npc, "look", true), x, y, iw, new Runnable() {
            public void run() {
                put("look", !Holo.b(npc, "look", true));
            }
        });
        y += 22;
        boolean hand = npc.has("hand") && !npc.get("hand").isJsonNull();
        label("Предмет в руке:", x, y, Ui.DIM);
        label(hand ? "id " + Holo.s(npc, "hand", "") : "нет", x + 94, y, Ui.ACCENT);
        y += 12;
        btn(x, y, iw, 14, "Дать мой предмет из руки", Ui.B_NORMAL, new Runnable() {
            public void run() {
                flush();
                send(opSel("hand"));
            }
        });
        y += 16;
        label("С пустой рукой — убрать предмет", x, y, Ui.OFF);
        y += 14;
        label("Файлы скинов: module/npc/*.png, skins/", x, y, Ui.OFF);
    }

    void applyNick() {
        String n = nick.s.trim();
        put("skin_player", n);
        if (!n.isEmpty()) put("skin_file", "");
        focus = "nick";
    }

    void tabModel(int x, int y, int iw) throws Exception {
        final String cm = Holo.s(npc, "model", "");
        final List<String> ml = new ArrayList<String>();
        ml.add("нет");
        ml.addAll(models);
        if (!cm.isEmpty() && !models.contains(cm)) ml.add(cm);
        final String cur = cm.isEmpty() ? "нет" : cm;
        cycle("Модель", cur, x, y, iw, new Runnable() {
            public void run() {
                int i = ml.indexOf(cur);
                String n = ml.get((i + 1) % ml.size());
                put("model", n.equals("нет") ? "" : n);
                put("model_anim", "");
                put("click_anim", ""); // у другой модели такой анимации может не быть
            }
        });
        y += 20;
        if (cm.isEmpty()) {
            label("Без модели — игрок со скином", x, y, Ui.OFF);
            y += 12;
        } else {
            // масштаб 0,1…4
            float v = Holo.f(npc, "model_scale", 1f);
            label("Масштаб", x, y, Ui.DIM);
            String vs = String.format(java.util.Locale.ROOT, "%.2f", v);
            label(vs, x + iw - Ui.width(fr, vs), y, Ui.TEXT);
            int by = y + 10;
            Ui.flat();
            Ui.bar(x, by, iw, 6, (Math.max(0.1f, Math.min(4f, v)) - 0.1f) / 3.9f, 0xFF4C6EF5);
            slX = x;
            slW = iw;
            hits.add(new HoloEditor.Hit(x, by - 2, iw, 10, null, null, "scale"));
            y += 22;
            int bw = (iw - 6) / 4;
            float[] pre = {0.5f, 1f, 1.5f, 2f};
            for (int i = 0; i < 4; i++) {
                final float pv = pre[i];
                btn(x + i * (bw + 2), y, bw, 14, "×" + (pv == (int) pv ? String.valueOf((int) pv) : String.valueOf(pv)), Math.abs(v - pv) < 1e-3 ? Ui.B_PRIMARY : Ui.B_NORMAL, new Runnable() {
                    public void run() {
                        put("model_scale", pv);
                    }
                });
            }
            y += 20;
            final List<String> al = new ArrayList<String>();
            al.add("по умолчанию");
            List<String> known = anims.get(cm);
            if (known != null) al.addAll(known);
            final String ca = Holo.s(npc, "model_anim", "");
            if (!ca.isEmpty() && !al.contains(ca)) al.add(ca);
            final String curA = ca.isEmpty() ? "по умолчанию" : ca;
            cycle("Анимация", curA, x, y, iw, new Runnable() {
                public void run() {
                    int i = al.indexOf(curA);
                    String n = al.get((i + 1) % al.size());
                    put("model_anim", n.equals("по умолчанию") ? "" : n);
                }
            });
            y += 18;
            label(known == null ? "Анимации модели неизвестны" : "По умолчанию — idle или первая по кругу", x, y, Ui.OFF);
            y += 14;
            // по клику: один раз у всех рядом, потом снова обычная (сундук открывается)
            final List<String> cl = new ArrayList<String>();
            cl.add("нет");
            if (known != null) cl.addAll(known);
            final String cc = Holo.s(npc, "click_anim", "");
            if (!cc.isEmpty() && !cl.contains(cc)) cl.add(cc);
            final String curC = cc.isEmpty() ? "нет" : cc;
            cycle("По клику", curC, x, y, iw, new Runnable() {
                public void run() {
                    int i = cl.indexOf(curC);
                    String n = cl.get((i + 1) % cl.size());
                    put("click_anim", n.equals("нет") ? "" : n);
                }
            });
            y += 18;
            label("Один раз у всех рядом, потом снова обычная", x, y, Ui.OFF);
            y += 14;
        }
        label("Файлы: module/npc/models/<имя>.bbmodel", x, y, Ui.OFF);
    }

    static final String[][] KINDS = {{"msg:", "сообщ.", "+ сообщение"}, {"cmd:", "команда", "+ команда"}, {"console:", "консоль", "+ консоль"}};
    static final int[] KIND_COLORS = {0x7FD67F, 0x9FB4FF, 0xFFB060};

    List<String> actions() {
        return Holo.strings(npc.get("actions"));
    }

    void tabActions(int x, int y, int iw, int H) throws Exception {
        final List<String> al = actions();
        label("По ПКМ, по порядку ({player} — ник):", x, y, Ui.DIM);
        y += 12;
        int rows = Math.max(3, Math.min(MAX_ACTIONS, (H - y - 74) / 16));
        actScroll = Math.max(0, Math.min(actScroll, Math.max(0, al.size() - rows)));
        if (al.isEmpty()) {
            Ui.flat();
            Ui.well(x, y, iw, 14);
            label("Действий нет — клик по НПС ничего не делает", x + 3, y + 3, Ui.OFF);
            y += 16;
        }
        for (int i = actScroll; i < al.size() && i < actScroll + rows; i++) {
            final int k = i;
            String a = al.get(i);
            int kind = -1;
            for (int j = 0; j < KINDS.length; j++) if (a.startsWith(KINDS[j][0])) kind = j;
            Ui.flat();
            Ui.well(x, y, iw - 16, 14);
            String tag = kind < 0 ? "?" : KINDS[kind][1];
            label(tag, x + 3, y + 3, kind < 0 ? 0xFF5555 : KIND_COLORS[kind]);
            String body = kind < 0 ? a : a.substring(KINDS[kind][0].length()).trim();
            label(Ui.fit(fr, body, iw - 16 - 52), x + 50, y + 3, 0xD5DAE6);
            btn(x + iw - 14, y, 14, 14, "×", Ui.B_DANGER, new Runnable() {
                public void run() {
                    List<String> l = actions();
                    if (k < l.size()) l.remove(k);
                    npc.add("actions", arr(l));
                    changed();
                }
            });
            y += 16;
        }
        if (al.size() > rows) {
            label("… ещё " + (al.size() - rows) + " (колесо — прокрутка)", x, y, Ui.OFF);
            y += 12;
        }
        y += 4;
        label("Новое действие (" + al.size() + "/" + MAX_ACTIONS + "):", x, y, Ui.DIM);
        y += 11;
        field(act, "act", "текст или команда без /", x, y, iw);
        y += 17;
        int bw = (iw - 4) / 3;
        for (int j = 0; j < KINDS.length; j++) {
            final String pre = KINDS[j][0];
            boolean can = al.size() < MAX_ACTIONS;
            btn(x + j * (bw + 2), y, bw, 14, KINDS[j][2], !can ? Ui.B_OFF : j == 0 ? Ui.B_PRIMARY : Ui.B_NORMAL, new Runnable() {
                public void run() {
                    addAction(pre);
                }
            });
        }
        y += 18;
        label("cmd — от игрока, console — от сервера", x, y, Ui.OFF);
    }

    void addAction(String pre) {
        String t = act.s.trim();
        if (t.startsWith("/")) t = t.substring(1);
        if (t.isEmpty()) {
            msg = "Сначала впиши текст действия";
            msgAt = System.currentTimeMillis();
            focus = "act";
            return;
        }
        List<String> l = actions();
        if (l.size() >= MAX_ACTIONS) return;
        l.add(pre + t);
        npc.add("actions", arr(l));
        act.set("");
        focus = "act";
        changed();
    }

    // ---------- ввод ----------

    public void click(int pmx, int pmy, int btn) {
        mx = pmx / sc;
        my = pmy / sc;
        if (mx < PX) return; // мимо панели — мир
        for (int i = hits.size() - 1; i >= 0; i--) {
            HoloEditor.Hit h = hits.get(i);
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
        if (dragKey == null || npc == null || slW <= 0) return;
        float f = Math.max(0, Math.min(1, (pmx / (float) sc - slX) / slW));
        float v = Math.round((0.1f + 3.9f * f) * 20f) / 20f;
        npc.addProperty("model_scale", v);
        changed();
    }

    public void release(int pmx, int pmy) {
        dragKey = null;
    }

    public void wheel(int pmx, int pmy, int d) {
        if (tab == 3) actScroll = Math.max(0, actScroll + (d > 0 ? -1 : 1));
    }

    public void key(char c, int code) {
        if (code == Keyboard.KEY_ESCAPE) {
            Screens.close(this);
            return;
        }
        if (npc == null) return;
        boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
        if (tab == 1 && "nick".equals(focus)) {
            if (nick.key(c, code, ctrl)) applyNick();
            return;
        }
        if (tab == 3 && "act".equals(focus)) {
            if (act.key(c, code, ctrl)) addAction("msg:");
            return;
        }
        if (tab != 0) return;
        focus = "text";
        List<String> l = lines();
        line = Math.max(0, Math.min(line, l.size() - 1));
        String cur = l.get(line);
        col = Math.max(0, Math.min(col, cur.length()));
        if (ctrl && code == Keyboard.KEY_V) {
            String clip = org.lwjgl.Sys.getClipboard();
            if (clip != null) {
                String[] parts = clip.replace("\r", "").split("\n", -1);
                String tail = cur.substring(col);
                l.set(line, cut(cur.substring(0, col) + parts[0]));
                int last = line, dropped = 0;
                for (int k = 1; k < parts.length; k++) {
                    if (l.size() >= MAX_LINES) {
                        dropped++;
                        continue;
                    }
                    l.add(++last, cut(parts[k]));
                }
                line = last; // хвост строки — после последней реально вставленной
                col = l.get(line).length();
                if (col + tail.length() > MAX_LINE) dropped++;
                l.set(line, cut(l.get(line) + tail));
                setLines(l);
                if (dropped > 0) status("Не влезло: до " + MAX_LINES + " строк по " + MAX_LINE + " символов");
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
            case Keyboard.KEY_NUMPADENTER:
                if (l.size() >= MAX_LINES) return;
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
                    if (prev.length() + cur.length() > MAX_LINE) { // склейка не влезет — не режем текст молча
                        status("Строки не склеить: вместе длиннее " + MAX_LINE + " символов");
                        return;
                    }
                    l.set(line - 1, prev + cur);
                    l.remove(line);
                    line--;
                    col = Math.min(prev.length(), l.get(line).length());
                } else return;
                setLines(l);
                return;
            case Keyboard.KEY_DELETE:
                if (col < cur.length()) l.set(line, cur.substring(0, col) + cur.substring(col + 1));
                else if (line + 1 < l.size()) {
                    if (cur.length() + l.get(line + 1).length() > MAX_LINE) {
                        status("Строки не склеить: вместе длиннее " + MAX_LINE + " символов");
                        return;
                    }
                    l.set(line, cur + l.get(line + 1));
                    l.remove(line + 1);
                } else return;
                setLines(l);
                return;
            default:
        }
        if (c >= ' ' && c != 127 && cur.length() < MAX_LINE) {
            l.set(line, cur.substring(0, col) + c + cur.substring(col));
            col++;
            setLines(l);
        }
    }

    /** Строка состояния внизу панели (как ответ сервера {"msg"}). */
    void status(String s) {
        msg = s;
        msgAt = System.currentTimeMillis();
    }

    static String cut(String s) {
        return s.length() > MAX_LINE ? s.substring(0, MAX_LINE) : s;
    }
}
