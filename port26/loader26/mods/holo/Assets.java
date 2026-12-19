package honoka.loader26.mods.holo;

import java.io.File;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/**
 * Ресурсы голограмм по SHA-256 (Assets 1.8.9). Канала докачки ядра (MC189|AssetC) в загрузчике 26 нет, поэтому берём
 * из кэша <игра>/mc189/assets/<sha>, если там есть; иначе — нет (картинка слоя рисуется местом под картинку).
 */
final class Assets {
    private static final Map<String, byte[]> ready = new HashMap<>();

    static byte[] get(String sha) {
        if (sha == null || !sha.matches("[0-9a-f]{64}")) return null;
        if (ready.containsKey(sha)) return ready.get(sha);
        byte[] d = null;
        try {
            File f = new File(net.minecraft.client.Minecraft.getInstance().gameDirectory, "mc189/assets/" + sha);
            if (f.isFile()) {
                byte[] b = Files.readAllBytes(f.toPath());
                if (HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)).equals(sha)) d = b;
            }
        } catch (Throwable ignored) {
        }
        ready.put(sha, d);
        return d;
    }

    /** Открыть папку в системе (Sys.openURL 1.8.9) — через SDL3 игры. */
    static void open(File dir) {
        try {
            Class.forName("org.lwjgl.sdl.SDLMisc").getMethod("SDL_OpenURL", CharSequence.class).invoke(null, dir.toURI().toString());
        } catch (Exception | Error e) {
            System.err.println("[holograms] папка: " + e);
        }
    }

    private Assets() {}
}
