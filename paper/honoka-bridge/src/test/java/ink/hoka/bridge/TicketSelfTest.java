package ink.hoka.bridge;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Самотест проверки пропусков без сервера. Запуск — build.ps1 / build.sh (идёт после сборки). */
public final class TicketSelfTest {

    private static int failed = 0;

    private static void check(String what, Object got, Object want) {
        boolean ok = want.equals(got);
        System.out.println((ok ? "  ок   " : "  ОШИБКА ") + what + (ok ? "" : " — получили " + got + ", ждали " + want));
        if (!ok) failed++;
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Самотест HonokaBridge:");

        // 1. Сверка с хабом (server/src/dual.rs) — та же mac-функция.
        byte[] hubKey = TicketVerifier.parseSecret("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
        check("сверка с хабом: Bob_1 / 1800000000", TicketVerifier.sign(hubKey, "Bob_1", 1800000000L),
                "hk1~Bob_1~1800000000~897e84e1ba604c15fae4659bfbd90b59");
        // Второй вектор — посчитан отдельно Python (hmac/hashlib).
        byte[] pyKey = TicketVerifier.parseSecret("00112233445566778899AABBCCDDEEFF00112233445566778899aabbccddeeff");
        check("сверка с Python: Steve_01 / 1800000000", TicketVerifier.sign(pyKey, "Steve_01", 1800000000L),
                "hk1~Steve_01~1800000000~d204d386e1ce59acf3ba3b26a089be32");

        // 2. Секрет.
        check("пустой секрет не принимается", TicketVerifier.parseSecret("") == null, true);
        check("63 hex не принимается", TicketVerifier.parseSecret("0".repeat(63)) == null, true);
        check("не-hex не принимается", TicketVerifier.parseSecret("g".repeat(64)) == null, true);

        // 3. Проверка входа с подставными часами.
        AtomicLong now = new AtomicLong(1_900_000_000L);
        TicketVerifier v = new TicketVerifier(hubKey, now::get);
        long until = now.get() + 120;
        String t = TicketVerifier.sign(hubKey, "Bob_1", until);

        check("верный пропуск проходит", v.verify(t + ":25593", "Bob_1"), TicketVerifier.Result.OK);
        check("повтор того же пропуска", v.verify(t + ":25593", "Bob_1"), TicketVerifier.Result.REUSED);

        String t2 = TicketVerifier.sign(hubKey, "Bob_1", until + 1);
        check("чужой ник", v.verify(t2, "Alice"), TicketVerifier.Result.WRONG_NAME);
        check("ник другим регистром", v.verify(t2, "bob_1"), TicketVerifier.Result.WRONG_NAME);
        check("после отказа по нику пропуск не сгорел", v.verify(t2, "Bob_1"), TicketVerifier.Result.OK);

        check("просрочен на 1 с", v.verify(TicketVerifier.sign(hubKey, "Bob_1", now.get() - 1), "Bob_1"),
                TicketVerifier.Result.EXPIRED);
        check("срок == сейчас ещё проходит", v.verify(TicketVerifier.sign(hubKey, "Bob_1", now.get()), "Bob_1"),
                TicketVerifier.Result.OK);
        check("срок == сейчас+300 проходит", v.verify(TicketVerifier.sign(hubKey, "Bob_1", now.get() + 300), "Bob_1"),
                TicketVerifier.Result.OK);
        check("срок == сейчас+301 — слишком далеко", v.verify(TicketVerifier.sign(hubKey, "Bob_1", now.get() + 301), "Bob_1"),
                TicketVerifier.Result.TOO_FAR);
        check("хабовский вектор (1800000000) сейчас просрочен", v.verify(
                "hk1~Bob_1~1800000000~897e84e1ba604c15fae4659bfbd90b59", "Bob_1"), TicketVerifier.Result.EXPIRED);

        String t3 = TicketVerifier.sign(hubKey, "Bob_1", until + 2);
        char last = t3.charAt(t3.length() - 1);
        String broken = t3.substring(0, t3.length() - 1) + (last == '0' ? '1' : '0');
        check("испорченный mac", v.verify(broken, "Bob_1"), TicketVerifier.Result.BAD_MAC);
        check("mac в верхнем регистре", v.verify(t3.toUpperCase().replace("HK1", "hk1").replace("BOB_1", "Bob_1"), "Bob_1"),
                TicketVerifier.Result.BAD_FORMAT);
        check("подменён срок (mac от другого)", v.verify(t3.replace("~" + (until + 2) + "~", "~" + (until + 50) + "~"), "Bob_1"),
                TicketVerifier.Result.BAD_MAC);
        check("чужой секрет", new TicketVerifier(pyKey, now::get).verify(t3, "Bob_1"), TicketVerifier.Result.BAD_MAC);
        check("хвост после пропуска", v.verify(t3 + "x", "Bob_1"), TicketVerifier.Result.BAD_FORMAT);
        check("лишнее поле", v.verify(t3 + "~a", "Bob_1"), TicketVerifier.Result.BAD_FORMAT);
        check("пустой адрес", v.verify("", "Bob_1"), TicketVerifier.Result.NO_TICKET);
        check("обычный адрес сервера", v.verify("2.152.87.39:25593", "Bob_1"), TicketVerifier.Result.BAD_FORMAT);
        check("хвост Forge/Bungee через \\0 (как кладёт Paper)", v.verify(t3 + "\0FML3\0:25593", "Bob_1"),
                TicketVerifier.Result.OK);

        check("без секрета — отказ всем", new TicketVerifier(null, now::get).verify(t, "Bob_1"),
                TicketVerifier.Result.NO_SECRET);

        // 4. Использованные чистятся после срока.
        int before = v.usedCount();
        now.addAndGet(1000);
        v.verify(TicketVerifier.sign(hubKey, "Bob_1", now.get() + 10), "Bob_1");
        check("использованные вычищены после срока (было " + before + ")", v.usedCount(), 1);

        // 5. Гонка: 32 потока с одним пропуском — проходит ровно один.
        String race = TicketVerifier.sign(hubKey, "Bob_1", now.get() + 60);
        AtomicInteger oks = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        Thread[] th = new Thread[32];
        for (int i = 0; i < th.length; i++) {
            th[i] = new Thread(() -> {
                try { go.await(); } catch (InterruptedException ignored) { }
                if (v.verify(race, "Bob_1") == TicketVerifier.Result.OK) oks.incrementAndGet();
            });
            th[i].start();
        }
        go.countDown();
        for (Thread x : th) x.join();
        check("гонка 32 потоков: проходит ровно один", oks.get(), 1);

        System.out.println(failed == 0 ? "Самотест пройден." : "Самотест НЕ пройден: ошибок " + failed);
        System.exit(failed == 0 ? 0 : 1);
    }
}
