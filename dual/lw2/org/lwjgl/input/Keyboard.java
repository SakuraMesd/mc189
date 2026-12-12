package org.lwjgl.input;

import mc189.dual.Switch;
import org.lwjgl.opengl.Display;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;

/** Замена Keyboard из LWJGL 2 поверх окна GLFW. Константы — как в LWJGL 2 (файл написан dual/tools/kb.py). */
public class Keyboard {
    public static final int EVENT_SIZE = 18;
    public static final int CHAR_NONE = 0;
    public static final int KEYBOARD_SIZE = 256;
    public static final int KEY_NONE = 0;
    public static final int KEY_ESCAPE = 1;
    public static final int KEY_1 = 2;
    public static final int KEY_2 = 3;
    public static final int KEY_3 = 4;
    public static final int KEY_4 = 5;
    public static final int KEY_5 = 6;
    public static final int KEY_6 = 7;
    public static final int KEY_7 = 8;
    public static final int KEY_8 = 9;
    public static final int KEY_9 = 10;
    public static final int KEY_0 = 11;
    public static final int KEY_MINUS = 12;
    public static final int KEY_EQUALS = 13;
    public static final int KEY_BACK = 14;
    public static final int KEY_TAB = 15;
    public static final int KEY_Q = 16;
    public static final int KEY_W = 17;
    public static final int KEY_E = 18;
    public static final int KEY_R = 19;
    public static final int KEY_T = 20;
    public static final int KEY_Y = 21;
    public static final int KEY_U = 22;
    public static final int KEY_I = 23;
    public static final int KEY_O = 24;
    public static final int KEY_P = 25;
    public static final int KEY_LBRACKET = 26;
    public static final int KEY_RBRACKET = 27;
    public static final int KEY_RETURN = 28;
    public static final int KEY_LCONTROL = 29;
    public static final int KEY_A = 30;
    public static final int KEY_S = 31;
    public static final int KEY_D = 32;
    public static final int KEY_F = 33;
    public static final int KEY_G = 34;
    public static final int KEY_H = 35;
    public static final int KEY_J = 36;
    public static final int KEY_K = 37;
    public static final int KEY_L = 38;
    public static final int KEY_SEMICOLON = 39;
    public static final int KEY_APOSTROPHE = 40;
    public static final int KEY_GRAVE = 41;
    public static final int KEY_LSHIFT = 42;
    public static final int KEY_BACKSLASH = 43;
    public static final int KEY_Z = 44;
    public static final int KEY_X = 45;
    public static final int KEY_C = 46;
    public static final int KEY_V = 47;
    public static final int KEY_B = 48;
    public static final int KEY_N = 49;
    public static final int KEY_M = 50;
    public static final int KEY_COMMA = 51;
    public static final int KEY_PERIOD = 52;
    public static final int KEY_SLASH = 53;
    public static final int KEY_RSHIFT = 54;
    public static final int KEY_MULTIPLY = 55;
    public static final int KEY_LMENU = 56;
    public static final int KEY_SPACE = 57;
    public static final int KEY_CAPITAL = 58;
    public static final int KEY_F1 = 59;
    public static final int KEY_F2 = 60;
    public static final int KEY_F3 = 61;
    public static final int KEY_F4 = 62;
    public static final int KEY_F5 = 63;
    public static final int KEY_F6 = 64;
    public static final int KEY_F7 = 65;
    public static final int KEY_F8 = 66;
    public static final int KEY_F9 = 67;
    public static final int KEY_F10 = 68;
    public static final int KEY_NUMLOCK = 69;
    public static final int KEY_SCROLL = 70;
    public static final int KEY_NUMPAD7 = 71;
    public static final int KEY_NUMPAD8 = 72;
    public static final int KEY_NUMPAD9 = 73;
    public static final int KEY_SUBTRACT = 74;
    public static final int KEY_NUMPAD4 = 75;
    public static final int KEY_NUMPAD5 = 76;
    public static final int KEY_NUMPAD6 = 77;
    public static final int KEY_ADD = 78;
    public static final int KEY_NUMPAD1 = 79;
    public static final int KEY_NUMPAD2 = 80;
    public static final int KEY_NUMPAD3 = 81;
    public static final int KEY_NUMPAD0 = 82;
    public static final int KEY_DECIMAL = 83;
    public static final int KEY_F11 = 87;
    public static final int KEY_F12 = 88;
    public static final int KEY_F13 = 100;
    public static final int KEY_F14 = 101;
    public static final int KEY_F15 = 102;
    public static final int KEY_F16 = 103;
    public static final int KEY_F17 = 104;
    public static final int KEY_F18 = 105;
    public static final int KEY_KANA = 112;
    public static final int KEY_F19 = 113;
    public static final int KEY_CONVERT = 121;
    public static final int KEY_NOCONVERT = 123;
    public static final int KEY_YEN = 125;
    public static final int KEY_NUMPADEQUALS = 141;
    public static final int KEY_CIRCUMFLEX = 144;
    public static final int KEY_AT = 145;
    public static final int KEY_COLON = 146;
    public static final int KEY_UNDERLINE = 147;
    public static final int KEY_KANJI = 148;
    public static final int KEY_STOP = 149;
    public static final int KEY_AX = 150;
    public static final int KEY_UNLABELED = 151;
    public static final int KEY_NUMPADENTER = 156;
    public static final int KEY_RCONTROL = 157;
    public static final int KEY_SECTION = 167;
    public static final int KEY_NUMPADCOMMA = 179;
    public static final int KEY_DIVIDE = 181;
    public static final int KEY_SYSRQ = 183;
    public static final int KEY_RMENU = 184;
    public static final int KEY_FUNCTION = 196;
    public static final int KEY_PAUSE = 197;
    public static final int KEY_HOME = 199;
    public static final int KEY_UP = 200;
    public static final int KEY_PRIOR = 201;
    public static final int KEY_LEFT = 203;
    public static final int KEY_RIGHT = 205;
    public static final int KEY_END = 207;
    public static final int KEY_DOWN = 208;
    public static final int KEY_NEXT = 209;
    public static final int KEY_INSERT = 210;
    public static final int KEY_DELETE = 211;
    public static final int KEY_CLEAR = 218;
    public static final int KEY_LMETA = 219;
    public static final int KEY_LWIN = 219;
    public static final int KEY_RMETA = 220;
    public static final int KEY_RWIN = 220;
    public static final int KEY_APPS = 221;
    public static final int KEY_POWER = 222;
    public static final int KEY_SLEEP = 223;

    private static final int[] MAP = new int[512];
    private static final String[] NAMES = new String[256];
    private static final Map<String, Integer> BY_NAME = new HashMap<String, Integer>();
    static {
        MAP[32] = KEY_SPACE;
        MAP[39] = KEY_APOSTROPHE;
        MAP[44] = KEY_COMMA;
        MAP[45] = KEY_MINUS;
        MAP[46] = KEY_PERIOD;
        MAP[47] = KEY_SLASH;
        MAP[48] = KEY_0;
        MAP[49] = KEY_1;
        MAP[50] = KEY_2;
        MAP[51] = KEY_3;
        MAP[52] = KEY_4;
        MAP[53] = KEY_5;
        MAP[54] = KEY_6;
        MAP[55] = KEY_7;
        MAP[56] = KEY_8;
        MAP[57] = KEY_9;
        MAP[59] = KEY_SEMICOLON;
        MAP[61] = KEY_EQUALS;
        MAP[65] = KEY_A;
        MAP[66] = KEY_B;
        MAP[67] = KEY_C;
        MAP[68] = KEY_D;
        MAP[69] = KEY_E;
        MAP[70] = KEY_F;
        MAP[71] = KEY_G;
        MAP[72] = KEY_H;
        MAP[73] = KEY_I;
        MAP[74] = KEY_J;
        MAP[75] = KEY_K;
        MAP[76] = KEY_L;
        MAP[77] = KEY_M;
        MAP[78] = KEY_N;
        MAP[79] = KEY_O;
        MAP[80] = KEY_P;
        MAP[81] = KEY_Q;
        MAP[82] = KEY_R;
        MAP[83] = KEY_S;
        MAP[84] = KEY_T;
        MAP[85] = KEY_U;
        MAP[86] = KEY_V;
        MAP[87] = KEY_W;
        MAP[88] = KEY_X;
        MAP[89] = KEY_Y;
        MAP[90] = KEY_Z;
        MAP[91] = KEY_LBRACKET;
        MAP[92] = KEY_BACKSLASH;
        MAP[93] = KEY_RBRACKET;
        MAP[96] = KEY_GRAVE;
        MAP[256] = KEY_ESCAPE;
        MAP[257] = KEY_RETURN;
        MAP[258] = KEY_TAB;
        MAP[259] = KEY_BACK;
        MAP[260] = KEY_INSERT;
        MAP[261] = KEY_DELETE;
        MAP[262] = KEY_RIGHT;
        MAP[263] = KEY_LEFT;
        MAP[264] = KEY_DOWN;
        MAP[265] = KEY_UP;
        MAP[266] = KEY_PRIOR;
        MAP[267] = KEY_NEXT;
        MAP[268] = KEY_HOME;
        MAP[269] = KEY_END;
        MAP[280] = KEY_CAPITAL;
        MAP[281] = KEY_SCROLL;
        MAP[282] = KEY_NUMLOCK;
        MAP[283] = KEY_SYSRQ;
        MAP[284] = KEY_PAUSE;
        MAP[290] = KEY_F1;
        MAP[291] = KEY_F2;
        MAP[292] = KEY_F3;
        MAP[293] = KEY_F4;
        MAP[294] = KEY_F5;
        MAP[295] = KEY_F6;
        MAP[296] = KEY_F7;
        MAP[297] = KEY_F8;
        MAP[298] = KEY_F9;
        MAP[299] = KEY_F10;
        MAP[300] = KEY_F11;
        MAP[301] = KEY_F12;
        MAP[302] = KEY_F13;
        MAP[303] = KEY_F14;
        MAP[304] = KEY_F15;
        MAP[305] = KEY_F16;
        MAP[306] = KEY_F17;
        MAP[307] = KEY_F18;
        MAP[308] = KEY_F19;
        MAP[320] = KEY_NUMPAD0;
        MAP[321] = KEY_NUMPAD1;
        MAP[322] = KEY_NUMPAD2;
        MAP[323] = KEY_NUMPAD3;
        MAP[324] = KEY_NUMPAD4;
        MAP[325] = KEY_NUMPAD5;
        MAP[326] = KEY_NUMPAD6;
        MAP[327] = KEY_NUMPAD7;
        MAP[328] = KEY_NUMPAD8;
        MAP[329] = KEY_NUMPAD9;
        MAP[330] = KEY_DECIMAL;
        MAP[331] = KEY_DIVIDE;
        MAP[332] = KEY_MULTIPLY;
        MAP[333] = KEY_SUBTRACT;
        MAP[334] = KEY_ADD;
        MAP[335] = KEY_NUMPADENTER;
        MAP[336] = KEY_NUMPADEQUALS;
        MAP[340] = KEY_LSHIFT;
        MAP[341] = KEY_LCONTROL;
        MAP[342] = KEY_LMENU;
        MAP[343] = KEY_LMETA;
        MAP[344] = KEY_RSHIFT;
        MAP[345] = KEY_RCONTROL;
        MAP[346] = KEY_RMENU;
        MAP[347] = KEY_RMETA;
        MAP[348] = KEY_APPS;
        for (Field f : Keyboard.class.getFields()) {
            if (!f.getName().startsWith("KEY_") || !Modifier.isStatic(f.getModifiers())) continue;
            try {
                int v = f.getInt(null);
                String n = f.getName().substring(4);
                if (n.endsWith("WIN")) continue; // старые имена тех же клавиш, как в LWJGL 2
                NAMES[v] = n;
                BY_NAME.put(n, v);
            } catch (IllegalAccessException e) {
                throw new RuntimeException(e);
            }
        }
    }

    private static final class Ev {
        int key;
        char ch;
        boolean down, repeat;
        long time = System.nanoTime();
    }

    private static final ArrayDeque<Ev> queue = new ArrayDeque<Ev>();
    private static final boolean[] down = new boolean[256];
    private static boolean repeatOn, repeating;
    private static Ev cur = new Ev();

    /** action GLFW: 0 отпущена, 1 нажата, 2 повтор. */
    public static void onKey(int glfw, int action) {
        if (glfw == 298) { // F9 — переход в 1.21.11
            if (action == 1) Switch.request();
            return;
        }
        int k = glfw >= 0 && glfw < MAP.length ? MAP[glfw] : 0;
        repeating = action == 2;
        if (k == 0) return;
        down[k] = action != 0;
        if (action == 2 && !repeatOn) return;
        Ev e = new Ev();
        e.key = k;
        e.down = action != 0;
        e.repeat = action == 2;
        // управляющие символы GLFW не присылает, а LWJGL 2 присылал
        if (e.down) e.ch = k == KEY_RETURN || k == KEY_NUMPADENTER ? '\r' : k == KEY_BACK ? '\b' : k == KEY_TAB ? '\t' : k == KEY_ESCAPE ? (char) 27 : 0;
        add(e);
    }

    /** Буква приходит сразу за нажатием — в LWJGL 2 это одно событие. */
    public static void onChar(int cp) {
        if (cp > 0xFFFF || repeating && !repeatOn) return;
        Ev last = queue.peekLast();
        if (last != null && last.down && last.ch == 0) {
            last.ch = (char) cp;
            return;
        }
        Ev e = new Ev();
        e.ch = (char) cp;
        e.down = true;
        add(e);
    }

    private static void add(Ev e) {
        if (queue.size() > 256) queue.pollFirst();
        queue.addLast(e);
    }

    /** Вернулись из 1.21.11: всё отпущено. */
    public static void reset() {
        queue.clear();
        java.util.Arrays.fill(down, false);
    }

    public static void create() {}
    public static boolean isCreated() { return Display.isCreated(); }
    public static void destroy() {}
    public static void poll() { Display.processMessages(); }
    public static boolean isKeyDown(int k) { return k > 0 && k < down.length && down[k]; }
    public static String getKeyName(int k) { return k >= 0 && k < NAMES.length ? NAMES[k] : null; }
    public static int getKeyIndex(String n) {
        Integer i = BY_NAME.get(n);
        return i == null ? KEY_NONE : i;
    }
    public static int getNumKeyboardEvents() { return queue.size(); }
    public static int getKeyCount() { return BY_NAME.size(); }

    public static boolean next() {
        Ev e = queue.pollFirst();
        if (e == null) return false;
        cur = e;
        return true;
    }

    public static void enableRepeatEvents(boolean b) { repeatOn = b; }
    public static boolean areRepeatEventsEnabled() { return repeatOn; }
    public static char getEventCharacter() { return cur.ch; }
    public static int getEventKey() { return cur.key; }
    public static boolean getEventKeyState() { return cur.down; }
    public static long getEventNanoseconds() { return cur.time; }
    public static boolean isRepeatEvent() { return cur.repeat; }

    private Keyboard() {}
}
