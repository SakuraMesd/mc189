package honoka.loader26;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.server.packs.resources.ProfiledReloadInstance;

/**
 * Отметки времени запуска и входа (перенос Join.java 1.8.9, docs/FAST-START.md Б4): игру на этом ПК не запускаем —
 * раскладку времени подтверждает запуск юзера по этим строкам в stdout (лаунчер пишет его в журнал игры).
 * Формат: {@code [boot] <мс от 1970> <что>} и {@code [join] <мс от 1970> +<мс от входа> <что>}.
 * {@code [mc189] JOINED} — мир на экране (закрылся экран «Загрузка местности»): её ждёт лаунчер.
 * Слушатели перезагрузки ресурсов дольше 20 мс — {@code [boot] … ресурсы: <имя> N мс} (ProfiledReloadInstance игры;
 * -Dhonoka.reloadTimes=0 — без замера).
 */
public final class Join {
    private Join() {}

    static final long RELOAD_MIN_MS = 20;

    public static void boot(String what) {
        System.out.println("[boot] " + System.currentTimeMillis() + " " + what);
        Log.line("[boot] " + what);
    }

    // ---------- ресурсы ----------

    /** Правка netReloadProfile: SimpleReloadInstance.create(…, profiled) — замер по слушателям всегда. */
    public static boolean profile(boolean was) {
        return was || !"0".equals(System.getProperty("honoka.reloadTimes"));
    }

    /** Правка netReloadTimes: конец ProfiledReloadInstance.finish — время каждого слушателя. */
    public static List<?> reloads(List<?> states) {
        try {
            long total = 0;
            for (Object o : states) {
                if (!(o instanceof ProfiledReloadInstance.State s)) continue;
                long prep = s.preparationNanos().get() / 1_000_000, apply = s.reloadNanos().get() / 1_000_000;
                total += prep + apply;
                if (prep + apply >= RELOAD_MIN_MS)
                    boot("ресурсы: " + s.name() + " " + (prep + apply) + " мс (подготовка " + prep + ", применение " + apply + ")");
            }
            boot("ресурсы: слушателей " + states.size() + ", сумма " + total + " мс");
        } catch (Throwable t) {
            Log.error("время слушателей ресурсов", t);
        }
        return states;
    }

    // ---------- вход на сервер ----------

    static volatile long loginAt, connectAt;
    static boolean firstFrame, menu, shown;

    static void mark(String what) {
        long now = System.currentTimeMillis();
        System.out.println("[join] " + now + " +" + (loginAt == 0 ? 0 : now - loginAt) + " " + what);
        Log.line("[join] " + what);
    }

    static String name(Screen s) { return s == null ? "нет" : s.getClass().getName(); }

    /** Правка netLogin: конец ClientPacketListener.handleLogin (главный поток) — вход принят, открыт экран загрузки местности. */
    public static void login() {
        loginAt = System.currentTimeMillis();
        shown = false;
        mark("вход принят (Login), экран " + name(Minecraft.getInstance().gui.screen())
            + (connectAt != 0 ? ", от подключения " + (loginAt - connectAt) + " мс" : ""));
    }

    /** Мир на экране после входа, случившегося не раньше after (мс). */
    static boolean ready(long after) {
        return shown && loginAt >= after;
    }

    /** Каждый кадр (Transfer.frame): первый кадр, меню, подключение, мир на экране — или вход прерван. */
    static void frame(long now) {
        var mc = Minecraft.getInstance();
        Screen s = mc.gui.screen();
        if (!firstFrame) { firstFrame = true; boot("первый кадр"); }
        if (!menu && mc.gui.overlay() == null) { menu = true; boot("ресурсы загружены, экран " + name(s)); }
        if (s instanceof ConnectScreen) {
            if (connectAt == 0) { connectAt = now; System.out.println("[join] " + now + " +0 подключение"); Log.line("[join] подключение"); }
        } else if (mc.level == null) connectAt = 0;
        if (loginAt == 0 || shown) return;
        if (mc.level == null) {
            if (s != null && !(s instanceof LevelLoadingScreen || s instanceof ProgressScreen || s instanceof ConnectScreen)) {
                mark("вход прерван: мира нет, экран " + name(s));
                loginAt = 0;
            }
            return;
        }
        if (s != null || mc.player == null) return;
        shown = true;
        connectAt = 0;
        mark("мир на экране (экран загрузки закрыт)");
        System.out.println("[mc189] JOINED");
    }
}
