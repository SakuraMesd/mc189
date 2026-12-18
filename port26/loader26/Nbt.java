package honoka.loader26;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Чтение NBT: составной тег — Map, список — List, числа и массивы — как есть. */
final class Nbt {
    /** столько элементов и вложений в постройке не бывает — файл испорчен или сделан, чтобы подвесить игру */
    private static final int MOST = 32_000_000, DEEP = 128;

    private final DataInputStream in;
    private long left = 96_000_000L;

    private Nbt(DataInputStream in) {
        this.in = in;
    }

    static boolean gzip(byte[] f) {
        return f.length > 2 && (f[0] & 255) == 0x1F && (f[1] & 255) == 0x8B;
    }

    static Map<String, Object> read(byte[] f) throws IOException {
        java.io.InputStream i = new ByteArrayInputStream(f);
        try(var stream=new DataInputStream(gzip(f) ? new java.io.BufferedInputStream(new GZIPInputStream(i,65536),65536) : i)){
            var root=read(stream);
            if(stream.read()!=-1)throw new IOException("Лишние данные после NBT");
            return root;
        }
    }

    static Map<String, Object> read(DataInputStream in) throws IOException {
        if (in.readByte() != 10) throw new IOException("это не постройка Minecraft");
        in.readUTF();
        return new Nbt(in).map(0);
    }

    private Map<String, Object> map(int deep) throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int t; (t = in.readByte()) != 0; ) {
            String key=in.readUTF();
            if ((left-=96+2L*key.length())<0) throw new IOException("NBT too large");
            if(m.containsKey(key))throw new IOException("Повторное поле NBT");
            m.put(key,value(t,deep+1));
        }
        return m;
    }

    private int size(int each) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > MOST || (left -= (long) n * each) < 0) throw new IOException("слишком большой файл");
        return n;
    }

    private Object value(int t, int deep) throws IOException {
        if (deep > DEEP) throw new IOException("файл испорчен: слишком глубоко");
        switch (t) {
            case 1: return in.readByte();
            case 2: return in.readShort();
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: return in.readFloat();
            case 6: return in.readDouble();
            case 7: {
                byte[] b = new byte[size(1)];
                in.readFully(b);
                return b;
            }
            case 8: { String text=in.readUTF(); if((left-=2L*text.length())<0)throw new IOException("NBT too large"); return text; }
            case 9: {
                int e = in.readByte(), n = size(16);
                List<Object> l = new ArrayList<>(Math.min(n, 4096));
                for (int i = 0; i < n && e != 0; i++) l.add(value(e, deep + 1));
                return l;
            }
            case 10: return map(deep);
            case 11: {
                int[] a = new int[size(4)];
                for (int i = 0; i < a.length; i++) a[i] = in.readInt();
                return a;
            }
            case 12: {
                long[] a = new long[size(8)];
                for (int i = 0; i < a.length; i++) a[i] = in.readLong();
                return a;
            }
            default: throw new IOException("файл испорчен: тег " + t);
        }
    }

    // ---------- достать без приведений ----------

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        return o instanceof Map ? (Map<String, Object>) o : Map.of();
    }

    static List<?> list(Object o) {
        return o instanceof List ? (List<?>) o : List.of();
    }

    static int num(Object o, int def) {
        return o instanceof Number ? ((Number) o).intValue() : def;
    }
}
