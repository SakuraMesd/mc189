package honoka.loader26;

import java.net.*;
import java.util.*;
import io.netty.buffer.Unpooled;
import net.minecraft.resources.Identifier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;

final class AuthCheck {
    static void run() throws Exception {
        var read = ClientboundCustomQueryPacket.class.getDeclaredMethod("readPayload",Identifier.class,FriendlyByteBuf.class);
        read.setAccessible(true);
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (int i=0;i<16;i++) buf.writeByte(i);
            var challenge = (Auth.Challenge)read.invoke(null,Identifier.parse("honoka:auth"),buf);
            var env = Map.of("HOKA26_NAME","Alice","HOKA26_IP","127.0.0.1","HOKA26_PORT","12345",
                             "HOKA26_KEY","000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
            var peer = new InetSocketAddress("127.0.0.1",12345);
            if (Auth.response(challenge,peer,Map.of())!=null ||
                Auth.response(challenge,new InetSocketAddress("127.0.0.1",12346),env)!=null) throw new AssertionError();
            Auth.response(challenge,peer,env).write(buf);
            byte[] proof = new byte[buf.readableBytes()];
            buf.readBytes(proof);
            if (!HexFormat.of().formatHex(proof).equals("3f95f99c3eaf4430f9093299f4100dad6f563c06213ff31c20e19b8b24484df4"))
                throw new AssertionError();
            for (String id : List.of("honoka:auth","other:query")) {
                buf.writeZero(id.startsWith("other")?16:15);
                if (read.invoke(null,Identifier.parse(id),buf) instanceof Auth.Challenge || buf.isReadable())
                    throw new AssertionError(id);
            }
            System.out.println("auth26 test vector OK");
        } finally { buf.release(); }
    }
}
