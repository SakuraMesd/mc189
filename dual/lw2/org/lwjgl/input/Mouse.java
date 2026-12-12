package org.lwjgl.input;

import mc189.dual.Boot;
import org.lwjgl.opengl.Display;

import java.util.ArrayDeque;

/** Замена Mouse из LWJGL 2 поверх окна GLFW: Y снизу вверх, движение целыми точками. */
public class Mouse {
    public static final int EVENT_SIZE = 22;

    private static final class Ev {
        int button = -1, x, y, dx, dy, wheel;
        boolean down;
        long time = System.nanoTime();
    }

    private static final ArrayDeque<Ev> queue = new ArrayDeque<Ev>();
    private static final boolean[] buttons = new boolean[16];
    private static Ev cur = new Ev();
    private static int x, y, dx, dy, wheel;
    private static boolean grabbed, inside = true, skip = true;
    private static double wheelRest;
    private static int[] pending;

    public static void onMove(double px, double py) {
        int nx = (int) Math.floor(px), ny = Display.getHeight() - 1 - (int) Math.floor(py);
        if (skip) { // курсор переставили мы сами — это не движение руки
            skip = false;
            x = nx;
            y = ny;
            return;
        }
        int ddx = nx - x, ddy = ny - y;
        if (ddx == 0 && ddy == 0) return;
        x = nx;
        y = ny;
        dx += ddx;
        dy += ddy;
        Ev last = queue.peekLast();
        if (last != null && last.button < 0 && last.wheel == 0) {
            last.x = x;
            last.y = y;
            last.dx += ddx;
            last.dy += ddy;
            return;
        }
        Ev e = new Ev();
        e.x = x;
        e.y = y;
        e.dx = ddx;
        e.dy = ddy;
        add(e);
    }

    public static void onButton(int b, boolean down) {
        if (b < 0 || b >= buttons.length) return;
        buttons[b] = down;
        Ev e = new Ev();
        e.button = b;
        e.down = down;
        e.x = x;
        e.y = y;
        add(e);
    }

    public static void onScroll(double s) {
        wheelRest += s * 120;
        int n = (int) wheelRest;
        if (n == 0) return;
        wheelRest -= n;
        wheel += n;
        Ev e = new Ev();
        e.wheel = n;
        e.x = x;
        e.y = y;
        add(e);
    }

    public static void onInside(boolean in) { inside = in; }

    private static void add(Ev e) {
        if (queue.size() > 512) queue.pollFirst();
        queue.addLast(e);
    }

    /** Вернулись из 1.21.11: всё отпущено. */
    public static void reset() {
        queue.clear();
        java.util.Arrays.fill(buttons, false);
        dx = dy = wheel = 0;
        sync();
    }

    private static void sync() {
        double[] c = Boot.host().cursorPos();
        x = (int) Math.floor(c[0]);
        y = Display.getHeight() - 1 - (int) Math.floor(c[1]);
        skip = false;
    }

    public static void setCursorPosition(int nx, int ny) {
        if (grabbed) { // в захвате курсора нет: поставим, когда отпустят
            pending = new int[] {nx, ny};
            return;
        }
        Boot.host().cursorPos(nx, Display.getHeight() - 1 - ny);
        sync();
    }

    public static void setGrabbed(boolean g) {
        if (g == grabbed) return;
        grabbed = g;
        Boot.host().grab(g);
        dx = dy = 0;
        int[] p = pending;
        pending = null;
        if (!g && p != null) setCursorPosition(p[0], p[1]);
        else sync();
    }

    public static boolean isGrabbed() { return grabbed; }
    public static void create() {}
    public static boolean isCreated() { return Display.isCreated(); }
    public static void destroy() {}
    public static void poll() { Display.processMessages(); }
    public static boolean isButtonDown(int b) { return b >= 0 && b < buttons.length && buttons[b]; }
    public static String getButtonName(int b) { return b >= 0 && b < buttons.length ? "BUTTON" + b : null; }
    public static int getButtonIndex(String n) {
        for (int i = 0; i < buttons.length; i++) if (("BUTTON" + i).equals(n)) return i;
        return -1;
    }

    public static boolean next() {
        Ev e = queue.pollFirst();
        if (e == null) return false;
        cur = e;
        return true;
    }

    public static int getEventButton() { return cur.button; }
    public static boolean getEventButtonState() { return cur.down; }
    public static int getEventDX() { return cur.dx; }
    public static int getEventDY() { return cur.dy; }
    public static int getEventX() { return clamp(cur.x, Display.getWidth()); }
    public static int getEventY() { return clamp(cur.y, Display.getHeight()); }
    public static int getEventDWheel() { return cur.wheel; }
    public static long getEventNanoseconds() { return cur.time; }
    public static int getX() { return clamp(x, Display.getWidth()); }
    public static int getY() { return clamp(y, Display.getHeight()); }

    private static int clamp(int v, int size) { return Math.max(0, Math.min(size - 1, v)); }

    public static int getDX() {
        int r = dx;
        dx = 0;
        return r;
    }

    public static int getDY() {
        int r = dy;
        dy = 0;
        return r;
    }

    public static int getDWheel() {
        int r = wheel;
        wheel = 0;
        return r;
    }

    public static int getButtonCount() { return buttons.length; }
    public static boolean hasWheel() { return true; }
    public static void updateCursor() {}
    public static boolean isInsideWindow() { return inside; }
    public static boolean isClipMouseCoordinatesToWindow() { return true; }
    public static void setClipMouseCoordinatesToWindow(boolean b) {}

    private Mouse() {}
}
