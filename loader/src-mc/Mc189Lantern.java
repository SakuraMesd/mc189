/** Фонарь: стоит (facing up, meta 1) или висит (facing down, meta 0 — клик по нижней грани блока). Остальные направления не бывают. */
public class Mc189Lantern extends Mc189Dir {
    public Mc189Lantern(arm m) {
        super(m);
    }

    protected cq place(cq face, pr placer) { return face == cq.a ? cq.a : cq.b; }
}
