package ink.hoka.edit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;

/**
 * Блок новой версии Minecraft → наш: тот же блок 1.8.9, свой блок проекта или, если такого нет, самый похожий (docs/EDITOR.md §8).
 * Поворот не записан числами: у игры спрашиваются имена и свойства всех блоков (HokaEdit.states), и выбирается вид, у которого совпало больше
 * свойств. Поэтому новый блок в loader/res/mc189_blocks.txt подхватится сам; строка здесь нужна, только когда имя другое или замена неточная.
 */
final class Modern {
    /** так же; похоже (такого блока нет); имя незнакомо */
    static final int SAME = 0, NEAR = 1, GUESS = 2;

    private static final String COLORS = "white orange magenta light_blue yellow lime pink gray light_gray cyan purple blue brown green red black";
    private static final String WOODS = "oak spruce birch jungle acacia dark_oak", FOUR = "oak spruce birch jungle", TWO = "acacia dark_oak";

    /**
     * Имя новой версии = имя 1.8.9 (или своё) и свойства; «~» — блок не тот же, а похожий. Свойства самого блока добавляются сами.
     * {c} — 16 цветов ({o} — тот же цвет, как звался в 1.8.9), {w} — шесть пород 1.8.9, {f} — первые четыре, {t} — остальные две.
     */
    private static final String RULES = """
        stone=stone[variant=stone];granite=stone[variant=granite];polished_granite=stone[variant=smooth_granite]
        diorite=stone[variant=diorite];polished_diorite=stone[variant=smooth_diorite]
        andesite=stone[variant=andesite];polished_andesite=stone[variant=smooth_andesite]
        grass_block=grass;dirt=dirt[variant=dirt];coarse_dirt=dirt[variant=coarse_dirt];podzol=dirt[variant=podzol]
        {w}_planks=planks[variant={w}];{w}_sapling=sapling[type={w}]
        {f}_log=log[variant={f}];{t}_log=log2[variant={t}];{f}_wood=log[variant={f},axis=none];{t}_wood=log2[variant={t},axis=none]
        {f}_leaves=leaves[variant={f},decayable=false,check_decay=false];{t}_leaves=leaves2[variant={t},decayable=false,check_decay=false]
        sand=sand[variant=sand];red_sand=sand[variant=red_sand];sponge=sponge[wet=false];wet_sponge=sponge[wet=true]
        sandstone=sandstone[type=sandstone];chiseled_sandstone=sandstone[type=chiseled_sandstone];cut_sandstone=sandstone[type=smooth_sandstone]
        red_sandstone=red_sandstone[type=red_sandstone];chiseled_red_sandstone=red_sandstone[type=chiseled_red_sandstone]
        cut_red_sandstone=red_sandstone[type=smooth_red_sandstone]
        smooth_sandstone=~sandstone[type=smooth_sandstone];smooth_red_sandstone=~red_sandstone[type=smooth_red_sandstone]
        note_block=noteblock;powered_rail=golden_rail;cobweb=web;dead_bush=deadbush;lily_pad=waterlily
        grass=tallgrass[type=tall_grass];short_grass=tallgrass[type=tall_grass];fern=tallgrass[type=fern]
        dandelion=yellow_flower;poppy=red_flower[type=poppy];blue_orchid=red_flower[type=blue_orchid];allium=red_flower[type=allium]
        azure_bluet=red_flower[type=houstonia];red_tulip=red_flower[type=red_tulip];orange_tulip=red_flower[type=orange_tulip]
        white_tulip=red_flower[type=white_tulip];pink_tulip=red_flower[type=pink_tulip];oxeye_daisy=red_flower[type=oxeye_daisy]
        tall_grass=double_plant[variant=double_grass];large_fern=double_plant[variant=double_fern];sunflower=double_plant[variant=sunflower]
        lilac=double_plant[variant=syringa];rose_bush=double_plant[variant=double_rose];peony=double_plant[variant=paeonia]
        bricks=brick_block;nether_bricks=nether_brick;nether_quartz_ore=quartz_ore;slime_block=slime;snow=snow_layer;snow_block=snow
        stone_bricks=stonebrick[variant=stonebrick];mossy_stone_bricks=stonebrick[variant=mossy_stonebrick]
        cracked_stone_bricks=stonebrick[variant=cracked_stonebrick];chiseled_stone_bricks=stonebrick[variant=chiseled_stonebrick]
        infested_stone=stone[variant=stone];infested_cobblestone=cobblestone;infested_deepslate=deepslate
        infested_stone_bricks=stonebrick[variant=stonebrick];infested_mossy_stone_bricks=stonebrick[variant=mossy_stonebrick]
        infested_cracked_stone_bricks=stonebrick[variant=cracked_stonebrick];infested_chiseled_stone_bricks=stonebrick[variant=chiseled_stonebrick]
        prismarine=prismarine[variant=prismarine];prismarine_bricks=prismarine[variant=prismarine_bricks]
        dark_prismarine=prismarine[variant=dark_prismarine]
        quartz_block=quartz_block[variant=default];chiseled_quartz_block=quartz_block[variant=chiseled]
        terracotta=hardened_clay;{c}_terracotta=stained_hardened_clay[color={o}];{c}_wool=wool[color={o}];{c}_carpet=carpet[color={o}]
        {c}_stained_glass=stained_glass[color={o}];{c}_stained_glass_pane=stained_glass_pane[color={o}]
        smooth_stone=double_stone_slab[variant=stone,seamless=true]
        cobblestone_stairs=stone_stairs;stone_stairs=~andesite_stairs
        cobblestone_wall=cobblestone_wall[variant=cobblestone];mossy_cobblestone_wall=cobblestone_wall[variant=mossy_cobblestone]
        oak_fence=fence;oak_fence_gate=fence_gate;oak_door=wooden_door;oak_trapdoor=trapdoor;oak_button=wooden_button
        oak_pressure_plate=wooden_pressure_plate;oak_sign=standing_sign;oak_wall_sign=wall_sign;sign=standing_sign
        torch=torch[facing=up];wall_torch=torch;soul_torch=soul_torch[facing=up];soul_wall_torch=soul_torch
        copper_torch=copper_torch[facing=up];copper_wall_torch=copper_torch;redstone_wall_torch=redstone_torch
        spawner=mob_spawner;sugar_cane=reeds;melon=melon_block;jack_o_lantern=lit_pumpkin;carved_pumpkin=pumpkin
        attached_melon_stem=melon_stem[age=7];attached_pumpkin_stem=pumpkin_stem[age=7];melon_stem=melon_stem[facing=up];pumpkin_stem=pumpkin_stem[facing=up]
        water_cauldron=cauldron;lava_cauldron=~cauldron[level=3];powder_snow_cauldron=~cauldron[level=3];nether_portal=portal
        anvil=anvil[damage=0];chipped_anvil=anvil[damage=1];damaged_anvil=anvil[damage=2];hay_block=hay_block
        chain_command_block=command_block;repeating_command_block=command_block;moving_piston=air;structure_void=void;light=air
        cave_air=air;void_air=air;red_bed=bed;{c}_bed=~{c}_wool_slab[type=bottom];straw_bed=~bed;cake=cake
        seagrass=~water[level=0];tall_seagrass=~water[level=0];bubble_column=~water[level=0]
        chain=iron_chain;grass_path=dirt_path;red_nether_brick=red_nether_bricks;kelp_plant=kelp
        {c}_candle_cake=~cake[bites=0];candle_cake=~cake[bites=0]
        white_shulker_box=~white_concrete;{c}_shulker_box=~{c}_concrete;shulker_box=~purpur_block
        {c}_banner=~stained_glass_pane[color={o}];white_wall_banner=~pale_oak_trapdoor[open=true,half=bottom]
        light_gray_wall_banner=~pale_oak_trapdoor[open=true,half=bottom];yellow_wall_banner=~bamboo_trapdoor[open=true,half=bottom]
        gray_wall_banner=~dark_oak_trapdoor[open=true,half=bottom];black_wall_banner=~dark_oak_trapdoor[open=true,half=bottom]
        brown_wall_banner=~spruce_trapdoor[open=true,half=bottom];orange_wall_banner=~acacia_trapdoor[open=true,half=bottom]
        pink_wall_banner=~cherry_trapdoor[open=true,half=bottom];red_wall_banner=~mangrove_trapdoor[open=true,half=bottom]
        purple_wall_banner=~crimson_trapdoor[open=true,half=bottom];magenta_wall_banner=~crimson_trapdoor[open=true,half=bottom]
        blue_wall_banner=~warped_trapdoor[open=true,half=bottom];light_blue_wall_banner=~warped_trapdoor[open=true,half=bottom]
        cyan_wall_banner=~warped_trapdoor[open=true,half=bottom];green_wall_banner=~warped_trapdoor[open=true,half=bottom];lime_wall_banner=~warped_trapdoor[open=true,half=bottom]
        skeleton_skull=skull[facing=up];skeleton_wall_skull=skull
        wither_skeleton_skull=~skull[facing=up];wither_skeleton_wall_skull=~skull;player_head=~skull[facing=up];player_wall_head=~skull
        zombie_head=~skull[facing=up];zombie_wall_head=~skull;creeper_head=~skull[facing=up];creeper_wall_head=~skull
        piglin_head=~skull[facing=up];piglin_wall_head=~skull;dragon_head=~skull[facing=up];dragon_wall_head=~skull
        potted_poppy=flower_pot[legacy_data=1];potted_dandelion=flower_pot[legacy_data=2];potted_oak_sapling=flower_pot[legacy_data=3]
        potted_spruce_sapling=flower_pot[legacy_data=4];potted_birch_sapling=flower_pot[legacy_data=5];potted_jungle_sapling=flower_pot[legacy_data=6]
        potted_red_mushroom=flower_pot[legacy_data=7];potted_brown_mushroom=flower_pot[legacy_data=8];potted_cactus=flower_pot[legacy_data=9]
        potted_dead_bush=flower_pot[legacy_data=10];potted_fern=flower_pot[legacy_data=11];potted_acacia_sapling=flower_pot[legacy_data=12]
        potted_dark_oak_sapling=flower_pot[legacy_data=13];flower_pot=flower_pot[legacy_data=0]
        bell=~gold_block;conduit=~lantern[facing=down];decorated_pot=~hardened_clay;crafter=~dispenser;heavy_core=~lodestone;reinforced_deepslate=~chiseled_deepslate
        powder_snow=~snow;trial_spawner=~mob_spawner;vault=~mob_spawner;end_gateway=~end_portal;chorus_plant=~purpur_block
        big_dripleaf_stem=~bamboo;small_dripleaf=~tallgrass[type=fern];shelf_mushroom=~brown_mushroom;frosted_ice=ice
        structure_block=air;jigsaw=air;test_block=air;test_instance_block=air;item_frame=air;glow_item_frame=air
        copper_golem_statue=~lightning_rod[facing=up];exposed_copper_golem_statue=~exposed_lightning_rod[facing=up]
        weathered_copper_golem_statue=~weathered_lightning_rod[facing=up];oxidized_copper_golem_statue=~oxidized_lightning_rod[facing=up]
        """;

    /** полублок = имя 1.8.9, вид; двойной — то же с double_ (у дерева — своё) */
    private static final String SLABS = """
        smooth_stone=stone_slab,stone;stone=stone_slab,stone;sandstone=stone_slab,sandstone;petrified_oak=stone_slab,wood_old
        cobblestone=stone_slab,cobblestone;brick=stone_slab,brick;stone_brick=stone_slab,stone_brick;nether_brick=stone_slab,nether_brick
        quartz=stone_slab,quartz;red_sandstone=stone_slab2,red_sandstone;{w}=wooden_slab,{w}
        """;

    private static final class Rule {
        final String name;
        final Map<String, String> props;
        final boolean near;

        Rule(String name, Map<String, String> props, boolean near) {
            this.name = name;
            this.props = props;
            this.near = near;
        }
    }

    private final Map<String, Rule> rules = new HashMap<>();
    private final Map<String, String[]> slabs = new HashMap<>();
    /** имя блока игры → его виды: номер и свойства */
    private final Map<String, Map<Integer, Map<String, String>>> game = new LinkedHashMap<>();
    private final Map<String, int[]> done = new HashMap<>();
    /** что выбрал человек вместо нашей замены: имя новой версии → блок; −1 — не ставить */
    final Map<String, Integer> own = new HashMap<>();

    Modern(IntFunction<String> states) {
        for (int b = 16; b < 65536; b++) {
            String s = states.apply(b);
            if (s == null) continue;
            game.computeIfAbsent(name(s), k -> new LinkedHashMap<>()).put(b, props(s));
        }
        each(RULES, (k, v) -> {
            boolean near = v.startsWith("~");
            if (near) v = v.substring(1);
            rules.putIfAbsent(k, new Rule(name(v), props(v), near));
        });
        each(SLABS, (k, v) -> slabs.put(k, v.split(",")));
    }

    private interface Line {
        void at(String k, String v);
    }

    private static void each(String t, Line f) {
        for (String r : t.split("[;\\n]")) {
            r = r.trim();
            int i = r.indexOf('=');
            if (i < 0) continue;
            String k = r.substring(0, i), v = r.substring(i + 1);
            String[] sets = {"{c}", COLORS, "{w}", WOODS, "{f}", FOUR, "{t}", TWO};
            boolean many = false;
            for (int q = 0; q < sets.length; q += 2) {
                if (!k.contains(sets[q])) continue;
                many = true;
                for (String w : sets[q + 1].split(" ")) f.at(k.replace(sets[q], w), v.replace(sets[q], w).replace("{o}", w.equals("light_gray") ? "silver" : w));
            }
            if (!many) f.at(k, v);
        }
    }

    static String name(String s) {
        int i = s.indexOf('[');
        if (i >= 0) s = s.substring(0, i);
        return s.startsWith("minecraft:") ? s.substring(10) : s;
    }

    static Map<String, String> props(String s) {
        Map<String, String> m = new HashMap<>();
        int i = s.indexOf('['), j = s.lastIndexOf(']');
        if (i < 0 || j < i) return m;
        for (String p : s.substring(i + 1, j).split(",")) {
            int e = p.indexOf('=');
            if (e > 0) m.put(p.substring(0, e).trim(), p.substring(e + 1).trim());
        }
        return m;
    }

    /** Блок из файла → {наш блок (−1 — оставить пустым), насколько точно}. */
    int[] of(String state) {
        if (state == null) return new int[] {0, SAME};
        Integer mine = own.get(name(state));
        if (mine != null) return new int[] {mine < 0 ? 0 : turned(mine, props(state)), SAME};
        return done.computeIfAbsent(state, s -> find(name(s), props(s)));
    }

    void changed() {
        done.clear();
    }

    private int[] find(String n, Map<String, String> p) {
        if (n.equals("air")) return new int[] {0, SAME};
        if (n.equals("structure_void")) return new int[] {-1, SAME};
        if (n.startsWith("waxed_")) n = n.substring(6); // воск на вид не влияет
        if (n.equals("wood") || n.equals("log") || n.isEmpty()) return new int[] {0, GUESS};
        int[] r = exact(n, p);
        return r != null ? r : guess(n, p);
    }

    private int[] exact(String n, Map<String, String> p) {
        Map<String, String> q = old(n, p);
        if (n.endsWith("_slab")) {
            String[] s = slabs.get(n.substring(0, n.length() - 5));
            if (s != null) {
                boolean two = "double".equals(p.get("type")), wood = s[0].equals("wooden_slab");
                q.put("variant", s[1]);
                q.put("seamless", "false");
                q.put("half", String.valueOf(p.get("type")));
                return pick(two ? "double_" + s[0] : s[0], q, n.equals("stone_slab") ? NEAR : SAME);
            }
        }
        if (n.equals("quartz_pillar")) {
            q.put("variant", "lines_" + p.getOrDefault("axis", "y"));
            return pick("quartz_block", q, SAME);
        }
        if (n.endsWith("_mushroom_block") || n.equals("mushroom_stem")) {
            q.put("variant", cap(n, p));
            return pick(n.equals("mushroom_stem") ? "brown_mushroom_block" : n, q, SAME);
        }
        if (n.endsWith("_coral_wall_fan")) return pick(n.replace("_wall_fan", "_fan"), q, SAME);
        if (n.startsWith("potted_") && !rules.containsKey(n)) {
            q.put("legacy_data", n.contains("sapling") || n.contains("azalea") || n.contains("propagule") ? "3" : n.contains("roots") || n.contains("bamboo") ? "11" : n.contains("fungus") ? "7" : "1");
            return pick("flower_pot", q, NEAR);
        }
        boolean on = "true".equals(p.get("lit")), power = "true".equals(p.get("powered"));
        switch (n) {
            case "furnace", "redstone_ore", "redstone_lamp" -> {
                return pick(on ? "lit_" + n : n, q, SAME);
            }
            case "redstone_torch", "redstone_wall_torch" -> {
                if (n.equals("redstone_torch")) q.put("facing", "up");
                return pick("false".equals(p.get("lit")) ? "unlit_redstone_torch" : "redstone_torch", q, SAME);
            }
            case "repeater", "comparator" -> {
                return pick((power ? "powered_" : "unpowered_") + n, q, SAME);
            }
            case "daylight_detector" -> {
                return pick("true".equals(p.get("inverted")) ? "daylight_detector_inverted" : n, q, SAME);
            }
            default -> { }
        }
        Rule r = rules.get(n);
        if (r != null) {
            if (r.name.equals("air")) return new int[] {0, SAME};
            if (r.name.equals("void")) return new int[] {-1, SAME};
            // у стоячего блока сторона задана правилом, у настенного — своя
            q.putAll(r.props);
            return pick(r.name, q, r.near ? NEAR : SAME);
        }
        return pick(n, q, SAME);
    }

    /** Свойства новой версии → как они звались в 1.8.9. */
    private static Map<String, String> old(String n, Map<String, String> p) {
        Map<String, String> q = new HashMap<>(p);
        if (n.endsWith("_button") || n.equals("lever") || n.equals("grindstone")) {
            String f = p.getOrDefault("facing", "north"), w = p.getOrDefault("face", "wall");
            boolean x = f.equals("east") || f.equals("west"), lever = n.equals("lever");
            if (w.equals("floor") && !n.equals("grindstone")) q.put("facing", lever ? x ? "up_x" : "up_z" : "up");
            else if (w.equals("ceiling") && !n.equals("grindstone")) q.put("facing", lever ? x ? "down_x" : "down_z" : "down");
        }
        // свой фонарь помнит, к какой стороне прицеплен, высокое растение — верх ли это
        if (p.containsKey("hanging")) q.put("facing", "true".equals(p.get("hanging")) ? "down" : "up");
        if (p.containsKey("half")) q.put("upper", String.valueOf("upper".equals(p.get("half"))));
        if (n.endsWith("_coral_fan")) q.put("facing", "up");
        return q;
    }

    /** Шляпка большого гриба: по граням со шкуркой — её место в 3×3. */
    private static String cap(String n, Map<String, String> p) {
        boolean u = "true".equals(p.get("up")), d = "true".equals(p.get("down")), no = "true".equals(p.get("north")), s = "true".equals(p.get("south")), w = "true".equals(p.get("west")), e = "true".equals(p.get("east"));
        if (n.equals("mushroom_stem")) return u && d ? "all_stem" : "stem";
        if (u && d && no && s && w && e) return "all_outside";
        if (!u && !no && !s && !w && !e) return "all_inside";
        if (p.isEmpty()) return "all_outside";
        String v = no && !s ? "north" : s && !no ? "south" : "", h = w && !e ? "west" : e && !w ? "east" : "";
        return v.isEmpty() && h.isEmpty() ? no || w ? "all_outside" : "center" : v.isEmpty() || h.isEmpty() ? v + h : v + "_" + h;
    }

    /** Вид блока, у которого совпало больше свойств; нет такого блока — null. */
    private int[] pick(String n, Map<String, String> want, int how) {
        Map<Integer, Map<String, String>> all = game.get(n);
        if (all == null) return null;
        int best = -1, top = Integer.MIN_VALUE;
        for (Map.Entry<Integer, Map<String, String>> e : all.entrySet()) {
            int s = 0;
            for (Map.Entry<String, String> q : e.getValue().entrySet()) {
                String v = want.get(q.getKey());
                // форма ступенек и соседи забора от вида блока не зависят: игра считает их сама
                if (v == null || q.getKey().equals("shape") && !n.endsWith("rail")) {
                    // о чём в файле ни слова — пусть будет обычным: закрыто, без тока, целое
                    if (q.getValue().equals("false") || q.getValue().equals("0")) s++;
                    continue;
                }
                if (v.equals(q.getValue())) s += switch (q.getKey()) {
                    case "half", "type", "upper", "part" -> 32;
                    case "facing", "axis", "rotation", "variant", "color", "shape", "legacy_data" -> 16;
                    default -> 4;
                };
                else if (number(v) && number(q.getValue())) s += Math.max(0, 3 - Math.abs(Integer.parseInt(v) - Integer.parseInt(q.getValue())));
            }
            if (s > top) {
                top = s;
                best = e.getKey();
            }
        }
        return new int[] {best, how};
    }

    private static boolean number(String s) {
        return !s.isEmpty() && s.length() < 5 && s.chars().allMatch(Character::isDigit);
    }

    /** Выбранный человеком блок — повернуть так же, как стоял исходный. */
    private int turned(int b, Map<String, String> p) {
        for (Map.Entry<String, Map<Integer, Map<String, String>>> e : game.entrySet()) {
            Map<String, String> was = e.getValue().get(b);
            if (was == null) continue;
            Map<String, String> q = new HashMap<>(was);
            Map<String, String> n = old(e.getKey(), p);
            for (String k : new String[] {"facing", "half", "axis", "type", "rotation", "open", "hinge"}) if (was.containsKey(k) && n.containsKey(k)) q.put(k, n.get(k));
            int[] r = pick(e.getKey(), q, SAME);
            return r == null ? b : r[0];
        }
        return b;
    }

    // ---------- незнакомые имена: блоки модов и версий новее ----------

    private static final String[] SHAPES = {"_stairs", "_slab", "_wall", "_fence_gate", "_fence", "_trapdoor", "_door", "_button", "_pressure_plate", "_stained_glass_pane", "_pane", "_stained_glass", "_glass",
        "_wall_hanging_sign", "_hanging_sign", "_wall_sign", "_sign", "_leaves", "_log", "_wood", "_planks", "_carpet", "_candle", "_sapling", "_lantern", "_chain", "_bars", "_torch", "_shelf", "_ore"};
    private static final Map<String, String> PLAIN = Map.ofEntries(Map.entry("_stairs", "stone_brick_stairs"), Map.entry("_slab", "stone_brick_slab"), Map.entry("_wall", "cobblestone_wall"), Map.entry("_fence_gate", "oak_fence_gate"),
        Map.entry("_fence", "oak_fence"), Map.entry("_trapdoor", "oak_trapdoor"), Map.entry("_door", "oak_door"), Map.entry("_button", "stone_button"), Map.entry("_pressure_plate", "stone_pressure_plate"),
        Map.entry("_pane", "glass_pane"), Map.entry("_glass", "glass"), Map.entry("_wall_sign", "oak_wall_sign"), Map.entry("_sign", "oak_sign"), Map.entry("_leaves", "oak_leaves"), Map.entry("_log", "oak_log"),
        Map.entry("_wood", "oak_wood"), Map.entry("_planks", "oak_planks"), Map.entry("_carpet", "white_carpet"), Map.entry("_sapling", "oak_sapling"), Map.entry("_torch", "torch"), Map.entry("_ore", "iron_ore"),
        Map.entry("_lantern", "lantern"), Map.entry("_chain", "iron_chain"), Map.entry("_bars", "iron_bars"), Map.entry("_candle", "candle"), Map.entry("_shelf", "oak_shelf"), Map.entry("_hanging_sign", "oak_hanging_sign"),
        Map.entry("_wall_hanging_sign", "oak_wall_hanging_sign"), Map.entry("_stained_glass", "white_stained_glass"), Map.entry("_stained_glass_pane", "white_stained_glass_pane"));

    /** Та же форма и больше всего общих слов в имени; слов общих нет — обычный блок этой формы, а для куба — камень. */
    private int[] guess(String full, Map<String, String> p) {
        String n = full.substring(full.indexOf(':') + 1), shape = "";
        for (String s : SHAPES) if (n.endsWith(s)) {
            shape = s;
            break;
        }
        Set<String> words = words(n, shape);
        List<String> all = new ArrayList<>(game.keySet());
        all.addAll(rules.keySet());
        for (String s : slabs.keySet()) all.add(s + "_slab");
        Collections.sort(all);
        String best = null;
        double top = 0;
        for (String k : all) {
            Rule r = rules.get(k);
            if (k.startsWith("mc189_") || r != null && (r.near || r.name.equals("air") || r.name.equals("void"))) continue;
            if (!(shape.isEmpty() ? plain(k) : k.endsWith(shape) && !(shape.equals("_fence") && k.endsWith("_gate")))) continue;
            Set<String> w = words(k, shape);
            int same = 0;
            for (String q : w) if (words.contains(q)) same++;
            double s = same == 0 ? 0 : same * 2.0 / (w.size() + words.size());
            if (s > top) {
                top = s;
                best = k;
            }
        }
        if (best == null || top < 0.3) best = PLAIN.getOrDefault(shape, "stone");
        int[] r = exact(best, p);
        return r == null ? new int[] {16, GUESS} : new int[] {r[0], GUESS};
    }

    /** Куб без частей: только такой годится вместо незнакомого куба. */
    private boolean plain(String k) {
        for (String s : SHAPES) if (k.endsWith(s)) return false;
        Rule r = rules.get(k);
        Map<Integer, Map<String, String>> v = game.get(r == null ? k : r.name);
        return v != null && (Info.flags(v.keySet().iterator().next()) & Info.FULL) != 0;
    }

    private static Set<String> words(String n, String shape) {
        Set<String> w = new HashSet<>();
        for (String s : n.substring(0, n.length() - (n.endsWith(shape) ? shape.length() : 0)).split("_")) {
            if (s.isEmpty() || s.equals("block") || s.equals("of")) continue;
            w.add(s.length() > 4 && s.endsWith("s") ? s.substring(0, s.length() - 1) : s);
        }
        return w;
    }

    // ---------- номера 1.9–1.12 ----------

    private static final String[] SHULKER = COLORS.split(" "), SIDES = {"down", "up", "north", "south", "west", "east"}, HORIZ = {"south", "west", "north", "east"}, STAIR = {"east", "west", "south", "north"};

    /** Блок 198–255 из .schematic до 1.13 → имя новой версии. */
    static String legacy(int id, int m) {
        String six = "[facing=" + SIDES[(m & 7) % 6] + "]";
        if (id >= 219 && id <= 234) return SHULKER[id - 219] + "_shulker_box" + six;
        if (id >= 235 && id <= 250) return SHULKER[id - 235] + "_glazed_terracotta[facing=" + HORIZ[m & 3] + "]";
        String axis = "[axis=" + ((m & 12) == 4 ? "x" : (m & 12) == 8 ? "z" : "y") + "]";
        return switch (id) {
            case 198 -> "end_rod" + six;
            case 199 -> "chorus_plant";
            case 200 -> "chorus_flower";
            case 201 -> "purpur_block";
            case 202 -> "purpur_pillar" + axis;
            case 203 -> "purpur_stairs[facing=" + STAIR[m & 3] + ",half=" + (m > 3 ? "top" : "bottom") + "]";
            case 204 -> "purpur_slab[type=double]";
            case 205 -> "purpur_slab[type=" + (m > 7 ? "top" : "bottom") + "]";
            case 206 -> "end_stone_bricks";
            case 207 -> "beetroots[age=" + (m & 3) + "]";
            case 208 -> "dirt_path";
            case 209 -> "end_gateway";
            case 210 -> "repeating_command_block" + six;
            case 211 -> "chain_command_block" + six;
            case 212 -> "frosted_ice";
            case 213 -> "magma_block";
            case 214 -> "nether_wart_block";
            case 215 -> "red_nether_bricks";
            case 216 -> "bone_block" + axis;
            case 217 -> "structure_void";
            case 218 -> "observer" + six;
            case 251 -> SHULKER[m] + "_concrete";
            case 252 -> SHULKER[m] + "_concrete_powder";
            case 255 -> "structure_block";
            default -> "legacy_" + id;
        };
    }

    // ---------- имена по-русски для списка замен ----------

    private static final String[] HUES = "белый оранжевый пурпурный голубой жёлтый лаймовый розовый серый светло-серый бирюзовый фиолетовый синий коричневый зелёный красный чёрный".split(" ");
    private static final Map<String, String> RU = new LinkedHashMap<>();

    static {
        each("""
            candle_cake=Торт со свечой;shulker_box=Шалкер;wall_banner=Флаг на стене;banner=Флаг;straw_bed=Соломенная кровать;bed=Кровать
            stone_slab=Каменная плита;stone_stairs=Каменные ступеньки;smooth_sandstone=Гладкий песчаник;smooth_red_sandstone=Гладкий красный песчаник
            tall_seagrass=Высокая морская трава;seagrass=Морская трава;bubble_column=Пузырьки в воде;lava_cauldron=Котёл с лавой;powder_snow_cauldron=Котёл с рыхлым снегом
            wither_skeleton_skull=Череп визер-скелета;wither_skeleton_wall_skull=Череп визер-скелета на стене;player_head=Голова игрока;player_wall_head=Голова игрока на стене
            zombie_head=Голова зомби;zombie_wall_head=Голова зомби на стене;creeper_head=Голова крипера;creeper_wall_head=Голова крипера на стене
            piglin_head=Голова пиглина;piglin_wall_head=Голова пиглина на стене;dragon_head=Голова дракона;dragon_wall_head=Голова дракона на стене
            bell=Колокол;conduit=Морской источник;decorated_pot=Расписной горшок;crafter=Автоверстак;heavy_core=Тяжёлое ядро;reinforced_deepslate=Укреплённый сланец
            powder_snow=Рыхлый снег;trial_spawner=Спаунер испытаний;vault=Хранилище испытаний;end_gateway=Врата Края;chorus_plant=Стебель хоруса
            big_dripleaf_stem=Стебель бросянки;small_dripleaf=Малая бросянка;shelf_mushroom=Гриб-трутовик;copper_golem_statue=Статуя медного голема
            """, RU::put);
    }

    /** Имя из файла → понятное человеку; чего не знаем — как в файле. */
    static String title(String n) {
        String k = n;
        for (String q : new String[] {"waxed_", "exposed_", "weathered_", "oxidized_"}) if (k.startsWith(q) && k.endsWith("_statue")) k = k.substring(q.length());
        if (RU.containsKey(k)) return RU.get(k);
        if (k.startsWith("potted_")) return "Цветок в горшке (" + k.substring(7).replace('_', ' ') + ")";
        for (int i = 0; i < SHULKER.length; i++) if (k.startsWith(SHULKER[i] + "_") && RU.containsKey(k.substring(SHULKER[i].length() + 1))) {
            String r = RU.get(k.substring(SHULKER[i].length() + 1)), h = HUES[i];
            if (r.endsWith("ь")) h = h.substring(0, h.length() - 2) + (h.equals("синий") ? "яя" : "ая"); // кровать
            return r + ", " + h;
        }
        return k.replace('_', ' ');
    }

    // ---------- что заменено ----------

    /** Один загруженный файл: сколько каких блоков и чем заменены. */
    static final class Notes {
        static final class One {
            final String name;
            final int b, how;
            int n;

            One(String name, int b, int how) {
                this.name = name;
                this.b = b;
                this.how = how;
            }
        }

        private final Modern m;
        /** имя без свойств → неточные замены и выбранные человеком */
        final Map<String, One> all = new LinkedHashMap<>();
        /** сколько блоков без воздуха */
        int blocks;

        Notes(Modern m) {
            this.m = m;
        }

        int of(String state) {
            return m.of(state)[0];
        }

        void count(String state, int n) {
            if (n <= 0 || state == null) return;
            int[] r = m.of(state);
            String k = name(state);
            boolean mine = m.own.containsKey(k);
            if (r[1] == SAME && !mine) return;
            all.computeIfAbsent(k, q -> new One(k, r[0], mine ? SAME : r[1])).n += n;
        }

        List<One> list() {
            List<One> l = new ArrayList<>(all.values());
            l.sort((a, b) -> a.how != b.how ? b.how - a.how : b.n - a.n);
            return l;
        }
    }
}
