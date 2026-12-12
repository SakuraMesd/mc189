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
    /** крутить 1.21.11 в этом же потоке и окне; возвращается, когда игрок вышел назад в 1.8.9 */
    void run21() throws Throwable;
    void destroy();
}
