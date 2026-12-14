package mc189.pilot;

import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Экран, мышь и клавиатура ноутбука. Координаты — точки снимка экрана (пилот запущен с uiScale=1). */
final class Hands {
    static byte[] screen() throws Exception {
        Rectangle r = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDefaultConfiguration().getBounds();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new Robot().createScreenCapture(r), "png", o);
        return o.toByteArray();
    }

    static void mouse(String what, int x, int y, int n) throws Exception {
        Robot r = new Robot();
        r.setAutoDelay(40);
        r.mouseMove(x, y);
        if (what.equals("move")) return;
        if (what.equals("wheel")) {
            r.mouseWheel(n);
            return;
        }
        int b = what.equals("right") ? InputEvent.BUTTON3_DOWN_MASK : InputEvent.BUTTON1_DOWN_MASK;
        for (int i = what.equals("double") ? 2 : 1; i > 0; i--) {
            r.mousePress(b);
            r.mouseRelease(b);
        }
    }

    /** Текст — через буфер обмена и Ctrl+V: любой язык, раскладка не важна. */
    static void type(String s) throws Exception {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null);
        Thread.sleep(100);
        press(keys("ctrl+v"));
    }

    static void press(int[] k) throws Exception {
        Robot r = new Robot();
        r.setAutoDelay(30);
        int i = 0;
        try {
            for (; i < k.length; i++) r.keyPress(k[i]);
        } finally {
            while (--i >= 0) r.keyRelease(k[i]); // ничего не оставить зажатым
        }
    }

    /** «ctrl+shift+esc», «win+r», «enter», «f5», «a». */
    static int[] keys(String s) throws IOException {
        String[] p = s.toLowerCase(java.util.Locale.ROOT).trim().split("\\+");
        int[] r = new int[p.length];
        for (int i = 0; i < p.length; i++) {
            String k = p[i].trim();
            switch (k) {
                case "ctrl": k = "CONTROL"; break;
                case "win": k = "WINDOWS"; break;
                case "esc": k = "ESCAPE"; break;
                case "del": k = "DELETE"; break;
                case "backspace": k = "BACK_SPACE"; break;
                case "pgup": k = "PAGE_UP"; break;
                case "pgdn": k = "PAGE_DOWN"; break;
                default: k = k.toUpperCase(java.util.Locale.ROOT);
            }
            try {
                r[i] = KeyEvent.class.getField("VK_" + k).getInt(null);
            } catch (ReflectiveOperationException e) {
                throw new IOException("не знаю клавишу " + p[i]);
            }
        }
        return r;
    }

    private Hands() {}
}
