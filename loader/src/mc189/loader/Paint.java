package mc189.loader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Раскраска прячущегося («Хамелеон», docs/CHAMELEON-MODE.md §2, этап 2). Сервер: MC189|Paint {"op":"open","secs"}
 * — можно красить столько секунд (окно открывается само, потом — клавиша P), {"op":"close"} — нельзя.
 * Клиент → сервер MC189|PaintC: 1 — пиксели (u16 n, n × (u16 пиксель, r, g, b)), 2 — снова белый. Сервер собирает
 * скин и рассылает всем (и нам) не чаще 4 раз в секунду.
 *
 * Окно: слева — 3D-модель игрока (ЛКМ — красить по телу, ПКМ — крутить, колесо — ближе/дальше), справа — развёртка
 * 64×64, инструменты (кисть 1–3, заливка грани, ластик, пипетка, отмена Ctrl+Z), палитра.
 */
final class Paint implements Window {
    static final Charset UTF8 = Charset.forName("UTF-8");
    static final Paint INSTANCE = new Paint();
    static final int S = 64;

    // ---------- развёртка: кубы (u, v, ширина, высота, глубина) и их место в модели (x0, y0, z0 — от ног, в пикселях) ----------
    static final int[][] BOX = {
        // u   v  w   h  d   x0  y0  z0
        {0, 0, 8, 8, 8, -4, 24, -4},      // голова
        {16, 16, 8, 12, 4, -4, 12, -2},   // тело
        {40, 16, 4, 12, 4, -8, 12, -2},   // правая рука (у игрока справа — у смотрящего слева, −x)
        {32, 48, 4, 12, 4, 4, 12, -2},    // левая рука
        {0, 16, 4, 12, 4, -4, 0, -2},     // правая нога
        {16, 48, 4, 12, 4, 0, 0, -2},     // левая нога
    };

    /** Грани куба на развёртке: 0 верх, 1 низ, 2 правая (−x), 3 перед (+z), 4 левая (+x), 5 зад — {x, y, ш, в}. */
    static int[][] faces(int[] b) {
        int u = b[0], v = b[1], w = b[2], h = b[3], d = b[4];
        return new int[][] {{u + d, v, w, d}, {u + d + w, v, w, d}, {u, v + d, d, h}, {u + d, v + d, w, h}, {u + d + w, v + d, d, h}, {u + 2 * d + w, v + d, w, h}};
    }

    // ---------- состояние ----------
    static volatile boolean allowed;
    static volatile long until;
    /** холст ARGB; null — ещё не взят из своего скина */
    int[] canvas;
    static int[] base;
    final List<int[]> undo = new ArrayList<int[]>();
    final Map<Integer, Integer> pending = new LinkedHashMap<Integer, Integer>();
    long sentAt;
    int color = 0xFF3A8F3A, brush = 1;
    String tool = "brush"; // brush | fill | erase | pick
    float yaw = 25, pitch = 15, zoom = 1;
    int tex = -1;
    boolean texDirty = true;
    // окно
    int w = 1, h = 1, sc = 2, mx, my, btnDown = -1, lastMx, lastMy;
    Object fr;
    final List<HoloEditor.Hit> hits = new ArrayList<HoloEditor.Hit>();
    // где модель и развёртка (координаты интерфейса)
    int vx, vy, vw, vh, ux, uy, uk;
    boolean strokeStarted;

    static void reset() {
        allowed = false;
        INSTANCE.canvas = null;
        INSTANCE.undo.clear();
        INSTANCE.pending.clear();
    }

    static void onPayload(Object handler, byte[] d) {
        try {
            JsonObject o = new JsonParser().parse(new String(d, UTF8)).getAsJsonObject();
            String op = o.has("op") ? o.get("op").getAsString() : "";
            if (op.equals("open")) {
                allowed = true;
                until = System.currentTimeMillis() + Math.max(1, o.has("secs") ? o.get("secs").getAsInt() : 60) * 1000L;
                INSTANCE.canvas = null; // новый раунд — с того скина, что прислал сервер (белый)
                INSTANCE.undo.clear();
                Screens.open(INSTANCE);
            } else if (op.equals("close")) {
                INSTANCE.flushNow();
                allowed = false;
                Screens.close(INSTANCE);
            }
        } catch (Throwable t) {
            System.err.println("[paint] " + t);
        }
    }

    /** Клавиша P в игре (Screens.tick): снова открыть, пока можно красить. */
    static boolean openByKey() {
        if (!allowed || System.currentTimeMillis() > until) return false;
        Screens.open(INSTANCE);
        return true;
    }

    // ---------- холст ----------

    /** Белая заготовка (как на сервере, modules/chameleon/src/paint.rs): маска «что можно красить». */
    static int[] white() {
        int[] c = new int[S * S];
        for (int[] b : BOX)
            for (int[] f : faces(b))
                for (int y = f[1]; y < f[1] + f[3]; y++)
                    for (int x = f[0]; x < f[0] + f[2]; x++) {
                        boolean edge = x == f[0] || y == f[1] || x == f[0] + f[2] - 1 || y == f[1] + f[3] - 1;
                        int v = edge ? 214 : 246;
                        c[y * S + x] = 0xFF000000 | v << 16 | v << 8 | v;
                    }
        c[12 * S + 10] = 0xFFBCBCBC;
        c[12 * S + 13] = 0xFFBCBCBC;
        return c;
    }

    static int[] base() {
        if (base == null) base = white();
        return base;
    }

    static boolean paintable(int i) {
        return i >= 0 && i < S * S && (base()[i] >>> 24) == 0xFF;
    }

    /** Холст из своего скина (его прислал сервер), иначе — белая заготовка. */
    void ensureCanvas() {
        if (canvas != null) return;
        int[] c = base().clone();
        try {
            String me = Scale.local == null ? null : Scale.name(Scale.local);
            Skins.Entry e = me == null ? null : Skins.byName.get(me.toLowerCase(Locale.ROOT));
            if (e != null && e.skin != null) {
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(e.skin));
                if (img != null && img.getWidth() == S && img.getHeight() >= S)
                    for (int y = 0; y < S; y++)
                        for (int x = 0; x < S; x++)
                            if (paintable(y * S + x)) c[y * S + x] = img.getRGB(x, y) | 0xFF000000;
            }
        } catch (Throwable t) {
            System.err.println("[paint] свой скин: " + t);
        }
        canvas = c;
        texDirty = true;
    }

    void snapshot() {
        undo.add(canvas.clone());
        if (undo.size() > 30) undo.remove(0);
    }

    void set(int i, int argb) {
        if (!paintable(i)) return;
        argb |= 0xFF000000;
        if (canvas[i] == argb) return;
        canvas[i] = argb;
        pending.put(i, argb);
        texDirty = true;
    }

    /** Грань развёртки, в которой пиксель (x, y, ш, в) — кисть и заливка не вылезают на соседние грани. */
    static int[] faceOf(int px, int py) {
        for (int[] b : BOX)
            for (int[] f : faces(b))
                if (px >= f[0] && px < f[0] + f[2] && py >= f[1] && py < f[1] + f[3]) return f;
        return null;
    }

    /** Инструмент в пикселе развёртки. */
    void apply(int px, int py) {
        int[] f = faceOf(px, py);
        if (f == null) return;
        if (tool.equals("pick")) {
            color = canvas[py * S + px];
            tool = "brush";
            return;
        }
        if (tool.equals("fill")) {
            for (int y = f[1]; y < f[1] + f[3]; y++)
                for (int x = f[0]; x < f[0] + f[2]; x++) set(y * S + x, color);
            return;
        }
        int r = brush - 1;
        for (int y = py - r; y <= py + r; y++)
            for (int x = px - r; x <= px + r; x++) {
                if (x < f[0] || x >= f[0] + f[2] || y < f[1] || y >= f[1] + f[3]) continue;
                int i = y * S + x;
                set(i, tool.equals("erase") ? base()[i] : color);
            }
    }

    // ---------- связь ----------

    static void sendRaw(byte[] b) {
        try {
            Object hnd = Tall.session == null ? null : Tall.session.get();
            if (hnd != null) Tall.sendBytes(hnd, "MC189|PaintC", b);
        } catch (Throwable t) {
            System.err.println("[paint] отправка: " + t);
        }
    }

    /** Правки — пачками не чаще 8 раз в секунду (сервер принимает до 12). */
    void flush() {
        if (pending.isEmpty() || System.currentTimeMillis() - sentAt < 125) return;
        flushNow();
    }

    void flushNow() {
        while (!pending.isEmpty()) {
            int n = Math.min(1000, pending.size());
            ByteArrayOutputStream o = new ByteArrayOutputStream(3 + n * 5);
            o.write(1);
            o.write(n >> 8);
            o.write(n);
            java.util.Iterator<Map.Entry<Integer, Integer>> it = pending.entrySet().iterator();
            for (int k = 0; k < n; k++) {
                Map.Entry<Integer, Integer> e = it.next();
                int i = e.getKey(), c = e.getValue();
                o.write(i >> 8);
                o.write(i);
                o.write(c >> 16);
                o.write(c >> 8);
                o.write(c);
                it.remove();
            }
            sendRaw(o.toByteArray());
            sentAt = System.currentTimeMillis();
        }
    }

    // ---------- 3D: попадание луча в модель ----------

    /** Модель вращается вокруг этой высоты (середина роста, пиксели от ног). */
    static final double PIVOT = 16;

    /**
     * Пиксель развёртки под точкой экрана (sx, sy — от центра вращения, в пикселях модели, y вверх) при повороте
     * yaw/pitch; -1 — мимо. Модель: (v − PIVOT) → Ry(yaw) → Rx(pitch) → экран; луч с экрана «вглубь» (−z).
     */
    static int pick(double sx, double sy, float yaw, float pitch) {
        double cy = Math.cos(Math.toRadians(-yaw)), syw = Math.sin(Math.toRadians(-yaw));
        double cp = Math.cos(Math.toRadians(-pitch)), sp = Math.sin(Math.toRadians(-pitch));
        // обратный поворот: v = Ry(−yaw) · Rx(−pitch) · s
        double[] o = rot(sx, sy, 1000, cp, sp, cy, syw), d = rot(0, 0, -1, cp, sp, cy, syw);
        o[1] += PIVOT; // сдвиг к ногам — после поворота (в модели)
        double best = Double.MAX_VALUE;
        int hit = -1;
        for (int[] b : BOX) {
            double[] lo = {b[5], b[6], b[7]}, hi = {b[5] + b[2], b[6] + b[3], b[7] + b[4]};
            double t0 = -1e18, t1 = 1e18;
            int axis = -1;
            boolean ok = true;
            for (int a = 0; a < 3 && ok; a++) {
                if (Math.abs(d[a]) < 1e-9) {
                    if (o[a] < lo[a] || o[a] > hi[a]) ok = false;
                    continue;
                }
                double ta = (lo[a] - o[a]) / d[a], tb = (hi[a] - o[a]) / d[a];
                double near = Math.min(ta, tb), far = Math.max(ta, tb);
                if (near > t0) {
                    t0 = near;
                    axis = a;
                }
                t1 = Math.min(t1, far);
                if (t0 > t1) ok = false;
            }
            if (!ok || axis < 0 || t0 < 0 || t0 >= best) continue;
            double px = o[0] + d[0] * t0, py = o[1] + d[1] * t0, pz = o[2] + d[2] * t0;
            int face;
            if (axis == 0) face = d[0] > 0 ? 2 : 4;      // вошёл слева (−x) — правая грань игрока
            else if (axis == 1) face = d[1] > 0 ? 1 : 0; // снизу — низ, сверху — верх
            else face = d[2] > 0 ? 5 : 3;                // сзади — зад, спереди — перед
            int[] f = faces(b)[face];
            double lx = px - b[5], ly = py - b[6], lz = pz - b[7]; // внутри куба 0..w, 0..h, 0..d
            int w = b[2], hh = b[3], dd = b[4];
            double tx, ty;
            switch (face) {
                case 0: tx = lx; ty = lz; break;                 // верх: к переду — вниз по развёртке
                case 1: tx = lx; ty = lz; break;                 // низ
                case 2: tx = lz; ty = hh - ly; break;            // правая (−x): к переду — вправо
                case 3: tx = lx; ty = hh - ly; break;            // перед
                case 4: tx = dd - lz; ty = hh - ly; break;       // левая (+x): к переду — влево
                default: tx = w - lx; ty = hh - ly; break;       // зад — зеркально
            }
            int ix = Math.max(0, Math.min(f[2] - 1, (int) Math.floor(tx)));
            int iy = Math.max(0, Math.min(f[3] - 1, (int) Math.floor(ty)));
            best = t0;
            hit = (f[1] + iy) * S + f[0] + ix;
        }
        return hit;
    }

    static double[] rot(double x, double y, double z, double cp, double sp, double cy, double sy) {
        // Rx(−pitch)
        double y1 = y * cp - z * sp, z1 = y * sp + z * cp;
        // Ry(−yaw)
        double x2 = x * cy + z1 * sy, z2 = -x * sy + z1 * cy;
        return new double[] {x2, y1, z2};
    }

    // ---------- рисование ----------

    void upload() {
        if (!texDirty && tex >= 0) return;
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, S, S, canvas, 0, S);
        if (tex < 0) tex = GL11.glGenTextures();
        GL11.glPushAttrib(GL11.GL_TEXTURE_BIT); // привязка текстуры — как была (кэш состояний игры)
        HoloText.uploadInto(tex, img, false);
        GL11.glPopAttrib();
        texDirty = false;
    }

    /** Модель: кубы с гранями развёртки (вершины — в пикселях модели, y вверх). */
    void drawModel(float cx, float cy, float k) {
        // всё состояние GL — как было (кэш состояний игры, иначе текст дальше рисуется не той текстурой)
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        // своя глубина: x и y — как у интерфейса, z от −2500 до 2500 (у игры 1000..3000, у проверки −1..1)
        java.nio.FloatBuffer pm = org.lwjgl.BufferUtils.createFloatBuffer(16);
        GL11.glGetFloat(GL11.GL_PROJECTION_MATRIX, pm);
        pm.put(10, -1f / 2500f);
        pm.put(14, 0f);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadMatrix(pm);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glTranslatef(cx, cy, 300);
        GL11.glScalef(k, -k, k);
        GL11.glRotatef(pitch, 1, 0, 0);
        GL11.glRotatef(yaw, 0, 1, 0);
        GL11.glTranslatef(0, (float) -PIVOT, 0);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glColor4f(1, 1, 1, 1);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDepthMask(true);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glBegin(GL11.GL_QUADS);
        for (int[] b : BOX) {
            float x0 = b[5], y0 = b[6], z0 = b[7], x1 = x0 + b[2], y1 = y0 + b[3], z1 = z0 + b[4];
            int[][] f = faces(b);
            // перед (+z): слева направо x0→x1, сверху вниз y1→y0
            quad(f[3], x0, y1, z1, x1, y1, z1, x1, y0, z1, x0, y0, z1);
            // зад (−z): зеркально
            quad(f[5], x1, y1, z0, x0, y1, z0, x0, y0, z0, x1, y0, z0);
            // правая (−x): от зада к переду
            quad(f[2], x0, y1, z0, x0, y1, z1, x0, y0, z1, x0, y0, z0);
            // левая (+x): от переда к заду
            quad(f[4], x1, y1, z1, x1, y1, z0, x1, y0, z0, x1, y0, z1);
            // верх: x слева направо, z от зада (верх развёртки) к переду
            quad(f[0], x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1);
            // низ
            quad(f[1], x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1); // как ModelBox игры: зад — сверху развёртки
        }
        GL11.glEnd();
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopAttrib();
    }

    /** Грань: углы по часовой с левого верхнего угла её прямоугольника на развёртке. */
    static void quad(int[] f, float ax, float ay, float az, float bx, float by, float bz, float cx, float cy, float cz, float dx, float dy, float dz) {
        float u0 = f[0] / 64f, v0 = f[1] / 64f, u1 = (f[0] + f[2]) / 64f, v1 = (f[1] + f[3]) / 64f;
        GL11.glTexCoord2f(u0, v0);
        GL11.glVertex3f(ax, ay, az);
        GL11.glTexCoord2f(u1, v0);
        GL11.glVertex3f(bx, by, bz);
        GL11.glTexCoord2f(u1, v1);
        GL11.glVertex3f(cx, cy, cz);
        GL11.glTexCoord2f(u0, v1);
        GL11.glVertex3f(dx, dy, dz);
    }

    /** 16 цветов шерсти 1.8 (белая … чёрная). */
    static final int[] WOOL = {0xE9ECEC, 0xF07613, 0xBD44B3, 0x3AAFD9, 0xF8C627, 0x70B919, 0xED8DAC, 0x3E4447,
                               0x8E8E86, 0x158991, 0x792AAC, 0x35399D, 0x724728, 0x546D1B, 0xA12722, 0x141519};
    /** Палитра: 16 цветов шерсти × светлее / как есть / темнее. */
    static final int[] PALETTE = new int[48];
    static {
        for (int i = 0; i < 16; i++) {
            int c = WOOL[i];
            PALETTE[i] = 0xFF000000 | mix(c, 0xFFFFFF, 0.35);
            PALETTE[16 + i] = 0xFF000000 | c;
            PALETTE[32 + i] = 0xFF000000 | mix(c, 0x000000, 0.4);
        }
    }

    static int mix(int a, int b, double t) {
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return r << 16 | g << 8 | bl;
    }

    public String id() {
        return "paint";
    }

    public void size(int w, int h) {
        this.w = w;
        this.h = h;
        sc = Ui.windowScale(h);
    }

    public void close() {
        flushNow();
        btnDown = -1;
    }

    boolean hover(int x, int y, int ww, int hh) {
        return mx >= x && mx < x + ww && my >= y && my < y + hh;
    }

    void hit(int x, int y, int ww, int hh, Runnable r) {
        hits.add(new HoloEditor.Hit(x, y, ww, hh, r, null, null));
    }

    void btn(int x, int y, int ww, int hh, String label, int st, Runnable r) throws Exception {
        Ui.flat();
        Ui.button(x, y, ww, hh, st, hover(x, y, ww, hh) && st != Ui.B_OFF);
        String t = Ui.fit(fr, label, ww - 4);
        Ui.text(fr, t, x + (ww - Ui.width(fr, t)) / 2, y + (hh - 8) / 2, Ui.buttonText(st));
        if (st != Ui.B_OFF) hit(x, y, ww, hh, r);
    }

    void toolBtn(int x, int y, int ww, final String t, String label) throws Exception {
        btn(x, y, ww, 14, label, tool.equals(t) ? Ui.B_PRIMARY : Ui.B_NORMAL, new Runnable() {
            public void run() {
                tool = t;
            }
        });
    }

    public void draw(int pmx, int pmy, float pt) {
        try {
            ensureCanvas();
            flush();
            fr = Screens.font();
            GL11.glPushMatrix();
            GL11.glScalef(sc, sc, 1);
            int W = w / sc, H = h / sc;
            mx = pmx / sc;
            my = pmy / sc;
            hits.clear();
            int PW = 214, PX = W - PW;
            // модель — слева, на затемнении
            vx = 0;
            vy = 0;
            vw = PX;
            vh = H;
            Ui.flat();
            Ui.rect(0, 0, PX, H, 0x88101420);
            upload();
            float k = Math.min(vw, vh) / 44f * zoom;
            drawModel(vx + vw / 2f, vy + vh / 2f, k);
            Ui.flat();
            Ui.text(fr, "ЛКМ — красить, ПКМ — крутить, колесо — ближе", 8, H - 12, Ui.DIM);
            // панель
            Ui.panel(PX, 0, PW, H);
            int x = PX + 8, y = 8, iw = PW - 16;
            Ui.header(fr, "Раскраска", x, y, Ui.TEXT);
            btn(PX + PW - 20, 5, 14, 14, "×", Ui.B_NORMAL, new Runnable() {
                public void run() {
                    Screens.close(Paint.this);
                }
            });
            long left = Math.max(0, until - System.currentTimeMillis()) / 1000;
            String time = allowed ? "охотники выйдут через " + left + " с" : "красить сейчас нельзя";
            Ui.text(fr, time, x, y + 14, allowed ? 0xFFD060 : Ui.OFF);
            y += 28;
            // развёртка ×3
            uk = 3;
            ux = x + (iw - S * uk) / 2;
            uy = y;
            Ui.flat();
            Ui.well(ux - 2, uy - 2, S * uk + 4, S * uk + 4);
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL11.glColor4f(1, 1, 1, 1);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glTexCoord2f(0, 0);
            GL11.glVertex2f(ux, uy);
            GL11.glTexCoord2f(0, 1);
            GL11.glVertex2f(ux, uy + S * uk);
            GL11.glTexCoord2f(1, 1);
            GL11.glVertex2f(ux + S * uk, uy + S * uk);
            GL11.glTexCoord2f(1, 0);
            GL11.glVertex2f(ux + S * uk, uy);
            GL11.glEnd();
            GL11.glPopAttrib();
            Ui.flat();
            if (hover(ux, uy, S * uk, S * uk)) {
                int px = (mx - ux) / uk, py = (my - uy) / uk;
                if (paintable(py * S + px)) Ui.border(ux + px * uk - 1, uy + py * uk - 1, uk + 2, uk + 2, 1, 0xFFFFFFFF);
            }
            y += S * uk + 8;
            // инструменты
            int bw = (iw - 6) / 4;
            toolBtn(x, y, bw, "brush", "Кисть");
            toolBtn(x + bw + 2, y, bw, "fill", "Грань");
            toolBtn(x + 2 * (bw + 2), y, bw, "erase", "Ластик");
            toolBtn(x + 3 * (bw + 2), y, bw, "pick", "Пипетка");
            y += 18;
            Ui.text(fr, "Кисть:", x, y + 3, Ui.DIM);
            for (int b = 1; b <= 3; b++) {
                final int bb = b;
                btn(x + 40 + (b - 1) * 22, y, 20, 14, b + "", brush == b ? Ui.B_PRIMARY : Ui.B_NORMAL, new Runnable() {
                    public void run() {
                        brush = bb;
                    }
                });
            }
            btn(x + iw - 84, y, 38, 14, "Назад", undo.isEmpty() ? Ui.B_OFF : Ui.B_NORMAL, new Runnable() {
                public void run() {
                    undoStep();
                }
            });
            btn(x + iw - 44, y, 44, 14, "Белый", allowed ? Ui.B_NORMAL : Ui.B_OFF, new Runnable() {
                public void run() {
                    snapshot();
                    canvas = base().clone();
                    pending.clear();
                    texDirty = true;
                    sendRaw(new byte[] {2});
                }
            });
            y += 18;
            // палитра 16 × 3 и текущий цвет
            int cell = (iw - 22) / 16;
            Ui.flat();
            for (int i = 0; i < PALETTE.length; i++) {
                int cx = x + (i % 16) * cell, cy = y + (i / 16) * cell;
                Ui.rect(cx, cy, cell - 1, cell - 1, PALETTE[i]);
                if (PALETTE[i] == color) Ui.border(cx - 1, cy - 1, cell + 1, cell + 1, 1, 0xFFFFFFFF);
                final int c = PALETTE[i];
                hit(cx, cy, cell - 1, cell - 1, new Runnable() {
                    public void run() {
                        color = c;
                        if (tool.equals("erase") || tool.equals("pick")) tool = "brush";
                    }
                });
            }
            Ui.flat();
            Ui.rect(x + iw - 18, y, 18, cell * 3 - 1, color);
            Ui.border(x + iw - 18, y, 18, cell * 3 - 1, 1, 0xFFFFFFFF);
            y += cell * 3 + 6;
            Ui.text(fr, "P — снова открыть, Ctrl+Z — отменить", x, Math.min(y, H - 12), Ui.DIM);
            GL11.glPopMatrix();
        } catch (Throwable t) {
            GL11.glPopMatrix();
            System.err.println("[paint] окно: " + t);
        }
    }

    void undoStep() {
        if (undo.isEmpty()) return;
        int[] prev = undo.remove(undo.size() - 1);
        for (int i = 0; i < S * S; i++) if (prev[i] != canvas[i]) set(i, prev[i]);
        canvas = prev;
        texDirty = true;
    }

    /** Пиксель под мышью: на развёртке или на модели; -1 — мимо. */
    int under(int x, int y) {
        if (x >= ux && x < ux + S * uk && y >= uy && y < uy + S * uk) return ((y - uy) / uk) * S + (x - ux) / uk;
        if (x >= vx && x < vx + vw && y >= vy && y < vy + vh) {
            float k = Math.min(vw, vh) / 44f * zoom;
            return pick((x - (vx + vw / 2.0)) / k, -(y - (vy + vh / 2.0)) / k, yaw, pitch);
        }
        return -1;
    }

    void paintAt(int x, int y) {
        if (!allowed || canvas == null) return;
        int i = under(x, y);
        if (i < 0 || !paintable(i)) return;
        if (!strokeStarted && !tool.equals("pick")) {
            snapshot();
            strokeStarted = true;
        }
        apply(i % S, i / S);
    }

    public void click(int pmx, int pmy, int btn) {
        mx = pmx / sc;
        my = pmy / sc;
        lastMx = mx;
        lastMy = my;
        for (int i = hits.size() - 1; i >= 0; i--) {
            HoloEditor.Hit hh = hits.get(i);
            if (mx >= hh.x && mx < hh.x + hh.w && my >= hh.y && my < hh.y + hh.h) {
                hh.click.run();
                return;
            }
        }
        btnDown = btn;
        strokeStarted = false;
        if (btn == 0) paintAt(mx, my);
    }

    public void drag(int pmx, int pmy) {
        int x = pmx / sc, y = pmy / sc;
        if (btnDown == 1) {
            yaw += (x - lastMx) * 1.5f;
            pitch = Math.max(-80, Math.min(80, pitch + (y - lastMy) * 1.5f));
        } else if (btnDown == 0 && !tool.equals("fill") && !tool.equals("pick")) {
            paintAt(x, y);
        }
        lastMx = x;
        lastMy = y;
    }

    public void release(int pmx, int pmy) {
        btnDown = -1;
        strokeStarted = false;
    }

    public void wheel(int pmx, int pmy, int d) {
        zoom = Math.max(0.5f, Math.min(2.5f, zoom * (d > 0 ? 1.1f : 1 / 1.1f)));
    }

    public void key(char c, int code) {
        boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
        if (ctrl && code == Keyboard.KEY_Z) undoStep();
        else if (code == Keyboard.KEY_1 || code == Keyboard.KEY_2 || code == Keyboard.KEY_3) brush = code - Keyboard.KEY_1 + 1;
        else if (code == Keyboard.KEY_B) tool = "brush";
        else if (code == Keyboard.KEY_F) tool = "fill";
        else if (code == Keyboard.KEY_E) tool = "erase";
        else if (code == Keyboard.KEY_I) tool = "pick";
        else if (code == Keyboard.KEY_P) Screens.close(this);
    }
}
