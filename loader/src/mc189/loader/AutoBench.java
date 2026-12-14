package mc189.loader;

/**
 * Прогон замера без человека (docs/PILOT.md), только с -Dmc189.pilot: вошли в лобби — открыть меню режимов (/menu) и
 * выбрать нужный (mode=paper). Дальше работает 26.3 (mc189.dual.lw3.Bench), потом игра закрывается сама.
 */
final class AutoBench {
    private static final String CONF = System.getProperty("mc189.pilot");
    /** сколько стоять в лобби до выбора режима: --wait (проверка загрузки заранее) */
    private static final long WAIT = CONF == null ? 0 : Long.parseLong(opt("wait", "4")) * 1000;
    private static long worldAt, next;
    private static int asked;
    private static boolean chosen, failed;

    static boolean on() {
        return CONF != null;
    }

    static String opt(String k, String def) {
        for (String s : CONF.split(",")) if (s.startsWith(k + "=")) return s.substring(k.length() + 1);
        return def;
    }

    /** Каждый кадр 1.8.9. */
    static void pump() {
        if (CONF == null || failed) return;
        long now = System.currentTimeMillis();
        if (now < next) return;
        next = now + 500;
        try {
            Object h = Tall.session == null ? null : Tall.session.get();
            if (h == null || Tall.mcWorld() == null) {
                worldAt = 0;
                return;
            }
            if (worldAt == 0) {
                worldAt = now;
                System.out.println("[pilot] в лобби");
                return;
            }
            if (chosen || now - worldAt < WAIT) return;
            String id = opt("mode", "paper");
            for (ModeSelect.Mode m : ModeSelect.INSTANCE.modes) {
                if (!m.id.equals(id)) continue;
                chosen = true;
                System.out.println("[pilot] выбираю режим " + id);
                ModeSelect.INSTANCE.choose(m);
                return;
            }
            if (asked >= 6) {
                fail("меню режимов не пришло или в нём нет «" + id + "»");
                return;
            }
            asked++;
            next = now + 5000;
            Object chat = Class.forName("ie", true, Items.cl()).getConstructor(String.class).newInstance("/menu");
            Tall.mSend.invoke(h, chat);
        } catch (Throwable t) {
            fail(String.valueOf(t));
        }
    }

    /** Вернулись из режима: прогон либо закончен (окно закрывается), либо режим не пустил. */
    static void back(String why) {
        if (CONF != null && chosen) fail("26.3 вернула в лобби: " + why);
    }

    private static void fail(String why) {
        failed = true;
        System.out.println("[pilot] ОШИБКА: " + why);
        System.out.println("[pilot] конец");
    }

    private AutoBench() {}
}
