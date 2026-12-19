package honoka.loader26;

import honoka.loader26.kit.Kit;
import java.io.ByteArrayOutputStream;
import java.lang.instrument.ClassFileTransformer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Проверка модулей клиента и правок на ходу без игры (VerifyHot + VerifyModule 1.8.9; пакет W2-mods). Запуск — под агентом
 * (-javaagent:loader26.jar, build.ps1): Hot before/after на образце (как VerifyHot), модуль check из modules26c, подписанный
 * ВРЕМЕННЫМ ключом этой проверки, — список, докачка кусками, кэш, правки Look.panel и net.minecraft.client.Minecraft.tick
 * (класс только загружен, без окна), замена версии на ходу с save/restore, hello и menu на ModKit, неверная подпись и подменённый
 * файл — отказ, снятие всех модулей — байткод обоих классов прежний (сверка байт за байтом).
 * java -javaagent:loader26.jar -cp … honoka.loader26.ModsCheck &lt;check.jar&gt; &lt;hello.jar&gt; &lt;menu.jar&gt;
 */
public final class ModsCheck {
    static int probe(int a, long b, String c) {
        int r = a;
        for (int i = 0; i < b; i++) r += c.length();
        return r;
    }

    static String text(boolean v) {
        return v ? "да" : "нет";
    }

    static int bad;

    static void ok(boolean v, String what) {
        System.out.println("MODS: " + what + (v ? " — верно" : " — НЕВЕРНО"));
        if (!v) bad++;
    }

    /** Байты класса, как их видит Java после всех правок (наблюдатель стоит после Hot). */
    static final Map<String, byte[]> seen = new ConcurrentHashMap<>();

    static byte[] bytes(Class<?> c) throws Exception {
        seen.remove(c.getName().replace('.', '/'));
        Hot.inst.retransformClasses(c);
        return seen.get(c.getName().replace('.', '/'));
    }

    static KeyPair pair;

    static String sign(String id, String ver, String sha) throws Exception {
        Signature s = Signature.getInstance("Ed25519");
        s.initSign(pair.getPrivate());
        s.update((ClientMods.SIGNED + id + "\n" + ver + "\n" + sha + "\n").getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(s.sign());
    }

    static String entry(String id, String ver, byte[] jar, String sig) {
        return "{\"id\":\"" + id + "\",\"version\":\"" + ver + "\",\"sha\":\"" + ClientMods.sha(jar) + "\",\"size\":" + jar.length + ",\"sig\":\"" + sig + "\"}";
    }

    static void list(String... entries) {
        byte[] j = ("[" + String.join(",", entries) + "]").getBytes(StandardCharsets.UTF_8);
        byte[] b = new byte[j.length + 1];
        b[0] = 1;
        System.arraycopy(j, 0, b, 1, j.length);
        ClientMods.onPayload(ClientMods.CH, b);
    }

    /** Сервер: ответить на запросы кусков из sink (куски по 1000 байт — проверка склейки). served — sha → что отдавать. */
    static int serve(Map<String, byte[]> served) {
        int pieces = 0;
        for (int round = 0; round < 10000; round++) {
            String q = null;
            for (String s : ClientMods.sink) if (s.startsWith(ClientMods.CH_C + "\u241f02")) q = s;
            if (q == null) return pieces;
            ClientMods.sink.remove(q);
            byte[] r = HexFormat.of().parseHex(q.substring(q.indexOf('\u241f') + 1));
            String sha = new String(r, 2, 64, StandardCharsets.US_ASCII);
            int off = ByteBuffer.wrap(r, 66, 4).getInt();
            byte[] d = served.get(sha);
            if (d == null) continue;
            int n = Math.min(1000, d.length - off);
            ByteBuffer p = ByteBuffer.allocate(74 + n).put((byte) 2).put((byte) 64).put(sha.getBytes(StandardCharsets.US_ASCII)).putInt(off).putInt(d.length).put(d, off, n);
            ClientMods.onPayload(ClientMods.CH, p.array());
            pieces++;
        }
        return pieces;
    }

    /** Тот же модуль с другой версией в client.json (другой файл — другой sha). */
    static byte[] withVersion(byte[] jar, String ver) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var z = new ZipInputStream(new java.io.ByteArrayInputStream(jar)); var o = new ZipOutputStream(out)) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                byte[] d = z.readAllBytes();
                if (e.getName().equals("client.json")) d = new String(d, StandardCharsets.UTF_8).replaceAll("\"version\"\\s*:\\s*\"[^\"]*\"", "\"version\":\"" + ver + "\"").getBytes(StandardCharsets.UTF_8);
                o.putNextEntry(new ZipEntry(e.getName()));
                o.write(d);
            }
        }
        return out.toByteArray();
    }

    public static void main(String[] a) throws Throwable {
        if (!Hot.can()) {
            System.out.println("MODS: правки на ходу недоступны — запуск без -javaagent или без Can-Retransform-Classes — НЕВЕРНО");
            System.exit(1);
        }
        honoka.loader26.kit.Gfx.headless = true;
        List<String> logs = java.util.Collections.synchronizedList(new ArrayList<>());
        Kit.logOut = s -> {
            logs.add(s);
            System.out.println("  " + s);
        };
        Path tmp = Files.createTempDirectory("mods26-check");
        ClientMods.testDir = tmp;
        ClientMods.sink = new java.util.concurrent.CopyOnWriteArrayList<>();
        pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] pub = pair.getPublic().getEncoded();
        ClientMods.testKey = HexFormat.of().formatHex(Arrays.copyOfRange(pub, pub.length - 32, pub.length));

        // 1. Hot на образце (VerifyHot 1.8.9)
        ClassLoader l = ModsCheck.class.getClassLoader();
        String me = "honoka/loader26/ModsCheck", d = "(IJLjava/lang/String;)I";
        StringBuilder s = new StringBuilder();
        s.append(probe(1, 2, "ab"));
        int x = Hot.add(l, me, "probe", d, false, q -> {
            ((Object[]) q[1])[1] = 3L;
            return null;
        });
        s.append(' ').append(probe(1, 2, "ab"));
        int y = Hot.add(l, me, "probe", d, true, q -> (Integer) q[1] * 10);
        s.append(' ').append(probe(1, 2, "ab"));
        int z = Hot.add(l, me, "text", "(Z)Ljava/lang/String;", false, q -> new Object[] {"моё"});
        s.append(' ').append(text(true));
        Hot.remove(Arrays.asList(x, z));
        s.append(' ').append(probe(1, 2, "ab")).append(' ').append(text(true));
        Hot.remove(List.of(y));
        s.append(' ').append(probe(1, 2, "ab"));
        try {
            Hot.add(l, me, "nope", "()V", false, q -> null);
            s.append(" принят");
        } catch (IllegalArgumentException e) {
            s.append(" отказ");
        }
        ok(s.toString().equals("5 7 70 моё 50 да 5 отказ"), "Hot до/после на образце: " + s);

        // наблюдатель байт — после Hot (PatchesMods.install поставил Hot первым)
        Hot.inst.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader cl, String n, Class<?> c, java.security.ProtectionDomain pd, byte[] b) {
                if (n != null && c != null) seen.put(n, b.clone());
                return null;
            }
        }, true);
        Class<?> mc = Class.forName("net.minecraft.client.Minecraft", false, l);
        Class<?> look = Class.forName("honoka.loader26.kit.Look", true, l);
        byte[] mc0 = bytes(mc), look0 = bytes(look), self0 = bytes(ModsCheck.class);
        ok(mc0 != null && look0 != null, "байткод Minecraft (" + (mc0 == null ? 0 : mc0.length) + ") и Look получен без окна");
        ok(Arrays.equals(self0, bytes(ModsCheck.class)), "образец после снятия правок — прежний байткод");

        // 2. список: check подписан, bad — подпись чужая, evil — подпись верна, а файл подменён
        byte[] check = Files.readAllBytes(Path.of(a[0])), hello = Files.readAllBytes(Path.of(a[1])), menu = Files.readAllBytes(Path.of(a[2]));
        byte[] evil = withVersion(check, "6.6.6");
        Map<String, byte[]> served = new LinkedHashMap<>();
        served.put(ClientMods.sha(check), check);
        byte[] forged = evil.clone();
        forged[forged.length / 2] ^= 1; // сервер отдаёт другой файл того же размера
        served.put(ClientMods.sha(evil), forged);
        list(entry("check", "1.0.0", check, sign("check", "1.0.0", ClientMods.sha(check))),
            entry("bad", "1.0.0", hello, sign("bad", "1.0.1", ClientMods.sha(hello))),
            entry("evil", "6.6.6", evil, sign("evil", "6.6.6", ClientMods.sha(evil))));
        int pieces = serve(served);
        ClientMods.tick();
        ok("1.0.0".equals(ClientMods.version("check")) && pieces > 1 && Files.isRegularFile(tmp.resolve(ClientMods.sha(check))),
            "check 1.0.0 загружен: кусков " + pieces + ", кэш mods26/<sha>");
        ok(ClientMods.version("bad") == null, "неверная подпись — модуль отклонён");
        ok(ClientMods.version("evil") == null && !Files.exists(tmp.resolve(ClientMods.sha(evil))), "подменённый файл (sha не тот) — отклонён");
        ok(ClientMods.hooks("check") == 2 && Hot.count() == 2, "у check две правки (Look.panel до, Minecraft.tick после)");
        byte[] mc1 = bytes(mc), look1 = bytes(look);
        ok(!Arrays.equals(mc0, mc1) && !Arrays.equals(look0, look1), "вставки в Minecraft.tick и Look.panel стоят");
        try {
            honoka.loader26.kit.Look.panel(null, "Заголовок", 0, 0, 100, 60);
        } catch (Throwable ignored) { // без окна рисование может не дойти до конца — важна вставка в начале
        }
        ok(logs.stream().anyMatch(t -> t.contains("правка загрузчика сработала")), "before на заголовок панели сработал");

        // 3. новая версия на ходу: save/restore, правки прежней сняты, новой — стоят
        byte[] check2 = withVersion(check, "1.0.1");
        served.put(ClientMods.sha(check2), check2);
        list(entry("check", "1.0.1", check2, sign("check", "1.0.1", ClientMods.sha(check2))),
            entry("hello", "1.0.0", hello, sign("hello", "1.0.0", ClientMods.sha(hello))),
            entry("menu", "2.0.0", menu, sign("menu", "2.0.0", ClientMods.sha(menu))));
        served.put(ClientMods.sha(hello), hello);
        served.put(ClientMods.sha(menu), menu);
        serve(served);
        ClientMods.tick();
        serve(served);
        ok("1.0.1".equals(ClientMods.version("check")) && Hot.count() == 2 && !Arrays.equals(mc0, bytes(mc)), "check обновлён на ходу до 1.0.1, правок снова две");
        long again = logs.stream().filter(t -> t.contains("правка загрузчика сработала")).count();
        try {
            honoka.loader26.kit.Look.panel(null, "Заголовок", 0, 0, 100, 60);
        } catch (Throwable ignored) {
        }
        ok(again == 1 && logs.stream().filter(t -> t.contains("правка загрузчика сработала")).count() == 1, "restore передал состояние (повторно в журнал не пишет)");
        ok("1.0.0".equals(ClientMods.version("hello")) && "2.0.0".equals(ClientMods.version("menu")), "hello и menu на ModKit загружены");
        ClientMods.sink.clear();
        ClientMods.onPayload("hello", "Привет".getBytes(StandardCharsets.UTF_8));
        ok(ClientMods.sink.contains("hello\u241f" + HexFormat.of().formatHex("Привет".getBytes(StandardCharsets.UTF_8))), "hello ответил по honoka:hello");

        // 4. тестовый ключ вне проверки не действует
        honoka.loader26.kit.Gfx.headless = false;
        boolean outside = ClientMods.trusted("check", "1.0.1", ClientMods.sha(check2), sign("check", "1.0.1", ClientMods.sha(check2)));
        honoka.loader26.kit.Gfx.headless = true;
        ok(!outside, "в игре временный ключ проверки не принимается (только ключ обновлений)");

        // 5. сервер убрал всё — модули сняты, методы прежние
        list();
        ok(ClientMods.version("check") == null && ClientMods.version("hello") == null && Hot.count() == 0, "пустой список — модули сняты");
        ok(Arrays.equals(mc0, bytes(mc)) && Arrays.equals(look0, bytes(look)), "после снятия байткод Minecraft и Look — прежний");

        System.out.println("MODS: " + (bad == 0 ? "всё верно" : "ошибок " + bad));
        System.exit(bad == 0 ? 0 : 1);
    }

    private ModsCheck() {}
}
