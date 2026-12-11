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
 * Раскраска прячущегося («Хамелеон», docs/CHAMELEON-MODE.md §2). Сервер: MC189|Paint {"op":"open","secs"} — можно
 * красить столько секунд (окно — по Z), {"op":"close"} — нельзя. Клиент → сервер MC189|PaintC: 1 — пиксели
 * (u16 n, n × (u16 пиксель, r, g, b)), 2 — снова белый. Сервер рассылает скин всем не чаще 4 раз в секунду; себя
 * видно сразу (liveSkin).
 *
 * Окно: слева модель и развёртка, посередине — мир: свой персонаж лицом к камере (Cam), справа краски. Красить можно
 * по модели, по развёртке и по персонажу в мире; пипетка берёт цвет откуда угодно, в том числе из мира.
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
    float hue, sat, val;
    String tool = "brush"; // brush | fill | erase | pick
    float yaw = 25, pitch = 15, zoom = 1;
    int tex = -1;
    boolean texDirty = true, skinDirty;
    // окно: w × h — пиксели экрана, sc — пикселей в единице интерфейса; mx, my — в единицах, pxX, pxY — в пикселях
    int w = 1, h = 1, sc = 2, mx, my, pxX, pxY, lastX, lastY;
    /** что тянет мышь: paint | model | orbit | sv | hue; null — ничего */
    String dragging;
    Object fr;
    final List<HoloEditor.Hit> hits = new ArrayList<HoloEditor.Hit>();
    final List<Integer> recent = new ArrayList<Integer>();
    static final int LW = 148, RW = 156;
    // где модель, развёртка и поле цвета (единицы интерфейса)
    int vx, vy, vw, vh, ux, uy, uk = 2, svX, svY, svW, svH, huY;
    boolean strokeStarted;
    int dragBtn;
    /** ждём кадра, чтобы взять цвет с экрана в этой точке */
    int pickX = -1, pickY;
    /** цвет под пипеткой сейчас; -1 — нет */
    int sample = -1;
    String hex = "";
    boolean hexFocus;

    {
        setColor(color);
    }

    static void reset() {
        allowed = false;
        INSTANCE.canvas = null;
        INSTANCE.undo.clear();
        INSTANCE.pending.clear();
        INSTANCE.sample = INSTANCE.pickX = -1;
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
                INSTANCE.pending.clear();
            } else if (op.equals("close")) {
                INSTANCE.flushNow();
                allowed = false;
                Screens.close(INSTANCE);
            }
        } catch (Throwable t) {
            System.err.println("[paint] " + t);
        }
    }

    /** Клавиша Z в игре (Screens.tick): снова открыть, пока можно красить. */
    static boolean openByKey() {
        if (!allowed) return false;
        INSTANCE.dragging = null;
        INSTANCE.hexFocus = false;
        if (INSTANCE.tool.equals("pick")) INSTANCE.tool = "brush";
        Cam.begin();
        Screens.open(INSTANCE);
        return true;
    }

    // ---------- себя видно сразу: текстура скина прямо с холста ----------

    static Object dyn, dynLoc;

    /** Skins.skin: свой скин, пока идёт раскраска, — с холста; null — как обычно. */
    static Object liveSkin(Skins.Entry e) {
        Paint p = INSTANCE;
        if (!allowed || p.canvas == null || Scale.local == null) return null;
        try {
            String me = Scale.name(Scale.local);
            if (me == null || Skins.byName.get(me) != e) return null;
            if (dynLoc == null) {
                Object tm = Skins.texMgr();
                BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB);
                img.setRGB(0, 0, S, S, p.canvas, 0, S);
                dyn = Skins.kDyn.newInstance(img);
                dynLoc = Skins.mDynLoc.invoke(tm, "mc189_paint", dyn);
                p.skinDirty = false;
            } else if (p.skinDirty) {
                int[] px = (int[]) dyn.getClass().getMethod("e").invoke(dyn); // blz.getTextureData
                System.arraycopy(p.canvas, 0, px, 0, S * S);
                dyn.getClass().getMethod("d").invoke(dyn); // blz.updateDynamicTexture
                p.skinDirty = false;
            }
            return dynLoc;
        } catch (Throwable t) {
            return null;
        }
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
        texDirty = skinDirty = true;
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
        texDirty = skinDirty = true;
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
        double[] best = {Double.MAX_VALUE};
        int hit = -1;
        for (int[] b : BOX) {
            int px = boxPixel(b, new double[] {o[0] - b[5], o[1] - b[6], o[2] - b[7]}, d, best);
            if (px >= 0) hit = px;
        }
        return hit;
    }

    /**
     * Луч o + d·t в куб развёртки b (x 0..ширина слева направо, y 0..высота снизу вверх, z 0..глубина от спины к лицу):
     * пиксель, если куб ближе best[0] (тогда best[0] = t); −1 — мимо или дальше.
     */
    static int boxPixel(int[] b, double[] o, double[] d, double[] best) {
        double t0 = -1e18, t1 = 1e18;
        int axis = -1;
        for (int a = 0; a < 3; a++) {
            double size = b[2 + a];
            if (Math.abs(d[a]) < 1e-12) {
                if (o[a] < 0 || o[a] > size) return -1;
                continue;
            }
            double ta = -o[a] / d[a], tb = (size - o[a]) / d[a];
            if (Math.min(ta, tb) > t0) {
                t0 = Math.min(ta, tb);
                axis = a;
            }
            t1 = Math.min(t1, Math.max(ta, tb));
            if (t0 > t1) return -1;
        }
        if (axis < 0 || t0 < 0 || t0 >= best[0]) return -1;
        double lx = o[0] + d[0] * t0, ly = o[1] + d[1] * t0, lz = o[2] + d[2] * t0;
        int face;
        if (axis == 0) face = d[0] > 0 ? 2 : 4;      // вошёл слева (−x) — правая грань игрока
        else if (axis == 1) face = d[1] > 0 ? 1 : 0; // снизу — низ, сверху — верх
        else face = d[2] > 0 ? 5 : 3;                // сзади — зад, спереди — перед
        int[] f = faces(b)[face];
        int w = b[2], hh = b[3], dd = b[4];
        double tx, ty;
        switch (face) {
            case 0:                                          // верх: к переду — вниз по развёртке
            case 1: tx = lx; ty = lz; break;                 // низ — так же (как ModelBox игры)
            case 2: tx = lz; ty = hh - ly; break;            // правая (−x): к переду — вправо
            case 3: tx = lx; ty = hh - ly; break;            // перед
            case 4: tx = dd - lz; ty = hh - ly; break;       // левая (+x): к переду — влево
            default: tx = w - lx; ty = hh - ly; break;       // зад — зеркально
        }
        best[0] = t0;
        int ix = Math.max(0, Math.min(f[2] - 1, (int) Math.floor(tx)));
        int iy = Math.max(0, Math.min(f[3] - 1, (int) Math.floor(ty)));
        return (f[1] + iy) * S + f[0] + ix;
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
        GL11.glEnable(GL11.GL_SCISSOR_TEST); // не вылезать на мир посередине
        GL11.glScissor(vx * sc, h - (vy + vh) * sc, vw * sc, vh * sc);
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
        while (sc > 1 && w / sc < LW + RW + 150) sc--; // узкое окно: посередине должно остаться место для себя
    }

    public void close() {
        flushNow();
        dragging = null;
        Cam.end();
    }

    // ---------- цвет ----------

    void setColor(int argb) {
        color = argb | 0xFF000000;
        float[] c = java.awt.Color.RGBtoHSB(color >> 16 & 255, color >> 8 & 255, color & 255, null);
        if (c[1] > 0 && c[2] > 0) hue = c[0]; // у серого оттенка нет — оставить прежний
        sat = c[1];
        val = c[2];
        hex = String.format("%06X", color & 0xFFFFFF);
    }

    void setHsv(float h0, float s0, float v0) {
        hue = clamp(h0);
        sat = clamp(s0);
        val = clamp(v0);
        color = java.awt.Color.HSBtoRGB(Math.min(hue, 0.9999f), sat, val) | 0xFF000000;
        hex = String.format("%06X", color & 0xFFFFFF);
        if (tool.equals("erase")) tool = "brush";
    }

    static float clamp(float v) {
        return Math.max(0, Math.min(1, v));
    }

    /** Цвет выбран (палитра, HEX, пипетка): красим им. */
    void choose(int argb) {
        setColor(argb);
        hexFocus = false;
        if (tool.equals("erase") || tool.equals("pick")) tool = "brush";
    }

    /** HEX набран: 6 знаков (или 3 — коротко) — цвет. */
    void hexTyped() {
        String t = hex;
        if (t.length() == 3) t = "" + t.charAt(0) + t.charAt(0) + t.charAt(1) + t.charAt(1) + t.charAt(2) + t.charAt(2);
        if (t.length() != 6) return;
        String keep = hex;
        setColor(Integer.parseInt(t, 16));
        hex = keep;
        if (tool.equals("erase") || tool.equals("pick")) tool = "brush";
    }

    static String hexOnly(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toUpperCase(Locale.ROOT).toCharArray()) if (b.length() < 6 && (c >= '0' && c <= '9' || c >= 'A' && c <= 'F')) b.append(c);
        return b.toString();
    }

    void remember() {
        Integer c = color;
        recent.remove(c);
        recent.add(0, c);
        while (recent.size() > 12) recent.remove(recent.size() - 1);
    }

    /** Цвет в точке экрана: модель и развёртка — с холста, свой персонаж — с холста, мир — с экрана без света; −1 — панель. */
    int colorAt(int x, int y) {
        int i = under(x, y);
        if (i >= 0 && paintable(i)) return canvas[i] & 0xFFFFFF;
        if (onPanel(x, y)) return -1;
        java.nio.ByteBuffer b = org.lwjgl.BufferUtils.createByteBuffer(16);
        GL11.glReadPixels(x, h - 1 - y, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
        int rgb = (b.get(0) & 255) << 16 | (b.get(1) & 255) << 8 | b.get(2) & 255;
        return Cam.unshade(rgb, x, y, w, h);
    }

    boolean onPanel(int x, int y) {
        return x < LW * sc || x >= w - RW * sc;
    }

    // ---------- рисование окна ----------

    boolean hover(int x, int y, int ww, int hh) {
        return mx >= x && mx < x + ww && my >= y && my < y + hh;
    }

    void hit(int x, int y, int ww, int hh, Runnable r) {
        hits.add(new HoloEditor.Hit(x, y, ww, hh, r, null, null));
    }

    void btn(int x, int y, int ww, int hh, String label, int st, Runnable r) throws Exception {
        Look.button(fr, label, x, y, ww, hh, st, hover(x, y, ww, hh));
        if (st != Ui.B_OFF) hit(x, y, ww, hh, r);
    }

    void toolBtn(int x, int y, int ww, final String t, String label) throws Exception {
        btn(x, y, ww, 14, label, tool.equals(t) ? Ui.B_PRIMARY : Ui.B_NORMAL, new Runnable() {
            public void run() {
                tool = t;
            }
        });
    }

    /** Квадратик цвета; клик — выбрать. */
    void swatch(int x, int y, int ww, int hh, final int c) {
        Ui.rect(x, y, ww, hh, c);
        if (c == color || hover(x, y, ww, hh)) Ui.border(x - 1, y - 1, ww + 2, hh + 2, 1, c == color ? 0xFFFFFFFF : 0xFFB0B8C8);
        hit(x, y, ww, hh, new Runnable() {
            public void run() {
                choose(c);
            }
        });
    }

    static void vertex(double x, double y, int argb) {
        GL11.glColor4f((argb >> 16 & 255) / 255f, (argb >> 8 & 255) / 255f, (argb & 255) / 255f, (argb >>> 24) / 255f);
        GL11.glVertex2d(x, y);
    }

    /** Прямоугольник с переливом: цвета углов — левый верхний, правый верхний, правый нижний, левый нижний. */
    static void blend(double x, double y, double ww, double hh, int lt, int rt, int rb, int lb) {
        GL11.glBegin(GL11.GL_QUADS);
        vertex(x, y, lt);
        vertex(x, y + hh, lb);
        vertex(x + ww, y + hh, rb);
        vertex(x + ww, y, rt);
        GL11.glEnd();
    }

    public void draw(int pmx, int pmy, float pt) {
        GL11.glPushMatrix();
        try {
            ensureCanvas();
            // кнопку уже отпустили, а игра скажет об этом только в тике — лишнего не тянуть
            if (dragging != null && !Screens.headless && org.lwjgl.input.Mouse.isButtonDown(dragBtn)) dragTo(pmx, pmy);
            flush();
            mx = pmx / sc;
            my = pmy / sc;
            pxX = pmx;
            pxY = pmy;
            int W = w / sc, H = h / sc, RX = W - RW;
            layout(H);
            // пипетка — до панелей: на экране ещё только мир
            if (pickX >= 0) {
                int c = colorAt(pickX, pickY);
                pickX = -1;
                if (c >= 0) {
                    choose(c);
                    remember();
                }
            }
            sample = tool.equals("pick") ? colorAt(pmx, pmy) : -1;
            fr = Screens.font();
            GL11.glScalef(sc, sc, 1);
            hits.clear();
            left(H);
            right(RX, H);
            middle(W, H, RX);
            if (!Screens.headless) Notices.drawList(fr, RX, System.currentTimeMillis());
        } catch (Throwable t) {
            System.err.println("[paint] окно: " + t);
        }
        GL11.glPopMatrix();
    }

    void layout(int H) {
        vx = 0;
        vy = 24;
        vw = LW;
        uk = 2;
        ux = (LW - S * uk) / 2;
        uy = H - S * uk - 12;
        vh = Math.max(20, uy - 8 - vy);
        svX = w / sc - RW + 8;
        svY = 92;
        svW = RW - 16;
        svH = Math.max(50, Math.min(110, H - 260));
        huY = svY + svH + 4;
    }

    /** Слева: модель и развёртка. */
    void left(int H) throws Exception {
        Ui.flat();
        Look.panel(fr, "Ты", 0, 0, LW, H);
        upload();
        drawModel(vx + vw / 2f, vy + vh / 2f, Math.min(vw / 22f, vh / 40f) * zoom);
        Ui.flat();
        Look.well(ux - 3, uy - 3, S * uk + 6, S * uk + 6, false);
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
        // пиксель под мышью (хоть на модели, хоть на персонаже в мире) — рамкой на развёртке
        int i = under(pxX, pxY);
        Ui.flat();
        if (i >= 0 && paintable(i)) Ui.border(ux + i % S * uk - 1, uy + i / S * uk - 1, uk + 2, uk + 2, 1, 0xFFFF4060);
    }

    /** Справа: инструменты и краски. */
    void right(int RX, int H) throws Exception {
        Ui.flat();
        Look.panel(fr, "Краски", RX, 0, RW, H);
        final int x = RX + 8, iw = RW - 16;
        long left = Math.max(0, until - System.currentTimeMillis()) / 1000;
        Look.center(fr, allowed ? "До конца раунда " + left / 60 + ":" + (left % 60 < 10 ? "0" : "") + left % 60 : "Красить нельзя", RX + RW / 2.0, 23, allowed ? Look.GOLD : Look.DIM, 1);
        int bw = (iw - 2) / 2, y = 35;
        toolBtn(x, y, bw, "brush", "Кисть");
        toolBtn(x + bw + 2, y, bw, "fill", "Заливка");
        y += 16;
        toolBtn(x, y, bw, "erase", "Ластик");
        toolBtn(x + bw + 2, y, bw, "pick", "Пипетка");
        y += 18;
        Look.text(fr, "Размер", x, y + 3, Look.SOFT, 1);
        for (int b = 1; b <= 3; b++) {
            final int bb = b;
            btn(x + iw - (4 - b) * 24 + 2, y, 22, 14, b + "", brush == b ? Ui.B_PRIMARY : Ui.B_NORMAL, new Runnable() {
                public void run() {
                    brush = bb;
                }
            });
        }
        Look.well(svX - 2, svY - 2, svW + 4, svH + 4, false);
        Look.well(svX - 2, huY - 2, svW + 4, 13, false);
        // поле цвета: вправо — насыщеннее, вниз — темнее; под ним полоса оттенков
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        int pure = java.awt.Color.HSBtoRGB(hue, 1, 1) | 0xFF000000;
        blend(svX, svY, svW, svH, 0xFFFFFFFF, pure, pure, 0xFFFFFFFF);
        blend(svX, svY, svW, svH, 0x00000000, 0x00000000, 0xFF000000, 0xFF000000);
        for (int k = 0; k < 6; k++) {
            int a = java.awt.Color.HSBtoRGB(k / 6f, 1, 1) | 0xFF000000, b = java.awt.Color.HSBtoRGB((k + 1) / 6f, 1, 1) | 0xFF000000;
            blend(svX + svW * k / 6.0, huY, svW / 6.0, 9, a, b, b, a);
        }
        GL11.glPopAttrib();
        Ui.flat();
        int px = (int) (svX + sat * (svW - 1)), py = (int) (svY + (1 - val) * (svH - 1));
        Ui.border(px - 3, py - 3, 7, 7, 1, 0xFF000000);
        Ui.border(px - 2, py - 2, 5, 5, 1, 0xFFFFFFFF);
        int hx = (int) (svX + hue * (svW - 1));
        Ui.border(hx - 2, huY - 1, 5, 11, 1, 0xFF000000);
        Ui.border(hx - 1, huY, 3, 9, 1, 0xFFFFFFFF);
        // цвет и HEX
        y = huY + 13;
        Look.shape(x, y, 34, 14, 0xFFFFFFFF, 0xFFB9CCFF);
        Look.shape(x + 1, y + 1, 32, 12, 0xFF000000 | color, 0xFF000000 | color);
        Look.well(x + 38, y, iw - 38, 14, hexFocus);
        boolean blink = hexFocus && System.currentTimeMillis() / 400 % 2 == 0;
        Ui.text(fr, "#" + hex + (blink ? "_" : ""), x + 43, y + 3, hexFocus ? 0xFFFFFF : Ui.TEXT);
        hit(x + 38, y, iw - 38, 14, new Runnable() {
            public void run() {
                hexFocus = true;
                hex = "";
            }
        });
        // готовые краски и последние
        y += 18;
        Ui.flat();
        int cell = iw / 16;
        for (int k = 0; k < PALETTE.length; k++) swatch(x + k % 16 * cell, y + k / 16 * cell, cell - 1, cell - 1, PALETTE[k]);
        y += cell * 3 + 3;
        for (int k = 0; k < recent.size(); k++) swatch(x + k * 11, y, 10, 10, recent.get(k));
        y += 14;
        btn(x, y, bw, 14, "Отменить", undo.isEmpty() || !allowed ? Ui.B_OFF : Ui.B_NORMAL, new Runnable() {
            public void run() {
                undoStep();
            }
        });
        btn(x + bw + 2, y, bw, 14, "Всё белое", allowed ? Ui.B_NORMAL : Ui.B_OFF, new Runnable() {
            public void run() {
                snapshot();
                canvas = base().clone();
                pending.clear();
                texDirty = skinDirty = true;
                sendRaw(new byte[] {2});
            }
        });
        btn(x, y + 16, iw, 14, "Готово (Z)", Ui.B_PRIMARY, new Runnable() {
            public void run() {
                Screens.close(Paint.this);
            }
        });
    }

    /** Посередине — мир: подсказка и цвет под пипеткой у мыши. */
    void middle(int W, int H, int RX) throws Exception {
        String t = tool.equals("pick") ? "Кликни по миру — возьму цвет" : "ЛКМ — красить, ПКМ — крутить, колесо — ближе";
        t = Ui.fit(fr, t, RX - LW - 12);
        int tw = Ui.width(fr, t), tx = LW + (RX - LW - tw) / 2;
        Ui.flat();
        Look.box(tx - 9, H - 23, tw + 18, 18, Look.TOP, Look.BOT, Look.EDGE, 0.85);
        Look.text(fr, t, tx, H - 18, Ui.TEXT, 1);
        if (sample < 0) return;
        Ui.flat();
        Look.box(mx + 8, my + 8, 78, 26, Look.TOP, Look.BOT, Look.EDGE, 0.95);
        Look.shape(mx + 12, my + 12, 18, 18, 0xFFFFFFFF, 0xFFFFFFFF);
        Look.shape(mx + 13, my + 13, 16, 16, 0xFF000000 | sample, 0xFF000000 | sample);
        Look.text(fr, String.format("#%06X", sample), mx + 35, my + 17, 0xFFFFFF, 1);
    }

    void undoStep() {
        if (undo.isEmpty() || !allowed) return;
        int[] prev = undo.remove(undo.size() - 1);
        for (int i = 0; i < S * S; i++) if (prev[i] != canvas[i]) set(i, prev[i]);
        texDirty = skinDirty = true;
    }

    // ---------- мышь ----------

    /** Пиксель развёртки под точкой экрана: на развёртке, на модели слева или на своём персонаже в мире; −1 — мимо. */
    int under(int px, int py) {
        double x = (px + 0.5) / sc, y = (py + 0.5) / sc;
        if (x >= ux && x < ux + S * uk && y >= uy && y < uy + S * uk) return (int) ((y - uy) / uk) * S + (int) ((x - ux) / uk);
        if (x >= vx && x < vx + vw && y >= vy && y < vy + vh) {
            double k = Math.min(vw / 22f, vh / 40f) * zoom;
            return pick((x - (vx + vw / 2.0)) / k, -(y - (vy + vh / 2.0)) / k, yaw, pitch);
        }
        return onPanel(px, py) ? -1 : Cam.pickBody(px, py, w, h);
    }

    void paintAt(int px, int py) {
        if (!allowed || canvas == null) return;
        int i = under(px, py);
        if (i < 0 || !paintable(i)) return;
        if (!strokeStarted) {
            snapshot();
            if (!tool.equals("erase")) remember();
            strokeStarted = true;
        }
        apply(i % S, i / S);
    }

    void dragColor() {
        if (dragging.equals("sv")) setHsv(hue, (mx - svX) / (float) (svW - 1), 1 - (my - svY) / (float) (svH - 1));
        else setHsv((mx - svX) / (float) (svW - 1), sat, val);
    }

    public void click(int px, int py, int btn) {
        mx = px / sc;
        my = py / sc;
        pxX = lastX = px;
        pxY = lastY = py;
        dragging = null;
        dragBtn = btn;
        strokeStarted = false;
        if (btn == 2) { // средняя — пипетка сразу
            pickX = px;
            pickY = py;
            return;
        }
        if (btn == 1) {
            if (!onPanel(px, py)) dragging = "orbit";
            else if (hover(vx, vy, vw, vh)) dragging = "model";
            return;
        }
        if (btn != 0) return;
        hexFocus = false;
        for (int i = hits.size() - 1; i >= 0; i--) {
            HoloEditor.Hit q = hits.get(i);
            if (mx >= q.x && mx < q.x + q.w && my >= q.y && my < q.y + q.h) {
                q.click.run();
                return;
            }
        }
        if (hover(svX, svY, svW, svH)) dragging = "sv";
        else if (hover(svX, huY - 1, svW, 11)) dragging = "hue";
        if (dragging != null) {
            dragColor();
            return;
        }
        if (tool.equals("pick")) {
            pickX = px;
            pickY = py;
            return;
        }
        dragging = "paint";
        paintAt(px, py);
    }

    /** Движения мыши игра отдаёт окнам раз в тик (20 в секунду) — рывками; тянем сами, каждый кадр (draw). */
    public void drag(int px, int py) {}

    void dragTo(int px, int py) {
        int dx = px - lastX, dy = py - lastY;
        mx = px / sc;
        my = py / sc;
        pxX = px;
        pxY = py;
        if (dragging == null || dx == 0 && dy == 0) return;
        if (dragging.equals("orbit")) {
            Cam.yaw += dx * 0.4f;
            Cam.pitch = Math.max(-85, Math.min(85, Cam.pitch + dy * 0.4f));
        } else if (dragging.equals("model")) {
            yaw += dx * 1.5f / sc;
            pitch = Math.max(-85, Math.min(85, pitch + dy * 1.5f / sc));
        } else if (dragging.equals("paint")) {
            // быстро провели — закрасить и всё между точками
            int n = tool.equals("fill") ? 1 : Math.max(1, Math.min(200, Math.max(Math.abs(dx), Math.abs(dy)) / 2));
            for (int k = 1; k <= n; k++) paintAt(lastX + dx * k / n, lastY + dy * k / n);
        } else {
            dragColor();
        }
        lastX = px;
        lastY = py;
    }

    public void release(int px, int py) {
        dragTo(px, py);
        dragging = null;
        strokeStarted = false;
    }

    public void wheel(int px, int py, int d) {
        if (px < LW * sc) zoom = Math.max(0.5f, Math.min(4f, zoom * (d > 0 ? 1.15f : 1 / 1.15f)));
        else if (!onPanel(px, py)) Cam.dist = Math.max(0.3, Math.min(5, Cam.dist * (d > 0 ? 1 / 1.15 : 1.15)));
    }

    public void key(char c, int code) {
        boolean ctrl = Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
        if (code == Keyboard.KEY_ESCAPE || code == Keyboard.KEY_Z && !ctrl) {
            Screens.close(this);
            return;
        }
        if (ctrl && code == Keyboard.KEY_Z) {
            undoStep();
            return;
        }
        if (hexFocus) {
            if (ctrl && code == Keyboard.KEY_V) {
                String clip = org.lwjgl.Sys.getClipboard();
                if (clip != null) hex = hexOnly(clip);
            } else if (code == Keyboard.KEY_BACK) {
                if (!hex.isEmpty()) hex = hex.substring(0, hex.length() - 1);
            } else if (code == Keyboard.KEY_RETURN || code == Keyboard.KEY_NUMPADENTER) {
                hexTyped();
                hexFocus = false;
                setColor(color);
                return;
            } else if (!ctrl) {
                hex = hexOnly(hex + c);
            }
            if (hex.length() == 6) hexTyped();
            return;
        }
        if (ctrl) return;
        if (code == Keyboard.KEY_1 || code == Keyboard.KEY_2 || code == Keyboard.KEY_3) brush = code - Keyboard.KEY_1 + 1;
        else if (code == Keyboard.KEY_B) tool = "brush";
        else if (code == Keyboard.KEY_F) tool = "fill";
        else if (code == Keyboard.KEY_E) tool = "erase";
        else if (code == Keyboard.KEY_I) tool = "pick";
    }
}
