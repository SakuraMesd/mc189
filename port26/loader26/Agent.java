package honoka.loader26;

import java.lang.instrument.*;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

public final class Agent implements ClassFileTransformer {
    enum Point { ENTRY, RETURN, QUERY, ANSWER }
    record Patch(String id, String owner, String method, String desc, Point point,
                 String hook, String signature) {}
    static final String BUILDER = "Lnet/minecraft/server/packs/VanillaPackResourcesBuilder;";
    static final String LOGIN = "net/minecraft/network/protocol/login/";
    static final String QUERY = "L"+LOGIN+"ClientboundCustomQueryPacket;";
    static final String CONN = "Lnet/minecraft/network/Connection;";
    static final String READ = "(Lnet/minecraft/resources/Identifier;Lnet/minecraft/network/FriendlyByteBuf;)L"+LOGIN+"custom/CustomQueryPayload;";
    static final List<Patch> patches = List.of(
        new Patch("ownblocks", "net/minecraft/core/registries/BuiltinRegistryBuilder", "freeze", "()V",
                  Point.ENTRY, "register", "()V"),
        new Patch("resources", "net/minecraft/server/packs/VanillaPackResourcesBuilder", "pushJarResources",
                  "()"+BUILDER, Point.RETURN, "assets", "("+BUILDER+")"+BUILDER),
        new Patch("auth", LOGIN+"ClientboundCustomQueryPacket", "readPayload", READ, Point.QUERY, "read", READ),
        new Patch("authAnswer", "net/minecraft/client/multiplayer/ClientHandshakePacketListenerImpl",
            "handleCustomQuery", "("+QUERY+")V", Point.ANSWER, "answer", "("+QUERY+CONN+")L"+LOGIN+"custom/CustomQueryAnswerPayload;"),
        new Patch("title", "net/minecraft/client/Minecraft", "createTitle", "()Ljava/lang/String;",
                  Point.RETURN, "title", "(Ljava/lang/String;)Ljava/lang/String;")
    );
    final Set<String> off = new HashSet<>(Arrays.asList(System.getProperty("hoka26.off","").split(",")));
    final Set<String> applied = new HashSet<>();

    public static void premain(String args, Instrumentation inst) {
        inst.addTransformer(new Agent());
    }

    public static String title(String original) { return "Honoka 26.4.1"; }

    @Override public byte[] transform(ClassLoader loader, String name, Class<?> cls,
            java.security.ProtectionDomain domain, byte[] bytes) {
        if (name == null) return null;
        byte[] result = null;
        for (Patch p : patches) {
            if (!p.owner.equals(name) || off.contains(p.id)) continue;
            try {
                ClassNode node = new ClassNode();
                new ClassReader(result == null ? bytes : result).accept(node, 0);
                MethodNode target = node.methods.stream()
                    .filter(m -> m.name.equals(p.method) && m.desc.equals(p.desc))
                    .findFirst().orElseThrow(() -> new IllegalStateException("missing " + p.method + p.desc));
                int inserted = 0;
                for (AbstractInsnNode insn : target.instructions.toArray()) {
                    int op = insn.getOpcode();
                    if (p.point == Point.QUERY || p.point == Point.ANSWER) {
                        if (p.point == Point.QUERY) {
                            if (!(insn instanceof MethodInsnNode m) || !m.name.equals("readUnknownPayload") ||
                                !m.owner.equals(p.owner) || op != INVOKESTATIC) continue;
                        } else {
                            if (op != ACONST_NULL || !(insn.getNext() instanceof MethodInsnNode m) ||
                                !m.owner.equals(LOGIN+"ServerboundCustomQueryAnswerPacket") || !m.name.equals("<init>")) continue;
                            target.instructions.insertBefore(insn,new VarInsnNode(ALOAD,1));
                            target.instructions.insertBefore(insn,new VarInsnNode(ALOAD,0));
                            target.instructions.insertBefore(insn,new FieldInsnNode(GETFIELD,p.owner,"connection",CONN));
                        }
                        target.instructions.set(insn,new MethodInsnNode(INVOKESTATIC,"honoka/loader26/Auth",p.hook,p.signature,false));
                        inserted++;
                    } else if (p.point == Point.ENTRY || (op >= IRETURN && op <= RETURN)) {
                        target.instructions.insertBefore(insn, new MethodInsnNode(INVOKESTATIC,
                            p.id.equals("title") ? Type.getInternalName(Agent.class) : "honoka/loader26/Own", p.hook, p.signature, false));
                        inserted++;
                        if (p.point == Point.ENTRY) break;
                    }
                }
                if (inserted == 0) throw new IllegalStateException("no insertion point");
                ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(writer);
                result = writer.toByteArray();
                applied.add(p.id);
            } catch (RuntimeException error) {
                off.add(p.id);
                System.err.println("Disabled " + p.id + ": " + error);
            }
        }
        return result;
    }
}
