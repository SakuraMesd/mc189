package mc189.loader;

import com.google.gson.Gson;
import mc189.api.Loader;
import mc189.api.Mod;
import mc189.api.ModInfo;
import net.minecraft.launchwrapper.ITweaker;
import net.minecraft.launchwrapper.Launch;
import net.minecraft.launchwrapper.LaunchClassLoader;

import java.io.File;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URL;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Свой загрузчик модов для Minecraft 1.8.9. Заменяет LaunchWrapper (тот не работает на Java 9+).
 *
 * Аргументы — обычные аргументы Minecraft плюс:
 *   --tweakClass X   (можно несколько; например optifine.OptiFineTweaker)
 *   --mc189-verify   загрузить все классы игры через трансформеры и выйти (проверка без окна)
 */
public final class Main {
    public static void main(String[] argv) throws Throwable {
        List<String> mcArgs = new ArrayList<String>();
        List<String> tweakNames = new ArrayList<String>();
        boolean verify = false;
        for (int i = 0; i < argv.length; i++) {
            if ("--tweakClass".equals(argv[i]) && i + 1 < argv.length) tweakNames.add(argv[++i]);
            else if ("--mc189-verify".equals(argv[i])) verify = true;
            else mcArgs.add(argv[i]);
        }
        File gameDir = new File(opt(mcArgs, "--gameDir", "."));
        File assetsDir = new File(opt(mcArgs, "--assetsDir", "assets"));
        String profile = opt(mcArgs, "--version", "1.8.9");
        System.out.println("[loader] mc189-loader " + Loader.VERSION + ", Java " + System.getProperty("java.version"));
        Join.boot("загрузчик: main");
        Hot.publish(); // правки методов модулями с сервера (docs/CLIENT-MODULES.md)
        System.out.println("[правки] на ходу: " + (Hot.can() ? "да" : "нет — старый лаунчер"));

        List<URL> urls = new ArrayList<URL>();
        for (String p : System.getProperty("java.class.path").split(File.pathSeparator)) {
            if (!p.isEmpty()) urls.add(new File(p).toURI().toURL());
        }
        LaunchClassLoader lcl = new LaunchClassLoader(urls.toArray(new URL[0]));
        Launch.classLoader = lcl;
        Launch.minecraftHome = gameDir;
        Launch.assetsDir = assetsDir;
        Launch.blackboard = new HashMap<String, Object>();
        Launch.blackboard.put("TweakClasses", tweakNames);
        Launch.blackboard.put("ArgumentList", mcArgs);
        Thread.currentThread().setContextClassLoader(lcl);

        // моды из game/mods — только разработчику (-Dmc189.mods=1): у игрока это дверь для читов, лаунчер папку удаляет
        List<ModInfo> mods = Boolean.getBoolean("mc189.mods") || "1".equals(System.getProperty("mc189.mods")) ? discover(new File(gameDir, "mods"), lcl) : new ArrayList<ModInfo>();
        for (ModInfo m : mods) tweakNames.addAll(m.tweakers);
        Loader.setMods(mods);

        // твикеры (OptiFine и твикеры модов)
        List<ITweaker> tweakers = new ArrayList<ITweaker>();
        for (String t : tweakNames) {
            try {
                int dot = t.lastIndexOf('.');
                if (dot > 0) lcl.addClassLoaderExclusion(t.substring(0, dot)); // как в LaunchWrapper
                ITweaker tw = (ITweaker) Class.forName(t, true, lcl).getDeclaredConstructor().newInstance();
                tweakers.add(tw);
                System.out.println("[loader] твикер " + t);
            } catch (Throwable e) {
                System.err.println("[loader] твикер " + t + " не загрузился: " + e);
            }
        }
        Render.decide(tweakNames); // свой рендерер: только без OptiFine
        for (ITweaker tw : tweakers) tw.acceptOptions(new ArrayList<String>(mcArgs), gameDir, assetsDir, profile);
        for (ITweaker tw : tweakers) tw.injectIntoClassLoader(lcl);
        for (ModInfo m : mods) for (String t : m.transformers) lcl.registerTransformer(t);
        lcl.registerTransformer(HookTransformer.class.getName()); // последним — поверх OptiFine
        lcl.registerTransformer(TallTransformer.class.getName()); // высокий мир: 2048 блоков, кольцо отрисовки

        // аргументы: свои + то, что добавили твикеры (без повторов ключей)
        for (ITweaker tw : tweakers) mergeArgs(mcArgs, tw.getLaunchArguments());
        String target = tweakers.isEmpty() || tweakers.get(0).getLaunchTarget() == null
                ? "net.minecraft.client.main.Main" : tweakers.get(0).getLaunchTarget();

        // точки входа модов
        for (ModInfo m : mods) {
            if (m.entry == null) continue;
            try {
                Hooks.MODS.add((Mod) Class.forName(m.entry, true, lcl).getDeclaredConstructor().newInstance());
            } catch (Throwable e) {
                System.err.println("[loader] мод " + m.id + ": не создать " + m.entry + ": " + e);
            }
        }

        if (verify) {
            System.exit(Verify.run(lcl, mods) ? 0 : 1);
        }

        Hooks.preLaunch();
        System.out.println("[loader] запуск " + target);
        Join.boot("загрузчик: запуск игры");
        Class.forName(target, false, lcl).getMethod("main", String[].class).invoke(null, (Object) mcArgs.toArray(new String[0]));
    }

    static String opt(List<String> args, String key, String def) {
        int i = args.indexOf(key);
        return i >= 0 && i + 1 < args.size() ? args.get(i + 1) : def;
    }

    static void mergeArgs(List<String> into, String[] extra) {
        if (extra == null) return;
        for (int i = 0; i < extra.length; i++) {
            String a = extra[i];
            boolean hasValue = a.startsWith("--") && i + 1 < extra.length && !extra[i + 1].startsWith("--");
            if (a.startsWith("--") && into.contains(a)) {
                if (hasValue) i++;
                continue;
            }
            into.add(a);
            if (hasValue) into.add(extra[++i]);
        }
    }

    static List<ModInfo> discover(File dir, LaunchClassLoader lcl) {
        List<ModInfo> out = new ArrayList<ModInfo>();
        File[] files = dir.listFiles();
        if (files == null) return out;
        Arrays.sort(files);
        Gson gson = new Gson();
        for (File f : files) {
            if (!f.getName().endsWith(".jar")) continue;
            try {
                ZipFile z = new ZipFile(f);
                try {
                    ZipEntry e = z.getEntry("mod.json");
                    if (e == null) {
                        System.err.println("[loader] " + f.getName() + ": нет mod.json — пропускаю");
                        continue;
                    }
                    Reader r = new InputStreamReader(z.getInputStream(e), "UTF-8");
                    ModInfo info = gson.fromJson(r, ModInfo.class);
                    if (info.transformers == null) info.transformers = new ArrayList<String>();
                    if (info.tweakers == null) info.tweakers = new ArrayList<String>();
                    info.file = f;
                    lcl.addURL(f.toURI().toURL());
                    out.add(info);
                    System.out.println("[loader] мод " + info.id + " " + info.version + " (" + f.getName() + ")");
                } finally {
                    z.close();
                }
            } catch (Exception ex) {
                System.err.println("[loader] " + f.getName() + ": " + ex);
            }
        }
        return out;
    }

    private Main() {}
}
