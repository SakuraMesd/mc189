package ink.hoka.edit;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.GZIPInputStream;

/** Чужая постройка → наша .mcs без игры: ToMcs data/states.txt.gz <файл> <выход.mcs> (положить в schematics/ сервера). */
public final class ToMcs {
    public static void main(String[] a) throws Exception {
        String[] game = new String[65536];
        try (InputStream i = new GZIPInputStream(Files.newInputStream(new File(a[0]).toPath()))) {
            for (String s : new String(i.readAllBytes(), StandardCharsets.UTF_8).split("\n")) game[Integer.parseInt(s.substring(0, s.indexOf(' ')))] = s.substring(s.indexOf(' ') + 1).trim();
        }
        Info.source(new Info.Source() {
            public int flags(int b) { return Info.SOLID | Info.CUBE | Info.FULL; }
            public int color(int b) { return 0; }
            public String name(int b) { return game[b]; }
        });
        Modern.Notes n = new Modern.Notes(new Modern(b -> game[b]));
        Clip c = Clip.load(Files.readAllBytes(new File(a[1]).toPath()), "", n);
        Files.write(new File(a[2]).toPath(), c.save());
        System.out.println(c.w + "×" + c.h + "×" + c.l + ", блоков " + n.blocks + ", замен " + n.all.size());
    }
}
