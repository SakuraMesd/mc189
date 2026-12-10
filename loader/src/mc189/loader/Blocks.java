package mc189.loader;

import net.minecraft.launchwrapper.Launch;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Свои блоки (как у модов): космическая порода, метеориты, руды и блоки новых версий (loader/tools/make_modern_blocks.py).
 * Список — mc189_blocks.txt в загрузчике (id;имя;название;свечение;металл[;вид;слой;оттенок;материал]),
 * модели — assets/minecraft/... там же, текстуры новых блоков лаунчер достаёт из client.jar новой версии.
 * Сервер читает тот же список (server/src/blocks.rs). Классы блоков — Mc189* в loader/src-mc (без пакета).
 */
public final class Blocks {
    static final class Def {
        int id, light, tint = 0xFFFFFF;
        String name, title, kind = "cube", layer = "solid", mat, boxes, snd = "";
        boolean metal;
        Object block;
    }

    static final List<Def> defs = new ArrayList<Def>();

    static ClassLoader cl() {
        return Launch.classLoader;
    }

    static void load() throws Exception {
        if (!defs.isEmpty()) return;
        InputStream in = Blocks.class.getResourceAsStream("/mc189_blocks.txt");
        BufferedReader r = new BufferedReader(new InputStreamReader(in, Charset.forName("UTF-8")));
        for (String line; (line = r.readLine()) != null; ) {
            String[] p = line.trim().split(";");
            if (p.length < 5) continue;
            Def d = new Def();
            d.id = Integer.parseInt(p[0]);
            d.name = p[1];
            d.title = p[2];
            d.light = Integer.parseInt(p[3]);
            d.metal = p[4].equals("1");
            d.mat = d.metal ? "metal" : "rock";
            if (p.length >= 9) {
                d.kind = p[5];
                d.layer = p[6];
                if (!p[7].isEmpty()) d.tint = Integer.parseInt(p[7], 16);
                d.mat = p[8];
            }
            if (p.length >= 10 && !p[9].isEmpty()) d.boxes = p[9];
            if (p.length >= 11) d.snd = p[10]; // группа звуков свежей версии (make_modern_sounds.py)
            defs.add(d);
        }
        r.close();
    }

    static Method m(Class<?> c, String n, Class<?>... a) throws Exception {
        Method x = c.getDeclaredMethod(n, a);
        x.setAccessible(true);
        return x;
    }

    static Object f(Class<?> c, String n) throws Exception {
        Field x = c.getDeclaredField(n);
        x.setAccessible(true);
        return x.get(null);
    }

    /** материал → {поле Material, поле SoundType, твёрдость} */
    static final Map<String, Object[]> MATS = new java.util.HashMap<String, Object[]>();
    static {
        MATS.put("rock", new Object[] {"e", "e", 1.5f});
        MATS.put("wood", new Object[] {"d", "f", 2f});
        MATS.put("metal", new Object[] {"f", "j", 5f});
        MATS.put("leaves", new Object[] {"j", "h", 0.2f});
        MATS.put("plant", new Object[] {"k", "h", 0f});
        MATS.put("glass", new Object[] {"s", "k", 0.3f});
        MATS.put("ground", new Object[] {"c", "g", 0.5f});
        MATS.put("cloth", new Object[] {"n", "l", 0.8f});
    }

    /** виды блоков, которые лежат во вкладке «Декоративные блоки» */
    static final java.util.Set<String> DECO = new java.util.HashSet<String>(java.util.Arrays.asList(
            "plant", "model", "fence", "wall", "pane", "gate", "trapdoor", "door", "button", "plate", "carpet",
            "torch", "dir", "dirh", "lantern", "fan", "chain", "decor", "tall", "rot16"));

    /** Звук блока: своя группа свежей версии (Mc189Sound) или ванильный по материалу. */
    static Object sound(Def d, Object vanilla) {
        if (d.snd == null || d.snd.isEmpty()) return vanilla;
        try {
            return mc("Mc189Sound").getConstructor(String.class).newInstance(d.snd);
        } catch (Throwable t) {
            return vanilla;
        }
    }

    static Object soundPack;

    /** Подключить Mc189ModernPack (звуки 26.3) к defaultResourcePacks — из Items.beforeRefresh. */
    static void addSoundPack(List<Object> packs) {
        try {
            if (soundPack == null) soundPack = mc("Mc189ModernPack").getConstructor().newInstance();
            if (packs != null && !packs.contains(soundPack)) packs.add(soundPack);
        } catch (Throwable t) {
            System.err.println("[blocks] пак звуков 26.3 не подключён: " + t);
        }
    }

    static Class<?> mc(String name) throws Exception {
        return Class.forName(name, true, cl());
    }

    /** Вшито в начало Block.registerBlocks — до таблицы состояний блоков. */
    public static void registerBlocks() {
        try {
            load();
            Class<?> block = Class.forName("afh", false, cl()), material = Class.forName("arm", false, cl());
            Class<?> sound = Class.forName("afh$b", false, cl()), tabs = Class.forName("yz", true, cl());
            Class<?> state = Class.forName("alz", false, cl());
            Method hard = m(block, "c", float.class), resist = m(block, "b", float.class), step = m(block, "a", sound);
            Method uname = m(block, "c", String.class), tab = m(block, "a", tabs), light = m(block, "a", float.class);
            Method reg = m(block, "a", int.class, String.class, block), defState = m(block, "Q");
            Object tabBlock = f(tabs, "b"), tabDeco = f(tabs, "c");
            // свои блоки проекта (mc189_*) — в свою вкладку «Cadance» (Mc189Tab.BLOCKS); нет её — как раньше
            Object tabOwn = null;
            try {
                tabOwn = Class.forName("Mc189Tab", true, cl()).getField("BLOCKS").get(null);
            } catch (Throwable ignored) {
            }
            Map<String, Class<?>> kinds = new java.util.HashMap<String, Class<?>>();
            kinds.put("cube", mc("Mc189Block"));
            kinds.put("pillar", mc("Mc189Pillar"));
            kinds.put("facing", mc("Mc189Facing"));
            kinds.put("slab", mc("Mc189Slab"));
            kinds.put("plant", mc("Mc189Plant"));
            kinds.put("model", mc("Mc189Model"));
            kinds.put("fence", mc("Mc189Fence"));
            kinds.put("wall", mc("Mc189Wall"));
            kinds.put("pane", mc("Mc189Pane"));
            kinds.put("gate", mc("Mc189Gate"));
            kinds.put("trapdoor", mc("Mc189Trapdoor"));
            kinds.put("door", mc("Mc189Door"));
            kinds.put("button", mc("Mc189Button"));
            kinds.put("plate", mc("Mc189Plate"));
            kinds.put("carpet", mc("Mc189Carpet"));
            kinds.put("torch", mc("Mc189Torch"));
            kinds.put("dir", mc("Mc189Dir"));
            kinds.put("dirh", mc("Mc189DirH"));
            kinds.put("rot16", mc("Mc189Rot16"));
            kinds.put("lantern", mc("Mc189Lantern"));
            kinds.put("fan", mc("Mc189Fan"));
            kinds.put("chain", mc("Mc189Chain"));
            kinds.put("decor", mc("Mc189Decor"));
            kinds.put("tall", mc("Mc189Tall"));
            Class<?> partClass = mc("Mc189Part");
            Class<?> cubeClass = kinds.get("cube");
            Method setup = kinds.get("cube").getMethod("setup", boolean.class, int.class, int.class, boolean.class);
            Constructor<?> stairs = mc("Mc189Stairs").getConstructor(state);
            Map<String, Object> made = new java.util.HashMap<String, Object>();
            int count = 0;
            for (int pass = 0; pass < 2; pass++) { // ступеньки — вторым проходом: им нужен блок-основа
                for (Def d : defs) {
                    if (d.kind.equals("stairs") != (pass == 1)) continue;
                    Object[] mat = MATS.containsKey(d.mat) ? MATS.get(d.mat) : MATS.get("rock");
                    Object b;
                    if (d.kind.equals("stairs")) {
                        b = stairs.newInstance(defState.invoke(base(d, made, mat, material, block, setup, hard, resist, step)));
                    } else {
                        Class<?> k = kinds.containsKey(d.kind) ? kinds.get(d.kind) : kinds.get("cube");
                        // люк и дверь из меди тоже открываются рукой (у железа в игре — нет): материал дерева
                        if (d.kind.equals("trapdoor") || d.kind.equals("door")) mat = MATS.get("wood");
                        int layer = d.layer.equals("translucent") ? 2 : d.layer.equals("cutout") ? 1 : 0;
                        if (d.kind.equals("gate") || d.kind.equals("torch")) {
                            b = k.getConstructor().newInstance(); // у калитки в игре материал всегда дерево, у факела — свой
                        } else if (d.kind.equals("button")) {
                            b = k.getConstructor(boolean.class).newInstance(d.mat.equals("wood")); // деревянная — 30 тиков, каменная — 20
                        } else {
                            b = k.getConstructor(material).newInstance(f(material, (String) mat[0]));
                        }
                        if (cubeClass.isAssignableFrom(k)) setup.invoke(b, layer == 0, layer, d.tint, d.name.contains("glass"));
                        if (d.boxes != null && partClass.isAssignableFrom(k)) k.getMethod("setBoxes", float[][].class).invoke(b, (Object) boxes(d.boxes));
                        if (d.kind.equals("pane")) k.getField("layer").setInt(b, Math.max(1, layer));
                        if (d.name.endsWith("_sign") && partClass.isAssignableFrom(k)) k.getField("noCollide").setBoolean(b, true); // таблички — насквозь
                        if (d.kind.equals("model")) {
                            float[] box = BBModels.box(d.name);
                            if (box != null) k.getMethod("setBox", float[].class).invoke(b, (Object) box);
                        }
                        boolean old = d.id <= 216; // свои космические — как раньше
                        hard.invoke(b, old ? (d.metal ? 5f : 3f) : (Float) mat[2]);
                        resist.invoke(b, old ? 10f : Math.max(1f, (Float) mat[2] * 5f));
                        step.invoke(b, sound(d, f(block, (String) mat[1])));
                    }
                    uname.invoke(b, d.name);
                    // табличка на стене — тот же предмет, что и стоячая (сервер ставит нужную по грани): во вкладку не кладём
                    if (!(d.name.endsWith("_wall_sign") || d.name.endsWith("_wall_hanging_sign")))
                        tab.invoke(b, tabOwn != null && d.name.startsWith("mc189_") ? tabOwn : DECO.contains(d.kind) ? tabDeco : tabBlock);
                    if (d.light > 0) light.invoke(b, d.light / 15f);
                    reg.invoke(null, d.id, d.name, b);
                    d.block = b;
                    made.put(d.name, b);
                    count++;
                }
            }
            System.out.println("[blocks] зарегистрировано " + count + " своих блоков (id " + defs.get(0).id + "…)");
        } catch (Throwable t) {
            System.err.println("[blocks] не удалось зарегистрировать блоки: " + t);
            t.printStackTrace();
        }
    }

    /** «meta:x1,y1,z1,x2,y2,z2|…» (шестнадцатые) → рамки по meta в долях блока. */
    static float[][] boxes(String s) {
        String[] parts = s.split("[|]");
        int max = 0;
        for (String q : parts) max = Math.max(max, Integer.parseInt(q.substring(0, q.indexOf(':'))));
        float[][] r = new float[max + 1][];
        for (String q : parts) {
            int c = q.indexOf(':');
            String[] v = q.substring(c + 1).split(",");
            float[] b = new float[6];
            for (int i = 0; i < 6; i++) b[i] = Float.parseFloat(v[i]) / 16f;
            r[Integer.parseInt(q.substring(0, c))] = b;
        }
        return r;
    }

    /** Основа ступенек: блок того же вида (tuff_brick_stairs → tuff_bricks), иначе незарегистрированный блок того же материала. */
    static Object base(Def d, Map<String, Object> made, Object[] mat, Class<?> material, Class<?> block, Method setup,
                       Method hard, Method resist, Method step) throws Exception {
        String n = d.name.substring(0, d.name.length() - "_stairs".length());
        for (String c : new String[] {n, n + "s", n + "_planks", n + "_block", n.replace("brick", "bricks"), n.replace("tile", "tiles")})
            if (made.containsKey(c)) return made.get(c);
        Object b = mc("Mc189Block").getConstructor(material).newInstance(f(material, (String) mat[0]));
        setup.invoke(b, true, 0, 0xFFFFFF, false);
        hard.invoke(b, (Float) mat[2]);
        resist.invoke(b, Math.max(1f, (Float) mat[2] * 5f));
        step.invoke(b, f(block, (String) mat[1]));
        return b;
    }

    /** Вшито в конец Item.registerItems: предметы-блоки. */
    public static void registerItems() {
        try {
            Class<?> item = Class.forName("zw", false, cl()), block = Class.forName("afh", false, cl());
            Method regItem = m(item, "c", block), regItem2 = m(item, "a", block, item), iname = m(item, "c", String.class);
            Class<?> tabs = Class.forName("yz", true, cl());
            Method itab = m(item, "a", tabs);
            Constructor<?> doorItem = Class.forName("zb", false, cl()).getConstructor(block);
            for (Def d : defs) {
                if (d.block == null) continue;
                if (d.kind.equals("door")) { // дверь — не ItemBlock, а ItemDoor: кладёт нижнюю и верхнюю половинки
                    Object it = doorItem.newInstance(d.block);
                    iname.invoke(it, d.name);
                    itab.invoke(it, f(tabs, "c"));
                    regItem2.invoke(null, d.block, it);
                } else {
                    regItem.invoke(null, d.block);
                }
            }
        } catch (Throwable t) {
            System.err.println("[blocks] предметы: " + t);
        }
        ModernItems.registerItems(); // предметы свежей версии 6000+ (make_modern_items.py)
        Items.registerItems(); // пул своих предметов 5000..5999
    }

    /** Вшито в конец RenderItem.registerItems: модели предметов-блоков в руке и в инвентаре. */
    public static void registerItemModels(Object renderItem) {
        try {
            Class<?> item = Class.forName("zw", false, cl()), block = Class.forName("afh", false, cl());
            Class<?> mesher = Class.forName("bfo", false, cl()), mrl = Class.forName("bov", false, cl());
            Object ms = m(renderItem.getClass(), "a").invoke(renderItem);
            Method reg = m(mesher, "a", item, int.class, mrl), fromBlock = m(item, "a", block);
            Constructor<?> loc = mrl.getDeclaredConstructor(String.class, String.class);
            loc.setAccessible(true);
            for (Def d : defs) {
                if (d.block == null) continue;
                reg.invoke(ms, fromBlock.invoke(null, d.block), 0, loc.newInstance("minecraft:" + d.name, "inventory"));
            }
        } catch (Throwable t) {
            System.err.println("[blocks] модели предметов: " + t);
        }
        ModernItems.registerModels(renderItem);
        Items.registerModels(renderItem);
    }

    /** Вшито в конец Locale.loadLocaleDataFiles: названия блоков. */
    @SuppressWarnings("unchecked")
    public static void names(Object locale) {
        try {
            load();
            Field p = locale.getClass().getDeclaredField("a");
            p.setAccessible(true);
            Map<String, String> props = (Map<String, String>) p.get(locale);
            for (Def d : defs) {
                props.put("tile." + d.name + ".name", d.title);
                if (d.kind.equals("door")) props.put("item." + d.name + ".name", d.title); // название двери игра берёт у предмета
            }
            ModernItems.names(props);
        } catch (Throwable t) {
            System.err.println("[blocks] названия: " + t);
        }
    }

    private Blocks() {}
}
