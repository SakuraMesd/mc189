import java.net.InetSocketAddress;
import java.net.SocketAddress;

/**
 * Переход между серверами режимов (docs/BRIDGE.md): отключиться и заново зайти на тот же адрес — прокси mc189-proxy
 * ведёт на заказанный режим. Классы игры 1.8.9: ave Minecraft, bcy NetHandlerPlayClient, ek NetworkManager,
 * awz GuiConnecting, aya GuiMainMenu, bdb WorldClient.
 */
public final class Mc189Transfer {
    /** Адрес, к которому подключены сейчас: { host, port }; null — не по сети. */
    public static Object[] address(Object handler) {
        SocketAddress a;
        try {
            // bcy.a() → ek (NetworkManager), ek.b() → адрес; ek тянет netty, которого нет при сборке — через отражение
            Object nm = bcy.class.getMethod("a").invoke(handler);
            a = (SocketAddress) nm.getClass().getMethod("b").invoke(nm);
        } catch (Exception e) {
            return null;
        }
        if (!(a instanceof InetSocketAddress)) return null;
        InetSocketAddress i = (InetSocketAddress) a;
        String host = i.getHostString();
        return new Object[] {host, i.getPort()};
    }

    /** Переход без переподключения: список игроков (Tab) прежнего сервера — долой (соединение у игры то же). */
    public static void clearPlayers(Object handler) throws Exception {
        java.lang.reflect.Field f = bcy.class.getDeclaredField("i"); // playerInfoMap
        f.setAccessible(true);
        ((java.util.Map<?, ?>) f.get(handler)).clear();
    }

    /** Выйти из мира и подключиться заново (вызывать на главном потоке, не изнутри обработки пакета). */
    public static void reconnect(String host, int port) {
        ave mc = ave.A();
        if (mc.f != null) {
            mc.f.H(); // отключиться от сервера (как «Отключиться» в меню)
            mc.a((bdb) null);
        }
        mc.a(new awz(new aya(), mc, host, port));
    }
}
