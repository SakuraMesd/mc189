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

    static CustomQueryAnswerPayload response(Challenge c, SocketAddress remote, Map<String,String> env) {
        if (!(remote instanceof InetSocketAddress peer) || peer.isUnresolved() ||
            !peer.getAddress().getHostAddress().equals(env.get("HOKA26_IP")) ||
            !Integer.toString(peer.getPort()).equals(env.get("HOKA26_PORT"))) return null;
        String name = env.getOrDefault("HOKA26_NAME","");
        String hex = env.getOrDefault("HOKA26_KEY","");
        if (!name.matches("[a-zA-Z0-9_]{3,16}") || !hex.matches("[a-fA-F0-9]{64}")) return null;
        try {
            byte[] proof = sign(name, hex, c.nonce());
            return buf -> buf.writeBytes(proof);
        } catch (GeneralSecurityException ex) { return null; }
    }
}
