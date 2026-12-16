package mc189.dual;

import mc189.dual.api.Host;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;

/** Загрузчик LWJGL 3 и окна: отдельный от LWJGL 2 (имена классов совпадают, пересекаться им нельзя). */
public final class Boot {
    private static Host host;

    public static synchronized Host host() {
        if (host != null) return host;
        try {
            List<URL> lw3 = new ArrayList<URL>();
            String conf = System.getProperty("mc189.dual.conf");
            if (conf == null) throw new IllegalStateException("нет -Dmc189.dual.conf");
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(conf), "UTF-8"));
            try {
                for (String l; (l = r.readLine()) != null; ) if (l.startsWith("lw3=")) lw3.add(new File(l.substring(4)).toURI().toURL());
            } finally {
                r.close();
            }
            ClassLoader platform = (ClassLoader) ClassLoader.class.getMethod("getPlatformClassLoader").invoke(null);
            final ClassLoader own = Boot.class.getClassLoader();
            ClassLoader cl = new URLClassLoader(lw3.toArray(new URL[0]), platform) {
                @Override
                protected Class<?> findClass(String n) throws ClassNotFoundException {
                    // Switch — общий: через него 26.3 говорит лобби, в какой режим идти (Hook26.after)
                    return n.startsWith("mc189.dual.api.") || n.equals("mc189.dual.Switch") ? own.loadClass(n) : super.findClass(n);
                }
            };
            host = (Host) Class.forName("mc189.dual.lw3.HostImpl", true, cl).getDeclaredConstructor().newInstance();
            return host;
        } catch (Exception e) {
            throw new RuntimeException("окно LWJGL 3 не загрузилось: " + e, e);
        }
    }

    private Boot() {}
}
