import subprocess,re,sys
root="D:/HOKARIA-Project/mc189-onewin/"
out=subprocess.run(["C:/Program Files/Java/jdk-25.0.2/bin/javap.exe","-constants","-cp",root+"loader/lib/lwjgl-2.9.4-nightly-20150209.jar","org.lwjgl.input.Keyboard"],capture_output=True,text=True).stdout
ks=re.findall(r"int (KEY_\w+) = (\d+)",out); k={a[4:]:int(b) for a,b in ks}
G={32:"SPACE",39:"APOSTROPHE",44:"COMMA",45:"MINUS",46:"PERIOD",47:"SLASH",59:"SEMICOLON",61:"EQUALS",91:"LBRACKET",92:"BACKSLASH",93:"RBRACKET",96:"GRAVE",161:"OEM_102" if "OEM_102" in k else None,
256:"ESCAPE",257:"RETURN",258:"TAB",259:"BACK",260:"INSERT",261:"DELETE",262:"RIGHT",263:"LEFT",264:"DOWN",265:"UP",266:"PRIOR",267:"NEXT",268:"HOME",269:"END",280:"CAPITAL",281:"SCROLL",282:"NUMLOCK",283:"SYSRQ",284:"PAUSE",
330:"DECIMAL",331:"DIVIDE",332:"MULTIPLY",333:"SUBTRACT",334:"ADD",335:"NUMPADENTER",336:"NUMPADEQUALS",340:"LSHIFT",341:"LCONTROL",342:"LMENU",343:"LMETA",344:"RSHIFT",345:"RCONTROL",346:"RMENU",347:"RMETA",348:"APPS"}
for i in range(10): G[48+i]=str(i); G[320+i]="NUMPAD%d"%i
for i in range(26): G[65+i]=chr(65+i)
for i in range(1,20):
    if "F%d"%i in k: G[289+i]="F%d"%i
G={a:b for a,b in G.items() if b and (b in k or print("нет",b))}
src='''package org.lwjgl.input;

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
'''+"".join("    public static final int %s = %s;\n"%a for a in ks)+'''
    private static final int[] MAP = new int[512];
    private static final String[] NAMES = new String[256];
    private static final Map<String, Integer> BY_NAME = new HashMap<String, Integer>();
    static {
'''+"".join("        MAP[%d] = KEY_%s;\n"%(a,G[a]) for a in sorted(G))+'''        for (Field f : Keyboard.class.getFields()) {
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
        if (e.down) e.ch = k == KEY_RETURN || k == KEY_NUMPADENTER ? '\\r' : k == KEY_BACK ? '\\b' : k == KEY_TAB ? '\\t' : k == KEY_ESCAPE ? (char) 27 : 0;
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
'''
open(root+"dual/lw2/org/lwjgl/input/Keyboard.java","w",encoding="utf8",newline="\n").write(src)
