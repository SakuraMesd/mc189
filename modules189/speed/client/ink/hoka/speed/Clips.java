package ink.hoka.speed;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Видео на голограммах (Holo.frame): кадры распаковывает свой поток, игре остаётся отдать готовый видеокарте. */
final class Clips {
    /** Раскадровка одного ролика: какой кадр просили и какой готов. */
    private static final class Clip {
        int asked = -1;
        volatile int ready = -1;
        /** байты RGBA готового кадра и его размер */
        volatile ByteBuffer px;
        int w, h;
        /** поток сейчас пишет в px — не трогать */
        volatile boolean busy;
    }

    private final Field n, fps, d, off, len, tex, shown, texW, texH;
    private final Method upload;
    private int most;
    private boolean told;
    private final Map<Object, Clip> clips = new WeakHashMap<>();
    private final ExecutorService work = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "видео голограмм");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY + 1);
        return t;
    });

    Clips() throws Exception {
        Class<?> v = Class.forName("mc189.loader.Holo$Video"), t = Class.forName("mc189.loader.HoloText");
        n = Hud.open(v.getDeclaredField("n"));
        fps = Hud.open(v.getDeclaredField("fps"));
        d = Hud.open(v.getDeclaredField("d"));
        off = Hud.open(v.getDeclaredField("off"));
        len = Hud.open(v.getDeclaredField("len"));
        tex = Hud.open(v.getDeclaredField("tex"));
        shown = Hud.open(v.getDeclaredField("shown"));
        texW = Hud.open(v.getDeclaredField("texW"));
        texH = Hud.open(v.getDeclaredField("texH"));
        upload = t.getDeclaredMethod("upload", BufferedImage.class, boolean.class);
        upload.setAccessible(true);
    }

    /** Текстура с последним готовым кадром; −1 — первого ещё нет. */
    int frame(Object v, float t, boolean loop) throws Exception {
        int all = n.getInt(v), k = (int) (t * fps.getFloat(v));
        k = loop ? k % all : Math.min(k, all - 1);
        if (most == 0) most = Math.min(2048, Math.max(256, GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE)));
        Clip c = clips.computeIfAbsent(v, q -> new Clip());
        int got = tex.getInt(v);
        if (!c.busy && c.ready >= 0 && c.ready != shown.getInt(v)) {
            if (got >= 0 && (c.w != texW.getInt(v) || c.h != texH.getInt(v))) {
                GL11.glDeleteTextures(got); // кадр другого размера — новая текстура
                got = -1;
            }
            if (got < 0) {
                got = (Integer) upload.invoke(null, new BufferedImage(c.w, c.h, BufferedImage.TYPE_INT_ARGB), true);
                tex.setInt(v, got);
                texW.setInt(v, c.w);
                texH.setInt(v, c.h);
            }
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, got);
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, c.w, c.h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, c.px);
            shown.setInt(v, c.ready);
        }
        // просить следующий, только когда прошлый уже показан: отстал — кадр пропускается, а не копится очередь
        if (!c.busy && k != c.asked) {
            c.asked = k;
            c.busy = true;
            byte[] b = (byte[]) d.get(v);
            int from = ((int[]) off.get(v))[k], size = ((int[]) len.get(v))[k], at = k;
            work.execute(() -> {
                try {
                    decode(c, b, from, size);
                    c.ready = at;
                } catch (Throwable e) { // битый кадр — показываем прошлый
                    if (!told) System.err.println("[speed] кадр видео " + at + ": " + e);
                    told = true;
                } finally {
                    c.busy = false;
                }
            });
        }
        return got;
    }

    private void decode(Clip c, byte[] b, int from, int size) throws Exception {
        BufferedImage in = ImageIO.read(new ByteArrayInputStream(b, from, size));
        double s = Math.min(1, (double) most / Math.max(in.getWidth(), in.getHeight()));
        int w = Math.max(1, (int) (in.getWidth() * s)), h = Math.max(1, (int) (in.getHeight() * s));
        BufferedImage i = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = i.createGraphics();
        g.drawImage(in, 0, 0, w, h, null);
        g.dispose();
        int[] p = ((DataBufferInt) i.getRaster().getDataBuffer()).getData();
        for (int k = 0; k < p.length; k++) p[k] = p[k] << 8 | 255; // 0xRRGGBBAA старшим байтом вперёд — это и есть RGBA
        ByteBuffer o = c.px;
        if (o == null || o.capacity() != w * h * 4) o = BufferUtils.createByteBuffer(w * h * 4);
        o.clear();
        o.order(ByteOrder.BIG_ENDIAN).asIntBuffer().put(p);
        c.w = w;
        c.h = h;
        c.px = o;
    }

    void stop() {
        work.shutdownNow();
    }
}
