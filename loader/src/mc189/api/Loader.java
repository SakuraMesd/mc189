package mc189.api;

import java.util.Collections;
import java.util.List;

/** Что загрузчик сообщает модам. */
public final class Loader {
    public static final String VERSION = "0.1.0";
    static List<ModInfo> mods = Collections.emptyList();

    public static List<ModInfo> mods() { return mods; }

    public static boolean isLoaded(String id) {
        for (ModInfo m : mods) if (m.id != null && m.id.equals(id)) return true;
        return false;
    }

    /** Только для загрузчика. */
    public static void setMods(List<ModInfo> list) { mods = Collections.unmodifiableList(list); }

    private Loader() {}
}
