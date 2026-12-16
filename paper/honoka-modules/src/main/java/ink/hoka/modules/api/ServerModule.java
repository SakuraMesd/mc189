package ink.hoka.modules.api;

/** Серверная часть модуля режима на 26.3 (docs/MODULES26.md). Всё регистрировать через {@link ServerApi} — при выгрузке снимется само. */
public interface ServerModule {
    void enable(ServerApi api) throws Exception;

    default void disable() throws Exception {}
}
