package honoka.loader26;

import java.lang.instrument.*;
import java.nio.file.Path;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

public final class Agent implements ClassFileTransformer {
    enum Point { ENTRY, RETURN, FIELD, QUERY, ANSWER, TIME, SURFACE, GPU_GATE, GPU_RESULT, SKIP, GATE, LOOK, NET }
    record Patch(String id, String owner, String method, String desc, Point point,
                 String hook, String signature) {}
    static final String BUILDER = "Lnet/minecraft/server/packs/VanillaPackResourcesBuilder;";
    static final String LOGIN = "net/minecraft/network/protocol/login/";
    static final String QUERY = "L"+LOGIN+"ClientboundCustomQueryPacket;";
    static final String CONN = "Lnet/minecraft/network/Connection;";
    static final String READ = "(Lnet/minecraft/resources/Identifier;Lnet/minecraft/network/FriendlyByteBuf;)L"+LOGIN+"custom/CustomQueryPayload;";
    static final String SKIN = "Lnet/minecraft/world/entity/player/PlayerSkin;";
    static final String HUD = "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V";
    static final String CODEC="Lnet/minecraft/network/codec/StreamCodec;";
    static final String KEY="Lnet/minecraft/client/input/KeyEvent;";
    static final String AVATAR="Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;";
    static final List<Patch> patches = java.util.stream.Stream.concat(List.of(
        new Patch("ownblocks", "net/minecraft/core/registries/BuiltinRegistryBuilder", "freeze", "()V",
                  Point.ENTRY, "register", "()V"),
        new Patch("resources", "net/minecraft/server/packs/VanillaPackResourcesBuilder", "pushJarResources",
                  "()"+BUILDER, Point.RETURN, "assets", "("+BUILDER+")"+BUILDER),
        new Patch("auth", LOGIN+"ClientboundCustomQueryPacket", "readPayload", READ, Point.QUERY, "read", READ),
        new Patch("authAnswer", "net/minecraft/client/multiplayer/ClientHandshakePacketListenerImpl",
            "handleCustomQuery", "("+QUERY+")V", Point.ANSWER, "answer", "("+QUERY+CONN+")L"+LOGIN+"custom/CustomQueryAnswerPayload;"),
        new Patch("honokaPayload","net/minecraft/network/protocol/common/custom/DiscardedPayload","lambda$codec$1",
            "(ILnet/minecraft/resources/Identifier;Lnet/minecraft/network/FriendlyByteBuf;)Lnet/minecraft/network/protocol/common/custom/DiscardedPayload;",
            Point.ENTRY,"receive","(Lnet/minecraft/resources/Identifier;Lnet/minecraft/network/FriendlyByteBuf;)V"),
        new Patch("npcSkin","net/minecraft/client/multiplayer/PlayerInfo","getSkin","()"+SKIN,Point.RETURN,
            "skin","("+SKIN+"Lnet/minecraft/client/multiplayer/PlayerInfo;)"+SKIN),
        new Patch("panels","net/minecraft/client/gui/Hud","extractRenderState",HUD,Point.ENTRY,"draw",HUD),
        new Patch("panelClear","net/minecraft/client/multiplayer/ClientPacketListener","close","()V",Point.ENTRY,"clear","()V"),
        new Patch("moduleShadow","net/minecraft/client/renderer/entity/EntityRenderDispatcher","extractShadow",
            "(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/world/level/Level;)V",Point.RETURN,
            "shadow","(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)V"),
        new Patch("poseYaw","net/minecraft/client/renderer/entity/player/AvatarRenderer","extractRenderState",
            "(Lnet/minecraft/world/entity/Avatar;"+AVATAR+"F)V",Point.RETURN,"yaw","("+AVATAR+")V"),
        new Patch("sendSkin","net/minecraft/client/multiplayer/ClientPacketListener","handleLogin",
            "(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V",Point.RETURN,"sendSkin","()V"),
        new Patch("canvasHello","net/minecraft/client/multiplayer/ClientPacketListener","handleLogin",
            "(Lnet/minecraft/network/protocol/game/ClientboundLoginPacket;)V",Point.RETURN,"hello","()V"),
        new Patch("moduleCodec","net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket","lambda$static$0",
            "(Lnet/minecraft/resources/Identifier;)"+CODEC,Point.RETURN,"codec","("+CODEC+"Lnet/minecraft/resources/Identifier;)"+CODEC),
        new Patch("npcBox","net/minecraft/client/Minecraft","pick","(F)V",Point.RETURN,"pick","(F)V"),
        new Patch("moduleKey","net/minecraft/client/KeyboardHandler","keyPress","(JI"+KEY+")V",Point.RETURN,"key","(I"+KEY+")V"),
        new Patch("moduleScale","net/minecraft/world/entity/LivingEntity","getScale","()F",Point.RETURN,"scale","(FLnet/minecraft/world/entity/LivingEntity;)F"),
        new Patch("modulePose","net/minecraft/client/model/player/PlayerModel","setupAnim","("+AVATAR+")V",Point.RETURN,
            "pose","(Lnet/minecraft/client/model/player/PlayerModel;"+AVATAR+")V"),
        new Patch("hoReach","net/minecraft/world/entity/player/Player","blockInteractionRange","()D",Point.RETURN,
            "reach","(DLnet/minecraft/world/entity/player/Player;)D"),
        new Patch("hoDelay","net/minecraft/client/Minecraft","startUseItem","()V",Point.FIELD,"delay","(I)I"),
        new Patch("hoFly","net/minecraft/world/entity/player/Player","tick","()V",Point.FIELD,
            "flight","(ZLnet/minecraft/world/entity/player/Player;)Z"),
        new Patch("benchFrame","net/minecraft/client/Minecraft","renderFrame","(Z)V",Point.ENTRY,"frame","()V"),
        new Patch("benchKey","net/minecraft/client/KeyboardHandler","keyPress","(JI"+KEY+")V",Point.RETURN,"key","(I"+KEY+")V"),
        new Patch("benchAcquire","net/minecraft/client/Minecraft","renderFrame","(Z)V",Point.SURFACE,"acquireNextTexture","6"),
        new Patch("benchPresent","net/minecraft/client/Minecraft","renderFrame","(Z)V",Point.SURFACE,"present","7"),
        new Patch("benchGpu","net/minecraft/client/Minecraft","renderFrame","(Z)V",Point.GPU_GATE,"gpuGate","(Z)Z"),
        new Patch("benchGpuResult","com/mojang/blaze3d/systems/TimerQuery","getStatus",
            "()Lcom/mojang/blaze3d/systems/TimerQuery$Status;",Point.GPU_RESULT,"gpu","(J)V"),
        new Patch("benchWorld","net/minecraft/client/renderer/LevelRenderer","render",
            "(Lcom/mojang/blaze3d/resource/GraphicsResourceAllocator;ZLnet/minecraft/client/renderer/state/level/CameraRenderState;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Z)V",Point.TIME,"0","(I)V"),
        new Patch("benchChunks","net/minecraft/client/renderer/chunk/ChunkSectionsToRender","renderGroup",
            "(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;ZZ)V",Point.TIME,"1","(I)V"),
        // голограммы и холсты — в проходе мира после сущностей (World.one/Holo.draw 1.8.9): поза от камеры, глубина, рука поверх;
        // до benchEntities — их время входит в замер «2»
        new Patch("panelsWorld","net/minecraft/client/renderer/LevelRenderer","submitEntities",
            "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V",
            Point.RETURN,"world","(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"),
        // модели НПС (NpcModels) и рамки зон (NpcBox) — там же, с глубиной
        new Patch("npcModels","net/minecraft/client/renderer/LevelRenderer","submitEntities",
            "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V",
            Point.RETURN,"world","(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"),
        new Patch("benchEntities","net/minecraft/client/renderer/LevelRenderer","submitEntities",
            "(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V",Point.TIME,"2","(I)V"),
        new Patch("benchParticles","net/minecraft/client/renderer/state/level/ParticlesRenderState","submit",
            "(Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",Point.TIME,"3","(I)V"),
        new Patch("benchGui","net/minecraft/client/gui/render/GuiRenderer","render",
            "()V",Point.TIME,"4","(I)V"),
        new Patch("benchMesh","net/minecraft/client/renderer/chunk/SectionCompiler","compile",
            "(Lnet/minecraft/core/SectionPos;Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;",Point.TIME,"5","(I)V"),
        // части HUD игры, которые прячет свой HUD (hud.json hide): SKIP — в начале метода «не показана → return»
        // (signature — имя части); GATE — вызовы owner:name,… заменяются на HudCanvas.name(получатель, …, часть)
        new Patch("hudCrosshair","net/minecraft/client/gui/Hud","extractCrosshair",HUD,Point.SKIP,"","crosshair"),
        new Patch("hudHearts","net/minecraft/client/gui/Hud","extractHearts",
            "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIIIFIIIZ)V",Point.SKIP,"","health"),
        new Patch("hudArmor","net/minecraft/client/gui/Hud","extractArmor",
            "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;IIII)V",Point.SKIP,"","armor"),
        new Patch("hudFood","net/minecraft/client/gui/Hud","extractFood",
            "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;II)V",Point.SKIP,"","food"),
        new Patch("hudAir","net/minecraft/client/gui/Hud","extractAirBubbles",
            "(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/world/entity/player/Player;III)V",Point.SKIP,"","air"),
        new Patch("hudHotbar","net/minecraft/client/gui/Hud","extractItemHotbar",HUD,Point.GATE,
            "net/minecraft/client/gui/GuiGraphicsExtractor:blitSprite","hotbar"),
        new Patch("hudXp","net/minecraft/client/gui/Hud","extractHotbarAndDecorations",HUD,Point.GATE,
            "net/minecraft/client/gui/contextualbar/ContextualBar:extractBackground,extractRenderState,extractExperienceLevel","xp"),
        new Patch("title", "net/minecraft/client/Minecraft", "createTitle", "()Ljava/lang/String;",
                  Point.RETURN, "title", "(Ljava/lang/String;)Ljava/lang/String;")
    ).stream(), java.util.stream.Stream.concat(PatchesLook.patches().stream(), // вид как 1.8.9 (W2-look): шрифт, кнопки, экран загрузки
        PatchesNet.patches().stream())).toList(); // переход между режимами, вход, отметки (W2-auth-transfer)
    // transform зовут из разных потоков, а журнал при выходе читает оба набора
    final Set<String> off = java.util.concurrent.ConcurrentHashMap.newKeySet();
    { off.addAll(Arrays.asList(System.getProperty("hoka26.off","").split(","))); }
    final Set<String> applied = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static Agent installed;
    /** Когда нажали «Играть» в лаунчере (HOKA26_PLAY_MS, мс от 1970); 0 — запуск не из Cadance26. */
    static long playAt;
    public static void premain(String args, Instrumentation inst) {
        try { playAt = Long.parseLong(System.getenv().getOrDefault("HOKA26_PLAY_MS", "0").trim()); } catch (NumberFormatException e) { playAt = 0; }
        var agent=new Agent();
        PerfFlags.load();
        for(var p:patches)if(p.id.startsWith("bench") && !PerfFlags.enabled(p.id))agent.off.add(p.id);
        if(agent.off.contains("benchGpuResult"))agent.off.add("benchGpu");
        agent.off.remove("");
        PerfFlags.disabled=Set.copyOf(agent.off);
        installed=agent;
        Join.boot("loader26 старт");
        String launch = System.getenv("HOKA26_LAUNCH"); // разбивка лаунчера: обновления, проверка файлов, запуск Java
        if (launch != null && !launch.isBlank()) Join.boot("лаунчер: " + launch.replaceAll("[\\r\\n]", " "));
        Log.line("loader26 старт: java "+Runtime.version()+", папка "+Path.of("").toAbsolutePath()
            +", правок "+patches.size()+", выключены "+new TreeSet<>(agent.off));
        Runtime.getRuntime().addShutdownHook(new Thread(()->{
            for(var p:patches)if(!agent.applied.contains(p.id) && !agent.off.contains(p.id))
                Log.line("правка "+p.id+" НЕ применена: класс "+p.owner+" не загружался");
            Log.line("игра закрывается: применено "+agent.applied.size()+" из "+patches.size());
        },"Honoka log"));
        inst.addTransformer(agent);
        PatchesCham.install(inst, agent.off); // «Хамелеон»: арена, рост, позы, движение (W2-cham-world)
        PatchesChamUi.install(inst, agent.off); // окна «Хамелеона»: камера раскраски, мышь меню поз (W2-cham-ui)
        PatchesBlocks.install(inst, agent.off); // свои блоки: модели в полный размер, вкладка «Cadance» и страницы (W2-blocks)
        PatchesBench.install(inst, agent.off); // замер кадра, экран показателей F7, туман края (W2-perf)
        PatchesMods.install(inst, agent.off); // модули клиента с сервера, правки методов на ходу (W2-mods)
        PatchesItems.install(inst, agent.off); // свои предметы 5000–5999: модели на ходу, анимация, рамка, ItemsHave (W3-items-hands)
        PatchesStands.install(inst, agent.off); // положение вещи на стойке (fit) как HokaStand 1.8.9 (W3-stands-fit)
    }

    public static String title(String original) { return "Honoka 26.4.1"; }

    static final String BENCH="honoka/loader26/Bench";
    static final String HUDC="honoka/loader26/HudCanvas";
    private static InsnList stamp(String method,int slot){
        var code=new InsnList();
        code.add(new LdcInsnNode(slot));
        code.add(new MethodInsnNode(INVOKESTATIC,BENCH,method,"(I)V",false));
        return code;
    }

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
                if(p.point==Point.LOOK)inserted=PatchesLook.apply(p,target);
                if(p.point==Point.NET)inserted=PatchesNet.apply(p,target);
                if(p.point==Point.TIME)target.instructions.insert(stamp("begin",Integer.parseInt(p.hook)));
                if(p.point==Point.SKIP){
                    // if(!HudCanvas.shown(part)) return;  — кадр F_SAME у метки: локальные те же, что на входе
                    if(!target.desc.endsWith(")V"))throw new IllegalStateException("SKIP needs void");
                    var go=new LabelNode();
                    var code=new InsnList();
                    code.add(new LdcInsnNode(p.signature));
                    code.add(new MethodInsnNode(INVOKESTATIC,HUDC,"shown","(Ljava/lang/String;)Z",false));
                    code.add(new JumpInsnNode(IFNE,go));
                    code.add(new InsnNode(RETURN));
                    code.add(go);
                    code.add(new FrameNode(F_SAME,0,null,0,null));
                    target.instructions.insert(code);
                    inserted++;
                }
                for (AbstractInsnNode insn : target.instructions.toArray()) {
                    int op = insn.getOpcode();
                    if(p.point==Point.SKIP || p.point==Point.LOOK || p.point==Point.NET)break;
                    if(p.point==Point.GATE){
                        String[] gate=p.hook.split(":");
                        if(!(insn instanceof MethodInsnNode m) || !m.owner.equals(gate[0])
                            || !Arrays.asList(gate[1].split(",")).contains(m.name))continue;
                        String args=(op==INVOKESTATIC?"":"L"+m.owner+";")+m.desc.substring(1,m.desc.indexOf(')'));
                        target.instructions.insertBefore(insn,new LdcInsnNode(p.signature));
                        target.instructions.set(insn,new MethodInsnNode(INVOKESTATIC,HUDC,m.name,
                            "("+args+"Ljava/lang/String;)"+m.desc.substring(m.desc.indexOf(')')+1),false));
                        inserted++;
                        continue;
                    }
                    if(p.point==Point.TIME){
                        if(op<IRETURN || op>RETURN)continue;
                        target.instructions.insertBefore(insn,stamp("end",Integer.parseInt(p.hook)));
                        inserted++;
                    }else if(p.point==Point.SURFACE){
                        if(!(insn instanceof MethodInsnNode m) || !m.owner.equals("com/mojang/renderpearl/api/device/GpuSurface")
                            || !m.name.equals(p.hook) || !m.desc.equals("()V"))continue;
                        int slot=Integer.parseInt(p.signature);
                        target.instructions.insertBefore(insn,stamp("begin",slot));
                        target.instructions.insert(insn,stamp("end",slot));
                        inserted++;
                    }else if(p.point==Point.GPU_GATE){
                        if(!(insn instanceof MethodInsnNode m) || !m.owner.endsWith("/MetricsRecorder")
                            || !m.name.equals("isRecording") || !m.desc.equals("()Z"))continue;
                        target.instructions.insert(insn,new MethodInsnNode(INVOKESTATIC,BENCH,p.hook,p.signature,false));
                        inserted++;
                    }else if(p.point==Point.GPU_RESULT){
                        // Vanilla already converted the two device timestamps to nanoseconds.
                        if(op!=LASTORE)continue;
                        target.instructions.insertBefore(insn,new InsnNode(DUP2));
                        target.instructions.insertBefore(insn,new MethodInsnNode(INVOKESTATIC,BENCH,p.hook,p.signature,false));
                        inserted++;
                    }else if (p.point == Point.FIELD) {
                        boolean fly=p.id.equals("hoFly");
                        if(op!=PUTFIELD || !(insn instanceof FieldInsnNode f) ||
                            !f.name.equals(fly?"noPhysics":"rightClickDelay"))continue;
                        if(fly)target.instructions.insertBefore(insn,new VarInsnNode(ALOAD,0));
                        target.instructions.insertBefore(insn,new MethodInsnNode(INVOKESTATIC,
                            "honoka/loader26/Admin",p.hook,p.signature,false));
                        inserted++;
                    } else if (p.point == Point.QUERY || p.point == Point.ANSWER) {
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
                        int[] args = switch(p.id) {
                            case "honokaPayload" -> new int[]{1,2};
                            case "moduleShadow" -> new int[]{1};
                            case "poseYaw" -> new int[]{2};
                            case "modulePose" -> new int[]{0,1};
                            case "benchKey","moduleKey" -> new int[]{4};
                            case "hoReach","moduleCodec","moduleScale","npcSkin" -> new int[]{0};
                            case "panels" -> new int[]{1};
                            case "panelsWorld","npcModels" -> new int[]{1,2,3};
                            default -> new int[]{};
                        };
                        if(p.id.equals("npcBox"))target.instructions.insertBefore(insn,new VarInsnNode(FLOAD,1));
                        if(p.id.equals("moduleKey") || p.id.equals("benchKey"))target.instructions.insertBefore(insn,new VarInsnNode(ILOAD,3));
                        for(int arg:args)target.instructions.insertBefore(insn,new VarInsnNode(ALOAD,arg));
                        String owner=switch(p.id){
                            case "poseYaw","moduleShadow","canvasHello","moduleCodec","npcBox","moduleKey","moduleScale","modulePose" -> "honoka/loader26/Channels";
                            case "benchFrame","benchKey" -> BENCH;
                            case "hoReach" -> "honoka/loader26/Admin";
                            case "title" -> Type.getInternalName(Agent.class);
                            case "ownblocks","resources" -> "honoka/loader26/Own";
                            case "npcModels" -> "honoka/loader26/NpcModels";
                            default -> "honoka/loader26/Panels";
                        };
                        target.instructions.insertBefore(insn, new MethodInsnNode(INVOKESTATIC,
                            owner, p.hook, p.signature, false));
                        inserted++;
                        if (p.point == Point.ENTRY) break;
                    }
                }
                if((p.point==Point.GPU_GATE || p.point==Point.GPU_RESULT || p.point==Point.SURFACE) && inserted!=1)throw new IllegalStateException("ambiguous counter");
                if (inserted == 0) throw new IllegalStateException("no insertion point");
                ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(writer);
                result = writer.toByteArray();
                applied.add(p.id);
                if(installed==this)Log.line("правка "+p.id+" → "+name+"."+p.method+", вставок "+inserted);
            } catch (Throwable error) {
                // Error из ASM (NoClassDefFoundError, LinkageError) JVM проглотила бы молча — ловим всё и пишем
                off.add(p.id);
                System.err.println("Disabled " + p.id + ": " + error);
                if(installed==this)Log.error("правка "+p.id+" выключена ("+name+")",error);
            }
        }
        return result;
    }
}
