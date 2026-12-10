package mc189.loader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.Charset;

/**
 * Переход между серверами режимов (docs/BRIDGE.md). Сервер: MC189|Transfer {"server": id} → клиент говорит прокси
 * MC189|Go id и через мгновение переподключается к тому же адресу (Tall.pump — каждый кадр, вне обработки пакета).
 */
public final class Transfer {
    static final Charset UTF8 = Charset.forName("UTF-8");
    static volatile String host;
    static volatile int port;
    static volatile long due;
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
        if (id == null || due != 0) return;
        try {
            Object[] a = (Object[]) Class.forName("Mc189Transfer", true, Items.cl()).getMethod("address", Object.class).invoke(null, handler);
            if (a == null) return;
            Tall.sendBytes(handler, "MC189|Go", id.getBytes(UTF8));
            host = (String) a[0];
            port = (Integer) a[1];
            due = System.currentTimeMillis() + 150; // MC189|Go успеет уйти до отключения
            System.out.println("[bridge] переход → " + id + " (" + host + ":" + port + ")");
        } catch (Throwable t) {
            System.err.println("[bridge] переход не удался: " + t);
        }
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
