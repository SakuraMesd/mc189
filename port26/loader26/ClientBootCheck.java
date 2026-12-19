package honoka.loader26;

import java.util.*;

/**
 * Проверка без окна для `Cadance26 --prepare-only --verify` (как --mc189-verify 1.8.9, Verify.java): та же команда, что у
 * игры (-javaagent loader26, -cp, ключи), только вместо net.minecraft.client.main.Main — этот класс. Загрузка игры
 * (Bootstrap со своими блоками), все классы client.jar через правки загрузчика, правленые классы — ещё и проверка JVM
 * (VerifyError), каждая включённая правка применена. Окно игры не открывается. Код выхода — число ошибок (0 — верно).
 */
public final class ClientBootCheck {
    /** Наборы правок с полями PATCHES (id(), owner()) и applied/off у экземпляра installed. */
    static final Class<?>[] SETS = {PatchesBench.class, PatchesBlocks.class, PatchesCham.class, PatchesChamUi.class,
        PatchesMods.class, PatchesItems.class, PatchesStands.class};

    public static void main(String[] args) throws Exception {
        var agent = Agent.installed;
        if (agent == null) { say("ОШИБКА: запуск без -javaagent загрузчика"); System.exit(1); }
        long t0 = System.nanoTime();
        int fail = 0;
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        say("загрузка игры (Bootstrap, свои блоки) — верно");
        var loader = ClientBootCheck.class.getClassLoader();
        var src = net.minecraft.client.main.Main.class.getProtectionDomain().getCodeSource();
        if (src == null) { say("ОШИБКА: client.jar не найден в -cp"); System.exit(1); }
        var client = java.nio.file.Path.of(src.getLocation().toURI());
        // владельцы правок: их классы ещё и связать (проверка байткода JVM без статической инициализации)
        Set<String> owners = new HashSet<>();
        for (var p : Agent.patches) owners.add(p.owner());
        for (var c : SETS) {
            for (var p : (List<?>) field(c, null, "PATCHES")) owners.add((String) call(p, "owner"));
        }
        int ok = 0, linked = 0;
        try (var jar = new java.util.jar.JarFile(client.toFile())) {
            for (var en = jar.entries(); en.hasMoreElements(); ) {
                String n = en.nextElement().getName();
                if (!n.endsWith(".class") || n.startsWith("META-INF/")) continue;
                String internal = n.substring(0, n.length() - 6);
                try {
                    Class<?> c = Class.forName(internal.replace('/', '.'), false, loader);
                    ok++;
                    if (owners.contains(internal)) { c.getDeclaredMethods(); linked++; } // связывание = проверка JVM
                } catch (Throwable e) {
                    fail++;
                    if (fail <= 15) say("ОШИБКА: не загрузился " + internal + ": " + e);
                }
            }
        }
        for (String o : owners) { // правки в библиотеках (не client.jar)
            try {
                Class<?> c = Class.forName(o.replace('/', '.'), false, loader);
                if (c.getProtectionDomain().getCodeSource() == null || !c.getProtectionDomain().getCodeSource().equals(src)) {
                    c.getDeclaredMethods(); linked++;
                }
            } catch (Throwable e) { fail++; say("ОШИБКА: не загрузился " + o + ": " + e); }
        }
        say("классов client.jar загружено " + ok + ", правленых связано " + linked + " из " + owners.size());
        int on = 0;
        for (var p : Agent.patches) {
            if (agent.off.contains(p.id())) continue;
            on++;
            if (!agent.applied.contains(p.id())) { fail++; say("ОШИБКА: правка " + p.id() + " не применена (" + p.owner() + ")"); }
        }
        for (var c : SETS) {
            Object t = field(c, null, "installed");
            if (t == null) continue; // набор без installed (Cham, ChamUi, Mods): применение видно только в журнале игры
            @SuppressWarnings("unchecked") var applied = (Set<String>) field(c, t, "applied");
            Set<?> off = hasField(c, "off") ? (Set<?>) field(c, t, "off") : agent.off;
            for (var p : (List<?>) field(c, null, "PATCHES")) {
                String id = (String) call(p, "id");
                if (off.contains(id) || agent.off.contains(id)) continue;
                on++;
                if (!applied.contains(id)) { fail++; say("ОШИБКА: правка " + id + " не применена (" + c.getSimpleName() + ")"); }
            }
        }
        say("включённых правок проверено " + on + ", выключены " + new TreeSet<>(agent.off));
        say("итог: " + (fail == 0 ? "верно" : "ошибок " + fail) + ", " + (System.nanoTime() - t0) / 1_000_000 + " мс");
        System.out.flush();
        Runtime.getRuntime().halt(Math.min(fail, 100)); // без хуков выхода игры: проверка окончена
    }

    static void say(String s) { System.out.println("[verify] " + s); }

    static boolean hasField(Class<?> c, String n) {
        try { c.getDeclaredField(n); return true; } catch (NoSuchFieldException e) { return false; }
    }

    static Object field(Class<?> c, Object o, String n) throws Exception {
        if (o == null && !hasField(c, n)) return null;
        var f = c.getDeclaredField(n);
        f.setAccessible(true);
        return f.get(o);
    }

    static Object call(Object o, String m) throws Exception {
        var x = o.getClass().getDeclaredMethod(m);
        x.setAccessible(true);
        return x.invoke(o);
    }
}
