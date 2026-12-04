package mc189.loader;

import org.apache.logging.log4j.LogManager;

/** Проверка Log4Shell: подстановка ${...} в сообщениях лога должна быть выключена. */
public final class Log4jCheck {
    public static void main(String[] a) {
        // error — чтобы было видно и со стандартным конфигом log4j
        LogManager.getLogger("check").error("LOOKUP-PLAIN обычная строка");
        LogManager.getLogger("check").error("LOOKUP-TEST ${sys:os.name}");
    }
}
