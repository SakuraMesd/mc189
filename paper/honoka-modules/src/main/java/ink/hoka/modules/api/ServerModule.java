package ink.hoka.modules.api;

/** Серверная часть модуля режима на 26.3 (docs/MODULES26.md). Всё регистрировать через {@link ServerApi} — при выгрузке снимется само. */
public interface ServerModule {
    void enable(ServerApi api) throws Exception;

    default void disable() throws Exception {}

    /** Сейчас придёт новая версия: что ей передать. null — нечего. */
    default String save() throws Exception {
        return null;
    }

    /** Сразу после enable новой версии: то, что вернул save прежней. */
    default void restore(String state) throws Exception {}
}
