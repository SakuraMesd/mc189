package ink.hoka.edit;

import org.lwjgl.input.Keyboard;

import java.util.Arrays;
import java.util.List;

/** Клавиши редактора: свои можно назначить во вкладке «Клавиши». */
final class Keys {
    static final class Key {
        final String id, name, where;
        final int def;

        Key(String id, String name, String where, int def) {
            this.id = id;
            this.name = name;
            this.where = where;
            this.def = def;
        }
    }

    static final String WIN = "Окно редактора", GAME = "Стройка в мире";
    static final List<Key> ALL = Arrays.asList(
            new Key("open", "Открыть редактор", GAME, Keyboard.KEY_RSHIFT),
            new Key("menu", "Меню строителя", GAME, Keyboard.KEY_LMENU),
            new Key("hand", "Инструмент или рука", GAME, Keyboard.KEY_APOSTROPHE),
            new Key("cancel", "Бросить начатое", GAME, Keyboard.KEY_BACK),
            new Key("gdelete", "Удалить выделенное", GAME, Keyboard.KEY_DELETE),
            new Key("gundo", "Отменить (с Ctrl)", GAME, Keyboard.KEY_Z),
            new Key("gredo", "Вернуть (с Ctrl)", GAME, Keyboard.KEY_Y),
            new Key("gcopy", "Копировать (с Ctrl)", GAME, Keyboard.KEY_C),
            new Key("gcut", "Вырезать (с Ctrl)", GAME, Keyboard.KEY_X),
            new Key("gpaste", "Вставить (с Ctrl)", GAME, Keyboard.KEY_V),
            new Key("rotate", "Повернуть кусок", "", Keyboard.KEY_R),
            new Key("flip", "Отразить кусок", "", Keyboard.KEY_F),
            new Key("ok", "Поставить, построить", WIN, Keyboard.KEY_RETURN),
            new Key("del", "Удалить выделенное", WIN, Keyboard.KEY_DELETE),
            new Key("fwd", "Вперёд", WIN, Keyboard.KEY_W),
            new Key("back", "Назад", WIN, Keyboard.KEY_S),
            new Key("left", "Влево", WIN, Keyboard.KEY_A),
            new Key("right", "Вправо", WIN, Keyboard.KEY_D),
            new Key("up", "Выше", WIN, Keyboard.KEY_SPACE),
            new Key("down", "Ниже", WIN, Keyboard.KEY_Q),
            new Key("jump", "К блоку под мышью", WIN, Keyboard.KEY_J),
            new Key("focus", "К выделенному", WIN, Keyboard.KEY_G),
            new Key("swap", "Прошлый инструмент", WIN, Keyboard.KEY_X),
            new Key("fill", "Заполнить палитрой", WIN, Keyboard.KEY_B),
            new Key("replace", "Заменить блок под мышью", WIN, Keyboard.KEY_N),
            new Key("hide", "Спрятать панели", WIN, Keyboard.KEY_TAB));

    private final Editor ed;

    Keys(Editor e) {
        ed = e;
    }

    int code(String id) {
        for (Key k : ALL) if (k.id.equals(id)) return (int) ed.get("key." + id, k.def);
        return 0;
    }

    boolean is(String id, int code) {
        return code != 0 && code(id) == code;
    }

    boolean down(String id) {
        int c = code(id);
        return c > 0 && c < 256 && Keyboard.isKeyDown(c);
    }

    void set(Key k, int code) {
        // та же клавиша в том же месте — снять с прежнего действия
        for (Key q : ALL) if (q != k && code(q.id) == code && (q.where.equals(k.where) || q.where.isEmpty() || k.where.isEmpty())) ed.set("key." + q.id, 0);
        ed.set("key." + k.id, code);
    }

    static String name(int code) {
        if (code == 0) return "нет";
        return switch (code) {
            case Keyboard.KEY_RSHIFT -> "Правый Shift";
            case Keyboard.KEY_LSHIFT -> "Shift";
            case Keyboard.KEY_LMENU -> "Alt";
            case Keyboard.KEY_RMENU -> "Правый Alt";
            case Keyboard.KEY_RETURN -> "Enter";
            case Keyboard.KEY_BACK -> "Backspace";
            case Keyboard.KEY_SPACE -> "Пробел";
            case Keyboard.KEY_LCONTROL -> "Ctrl";
            default -> {
                String s = Keyboard.getKeyName(code);
                yield s == null ? String.valueOf(code) : s;
            }
        };
    }
}
