package honoka.loader26;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.resolver.AddressCheck;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ClientboundTransferPacket;

/**
 * Переход между серверами режимов (перенос Transfer.java + Mc189Transfer 1.8.9, docs/BRIDGE.md). В 26.x прокси нет:
 * сервер сам проверяет, что цель отвечает (server26 bridge::go), и шлёт:
 *   honoka:transfer {"server": id, "name": название} — сразу: закрыть экран заставкой (градиент, название, бегущая полоска);
 *   пакет Transfer игры — клиент сам переподключается («Подключение», «Загрузка местности» — под заставкой);
 *   honoka:switchno — цель лежит: заставка уходит, игрок остаётся (тост «Сейчас недоступно» шлёт сервер).
 * Нет ни Transfer, ни SwitchNo за 4,5 с — заставка уходит (в 1.8.9 тут был MC189|Go и переподключение через прокси).
 * Ещё здесь: honoka:tpsoon → Fade; -Dhonoka.go=<режим> из лаунчера — из лобби сразу в режим; выключение проверки patchy.
 * Рисуется поверх всего в конце Gui.extractRenderState (PatchesNet netFrame), как заставка 1.8.9 в Perf.beforeSwap.
 */
public final class Transfer {
    static final long FADE_IN = 140, FADE_OUT = 350, NO_ANSWER = 4500, LONGEST = 12000, AFTER = 150;
    /** идёт переход: куда (id режима), название, когда начат, когда пришёл Transfer игры, когда мир показан, когда убирать */
    static volatile String target;
    static String title = "";
    static long start, vanillaAt, shown, gone;
    /** последний разобранный переход (проверка без окна) */
    static volatile String lastTarget;
    static boolean warned;

    static boolean validId(String id) {
        return id != null && id.matches("[a-z0-9_-]{1,32}");
    }

    /** id режима из сообщения; null — неверное. */
    static String parse(byte[] d) {
        try {
            JsonObject o = JsonParser.parseString(new String(d, StandardCharsets.UTF_8)).getAsJsonObject();
            String id = o.has("server") ? o.get("server").getAsString().trim() : null;
            return validId(id) ? id : null;
        } catch (Throwable t) {
            return null;
        }
    }

    static String name(byte[] d, String id) {
        try {
            JsonObject o = JsonParser.parseString(new String(d, StandardCharsets.UTF_8)).getAsJsonObject();
            if (o.has("name")) return o.get("name").getAsString();
        } catch (Throwable ignored) {}
        return id;
    }

    /** Свои каналы перехода (Channels.handle, главный поток). */
    static boolean handle(String tag, byte[] b) {
        switch (tag) {
            case "transfer" -> begin(b, System.currentTimeMillis());
            case "switchno" -> no(System.currentTimeMillis());
            case "tpsoon" -> Fade.soon();
            default -> { return false; }
        }
        return true;
    }

    static void begin(byte[] d, long now) {
        String id = parse(d);
        lastTarget = id;
        if (id == null || target != null) return;
        target = id;
        title = name(d, id);
        start = now;
        vanillaAt = shown = gone = 0;
        System.out.println("[bridge] переход → " + id);
        Log.line("переход → " + id + " («" + title + "»): заставка");
    }

    /** honoka:switchno: тот сервер недоступен — остаёмся. */
    static void no(long now) {
        if (target == null) return;
        Log.line("переход → " + target + ": сервер недоступен, остаёмся");
        target = null;
        gone = now;
    }

    /**
     * Правка netTransfer: ClientCommonPacketListenerImpl.handleTransfer (главный поток, до отключения). Цель, которую
     * прислал свой сервер, — тоже своя (Auth.trusted): там вход по аккаунту и свой скин.
     */
    public static void vanilla(Connection connection, ClientboundTransferPacket p) {
        try {
            String to = p.host() + ":" + p.port();
            boolean ours = Auth.trusted(connection.getRemoteAddress(), System.getenv());
            if (ours) Auth.transferred.add(to);
            Log.line("Transfer игры → " + to + (ours ? " (свой сервер — цель доверенная)" : " (сервер не свой — цель не доверяем)"));
            long now = System.currentTimeMillis();
            if (target == null) { // Transfer без honoka:transfer (чужой сервер, старое ядро) — заставка без названия
                target = "?";
                title = "";
                start = now;
                shown = gone = 0;
            }
            vanillaAt = now;
        } catch (Throwable t) {
            Log.error("Transfer игры", t);
        }
    }

    /** Насколько заставка закрывает экран: 0..1. */
    static double cover(long now) {
        if (target != null) return Math.min(1, (now - start) / (double) FADE_IN);
        return gone == 0 ? 0 : Math.max(0, 1 - (now - gone) / (double) FADE_OUT);
    }

    static void step(long now) {
        if (target == null) return;
        if (vanillaAt == 0 && now - start > NO_ANSWER) {
            Log.line("переход → " + target + ": сервер не ответил за " + NO_ANSWER + " мс — заставку убираем");
            target = null;
            gone = now;
            return;
        }
        // мир нового сервера показан — ещё немного, чтобы собралась земля вокруг
        if (vanillaAt != 0 && shown == 0 && Join.ready(vanillaAt)) shown = now;
        if (shown != 0 && now - shown > AFTER || now - start > LONGEST) {
            Log.line("переход → " + target + ": " + (shown != 0 ? "мир на экране" : "дольше " + LONGEST + " мс") + ", заставка уходит");
            target = null;
            gone = now;
        }
    }

    /** Правка netFrame: конец Gui.extractRenderState — каждый кадр, и в меню, и на экранах подключения. */
    public static void frame(GuiGraphicsExtractor g) {
        long now = System.currentTimeMillis();
        try {
            Join.frame(now);
            go(now);
            Fade.frame(g, now);
        } catch (Throwable t) {
            if (!warned) { warned = true; Log.error("кадр перехода", t); }
        }
        if (target == null && gone == 0) return;
        try {
            step(now);
            double a = cover(now);
            if (a <= 0) {
                if (target == null) gone = 0;
                return;
            }
            var win = Minecraft.getInstance().getWindow();
            int w = win.getWidth(), h = win.getHeight();
            if (w <= 0 || h <= 0) return;
            g.nextStratum();
            var gx = new Gfx(g, true);
            try {
                draw2d(w, h, a, now);
            } finally { gx.end(); }
        } catch (Throwable t) {
            Log.error("заставка перехода", t);
            target = null;
            gone = 0;
        }
    }

    static void draw2d(int w, int h, double a, long now) throws Exception {
        int sc = Ui.windowScale(h);
        Gfx.scale(sc, sc);
        double W = w / (double) sc, H = h / (double) sc;
        Ui.flat();
        Look.grad(0, 0, W + 1, H + 1, Look.a(Look.TOP, a), Look.a(Look.DARK, a));
        if (!title.isEmpty()) Look.center(null, title, W / 2, H / 2 - 12, Look.TEXT, a);
        Ui.flat();
        // бегущая полоска
        double bw = 90, x = (W - bw) / 2, y = H / 2 + 6, p = (now % 1100) / 1100.0 * (bw + 30) - 30;
        Ui.rect(x, y, bw, 2, Look.a(Look.EDGE, 0.35 * a));
        double x0 = Math.max(0, p), x1 = Math.min(bw, p + 30);
        if (x1 > x0) Ui.rect(x + x0, y, x1 - x0, 2, Look.a(Look.GLOW, a));
    }

    // ---------- режим из лаунчера (-Dhonoka.go=cham, как -Dmc189.go 1.8.9 Dual.go) ----------

    static String go = start(System.getProperty("honoka.go", ""));
    static long goAt;

    static String start(String g) {
        return g != null && g.matches("[a-z0-9_-]{1,32}") ? g : "";
    }

    /** Мир своего сервера на экране 1,5 с — команда «/server режим» один раз за запуск (на нём самом сервер ответит «Ты уже здесь»). */
    static void go(long now) {
        if (go.isEmpty()) return;
        var mc = Minecraft.getInstance();
        var c = mc.getConnection();
        if (c == null || !Join.ready(0) || mc.gui.screen() != null) { goAt = 0; return; }
        if (goAt == 0) goAt = now + 1500;
        if (now < goAt) return;
        String id = go;
        go = "";
        if (!Auth.trusted(c.getConnection().getRemoteAddress(), System.getenv())) {
            Log.line("режим из лаунчера " + id + ": сервер не свой — не переходим");
            return;
        }
        c.sendCommand("server " + id);
        System.out.println("[bridge] из лобби сразу: /server " + id);
        Log.line("режим из лаунчера: /server " + id);
    }

    // ---------- проверка адреса (patchy BlockList) ----------

    /**
     * Правка netPatchy: AddressCheck.createFromService грузит список запрещённых серверов Mojang (patchy: запрос к
     * sessionserver при первом подключении, в 1.8.9 это стоило до 24 с — docs mc189-join-dns-patchy). Наши серверы в нём
     * не бывают: проверку выключаем. -Dhonoka.patchy=1 — оставить как в игре.
     */
    public static boolean patchyOff() {
        boolean off = !"1".equals(System.getProperty("honoka.patchy"));
        Log.line("проверка адреса (patchy BlockList): " + (off ? "выключена" : "как в игре"));
        return off;
    }

    public static AddressCheck allowAll() {
        return new AddressCheck() {
            @Override public boolean isAllowed(ResolvedServerAddress a) { return true; }
            @Override public boolean isAllowed(ServerAddress a) { return true; }
        };
    }

    private Transfer() {}
}
