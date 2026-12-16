package ink.hoka.modules;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Файл модуля: module.json (id, version, server — класс серверной части), client.jar и client.sig — часть для игрока и её подпись. */
record ModuleFile(String id, String version, String server, byte[] jar, String sha, byte[] client, String clientSha, String clientSig) {
    private static final String KEY = "15579be6886c3dd438413a23baa1b2f1cd37402d30d7434b09a269b76372a8e6";

    static ModuleFile read(byte[] jar) throws IOException {
        String json = null, sig = "";
        byte[] client = null;
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(jar))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                if (e.getName().equals("module.json")) json = new String(z.readAllBytes(), StandardCharsets.UTF_8);
                else if (e.getName().equals("client.jar")) client = z.readAllBytes();
                else if (e.getName().equals("client.sig")) sig = new String(z.readAllBytes(), StandardCharsets.US_ASCII).trim();
            }
        }
        if (json == null) throw new IOException("это не модуль: внутри нет module.json (плагины Paper кладут в plugins/)");
        JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        String id = o.get("id").getAsString(), version = o.get("version").getAsString();
        if (!id.matches("[a-z0-9_-]{1,32}") || !version.matches("[0-9A-Za-z._+-]{1,32}")) throw new IOException("плохой id или version в module.json");
        String cs = client == null ? "" : sha(client);
        if (client != null && !signed(id, version, cs, sig))
            throw new IOException("клиентская часть не подписана — игроки её не примут. Собери: python tools/module26.py build");
        return new ModuleFile(id, version, o.has("server") ? o.get("server").getAsString() : null, jar, sha(jar), client, cs, sig);
    }

    private static boolean signed(String id, String version, String sha, String sig) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(HexFormat.of().parseHex("302a300506032b6570032100" + KEY))));
            s.update(("honoka-module26\n" + id + "\n" + version + "\n" + sha + "\n").getBytes(StandardCharsets.UTF_8));
            return s.verify(HexFormat.of().parseHex(sig));
        } catch (Exception e) {
            return false;
        }
    }

    private static String sha(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
