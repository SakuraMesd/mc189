package mc189.loader;

import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

import java.nio.charset.Charset;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Вшивает вызовы загрузчика в Minecraft. Работает последним — после OptiFine.
 * Методы ищем по строкам внутри, а не по обфусцированным именам.
 *  - Minecraft.startGame (строка "LWJGL Version: ") → Hooks.gameStarted()
 *  - Minecraft.updateDisplay: перед Display.update() → Perf.beforeSwap()
 *  - Profiler (строка "Something's taking too long! '"): startSection → Perf.start, endSection → Perf.end
 *  - все вызовы отрисовки GL11 → GLCount (счётчик)
 */
public class HookTransformer implements IClassTransformer {
    static final String MC_OBF = "ave", MC_DEOBF = "net.minecraft.client.Minecraft";
    static final String PROFILER_MARK = "Something's taking too long! '";
    static volatile boolean injectedGameStarted, injectedSwap, injectedProfiler, injectedPayload, injectedClouds;
    static volatile int injectedSkins;
    static final String PAYLOAD_MARK = "MC|TrList";
    private static final byte[] PAYLOAD_BYTES = PAYLOAD_MARK.getBytes(Charset.forName("UTF-8"));
    /** класс → сколько вызовов отрисовки подменено */
    static final Map<String, Integer> glSites = new ConcurrentHashMap<String, Integer>();

    private static final byte[] GL11_BYTES = "org/lwjgl/opengl/GL11".getBytes(Charset.forName("UTF-8"));
    private static final byte[] RESIZABLE_BYTES = "setResizable".getBytes(Charset.forName("UTF-8"));
    /** сколько вызовов Display.setResizable направлено через Hooks.setResizable (проверка без окна) */
    public static volatile int injectedResizable;
    private static final byte[] PROF_BYTES = PROFILER_MARK.getBytes(Charset.forName("UTF-8"));

    @Override
    public byte[] transform(String name, String transformedName, byte[] bytes) {
        if (bytes == null) return null;
        if ("io.netty.bootstrap.Bootstrap".equals(transformedName)) return noBlockedServers(bytes);
        boolean mc =MC_OBF.equals(transformedName) || MC_DEOBF.equals(transformedName);
        boolean prof = contains(bytes, PROF_BYTES);
        boolean gl = contains(bytes, GL11_BYTES);
        // только клиентский NetHandlerPlayClient (у встроенного сервера та же строка)
        boolean payload = ("bcy".equals(transformedName) || "net.minecraft.client.network.NetHandlerPlayClient".equals(transformedName))
                && contains(bytes, PAYLOAD_BYTES);
        boolean clouds = "anm".equals(transformedName);
        boolean skins = "bdc".equals(transformedName);
        boolean bakery = "bot".equals(transformedName);
        boolean reload = "bnn".equals(transformedName); // SimpleReloadableResourceManager: отметки времени слушателей
        boolean renderItem = "bjh".equals(transformedName);
        boolean font = "avn".equals(transformedName), button = "avs".equals(transformedName);
        boolean tabs = "yz".equals(transformedName), creative = "ayu".equals(transformedName);
        boolean container = "ayl".equals(transformedName);
        boolean npc = "bln".equals(transformedName); // RenderPlayer: модель Blockbench у НПС (docs/LOBBY.md §7)
        boolean eyeCls = "wn".equals(transformedName); // EntityPlayer: высота глаз маленького игрока (Scale)
        boolean hoClass = "bda".equals(transformedName) || "pk".equals(transformedName) || "bew".equals(transformedName) || mc;
        boolean gunCls = GUN_CLASSES.contains(transformedName);
        boolean shipCls = "bfr".equals(transformedName) || "bfk".equals(transformedName) || "pk".equals(transformedName)
                || "bew".equals(transformedName) || "avo".equals(transformedName) || "wm".equals(transformedName);
        // свой загрузчик не трогаем: Hooks.setResizable сам вызывает Display.setResizable
        boolean resizable = !transformedName.startsWith("mc189.") && contains(bytes, RESIZABLE_BYTES);
        if (!mc && !prof && !gl && !payload && !clouds && !skins && !bakery && !renderItem && !font && !button && !shipCls && !resizable && !tabs && !creative && !gunCls && !container && !hoClass && !reload && !npc && !eyeCls && !"bpz".equals(transformedName) && !ARENA.contains(transformedName)) return bytes;
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(bytes).accept(cn, ClassReader.EXPAND_FRAMES); // полные кадры — можно вставлять переходы
            boolean changed = false;
            if (mc) changed |= patchMinecraft(cn);
            if (prof) changed |= patchProfiler(cn);
            if (gl) changed |= patchGl(cn, transformedName);
            if (payload) changed |= patchPayload(cn);
            if (payload) changed |= patchSign(cn);
            if (payload) changed |= patchPlaced(cn);
            if (clouds) changed |= patchClouds(cn);
            if (skins) changed |= patchSkins(cn);
            if (bakery) changed |= patchBakery(cn);
            if (reload) changed |= patchReloadTiming(cn);
            if ("bpz".equals(transformedName)) changed |= patchSounds(cn);
            if (renderItem) changed |= patchItemOverlay(cn);
            if (mc) changed |= patchRefresh(cn);
            if (font) changed |= patchFont(cn);
            if (button) changed |= patchButton(cn);
            if ("avo".equals(transformedName)) changed |= patchHud(cn);
            if (shipCls) changed |= patchShips(cn);
            if (mc) changed |= patchShipClicks(cn);
            if (resizable) changed |= patchResizable(cn);
            if (tabs) changed |= patchTabs(cn);
            if (creative) changed |= patchCreative(cn);
            if (container) changed |= patchOffhandInventory(cn);
            if (gunCls) changed |= patchGuns(cn); // после кораблей: свои вставки — в самое начало методов
            if (hoClass) changed |= patchHoBuild(cn);
            if (npc) changed |= patchNpc(cn);
            if (npc) changed |= patchScaleRender(cn);
            if (eyeCls) changed |= patchEye(cn);
            if (ARENA.contains(transformedName)) changed |= patchArena(cn);
            if (!changed) return bytes;
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(cw);
            return cw.toByteArray();
        } catch (Throwable t) {
            System.err.println("[loader] не удалось пропатчить " + transformedName + ": " + t);
            return bytes;
        }
    }

    static volatile boolean hoReach, hoDelay, hoClip, hoPush;
    private boolean patchHoBuild(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            if (cn.name.equals("bda") && m.name.equals("d") && m.desc.equals("()F")) {
                InsnList l = new InsnList();
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/HoBuild", "reach", "(F)F", false));
                beforeReturns(m, Opcodes.FRETURN, l);
                hoReach = changed = true;
            } else if (cn.name.equals("ave") && m.name.equals("ax") && m.desc.equals("()V")) {
                for (AbstractInsnNode n : m.instructions.toArray()) {
                    if (!(n instanceof FieldInsnNode)) continue;
                    FieldInsnNode f = (FieldInsnNode)n;
                    if (f.getOpcode() == Opcodes.PUTFIELD && f.owner.equals("ave") && f.name.equals("ap") && f.desc.equals("I")) {
                        m.instructions.insertBefore(n, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/HoBuild", "delay", "(I)I", false));
                        hoDelay = changed = true;
                    }
                }
            } else if (cn.name.equals("pk") && m.name.equals("d") && m.desc.equals("(DDD)V")) {
                for (AbstractInsnNode n : m.instructions.toArray()) {
                    if (!(n instanceof FieldInsnNode)) continue;
                    FieldInsnNode f = (FieldInsnNode)n;
                    if (f.getOpcode() == Opcodes.GETFIELD && f.owner.equals("pk") && f.name.equals("T") && f.desc.equals("Z")) {
                        m.instructions.insertBefore(n, new InsnNode(Opcodes.DUP));
                        m.instructions.insert(n, new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189HoBuild", "noClip", "(Lpk;Z)Z", false));
                        hoClip = changed = true;
                        break;
                    }
                }
                // «Хамелеон»: прилипание к стене и двойной прыжок (Mc189Move)
                InsnList end = new InsnList();
                end.add(new VarInsnNode(Opcodes.ALOAD, 0));
                end.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Move", "after", "(Lpk;)V", false));
                beforeReturns(m, Opcodes.RETURN, end);
                LabelNode walk = new LabelNode();
                InsnList start = new InsnList();
                start.add(new VarInsnNode(Opcodes.ALOAD, 0));
                start.add(new VarInsnNode(Opcodes.DLOAD, 3));
                start.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Move", "before", "(Lpk;D)Z", false));
                start.add(new JumpInsnNode(Opcodes.IFEQ, walk));
                start.add(new InsnNode(Opcodes.RETURN));
                start.add(walk);
                start.add(new FrameNode(Opcodes.F_NEW, 4, new Object[] {"pk", Opcodes.DOUBLE, Opcodes.DOUBLE, Opcodes.DOUBLE}, 0, new Object[0]));
                m.instructions.insert(start);
                changed = true;
            } else if (cn.name.equals("bew") && m.name.equals("j") && m.desc.equals("(DDD)Z")) {
                // маленький игрок («Хамелеон»): игра не выталкивает его из щелей ниже своего роста
                LabelNode go = new LabelNode();
                InsnList pre = new InsnList();
                pre.add(new VarInsnNode(Opcodes.ALOAD, 0));
                pre.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Scale", "noPush", "(Ljava/lang/Object;)Z", false));
                pre.add(new JumpInsnNode(Opcodes.IFEQ, go));
                pre.add(new InsnNode(Opcodes.ICONST_0));
                pre.add(new InsnNode(Opcodes.IRETURN));
                pre.add(go);
                pre.add(new FrameNode(Opcodes.F_NEW, 4, new Object[] {"bew", Opcodes.DOUBLE, Opcodes.DOUBLE, Opcodes.DOUBLE}, 0, new Object[0]));
                m.instructions.insert(pre);
                Scale.hookPush = true;
                for (AbstractInsnNode n : m.instructions.toArray()) {
                    if (!(n instanceof FieldInsnNode)) continue;
                    FieldInsnNode f = (FieldInsnNode)n;
                    if (f.getOpcode() == Opcodes.GETFIELD && f.name.equals("T") && f.desc.equals("Z")) {
                        m.instructions.insertBefore(n, new InsnNode(Opcodes.DUP));
                        m.instructions.insert(n, new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189HoBuild", "noClip", "(Lpk;Z)Z", false));
                        hoPush = changed = true;
                        break;
                    }
                }
            }
        }
        return changed;
    }

    /**
     * Bootstrap.checkAddress из com.mojang:netty (patchy) перед каждым подключением делает обратный DNS по IP
     * (getHostName) и качает список «запрещённых серверов» Mojang. У IP нашего сервера нет PTR, и Windows ждёт
     * таймауты резолвера: 15–20 с от «Connecting» до первого пакета (JFR: поток Server Connector в
     * Inet6AddressImpl.getHostByAddr / lookupAllHostAddr). Наш клиент ходит только на наш сервер — проверка не нужна:
     * checkAddress сразу возвращает null («адрес разрешён»).
     */
    static volatile boolean injectedNoBlocklist;
    static byte[] noBlockedServers(byte[] bytes) {
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(bytes).accept(cn, 0);
            for (MethodNode m : cn.methods) {
                if (!m.name.equals("checkAddress") || !m.desc.equals("(Ljava/net/SocketAddress;)Lio/netty/channel/ChannelFuture;")) continue;
                m.instructions.clear(); // тело целиком: без недостижимого старого кода и его кадров
                m.tryCatchBlocks.clear();
                if (m.localVariables != null) m.localVariables.clear();
                m.instructions.add(new InsnNode(Opcodes.ACONST_NULL));
                m.instructions.add(new InsnNode(Opcodes.ARETURN));
                ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                cn.accept(cw);
                injectedNoBlocklist = true;
                return cw.toByteArray();
            }
        } catch (Throwable t) {
            System.err.println("[loader] Bootstrap.checkAddress не изменён: " + t);
        }
        return bytes;
    }

    /** handlePlayerPosLook (bcy.a(fi)): в конце — Mc189Tp.placed() (телепорт без пролёта камеры). */
    public static volatile boolean injectedPlaced;
    static boolean patchPlaced(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("a") || !m.desc.equals("(Lfi;)V") || (m.access & Opcodes.ACC_STATIC) != 0) continue;
            InsnList l = new InsnList();
            l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Tp", "placed", "()V", false));
            beforeReturns(m, Opcodes.RETURN, l);
            injectedPlaced = true;
            return true;
        }
        return false;
    }

    /** handleUpdateSign (bcy.a(hw)): после проверки потока — «if (Mc189Sign.update(пакет)) return;» (таблички 26.3). */
    public static volatile boolean injectedSign;
    static boolean patchSign(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("a") || !m.desc.equals("(Lhw;)V") || (m.access & Opcodes.ACC_STATIC) != 0) continue;
            AbstractInsnNode first = null;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() == Opcodes.INVOKESTATIC) { first = in; break; }
            }
            if (first == null) return false;
            LabelNode go = new LabelNode();
            InsnList l = new InsnList();
            l.add(new VarInsnNode(Opcodes.ALOAD, 1));
            l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Sign", "update", "(Lhw;)Z", false));
            l.add(new JumpInsnNode(Opcodes.IFEQ, go));
            l.add(new InsnNode(Opcodes.RETURN));
            l.add(go);
            l.add(new FrameNode(Opcodes.F_NEW, 2, new Object[] {cn.name, "hw"}, 0, new Object[0]));
            m.instructions.insert(first, l);
            injectedSign = true;
            return true;
        }
        return false;
    }

    /** «if (Mc189Npc.render(игрок, x, y, z, yaw, pt)) return;» в начало RenderPlayer.doRender (bln) */
    public static volatile boolean injectedNpc;
    static boolean patchNpc(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if ((m.name.equals("b") || m.name.equals("c")) && m.desc.equals("(Lbet;)V")) { // рука от первого лица — не в позе
                InsnList off = new InsnList();
                off.add(new InsnNode(Opcodes.ICONST_0));
                off.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Pose", "hand", "(Z)V", false));
                beforeReturns(m, Opcodes.RETURN, off);
                InsnList on = new InsnList();
                on.add(new InsnNode(Opcodes.ICONST_1));
                on.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Pose", "hand", "(Z)V", false));
                m.instructions.insert(on);
            }
            if (!m.name.equals("a") || !m.desc.equals("(Lbet;DDDFF)V") || (m.access & Opcodes.ACC_STATIC) != 0) continue;
            LabelNode go = new LabelNode();
            InsnList l = new InsnList();
            l.add(new VarInsnNode(Opcodes.ALOAD, 1));
            l.add(new VarInsnNode(Opcodes.DLOAD, 2));
            l.add(new VarInsnNode(Opcodes.DLOAD, 4));
            l.add(new VarInsnNode(Opcodes.DLOAD, 6));
            l.add(new VarInsnNode(Opcodes.FLOAD, 8));
            l.add(new VarInsnNode(Opcodes.FLOAD, 9));
            l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Npc", "render", "(Lbet;DDDFF)Z", false));
            // тень маленького игрока — тоже маленькая (Scale.shadow ставит размер тени перед отрисовкой)
            // раскраска: после отрисовки — как стоят части тела (Mc189Cam.drawn)
            InsnList dr = new InsnList();
            dr.add(new VarInsnNode(Opcodes.ALOAD, 0));
            dr.add(new VarInsnNode(Opcodes.ALOAD, 1));
            dr.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Cam", "drawn", "(Lbln;Lbet;)V", false));
            dr.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/ArenaShade", "end", "()V", false));
            beforeReturns(m, Opcodes.RETURN, dr);
            Scale.hookDrawn = true;
            InsnList sh = new InsnList();
            sh.add(new VarInsnNode(Opcodes.ALOAD, 0));
            sh.add(new VarInsnNode(Opcodes.ALOAD, 1));
            sh.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Scale", "shadow", "(Ljava/lang/Object;Ljava/lang/Object;)V", false));
            l.insert(sh);
            l.add(new JumpInsnNode(Opcodes.IFEQ, go));
            l.add(new InsnNode(Opcodes.RETURN));
            l.add(go);
            l.add(new FrameNode(Opcodes.F_NEW, 7, new Object[] {cn.name, "bet", Opcodes.DOUBLE, Opcodes.DOUBLE, Opcodes.DOUBLE, Opcodes.FLOAT, Opcodes.FLOAT}, 0, new Object[0]));
            // мини-игра: игрок затенён, как блоки (ArenaShade); ник — уже без этого
            l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/ArenaShade", "begin", "()V", false));
            // поза «Хамелеона»: тело не крутится за взглядом
            l.add(new VarInsnNode(Opcodes.ALOAD, 1));
            l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Pose", "start", "(Lbet;)V", false));
            m.instructions.insert(l);
            for (MethodNode nm : cn.methods)
                if (nm.name.equals("a") && nm.desc.equals("(Lbet;DDDLjava/lang/String;FD)V")) {
                    nm.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/ArenaShade", "end", "()V", false));
                    ArenaShade.hooked = true;
                }
            injectedNpc = true;
            return true;
        }
        return false;
    }

    static final java.util.Set<String> ARENA = new java.util.HashSet<String>(java.util.Arrays.asList("ave", "bfk", "pk", "bnm", "Config", "bbj"));

    /** Правила мини-игры (Arena): яркость, мягкий и динамический свет, ресурс-паки, пыль под ногами. */
    private static boolean patchArena(ClassNode cn) {
        int n = 0;
        for (MethodNode m : cn.methods) {
            String k = m.name + m.desc;
            if (cn.name.equals("bfk")) { // яркость avh.aJ
                for (AbstractInsnNode in : m.instructions.toArray()) {
                    if (in.getOpcode() != Opcodes.GETFIELD || !((FieldInsnNode) in).owner.equals("avh") || !((FieldInsnNode) in).name.equals("aJ")) continue;
                    m.instructions.insert(in, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Arena", "gamma", "(F)F", false));
                    Arena.hooks.add("gamma");
                    n++;
                }
            } else if (cn.name.equals("ave") && k.equals("x()Z")) {
                n += arenaReturn(m, Opcodes.IRETURN, "ao", "(Z)Z");
            } else if (cn.name.equals("Config") && k.equals("getAmbientOcclusionLevel()F")) {
                n += arenaReturn(m, Opcodes.FRETURN, "aoLevel", "(F)F");
            } else if (cn.name.equals("Config") && (k.equals("isDynamicLights()Z") || k.equals("isDynamicLightsFast()Z"))) {
                n += arenaReturn(m, Opcodes.IRETURN, "dynamic", "(Z)Z");
            } else if (cn.name.equals("pk") && k.equals("Z()V")) {
                guard(m, "Arena", "noDust", "()Z", new InsnList(), new Object[] {cn.name});
                Arena.hooks.add("dust");
                n++;
            } else if (cn.name.equals("bbj") && k.equals("a(FFFFFFLpk;)V")) { // поза: после всех углов игры и оружия
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new VarInsnNode(Opcodes.ALOAD, 7));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Pose", "angles", "(Lbbj;Lpk;)V", false));
                beforeReturns(m, Opcodes.RETURN, l);
                Arena.hooks.add("pose");
                n++;
            } else if (cn.name.equals("bnm") && k.equals("a(Ljava/util/List;)V")) {
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ALOAD, 1));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Arena", "packs", "(Ljava/util/List;)Ljava/util/List;", false));
                l.add(new VarInsnNode(Opcodes.ASTORE, 1));
                m.instructions.insert(l);
                Arena.hooks.add("packs");
                n++;
            }
        }
        return n > 0;
    }

    private static int arenaReturn(MethodNode m, int op, String hook, String desc) {
        InsnList l = new InsnList();
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Arena", hook, desc, false));
        beforeReturns(m, op, l);
        Arena.hooks.add(hook);
        return 1;
    }

    /** «Scale.pre(игрок)» в начало RenderPlayer.preRenderCallback (bln.a(bet,F)): маленькие игроки («Хамелеон»). */
    static boolean patchScaleRender(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("a") || !m.desc.equals("(Lbet;F)V") || (m.access & Opcodes.ACC_STATIC) != 0) continue;
            InsnList l = new InsnList();
            l.add(new VarInsnNode(Opcodes.ALOAD, 1));
            l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Scale", "pre", "(Ljava/lang/Object;)V", false));
            m.instructions.insert(l);
            Scale.hookRender = true;
            return true;
        }
        return false;
    }

    /** EntityPlayer.getEyeHeight (wn.aS()F): перед каждым freturn — Scale.eye(значение, this). */
    static boolean patchEye(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("aS") || !m.desc.equals("()F")) continue;
            for (AbstractInsnNode n : m.instructions.toArray()) {
                if (n.getOpcode() != Opcodes.FRETURN) continue;
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Scale", "eye", "(FLjava/lang/Object;)F", false));
                m.instructions.insertBefore(n, l);
                Scale.hookEye = true;
            }
            return Scale.hookEye;
        }
        return false;
    }

    static volatile boolean offhandDrawHook, offhandClickHook, offhandKeyHook;
    private boolean patchOffhandInventory(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            if (m.name.equals("a") && m.desc.equals("(IIF)V")) {
                for (AbstractInsnNode n : m.instructions.toArray()) {
                    if (!(n instanceof MethodInsnNode)) continue;
                    MethodInsnNode call = (MethodInsnNode)n;
                    if (call.name.equals("a") && call.desc.equals("(FII)V") && call.owner.equals("ayl")) {
                        InsnList l = new InsnList();
                        l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Offhand", "inventoryDraw", "(Layl;)V", false));
                        m.instructions.insert(n, l);
                        offhandDrawHook = true;
                        changed = true;
                        break;
                    }
                }
            } else if (m.name.equals("a") && m.desc.equals("(CI)V")) {
                InsnList l = new InsnList();
                LabelNode next = new LabelNode();
                l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new VarInsnNode(Opcodes.ILOAD, 2));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Offhand", "inventoryKey", "(Layl;I)Z", false));
                l.add(new JumpInsnNode(Opcodes.IFEQ, next));
                l.add(new InsnNode(Opcodes.RETURN));
                l.add(next);
                l.add(new FrameNode(Opcodes.F_NEW, 3, new Object[]{cn.name, Opcodes.INTEGER, Opcodes.INTEGER}, 0, new Object[0]));
                m.instructions.insert(l);
                offhandKeyHook = true;
                changed = true;
            } else if (m.name.equals("a") && m.desc.equals("(III)V")) {
                InsnList l = new InsnList();
                LabelNode next = new LabelNode();
                l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new VarInsnNode(Opcodes.ILOAD, 1));
                l.add(new VarInsnNode(Opcodes.ILOAD, 2));
                l.add(new VarInsnNode(Opcodes.ILOAD, 3));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Offhand", "inventoryClick", "(Layl;III)Z", false));
                l.add(new JumpInsnNode(Opcodes.IFEQ, next));
                l.add(new InsnNode(Opcodes.RETURN));
                l.add(next);
                l.add(new FrameNode(Opcodes.F_NEW, 4, new Object[]{cn.name, Opcodes.INTEGER, Opcodes.INTEGER, Opcodes.INTEGER}, 0, new Object[0]));
                m.instructions.insert(l);
                offhandClickHook = true;
                changed = true;
            }
        }
        return changed;
    }

    private boolean patchMinecraft(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            if (hasString(m, "LWJGL Version: ")) { // startGame()
                for (AbstractInsnNode in : m.instructions.toArray()) {
                    if (in.getOpcode() == Opcodes.RETURN) {
                        m.instructions.insertBefore(in, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Hooks", "gameStarted", "()V", false));
                        injectedGameStarted = changed = true;
                    }
                }
            }
            changed |= patchSplash(cn, m);
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in instanceof MethodInsnNode && in.getOpcode() == Opcodes.INVOKESTATIC) {
                    MethodInsnNode mi = (MethodInsnNode) in;
                    if (mi.owner.equals("org/lwjgl/opengl/Display") && mi.name.equals("update") && mi.desc.equals("()V")) {
                        m.instructions.insertBefore(in, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Perf", "beforeSwap", "()V", false));
                        injectedSwap = changed = true;
                    }
                }
            }
        }
        if (!injectedGameStarted) System.err.println("[loader] не нашёл startGame в " + cn.name);
        if (!injectedSwap) System.err.println("[loader] не нашёл Display.update в " + cn.name);
        return changed;
    }

    static volatile int injectedSplash;

    /**
     * Экран загрузки (Splash): в createDisplay после Display.create — Splash.open() перед возвратом; в drawSplashScreen
     * (метод, где грузится «logo») — в начале «если рисуем свой, выйти».
     */
    private boolean patchSplash(ClassNode cn, MethodNode m) {
        if (hasString(m, "Couldn't set pixel format")) {
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() == Opcodes.RETURN) m.instructions.insertBefore(in, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Splash", "open", "()V", false));
            }
            injectedSplash++;
            return true;
        }
        if (!hasString(m, "Unable to load logo: ") || !m.desc.endsWith(")V")) return false;
        LabelNode go = new LabelNode();
        InsnList l = new InsnList();
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Splash", "instead", "()Z", false));
        l.add(new JumpInsnNode(Opcodes.IFEQ, go));
        l.add(new InsnNode(Opcodes.RETURN));
        l.add(go);
        l.add(new FrameNode(Opcodes.F_NEW, 2, new Object[] {cn.name, org.objectweb.asm.Type.getArgumentTypes(m.desc)[0].getInternalName()}, 0, new Object[0]));
        m.instructions.insert(l);
        injectedSplash++;
        return true;
    }

    private boolean patchProfiler(ClassNode cn) {
        MethodNode start = null, end = null;
        for (MethodNode m : cn.methods) {
            if ((m.access & Opcodes.ACC_STATIC) != 0) continue;
            if (m.desc.equals("()V") && hasString(m, PROFILER_MARK)) end = m;
        }
        if (end == null) return false;
        for (MethodNode m : cn.methods) {
            if ((m.access & Opcodes.ACC_STATIC) != 0 || !m.desc.equals("(Ljava/lang/String;)V")) continue;
            // endStartSection(String) вызывает this.endSection() — его пропускаем
            boolean callsEnd = false;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in instanceof MethodInsnNode) {
                    MethodInsnNode mi = (MethodInsnNode) in;
                    if (mi.owner.equals(cn.name) && mi.name.equals(end.name) && mi.desc.equals("()V")) callsEnd = true;
                }
            }
            if (!callsEnd) start = m;
        }
        if (start == null) return false;
        InsnList s = new InsnList();
        s.add(new VarInsnNode(Opcodes.ALOAD, 1));
        s.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Perf", "start", "(Ljava/lang/String;)V", false));
        start.instructions.insert(s);
        end.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Perf", "end", "()V", false));
        injectedProfiler = true;
        System.out.println("[loader] профайлер " + cn.name + ": " + start.name + "/" + end.name);
        return true;
    }

    /** NetHandlerPlayClient.handleCustomPayload: после переключения на главный поток — if (Tall.onPayload(this, p)) return; */
    private boolean patchPayload(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if ((m.access & Opcodes.ACC_STATIC) != 0 || !hasString(m, PAYLOAD_MARK)) continue;
            org.objectweb.asm.Type[] args = org.objectweb.asm.Type.getArgumentTypes(m.desc);
            if (args.length != 1 || !m.desc.endsWith(")V")) continue;
            AbstractInsnNode first = null;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() == Opcodes.INVOKESTATIC) { first = in; break; }
            }
            if (first == null) continue;
            LabelNode go = new LabelNode();
            InsnList l = new InsnList();
            l.add(new VarInsnNode(Opcodes.ALOAD, 0));
            l.add(new VarInsnNode(Opcodes.ALOAD, 1));
            l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Tall", "onPayload", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false));
            l.add(new JumpInsnNode(Opcodes.IFEQ, go));
            l.add(new InsnNode(Opcodes.RETURN));
            l.add(go);
            l.add(new FrameNode(Opcodes.F_NEW, 2, new Object[] {cn.name, args[0].getInternalName()}, 0, new Object[0]));
            m.instructions.insert(first, l);
            injectedPayload = true;
            System.out.println("[loader] сообщения сервера: " + cn.name + "." + m.name + m.desc);
            return true;
        }
        return false;
    }

    /** NetworkPlayerInfo: getLocationSkin g(), getLocationCape h(), getSkinType f() — перед return: Skins.x(this, значение). */
    private boolean patchSkins(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            String hook = m.name.equals("g") && m.desc.equals("()Ljy;") ? "skin"
                    : m.name.equals("h") && m.desc.equals("()Ljy;") ? "cape"
                    : m.name.equals("f") && m.desc.equals("()Ljava/lang/String;") ? "model" : null;
            if (hook == null) continue;
            String ret = org.objectweb.asm.Type.getReturnType(m.desc).getInternalName();
            boolean here = false;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() != Opcodes.ARETURN) continue;
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new InsnNode(Opcodes.SWAP));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Skins", hook, "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false));
                l.add(new TypeInsnNode(Opcodes.CHECKCAST, ret));
                m.instructions.insertBefore(in, l);
                changed = here = true;
            }
            if (here) injectedSkins++;
        }
        return changed;
    }

    static volatile boolean injectedBakery, injectedItemOverlay, injectedRefresh;

    /** RenderItem.renderItemOverlayIntoGUI(FontRenderer, ItemStack, x, y, String): перед return — Mc189Item.overlay(stack, x, y). */
    public static volatile boolean injectedItemAnim;

    private boolean patchItemOverlay(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            if (m.name.equals("a") && m.desc.equals("(Lzx;Lboq;)V") && (m.access & Opcodes.ACC_STATIC) == 0) { // renderItem: предмет с анимацией
                InsnList a = new InsnList();
                a.add(new VarInsnNode(Opcodes.ALOAD, 1));
                a.add(new VarInsnNode(Opcodes.ALOAD, 2));
                guardIn(m, "Mc189ItemAnim", "render", "(Lzx;Lboq;)Z", a, new Object[] {cn.name, "zx", "boq"});
                injectedItemAnim = changed = true;
                continue;
            }
            if (!m.name.equals("a") || !m.desc.equals("(Lavn;Lzx;IILjava/lang/String;)V")) continue;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() != Opcodes.RETURN) continue;
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ALOAD, 2));
                l.add(new VarInsnNode(Opcodes.ILOAD, 3));
                l.add(new VarInsnNode(Opcodes.ILOAD, 4));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Item", "overlay", "(Lzx;II)V", false));
                m.instructions.insertBefore(in, l);
                injectedItemOverlay = changed = true;
            }
        }
        return changed;
    }

    /** Minecraft.refreshResources e()V: в начало — Items.beforeRefresh(this) (пак предметов, кэш до первой загрузки). */
    private boolean patchRefresh(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("e") || !m.desc.equals("()V") || (m.access & Opcodes.ACC_STATIC) != 0) continue;
            InsnList l = new InsnList();
            l.add(new VarInsnNode(Opcodes.ALOAD, 0));
            l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Items", "beforeRefresh", "(Ljava/lang/Object;)V", false));
            m.instructions.insert(l);
            injectedRefresh = true;
            return true;
        }
        return false;
    }
    static volatile int injectedFont;

    /**
     * FontRenderer: в начало renderChar(CZ)F, getCharWidth(C)I и getCharWidthFloat(C)F (OptiFine) —
     * «r = Fonts.x(this, c[, italic]); if (r >= 0) return r;» (свой шрифт для всего текста).
     */
    private boolean patchFont(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            String hook, desc;
            boolean isFloat;
            if (m.name.equals("a") && m.desc.equals("(CZ)F")) { hook = "render"; desc = "(Ljava/lang/Object;CZ)F"; isFloat = true; }
            else if (m.name.equals("a") && m.desc.equals("(C)I")) { hook = "width"; desc = "(Ljava/lang/Object;C)I"; isFloat = false; }
            else if (m.name.equals("getCharWidthFloat") && m.desc.equals("(C)F")) { hook = "widthF"; desc = "(Ljava/lang/Object;C)F"; isFloat = true; }
            else continue;
            boolean two = hook.equals("render");
            LabelNode go = new LabelNode();
            InsnList l = new InsnList();
            l.add(new VarInsnNode(Opcodes.ALOAD, 0));
            l.add(new VarInsnNode(Opcodes.ILOAD, 1));
            if (two) l.add(new VarInsnNode(Opcodes.ILOAD, 2));
            l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Fonts", hook, desc, false));
            l.add(new InsnNode(Opcodes.DUP));
            if (isFloat) {
                l.add(new InsnNode(Opcodes.FCONST_0));
                l.add(new InsnNode(Opcodes.FCMPL));
            }
            l.add(new JumpInsnNode(Opcodes.IFLT, go));
            l.add(new InsnNode(isFloat ? Opcodes.FRETURN : Opcodes.IRETURN));
            l.add(go);
            Object[] locals = two ? new Object[] {cn.name, Opcodes.INTEGER, Opcodes.INTEGER} : new Object[] {cn.name, Opcodes.INTEGER};
            l.add(new FrameNode(Opcodes.F_NEW, locals.length, locals, 1, new Object[] {isFloat ? Opcodes.FLOAT : Opcodes.INTEGER}));
            l.add(new InsnNode(Opcodes.POP));
            m.instructions.insert(l);
            injectedFont++;
            changed = true;
        }
        return changed;
    }

    static volatile int injectedButton;

    /** GuiButton.drawButton: drawCenteredString(…) → Fonts.button(…, ширина кнопки): длинная надпись сжимается. */
    private boolean patchButton(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("a") || !m.desc.equals("(Lave;II)V")) continue;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() != Opcodes.INVOKEVIRTUAL) continue;
                MethodInsnNode mi = (MethodInsnNode) in;
                if (!mi.name.equals("a") || !mi.desc.equals("(Lavn;Ljava/lang/String;III)V")) continue;
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new FieldInsnNode(Opcodes.GETFIELD, "avs", "f", "I"));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Fonts", "button",
                        "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;IIII)V", false));
                m.instructions.insertBefore(in, l);
                m.instructions.remove(in);
                injectedButton++;
                changed = true;
            }
        }
        return changed;
    }

    /** сколько вызовов слушателей перезагрузки ресурсов обёрнуто отметками времени (docs/FAST-START.md З4) */
    static volatile int injectedReload;

    /**
     * SimpleReloadableResourceManager (bnn): каждый вызов IResourceManagerReloadListener.onResourceManagerReload
     * (bnj.a(bni)) — между Join.reloadStart(слушатель, менеджер) и Join.reloadEnd(): в логе видно, кто сколько грузит.
     */
    private boolean patchReloadTiming(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            // каждый открытый файл — повод обновить экран загрузки (сам решает, не рано ли)
            if (m.name.equals("a") && m.desc.equals("(Ljy;)Lbnh;")) {
                m.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Splash", "tick", "()V", false));
                changed = true;
            }
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() != Opcodes.INVOKEINTERFACE) continue;
                MethodInsnNode mi = (MethodInsnNode) in;
                if (!mi.owner.equals("bnj") || !mi.name.equals("a") || !mi.desc.equals("(Lbni;)V")) continue;
                InsnList before = new InsnList();
                before.add(new InsnNode(Opcodes.DUP2));
                before.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Join", "reloadStart", "(Ljava/lang/Object;Ljava/lang/Object;)V", false));
                m.instructions.insertBefore(in, before);
                m.instructions.insert(in, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Join", "reloadEnd", "()V", false));
                injectedReload++;
                changed = true;
            }
        }
        return changed;
    }

    /**
     * SoundHandler (bpz) a(jy, bph): manager.getResource(файл).getInputStream() — только проверка, что файл есть; вместо неё
     * SoundFiles.check(manager, файл), который файл не открывает. Поток остаётся null: игра его лишь закрывает (closeQuietly).
     */
    private boolean patchSounds(ClassNode cn) {
        if ("0".equals(System.getProperty("mc189.fastsounds"))) return false;
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("a") || !m.desc.equals("(Ljy;Lbph;)V")) continue;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (!(in instanceof MethodInsnNode) || !(in.getNext() instanceof MethodInsnNode)) continue;
                MethodInsnNode get = (MethodInsnNode) in, open = (MethodInsnNode) in.getNext();
                if (!get.owner.equals("bni") || !get.desc.equals("(Ljy;)Lbnh;") || !open.owner.equals("bnh") || !open.desc.equals("()Ljava/io/InputStream;")) continue;
                m.instructions.set(open, new InsnNode(Opcodes.ACONST_NULL));
                m.instructions.set(get, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/SoundFiles", "check", "(Ljava/lang/Object;Ljava/lang/Object;)V", false));
                return true;
            }
        }
        System.err.println("[loader] проверка звуков: место в SoundHandler не нашлось — старт как раньше");
        return false;
    }

    /** ModelBakery.setupModelRegistry()IRegistry: перед return — BBModels.inject(реестр, this), реестр остаётся на стеке;
     *  в начало — отметка времени (docs/FAST-START.md З4). */
    private boolean patchBakery(ClassNode cn) {
        for (MethodNode m : cn.methods) { // выпечка модели: файлов уже не читает — обновлять экран загрузки отсюда
            if (m.desc.startsWith("(Lbgl;") && m.desc.endsWith(")Lboq;") && (m.access & Opcodes.ACC_STATIC) == 0)
                m.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Splash", "tick", "()V", false));
        }
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("a") || !m.desc.equals("()Ldb;")) continue;
            InsnList start = new InsnList();
            start.add(new LdcInsnNode("модели: начало (ModelBakery)"));
            start.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Join", "boot", "(Ljava/lang/String;)V", false));
            m.instructions.insert(start);
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() != Opcodes.ARETURN) continue;
                InsnList l = new InsnList();
                l.add(new InsnNode(Opcodes.DUP));
                l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/BBModels", "inject", "(Ljava/lang/Object;Ljava/lang/Object;)V", false));
                m.instructions.insertBefore(in, l);
                injectedBakery = true;
            }
        }
        return injectedBakery;
    }


    /** какие вставки кораблей сделаны (имя → да); ждём 12: отрисовка, камера, рука, прицел-под-курсором, мышь, тик, HUD, ПКМ+ЛКМ, колесо, Esc, зажатая ЛКМ */
    static final Map<String, Boolean> injectedShips = new ConcurrentHashMap<String, Boolean>();

    /** Вставка «if (Ships.x(...)) return;» в начало метода; args — загрузки аргументов, desc — описание хука (boolean). */
    private static void guard(MethodNode m, String cls, String hook, String hookDesc, InsnList args, Object[] locals) {
        guardIn(m, "mc189/loader/" + cls, hook, hookDesc, args, locals);
    }

    private static void guardIn(MethodNode m, String cls, String hook, String hookDesc, InsnList args, Object[] locals) {
        LabelNode go = new LabelNode();
        InsnList l = new InsnList();
        l.add(args);
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, cls, hook, hookDesc, false));
        l.add(new JumpInsnNode(Opcodes.IFEQ, go));
        l.add(new InsnNode(Opcodes.RETURN));
        l.add(go);
        l.add(new FrameNode(Opcodes.F_NEW, locals.length, locals, 0, new Object[0]));
        m.instructions.insert(l);
    }

    /** Маленький игрок: ближняя граница 0.05f перед каждым gluPerspective (bfk) → Scale.near; качание шага — выключить. */
    private static boolean patchNear(ClassNode cn) {
        int n = 0;
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (!(in instanceof MethodInsnNode) || !((MethodInsnNode) in).name.equals("gluPerspective")) continue;
                AbstractInsnNode p = in;
                for (int k = 0; k < 12 && p != null; k++, p = p.getPrevious()) {
                    if (!(p instanceof LdcInsnNode) || !Float.valueOf(0.05f).equals(((LdcInsnNode) p).cst)) continue;
                    m.instructions.insert(p, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Scale", "near", "(F)F", false));
                    n++;
                    break;
                }
            }
        }
        for (MethodNode m : cn.methods)
            if (m.name.equals("e") && m.desc.equals("(F)V") && (m.access & Opcodes.ACC_STATIC) == 0) { // setupViewBobbing
                guard(m, "Scale", "noBob", "()Z", new InsnList(), new Object[] {cn.name, Opcodes.FLOAT});
                Scale.hookBob = true;
            }
        Scale.hookNear = n;
        return n > 0 || Scale.hookBob;
    }

    /**
     * Корабли: RenderGlobal.renderEntities (в конце — Ships.render), EntityRenderer.orientCamera f(F)V / renderHand b(FI)V /
     * getMouseOver a(F)V, Entity.setAngles c(FF)V, EntityPlayerSP.onUpdate t_()V, GuiIngame.showCrosshair b()Z.
     */
    private boolean patchShips(ClassNode cn) {
        boolean changed = cn.name.equals("bfk") && patchNear(cn);
        for (MethodNode m : cn.methods) {
            if ((m.access & Opcodes.ACC_STATIC) != 0) continue;
            if (cn.name.equals("bfr") && m.name.equals("a") && m.desc.equals("(Lpk;Lbia;F)V")) {
                for (AbstractInsnNode in : m.instructions.toArray()) {
                    if (in.getOpcode() != Opcodes.RETURN) continue;
                    InsnList l = new InsnList();
                    l.add(new VarInsnNode(Opcodes.FLOAD, 3));
                    l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Ships", "render", "(F)V", false));
                    m.instructions.insertBefore(in, l);
                }
                injectedShips.put("render", true);
                changed = true;
            } else if (cn.name.equals("bfk") && m.name.equals("f") && m.desc.equals("(F)V")) {
                InsnList a = new InsnList();
                a.add(new VarInsnNode(Opcodes.FLOAD, 1));
                // маленький игрок и раскраска — своя камера (под кораблём: guard вставляет в начало)
                InsnList a2 = new InsnList();
                a2.add(new VarInsnNode(Opcodes.FLOAD, 1));
                guardIn(m, "Mc189Cam", "orient", "(F)Z", a2, new Object[] {cn.name, Opcodes.FLOAT});
                Scale.hookOrient = true;
                guard(m, "Ships", "orient", "(F)Z", a, new Object[] {cn.name, Opcodes.FLOAT});
                injectedShips.put("orient", true);
                changed = true;
            } else if (cn.name.equals("bfk") && m.name.equals("b") && m.desc.equals("(FI)V")) {
                guard(m, "Ships", "noHand", "()Z", new InsnList(), new Object[] {cn.name, Opcodes.FLOAT, Opcodes.INTEGER});
                injectedShips.put("hand", true);
                changed = true;
            } else if (cn.name.equals("bfk") && m.name.equals("a") && m.desc.equals("(F)V")) {
                guard(m, "Ships", "noPick", "()Z", new InsnList(), new Object[] {cn.name, Opcodes.FLOAT});
                injectedShips.put("pick", true);
                changed = true;
            } else if (cn.name.equals("pk") && m.name.equals("c") && m.desc.equals("(FF)V")) {
                InsnList a = new InsnList();
                a.add(new VarInsnNode(Opcodes.ALOAD, 0));
                a.add(new VarInsnNode(Opcodes.FLOAD, 1));
                a.add(new VarInsnNode(Opcodes.FLOAD, 2));
                guard(m, "Ships", "angles", "(Ljava/lang/Object;FF)Z", a, new Object[] {cn.name, Opcodes.FLOAT, Opcodes.FLOAT});
                injectedShips.put("angles", true);
                changed = true;
            } else if (cn.name.equals("bew") && m.name.equals("t_") && m.desc.equals("()V")) {
                InsnList a = new InsnList();
                a.add(new VarInsnNode(Opcodes.ALOAD, 0));
                guard(m, "Ships", "playerTick", "(Ljava/lang/Object;)Z", a, new Object[] {cn.name});
                injectedShips.put("tick", true);
                changed = true;
            } else if (cn.name.equals("avo") && m.name.equals("b") && m.desc.equals("()Z")) {
                LabelNode go = new LabelNode();
                InsnList l = new InsnList();
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Ships", "crosshair", "()Z", false));
                l.add(new JumpInsnNode(Opcodes.IFEQ, go));
                l.add(new InsnNode(Opcodes.ICONST_0));
                l.add(new InsnNode(Opcodes.IRETURN));
                l.add(go);
                l.add(new FrameNode(Opcodes.F_NEW, 1, new Object[] {cn.name}, 0, new Object[0]));
                m.instructions.insert(l);
                injectedShips.put("hud", true);
                changed = true;
            } else if (cn.name.equals("wm") && m.name.equals("d") && m.desc.equals("(I)V")) {
                // InventoryPlayer.changeCurrentItem (колесо мыши): при меню навигации — выбор пункта, хотбар стоит
                InsnList a = new InsnList();
                a.add(new VarInsnNode(Opcodes.ILOAD, 1));
                guard(m, "Ships", "wheel", "(I)Z", a, new Object[] {cn.name, Opcodes.INTEGER});
                injectedShips.put("wheel", true);
                changed = true;
            }
        }
        return changed;
    }

    /**
     * Minecraft.clickMouse aw()V (ЛКМ) и rightClickMouse ax()V (ПКМ): корабль и меню навигации съедают клик;
     * displayInGameMenu p()V (Esc) — меню навигации закрывается вместо паузы; sendClickBlockToController b(Z)V —
     * held = Ships.blockClick(held) (при меню зажатая ЛКМ не ломает).
     */
    private boolean patchShipClicks(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            if ((m.access & Opcodes.ACC_STATIC) != 0) continue;
            if (m.name.equals("p") && m.desc.equals("()V")) {
                guard(m, "Ships", "escape", "()Z", new InsnList(), new Object[] {cn.name});
                injectedShips.put("esc", true);
                changed = true;
                continue;
            }
            if (m.name.equals("b") && m.desc.equals("(Z)V")) {
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ILOAD, 1));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Ships", "blockClick", "(Z)Z", false));
                l.add(new VarInsnNode(Opcodes.ISTORE, 1));
                m.instructions.insert(l);
                injectedShips.put("hold", true);
                changed = true;
                continue;
            }
            if (!m.desc.equals("()V")) continue;
            boolean left = m.name.equals("aw"), right = m.name.equals("ax");
            if (!left && !right) continue;
            guard(m, "Ships", left ? "leftClick" : "rightClick", "()Z", new InsnList(), new Object[] {cn.name});
            injectedShips.put(left ? "left" : "right", true);
            changed = true;
        }
        return changed;
    }

    /** вставки вкладки TaCZ и страниц творческого инвентаря (имя → да): ждём tabs, init, drawTab, overTab, hoverTab, initGui, action, drawPage */
    static final Map<String, Boolean> injectedCreative = new ConcurrentHashMap<String, Boolean>();

    /**
     * CreativeTabs (yz) <clinit>: массив вкладок 12 → 14 («bipush 12; anewarray yz; putstatic a»), в конце —
     * Mc189Tab.init() (вкладки TaCZ с индексом 12 и «Cadance» с индексом 13). Ванильные вкладки 0..11 не меняются.
     */
    private boolean patchTabs(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("<clinit>")) continue;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() == Opcodes.ANEWARRAY && ((TypeInsnNode) in).desc.equals(cn.name)
                        && in.getNext() instanceof FieldInsnNode && in.getNext().getOpcode() == Opcodes.PUTSTATIC
                        && ((FieldInsnNode) in.getNext()).name.equals("a")) {
                    AbstractInsnNode size = in.getPrevious();
                    if (size instanceof IntInsnNode && size.getOpcode() == Opcodes.BIPUSH && ((IntInsnNode) size).operand == 12) {
                        ((IntInsnNode) size).operand = 14;
                        injectedCreative.put("tabs", true);
                        changed = true;
                    }
                }
            }
            if (!changed) break;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() != Opcodes.RETURN) continue;
                m.instructions.insertBefore(in, new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Tab", "init", "()V", false));
                injectedCreative.put("init", true);
            }
        }
        if (!changed) System.err.println("[loader] не нашёл массив вкладок в " + cn.name + ".<clinit>");
        return changed;
    }

    /** Вставка «if (Mc189Creative.hook(args)) return [false];» в начало метода. */
    private static void creativeGuard(MethodNode m, String hook, String hookDesc, InsnList args, Object[] locals, boolean retFalse) {
        LabelNode go = new LabelNode();
        InsnList l = new InsnList();
        l.add(args);
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Creative", hook, hookDesc, false));
        l.add(new JumpInsnNode(Opcodes.IFEQ, go));
        if (retFalse) {
            l.add(new InsnNode(Opcodes.ICONST_0));
            l.add(new InsnNode(Opcodes.IRETURN));
        } else l.add(new InsnNode(Opcodes.RETURN));
        l.add(go);
        l.add(new FrameNode(Opcodes.F_NEW, locals.length, locals, 0, new Object[0]));
        m.instructions.insert(l);
    }

    /**
     * GuiContainerCreative (ayu): страницы вкладок (loader/src-mc/Mc189Creative.java). drawTab a(Lyz;)V,
     * isMouseOverTab a(Lyz;II)Z, renderCreativeInventoryHoveringText b(Lyz;II)Z — скрытая вкладка не рисуется,
     * не кликается, без подсказки; initGui b()V — кнопки; actionPerformed a(Lavs;)V — листание; drawScreen a(IIF)V —
     * после super.drawScreen надпись страницы.
     */
    private boolean patchCreative(ClassNode cn) {
        boolean changed = false;
        for (MethodNode m : cn.methods) {
            if ((m.access & Opcodes.ACC_STATIC) != 0) continue;
            if (m.name.equals("a") && m.desc.equals("(Lyz;)V")) {
                InsnList a = new InsnList();
                a.add(new VarInsnNode(Opcodes.ALOAD, 1));
                creativeGuard(m, "hidden", "(Lyz;)Z", a, new Object[] {cn.name, "yz"}, false);
                injectedCreative.put("drawTab", true);
                changed = true;
            } else if ((m.name.equals("a") || m.name.equals("b")) && m.desc.equals("(Lyz;II)Z")) {
                InsnList a = new InsnList();
                a.add(new VarInsnNode(Opcodes.ALOAD, 1));
                creativeGuard(m, "hidden", "(Lyz;)Z", a, new Object[] {cn.name, "yz", Opcodes.INTEGER, Opcodes.INTEGER}, true);
                injectedCreative.put(m.name.equals("a") ? "overTab" : "hoverTab", true);
                changed = true;
            } else if (m.name.equals("b") && m.desc.equals("()V")) {
                for (AbstractInsnNode in : m.instructions.toArray()) {
                    if (in.getOpcode() != Opcodes.RETURN) continue;
                    InsnList l = new InsnList();
                    l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Creative", "init", "(Layu;)V", false));
                    m.instructions.insertBefore(in, l);
                    injectedCreative.put("initGui", true);
                    changed = true;
                }
            } else if (m.name.equals("a") && m.desc.equals("(Lavs;)V")) {
                InsnList a = new InsnList();
                a.add(new VarInsnNode(Opcodes.ALOAD, 0));
                a.add(new VarInsnNode(Opcodes.ALOAD, 1));
                creativeGuard(m, "action", "(Layu;Lavs;)Z", a, new Object[] {cn.name, "avs"}, false);
                injectedCreative.put("action", true);
                changed = true;
            } else if (m.name.equals("a") && m.desc.equals("(IIF)V")) {
                for (AbstractInsnNode in : m.instructions.toArray()) {
                    if (in.getOpcode() != Opcodes.INVOKESPECIAL) continue;
                    MethodInsnNode mi = (MethodInsnNode) in;
                    if (!mi.owner.equals(cn.superName) || !mi.name.equals("a") || !mi.desc.equals("(IIF)V")) continue;
                    InsnList l = new InsnList();
                    l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Creative", "drawPage", "(Layu;)V", false));
                    m.instructions.insert(in, l);
                    injectedCreative.put("drawPage", true);
                    changed = true;
                }
            }
        }
        return changed;
    }

    // ---------- оружие TACZ (loader/src-mc/Mc189Gun.java, docs/TACZ-CLIENT.md) ----------

    static final java.util.Set<String> GUN_CLASSES = new java.util.HashSet<String>(java.util.Arrays.asList(
            "bfn", "bfk", "pk", "ave", "bew", "bfr", "bbj", "bky", "avo", "avh"));
    /** вставки оружия (имя → да); ждём все из GUN_HOOKS */
    public static final Map<String, Boolean> injectedGun = new ConcurrentHashMap<String, Boolean>();
    public static final String[] GUN_HOOKS = {"fp", "fov", "camera", "frame", "sens", "left", "right", "block", "tick", "world",
            "pose", "held3p", "cross", "hud", "keys"};

    private static final String G = "Mc189Gun";

    /** «if (Mc189Gun.hook(args)) return [false];» в начало метода */
    private static void gunGuard(MethodNode m, String hook, String desc, InsnList args, Object[] locals, int ret) {
        LabelNode go = new LabelNode();
        InsnList l = new InsnList();
        l.add(args);
        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, G, hook, desc, false));
        l.add(new JumpInsnNode(Opcodes.IFEQ, go));
        if (ret == Opcodes.IRETURN) l.add(new InsnNode(Opcodes.ICONST_0));
        l.add(new InsnNode(ret));
        l.add(go);
        l.add(new FrameNode(Opcodes.F_NEW, locals.length, locals, 0, new Object[0]));
        m.instructions.insert(l);
    }

    private static void beforeReturns(MethodNode m, int op, InsnList proto) {
        for (AbstractInsnNode in : m.instructions.toArray()) {
            if (in.getOpcode() != op) continue;
            InsnList l = new InsnList();
            for (AbstractInsnNode x : proto.toArray()) l.add(x.clone(null));
            m.instructions.insertBefore(in, l);
        }
    }

    private boolean patchGuns(ClassNode cn) {
        boolean changed = false;
        String c = cn.name;
        for (MethodNode m : cn.methods) {
            boolean st = (m.access & Opcodes.ACC_STATIC) != 0;
            String k = m.name + m.desc;
            if (c.equals("bfn") && !st && k.equals("a(F)V")) { // renderItemInFirstPerson
                InsnList offhand = new InsnList();
                offhand.add(new VarInsnNode(Opcodes.ALOAD, 0));
                offhand.add(new VarInsnNode(Opcodes.FLOAD, 1));
                offhand.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Offhand", "render", "(Lbfn;F)V", false));
                beforeReturns(m, Opcodes.RETURN, offhand);
                InsnList a = new InsnList();
                a.add(new VarInsnNode(Opcodes.FLOAD, 1));
                gunGuard(m, "firstPerson", "(F)Z", a, new Object[] {c, Opcodes.FLOAT}, Opcodes.RETURN);
                injectedGun.put("fp", true);
                changed = true;
            } else if (c.equals("bfk") && !st && k.equals("a(FZ)F")) { // getFOVModifier: перед return fov(v, useSetting)
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ILOAD, 2));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, G, "fov", "(FZ)F", false));
                beforeReturns(m, Opcodes.FRETURN, l);
                injectedGun.put("fov", true);
                changed = true;
            } else if (c.equals("bfk") && !st && k.equals("f(F)V")) { // orientCamera
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.FLOAD, 1));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, G, "camera", "(F)V", false));
                m.instructions.insert(l);
                injectedGun.put("camera", true);
                changed = true;
            } else if (c.equals("bfk") && !st && k.equals("a(FJ)V")) { // updateCameraAndRender
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.FLOAD, 1));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, G, "frame", "(F)V", false));
                m.instructions.insert(l);
                injectedGun.put("frame", true);
                changed = true;
            } else if (c.equals("pk") && !st && k.equals("c(FF)V")) { // setAngles: dx = sens(this, dx) ...
                InsnList l = new InsnList();
                for (int v = 1; v <= 2; v++) {
                    l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    l.add(new VarInsnNode(Opcodes.FLOAD, v));
                    l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, G, "sens", "(Lpk;F)F", false));
                    l.add(new VarInsnNode(Opcodes.FSTORE, v));
                }
                m.instructions.insert(l);
                injectedGun.put("sens", true);
                changed = true;
            } else if (c.equals("ave") && !st && (k.equals("aw()V") || k.equals("ax()V"))) { // clickMouse / rightClickMouse
                boolean left = m.name.equals("aw");
                gunGuard(m, left ? "leftClick" : "rightClick", "()Z", new InsnList(), new Object[] {c}, Opcodes.RETURN);
                injectedGun.put(left ? "left" : "right", true);
                changed = true;
            } else if (c.equals("ave") && !st && k.equals("b(Z)V")) { // sendClickBlockToController
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ILOAD, 1));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, G, "blockClick", "(Z)Z", false));
                l.add(new VarInsnNode(Opcodes.ISTORE, 1));
                m.instructions.insert(l);
                injectedGun.put("block", true);
                changed = true;
            } else if (c.equals("bew") && !st && k.equals("t_()V")) { // EntityPlayerSP.onUpdate
                m.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, G, "tick", "()V", false));
                injectedGun.put("tick", true);
                changed = true;
            } else if (c.equals("bfr") && !st && k.equals("a(Lpk;Lbia;F)V")) { // renderEntities: в конце — трассеры
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.FLOAD, 3));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, G, "world", "(F)V", false));
                beforeReturns(m, Opcodes.RETURN, l);
                injectedGun.put("world", true);
                changed = true;
            } else if (c.equals("bbj") && !st && k.equals("a(FFFFFFLpk;)V")) { // ModelBiped.setRotationAngles
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new VarInsnNode(Opcodes.ALOAD, 7));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, G, "pose", "(Lbbj;Lpk;)V", false));
                beforeReturns(m, Opcodes.RETURN, l);
                injectedGun.put("pose", true);
                changed = true;
            } else if (c.equals("bky") && !st && k.equals("a(Lpr;FFFFFFF)V")) { // LayerHeldItem.doRenderLayer
                InsnList a = new InsnList();
                a.add(new VarInsnNode(Opcodes.ALOAD, 0));
                a.add(new FieldInsnNode(Opcodes.GETFIELD, "bky", "a", "Lbjl;"));
                a.add(new VarInsnNode(Opcodes.ALOAD, 1));
                Object F = Opcodes.FLOAT;
                gunGuard(m, "held3p", "(Lbjl;Lpr;)Z", a, new Object[] {c, "pr", F, F, F, F, F, F, F}, Opcodes.RETURN);
                InsnList off = new InsnList();
                off.add(new VarInsnNode(Opcodes.ALOAD, 0));
                off.add(new FieldInsnNode(Opcodes.GETFIELD, "bky", "a", "Lbjl;"));
                off.add(new VarInsnNode(Opcodes.ALOAD, 1));
                off.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Offhand", "renderThird", "(Lbjl;Lpr;)V", false));
                m.instructions.insert(off);
                injectedGun.put("held3p", true);
                changed = true;
            } else if (c.equals("avo") && !st && k.equals("b()Z")) { // showCrosshair
                gunGuard(m, "crosshair", "()Z", new InsnList(), new Object[] {c}, Opcodes.IRETURN);
                injectedGun.put("cross", true);
                changed = true;
            } else if (c.equals("avo") && !st && k.equals("a(F)V")) { // renderGameOverlay: в конце HUD
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.FLOAD, 1));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, G, "hud", "(F)V", false));
                beforeReturns(m, Opcodes.RETURN, l);
                injectedGun.put("hud", true);
                changed = true;
            } else if (c.equals("avh") && m.name.equals("<init>")) { // keyBindings = Mc189Gun.keys(массив)
                for (AbstractInsnNode in : m.instructions.toArray()) {
                    if (in.getOpcode() != Opcodes.PUTFIELD) continue;
                    FieldInsnNode f = (FieldInsnNode) in;
                    if (!f.owner.equals("avh") || !f.name.equals("ax") || !f.desc.equals("[Lavb;")) continue;
                    m.instructions.insertBefore(in, new MethodInsnNode(Opcodes.INVOKESTATIC, G, "keys", "([Lavb;)[Lavb;", false));
                    injectedGun.put("keys", true);
                    changed = true;
                }
            }
        }
        return changed;
    }

    /** WorldProvider.getCloudHeight()F: облака на настоящей высоте. */
    private boolean patchClouds(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("f") || !m.desc.equals("()F")) continue;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() == Opcodes.FRETURN) {
                    m.instructions.insertBefore(in, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Tall", "cloudHeight", "(F)F", false));
                    injectedClouds = true;
                }
            }
        }
        return injectedClouds;
    }

    private boolean patchGl(ClassNode cn, String transformedName) {
        int n = 0;
        for (MethodNode m : cn.methods) {
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in instanceof MethodInsnNode && in.getOpcode() == Opcodes.INVOKESTATIC) {
                    MethodInsnNode mi = (MethodInsnNode) in;
                    if (mi.owner.equals("org/lwjgl/opengl/GL11") && GLCount.handles(mi.name, mi.desc)) {
                        mi.owner = "mc189/loader/GLCount";
                        n++;
                    }
                }
            }
        }
        if (n > 0) glSites.put(transformedName, n);
        return n > 0;
    }

    static boolean hasString(MethodNode m, String s) {
        for (AbstractInsnNode in : m.instructions.toArray()) {
            if (in instanceof LdcInsnNode && s.equals(((LdcInsnNode) in).cst)) return true;
        }
        return false;
    }

    /**
     * Display.setResizable(Z) → Hooks.setResizable(Z): на macOS 11+ с Java 9+ LWJGL 2 меняет окно не из главного потока,
     * и AppKit роняет игру («NSWindow drag regions should only be invalidated on the Main Thread»). Там вызов пропускаем.
     */
    static boolean patchResizable(ClassNode cn) {
        boolean ch = false;
        for (MethodNode m : cn.methods) {
            if (m.instructions == null) continue;
            for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
                if (n.getOpcode() == Opcodes.INVOKESTATIC && n instanceof MethodInsnNode) {
                    MethodInsnNode mi = (MethodInsnNode) n;
                    if ("org/lwjgl/opengl/Display".equals(mi.owner) && "setResizable".equals(mi.name) && "(Z)V".equals(mi.desc)) {
                        mi.owner = "mc189/loader/Hooks";
                        mi.itf = false;
                        injectedResizable++;
                        ch = true;
                    }
                }
            }
        }
        return ch;
    }

    static boolean contains(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0, n = hay.length - needle.length; i <= n; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    static Map<String, Integer> sites() { return Collections.unmodifiableMap(new HashMap<String, Integer>(glSites)); }

    /**
     * GuiIngame 1.8.9 (avo): части HUD можно скрыть с сервера, а поверх — нарисовать свой слой (docs/GPT-MENU.md, HUD).
     * Вызовы рисования частей идут через Mc189Hud: сердца, броня, голод, воздух, здоровье ездового (по разделам профайлера
     * в renderPlayerStats d(avr)), хотбар (renderTooltip a(avr,F)), прицел (единственный b(IIIIII) в renderGameOverlay),
     * шкала опыта с уровнем b(avr,I) и прыжка a(avr,I). Свой слой — в начале renderGameOverlay a(F), под всем игровым.
     */
    private static boolean patchHud(ClassNode cn) {
        boolean changed = false;
        String part = "(Lavo;IIIIIILjava/lang/String;)V";
        for (MethodNode m : cn.methods) {
            boolean overlay = m.name.equals("a") && m.desc.equals("(F)V");
            boolean stats = m.name.equals("d") && m.desc.equals("(Lavr;)V");
            boolean hotbar = m.name.equals("a") && m.desc.equals("(Lavr;F)V");
            if (!overlay && !stats && !hotbar) continue;
            String section = hotbar ? "hotbar" : overlay ? "crosshair" : null;
            for (AbstractInsnNode n : m.instructions.toArray()) {
                if (stats && n instanceof LdcInsnNode && ((LdcInsnNode) n).cst instanceof String) section = (String) ((LdcInsnNode) n).cst;
                if (n.getOpcode() != Opcodes.INVOKEVIRTUAL) continue;
                MethodInsnNode call = (MethodInsnNode) n;
                if (!call.owner.equals(cn.name)) continue;
                if (call.name.equals("b") && call.desc.equals("(IIIIII)V") && section != null) {
                    m.instructions.insertBefore(n, new LdcInsnNode(section));
                    m.instructions.set(n, new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Hud", "part", part, false));
                    changed = true;
                } else if (overlay && call.desc.equals("(Lavr;I)V") && (call.name.equals("b") || call.name.equals("a"))) {
                    m.instructions.set(n, new MethodInsnNode(Opcodes.INVOKESTATIC, "Mc189Hud", call.name.equals("b") ? "xp" : "jump", "(Lavo;Lavr;I)V", false));
                    changed = true;
                }
            }
            if (overlay) {
                m.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/HudLayer", "draw", "()V", false));
                // конец кадра HUD — снимок для плагина
                for (AbstractInsnNode n : m.instructions.toArray())
                    if (n.getOpcode() == Opcodes.RETURN) m.instructions.insertBefore(n, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/HudLayer", "after", "()V", false));
            }
        }
        return changed;
    }
}
