package honoka.loader26;

import java.net.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import net.minecraft.network.*;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import net.minecraft.network.protocol.login.custom.*;
import net.minecraft.resources.Identifier;

public final class Auth {
    record Challenge(Identifier id, byte[] nonce) implements CustomQueryPayload {
        public void write(FriendlyByteBuf buf) { buf.writeBytes(nonce); }
    }

    public static CustomQueryPayload read(Identifier id, FriendlyByteBuf buf) {
        int n = buf.readableBytes();
        if (n > 1048576) throw new IllegalArgumentException("Oversized login payload");
        if (n == 16 && id.toString().equals("honoka:auth")) {
            byte[] nonce = new byte[16];
            buf.readBytes(nonce);
            return new Challenge(id, nonce);
        }
        buf.skipBytes(n);
        return new DiscardedQueryPayload(id);
    }

    static byte[] sign(String name, String hex, byte[] nonce) throws GeneralSecurityException {
        byte[] key = HexFormat.of().parseHex(hex);
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(("honoka:auth/v1\0" + name.toLowerCase(Locale.ROOT) + "\0").getBytes(StandardCharsets.US_ASCII));
            return mac.doFinal(nonce);
        } finally { Arrays.fill(key, (byte)0); }
    }

    public static CustomQueryAnswerPayload answer(ClientboundCustomQueryPacket packet, Connection connection) {
        if (!(packet.payload() instanceof Challenge c)) return null;
        return response(c, connection.getRemoteAddress(), System.getenv());
    }

    /** Куда сервер Honoka переводил игрока пакетом Transfer в этой сессии («хост:порт»; только если перевёл доверенный). */
    static final Set<String> transferred = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Свой ли это сервер — отвечать ли ему ключом аккаунта и слать ли свой скин (W2-auth-transfer):
     *  - тот же хост, что HOKA26_IP (куда игрок зашёл из лаунчера), на ЛЮБОМ порту — режимы живут на соседних портах;
     *  - HOKA26_HOSTS="хост[:порт],…" — список от лаунчера (пока лаунчер его не пишет; см. docs/PORT26-NIGHT.md);
     *  - цели Transfer, которые прислал доверенный сервер в этой сессии (Transfer.vanilla → transferred).
     * Чужой сервер ключа не получит: ответ HMAC привязан к вызову, но и его чужим не даём.
     */
    static boolean trusted(SocketAddress remote, Map<String,String> env) {
        if (!(remote instanceof InetSocketAddress peer) || peer.isUnresolved()) return false;
        String home = env.getOrDefault("HOKA26_IP", "").trim();
        if (!home.isEmpty() && match(home, -1, peer)) return true;
        for (String h : env.getOrDefault("HOKA26_HOSTS", "").split(",")) if (entry(h, peer)) return true;
        for (String t : transferred) if (entry(t, peer)) return true;
        return false;
    }

    /** «хост» или «хост:порт» ([v6]:порт) против адреса. */
    static boolean entry(String e, InetSocketAddress peer) {
        e = e.trim();
        if (e.isEmpty()) return false;
        int port = -1, colon = e.lastIndexOf(':');
        if (colon > 0 && (e.indexOf(':') == colon || e.startsWith("[")) && e.substring(colon + 1).matches("[0-9]{1,5}")) {
            port = Integer.parseInt(e.substring(colon + 1));
            e = e.substring(0, colon);
        }
        if (e.startsWith("[") && e.endsWith("]")) e = e.substring(1, e.length() - 1);
        return match(e, port, peer);
    }

    static boolean match(String host, int port, InetSocketAddress peer) {
        if (port >= 0 && port != peer.getPort()) return false;
        var ip = peer.getAddress();
        if (host.equalsIgnoreCase(peer.getHostString()) || host.equalsIgnoreCase(ip.getHostAddress())) return true;
        try {
            // имя (mc-ru.org): адреса уже в кэше JVM — к нему только что подключались
            for (var a : InetAddress.getAllByName(host)) if (a.equals(ip)) return true;
        } catch (Exception ignored) {}
        return false;
    }

    static CustomQueryAnswerPayload response(Challenge c, SocketAddress remote, Map<String,String> env) {
        if (!trusted(remote, env)) {
            Log.line("honoka:auth: сервер "+remote+" не в списке своих — ключ не отправлен");
            return null;
        }
        String name = env.getOrDefault("HOKA26_NAME","");
        String hex = env.getOrDefault("HOKA26_KEY","");
        if (!name.matches("[a-zA-Z0-9_]{3,16}") || !hex.matches("[a-fA-F0-9]{64}")) return null;
        try {
            byte[] proof = sign(name, hex, c.nonce());
            return buf -> buf.writeBytes(proof);
        } catch (GeneralSecurityException ex) { return null; }
    }
}
