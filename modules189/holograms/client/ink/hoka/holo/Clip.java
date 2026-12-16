package ink.hoka.holo;

import java.awt.Image;
import java.awt.Toolkit;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.image.BufferedImage;
import java.util.function.Consumer;

/** Буфер обмена системы: картинку игра сама взять не умеет. Своим потоком: AWT бывает медленной и может отказать. */
final class Clip {
    static void text(String s) {
        run(() -> Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(s), null));
    }

    /** Картинка из буфера (null — её там нет); ответ — из другого потока. */
    static void image(Consumer<BufferedImage> got) {
        run(() -> {
            BufferedImage r = null;
            try {
                Image i = (Image) Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.imageFlavor);
                r = new BufferedImage(i.getWidth(null), i.getHeight(null), BufferedImage.TYPE_INT_ARGB);
                java.awt.Graphics2D g = r.createGraphics();
                g.drawImage(i, 0, 0, null);
                g.dispose();
            } catch (Exception | Error ignored) {
            }
            got.accept(r);
        });
    }

    private static void run(Runnable r) {
        Thread t = new Thread(() -> {
            try {
                r.run();
            } catch (RuntimeException | Error e) {
                System.err.println("[holograms] буфер обмена: " + e);
            }
        }, "holograms-clipboard");
        t.setDaemon(true);
        t.start();
    }

    private Clip() {}
}
