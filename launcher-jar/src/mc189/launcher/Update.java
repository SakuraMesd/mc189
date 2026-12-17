package mc189.launcher;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Обновления клиента с нашего хоста — то же, что launcher/src/update.rs (docs/CLIENT-UPDATES.md): подписанный
 * список manifest.json + manifest.sig (ed25519), номер выпуска не откатывается, файлы по sha256 в кэше
 * &lt;данные&gt;/upd/files. Подпись проверяет сама Java (15+); на старой Java обновлений нет — играем на вшитом.
 */
final class Update {
    static final String PUBKEY = "15579be6886c3dd438413a23baa1b2f1cd37402d30d7434b09a269b76372a8e6";
    /** Сайт (docs/WEB-HOST.md); последний — прежний адрес, запасной на время переезда. Между ними — зеркала из подписанного списка. */
    static final String[] BASES = {"https://mc-ru.org/upd/", "https://node.hoka.ink:8444/cadance/upd/"};
    static final long MAX_FILE = 256L << 20;

    /** Свежие файлы этого запуска (null — вшитые). */
    static volatile byte[] loader;
    static volatile String retexture, modernSounds;

    static final class Manifest {
        final long seq;
        final JsonObject json;

        Manifest(long seq, JsonObject json) {
            this.seq = seq;
            this.json = json;
        }

        String[] entry(String name) {
            if (!json.has("files") || !json.getAsJsonObject("files").has(name)) return null;
            JsonObject e = json.getAsJsonObject("files").getAsJsonObject(name);
            String sha = e.get("sha256").getAsString().toLowerCase();
            if (!sha.matches("[0-9a-f]{64}")) return null;
            return new String[] {sha, e.has("size") ? e.get("size").getAsString() : "0"};
        }
    }

    static boolean on() {
        // проверочный jar (MC189_LAUNCHER_TEST=1 при сборке): только вшитый клиент, выпуск с хоста его не подменит
        return !"0".equals(System.getenv("CADANCE_UPD")) && Update.class.getResource("/launcher_test.txt") == null;
    }

    /** Откуда качать, по очереди: CADANCE_UPD_BASE (проверки; через пробел — несколько) или сайт, «mirrors» списка m, прежний адрес. */
    static List<String> bases(JsonObject m) {
        List<String> out = new ArrayList<String>();
        if (!on()) return out;
        String env = System.getenv("CADANCE_UPD_BASE");
        if (env != null && !env.trim().isEmpty()) return Arrays.asList(env.trim().split("\\s+"));
        out.add(BASES[0]);
        if (m != null && m.has("mirrors") && m.get("mirrors").isJsonArray())
            for (JsonElement e : m.getAsJsonArray("mirrors")) {
                String u = e.isJsonPrimitive() ? e.getAsString() : "";
                if (u.startsWith("https://") && !out.contains(u) && out.size() < 5) out.add(u);
            }
        if (!out.contains(BASES[1])) out.add(BASES[1]);
        return out;
    }

    /** Адрес файла. В зеркале с «{}» папок нет (выпуски GitHub) — на его место встаёт одно имя. */
    static String at(String base, String path) {
        if (base.contains("{}")) return base.replace("{}", path.substring(path.lastIndexOf('/') + 1));
        return (base.endsWith("/") ? base : base + "/") + path;
    }

    static byte[] get(String url, long limit) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(30000);
        if (c.getResponseCode() != 200) throw new IOException(url + ": HTTP " + c.getResponseCode());
        InputStream in = c.getInputStream();
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) {
                o.write(b, 0, n);
                if (o.size() > limit) throw new IOException(url + ": больше " + limit + " байт");
            }
            return o.toByteArray();
        } finally {
            in.close();
        }
    }

    static byte[] unhex(String s) {
        s = s.trim();
        if (s.length() % 2 != 0 || !s.matches("[0-9a-fA-F]*")) return null;
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 255));
        return s.toString();
    }

    static String sha256(byte[] b) throws IOException {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (Exception e) {
            throw new IOException(e.toString());
        }
    }

    /** Подпись ed25519 средствами Java 15+. Нет поддержки (Java 8–14) — исключение: обновления выключены. */
    static boolean verify(byte[] data, String sigHex) throws Exception {
        byte[] pk = unhex(PUBKEY), sig = unhex(sigHex);
        if (sig == null || sig.length != 64) return false;
        // открытый ключ ed25519 в X.509: заголовок 302a300506032b6570032100 + 32 байта
        byte[] x509 = new byte[44];
        byte[] head = unhex("302a300506032b6570032100");
        System.arraycopy(head, 0, x509, 0, 12);
        System.arraycopy(pk, 0, x509, 12, 32);
        PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(x509));
        Signature s = Signature.getInstance("Ed25519");
        s.initVerify(key);
        s.update(data);
        return s.verify(sig);
    }

    static Manifest parse(byte[] data, String sig) throws Exception {
        if (!verify(data, sig)) throw new IOException("подпись списка обновлений не сошлась — не беру");
        JsonObject j = new JsonParser().parse(new String(data, "UTF-8")).getAsJsonObject();
        return new Manifest(j.get("seq").getAsLong(), j);
    }

    static long seen(File d) {
        try {
            return Long.parseLong(new String(Install.read(new File(d, "seq")), "UTF-8").trim());
        } catch (Exception e) {
            return 0;
        }
    }

    /** Один поток за раз: обновление клиента и самого лаунчера пишут одни файлы upd/. */
    static synchronized Manifest fetch(File root) throws Exception {
        if (!on()) throw new IOException("обновления выключены (CADANCE_UPD=0)");
        File d = new File(root, "upd");
        long seen = seen(d);
        Manifest old = cached(root), m = null;
        byte[] data = null;
        String sig = null;
        StringBuilder why = new StringBuilder();
        for (String b : bases(old == null ? null : old.json)) {
            try {
                data = get(at(b, "manifest.json"), 1 << 20);
                sig = new String(get(at(b, "manifest.sig"), 4096), "UTF-8").trim();
                Manifest x = parse(data, sig);
                // зеркало отстало — спросить следующее
                if (x.seq < seen) throw new IOException("список обновлений старее принятого (" + x.seq + " < " + seen + ")");
                m = x;
                break;
            } catch (IOException | RuntimeException e) {
                why.append(why.length() > 0 ? "; " : "").append(b).append(": ").append(e.getMessage());
            }
        }
        if (m == null) throw new IOException(why.toString());
        d.mkdirs();
        Install.write(new File(d, "seq"), String.valueOf(m.seq).getBytes("UTF-8"));
        Install.write(new File(d, "manifest.json"), data);
        Install.write(new File(d, "manifest.sig"), sig.getBytes("UTF-8"));
        return m;
    }

    /** Последний принятый список (без связи с хостом). */
    static Manifest cached(File root) {
        try {
            File d = new File(root, "upd");
            Manifest m = parse(Install.read(new File(d, "manifest.json")), new String(Install.read(new File(d, "manifest.sig")), "UTF-8"));
            return m.seq >= seen(d) ? m : null;
        } catch (Exception e) {
            return null;
        }
    }

    static synchronized byte[] file(File root, Manifest m, String name) throws IOException {
        String[] e = m.entry(name);
        if (e == null) return null;
        String sha = e[0];
        long size = Long.parseLong(e[1]);
        File cache = new File(root, "upd/files");
        File f = new File(cache, sha);
        if (f.isFile()) {
            byte[] b = Install.read(f);
            if (sha.equals(sha256(b)) && (size == 0 || b.length == size)) return b;
        }
        if (!on()) return null;
        byte[] b = null;
        StringBuilder why = new StringBuilder();
        for (String base : bases(m.json)) {
            try {
                byte[] x = get(at(base, "files/" + sha), size > 0 ? Math.min(size, MAX_FILE) : MAX_FILE);
                if (!sha.equals(sha256(x)) || (size > 0 && x.length != size)) throw new IOException(name + ": sha256 не сошёлся — не беру");
                b = x;
                break;
            } catch (IOException err) {
                why.append(why.length() > 0 ? "; " : "").append(base).append(": ").append(err.getMessage());
            }
        }
        if (b == null) throw new IOException(why.toString());
        cache.mkdirs();
        Install.write(f, b);
        // старые версии файлов не копим: оставить только упомянутые в текущем списке
        java.util.Set<String> keep = new java.util.HashSet<String>();
        for (java.util.Map.Entry<String, com.google.gson.JsonElement> x : m.json.getAsJsonObject("files").entrySet())
            keep.add(x.getValue().getAsJsonObject().get("sha256").getAsString().toLowerCase());
        File[] all = cache.listFiles();
        if (all != null) for (File x : all) if (x.getName().matches("[0-9a-f]{64}") && !keep.contains(x.getName())) x.delete();
        return b;
    }

    /** Перед установкой: свежие загрузчик и списки (любая ошибка — в журнал, играем на сохранённом или вшитом). */
    static void check(Install.Progress p, File root) {
        loader = null;
        retexture = modernSounds = null;
        if (!on()) { // выключены (CADANCE_UPD=0) — только вшитое
            p.log("Обновления клиента выключены (CADANCE_UPD=0) — играю на вшитом");
            return;
        }
        Manifest m;
        try {
            m = fetch(root);
        } catch (Throwable e) {
            m = cached(root);
            String why = e instanceof java.security.NoSuchAlgorithmException ? "Java без ed25519 (нужна 15+)" : String.valueOf(e.getMessage());
            p.log("Обновления клиента: " + why + (m != null ? " — беру последний принятый выпуск " + m.seq : " — играю на вшитом"));
            if (m == null) return;
        }
        StringBuilder got = new StringBuilder();
        try {
            loader = file(root, m, "loader");
            if (loader != null) got.append("загрузчик");
        } catch (Throwable e) {
            p.log("Обновление загрузчика: " + e.getMessage() + " — беру вшитый");
        }
        try {
            byte[] r = file(root, m, "retexture");
            if (r != null) {
                retexture = new String(r, "UTF-8");
                got.append(got.length() > 0 ? ", " : "").append("retexture");
            }
            byte[] s = file(root, m, "modern_sounds");
            if (s != null) {
                modernSounds = new String(s, "UTF-8");
                got.append(got.length() > 0 ? ", " : "").append("modern_sounds");
            }
        } catch (Throwable e) {
            p.log("Обновление списков: " + e.getMessage() + " — беру вшитые");
        }
        p.log("Обновления клиента: выпуск " + m.seq + (got.length() > 0 ? " (" + got + ")" : ""));
    }

    private Update() {}
}
