/**
 * Калитка — обычная калитка игры. meta: низ 2 бита — поворот (0 юг, 1 запад, 2 север, 3 восток — куда смотрел игрок),
 * бит 4 — открыта, бит 8 — запитана. Открывает правый клик: клиент у себя, сервер — переключает бит 4.
 */
public class Mc189Gate extends agu {
    public Mc189Gate() {
        super(wood()); // порода дерева нужна только цвету на карте
    }

    /** Первая порода (дуб): имя вложенного класса aio$a в исходнике не написать — поле aio.a его затеняет. */
    @SuppressWarnings("unchecked")
    static <T> T wood() {
        try {
            return (T) Class.forName("aio$a").getEnumConstants()[0];
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
