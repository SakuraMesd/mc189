package ink.hoka.edit;

import mc189.loader.Kit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Игра для снимков без игры: холмы, озеро, домик; камера стоит (docs/EDITOR.md §7). */
final class Fake extends Game {
    final Cells land = new Cells();
    static double[] cam = {0, 78, -34, 18, 32, 1.62};
    /** кнопки, которые «держат», ячейка хотбара и что поставили с начала шага */
    boolean left, right;
    int slot;
    final List<int[]> log = new ArrayList<>();
    /** где земля сменилась */
    boolean fresh = true;
    private final World toy = (x, y, z) -> {
        int v = land.get(x, y, z);
        return v < 0 ? 0 : v;
    };

    Fake(Kit kit) throws Exception {
        super(kit);
        java.lang.reflect.Field f = Kit.class.getDeclaredField("testRender");
        f.setAccessible(true);
        super.call("test", f.get(null));
        for (int x = -48; x < 48; x++) for (int z = -48; z < 64; z++) {
            int h = 58 + (int) (Noise.at("smooth", 4, x, 0, z, 26, 2) * 16);
            for (int y = 50; y <= h; y++) land.put(x, y, z, y == h && h > 62 ? 159 << 4 | 5 : y > h - 3 ? h > 62 ? 3 << 4 : 12 << 4 : 1 << 4);
            for (int y = h + 1; y <= 62; y++) land.put(x, y, z, 9 << 4);
        }
        Sel s = Sel.box(new int[] {-6, 66, 4, 2, 71, 12});
        land.addAll(Ops.fill(toy, s, Palette.of(0), 1));
        land.addAll(Ops.shell(toy, s, Palette.of(5 << 4), 1, false, 1));
        for (int y = 67; y < 69; y++) land.put(-2, y, 4, 0);
    }

    @Override
    World world() {
        return toy;
    }

    @Override
    @SuppressWarnings("unchecked")
    <T> T call(String name, Object... a) {
        switch (name) {
            case "ready", "creative" -> { return (T) Boolean.TRUE; }
            case "entity" -> { return (T) Boolean.FALSE; }
            case "pressed" -> { return (T) (Boolean) ((Boolean) a[0] ? right : left); }
            case "current" -> { return (T) (Integer) slot; }
            case "select" -> {
                slot = (Integer) a[0];
                return null;
            }
            case "swing" -> { return null; }
            case "player" -> { return (T) cam.clone(); }
            case "placed" -> { return (T) (Integer) (5 << 4); }
            case "held" -> { return (T) new int[] {5, 0}; }
            case "hotbar" -> {
                int[] r = new int[27];
                Arrays.fill(r, -1);
                int[] l = {1, 0, 64, 5, 0, 64, 45, 0, 1, 17, 1, 1, 35, 14, 1, 89, 0, 1};
                System.arraycopy(l, 0, r, 0, l.length);
                return (T) r;
            }
            case "put" -> {
                long[] l = (long[]) a[0];
                for (int i = 0; i < l.length; i += 2) log.add(new int[] {(int) (l[i] >> 40), (short) l[i], (int) (l[i] << 24 >> 40), (int) l[i + 1]});
                for (int i = 0; i < l.length; i += 2) land.put((int) (l[i] >> 40), (short) l[i], (int) (l[i] << 24 >> 40), (int) l[i + 1]);
                fresh = true;
                return null;
            }
            case "atlas", "sound", "look", "move", "fly", "flySpeed", "noclip", "bright", "slot", "pick" -> {
                if (name.equals("atlas")) return super.call("testAtlas");
                System.out.println("ИГРА " + name + " " + Arrays.deepToString(a));
                return null;
            }
            default -> { return super.call(name, a); }
        }
    }
}
