package ink.hoka.bridge;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Проверка одноразовых пропусков хаба (docs/DUAL.md, п. 3). Без зависимостей от Bukkit —
 * чтобы самотест гонялся без сервера.
 *
 * <pre>пропуск = "hk1~" + ник + "~" + срок + "~" + mac
 * mac = первые 32 hex (нижний регистр) HMAC-SHA256(секрет, "hk1~" + ник + "~" + срок)</pre>
 */
public final class TicketVerifier {

    /** Сколько секунд вперёд может смотреть срок пропуска (хаб выдаёт сейчас + 120). */
    public static final long MAX_AHEAD = 300;

    public enum Result {
        OK, NO_SECRET, NO_TICKET, BAD_FORMAT, BAD_MAC, EXPIRED, TOO_FAR, WRONG_NAME, REUSED
    }

    private static final String PREFIX = "hk1";
    private static final Pattern NICK = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern UNTIL = Pattern.compile("[0-9]{1,12}");
    private static final Pattern MAC = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern SECRET = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern PORT_SUFFIX = Pattern.compile(":[0-9]{1,5}$");

    private final byte[] secret; // null — секрета нет, отклоняем всех
    private final LongSupplier nowSeconds;
    /** Использованные пропуски → их срок. Держим до срока, потом вычищаем. */
    private final Map<String, Long> used = new ConcurrentHashMap<>();

    public TicketVerifier(byte[] secret, LongSupplier nowSeconds) {
        this.secret = secret == null || secret.length == 0 ? null : secret.clone();
        this.nowSeconds = nowSeconds;
    }

    public boolean hasSecret() {
        return secret != null;
    }

    /** 64 hex-символа → 32 байта; иначе null (пусто или испорчено). */
    public static byte[] parseSecret(String hex) {
        if (hex == null) return null;
        String s = hex.trim();
        if (!SECRET.matcher(s).matches()) return null;
        byte[] out = new byte[32];
        for (int i = 0; i < 32; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    /**
     * Достаёт пропуск из адреса рукопожатия. Paper кладёт туда {@code hostName + ":" + порт},
     * у форм BungeeCord/Forge после имени идёт хвост через \0 — берём часть до первого \0
     * и снимаем ":порт" в конце. Дальше сравнение строгое.
     */
    public static String extractTicket(String hostname) {
        if (hostname == null) return "";
        String s = hostname;
        int zero = s.indexOf('\0');
        if (zero >= 0) s = s.substring(0, zero);
        return PORT_SUFFIX.matcher(s).replaceFirst("");
    }

    /** mac для ника и срока — та же функция, что у хаба (server/src/dual.rs, sign). */
    public static String mac(byte[] key, String nick, long until) {
        try {
            Mac h = Mac.getInstance("HmacSHA256");
            h.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] d = h.doFinal((PREFIX + "~" + nick + "~" + until).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (int i = 0; i < 16; i++) sb.append(String.format("%02x", d[i] & 0xff));
            return sb.toString();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 недоступен", e);
        }
    }

    /** Полный пропуск (для самотеста и отладки). */
    public static String sign(byte[] key, String nick, long until) {
        return PREFIX + "~" + nick + "~" + until + "~" + mac(key, nick, until);
    }

    /**
     * Проверяет адрес рукопожатия для входа под ником {@code loginName}.
     * При {@link Result#OK} пропуск помечается использованным (атомарно — из двух
     * одновременных входов с одним пропуском пройдёт только один).
     */
    public Result verify(String handshakeHost, String loginName) {
        if (secret == null) return Result.NO_SECRET;
        String ticket = extractTicket(handshakeHost);
        if (ticket.isEmpty()) return Result.NO_TICKET;

        String[] p = ticket.split("~", -1);
        if (p.length != 4 || !PREFIX.equals(p[0]) || !NICK.matcher(p[1]).matches()
                || !UNTIL.matcher(p[2]).matches() || !MAC.matcher(p[3]).matches()) {
            return Result.BAD_FORMAT;
        }
        String nick = p[1];
        long until = Long.parseLong(p[2]);

        byte[] expected = mac(secret, nick, until).getBytes(StandardCharsets.US_ASCII);
        byte[] got = p[3].getBytes(StandardCharsets.US_ASCII);
        if (!MessageDigest.isEqual(expected, got)) return Result.BAD_MAC;

        long now = nowSeconds.getAsLong();
        if (until < now) return Result.EXPIRED;
        if (until > now + MAX_AHEAD) return Result.TOO_FAR;
        if (!nick.equals(loginName)) return Result.WRONG_NAME;

        purge(now);
        if (used.putIfAbsent(ticket, until) != null) return Result.REUSED;
        return Result.OK;
    }

    /** Убирает пропуски, чей срок прошёл: они и так не пройдут проверку срока. */
    private void purge(long now) {
        used.values().removeIf(until -> until < now);
    }

    /** Для самотеста. */
    int usedCount() {
        return used.size();
    }
}
