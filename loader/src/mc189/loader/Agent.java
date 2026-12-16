package mc189.loader;

import java.lang.instrument.Instrumentation;

/**
 * Вход -javaagent (ставит лаунчер): запоминает право менять методы уже загруженных классов — им пользуется {@link Hot}. Ошибка здесь
 * не дала бы игре запуститься, поэтому ничего другого тут нет и других классов он не трогает.
 */
public final class Agent {
    static volatile Instrumentation inst;

    public static void premain(String args, Instrumentation i) {
        inst = i;
    }

    private Agent() {}
}
