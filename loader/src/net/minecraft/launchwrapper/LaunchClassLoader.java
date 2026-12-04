package net.minecraft.launchwrapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.JarFile;
import java.util.jar.JarEntry;

/**
 * Загрузчик классов игры: читает байты классов, прогоняет через трансформеры и определяет их.
 * API совпадает с LaunchWrapper 1.12, но работает и на Java 9+ (в т.ч. 25).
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

    public LaunchClassLoader(URL[] sources) {
        super(sources, platformLoader());
        this.sources = new ArrayList<URL>(Arrays.asList(sources));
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
            String path = untransformedName.replace('.', '/') + ".class";

            CodeSigner[] signers = null;
            URL codeUrl = null;
            URL res = findResource(path);
            if (res != null) {
                URLConnection conn = res.openConnection();
                if (conn instanceof JarURLConnection) {
                    JarURLConnection jc = (JarURLConnection) conn;
                    codeUrl = jc.getJarFileURL();
                    JarFile jf = jc.getJarFile();
                    if (jf != null && jf.getManifest() != null) {
                        JarEntry je = jf.getJarEntry(path);
                        if (je != null) signers = je.getCodeSigners();
                    }
                } else {
                    String s = res.toString();
                    codeUrl = new URL(s.substring(0, s.length() - path.length()));
                }
            }

            byte[] basic = getClassBytes(untransformedName);
            byte[] bytes = runTransformers(untransformedName, transformedName, basic);
            if (bytes == null) throw new ClassNotFoundException(name);
            CodeSource cs = codeUrl == null ? null : new CodeSource(codeUrl, signers);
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
    }

    public List<URL> getSources() { return sources; }

    public List<IClassTransformer> getTransformers() { return Collections.unmodifiableList(transformers); }

    public void addClassLoaderExclusion(String toExclude) { classLoaderExceptions.add(toExclude); }

    public void addTransformerExclusion(String toExclude) { transformerExceptions.add(toExclude); }

    public byte[] getClassBytes(String name) throws IOException {
        if (name.indexOf('.') == -1) {
            for (String reserved : new String[] {"CON", "PRN", "AUX", "NUL"}) {
                if (name.toUpperCase(Locale.ENGLISH).startsWith(reserved)) {
                    byte[] d = getClassBytes("_" + name);
                    if (d != null) return d;
                }
            }
        }
        URL res = findResource(name.replace('.', '/') + ".class");
        if (res == null) return null;
        InputStream in = res.openStream();
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    public void clearNegativeEntries(Set<String> entriesToClear) { invalidClasses.removeAll(entriesToClear); }

    static { registerAsParallelCapable(); }
}
