package mc189.launcher;

import com.google.gson.JsonObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Общая база аккаунтов (docs/ACCOUNTS.md): регистрация, проверка пароля, смена. По HTTPS уходит только ключ — PBKDF2 от
 * пароля (Auth.key), сам пароль остаётся на этом компьютере.
 */
final class Accounts {
    /** Сайт (docs/WEB-HOST.md), за ним прежний адрес — запасной на время переезда; через пробел. */
    static final String[] URLS = System.getProperty("cadance.accounts", "https://mc-ru.org/account/ https://node.hoka.ink:8444/account/").trim().split("\\s+");

    /** null — да; иначе код: none, wrong, taken, wait, nick, key, net (база не ответила). */
    static String ask(String op, String nick, String key, String fresh) {
        JsonObject q = new JsonObject();
        q.addProperty("nick", nick);
        if (key != null) q.addProperty("key", key);
        if (fresh != null) q.addProperty("new", fresh);
        String r = "net";
        for (String u : URLS) if (!"net".equals(r = ask(u, op, q))) break; // не ответил — следующий
        return r;
    }

    private static String ask(String url, String op, JsonObject q) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url + op).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestMethod("POST");
            c.setRequestProperty("User-Agent", "mc189-launcher");
            c.setRequestProperty("Content-Type", "application/json");
            c.setDoOutput(true);
            byte[] b = q.toString().getBytes(Install.UTF8);
            c.setFixedLengthStreamingMode(b.length);
            OutputStream o = c.getOutputStream();
            try { o.write(b); } finally { o.close(); }
            if (c.getResponseCode() == 429) return "wait";
            if (c.getResponseCode() != 200) return "net";
            InputStream in = c.getInputStream();
            JsonObject r;
            try { r = Install.json(Install.readAll(in)); } finally { in.close(); }
            if (r.has("ok") && r.get("ok").getAsBoolean()) return null;
            return r.has("error") ? r.get("error").getAsString() : "net";
        } catch (IOException | RuntimeException e) {
            System.err.println("[аккаунты] " + op + ": " + e);
            return "net";
        }
    }

    /** Код → слова для игрока. */
    static String text(String code) {
        if (code.equals("none")) return "Такого аккаунта нет. Нажми «Зарегистрироваться» ниже.";
        if (code.equals("wrong")) return "Неверный пароль. Забыл — напиши администрации, пароль сбросят.";
        if (code.equals("taken")) return "Этот ник уже занят. Если он твой — нажми «Войти».";
        if (code.equals("wait")) return "Слишком много попыток. Подожди 10 минут.";
        if (code.equals("nick")) return "Ник: от 3 до 16 латинских букв, цифр или _";
        if (code.equals("net")) return "Сервер аккаунтов не отвечает. Проверь интернет и попробуй ещё раз.";
        return "Не получилось (" + code + "). Попробуй ещё раз.";
    }

    private Accounts() {}
}
