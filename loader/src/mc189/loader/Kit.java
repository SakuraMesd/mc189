package mc189.loader;

import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Всё, что клиент даёт модулю с сервера (docs/CLIENT-MODULES.md): связь, окна, рисование в стиле меню режимов, предметы игры.
 * Методы не убирать и не менять: ими пользуются модули, выпущенные раньше. Новое — дописывать и поднимать {@link #VERSION}.
 * Рисовать — внутри begin(масштаб) … end(); координаты — единицы интерфейса, цвета — ARGB, у надписей — RGB.
 */
public final class Kit {
    /** Что умеет этот клиент; модуль может сверить. */
    public static final int VERSION = 2;
    /** Виды кнопок. */
    public static final int NORMAL = Ui.B_NORMAL, PRIMARY = Ui.B_PRIMARY, DANGER = Ui.B_DANGER, OFF = Ui.B_OFF;

    final String id;

    Kit(String id) {
        this.id = id;
    }

    // ---------- связь и окна ----------

    /** Сообщения сервера на канале (MC189|…, до 20 знаков). */
    public interface Handler {
        void got(byte[] data) throws Exception;
    }

    public void listen(String channel, Handler h) {
        ClientMods.listen(id, channel, h);
    }

    public void send(String channel, byte[] data) {
        if (Screens.sink != null) {
            Screens.sink.add(data);
            return;
        }
        try {
            Object h = Tall.session == null ? null : Tall.session.get();
            if (h != null) Tall.sendBytes(h, channel, data);
        } catch (Throwable t) {
            log("отправка: " + t);
        }
    }

    public void log(String s) {
        System.out.println("[" + id + "] " + s);
    }

    /** Папка модуля для своих файлов. */
    public File dir() {
        File d = new File(net.minecraft.launchwrapper.Launch.minecraftHome, "mc189/modules/" + id);
        d.mkdirs();
        return d;
    }

    public void open(Window w) {
        ClientMods.opened(id, w);
        Screens.open(w);
    }

    public void close(Window w) {
        Screens.close(w);
    }

    public Window current() {
        return Screens.current;
    }

    /** Открыт экран игры (инвентарь, чат) — своё окно поверх не открывать. */
    public boolean busy() {
        return !Screens.headless && Screens.otherScreen();
    }

    /** Оповещение справа сверху: ok, info, warn, no. */
    public void toast(String kind, String title, String text) {
        Notices.add(kind, title, text);
    }

    // ---------- с версии 2: жизнь модуля в игре, правки загрузчика и самой игры ----------

    /** Забрать канал у загрузчика: сообщения сервера на нём разберёт модуль, встроенный разбор молчит, пока модуль работает. */
    public void take(String channel, Handler h) {
        ClientMods.take(id, channel, h);
    }

    /** 20 раз в секунду, пока игрок в мире. */
    public void every(Runnable r) {
        ClientMods.every(id, r);
    }

    /** Рисование каждый кадр: w и h — окно в пикселях, pt — доля тика. */
    public interface Draw {
        void draw(int w, int h, float pt) throws Exception;
    }

    /** Поверх игры, в пикселях окна; дальше — begin(масштаб) … end(), как в окнах. */
    public void hud(Draw d) {
        ClientMods.drawing(id, true, d);
    }

    /** В мире: матрицы игры, начало — у камеры (положение камеры — {@link #camera}). */
    public void world(Draw d) {
        ClientMods.drawing(id, false, d);
    }

    public double[] camera(float pt) throws Exception {
        return Space.camera(pt);
    }

    /** Клавиша (код LWJGL) нажата, когда не открыт ни один экран. */
    public void key(int code, Runnable r) {
        ClientMods.key(id, code, r);
    }

    /** Свой класс без пакета, которому нужны классы игры (они тоже без пакета): загрузить поверх игры. Закроется сам. */
    public Class<?> game(String name) throws Exception {
        return ClientMods.game(id, name);
    }

    /** Ответ {@link Before}: пусть метод работает дальше. */
    public static final Object GO = new Object();

    public interface Before {
        /** self — объект (null у static), args можно менять. Вернуть {@link #GO} — метод работает дальше, иначе метод вернёт это (void — null). */
        Object at(Object self, Object[] args) throws Throwable;
    }

    public interface After {
        /** result — что метод возвращает (void — null); вернуть его или своё того же типа. */
        Object at(Object self, Object result) throws Throwable;
    }

    /** Можно ли править методы: лаунчер выпуска 42 и новее. */
    public boolean canHook() {
        return Hot.can();
    }

    /**
     * Свой код в начале любого метода загрузчика или игры 1.8.9, прямо во время игры: before("bky", "a", "(Lpr;FFFFFFF)V", …).
     * Имена — как в классах. Снимется вместе с модулем. Не для методов, которые зовут тысячи раз за кадр.
     */
    public void before(String cls, String method, String desc, Before b) {
        ClientMods.hook(id, cls, method, desc, b, null);
    }

    /** То же — перед каждым выходом из метода. */
    public void after(String cls, String method, String desc, After a) {
        ClientMods.hook(id, cls, method, desc, null, a);
    }

    // ---------- клавиши ----------

    public boolean ctrl() {
        return !Screens.headless && (Keyboard.isKeyDown(Keyboard.KEY_LCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL) || Keyboard.isKeyDown(Keyboard.KEY_LMETA));
    }

    public boolean shift() {
        return !Screens.headless && (Keyboard.isKeyDown(Keyboard.KEY_LSHIFT) || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT));
    }

    public String clipboard() {
        String s = Screens.headless ? null : org.lwjgl.Sys.getClipboard();
        return s == null ? "" : s;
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

    /** Рисовать только внутри прямоугольника (единицы интерфейса, масштаб и высота окна — те же, что у begin). */
    public void clip(double x, double y, double w, double h, double scale, int windowH) {
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor((int) Math.round(x * scale), (int) Math.round(windowH - (y + h) * scale), (int) Math.round(w * scale), (int) Math.round(h * scale));
    }

    public void unclip() {
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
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

    private Object font() throws Exception {
        return Screens.font();
    }

    /** Большая панель с названием, как у меню режимов. */
    public void panel(String title, int x, int y, int w, int h) throws Exception {
        Look.panel(font(), title, x, y, w, h);
    }

    /** Малая подложка с рамкой. */
    public void box(double x, double y, double w, double h, double alpha) {
        Look.box(x, y, w, h, Look.TOP, Look.BOT, Look.EDGE, alpha);
    }

    /** Углубление: поле ввода, место под предмет. */
    public void well(double x, double y, double w, double h, boolean focus) {
        Look.well(x, y, w, h, focus);
    }

    public void button(String label, int x, int y, int w, int h, int style, boolean hover) throws Exception {
        Look.button(font(), label, x, y, w, h, style, hover);
    }

    public void text(String s, double x, double y, int rgb) throws Exception {
        Ui.text(font(), s, x, y, rgb);
        Ui.flat();
    }

    public int width(String s) throws Exception {
        return Ui.width(font(), s);
    }

    public String fit(String s, int w) throws Exception {
        return Ui.fit(font(), s, w);
    }

    // ---------- свои картинки ----------

    /** Текстура из точек ARGB; удалить — free. */
    public int texture(int[] argb, int w, int h, boolean smooth) {
        BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        im.setRGB(0, 0, w, h, argb, 0, w);
        int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int t = HoloText.uploadInto(GL11.glGenTextures(), im, smooth);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, prev);
        return t;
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

        Item(int id, int damage, String name, int wear, boolean dye) {
            this.id = id;
            this.damage = damage;
            this.name = name;
            this.wear = wear;
            this.dye = dye;
        }
    }

    private static List<Item> items;
    private static Method mList, mItems;
    /** Проверка без игры: свой RenderItem. */
    static Object testRender;

    private static Method helper(String name) throws Exception {
        for (Method m : Class.forName("Mc189Kit", true, Items.cl()).getMethods()) if (m.getName().equals(name)) return m;
        throw new NoSuchMethodException(name);
    }

    /** Все предметы игры (и свои) — как во вкладках творчества, по порядку номеров, с названиями на языке игры. */
    public List<Item> items() {
        if (items != null) return items;
        List<Item> r = new ArrayList<Item>();
        try {
            if (mList == null) mList = helper("list");
            for (Object o : (List<?>) mList.invoke(null)) {
                Object[] q = (Object[]) o;
                r.add(new Item((Integer) q[0], (Integer) q[1], (String) q[2], (Integer) q[3], (Boolean) q[4]));
            }
            items = r;
        } catch (Throwable t) {
            log("список предметов: " + t);
        }
        return r;
    }

    /**
     * Нарисовать предметы разом: по 6 чисел на предмет — id, вариант, цвет RGB (−1 — обычный), блеск 0/1, x, y; size — сторона
     * клетки. Много вызовов по одному — медленно.
     */
    public void drawItems(double[] list, double size) {
        if (list.length == 0) return;
        try {
            if (mItems == null) mItems = helper("draw");
            int prev = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            java.nio.IntBuffer vp = org.lwjgl.BufferUtils.createIntBuffer(16);
            GL11.glGetInteger(GL11.GL_VIEWPORT, vp);
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            // у предметов есть глубина (игра рисует их на высоте 100 и выше), а у окон её почти нет
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPushMatrix();
            GL11.glLoadIdentity();
            GL11.glOrtho(0, vp.get(2), vp.get(3), 0, -2000, 2000);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glDepthMask(true);
            GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
            try {
                mItems.invoke(null, testRender, list, size);
            } finally {
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopAttrib();
                Ships.restoreGs(prev);
                Ui.resetColorCache();
                Ui.flat();
            }
        } catch (Throwable t) {
            if (!warned) log("предметы не нарисовать: " + t + (t.getCause() == null ? "" : " / " + t.getCause()));
            warned = true;
        }
    }

    private static boolean warned;
}
