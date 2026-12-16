package ink.hoka.client;

import com.google.gson.JsonParser;
import ink.hoka.client.api.ClientApi;
import ink.hoka.client.api.ClientModule;
import mc189.dual.lw3.Hook26;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.jar.JarFile;

/**
 * Модули режима на 26.3 (docs/MODULES26.md): при входе сервер присылает подписанный список, недостающее докачивается в кэш, каждый
 * модуль — в своём загрузчике классов. Выход с сервера — всё снимается. С модулями 1.8.9 не связано.
 */
final class Modules {
    static final int PROTOCOL = 1;

    record Data(byte[] bytes) implements CustomPacketPayload {
        static final Type<Data> TYPE = new Type<>(Identifier.fromNamespaceAndPath("honoka", "modules"));
        static final StreamCodec<RegistryFriendlyByteBuf, Data> CODEC = StreamCodec.of((b, d) -> b.writeBytes(d.bytes), b -> {
            byte[] x = new byte[b.readableBytes()];
            b.readBytes(x);
            return new Data(x);
        });

        @Override
        public Type<Data> type() {
            return TYPE;
        }
    }

    private static final Path ROOT = FabricLoader.getInstance().getGameDir().resolve("honoka");
    private static final Store STORE = new Store(ROOT.resolve("modules"));
    private static final Map<String, Loaded> LOADED = new LinkedHashMap<>();
    private static List<Store.Entry> list = List.of();

    static void init() {
        PayloadTypeRegistry.clientboundPlay().register(Data.TYPE, Data.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(Data.TYPE, Data.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(Data.TYPE, (d, c) -> handle(d.bytes));
        ClientPlayConnectionEvents.DISCONNECT.register((h, mc) -> mc.execute(Modules::unloadAll));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            later();
            each(l -> {
                if (l.dead != null) throw l.dead;
                List.copyOf(l.ticks).forEach(Runnable::run);
            });
        });
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath("honoka", "modules"), (g, t) -> each(l -> {
            for (ClientApi.Hud h : l.huds) h.draw(g, t);
        }));
        System.out.println("[модули] клиент готов");
    }

    private interface Call {
        void run(Loaded l) throws Throwable;
    }

    /** Упал — выгрузить один модуль, а не всю игру. */
    private static void each(Call c) {
        if (LOADED.isEmpty()) return;
        for (Loaded l : List.copyOf(LOADED.values())) guard(l, c);
    }

    private static void guard(Loaded l, Call c) {
        try {
            c.run(l);
        } catch (Throwable t) {
            System.err.println("[модули] " + l.entry.id() + " упал и выгружен: " + t);
            t.printStackTrace();
            unload(l.entry.id());
        }
    }

    private static void handle(byte[] b) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(b))) {
            switch (in.readUnsignedByte()) {
                case 1 -> manifest(in);
                case 2 -> {
                    String sha = in.readUTF();
                    int off = in.readInt();
                    if (STORE.chunk(sha, off, in.readAllBytes()) && STORE.complete()) start();
                    else Hook26.modules("Обновляем режим: " + STORE.percent() + "%");
                }
                case 3 -> {
                    Loaded l = LOADED.get(in.readUTF());
                    byte[] data = in.readAllBytes();
                    if (l != null) guard(l, x -> {
                        for (Consumer<byte[]> h : List.copyOf(x.handlers)) h.accept(data);
                    });
                }
                default -> { }
            }
        } catch (Throwable t) {
            System.err.println("[модули] сообщение сервера: " + t);
            Hook26.modules(null);
        }
    }

    private static void manifest(DataInputStream in) throws IOException {
        int proto = in.readInt(), n = in.readInt();
        if (proto != PROTOCOL || n < 0 || n > 200) throw new IOException("другая версия списка (" + proto + ") — обнови лаунчер");
        List<Store.Entry> l = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Store.Entry e = new Store.Entry(in.readUTF(), in.readUTF(), in.readUTF(), in.readInt(), in.readUTF());
            if (l.stream().anyMatch(x -> x.id().equals(e.id()))) continue;
            if (Store.trusted(e)) l.add(e);
            else System.err.println("[модули] подпись не сходится — не беру: " + e.id());
        }
        list = l;
        // убрали — снять; обновился — прежний работает, пока не докачалась новая версия
        for (Loaded x : List.copyOf(LOADED.values())) if (l.stream().noneMatch(e -> e.id().equals(x.entry.id()))) unload(x.entry.id());
        List<Store.Entry> need = STORE.missing(l);
        System.out.println("[модули] на сервере " + l.size() + ", докачать " + need.size());
        if (need.isEmpty()) {
            start();
            return;
        }
        Hook26.modules("Обновляем режим");
        send(1, o -> {
            o.writeInt(need.size());
            for (Store.Entry e : need) o.writeUTF(e.sha());
        });
    }

    /** Всё на диске: загрузить по порядку списка и сказать серверу, что работает. */
    private static void start() throws IOException {
        List<String> bad = new ArrayList<>();
        WAIT.clear();
        for (Store.Entry e : list) {
            Loaded old = LOADED.get(e.id());
            if ((old == null || !old.entry.equals(e)) && !swap(e, bad)) WAIT.add(e);
        }
        Hook26.modules(null);
        STORE.clean(list);
        report(bad);
    }

    /** Ждут, пока игрок закроет экран прежней версии. */
    private static final List<Store.Entry> WAIT = new ArrayList<>();

    private static void later() {
        if (WAIT.isEmpty()) return;
        List<String> bad = new ArrayList<>();
        if (WAIT.removeIf(e -> swap(e, bad))) report(bad);
    }

    private static void report(List<String> bad) {
        List<String> ok = new ArrayList<>();
        for (Loaded l : LOADED.values()) if (list.contains(l.entry)) ok.add(l.entry.id());
        send(2, o -> {
            o.writeInt(ok.size());
            for (String id : ok) o.writeUTF(id);
            o.writeInt(bad.size());
            for (String s : bad) o.writeUTF(s);
        });
    }

    /**
     * Загрузить модуль, прежнюю версию заменить. Открыт её экран, а сохранить работу она не умеет (save) — подождать, пока закроют.
     * Новая не завелась — работает прежняя. false — ещё рано.
     */
    private static boolean swap(Store.Entry e, List<String> bad) {
        Loaded old = LOADED.get(e.id());
        String state = null;
        if (old != null) {
            try {
                state = old.module.save();
            } catch (Throwable t) {
                System.err.println("[модули] " + e.id() + ": состояние не сохранилось: " + t);
            }
            Minecraft mc = Minecraft.getInstance();
            Object screen = mc == null ? null : mc.gui.screen();
            if (state == null && screen != null && screen.getClass().getClassLoader() == old.loader) return false;
        }
        Loaded l;
        try {
            l = prepare(e);
        } catch (Throwable t) {
            failed(e, t, bad);
            return true; // прежняя работает дальше
        }
        if (old != null) unload(e.id());
        if (!enable(l, state, bad) && old != null) {
            System.err.println("[модули] " + e.id() + ": возвращаю " + old.entry.version());
            try {
                enable(prepare(old.entry), state, bad);
            } catch (Throwable t) {
                failed(old.entry, t, bad);
            }
        }
        return true;
    }

    private static void failed(Store.Entry e, Throwable t, List<String> bad) {
        System.err.println("[модули] " + e.id() + " " + e.version() + " не загрузился: " + t);
        t.printStackTrace();
        String why = t.toString();
        bad.add(e.id() + " " + e.version() + ": " + why.substring(0, Math.min(300, why.length())));
    }

    private static boolean enable(Loaded l, String state, List<String> bad) {
        LOADED.put(l.entry.id(), l);
        try {
            l.module.enable(l);
            if (state != null) l.module.restore(state);
            System.out.println("[модули] загружен " + l.entry.id() + " " + l.entry.version());
            return true;
        } catch (Throwable t) {
            failed(l.entry, t, bad);
            unload(l.entry.id());
            return false;
        }
    }

    /** Классы модуля из кэша; ещё не включён. */
    private static Loaded prepare(Store.Entry e) throws Exception {
        URLClassLoader cl = null;
        try {
            Path jar = STORE.file(e);
            String main;
            try (JarFile j = new JarFile(jar.toFile()); InputStream in = j.getInputStream(j.getEntry("client.json"))) {
                main = new JsonParser().parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject().get("main").getAsString();
            }
            cl = new URLClassLoader("honoka-" + e.id(), new URL[] {jar.toUri().toURL()}, Modules.class.getClassLoader());
            ClientModule m = (ClientModule) Class.forName(main, true, cl).getDeclaredConstructor().newInstance();
            return new Loaded(e, cl, m);
        } catch (Throwable t) {
            if (cl != null) close(cl);
            throw t;
        }
    }

    private static void unload(String id) {
        Loaded l = LOADED.remove(id);
        if (l == null) return;
        try {
            l.module.disable();
        } catch (Throwable t) {
            System.err.println("[модули] " + id + " при выгрузке: " + t);
        }
        for (Map<Loaded, List<Object>> m : EVENTS.values()) m.remove(l);
        if (!l.hooks.isEmpty()) {
            Object[] a = new Object[l.hooks.size() + 1];
            a[0] = "off";
            for (int i = 1; i < a.length; i++) a[i] = l.hooks.get(i - 1);
            hot(a);
        }
        close(l.loader);
    }

    private static void close(URLClassLoader l) {
        try {
            l.close();
        } catch (IOException ignored) {
        }
    }

    private static void unloadAll() {
        List<String> ids = new ArrayList<>(LOADED.keySet());
        for (String id : ids.reversed()) unload(id);
        list = List.of();
        WAIT.clear();
        STORE.missing(List.of());
        Hook26.modules(null);
    }

    /** Правки методов — в загрузчике 1.8.9 (mc189.loader.Hot); его классы отсюда не видны, связь — через свойства Java. */
    @SuppressWarnings("unchecked")
    private static Object hot(Object... a) {
        Object f = System.getProperties().get("honoka.hot.api");
        return f == null ? null : ((Function<Object[], Object>) f).apply(a);
    }

    /** Событие Fabric → подписки модулей: у самого события одна наша, вечная. */
    private static final Map<Event<?>, Map<Loaded, List<Object>>> EVENTS = new IdentityHashMap<>();

    private static <T> void listen(Loaded l, Event<T> e, Class<T> type, T to) {
        Method m = null;
        for (Method x : type.getMethods()) if (Modifier.isAbstract(x.getModifiers())) m = x;
        if (m == null || m.getReturnType() != void.class) throw new IllegalArgumentException(type.getName() + ": метод события что-то возвращает — бери before/after");
        Method call = m;
        call.setAccessible(true);
        EVENTS.computeIfAbsent(e, k -> {
            Map<Loaded, List<Object>> subs = new ConcurrentHashMap<>();
            e.register(type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, x, args) -> {
                if (x.getDeclaringClass() == Object.class) return switch (x.getName()) {
                    case "hashCode" -> System.identityHashCode(p);
                    case "equals" -> p == args[0];
                    default -> "honoka " + type.getName();
                };
                for (Map.Entry<Loaded, List<Object>> s : subs.entrySet())
                    for (Object o : s.getValue()) try {
                        call.invoke(o, args);
                    } catch (InvocationTargetException t) { // снимет ближайший тик: событие бывает и не в главном потоке
                        s.getKey().dead = t.getCause();
                    }
                return null;
            })));
            return subs;
        }).computeIfAbsent(l, k -> new CopyOnWriteArrayList<>()).add(to);
    }

    private interface Body {
        void write(DataOutputStream o) throws IOException;
    }

    private static void send(int op, Body body) {
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            DataOutputStream o = new DataOutputStream(b);
            o.writeByte(op);
            body.write(o);
            ClientPlayNetworking.send(new Data(b.toByteArray()));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class Loaded implements ClientApi {
        final Store.Entry entry;
        final URLClassLoader loader;
        final ClientModule module;
        final List<Consumer<byte[]>> handlers = new ArrayList<>();
        final List<Runnable> ticks = new ArrayList<>();
        final List<Hud> huds = new ArrayList<>();
        final List<Integer> hooks = new ArrayList<>();
        /** упал в событии или правке метода: снять в ближайший тик */
        volatile Throwable dead;

        Loaded(Store.Entry e, URLClassLoader l, ClientModule m) {
            entry = e;
            loader = l;
            module = m;
        }

        @Override public String id() { return entry.id(); }
        @Override public void log(String s) { System.out.println("[" + entry.id() + "] " + s); }
        @Override public Minecraft game() { return Minecraft.getInstance(); }
        @Override public void onMessage(Consumer<byte[]> h) { handlers.add(h); }
        @Override public void onTick(Runnable r) { ticks.add(r); }
        @Override public void onHud(Hud h) { huds.add(h); }

        @Override public <T> void on(Event<T> e, Class<T> type, T to) { listen(this, e, type, to); }
        @Override public boolean canHook() { return Boolean.TRUE.equals(hot("can")); }

        @Override
        public void before(String cls, String method, String desc, Before b) {
            hook(cls, method, desc, false, q -> {
                if (dead != null) return null;
                try {
                    Object r = b.at(q[0], (Object[]) q[1]);
                    return r == GO ? null : new Object[] {r};
                } catch (Throwable t) {
                    dead = t;
                    return null;
                }
            });
        }

        @Override
        public void after(String cls, String method, String desc, After a) {
            hook(cls, method, desc, true, q -> {
                if (dead != null) return q[1];
                try {
                    return a.at(q[0], q[1]);
                } catch (Throwable t) {
                    dead = t;
                    return q[1];
                }
            });
        }

        private void hook(String cls, String method, String desc, boolean after, Function<Object[], Object> to) {
            Object id = hot("add", Minecraft.class.getClassLoader(), cls, method, desc, after, to);
            if (id == null) throw new IllegalStateException("правки на ходу недоступны: нужен свежий лаунчер");
            hooks.add((Integer) id);
        }

        @Override
        public Path dataDir() {
            Path p = ROOT.resolve("data").resolve(entry.id());
            try {
                Files.createDirectories(p);
            } catch (IOException ignored) {
            }
            return p;
        }

        @Override
        public void send(byte[] d) {
            if (d.length > 30000) throw new IllegalArgumentException("сообщение больше 30 КБ");
            Modules.send(3, o -> {
                o.writeUTF(entry.id());
                o.write(d);
            });
        }
    }

    private Modules() {}
}
