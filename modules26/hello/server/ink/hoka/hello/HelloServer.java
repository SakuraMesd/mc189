package ink.hoka.hello;

import ink.hoka.modules.api.ServerApi;
import ink.hoka.modules.api.ServerModule;
import org.bukkit.entity.Player;

import java.nio.charset.StandardCharsets;

/** Пример: /hello [текст] — сервер шлёт надпись клиентской части, та рисует её на экране и отвечает. */
public final class HelloServer implements ServerModule {
    @Override
    public void enable(ServerApi api) {
        api.command("hello", "проверка модулей: надпись на экране", false, (who, args) -> {
            if (!(who instanceof Player p)) {
                who.sendMessage("Команда для игрока");
                return;
            }
            String text = args.length == 0 ? "Модуль работает" : String.join(" ", args);
            api.send(p, text.getBytes(StandardCharsets.UTF_8));
        });
        api.onReady(p -> api.log().info("клиентская часть работает у " + p.getName()));
        api.onMessage((p, b) -> p.sendMessage("§aКлиент показал: " + new String(b, StandardCharsets.UTF_8)));
    }
}
