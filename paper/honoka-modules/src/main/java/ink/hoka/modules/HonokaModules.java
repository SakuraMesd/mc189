package ink.hoka.modules;

import ink.hoka.modules.api.ServerApi;
import ink.hoka.modules.api.ServerModule;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Наши модули на Paper 26.3 (docs/MODULES26.md): plugins/HonokaModules/modules/*.jar. Серверная часть работает здесь, клиентская
 * уходит игроку при входе, если у него нет этой версии. /modules reload — подхватить новые файлы без перезапуска.
 */
public final class HonokaModules extends JavaPlugin implements Listener, PluginMessageListener {
    static final String CHANNEL = "honoka:modules";
    static final int PROTOCOL = 1, CHUNK = 30000, PER_TICK = 8, QUEUE = 256;

    private final Map<String, Loaded> loaded = new LinkedHashMap<>();
    private final Map<UUID, Client> clients = new HashMap<>();

    /** Игрок с нашим клиентом. */
    private static final class Client {
        final ArrayDeque<String> files = new ArrayDeque<>();
        int off;
        final Set<String> ready = new HashSet<>();
        /** сообщения модулей до их загрузки у игрока */
        final Map<String, ArrayDeque<byte[]>> wait = new HashMap<>();
    }

    @Override
    public void onEnable() {
        Bukkit.getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        Bukkit.getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::pump, 1, 1);
        Bukkit.getScheduler().runTaskTimer(this, this::watch, 40, 40);
        reload();
    }

    @Override
    public void onDisable() {
        for (String id : new ArrayList<>(loaded.keySet()).reversed()) unload(id);
    }

    private Path dir(String n) throws IOException {
        return Files.createDirectories(getDataFolder().toPath().resolve(n));
    }

    // ---------- загрузка ----------

    /** папка модулей: имя, время, длина — какой её загрузили и какой видели две секунды назад */
    private Map<String, String> stamp = Map.of(), seen = Map.of();

    private Map<String, String> stamp() {
        Map<String, String> m = new TreeMap<>();
        try (Stream<Path> s = Files.list(dir("modules"))) {
            for (Path p : s.filter(x -> x.toString().endsWith(".jar")).toList()) m.put(p.getFileName().toString(), Files.getLastModifiedTime(p).toMillis() + " " + Files.size(p));
        } catch (IOException e) { // файл как раз меняют
            return seen;
        }
        return m;
    }

    /** Раз в две секунды: файлы заменили — подхватить самим. Файл ещё копируют — подождать, пока устоится. */
    private void watch() {
        Map<String, String> now = stamp();
        boolean steady = now.equals(seen);
        seen = now;
        if (steady && !now.equals(stamp)) reload();
    }

    /** Сверить папку с загруженным: новые и изменённые — загрузить, убранные — выгрузить. Битый файл прежнюю версию не трогает. */
    private List<String> reload() {
        stamp = stamp();
        List<String> out = new ArrayList<>();
        Map<String, ModuleFile> files = new TreeMap<>();
        boolean broken = false;
        try (Stream<Path> s = Files.list(dir("modules"))) {
            for (Path p : s.filter(x -> x.toString().endsWith(".jar")).sorted().toList()) {
                try {
                    ModuleFile f = ModuleFile.read(Files.readAllBytes(p));
                    if (files.putIfAbsent(f.id(), f) != null) out.add("§c" + p.getFileName() + ": модуль " + f.id() + " уже есть в другом файле");
                } catch (Exception e) {
                    broken = true;
                    out.add("§c" + p.getFileName() + ": " + (e.getMessage() == null ? e.toString() : e.getMessage()));
                }
            }
        } catch (IOException e) {
            out.add("§cпапка модулей: " + e);
            return out;
        }
        Set<String> keep = new HashSet<>();
        Map<String, ModuleFile> was = new HashMap<>();
        Map<String, String> states = new HashMap<>();
        for (Loaded l : new ArrayList<>(loaded.values())) {
            ModuleFile f = files.get(l.file.id());
            if (f != null && f.sha().equals(l.file.sha())) keep.add(f.id());
            else if (f == null && broken) keep.add(l.file.id()); // возможно, это и есть битый файл — пусть работает прежний
            else {
                if (f != null) {
                    was.put(f.id(), l.file);
                    try {
                        if (l.module != null) states.put(f.id(), l.module.save());
                    } catch (Throwable t) {
                        getLogger().log(Level.SEVERE, "модуль " + f.id() + ": состояние не сохранилось", t);
                    }
                }
                unload(l.file.id());
            }
        }
        for (ModuleFile f : files.values()) {
            if (keep.contains(f.id())) continue;
            String err = load(f, states.get(f.id()));
            out.add(err == null ? "§a" + f.id() + " " + f.version() + " загружен" : "§c" + f.id() + " " + f.version() + ": " + err);
            ModuleFile old = was.get(f.id());
            if (err != null && old != null) out.add(load(old, states.get(f.id())) == null ? "§e" + old.id() + ": работает прежняя версия " + old.version() : "§c" + old.id() + ": прежняя тоже не завелась");
        }
        out.add("§7Модулей работает: " + loaded.size());
        for (String s : out) getLogger().info(s.replaceAll("§.", ""));
        for (Player p : Bukkit.getOnlinePlayers()) if (clients.containsKey(p.getUniqueId())) manifest(p);
        return out;
    }

    private String load(ModuleFile f, String state) {
        Loaded l = new Loaded(f);
        try {
            if (f.server() != null) {
                // своя копия: файл в modules/ можно заменить, пока модуль работает
                Path copy = dir(".cache").resolve(f.sha() + ".jar");
                if (!Files.isRegularFile(copy) || Files.size(copy) != f.jar().length) Files.write(copy, f.jar());
                l.loader = new URLClassLoader("module-" + f.id(), new URL[] {copy.toUri().toURL()}, getClassLoader());
                l.module = (ServerModule) Class.forName(f.server(), true, l.loader).getDeclaredConstructor().newInstance();
            }
            loaded.put(f.id(), l);
            if (l.module != null) {
                l.module.enable(l);
                if (state != null) l.module.restore(state);
            }
            return null;
        } catch (Throwable t) {
            getLogger().log(Level.SEVERE, "модуль " + f.id() + " не загрузился", t);
            if (loaded.containsKey(f.id())) unload(f.id());
            else l.close();
            return String.valueOf(t);
        }
    }

    private void unload(String id) {
        Loaded l = loaded.remove(id);
        if (l == null) return;
        try {
            if (l.module != null) l.module.disable();
        } catch (Throwable t) {
            getLogger().log(Level.SEVERE, "модуль " + id + " при выгрузке", t);
        }
        l.close();
    }

    @Override
    public boolean onCommand(CommandSender who, Command c, String label, String[] a) {
        if (a.length > 0 && a[0].equals("reload")) {
            List<String> r = reload();
            if (who instanceof Player) r.forEach(who::sendMessage); // в консоль уже написали
            return true;
        }
        who.sendMessage("§7Модули (" + loaded.size() + "), /modules reload — подхватить новые файлы:");
        for (Loaded l : loaded.values()) {
            long n = clients.values().stream().filter(x -> x.ready.contains(l.file.id())).count();
            who.sendMessage("§f" + l.file.id() + " " + l.file.version() + (l.file.client() == null ? " §7— только сервер" : " §7— у игроков: " + n));
        }
        return true;
    }

    // ---------- игроки ----------

    /** Клиент назвал наш канал — это Cadance: шлём список. Обычный клиент играет без модулей. */
    @EventHandler
    public void onChannel(PlayerRegisterChannelEvent e) {
        if (!e.getChannel().equals(CHANNEL) || clients.putIfAbsent(e.getPlayer().getUniqueId(), new Client()) != null) return;
        manifest(e.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        clients.remove(e.getPlayer().getUniqueId());
    }

    private void manifest(Player p) {
        Client c = clients.get(p.getUniqueId());
        c.files.clear();
        c.off = 0;
        c.ready.clear();
        List<ModuleFile> l = loaded.values().stream().map(x -> x.file).filter(f -> f.client() != null).toList();
        packet(p, 1, o -> {
            o.writeInt(PROTOCOL);
            o.writeInt(l.size());
            for (ModuleFile f : l) {
                o.writeUTF(f.id());
                o.writeUTF(f.version());
                o.writeUTF(f.clientSha());
                o.writeInt(f.client().length);
                o.writeUTF(f.clientSig());
            }
        });
    }

    /** Каждый тик — по несколько кусков каждому, кто качает: до 4,8 МБ/с на игрока. */
    private void pump() {
        for (Map.Entry<UUID, Client> e : clients.entrySet()) {
            Client c = e.getValue();
            Player p = c.files.isEmpty() ? null : Bukkit.getPlayer(e.getKey());
            for (int i = 0; p != null && i < PER_TICK && !c.files.isEmpty(); i++) {
                String sha = c.files.peek();
                byte[] b = client(sha);
                if (b == null) {
                    c.files.poll();
                    c.off = 0;
                    continue;
                }
                int off = c.off, n = Math.min(CHUNK, b.length - off);
                packet(p, 2, o -> {
                    o.writeUTF(sha);
                    o.writeInt(off);
                    o.write(b, off, n);
                });
                c.off += n;
                if (c.off >= b.length) {
                    c.files.poll();
                    c.off = 0;
                }
            }
        }
    }

    private byte[] client(String sha) {
        for (Loaded l : loaded.values()) if (l.file.client() != null && l.file.clientSha().equals(sha)) return l.file.client();
        return null;
    }

    @Override
    public void onPluginMessageReceived(String channel, Player p, byte[] b) {
        Client c = clients.get(p.getUniqueId());
        if (c == null || !channel.equals(CHANNEL)) return;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(b))) {
            switch (in.readUnsignedByte()) {
                case 1 -> {
                    int n = in.readInt();
                    if (n < 0 || n > 200) return;
                    for (int i = 0; i < n; i++) {
                        String sha = in.readUTF();
                        if (client(sha) != null && !c.files.contains(sha)) c.files.add(sha);
                    }
                }
                case 2 -> {
                    int n = in.readInt();
                    if (n < 0 || n > 200) return;
                    List<Loaded> now = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        Loaded l = loaded.get(in.readUTF());
                        if (l != null && c.ready.add(l.file.id())) now.add(l);
                    }
                    int bad = in.readInt();
                    for (int i = 0; i < bad && i < 200; i++) getLogger().warning("у " + p.getName() + " не загрузился " + in.readUTF().replaceAll("\\p{Cntrl}", " "));
                    for (Loaded l : now) {
                        ArrayDeque<byte[]> q = c.wait.remove(l.file.id());
                        if (q != null) for (byte[] d : q) l.send(p, d);
                        for (Consumer<Player> h : List.copyOf(l.ready)) l.guard(() -> h.accept(p));
                    }
                }
                case 3 -> {
                    Loaded l = loaded.get(in.readUTF());
                    if (l == null || !c.ready.contains(l.file.id())) return;
                    byte[] d = in.readAllBytes();
                    for (BiConsumer<Player, byte[]> h : List.copyOf(l.handlers)) l.guard(() -> h.accept(p, d));
                }
                default -> { }
            }
        } catch (IOException e) {
            getLogger().warning("сообщение от " + p.getName() + " не разобрано: " + e);
        }
    }

    private interface Body {
        void write(DataOutputStream o) throws IOException;
    }

    private void packet(Player p, int op, Body body) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(b);
            o.writeByte(op);
            body.write(o);
            p.sendPluginMessage(this, CHANNEL, b.toByteArray());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------- модуль ----------

    private final class Loaded implements ServerApi {
        final ModuleFile file;
        URLClassLoader loader;
        ServerModule module;
        final List<Listener> listeners = new ArrayList<>();
        final List<BukkitTask> tasks = new ArrayList<>();
        final List<Command> commands = new ArrayList<>();
        final List<BiConsumer<Player, byte[]>> handlers = new ArrayList<>();
        final List<Consumer<Player>> ready = new ArrayList<>();
        final Logger log;

        Loaded(ModuleFile f) {
            file = f;
            log = Logger.getLogger("HonokaModules/" + f.id());
        }

        void guard(Runnable r) {
            try {
                r.run();
            } catch (Throwable t) {
                log.log(Level.SEVERE, "ошибка модуля " + file.id(), t);
            }
        }

        void close() {
            listeners.forEach(HandlerList::unregisterAll);
            tasks.forEach(BukkitTask::cancel);
            Map<String, Command> known = Bukkit.getCommandMap().getKnownCommands();
            for (Command c : commands) {
                for (String k : new ArrayList<>(known.keySet())) if (known.get(k) == c) known.remove(k);
                c.unregister(Bukkit.getCommandMap());
            }
            if (!commands.isEmpty()) Bukkit.getOnlinePlayers().forEach(Player::updateCommands);
            if (loader != null) try {
                loader.close();
            } catch (IOException ignored) {
            }
        }

        @Override public String id() { return file.id(); }
        @Override public Logger log() { return log; }
        @Override public Plugin plugin() { return HonokaModules.this; }
        @Override public void onMessage(BiConsumer<Player, byte[]> h) { handlers.add(h); }
        @Override public void onReady(Consumer<Player> h) { ready.add(h); }

        @Override
        public Path dataDir() {
            try {
                return dir("data/" + file.id());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override
        public void listen(Listener l) {
            listeners.add(l);
            Bukkit.getPluginManager().registerEvents(l, HonokaModules.this);
        }

        @Override
        public void every(long ticks, Runnable r) {
            tasks.add(Bukkit.getScheduler().runTaskTimer(HonokaModules.this, () -> guard(r), ticks, ticks));
        }

        @Override
        public void command(String name, String help, boolean open, BiConsumer<CommandSender, String[]> run) {
            Command c = new Command(name, help, "/" + name, List.of()) {
                @Override
                public boolean execute(CommandSender who, String label, String[] args) {
                    if (testPermission(who)) guard(() -> run.accept(who, args));
                    return true;
                }
            };
            if (!open) {
                String perm = "honoka." + file.id();
                if (Bukkit.getPluginManager().getPermission(perm) == null) Bukkit.getPluginManager().addPermission(new Permission(perm, PermissionDefault.OP));
                c.setPermission(perm);
            }
            commands.add(c);
            Bukkit.getCommandMap().register("modules", c);
            Bukkit.getOnlinePlayers().forEach(Player::updateCommands);
        }

        @Override
        public void send(Player p, byte[] data) {
            if (data.length > 900_000) throw new IllegalArgumentException("сообщение больше 900 КБ");
            Client c = clients.get(p.getUniqueId());
            if (c == null || file.client() == null) return; // обычный клиент
            if (!c.ready.contains(file.id())) {
                ArrayDeque<byte[]> q = c.wait.computeIfAbsent(file.id(), k -> new ArrayDeque<>());
                if (q.size() >= QUEUE) q.poll();
                q.add(data.clone());
                return;
            }
            packet(p, 3, o -> {
                o.writeUTF(file.id());
                o.write(data);
            });
        }
    }
}
