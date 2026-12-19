package honoka.loader26;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import honoka.loader26.PatchesCham.Kind;
import honoka.loader26.PatchesCham.Patch;

/**
 * Правки ASM окон «Хамелеона» (пакет W2-cham-ui): камера раскраски (орбита вокруг себя, Mc189Cam.orient), мышь у
 * круглого меню поз (курсор меню, а не поворот головы; клик — выбрать), матрица своего тела для луча по себе
 * (Cam.body). Вставки — как PatchesCham (тот же движок), вход — ChamUi. Выключить: -Dhoka26.off=<id>.
 * Проверка без окна — ChamUiCheck (все правки на client-26.4.1.jar + CheckClassAdapter).
 */
public final class PatchesChamUi implements ClassFileTransformer {
    static final String HOOK = "honoka/loader26/ChamUi";
    static final String MC = "net/minecraft/";

    static final List<Patch> PATCHES = List.of(
        // раскраска: вид со стороны вокруг себя (после того, как игра поставила камеру; до отсечения — prepareCullFrustum)
        new Patch("chamUiCam", MC + "client/Camera", "alignWithEntity", "(F)V", Kind.EXIT, "camera",
            "(L" + MC + "client/Camera;F)V", new int[] {0, 1}, ""),
        // меню поз: мышь водит курсор меню, голова не крутится
        new Patch("chamUiTurn", MC + "client/MouseHandler", "turnPlayer", "(D)V", Kind.GUARD, "turn",
            "(L" + MC + "client/MouseHandler;)Z", new int[] {0}, ""),
        // меню поз: клик — выбрать (в игру не уходит)
        new Patch("chamUiClick", MC + "client/MouseHandler", "onButton", "(JL" + MC + "client/input/MouseButtonInfo;I)V", Kind.GUARD,
            "button", "(L" + MC + "client/input/MouseButtonInfo;I)Z", new int[] {2, 3}, ""),
        // матрица своего тела (после позы и 0,9375) — луч с экрана в себя
        new Patch("chamUiBody", MC + "client/renderer/entity/player/AvatarRenderer", "scale",
            "(" + PatchesCham.AVATAR_STATE + PatchesCham.POSE_STACK + ")V", Kind.EXIT, "body",
            "(" + PatchesCham.AVATAR_STATE + PatchesCham.POSE_STACK + ")V", new int[] {1, 2}, ""));

    final Set<String> off = ConcurrentHashMap.newKeySet();
    final Set<String> applied = ConcurrentHashMap.newKeySet();
    final boolean logging;

    PatchesChamUi(Set<String> off, boolean logging) {
        if (off != null) this.off.addAll(off);
        this.off.addAll(Arrays.asList(System.getProperty("hoka26.off", "").split(",")));
        this.off.remove("");
        this.logging = logging;
    }

    /** Из Agent.premain — после PatchesCham. */
    static void install(Instrumentation inst, Set<String> off) {
        var t = new PatchesChamUi(off, true);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (var p : PATCHES) if (!t.applied.contains(p.id()) && !t.off.contains(p.id()))
                Log.line("правка " + p.id() + " НЕ применена: класс " + p.owner() + " не загружался");
        }, "Honoka cham-ui log"));
        inst.addTransformer(t);
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> cls, java.security.ProtectionDomain domain, byte[] bytes) {
        if (name == null) return null;
        byte[] result = null;
        for (Patch p : PATCHES) {
            if (!p.owner().equals(name) || off.contains(p.id())) continue;
            try {
                ClassNode node = new ClassNode();
                new ClassReader(result == null ? bytes : result).accept(node, 0);
                MethodNode m = node.methods.stream().filter(x -> x.name.equals(p.method()) && x.desc.equals(p.desc())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("нет метода " + p.method() + p.desc()));
                int n = PatchesCham.apply(p, m, HOOK);
                if (n == 0) throw new IllegalStateException("нет места вставки");
                ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(w);
                result = w.toByteArray();
                applied.add(p.id());
                if (logging) Log.line("правка " + p.id() + " → " + name + "." + p.method() + ", вставок " + n);
            } catch (Throwable e) {
                off.add(p.id());
                System.err.println("Disabled " + p.id() + ": " + e);
                if (logging) Log.error("правка " + p.id() + " выключена (" + name + ")", e);
            }
        }
        return result;
    }
}
