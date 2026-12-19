package honoka.loader26;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerSkin;
import org.joml.Matrix4d;
import org.joml.Vector3d;

/**
 * Раскраска прячущегося «Хамелеона» — перенос loader Paint.java 1.8.9 (docs/CHAMELEON-MODE.md §2). Сервер: honoka:paint
 * {"op":"open","secs"} — можно красить столько секунд (окно — по Z), {"op":"close"} — нельзя. Клиент → сервер honoka:paintc:
 * 1 — пиксели (u16 n, n × (u16 пиксель, r, g, b)) пачкой не чаще 8 раз в секунду, 2 — снова белый. Сервер рассылает скин
 * всем не чаще 4 раз в секунду; себя видно сразу (liveSkin).
 *
 * Окно: слева модель и развёртка, посередине — мир: свой персонаж лицом к камере (PaintCam), справа краски. Красить можно
 * по модели, по развёртке и по персонажу в мире; пипетка берёт цвет откуда угодно, в том числе из мира.
 * Модель рисуется своим кодом (грани кубов — текстурированные четвёрки Gfx, дальние сначала), а не GL11 1.8.9.
 */
final class Paint implements Win {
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

    // ---------- связь (подменяется в ChamUiCheck) ----------
    static LongSupplier clock = System::currentTimeMillis;
    static Consumer<byte[]> out = b -> Channels.send("paintc", b);

    // ---------- состояние ----------
    static volatile boolean allowed;
    static volatile long until;
    /** холст ARGB; null — ещё не взят из своего скина */
    int[] canvas;
    static int[] base;
    final List<int[]> undo = new ArrayList<>();
    final Map<Integer, Integer> pending = new LinkedHashMap<>();
    long sentAt = Long.MIN_VALUE / 2;
    int color = 0xFF3A8F3A, brush = 1;
    float hue, sat, val;
    String tool = "brush"; // brush | fill | erase | pick
    float yaw = 25, pitch = 15, zoom = 1;
    boolean texDirty = true, skinDirty;
    // окно: w × h — пиксели экрана, sc — пикселей в единице интерфейса; mx, my — в единицах, pxX, pxY — в пикселях
    int w = 1, h = 1, sc = 2, mx, my, pxX, pxY, lastX, lastY;
    /** что тянет мышь: paint | model | orbit | sv | hue; null — ничего */
    String dragging;
    final Object fr = null;
    record Hit(int x, int y, int w, int h, Runnable click) {}
    final List<Hit> hits = new ArrayList<>();
    final List<Integer> recent = new ArrayList<>();
    static final int LW = 148, RW = 156;
    // где модель, развёртка и поле цвета (единицы интерфейса)
    int vx, vy, vw, vh, ux, uy, uk = 2, svX, svY, svW, svH, huY;
    boolean strokeStarted;
    int dragBtn;
    /** ждём снимка экрана, чтобы взять цвет мира в этой точке (в 26.4.1 кадр читается асинхронно) */
    int pickX = -1, pickY;
    long pickAt;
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
        INSTANCE.texDirty = true;
    }

    /** honoka:paint {op: open, secs} / {op: close}. */
    static void onPayload(JsonObject o) {
        String op = Channels.get(o, "op", "");
        if (op.equals("open")) {
            allowed = true;
            until = clock.getAsLong() + Math.max(1, (long) Channels.num(o, "secs", 60)) * 1000L;
            INSTANCE.canvas = null; // новый раунд — с того скина, что прислал сервер (белый)
            INSTANCE.undo.clear();
            INSTANCE.pending.clear();
        } else if (op.equals("close")) {
            INSTANCE.flushNow();
            allowed = false;
            ModuleScreen.closeWin(INSTANCE);
        }
    }

    /** Клавиша Z в игре: снова открыть, пока можно красить. */
    static boolean openByKey() {
        if (!allowed) return false;
        INSTANCE.dragging = null;
        INSTANCE.hexFocus = false;
        if (INSTANCE.tool.equals("pick")) INSTANCE.tool = "brush";
        PaintCam.begin();
        ModuleScreen.open(INSTANCE);
        return true;
    }

    // ---------- себя видно сразу: текстура скина прямо с холста ----------

    static final Identifier TEX_ID = Identifier.parse("honoka:paint/skin");
    static TextureResources tex;
    static long texAt;
    /** старые текстуры закрываем не сразу: кадр, собранный до замены, ещё может их рисовать */
    static final List<Object[]> retired = new ArrayList<>();
    static long frame;

    /** Холст → текстура (и для окна, и для себя в мире): не чаще 20 раз в секунду. */
    void upload() {
        if (Gfx.headless || canvas == null) return;
        frame++;
        for (Iterator<Object[]> it = retired.iterator(); it.hasNext();) {
            Object[] r = it.next();
            if (frame - (Long) r[1] >= 3) {
                ((TextureResources) r[0]).close();
                it.remove();
            }
        }
        long now = clock.getAsLong();
        if (tex != null && (!texDirty || now - texAt < 50)) return;
        try (var img = new NativeImage(S, S, true)) {
            for (int y = 0; y < S; y++) for (int x = 0; x < S; x++) img.setPixel(x, y, canvas[y * S + x]);
            var t = TextureResources.from2dImage(() -> "honoka paint", img, Gfx.sampler(false));
            var mc = Minecraft.getInstance();
            if (tex != null) retired.add(new Object[] {tex, frame});
            tex = t;
            mc.getTextureManager().registerProvider(TEX_ID, new ExternalTextureProvider(t));
            texAt = now;
            texDirty = skinDirty = false;
        } catch (RuntimeException e) {
            Log.often("paint-tex", "[paint] текстура: " + e);
        }
    }

    static TextureSetup texSetup() {
        return tex == null ? null : Gfx.tex(tex, false);
    }

    /** PlayerInfo.getSkin (Panels.skin): свой скин, пока идёт раскраска, — с холста; null — как обычно. */
    static PlayerSkin liveSkin(PlayerInfo info, PlayerSkin was) {
        Paint p = INSTANCE;
        if (!allowed || p.canvas == null || tex == null || info == null) return null;
        String me = Pose.localName();
        if (me == null || !me.equalsIgnoreCase(info.getProfile().name())) return null;
        return PlayerSkin.insecure(new ClientAsset.ResourceTexture(TEX_ID, TEX_ID), was == null ? null : was.cape(), was == null ? null : was.elytra(), was == null ? null : was.model());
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

    /** Холст из своего скина (его прислал сервер, Panels.pngs), иначе — белая заготовка. */
    void ensureCanvas() {
        if (canvas != null) return;
        int[] c = base().clone();
        try {
            String me = Gfx.headless ? null : Pose.localName();
            byte[] png = me == null ? null : Panels.pngs.get(me);
            if (png != null) {
                BufferedImage img = PanelData.decode(png, S);
                if (img.getWidth() == S && img.getHeight() >= S)
                    for (int y = 0; y < S; y++)
                        for (int x = 0; x < S; x++)
                            if (paintable(y * S + x)) c[y * S + x] = img.getRGB(x, y) | 0xFF000000;
            }
        } catch (Exception e) {
            Log.often("paint-own", "[paint] свой скин: " + e);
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
            out.accept(b);
        } catch (RuntimeException e) {
            Log.often("paint-send", "[paint] отправка: " + e);
        }
    }

    /** Правки — пачками не чаще 8 раз в секунду (сервер принимает до 24, PAINT_RATE). */
    void flush() {
        if (pending.isEmpty() || clock.getAsLong() - sentAt < 125) return;
        flushNow();
    }

    /** Пачка: 1, u16 n, n × (u16 пиксель, r, g, b); больше 1000 — несколькими пачками (сервер берёт до 1024). */
    void flushNow() {
        while (!pending.isEmpty()) {
            int n = Math.min(1000, pending.size());
            ByteArrayOutputStream o = new ByteArrayOutputStream(3 + n * 5);
            o.write(1);
            o.write(n >> 8);
            o.write(n);
            Iterator<Map.Entry<Integer, Integer>> it = pending.entrySet().iterator();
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
            sentAt = clock.getAsLong();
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

    // ---------- свой рендер модели (вместо GL11 с глубиной 1.8.9) ----------

    /** Грань на экране: четыре угла, их uv, глубина середины (больше — ближе), оттенок. */
    record Face(float[] xy, float[] uv, double z, int argb) {}

    /** проверка без окна: какие элементы кадра — модель (текстура холста), а не буквы */
    static final Set<Object> MODEL_POLYS = Collections.newSetFromMap(new IdentityHashMap<>());

    /**
     * Грань куба (углы a, b, c, d — по часовой с левого верхнего угла её прямоугольника f на развёртке) через матрицу m
     * (экран x, y; z — к смотрящему). Видна, если её середина ближе середины куба mid (для куба это и есть «лицом к нам»).
     */
    static void face(List<Face> outList, Matrix4d m, double midZ, int[] f, int argb, double... p) {
        float[] xy = new float[8];
        double z = 0;
        Vector3d v = new Vector3d();
        for (int i = 0; i < 4; i++) {
            m.transformPosition(p[3 * i], p[3 * i + 1], p[3 * i + 2], v);
            xy[2 * i] = (float) v.x;
            xy[2 * i + 1] = (float) v.y;
            z += v.z / 4;
        }
        if (z <= midZ + 1e-7) return;
        float u0 = f[0] / 64f, v0 = f[1] / 64f, u1 = (f[0] + f[2]) / 64f, v1 = (f[1] + f[3]) / 64f;
        float[] uv = {u0, v0, u1, v0, u1, v1, u0, v1};
        // обход как у Gfx.image (площадь по шнурку < 0): иначе переставить углы 1 и 3
        double area = 0;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            area += xy[2 * i] * xy[2 * j + 1] - xy[2 * j] * xy[2 * i + 1];
        }
        if (area > 0) {
            swap(xy, 1, 3);
            swap(uv, 1, 3);
        }
        outList.add(new Face(xy, uv, z, argb));
    }

    static void swap(float[] a, int i, int j) {
        for (int k = 0; k < 2; k++) {
            float t = a[2 * i + k];
            a[2 * i + k] = a[2 * j + k];
            a[2 * j + k] = t;
        }
    }

    /** Глубина середины куба (x0..x1 …) через матрицу m. */
    static double mid(Matrix4d m, double x0, double y0, double z0, double x1, double y1, double z1) {
        return m.transformPosition((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2, new Vector3d()).z;
    }

    /** Грани — дальние сначала — одним элементом кадра с текстурой холста. */
    static void emit(List<Face> fs) {
        if (fs.isEmpty()) return;
        fs.sort((a, b) -> Double.compare(a.z, b.z));
        int n = fs.size();
        float[] xy = new float[n * 8], uv = new float[n * 8];
        int[] col = new int[n * 4];
        for (int i = 0; i < n; i++) {
            System.arraycopy(fs.get(i).xy, 0, xy, i * 8, 8);
            System.arraycopy(fs.get(i).uv, 0, uv, i * 8, 8);
            java.util.Arrays.fill(col, i * 4, i * 4 + 4, fs.get(i).argb);
        }
        var g = Gfx.cur;
        if (g.g != null && tex == null) return;
        int before = g.rec.size();
        g.add(net.minecraft.client.gui.GuiPipeline.TEXTURED, texSetup(), xy, uv, col);
        if (g.g == null && g.rec.size() > before) MODEL_POLYS.add(g.rec.get(g.rec.size() - 1));
    }

    /** Матрица модели слева (как glTranslate(cx, cy) · glScale(k, −k, k) · glRotate(pitch, x) · glRotate(yaw, y) · сдвиг к середине). */
    Matrix4d modelMatrix(float cx, float cy, float k) {
        return new Matrix4d().translate(cx, cy, 0).scale(k, -k, k).rotateX(Math.toRadians(pitch)).rotateY(Math.toRadians(yaw)).translate(0, -PIVOT, 0);
    }

    /** Модель: кубы с гранями развёртки (вершины — в пикселях модели, y вверх). */
    void drawModel(float cx, float cy, float k) {
        List<Face> fs = modelFaces(modelMatrix(cx, cy, k));
        Gfx.cur.clipPx(vx * sc, vy * sc, (vx + vw) * sc, (vy + vh) * sc); // не вылезать на мир посередине
        emit(fs);
        Gfx.cur.unclip();
    }

    /** Видимые грани модели через матрицу m (ChamUiCheck сверяет их с pick). */
    static List<Face> modelFaces(Matrix4d m) {
        List<Face> fs = new ArrayList<>();
        for (int[] b : BOX) {
            double x0 = b[5], y0 = b[6], z0 = b[7], x1 = x0 + b[2], y1 = y0 + b[3], z1 = z0 + b[4];
            int[][] f = faces(b);
            double mz = mid(m, x0, y0, z0, x1, y1, z1);
            int c = 0xFFFFFFFF;
            face(fs, m, mz, f[3], c, x0, y1, z1, x1, y1, z1, x1, y0, z1, x0, y0, z1); // перед (+z)
            face(fs, m, mz, f[5], c, x1, y1, z0, x0, y1, z0, x0, y0, z0, x1, y0, z0); // зад (−z): зеркально
            face(fs, m, mz, f[2], c, x0, y1, z0, x0, y1, z1, x0, y0, z1, x0, y0, z0); // правая (−x): от зада к переду
            face(fs, m, mz, f[4], c, x1, y1, z1, x1, y1, z0, x1, y0, z0, x1, y0, z1); // левая (+x): от переда к заду
            face(fs, m, mz, f[0], c, x0, y1, z0, x1, y1, z0, x1, y1, z1, x0, y1, z1); // верх
            face(fs, m, mz, f[1], c, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1); // низ: как ModelBox игры
        }
        return fs;
    }

    /** Углы кубов частей в их собственных координатах (ModelPlayer, пиксели, y вниз). */
    static final int[][] CORNER = {{-4, -8, -4}, {-4, 0, -2}, {-3, -2, -2}, {-1, -2, -2}, {-2, 0, -2}, {-2, 0, -2}};

    /** Игрок в позе (Pose.figure 1.8.9): cx, cy — ноги (единицы интерфейса), k — единиц в блоке роста. */
    static void figure(double cx, double cy, double k, int pose) {
        Matrix4d base = new Matrix4d().translate(cx, cy, 0).scale(k).rotateX(Math.toRadians(-22)).rotateY(Math.toRadians(180 + (pose == 3 ? 65 : 28)));
        float[] b0 = Pose.BODY[pose];
        if (b0 != null) {
            base.translate(b0[0], b0[1], b0[2]).rotateX(Math.toRadians(b0[3]));
            if (pose == Pose.CURL) base.scale(1.8, 1.2, 1.2); // брусок 8×12×12 → куб
        }
        base.scale(0.9375).translate(0, -1.5078125, 0).scale(0.0625);
        float[][] at = Pose.place(pose, false);
        List<Face> fs = new ArrayList<>();
        for (int i = pose == Pose.CURL ? 1 : 0; i < 6; i++) { // у калачика голова внутри
            float[] a = Pose.ANGLES[pose][i];
            Matrix4d m = new Matrix4d(base).translate(at[i][0], at[i][1], at[i][2]).rotateZ(a[2]).rotateY(a[1]).rotateX(a[0]);
            int[] b = BOX[i], c = CORNER[i];
            int[][] f = faces(b);
            double x0 = c[0], y0 = c[1], z0 = c[2], x1 = x0 + b[2], y1 = y0 + b[3], z1 = z0 + b[4];
            double mz = mid(m, x0, y0, z0, x1, y1, z1);
            face(fs, m, mz, f[3], 0xFFD9D9D9, x0, y0, z0, x1, y0, z0, x1, y1, z0, x0, y1, z0);
            face(fs, m, mz, f[5], 0xFFD9D9D9, x1, y0, z1, x0, y0, z1, x0, y1, z1, x1, y1, z1);
            face(fs, m, mz, f[2], 0xFFA6A6A6, x0, y0, z1, x0, y0, z0, x0, y1, z0, x0, y1, z1);
            face(fs, m, mz, f[4], 0xFFA6A6A6, x1, y0, z0, x1, y0, z1, x1, y1, z1, x1, y1, z0);
            face(fs, m, mz, f[0], 0xFFFFFFFF, x0, y0, z1, x1, y0, z1, x1, y0, z0, x0, y0, z0);
            face(fs, m, mz, f[1], 0xFF808080, x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0);
        }
        emit(fs);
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

    @Override public String id() {
        return "paint";
    }

    /** Мир посередине виден как есть (без затемнения окон). */
    @Override public boolean dims() {
        return false;
    }

    @Override public void size(int w, int h) {
        this.w = w;
        this.h = h;
        sc = Ui.windowScale(h);
        while (sc > 1 && w / sc < LW + RW + 150) sc--; // узкое окно: посередине должно остаться место для себя
    }

    @Override public void close() {
        flushNow();
        dragging = null;
        PaintCam.end();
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

    /**
     * Цвет в точке экрана: модель и развёртка — с холста, свой персонаж — с холста, мир — со снимка кадра без света;
     * −1 — панель; −2 — снимок кадра ещё не готов (fresh — нужен снимок не старше клика).
     */
    int colorAt(int x, int y, long fresh) {
        int i = under(x, y);
        if (i >= 0 && paintable(i)) return canvas[i] & 0xFFFFFF;
        if (onPanel(x, y)) return -1;
        int rgb = PaintCam.screen(x, y, w, h, fresh);
        return rgb < 0 ? rgb : PaintCam.unshade(rgb, x, y, w, h);
    }

    boolean onPanel(int x, int y) {
        return x < LW * sc || x >= w - RW * sc;
    }

    // ---------- рисование окна ----------

    boolean hover(int x, int y, int ww, int hh) {
        return mx >= x && mx < x + ww && my >= y && my < y + hh;
    }

    void hit(int x, int y, int ww, int hh, Runnable r) {
        hits.add(new Hit(x, y, ww, hh, r));
    }

    void btn(int x, int y, int ww, int hh, String label, int st, Runnable r) throws Exception {
        Look.button(fr, label, x, y, ww, hh, st, hover(x, y, ww, hh));
        if (st != Ui.B_OFF) hit(x, y, ww, hh, r);
    }

    void toolBtn(int x, int y, int ww, final String t, String label) throws Exception {
        btn(x, y, ww, 14, label, tool.equals(t) ? Ui.B_PRIMARY : Ui.B_NORMAL, () -> tool = t);
    }

    /** Квадратик цвета; клик — выбрать. */
    void swatch(int x, int y, int ww, int hh, final int c) {
        Ui.rect(x, y, ww, hh, c);
        if (c == color || hover(x, y, ww, hh)) Ui.border(x - 1, y - 1, ww + 2, hh + 2, 1, c == color ? 0xFFFFFFFF : 0xFFB0B8C8);
        hit(x, y, ww, hh, () -> choose(c));
    }

    /** Прямоугольник с переливом: цвета углов — левый верхний, правый верхний, правый нижний, левый нижний. */
    static void blend(double x, double y, double ww, double hh, int lt, int rt, int rb, int lb) {
        Gfx.cur.quad(new double[] {x, y, x, y + hh, x + ww, y + hh, x + ww, y}, new int[] {lt, lb, rb, rt});
    }

    @Override public void draw(int pmx, int pmy, float pt) {
        Gfx.push();
        try {
            ensureCanvas();
            flush();
            mx = pmx / sc;
            my = pmy / sc;
            pxX = pmx;
            pxY = pmy;
            int W = w / sc, H = h / sc, RX = W - RW;
            layout(H);
            // пипетка: снимок кадра готов — взять цвет там, где кликнули
            if (pickX >= 0) {
                int c = colorAt(pickX, pickY, pickAt);
                if (c != -2) {
                    pickX = -1;
                    if (c >= 0) {
                        choose(c);
                        remember();
                    }
                }
            }
            sample = tool.equals("pick") ? colorAt(pmx, pmy, 0) : -1;
            if (sample == -2) sample = -1;
            upload();
            Gfx.scale(sc, sc);
            hits.clear();
            left(H);
            right(RX, H);
            middle(W, H, RX);
            if (!Gfx.headless) Toasts.drawList(fr, RX, System.currentTimeMillis());
        } catch (Exception e) {
            Log.often("paint-draw", "[paint] окно: " + e);
        } finally {
            Gfx.pop();
        }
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
        Look.panel(fr, "Ты", 0, 0, LW, H);
        drawModel(vx + vw / 2f, vy + vh / 2f, Math.min(vw / 22f, vh / 40f) * zoom);
        Look.well(ux - 3, uy - 3, S * uk + 6, S * uk + 6, false);
        var g = Gfx.cur;
        int before = g.rec.size();
        if (g.g == null || tex != null) g.image(texSetup(), ux, uy, S * uk, S * uk, 0xFFFFFFFF);
        if (g.g == null && g.rec.size() > before) MODEL_POLYS.add(g.rec.get(g.rec.size() - 1));
        // пиксель под мышью (хоть на модели, хоть на персонаже в мире) — рамкой на развёртке
        int i = under(pxX, pxY);
        if (i >= 0 && paintable(i)) Ui.border(ux + i % S * uk - 1, uy + i / S * uk - 1, uk + 2, uk + 2, 1, 0xFFFF4060);
    }

    /** Справа: инструменты и краски. */
    void right(int RX, int H) throws Exception {
        Look.panel(fr, "Краски", RX, 0, RW, H);
        final int x = RX + 8, iw = RW - 16;
        long left = Math.max(0, until - clock.getAsLong()) / 1000;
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
            btn(x + iw - (4 - b) * 24 + 2, y, 22, 14, b + "", brush == b ? Ui.B_PRIMARY : Ui.B_NORMAL, () -> brush = bb);
        }
        Look.well(svX - 2, svY - 2, svW + 4, svH + 4, false);
        Look.well(svX - 2, huY - 2, svW + 4, 13, false);
        // поле цвета: вправо — насыщеннее, вниз — темнее; под ним полоса оттенков
        int pure = java.awt.Color.HSBtoRGB(hue, 1, 1) | 0xFF000000;
        blend(svX, svY, svW, svH, 0xFFFFFFFF, pure, pure, 0xFFFFFFFF);
        blend(svX, svY, svW, svH, 0x00000000, 0x00000000, 0xFF000000, 0xFF000000);
        for (int k = 0; k < 6; k++) {
            int a = java.awt.Color.HSBtoRGB(k / 6f, 1, 1) | 0xFF000000, b = java.awt.Color.HSBtoRGB((k + 1) / 6f, 1, 1) | 0xFF000000;
            blend(svX + svW * k / 6.0, huY, svW / 6.0, 9, a, b, b, a);
        }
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
        hit(x + 38, y, iw - 38, 14, () -> {
            hexFocus = true;
            hex = "";
        });
        // готовые краски и последние
        y += 18;
        int cell = iw / 16;
        for (int k = 0; k < PALETTE.length; k++) swatch(x + k % 16 * cell, y + k / 16 * cell, cell - 1, cell - 1, PALETTE[k]);
        y += cell * 3 + 3;
        for (int k = 0; k < recent.size(); k++) swatch(x + k * 11, y, 10, 10, recent.get(k));
        y += 14;
        btn(x, y, bw, 14, "Отменить", undo.isEmpty() || !allowed ? Ui.B_OFF : Ui.B_NORMAL, this::undoStep);
        btn(x + bw + 2, y, bw, 14, "Всё белое", allowed ? Ui.B_NORMAL : Ui.B_OFF, this::allWhite);
        btn(x, y + 16, iw, 14, "Готово (Z)", Ui.B_PRIMARY, () -> ModuleScreen.closeWin(Paint.this));
    }

    void allWhite() {
        snapshot();
        canvas = base().clone();
        pending.clear();
        texDirty = skinDirty = true;
        sendRaw(new byte[] {2});
    }

    /** Посередине — мир: подсказка и цвет под пипеткой у мыши. */
    void middle(int W, int H, int RX) throws Exception {
        String t = tool.equals("pick") ? "Кликни по миру — возьму цвет" : "ЛКМ — красить, ПКМ — крутить, колесо — ближе";
        t = Ui.fit(fr, t, RX - LW - 12);
        int tw = Ui.width(fr, t), tx = LW + (RX - LW - tw) / 2;
        Look.box(tx - 9, H - 23, tw + 18, 18, Look.TOP, Look.BOT, Look.EDGE, 0.85);
        Look.text(fr, t, tx, H - 18, Ui.TEXT, 1);
        if (sample < 0) return;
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
        return onPanel(px, py) ? -1 : PaintCam.pickBody(px, py, w, h);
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

    @Override public void click(int px, int py, int btn) {
        mx = px / sc;
        my = py / sc;
        pxX = lastX = px;
        pxY = lastY = py;
        dragging = null;
        dragBtn = btn;
        strokeStarted = false;
        if (btn == 2) { // средняя — пипетка сразу
            pick(px, py);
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
            Hit q = hits.get(i);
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
            pick(px, py);
            return;
        }
        dragging = "paint";
        paintAt(px, py);
    }

    /** Пипетка: цвет возьмём, когда будет снимок кадра после клика. */
    void pick(int px, int py) {
        pickX = px;
        pickY = py;
        pickAt = clock.getAsLong();
        PaintCam.request();
    }

    /** В 26.4.1 движения с зажатой кнопкой приходят событиями (ModuleScreen.mouseDragged) — тянем сразу. */
    @Override public void drag(int px, int py) {
        dragTo(px, py);
    }

    void dragTo(int px, int py) {
        int dx = px - lastX, dy = py - lastY;
        mx = px / sc;
        my = py / sc;
        pxX = px;
        pxY = py;
        if (dragging == null || dx == 0 && dy == 0) return;
        if (dragging.equals("orbit")) {
            PaintCam.yaw += dx * 0.4f;
            PaintCam.pitch = Math.max(-85, Math.min(85, PaintCam.pitch + dy * 0.4f));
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

    @Override public void release(int px, int py) {
        dragTo(px, py);
        dragging = null;
        strokeStarted = false;
    }

    @Override public void wheel(int px, int py, int d) {
        if (px < LW * sc) zoom = Math.max(0.5f, Math.min(4f, zoom * (d > 0 ? 1.15f : 1 / 1.15f)));
        else if (!onPanel(px, py)) PaintCam.dist = Math.max(0.3, Math.min(5, PaintCam.dist * (d > 0 ? 1 / 1.15 : 1.15)));
    }

    /** Win.key (коды LWJGL 2) — не используется: клавиши раскраске идут напрямую ({@link #key26}, {@link #typed}). */
    @Override public void key(char c, int code) {
        if (code == 1) ModuleScreen.closeWin(this);
    }

    /** Клавиша (скан-код SDL, InputConstants.KEY_*: 26.4.1 — SDL3, не GLFW) из ModuleScreen.keyPressed; ctrl — зажат Ctrl. */
    void key26(int key, boolean ctrl) {
        if (key == InputConstants.KEY_ESCAPE || key == InputConstants.KEY_Z && !ctrl) { // Esc, Z
            ModuleScreen.closeWin(this);
            return;
        }
        if (ctrl && key == InputConstants.KEY_Z) {
            undoStep();
            return;
        }
        if (hexFocus) {
            if (ctrl && key == InputConstants.KEY_V) { // Ctrl+V
                String clip = Gfx.headless ? null : Minecraft.getInstance().keyboardHandler.getClipboard();
                if (clip != null) hex = hexOnly(clip);
            } else if (key == InputConstants.KEY_BACKSPACE) {
                if (!hex.isEmpty()) hex = hex.substring(0, hex.length() - 1);
            } else if (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_NUMPADENTER) { // Enter
                hexTyped();
                hexFocus = false;
                setColor(color);
                return;
            } else return; // буквы — в typed
            if (hex.length() == 6) hexTyped();
            return;
        }
        if (ctrl) return;
        if (key >= InputConstants.KEY_1 && key <= InputConstants.KEY_3) brush = key - InputConstants.KEY_1 + 1; // 1, 2, 3
        else if (key == InputConstants.KEY_B) tool = "brush";
        else if (key == InputConstants.KEY_F) tool = "fill";
        else if (key == InputConstants.KEY_E) tool = "erase";
        else if (key == InputConstants.KEY_I) tool = "pick";
    }

    /** Набранный знак (ModuleScreen.charTyped): только в поле HEX. */
    void typed(char c) {
        if (!hexFocus) return;
        hex = hexOnly(hex + c);
        if (hex.length() == 6) hexTyped();
    }
}
