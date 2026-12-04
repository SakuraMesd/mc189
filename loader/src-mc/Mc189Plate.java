/** Нажимная плита — обычная плита игры (BlockPressurePlate). meta: 0 — поднята, 1 — нажата; сервер ставит всегда 0 (без редстоуна). */
public class Mc189Plate extends ait {
    public Mc189Plate(arm m) {
        super(m, sens());
    }

    /** Чувствительность «всё» (первое значение): имя вложенного класса ait$a в исходнике не написать — поле ait.a его затеняет. */
    @SuppressWarnings("unchecked")
    static <T> T sens() {
        try {
            return (T) Class.forName("ait$a").getEnumConstants()[0];
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
