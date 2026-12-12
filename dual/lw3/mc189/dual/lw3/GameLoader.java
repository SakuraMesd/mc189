package mc189.dual.lw3;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.CodeSource;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarFile;
import java.util.zip.ZipEntry;

/** Классы настоящей 1.21.11 (и её библиотек, кроме LWJGL — она одна на всех, у родителя). */
final class GameLoader extends URLClassLoader {
    static {
        ClassLoader.registerAsParallelCapable();
    }

    private record Src(JarFile jar, CodeSource code) {}

    private final List<Src> src = new ArrayList<>();
    /** вызовы GLFW, которые идут к нам */
    private final Set<String> hooks = new HashSet<>();
    private static final byte[] GLFW = "org/lwjgl/glfw/GLFW".getBytes(StandardCharsets.US_ASCII);

    GameLoader(List<Path> cp, ClassLoader parent) throws IOException {
        super(urls(cp), parent);
        for (Path p : cp) src.add(new Src(new JarFile(p.toFile(), false), new CodeSource(p.toUri().toURL(), (Certificate[]) null)));
        for (var m : Hook21.class.getDeclaredMethods()) if (m.getName().startsWith("glfw")) hooks.add(m.getName());
    }

    private static URL[] urls(List<Path> cp) throws MalformedURLException {
        URL[] u = new URL[cp.size()];
        for (int i = 0; i < u.length; i++) u[i] = cp.get(i).toUri().toURL();
        return u;
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String path = name.replace('.', '/') + ".class";
        for (Src s : src) {
            ZipEntry e = s.jar.getEntry(path);
            if (e == null) continue;
            try (var in = s.jar.getInputStream(e)) {
                byte[] b = patch(name, in.readAllBytes());
                int dot = name.lastIndexOf('.');
                if (dot > 0 && getDefinedPackage(name.substring(0, dot)) == null) {
                    try {
                        definePackage(name.substring(0, dot), null, null, null, null, null, null, null);
                    } catch (IllegalArgumentException ignored) { // успел другой поток
                    }
                }
                return defineClass(name, b, 0, b.length, s.code);
            } catch (IOException ex) {
                throw new ClassNotFoundException(name, ex);
            }
        }
        throw new ClassNotFoundException(name);
    }

    /** Загрузить класс и проверить его байт-код. */
    void link(String name) throws ClassNotFoundException {
        resolveClass(loadClass(name));
    }

    private byte[] patch(String name, byte[] b) {
        boolean main = name.equals("gfj"); // Minecraft
        if (name.equals("akj")) return intention(b);
        if (!main && !has(b, GLFW)) return b;
        ClassReader r = new ClassReader(b);
        ClassWriter w = new ClassWriter(r, main ? ClassWriter.COMPUTE_MAXS : 0);
        boolean[] done = new boolean[1];
        r.accept(new ClassVisitor(Opcodes.ASM9, w) {
            @Override
            public MethodVisitor visitMethod(int acc, String mn, String md, String sig, String[] ex) {
                boolean destroy = main && mn.equals("r") && md.equals("()V");
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(acc, mn, md, sig, ex)) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        if (!destroy) return;
                        done[0] = true;
                        Label go = new Label();
                        super.visitVarInsn(Opcodes.ALOAD, 0);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "mc189/dual/lw3/Hook21", "suspend", "(Ljava/lang/Object;)Z", false);
                        super.visitJumpInsn(Opcodes.IFEQ, go);
                        super.visitInsn(Opcodes.RETURN);
                        super.visitLabel(go);
                        super.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
                        super.visitInsn(Opcodes.NOP); // чтобы кадр не совпал со следующим
                    }

                    @Override
                    public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                        if (op == Opcodes.INVOKESTATIC && owner.equals("org/lwjgl/glfw/GLFW") && hooks.contains(n)) owner = "mc189/dual/lw3/Hook21";
                        super.visitMethodInsn(op, owner, n, d, itf);
                    }
                };
            }
        }, 0);
        if (main && !done[0]) throw new IllegalStateException("1.21.11: не нашёл Minecraft.destroy");
        return w.toByteArray();
    }

    /**
     * ClientIntentionPacket (akj) — рукопожатие: в начале конструктора (int, String host, int, ClientIntent)
     * host = Hook21.host(host, port). На сервер режима вместо адреса уходит пропуск (docs/DUAL.md).
     */
    private static byte[] intention(byte[] b) {
        ClassReader r = new ClassReader(b);
        ClassWriter w = new ClassWriter(r, ClassWriter.COMPUTE_MAXS);
        boolean[] done = new boolean[1];
        r.accept(new ClassVisitor(Opcodes.ASM9, w) {
            @Override
            public MethodVisitor visitMethod(int acc, String mn, String md, String sig, String[] ex) {
                MethodVisitor mv = super.visitMethod(acc, mn, md, sig, ex);
                if (!mn.equals("<init>") || !md.startsWith("(ILjava/lang/String;I")) return mv;
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override
                    public void visitCode() {
                        super.visitCode();
                        done[0] = true;
                        super.visitVarInsn(Opcodes.ALOAD, 2);
                        super.visitVarInsn(Opcodes.ILOAD, 3);
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, "mc189/dual/lw3/Hook21", "host", "(Ljava/lang/String;I)Ljava/lang/String;", false);
                        super.visitVarInsn(Opcodes.ASTORE, 2);
                    }
                };
            }
        }, 0);
        if (!done[0]) throw new IllegalStateException("1.21.11: не нашёл конструктор ClientIntentionPacket");
        return w.toByteArray();
    }

    private static boolean has(byte[] b, byte[] s) {
        outer:
        for (int i = 0; i <= b.length - s.length; i++) {
            for (int j = 0; j < s.length; j++) if (b[i + j] != s[j]) continue outer;
            return true;
        }
        return false;
    }
}
