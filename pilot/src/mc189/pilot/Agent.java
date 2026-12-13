package mc189.pilot;

import javax.swing.*;
import java.awt.*;
import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;

/**
 * Пилот на ноутбуке (docs/PILOT.md): окно с адресом и кодом; слушает домашнюю сеть; умеет то, что нужно для
 * замеров (сборка, прогон, журналы), и полное управление по просьбе хозяина: команды, файлы, экран, мышь и клавиатура.
 * Закрыли окно — доступа нет, игра прогона останавливается.
 */
final class Agent {
    private final File dir, jar, launchLog, stop;
    private final byte[] key;
    private final String code;
    private Process run;
    private long startedAt, endedAt;
    private int exit = -1;
    private JTextArea text;

    Agent(File dir) throws Exception {
        this.dir = dir;
        dir.mkdirs();
        jar = new File(dir, "launcher.jar");
        launchLog = new File(dir, "launch.log");
        stop = new File(dir, "stop");
        File cf = new File(dir, "code.txt");
        String c = cf.isFile() ? new String(Files.readAllBytes(cf.toPath()), "UTF-8").trim() : "";
        if (c.replace("-", "").length() != 16) {
            c = Link.newCode();
            Files.write(cf.toPath(), c.getBytes("UTF-8"));
        }
        code = c;
        key = Link.key(c);
    }

    /** Папка игры — та же, что у лаунчера (Install.Paths). */
    static File game() {
        String home = System.getProperty("user.home"), os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT), la = System.getenv("LOCALAPPDATA");
        if (os.contains("win")) return new File(la != null ? la : home, "MC189");
        return os.contains("mac") ? new File(home, "Library/Application Support/MC189") : new File(home, ".mc189");
    }

    static String java() {
        File w = new File(System.getProperty("java.home"), "bin/javaw.exe");
        return (w.isFile() ? w : new File(System.getProperty("java.home"), "bin/java")).getPath();
    }

    static List<String> addresses() {
        List<String> r = new ArrayList<String>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || n.isVirtual()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) if (a instanceof Inet4Address && a.isSiteLocalAddress()) r.add(a.getHostAddress());
            }
        } catch (SocketException ignored) {
        }
        Collections.sort(r, new Comparator<String>() { // домашняя сеть почти всегда 192.168 — первой
            public int compare(String a, String b) { return (a.startsWith("192.168.") ? 0 : 1) - (b.startsWith("192.168.") ? 0 : 1); }
        });
        return r;
    }

    void window(final File bundled) {
        final JFrame f = new JFrame("Пилот Cadance");
        JPanel p = new JPanel(new BorderLayout(12, 12));
        p.setBorder(BorderFactory.createEmptyBorder(16, 18, 16, 18));
        JTextArea top = new JTextArea("Пришлите в чат эти две строки:\n\nадрес  " + String.join("  или  ", addresses()) + "\nкод    " + code
                + "\n\nПока окно открыто, ваш ПК полностью управляет этим ноутбуком:\nкоманды, файлы, экран, мышь. Всё, что он делает, видно ниже.\nЗакройте окно — доступ пропадёт."
                + (admin() ? "\n\nПрава администратора: есть" : "\n\nПрава администратора: нет (для них — PILOT-ADMIN.bat)"));
        top.setEditable(false);
        top.setOpaque(false);
        top.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 18));
        p.add(top, BorderLayout.NORTH);
        text = new JTextArea(9, 60);
        text.setEditable(false);
        text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 15));
        p.add(new JScrollPane(text), BorderLayout.CENTER);
        JButton b = new JButton("Открыть лаунчер: войти в аккаунт и один раз запустить игру");
        b.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent e) {
                try {
                    File l = jar.isFile() ? jar : bundled;
                    if (!l.isFile()) throw new IOException("нет " + l);
                    new ProcessBuilder(java(), "-jar", l.getPath()).start();
                } catch (IOException x) {
                    say("Лаунчер не открылся: " + x.getMessage());
                }
            }
        });
        final JCheckBox auto = new JCheckBox("Открывать пилот при входе в Windows", autostart().isFile());
        auto.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent e) {
                try {
                    if (auto.isSelected()) {
                        String bat = new File(bundled.getParentFile(), "PILOT.bat").getPath();
                        Files.write(autostart().toPath(), ("@echo off\r\nchcp 65001 >nul\r\ncall \"" + bat + "\"\r\n").getBytes("UTF-8"));
                    } else Files.deleteIfExists(autostart().toPath());
                    say(auto.isSelected() ? "Автозапуск включён" : "Автозапуск выключен");
                } catch (IOException x) {
                    say("Автозапуск не изменился: " + x.getMessage());
                    auto.setSelected(autostart().isFile());
                }
            }
        });
        JPanel low = new JPanel(new BorderLayout(0, 6));
        low.add(auto, BorderLayout.NORTH);
        low.add(b, BorderLayout.SOUTH);
        p.add(low, BorderLayout.SOUTH);
        f.setContentPane(p);
        f.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        f.pack();
        f.setLocationRelativeTo(null);
        f.setVisible(true);
    }

    void say(final String s) {
        final String l = new SimpleDateFormat("HH:mm:ss").format(new Date()) + "  " + s;
        System.out.println(l);
        if (text != null) SwingUtilities.invokeLater(new Runnable() { public void run() { text.append(l + "\n"); text.setCaretPosition(text.getDocument().getLength()); } });
    }

    private static File autostart() {
        return new File(String.valueOf(System.getenv("APPDATA")), "Microsoft/Windows/Start Menu/Programs/Startup/cadance-pilot.bat");
    }

    /** Пилот открыт от администратора? (net session без прав отвечает ошибкой) */
    private static boolean admin() {
        try {
            return new ProcessBuilder("net", "session").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean home(InetAddress a) {
        return a.isSiteLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress();
    }

    void serve(int port) throws Exception {
        Runtime.getRuntime().addShutdownHook(new Thread() {
            public void run() {
                if (alive()) touchStop();
            }
        });
        ServerSocket ss = new ServerSocket(port, 4);
        say("Жду ПК на порту " + port);
        final java.util.concurrent.Semaphore slots = new java.util.concurrent.Semaphore(8);
        while (true) {
            final Socket s = ss.accept();
            if (!home(s.getInetAddress()) || !slots.tryAcquire()) { // не домашняя сеть или слишком много сразу
                s.close();
                continue;
            }
            Thread t = new Thread(() -> {
                try {
                    one(s);
                } finally {
                    slots.release();
                }
            }, "запрос ПК");
            t.setDaemon(true);
            t.start();
        }
    }

    private void one(Socket s) {
        try {
            s.setSoTimeout(20000);
            Link l = new Link(s, key, true);
            String[] q = l.head();
            try {
                handle(l, q);
            } catch (SecurityException e) {
                throw e;
            } catch (Exception e) {
                l.send(new String[] {"ошибка", String.valueOf(e.getMessage())}, null);
            }
        } catch (SecurityException e) {
            say("Отказ: " + s.getInetAddress().getHostAddress() + " — неверный код");
            try { Thread.sleep(1000); } catch (InterruptedException ignored) { } // подбор кода бессмыслен
        } catch (Exception e) {
            say("Связь прервалась: " + e);
        } finally {
            try { s.close(); } catch (IOException ignored) { }
        }
    }

    private synchronized boolean alive() {
        return run != null && run.isAlive();
    }

    private void touchStop() {
        try {
            Files.write(stop.toPath(), new byte[] {1});
        } catch (IOException ignored) {
        }
    }

    private void handle(Link l, String[] q) throws Exception {
        if (q[0].equals("info")) {
            say("ПК спросил о железе");
            l.send(new String[] {"ок", info()}, null);
        } else if (q[0].equals("put")) {
            if (alive()) throw new IOException("идёт прогон — сначала stop");
            File part = new File(dir, "launcher.part");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long n;
            OutputStream o = new java.security.DigestOutputStream(new FileOutputStream(part), md);
            try { n = l.body(o); } finally { o.close(); }
            if (!hex(md.digest()).equals(q[1])) throw new IOException("файл пришёл повреждённым");
            Files.move(part.toPath(), jar.toPath(), StandardCopyOption.REPLACE_EXISTING);
            say("Получена сборка, " + (n >> 20) + " МБ");
            l.send(new String[] {"ок"}, null);
        } else if (q[0].equals("have")) {
            l.send(new String[] {"ок", jar.isFile() ? sha(jar) : ""}, null);
        } else if (q[0].equals("run")) {
            start(Arrays.asList(q).subList(1, q.length));
            l.send(new String[] {"ок"}, null);
        } else if (q[0].equals("state")) {
            l.send(new String[] {"ок", alive() ? "идёт" : run == null ? "нет" : "конец " + exit, String.valueOf(((alive() ? System.currentTimeMillis() : endedAt) - startedAt) / 1000),
                    tail(launchLog, 1500), game0Log() ? tail(new File(game(), "last-game.log"), 6000) : ""}, null);
        } else if (q[0].equals("stop")) {
            say("ПК остановил прогон");
            touchStop();
            for (int i = 0; i < 40 && alive(); i++) Thread.sleep(250);
            if (alive()) run.destroy();
            l.send(new String[] {"ок"}, null);
        } else if (q[0].equals("get")) {
            File f = file(q[1]);
            if (f == null || !f.isFile()) throw new IOException("нет файла: " + q[1]);
            InputStream in = new FileInputStream(f);
            try { l.send(new String[] {"ок", f.getName()}, in); } finally { in.close(); }
        } else if (q[0].equals("screen")) {
            say("ПК смотрит экран");
            l.send(new String[] {"ок"}, new ByteArrayInputStream(Hands.screen()));
        } else if (q[0].equals("sh")) {
            sh(l, q[1], Integer.parseInt(q[2]));
        } else if (q[0].equals("push")) {
            File to = new File(q[1]), part = new File(q[1] + ".part");
            if (to.isDirectory()) throw new IOException("это папка, нужно имя файла: " + to);
            if (to.getAbsoluteFile().getParentFile() != null) to.getAbsoluteFile().getParentFile().mkdirs();
            OutputStream o = new FileOutputStream(part);
            try { l.body(o); } finally { o.close(); }
            if (!sha(part).equals(q[2])) {
                part.delete();
                throw new IOException("файл пришёл повреждённым");
            }
            Files.move(part.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
            say("ПК прислал файл " + to);
            l.send(new String[] {"ок"}, null);
        } else if (q[0].equals("pull")) {
            File f = new File(q[1]);
            if (!f.isFile()) throw new IOException("нет файла: " + f);
            say("ПК забрал файл " + f);
            InputStream in = new FileInputStream(f);
            try { l.send(new String[] {"ок"}, in); } finally { in.close(); }
        } else if (q[0].equals("mouse")) {
            Hands.mouse(q[1], Integer.parseInt(q[2]), Integer.parseInt(q[3]), Integer.parseInt(q[4]));
            say("Мышь: " + q[1] + " " + q[2] + "," + q[3]);
            l.send(new String[] {"ок"}, null);
        } else if (q[0].equals("type")) {
            Hands.type(q[1]);
            say("Ввод текста, знаков: " + q[1].length());
            l.send(new String[] {"ок"}, null);
        } else if (q[0].equals("key")) {
            Hands.press(Hands.keys(q[1]));
            say("Клавиши: " + q[1]);
            l.send(new String[] {"ок"}, null);
        } else throw new IOException("пилот не знает: " + q[0]);
    }

    /** Команда PowerShell от имени того, кто открыл пилот; ответ — код выхода и вывод. Не уложилась в срок — снять со всеми потомками. */
    private void sh(Link l, String script, int sec) throws Exception {
        say("Команда: " + script.trim().replaceAll("\\s+", " "));
        File f = File.createTempFile("cmd", ".ps1", dir), o = new File(f.getPath() + ".txt");
        try {
            // BOM — иначе PowerShell 5 прочтёт русские буквы неверно
            Files.write(f.toPath(), ("\uFEFF[Console]::OutputEncoding=$OutputEncoding=New-Object Text.UTF8Encoding $false\r\n" + script).getBytes("UTF-8"));
            Process p = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", f.getPath())
                    .directory(new File(System.getProperty("user.home"))).redirectErrorStream(true).redirectOutput(o).start();
            p.getOutputStream().close();
            boolean end = p.waitFor(sec, java.util.concurrent.TimeUnit.SECONDS);
            if (!end) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly().waitFor();
            }
            InputStream in = new FileInputStream(o);
            try { l.send(new String[] {"ок", end ? String.valueOf(p.exitValue()) : "срок"}, in); } finally { in.close(); }
        } finally {
            f.delete();
            o.delete();
        }
    }

    /** Журнал игры — уже от этого прогона? (до запуска игры там прошлый) */
    private boolean game0Log() {
        return new File(game(), "last-game.log").lastModified() >= startedAt;
    }

    /** Только эти файлы: журналы, последний снимок прогона и последний отчёт о падении. */
    private File file(String n) {
        if (n.equals("last-game.log")) return new File(game(), n);
        if (n.equals("launch.log")) return launchLog;
        if (n.equals("shot")) return newest(new File(game(), "game-26.3/screenshots"));
        if (n.equals("crash")) {
            File a = newest(new File(game(), "game-26.3/crash-reports")), b = newest(new File(game(), "game/crash-reports"));
            return a == null ? b : b == null || a.lastModified() > b.lastModified() ? a : b;
        }
        return null;
    }

    private File newest(File d) {
        File best = null;
        File[] l = d.listFiles();
        if (l != null) for (File f : l) if (f.isFile() && f.lastModified() >= startedAt && (best == null || f.lastModified() > best.lastModified())) best = f;
        return best;
    }

    private synchronized void start(List<String> args) throws Exception {
        if (alive()) throw new IOException("прогон уже идёт");
        if (!jar.isFile()) throw new IOException("сборка ещё не прислана (put)");
        stop.delete();
        List<String> c = new ArrayList<String>(Arrays.asList(java(), "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-jar", jar.getPath(), "--play", "--stop-file", stop.getPath()));
        c.addAll(args);
        startedAt = System.currentTimeMillis();
        final Process p = run = new ProcessBuilder(c).redirectErrorStream(true).redirectOutput(launchLog).start();
        say("Прогон начат: " + args);
        Thread t = new Thread() {
            public void run() {
                try { exit = p.waitFor(); } catch (InterruptedException ignored) { }
                endedAt = System.currentTimeMillis();
                say("Прогон закончен, код " + exit);
            }
        };
        t.setDaemon(true);
        t.start();
    }

    /** Железо и питание: то, от чего зависят замеры. Команды постоянные, с ПК их не передать. */
    private String info() throws Exception {
        StringBuilder s = new StringBuilder("система: " + System.getProperty("os.name") + " " + System.getProperty("os.version") + ", потоков " + Runtime.getRuntime().availableProcessors()
                + "\nвход в лаунчере: " + (new File(game(), "game/mc189/auth").isFile() ? "выполнен" : "НЕТ") + ", игра 26.3: " + (new File(game(), "versions/26.3/26.3.jar").isFile() ? "скачана" : "ещё нет") + "\n");
        if (!System.getProperty("os.name").startsWith("Windows")) return s.toString();
        String ps = "[Console]::OutputEncoding=[Text.Encoding]::UTF8;"
                + "$c=Get-CimInstance Win32_Processor;'процессор: '+$c.Name.Trim()+', сейчас '+$c.CurrentClockSpeed+' МГц, занят '+$c.LoadPercentage+'%';"
                + "'память: '+((Get-CimInstance Win32_PhysicalMemory|%{[string]($_.Capacity/1GB)+' ГБ '+$_.ConfiguredClockSpeed+' МГц'}) -join ' + ');"
                + "$o=Get-CimInstance Win32_OperatingSystem;'свободно памяти: '+[int]($o.FreePhysicalMemory/1024)+' из '+[int]($o.TotalVisibleMemorySize/1024)+' МБ';"
                + "Get-CimInstance Win32_VideoController|%{'видеокарта: '+$_.Name+', драйвер '+$_.DriverVersion+', экран '+$_.CurrentHorizontalResolution+'x'+$_.CurrentVerticalResolution};"
                + "$b=Get-CimInstance Win32_Battery;if($b){'питание: '+$(if($b.BatteryStatus -eq 1){'ОТ БАТАРЕИ'}else{'от сети'})+', заряд '+$b.EstimatedChargeRemaining+'%'};"
                + "'режим питания: '+((powercfg /getactivescheme) -join ' ');"
                + "'свободно на диске: '+[int]((Get-PSDrive C).Free/1GB)+' ГБ'";
        String enc = Base64.getEncoder().encodeToString(ps.getBytes("UTF-16LE"));
        File o = new File(dir, "info.txt");
        Process p = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-EncodedCommand", enc).redirectOutput(o).redirectError(new File(dir, "info-err.txt")).start();
        p.getOutputStream().close();
        if (!p.waitFor(40, java.util.concurrent.TimeUnit.SECONDS)) p.destroy();
        return s + new String(Files.readAllBytes(o.toPath()), "UTF-8").replace("﻿", "");
    }

    static String tail(File f, int n) throws IOException {
        if (!f.isFile()) return "";
        RandomAccessFile r = new RandomAccessFile(f, "r");
        try {
            long from = Math.max(0, r.length() - n);
            byte[] b = new byte[(int) (r.length() - from)];
            r.seek(from);
            r.readFully(b);
            String s = new String(b, "UTF-8");
            return from == 0 ? s : s.substring(s.indexOf('\n') + 1);
        } finally {
            r.close();
        }
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x & 255));
        return s.toString();
    }

    static String sha(File f) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f.toPath())));
    }
}
