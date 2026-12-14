package mc189.launcher;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.File;
import java.util.Locale;

/**
 * Пароль аккаунта → ключ (как в Rust-лаунчере, launcher/src/auth.rs): PBKDF2-HMAC-SHA256, соль "mc189:" + ник
 * строчными, 100 000 повторов, 32 байта. Ключ — в launcher.json и game/mc189/auth (ник и ключ); пароль не хранится.
 * Проверяет и регистрирует общая база (Accounts, docs/ACCOUNTS.md).
 */
final class Auth {
    static final int MIN_LEN = 4;
    /** для новых паролей — длиннее (старые короткие продолжают работать) */
    static final int NEW_LEN = 6;

    static String key(String nick, char[] password) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password, ("mc189:" + nick.toLowerCase(Locale.ROOT)).getBytes(Install.UTF8), 100000, 256);
        byte[] k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        spec.clearPassword();
        StringBuilder s = new StringBuilder();
        for (byte b : k) s.append(String.format("%02x", b & 0xFF));
        return s.toString();
    }

    static void write(File game, String nick, String key) {
        try {
            Install.write(new File(new File(game, "mc189"), "auth"), (nick + "\n" + key + "\n").getBytes(Install.UTF8));
        } catch (Exception ignored) {
        }
    }

    /** Сверка с Rust: java -cp … mc189.launcher.Auth → ключ для Takuyamov/secret. */
    public static void main(String[] a) throws Exception {
        System.out.println(key("Takuyamov", "secret".toCharArray()));
    }

    private Auth() {}
}
