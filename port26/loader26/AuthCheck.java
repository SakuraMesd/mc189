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
            if (Auth.response(challenge,peer,Map.of())!=null) throw new AssertionError("без лаунчера");
            // W2-auth-transfer: тот же хост на другом порту («Хамелеон» после Transfer) — ответ есть; чужой хост — нет
            if (Auth.response(challenge,new InetSocketAddress("127.0.0.1",12346),env)==null) throw new AssertionError("другой порт");
            var foreign = new InetSocketAddress("127.0.0.2",12345);
            if (Auth.response(challenge,foreign,env)!=null) throw new AssertionError("чужой хост");
            // список лаунчера HOKA26_HOSTS (с портом — только он)
            var hosts = new HashMap<>(env); hosts.put("HOKA26_HOSTS"," 10.0.0.9 , 127.0.0.2:12345");
            if (!Auth.trusted(foreign,hosts) || Auth.trusted(new InetSocketAddress("127.0.0.2",1),hosts)
                || !Auth.trusted(new InetSocketAddress("10.0.0.9",7),hosts)) throw new AssertionError("HOKA26_HOSTS");
            // цель Transfer от своего сервера — своя (только этот порт)
            Auth.transferred.add("127.0.0.3:25698");
            try {
                if (!Auth.trusted(new InetSocketAddress("127.0.0.3",25698),env) || Auth.trusted(new InetSocketAddress("127.0.0.3",25699),env))
                    throw new AssertionError("цель Transfer");
            } finally { Auth.transferred.clear(); }
            if (!Auth.entry("[::1]:5", new InetSocketAddress("::1",5)) || Auth.entry("[::1]:5", new InetSocketAddress("::1",6)))
                throw new AssertionError("v6");
            // переход: разбор honoka:transfer, режим из лаунчера, метка выпуска в привете
            if (!"cham".equals(Transfer.parse("{\"server\":\"cham\",\"name\":\"Хамелеон\"}".getBytes("UTF-8")))
                || Transfer.parse("{\"server\":\"../x\"}".getBytes("UTF-8"))!=null || Transfer.parse(new byte[]{1})!=null
                || !Transfer.name("{\"server\":\"cham\",\"name\":\"Хамелеон\"}".getBytes("UTF-8"),"cham").equals("Хамелеон"))
                throw new AssertionError("honoka:transfer");
            if (!Transfer.start("cham").equals("cham") || !Transfer.start("a b").isEmpty() || !Transfer.start(null).isEmpty())
                throw new AssertionError("honoka.go");
            byte[] hello = Channels.helloBody();
            if (hello[0]!=1 || Channels.build().isEmpty() || !new String(hello,1,hello.length-1,"UTF-8").equals(Channels.build()))
                throw new AssertionError("hohello: метка выпуска");
            if (!Join.profile(false) || !Join.profile(true)) throw new AssertionError("замер ресурсов");
            System.out.println("auth26: другой порт того же хоста — да, чужой хост — нет, HOKA26_HOSTS, цель Transfer; transfer, go, метка "+Channels.build()+" OK");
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
