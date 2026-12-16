package mc189.loader;

import java.lang.reflect.Field;
import java.util.ArrayDeque;

/**
 * Отметки времени запуска и входа (docs/FAST-START.md Б4, З4): игру на этом ПК не запускаем, раскладку времени
 * подтверждает один реальный запуск юзера — по этим строкам в last-game.log.
 *
 * Формат: {@code [boot] <мс от 1970> <что>} и {@code [join] <мс от 1970> +<мс от MC189|Hello> <что>} — те же часы,
 * что timestamp у log4j («Connecting to …»), и та же строка лаунчера {@code [launch] <мс от 1970> …}.
 * {@code [mc189] JOINED} — мир на экране (закрылся экран «Загрузка местности»): её ждёт Cadance (watch_join).
 */
public final class Join {
    private Join() {}

    // ---------- запуск ----------

    public static void boot(String what) {
        System.out.println("[boot] " + System.currentTimeMillis() + " " + what);
    }

    /** вложенные слушатели перезагрузки ресурсов: имя, начало */
    private static final ArrayDeque<Object[]> reloads = new ArrayDeque<Object[]>();
    /** слушателей короче этого не печатаем (их десятки) */
    private static final long RELOAD_MIN_NS = 20_000_000L;

    /** Вшито вокруг IResourceManagerReloadListener.onResourceManagerReload в SimpleReloadableResourceManager. */
    public static void reloadStart(Object listener, Object manager) {
        String name = listener == null ? "?" : listener.getClass().getName();
        reloads.push(new Object[] {name, System.nanoTime()});
        Splash.listener(name);
    }

    public static void reloadEnd() {
        Object[] r = reloads.poll();
        if (r == null) return;
        long ns = System.nanoTime() - (Long) r[1];
        Splash.listenerDone((String) r[0]);
        if (ns >= RELOAD_MIN_NS) boot("ресурсы: " + r[0] + " " + ns / 1_000_000 + " мс");
    }

    // ---------- вход на сервер ----------

    private static long hello;
    private static Object terrain;
    private static boolean shown;
    private static long shownAt;
    private static int cols, applied, wins;
    private static Field fScreen;

    private static void mark(String what) {
        long now = System.currentTimeMillis();
        System.out.println("[join] " + now + " +" + (now - hello) + " " + what);
    }

    static Object screen() {
        try {
            if (fScreen == null) {
                fScreen = Tall.cMc.getDeclaredField("m"); // Minecraft.currentScreen
                fScreen.setAccessible(true);
            }
            return fScreen.get(Tall.fMcInst.get(null));
        } catch (Throwable t) {
            return null;
        }
    }

    /** MC189|Hello (главный поток, после JoinGame — открыт экран «Загрузка местности»). */
    static void hello() {
        hello = System.currentTimeMillis();
        terrain = screen();
        shown = false;
        cols = applied = wins = 0;
        mark("MC189|Hello, экран " + (terrain == null ? "нет" : terrain.getClass().getName()));
    }

    static void sent() {
        if (hello != 0) mark("отправлены Hi, Auth");
    }

    static void win() {
        if (hello != 0 && wins++ < 3) mark("MC189|Win #" + wins);
    }

    static void world(int w) {
        if (hello != 0 && !shown) mark("MC189|World " + w);
    }

    static void col() {
        if (hello == 0) return;
        cols++;
        if (cols == 1 || cols == 25 || cols == 100 || cols == 500 || cols == 1089 || cols % 1000 == 0) mark("получено Col: " + cols);
    }

    static void applied() {
        if (hello == 0) return;
        applied++;
        if (applied == 1 || applied == 25 || applied == 100 || applied == 500 || applied == 1089 || applied % 1000 == 0) mark("применено Col: " + applied);
    }

    /** Есть ли мир у клиента: TRUE/FALSE, null — не узнать (отражение не сработало). */
    private static Boolean world() {
        try {
            return Tall.fMcWorld.get(Tall.fMcInst.get(null)) != null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Каждый кадр: экран загрузки закрылся и мир есть — мир на экране. Мира нет (вышел, выкинули — игра сначала
     * выгружает мир, потом открывает меню / «Отключено») — вход прерван, JOINED не печатаем.
     */
    static void tick() {
        if (hello == 0 || shown) return;
        Object s = screen();
        if (terrain != null && s == terrain) return;
        Boolean w = world();
        if (w != null && !w) {
            mark("вход прерван: мира нет, экран " + (s == null ? "нет" : s.getClass().getName()));
            hello = 0;
            return;
        }
        shown = true;
        shownAt = System.nanoTime();
        mark("мир на экране (экран загрузки закрыт), Col получено " + cols + ", применено " + applied);
        System.out.println("[mc189] JOINED");
    }

    /** Мир на экране после последнего MC189|Hello. */
    static boolean ready() {
        return hello != 0 && shown;
    }

    /** дольше этого от Hello ускорение не держим, даже если экран загрузки так и не закрылся */
    static final long BOOST_MAX_MS = 60_000L;

    /** Пока открыт экран загрузки и 3 с после — применять столбцы быстрее (docs/FAST-START.md Б5); не дольше минуты. */
    static boolean boost() {
        if (hello == 0 || System.currentTimeMillis() - hello > BOOST_MAX_MS) return false;
        return !shown || System.nanoTime() - shownAt < 3_000_000_000L;
    }
}
