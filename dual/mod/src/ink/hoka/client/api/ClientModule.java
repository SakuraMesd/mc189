package ink.hoka.client.api;

/**
 * Клиентская часть модуля режима на 26.3 (docs/MODULES26.md). Приходит с сервера при входе, работает, пока игрок на нём.
 * Всё регистрировать через {@link ClientApi}: при выходе и обновлении снимется само. Mixin модулям нельзя —
 * вместо него {@link ClientApi#before} и {@link ClientApi#after}.
 */
public interface ClientModule {
    /** Модуль загружен: главный поток игры, игрок уже на сервере. */
    void enable(ClientApi api);

    /** Выход с сервера или новая версия: остановить свои потоки, закрыть файлы. */
    default void disable() {}

    /**
     * Сейчас придёт новая версия: что ей передать (например, открытое меню). null — нечего; если при этом открыт экран модуля, замена
     * подождёт, пока его закроют.
     */
    default String save() {
        return null;
    }

    /** Сразу после enable новой версии: то, что вернул save прежней. */
    default void restore(String state) {}
}
