package honoka.loader26.mods.stands;

import honoka.loader26.kit.Kit;

/** Значки голов (Game 1.8.9 через HokaStand) — в 26 головой игрока с картинкой скина, Kit.heads. */
final class Game {
    private final Kit kit;

    Game(Kit kit) {
        this.kit = kit;
    }

    /** Значки голов; масштаб окна — как у kit.drawItems. */
    void heads(String[] hashes, double[] xy, double size) {
        if (hashes.length > 0) kit.heads(hashes, xy, size);
    }

    void close() {}
}
