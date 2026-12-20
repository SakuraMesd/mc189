package honoka.loader26;

import java.util.List;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Правки сети и входа (пакет W2-auth-transfer): заставка перехода и плавная смена мира поверх кадра, цель Transfer игры,
 * отметки входа [join]/JOINED, время слушателей ресурсов, без проверки patchy. Список — в Agent.patches (Point.NET),
 * вставка кода — здесь.
 */
final class PatchesNet {
    private PatchesNet() {}

    static final String TRANSFER = "honoka/loader26/Transfer", JOIN = "honoka/loader26/Join";
    static final String GUI_X = "net/minecraft/client/gui/GuiGraphicsExtractor";
    static final String RES = "net/minecraft/server/packs/resources/";
    static final String CHECK = "net/minecraft/client/multiplayer/resolver/AddressCheck";
    static final String GAME = "net/minecraft/network/protocol/game/";
    static final String LISTENER = "net/minecraft/client/multiplayer/ClientPacketListener";

    static List<Agent.Patch> patches() {
        return List.of(
            // поверх всего: заставка перехода, растворение кадра, отметки кадров (после splash — рисуется выше)
            new Agent.Patch("netFrame", "net/minecraft/client/gui/Gui", "extractRenderState",
                "(Lnet/minecraft/client/DeltaTracker;ZZ)V", Agent.Point.NET, "", ""),
            new Agent.Patch("netTransfer", "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl", "handleTransfer",
                "(Lnet/minecraft/network/protocol/common/ClientboundTransferPacket;)V", Agent.Point.NET, "", ""),
            new Agent.Patch("netLogin", "net/minecraft/client/multiplayer/ClientPacketListener", "handleLogin",
                "(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V", Agent.Point.NET, "", ""),
            new Agent.Patch("netPatchy", CHECK, "createFromService", "()L" + CHECK + ";", Agent.Point.NET, "", ""),
            new Agent.Patch("netReloadProfile", RES + "SimpleReloadInstance", "create",
                "(L" + RES + "ResourceManager;Ljava/util/List;Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;Ljava/util/concurrent/CompletableFuture;Z)L" + RES + "ReloadInstance;",
                Agent.Point.NET, "", ""),
            new Agent.Patch("netReloadTimes", RES + "ProfiledReloadInstance", "finish",
                "(Ljava/util/List;)Ljava/util/List;", Agent.Point.NET, "", ""),
            // разбор входа по шагам (FAST-START26): чанк получен из сети (разбор пакета, поток Netty), чанк принят миром
            // (главный поток), позиция от сервера — итог одной строкой [join] при «мир на экране»
            new Agent.Patch("netChunkIn", GAME + "ClientboundLevelChunkWithLightPacket", "<init>",
                "(IIL" + GAME + "ClientboundLevelChunkPacketData;L" + GAME + "ClientboundLightUpdatePacketData;)V", Agent.Point.NET, "", ""),
            new Agent.Patch("netChunkUse", LISTENER, "handleLevelChunkWithLight",
                "(L" + GAME + "ClientboundLevelChunkWithLightPacket;)V", Agent.Point.NET, "", ""),
            new Agent.Patch("netPosition", LISTENER, "handleMovePlayer",
                "(L" + GAME + "ClientboundPlayerPositionPacket;)V", Agent.Point.NET, "", ""));
    }

    /** Вставить правку p в метод m; вернуть число вставок (0 — места не нашлось). */
    static int apply(Agent.Patch p, MethodNode m) {
        int n = 0;
        switch (p.id()) {
            case "netFrame" -> {
                // слот GuiGraphicsExtractor — ASTORE сразу после new GuiGraphicsExtractor(…) (как правка splash)
                int slot = -1;
                for (var insn : m.instructions.toArray())
                    if (insn instanceof MethodInsnNode mi && mi.getOpcode() == INVOKESPECIAL && mi.owner.equals(GUI_X)
                        && mi.name.equals("<init>") && mi.getNext() instanceof VarInsnNode v && v.getOpcode() == ASTORE) { slot = v.var; break; }
                if (slot < 0) return 0;
                for (var insn : m.instructions.toArray()) {
                    if (insn.getOpcode() != RETURN) continue;
                    var c = new InsnList();
                    c.add(new VarInsnNode(ALOAD, slot));
                    c.add(new MethodInsnNode(INVOKESTATIC, TRANSFER, "frame", "(L" + GUI_X + ";)V", false));
                    m.instructions.insertBefore(insn, c);
                    n++;
                }
            }
            case "netTransfer" -> {
                // после PacketUtils.ensureRunningOnSameThread — уже главный поток, один раз: Transfer.vanilla(connection, packet)
                for (var insn : m.instructions.toArray()) {
                    if (!(insn instanceof MethodInsnNode mi) || mi.getOpcode() != INVOKESTATIC
                        || !mi.name.equals("ensureRunningOnSameThread")) continue;
                    var c = new InsnList();
                    c.add(new VarInsnNode(ALOAD, 0));
                    c.add(new FieldInsnNode(GETFIELD, p.owner(), "connection", Agent.CONN));
                    c.add(new VarInsnNode(ALOAD, 1));
                    c.add(new MethodInsnNode(INVOKESTATIC, TRANSFER, "vanilla",
                        "(" + Agent.CONN + "Lnet/minecraft/network/protocol/common/ClientboundTransferPacket;)V", false));
                    m.instructions.insert(insn, c);
                    n++;
                }
                return n == 1 ? 1 : 0;
            }
            case "netLogin" -> {
                for (var insn : m.instructions.toArray()) {
                    if (insn.getOpcode() != RETURN) continue;
                    m.instructions.insertBefore(insn, new MethodInsnNode(INVOKESTATIC, JOIN, "login", "()V", false));
                    n++;
                }
            }
            case "netPatchy" -> {
                // if(Transfer.patchyOff()) return Transfer.allowAll();
                var code = new InsnList();
                var go = new LabelNode();
                code.add(new MethodInsnNode(INVOKESTATIC, TRANSFER, "patchyOff", "()Z", false));
                code.add(new JumpInsnNode(IFEQ, go));
                code.add(new MethodInsnNode(INVOKESTATIC, TRANSFER, "allowAll", "()L" + CHECK + ";", false));
                code.add(new InsnNode(ARETURN));
                code.add(go);
                code.add(new FrameNode(F_SAME, 0, null, 0, null));
                m.instructions.insert(code);
                n = 1;
            }
            case "netReloadProfile" -> {
                // profiled = Join.profile(profiled)
                var code = new InsnList();
                code.add(new VarInsnNode(ILOAD, 5));
                code.add(new MethodInsnNode(INVOKESTATIC, JOIN, "profile", "(Z)Z", false));
                code.add(new VarInsnNode(ISTORE, 5));
                m.instructions.insert(code);
                n = 1;
            }
            case "netReloadTimes" -> {
                for (var insn : m.instructions.toArray()) {
                    if (insn.getOpcode() != ARETURN) continue;
                    m.instructions.insertBefore(insn, new MethodInsnNode(INVOKESTATIC, JOIN, "reloads", "(Ljava/util/List;)Ljava/util/List;", false));
                    n++;
                }
            }
            case "netChunkIn", "netChunkUse", "netPosition" -> {
                String hook = switch (p.id()) { case "netChunkIn" -> "chunkIn"; case "netChunkUse" -> "chunkUsed"; default -> "position"; };
                for (var insn : m.instructions.toArray()) {
                    if (insn.getOpcode() != RETURN) continue;
                    m.instructions.insertBefore(insn, new MethodInsnNode(INVOKESTATIC, JOIN, hook, "()V", false));
                    n++;
                }
            }
            default -> throw new IllegalStateException("неизвестная правка сети " + p.id());
        }
        return n;
    }
}
