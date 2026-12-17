package mc189.dual;

import mc189.dual.api.Host;
import org.lwjgl.BufferUtils;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.ByteBuffer;

/**
 * Переход 1.8.9 → режим на 1.21.11 и назад (docs/DUAL.md). Сервер присылает MC189|Dual (адрес и пропуск) — загрузчик
 * зовёт {@link #enter}. Цикл 1.21.11 крутится ИЗ цикла 1.8.9 (Display.update), в том же потоке: пока он идёт, 1.8.9
 * стоит на месте. Пока 1.21.11 грузится и входит на сервер, поверх неё — заставка Cadance. Вышли с сервера — назад
 * в лобби. Имена 1.8.9: ave Minecraft, bdb WorldClient, aya GuiMainMenu, axu GuiScreen.
 */
public final class Switch {
    private static volatile boolean wanted;
    private static boolean busy;
    private static Thread joining;
    private static volatile Throwable joinErr;
    private static volatile String joinNo;
    private static int count;
    private static String host, ticket, name = "", backHost;
    private static int port, backPort;
    /** что сказать игроку после возврата (забирает загрузчик) */
    private static volatile String reason;
    /** 1.21.11 готовится заранее, пока игрок в лобби: первый вход быстрее */
    private static Thread early;
    private static Throwable earlyErr;
    private static volatile boolean warm;
    private static volatile long lobbyAt;
    /** как жилось 1.8.9, пока рядом грузилась 26.3: кадров, самый долгий (мс), начало */
    private static long frameAt, worst, frames, since;

    /** Загрузчик (MC189|Dual): войти в режим. back — куда вернуться (лобби). */
    public static synchronized void enter(String h, int p, String t, String n, String bh, int bp) {
        if (busy || joining != null || over == INTRO) return;
        host = h;
        port = p;
        ticket = t;
        name = n == null ? "" : n;
        backHost = bh;
        backPort = bp;
        wanted = true;
    }

    /** Вход без заставки: пока режим грузится, игрок остаётся в лобби. */
    public static boolean seamless() {
        return Boot.host().seamless();
    }

    /** Открыли меню режимов: 1.21.11 подготовить заранее, в фоне (первый вход быстрее). */
    public static void warm() {
        warm = true;
    }

    /** Вошли в лобби: кто уже бывал в режиме, тому 26.3 грузить сразу, не дожидаясь меню. */
    public static void lobby() {
        if (lobbyAt == 0) lobbyAt = System.currentTimeMillis();
    }

    /** Фоновый вход идёт: что он сейчас делает — уведомлению в лобби; null — не идёт. */
    public static String stage() {
        if (over == INTRO) return "Открываем мир";
        if (joining == null) return null;
        String s = Boot.host().stage();
        return s == null ? "Запускаем Minecraft 26.3" : s;
    }

    /** Рядом грузится 26.3 или идёт переход (автонастройке 1.8.9: этим кадрам не верить). */
    public static boolean heavy() {
        Thread e = early;
        return joining != null || over != 0 || e != null && e.isAlive();
    }

    /** Окно умеет переключаться (для MC189|Caps). */
    public static boolean available() {
        try {
            Boot.host();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static volatile String after;

    /** Команда, которую выполнить в лобби после возврата из 26.3; только переход в режим. */
    public static void after(String command) {
        after = command != null && command.matches("server [a-z0-9_-]{1,32}") ? command : null;
    }

    /** Забрать её (раз). */
    public static String takeAfter() {
        String a = after;
        after = null;
        return a;
    }

    /** Причина возврата (раз). */
    public static String takeReason() {
        String r = reason;
        reason = null;
        return r;
    }

    /** Каждый кадр 1.8.9, сразу после показа. */
    public static void tick(Host h) {
        long now = System.currentTimeMillis();
        if (early == null && !warm && lobbyAt != 0 && now - lobbyAt > 6000) {
            lobbyAt = Long.MAX_VALUE; // спросить один раз
            warm = h.visited();
        }
        if (joining == null && !busy && over == 0 && early != null && !early.isAlive() && h.stale()) early = null; // моды режима сменили — поднять 26.3 заново, пока игрок в лобби
        if (early == null && warm && joining == null && !busy) startEarly(h); // в фоне и с низким приоритетом
        if (since != 0) {
            frames++;
            worst = Math.max(worst, now - frameAt);
            if (joining != null ? !joining.isAlive() : !early.isAlive()) {
                System.out.println("[dual] 1.8.9 рядом с 26.3: " + frames * 1000 / Math.max(1, now - since) + " fps, самый долгий кадр " + worst + " мс");
                since = 0;
            }
        }
        frameAt = now;
        if (joining != null) {
            if (joining.isAlive()) return;
            joining = null;
            Throwable e = joinErr;
            String no = joinNo;
            joinErr = null;
            joinNo = null;
            if (e != null) {
                e.printStackTrace();
                no = e instanceof IllegalStateException && e.getMessage() != null && e.getMessage().startsWith("Моды") ? e.getMessage() : "Режим не запустился: " + e;
            }
            if (no != null) { // не пустили — игрок как был в лобби, так и остался
                System.out.println("[dual] в режим не вошли: " + no);
                reason = no;
                return;
            }
            over = INTRO; // лобби уходит под нашу картинку, потом go
            overAt = now;
            return;
        }
        if (over == INTRO) {
            if (now - overAt >= FADE) go(h, true);
            return;
        }
        if (!wanted || busy) return;
        wanted = false;
        if (h.seamless()) startJoin(h);
        else go(h, false);
    }

    /** Фоновый вход (docs/DUAL.md «Переход без заставки»): 26.3 грузится, подключается и строит мир, в окне — лобби. */
    private static void startJoin(final Host h) {
        System.out.println("[dual] вход в фоне → " + name + " (" + host + ":" + port + "), " + mem());
        h.hurry();
        h.target(host, port, ticket, name);
        final Thread e = early;
        if (e != null) e.setPriority(Thread.NORM_PRIORITY);
        joining = new Thread("вход в режим") {
            @Override
            public void run() {
                try {
                    if (e != null) e.join();
                    joinNo = h.join();
                } catch (Throwable t) {
                    joinErr = t;
                }
            }
        };
        joining.setDaemon(true);
        joining.start();
        since = frameAt = System.currentTimeMillis();
        frames = worst = 0;
    }

    /** Сам переход: 1.8.9 останавливается, окно — у 26.3. ready — мир уже построен в фоне, заставка не нужна. */
    private static void go(final Host h, boolean ready) {
        busy = true;
        over = FULL; // майнкрафтовских экранов («Загрузка местности», меню) при переходе не видно
        overAt = System.currentTimeMillis();
        final String title = name;
        h.cover(new Host.Cover() {
            @Override
            public void draw(float s, float a, boolean back) {
                splash(h, s, title, back ? BACK : OPEN, a);
            }
        });
        Object[] back = backHost == null ? null : new Object[] {backHost, backPort};
        long t0 = System.currentTimeMillis();
        try {
            System.out.println("[dual] переход " + (++count) + " → " + name + " (" + host + ":" + port + "), " + mem());
            leaveServer();
            Mouse.setGrabbed(false);
            if (!ready) {
                collect();
                if (early != null && !early.isAlive()) early = null; // ещё раз: заодно проверит моды режима
                waitEarly(h, t0);
                System.out.println("[dual] подготовка " + (System.currentTimeMillis() - t0) + " мс");
                h.target(host, port, ticket, name);
            }
            h.run21();
            reason = h.reason();
            System.out.println("[dual] возврат в 1.8.9" + (reason == null ? "" : " (" + reason + ")") + ", " + mem());
        } catch (Throwable t) {
            System.err.println("[dual] 26.3 не запустилась: " + t);
            t.printStackTrace();
            reason = "Режим не запустился: " + t;
        } finally {
            Keyboard.reset();
            Mouse.reset();
            busy = false;
        }
        if (h.shouldClose()) { // окно закрыли крестиком
            over = 0;
            return;
        }
        over = BACKWARD;
        overAt = System.currentTimeMillis();
        openAt = 0;
        try {
            if (back != null) game("Mc189Transfer").getMethod("reconnect", String.class, int.class).invoke(null, back);
        } catch (Throwable t) {
            System.err.println("[dual] не вернулись на сервер: " + t);
        }
    }

    /** Мир 1.8.9 отпущен: убрать его из памяти под заставкой. Без заставки не зовём — полная уборка остановила бы кадры. */
    private static void collect() {
        Thread gc = new Thread("уборка 1.8.9") {
            @Override
            public void run() {
                System.gc();
            }
        };
        gc.setDaemon(true);
        gc.start();
    }

    private static void startEarly(final Host h) {
        early = new Thread("подготовка 26.3") {
            @Override
            public void run() {
                try {
                    long t0 = System.currentTimeMillis();
                    h.prepare21();
                    System.out.println("[dual] 26.3 подготовлена заранее за " + (System.currentTimeMillis() - t0) + " мс");
                    long t1 = System.currentTimeMillis();
                    if (h.preload()) System.out.println("[dual] 26.3 загружена заранее за " + (System.currentTimeMillis() - t1) + " мс, " + mem());
                } catch (Throwable t) {
                    System.err.println("[dual] подготовка 26.3: " + t);
                    earlyErr = t;
                }
            }
        };
        early.setDaemon(true);
        early.setPriority(Thread.MIN_PRIORITY);
        early.start();
        since = frameAt = System.currentTimeMillis();
        frames = worst = 0;
    }

    /** Дождаться подготовки (или начать её сейчас), окно живёт: заставка. */
    private static void waitEarly(Host h, long t0) throws Throwable {
        if (early == null) startEarly(h);
        since = 0;
        h.hurry();
        early.setPriority(Thread.NORM_PRIORITY);
        while (early.isAlive()) {
            splash(h, (System.currentTimeMillis() - t0) / 1000f, name, OPEN, 1);
            h.swap();
            h.poll();
            early.join(12);
            if (System.currentTimeMillis() - t0 > 120000) throw new IllegalStateException("26.3 не загрузилась за две минуты — перезапустите игру");
        }
        if (earlyErr != null) {
            Throwable e = earlyErr;
            earlyErr = null;
            early = null; // в следующий раз — попробовать снова
            throw e;
        }
    }

    private static Class<?> game(String n) throws Exception {
        Class<?> launch = Class.forName("net.minecraft.launchwrapper.Launch");
        return Class.forName(n, true, (ClassLoader) launch.getField("classLoader").get(null));
    }

    /** Отключиться от сервера (выгружает мир из памяти). */
    private static void leaveServer() {
        try {
            Class<?> ave = game("ave");
            Object mc = ave.getMethod("A").invoke(null);
            Class<?> bdb = game("bdb");
            Object world = ave.getField("f").get(mc);
            if (world != null) {
                bdb.getMethod("H").invoke(world);
                ave.getMethod("a", bdb).invoke(mc, new Object[] {null});
                ave.getMethod("a", game("axu")).invoke(mc, game("aya").getConstructor().newInstance());
            }
            Object snd = ave.getMethod("W").invoke(mc);
            snd.getClass().getMethod("c").invoke(snd);
        } catch (Throwable t) {
            System.err.println("[dual] выход с сервера: " + t);
        }
    }

    // ---------- заставка (старый контекст, LWJGL 2) ----------

    private static BufferedImage bg, logo;
    private static boolean art;
    private static Font bold, plain;
    private static int tex = -1, texW, texH;
    private static String texTitle;

    /** Monocraft из нашего jar; не прочёлся — обычный шрифт системы. */
    private static Font font(String n, int style) {
        try {
            InputStream in = Switch.class.getResourceAsStream(n);
            if (in != null) try { return Font.createFont(Font.TRUETYPE_FONT, in); } finally { in.close(); }
        } catch (Throwable ignored) {
        }
        return new Font(Font.SANS_SERIF, style, 1);
    }

    private static BufferedImage img(String n) {
        try {
            InputStream in = Switch.class.getResourceAsStream(n);
            if (in == null) return null;
            try { return javax.imageio.ImageIO.read(in); } finally { in.close(); }
        } catch (Throwable t) {
            return null;
        }
    }

    /** Картинка заставки под размер окна: фон Cadance, логотип, надпись. */
    private static BufferedImage compose(int w, int h, String title, String s) {
        if (!art) {
            art = true;
            bg = img("/mc189/dual/bg.png");
            logo = img("/mc189/dual/logo.png");
            bold = font("/mc189/dual/Monocraft-Bold.ttf", Font.BOLD);
            plain = font("/mc189/dual/Monocraft.ttf", Font.PLAIN);
        }
        BufferedImage im = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = im.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new Color(5, 10, 26));
            g.fillRect(0, 0, w, h);
            if (bg != null) { // «cover»: заполнить окно, лишнее срезать
                double k = Math.max(w / (double) bg.getWidth(), h / (double) bg.getHeight());
                int bw = (int) Math.ceil(bg.getWidth() * k), bh = (int) Math.ceil(bg.getHeight() * k);
                g.drawImage(bg, (w - bw) / 2, (h - bh) / 2, bw, bh, null);
            }
            g.setColor(new Color(3, 6, 18, 120));
            g.fillRect(0, 0, w, h);
            int y = h / 2;
            if (logo != null) {
                int lh = Math.max(48, h / 5), lw = logo.getWidth() * lh / Math.max(1, logo.getHeight());
                g.drawImage(logo, (w - lw) / 2, y - lh - h / 20, lw, lh, null);
            }
            int fs = Math.max(14, h / 26);
            g.setFont(bold.deriveFont((float) (Math.max(2, Math.round(fs / 9f)) * 9))); // пиксельный шрифт ровный в размерах ×9
            FontMetrics fm = g.getFontMetrics();
            String t = title == null || title.isEmpty() ? "Загрузка режима" : title;
            g.setColor(new Color(0, 0, 0, 140));
            g.drawString(t, (w - fm.stringWidth(t)) / 2 + 2, y + fs + 2);
            g.setColor(new Color(230, 240, 255));
            g.drawString(t, (w - fm.stringWidth(t)) / 2, y + fs);
            g.setFont(plain.deriveFont((float) (Math.max(1, Math.round(fs * 2 / 27f)) * 9)));
            fm = g.getFontMetrics();
            g.setColor(new Color(160, 190, 235));
            g.drawString(s, (w - fm.stringWidth(s)) / 2, y + fs * 2 + fm.getAscent() / 2);
        } finally {
            g.dispose();
        }
        return im;
    }

    private static void upload(int w, int h, String title, String sub) {
        BufferedImage im = compose(w, h, title, sub);
        int[] px = im.getRGB(0, 0, w, h, null, 0, w);
        ByteBuffer b = BufferUtils.createByteBuffer(w * h * 4);
        for (int p : px) b.put((byte) (p >> 16)).put((byte) (p >> 8)).put((byte) p).put((byte) (p >>> 24));
        b.flip();
        if (tex < 0) tex = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        pixels(w, h, b);
        texW = w;
        texH = h;
        texTitle = title + '\n' + sub;
    }

    private static void pixels(int w, int h, ByteBuffer b) {
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, w, h, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
    }

    /** Кадр заставки в текущий (старый) контекст. */
    static void splash(Host host, float t, String title, String sub, float alpha) {
        int[] s = host.size();
        int w = Math.max(1, s[0]), h = Math.max(1, s[1]);
        int prog = begin(w, h);
        try {
            if (tex < 0 || texW != w || texH != h || !(title + '\n' + sub).equals(texTitle)) upload(w, h, title, sub);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
            GL11.glColor4f(1, 1, 1, alpha);
            quad(w, h);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            // крутится по кругу, пока не готово: сколько ждать, у всех по-разному
            int fs = Math.max(14, h / 26);
            float r = fs * 0.95f, d = Math.max(3, fs / 4f), cx = w / 2f, cy = h / 2f + fs * 4.2f;
            for (int i = 0; i < 8; i++) {
                double an = Math.PI * 2 * i / 8;
                float p = (float) ((i / 8.0 - t * 1.1) % 1 + 1) % 1, k = p * p; // яркая — впереди, за ней хвост
                float x = cx + (float) Math.sin(an) * r, y = cy - (float) Math.cos(an) * r;
                rect(x - d / 2, y - d / 2, d, d, 0.25f + 0.25f * k, 0.45f + 0.35f * k, 1, alpha * (0.18f + 0.82f * k));
            }
        } catch (Throwable e) {
            System.err.println("[dual] заставка: " + e);
        }
        end(prog);
    }

    // ---------- переход: наша картинка поверх кадров 1.8.9 ----------

    private static final String OPEN = "Открываем мир…", BACK = "Возвращаемся в лобби…";
    /** 0 — нет; лобби уходит под картинку; переход; возврат — до мира лобби */
    private static final int INTRO = 1, FULL = 2, BACKWARD = 3;
    private static final long FADE = 250, LIMIT = 8000;
    private static volatile int over;
    private static long overAt, openAt;

    /** Перед каждым показом кадра 1.8.9. */
    public static void hold(Host h) {
        if (over == 0) return;
        long now = System.currentTimeMillis();
        try {
            float a = 1;
            if (over == INTRO) {
                a = (now - overAt) / (float) FADE;
            } else if (over == BACKWARD) {
                if (openAt == 0 && (inWorld() || now - overAt > LIMIT)) openAt = now + 300; // ближние чанки приходят следом
                if (openAt != 0) a = 1 - (now - openAt) / (float) FADE;
                if (a <= 0) {
                    over = 0;
                    System.out.println("[dual] лобби на экране через " + (now - overAt) + " мс после выхода");
                    return;
                }
            }
            splash(h, (now - overAt) / 1000f, name, over == BACKWARD ? BACK : OPEN, Math.max(0, Math.min(1, a)));
        } catch (Throwable t) {
            over = 0;
            System.err.println("[dual] картинка перехода: " + t);
        }
    }

    private static boolean inWorld() throws Exception {
        Class<?> ave;
        try {
            ave = game("ave");
        } catch (ClassNotFoundException e) {
            return false; // проверка без игры (Check)
        }
        Object mc = ave.getMethod("A").invoke(null);
        return ave.getField("f").get(mc) != null && ave.getField("h").get(mc) != null && ave.getField("m").get(mc) == null;
    }

    /** Рисовать поверх всего окна в точках: состояние 1.8.9 сохранить. Возвращает её программу — для end. */
    private static int begin(int w, int h) {
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS); // и привязка текстуры
        boolean gl20 = GLContext.getCapabilities().OpenGL20;
        int prog = gl20 ? GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) : 0;
        if (prog != 0) GL20.glUseProgram(0);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, w, h, 0, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glViewport(0, 0, w, h);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_FOG);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_BLEND);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glColorMask(true, true, true, true);
        return prog;
    }

    private static void end(int prog) {
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glPopAttrib();
        if (prog != 0) GL20.glUseProgram(prog);
    }

    private static void quad(int w, int h) {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0, 0);
        GL11.glVertex2f(0, 0);
        GL11.glTexCoord2f(0, 1);
        GL11.glVertex2f(0, h);
        GL11.glTexCoord2f(1, 1);
        GL11.glVertex2f(w, h);
        GL11.glTexCoord2f(1, 0);
        GL11.glVertex2f(w, 0);
        GL11.glEnd();
    }

    private static void rect(float x, float y, float w, float h, float r, float g, float b, float a) {
        GL11.glColor4f(r, g, b, a);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2f(x, y);
        GL11.glVertex2f(x, y + h);
        GL11.glVertex2f(x + w, y + h);
        GL11.glVertex2f(x + w, y);
        GL11.glEnd();
    }

    private static String mem() {
        Runtime r = Runtime.getRuntime();
        return "куча " + ((r.totalMemory() - r.freeMemory()) >> 20) + " / " + (r.totalMemory() >> 20) + " / " + (r.maxMemory() >> 20) + " МБ";
    }

    private Switch() {}
}
