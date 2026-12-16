package ink.hoka.menu;

/** Чем рисует холст: точки окна, цвета ARGB. В игре — Gui26, в проверке без игры — картинка Java. */
interface Painter {
    /** Прямоугольник с переходом цвета сверху вниз. */
    void rect(double x, double y, double w, double h, int top, int bottom);

    /** Картинка по sha; tw×th — её обычный размер на экране (w×h меняется, пока панель раскрывается). */
    void image(String sha, boolean smooth, double x, double y, double w, double h, int tw, int th, int color);

    /** Размер картинки, null — её ещё нет. */
    int[] size(String sha);

    /** Строка шрифтом игры, k — во сколько раз крупнее. */
    void text(String s, double x, double y, double k, int color);

    /** Ширина строки в точках шрифта. */
    double width(String s);
}
