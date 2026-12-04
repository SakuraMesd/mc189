package mc189.loader;

import mc189.api.ModInfo;
import net.minecraft.launchwrapper.LaunchClassLoader;

import java.io.File;
import java.net.URL;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Проверка без окна: все классы client.jar грузятся через наш загрузчик на текущей Java. */
final class Verify {
    static boolean run(LaunchClassLoader lcl, List<ModInfo> mods) throws Exception {
        File client = null;
        for (URL u : lcl.getSources()) {
            String p = u.getPath();
            if (p.endsWith("/1.8.9.jar")) client = new File(u.toURI());
        }
        if (client == null) {
            System.out.println("VERIFY: client jar не найден в classpath");
            return false;
        }
        int ok = 0, fail = 0;
        ZipFile z = new ZipFile(client);
        Enumeration<? extends ZipEntry> en = z.entries();
        while (en.hasMoreElements()) {
            String n = en.nextElement().getName();
            if (!n.endsWith(".class")) continue;
            String cls = n.substring(0, n.length() - 6).replace('/', '.');
            try {
                Class.forName(cls, false, lcl);
                ok++;
            } catch (Throwable t) {
                fail++;
                if (fail <= 15) System.out.println("VERIFY: не загрузился " + cls + ": " + t);
            }
        }
        z.close();
        System.out.println("VERIFY: классов загружено " + ok + ", ошибок " + fail);
        System.out.println("VERIFY: хук startGame вшит: " + HookTransformer.injectedGameStarted);
        System.out.println("VERIFY: хук смены кадра вшит: " + HookTransformer.injectedSwap);
        System.out.println("VERIFY: профайлер вшит: " + HookTransformer.injectedProfiler);
        System.out.println("VERIFY: вызовы отрисовки подменены: " + HookTransformer.sites());
        // свои блоки: начальная загрузка игры (как у выделенного сервера, без графики) и проверка
        try {
            Class<?> boot = Class.forName("kb", true, lcl);
            java.lang.reflect.Method reg = boot.getDeclaredMethod("c");
            reg.setAccessible(true);
            reg.invoke(null);
            Class<?> block = Class.forName("afh", false, lcl), item = Class.forName("zw", false, lcl);
            java.lang.reflect.Method byId = block.getDeclaredMethod("c", int.class), state = block.getDeclaredMethod("d", int.class);
            java.lang.reflect.Method uname = block.getDeclaredMethod("a"), toItem = item.getDeclaredMethod("a", block);
            int good = 0;
            StringBuilder bad = new StringBuilder();
            for (Blocks.Def d : Blocks.defs) {
                Object b = byId.invoke(null, d.id);
                Object st = state.invoke(null, d.id); // id | meta << 12, meta 0
                Object it = toItem.invoke(null, b);
                String n = (String) uname.invoke(b);
                if (n.equals("tile." + d.name) && st != null && it != null) good++;
                else bad.append(" ").append(d.id).append("=").append(n).append(st == null ? "/нет состояния" : "").append(it == null ? "/нет предмета" : "");
            }
            System.out.println("VERIFY: свои блоки " + good + "/" + Blocks.defs.size() + (bad.length() > 0 ? " ОШИБКИ:" + bad : " — блок, состояние и предмет на месте"));
            if (good != Blocks.defs.size()) fail++;
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: свои блоки НЕ зарегистрированы: " + t);
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            System.out.println("VERIFY:   причина: " + c);
            for (StackTraceElement e : c.getStackTrace()) {
                if (e.toString().length() > 0) System.out.println("VERIFY:     at " + e);
                if (e.getClassName().equals("kb")) break;
            }
        }
        // проверка байткода JVM (VerifyError) у пропатченных классов: инициализируем их
        java.util.Set<String> patched = new java.util.TreeSet<String>(HookTransformer.sites().keySet());
        patched.add("ave");
        patched.add("nt");
        patched.add("bcy");
        patched.add("anm");
        patched.addAll(java.util.Arrays.asList("adm", "amy", "adv", "bff", "bdb", "bfr", "bga", "bfk", "zw", "bjh", "bnt"));
        int verr = 0;
        for (String c : patched) {
            try {
                Class.forName(c, true, lcl);
            } catch (VerifyError e) {
                verr++;
                System.out.println("VERIFY: ОШИБКА БАЙТКОДА " + c + ": " + e);
            } catch (Throwable e) {
                // статическая инициализация без окна может падать — это не наша правка
                Throwable r = e;
                while (r.getCause() != null) r = r.getCause();
                if (r instanceof VerifyError) {
                    verr++;
                    System.out.println("VERIFY: ОШИБКА БАЙТКОДА " + c + ": " + r);
                }
            }
        }
        System.out.println("VERIFY: ошибок байткода " + verr + " из " + patched.size() + " пропатченных классов");
        fail += verr;
        if (!HookTransformer.injectedSwap || !HookTransformer.injectedProfiler) fail++;
        System.out.println("VERIFY: вставка сообщений сервера: " + HookTransformer.injectedPayload + ", облака: " + HookTransformer.injectedClouds);
        java.util.List<String> miss = Tall.resolve(lcl);
        System.out.println("VERIFY: сдвиг окна — имена " + (miss.isEmpty() ? "все на месте" : "НЕ НАЙДЕНЫ: " + miss));
        System.out.println("VERIFY: OptiFine — облака: " + (Tall.mResetClouds != null) + ", регионы: " + (Tall.mVboRegion != null));
        System.out.println("VERIFY: высокий мир — правок " + TallTransformer.applied.size() + ":");
        for (java.util.Map.Entry<String, Integer> e : new java.util.TreeMap<String, Integer>(TallTransformer.applied).entrySet())
            System.out.println("VERIFY:   " + e.getKey() + " ×" + e.getValue());
        // быстрый слой отрисовки: MethodHandle-ы собираются без ошибок
        try {
            Class.forName("mc189.loader.TallView", true, Verify.class.getClassLoader());
            System.out.println("VERIFY: TallView готов, слоёв при дальности 16/32: " + TallView.countY(16) + "/" + TallView.countY(32));
        } catch (Throwable t) {
            fail++;
            System.out.println("VERIFY: TallView НЕ собрался: " + t);
        }
        System.out.println("VERIFY: скины из лаунчера (методов NetworkPlayerInfo): " + HookTransformer.injectedSkins + " из 3");
        if (!miss.isEmpty() || !HookTransformer.injectedPayload || !HookTransformer.injectedClouds || HookTransformer.injectedSkins != 3) fail++;
        System.out.println("VERIFY: модов " + mods.size() + ", точек входа " + Hooks.MODS.size());
        System.out.println("VERIFY: трансформеров " + lcl.getTransformers().size());
        return fail == 0 && HookTransformer.injectedGameStarted;
    }
}
