package mc189.loader;

import java.util.Arrays;
import java.util.Collections;

/** Проверка правок методов на ходу без игры ({@link Hot}): вставка до и после, чужой ответ, снятие, отказ на несуществующий метод. */
final class VerifyHot {
    static int probe(int a, long b, String c) {
        int r = a;
        for (int i = 0; i < b; i++) r += c.length();
        return r;
    }

    static String text(boolean v) {
        return v ? "да" : "нет";
    }

    static int run() {
        if (!Hot.can()) {
            System.out.println("VERIFY: правки на ходу: права нет (запуск без -javaagent) — пропускаю");
            return 0;
        }
        ClassLoader l = VerifyHot.class.getClassLoader();
        String me = "mc189/loader/VerifyHot", d = "(IJLjava/lang/String;)I";
        StringBuilder s = new StringBuilder();
        s.append(probe(1, 2, "ab"));
        int x = Hot.add(l, me, "probe", d, false, a -> {
            ((Object[]) a[1])[1] = 3L; // аргумент другой, дальше сам метод
            return null;
        });
        s.append(' ').append(probe(1, 2, "ab"));
        int y = Hot.add(l, me, "probe", d, true, a -> (Integer) a[1] * 10);
        s.append(' ').append(probe(1, 2, "ab"));
        int z = Hot.add(l, me, "text", "(Z)Ljava/lang/String;", false, a -> new Object[] {"моё"});
        s.append(' ').append(text(true));
        Hot.remove(Arrays.asList(x, z));
        s.append(' ').append(probe(1, 2, "ab")).append(' ').append(text(true));
        Hot.remove(Collections.singletonList(y));
        s.append(' ').append(probe(1, 2, "ab"));
        try {
            Hot.add(l, me, "nope", "()V", false, a -> null);
            s.append(" принят");
        } catch (IllegalArgumentException e) {
            s.append(" отказ");
        }
        boolean ok = s.toString().equals("5 7 70 моё 50 да 5 отказ");
        System.out.println("VERIFY: правки на ходу: " + s + (ok ? " — верно" : " — НЕВЕРНО"));
        return ok ? 0 : 1;
    }

    private VerifyHot() {}
}
