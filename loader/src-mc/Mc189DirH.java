/** Блок лицом к игроку по сторонам света (станок каменщика, листок): те же meta, что у Mc189Dir (2 север, 3 юг, 4 запад, 5 восток). */
public class Mc189DirH extends Mc189Dir {
    public Mc189DirH(arm m) {
        super(m);
    }

    protected cq place(cq face, pr placer) { return placer.aP().d(); }
}
