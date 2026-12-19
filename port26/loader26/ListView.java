package honoka.loader26;

import java.util.ArrayList;
import java.util.List;

/**
 * Окно-список (docs/UI-V1.md §1–2): рамка с заголовком и крестиком, вкладки, слева список со скроллом и полосой
 * прокрутки (наведённая строка подсвечена, выбранная — синяя), справа подробности выбранной строки (строки «ключ —
 * значение», полоски, слоты, текст с переносом) и кнопки внизу, подсказка внизу окна. Окно по центру экрана:
 * ширина min(760, 90%), высота min(420, 85%) в пикселях интерфейса (масштаб — Ui.windowScale), список ≈ 45%.
 * Клавиши: ↑/↓ (PgUp/PgDn, Home/End) — выбор, Enter — главная кнопка, Tab — следующая вкладка, Esc — закрыть.
 * Колесо над списком двигает выбор, над подробностями (если не влезли) — прокручивает их.
 * Перенос ListWindow + ServerWindow 1.8.9 построчно (навигатора космоса в 26.4.1 нет).
 */
final class ListView implements Win {
    static final int PAD = 8, RH = 24, RG = 2, TAB_H = 15, BTN_H = 16, BTN_GAP = 4, SB = 4, HEAD = 26;

    UiModel m = new UiModel();
    /** Ключ выбранной строки (null — нет). */
    String selKey;
    /** Прокрутка списка и подробностей, пиксели интерфейса. */
    double scroll, dscroll;
    /** Выбор сменился не мышью — при следующей разметке прокрутить к нему. */
    boolean wantVisible = true;
    int w = 1280, h = 720;

    // разметка (пиксели интерфейса) — считает layout()
    int sc, wx, wy, ww, wh, lx, ly, lw, lh, dx, dy, dw, dh, footY;
    /** Высота содержимого подробностей (с прошлого кадра) и видимая высота. */
    int detailH, detailVis;
    /** Тянем ползунок списка: смещение захвата внутри ползунка, −1 — не тянем. */
    double dragGrab = -1;

    // ---------- ServerWindow 1.8.9: выбор → SELECT, кнопка/вкладка → BUTTON, закрытие игроком → CLOSED ----------
    static final int C_OPEN = 1, C_SELECT = 2, C_BUTTON = 3, C_CLOSED = 4;
    /** Закрыто сервером (CLOSE) — CLOSED не слать. */
    boolean silent;

    ListView(UiModel m) {
        setModel(m);
    }

    @Override
    public String id() {
        return m.id;
    }

    void onSelect(String key) {
        send(C_SELECT, m.id, key);
    }

    void onButton(String id, String key) {
        send(C_BUTTON, m.id, id, key);
    }

    void onTab(String id) {
        send(C_BUTTON, m.id, "tab:" + id, selKey == null ? "" : selKey);
    }

    void refresh() {}

    /** H закрывает ангар, K — навыки (той же клавишей, что открыла). */
    boolean extraKey(char c, int code) {
        if (code == 35 && m.id.equals("hangar") || code == 37 && m.id.equals("skills")) { // H, K
            requestClose();
            return true;
        }
        return false;
    }

    void requestClose() {
        ModuleScreen.closeWin(this);
    }

    @Override
    public void close() {
        if (!silent) send(C_CLOSED, m.id);
    }

    /** Последний запрос окна игроком (OPEN/SELECT/BUTTON) и последнее закрытие окна игроком — как в 1.8.9. */
    static volatile String reqId = "", closedId = "";
    static volatile long reqNs, closedNs;
    /** проверка без окна — пакеты сюда */
    static java.util.List<byte[]> sink;

    static void send(int op, String... args) {
        if (op == C_OPEN || op == C_SELECT || op == C_BUTTON) {
            reqId = args.length > 0 && args[0] != null ? args[0] : "";
            reqNs = System.nanoTime();
        } else if (op == C_CLOSED) {
            closedId = args.length > 0 && args[0] != null ? args[0] : "";
            closedNs = System.nanoTime();
        }
        byte[] b = Channels.ui(op, args);
        if (sink != null) sink.add(b);
        else Channels.send("uic", b);
    }

    /** Запоздалый SHOW только что закрытого игроком окна (сервер успел послать до нашего CLOSED) — не открывать. */
    static boolean late(String id) {
        return id.equals(closedId) && System.nanoTime() - closedNs < 3_000_000_000L && !(id.equals(reqId) && reqNs > closedNs);
    }

    /** Новая модель: выбор и прокрутка сохраняются, если выбранный ключ есть в новом списке; иначе — выбор модели. */
    void setModel(UiModel nm) {
        m = nm;
        if (selKey == null || nm.indexOf(selKey) < 0) {
            String ns = nm.selected != null && nm.indexOf(nm.selected) >= 0 ? nm.selected : null;
            if (ns == null ? selKey != null : !ns.equals(selKey)) {
                selKey = ns;
                dscroll = 0;
                wantVisible = true;
            }
        }
    }

    @Override
    public void size(int w, int h) {
        this.w = w;
        this.h = h;
    }

    // ---------- разметка ----------

    void layout() {
        sc = Ui.windowScale(h);
        int gw = w / sc, gh = h / sc;
        ww = Math.min(760, (int) (gw * 0.9));
        wh = Math.min(420, (int) (gh * 0.85));
        wx = (gw - ww) / 2;
        wy = (gh - wh) / 2;
        int top = wy + HEAD + 2;
        if (!m.tabs.isEmpty()) top += TAB_H + 6;
        footY = wy + wh - PAD - Ui.LINE + 2;
        int bottom = footY - 6;
        int inner = ww - 2 * PAD;
        lw = (int) Math.round((inner - 6) * 0.45);
        lx = wx + PAD;
        ly = top;
        lh = bottom - top;
        dx = lx + lw + 6;
        dy = top;
        dw = wx + ww - PAD - dx;
        dh = lh;
        double max = Math.max(0, listTotal() - listVis());
        if (wantVisible) {
            int i = m.indexOf(selKey);
            if (i >= 0) showRow(i);
            wantVisible = false;
        }
        scroll = Math.max(0, Math.min(max, scroll));
        dscroll = Math.max(0, Math.min(Math.max(0, detailH - detailVis), dscroll));
    }

    int listTotal() {
        return Math.max(0, m.items.size() * (RH + RG) - RG);
    }

    int listVis() {
        return lh - 6;
    }

    boolean listOver() {
        return listTotal() > listVis();
    }

    /** Ширина строк списка (без полосы прокрутки). */
    int rowW() {
        return lw - 6 - (listOver() ? SB + 3 : 0);
    }

    void showRow(int i) {
        int top = i * (RH + RG), vis = listVis();
        if (top < scroll) scroll = top;
        if (top + RH > scroll + vis) scroll = top + RH - vis;
    }

    /** Индекс строки под точкой (пиксели интерфейса) или −1. */
    int rowAt(double x, double y) {
        if (x < lx + 3 || x >= lx + 3 + rowW() || y < ly + 3 || y >= ly + lh - 3) return -1;
        double t = y - (ly + 3) + scroll;
        int i = (int) Math.floor(t / (RH + RG));
        if (i < 0 || i >= m.items.size() || t - i * (RH + RG) >= RH) return -1;
        return i;
    }

    int[] closeBox() {
        return new int[] {wx + ww - PAD - 12, wy + 6, 14, 14};
    }

    /** Прямоугольники вкладок {x, y, w, h}. */
    List<int[]> tabRects(Object fr) throws Exception {
        List<int[]> out = new ArrayList<int[]>();
        int x = wx + PAD;
        for (UiModel.Tab t : m.tabs) {
            int tw = Ui.width(fr, t.label) + 16;
            out.add(new int[] {x, wy + HEAD + 2, tw, TAB_H});
            x += tw + 3;
        }
        return out;
    }

    /** Прямоугольники кнопок {x, y, w, h}: в ряд поровну, не влезли подписи — в 2 ряда, потом по одной. */
    List<int[]> buttonRects(Object fr) throws Exception {
        List<int[]> out = new ArrayList<int[]>();
        int n = m.buttons.size();
        if (n == 0) return out;
        int avail = dw - 16, maxT = 0;
        for (UiModel.Button b : m.buttons) maxT = Math.max(maxT, Ui.width(fr, b.label));
        int per = n;
        while (per > 1 && (avail - (per - 1) * BTN_GAP) / per < maxT + 14) per = per == n && n > 2 ? (n + 1) / 2 : per - 1;
        int rows = (n + per - 1) / per;
        int y = dy + dh - 8 - rows * BTN_H - (rows - 1) * BTN_GAP;
        for (int r = 0; r < rows; r++) {
            int cnt = Math.min(per, n - r * per);
            int bw = (avail - (cnt - 1) * BTN_GAP) / cnt;
            int x = dx + 8;
            for (int k = 0; k < cnt; k++) {
                int wk = k == cnt - 1 ? dx + 8 + avail - x : bw; // последний добирает остаток
                out.add(new int[] {x, y, wk, BTN_H});
                x += bw + BTN_GAP;
            }
            y += BTN_H + BTN_GAP;
        }
        return out;
    }

    static boolean in(int[] r, double x, double y) {
        return x >= r[0] && x < r[0] + r[2] && y >= r[1] && y < r[1] + r[3];
    }

    // ---------- выбор ----------

    void select(int i, boolean fromMouse) {
        if (i < 0 || i >= m.items.size()) return;
        String k = m.items.get(i).key;
        if (!fromMouse) wantVisible = true;
        if (k.equals(selKey)) return;
        selKey = k;
        dscroll = 0;
        onSelect(k);
    }

    void move(int dir) {
        int n = m.items.size();
        if (n == 0) return;
        int i = m.indexOf(selKey);
        int j = i < 0 ? (dir > 0 ? 0 : n - 1) : Math.max(0, Math.min(n - 1, i + dir));
        if (j != i) select(j, false);
    }

    void nextTab(int dir) {
        int n = m.tabs.size();
        if (n == 0) return;
        int a = 0;
        for (int i = 0; i < n; i++) if (m.tabs.get(i).active) a = i;
        setTab((a + dir + n) % n);
    }

    void setTab(int i) {
        UiModel.Tab t = m.tabs.get(i);
        if (t.active) return;
        for (UiModel.Tab o : m.tabs) o.active = o == t;
        scroll = 0;
        wantVisible = true;
        onTab(t.id);
    }

    /** Главная кнопка (Enter): первая доступная primary. */
    UiModel.Button mainButton() {
        for (UiModel.Button b : m.buttons) if (b.enabled && "primary".equals(b.style)) return b;
        return null;
    }

    void press(UiModel.Button b) {
        if (b == null || !b.enabled) return;
        if (b.id.equals("close")) requestClose();
        else onButton(b.id, selKey == null ? "" : selKey);
    }

    // ---------- ввод ----------

    @Override
    public void click(int mx, int my, int btn) {
        if (btn != 0) return;
        try {
            refresh();
            layout();
            Object fr = null;
            double x = mx / (double) sc, y = my / (double) sc;
            if (in(closeBox(), x, y)) {
                requestClose();
                return;
            }
            List<int[]> tr = tabRects(fr);
            for (int i = 0; i < tr.size(); i++)
                if (in(tr.get(i), x, y)) {
                    setTab(i);
                    return;
                }
            if (listOver() && x >= lx + lw - 3 - SB - 1 && x < lx + lw - 2 && y >= ly + 3 && y < ly + lh - 3) { // полоса прокрутки
                int[] th = thumb();
                if (y >= th[0] && y < th[0] + th[1]) dragGrab = y - th[0];
                else {
                    dragGrab = th[1] / 2.0;
                    drag(mx, my);
                }
                return;
            }
            int r = rowAt(x, y);
            if (r >= 0) {
                select(r, true);
                return;
            }
            List<int[]> br = buttonRects(fr);
            for (int i = 0; i < br.size(); i++)
                if (in(br.get(i), x, y)) {
                    press(m.buttons.get(i));
                    return;
                }
        } catch (Throwable t) {
            Log.often("ui-click", "окно " + m.id + ": " + t);
        }
    }

    /** Ползунок списка: {y, высота}. */
    int[] thumb() {
        int th = ly + 3, hh = lh - 6;
        int tot = listTotal(), vis = listVis();
        int len = Math.max(10, (int) Math.round(hh * vis / (double) Math.max(1, tot)));
        int y = th + (int) Math.round((hh - len) * (tot > vis ? scroll / (tot - vis) : 0));
        return new int[] {y, len};
    }

    @Override
    public void drag(int mx, int my) {
        if (dragGrab < 0) return;
        layout();
        double y = my / (double) sc;
        int hh = lh - 6, tot = listTotal(), vis = listVis();
        int len = thumb()[1];
        if (hh - len <= 0) return;
        double k = (y - dragGrab - (ly + 3)) / (hh - len);
        scroll = Math.max(0, Math.min(1, k)) * (tot - vis);
    }

    @Override
    public void release(int mx, int my) {
        dragGrab = -1;
    }

    @Override
    public void wheel(int mx, int my, int d) {
        if (d == 0) return;
        refresh();
        layout();
        double x = mx / (double) sc;
        if (x >= dx && detailH > detailVis) { // подробности не влезли — прокрутить их
            dscroll = Math.max(0, Math.min(detailH - detailVis, dscroll - Integer.signum(d) * (Ui.LINE + 3) * 2));
            return;
        }
        move(d > 0 ? -1 : 1);
    }

    @Override
    public void key(char c, int code) {
        refresh();
        if (extraKey(c, code)) return;
        switch (code) {
            case 1: requestClose(); break;                    // Esc
            case 200: move(-1); break;                        // ↑
            case 208: move(1); break;                         // ↓
            case 201: move(-Math.max(1, listVis() / (RH + RG))); break; // PgUp
            case 209: move(Math.max(1, listVis() / (RH + RG))); break;  // PgDn
            case 199: move(-m.items.size()); break;           // Home
            case 207: move(m.items.size()); break;            // End
            case 28: case 156: press(mainButton()); break;    // Enter
            case 15: nextTab(1); break;                       // Tab
            default: break;
        }
    }

    // ---------- рисование ----------

    /** glScissor 1.8.9 (пиксели окна): x*sc … (x+cw)*sc. */
    void clip(int x, int y, int cw, int ch) {
        Gfx.cur.clipPx(x * sc, y * sc, (x + Math.max(0, cw)) * sc, (y + Math.max(0, ch)) * sc);
    }

    static void unclip() {
        Gfx.cur.unclip();
    }

    @Override
    public void draw(int mx, int my, float pt) {
        try {
            refresh();
            layout();
            Object fr = null;
            double x = mx / (double) sc, y = my / (double) sc;
            Gfx.push();
            Gfx.scale(sc, sc);
            try {
                drawFrame(fr, x, y);
                drawList(fr, x, y);
                drawDetail(fr, x, y);
            } finally {
                unclip();
                Gfx.pop();
            }
        } catch (Throwable t) {
            if (Gfx.headless) throw new IllegalStateException(t);
            Log.often("ui-draw", "окно " + m.id + ": " + t);
        }
    }

    void drawFrame(Object fr, double x, double y) throws Exception {
        Ui.flat();
        Ui.panel(wx, wy, ww, wh);
        // заголовок, подзаголовок, крестик
        int[] cb = closeBox();
        String title = Ui.fitHeader(fr, m.title, ww - 2 * PAD - 30);
        Ui.header(fr, title, wx + PAD + 1, wy + 9, Ui.ACCENT);
        int tx = wx + PAD + 1 + Ui.headerWidth(fr, title) + 10;
        if (!m.subtitle.isEmpty()) Ui.text(fr, Ui.fit(fr, m.subtitle, cb[0] - 8 - tx), tx, wy + 9, Ui.DIM);
        boolean ch = in(cb, x, y);
        Ui.flat();
        Ui.button(cb[0], cb[1], cb[2], cb[3], ch ? Ui.B_DANGER : Ui.B_NORMAL, false);
        Ui.icon(Ui.ICON_CLOSE, cb[0] + 3, cb[1] + 3, ch ? 0xFFFFFFFF : 0xFF000000 | Ui.DIM);
        Ui.rect(wx + PAD, wy + HEAD - 2, ww - 2 * PAD, 1, 0xFF262C3B);
        // вкладки
        List<int[]> tr = tabRects(fr);
        for (int i = 0; i < tr.size(); i++) {
            int[] r = tr.get(i);
            UiModel.Tab t = m.tabs.get(i);
            boolean hv = in(r, x, y);
            Ui.flat();
            Ui.button(r[0], r[1], r[2], r[3], t.active ? Ui.B_PRIMARY : Ui.B_NORMAL, hv && !t.active);
            Ui.text(fr, t.label, r[0] + 8, r[1] + 4, t.active ? Ui.TEXT : hv ? Ui.TEXT : 0xB4BCCE);
        }
        // подсказка
        if (!m.hint.isEmpty()) Ui.text(fr, Ui.fit(fr, m.hint, ww - 2 * PAD - 2), wx + PAD + 1, footY, Ui.DIM);
    }

    void drawList(Object fr, double x, double y) throws Exception {
        Ui.flat();
        Ui.well(lx, ly, lw, lh);
        int n = m.items.size();
        if (n == 0) {
            String e = m.empty.isEmpty() ? "Пусто" : m.empty;
            List<String> ls = Ui.wrap(fr, e, lw - 24);
            int ty = ly + lh / 2 - ls.size() * (Ui.LINE + 1) / 2;
            for (String l : ls) {
                Ui.text(fr, l, lx + (lw - Ui.width(fr, l)) / 2.0, ty, Ui.DIM);
                ty += Ui.LINE + 1;
            }
            return;
        }
        int rw = rowW(), rx = lx + 3, top = ly + 3;
        int hover = dragGrab < 0 ? rowAt(x, y) : -1;
        clip(lx + 1, ly + 1, lw - 2, lh - 2);
        for (int i = 0; i < n; i++) {
            int ry = (int) Math.round(top + i * (RH + RG) - scroll);
            if (ry + RH < ly || ry > ly + lh) continue;
            UiModel.Item it = m.items.get(i);
            boolean sel = it.key.equals(selKey), hv = i == hover;
            Ui.flat();
            if (sel) Ui.item(rx, ry, rw, RH, true);
            else Ui.button(rx, ry, rw, RH, Ui.B_NORMAL, hv);
            // значок в квадратике
            Ui.border(rx + 4, ry + 4, 16, 16, 1, sel ? 0xFF2F47A8 : Ui.OUT);
            Ui.rect(rx + 5, ry + 5, 14, 14, sel ? Ui.SEL_SHADE : 0xFF171B25);
            int ic = it.dim ? Ui.OFF : it.color >= 0 ? it.color : Ui.ACCENT;
            Ui.icon(Ui.iconByName(it.icon), rx + 8, ry + 8, 0xFF000000 | ic);
            int tx = rx + 25, rr = rx + rw - 6;
            int rwid = it.right.isEmpty() ? 0 : Ui.width(fr, it.right);
            int bwid = it.badge == null ? 0 : Ui.headerWidth(fr, it.badge);
            if (rwid > 0) Ui.text(fr, it.right, rr - rwid, ry + 4, sel ? Ui.TEXT : it.dim ? Ui.OFF : 0xD5DAE6);
            Ui.text(fr, Ui.fit(fr, it.title, rr - tx - (rwid > 0 ? rwid + 6 : 0)), tx, ry + 4,
                    it.dim ? (sel ? 0xC9D3FF : Ui.DIM) : Ui.TEXT);
            if (bwid > 0) Ui.header(fr, it.badge, rr - bwid, ry + 15, Ui.ROUTE);
            if (!it.sub.isEmpty())
                Ui.text(fr, Ui.fit(fr, it.sub, rr - tx - (bwid > 0 ? bwid + 6 : 0)), tx, ry + 14, sel ? 0xC9D3FF : it.dim ? Ui.OFF : Ui.DIM);
        }
        unclip();
        if (listOver()) {
            int[] th = thumb();
            int sx = lx + lw - 3 - SB;
            boolean hv = dragGrab >= 0 || x >= sx - 1 && x < sx + SB + 1 && y >= th[0] && y < th[0] + th[1];
            Ui.flat();
            Ui.rect(sx, ly + 3, SB, lh - 6, 0xFF0B0D12);
            Ui.rect(sx, th[0], SB, th[1], hv ? 0xFF6F8BFF : 0xFF4A5470);
            Ui.rect(sx, th[0], SB, 1, hv ? 0xFF9FB4FF : 0xFF5E6A8A);
        }
    }

    void drawDetail(Object fr, double x, double y) throws Exception {
        Ui.flat();
        Ui.well(dx, dy, dw, dh);
        List<int[]> br = buttonRects(fr);
        int cBottom = br.isEmpty() ? dy + dh - 7 : br.get(0)[1] - 9;
        if (!br.isEmpty()) Ui.rect(dx + 8, cBottom + 4, dw - 16, 1, 0xFF262C3B);
        // кнопки
        for (int i = 0; i < br.size(); i++) {
            int[] r = br.get(i);
            UiModel.Button b = m.buttons.get(i);
            int st = !b.enabled ? Ui.B_OFF : Ui.style(b.style);
            boolean hv = b.enabled && in(r, x, y);
            Ui.flat();
            Ui.button(r[0], r[1], r[2], r[3], st, hv);
            Ui.line(fr, b.label, r[0], r[1] + 4, r[2], 0.5, r[2] - 8, 0xFF000000 | (hv && st == Ui.B_NORMAL ? Ui.TEXT : Ui.buttonText(st)), 0);
        }
        UiModel.Detail d = m.detail;
        int cx = dx + 9, cw = dw - 18, top = dy + 8;
        detailVis = cBottom - top;
        if (d == null) {
            String e = m.items.isEmpty() ? "" : "Выбери строку в списке";
            Ui.text(fr, e, dx + (dw - Ui.width(fr, e)) / 2.0, top + detailVis / 2.0 - 4, Ui.OFF);
            detailH = 0;
            return;
        }
        detailH = detailBody(fr, d, cx, top, cw, false);
        boolean over = detailH > detailVis;
        if (over) {
            cw -= SB + 3;
            detailH = detailBody(fr, d, cx, top, cw, false);
        }
        dscroll = Math.max(0, Math.min(Math.max(0, detailH - detailVis), dscroll));
        clip(dx + 1, top - 2, dw - 2, detailVis + 2);
        detailBody(fr, d, cx, top - (int) Math.round(dscroll), cw, true);
        unclip();
        if (over) {
            Ui.flat();
            Ui.scrollbar(dx + dw - 3 - SB, top, SB, detailVis, dscroll, detailVis, detailH, false);
        }
    }

    /** Содержимое подробностей с верха cy шириной cw; draw=false — только высота. Возвращает высоту. */
    int detailBody(Object fr, UiModel.Detail d, int cx, int cy, int cw, boolean draw) throws Exception {
        int start = cy;
        if (draw) Ui.header(fr, Ui.fitHeader(fr, d.title, cw), cx, cy, Ui.ACCENT);
        cy += 8 + 4;
        if (!d.subtitle.isEmpty()) {
            if (draw) Ui.text(fr, Ui.fit(fr, d.subtitle, cw), cx, cy, Ui.DIM);
            cy += Ui.LINE + 1;
        }
        cy += 3;
        if (draw) {
            Ui.flat();
            Ui.rect(cx, cy, cw, 1, 0xFF262C3B);
        }
        cy += 6;
        for (UiModel.Row r : d.rows) {
            if (draw) Ui.kv(fr, r.key, Ui.fit(fr, r.value, cw - Ui.width(fr, r.key) - 10), cx, cy, cw, r.color);
            cy += Ui.LINE + 3;
        }
        if (!d.bars.isEmpty()) {
            if (!d.rows.isEmpty()) cy += 3;
            int lc = 0, vc = 0;
            for (UiModel.Bar b : d.bars) {
                lc = Math.max(lc, Ui.width(fr, b.label));
                vc = Math.max(vc, Ui.width(fr, barValue(b)));
            }
            lc += 8;
            for (UiModel.Bar b : d.bars) {
                if (draw) {
                    Ui.text(fr, b.label, cx, cy, Ui.DIM);
                    String v = barValue(b);
                    Ui.text(fr, v, cx + cw - Ui.width(fr, v), cy, Ui.TEXT);
                    Ui.flat();
                    Ui.bar(cx + lc, cy, cw - lc - vc - 8, 8, b.max > 0 ? b.value / b.max : 0, 0xFF000000 | b.color);
                }
                cy += Ui.LINE + 4;
            }
        }
        if (!d.slots.isEmpty()) {
            cy += 4;
            if (draw) Ui.header(fr, d.slotsTitle, cx, cy, 0x6E7894);
            cy += 8 + 4;
            int cols = cw >= 240 ? 2 : 1, sw = (cw - (cols - 1) * 4) / cols;
            for (int i = 0; i < d.slots.size(); i++) {
                UiModel.Slot s = d.slots.get(i);
                int sx = cx + (i % cols) * (sw + 4), sy = cy + (i / cols) * 17;
                int swk = i % cols == cols - 1 ? cx + cw - sx : sw;
                if (draw) {
                    Ui.flat();
                    Ui.border(sx, sy, swk, 15, 1, Ui.OUT);
                    Ui.rect(sx + 1, sy + 1, swk - 2, 13, s.dim ? 0xFF171B24 : 0xFF1F2433);
                    Ui.rect(sx + 1, sy + 1, swk - 2, 1, s.dim ? 0xFF1E2230 : 0xFF2A3042);
                    Ui.icon(Ui.ICON_MODULE, sx + 4, sy + 4, 0xFF000000 | (s.dim ? Ui.OFF : Ui.ACCENT));
                    int lw = Math.min(Ui.width(fr, s.label), swk / 2 - 14), vw = swk - 16 - lw - 11;
                    Ui.line(fr, s.label, sx + 16, sy + 3, lw, 0, lw, 0xFF000000 | Ui.DIM, 0);
                    Ui.line(fr, s.value, sx + swk - 5 - vw, sy + 3, vw, 1, vw, 0xFF000000 | (s.dim ? Ui.OFF : Ui.TEXT), 0);
                }
            }
            cy += (d.slots.size() + cols - 1) / cols * 17;
        }
        if (!d.text.isEmpty()) {
            cy += 4;
            for (String l : Ui.wrap(fr, d.text, cw)) {
                if (draw) Ui.text(fr, l, cx, cy, 0xD5DAE6);
                cy += Ui.LINE + 1;
            }
        }
        return cy - start;
    }

    static String barValue(UiModel.Bar b) {
        return Math.round(b.value) + "/" + Math.round(b.max);
    }
}
