package honoka.loader26.kit;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;

/**
 * Kit 1.8.9 (loader/src/mc189/loader/Kit.java) на 26.4.1: тот же открытый API, им окна модулей 1.8.9 (регионы, роли,
 * стойки, НПС, голограммы) перенесены почти дословно. Рисовать — внутри begin(масштаб) … end(); координаты — единицы
 * интерфейса, цвета — ARGB, у надписей — RGB. Рисование идёт через kit.GL11 → элементы GuiRenderState.
 */
public final class Kit {
    public static final int VERSION = 2;
    /** Виды кнопок. */
    public static final int NORMAL = Ui.B_NORMAL, PRIMARY = Ui.B_PRIMARY, DANGER = Ui.B_DANGER, OFF = Ui.B_OFF;

    final String id;

    public Kit(String id) {
        this.id = id;
    }

    // ---------- связь и окна ----------

    /** Канал 1.8.9 → канал honoka:… загрузчика 26 (CHANNELS.md). */
    static final Map<String, String> CH = Map.of("MC189|Regions", "regions", "MC189|Roles", "roles", "MC189|NpcEd", "npced",
        "MC189|StandEd", "standed", "MC189|HoloEd", "holoed", "MC189|HeadQ", "headq");
    /** Проверка без игры: пакеты сюда, «канал␟тело». */
    public static List<String> sink;
    /** Как отправлять в игре (Channels.send загрузчика); задаёт Admin. */
    public static java.util.function.BiConsumer<String, byte[]> out;
    /** Оповещение справа сверху (Channels.toast загрузчика); задаёт Admin. */
    public static java.util.function.BiConsumer<String, String> notice;

    public void send(String channel, byte[] data) {
        String ch = CH.getOrDefault(channel, channel);
        if (sink != null) {
            sink.add(ch + "\u241f" + new String(data, java.nio.charset.StandardCharsets.UTF_8));
            return;
        }
        if (out != null) out.accept(ch, data);
    }

    /** Журнал загрузчика (Log.line / Log.error); задаёт Admin, проверка — своё. */
    public static java.util.function.Consumer<String> logOut = System.out::println;
    public static java.util.function.BiConsumer<String, Throwable> errOut = (s, t) -> {
        System.err.println(s);
        t.printStackTrace();
    };

    public void log(String s) {
        logOut.accept("[" + id + "] " + s);
    }

    static boolean warned;

    /** Ошибка рисования или ввода: в журнал один раз (кадр за кадром не сыпать). */
    static void warn(String what, Throwable t) {
        if (warned && !Gfx.headless) return;
        warned = true;
        errOut.accept("окно: " + what, t);
    }

    /** Папка модуля для своих файлов: <игра>/mc189/modules/<id>. */
    public File dir() {
        File home = Gfx.headless ? new File(System.getProperty("java.io.tmpdir")) : Minecraft.getInstance().gameDirectory;
        File d = new File(home, "mc189/modules/" + id);
        d.mkdirs();
        return d;
    }

    /** 20 раз в секунду, пока открыто окно (kit.every 1.8.9). */
    public static final List<Runnable> ticks = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** Открытое окно (null — нет). */
    static Window current;

    public void open(Window w) {
        WindowScreen.open(w);
    }

    public void close(Window w) {
        WindowScreen.close(w);
    }

    public Window current() {
        return current;
    }

    /** Открыт экран игры (инвентарь, чат) — своё окно поверх не открывать. */
    public boolean busy() {
        if (Gfx.headless) return false;
        var s = Minecraft.getInstance().gui.screen();
        return s != null && !(s instanceof WindowScreen);
    }

    /** Оповещение справа сверху: ok, info, warn, no. */
    public void toast(String kind, String title, String text) {
        if (notice != null) notice.accept(title, text);
    }

    // ---------- клавиши ----------

    public boolean ctrl() {
        return !Gfx.headless && Minecraft.getInstance().hasControlDown();
    }

    public boolean shift() {
        return !Gfx.headless && Minecraft.getInstance().hasShiftDown();
    }

    public String clipboard() {
        String s = Gfx.headless ? null : Minecraft.getInstance().keyboardHandler.getClipboard();
        return s == null ? "" : s;
    }

    /** Положение камеры {x, y, z} (стоек и голограмм в мире). */
    public double[] camera(float pt) {
        if (Gfx.headless) return new double[3];
        var p = Minecraft.getInstance().gameRenderer.mainCamera().position();
        return new double[] {p.x, p.y, p.z};
    }

    /** Поворот камеры {yaw, pitch}, градусы. */
    public static float[] view() {
        if (Gfx.headless) return new float[2];
        var c = Minecraft.getInstance().gameRenderer.mainCamera();
        return new float[] {c.yRot(), c.xRot()};
    }

    // ---------- рисование ----------

    /** Масштаб интерфейса для окна высотой h: по высоте выходит не меньше 340 единиц. */
    public int scale(int h) {
        return Ui.windowScale(h);
    }

    public void begin(double scale) {
        GL11.glPushMatrix();
        GL11.glScaled(scale, scale, 1);
        Ui.flat();
    }

    public void end() {
        GL11.glPopMatrix();
    }

    /** Свои сдвиги внутри begin…end (в 1.8.9 модули звали GL11 напрямую). */
    public void push() {
        GL11.glPushMatrix();
    }

    public void pop() {
        GL11.glPopMatrix();
    }

    public void translate(double x, double y) {
        GL11.glTranslated(x, y, 0);
    }

    public void scaleBy(double k) {
        GL11.glScaled(k, k, 1);
    }

    /**
     * Рисовать только внутри прямоугольника (единицы интерфейса, масштаб и высота окна — те же, что у begin). Как glScissor
     * 1.8.9 — заменяет прошлую обрезку, а не вкладывается.
     */
    public void clip(double x, double y, double w, double h, double scale, int windowH) {
        double k = Gfx.guiScale;
        GL11.scissor = new double[] {Math.round(x * scale) / k, Math.round(y * scale) / k, Math.round((x + w) * scale) / k, Math.round((y + h) * scale) / k};
    }

    public void unclip() {
        GL11.scissor = null;
    }

    public void rect(double x, double y, double w, double h, int argb) {
        Ui.flat();
        Ui.rect(x, y, w, h, argb);
    }

    /** Четыре угла своим цветом: лево-верх, право-верх, право-низ, лево-низ. */
    public void quad(double x, double y, double w, double h, int lt, int rt, int rb, int lb) {
        Ui.flat();
        GL11.glShadeModel(GL11.GL_SMOOTH);
        GL11.glBegin(GL11.GL_QUADS);
        Ui.color(lt);
        GL11.glVertex2d(x, y);
        Ui.color(lb);
        GL11.glVertex2d(x, y + h);
        Ui.color(rb);
        GL11.glVertex2d(x + w, y + h);
        Ui.color(rt);
        GL11.glVertex2d(x + w, y);
        GL11.glEnd();
        GL11.glShadeModel(GL11.GL_FLAT);
    }

    /** Большая панель с названием, как у меню режимов. */
    public void panel(String title, int x, int y, int w, int h) {
        Look.panel(null, title, x, y, w, h);
    }

    /** Малая подложка с рамкой. */
    public void box(double x, double y, double w, double h, double alpha) {
        Look.box(x, y, w, h, Look.TOP, Look.BOT, Look.EDGE, alpha);
    }

    /** Углубление: поле ввода, место под предмет. */
    public void well(double x, double y, double w, double h, boolean focus) {
        Look.well(x, y, w, h, focus);
    }

    public void button(String label, int x, int y, int w, int h, int style, boolean hover) {
        Look.button(null, label, x, y, w, h, style, hover);
    }

    public void text(String s, double x, double y, int rgb) {
        Ui.text(null, s, x, y, rgb);
        Ui.flat();
    }

    public int width(String s) {
        return Ui.width(null, s);
    }

    public String fit(String s, int w) {
        return Ui.fit(null, s, w);
    }

    // ---------- свои картинки ----------

    /** Текстура из точек ARGB; удалить — free. */
    public int texture(int[] argb, int w, int h, boolean smooth) {
        return GL11.texture(argb, w, h, smooth);
    }

    public void image(int tex, double x, double y, double w, double h, int argb) {
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        Ui.color(argb);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0, 0);
        GL11.glVertex2d(x, y);
        GL11.glTexCoord2f(0, 1);
        GL11.glVertex2d(x, y + h);
        GL11.glTexCoord2f(1, 1);
        GL11.glVertex2d(x + w, y + h);
        GL11.glTexCoord2f(1, 0);
        GL11.glVertex2d(x + w, y);
        GL11.glEnd();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        Ui.flat();
    }

    public void free(int tex) {
        GL11.glDeleteTextures(tex);
    }

    // ---------- предметы игры ----------

    /** Предмет: wear — куда надевается (0 голова … 3 ботинки, −1 — никуда), dye — кожаная броня, красится. */
    public static final class Item {
        public final int id, damage, wear;
        public final String name;
        public final boolean dye;

        public Item(int id, int damage, String name, int wear, boolean dye) {
            this.id = id;
            this.damage = damage;
            this.name = name;
            this.wear = wear;
            this.dye = dye;
        }
    }

    private static List<Item> items;

    /** Все предметы игры (и свои) — по порядку номеров 1.8.9, с названиями на языке игры (Items26 — перевод номеров). */
    public List<Item> items() {
        if (items != null) return items;
        try {
            items = Items26.list();
        } catch (Throwable t) {
            warn("список предметов", t);
            items = new ArrayList<>();
        }
        return items;
    }

    /**
     * Нарисовать предметы разом: по 6 чисел на предмет — id, вариант, цвет RGB (−1 — обычный), блеск 0/1, x, y; size — сторона
     * клетки. Пустышка {-1, …} (в 1.8.9 — сброс кэша GL) пропускается.
     */
    public void drawItems(double[] list, double size) {
        for (int i = 0; i + 5 < list.length; i += 6) {
            if (list[i] < 0) continue;
            try {
                Gfx.item(Items26.stack((int) list[i], (int) list[i + 1], (int) list[i + 2], list[i + 3] != 0), list[i + 4], list[i + 5], size);
            } catch (Throwable t) {
                warn("предметы", t);
            }
        }
    }

    /** Головы по хэшу картинки скина (как HokaStand.heads 1.8.9): xy — по паре на голову. */
    public void heads(String[] hashes, double[] xy, double size) {
        for (int i = 0; i < hashes.length && 2 * i + 1 < xy.length; i++) {
            try {
                Gfx.item(Items26.head(hashes[i]), xy[2 * i], xy[2 * i + 1], size);
            } catch (Throwable t) {
                warn("головы", t);
            }
        }
    }
}
