package mc189.pilot;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.SecureRandom;

/**
 * Связь ПК и ноутбука (docs/PILOT.md): одно соединение — один запрос и один ответ, всё зашифровано AES-GCM ключом из кода
 * пилота. Ключ соединения зависит от случайных чисел обеих сторон: записанный обмен повторить нельзя.
 */
final class Link {
    static final int PORT = 25699;
    private static final int CHUNK = 1 << 20;
    private static final String ABC = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // без похожих 0/O и 1/I
    private static final SecureRandom RND = new SecureRandom();

    /** Новый код пилота: 16 знаков по 5 бит. */
    static String newCode() {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 16; i++) s.append(i > 0 && i % 4 == 0 ? "-" : "").append(ABC.charAt(RND.nextInt(32)));
        return s.toString();
    }

    static byte[] key(String code) throws Exception {
        String c = code.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (c.length() != 16) throw new IOException("в коде должно быть 16 знаков");
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(new PBEKeySpec(c.toCharArray(), "mc189-pilot-1".getBytes("UTF-8"), 200000, 256)).getEncoded();
    }

    private final DataInputStream in;
    private final DataOutputStream out;
    private final SecretKeySpec key;
    private final int me;
    private long sent, got;

    /** Обмен случайными числами. Сам код проверит первое же сообщение: чужой ключ его не расшифрует. */
    Link(Socket s, byte[] k, boolean server) throws Exception {
        in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 1 << 16));
        out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 1 << 16));
        byte[] mine = new byte[16], his = new byte[16];
        RND.nextBytes(mine);
        out.writeInt(0x4D435031);
        out.write(mine);
        out.flush();
        if (in.readInt() != 0x4D435031) throw new IOException("это не пилот");
        in.readFully(his);
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(k, "HmacSHA256"));
        m.update(server ? his : mine);
        m.update(server ? mine : his);
        key = new SecretKeySpec(m.doFinal(), "AES");
        me = server ? 1 : 0;
    }

    private byte[] crypt(int mode, int dir, long n, byte[] b, int len) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, key, new GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(dir).putLong(n).array()));
        return c.doFinal(b, 0, len);
    }

    /** Сообщение: строки и вложение (поток длиной size). Куски по 1 МБ, у последнего первый байт — 1. */
    void send(String[] head, InputStream body) throws Exception {
        ByteArrayOutputStream h = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(h);
        d.writeInt(head.length);
        for (String s : head) {
            byte[] b = s.getBytes("UTF-8");
            d.writeInt(b.length);
            d.write(b);
        }
        piece(h.toByteArray(), h.size(), body == null);
        if (body != null) {
            byte[] b = new byte[CHUNK];
            for (int n; ; ) {
                n = 0;
                for (int r; n < b.length && (r = body.read(b, n, b.length - n)) > 0; ) n += r;
                piece(b, n, n < b.length);
                if (n < b.length) break;
            }
        }
        out.flush();
    }

    private void piece(byte[] b, int n, boolean last) throws Exception {
        byte[] p = new byte[n + 1];
        p[0] = (byte) (last ? 1 : 0);
        System.arraycopy(b, 0, p, 1, n);
        byte[] c = crypt(Cipher.ENCRYPT_MODE, me, sent++, p, p.length);
        out.writeInt(c.length);
        out.write(c);
    }

    private boolean last;

    private byte[] next() throws Exception {
        int n = in.readInt();
        if (n < 17 || n > CHUNK * 2) throw new IOException("неверная длина куска");
        byte[] c = new byte[n];
        in.readFully(c);
        byte[] p;
        try {
            p = crypt(Cipher.DECRYPT_MODE, 1 - me, got++, c, n);
        } catch (java.security.GeneralSecurityException e) {
            throw new SecurityException("код не подошёл");
        }
        last = p[0] == 1;
        return p;
    }

    /** Строки сообщения; вложение потом читает {@link #body}. */
    String[] head() throws Exception {
        byte[] p = next();
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(p, 1, p.length - 1));
        String[] r = new String[Math.min(1000, d.readInt())];
        for (int i = 0; i < r.length; i++) {
            byte[] b = new byte[Math.max(0, Math.min(p.length, d.readInt()))];
            d.readFully(b);
            r[i] = new String(b, "UTF-8");
        }
        return r;
    }

    long body(OutputStream to) throws Exception {
        long n = 0;
        while (!last) {
            byte[] p = next();
            to.write(p, 1, p.length - 1);
            n += p.length - 1;
        }
        return n;
    }
}
