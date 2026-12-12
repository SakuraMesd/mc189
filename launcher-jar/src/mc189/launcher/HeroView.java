package mc189.launcher;

import java.awt.AWTEvent;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.AWTEventListener;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.File;
import java.util.Arrays;

/**
 * 3D-персонаж Minecraft для jar-лаунчера — повтор launcher-tauri/ui/hero3d.js (там WebGL) на Swing без библиотек.
 * Те же кубы частей тела, развёртка скина (64×64 со вторым слоем или старый 64×32), тонкие руки, плащ, камера,
 * свет и анимация покоя — числа взяты из hero3d.js один в один. Рисует свой программный растеризатор:
 * z-буфер, перспективно-правильная текстура с выборкой nearest (пиксели скина без размытия), края — 2×2 (как
 * antialias у WebGL-холста). Фон прозрачный.
 *   home=true  — главная: стоит вполоборота, видно по пояс (холст 130% высоты, низ обрезан, как в style.css),
 *                голова следит за курсором по всему окну, мышью не крутится;
 *   home=false — профиль: во весь рост, медленно вращается, виден плащ.
 * Без своего скина — космонавт Cadance, нарисованный кодом (как defaultSkin() в hero3d.js; файлов Mojang нет).
 */
final class HeroView extends javax.swing.JComponent {
    private static final double D = Math.PI / 180;
    private static final double DIST = 86, FOV = 26 * D, EYE_Y = 16.4, VIEW_H = 2 * DIST * Math.tan(FOV / 2);
    private static final double LOOK_Z = 26; // на таком расстоянии перед лицом «висит» курсор
    private static final double YAW0 = 0.42; // разворот корпуса на главной
    // главная: в style.css .hero { top: 5%; height: 130%; aspect-ratio: 3/4 } — видна верхняя часть холста 95/130
    private static final double HOME_VISIBLE = 95.0 / 130.0, HOME_ASPECT = 3.0 / 4.0;
    private static final int HEAD = 0, BODY = 1, ARM_R = 2, ARM_L = 3, LEG_R = 4, LEG_L = 5, CAPE = 6;

    private final boolean home;
    private final long t0 = System.nanoTime();
    private long lastNs = -1;

    // текстуры (ARGB по строкам)
    private int[] skinPx, capePx;
    private int skinW, skinH, capeW, capeH;
    private boolean slim, old, hasCape;

    // геометрия: по кости — вершины треугольников (x y z u v), нормаль у каждых трёх вершин своя (nx ny nz)
    private float[][] boneVerts = new float[7][], boneNorms = new float[7][];
    private final double[][] pivots = {{0, 24, 0}, {0, 24, 0}, {-5, 22, 0}, {5, 22, 0}, {-2, 12, 0}, {2, 12, 0}, {0, 24, -2.3}};

    // взгляд (единицы модели относительно центра головы): текущий и целевой
    private final double[] look = {0, 0}, lookT = {0, 0};

    // буферы кадра
    private int[] col;
    private int bufW, bufH, dx0, dy0, dx1 = -1, dy1 = -1; // размер буфера и закрашенная в кадре область
    private float[] depth;
    private BufferedImage frame;

    private final javax.swing.Timer timer;
    private final AWTEventListener mouseSpy;

    HeroView(boolean home) {
        this.home = home;
        setOpaque(false);
        setSkin(null, false);
        timer = new javax.swing.Timer(16, new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                if (isShowing() && !paused) repaint();
                else timer.stop();
            }
        });
        timer.setCoalesce(true);
        addHierarchyListener(new HierarchyListener() {
            public void hierarchyChanged(HierarchyEvent e) {
                if ((e.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) == 0) return;
                if (isShowing() && !paused) {
                    lastNs = -1;
                    timer.start();
                } else timer.stop();
            }
        });
        mouseSpy = home ? new AWTEventListener() {
            public void eventDispatched(AWTEvent ev) {
                if (!(ev instanceof MouseEvent) || !isShowing()) return;
                MouseEvent me = (MouseEvent) ev;
                if (me.getID() != MouseEvent.MOUSE_MOVED && me.getID() != MouseEvent.MOUSE_DRAGGED) return;
                // только своё окно (как pointermove на window в hero3d.js)
                if (javax.swing.SwingUtilities.getWindowAncestor(HeroView.this) != javax.swing.SwingUtilities.getWindowAncestor(me.getComponent())
                    && javax.swing.SwingUtilities.getWindowAncestor(HeroView.this) != me.getComponent()) return;
                Point p = me.getLocationOnScreen(), o = getLocationOnScreen();
                pointer(p.x - o.x, p.y - o.y);
            }
        } : null;
    }

    /**
     * Игра идёт — персонаж замирает: он рисуется процессором и даже за окном игры (isShowing() остаётся true) занимал
     * половину ядра Ryzen 5 5600, а на старом MacBook — около целого, отнимая его у игры.
     */
    static volatile boolean paused;

    /** Снять или поставить паузу (поток Swing). */
    void resume() {
        lastNs = -1;
        if (isShowing() && !paused) timer.start();
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (mouseSpy != null) Toolkit.getDefaultToolkit().addAWTEventListener(mouseSpy, AWTEvent.MOUSE_MOTION_EVENT_MASK);
    }

    @Override
    public void removeNotify() {
        if (mouseSpy != null) Toolkit.getDefaultToolkit().removeAWTEventListener(mouseSpy);
        timer.stop();
        super.removeNotify();
    }

    // ---------------------------------------------------------------- открытое API

    /** Скин 64×64 (или старый 64×32; HD-скины кратного размера тоже); null — запасной космонавт. */
    void setSkin(BufferedImage img, boolean isSlim) {
        if (img != null) {
            int w = img.getWidth(), h = img.getHeight();
            if (w < 64 || w % 64 != 0 || (h != w && h * 2 != w)) img = null; // не развёртка Minecraft
        }
        BufferedImage src = img != null ? img : defaultSkin();
        synchronized (this) {
            skinW = src.getWidth();
            skinH = src.getHeight();
            skinPx = src.getRGB(0, 0, skinW, skinH, null, 0, skinW);
            old = skinH * 2 == skinW;
            slim = isSlim && img != null;
            build();
        }
        repaint();
    }

    /** Плащ (развёртка 64×32 или кратная); null — без плаща. */
    void setCape(BufferedImage img) {
        synchronized (this) {
            hasCape = img != null;
            if (img != null) {
                capeW = img.getWidth();
                capeH = img.getHeight();
                capePx = img.getRGB(0, 0, capeW, capeH, null, 0, capeW);
            } else capePx = null;
            build();
        }
        repaint();
    }

    // ---------------------------------------------------------------- геометрия (box() и build() из hero3d.js)

    /**
     * Куб: место (x,y,z), размер (w,h,d), развёртка (u,v) в пикселях 64-сетки, раздув i (второй слой).
     * Перёд смотрит на +Z; правая рука игрока — на −X. mirror — левая конечность старого скина; th — высота сетки
     * развёртки (64 или 32); back — лицевая сторона смотрит назад (плащ).
     */
    private static void box(FloatList out, FloatList nrm, double x, double y, double z, double w, double h, double d,
                            double u, double v, double i, boolean mirror, int th, boolean back) {
        double X0 = x - i, X1 = x + w + i, Y0 = y - i, Y1 = y + h + i, Z0 = z - i, Z1 = z + d + i;
        double[][][] f = {
            {{X0, Y1, Z1}, {X1, Y1, Z1}, {X1, Y0, Z1}, {X0, Y0, Z1}, {0, 0, 1}, {u + d, v + d, w, h}}, // перёд
            {{X1, Y1, Z0}, {X0, Y1, Z0}, {X0, Y0, Z0}, {X1, Y0, Z0}, {0, 0, -1}, {u + 2 * d + w, v + d, w, h}}, // спина
            {{X0, Y1, Z0}, {X0, Y1, Z1}, {X0, Y0, Z1}, {X0, Y0, Z0}, {-1, 0, 0}, {u, v + d, d, h}}, // правый бок
            {{X1, Y1, Z1}, {X1, Y1, Z0}, {X1, Y0, Z0}, {X1, Y0, Z1}, {1, 0, 0}, {u + d + w, v + d, d, h}}, // левый бок
            {{X0, Y1, Z0}, {X1, Y1, Z0}, {X1, Y1, Z1}, {X0, Y1, Z1}, {0, 1, 0}, {u + d, v, w, d}}, // верх
            {{X0, Y0, Z1}, {X1, Y0, Z1}, {X1, Y0, Z0}, {X0, Y0, Z0}, {0, -1, 0}, {u + d + w, v, w, d}}, // низ
        };
        if (mirror) swapUv(f, 2, 3);
        if (back) {
            swapUv(f, 0, 1);
            swapUv(f, 2, 3);
        }
        double e = 0.02; // чуть внутрь тексела: без подтёков с соседней грани
        for (double[][] fc : f) {
            double[] r = fc[5];
            double u0 = r[0] + e, u1 = r[0] + r[2] - e, v0 = r[1] + e, v1 = r[1] + r[3] - e;
            if (mirror) {
                double t = u0;
                u0 = u1;
                u1 = t;
            }
            double[][] q = {{0, u0, v0}, {1, u1, v0}, {2, u1, v1}, {0, u0, v0}, {2, u1, v1}, {3, u0, v1}};
            for (int k = 0; k < 6; k++) {
                double[] p = fc[(int) q[k][0]];
                out.add(p[0], p[1], p[2], q[k][1] / 64, q[k][2] / th);
                if (k % 3 == 0) nrm.add(fc[4][0], fc[4][1], fc[4][2]);
            }
        }
    }

    private static void swapUv(double[][][] f, int a, int b) {
        double[] t = f[a][5];
        f[a][5] = f[b][5];
        f[b][5] = t;
    }

    private void build() {
        float[][] bv = new float[7][], bn = new float[7][];
        int aw = slim && !old ? 3 : 4;
        int th = old ? 32 : 64;
        FloatList v = new FloatList(), n = new FloatList();
        box(v, n, -4, 24, -4, 8, 8, 8, 0, 0, 0, false, th, false);
        box(v, n, -4, 24, -4, 8, 8, 8, 32, 0, 0.5, false, th, false);
        bv[HEAD] = v.take(); bn[HEAD] = n.take();
        if (old) {
            box(v, n, -4, 12, -2, 8, 12, 4, 16, 16, 0, false, 32, false); bv[BODY] = v.take(); bn[BODY] = n.take();
            box(v, n, -8, 12, -2, 4, 12, 4, 40, 16, 0, false, 32, false); bv[ARM_R] = v.take(); bn[ARM_R] = n.take();
            box(v, n, 4, 12, -2, 4, 12, 4, 40, 16, 0, true, 32, false); bv[ARM_L] = v.take(); bn[ARM_L] = n.take();
            box(v, n, -4, 0, -2, 4, 12, 4, 0, 16, 0, false, 32, false); bv[LEG_R] = v.take(); bn[LEG_R] = n.take();
            box(v, n, 0, 0, -2, 4, 12, 4, 0, 16, 0, true, 32, false); bv[LEG_L] = v.take(); bn[LEG_L] = n.take();
        } else {
            box(v, n, -4, 12, -2, 8, 12, 4, 16, 16, 0, false, 64, false);
            box(v, n, -4, 12, -2, 8, 12, 4, 16, 32, 0.26, false, 64, false);
            bv[BODY] = v.take(); bn[BODY] = n.take();
            box(v, n, -4 - aw, 12, -2, aw, 12, 4, 40, 16, 0, false, 64, false);
            box(v, n, -4 - aw, 12, -2, aw, 12, 4, 40, 32, 0.25, false, 64, false);
            bv[ARM_R] = v.take(); bn[ARM_R] = n.take();
            box(v, n, 4, 12, -2, aw, 12, 4, 32, 48, 0, false, 64, false);
            box(v, n, 4, 12, -2, aw, 12, 4, 48, 48, 0.25, false, 64, false);
            bv[ARM_L] = v.take(); bn[ARM_L] = n.take();
            box(v, n, -4, 0, -2, 4, 12, 4, 0, 16, 0, false, 64, false);
            box(v, n, -4, 0, -2, 4, 12, 4, 0, 32, 0.24, false, 64, false);
            bv[LEG_R] = v.take(); bn[LEG_R] = n.take();
            box(v, n, 0, 0, -2, 4, 12, 4, 16, 48, 0, false, 64, false);
            box(v, n, 0, 0, -2, 4, 12, 4, 0, 48, 0.24, false, 64, false);
            bv[LEG_L] = v.take(); bn[LEG_L] = n.take();
        }
        if (hasCape) { // плащ 10×16×1 на спине, висит от плеч, лицевая сторона — назад
            box(v, n, -5, 8, -3.3, 10, 16, 1, 0, 0, 0, false, 32, true);
            bv[CAPE] = v.take(); bn[CAPE] = n.take();
        }
        boneVerts = bv;
        boneNorms = bn;
    }

    /** Простой растущий массив float без упаковки. */
    private static final class FloatList {
        float[] a = new float[256];
        int n;

        void add(double... v) {
            if (n + v.length > a.length) a = Arrays.copyOf(a, Math.max(a.length * 2, n + v.length));
            for (double x : v) a[n++] = (float) x;
        }

        float[] take() {
            float[] r = Arrays.copyOf(a, n);
            n = 0;
            return r;
        }
    }

    // ---------------------------------------------------------------- запасной скин: космонавт Cadance

    private static BufferedImage defaultSkin() {
        BufferedImage c = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = c.createGraphics();
        Color W = new Color(0xe6ecf7), W2 = new Color(0xcfd8ea), B = new Color(0x2a5cff), K = new Color(0x2b3350),
            SK = new Color(0xd9a37c), H = new Color(0x3b2a1e), E = new Color(0x24324f);
        // голова: кожа, волосы сверху/сзади/по бокам, лицо
        fill(g, SK, 0, 0, 32, 16); fill(g, H, 8, 0, 8, 8); fill(g, H, 0, 8, 8, 3); fill(g, H, 16, 8, 8, 3);
        fill(g, H, 24, 8, 8, 8); fill(g, H, 8, 8, 8, 2);
        fill(g, Color.WHITE, 9, 12, 2, 1); fill(g, Color.WHITE, 13, 12, 2, 1); fill(g, E, 10, 12, 1, 1); fill(g, E, 13, 12, 1, 1);
        fill(g, new Color(0xb9805c), 11, 14, 2, 1);
        // шлем (второй слой): сверху, сзади, по бокам; спереди — рамка с открытым забралом
        fill(g, W, 40, 0, 16, 8); fill(g, W, 32, 8, 8, 8); fill(g, W, 48, 8, 16, 8); fill(g, W2, 56, 8, 8, 8);
        fill(g, W, 40, 8, 8, 1); fill(g, W, 40, 15, 8, 1); fill(g, W, 40, 8, 1, 8); fill(g, W, 47, 8, 1, 8);
        fill(g, B, 33, 11, 6, 2); fill(g, B, 49, 11, 6, 2);
        // тело: белый костюм, пояс, эмблема
        fill(g, W, 16, 16, 24, 16); fill(g, W2, 32, 20, 8, 12); fill(g, K, 16, 30, 24, 2);
        fill(g, B, 20, 20, 8, 1); fill(g, B, 23, 23, 2, 2); fill(g, B, 22, 24, 4, 1);
        // руки и ноги (правая и левая одинаковые)
        for (int[] a : new int[][] {{40, 16}, {32, 48}}) {
            int x = a[0], y = a[1];
            fill(g, W, x, y, 16, 16); fill(g, B, x, y + 4, 16, 3); fill(g, W2, x, y + 10, 16, 2); fill(g, K, x, y + 14, 16, 2);
            fill(g, B, x + 4, y, 4, 4);
        }
        for (int[] a : new int[][] {{0, 16}, {16, 48}}) {
            int x = a[0], y = a[1];
            fill(g, W, x, y, 16, 16); fill(g, B, x, y + 9, 16, 2); fill(g, K, x, y + 13, 16, 3); fill(g, W2, x + 4, y, 4, 4);
        }
        g.dispose();
        return c;
    }

    private static void fill(Graphics2D g, Color c, int x, int y, int w, int h) {
        g.setColor(c);
        g.fillRect(x, y, w, h);
    }

    // ---------------------------------------------------------------- холст и курсор

    /** Прямоугольник «холста» hero3d.js внутри компонента (логические пиксели): {left, top, width, height}. */
    private double[] canvasRect(double w, double h) {
        if (!home) return new double[] {0, 0, w, h};
        double ch = Math.min(h / HOME_VISIBLE, w / HOME_ASPECT), cw = ch * HOME_ASPECT;
        return new double[] {(w - cw) / 2, 0, cw, ch};
    }

    /** Курсор в координатах компонента → точка в мире, на которую смотрит голова (формулы hero3d.js). */
    private void pointer(double mx, double my) {
        double[] r = canvasRect(getWidth(), getHeight());
        if (r[3] <= 0) return;
        double k = VIEW_H / r[3]; // единиц модели на пиксель на глубине модели
        double headY = r[1] + r[3] / 2 - (28 - EYE_Y) / k;
        double kc = k * (DIST - LOOK_Z) / DIST; // плоскость курсора ближе к камере
        lookT[0] = (mx - (r[0] + r[2] / 2)) * kc;
        lookT[1] = (headY - my) * kc;
    }

    @Override
    protected void paintComponent(Graphics g0) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        long now = System.nanoTime();
        double dt = lastNs < 0 ? 0 : (now - lastNs) / 1e9;
        lastNs = now;
        step(dt);
        Graphics2D g = (Graphics2D) g0.create();
        double sc = Math.max(1, g.getTransform().getScaleX()); // HiDPI: считаем в пикселях экрана
        int pw = (int) Math.ceil(w * sc), ph = (int) Math.ceil(h * sc);
        BufferedImage img = renderFrame(pw, ph, sc, (now - t0) / 1e9);
        if (img != null) {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(img, 0, 0, w, h, null);
        }
        g.dispose();
        if (isShowing() && !paused && !timer.isRunning()) timer.start();
    }

    /** Плавное слежение: за кадр 1/60 с — доля 0.18, как в hero3d.js. */
    private void step(double dt) {
        double a = 1 - Math.pow(1 - 0.18, Math.min(1, Math.max(0, dt)) * 60);
        for (int i = 0; i < 2; i++) {
            if (Double.isNaN(lookT[i]) || Double.isInfinite(lookT[i])) lookT[i] = 0;
            if (Double.isNaN(look[i]) || Double.isInfinite(look[i])) look[i] = 0;
            look[i] += (lookT[i] - look[i]) * a;
        }
    }

    // ---------------------------------------------------------------- матрицы 4×4 по столбцам (как в hero3d.js)

    private static double[] mul(double[] a, double[] b) {
        double[] o = new double[16];
        for (int c = 0; c < 4; c++)
            for (int r = 0; r < 4; r++)
                o[c * 4 + r] = a[r] * b[c * 4] + a[4 + r] * b[c * 4 + 1] + a[8 + r] * b[c * 4 + 2] + a[12 + r] * b[c * 4 + 3];
        return o;
    }

    private static double[] chain(double[]... m) {
        double[] r = m[0];
        for (int i = 1; i < m.length; i++) r = mul(r, m[i]);
        return r;
    }

    private static double[] tr(double x, double y, double z) {
        return new double[] {1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, x, y, z, 1};
    }

    private static double[] rx(double a) {
        double c = Math.cos(a), s = Math.sin(a);
        return new double[] {1, 0, 0, 0, 0, c, s, 0, 0, -s, c, 0, 0, 0, 0, 1};
    }

    private static double[] ry(double a) {
        double c = Math.cos(a), s = Math.sin(a);
        return new double[] {c, 0, -s, 0, 0, 1, 0, 0, s, 0, c, 0, 0, 0, 0, 1};
    }

    private static double[] rz(double a) {
        double c = Math.cos(a), s = Math.sin(a);
        return new double[] {c, s, 0, 0, -s, c, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1};
    }

    private static double[] persp(double fov, double asp, double n, double f) {
        double t = 1 / Math.tan(fov / 2);
        return new double[] {t / asp, 0, 0, 0, 0, t, 0, 0, 0, 0, (f + n) / (n - f), -1, 0, 0, (2 * f * n) / (n - f), 0};
    }

    private static double clamp(double v, double m) {
        return Math.max(-m, Math.min(m, v));
    }

    // ---------------------------------------------------------------- кадр

    /** Кадр pw×ph пикселей экрана (sc — пикселей экрана на логический) в момент t, прозрачный фон. */
    private synchronized BufferedImage renderFrame(int pw, int ph, double sc, double t) {
        // края сглаживаем 2×2 (как antialias холста WebGL); на HiDPI (≥1.5) пиксели экрана и так мелкие — без него
        final int SS = sc >= 1.5 ? 1 : 2;
        double[] cr = canvasRect(pw / sc, ph / sc);
        double cl = cr[0] * sc * SS, ct = cr[1] * sc * SS, cw = cr[2] * sc * SS, chh = cr[3] * sc * SS;
        int W = pw * SS, H = ph * SS, n = W * H;
        if (cw <= 0 || chh <= 0) return null;
        if (col == null || col.length < n) {
            col = new int[n];
            depth = new float[n];
            Arrays.fill(depth, Float.MAX_VALUE);
            dx0 = 0; dy0 = 0; dx1 = -1; dy1 = -1;
        } else if (W != bufW || H != bufH) { // размер сменился — чистим всё
            Arrays.fill(col, 0, n, 0);
            Arrays.fill(depth, 0, n, Float.MAX_VALUE);
        } else for (int y = dy0; y <= dy1; y++) { // иначе — только то, что закрасили в прошлый раз
            Arrays.fill(col, y * W + dx0, y * W + dx1 + 1, 0);
            Arrays.fill(depth, y * W + dx0, y * W + dx1 + 1, Float.MAX_VALUE);
        }
        bufW = W;
        bufH = H;
        dx0 = W; dy0 = H; dx1 = -1; dy1 = -1;

        double s17 = Math.sin(t * 1.7), s85 = Math.sin(t * 0.85);
        // камера чуть сверху, смотрит на середину роста
        double[] VP = chain(persp(FOV, cw / chh, 1, 400), tr(0, 0, -DIST), rx(7 * D), tr(0, -EYE_Y, 0));
        // корпус: на главной — вполоборота с лёгким покачиванием; в профиле — медленный полный оборот
        double bodyYaw = home ? YAW0 + 2.2 * D * Math.sin(t * 0.45) : t * 0.55;
        double[] root = chain(ry(bodyYaw), rz(0.8 * D * Math.sin(t * 0.6)));
        // голова: на главной — на курсор минус поворот корпуса (шея не дальше 75°); в профиле — осматривается
        double headYaw = home ? clamp(Math.atan2(look[0], LOOK_Z) - bodyYaw, 75 * D) : 9 * D * Math.sin(t * 0.5);
        double headPitch = home ? clamp(Math.atan2(-look[1], LOOK_Z), 50 * D) : 3 * D * Math.sin(t * 0.72 + 1);
        double[] up = tr(0, 0.16 * s17, 0); // «дыхание»
        double[][] pose = {
            chain(up, ry(headYaw), rx(headPitch)),
            up,
            chain(up, rz((-4.5 - 1.6 * s17) * D), rx((3 + 2.6 * s85) * D)),
            chain(up, rz((5.5 + 1.6 * s17) * D), rx((-2 - 2.6 * s85) * D)),
            chain(rz(-2.2 * D), rx(-4 * D)),
            chain(rz(2.6 * D), rx(2 * D)),
            chain(up, rx((9 + 3.5 * Math.sin(t * 1.3)) * D)),
        };
        double lx = -0.45, ly = 0.75, lz = 0.6, ll = Math.sqrt(lx * lx + ly * ly + lz * lz);
        lx /= ll;
        ly /= ll;
        lz /= ll;

        double[] sx = new double[3], sy = new double[3], sz = new double[3], iw = new double[3], su = new double[3], sv = new double[3];
        for (int b = 0; b < 7; b++) {
            float[] vb = boneVerts[b], nb = boneNorms[b];
            if (vb == null) continue;
            boolean cape = b == CAPE;
            int[] tex = cape ? capePx : skinPx;
            int tw = cape ? capeW : skinW, th = cape ? capeH : skinH;
            if (tex == null) continue;
            double[] p = pivots[b];
            double[] M = chain(root, tr(p[0], p[1], p[2]), pose[b], tr(-p[0], -p[1], -p[2]));
            double[] MVP = mul(VP, M);
            int tris = vb.length / 15;
            for (int tri = 0; tri < tris; tri++) {
                // свет как в шейдере: 0.60 + 0.40·max(n·L, 0), нормаль повёрнута моделью
                double nx = nb[tri * 3], ny = nb[tri * 3 + 1], nz = nb[tri * 3 + 2];
                double tnx = M[0] * nx + M[4] * ny + M[8] * nz, tny = M[1] * nx + M[5] * ny + M[9] * nz, tnz = M[2] * nx + M[6] * ny + M[10] * nz;
                double nl = Math.sqrt(tnx * tnx + tny * tny + tnz * tnz);
                double light = 0.60 + 0.40 * Math.max((tnx * lx + tny * ly + tnz * lz) / nl, 0);
                boolean clip = false;
                for (int k = 0; k < 3; k++) {
                    int o = (tri * 3 + k) * 5;
                    double x = vb[o], y = vb[o + 1], z = vb[o + 2];
                    double cx = MVP[0] * x + MVP[4] * y + MVP[8] * z + MVP[12];
                    double cy = MVP[1] * x + MVP[5] * y + MVP[9] * z + MVP[13];
                    double cz = MVP[2] * x + MVP[6] * y + MVP[10] * z + MVP[14];
                    double cwv = MVP[3] * x + MVP[7] * y + MVP[11] * z + MVP[15];
                    if (cwv < 1e-3) clip = true; // за камерой (при этих числах не бывает)
                    double inv = 1 / cwv;
                    sx[k] = cl + (cx * inv * 0.5 + 0.5) * cw;
                    sy[k] = ct + (0.5 - cy * inv * 0.5) * chh;
                    sz[k] = cz * inv;
                    iw[k] = inv;
                    su[k] = vb[o + 3] * inv;
                    sv[k] = vb[o + 4] * inv;
                }
                if (!clip) raster(sx, sy, sz, iw, su, sv, tex, tw, th, light, W, H);
            }
        }

        // 2×2 → пиксель экрана, альфа по покрытию (premultiplied)
        if (frame == null || frame.getWidth() != pw || frame.getHeight() != ph)
            frame = new BufferedImage(pw, ph, BufferedImage.TYPE_INT_ARGB_PRE);
        int[] dst = ((DataBufferInt) frame.getRaster().getDataBuffer()).getData();
        Arrays.fill(dst, 0);
        if (dx1 < dx0) return frame;
        final int q = SS * SS;
        int ox0 = dx0 / SS, ox1 = dx1 / SS, oy0 = dy0 / SS, oy1 = dy1 / SS;
        for (int y = oy0; y <= oy1; y++)
            for (int x = ox0; x <= ox1; x++) {
                if (SS == 1) {
                    dst[y * pw + x] = col[y * W + x]; // FF-альфа уже означает «закрашен»
                    continue;
                }
                int a = 0, r = 0, gg = 0, bb = 0;
                for (int j = 0; j < SS; j++) {
                    int row = (y * SS + j) * W + x * SS;
                    for (int i = 0; i < SS; i++) {
                        int c = col[row + i];
                        if (c != 0) {
                            a++;
                            r += (c >> 16) & 255;
                            gg += (c >> 8) & 255;
                            bb += c & 255;
                        }
                    }
                }
                dst[y * pw + x] = a == 0 ? 0 : (a * 255 / q) << 24 | (r / q) << 16 | (gg / q) << 8 | (bb / q);
            }
        return frame;
    }

    /**
     * Треугольник: z-тест, перспективно-правильные uv, nearest, отброс прозрачных (альфа < 0.5) как discard.
     * По строкам: границы строки — точно из рёбер, внутри строки все величины линейны и идут приращениями.
     */
    private void raster(double[] x, double[] y, double[] z, double[] iw, double[] u, double[] v,
                        int[] tex, int tw, int th, double light, int W, int H) {
        double area = (x[1] - x[0]) * (y[2] - y[0]) - (x[2] - x[0]) * (y[1] - y[0]);
        // задние грани не рисуем (у замкнутых кубов их и так не видно; в WebGL-оригинале отбрасывал z-тест)
        if (area < 1e-9) return;
        int y0 = Math.max(0, (int) Math.floor(Math.min(y[0], Math.min(y[1], y[2]))));
        int y1 = Math.min(H - 1, (int) Math.ceil(Math.max(y[0], Math.max(y[1], y[2]))));
        double bx0 = Math.max(0, Math.min(x[0], Math.min(x[1], x[2]))), bx1 = Math.min(W, Math.max(x[0], Math.max(x[1], x[2])));
        if (y0 > y1 || bx0 >= bx1) return;
        double ia = 1 / area;
        // барицентрические как линейные функции от (px, py): w = A·px + B·py + C
        double a0 = (y[1] - y[2]) * ia, b0 = (x[2] - x[1]) * ia, c0 = (x[1] * y[2] - x[2] * y[1]) * ia;
        double a1 = (y[2] - y[0]) * ia, b1 = (x[0] - x[2]) * ia, c1 = (x[2] * y[0] - x[0] * y[2]) * ia;
        double a2 = -a0 - a1, b2 = -b0 - b1, c2 = 1 - c0 - c1;
        // приращения по x для z, 1/w, u/w, v/w
        double dz = a0 * z[0] + a1 * z[1] + a2 * z[2], dq = a0 * iw[0] + a1 * iw[1] + a2 * iw[2];
        double du = a0 * u[0] + a1 * u[1] + a2 * u[2], dv = a0 * v[0] + a1 * v[1] + a2 * v[2];
        int lr = (int) (light * 256);
        final double eps = 1e-9;
        for (int py = y0; py <= y1; py++) {
            double cy = py + 0.5;
            double e0 = b0 * cy + c0, e1 = b1 * cy + c1, e2 = b2 * cy + c2;
            double lo = bx0, hi = bx1;
            // каждое ребро: a·x + e ≥ 0
            if (a0 > eps) lo = Math.max(lo, -e0 / a0); else if (a0 < -eps) hi = Math.min(hi, -e0 / a0); else if (e0 < 0) continue;
            if (a1 > eps) lo = Math.max(lo, -e1 / a1); else if (a1 < -eps) hi = Math.min(hi, -e1 / a1); else if (e1 < 0) continue;
            if (a2 > eps) lo = Math.max(lo, -e2 / a2); else if (a2 < -eps) hi = Math.min(hi, -e2 / a2); else if (e2 < 0) continue;
            int px0 = (int) Math.ceil(lo - 0.5), px1 = (int) Math.floor(hi - 0.5);
            if (px0 < 0) px0 = 0;
            if (px1 > W - 1) px1 = W - 1;
            if (px0 > px1) continue;
            double cx = px0 + 0.5;
            double w0 = a0 * cx + e0, w1 = a1 * cx + e1, w2 = 1 - w0 - w1;
            double zz = w0 * z[0] + w1 * z[1] + w2 * z[2], qq = w0 * iw[0] + w1 * iw[1] + w2 * iw[2];
            double uu = w0 * u[0] + w1 * u[1] + w2 * u[2], vv = w0 * v[0] + w1 * v[1] + w2 * v[2];
            int idx = py * W + px0;
            boolean any = false;
            for (int px = px0; px <= px1; px++, idx++, zz += dz, qq += dq, uu += du, vv += dv) {
                if (zz >= depth[idx]) continue;
                double rq = 1 / qq;
                int tx = (int) (uu * rq * tw), ty = (int) (vv * rq * th);
                if (tx < 0) tx = 0; else if (tx >= tw) tx = tw - 1;
                if (ty < 0) ty = 0; else if (ty >= th) ty = th - 1;
                int c = tex[ty * tw + tx];
                if ((c >>> 24) < 128) continue;
                depth[idx] = (float) zz;
                col[idx] = 0xFF000000 | ((((c >> 16) & 255) * lr) >> 8) << 16 | ((((c >> 8) & 255) * lr) >> 8) << 8 | (((c & 255) * lr) >> 8); // FF — «закрашен»
                any = true;
            }
            if (any) {
                if (px0 < dx0) dx0 = px0;
                if (px1 > dx1) dx1 = px1;
                if (py < dy0) dy0 = py;
                if (py > dy1) dy1 = py;
            }
        }
    }

    // ---------------------------------------------------------------- проверка без окна

    /** Снимок w×h в момент t с заданной целью взгляда (только для проверки). */
    private BufferedImage snapshot(int w, int h, double t, double mx, double my) {
        setSize(w, h);
        if (home) {
            pointer(mx, my);
            look[0] = lookT[0];
            look[1] = lookT[1];
        }
        BufferedImage f = renderFrame(w, h, 1, t);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        if (f != null) g.drawImage(f, 0, 0, null);
        g.dispose();
        return out;
    }

    /** Собственный пробный скин 64×64 со вторым слоем (шляпа, куртка) и тонкими руками + плащ. */
    private static BufferedImage testSkin() {
        BufferedImage c = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = c.createGraphics();
        Color sk = new Color(0xf0c8a0), hair = new Color(0xc0392b), shirt = new Color(0x27ae60), pants = new Color(0x34495e),
            hat = new Color(0xf1c40f), jacket = new Color(0x8e44ad);
        fill(g, sk, 0, 0, 32, 16); fill(g, hair, 8, 0, 8, 8); fill(g, hair, 24, 8, 8, 8); fill(g, hair, 0, 8, 8, 4); fill(g, hair, 16, 8, 8, 4);
        fill(g, hair, 8, 8, 8, 2); fill(g, Color.BLACK, 10, 12, 1, 2); fill(g, Color.BLACK, 13, 12, 1, 2); fill(g, new Color(0xa04040), 11, 14, 2, 1);
        fill(g, hat, 40, 0, 16, 8); fill(g, hat, 32, 8, 32, 3); // шляпа: только верхняя полоса
        fill(g, shirt, 16, 16, 24, 16); fill(g, shirt, 40, 16, 14, 16); fill(g, shirt, 32, 48, 14, 16);
        fill(g, sk, 40, 28, 14, 4); fill(g, sk, 32, 60, 14, 4);
        fill(g, pants, 0, 16, 16, 16); fill(g, pants, 16, 48, 16, 16);
        fill(g, jacket, 16, 32, 24, 16); g.setComposite(java.awt.AlphaComposite.Clear); g.fillRect(23, 36, 2, 12); g.fillRect(20, 32, 8, 4);
        g.setComposite(java.awt.AlphaComposite.SrcOver);
        fill(g, jacket, 40, 32, 14, 8); fill(g, jacket, 48, 48, 14, 8);
        g.dispose();
        return c;
    }

    private static BufferedImage testCape() {
        BufferedImage c = new BufferedImage(64, 32, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = c.createGraphics();
        fill(g, new Color(0x7a1020), 0, 0, 22, 17);
        fill(g, new Color(0xc0303f), 1, 1, 10, 16); // перёд (лицевая, снаружи)
        fill(g, new Color(0xf1c40f), 4, 6, 4, 4);
        g.dispose();
        return c;
    }

    /** Рендер в PNG без окна: java mc189.launcher.HeroView [папка] [скин.png [slim] [плащ.png]]. */
    public static void main(String[] a) throws Exception {
        System.setProperty("java.awt.headless", "true");
        File dir = new File(a.length > 0 ? a[0] : ".");
        dir.mkdirs();
        BufferedImage skin = a.length > 1 ? javax.imageio.ImageIO.read(new File(a[1])) : testSkin();
        boolean sl = a.length > 2 ? "slim".equals(a[2]) : a.length <= 1;
        BufferedImage cape = a.length > 3 ? javax.imageio.ImageIO.read(new File(a[3])) : testCape();
        for (int s = 0; s < 2; s++) {
            String tag = s == 0 ? "default" : "skin";
            HeroView hv = new HeroView(true), pv = new HeroView(false);
            if (s == 1) {
                hv.setSkin(skin, sl);
                pv.setSkin(skin, sl);
                hv.setCape(cape);
                pv.setCape(cape);
            }
            // главная 360×380: курсор по центру, справа сверху и слева
            javax.imageio.ImageIO.write(hv.snapshot(360, 380, 0, 180, 60), "png", new File(dir, "hero-home-" + tag + ".png"));
            javax.imageio.ImageIO.write(hv.snapshot(360, 380, 0, 900, -200), "png", new File(dir, "hero-home-" + tag + "-lookR.png"));
            javax.imageio.ImageIO.write(hv.snapshot(360, 380, 0, -600, 300), "png", new File(dir, "hero-home-" + tag + "-lookL.png"));
            // профиль 208×377: спереди, сбоку, сзади (t·0.55 = угол)
            for (double ang : new double[] {0, 1.2, Math.PI})
                javax.imageio.ImageIO.write(pv.snapshot(208, 377, ang / 0.55, 0, 0), "png",
                    new File(dir, "hero-show-" + tag + "-" + (int) Math.round(Math.toDegrees(ang)) + ".png"));
        }
        System.out.println("ok: " + dir.getAbsolutePath());
    }
}
