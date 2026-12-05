package mc189.loader;

/**
 * Окно, которое описывает сервер (MC189|Ui SHOW, docs/UI-V1.md §2): выбор строки → SELECT, кнопка/вкладка → BUTTON
 * (вкладка — id "tab:&lt;id&gt;"), закрытие игроком → CLOSED. Кнопка "close" закрывает окно без запроса к серверу.
 */
final class ServerWindow extends ListWindow {
    /** Закрыто сервером (CLOSE) — CLOSED не слать. */
    boolean silent;

    ServerWindow(UiModel m) {
        setModel(m);
    }

    @Override
    public String id() {
        return m.id;
    }

    @Override
    void onSelect(String key) {
        Screens.send(Screens.C_SELECT, m.id, key);
    }

    @Override
    void onButton(String id, String key) {
        Screens.send(Screens.C_BUTTON, m.id, id, key);
    }

    @Override
    void onTab(String id) {
        Screens.send(Screens.C_BUTTON, m.id, "tab:" + id, selKey == null ? "" : selKey);
    }

    /** H закрывает ангар, K — навыки (той же клавишей, что открыла). */
    @Override
    boolean extraKey(char c, int code) {
        if (code == 35 && m.id.equals("hangar") || code == 37 && m.id.equals("skills")) { // H, K
            requestClose();
            return true;
        }
        return false;
    }

    @Override
    public void close() {
        if (!silent) Screens.send(Screens.C_CLOSED, m.id);
    }
}
