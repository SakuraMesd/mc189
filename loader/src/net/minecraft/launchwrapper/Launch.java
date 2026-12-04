package net.minecraft.launchwrapper;

import java.io.File;
import java.util.Map;

/** Статические поля как у LaunchWrapper — их читают твикеры. Запуск — через mc189.loader.Main. */
public class Launch {
    public static File minecraftHome;
    public static File assetsDir;
    public static Map<String, Object> blackboard;
    public static LaunchClassLoader classLoader;

    public static void main(String[] args) throws Throwable {
        mc189.loader.Main.main(args);
    }
}
