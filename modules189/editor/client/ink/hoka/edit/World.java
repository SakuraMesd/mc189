package ink.hoka.edit;

/** Откуда читать блоки: мир игры, мир с правками поверх, игрушечный мир проверки. Высота — мировая, воздух — 0. */
interface World {
    int get(int x, int y, int z);
}
