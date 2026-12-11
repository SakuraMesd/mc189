package mc189.launcher;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicTextFieldUI;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.InputStream;

/**
 * Оформление jar-лаунчера в стиле Cadance (launcher-tauri/ui): фон, логотип, полупрозрачные панели с пиксельной
 * рамкой, кнопка-картинка «Играть», шрифт Monocraft (OFL, res/fonts). Картинки и шрифты лежат в jar (res/).
 */
final class Look {
    static final Color NAVY = new Color(0x070d2c), PANEL = new Color(10, 24, 78, 222), SHEET = new Color(0x08123e);
    static final Color EDGE = new Color(0x3a80ff), EDGE_DIM = new Color(0x1c3a96), ACCENT = new Color(0x8adeff);
    static final Color INK = new Color(0x081442), TEXT = new Color(0xe2ecff), MUTED = new Color(0x96ace2), WARN = new Color(0xffc478), OK = new Color(0x90ee90);

    static Font regular, bold;
    static BufferedImage bg, logo, play, panel;

    static void load() {
        regular = font("fonts/Monocraft.ttf", new Font(Font.SANS_SERIF, Font.PLAIN, 14));
        bold = font("fonts/Monocraft-Bold.ttf", new Font(Font.SANS_SERIF, Font.BOLD, 14));
        bg = img("img/bg.png");
        logo = img("img/logo.png");
        play = img("img/play.png");
        panel = img("img/panel.png");
    }

    static Font font(String path, Font fallback) {
        try (InputStream in = Look.class.getResourceAsStream("/res/" + path)) {
            Font f = Font.createFont(Font.TRUETYPE_FONT, in);
            GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(f);
            return f;
        } catch (Exception e) {
            return fallback;
        }
    }

    static BufferedImage img(String path) {
        try (InputStream in = Look.class.getResourceAsStream("/res/" + path)) {
            return in == null ? null : ImageIO.read(in);
        } catch (Exception e) {
            return null;
        }
    }

    static Font f(float size) {
        return regular.deriveFont(size);
    }

    static Font b(float size) {
        return bold.deriveFont(size);
    }

    static void smooth(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
    }

    /** Пиксельная рамка панели: светлый край, тёмный внутренний, срезанные углы (как .box у Cadance). */
    static void box(Graphics2D g, int x, int y, int w, int h, Color fill) {
        int s = 4;
        g.setColor(fill);
        g.fillRect(x + s, y + s, w - 2 * s, h - 2 * s);
        g.setColor(EDGE);
        g.fillRect(x + s, y, w - 2 * s, s);
        g.fillRect(x + s, y + h - s, w - 2 * s, s);
        g.fillRect(x, y + s, s, h - 2 * s);
        g.fillRect(x + w - s, y + s, s, h - 2 * s);
        g.setColor(EDGE_DIM);
        g.fillRect(x + s, y + s, w - 2 * s, 2);
        g.fillRect(x + s, y + s, 2, h - 2 * s);
    }

    /** Текст с пиксельной тенью. */
    static void shadowText(Graphics2D g, String s, int x, int y, Color c, Color shadow) {
        g.setColor(shadow);
        g.drawString(s, x + 2, y + 2);
        g.setColor(c);
        g.drawString(s, x, y);
    }

    /** Поле ввода в стиле Cadance: тёмный фон, рамка, при фокусе — яркая. */
    static <T extends JTextField> T field(final T f) {
        f.setUI(f instanceof JPasswordField ? new javax.swing.plaf.basic.BasicPasswordFieldUI() : new BasicTextFieldUI()); // пароль — точками
        f.setFont(f(16));
        f.setForeground(TEXT);
        f.setCaretColor(ACCENT);
        f.setSelectionColor(new Color(0x1848e2));
        f.setSelectedTextColor(Color.WHITE);
        f.setBackground(NAVY);
        f.setOpaque(true);
        final Border off = BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE_DIM, 2), new EmptyBorder(6, 8, 6, 8));
        final Border on = BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(EDGE, 2), new EmptyBorder(6, 8, 6, 8));
        f.setBorder(off);
        f.addFocusListener(new java.awt.event.FocusAdapter() {
            public void focusGained(java.awt.event.FocusEvent e) { f.setBorder(on); }
            public void focusLost(java.awt.event.FocusEvent e) { f.setBorder(off); }
        });
        return f;
    }

    static JLabel label(String s, float size, Color c) {
        JLabel l = new JLabel(s);
        l.setFont(f(size));
        l.setForeground(c);
        return l;
    }

    /** Кнопка-картинка «Играть»: play.png, надпись тёмным, наведение — ярче, выключена — серая. */
    static final class PlayButton extends JButton {
        boolean hover;

        PlayButton() {
            super("ИГРАТЬ");
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setFont(b(28));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            smooth(g);
            int w = getWidth(), h = getHeight();
            if (play != null) {
                if (!isEnabled()) g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.45f));
                g.drawImage(play, 0, 0, w, h, null);
                if (hover && isEnabled()) {
                    g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.18f));
                    g.setColor(Color.WHITE);
                    g.fillRect(6, 6, w - 12, h - 12);
                }
                g.setComposite(AlphaComposite.SrcOver);
            } else {
                box(g, 0, 0, w, h, new Color(0x70c8f5));
            }
            g.setFont(getFont());
            FontMetrics fm = g.getFontMetrics();
            String s = getText();
            int tx = (w - fm.stringWidth(s)) / 2, ty = (h - fm.getHeight()) / 2 + fm.getAscent();
            g.setColor(isEnabled() ? INK : new Color(0x2a3a6a));
            g.drawString(s, tx, ty);
            g.dispose();
        }
    }

    /** Небольшая кнопка в стиле панели. */
    static JButton small(String text, final Runnable r) {
        JButton b = new JButton(text) {
            boolean hover;
            {
                addMouseListener(new MouseAdapter() {
                    public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                    public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                });
            }

            protected void paintComponent(Graphics g0) {
                Graphics2D g = (Graphics2D) g0.create();
                smooth(g);
                box(g, 0, 0, getWidth(), getHeight(), hover ? new Color(0x1848e2) : new Color(10, 24, 78, 235));
                g.setFont(getFont());
                FontMetrics fm = g.getFontMetrics();
                g.setColor(isEnabled() ? TEXT : MUTED);
                g.drawString(getText(), (getWidth() - fm.stringWidth(getText())) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g.dispose();
            }
        };
        b.setContentAreaFilled(false);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setOpaque(false);
        b.setFont(f(13));
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setPreferredSize(new Dimension(Math.max(110, b.getFontMetrics(b.getFont()).stringWidth(text) + 28), 36));
        b.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent e) { r.run(); }
        });
        return b;
    }

    /** Полоска загрузки: тёмная дорожка, заливка цветом края. */
    static final class Bar extends JComponent {
        int value;

        Bar() {
            setPreferredSize(new Dimension(10, 14));
        }

        void set(int v) {
            value = Math.max(0, Math.min(100, v));
            repaint();
        }

        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0;
            int w = getWidth(), h = getHeight();
            g.setColor(NAVY);
            g.fillRect(0, 0, w, h);
            g.setColor(EDGE);
            g.fillRect(2, 2, (w - 4) * value / 100, h - 4);
            g.setColor(ACCENT);
            g.fillRect(2, 2, (w - 4) * value / 100, 2);
            g.setColor(EDGE_DIM);
            g.drawRect(0, 0, w - 1, h - 1);
        }
    }

    /** Фон окна: картинка «по размеру» (обрезка по краям) и затемнение слева, где панель. */
    static final class Backdrop extends JPanel {
        Backdrop(LayoutManager lm) {
            super(lm);
            setOpaque(true);
            setBackground(NAVY);
        }

        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0.create();
            smooth(g);
            int w = getWidth(), h = getHeight();
            if (bg != null) {
                double k = Math.max(w / (double) bg.getWidth(), h / (double) bg.getHeight());
                int iw = (int) (bg.getWidth() * k), ih = (int) (bg.getHeight() * k);
                g.drawImage(bg, (w - iw) / 2, (h - ih) / 2, iw, ih, null);
            }
            g.setPaint(new GradientPaint(0, 0, new Color(7, 13, 44, 200), w * 0.6f, 0, new Color(7, 13, 44, 0)));
            g.fillRect(0, 0, w, h);
            // логотип и название
            if (logo != null) g.drawImage(logo, 24, 18, 56, 56, null);
            g.setFont(b(30));
            shadowText(g, "Cadance", 92, 58, Color.WHITE, EDGE_DIM);
            g.setFont(f(12));
            g.setColor(MUTED);
            g.drawString("Minecraft 1.8.9 · SAO: Bullet Ascension · Хамелеон", 94, 76);
            g.dispose();
        }
    }

    /** Полупрозрачная панель с пиксельной рамкой (содержимое — внутри, с отступом). */
    static final class Sheet extends JPanel {
        Sheet(LayoutManager lm) {
            super(lm);
            setOpaque(false);
            setBorder(new EmptyBorder(18, 20, 18, 20));
        }

        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            box(g, 0, 0, getWidth(), getHeight(), PANEL);
            g.dispose();
            super.paintComponent(g0);
        }
    }

    /** Тёмное окно-лист для настроек, скина и журнала: все метки и флажки — светлым шрифтом. */
    static void darken(Container c) {
        for (Component k : c.getComponents()) {
            if (k instanceof JLabel || k instanceof AbstractButton && !(k instanceof JButton)) {
                k.setForeground(TEXT);
                k.setFont(f(13));
                if (k instanceof JComponent) ((JComponent) k).setOpaque(false);
            }
            if (k instanceof JPanel) ((JPanel) k).setOpaque(false);
            if (k instanceof Container) darken((Container) k);
        }
    }

    private Look() {}
}
