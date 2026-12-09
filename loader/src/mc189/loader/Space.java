package mc189.loader;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Random;

/**
 * Космическое небо (мир космоса): звёздное поле, Млечный путь, туманности, солнце. Без облаков.
 * Всё строится один раз в display list и рисуется вместо игрового неба (RenderGlobal.renderSky).
 * drawSky() не зависит от игры — её можно отрисовать в скрытом окне для проверки.
 */
public final class Space {
    /** игрок в мире космоса (сервер шлёт MC189|World) */
    public static volatile boolean active;

    /** цвет космоса: фон и туман края */
    static final float BG_R = 0.006f, BG_G = 0.008f, BG_B = 0.020f;
    static final float R = 50f;

    /** направление на солнце */
    static final double SUN_AZ = Math.toRadians(35), SUN_EL = Math.toRadians(22);

    static int list = -1, cloudTex = -1, glowTex = -1;
    static final FloatBuffer mv = BufferUtils.createFloatBuffer(16);

    /** Вшито в начало RenderGlobal.renderSky(partialTicks, pass): true — небо нарисовано, игровое не нужно. */
    public static boolean sky(float partial) {
        Tall.checkSession(); // первый кадр другого мира может прийти раньше тика игрока
        if (!active) return Planet.sky(partial); // мир планеты (MC189|Planet ENV) — своё небо
        try {
            double[] cam = camera(partial);
            drawSky(cam[0], cam[1] + Tall.wy, cam[2]);
        } catch (Throwable t) {
            System.err.println("[space] " + t);
        }
        return true;
    }

    /** Вшито в начало RenderGlobal.renderClouds: в космосе облаков нет. */
    public static boolean noClouds() {
        return active || Planet.noClouds(); // на планете облака только у живой
    }

    /** Цвет тумана края в космосе — тьма, а не голубое небо. */
    static FloatBuffer fogColor() {
        FloatBuffer b = BufferUtils.createFloatBuffer(4);
        b.put(BG_R).put(BG_G).put(BG_B).put(1f).flip();
        return b;
    }

    static java.lang.reflect.Field fLX, fLY, fLZ, fPX, fPY, fPZ;

    /** камера (как у игры при отрисовке): позиция сущности обзора между тиками */
    static double[] camera(float partial) throws Exception {
        Object e = Tall.fMcView.get(Tall.fMcInst.get(null));
        if (e == null) return new double[] {0, 0, 0};
        if (fLX == null) {
            Class<?> c = Class.forName("pk", false, net.minecraft.launchwrapper.Launch.classLoader);
            fLX = c.getDeclaredField("P"); fLY = c.getDeclaredField("Q"); fLZ = c.getDeclaredField("R");
            fPX = c.getDeclaredField("s"); fPY = c.getDeclaredField("t"); fPZ = c.getDeclaredField("u");
            for (java.lang.reflect.Field f : new java.lang.reflect.Field[] {fLX, fLY, fLZ, fPX, fPY, fPZ}) f.setAccessible(true);
        }
        double lx = fLX.getDouble(e), ly = fLY.getDouble(e), lz = fLZ.getDouble(e);
        return new double[] {lx + (fPX.getDouble(e) - lx) * partial, ly + (fPY.getDouble(e) - ly) * partial, lz + (fPZ.getDouble(e) - lz) * partial};
    }

    /** Небо из точки (x, y, z) в мировых координатах. */
    public static void drawSky(double camX, double camY, double camZ) {
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glClearColor(BG_R, BG_G, BG_B, 1f);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glShadeModel(GL11.GL_SMOOTH);
        // В матрице камеры у игры кроме поворота есть сдвиг (высота глаз, приседание, покачивание при ходьбе).
        // Небо и двойники рисуются в уменьшенном масштабе, где такой сдвиг вырос бы в десятки блоков:
        // убираем его из матрицы и переносим в положение камеры — смотрим ровно из глаз.
        GL11.glPushMatrix();
        mv.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, mv);
        // камера в координатах до сдвига: p0 = −M⁻¹·c (M — 3×3 часть: поворот, при переходе ещё масштаб поля зрения)
        double[] eye = eyeOffset(mv);
        camX -= eye[0];
        camY -= eye[1];
        camZ -= eye[2];
        mv.put(12, 0).put(13, 0).put(14, 0);
        GL11.glLoadMatrix(mv);
        if (list < 0) build();
        double[] sp = sunPos();
        Light.sunDir = norm(new double[] {sp[0] - camX, sp[1] - camY, sp[2] - camZ});
        GL11.glCallList(list);
        Planet.skyTint(); // вход в атмосферу: звёзды гаснут в дымке (docs/PLANETS-V3.md F.3, A1)
        drawBodies(camX, camY, camZ);
        drawMeteors();
        drawRocks(camX, camY, camZ);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
        GL13.glActiveTexture(unit);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prevTex); // у игры кэш привязки текстуры
    }

    // ---------- построение ----------

    static void build() {
        cloudTex = texture(cloud(128, 7));
        glowTex = texture(glow(128));
        list = GL11.glGenLists(1);
        Random rnd = new Random(189);
        GL11.glNewList(list, GL11.GL_COMPILE);

        // 1. туманности и Млечный путь — мягкие облака, сложение света
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, cloudTex);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        GL11.glBegin(GL11.GL_QUADS);
        double[] band = {Math.toRadians(62), Math.toRadians(15)}; // наклон полосы Млечного пути
        // Млечный путь: сплошная полоса из множества мелких облаков, ярче к ядру
        for (int i = 0; i < 900; i++) {
            double t = rnd.nextDouble() * Math.PI * 2;
            double core = Math.pow(Math.max(0, Math.cos(t - 0.9)), 6); // яркое ядро в одной стороне
            double[] d = onBand(t, rnd.nextGaussian() * (0.06 + 0.05 * core), band);
            float a = (float) (0.022 + rnd.nextFloat() * 0.03 + core * 0.05);
            float warm = (float) Math.min(1, rnd.nextFloat() * 0.6 + core * 0.6);
            quad(d, Math.toRadians(5 + rnd.nextDouble() * 9 + core * 6), rnd.nextDouble() * Math.PI, 0.80f + warm * 0.20f, 0.80f + warm * 0.08f, 1f - warm * 0.22f, a, rnd);
        }
        // туманности: облака газа, ядро светлее и другого оттенка
        float[][][] nebula = {
                {{0.60f, 0.18f, 0.95f}, {1.00f, 0.55f, 0.85f}},
                {{0.15f, 0.40f, 1.00f}, {0.55f, 0.90f, 1.00f}},
                {{0.05f, 0.70f, 0.70f}, {0.60f, 1.00f, 0.85f}},
                {{0.95f, 0.25f, 0.45f}, {1.00f, 0.75f, 0.45f}},
                {{0.40f, 0.20f, 1.00f}, {0.80f, 0.60f, 1.00f}}};
        for (float[][] c : nebula) {
            double[] center = randomDir(rnd);
            double size = Math.toRadians(16 + rnd.nextDouble() * 22);
            for (int k = 0; k < 16; k++) {
                double[] d = jitter(center, size * 0.45, rnd);
                quad(d, size * (0.35 + rnd.nextDouble() * 0.6), rnd.nextDouble() * Math.PI, c[0][0], c[0][1], c[0][2], 0.16f + rnd.nextFloat() * 0.16f, rnd);
            }
            for (int k = 0; k < 6; k++) {
                double[] d = jitter(center, size * 0.18, rnd);
                quad(d, size * (0.15 + rnd.nextDouble() * 0.25), rnd.nextDouble() * Math.PI, c[1][0], c[1][1], c[1][2], 0.18f + rnd.nextFloat() * 0.14f, rnd);
            }
        }
        GL11.glEnd();
        GL11.glDisable(GL11.GL_TEXTURE_2D);

        // 2. звёзды: точки разной яркости, размера и цвета; гуще вдоль Млечного пути
        GL11.glEnable(GL11.GL_POINT_SMOOTH);
        GL11.glHint(GL11.GL_POINT_SMOOTH_HINT, GL11.GL_NICEST);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        float[] sizes = {1f, 1.6f, 2.4f, 3.4f};
        int[] counts = {22000, 3200, 650, 120};
        for (int s = 0; s < sizes.length; s++) {
            GL11.glPointSize(sizes[s]);
            GL11.glBegin(GL11.GL_POINTS);
            for (int i = 0; i < counts[s]; i++) {
                double[] d = s == 0 && i % 3 != 0 ? onBand(rnd.nextDouble() * Math.PI * 2, rnd.nextGaussian() * 0.09, band) : randomDir(rnd);
                float b = (float) Math.pow(rnd.nextDouble(), 2.2) * 0.6f + (s >= 2 ? 0.4f : 0.15f);
                float[] tint = starColor(rnd);
                GL11.glColor4f(tint[0], tint[1], tint[2], Math.min(1f, b));
                GL11.glVertex3d(d[0] * R, d[1] * R, d[2] * R);
            }
            GL11.glEnd();
        }
        GL11.glDisable(GL11.GL_POINT_SMOOTH);

        // 3. созвездия: группы ярких звёзд, соединённые тонкими линиями
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glLineWidth(1.2f);
        for (int c = 0; c < 12; c++) {
            double[] center = randomDir(rnd);
            int n = 5 + rnd.nextInt(4);
            double[][] st = new double[n][];
            for (int i = 0; i < n; i++) st[i] = jitter(center, Math.toRadians(6 + rnd.nextDouble() * 4), rnd);
            GL11.glBegin(GL11.GL_LINES);
            GL11.glColor4f(0.55f, 0.70f, 1.0f, 0.16f);
            for (int i = 1; i < n; i++) { // каждая звезда — к ближайшей из уже соединённых
                int best = 0;
                double bd = Double.MAX_VALUE;
                for (int j = 0; j < i; j++) {
                    double d = sq(st[i][0] - st[j][0]) + sq(st[i][1] - st[j][1]) + sq(st[i][2] - st[j][2]);
                    if (d < bd) { bd = d; best = j; }
                }
                GL11.glVertex3d(st[i][0] * R, st[i][1] * R, st[i][2] * R);
                GL11.glVertex3d(st[best][0] * R, st[best][1] * R, st[best][2] * R);
            }
            GL11.glEnd();
            GL11.glEnable(GL11.GL_POINT_SMOOTH);
            GL11.glPointSize(3.6f);
            GL11.glBegin(GL11.GL_POINTS);
            for (double[] d : st) {
                float[] tint = starColor(rnd);
                GL11.glColor4f(tint[0], tint[1], tint[2], 1f);
                GL11.glVertex3d(d[0] * R, d[1] * R, d[2] * R);
            }
            GL11.glEnd();
            GL11.glDisable(GL11.GL_POINT_SMOOTH);
        }
        GL11.glDisable(GL11.GL_LINE_SMOOTH);
        GL11.glEndList();
    }

    static double sq(double v) {
        return v * v;
    }

    // ---------- солнце и планеты: вид издалека (сервер шлёт MC189|Bodies) ----------

    static final class Body {
        int kind, x, y, z, r, rgbA, rgbB, list = -1;
        boolean banded;
        double dist;
    }

    static volatile Body[] bodies = new Body[0];
    /** на каком расстоянии рисовать «двойник» (внутри неба) */
    static final double D = 40;

    static void onBodies(byte[] d) {
        int n = (d[0] & 0xFF) << 8 | (d[1] & 0xFF), at = 2;
        Body[] bs = new Body[n];
        for (int i = 0; i < n; i++) {
            Body b = new Body();
            b.kind = d[at] & 0xFF;
            b.x = Tall.i32(d, at + 1); b.y = Tall.i32(d, at + 5); b.z = Tall.i32(d, at + 9); b.r = Tall.i32(d, at + 13);
            b.rgbA = Tall.i32(d, at + 17); b.rgbB = Tall.i32(d, at + 21);
            b.banded = d[at + 25] != 0;
            bs[i] = b;
            at += 26;
        }
        bodies = bs;
    }

    static void drawBodies(double cx, double cy, double cz) {
        Body[] bs = bodies;
        if (bs.length == 0) return;
        Body sun = null;
        for (Body b : bs) {
            b.dist = Math.sqrt(sq(b.x - cx) + sq(b.y - cy) + sq(b.z - cz));
            if (b.kind == 0) sun = b;
        }
        Body[] order = bs.clone();
        java.util.Arrays.sort(order, new java.util.Comparator<Body>() {
            public int compare(Body a, Body b) { return Double.compare(b.dist, a.dist); }
        });
        GL11.glEnable(GL11.GL_CULL_FACE);
        for (Body b : order) {
            // солнце — шар; планета — скруглённый куб: внутри модели (s < 0) не рисуем (docs/PLANETS-V3.md D.3)
            if (b.kind == 0 ? b.dist < b.r * 1.02 : Planet.shellS(b.x, b.y, b.z, b.r, cx, cy, cz) < 1) continue;
            double k = D / b.dist;
            GL11.glPushMatrix();
            GL11.glTranslated((b.x - cx) * k, (b.y - cy) * k, (b.z - cz) * k);
            GL11.glScaled(b.r * k, b.r * k, b.r * k);
            GL11.glDisable(GL11.GL_BLEND);
            if (b.kind != 0) { // планета: текстура карты, сетка по размеру на экране, ореол (Planet)
                Planet.drawModel(b, sun, new double[] {(cx - b.x) / b.dist, (cy - b.y) / b.dist, (cz - b.z) / b.dist}, Math.atan(b.r / b.dist));
                GL11.glPopMatrix();
                continue;
            }
            if (b.list < 0) b.list = bodyList(b, sun);
            GL11.glCallList(b.list);
            if (b.kind == 0) { // свечение солнца
                GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
                GL11.glEnable(GL11.GL_TEXTURE_2D);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, glowTex);
                GL11.glDisable(GL11.GL_CULL_FACE);
                double[] dir = {(cx - b.x) / b.dist, (cy - b.y) / b.dist, (cz - b.z) / b.dist};
                double[] up = Math.abs(dir[1]) > 0.9 ? new double[] {1, 0, 0} : new double[] {0, 1, 0};
                double[] u = norm(cross(up, dir)), v = cross(dir, u);
                GL11.glBegin(GL11.GL_QUADS);
                for (double[] g : new double[][] {{4.2, 0.55}, {2.2, 0.8}}) {
                    GL11.glColor4f(1f, 0.82f, 0.55f, (float) g[1]);
                    double[][] corner = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};
                    for (double[] c : corner) {
                        GL11.glTexCoord2d((c[0] + 1) / 2, (c[1] + 1) / 2);
                        GL11.glVertex3d((u[0] * c[0] + v[0] * c[1]) * g[0], (u[1] * c[0] + v[1] * c[1]) * g[0], (u[2] * c[0] + v[2] * c[1]) * g[0]);
                    }
                }
                GL11.glEnd();
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL11.glEnable(GL11.GL_CULL_FACE);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            }
            GL11.glPopMatrix();
        }
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_CULL_FACE);
    }

    /** Скруглённый куб |x|^6+|y|^6+|z|^6 = 1 (как у сервера), узор поверхности, свет со стороны солнца. */
    static int bodyList(Body b, Body sun) {
        double[] l = {0, 1, 0};
        if (sun != null && b != sun) l = norm(new double[] {sun.x - b.x, sun.y - b.y, sun.z - b.z});
        long seed = b.x * 31L + b.z;
        int n = 24, id = GL11.glGenLists(1);
        // грань: нормаль оси и две касательные (их векторное произведение = нормаль, обход против часовой снаружи)
        double[][][] faces = {
                {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}}, {{-1, 0, 0}, {0, 0, 1}, {0, 1, 0}},
                {{0, 1, 0}, {0, 0, 1}, {1, 0, 0}}, {{0, -1, 0}, {1, 0, 0}, {0, 0, 1}},
                {{0, 0, 1}, {1, 0, 0}, {0, 1, 0}}, {{0, 0, -1}, {0, 1, 0}, {1, 0, 0}}};
        GL11.glNewList(id, GL11.GL_COMPILE);
        GL11.glBegin(GL11.GL_QUADS);
        for (double[][] f : faces) {
            for (int i = 0; i < n; i++) {
                for (int j = 0; j < n; j++) {
                    double[][] uv = {{i, j}, {i + 1, j}, {i + 1, j + 1}, {i, j + 1}};
                    for (double[] q : uv) {
                        double u = q[0] / n * 2 - 1, v = q[1] / n * 2 - 1;
                        double[] c = {f[0][0] + u * f[1][0] + v * f[2][0], f[0][1] + u * f[1][1] + v * f[2][1], f[0][2] + u * f[1][2] + v * f[2][2]};
                        double m = Math.pow(Math.pow(c[0], 6) + Math.pow(c[1], 6) + Math.pow(c[2], 6), 1.0 / 6);
                        double[] p = {c[0] / m, c[1] / m, c[2] / m};
                        double[] nn = norm(new double[] {Math.pow(p[0], 5), Math.pow(p[1], 5), Math.pow(p[2], 5)});
                        double t = b.banded ? fbm(0.37, p[1] * 5.5 + 3.1, seed) * 0.75 + fbm(p[0] * 2.5 + 7, p[2] * 2.5, seed) * 0.25
                                : fbm(p[0] * 2.2 + p[2] * 0.7 + 11, p[1] * 2.2 + p[2] * 1.3, seed);
                        double w = Math.max(0, Math.min(1, (t - 0.46) / 0.12));
                        double r = ((b.rgbA >> 16 & 255) * (1 - w) + (b.rgbB >> 16 & 255) * w) / 255.0;
                        double g = ((b.rgbA >> 8 & 255) * (1 - w) + (b.rgbB >> 8 & 255) * w) / 255.0;
                        double bl = ((b.rgbA & 255) * (1 - w) + (b.rgbB & 255) * w) / 255.0;
                        double light = b.kind == 0 ? 1.0 : 0.17 + 0.83 * Math.max(0, nn[0] * l[0] + nn[1] * l[1] + nn[2] * l[2]);
                        GL11.glColor4f((float) (r * light), (float) (g * light), (float) (bl * light), 1f);
                        GL11.glVertex3d(p[0], p[1], p[2]);
                    }
                }
            }
        }
        GL11.glEnd();
        GL11.glEndList();
        return id;
    }

    // ---------- двойники астероидов и метеоритов (сервер шлёт MC189|Rocks) ----------
    //
    // Глыбы за дальностью прорисовки рисуются в небе упрощённо (низкополигонально, той же формы, что у генератора,
    // чуть меньше настоящей). Блоки загруженного чанка ложатся поверх — глыба не «появляется», а уточняется.
    // Туман двойника = туман края в том же месте (Edge: начало 0.5R, на краю ~60%).

    /** туман края в космосе: конец — не ближе ROCK_FADE блоков, там же растворяются двойники (их радиус у сервера 1500) */
    static final float FOG_END = 1.33f, ROCK_FADE = 1600f;

    static final class Rock {
        double x, y, z, r;
        long seed;
        boolean meteor;
    }

    /** готовая геометрия всех двойников (собирается в фоне): позиция f32×3 + цвет RGBA, относительно центра */
    static final class RockMesh {
        double cx, cy, cz;
        ByteBuffer data;
        int verts;
    }

    static volatile RockMesh pendingMesh;
    static RockMesh mesh;
    static int rockVbo = -1;
    static final java.util.concurrent.ExecutorService rockBuilder = java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "mc189-rocks");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        }
    });
    static final java.util.concurrent.atomic.AtomicInteger rockGen = new java.util.concurrent.atomic.AtomicInteger();

    /** MC189|Rocks: центр f64×3, n u16, n × (x/y/z/r f32, seed i64, метеорит u8). Сборка — в фоновом потоке. */
    static void onRocks(byte[] d) {
        final double cx = Double.longBitsToDouble(i64(d, 0)), cy = Double.longBitsToDouble(i64(d, 8)), cz = Double.longBitsToDouble(i64(d, 16));
        int n = (d[24] & 0xFF) << 8 | (d[25] & 0xFF), at = 26;
        final Rock[] rs = new Rock[n];
        for (int i = 0; i < n; i++) {
            Rock r = new Rock();
            r.x = Float.intBitsToFloat(Tall.i32(d, at)); r.y = Float.intBitsToFloat(Tall.i32(d, at + 4));
            r.z = Float.intBitsToFloat(Tall.i32(d, at + 8)); r.r = Float.intBitsToFloat(Tall.i32(d, at + 12));
            r.seed = i64(d, at + 16);
            r.meteor = d[at + 24] != 0;
            rs[i] = r;
            at += 25;
        }
        final int gen = rockGen.incrementAndGet();
        rockBuilder.execute(new Runnable() {
            public void run() {
                if (gen != rockGen.get()) return; // уже пришёл новее
                RockMesh m = buildMesh(rs, cx, cy, cz);
                if (gen == rockGen.get()) pendingMesh = m;
            }
        });
    }

    static void clearRocks() {
        rockGen.incrementAndGet();
        RockMesh m = new RockMesh();
        m.data = BufferUtils.createByteBuffer(0);
        pendingMesh = m;
    }

    static long i64(byte[] d, int at) {
        return (long) Tall.i32(d, at) << 32 | (Tall.i32(d, at + 4) & 0xFFFFFFFFL);
    }

    /** средний цвет текстур блоков 200…205: астероиды — базальт, углистый, ледяной; метеориты — обгоревший, железо-никель, палласит */
    static final int[] ROCK_RGB = {0x2D2F3A, 0x26201C, 0x6C829D, 0x3A271F, 0x7B818A, 0x737B76};

    /**
     * Все глыбы одним буфером. Детализация — по видимому размеру от центра: далёкие мелкие — 20 граней,
     * крупные близкие — 320. Форма — как у генератора (space.rs gen), чуть внутри блоков; свет — как у блоков космоса (Light).
     */
    static RockMesh buildMesh(Rock[] rs, double cx, double cy, double cz) {
        int tris = 0;
        int[] lvl = new int[rs.length];
        for (int i = 0; i < rs.length; i++) {
            Rock r = rs[i];
            double d = Math.max(1, Math.sqrt(sq(r.x - cx) + sq(r.y - cy) + sq(r.z - cz)));
            double a = r.r / d;
            lvl[i] = d < 150 ? 0 : a > 0.025 ? 2 : a > 0.008 ? 1 : 0; // ближние всё равно закрыты настоящими блоками
            tris += ICO_T[lvl[i]].length / 3;
        }
        ByteBuffer b = BufferUtils.createByteBuffer(tris * 3 * 16);
        double[] sun = sunPos();
        for (int i = 0; i < rs.length; i++) {
            Rock rk = rs[i];
            double[][] vs = ICO_V[lvl[i]];
            int[] ts = ICO_T[lvl[i]];
            double[][] p = new double[vs.length][];
            for (int k = 0; k < vs.length; k++) {
                double[] u = vs[k];
                double d = rk.r * 0.97;
                for (int it = 0; it < 4; it++) {
                    double s = d / rk.r * 1.6;
                    d = rk.r * (0.72 + 0.5 * vnoise(u[0] * s + 50.0, u[1] * s, u[2] * s, rk.seed));
                }
                d = Math.max(0.45, d - 0.6); // чуть внутри блоков — настоящая глыба закрывает двойник целиком
                p[k] = new double[] {rk.x - cx + u[0] * d, rk.y - cy + u[1] * d, rk.z - cz + u[2] * d};
            }
            double[] l = norm(new double[] {sun[0] - rk.x, sun[1] - rk.y, sun[2] - rk.z});
            int kind = (int) Long.remainderUnsigned(rk.seed, 3) + (rk.meteor ? 3 : 0), rgb = ROCK_RGB[kind];
            double cr = (rgb >> 16 & 255) / 255.0, cg = (rgb >> 8 & 255) / 255.0, cb = (rgb & 255) / 255.0;
            double ox = rk.x - cx, oy = rk.y - cy, oz = rk.z - cz;
            for (int t = 0; t < ts.length; t += 3) {
                double[] a = p[ts[t]], bb = p[ts[t + 1]], c = p[ts[t + 2]];
                double[] n = norm(cross(new double[] {bb[0] - a[0], bb[1] - a[1], bb[2] - a[2]}, new double[] {c[0] - a[0], c[1] - a[1], c[2] - a[2]}));
                if (n[0] * (a[0] + bb[0] + c[0] - 3 * ox) + n[1] * (a[1] + bb[1] + c[1] - 3 * oy) + n[2] * (a[2] + bb[2] + c[2] - 3 * oz) < 0) {
                    double[] x = bb; bb = c; c = x; // наружу
                    n = new double[] {-n[0], -n[1], -n[2]};
                }
                float[] li = Light.shade(n[0], n[1], n[2], l);
                double v = 0.9 + 0.2 * unit(h3(t, 1, 2, rk.seed));
                int col = 0xFF << 24 | clamp255(cb * li[2] * v) << 16 | clamp255(cg * li[1] * v) << 8 | clamp255(cr * li[0] * v);
                for (double[] q : new double[][] {a, bb, c}) {
                    b.putFloat((float) q[0]).putFloat((float) q[1]).putFloat((float) q[2]);
                    b.putInt(col); // буфер в порядке платформы (LE): в памяти R, G, B, A
                }
            }
        }
        b.flip();
        RockMesh m = new RockMesh();
        m.cx = cx; m.cy = cy; m.cz = cz;
        m.data = b;
        m.verts = tris * 3;
        return m;
    }

    static int clamp255(double v) {
        return (int) Math.max(0, Math.min(255, v * 255));
    }

    /** где солнце (тело вида 0); до MC189|Bodies — как у сервера */
    static double[] sunPos() {
        for (Body b : bodies) if (b.kind == 0) return new double[] {b.x, b.y, b.z};
        return new double[] {0, 8000, 45000};
    }

    /**
     * Двойники — в настоящем масштабе, уменьшенном целиком (картинка та же, всё влезает в небо), со своим буфером
     * глубины (после — очищается: блоки мира рисуются поверх). Туман — тот же, что у края (Edge): одна формула для всего.
     */
    static void drawRocks(double cx, double cy, double cz) {
        RockMesh pm = pendingMesh;
        if (pm != null) {
            pendingMesh = null;
            if (rockVbo < 0) rockVbo = org.lwjgl.opengl.GL15.glGenBuffers();
            org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, rockVbo);
            org.lwjgl.opengl.GL15.glBufferData(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, pm.data, org.lwjgl.opengl.GL15.GL_STATIC_DRAW);
            org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, 0);
            pm.data = null;
            mesh = pm;
        }
        RockMesh m = mesh;
        if (m == null || m.verts == 0) return;
        float edge = Edge.lastR > 0 ? Edge.lastR : 256f;
        double s = D / ROCK_FADE;
        GL11.glPushMatrix();
        GL11.glScaled(s, s, s);
        GL11.glTranslated(m.cx - cx, m.cy - cy, m.cz - cz);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDepthMask(true);
        if (Edge.lastFog) {
            GL11.glEnable(GL11.GL_FOG);
            GL11.glFogi(GL11.GL_FOG_MODE, GL11.GL_LINEAR);
            GL11.glFog(GL11.GL_FOG_COLOR, fogColor());
            GL11.glFogf(GL11.GL_FOG_START, (float) (edge * Edge.START * s));
            GL11.glFogf(GL11.GL_FOG_END, (float) (fogEnd(edge) * s));
            if (Boolean.TRUE.equals(Edge.radial)) GL11.glFogi(0x855A, 0x855B);
        }
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, rockVbo);
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
        GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GL11.glDisableClientState(GL11.GL_NORMAL_ARRAY);
        GL11.glVertexPointer(3, GL11.GL_FLOAT, 16, 0L);
        GL11.glColorPointer(4, GL11.GL_UNSIGNED_BYTE, 16, 12L);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, m.verts);
        org.lwjgl.opengl.GL15.glBindBuffer(org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER, 0);
        GL11.glPopClientAttrib();
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glDepthMask(false);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glPopMatrix();
    }

    /** конец тумана края в космосе, блоки */
    static float fogEnd(float edge) {
        return Math.max(edge * FOG_END, ROCK_FADE);
    }

    // шум — точная копия server/src/space.rs (mix, h3, unit, vnoise)
    static long mix(long h) {
        h ^= h >>> 33;
        h *= 0xff51afd7ed558ccdL;
        h ^= h >>> 33;
        h *= 0xc4ceb9fe1a85ec53L;
        return h ^ (h >>> 33);
    }

    static long h3(long x, long y, long z, long seed) {
        return mix(x * 0x9E3779B97F4A7C15L ^ y * 0xC2B2AE3D27D4EB4FL ^ z * 0x165667B19E3779F9L ^ seed);
    }

    static double unit(long h) {
        return (h >>> 11) / (double) (1L << 53);
    }

    static double vnoise(double x, double y, double z, long seed) {
        long xi = (long) Math.floor(x), yi = (long) Math.floor(y), zi = (long) Math.floor(z);
        double sx = sm(x - xi), sy = sm(y - yi), sz = sm(z - zi);
        double x00 = lerp(unit(h3(xi, yi, zi, seed)), unit(h3(xi + 1, yi, zi, seed)), sx);
        double x10 = lerp(unit(h3(xi, yi + 1, zi, seed)), unit(h3(xi + 1, yi + 1, zi, seed)), sx);
        double x01 = lerp(unit(h3(xi, yi, zi + 1, seed)), unit(h3(xi + 1, yi, zi + 1, seed)), sx);
        double x11 = lerp(unit(h3(xi, yi + 1, zi + 1, seed)), unit(h3(xi + 1, yi + 1, zi + 1, seed)), sx);
        return lerp(lerp(x00, x10, sy), lerp(x01, x11, sy), sz);
    }

    static double sm(double t) { return t * t * (3 - 2 * t); }

    static double lerp(double a, double b, double t) { return a + (b - a) * t; }

    // икосфера: 0, 1 и 2 деления (20, 80 и 320 граней)
    static final double[][][] ICO_V = new double[3][][];
    static final int[][] ICO_T = new int[3][];

    static {
        double t = (1 + Math.sqrt(5)) / 2;
        java.util.ArrayList<double[]> v = new java.util.ArrayList<double[]>();
        double[][] base = {{-1, t, 0}, {1, t, 0}, {-1, -t, 0}, {1, -t, 0}, {0, -1, t}, {0, 1, t}, {0, -1, -t}, {0, 1, -t}, {t, 0, -1}, {t, 0, 1}, {-t, 0, -1}, {-t, 0, 1}};
        for (double[] b : base) v.add(norm(b));
        int[] f = {0, 11, 5, 0, 5, 1, 0, 1, 7, 0, 7, 10, 0, 10, 11, 1, 5, 9, 5, 11, 4, 11, 10, 2, 10, 7, 6, 7, 1, 8,
                3, 9, 4, 3, 4, 2, 3, 2, 6, 3, 6, 8, 3, 8, 9, 4, 9, 5, 2, 4, 11, 6, 2, 10, 8, 6, 7, 9, 8, 1};
        ICO_V[0] = v.toArray(new double[0][]);
        ICO_T[0] = f;
        for (int level = 1; level <= 2; level++) {
            java.util.HashMap<Long, Integer> mid = new java.util.HashMap<Long, Integer>();
            int[] nf = new int[f.length * 4];
            for (int i = 0, o = 0; i < f.length; i += 3) {
                int a = f[i], b = f[i + 1], c = f[i + 2];
                int ab = midpoint(v, mid, a, b), bc = midpoint(v, mid, b, c), ca = midpoint(v, mid, c, a);
                int[] q = {a, ab, ca, b, bc, ab, c, ca, bc, ab, bc, ca};
                System.arraycopy(q, 0, nf, o, 12);
                o += 12;
            }
            f = nf;
            ICO_V[level] = v.toArray(new double[0][]);
            ICO_T[level] = f;
        }
    }

    static int midpoint(java.util.ArrayList<double[]> v, java.util.HashMap<Long, Integer> mid, int a, int b) {
        long key = Math.min(a, b) * 100000L + Math.max(a, b);
        Integer m = mid.get(key);
        if (m != null) return m;
        double[] p = v.get(a), q = v.get(b);
        v.add(norm(new double[] {p[0] + q[0], p[1] + q[1], p[2] + q[2]}));
        mid.put(key, v.size() - 1);
        return v.size() - 1;
    }

    // ---------- падающие звёзды ----------

    static final java.util.ArrayList<double[]> meteors = new java.util.ArrayList<double[]>();
    static final Random mrnd = new Random();
    static long lastMeteorNs, nextMeteorNs;

    /** Падающая звезда: {начало x,y,z, направление x,y,z, длина (рад), время старта (нс), длительность (с)}. */
    static void drawMeteors() {
        long now = System.nanoTime();
        if (now >= nextMeteorNs) {
            double[] s = randomDir(mrnd);
            if (s[1] < -0.2) s[1] = -s[1]; // чаще сверху
            s = norm(s);
            double[] t = norm(cross(randomDir(mrnd), s));
            meteors.add(new double[] {s[0], s[1], s[2], t[0], t[1], t[2], Math.toRadians(8 + mrnd.nextDouble() * 14), now, 0.5 + mrnd.nextDouble() * 0.7});
            nextMeteorNs = now + (long) ((1.2 + mrnd.nextDouble() * 3.5) * 1e9);
        }
        if (meteors.isEmpty()) return;
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        for (java.util.Iterator<double[]> it = meteors.iterator(); it.hasNext(); ) {
            double[] m = it.next();
            double life = (now - (long) m[7]) / 1e9 / m[8];
            if (life >= 1) { it.remove(); continue; }
            double head = m[6] * life * 1.6, tail = Math.max(0, head - m[6] * 0.6);
            float fade = (float) Math.sin(Math.PI * life);
            int seg = 12;
            GL11.glLineWidth(2f);
            GL11.glBegin(GL11.GL_LINE_STRIP);
            for (int i = 0; i <= seg; i++) {
                double a = tail + (head - tail) * i / seg;
                double[] p = {m[0] * Math.cos(a) + m[3] * Math.sin(a), m[1] * Math.cos(a) + m[4] * Math.sin(a), m[2] * Math.cos(a) + m[5] * Math.sin(a)};
                GL11.glColor4f(0.85f, 0.92f, 1f, fade * (float) i / seg);
                GL11.glVertex3d(p[0] * R * 0.95, p[1] * R * 0.95, p[2] * R * 0.95);
            }
            GL11.glEnd();
        }
        GL11.glDisable(GL11.GL_LINE_SMOOTH);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    }

    static double[] randomDir(Random r) {
        double z = r.nextDouble() * 2 - 1, t = r.nextDouble() * Math.PI * 2, s = Math.sqrt(1 - z * z);
        return new double[] {s * Math.cos(t), z, s * Math.sin(t)};
    }

    /** точка на большом круге (наклон band[0], поворот band[1]) со смещением off (радианы) */
    static double[] onBand(double t, double off, double[] band) {
        double x = Math.cos(t), y = Math.sin(off), z = Math.sin(t);
        double k = Math.cos(off);
        x *= k;
        z *= k;
        double ci = Math.cos(band[0]), si = Math.sin(band[0]);
        double y2 = y * ci - z * si, z2 = y * si + z * ci;
        double cr = Math.cos(band[1]), sr = Math.sin(band[1]);
        return new double[] {x * cr - z2 * sr, y2, x * sr + z2 * cr};
    }

    static double[] jitter(double[] d, double amount, Random r) {
        double[] j = {d[0] + r.nextGaussian() * amount, d[1] + r.nextGaussian() * amount, d[2] + r.nextGaussian() * amount};
        double l = Math.sqrt(j[0] * j[0] + j[1] * j[1] + j[2] * j[2]);
        return new double[] {j[0] / l, j[1] / l, j[2] / l};
    }

    static float[] starColor(Random r) {
        double t = r.nextDouble();
        if (t < 0.12) return new float[] {0.70f, 0.80f, 1.00f}; // голубые
        if (t < 0.70) return new float[] {1.00f, 1.00f, 1.00f}; // белые
        if (t < 0.88) return new float[] {1.00f, 0.93f, 0.78f}; // жёлтые
        return new float[] {1.00f, 0.72f, 0.55f}; // оранжевые
    }

    /** квадрат с текстурой в направлении d, угловой размер size, поворот rot */
    static void quad(double[] d, double size, double rot, float r, float g, float b, float a, Random rnd) {
        double[] up = Math.abs(d[1]) > 0.9 ? new double[] {1, 0, 0} : new double[] {0, 1, 0};
        double[] u = norm(cross(up, d)), v = cross(d, u);
        double c = Math.cos(rot), s = Math.sin(rot);
        double[] ru = {u[0] * c + v[0] * s, u[1] * c + v[1] * s, u[2] * c + v[2] * s};
        double[] rv = {v[0] * c - u[0] * s, v[1] * c - u[1] * s, v[2] * c - u[2] * s};
        double h = Math.tan(size / 2) * R;
        GL11.glColor4f(r, g, b, a);
        double[][] corner = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};
        for (double[] k : corner) {
            GL11.glTexCoord2d((k[0] + 1) / 2, (k[1] + 1) / 2);
            GL11.glVertex3d(d[0] * R + (ru[0] * k[0] + rv[0] * k[1]) * h, d[1] * R + (ru[1] * k[0] + rv[1] * k[1]) * h,
                    d[2] * R + (ru[2] * k[0] + rv[2] * k[1]) * h);
        }
    }

    /**
     * Сдвиг матрицы вида (column-major) в координаты мира: решение M·p = c, M — 3×3 часть, c — сдвиг. Для чистого
     * поворота это Mᵀ·c; при переходе в M ещё масштаб поля зрения (Planet.Anim, glScalef(k, k, 1)).
     */
    static double[] eyeOffset(java.nio.FloatBuffer mv) {
        double a = mv.get(0), b = mv.get(4), c = mv.get(8), d = mv.get(1), e = mv.get(5), f = mv.get(9), g = mv.get(2), h = mv.get(6), i = mv.get(10);
        double t0 = mv.get(12), t1 = mv.get(13), t2 = mv.get(14);
        double ia = e * i - f * h, ib = c * h - b * i, ic = b * f - c * e;
        double id = f * g - d * i, ie = a * i - c * g, iff = c * d - a * f;
        double ig = d * h - e * g, ih = b * g - a * h, ii = a * e - b * d;
        double det = a * ia + b * id + c * ig;
        if (!(Math.abs(det) > 1e-12)) return new double[] {0, 0, 0};
        return new double[] {(ia * t0 + ib * t1 + ic * t2) / det, (id * t0 + ie * t1 + iff * t2) / det, (ig * t0 + ih * t1 + ii * t2) / det};
    }

    static double[] cross(double[] a, double[] b) {
        return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    static double[] norm(double[] a) {
        double l = Math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]);
        return new double[] {a[0] / l, a[1] / l, a[2] / l};
    }

    // ---------- текстуры (процедурные) ----------

    /** мягкое облако: спад к краю × шум */
    static byte[] cloud(int n, long seed) {
        byte[] px = new byte[n * n * 4];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                double dx = (x + 0.5) / n * 2 - 1, dy = (y + 0.5) / n * 2 - 1;
                double r = Math.sqrt(dx * dx + dy * dy);
                double fall = Math.max(0, 1 - r);
                fall = fall * fall * (3 - 2 * fall);
                double f = fbm(x / (double) n * 4, y / (double) n * 4, seed);
                double a = fall * Math.pow(0.35 + 0.65 * f, 1.6);
                put(px, (y * n + x) * 4, a);
            }
        }
        return px;
    }

    /** свечение: гаусс */
    static byte[] glow(int n) {
        byte[] px = new byte[n * n * 4];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                double dx = (x + 0.5) / n * 2 - 1, dy = (y + 0.5) / n * 2 - 1;
                double r2 = dx * dx + dy * dy;
                double a = r2 >= 1 ? 0 : Math.exp(-r2 * 6) * (1 - r2);
                put(px, (y * n + x) * 4, a);
            }
        }
        return px;
    }

    static void put(byte[] px, int at, double a) {
        px[at] = px[at + 1] = px[at + 2] = (byte) 255;
        px[at + 3] = (byte) Math.round(Math.max(0, Math.min(1, a)) * 255);
    }

    static double fbm(double x, double y, long seed) {
        double v = 0, amp = 0.5, sum = 0;
        for (int o = 0; o < 5; o++) {
            v += noise(x, y, seed + o) * amp;
            sum += amp;
            x *= 2;
            y *= 2;
            amp *= 0.5;
        }
        return v / sum;
    }

    static double noise(double x, double y, long seed) {
        int xi = (int) Math.floor(x), yi = (int) Math.floor(y);
        double fx = x - xi, fy = y - yi;
        fx = fx * fx * (3 - 2 * fx);
        fy = fy * fy * (3 - 2 * fy);
        double a = hash(xi, yi, seed), b = hash(xi + 1, yi, seed), c = hash(xi, yi + 1, seed), d = hash(xi + 1, yi + 1, seed);
        return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fy;
    }

    static double hash(int x, int y, long seed) {
        long h = x * 374761393L + y * 668265263L + seed * 2147483647L;
        h = (h ^ (h >>> 13)) * 1274126177L;
        return ((h ^ (h >>> 16)) & 0xFFFFFF) / (double) 0xFFFFFF;
    }

    static int texture(byte[] rgba) {
        int n = (int) Math.sqrt(rgba.length / 4);
        ByteBuffer buf = BufferUtils.createByteBuffer(rgba.length);
        buf.put(rgba).flip();
        int id = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, n, n, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
        return id;
    }

    private Space() {}
}
