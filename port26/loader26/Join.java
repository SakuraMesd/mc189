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

    /**
     * Где окно игры на экране (лаунчер Cadance26 перетекает своим окном загрузки ровно в него и растворяется, ui/boot.rs):
     * «[boot] окно игры x y ширина высота масштаб» — положение и размер клиентской части в пикселях экрана.
     */
    static void windowRect() {
        try {
            long h = net.minecraft.client.Minecraft.getInstance().getWindow().handle();
            Class<?> v = Class.forName("org.lwjgl.sdl.SDLVideo"); // SDL3 через LWJGL — только в игре, не в пути сборки
            java.util.function.Supplier<java.nio.IntBuffer> ib = () -> java.nio.ByteBuffer.allocateDirect(4).order(java.nio.ByteOrder.nativeOrder()).asIntBuffer();
            var x = ib.get(); var y = ib.get(); var w = ib.get(); var hh = ib.get();
            v.getMethod("SDL_GetWindowPosition", long.class, java.nio.IntBuffer.class, java.nio.IntBuffer.class).invoke(null, h, x, y);
            v.getMethod("SDL_GetWindowSizeInPixels", long.class, java.nio.IntBuffer.class, java.nio.IntBuffer.class).invoke(null, h, w, hh);
            float k = (Float) v.getMethod("SDL_GetWindowDisplayScale", long.class).invoke(null, h);
            String line = "окно игры " + x.get(0) + " " + y.get(0) + " " + w.get(0) + " " + hh.get(0) + " " + k;
            System.out.println("[boot] " + System.currentTimeMillis() + " " + line);
            Log.line("[boot] " + line);
        } catch (Throwable t) {
            Log.line("[boot] окно игры: " + t);
        }
    }

    public static void boot(String what) {
        long now = System.currentTimeMillis();
        if (Agent.playAt > 0 && now >= Agent.playAt) what += " (от нажатия «Играть» " + (now - Agent.playAt) + " мс)";
        System.out.println("[boot] " + now + " " + what);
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
        // чанки этого входа приходят по сети чуть раньше, чем главный поток примет Login; старше 10 с — от прошлого мира
        if (firstIn != 0 && loginAt - firstIn > 10_000) resetSteps();
        frameAt = 0; worstFrame = 0;
        mark("вход принят (Login), экран " + name(Minecraft.getInstance().gui.screen())
            + (connectAt != 0 ? ", от подключения " + (loginAt - connectAt) + " мс" : ""));
    }

    // ---------- разбор входа по шагам (правки netChunkIn, netChunkUse, netPosition) ----------

    static final java.util.concurrent.atomic.AtomicInteger chunksIn = new java.util.concurrent.atomic.AtomicInteger();
    static volatile long firstIn, lastIn;
    static int chunksUsed;
    static long firstUsed, lastUsed, positionAt, frameAt, worstFrame;

    static void resetSteps() {
        chunksIn.set(0); firstIn = lastIn = 0;
        chunksUsed = 0; firstUsed = lastUsed = positionAt = 0;
    }

    /** Правка netChunkIn: пакет чанка разобран (поток Netty) — когда дошли данные сервера. */
    public static void chunkIn() {
        long now = System.currentTimeMillis();
        if (chunksIn.getAndIncrement() == 0) firstIn = now;
        lastIn = now;
    }

    /** Правка netChunkUse: чанк принят миром (главный поток). */
    public static void chunkUsed() {
        long now = System.currentTimeMillis();
        if (chunksUsed++ == 0) firstUsed = now;
        lastUsed = now;
    }

    /** Правка netPosition: позиция от сервера принята (главный поток). */
    public static void position() {
        if (positionAt == 0) positionAt = System.currentTimeMillis();
    }

    static String rel(long t) { return t == 0 || loginAt == 0 ? "—" : "+" + (t - loginAt); }

    /** Итог входа: где ушло время между Login и «мир на экране». */
    static String steps() {
        return "чанков из сети " + chunksIn.get() + " (" + rel(firstIn) + "…" + rel(lastIn) + " мс), принято миром " + chunksUsed
            + " (" + rel(firstUsed) + "…" + rel(lastUsed) + " мс), позиция " + rel(positionAt) + " мс, самый долгий кадр " + worstFrame + " мс";
    }

    /** Мир на экране после входа, случившегося не раньше after (мс). */
    static boolean ready(long after) {
        return shown && loginAt >= after;
    }

    /** Каждый кадр (Transfer.frame): первый кадр, меню, подключение, мир на экране — или вход прерван. */
    static void frame(long now) {
        var mc = Minecraft.getInstance();
        Screen s = mc.gui.screen();
        if (!firstFrame) { firstFrame = true; windowRect(); boot("первый кадр"); }
        if (!menu && mc.gui.overlay() == null) { menu = true; boot("ресурсы загружены, экран " + name(s)); }
        if (s instanceof ConnectScreen) {
            if (connectAt == 0) { connectAt = now; System.out.println("[join] " + now + " +0 подключение"); Log.line("[join] подключение"); }
        } else if (mc.level == null) connectAt = 0;
        if (loginAt == 0 || shown) return;
        if (frameAt != 0) worstFrame = Math.max(worstFrame, now - frameAt);
        frameAt = now;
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
        mark("мир на экране (экран загрузки закрыт)" + (Agent.playAt > 0 ? ", от нажатия «Играть» " + (now - Agent.playAt) + " мс" : ""));
        mark("шаги входа: " + steps());
        resetSteps();
        System.out.println("[mc189] JOINED");
    }
}
