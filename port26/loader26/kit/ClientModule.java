package honoka.loader26.kit;

/**
 * Модуль клиента 26.4.1 (ClientModule 1.8.9, docs/MODULES26.md): jar, который приходит с сервера при входе, — окна и прочее без
 * выпуска лаунчера и перезапуска игры. Пользоваться {@link ModKit}, {@link Window}, классами игры и JDK. Всё — в главном потоке игры.
 */
public interface ClientModule {
    /** Загружен (или новая версия вместо прежней). */
    void enable(ModKit kit) throws Exception;

    /** Выгружается: сервер убрал модуль, новая версия или другой сервер. Окно, подписки и правки методов снимутся сами. */
    void disable();

    /**
     * Сейчас придёт новая версия: что ей передать (например, открытое окно и вкладку). null — нечего; если при этом открыто окно
     * модуля, замена подождёт, пока его закроют.
     */
    default String save() {
        return null;
    }

    /** Сразу после enable новой версии: то, что вернул save прежней. */
    default void restore(String state) throws Exception {}
}
