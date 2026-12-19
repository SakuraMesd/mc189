package honoka.loader26;

import com.mojang.blaze3d.platform.InputConstants;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;

/**
 * Ввод окон ModuleScreen без окна игры (баг «из меню режимов нельзя выйти», 20 дек): 26.4.1 получает ввод через SDL3,
 * KeyEvent.key() — скан-код SDL (Esc 41), кнопки мыши — SDL (левая 1, правая 3). Прежде ModuleScreen ждал коды GLFW
 * (Esc 256, левая 0) — Esc и клики до окон не доходили. Здесь события собираются так же, как SDLEventHandler игры,
 * и идут через настоящий ModuleScreen.keyPressed в холст (меню режимов студии), ModesView, ListView и Paint.
 * Аргумент — menus/modes.json модуля canvas (необязательно; без него — встроенный образец кнопки «закрыть»).
 */
final class InputCheck {
    static int fails;
    static void check(boolean ok, String what) {
        System.out.println((ok ? "ok   " : "FAIL ") + what);
        if (!ok) fails++;
    }
    /** Как SDLEventHandler.handleKeyEvent: KeyEvent(скан-код, код клавиши, mod, повтор). */
    static KeyEvent sdlKey(int scancode, int keycode) { return new KeyEvent(scancode, keycode, 0, false); }

    /** ModuleScreen без конструктора Screen (тому нужен Minecraft): только поля окна. */
    static ModuleScreen screen(Win w) throws Exception {
        var f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        f.setAccessible(true);
        Object u = f.get(null);
        var s = (ModuleScreen) u.getClass().getMethod("allocateInstance", Class.class).invoke(u, ModuleScreen.class);
        Field win = ModuleScreen.class.getDeclaredField("win");
        win.setAccessible(true);
        win.set(s, w);
        return s;
    }
    static boolean escCloses(Win w) throws Exception {
        ModuleScreen.closedHeadless = null;
        boolean taken = screen(w).keyPressed(sdlKey(InputConstants.KEY_ESCAPE, 0x1B));
        return taken && ModuleScreen.closedHeadless == w;
    }

    public static void main(String[] a) throws Exception {
        Gfx.headless = true;
        var sink = new ArrayList<byte[]>();
        try {
            // игра сама: Esc — скан-код 41, левая кнопка — 1, правая — 3
            KeyEvent esc = sdlKey(InputConstants.KEY_ESCAPE, 0x1B);
            check(esc.isEscape() && esc.key() == 41, "KeyEvent Esc игры — скан-код SDL 41");
            check(new MouseButtonInfo(1, 0).isLeftMouse() && new MouseButtonInfo(3, 0).isRightMouse(), "кнопки мыши игры — SDL 1/3");
            // перевод в коды окон 1.8.9
            int[][] keys = {{InputConstants.KEY_ESCAPE, 1}, {InputConstants.KEY_RETURN, 28}, {InputConstants.KEY_NUMPADENTER, 156},
                {InputConstants.KEY_UP, 200}, {InputConstants.KEY_DOWN, 208}, {InputConstants.KEY_PAGEUP, 201}, {InputConstants.KEY_PAGEDOWN, 209},
                {InputConstants.KEY_HOME, 199}, {InputConstants.KEY_END, 207}, {InputConstants.KEY_TAB, 15}, {InputConstants.KEY_H, 35}, {InputConstants.KEY_K, 37}};
            boolean keysOk = true;
            for (int[] k : keys) keysOk &= ModuleScreen.lwjgl(k[0]) == k[1];
            check(keysOk && ModuleScreen.lwjgl(256) != 1, "скан-коды SDL → LWJGL 2 (Esc 1, Enter 28, ↑↓, PgUp/PgDn, Home/End, Tab, H, K)");
            check(ModuleScreen.button(InputConstants.MOUSE_BUTTON_LEFT) == 0 && ModuleScreen.button(InputConstants.MOUSE_BUTTON_RIGHT) == 1
                && ModuleScreen.button(InputConstants.MOUSE_BUTTON_MIDDLE) == 2, "кнопки SDL → 0 левая, 1 правая, 2 средняя");

            // холст: меню режимов студии — Esc и кнопка action "close" закрывают, CLOSED серверу
            CanvasView.sink = sink;
            String json = a.length > 0 && Files.exists(Path.of(a[0])) ? Files.readString(Path.of(a[0]), StandardCharsets.UTF_8) : """
                {"id":"modes","w":640,"h":360,"tab":"catalog","els":[
                 {"id":"exit","type":"button","action":"close","tab":"catalog","x":408,"y":18,"w":132,"h":17,"color":"#00000000"},
                 {"id":"card0","type":"button","action":"tab:prison","tab":"catalog","x":94,"y":147,"w":67,"h":94}]}""";
            var c = CanvasView.parse(json, false);
            check(escCloses(c) && sink.size() == 1 && new String(sink.get(0), StandardCharsets.UTF_8).equals("\u0003" + c.id),
                "холст " + c.id + ": Esc (ModuleScreen.keyPressed) — закрыт, CLOSED серверу");
            c = CanvasView.parse(json, false);
            c.size(3440, 1369);
            CanvasView.El exit = null;
            for (var e : c.els) if (e.type.equals("button") && e.action.equals("close") && c.visible(e)) exit = e;
            check(exit != null, "холст: есть видимая кнопка action close");
            if (exit != null) {
                int x = (int) (c.ox + (exit.x + exit.w / 2) * c.sc), y = (int) (c.oy + (exit.y + exit.h / 2) * c.sc);
                sink.clear();
                ModuleScreen.closedHeadless = null;
                c.click(x, y, ModuleScreen.button(InputConstants.MOUSE_BUTTON_RIGHT));
                check(ModuleScreen.closedHeadless == null && sink.isEmpty(), "холст: правая кнопка по «закрыть» — ничего");
                c.click(x, y, ModuleScreen.button(new MouseButtonInfo(InputConstants.MOUSE_BUTTON_LEFT, 0).button()));
                check(ModuleScreen.closedHeadless == c && sink.size() == 1, "холст: левая кнопка мыши SDL по «закрыть» — закрыт");
            }
            CanvasView.sink = null;

            // меню режимов (honoka:modes): Esc и крестик
            ModesView.sink = sink;
            var mv = new ModesView();
            mv.load(Channels.json("{\"title\":\"Режимы\",\"online\":3,\"modes\":[{\"id\":\"sao\",\"name\":\"SAO\"}]}"));
            mv.size(1920, 1080);
            mv.opened();
            mv.openedAt = 0;
            mv.layout();
            check(escCloses(mv), "ModesView: Esc — закрыт");
            ModuleScreen.closedHeadless = null;
            int cx = -1, cy = -1;
            for (int y = 0; y < 1080 / mv.sc && cx < 0; y++) for (int x = 0; x < 1920 / mv.sc; x++) if (mv.overClose(x, y)) { cx = x; cy = y; break; }
            if (cx >= 0) mv.click((cx + 1) * mv.sc, (cy + 1) * mv.sc, ModuleScreen.button(InputConstants.MOUSE_BUTTON_LEFT));
            check(cx >= 0 && ModuleScreen.closedHeadless == mv, "ModesView: левая кнопка по крестику — закрыт");
            ModesView.sink = null;

            // окно сервера (honoka:ui list): Esc и крестик, CLOSED
            ListView.sink = sink;
            var lv = new ListView(UiModel.parse("{\"id\":\"shop\",\"title\":\"Магазин\",\"items\":[{\"key\":\"a\",\"title\":\"A\"}]}"));
            lv.size(1920, 1080);
            lv.layout();
            sink.clear();
            check(escCloses(lv) && sink.size() == 1, "ListView: Esc — закрыт, CLOSED серверу");
            lv = new ListView(UiModel.parse("{\"id\":\"shop2\",\"title\":\"Магазин\",\"items\":[{\"key\":\"a\",\"title\":\"A\"}]}"));
            lv.size(1920, 1080);
            lv.layout();
            int[] cb = lv.closeBox();
            ModuleScreen.closedHeadless = null;
            lv.click((cb[0] + cb[2] / 2) * lv.sc, (cb[1] + cb[3] / 2) * lv.sc, ModuleScreen.button(InputConstants.MOUSE_BUTTON_LEFT));
            check(ModuleScreen.closedHeadless == lv, "ListView: левая кнопка по крестику — закрыт");
            ListView.sink = null;

            // раскраска: Esc (скан-код SDL) через ModuleScreen.keyPressed
            check(escCloses(new Paint()), "Paint: Esc — закрыт");
        } finally {
            Gfx.headless = false;
            CanvasView.sink = null;
            ListView.sink = null;
            ModesView.sink = null;
        }
        if (fails > 0) {
            System.out.println("InputCheck: ошибок " + fails);
            System.exit(1);
        }
        System.out.println("InputCheck OK: Esc и кнопки «закрыть» (скан-коды и кнопки SDL 26.4.1) — холст, ModesView, ListView, Paint");
    }
}
