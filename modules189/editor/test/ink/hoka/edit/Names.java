package ink.hoka.edit;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.GZIPInputStream;

/** Имена блоков новой версии (по строке) → номера наших: Names data/states.txt.gz <вход> <выход>: «номер точность наше имя». Для tools/cham_map.py. */
public final class Names {
    public static void main(String[] a) throws Exception {
        String[] game = new String[65536];
        try (GZIPInputStream i = new GZIPInputStream(Files.newInputStream(new File(a[0]).toPath()))) {
            for (String s : new String(i.readAllBytes(), StandardCharsets.UTF_8).split("\n")) game[Integer.parseInt(s.substring(0, s.indexOf(' ')))] = s.substring(s.indexOf(' ') + 1).trim();
        }
        Info.source(new Info.Source() {
            public int flags(int b) { return Info.SOLID | Info.CUBE | Info.FULL; }
            public int color(int b) { return 0; }
            public String name(int b) { return game[b]; }
        });
        Modern m = new Modern(b -> game[b]);
        StringBuilder o = new StringBuilder();
        for (String s : Files.readAllLines(new File(a[1]).toPath())) {
            int[] r = m.of(s);
            o.append(Math.max(0, r[0])).append(' ').append(r[1]).append(' ').append(r[0] > 0 ? game[r[0]] : "air").append('\n');
        }
        Files.writeString(new File(a[2]).toPath(), o.toString());
    }
}
