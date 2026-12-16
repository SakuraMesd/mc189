package net.minecraft.launchwrapper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.security.CodeSource;
import java.security.cert.Certificate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;

/**
 * Загрузчик классов игры: читает байты классов, прогоняет через трансформеры и определяет их.
 * API совпадает с LaunchWrapper 1.12, но работает и на Java 9+ (в т.ч. 25).
 *
 * Быстрый старт (docs/FAST-START.md З2): байты классов читаются напрямую из своих JarFile без проверки подписи
 * (verify=false), один поиск на класс. Раньше на каждый класс шли JarURLConnection → getManifest() (у 1.8.9.jar
 * MANIFEST.MF 580 КБ — URLJarFile копирует его при каждом вызове) → getCodeSigners() и второй поиск ресурса для
 * байтов: −50 % времени загрузки классов. Подписантов в CodeSource нет (SecurityManager не используется, OptiFine
 * их не читает). Классы игры ищутся сначала у себя, без запроса платформенного загрузчика (~1000 лишних
 * ClassNotFoundException); java.*, javax.*, исключения и прочее платформенное — как раньше, сначала у родителя.
 */
public class LaunchClassLoader extends URLClassLoader {
    private final List<URL> sources;
    private final ClassLoader parent = getClass().getClassLoader();
    private final List<IClassTransformer> transformers = new ArrayList<IClassTransformer>(2);
    private final Map<String, Class<?>> cachedClasses = new ConcurrentHashMap<String, Class<?>>();
    private final Set<String> invalidClasses = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final Set<String> classLoaderExceptions = new HashSet<String>();
    private final Set<String> transformerExceptions = new HashSet<String>();
    private IClassNameTransformer renameTransformer;
    /** те же источники, что у URLClassLoader, в том же порядке: свой JarFile или папка */
    private final List<Source> fast = new CopyOnWriteArrayList<Source>();
    /** имена, которые могут быть у платформенного загрузчика: их сначала спрашиваем у родителя (как раньше) */
    private static final String[] PLATFORM = {"java.", "javax.", "jdk.", "sun.", "com.sun.", "org.w3c.", "org.xml.", "org.ietf.", "org.jcp.", "netscape."};

    public LaunchClassLoader(URL[] sources) {
        super(sources, platformLoader());
        this.sources = new ArrayList<URL>(Arrays.asList(sources));
        for (URL u : sources) fast.add(Source.of(u));
        addClassLoaderExclusion("java.");
        addClassLoaderExclusion("javax.");
        addClassLoaderExclusion("jdk.");
        addClassLoaderExclusion("sun.");
        addClassLoaderExclusion("com.sun.");
        addClassLoaderExclusion("org.lwjgl.");
        addClassLoaderExclusion("org.apache.logging.");
        addClassLoaderExclusion("net.minecraft.launchwrapper.");
        addClassLoaderExclusion("mc189.loader.");
        addClassLoaderExclusion("mc189.api.");
        addTransformerExclusion("argo.");
        addTransformerExclusion("org.objectweb.asm.");
        addTransformerExclusion("com.google.common.");
        addTransformerExclusion("org.bouncycastle.");
    }

    /** На Java 9+ родитель — платформенный загрузчик (java.sql и пр.), на Java 8 — bootstrap. */
    private static ClassLoader platformLoader() {
        try {
            return (ClassLoader) ClassLoader.class.getMethod("getPlatformClassLoader").invoke(null);
        } catch (Exception e) {
            return null;
        }
    }

    public void registerTransformer(String transformerClassName) {
        try {
            IClassTransformer t = (IClassTransformer) loadClass(transformerClassName).getDeclaredConstructor().newInstance();
            transformers.add(t);
            if (t instanceof IClassNameTransformer && renameTransformer == null) {
                renameTransformer = (IClassNameTransformer) t;
            }
        } catch (Exception e) {
            System.err.println("[loader] не удалось подключить трансформер " + transformerClassName + ": " + e);
        }
    }

    private static boolean platformName(String name) {
        for (String p : PLATFORM) {
            if (name.startsWith(p)) return true;
        }
        return false;
    }

    /** Классы игры — сначала свои (findClass), платформенные — как в URLClassLoader (родитель первым). */
    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (platformName(name)) return super.loadClass(name, resolve);
        synchronized (getClassLoadingLock(name)) {
            Class<?> c = findLoadedClass(name);
            if (c == null) {
                try {
                    c = findClass(name);
                } catch (ClassNotFoundException e) {
                    // нет у нас — может быть у родителя (как раньше; findClass второй раз отвечает сразу по invalidClasses)
                    return super.loadClass(name, resolve);
                }
            }
            if (resolve) resolveClass(c);
            return c;
        }
    }

    @Override
    public Class<?> findClass(final String name) throws ClassNotFoundException {
        if (invalidClasses.contains(name)) throw new ClassNotFoundException(name);
        for (String ex : classLoaderExceptions) {
            if (name.startsWith(ex)) return parent.loadClass(name);
        }
        Class<?> cached = cachedClasses.get(name);
        if (cached != null) return cached;

        for (String ex : transformerExceptions) {
            if (name.startsWith(ex)) {
                try {
                    Class<?> c = super.findClass(name);
                    cachedClasses.put(name, c);
                    return c;
                } catch (ClassNotFoundException e) {
                    invalidClasses.add(name);
                    throw e;
                }
            }
        }

        try {
            String transformedName = transformName(name);
            cached = cachedClasses.get(transformedName);
            if (cached != null) return cached;
            String untransformedName = untransformName(name);

            Found f = find(untransformedName);
            byte[] basic = f == null ? null : f.bytes;
            byte[] bytes = runTransformers(untransformedName, transformedName, basic);
            if (bytes == null) throw new ClassNotFoundException(name);
            CodeSource cs = f == null ? null : new CodeSource(f.src.url, (Certificate[]) null);
            Class<?> c = defineClass(transformedName, bytes, 0, bytes.length, cs);
            cachedClasses.put(transformedName, c);
            return c;
        } catch (ClassNotFoundException e) {
            invalidClasses.add(name);
            throw e;
        } catch (Throwable e) {
            invalidClasses.add(name);
            throw new ClassNotFoundException(name, e);
        }
    }

    private String untransformName(String name) {
        return renameTransformer != null ? renameTransformer.unmapClassName(name) : name;
    }

    private String transformName(String name) {
        return renameTransformer != null ? renameTransformer.remapClassName(name) : name;
    }

    private byte[] runTransformers(String name, String transformedName, byte[] basic) {
        for (IClassTransformer t : transformers) {
            basic = t.transform(name, transformedName, basic);
        }
        return basic;
    }

    @Override
    public void addURL(URL url) {
        super.addURL(url);
        sources.add(url);
        fast.add(Source.of(url));
        index = null;
    }

    // ---------- ресурсы assets/… (docs/FAST-START.md, раунд 2) ----------
    // Игра на старте спрашивает тысячи файлов (каждый звук, модель, картинка, .mcmeta), чаще всего — которых в jar нет.
    // URLClassLoader на каждый вопрос обходит все ~40 jar и проверяет подписи. Указатель «путь → источник» строится один
    // раз; порядок источников прежний — первый в classpath главнее.

    /** null — ещё не строили; сбрасывается, когда classpath меняется */
    private volatile Map<String, Source> index;
    /** есть источник, который в указатель не внести (не файл): промах — спросить по-старому */
    private volatile boolean blind;
    private static final boolean INDEXED = !"0".equals(System.getProperty("mc189.resindex"));

    private Map<String, Source> index() {
        Map<String, Source> m = index;
        if (m != null) return m;
        synchronized (fast) {
            if (index != null) return index;
            long t = System.nanoTime();
            m = new HashMap<String, Source>(32768);
            blind = false;
            for (Source s : fast) if (!s.list(m)) blind = true;
            index = m;
            System.out.println("[loader] указатель ресурсов: " + m.size() + " за " + (System.nanoTime() - t) / 1000000 + " мс");
            return m;
        }
    }

    /** Источник ресурса; null — нет в указателе. Имена с заглавными и «..» — по-старому. */
    private static boolean plain(String name) {
        if (!INDEXED || !name.startsWith("assets/")) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '/' || c == '_' || c == '-' || c == '.')) return false;
        }
        return !name.contains("..") && !name.contains("//");
    }

    @Override
    public URL getResource(String name) {
        if (!plain(name)) return super.getResource(name);
        Source s = index().get(name);
        if (s == null) return blind || name.endsWith("/") ? super.getResource(name) : null;
        try {
            return s.dir ? new File(s.file, name).toURI().toURL() : new URL("jar:" + s.url + "!/" + name);
        } catch (java.net.MalformedURLException e) {
            return super.getResource(name);
        }
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        if (!plain(name)) return super.getResourceAsStream(name);
        Source s = index().get(name);
        if (s == null) return blind ? super.getResourceAsStream(name) : null;
        try {
            byte[] b = s.read(name, this);
            if (b != null) return new java.io.ByteArrayInputStream(b);
        } catch (IOException e) {
            System.err.println("[loader] " + name + ": " + e);
        }
        return super.getResourceAsStream(name);
    }

    public List<URL> getSources() { return sources; }

    public List<IClassTransformer> getTransformers() { return Collections.unmodifiableList(transformers); }

    public void addClassLoaderExclusion(String toExclude) { classLoaderExceptions.add(toExclude); }

    public void addTransformerExclusion(String toExclude) { transformerExceptions.add(toExclude); }

    public byte[] getClassBytes(String name) throws IOException {
        Found f = find(name);
        return f == null ? null : f.bytes;
    }

    /** Байты класса и откуда он (первый источник по порядку classpath, как findResource). */
    private Found find(String name) throws IOException {
        if (name.indexOf('.') == -1) {
            for (String reserved : new String[] {"CON", "PRN", "AUX", "NUL"}) {
                if (name.toUpperCase(Locale.ENGLISH).startsWith(reserved)) {
                    Found d = find("_" + name);
                    if (d != null) return d;
                }
            }
        }
        String path = name.replace('.', '/') + ".class";
        for (Source s : fast) {
            byte[] b = s.read(path, this);
            if (b != null) return new Found(s, b);
        }
        return null;
    }

    public void clearNegativeEntries(Set<String> entriesToClear) { invalidClasses.removeAll(entriesToClear); }

    private static final class Found {
        final Source src;
        final byte[] bytes;
        Found(Source src, byte[] bytes) { this.src = src; this.bytes = bytes; }
    }

    /** Источник классов: jar (свой JarFile без проверки подписи), папка, или «как раньше» через URLClassLoader. */
    private static final class Source {
        final URL url;
        final File file;
        final boolean dir;
        private volatile JarFile jar;
        /** multi-release jar или не file: — читать через URLClassLoader (версии классов выбирает JDK) */
        private volatile boolean slow;
        /** папки: каких подпапок нет (чтобы не спрашивать диск на каждый класс) */
        private final Map<String, Boolean> dirs = new ConcurrentHashMap<String, Boolean>();

        private Source(URL url, File file, boolean dir, boolean slow) {
            this.url = url;
            this.file = file;
            this.dir = dir;
            this.slow = slow;
        }

        static Source of(URL u) {
            if (!"file".equals(u.getProtocol())) return new Source(u, null, false, true);
            File f;
            try {
                f = new File(u.toURI());
            } catch (Exception e) {
                f = new File(u.getPath());
            }
            return new Source(u, f, f.isDirectory(), false);
        }

        /** Внести свои assets/… в указатель (что уже есть — главнее); false — перечислить нельзя. */
        boolean list(Map<String, Source> m) {
            if (file == null) return false;
            if (dir) {
                walk(new File(file, "assets"), "assets/", m);
                return true;
            }
            if (!file.isFile()) return true; // нет файла — нет и ресурсов
            JarFile j = open();
            boolean own = j == null; // multi-release и прочее «медленное»: имена прочитать можно и так
            try {
                if (own) j = new JarFile(file, false);
                for (Enumeration<java.util.jar.JarEntry> e = j.entries(); e.hasMoreElements(); ) {
                    String n = e.nextElement().getName();
                    if (n.startsWith("assets/") && !n.endsWith("/") && !m.containsKey(n)) m.put(n, this);
                }
                if (own) j.close();
                return true;
            } catch (IOException e) {
                return false;
            }
        }

        private void walk(File d, String at, Map<String, Source> m) {
            File[] l = d.listFiles();
            if (l == null) return;
            for (File f : l) {
                String n = at + f.getName();
                if (f.isDirectory()) walk(f, n + "/", m);
                else if (!m.containsKey(n)) m.put(n, this);
            }
        }

        byte[] read(String path, LaunchClassLoader cl) throws IOException {
            if (slow) return cl.readSlow(this, path);
            if (dir) {
                int i = path.lastIndexOf('/');
                String pkg = i < 0 ? "" : path.substring(0, i);
                Boolean has = dirs.get(pkg);
                if (has == null) {
                    has = new File(file, pkg).isDirectory();
                    dirs.put(pkg, has);
                }
                if (!has) return null;
                File f = new File(file, path);
                if (!f.isFile()) return null;
                InputStream in = new java.io.FileInputStream(f);
                try {
                    return readAll(in, (int) f.length());
                } finally {
                    in.close();
                }
            }
            JarFile j = open();
            if (j == null) return slow ? cl.readSlow(this, path) : null;
            ZipEntry e = j.getEntry(path);
            if (e == null) return null;
            InputStream in = j.getInputStream(e);
            try {
                return readAll(in, (int) e.getSize());
            } finally {
                in.close();
            }
        }

        private JarFile open() {
            JarFile j = jar;
            if (j != null) return j;
            synchronized (this) {
                if (jar != null) return jar;
                if (slow || !file.isFile()) return null;
                try {
                    j = new JarFile(file, false);
                    Manifest m = j.getManifest();
                    if (m != null && "true".equalsIgnoreCase(m.getMainAttributes().getValue(new Attributes.Name("Multi-Release")))) {
                        j.close();
                        slow = true;
                        return null;
                    }
                    jar = j;
                    return j;
                } catch (IOException e) {
                    slow = true; // не открылся сам — пусть решает URLClassLoader (как раньше)
                    return null;
                }
            }
        }
    }

    /** Старый путь для особых источников: ресурс через URLClassLoader, но только если он из этого источника. */
    private byte[] readSlow(Source s, String path) throws IOException {
        URL res = findResource(path);
        if (res == null) return null;
        String r = res.toString(), base = s.url.toString();
        if (!r.startsWith(base) && !r.startsWith("jar:" + base + "!/")) return null;
        InputStream in = res.openStream();
        try {
            return readAll(in, -1);
        } finally {
            in.close();
        }
    }

    private static byte[] readAll(InputStream in, int size) throws IOException {
        if (size >= 0) {
            byte[] b = new byte[size];
            int off = 0;
            while (off < size) {
                int n = in.read(b, off, size - off);
                if (n < 0) break;
                off += n;
            }
            int extra = off == size ? in.read() : -1;
            if (off == size && extra < 0) return b;
            // размер в записи неверный — дочитать как поток
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(off, 64) * 2);
            out.write(b, 0, off);
            if (extra >= 0) out.write(extra);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    static { registerAsParallelCapable(); }
}
