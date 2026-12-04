/** Панель / решётка — обычная панель игры (соединения на клиенте, meta 0); слой рисования берётся из списка блоков. */
public class Mc189Pane extends akd {
    /** 1 — с вырезами (решётки), 2 — полупрозрачный (стекло) */
    public int layer = 1;

    public Mc189Pane(arm m) {
        super(m, true);
    }

    public adf m() { return layer == 2 ? adf.d : adf.b; } // getBlockLayer
}
