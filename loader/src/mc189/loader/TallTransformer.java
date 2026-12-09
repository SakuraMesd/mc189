package mc189.loader;

import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Высокий мир на клиенте 1.8.9: мир 2048 блоков (128 секций) вместо 256 и вертикальное кольцо отрисовки.
 * Правки по точным именам 1.8.9 (таблицы MCP), обычная игра и OptiFine. Счётчик правок — в --mc189-verify.
 */
public class TallTransformer implements IClassTransformer {
    static final int H = TallView.H;
    /** "класс.метод+описание: что" → сколько раз применено */
    static final Map<String, Integer> applied = new ConcurrentHashMap<String, Integer>();

    /** замены констант: класс, метод, описание, было, стало */
    static final Object[][] CONSTS = {
            // World: допустимость позиции, загруженность области, свет, высота мира
            {"adm", "a", "(Lcj;)Z", 256, H},
            {"adm", "a", "(IIIIIIZ)Z", 256, H},
            {"adm", "k", "(Lcj;)I", 256, H}, {"adm", "k", "(Lcj;)I", 255, H - 1},
            {"adm", "c", "(Lcj;Z)I", 256, H}, {"adm", "c", "(Lcj;Z)I", 255, H - 1},
            {"adm", "e", "(Lcj;Z)Z", 256, H}, {"adm", "f", "(Lcj;Z)Z", 256, H},
            {"adm", "U", "()I", 256, H}, {"adm", "V", "()I", 256, H},
            // Chunk: пустота уровней, маска высоты в relightBlock
            {"amy", "c", "(II)Z", 256, H}, {"amy", "c", "(II)Z", 255, H - 1},
            {"amy", "d", "(III)V", 255, 65535},
            // кэши блоков для сборки геометрии
            {"adv", "p", "(Lcj;)Lalz;", 256, H},
            {"adv", "a", "(Lads;Lcj;)I", 256, H},
            {"adv", "b", "(Lads;Lcj;)I", 256, H},
            {"bff", "c", "(Lcj;)Lalz;", 256, H},
            // WorldClient.doPreChunk: пометка на перестройку всего столбца
            {"bdb", "b", "(IIZ)V", 256, H},
            // RenderGlobal.setupTerrain: старт обхода снаружи мира; предел высоты у OptiFine
            {"bfr", "a", "(Lpk;DLbia;IZ)V", 248, H - 8}, {"bfr", "a", "(Lpk;DLbia;IZ)V", 256, H},
            // RenderGlobal.getRenderChunkOffset (обычная игра)
            {"bfr", "a", "(Lcj;Lbht;Lcq;)Lbht;", 256, H},
    };

    static final Set<String> CLASSES = new HashSet<String>(Arrays.asList("adm", "amy", "adv", "bff", "bdb", "bfr", "bga", "bfk", "afh", "zw", "bjh", "bnt", "bgf", "ady"));

    @Override
    public byte[] transform(String name, String transformedName, byte[] bytes) {
        if (bytes == null || !CLASSES.contains(transformedName)) return bytes;
        try {
            ClassNode cn = new ClassNode();
            new ClassReader(bytes).accept(cn, ClassReader.EXPAND_FRAMES);
            for (MethodNode m : cn.methods) {
                for (Object[] c : CONSTS) {
                    if (c[0].equals(cn.name) && c[1].equals(m.name) && c[2].equals(m.desc)) replaceConst(cn, m, (Integer) c[3], (Integer) c[4]);
                }
            }
            if (cn.name.equals("amy")) patchChunk(cn);
            if (cn.name.equals("bga")) patchViewFrustum(cn);
            if (cn.name.equals("bfr")) patchRenderGlobal(cn);
            if (cn.name.equals("bfk")) patchFog(cn);
            if (cn.name.equals("bfr")) patchSky(cn);
            if (cn.name.equals("bgf")) patchQuads(cn);
            if (cn.name.equals("ady")) patchBiomeTemp(cn);
            patchBlocks(cn);
            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cn.accept(cw);
            return cw.toByteArray();
        } catch (Throwable t) {
            System.err.println("[tall] не удалось пропатчить " + transformedName + ": " + t);
            return bytes;
        }
    }

    static void count(ClassNode cn, MethodNode m, String what) {
        String k = cn.name + "." + m.name + m.desc + ": " + what;
        Integer v = applied.get(k);
        applied.put(k, v == null ? 1 : v + 1);
    }

    static void replaceConst(ClassNode cn, MethodNode m, int from, int to) {
        for (AbstractInsnNode in : m.instructions.toArray()) {
            if (in.getOpcode() == Opcodes.SIPUSH && ((IntInsnNode) in).operand == from) {
                AbstractInsnNode rep = to <= Short.MAX_VALUE ? new IntInsnNode(Opcodes.SIPUSH, to) : new LdcInsnNode(to);
                m.instructions.set(in, rep);
                count(cn, m, from + "→" + to);
            }
        }
    }

    /** Chunk: 128 секций; штатный пакет чанка (fillChunk) — только первые 16. */
    static void patchChunk(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (m.name.equals("<init>")) {
                for (AbstractInsnNode in : m.instructions.toArray()) {
                    if (in.getOpcode() == Opcodes.BIPUSH && ((IntInsnNode) in).operand == 16 && in.getNext() != null
                            && in.getNext().getOpcode() == Opcodes.ANEWARRAY) {
                        String t = ((TypeInsnNode) in.getNext()).desc;
                        if (t.equals("amz") || t.equals("ne")) {
                            m.instructions.set(in, new IntInsnNode(Opcodes.SIPUSH, TallView.SECTIONS));
                            count(cn, m, "new " + t + "[" + TallView.SECTIONS + "]");
                        }
                    }
                }
            }
            if (m.name.equals("a") && m.desc.equals("([BIZ)V")) {
                for (AbstractInsnNode in : m.instructions.toArray()) {
                    if (in.getOpcode() == Opcodes.GETFIELD && ((FieldInsnNode) in).name.equals("d") && ((FieldInsnNode) in).owner.equals("amy")
                            && in.getNext() != null && in.getNext().getOpcode() == Opcodes.ARRAYLENGTH) {
                        AbstractInsnNode len = in.getNext();
                        m.instructions.set(in, new InsnNode(Opcodes.POP));
                        m.instructions.set(len, new IntInsnNode(Opcodes.BIPUSH, 16));
                        count(cn, m, "fillChunk: 16 секций");
                    }
                }
            }
        }
    }

    /** ViewFrustum: число слоёв от дальности, кольцо по вертикали, поиск куска по модулю. */
    static void patchViewFrustum(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (m.name.equals("a") && m.desc.equals("(I)V")) {
                for (AbstractInsnNode in : m.instructions.toArray()) {
                    if (in.getOpcode() == Opcodes.BIPUSH && ((IntInsnNode) in).operand == 16 && in.getNext() != null
                            && in.getNext().getOpcode() == Opcodes.PUTFIELD && ((FieldInsnNode) in.getNext()).name.equals("c")) {
                        InsnList l = new InsnList();
                        l.add(new VarInsnNode(Opcodes.ILOAD, 1));
                        l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/TallView", "countY", "(I)I", false));
                        m.instructions.insertBefore(in, l);
                        m.instructions.remove(in);
                        count(cn, m, "countChunksY = countY(rd)");
                    }
                }
            }
            if (m.name.equals("a") && m.desc.equals("(DD)V")) {
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new VarInsnNode(Opcodes.DLOAD, 1));
                l.add(new VarInsnNode(Opcodes.DLOAD, 3));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/TallView", "update", "(Ljava/lang/Object;DD)V", false));
                l.add(new InsnNode(Opcodes.RETURN));
                l.add(new FrameNode(Opcodes.F_NEW, 3, new Object[] {cn.name, Opcodes.DOUBLE, Opcodes.DOUBLE}, 0, new Object[0]));
                m.instructions.insert(l);
                count(cn, m, "updateChunkPositions → TallView.update");
            }
            if (m.name.equals("a") && m.desc.equals("(Lcj;)Lbht;")) {
                InsnList l = new InsnList();
                l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new VarInsnNode(Opcodes.ALOAD, 1));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/TallView", "get", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false));
                l.add(new TypeInsnNode(Opcodes.CHECKCAST, "bht"));
                l.add(new InsnNode(Opcodes.ARETURN));
                l.add(new FrameNode(Opcodes.F_NEW, 2, new Object[] {cn.name, "cj"}, 0, new Object[0]));
                m.instructions.insert(l);
                count(cn, m, "getRenderChunk → TallView.get");
            }
        }
    }

    /** Свои блоки: регистрация (Block.registerBlocks — в начале), предметы, модели, названия (в конце). */
    static void patchBlocks(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (cn.name.equals("afh") && m.name.equals("S") && m.desc.equals("()V")) {
                m.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Blocks", "registerBlocks", "()V", false));
                count(cn, m, "registerBlocks → Blocks.registerBlocks");
                continue;
            }
            String call = null, desc = "()V";
            boolean self = false;
            if (cn.name.equals("zw") && m.name.equals("t") && m.desc.equals("()V")) call = "registerItems";
            if (cn.name.equals("bjh") && m.name.equals("b") && m.desc.equals("()V")) { call = "registerItemModels"; desc = "(Ljava/lang/Object;)V"; self = true; }
            if (cn.name.equals("bnt") && m.name.equals("a") && m.desc.equals("(Lbni;Ljava/util/List;)V")) { call = "names"; desc = "(Ljava/lang/Object;)V"; self = true; }
            if (call == null) continue;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() != Opcodes.RETURN) continue;
                InsnList l = new InsnList();
                if (self) l.add(new VarInsnNode(Opcodes.ALOAD, 0));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Blocks", call, desc, false));
                m.instructions.insertBefore(in, l);
                count(cn, m, call + " → Blocks." + call);
            }
        }
    }

    /** RenderGlobal.renderSky / renderClouds (FI)V: в космосе — своё небо и без облаков. */
    static void patchSky(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            boolean sky = m.name.equals("a") && m.desc.equals("(FI)V");
            boolean clouds = m.name.equals("b") && m.desc.equals("(FI)V");
            if (!sky && !clouds) continue;
            LabelNode go = new LabelNode();
            InsnList l = new InsnList();
            if (sky) {
                l.add(new VarInsnNode(Opcodes.FLOAD, 1));
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Space", "sky", "(F)Z", false));
            } else {
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Space", "noClouds", "()Z", false));
            }
            l.add(new JumpInsnNode(Opcodes.IFEQ, go));
            l.add(new InsnNode(Opcodes.RETURN));
            l.add(go);
            l.add(new FrameNode(Opcodes.F_NEW, 3, new Object[] {cn.name, Opcodes.FLOAT, Opcodes.INTEGER}, 0, new Object[0]));
            m.instructions.insert(l);
            count(cn, m, sky ? "renderSky → Space.sky" : "renderClouds → Space.noClouds");
        }
    }

    /** BlockModelRenderer (и у OptiFine): каждая грань блока при сборке чанка — через Light.addQuad (свет космоса). */
    static void patchQuads(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            // renderQuadsSmooth/Flat у OptiFine: (IBlockAccess, IBlockState, BlockPos, …) — состояние в 2;
            // у игры без OptiFine renderModel*Quads: (IBlockAccess, Block, BlockPos, …) — сам блок в 2
            boolean of = m.desc.startsWith("(Ladq;Lalz;Lcj;"), vanilla = m.desc.startsWith("(Ladq;Lafh;Lcj;");
            if ((m.access & Opcodes.ACC_STATIC) != 0 || !(of || vanilla)) continue;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() != Opcodes.INVOKEVIRTUAL) continue;
                MethodInsnNode mi = (MethodInsnNode) in;
                if (!mi.owner.equals("bfd") || !mi.name.equals("a") || !mi.desc.equals("([I)V")) continue;
                m.instructions.insertBefore(in, new VarInsnNode(Opcodes.ALOAD, 2));
                m.instructions.insertBefore(in, new VarInsnNode(Opcodes.ALOAD, 1)); // мир (кэш чанков сборки) — свет ламп
                m.instructions.insertBefore(in, new VarInsnNode(Opcodes.ALOAD, 3)); // позиция блока
                m.instructions.set(in, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Light", of ? "addQuad" : "addQuadBlock",
                        "(Ljava/lang/Object;[ILjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V", false));
                count(cn, m, of ? "addVertexData → Light.addQuad" : "addVertexData → Light.addQuadBlock (без OptiFine)");
            }
        }
    }

    /** EntityRenderer.setupFog(startCoords, partialTicks): в конце — плавный край мира (Edge.fog). */
    /**
     * BiomeGenBase.getFloatTemperature(pos): выше Y 64 биом «холодеет». У высокого клиента Y — от окна (мировой Y − wy),
     * земля на мировом Y 3 видна клиенту на ~1027 → трава и листва цвета ледяной равнины. Высота для расчёта — мировая.
     */
    static void patchBiomeTemp(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("a") || !m.desc.equals("(Lcj;)F")) continue;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() == Opcodes.INVOKEVIRTUAL && ((MethodInsnNode) in).owner.equals("cj") && ((MethodInsnNode) in).name.equals("o")
                        && ((MethodInsnNode) in).desc.equals("()I")) {
                    m.instructions.insert(in, new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Tall", "worldY", "(I)I", false));
                    count(cn, m, "температура биома по мировой высоте");
                }
            }
        }
    }

    static void patchFog(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            if (!m.name.equals("a") || !m.desc.equals("(IF)V")) continue;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (in.getOpcode() == Opcodes.RETURN) {
                    InsnList l = new InsnList();
                    l.add(new VarInsnNode(Opcodes.ILOAD, 1));
                    l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/Edge", "fog", "(I)V", false));
                    m.instructions.insertBefore(in, l);
                    count(cn, m, "setupFog → Edge.fog");
                }
            }
        }
    }

    /** RenderGlobal: соседи при обходе видимости — строго по позиции. */
    static void patchRenderGlobal(ClassNode cn) {
        for (MethodNode m : cn.methods) {
            boolean vanillaOffset = m.name.equals("a") && m.desc.equals("(Lcj;Lbht;Lcq;)Lbht;");
            boolean ofOffset = m.name.equals("getRenderChunkOffset");
            if (!vanillaOffset && !ofOffset) continue;
            for (AbstractInsnNode in : m.instructions.toArray()) {
                if (!(in instanceof MethodInsnNode)) continue;
                MethodInsnNode mi = (MethodInsnNode) in;
                String target = null;
                if (vanillaOffset && mi.owner.equals("bga") && mi.name.equals("a") && mi.desc.equals("(Lcj;)Lbht;")) target = "validated";
                if (ofOffset && mi.owner.equals("bht") && mi.name.equals("getRenderChunkNeighbour")) target = "neighbour";
                if (target == null) continue;
                InsnList l = new InsnList();
                l.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "mc189/loader/TallView", target, "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", false));
                l.add(new TypeInsnNode(Opcodes.CHECKCAST, "bht"));
                m.instructions.insertBefore(in, l);
                m.instructions.remove(in);
                count(cn, m, "сосед → TallView." + target);
            }
        }
    }
}
