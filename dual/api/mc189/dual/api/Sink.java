package mc189.dual.api;

/** Что окно сообщает игре 1.8.9 (всё в одном игровом потоке, внутри Host.poll). */
public interface Sink {
    void key(int glfwKey, int action);
    void character(int codepoint);
    void button(int button, boolean down);
    void cursor(double x, double y);
    void scroll(double dy);
    void inside(boolean in);
}
