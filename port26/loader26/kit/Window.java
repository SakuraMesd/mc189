package honoka.loader26.kit;

/**
 * Окно интерфейса (docs/UI-V1.md §1): рисуется и получает ввод через экран 26.4.1 {@link WindowScreen} (как Mc189Screen 1.8.9).
 * Координаты мыши — в пикселях окна игры (начало — верх-лево); размер окна игры приходит в {@link #size} перед
 * каждым вызовом. Масштаб интерфейса окно берёт само (Ui.scale(h)).
 */
public interface Window {
    /** Размер окна игры в пикселях (перед draw/click/…). */
    void size(int w, int h);

    void draw(int mx, int my, float pt);

    void click(int mx, int my, int btn);

    /** Мышь двигается с зажатой кнопкой (ползунок прокрутки). */
    void drag(int mx, int my);

    void release(int mx, int my);

    /** Колесо: d &gt; 0 — от себя (вверх). */
    void wheel(int mx, int my, int d);

    /** Клавиша (символ и код LWJGL). */
    void key(char c, int code);

    /** Окно закрыли (игрок, сервер или другое окно). */
    void close();

    /** Затемнить мир за окном. Редакторам, где смотрят на мир, — нет. */
    default boolean dims() {
        return true;
    }

    /** id окна ("hangar", "navigator"…). */
    String id();
}
