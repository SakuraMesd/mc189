package mc189.loader;

import net.minecraft.launchwrapper.Launch;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.File;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;

/**
 * Вход по паролю (сервер: server/src/accounts.rs). Лаунчер кладёт в <игра>/mc189/auth две строки: ник и ключ (hex,
 * PBKDF2 от пароля — сам пароль нигде не хранится и в сеть не уходит). На MC189|Hello (случайное число 16 байт +
 * «аккаунт есть» u8) отвечаем MC189|Auth: аккаунт есть — HMAC-SHA256(ключ, число ‖ ник строчными), нет — сам ключ.
 */
public final class Auth {
    static final Charset UTF8 = Charset.forName("UTF-8");

    /** Ответ на вызов; пустой — ключа нет (сервер попросит указать пароль в лаунчере). */
    static byte[] answer(byte[] hello) {
        try {
            if (hello.length < 17) return new byte[0];
            File f = new File(new File(Launch.minecraftHome, "mc189"), "auth");
            if (!f.isFile()) return new byte[0];
            List<String> lines = Files.readAllLines(f.toPath(), UTF8);
            if (lines.size() < 2) return new byte[0];
            String nick = lines.get(0).trim().toLowerCase(Locale.ROOT);
            byte[] key = unhex(lines.get(1).trim());
            if (key == null || key.length != 32) return new byte[0];
            if (hello[16] == 0) return key; // регистрация: ник ещё свободен
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            m.update(hello, 0, 16);
            m.update(nick.getBytes(UTF8));
            return m.doFinal();
        } catch (Throwable t) {
            System.err.println("[auth] " + t);
            return new byte[0];
        }
    }

    static byte[] unhex(String s) {
        if (s.length() % 2 != 0) return null;
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16), lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null;
            b[i] = (byte) (hi << 4 | lo);
        }
        return b;
    }

    private Auth() {}
}
