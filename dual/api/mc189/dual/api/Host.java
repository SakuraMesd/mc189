package mc189.dual.api;

import java.nio.ByteBuffer;

/** Единственное окно игры (GLFW). Реализация — в загрузчике LWJGL 3, отсюда видна только эта дверь. */
public interface Host {
    void create(int w, int h, String title, int samples, Sink sink);
    void poll();
    void swap();
    boolean shouldClose();
    boolean focused();
    boolean iconified();
    /** размер кадра в пикселях */
    int[] size();
    int[] pos();
    void setSize(int w, int h);
    /** экран: ширина, высота, частота */
    int[] desktop();
    int[][] modes();
    void fullscreen(boolean on, int w, int h);
    void title(String t);
    /** квадратные картинки RGBA */
    void icon(ByteBuffer[] images);
    void vsync(boolean on);
    void grab(boolean on);
    void cursorPos(double x, double y);
    double[] cursorPos();
    /** заранее, не в игровом потоке: загрузить 1.21.11 (классы и начальную подготовку) */
    void prepare21() throws Throwable;
    /** моды режима на сервере сменились (проверяет сам, в фоне): 26.3 стоит подготовить заново — prepare21 и preload */
    boolean stale();
    /** заранее, не в игровом потоке: запустить 26.3 целиком и усыпить (docs/DUAL.md «Загрузка заранее»); false — не стали */
    boolean preload() throws Throwable;
    /** игрок уже ждёт: загрузке заранее — полный ход */
    void hurry();
    /** вход в режим без заставки: 26.3 заходит на сервер в фоне, в окне — 1.8.9 */
    boolean seamless();
    /** не в игровом потоке: войти на target и дождаться мира; null — готово (дальше run21), иначе причина отказа */
    String join() throws Throwable;
    /** что сейчас делает join — словами для игрока; null — не идёт */
    String stage();
    /** игрок уже бывал в режиме: 26.3 стоит грузить заранее сразу в лобби */
    boolean visited();
    /** крутить 1.21.11 в этом же потоке и окне; возвращается, когда игрок вышел назад в 1.8.9 */
    void run21() throws Throwable;
    /** куда войти при следующем run21: сервер и пропуск (docs/DUAL.md) */
    void target(String host, int port, String ticket, String name);
    /** почему вернулись из 1.21.11: null — сам вышел или /hub, иначе текст для игрока */
    String reason();
    /** заставка поверх 1.21.11, пока она грузится и входит: рисует 1.8.9 (старый контекст), аргумент — секунды */
    void cover(Cover c);

    interface Cover {
        /** alpha — насколько закрывает кадр (1 — целиком); back — возврат в лобби, а не вход */
        void draw(float seconds, float alpha, boolean back);
    }
    void destroy();
}
