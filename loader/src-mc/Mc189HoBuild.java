import mc189.loader.HoBuild;

/** Проверка коллизии только своего игрока при полёте. */
public final class Mc189HoBuild {
    public static boolean noClip(pk entity, boolean original) {
        ave mc = ave.A();
        return original || (HoBuild.active && mc != null && entity == mc.h && mc.h != null && mc.h.bA.b && mc.h.bA.d);
    }
    private Mc189HoBuild() {}
}
