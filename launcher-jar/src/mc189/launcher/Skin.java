package mc189.launcher;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;

/**
 * Скин и плащ, выбранные в лаунчере: game/mc189/skin.png, cape.png, skin_slim (метка «тонкие руки»).
 * То же, что launcher/src/skin.rs. Загрузчик при входе шлёт их серверу, сервер — всем.
 */
final class Skin {
    static final int MAX_TOTAL = 31000;

    static File dir(File game) {
        return new File(game, "mc189");
    }

    static File file(File game, boolean cape) {
        return new File(dir(game), cape ? "cape.png" : "skin.png");
    }

    static byte[] read(File f) throws Exception {
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        } finally {
            in.close();
        }
    }

    /** Проверить и положить; вернуть «64×64». Ошибка — Exception с понятным текстом. */
    static String set(File game, File src, boolean cape) throws Exception {
        byte[] b = read(src);
        BufferedImage img = ImageIO.read(new java.io.ByteArrayInputStream(b));
        if (b.length < 8 || (b[0] & 0xFF) != 0x89 || b[1] != 'P' || img == null) throw new Exception("это не PNG-картинка");
        int w = img.getWidth(), h = img.getHeight();
        if (cape) {
            if (w < 64 || w % 64 != 0 || h != w / 2 || w > 512) throw new Exception("плащ должен быть 64×32 (или 128×64 … 512×256), а он " + w + "×" + h);
        } else if (w != 64 || (h != 64 && h != 32)) throw new Exception("скин должен быть 64×64 или 64×32, а он " + w + "×" + h);
        long other = file(game, !cape).length();
        if (b.length + other > MAX_TOTAL) throw new Exception("файл слишком большой (" + b.length / 1024 + " КБ), скин и плащ вместе — до 30 КБ");
        dir(game).mkdirs();
        FileOutputStream o = new FileOutputStream(file(game, cape));
        try {
            o.write(b);
        } finally {
            o.close();
        }
        return w + "×" + h;
    }

    static void clear(File game, boolean cape) {
        file(game, cape).delete();
    }

    static BufferedImage image(File game, boolean cape) {
        try {
            File f = file(game, cape);
            return f.isFile() ? ImageIO.read(f) : null;
        } catch (Exception e) {
            return null;
        }
    }

    static boolean slim(File game) {
        return new File(dir(game), "skin_slim").exists();
    }

    static void setSlim(File game, boolean slim) {
        File f = new File(dir(game), "skin_slim");
        if (!slim) {
            f.delete();
            return;
        }
        dir(game).mkdirs();
        try {
            new FileOutputStream(f).close();
        } catch (Exception ignored) {
        }
    }

    /** Значок: лицо скина (8×8 + слой шапки) или лицевая часть плаща, увеличено без размытия. */
    static Icon icon(BufferedImage img, boolean cape) {
        int s = 4;
        BufferedImage out;
        if (img == null) {
            out = new BufferedImage(cape ? 20 : 32, 32, BufferedImage.TYPE_INT_ARGB);
        } else if (cape) {
            int k = img.getWidth() / 64;
            out = scale(img.getSubimage(k, k, 10 * k, 16 * k), 20, 32);
        } else {
            BufferedImage face = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = face.createGraphics();
            g.drawImage(img.getSubimage(8, 8, 8, 8), 0, 0, null);
            g.drawImage(img.getSubimage(40, 8, 8, 8), 0, 0, null);
            g.dispose();
            out = scale(face, 8 * s, 8 * s);
        }
        return new ImageIcon(out);
    }

    static BufferedImage scale(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return out;
    }

    /** Строка в окне: значок, подпись, «Выбрать PNG…», «Убрать». */
    static JPanel row(final Frame owner, final File game, final boolean cape, final JLabel msg, final JCheckBox slimBox) {
        final JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        final JLabel pic = new JLabel(), text = new JLabel();
        final JButton pick = new JButton("Выбрать PNG…"), del = new JButton("Убрать");
        final Runnable refresh = new Runnable() {
            public void run() {
                BufferedImage img = image(game, cape);
                pic.setIcon(icon(img, cape));
                text.setText(img == null ? (cape ? "нет" : "обычный (Стив)") : "свой, " + img.getWidth() + "×" + img.getHeight());
                del.setVisible(img != null);
                if (!cape && slimBox != null) slimBox.setVisible(img != null);
            }
        };
        pick.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent e) {
                FileDialog fd = new FileDialog(owner, cape ? "Плащ (PNG 64×32)" : "Скин (PNG 64×64)", FileDialog.LOAD);
                fd.setFilenameFilter(new java.io.FilenameFilter() {
                    public boolean accept(File d, String n) { return n.toLowerCase().endsWith(".png"); }
                });
                fd.setVisible(true);
                if (fd.getFile() == null) return;
                try {
                    set(game, new File(fd.getDirectory(), fd.getFile()), cape);
                    msg.setForeground(new Color(40, 140, 60));
                    msg.setText("Готово — увидишь в игре после входа на сервер");
                } catch (Exception ex) {
                    msg.setForeground(new Color(200, 60, 60));
                    msg.setText(ex.getMessage());
                }
                refresh.run();
            }
        });
        del.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent e) {
                clear(game, cape);
                refresh.run();
            }
        });
        if (!cape && slimBox != null) {
            slimBox.setSelected(slim(game));
            slimBox.addActionListener(new java.awt.event.ActionListener() {
                public void actionPerformed(java.awt.event.ActionEvent e) { setSlim(game, slimBox.isSelected()); }
            });
        }
        p.add(pic);
        p.add(text);
        p.add(pick);
        p.add(del);
        refresh.run();
        return p;
    }

    private Skin() {}
}
