/**
 * ItemMeshDefinition (bfp) своих предметов: модель по id предмета, а не по damage — у инструментов damage = потраченная
 * прочность, и по (id, damage) игра модели не найдёт. a(zx) getModelLocation.
 */
public class Mc189ItemMesh implements bfp {
    final bov[] locs = new bov[Mc189Item.COUNT];

    public Mc189ItemMesh() {
        for (int i = 0; i < locs.length; i++) locs[i] = new bov("minecraft:mc189_item_" + (Mc189Item.FIRST + i), "inventory");
    }

    public bov loc(int id) {
        return locs[id - Mc189Item.FIRST];
    }

    public bov a(zx stack) {
        zw it = stack == null ? null : stack.b();
        int id = it instanceof Mc189Item ? ((Mc189Item) it).id : Mc189Item.FIRST;
        return locs[Math.max(0, Math.min(locs.length - 1, id - Mc189Item.FIRST))];
    }
}
