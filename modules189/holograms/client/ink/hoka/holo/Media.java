package ink.hoka.holo;

import mc189.loader.Assets;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Картинки, шрифты и видео одной голограммы: имя файла → SHA-256 (карту прислал сервер), байты — из ресурсов загрузчика (качаются сами).
 * Рисунок, который сейчас правят в редакторе, берётся из памяти.
 */
final class Media {
    static final class Pic {
        int tex = -1, w = 1, h = 1;
    }

    private static final Map<String, Pic> PICS = new HashMap<>();
    private static final Map<String, Video> VIDEOS = new HashMap<>();

    final Map<String, String> sha = new HashMap<>();
    /** id слоя → холст рисунка в редакторе */
    final Map<String, Paint> live = new HashMap<>();

    /** картинки шаблонов: пришли по каналу редактора, у ресурсов сервера их нет */
    static final Map<String, byte[]> OWN = new HashMap<>();

    Pic image(String name) {
        String s = sha.get("images/" + name);
        byte[] own = s == null ? OWN.get(name) : null;
        if (own != null) s = "own/" + name;
        if (s == null) return null;
        Pic p = PICS.get(s);
        if (p != null) return p.tex < 0 ? null : p;
        byte[] d = own != null ? own : Assets.get(s);
        if (d == null) return null;
        p = new Pic();
        try {
            BufferedImage i = ImageIO.read(new ByteArrayInputStream(d));
            if (i == null) throw new java.io.IOException("не картинка");
            p.w = i.getWidth();
            p.h = i.getHeight();
            p.tex = Fonts.upload(i, true);
        } catch (java.io.IOException | RuntimeException e) {
            System.err.println("[holograms] картинка " + name + ": " + e);
        }
        PICS.put(s, p);
        return p.tex < 0 ? null : p;
    }

    byte[] bytes(String name) {
        String s = sha.get("images/" + name);
        return s == null ? null : Assets.get(s);
    }

    Fonts.Face font(String name, boolean bold) {
        return Fonts.of(name == null || name.isEmpty() ? null : sha.get("fonts/" + name), bold);
    }

    /** Шрифт уже здесь (или его и не будет). */
    boolean ready(String font) {
        String s = font == null || font.isEmpty() ? null : sha.get("fonts/" + font);
        return s == null || Assets.get(s) != null;
    }

    /** Всё, на что ссылается голограмма, скачано. */
    boolean ready() {
        for (String s : sha.values()) if (Assets.get(s) == null) return false;
        return true;
    }

    /** Видео .mjv: «MJV1», ширина, высота, кадров/с, число, размеры, JPEG подряд. Кадры раскодирует свой поток. */
    static final class Video {
        int w, h, n, shown = -1;
        double fps;
        private int[] off, len;
        private byte[] d;
        final Pic pic = new Pic();
        private volatile BufferedImage next;
        private volatile int nextAt = -1, want = -1;
        private Thread worker;
        private long used;

        static int i32(byte[] d, int p) {
            return (d[p] & 255) << 24 | (d[p + 1] & 255) << 16 | (d[p + 2] & 255) << 8 | d[p + 3] & 255;
        }

        private void open(byte[] b) {
            if (b.length < 20 || b[0] != 'M' || b[1] != 'J' || b[2] != 'V' || b[3] != '1') throw new IllegalArgumentException("не MJV1");
            w = i32(b, 4);
            h = i32(b, 8);
            fps = Float.intBitsToFloat(i32(b, 12));
            int k = i32(b, 16), at = 20 + 4 * k;
            if (k <= 0 || k > 200000 || fps <= 0 || w <= 0 || h <= 0) throw new IllegalArgumentException("испорчено");
            off = new int[k];
            len = new int[k];
            for (int i = 0; i < k; i++) {
                len[i] = i32(b, 20 + 4 * i);
                off[i] = at;
                at += len[i];
            }
            if (at > b.length) throw new IllegalArgumentException("обрезано");
            d = b;
            n = k;
        }

        private void work() {
            while (System.currentTimeMillis() - used < 3000) {
                int k = want;
                if (k < 0 || k == nextAt) {
                    try {
                        Thread.sleep(4);
                    } catch (InterruptedException e) {
                        return;
                    }
                    continue;
                }
                try {
                    next = ImageIO.read(new ByteArrayInputStream(d, off[k], len[k]));
                } catch (java.io.IOException | RuntimeException ignored) { // битый кадр — останется прошлый
                }
                nextAt = k;
            }
        }

        Pic frame(double t, boolean loop) {
            int k = (int) (t * fps);
            want = loop ? Math.floorMod(k, n) : Math.max(0, Math.min(k, n - 1));
            used = System.currentTimeMillis();
            if (worker == null || !worker.isAlive()) {
                worker = new Thread(this::work, "holograms-video");
                worker.setDaemon(true);
                worker.start();
            }
            BufferedImage i = next;
            int at = nextAt;
            if (i != null && at != shown) {
                if (pic.tex < 0 || pic.w != i.getWidth() || pic.h != i.getHeight()) {
                    if (pic.tex >= 0) GL11.glDeleteTextures(pic.tex);
                    pic.tex = Fonts.upload(i, true);
                    pic.w = i.getWidth();
                    pic.h = i.getHeight();
                } else {
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, pic.tex);
                    GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, pic.w, pic.h, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, Fonts.bytes(i, 0, 0, pic.w, pic.h));
                }
                shown = at;
            }
            return pic.tex < 0 ? null : pic;
        }
    }

    Video video(String name) {
        String s = sha.get("videos/" + name);
        if (s == null) return null;
        Video v = VIDEOS.get(s);
        if (v == null) {
            byte[] d = Assets.get(s);
            if (d == null) return null;
            v = new Video();
            try {
                v.open(d);
            } catch (RuntimeException e) {
                System.err.println("[holograms] видео " + name + ": " + e);
            }
            VIDEOS.put(s, v);
        }
        return v.n > 0 ? v : null;
    }

    static String playerName() {
        try {
            Object mc = Class.forName("ave", false, net.minecraft.launchwrapper.Launch.classLoader).getMethod("A").invoke(null);
            Object s = mc.getClass().getMethod("L").invoke(mc);
            return (String) s.getClass().getMethod("c").invoke(s);
        } catch (Throwable t) { // проверка без игры
            return "Игрок";
        }
    }

    static void free() {
        for (Iterator<Pic> i = PICS.values().iterator(); i.hasNext(); ) {
            Pic p = i.next();
            if (p.tex >= 0) GL11.glDeleteTextures(p.tex);
            i.remove();
        }
        for (Video v : VIDEOS.values()) {
            v.used = 0;
            if (v.pic.tex >= 0) GL11.glDeleteTextures(v.pic.tex);
        }
        VIDEOS.clear();
    }
}
