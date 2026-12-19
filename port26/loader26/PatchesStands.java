package honoka.loader26;

import java.lang.instrument.*;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Правки стоек (пакет W3-stands-fit), свой преобразователь, как PatchesItems: слои вещи в руке и на голове стойки
 * применяют fit (Stands, как Fit в HokaStand 1.8.9). Вход метода слоя — Stands.handIn/headIn (поза сдвинута, сустав,
 * может быть, отвязан), каждый return — Stands.out (всё обратно). Выключить: -Dhoka26.off=standsHand,standsHead.
 */
final class PatchesStands implements ClassFileTransformer {
    /** in — вход метода, out — перед каждым return; args — что положить на стек: a&lt;n&gt; — ALOAD n */
    record Patch(String id, String owner, String method, String desc, String in, String inSig, String[] inArgs, String outArg) {}

    static final String ST = "honoka/loader26/Stands", PS = "Lcom/mojang/blaze3d/vertex/PoseStack;",
        COLL = "Lnet/minecraft/client/renderer/SubmitNodeCollector;", LAYER = "Lnet/minecraft/client/renderer/entity/layers/RenderLayer;",
        STATE = "Lnet/minecraft/client/renderer/entity/state/";
    static final List<Patch> PATCHES = List.of(
        new Patch("standsHand", "net/minecraft/client/renderer/entity/layers/ItemInHandLayer", "submitArmWithItem",
            "(" + STATE + "ArmedEntityRenderState;Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lnet/minecraft/world/item/ItemStack;"
                + "Lnet/minecraft/world/entity/HumanoidArm;" + PS + COLL + "I)V",
            "handIn", "(" + LAYER + STATE + "ArmedEntityRenderState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/HumanoidArm;" + PS + ")V",
            new String[] {"a0", "a1", "a3", "a4", "a5"}, "a5"),
        new Patch("standsHead", "net/minecraft/client/renderer/entity/layers/CustomHeadLayer", "submit",
            "(" + PS + COLL + "I" + STATE + "LivingEntityRenderState;FF)V",
            "headIn", "(" + LAYER + STATE + "LivingEntityRenderState;" + PS + ")V", new String[] {"a0", "a4", "a1"}, "a1"));

    static PatchesStands installed;
    final Set<String> off, applied = java.util.concurrent.ConcurrentHashMap.newKeySet();

    PatchesStands(Set<String> off) {
        this.off = new HashSet<>(off);
        this.off.addAll(Arrays.asList(System.getProperty("hoka26.off", "").split(",")));
    }

    static void install(Instrumentation inst, Set<String> off) {
        var t = new PatchesStands(off);
        installed = t;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (var p : PATCHES) if (!t.applied.contains(p.id()) && !t.off.contains(p.id()))
                Log.line("правка " + p.id() + " НЕ применена: класс " + p.owner() + " не загружался");
        }, "Honoka stands log"));
        inst.addTransformer(t);
    }

    /** Вставок в методе: вход + по одной перед каждым return. */
    static int apply(Patch p, MethodNode m) {
        var in = new InsnList();
        for (String a : p.inArgs()) in.add(new VarInsnNode(ALOAD, Integer.parseInt(a.substring(1))));
        in.add(new MethodInsnNode(INVOKESTATIC, ST, p.in(), p.inSig(), false));
        int n = 0;
        for (AbstractInsnNode i : m.instructions.toArray()) {
            if (i.getOpcode() != RETURN) continue;
            var out = new InsnList();
            out.add(new VarInsnNode(ALOAD, Integer.parseInt(p.outArg().substring(1))));
            out.add(new MethodInsnNode(INVOKESTATIC, ST, "out", "(" + PS + ")V", false));
            m.instructions.insertBefore(i, out);
            n++;
        }
        if (n == 0) return 0;
        m.instructions.insert(in);
        return n + 1;
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> cls, java.security.ProtectionDomain domain, byte[] bytes) {
        if (name == null || PATCHES.stream().noneMatch(p -> p.owner().equals(name))) return null;
        try {
            var node = new ClassNode();
            new ClassReader(bytes).accept(node, 0);
            var done = new TreeMap<String, Integer>();
            for (var p : PATCHES) {
                if (!p.owner().equals(name) || off.contains(p.id())) continue;
                try {
                    MethodNode m = node.methods.stream().filter(x -> x.name.equals(p.method()) && x.desc.equals(p.desc())).findFirst()
                        .orElseThrow(() -> new IllegalStateException("нет метода " + p.method() + p.desc()));
                    int n = apply(p, m);
                    if (n == 0) throw new IllegalStateException("нет места для вставки");
                    done.put(p.id(), n);
                } catch (RuntimeException e) {
                    off.add(p.id());
                    Log.error("правка " + p.id() + " выключена (" + name + ")", e);
                }
            }
            if (done.isEmpty()) return null;
            var w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            node.accept(w);
            byte[] out = w.toByteArray();
            for (var e : done.entrySet()) {
                applied.add(e.getKey());
                Log.line("правка " + e.getKey() + " → " + name + ", вставок " + e.getValue());
            }
            return out;
        } catch (Throwable e) {
            Log.error("правки стоек в " + name, e);
            return null;
        }
    }
}
