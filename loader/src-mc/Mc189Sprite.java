/** Кусочек атласа под текстуру предмета, добавленного на ходу (mc189.loader.LiveItems): TextureAtlasSprite 1.8.9 (bmi). */
public final class Mc189Sprite extends bmi {
    public Mc189Sprite(String name, int w, int h, int atlasW, int atlasH, int x, int y) {
        super(name);
        f = w; // ширина
        g = h;
        a(atlasW, atlasH, x, y, false); // initSprite
    }
}
