package mc189.loader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.lang.reflect.Method;

/**
 * Режимы на настоящей 1.21.11 в том же окне (docs/DUAL.md). Окно и сама 1.21.11 — в mc189.dual (jar LWJGL 2 лаунчера,
 * системный загрузчик классов): сюда только сообщения сервера. MC189|Hello → MC189|Caps (умеем ли), MC189|Dual → вход.
 */
public final class Dual {
    private static Class<?> sw;
    private static boolean looked;
    private static String lastName = "";

    /** Класс окна (null — лаунчер без «одного окна» или Java старше 21). */
    private static synchronized Class<?> sw() {
        if (!looked) {
            looked = true;
            if (System.getProperty("mc189.dual.conf") != null) {
                try {
                    Class<?> c = ClassLoader.getSystemClassLoader().loadClass("mc189.dual.Switch");
                    if ((Boolean) c.getMethod("available").invoke(null)) sw = c;
                } catch (Throwable t) {
                    System.err.println("[dual] окно 1.21.11 недоступно: " + t);
                }
            }
        }
        return sw;
    }

    /** MC189|Hello: сказать серверу, умеем ли входить в режимы на 1.21.11. */
    static void hello(Object handler) {
        lobby();
        try {
            Tall.sendBytes(handler, "MC189|Caps", ("{\"dual\":" + (sw() != null ? 1 : 0) + "}").getBytes(Items.UTF8));
        } catch (Throwable t) {
            System.err.println("[dual] Caps: " + t);
        }
    }

    /** Вошли в лобби: бывалому игроку 26.3 грузится заранее (docs/DUAL.md «Загрузка заранее»). */
    private static void lobby() {
        Class<?> c = sw();
        if (c == null) return;
        try {
            c.getMethod("lobby").invoke(null);
        } catch (Throwable ignored) {
        }
    }

    /** Открыли меню режимов: пусть 1.21.11 готовится заранее. */
    static void warm() {
        Class<?> c = sw();
        if (c == null) return;
        try {
            c.getMethod("warm").invoke(null);
        } catch (Throwable ignored) {
        }
    }

    /** MC189|Dual {"id","host","port","name","ticket"}: перейти в режим. */
    static void onPayload(Object handler, byte[] d) {
        Class<?> c = sw();
        if (c == null) return;
        try {
            JsonObject o = new JsonParser().parse(new String(d, Items.UTF8)).getAsJsonObject();
            String host = o.get("host").getAsString(), ticket = o.get("ticket").getAsString();
            int port = o.get("port").getAsInt();
            String name = o.has("name") ? o.get("name").getAsString() : "";
            Object[] back = (Object[]) Class.forName("Mc189Transfer", true, Items.cl()).getMethod("address", Object.class).invoke(null, handler);
            lastName = name;
            System.out.println("[dual] вход в режим " + name + " (" + host + ":" + port + ")");
            Method m = c.getMethod("enter", String.class, int.class, String.class, String.class, String.class, int.class);
            m.invoke(null, host, port, ticket, name, back == null ? null : back[0], back == null ? 0 : (Integer) back[1]);
        } catch (Throwable t) {
            System.err.println("[dual] MC189|Dual: " + t);
        }
    }

    /** Рядом грузится 26.3 или идёт переход: кадры 1.8.9 сейчас не показательны. */
    static boolean heavy() {
        Class<?> c = sw;
        if (c == null) return false;
        try {
            return (Boolean) c.getMethod("heavy").invoke(null);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Режим, выбранный в лаунчере (-Dmc189.go=paper): войти в него сразу из лобби, один раз за запуск. Или из меню 26.3 — «server cham». */
    private static String go = start();

    private static String start() {
        String g = System.getProperty("mc189.go", "");
        return g.matches("[a-z0-9_-]{1,32}") ? "dual " + g : "";
    }
    private static long goAt;

    private static void go() {
        if (go.isEmpty()) return;
        Object h = Tall.session == null ? null : Tall.session.get();
        long now = System.currentTimeMillis();
        if (h == null || Tall.mcWorld() == null) {
            goAt = 0;
            return;
        }
        if (goAt == 0) goAt = now + 1500; // лобби только открылось
        if (now < goAt) return;
        String cmd = go;
        go = "";
        if (sw() == null) return;
        try {
            Tall.mSend.invoke(h, Class.forName("ie", true, Items.cl()).getConstructor(String.class).newInstance("/" + cmd));
            System.out.println("[dual] из лобби сразу: /" + cmd);
        } catch (Throwable t) {
            System.err.println("[dual] выбранный режим: " + t);
        }
    }

    /** Каждый кадр: вернулись из режима с причиной — показать. */
    static void pump() {
        AutoBench.pump();
        go();
        Class<?> c = sw;
        if (c == null) return;
        try {
            String st = (String) c.getMethod("stage").invoke(null); // режим готовится — крутится, пока не пустит
            Notices.busy(lastName.isEmpty() ? "Режим" : lastName, st == null ? null : st + "… Пока можно играть здесь");
            String a = (String) c.getMethod("takeAfter").invoke(null);
            if (a != null) {
                go = a;
                goAt = 0;
            }
            String r = (String) c.getMethod("takeReason").invoke(null);
            if (r != null) AutoBench.back(r);
            if (r != null) Notices.add("warn", lastName.isEmpty() ? "Режим" : lastName, r);
        } catch (Throwable ignored) {
        }
    }

    private Dual() {}
}
