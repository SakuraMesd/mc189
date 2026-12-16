package mc189.loader;

import net.minecraft.launchwrapper.Launch;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.List;
import java.util.function.Function;

/**
 * Окна интерфейса v1 (docs/UI-V1.md): экран игры Mc189Screen (GuiScreen без паузы, курсор мыши) показывает одно
 * окно {@link Window}; сюда же — канал сервера и клавиши M (навигатор, в космосе) и H (ангар — просим у сервера).
 *
 *   S→C MC189|Ui:  1 SHOW string json | 2 CLOSE string id | 3 NATIVE string id ("navigator")
 *   C→S MC189|UiC: 1 OPEN string id | 2 SELECT string окно, string ключ | 3 BUTTON string окно, string кнопка,
 *                  string ключ ("" — нет; вкладка — "tab:&lt;id&gt;") | 4 CLOSED string окно
 * Строки — varint-длина + UTF-8. SHOW окна с тем же id, что открыто, — обновление (выбор и прокрутка сохраняются).
 */
final class Screens {
    static final int S_SHOW = 1, S_CLOSE = 2, S_NATIVE = 3;
    static final int C_OPEN = 1, C_SELECT = 2, C_BUTTON = 3, C_CLOSED = 4;
    static final int MAX_JSON = 30000;

    /** Открытое окно (null — нет). */
    static Window current;
    /** Обработчик показанного экрана Mc189Screen и сам экран. */
    static Host host;
    static Object hostScreen;
    /** Проверка без игры (Verify): окна не показываются экраном, пакеты — в sink, шрифт — testFont. */
    static boolean headless;
    static List<byte[]> sink;
    static Object testFont;

    static void reset() {
        current = null;
        host = null;
        hostScreen = null;
    }

    // ---------- открыть / закрыть ----------

    static Method mDisplay;

    /** Показать окно (прошлое окно закрывается — серверному уходит CLOSED). */
    static void open(Window w) {
        Window old = current;
        if (old == w) return;
        current = w;
        if (headless) {
            if (old != null) old.close();
            return;
        }
        try {
            Ships.ensure();
            Object mc = Ships.mc();
            Object scr = Ships.fScreen.get(mc);
            if (scr != null && scr == hostScreen && host != null) { // наш экран уже показан — подменить окно
                host.win = w;
                if (old != null) old.close();
                return;
            }
            Host oldHost = host; // наш прошлый экран при замене получит onGuiClosed — прошлое окно закроем сами
            if (oldHost != null) oldHost.win = null;
            Host h = new Host();
            h.win = w;
            Object s = Class.forName("Mc189Screen", true, Launch.classLoader).getConstructor(Function.class).newInstance(h);
            host = h;
            hostScreen = s;
            display(mc, s); // прошлый экран игры получит onGuiClosed
            if (old != null) old.close();
        } catch (Throwable t) {
            current = null;
            warn("открыть окно", t);
        }
    }

    static void display(Object mc, Object screen) throws Exception {
        if (mDisplay == null) {
            mDisplay = Tall.cMc.getDeclaredMethod("a", Class.forName("axu", false, Launch.classLoader));
            mDisplay.setAccessible(true);
        }
        mDisplay.invoke(mc, screen);
    }

    /** Закрыть окно w, если оно открыто (экран игры закрывается, окно получает close()). */
    static void close(Window w) {
        if (current != w || w == null) return;
        if (headless) {
            current = null;
            w.close();
            return;
        }
        try {
            Object mc = Ships.mc();
            if (Ships.fScreen.get(mc) == hostScreen) {
                display(mc, null); // → onGuiClosed → Host «closed» → w.close()
                return;
            }
        } catch (Throwable t) {
            warn("закрыть окно", t);
        }
        current = null; // экран уже не наш — просто забыть
        w.close();
    }

    static Method mHealth;

    static boolean playerDead() {
        try {
            Object pl = Tall.fMcPlayer.get(Tall.fMcInst.get(null));
            if (pl == null) return true;
            if (mHealth == null) mHealth = Class.forName("pr", false, Launch.classLoader).getMethod("bn");
            return (Float) mHealth.invoke(pl) <= 0f;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Связь с Mc189Screen: события {имя, аргументы…}; координаты мыши — из LWJGL, в пикселях окна. */
    static final class Host implements Function<Object[], Object> {
        Window win;

        @Override
        public Object apply(Object[] e) {
            Window w = win;
            if (w == null) return null;
            try {
                String ev = (String) e[0];
                int dw = Display.getWidth(), dh = Display.getHeight();
                if (ev.equals("tick")) {
                    // смерть: окно закрыть — иначе оно закрывает экран смерти (игра откроет его сама)
                    if (playerDead()) close(w);
                    return null;
                }
                if (ev.equals("closed")) {
                    win = null;
                    if (current == w) current = null;
                    mWas = hWas = kWas = zWas = xWas = true; // клавиша, закрывшая окно, ещё зажата — не открыть снова
                    w.close();
                    return null;
                }
                w.size(dw, dh);
                if (ev.equals("draw")) {
                    draw(w, dw, dh, Mouse.getX(), dh - 1 - Mouse.getY(), (Float) e[1]);
                } else if (ev.equals("click")) {
                    w.click(Mouse.getEventX(), dh - 1 - Mouse.getEventY(), (Integer) e[1]);
                } else if (ev.equals("drag")) {
                    w.drag(Mouse.getEventX(), dh - 1 - Mouse.getEventY());
                } else if (ev.equals("release")) {
                    w.release(Mouse.getEventX(), dh - 1 - Mouse.getEventY());
                } else if (ev.equals("mouse")) {
                    int d = Mouse.getEventDWheel();
                    if (d != 0) w.wheel(Mouse.getEventX(), dh - 1 - Mouse.getEventY(), d);
                } else if (ev.equals("key")) {
                    w.key((Character) e[1], (Integer) e[2]);
                }
            } catch (Throwable t) {
                warn("событие окна", t);
            }
            return null;
        }
    }

    /** Кадр окна: 2D в пикселях экрана, лёгкое затемнение мира, окно; потом — состояние игры как было. */
    static void draw(Window w, int dw, int dh, int mx, int my, float pt) {
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        Ships.begin2d(dw, dh);
        try {
            Ui.flat();
            if (w.dims() && !(w instanceof HoloEditor) && !(w instanceof NpcEditor) && !(w instanceof Paint) && !(w instanceof PoseWheel) && !(w instanceof HandEditor) && !(w instanceof Canvas)) Ui.rect(0, 0, dw, dh, 0x66060810); // редакторы голограмм, НПС, раскраска и позы — мир не затемняем
            w.draw(mx, my, pt);
        } finally {
            Ships.end2d();
            Ships.restoreGs(prevTex);
        }
        if (w instanceof Canvas) Studio.afterDraw(dw, dh);
    }

    static Object font() throws Exception {
        if (headless || testFont != null) return testFont;
        Ships.ensure();
        return Ships.fFont.get(Ships.mc());
    }

    static boolean warned;

    static void warn(String what, Throwable t) {
        if (warned) return;
        warned = true;
        System.err.println("[ui] " + what + ": " + t);
        t.printStackTrace();
    }

    // ---------- клавиши M / H (из тика игрока, когда нет открытого экрана) ----------

    static boolean mWas = true, hWas = true, kWas = true, zWas = true, xWas = true;

    static void tick() {
        ClientMods.tick(); // модули с сервера: докачались — загрузить
        Studio.tick(); // плагин GPT: показать черновик меню (docs/GPT-MENU.md)
        try {
            boolean m = Keyboard.isKeyDown(Keyboard.KEY_M), hk = Keyboard.isKeyDown(Keyboard.KEY_H), kk = Keyboard.isKeyDown(Keyboard.KEY_K);
            boolean zk = Keyboard.isKeyDown(Keyboard.KEY_Z), xk = Keyboard.isKeyDown(Keyboard.KEY_X);
            boolean f3 = Keyboard.isKeyDown(Keyboard.KEY_F3); // F3+H — подсказки игры
            Ships.ensure();
            boolean free = Ships.ready && Ships.fScreen.get(Ships.mc()) == null;
            if (free && !f3) {
                if (m && !mWas && Space.active) open(new Navigator());
                else if (hk && !hWas) send(C_OPEN, "hangar");
                else if (kk && !kWas) send(C_OPEN, "skills"); // навыки (docs/SKILLS.md §7)
                else if (xk && !xWas) Pose.openByKey(); // круглое меню поз
                else if (zk && !zWas) Paint.openByKey(); // раскраска «Хамелеона» (docs/CHAMELEON-MODE.md §2)
            }
            zWas = zk;
            xWas = xk;
            mWas = m;
            hWas = hk;
            kWas = kk;
        } catch (Throwable t) {
            warn("клавиши", t);
        }
    }

    // ---------- сервер ----------

    /** MC189|Ui от сервера (главный поток). */
    static void onPayload(byte[] d) {
        if (d.length < 1) return;
        int op = d[0];
        String s = Nav.str(d, new int[] {1});
        if (op == S_SHOW) {
            if (s.length() > MAX_JSON * 2) return;
            UiModel m;
            try {
                m = UiModel.parse(s);
            } catch (RuntimeException e) {
                System.err.println("[ui] SHOW: JSON не разобрался: " + e);
                return;
            }
            if (!"list".equals(m.type)) {
                System.err.println("[ui] SHOW: тип окна «" + m.type + "» не знаю");
                return;
            }
            show(m);
        } else if (op == S_CLOSE) {
            Window w = current;
            if (w != null && w.id().equals(s)) {
                if (w instanceof ServerWindow) ((ServerWindow) w).silent = true;
                close(w);
            }
        } else if (op == S_NATIVE) {
            if (s.equals("navigator") && !(current instanceof Navigator) && !otherScreen()) open(new Navigator());
        }
    }

    /** SHOW: то же окно — обновить, иначе — открыть новое. */
    static void show(UiModel m) {
        Window c = current;
        if (c instanceof ServerWindow && c.id().equals(m.id)) {
            ((ServerWindow) c).setModel(m);
            return;
        }
        // поверх чата, инвентаря, экрана смерти и т. п. не открываем; запоздалый SHOW только что закрытого окна
        // (тикер сервера успел послать до нашего CLOSED) — тоже нет, если после закрытия мы его не просили.
        // Сервер забудет окно по CLOSED.
        boolean late = m.id.equals(closedId) && System.nanoTime() - closedNs < 3_000_000_000L
                && !(m.id.equals(reqId) && reqNs > closedNs);
        if (otherScreen() || late) {
            send(C_CLOSED, m.id);
            return;
        }
        open(new ServerWindow(m));
    }

    /** Открыт чужой экран игры (чат, инвентарь, смерть, загрузка…), не наш. */
    static boolean otherScreen() {
        if (headless) return false;
        try {
            Ships.ensure();
            Object scr = Ships.fScreen.get(Ships.mc());
            return scr != null && scr != hostScreen;
        } catch (Throwable t) {
            return false;
        }
    }

    static byte[] packet(int op, String... args) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(op);
        for (String a : args) {
            byte[] b = (a == null ? "" : a).getBytes(Nav.UTF8);
            int v = b.length;
            while ((v & ~0x7F) != 0) {
                o.write((v & 0x7F) | 0x80);
                v >>>= 7;
            }
            o.write(v);
            o.write(b, 0, b.length);
        }
        return o.toByteArray();
    }

    /** Последний запрос окна сервера игроком (OPEN/SELECT/BUTTON) и последнее закрытие серверного окна игроком. */
    static volatile String reqId = "", closedId = "";
    static volatile long reqNs, closedNs;

    static void send(int op, String... args) {
        if (op == C_OPEN || op == C_SELECT || op == C_BUTTON) {
            reqId = args.length > 0 && args[0] != null ? args[0] : "";
            reqNs = System.nanoTime();
        } else if (op == C_CLOSED) {
            closedId = args.length > 0 && args[0] != null ? args[0] : "";
            closedNs = System.nanoTime();
        }
        byte[] b = packet(op, args);
        List<byte[]> s = sink;
        if (s != null) {
            s.add(b);
            return;
        }
        if (headless) return;
        try {
            Object h = Ships.handler();
            if (h != null) Tall.sendBytes(h, "MC189|UiC", b);
        } catch (Throwable t) {
            System.err.println("[ui] отправка: " + t);
        }
    }

    private Screens() {}
}
