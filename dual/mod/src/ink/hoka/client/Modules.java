package ink.hoka.client;

import com.google.gson.JsonParser;
import ink.hoka.client.api.ClientApi;
import ink.hoka.client.api.ClientModule;
import mc189.dual.lw3.Hook26;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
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
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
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
        ClientTickEvents.END_CLIENT_TICK.register(mc -> each(l -> l.ticks.forEach(Runnable::run)));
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
        for (Loaded x : List.copyOf(LOADED.values())) if (!l.contains(x.entry)) unload(x.entry.id()); // убрали или обновился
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
        for (Store.Entry e : list) if (!LOADED.containsKey(e.id())) load(e, bad);
        Hook26.modules(null);
        STORE.clean(list);
        send(2, o -> {
            o.writeInt(LOADED.size());
            for (String id : LOADED.keySet()) o.writeUTF(id);
            o.writeInt(bad.size());
            for (String s : bad) o.writeUTF(s);
        });
    }

    private static void load(Store.Entry e, List<String> bad) {
        URLClassLoader cl = null;
        try {
            Path jar = STORE.file(e);
            String main;
            try (JarFile j = new JarFile(jar.toFile()); InputStream in = j.getInputStream(j.getEntry("client.json"))) {
                main = new JsonParser().parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject().get("main").getAsString();
            }
            cl = new URLClassLoader("honoka-" + e.id(), new URL[] {jar.toUri().toURL()}, Modules.class.getClassLoader());
            ClientModule m = (ClientModule) Class.forName(main, true, cl).getDeclaredConstructor().newInstance();
            Loaded l = new Loaded(e, cl, m);
            LOADED.put(e.id(), l);
            m.enable(l);
            System.out.println("[модули] загружен " + e.id() + " " + e.version());
        } catch (Throwable t) {
            System.err.println("[модули] " + e.id() + " не загрузился: " + t);
            t.printStackTrace();
            String why = t.toString();
            bad.add(e.id() + ": " + why.substring(0, Math.min(300, why.length())));
            if (LOADED.containsKey(e.id())) unload(e.id());
            else if (cl != null) close(cl);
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
        STORE.missing(List.of());
        Hook26.modules(null);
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
