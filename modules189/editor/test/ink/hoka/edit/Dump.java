package ink.hoka.edit;

import java.nio.file.Files;
import java.nio.file.Path;

/** Правка и постройка, как их шлёт клиент, — файлами для бота (MC189_BOT_DIR, mc189-bot … --editor). */
public final class Dump {
    public static void main(String[] a) throws Exception {
        Cells c = new Cells();
        for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) c.put(2960 + x, 160 + y, -16 + z, 35 << 4 | x);
        c.put(2976, 160, -1, 17 << 4 | 5);
        c.put(2991, 175, -16, 20 << 4);
        c.put(2976, 176, 0, 1 << 4);
        Files.write(Path.of(a[0], "edit.bin"), Editor.encode(c, "Из клиента", 0));
        Files.write(Path.of(a[0], "clip.mcs"), Clip.of(c).save());
    }
}
