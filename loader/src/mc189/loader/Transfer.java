package mc189.loader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.Charset;

/**
 * Переход между серверами режимов (docs/BRIDGE.md). Сервер: MC189|Transfer {"server": id} → клиент говорит прокси
 * MC189|Switch id, и прокси переводит его, не отключая: приходит чистый мир и MC189|Hello нового сервера. Всё это время
 * экран закрыт заставкой (cover). Прокси промолчал — по-старому: MC189|Go id и переподключение к тому же адресу.
 */
public final class Transfer {
    static final Charset UTF8 = Charset.forName("UTF-8");
    static volatile String host;
    static volatile int port;
    static volatile long due;
    /** идёт переход: куда, когда начат (мс), когда пришёл Hello нового сервера и мир показан, когда убирать заставку */
    static String target;
    static String title = "";
    static Object handler;
    static long start, switchAt, hello, shown, gone;
    static final long FADE_IN = 140, FADE_OUT = 350, NO_ANSWER = 4500, LONGEST = 12000;
    /** последний разобранный переход (проверка без окна) */
    static volatile String lastTarget;

    static boolean validId(String id) {
        if (id == null || id.isEmpty() || id.length() > 32) return false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '_')) return false;
        }
        return true;
    }

    /** id режима из сообщения; null — неверное. */
    static String parse(byte[] d) {
        try {
            JsonObject o = new JsonParser().parse(new String(d, UTF8)).getAsJsonObject();
            String id = o.has("server") ? o.get("server").getAsString().trim() : null;
            return validId(id) ? id : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static void onPayload(Object handler, byte[] d) {
        String id = parse(d);
        lastTarget = id;
        if (id == null || due != 0 || target != null) return;
        try {
            Object[] a = (Object[]) Class.forName("Mc189Transfer", true, Items.cl()).getMethod("address", Object.class).invoke(null, handler);
            if (a == null) return;
            host = (String) a[0];
            port = (Integer) a[1];
            long now = System.currentTimeMillis();
            Transfer.handler = handler;
            target = id;
            title = name(d, id);
            start = now;
            switchAt = now + FADE_IN + 20; // заставка уже закрыла экран
            hello = shown = gone = 0;
            System.out.println("[bridge] переход → " + id + " (" + host + ":" + port + ")");
        } catch (Throwable t) {
            System.err.println("[bridge] переход не удался: " + t);
        }
    }

    static String name(byte[] d, String id) {
        try {
            JsonObject o = new JsonParser().parse(new String(d, UTF8)).getAsJsonObject();
            if (o.has("name")) return o.get("name").getAsString();
        } catch (Throwable ignored) {
        }
        return id;
    }

    /** MC189|Hello: новый сервер ответил. true — это переход без переподключения (состояние прошлого мира сбросить). */
    static boolean onHello() {
        if (target == null) return false;
        hello = System.currentTimeMillis();
        return switchAt == 0 && due == 0;
    }

    /** MC189|SwitchNo от прокси: тот сервер недоступен — остаёмся. */
    static void onNo() {
        if (target == null) return;
        target = null;
        gone = System.currentTimeMillis();
        Notices.add("warn", title, "Сейчас недоступно");
    }

    /** Насколько заставка закрывает экран: 0..1. */
    static double cover(long now) {
        if (target != null) return Math.min(1, (now - start) / (double) FADE_IN);
        return gone == 0 ? 0 : Math.max(0, 1 - (now - gone) / (double) FADE_OUT);
    }

    static void step(long now) {
        if (target == null) return;
        try {
            if (switchAt != 0 && now >= switchAt) {
                switchAt = 0;
                Tall.sendBytes(handler, "MC189|Switch", target.getBytes(UTF8));
            } else if (switchAt == 0 && hello == 0 && due == 0 && now - start > NO_ANSWER && now - start < NO_ANSWER + 3000 && handler != null) {
                Tall.sendBytes(handler, "MC189|Go", target.getBytes(UTF8));
                handler = null;
                due = now + 150; // MC189|Go успеет уйти до отключения
            }
        } catch (Throwable t) {
            System.err.println("[bridge] " + t);
            switchAt = 0;
        }
        // мир показан — ещё немного, чтобы собралась земля вокруг
        if (hello != 0 && shown == 0 && Join.ready()) shown = now;
        if (shown != 0 && now - shown > 150 || now - start > LONGEST) {
            target = null;
            handler = null;
            gone = now;
        }
    }

    /** Заставка перехода — поверх всего (Perf.beforeSwap). */
    static void draw() {
        if (target == null && gone == 0) return;
        long now = System.currentTimeMillis();
        step(now);
        double a = cover(now);
        if (a <= 0) {
            if (target == null) gone = 0;
            return;
        }
        int w = org.lwjgl.opengl.Display.getWidth(), h = org.lwjgl.opengl.Display.getHeight();
        Ships.ensure();
        if (Ships.failed || w <= 0 || h <= 0) return;
        int tex = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D);
        try {
            Object fr = Ships.fFont.get(Ships.mc());
            Ships.begin2d(w, h);
            try {
                draw2d(fr, w, h, a, now);
            } finally {
                Ships.end2d();
                Ships.restoreGs(tex);
            }
        } catch (Throwable t) {
            System.err.println("[bridge] заставка: " + t);
            target = null;
            gone = 0;
        }
    }

    static void draw2d(Object fr, int w, int h, double a, long now) throws Exception {
        int sc = Ui.windowScale(h);
        org.lwjgl.opengl.GL11.glScalef(sc, sc, 1);
        double W = w / (double) sc, H = h / (double) sc;
        Ui.flat();
        Look.grad(0, 0, W + 1, H + 1, Look.a(Look.TOP, a), Look.a(Look.DARK, a));
        if (fr != null) Look.center(fr, title, W / 2, H / 2 - 12, Look.TEXT, a);
        Ui.flat();
        // бегущая полоска
        double bw = 90, x = (W - bw) / 2, y = H / 2 + 6, p = (now % 1100) / 1100.0 * (bw + 30) - 30;
        Ui.rect(x, y, bw, 2, Look.a(Look.EDGE, 0.35 * a));
        double x0 = Math.max(0, p), x1 = Math.min(bw, p + 30);
        if (x1 > x0) Ui.rect(x + x0, y, x1 - x0, 2, Look.a(Look.GLOW, a));
    }

    /** Каждый кадр. */
    static void pump() {
        if (due == 0 || System.currentTimeMillis() < due) return;
        due = 0;
        try {
            Class.forName("Mc189Transfer", true, Items.cl()).getMethod("reconnect", String.class, int.class).invoke(null, host, port);
        } catch (Throwable t) {
            System.err.println("[bridge] переподключение не удалось: " + t);
        }
    }
}
