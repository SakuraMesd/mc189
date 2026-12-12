package ink.hoka.bridge;

import net.kyori.adventure.text.Component;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Мост Honoka: пускает на сервер Paper 26.3 только по одноразовому пропуску хаба
 * (лежит в адресе рукопожатия) и возвращает игрока в лобби 1.8.9 командой /hub.
 * Договорённости — docs/DUAL.md, п. 3 и 4.
 */
public final class HonokaBridge extends JavaPlugin implements Listener {

    /** Текст отказа — по договорённости. */
    static final Component DENY = Component.text("Заходи через Cadance: /menu в лобби");
    /** Причина кика, по которой клиент молча возвращается в 1.8.9. */
    static final Component HUB = Component.text("mc189:hub");

    private volatile TicketVerifier verifier;

    @Override
    public void onEnable() {
        // Нет config.yml — кладём шаблон с пустым secret.
        saveDefaultConfig();
        reloadConfig();
        byte[] key = TicketVerifier.parseSecret(getConfig().getString("secret", ""));
        verifier = new TicketVerifier(key, () -> System.currentTimeMillis() / 1000L);
        if (key == null) {
            getLogger().severe("secret в plugins/HonokaBridge/config.yml пуст или не 64 hex-символа — "
                    + "все входы будут отклонены. Впиши тот же секрет, что в dual_secret.txt хаба, и перезапусти сервер.");
        }

        getServer().getPluginManager().registerEvents(this, this);
        for (String name : new String[] {"hub", "lobby"}) {
            PluginCommand cmd = getCommand(name);
            if (cmd != null) cmd.setExecutor(this);
        }
    }

    /**
     * Проверка пропуска. AsyncPlayerPreLoginEvent вызывается Paper и в offline-mode,
     * в нём есть и ник входа, и адрес рукопожатия (getHostname = hostName + ":" + порт).
     * HIGHEST — чтобы наш отказ не перебили обычные плагины; уже отклонённых не трогаем
     * в смысле «разрешить» — только можем отказать.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        TicketVerifier v = verifier;
        String name = event.getName();
        TicketVerifier.Result r = v == null ? TicketVerifier.Result.NO_SECRET : v.verify(event.getHostname(), name);
        if (r == TicketVerifier.Result.OK) return;

        event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, DENY);
        if (r == TicketVerifier.Result.NO_SECRET) {
            getLogger().warning("Отказ " + name + ": secret не задан в config.yml");
        } else {
            getLogger().info("Отказ " + name + " (" + event.getAddress().getHostAddress() + "): " + r);
        }
    }

    /** /hub и /lobby — кик с особой причиной, клиент сам вернётся в лобби 1.8.9. */
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player player) {
            player.kick(HUB);
        } else {
            sender.sendMessage("Команда только для игрока.");
        }
        return true;
    }
}
