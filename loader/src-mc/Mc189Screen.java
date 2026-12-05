import java.util.function.Function;

/*
 * Экран окон MC189 (docs/UI-V1.md §1) — подкласс GuiScreen 1.8.9 (axu), без пакета, как Mc189Block. Сам ничего не
 * рисует: всё отдаёт обработчику загрузчика (mc189.loader.Screens.Host) массивом {событие, аргументы…} — из src-mc
 * классы загрузчика не видны при сборке, поэтому связь через java.util.function.Function. Координаты мыши обработчик
 * берёт из LWJGL сам (в пикселях окна). Имена по таблицам MCP 1.8.9:
 *   a(IIF) drawScreen, a(III) mouseClicked, b(III) mouseReleased, a(IIIJ) mouseClickMove, a(CI) keyTyped,
 *   k() handleMouseInput, d() doesGuiPauseGame, m() onGuiClosed, e() updateScreen.
 */
public class Mc189Screen extends axu {
    public final Function<Object[], Object> h;

    public Mc189Screen(Function<Object[], Object> h) {
        this.h = h;
    }

    public void a(int mx, int my, float pt) {               // drawScreen
        h.apply(new Object[] {"draw", pt});
    }

    protected void a(int mx, int my, int btn) {             // mouseClicked
        h.apply(new Object[] {"click", btn});
    }

    protected void b(int mx, int my, int btn) {             // mouseReleased
        h.apply(new Object[] {"release", btn});
    }

    protected void a(int mx, int my, int btn, long held) {  // mouseClickMove
        h.apply(new Object[] {"drag", btn});
    }

    protected void a(char c, int code) {                    // keyTyped (Esc — тоже сюда, закрывает обработчик)
        h.apply(new Object[] {"key", c, code});
    }

    public void k() {                                      // handleMouseInput: клики игры + колесо
        super.k();
        h.apply(new Object[] {"mouse"});
    }

    public void e() {                                        // updateScreen (тик): смерть и т. п. — закрыть
        h.apply(new Object[] {"tick"});
    }

    public boolean d() {                                     // doesGuiPauseGame: игра не на паузе
        return false;
    }

    public void m() {                                        // onGuiClosed
        h.apply(new Object[] {"closed"});
    }
}
