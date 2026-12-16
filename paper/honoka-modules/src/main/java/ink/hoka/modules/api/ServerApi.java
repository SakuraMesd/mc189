package ink.hoka.modules.api;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

import java.nio.file.Path;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Logger;

/** Что плагин HonokaModules даёт серверной части модуля. Вызовы — в главном потоке сервера. Весь Paper API тоже доступен. */
public interface ServerApi {
    String id();

    Logger log();

    /** plugins/HonokaModules/data/&lt;id&gt;/ — настройки и данные модуля. */
    Path dataDir();

    /** От чьего имени обращаться к Paper API, где нужен плагин. */
    Plugin plugin();

    /** Обычные события Paper (@EventHandler). */
    void listen(Listener listener);

    /** Команда /name; open = false — только с правом honoka.&lt;id&gt; (есть у операторов). */
    void command(String name, String help, boolean open, BiConsumer<CommandSender, String[]> run);

    /** Каждые ticks тиков (20 = секунда). */
    void every(long ticks, Runnable run);

    /** Сообщение клиентской части этого модуля (до 900 КБ); ещё не загрузилась у игрока — уйдёт, как загрузится. */
    void send(Player player, byte[] data);

    void onMessage(BiConsumer<Player, byte[]> handler);

    /** Клиентская часть у игрока загрузилась и работает. */
    void onReady(Consumer<Player> handler);
}
