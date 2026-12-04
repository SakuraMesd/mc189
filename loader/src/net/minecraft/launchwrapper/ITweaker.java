package net.minecraft.launchwrapper;

import java.io.File;
import java.util.List;

/** Совместимо с LaunchWrapper: так подключается OptiFine (optifine.OptiFineTweaker). */
public interface ITweaker {
    void acceptOptions(List<String> args, File gameDir, File assetsDir, String profile);
    void injectIntoClassLoader(LaunchClassLoader classLoader);
    String getLaunchTarget();
    String[] getLaunchArguments();
}
