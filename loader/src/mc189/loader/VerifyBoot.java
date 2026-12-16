package mc189.loader;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Замер тяжёлых мест старта без окна (docs/FAST-START.md, раунд 2): те же звуки и тот же менеджер ресурсов, что у игры.
 * SoundHandler (bpz) на каждый звук из sounds.json спрашивает файл — их ~3200. «Как раньше» — -Dmc189.resindex=0.
 */
final class VerifyBoot {
    /** Менеджер ресурсов с паками игры (bna с индексом ресурсов) и нашими, в порядке Minecraft.refreshResources. */
    static Object manager(ClassLoader lcl) throws Exception {
        Class<?> ms = Class.forName("bny", true, lcl), rm = Class.forName("bnn", true, lcl), ipack = Class.forName("bnk", false, lcl);
        Object files = Class.forName("bmy", true, lcl).getConstructor(File.class, String.class).newInstance(net.minecraft.launchwrapper.Launch.assetsDir, "1.8");
        Object base = Class.forName("bna", true, lcl).getConstructor(Map.class).newInstance(files.getClass().getMethod("a").invoke(files));
        Object res = rm.getConstructor(ms).newInstance(ms.getConstructor().newInstance());
        List<Object> packs = new ArrayList<Object>();
        packs.add(base);
        packs.add(Items.pack());
        Guns.addPack(packs);
        Blocks.addSoundPack(packs);
        for (Object p : packs) rm.getMethod("a", ipack).invoke(res, p);
        return res;
    }

    static int run(ClassLoader lcl) {
        try {
            Object res = manager(lcl);
            Class<?> cLoc = Class.forName("jy", true, lcl), h = Class.forName("bpz", true, lcl), reg = Class.forName("bqa", true, lcl), list = Class.forName("bph", true, lcl);
            // SoundHandler без звуковой системы: только реестр и ресурсы
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null), handler = unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, h);
            set(h, handler, "e", reg.getConstructor().newInstance());
            set(h, handler, "g", res);
            Method parse = h.getDeclaredMethod("a", java.io.InputStream.class), add = h.getDeclaredMethod("a", cLoc, list);
            parse.setAccessible(true);
            add.setAccessible(true);
            reg.getMethod("a").invoke(get(h, handler, "e"));
            Constructor<?> loc = cLoc.getConstructor(String.class, String.class);
            Method all = Class.forName("bni", false, lcl).getMethod("b", cLoc);
            long t0 = System.nanoTime();
            int events = 0;
            for (String d : new String[] {"minecraft", "mc189s"})
                for (Object r : (List<?>) all.invoke(res, loc.newInstance(d, "sounds.json")))
                    for (Map.Entry<?, ?> e : ((Map<?, ?>) parse.invoke(handler, Class.forName("bnh", false, lcl).getMethod("b").invoke(r))).entrySet()) {
                        add.invoke(handler, loc.newInstance(d, (String) e.getKey()), e.getValue());
                        events++;
                    }
            long ms = (System.nanoTime() - t0) / 1000000;
            int sounds = 0;
            Object r = get(h, handler, "e");
            Method byName = reg.getMethod("a", Object.class);
            Field inner = Class.forName("bpy", true, lcl).getDeclaredField("a");
            inner.setAccessible(true);
            for (Object k : (java.util.Set<?>) reg.getMethod("c").invoke(r)) sounds += ((List<?>) inner.get(byName.invoke(r, k))).size();
            System.out.println("VERIFY: старт — звуки: событий " + events + ", вариантов " + sounds + " за " + ms + " мс" + (sounds > 1000 ? " — верно" : " — НЕВЕРНО"));
            return sounds > 1000 ? 0 : 1;
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("VERIFY: старт — звуки не проверить: " + c + " — НЕВЕРНО");
            c.printStackTrace(System.out);
            return 1;
        }
    }

    private static void set(Class<?> c, Object o, String f, Object v) throws Exception {
        Field x = c.getDeclaredField(f);
        x.setAccessible(true);
        x.set(o, v);
    }

    private static Object get(Class<?> c, Object o, String f) throws Exception {
        Field x = c.getDeclaredField(f);
        x.setAccessible(true);
        return x.get(o);
    }

    private VerifyBoot() {}
}
