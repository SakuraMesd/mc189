package honoka.loader26.kit;

import java.io.File;
import java.util.List;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Всё, что клиент 26.4.1 даёт модулю с сервера (Kit 1.8.9 версии 2, docs/MODULES26.md): связь, окна, рисование в стиле меню
 * режимов, предметы игры, жизнь модуля в игре (тик, поверх игры, клавиши) и правки методов на ходу (before/after).
 * Рисование и окна — существующий {@link Kit} (тот же API, что у окон 1.8.9), он же — {@link #kit}.
 * Методы не убирать и не менять: ими пользуются модули, выпущенные раньше. Новое — дописывать и поднимать {@link #VERSION}.
 * Каналы — как в 1.8.9 («MC189|Hello») или 26 («honoka:hello», «hello»): по сети идут как honoka:&lt;имя в нижнем регистре&gt;.
 */
public final class ModKit {
    /** Что умеет этот клиент; модуль может сверить. */
    public static final int VERSION = 2;
    /** Виды кнопок. */
    public static final int NORMAL = Kit.NORMAL, PRIMARY = Kit.PRIMARY, DANGER = Kit.DANGER, OFF = Kit.OFF;

    /** Загрузчик модулей (ClientMods); задаёт он сам. */
    public interface Host {
        void listen(String id, String ch, Handler h, boolean take);

        void send(String ch, byte[] data);

        void every(String id, Runnable r);

        void drawing(String id, boolean hud, Draw d);

        void key(String id, int code, Runnable r);

        Class<?> game(String id, String name) throws Exception;

        void hook(String id, String cls, String method, String desc, Before b, After a);

        boolean canHook();

        void opened(String id, Window w);

        void toast(String kind, String title, String text);
    }

    public static Host host;

    final String id;
    /** Рисование и окна — Kit окон 1.8.9 на 26.4.1. */
    public final Kit kit;

    public ModKit(String id) {
        this.id = id;
        this.kit = new Kit(id);
    }

    /** Имя канала 26 (путь после honoka:) по имени 1.8.9 или 26. */
    public static String channel(String ch) {
        int bar = ch.indexOf('|');
        if (bar >= 0) ch = ch.substring(bar + 1);
        else if (ch.startsWith("honoka:")) ch = ch.substring(7);
        return ch.toLowerCase(java.util.Locale.ROOT);
    }

    // ---------- для загрузчика: кадр поверх игры и окно ----------

    /** Кадр рисования Kit поверх игры (g == null — проверка без окна). */
    public static void frame(GuiGraphicsExtractor g, Runnable r) {
        Gfx.begin(g);
        try {
            r.run();
        } finally {
            Gfx.end();
        }
    }

    /** Открытое окно Kit (null — нет). */
    public static Window shown() {
        return Kit.current;
    }

    /** Закрыть окно (как Screens.close 1.8.9). */
    public static void shut(Window w) {
        WindowScreen.close(w);
    }

    // ---------- связь и окна ----------

    /** Сообщения сервера на канале. */
    public interface Handler {
        void got(byte[] data) throws Exception;
    }

    public void listen(String channel, Handler h) {
        if (host != null) host.listen(id, channel, h, false);
    }

    public void send(String channel, byte[] data) {
        if (Kit.sink != null) {
            Kit.sink.add(channel(channel) + "\u241f" + new String(data, java.nio.charset.StandardCharsets.UTF_8));
            return;
        }
        if (host != null) host.send(channel(channel), data);
    }

    public void log(String s) {
        kit.log(s);
    }

    /** Папка модуля для своих файлов: &lt;игра&gt;/mc189/modules/&lt;id&gt;. */
    public File dir() {
        return kit.dir();
    }

    public void open(Window w) {
        if (host != null) host.opened(id, w);
        kit.open(w);
    }

    public void close(Window w) {
        kit.close(w);
    }

    public Window current() {
        return kit.current();
    }

    /** Открыт экран игры (инвентарь, чат) — своё окно поверх не открывать. */
    public boolean busy() {
        return kit.busy();
    }

    /** Оповещение справа сверху: ok, info, warn, no. */
    public void toast(String kind, String title, String text) {
        if (host != null) host.toast(kind, title, text);
        else kit.toast(kind, title, text);
    }

    // ---------- с версии 2: жизнь модуля в игре, правки загрузчика и самой игры ----------

    /** Забрать канал у загрузчика: сообщения сервера на нём разберёт модуль, встроенный разбор молчит, пока модуль работает. */
    public void take(String channel, Handler h) {
        if (host != null) host.listen(id, channel, h, true);
    }

    /** 20 раз в секунду, пока игрок в мире. */
    public void every(Runnable r) {
        if (host != null) host.every(id, r);
    }

    /** Рисование каждый кадр: w и h — окно в пикселях, pt — доля тика. */
    public interface Draw {
        void draw(int w, int h, float pt) throws Exception;
    }

    /** Поверх игры, в пикселях окна; дальше — begin(масштаб) … end(), как в окнах. */
    public void hud(Draw d) {
        if (host != null) host.drawing(id, true, d);
    }

    /** В мире (в 26.4.1 пока не рисуется: Kit — только 2D; один раз пишет в журнал). */
    public void world(Draw d) {
        if (host != null) host.drawing(id, false, d);
    }

    public double[] camera(float pt) {
        return kit.camera(pt);
    }

    /** Клавиша (код LWJGL 1.8.9) нажата, когда не открыт ни один экран. */
    public void key(int code, Runnable r) {
        if (host != null) host.key(id, code, r);
    }

    /** Свой класс, которому нужны классы игры: загрузить рядом с игрой. Закроется сам. */
    public Class<?> game(String name) throws Exception {
        return host.game(id, name);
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

    /** Можно ли править методы (агент дал retransform). */
    public boolean canHook() {
        return host != null && host.canHook();
    }

    /**
     * Свой код в начале любого метода загрузчика или игры 26.4.1, прямо во время игры:
     * before("net/minecraft/client/gui/Gui", "extractRenderState", "(…)V", …). Имена — настоящие. Снимется вместе с модулем.
     * Не для методов, которые зовут тысячи раз за кадр.
     */
    public void before(String cls, String method, String desc, Before b) {
        host.hook(id, cls, method, desc, b, null);
    }

    /** То же — перед каждым выходом из метода. */
    public void after(String cls, String method, String desc, After a) {
        host.hook(id, cls, method, desc, null, a);
    }

    // ---------- клавиши ----------

    public boolean ctrl() {
        return kit.ctrl();
    }

    public boolean shift() {
        return kit.shift();
    }

    public String clipboard() {
        return kit.clipboard();
    }

    // ---------- рисование (Kit) ----------

    /** Масштаб интерфейса для окна высотой h: по высоте выходит не меньше 340 единиц. */
    public int scale(int h) {
        return kit.scale(h);
    }

    public void begin(double scale) {
        kit.begin(scale);
    }

    public void end() {
        kit.end();
    }

    public void push() {
        kit.push();
    }

    public void pop() {
        kit.pop();
    }

    public void translate(double x, double y) {
        kit.translate(x, y);
    }

    public void scaleBy(double k) {
        kit.scaleBy(k);
    }

    public void clip(double x, double y, double w, double h, double scale, int windowH) {
        kit.clip(x, y, w, h, scale, windowH);
    }

    public void unclip() {
        kit.unclip();
    }

    public void rect(double x, double y, double w, double h, int argb) {
        kit.rect(x, y, w, h, argb);
    }

    /** Четыре угла своим цветом: лево-верх, право-верх, право-низ, лево-низ. */
    public void quad(double x, double y, double w, double h, int lt, int rt, int rb, int lb) {
        kit.quad(x, y, w, h, lt, rt, rb, lb);
    }

    /** Большая панель с названием, как у меню режимов. */
    public void panel(String title, int x, int y, int w, int h) {
        kit.panel(title, x, y, w, h);
    }

    public void box(double x, double y, double w, double h, double alpha) {
        kit.box(x, y, w, h, alpha);
    }

    public void well(double x, double y, double w, double h, boolean focus) {
        kit.well(x, y, w, h, focus);
    }

    public void button(String label, int x, int y, int w, int h, int style, boolean hover) {
        kit.button(label, x, y, w, h, style, hover);
    }

    public void text(String s, double x, double y, int rgb) {
        kit.text(s, x, y, rgb);
    }

    public int width(String s) {
        return kit.width(s);
    }

    public String fit(String s, int w) {
        return kit.fit(s, w);
    }

    /** Текстура из точек ARGB; удалить — free. */
    public int texture(int[] argb, int w, int h, boolean smooth) {
        return kit.texture(argb, w, h, smooth);
    }

    public void image(int tex, double x, double y, double w, double h, int argb) {
        kit.image(tex, x, y, w, h, argb);
    }

    public void free(int tex) {
        kit.free(tex);
    }

    // ---------- предметы игры ----------

    public List<Kit.Item> items() {
        return kit.items();
    }

    public void drawItems(double[] list, double size) {
        kit.drawItems(list, size);
    }
}
