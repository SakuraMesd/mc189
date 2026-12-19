package honoka.loader26;

/**
 * Окно загрузчика (перенос Window.java 1.8.9): рисуется и получает ввод через {@link ModuleScreen}.
 * Координаты мыши — в ПИКСЕЛЯХ окна игры (верх-лево); размер окна приходит в size() перед каждым вызовом.
 * Коды клавиш — как LWJGL 2 в 1.8.9 (1 Esc, 200/208 ↑↓, 28 Enter, 15 Tab…): ModuleScreen переводит их из скан-кодов SDL (26.4.1); кнопки мыши — 0 левая, 1 правая, 2 средняя.
 */
interface Win {
    void size(int w,int h);
    void draw(int mx,int my,float pt);
    void click(int mx,int my,int btn);
    void drag(int mx,int my);
    void release(int mx,int my);
    /** Колесо: d &gt; 0 — от себя (вверх), шаг ±120 как Mouse.getEventDWheel. */
    void wheel(int mx,int my,int d);
    void key(char c,int code);
    /** Окно закрыли (игрок, сервер или другое окно). */
    void close();
    /** Затемнить мир за окном (0x66060810, как Screens.draw 1.8.9). */
    default boolean dims(){return true;}
    String id();
}
