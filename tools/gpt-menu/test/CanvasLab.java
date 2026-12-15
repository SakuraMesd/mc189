package mc189.loader;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Стенд без игры (docs/GPT-MENU.md): настоящие Canvas и Studio рисуют в память, с сервером говорят через бота
 * (mc189-bot … --canvas-relay). Аргументы: порт бота, папка игры. Команды в stdin: chat текст | press id | open.
 */
public final class CanvasLab {
    public static void main(String[] a) throws Exception {
        Socket s = new Socket("127.0.0.1", Integer.parseInt(a[0]));
        final DataInputStream in = new DataInputStream(s.getInputStream());
        final DataOutputStream out = new DataOutputStream(s.getOutputStream());
        File game = new File(a[1]);
        Studio.file = new File(game, "mc189/studio.json");
        Assets.dir = new File(game, "mc189/assets");
        new org.lwjgl.opengl.Pbuffer(1280, 720, new org.lwjgl.opengl.PixelFormat(8, 8, 0), null).makeCurrent();
        Screens.headless = true;
        Screens.sink = new ArrayList<byte[]>() {
            @Override
            public synchronized boolean add(byte[] d) {
                send(out, 0, d);
                return true;
            }
        };
        final Queue<byte[]> got = new ConcurrentLinkedQueue<byte[]>();
        final Queue<String> cmd = new ConcurrentLinkedQueue<String>();
        start(() -> {
            for (; ; ) {
                byte[] b = new byte[in.readInt()];
                in.readFully(b);
                got.add(b);
            }
        });
        start(() -> {
            BufferedReader r = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
            for (String l; (l = r.readLine()) != null; ) cmd.add(l);
            System.exit(0);
        });
        Canvas.send(0, new byte[] {Canvas.VERSION});
        for (; ; Thread.sleep(15)) {
            for (byte[] b; (b = got.poll()) != null; ) {
                byte[] d = java.util.Arrays.copyOfRange(b, 1, b.length);
                if (b[0] == 0) Canvas.onPayload(d);
                else if (b[0] == 2) Assets.onPayload(d);
                else System.out.println("ЧАТ " + new String(d, "UTF-8"));
            }
            for (String l; (l = cmd.poll()) != null; ) {
                Canvas c = Screens.current instanceof Canvas ? (Canvas) Screens.current : null;
                if (l.startsWith("chat ")) send(out, 1, l.substring(5).getBytes("UTF-8"));
                else if (l.startsWith("raw ")) Canvas.send(Integer.parseInt(l.substring(4, 5)), l.substring(6).getBytes("UTF-8"));
                else if (l.startsWith("req ")) { // запрос серверу в обход плагина
                    final byte[] q = l.substring(4).getBytes("UTF-8");
                    start(() -> System.out.println("ОТВЕТ " + Studio.request(0, q)));
                } else if (l.startsWith("press ")) VerifyCanvas.press(c, VerifyCanvas.find(c, l.substring(6)));
                else if (l.equals("copied")) System.out.println("СКОПИРОВАНО " + String.valueOf(Studio.lastCopy).replace('\n', '|'));
                else if (l.equals("hud")) {
                    Canvas h = HudLayer.doc();
                    System.out.println("HUD " + (h == null ? "-" : h.els.size()) + " скрыто=" + new java.util.TreeSet<String>(HudLayer.preview != null ? HudLayer.previewHide : HudLayer.serverHide) + " черновик=" + (HudLayer.preview != null));
                } else if (l.equals("open")) {
                    int pics = 0;
                    if (c != null) for (Canvas.El e : c.els) if (!e.img.isEmpty() && Assets.get(e.img) != null) pics++;
                    System.out.println("ОТКРЫТО " + (c == null ? "-" : c.id + " черновик=" + c.draft + " вкладка=" + c.tab + " картинок=" + pics + " текст=" + c.els.get(0).text));
                } else if (l.equals("forget")) { // как у другого игрока: картинок ещё нет
                    Assets.ready.clear();
                    File[] f = Assets.dir.listFiles();
                    if (f != null) for (File x : f) x.delete();
                }
            }
            Studio.tick();
            if (Screens.current != null) {
                VerifyUi.frame(1280, 720, Screens.current, 0, 0, 1);
                Studio.afterDraw(1280, 720);
            }
            if (Studio.wantsHudShot()) { // в игре — конец кадра HUD (HudLayer.after)
                VerifyUi.frame(1280, 720, new Canvas(), 0, 0, 2);
                Studio.afterHud(1280, 720);
            }
            System.out.flush();
        }
    }

    interface Job {
        void run() throws Exception;
    }

    static void start(final Job j) {
        Thread t = new Thread(() -> {
            try {
                j.run();
            } catch (Exception e) {
                System.out.println("СТЕНД " + e);
                System.exit(1);
            }
        });
        t.setDaemon(true);
        t.start();
    }

    static synchronized void send(DataOutputStream o, int kind, byte[] d) {
        try {
            o.writeInt(d.length + 1);
            o.writeByte(kind);
            o.write(d);
            o.flush();
        } catch (java.io.IOException e) {
            System.out.println("СТЕНД " + e);
        }
    }
}
