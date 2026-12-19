package honoka.loader26;

import java.lang.instrument.*;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Правки замера и автонастройки (пакет W2-perf), свой преобразователь, как PatchesBlocks:
 * perfFrame — кадр (Overlay.frame: время кадра, Quality, автосравнение, pilot), perfDraws — счёт вызовов отрисовки и смен
 * состояния (GLCount 1.8.9) по вызовам RenderPassBackend из FrontendRenderPass, perfSections — секции профайлера игры
 * (Perf.start/end 1.8.9 были вшиты в Profiler.startSection/endSection), perfOverlay — экран показателей F7 поверх
 * интерфейса, edgeFog — плавный край мира (Edge 1.8.9) в конце FogRenderer.setupFog.
 * Каждую можно выключить в honoka-perf.json ({"edgeFog":false}) или -Dhoka26.off=edgeFog.
 */
final class PatchesBench implements ClassFileTransformer {
    /** method == null — все методы класса */
    record Patch(String id, String owner, String method, String desc) {}
    static final String OV = "honoka/loader26/Overlay", PROF = "net/minecraft/util/profiling/InactiveProfiler",
        BACKEND = "com/mojang/renderpearl/backend/api/RenderPassBackend", GUI_X = "net/minecraft/client/gui/GuiGraphicsExtractor";
    static final List<Patch> PATCHES = List.of(
        new Patch("perfFrame", "net/minecraft/client/Minecraft", "renderFrame", "(Z)V"),
        new Patch("perfDraws", "com/mojang/renderpearl/frontend/FrontendRenderPass", null, null),
        new Patch("perfSections", PROF, "push", "(Ljava/lang/String;)V"),
        new Patch("perfSections", PROF, "push", "(Ljava/util/function/Supplier;)V"),
        new Patch("perfSections", PROF, "pop", "()V"),
        new Patch("perfSections", PROF, "popPush", "(Ljava/lang/String;)V"),
        new Patch("perfSections", PROF, "popPush", "(Ljava/util/function/Supplier;)V"),
        new Patch("perfOverlay", "net/minecraft/client/gui/Gui", "extractRenderState", "(Lnet/minecraft/client/DeltaTracker;ZZ)V"),
        new Patch("edgeFog", "net/minecraft/client/renderer/fog/FogRenderer", "setupFog",
            "(Lnet/minecraft/client/Camera;ILnet/minecraft/client/DeltaTracker;FLnet/minecraft/client/multiplayer/ClientLevel;Z)Lnet/minecraft/client/renderer/fog/FogData;"));
    static final Set<String> DRAW = Set.of("draw", "drawIndexed", "multiDraw", "multiDrawIndexed", "drawIndirect", "drawIndexedIndirect"),
        STATE = Set.of("setPipeline", "setUniform", "pushConstants", "setVertexBuffer", "setIndexBuffer", "enableScissor", "disableScissor", "setViewport");

    final Set<String> off, applied = java.util.concurrent.ConcurrentHashMap.newKeySet();
    final boolean logging;
    static PatchesBench installed;

    PatchesBench(Set<String> off, boolean logging) {
        this.off = off;
        this.logging = logging;
        for (var p : PATCHES) if (!PerfFlags.enabled(p.id())) off.add(p.id());
    }

    static void install(Instrumentation inst, Set<String> off) {
        var t = new PatchesBench(off, true);
        installed = t;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (var p : PATCHES) if (!t.applied.contains(p.id()) && !t.off.contains(p.id()))
                Log.line("правка " + p.id() + " НЕ применена: класс " + p.owner() + " не загружался");
        }, "Honoka perf log"));
        inst.addTransformer(t);
    }

    static boolean owns(String name) {
        for (var p : PATCHES) if (p.owner().equals(name)) return true;
        return false;
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> cls, java.security.ProtectionDomain domain, byte[] bytes) {
        if (name == null || !owns(name)) return null;
        try {
            var node = new ClassNode();
            new ClassReader(bytes).accept(node, 0);
            var done = new TreeMap<String, Integer>();
            for (var p : PATCHES) {
                if (!p.owner().equals(name) || off.contains(p.id())) continue;
                int n = 0;
                for (var m : node.methods) {
                    if (p.method() != null && !(m.name.equals(p.method()) && m.desc.equals(p.desc()))) continue;
                    n += apply(p, m);
                }
                if (n == 0) throw new IllegalStateException("нет места для " + p.id() + " " + p.method() + p.desc());
                done.merge(p.id(), n, Integer::sum);
            }
            if (done.isEmpty()) return null;
            var w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            node.accept(w);
            for (var e : done.entrySet()) {
                applied.add(e.getKey());
                if (logging) Log.line("правка " + e.getKey() + " → " + name + ", вставок " + e.getValue());
            }
            return w.toByteArray();
        } catch (Throwable error) {
            for (var p : PATCHES) if (p.owner().equals(name)) off.add(p.id());
            System.err.println("Disabled perf patches in " + name + ": " + error);
            if (logging) Log.error("правки замера выключены (" + name + ")", error);
            return null;
        }
    }

    static MethodInsnNode call(String name, String desc) {
        return new MethodInsnNode(INVOKESTATIC, OV, name, desc, false);
    }

    static int apply(Patch p, MethodNode m) {
        switch (p.id()) {
            case "perfFrame" -> {
                m.instructions.insert(call("frame", "()V"));
                return 1;
            }
            case "perfDraws" -> {
                int n = 0;
                for (var in : m.instructions.toArray()) {
                    if (!(in instanceof MethodInsnNode c) || c.getOpcode() != INVOKEINTERFACE || !c.owner.equals(BACKEND)) continue;
                    if (DRAW.contains(c.name)) m.instructions.insertBefore(in, call("draw", "()V"));
                    else if (STATE.contains(c.name)) m.instructions.insertBefore(in, call("state", "()V"));
                    else continue;
                    n++;
                }
                return n;
            }
            case "perfSections" -> {
                var c = new InsnList();
                boolean supplier = m.desc.contains("Supplier");
                if (!m.desc.equals("()V")) c.add(new VarInsnNode(ALOAD, 1));
                String hook = m.name.equals("pop") ? "end" : m.name.equals("push") ? "start" : "swap";
                c.add(call(hook, m.desc.equals("()V") ? "()V" : supplier ? "(Ljava/util/function/Supplier;)V" : "(Ljava/lang/String;)V"));
                m.instructions.insert(c);
                return 1;
            }
            case "perfOverlay" -> {
                // слот GuiGraphicsExtractor — ASTORE сразу после new GuiGraphicsExtractor(…), как у правки splash
                int slot = -1;
                for (var in : m.instructions.toArray())
                    if (in instanceof MethodInsnNode mi && mi.getOpcode() == INVOKESPECIAL && mi.owner.equals(GUI_X)
                        && mi.name.equals("<init>") && mi.getNext() instanceof VarInsnNode v && v.getOpcode() == ASTORE) { slot = v.var; break; }
                if (slot < 0) return 0;
                int n = 0;
                for (var in : m.instructions.toArray()) {
                    if (in.getOpcode() != RETURN) continue;
                    var c = new InsnList();
                    c.add(new VarInsnNode(ALOAD, slot));
                    c.add(call("draw", "(L" + GUI_X + ";)V"));
                    m.instructions.insertBefore(in, c);
                    n++;
                }
                return n;
            }
            case "edgeFog" -> {
                int n = 0;
                for (var in : m.instructions.toArray()) {
                    if (in.getOpcode() != ARETURN) continue;
                    var c = new InsnList();
                    c.add(new InsnNode(DUP));
                    c.add(new VarInsnNode(ALOAD, 1));
                    c.add(new MethodInsnNode(INVOKESTATIC, "honoka/loader26/Edge", "fog",
                        "(Lnet/minecraft/client/renderer/fog/FogData;Lnet/minecraft/client/Camera;)V", false));
                    m.instructions.insertBefore(in, c);
                    n++;
                }
                return n;
            }
            default -> throw new IllegalStateException("неизвестная правка замера " + p.id());
        }
    }
}
