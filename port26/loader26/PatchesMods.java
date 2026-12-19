package honoka.loader26;

import java.lang.instrument.*;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Модули клиента с сервера и правки методов на ходу (пакет W2-mods; ClientMods/Hot 1.8.9), свой преобразователь, как PatchesBench:
 * modsHello — вход в мир (honoka:modsc «умею»), modsLeave — соединение закрыто (модули сняты), modsTick — тик игры,
 * modsHud — рисование модулей поверх игры, modsIn — приём honoka:mods и каналов модулей, modsOut — отправка по любому каналу
 * honoka:*, modsKey — клавиши модулей, modsSkip — канал, забранный модулем (Kit.take), встроенный разбор Channels.handle молчит.
 * Здесь же агент даёт Hot право на retransform. Любую можно выключить: -Dhoka26.off=modsHud.
 */
final class PatchesMods implements ClassFileTransformer {
    enum At { ENTRY, RETURN, SKIP }

    /** args — что положить на стек перед вызовом: a&lt;n&gt; — ALOAD n, i&lt;n&gt; — ILOAD n */
    record Patch(String id, String owner, String method, String desc, At at, String hook, String sig, String... args) {}

    static final String CM = "honoka/loader26/ClientMods", CPL = "net/minecraft/client/multiplayer/ClientPacketListener",
        CODEC = "Lnet/minecraft/network/codec/StreamCodec;", ID = "Lnet/minecraft/resources/Identifier;",
        BUF = "Lnet/minecraft/network/FriendlyByteBuf;", KEY = "Lnet/minecraft/client/input/KeyEvent;",
        GUI = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;";
    static final List<Patch> PATCHES = List.of(
        new Patch("modsHello", CPL, "handleLogin", "(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V", At.RETURN, "hello", "()V"),
        new Patch("modsLeave", CPL, "close", "()V", At.ENTRY, "leave", "()V"),
        new Patch("modsTick", "net/minecraft/client/Minecraft", "tick", "()V", At.RETURN, "tick", "()V"),
        new Patch("modsHud", "net/minecraft/client/gui/Hud", "extractRenderState", "(" + GUI + ")V", At.RETURN, "hud", "(" + GUI + ")V", "a1"),
        new Patch("modsIn", "net/minecraft/network/protocol/common/custom/DiscardedPayload", "lambda$codec$1",
            "(I" + ID + BUF + ")Lnet/minecraft/network/protocol/common/custom/DiscardedPayload;", At.ENTRY, "receive", "(" + ID + BUF + ")V", "a1", "a2"),
        new Patch("modsOut", "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", "lambda$static$0",
            "(" + ID + ")" + CODEC, At.RETURN, "codec", "(" + CODEC + ID + ")" + CODEC, "a0"),
        new Patch("modsKey", "net/minecraft/client/KeyboardHandler", "keyPress", "(JI" + KEY + ")V", At.RETURN, "key", "(I" + KEY + ")V", "i3", "a4"),
        new Patch("modsSkip", "honoka/loader26/Channels", "handle", "(Ljava/lang/String;[B)V", At.SKIP, "taken", "(Ljava/lang/String;)Z", "a0"));

    final Set<String> off, applied = java.util.concurrent.ConcurrentHashMap.newKeySet();

    PatchesMods(Set<String> off) {
        this.off = off;
    }

    static void install(Instrumentation inst, Set<String> off) {
        Hot.inst = inst;
        Hot.publish();
        Hot.weaver(); // до прочих: проверка (ModsCheck) видит класс уже со вставками
        var t = new PatchesMods(off);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (var p : PATCHES) if (!t.applied.contains(p.id()) && !t.off.contains(p.id()))
                Log.line("правка " + p.id() + " НЕ применена: класс " + p.owner() + " не загружался");
        }, "Honoka mods log"));
        Log.line("модули: правки на ходу " + (Hot.can() ? "доступны" : "НЕДОСТУПНЫ (нет Can-Retransform-Classes)"));
        inst.addTransformer(t);
    }

    static InsnList call(Patch p) {
        var l = new InsnList();
        for (String a : p.args()) l.add(new VarInsnNode(a.charAt(0) == 'i' ? ILOAD : ALOAD, Integer.parseInt(a.substring(1))));
        l.add(new MethodInsnNode(INVOKESTATIC, CM, p.hook(), p.sig(), false));
        return l;
    }

    /** Вставок в методе. */
    static int apply(Patch p, MethodNode m) {
        if (p.at() == At.ENTRY) {
            m.instructions.insert(call(p));
            return 1;
        }
        if (p.at() == At.SKIP) { // if (ClientMods.taken(…)) return;
            var go = new LabelNode();
            var l = call(p);
            l.add(new JumpInsnNode(IFEQ, go));
            l.add(new InsnNode(RETURN));
            l.add(go);
            l.add(new FrameNode(F_SAME, 0, null, 0, null));
            m.instructions.insert(l);
            return 1;
        }
        int n = 0;
        for (AbstractInsnNode in : m.instructions.toArray()) {
            int op = in.getOpcode();
            if (op < IRETURN || op > RETURN) continue;
            m.instructions.insertBefore(in, call(p));
            n++;
        }
        return n;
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
            Log.error("правки модулей в " + name, e);
            return null;
        }
    }
}
