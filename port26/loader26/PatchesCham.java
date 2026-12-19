package honoka.loader26;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Правки ASM «Хамелеона» (пакет W2-cham-world): правила арены, рост и камера, позы, двойной прыжок и прилипание.
 * Свой преобразователь классов рядом с Agent (подключение — одна строка в Agent.premain), все вставки зовут ChamWorld.
 * Выключить правку: -Dhoka26.off=<id>. Проверка без окна — ChamCheck (все правки на client-26.4.1.jar + CheckClassAdapter).
 */
public final class PatchesCham implements ClassFileTransformer {
    /** Как вставлять. */
    enum Kind {
        /** в начале: hook(args) */
        ENTRY,
        /** в начале: if (hook(args)) return; (только void) */
        GUARD,
        /** перед каждым xRETURN: результат = hook(результат, args) */
        RESULT,
        /** в начале: аргумент[n] = hook(аргумент[n], args) — n в match */
        ARG,
        /** после инструкции match: значение = hook(значение, args) */
        AFTER,
        /** перед каждым RETURN: hook(args) */
        EXIT
    }

    /** args — номера аргументов (0 — this у метода объекта); для ARG — сначала свои доп. константы в match: "n" или "n:k". */
    record Patch(String id, String owner, String method, String desc, Kind kind, String hook, String hookDesc, int[] args, String match) {}

    static final String HOOK = "honoka/loader26/ChamWorld";
    static final String MC = "net/minecraft/";
    static final String AVATAR_STATE = "L" + MC + "client/renderer/entity/state/AvatarRenderState;";
    static final String POSE_STACK = "Lcom/mojang/blaze3d/vertex/PoseStack;";
    static final String V3 = "Lorg/joml/Vector3fc;";
    static final String ENTRY = "Lcom/mojang/blaze3d/platform/Lighting$Entry;";

    static final List<Patch> PATCHES = List.of(
        // каждый тик: арена, рост, позы
        new Patch("chamTick", MC + "client/Minecraft", "tick", "()V", Kind.ENTRY, "tick", "()V", new int[] {}, ""),
        // яркость одна у всех
        new Patch("chamGamma", MC + "client/renderer/LightmapRenderStateExtractor", "extract",
            "(L" + MC + "client/renderer/state/LightmapRenderState;F)V", Kind.AFTER, "gamma", "(F)F", new int[] {},
            "PUTFIELD-BEFORE " + MC + "client/renderer/state/LightmapRenderState.brightness"),
        // без мягкого света блоков
        new Patch("chamAo", MC + "client/renderer/chunk/SectionCompiler", "compile",
            "(L" + MC + "core/SectionPos;L" + MC + "client/renderer/chunk/RenderSectionRegion;Lcom/mojang/blaze3d/vertex/VertexSorting;L" + MC + "client/renderer/SectionBufferBuilderPack;)L" + MC + "client/renderer/chunk/SectionCompiler$Results;",
            Kind.AFTER, "ao", "(Z)Z", new int[] {}, "GETFIELD " + MC + "client/renderer/chunk/SectionCompiler.ambientOcclusion"),
        // без пыли под ногами
        new Patch("chamDust", MC + "world/entity/Entity", "spawnSprintParticle", "()V", Kind.GUARD, "noDust", "()Z", new int[] {}, ""),
        // без своих ресурс-паков, выбор игрока не перезаписывать
        new Patch("chamPacks", MC + "server/packs/repository/PackRepository", "setSelected", "(Ljava/util/Collection;)V", Kind.ARG,
            "packs", "(Ljava/util/Collection;L" + MC + "server/packs/repository/PackRepository;)Ljava/util/Collection;", new int[] {0}, "1"),
        new Patch("chamPacksSave", MC + "client/Options", "updateResourcePacks", "(L" + MC + "server/packs/repository/PackRepository;)V",
            Kind.GUARD, "keepOptions", "()Z", new int[] {}, ""),
        // игрок затенён как блоки: своя minecraft_compute_light и особый свет мира
        new Patch("chamShade", MC + "client/renderer/ShaderManager", "loadInclude",
            "(L" + MC + "resources/Identifier;L" + MC + "server/packs/resources/Resource;Lcom/google/common/collect/ImmutableMap$Builder;)V",
            Kind.AFTER, "include", "(Ljava/lang/String;L" + MC + "resources/Identifier;)Ljava/lang/String;", new int[] {0},
            "INVOKEVIRTUAL " + MC + "server/packs/resources/Resource.readAllAsString"),
        new Patch("chamLight", "com/mojang/blaze3d/platform/Lighting", "updateBuffer", "(" + ENTRY + V3 + V3 + ")V", Kind.ARG,
            "light", "(" + ENTRY + V3 + "I)" + V3, new int[] {1}, "2:0,3:1"),
        // рост: рамка и глаза своего игрока в позе
        new Patch("chamDims", MC + "world/entity/Avatar", "getDefaultDimensions",
            "(L" + MC + "world/entity/Pose;)L" + MC + "world/entity/EntityDimensions;", Kind.RESULT, "dims",
            "(L" + MC + "world/entity/EntityDimensions;L" + MC + "world/entity/Avatar;)L" + MC + "world/entity/EntityDimensions;", new int[] {0}, ""),
        // камера маленького: ближняя граница, отвод F5, без качания
        new Patch("chamNear", MC + "client/Camera", "update", "(L" + MC + "client/DeltaTracker;)V", Kind.AFTER, "near", "(F)F", new int[] {}, "LDC 0.05"),
        new Patch("chamNearCull", MC + "client/Camera", "createCullFrustum", "()L" + MC + "client/renderer/culling/Frustum;", Kind.AFTER,
            "near", "(F)F", new int[] {}, "LDC 0.05"),
        new Patch("chamZoom", MC + "client/Camera", "getMaxZoom", "(F)F", Kind.ARG, "zoom", "(F)F", new int[] {}, "1"),
        new Patch("chamBob", MC + "client/renderer/GameRenderer", "bobView",
            "(L" + MC + "client/renderer/state/level/CameraRenderState;" + POSE_STACK + ")V", Kind.GUARD, "noBob", "()Z", new int[] {}, ""),
        // маленького не выталкивать из щелей
        new Patch("chamPush", MC + "client/player/LocalPlayer", "moveTowardsClosestSpace", "(DD)V", Kind.GUARD, "noPush",
            "(L" + MC + "client/player/LocalPlayer;)Z", new int[] {0}, ""),
        // двойной прыжок, прилипание к стене, висеть, пока земля не загрузилась
        // выход — раньше входа: иначе «return» входа (висит) тоже звал бы moveAfter
        new Patch("chamMoveEnd", MC + "world/entity/Entity", "move", "(L" + MC + "world/entity/MoverType;L" + MC + "world/phys/Vec3;)V",
            Kind.EXIT, "moveAfter", "(L" + MC + "world/entity/Entity;)V", new int[] {0}, ""),
        new Patch("chamMove", MC + "world/entity/Entity", "move", "(L" + MC + "world/entity/MoverType;L" + MC + "world/phys/Vec3;)V",
            Kind.GUARD, "moveBefore", "(L" + MC + "world/entity/Entity;L" + MC + "world/entity/MoverType;L" + MC + "world/phys/Vec3;)Z", new int[] {0, 1, 2}, ""),
        // поза: рамка у стены по фигуре, всё тело (сдвиг, наклон, куб)
        new Patch("chamBox", MC + "world/entity/Entity", "makeBoundingBox", "(L" + MC + "world/phys/Vec3;)L" + MC + "world/phys/AABB;", Kind.RESULT,
            "box", "(L" + MC + "world/phys/AABB;L" + MC + "world/entity/Entity;)L" + MC + "world/phys/AABB;", new int[] {0}, ""),
        new Patch("chamBody", MC + "client/renderer/entity/player/AvatarRenderer", "scale", "(" + AVATAR_STATE + POSE_STACK + ")V", Kind.ENTRY,
            "body", "(" + AVATAR_STATE + POSE_STACK + ")V", new int[] {1, 2}, ""));

    final Set<String> off = ConcurrentHashMap.newKeySet();
    final Set<String> applied = ConcurrentHashMap.newKeySet();
    final boolean logging;

    PatchesCham(Set<String> off, boolean logging) {
        if (off != null) this.off.addAll(off);
        this.off.addAll(Arrays.asList(System.getProperty("hoka26.off", "").split(",")));
        this.off.remove("");
        this.logging = logging;
    }

    /** Из Agent.premain: поставить свой преобразователь (после Agent — получает уже правленые им классы). */
    static void install(Instrumentation inst, Set<String> off) {
        var t = new PatchesCham(off, true);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (var p : PATCHES) if (!t.applied.contains(p.id) && !t.off.contains(p.id))
                Log.line("правка " + p.id + " НЕ применена: класс " + p.owner + " не загружался");
        }, "Honoka cham log"));
        inst.addTransformer(t);
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> cls, java.security.ProtectionDomain domain, byte[] bytes) {
        if (name == null) return null;
        byte[] result = null;
        for (Patch p : PATCHES) {
            if (!p.owner.equals(name) || off.contains(p.id)) continue;
            try {
                ClassNode node = new ClassNode();
                new ClassReader(result == null ? bytes : result).accept(node, 0);
                MethodNode m = node.methods.stream().filter(x -> x.name.equals(p.method) && x.desc.equals(p.desc)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("нет метода " + p.method + p.desc));
                int n = apply(p, m);
                if (n == 0) throw new IllegalStateException("нет места вставки");
                ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(w);
                result = w.toByteArray();
                applied.add(p.id);
                if (logging) Log.line("правка " + p.id + " → " + name + "." + p.method + ", вставок " + n);
            } catch (Throwable e) {
                off.add(p.id);
                System.err.println("Disabled " + p.id + ": " + e);
                if (logging) Log.error("правка " + p.id + " выключена (" + name + ")", e);
            }
        }
        return result;
    }

    // ---------- вставка ----------

    /** Слот и тип аргумента n метода m (0 — this у метода объекта). */
    static int[] slot(MethodNode m, int n) {
        boolean inst = (m.access & ACC_STATIC) == 0;
        Type[] a = Type.getArgumentTypes(m.desc);
        if (inst && n == 0) return new int[] {0, Type.OBJECT};
        int s = inst ? 1 : 0;
        for (int i = 0; i < (inst ? n - 1 : n); i++) s += a[i].getSize();
        return new int[] {s, a[inst ? n - 1 : n].getSort()};
    }

    static int load(int sort) {
        return switch (sort) {
            case Type.BOOLEAN, Type.BYTE, Type.CHAR, Type.SHORT, Type.INT -> ILOAD;
            case Type.FLOAT -> FLOAD;
            case Type.LONG -> LLOAD;
            case Type.DOUBLE -> DLOAD;
            default -> ALOAD;
        };
    }

    static InsnList call(Patch p, MethodNode m) {
        return call(p, m, HOOK);
    }

    /** hook — класс вставок (ChamWorld; у PatchesChamUi — ChamUi). */
    static InsnList call(Patch p, MethodNode m, String hook) {
        var c = new InsnList();
        for (int a : p.args) {
            int[] s = slot(m, a);
            c.add(new VarInsnNode(load(s[1]), s[0]));
        }
        c.add(new MethodInsnNode(INVOKESTATIC, hook, p.hook, p.hookDesc, false));
        return c;
    }

    static boolean matches(AbstractInsnNode in, String match) {
        String[] w = match.split(" ", 2);
        switch (w[0]) {
            case "LDC":
                return in instanceof LdcInsnNode l && l.cst instanceof Float f && f == Float.parseFloat(w[1]);
            case "GETFIELD", "PUTFIELD-BEFORE": {
                int op = w[0].equals("GETFIELD") ? GETFIELD : PUTFIELD;
                int dot = w[1].lastIndexOf('.');
                return in.getOpcode() == op && in instanceof FieldInsnNode f && f.owner.equals(w[1].substring(0, dot)) && f.name.equals(w[1].substring(dot + 1));
            }
            case "INVOKEVIRTUAL": {
                int dot = w[1].lastIndexOf('.');
                return in.getOpcode() == INVOKEVIRTUAL && in instanceof MethodInsnNode mi && mi.owner.equals(w[1].substring(0, dot)) && mi.name.equals(w[1].substring(dot + 1));
            }
            default:
                throw new IllegalStateException("непонятное место " + match);
        }
    }

    /** Вставить правку p в метод m; вернуть число вставок. */
    static int apply(Patch p, MethodNode m) {
        return apply(p, m, HOOK);
    }

    static int apply(Patch p, MethodNode m, String hook) {
        int n = 0;
        switch (p.kind) {
            case ENTRY -> {
                m.instructions.insert(call(p, m, hook));
                n = 1;
            }
            case GUARD -> {
                if (!m.desc.endsWith(")V")) throw new IllegalStateException("GUARD только для void");
                // if (hook(args)) return; — кадр F_SAME у метки (локальные — как на входе), за ним NOP: у исходного
                // первого кадра своё смещение
                var go = new LabelNode();
                var c = call(p, m, hook);
                c.add(new JumpInsnNode(IFEQ, go));
                c.add(new InsnNode(RETURN));
                c.add(go);
                c.add(new FrameNode(F_SAME, 0, null, 0, null));
                c.add(new InsnNode(NOP));
                m.instructions.insert(c);
                n = 1;
            }
            case RESULT, EXIT -> {
                for (var in : m.instructions.toArray()) {
                    int op = in.getOpcode();
                    if (p.kind == Kind.RESULT ? op < IRETURN || op > ARETURN : op != RETURN) continue;
                    m.instructions.insertBefore(in, call(p, m, hook));
                    n++;
                }
            }
            case ARG -> {
                // "n" — arg[n] = hook(arg[n], args); "n:k,…" — с константой k после аргумента (Lighting: какой из двух)
                var c = new InsnList();
                for (String part : p.match.split(",")) {
                    String[] f = part.split(":");
                    int[] s = slot(m, Integer.parseInt(f[0]));
                    c.add(new VarInsnNode(load(s[1]), s[0]));
                    if (f.length > 1) {
                        // Lighting.updateBuffer(entry, v0, v1): hook(entry, v, k)
                        var withEntry = new InsnList();
                        for (int a : p.args) {
                            int[] e = slot(m, a);
                            withEntry.add(new VarInsnNode(load(e[1]), e[0]));
                        }
                        c.insertBefore(c.getLast(), withEntry);
                        c.add(new LdcInsnNode(Integer.parseInt(f[1])));
                        c.add(new MethodInsnNode(INVOKESTATIC, hook, p.hook, p.hookDesc, false));
                    } else {
                        for (int a : p.args) {
                            int[] e = slot(m, a);
                            c.add(new VarInsnNode(load(e[1]), e[0]));
                        }
                        c.add(new MethodInsnNode(INVOKESTATIC, hook, p.hook, p.hookDesc, false));
                    }
                    c.add(new VarInsnNode(load(s[1]) - ILOAD + ISTORE, s[0]));
                    n++;
                }
                m.instructions.insert(c);
            }
            case AFTER -> {
                boolean before = p.match.startsWith("PUTFIELD-BEFORE");
                for (var in : m.instructions.toArray()) {
                    if (!matches(in, p.match)) continue;
                    var c = new InsnList();
                    for (int a : p.args) {
                        int[] e = slot(m, a);
                        c.add(new VarInsnNode(load(e[1]), e[0]));
                    }
                    c.add(new MethodInsnNode(INVOKESTATIC, hook, p.hook, p.hookDesc, false));
                    if (before) m.instructions.insertBefore(in, c);
                    else m.instructions.insert(in, c);
                    n++;
                }
            }
        }
        return n;
    }
}
