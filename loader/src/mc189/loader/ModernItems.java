package mc189.loader;

import net.minecraft.launchwrapper.Launch;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Предметы свежей версии (loader/tools/make_modern_items.py → mc189_items.txt, id 6000+): обычные предметы игры
 * (Item) с плоской иконкой — модель models/item/&lt;имя&gt;.json (builtin/generated, текстуры item/* достаёт лаунчер),
 * русское название, размер стопки, вкладка творческого режима. Поведения (еда, инструменты, броня) пока нет.
 */
public final class ModernItems {
    static final class Def {
        int id, stack;
        String name, title, tab;
        boolean hand;
        Object item;
    }

    static final List<Def> defs = new ArrayList<Def>();
    static boolean loaded;

    static ClassLoader cl() {
        return Launch.classLoader != null ? Launch.classLoader : ModernItems.class.getClassLoader();
    }

    static void load() throws Exception {
        if (loaded) return;
        loaded = true;
        InputStream in = ModernItems.class.getResourceAsStream("/mc189_items.txt");
        if (in == null) return;
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        for (String line; (line = r.readLine()) != null; ) {
            String[] p = line.trim().split(";");
            if (p.length < 6) continue;
            Def d = new Def();
            d.id = Integer.parseInt(p[0]);
            d.name = p[1];
            d.title = p[2];
            d.stack = Math.max(1, Math.min(64, Integer.parseInt(p[3])));
            d.tab = p[4];
            d.hand = p[5].equals("1");
            if (d.id >= 6000 && d.id <= 6999) defs.add(d);
        }
        r.close();
    }

    /** Вкладка творческого режима: поля CreativeTabs 1.8.9 (yz): f misc, h food, i tools, j combat, l materials. */
    static String tabField(String tab) {
        if (tab.equals("food")) return "h";
        if (tab.equals("tools")) return "i";
        if (tab.equals("combat")) return "j";
        if (tab.equals("misc")) return "f";
        return "l";
    }

    /** Из Blocks.registerItems (конец Item.registerItems). */
    static void registerItems() {
        try {
            load();
            Class<?> item = Class.forName("zw", false, cl()), tabs = Class.forName("yz", true, cl());
            Constructor<?> k = item.getConstructor();
            Method uname = item.getMethod("c", String.class), stack = item.getMethod("c", int.class), tab = item.getMethod("a", tabs);
            Method reg = item.getDeclaredMethod("a", int.class, String.class, item);
            reg.setAccessible(true);
            if (item.getMethod("b", int.class).invoke(null, 6000) != null) return; // уже (повторный вызов)
            Method byName = item.getMethod("d", String.class); // Item.getByNameOrId
            int n = 0;
            for (Def d : defs) {
                if (byName.invoke(null, d.name) != null) { // имя занято предметом игры — не перекрывать (Items.<clinit> приведёт его к своему классу)
                    System.err.println("[items26] имя уже есть в игре, пропускаю: " + d.name);
                    continue;
                }
                Object it = k.newInstance();
                uname.invoke(it, d.name);
                stack.invoke(it, d.stack);
                Field f = tabs.getField(tabField(d.tab));
                tab.invoke(it, f.get(null));
                reg.invoke(null, d.id, d.name, it);
                d.item = it;
                n++;
            }
            System.out.println("[items26] предметов свежей версии: " + n);
        } catch (Throwable t) {
            System.err.println("[items26] предметы: " + t);
        }
    }

    /** Из Blocks.registerItemModels (конец RenderItem.registerItems): модель «minecraft:&lt;имя&gt;#inventory». */
    static void registerModels(Object renderItem) {
        try {
            Class<?> item = Class.forName("zw", false, cl());
            Class<?> mesher = Class.forName("bfo", false, cl()), mrl = Class.forName("bov", false, cl());
            Object ms = renderItem.getClass().getMethod("a").invoke(renderItem);
            Method reg = mesher.getMethod("a", item, int.class, mrl);
            Constructor<?> loc = mrl.getDeclaredConstructor(String.class, String.class);
            loc.setAccessible(true);
            for (Def d : defs) if (d.item != null) reg.invoke(ms, d.item, 0, loc.newInstance("minecraft:" + d.name, "inventory"));
        } catch (Throwable t) {
            System.err.println("[items26] модели: " + t);
        }
    }

    /** Из Blocks.names (Locale): «item.&lt;имя&gt;.name» → русское название. */
    static void names(Map<String, String> props) {
        try {
            load();
            for (Def d : defs) props.put("item." + d.name + ".name", d.title);
        } catch (Throwable t) {
            System.err.println("[items26] названия: " + t);
        }
    }

    private ModernItems() {}
}
