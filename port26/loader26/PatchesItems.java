package honoka.loader26;

import java.lang.instrument.*;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Правки своих предметов 5000–5999 (пакет W3-items-hands), свой преобразователь, как PatchesMods:
 * itemsModel — ModelManager.getItemModel: honoka:item_&lt;id&gt; → своя модель (Items.model, LiveItems/ItemRigs);
 * itemsHello — вход в мир: кэш и honoka:itemshave; itemsLeave — соединение закрыто; itemsIn — приём honoka:items/itemsp;
 * itemsOverlay — рамка редкости поверх значка (GuiGraphicsExtractor.itemDecorations). Выключить: -Dhoka26.off=itemsOverlay.
 */
final class PatchesItems implements ClassFileTransformer {
    enum At { ENTRY, RETURN, RESULT, FLOAT }

    /** args — что положить на стек перед вызовом: a&lt;n&gt; — ALOAD n, i&lt;n&gt; — ILOAD n (у RESULT — после результата) */
    record Patch(String id, String owner, String method, String desc, At at, String hook, String sig, String... args) {}

    static final String IT = "honoka/loader26/Items", ID = "Lnet/minecraft/resources/Identifier;",
        BUF = "Lnet/minecraft/network/FriendlyByteBuf;", MODEL = "Lnet/minecraft/client/renderer/item/ItemModel;",
        CPL = "net/minecraft/client/multiplayer/ClientPacketListener", GUI = "net/minecraft/client/gui/GuiGraphicsExtractor",
        STACK = "Lnet/minecraft/world/item/ItemStack;";
    static final List<Patch> PATCHES = List.of(
        new Patch("itemsSpeed", "net/minecraft/world/item/ItemStack", "getDestroySpeed",
            "(Lnet/minecraft/world/level/block/state/BlockState;)F", At.FLOAT, "speed",
            "(F" + STACK + "Lnet/minecraft/world/level/block/state/BlockState;)F", "a0", "a1"),
        new Patch("itemsCreative", "net/minecraft/world/item/CreativeModeTab", "getDisplayItems", "()Ljava/util/Collection;",
            At.RESULT, "creative", "(Ljava/util/Collection;Lnet/minecraft/world/item/CreativeModeTab;)Ljava/util/Collection;", "a0"),
        new Patch("itemsSearch", "net/minecraft/world/item/CreativeModeTab", "getSearchTabDisplayItems", "()Ljava/util/Collection;",
            At.RESULT, "creative", "(Ljava/util/Collection;Lnet/minecraft/world/item/CreativeModeTab;)Ljava/util/Collection;", "a0"),
        new Patch("itemsModel", "net/minecraft/client/resources/model/ModelManager", "getItemModel", "(" + ID + ")" + MODEL, At.RESULT,
            "model", "(" + MODEL + ID + ")" + MODEL, "a1"),
        new Patch("itemsHello", CPL, "handleLogin", "(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V", At.RETURN, "hello", "()V"),
        new Patch("itemsLeave", CPL, "close", "()V", At.ENTRY, "leave", "()V"),
        new Patch("itemsIn", "net/minecraft/network/protocol/common/custom/DiscardedPayload", "lambda$codec$1",
            "(I" + ID + BUF + ")Lnet/minecraft/network/protocol/common/custom/DiscardedPayload;", At.ENTRY, "receive", "(" + ID + BUF + ")V", "a1", "a2"),
        new Patch("itemsOverlay", GUI, "itemDecorations", "(Lnet/minecraft/client/gui/Font;" + STACK + "IILjava/lang/String;)V", At.RETURN,
            "overlay", "(L" + GUI + ";" + STACK + "II)V", "a0", "a2", "i3", "i4"));

    static PatchesItems installed;
    final Set<String> off, applied = java.util.concurrent.ConcurrentHashMap.newKeySet();

    PatchesItems(Set<String> off) {
        this.off = new HashSet<>(off);
        this.off.addAll(Arrays.asList(System.getProperty("hoka26.off", "").split(",")));
    }

    static void install(Instrumentation inst, Set<String> off) {
        var t = new PatchesItems(off);
        installed = t;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (var p : PATCHES) if (!t.applied.contains(p.id()) && !t.off.contains(p.id()))
                Log.line("правка " + p.id() + " НЕ применена: класс " + p.owner() + " не загружался");
        }, "Honoka items log"));
        inst.addTransformer(t);
    }

    static InsnList call(Patch p) {
        var l = new InsnList();
        for (String a : p.args()) l.add(new VarInsnNode(a.charAt(0) == 'i' ? ILOAD : ALOAD, Integer.parseInt(a.substring(1))));
        l.add(new MethodInsnNode(INVOKESTATIC, IT, p.hook(), p.sig(), false));
        return l;
    }

    /** Вставок в методе. */
    static int apply(Patch p, MethodNode m) {
        if (p.at() == At.ENTRY) {
            m.instructions.insert(call(p));
            return 1;
        }
        int n = 0;
        for (AbstractInsnNode in : m.instructions.toArray()) {
            int op = in.getOpcode();
            if (op != (p.at() == At.FLOAT ? FRETURN : p.at() == At.RESULT ? ARETURN : RETURN)) continue;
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
            Log.error("правки предметов в " + name, e);
            return null;
        }
    }
}
