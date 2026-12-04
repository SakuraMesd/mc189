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
 * Свои блоки (как у модов): космическая порода, метеориты, руды. Список — mc189_blocks.txt в загрузчике
 * (id;имя;название;свечение;металл), текстуры и модели — assets/minecraft/... там же (их отдаёт игра
 * со своего classpath). id 200+ совпадают с сервером (server/src/space.rs).
 */
public final class Blocks {
    static final class Def {
        int id, light;
        String name, title;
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

    /** Вшито в начало Block.registerBlocks — до таблицы состояний блоков. */
    public static void registerBlocks() {
        try {
            load();
            Class<?> block = Class.forName("afh", false, cl()), material = Class.forName("arm", false, cl());
            Class<?> sound = Class.forName("afh$b", false, cl()), tabs = Class.forName("yz", true, cl());
            Constructor<?> k = block.getDeclaredConstructor(material);
            k.setAccessible(true);
            Method hard = m(block, "c", float.class), resist = m(block, "b", float.class), step = m(block, "a", sound);
            Method uname = m(block, "c", String.class), tab = m(block, "a", tabs), light = m(block, "a", float.class);
            Method reg = m(block, "a", int.class, String.class, block);
            Object rock = f(material, "e"), iron = f(material, "f"), stone = f(block, "e"), metal = f(block, "j"), tabBlock = f(tabs, "b");
            for (Def d : defs) {
                Object b = k.newInstance(d.metal ? iron : rock);
                hard.invoke(b, d.metal ? 5f : 3f);
                resist.invoke(b, 10f);
                step.invoke(b, d.metal ? metal : stone);
                uname.invoke(b, d.name);
                tab.invoke(b, tabBlock);
                if (d.light > 0) light.invoke(b, d.light / 15f);
                reg.invoke(null, d.id, d.name, b);
                d.block = b;
            }
            System.out.println("[blocks] зарегистрировано " + defs.size() + " своих блоков (id " + defs.get(0).id + "…)");
        } catch (Throwable t) {
            System.err.println("[blocks] не удалось зарегистрировать блоки: " + t);
            t.printStackTrace();
        }
    }

    /** Вшито в конец Item.registerItems: предметы-блоки. */
    public static void registerItems() {
        try {
            Class<?> item = Class.forName("zw", false, cl()), block = Class.forName("afh", false, cl());
            Method regItem = m(item, "c", block);
            for (Def d : defs) if (d.block != null) regItem.invoke(null, d.block);
        } catch (Throwable t) {
            System.err.println("[blocks] предметы: " + t);
        }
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
    }

    /** Вшито в конец Locale.loadLocaleDataFiles: названия блоков. */
    @SuppressWarnings("unchecked")
    public static void names(Object locale) {
        try {
            load();
            Field p = locale.getClass().getDeclaredField("a");
            p.setAccessible(true);
            Map<String, String> props = (Map<String, String>) p.get(locale);
            for (Def d : defs) props.put("tile." + d.name + ".name", d.title);
        } catch (Throwable t) {
            System.err.println("[blocks] названия: " + t);
        }
    }

    private Blocks() {}
}
