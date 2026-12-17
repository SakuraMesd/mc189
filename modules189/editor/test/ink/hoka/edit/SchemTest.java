package ink.hoka.edit;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/**
 * Приём чужих построек без игры: SchemTest data/states.txt.gz [blocks.txt] [папка с постройками…]. blocks.txt — все блоки новой версии со
 * свойствами по строке (tools/schem_blocks.py снимает их с клиента 26.3). states.txt.gz — блоки нашей игры (FakeModule, «states»).
 */
public final class SchemTest {
    static int bad;
    static final String[] GAME = new String[65536];

    static void ok(boolean v, String what) {
        if (v) return;
        if (++bad < 60) System.out.println("НЕВЕРНО: " + what);
    }

    static Modern modern() {
        return new Modern(b -> GAME[b]);
    }

    public static void main(String[] a) throws Exception {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(new File(a[0]).toPath())), StandardCharsets.UTF_8))) {
            for (String s; (s = r.readLine()) != null; ) GAME[Integer.parseInt(s.substring(0, s.indexOf(' ')))] = s.substring(s.indexOf(' ') + 1);
        }
        Info.source(new Info.Source() {
            public int flags(int b) {
                String s = GAME[b] == null ? "" : GAME[b];
                return s.matches(".*(torch|rail|flower|button|stairs|slab\\[|fence|door|pane|bars|sign|plate|lantern|chain|coral\\b|sapling|candle|bud|petals|litter|carpet|stem|roots|fan).*") ? Info.SOLID : Info.SOLID | Info.CUBE | Info.FULL;
            }
            public int color(int b) { return 0; }
            public String name(int b) { return GAME[b]; }
        });
        Modern m = modern();
        hand(m);
        if (a.length > 1) all(m, a[1]);
        for (int i = 2; i < a.length; i++) files(m, new File(a[i]));
        System.out.println(bad == 0 ? "ВСЁ ОК" : "ОШИБОК " + bad);
        System.exit(bad == 0 ? 0 : 1);
    }

    /** То, что известно наверняка. */
    static void hand(Modern m) {
        String[][] t = {
            {"minecraft:oak_stairs[facing=north,half=top,shape=straight,waterlogged=false]", "oak_stairs facing=north half=top"},
            {"minecraft:oak_slab[type=double,waterlogged=false]", "double_wooden_slab variant=oak"},
            {"minecraft:spruce_slab[type=top]", "wooden_slab variant=spruce half=top"},
            {"minecraft:smooth_stone", "double_stone_slab variant=stone seamless=true"},
            {"minecraft:deepslate_tile_stairs[facing=west,half=bottom]", "deepslate_tile_stairs facing=west half=bottom"},
            {"minecraft:deepslate_tile_slab[type=top]", "deepslate_tile_slab type=top"},
            {"minecraft:dark_oak_log[axis=z]", "log2 variant=dark_oak axis=z"},
            {"minecraft:cherry_log[axis=x]", "cherry_log axis=x"},
            {"minecraft:oak_door[facing=east,half=upper,hinge=right,open=false,powered=false]", "wooden_door half=upper hinge=right"},
            {"minecraft:cherry_door[facing=west,half=lower,hinge=left,open=true,powered=false]", "cherry_door half=lower facing=west open=true"},
            {"minecraft:lever[face=floor,facing=east,powered=true]", "lever facing=up_x powered=true"},
            {"minecraft:stone_button[face=ceiling,facing=north,powered=false]", "stone_button facing=down powered=false"},
            {"minecraft:wall_torch[facing=south]", "torch facing=south"},
            {"minecraft:soul_wall_torch[facing=west]", "soul_torch facing=west"},
            {"minecraft:lantern[hanging=true,waterlogged=false]", "lantern facing=down"},
            {"minecraft:light_gray_terracotta", "stained_hardened_clay color=silver"},
            {"minecraft:light_gray_concrete", "light_gray_concrete"},
            {"minecraft:lilac[half=upper]", "double_plant half=upper"},
            {"minecraft:lilac[half=lower]", "double_plant half=lower variant=syringa"},
            {"minecraft:water[level=0]", "water level=0"},
            {"minecraft:rail[shape=ascending_east,waterlogged=false]", "rail shape=ascending_east"},
            {"minecraft:quartz_pillar[axis=x]", "quartz_block variant=lines_x"},
            {"minecraft:waxed_oxidized_cut_copper_stairs[facing=south,half=top]", "oxidized_cut_copper_stairs facing=south half=top"},
            {"minecraft:repeater[delay=3,facing=east,locked=false,powered=true]", "powered_repeater delay=3 facing=east"},
            {"minecraft:snow[layers=5]", "snow_layer layers=5"},
            {"minecraft:vine[east=true,north=false,south=false,up=false,west=true]", "vine east=true west=true north=false"},
            {"minecraft:red_mushroom_block[down=false,east=false,north=true,south=false,up=true,west=true]", "red_mushroom_block variant=north_west"},
            {"minecraft:barrel[facing=up,open=false]", "barrel facing=up"},
            {"minecraft:oak_leaves[distance=7,persistent=true]", "leaves variant=oak decayable=false"},
            {"minecraft:oak_wood[axis=y]", "log variant=oak axis=none"},
            {"minecraft:furnace[facing=east,lit=true]", "lit_furnace facing=east"},
            {"minecraft:potted_fern", "flower_pot legacy_data=11"},
        };
        for (String[] q : t) {
            int[] r = m.of(q[0]);
            String[] w = q[1].split(" ");
            ok(r[1] == Modern.SAME, q[0] + " — замена, а блок есть");
            String g = GAME[r[0]];
            ok(g != null && Modern.name(g).equals(w[0]), q[0] + " → " + g);
            for (int i = 1; i < w.length && g != null; i++) ok(w[i].substring(w[i].indexOf('=') + 1).equals(Modern.props(g).get(w[i].substring(0, w[i].indexOf('=')))), q[0] + " → " + g + ", нужно " + w[i]);
        }
        ok(m.of("minecraft:air")[0] == 0 && m.of("minecraft:structure_void")[0] == -1, "воздух и пустота");
        // блоки модов: похожее по имени и той же формы
        for (String s : new String[] {"create:polished_cut_andesite_stairs[facing=north,half=bottom]", "quark:blue_nether_bricks", "biomesoplenty:redwood_planks", "minecraft:future_thing", "mod:maple_fence_gate[facing=east]"}) {
            int[] r = m.of(s);
            System.out.println("  незнакомый " + s + " → " + GAME[r[0]]);
            ok(r[1] == Modern.GUESS && r[0] > 15, s);
        }
        // выбор человека важнее и поворачивается как исходный
        int b = m.of("minecraft:oak_stairs[facing=east,half=bottom]")[0];
        m.own.put("stone_stairs", b);
        int[] r = m.of("minecraft:stone_stairs[facing=south,half=top]");
        ok(GAME[r[0]].startsWith("minecraft:oak_stairs[facing=south,half=top"), "выбор человека: " + GAME[r[0]]);
        m.own.clear();
        ok(Modern.legacy(251, 8).equals("light_gray_concrete") && Modern.legacy(203, 7).equals("purpur_stairs[facing=north,half=top]"), "номера 1.12");
    }

    /** Каждый вид каждого блока новой версии: во что превращается и не потерялись ли свойства. */
    static void all(Modern m, String file) throws Exception {
        Map<String, String> near = new TreeMap<>();
        int same = 0, n = 0;
        for (String s : Files.readAllLines(new File(file).toPath())) {
            if (s.isEmpty()) continue;
            n++;
            int[] r = m.of(s);
            if (r[0] == 0) {
                near.put(Modern.name(s), "воздух");
                continue;
            }
            if (r[0] < 0) continue;
            String g = GAME[r[0]];
            ok(g != null, s + " → блока " + r[0] + " нет");
            ok(r[1] != Modern.GUESS, s + " — имя незнакомо, взяли " + g);
            if (r[1] == Modern.NEAR) near.put(Modern.name(s), Modern.name(g));
            else same++;
            // общие свойства должны совпасть; что 1.8.9 хранит в другой половинке или считает сама — не в счёт
            Map<String, String> p = Modern.props(s), q = Modern.props(g);
            boolean upper = "upper".equals(p.get("half"));
            for (String k : new String[] {"facing", "half", "axis", "type", "shape", "rotation", "open", "layers", "level", "bites", "delay", "mode", "part", "extended", "power", "eye"}) {
                if (!p.containsKey(k) || !q.containsKey(k) || k.equals("shape") && !g.contains("rail")) continue;
                if (s.contains("attached_")) continue; // куда тянется стебель, игра 1.8.9 решает по соседней тыкве
                if (upper && (k.equals("facing") || k.equals("open")) || k.equals("type") && !g.contains("_slab[type")) continue;
                if (s.contains("_button") || s.contains("lever") || r[1] == Modern.NEAR && (g.contains("skull") || g.contains("rod")) || k.equals("level") && g.contains("cauldron")) continue;
                if (k.equals("axis") && g.contains("axis=none")) continue;
                ok(p.get(k).equals(q.get(k)), s + " → " + g);
            }
        }
        Map<String, List<String>> by = new TreeMap<>();
        near.forEach((k, v) -> by.computeIfAbsent(v, q -> new ArrayList<>()).add(k));
        System.out.println("видов новой версии " + n + ", таких же " + same + "; похожим заменены блоки (" + near.size() + "):");
        by.forEach((k, v) -> System.out.println("  " + k + " ← " + String.join(" ", v)));
    }

    static void files(Modern m, File d) throws Exception {
        File[] l = d.isDirectory() ? d.listFiles() : new File[] {d};
        Map<String, Integer> no = new HashMap<>();
        int n = 0, empty = 0;
        long blocks = 0, t = System.nanoTime();
        for (File f : l) {
            if (!f.isFile() || !Schem.fits(f.getName())) continue;
            Modern.Notes q = new Modern.Notes(m);
            try {
                Clip c = Clip.load(Files.readAllBytes(f.toPath()), f.getName(), q);
                n++;
                int k = 0;
                for (char v : c.d) if (v != Cells.NONE && v != 0) {
                    k++;
                    if (GAME[v] == null) ok(false, f.getName() + ": блока " + (int) v + " нет");
                }
                ok(k == q.blocks, f.getName() + ": поставлено " + k + ", а посчитано " + q.blocks);
                blocks += k;
                for (Modern.Notes.One o : q.all.values()) no.merge((o.how == Modern.GUESS ? "НЕЗНАКОМ " : "") + o.name + "→" + (o.b <= 0 ? "пусто" : Modern.name(GAME[o.b])), o.n, Integer::sum);
                if (c.d.length < 20) for (int i = 0; i < c.d.length; i++) System.out.println("    " + i % c.w + " " + i / c.w / c.l + " " + i / c.w % c.l + ": " + (c.d[i] == Cells.NONE ? "—" : c.d[i] == 0 ? "воздух" : GAME[c.d[i]]));
                if (l.length < 12) System.out.println("  " + f.getName() + ": " + c.w + "×" + c.h + "×" + c.l + ", блоков " + k + ", замен " + q.all.size());
            } catch (java.io.IOException e) {
                if (e.getMessage().contains("пустая")) empty++;
                else ok(false, f.getName() + ": " + e);
            }
        }
        System.out.println(d.getName() + ": построек " + n + " (пустых " + empty + "), блоков " + blocks + ", " + (System.nanoTime() - t) / 1_000_000 + " мс; замены: " + no);
    }
}
