/** Веер коралла: на полу (meta 1 вверх) или на стене (2..5 — в какую сторону смотрит веер). Сквозь него проходят. */
public class Mc189Fan extends Mc189Dir {
    public Mc189Fan(arm m) {
        super(m);
        noCollide = true;
    }

    protected cq place(cq face, pr placer) { return face == cq.a ? cq.b : face; }
}
