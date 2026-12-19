package honoka.loader26;

import java.io.*;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.redstone.NeighborUpdater;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Справочник установки блоков 26.4.1 для server26 (как Mc189Placing + docs/PLACING.md у 1.8.9): настоящий код игры —
 * BlockItem.place / getPlacementState всех предметов-блоков, canSurvive, updateShape соседей — в игрушечном мире без окна.
 * Мир (Level) и игрок (Player) — подклассы игры, собранные ASM-ом (toy): клетки — в таблице, свет 15, сущностей нет.
 * <p>Запуск (под агентом, чтобы были свои блоки и правки):
 * {@code java -javaagent:dist/loader26.jar -cp "dist/loader26.jar;<client.jar>;<библиотеки>" honoka.loader26.Placing --honoka-placing <папка>}
 * Пишет в папку (для server26/src, руками не править):
 * <ul>
 * <li>states26.txt — свойства состояний: заменяемо, крепкие грани, к чему цепляются забор/стекло/стена, как верх влияет на стену;</li>
 * <li>placing26.txt — что ставит предмет по грани × половине клика × 32 поворотам × 6 видам взгляда (с запасными вариантами,
 *     если первый не держится), что нужно блоку, чтобы стоять (опора с одной стороны — набор блоков), вторые клетки
 *     (дверь, кровать, высокое растение), достройка своего блока (плита в двойную, свечи, снег);</li>
 * <li>neighbors26.txt — 4000 случаев updateShape (забор, стекло, стена, ступеньки, сундук, снег на траве) для теста neighbors.rs;</li>
 * <li>placing26_test.txt — 4000 случайных установок (BlockItem.place) с ответом игры для теста place.rs.</li>
 * </ul>
 * Поменялся список блоков или версия игры — переснять и прогнать {@code cargo test -p server26}.
 */
public final class Placing {
    static final BlockPos AT = new BlockPos(0, 64, 0);
    static final Map<BlockPos, BlockState> cells = new HashMap<>();
    static BlockState AIR, STONE, COBWEB;
    static Level level;
    static Player player;
    static float yaw, pitch;
    static final RandomSource RANDOM = RandomSource.create(1);
    static WorldBorder border;
    static RegistryAccess access;
    static boolean touched;

    // ---------- крючки мира (вызываются из подкласса Level, тот же дескриптор) ----------
    public static BlockState getBlockState(BlockPos p) { var s = cells.get(p); return s == null ? AIR : s; }
    public static FluidState getFluidState(BlockPos p) { return getBlockState(p).getFluidState(); }
    /** Level.setBlock: клетка, потом как у игры — форма соседей (флаг 16 — без неё), без света и редстоуна. */
    public static boolean setBlock(BlockPos p, BlockState s, int flags, int rec) {
        BlockState old = getBlockState(p);
        if (old == s) return false;
        BlockPos q = p.immutable();
        if (s.isAir()) cells.remove(q); else cells.put(q, s);
        touched = true;
        if ((flags & 16) == 0 && rec > 0) {
            int f = flags & -34;
            old.updateIndirectNeighbourShapes(level, q, f, rec - 1);
            s.updateNeighbourShapes(level, q, f, rec - 1);
            s.updateIndirectNeighbourShapes(level, q, f, rec - 1);
        }
        return true;
    }
    public static boolean removeBlock(BlockPos p, boolean moving) { return setBlock(p, getFluidState(p).createLegacyBlock(), 3, 512); }
    public static boolean destroyBlock(BlockPos p, boolean drop, net.minecraft.world.entity.Entity e, int rec) {
        return setBlock(p, getFluidState(p).createLegacyBlock(), 3, rec);
    }
    public static void neighborShapeChanged(Direction d, BlockPos pos, BlockPos npos, BlockState n, int flags, int rec) {
        NeighborUpdater.executeShapeUpdate(level, d, pos, npos, n, flags, rec);
    }
    public static boolean isUnobstructed(BlockState s, BlockPos p, CollisionContext c) { return true; }
    public static WorldBorder getWorldBorder() { return border; }
    public static RandomSource getRandom() { return RANDOM; }
    public static FeatureFlagSet enabledFeatures() { return FeatureFlags.VANILLA_SET; }
    public static RegistryAccess registryAccess() { return access; }
    public static int getMinY() { return -64; }
    public static int getHeight() { return 384; }
    public static boolean hasChunk(int x, int z) { return true; }
    public static boolean loaded(BlockPos p) { return true; }
    public static int getRawBrightness(BlockPos p, int d) { return 15; }
    public static int getBrightness(LightLayer l, BlockPos p) { return 15; }
    public static boolean canSeeSky(BlockPos p) { return true; }
    public static int light(BlockPos p) { return 15; }
    // ---------- крючки игрока ----------
    public static float getYRot() { return yaw; }
    public static float getXRot() { return pitch; }
    public static float viewY(float t) { return yaw; }
    public static float viewX(float t) { return pitch; }
    public static boolean no() { return false; }
    public static boolean yes() { return true; }
    public static Level theLevel() { return level; }
    public static double getEyeY() { return 64 + 1.62; }
    public static ItemStack empty() { return ItemStack.EMPTY; }
    public static ItemStack emptySlot(net.minecraft.world.entity.EquipmentSlot s) { return ItemStack.EMPTY; }

    // ---------- подкласс игры без конструктора (ASM + Unsafe.allocateInstance) ----------
    static Object toy(Class<?> base, Map<String, String> hooks, Set<String> stubs) throws Exception {
        String pkg = base.getPackageName().replace('.', '/');
        var cn = new ClassNode();
        cn.version = V21;
        cn.access = ACC_PUBLIC | ACC_SUPER;
        cn.name = pkg + "/HonokaToy" + base.getSimpleName();
        cn.superName = Type.getInternalName(base);
        Map<String, Method> sigs = new LinkedHashMap<>();
        List<Class<?>> ifaces = new ArrayList<>();
        for (Class<?> c = base; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) sigs.putIfAbsent(m.getName() + Type.getMethodDescriptor(m), m);
            Deque<Class<?>> q = new ArrayDeque<>(List.of(c.getInterfaces()));
            while (!q.isEmpty()) { var i = q.pop(); if (!ifaces.contains(i)) { ifaces.add(i); q.addAll(List.of(i.getInterfaces())); } }
        }
        for (var i : ifaces) for (Method m : i.getDeclaredMethods()) sigs.putIfAbsent(m.getName() + Type.getMethodDescriptor(m), m);
        String hookOwner = Type.getInternalName(Placing.class);
        for (var e : sigs.entrySet()) {
            Method m = e.getValue();
            int mod = m.getModifiers();
            if (Modifier.isStatic(mod) || Modifier.isPrivate(mod) || Modifier.isFinal(mod)) continue;
            String hook = hooks.get(e.getKey());
            boolean stub = stubs.contains(m.getName());
            if (hook == null && !stub && !Modifier.isAbstract(mod)) continue;
            boolean pub = Modifier.isPublic(mod) || m.getDeclaringClass().isInterface();
            if (!pub && !Modifier.isProtected(mod) && !m.getDeclaringClass().getPackageName().equals(base.getPackageName())) continue;
            String desc = Type.getMethodDescriptor(m);
            var mn = new MethodNode(pub ? ACC_PUBLIC : Modifier.isProtected(mod) ? ACC_PROTECTED : 0, m.getName(), desc, null, null);
            Type ret = Type.getReturnType(desc);
            if (hook != null) {
                int slot = 1;
                for (Type a : Type.getArgumentTypes(desc)) { mn.instructions.add(new VarInsnNode(a.getOpcode(ILOAD), slot)); slot += a.getSize(); }
                mn.instructions.add(new MethodInsnNode(INVOKESTATIC, hookOwner, hook, desc, false));
            } else {
                switch (ret.getSort()) {
                    case Type.VOID -> {}
                    case Type.BOOLEAN, Type.CHAR, Type.BYTE, Type.SHORT, Type.INT -> mn.instructions.add(new InsnNode(ICONST_0));
                    case Type.LONG -> mn.instructions.add(new InsnNode(LCONST_0));
                    case Type.FLOAT -> mn.instructions.add(new InsnNode(FCONST_0));
                    case Type.DOUBLE -> mn.instructions.add(new InsnNode(DCONST_0));
                    default -> mn.instructions.add(new InsnNode(ACONST_NULL));
                }
            }
            mn.instructions.add(new InsnNode(ret.getOpcode(IRETURN)));
            cn.methods.add(mn);
        }
        var w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(w);
        Class<?> cls = MethodHandles.privateLookupIn(base, MethodHandles.lookup()).defineClass(w.toByteArray());
        var f = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
        f.setAccessible(true);
        var u = f.get(null);
        return u.getClass().getMethod("allocateInstance", Class.class).invoke(u, cls);
    }

    static String d(Class<?>... a) {
        StringBuilder s = new StringBuilder("(");
        for (int i = 0; i < a.length - 1; i++) s.append(Type.getDescriptor(a[i]));
        return s.append(")").append(Type.getDescriptor(a[a.length - 1])).toString();
    }

    static void world() throws Exception {
        AIR = Blocks.AIR.defaultBlockState();
        STONE = Blocks.STONE.defaultBlockState();
        COBWEB = Blocks.COBWEB.defaultBlockState();
        border = new WorldBorder();
        access = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        Class<?> P = BlockPos.class, S = BlockState.class;
        Map<String, String> lh = new HashMap<>();
        lh.put("getBlockState" + d(P, S), "getBlockState");
        lh.put("getFluidState" + d(P, FluidState.class), "getFluidState");
        lh.put("setBlock" + d(P, S, int.class, int.class, boolean.class), "setBlock");
        lh.put("removeBlock" + d(P, boolean.class, boolean.class), "removeBlock");
        lh.put("destroyBlock" + d(P, boolean.class, net.minecraft.world.entity.Entity.class, int.class, boolean.class), "destroyBlock");
        lh.put("neighborShapeChanged" + d(Direction.class, P, P, S, int.class, int.class, void.class), "neighborShapeChanged");
        lh.put("isUnobstructed" + d(S, P, CollisionContext.class, boolean.class), "isUnobstructed");
        lh.put("getWorldBorder" + d(WorldBorder.class), "getWorldBorder");
        lh.put("getRandom" + d(RandomSource.class), "getRandom");
        lh.put("enabledFeatures" + d(FeatureFlagSet.class), "enabledFeatures");
        lh.put("registryAccess" + d(RegistryAccess.class), "registryAccess");
        lh.put("getMinY" + d(int.class), "getMinY");
        lh.put("getHeight" + d(int.class), "getHeight");
        lh.put("hasChunk" + d(int.class, int.class, boolean.class), "hasChunk");
        lh.put("isLoaded" + d(P, boolean.class), "loaded");
        lh.put("hasChunkAt" + d(P, boolean.class), "loaded");
        lh.put("getRawBrightness" + d(P, int.class, int.class), "getRawBrightness");
        lh.put("getBrightness" + d(LightLayer.class, P, int.class), "getBrightness");
        lh.put("canSeeSky" + d(P, boolean.class), "canSeeSky");
        lh.put("getMaxLocalRawBrightness" + d(P, int.class), "light");
        Set<String> ls = Set.of("updateNeighborsAt", "updateNeighborsAtExceptFromFacing", "neighborChanged", "playSound", "playSeededSound",
            "gameEvent", "levelEvent", "sendBlockUpdated", "addParticle", "scheduleTick", "updateNeighbourForOutputSignal",
            "setBlocksDirty", "onBlockStateChange", "blockEntityChanged", "getBlockEntity", "addFreshEntity", "globalLevelEvent",
            "blockEvent", "playLocalSound", "removeBlockEntity", "setBlockEntity");
        level = (Level) toy(Level.class, lh, ls);
        Map<String, String> ph = new HashMap<>();
        ph.put("getYRot" + d(float.class), "getYRot");
        ph.put("getXRot" + d(float.class), "getXRot");
        ph.put("getViewYRot" + d(float.class, float.class), "viewY");
        ph.put("getViewXRot" + d(float.class, float.class), "viewX");
        for (String n : List.of("isSecondaryUseActive", "isShiftKeyDown", "isCrouching", "isSpectator", "isCreative"))
            ph.put(n + d(boolean.class), "no");
        ph.put("hasInfiniteMaterials" + d(boolean.class), "yes");
        ph.put("level" + d(Level.class), "theLevel");
        ph.put("getEyeY" + d(double.class), "getEyeY");
        ph.put("getMainHandItem" + d(ItemStack.class), "empty");
        ph.put("getOffhandItem" + d(ItemStack.class), "empty");
        ph.put("getItemBySlot" + d(net.minecraft.world.entity.EquipmentSlot.class, ItemStack.class), "emptySlot");
        player = (Player) toy(Player.class, ph, Set.of("playSound", "gameEvent", "awardStat", "triggerItemUseEffects"));
        var e = net.minecraft.world.entity.Entity.class;
        var pos = e.getDeclaredField("position");
        pos.setAccessible(true);
        pos.set(player, new Vec3(0.5, 64, 20.5));
        var bp = e.getDeclaredField("blockPosition");
        bp.setAccessible(true);
        bp.set(player, new BlockPos(0, 64, 20));
    }

    static void tags() throws Exception {
        var pack = ServerPacksSource.createVanillaPackSource();
        try (var rm = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(pack.fullResources()))) {
            for (var t : TagLoader.loadTagsForExistingRegistries(rm, RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY))) t.apply();
        }
        var lookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(lookup).forEach(c -> c.apply());
    }

    // ---------- установка ----------
    static Constructor<BlockPlaceContext> CTX;
    static Method STATE, PLACE;

    static Vec3 hit(Direction face, double hy) {
        double x = 0.5 + face.getStepX() * 0.5, z = 0.5 + face.getStepZ() * 0.5;
        double y = face.getAxis() == Direction.Axis.Y ? 0.5 + face.getStepY() * 0.5 : hy;
        return new Vec3(AT.getX() + x, AT.getY() + y, AT.getZ() + z);
    }

    static BlockPlaceContext ctx(BlockItem item, Direction face, Vec3 hit) throws Exception {
        return CTX.newInstance(level, player, InteractionHand.MAIN_HAND, new ItemStack(item), new BlockHitResult(hit, face, AT, false));
    }

    /** Что ставит предмет: у обычного BlockItem — getStateForPlacement блока (устоит ли — отдельно, правила R); у предметов
     *  со своим getPlacementState (факел, табличка, голова: стена или пол) — он сам, он перебирает стороны и проверяет опору. */
    static BlockState candidate(BlockItem item, Direction face, Vec3 hit) {
        try {
            var c = item.updatePlacementContext(ctx(item, face, hit));
            if (c == null || !c.canPlace()) return null;
            if (!ownPlacement(item)) return item.getBlock().getStateForPlacement(c);
            return (BlockState) STATE.invoke(item, c);
        } catch (Throwable t) {
            if (DEBUG) t.printStackTrace();
            return null;
        }
    }
    static final Map<Class<?>, Boolean> OWN = new HashMap<>();
    static boolean ownPlacement(BlockItem item) {
        return OWN.computeIfAbsent(item.getClass(), c -> {
            for (Class<?> k = c; k != BlockItem.class; k = k.getSuperclass())
                for (Method m : k.getDeclaredMethods()) if (m.getName().equals("getPlacementState")) return true;
            return false;
        });
    }
    static final boolean DEBUG = Boolean.getBoolean("placing.debug");

    static int id(BlockState s) { return Block.getId(s); }

    /** Шесть видов взгляда (как Direction.orderedByNearest): где вертикаль в порядке ближних направлений (0, 1, 2) × вверх/вниз. */
    static float pitchFor(float yawDeg, int v) {
        double g = Math.toRadians(-yawDeg);
        double l = Math.abs(Math.sin(g)), n = Math.abs(Math.cos(g));
        double lo = Math.min(l, n), hi = Math.max(l, n);
        int rank = v % 3;
        double t = rank == 0 ? 6 : rank == 1 ? (lo + hi) / 2 : lo / 2;
        float p = (float) Math.toDegrees(Math.atan(t));
        return v < 3 ? -p : p; // 0..2 — вверх (тангаж < 0), 3..5 — вниз
    }

    // ---------- что нужно блоку, чтобы стоять ----------
    record Rule(int dir, int cat) {}  // dir −1: всегда; −2: никогда; −3: сложно (несколько сторон)
    static final Map<BlockState, Rule> rules = new HashMap<>();
    static final Map<BitSet, Integer> cats = new LinkedHashMap<>();
    static List<BlockState> SAMPLE;
    static BlockState[] ALL;

    static final Map<Integer, BlockState> blockers = new HashMap<>();
    /** Блок не из набора опоры `cat`, который клик не заменяет: им закрываем опору, чтобы игра выбрала следующий вариант. */
    static BlockState blocker(int cat) {
        return blockers.computeIfAbsent(cat, c -> {
            BitSet bits = null;
            for (var e : cats.entrySet()) if (e.getValue() == c) bits = e.getKey();
            for (var s : List.of(COBWEB, Blocks.STRUCTURE_VOID.defaultBlockState(), Blocks.END_ROD.defaultBlockState()))
                if (!bits.get(id(s)) && !s.canBeReplaced()) return s;
            for (int i = 1; i < ALL.length; i++) if (!bits.get(i) && !ALL[i].canBeReplaced() && !ALL[i].isAir() && ALL[i].getFluidState().isEmpty()) return ALL[i];
            return COBWEB;
        });
    }

    static BlockState supporter(int cat) {
        for (var e : cats.entrySet()) if (e.getValue() == cat) {
            for (var pref : List.of(STONE, Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.DIRT.defaultBlockState()))
                if (e.getKey().get(id(pref))) return pref;
            int i = e.getKey().nextSetBit(1);
            if (i > 0) return ALL[i];
        }
        return STONE;
    }

    static boolean alive(BlockState p, Direction d, BlockState n) {
        cells.clear();
        cells.put(AT, p);
        if (d != null && !n.isAir()) cells.put(AT.relative(d), n);
        try { return p.canSurvive(level, AT); } catch (Throwable t) { return false; }
    }

    static Rule rule(BlockState p) {
        var r = rules.get(p);
        if (r != null) return r;
        boolean base = alive(p, null, AIR);
        List<Direction> sens = new ArrayList<>();
        for (Direction d : Direction.values())
            for (var s : SAMPLE) if (alive(p, d, s) != base) { sens.add(d); break; }
        if (sens.isEmpty()) r = new Rule(base ? -1 : -2, -1);
        else if (sens.size() > 1) r = new Rule(-3, -1);
        else {
            Direction d = sens.get(0);
            var bits = new BitSet(ALL.length);
            for (int i = 0; i < ALL.length; i++) if (alive(p, d, ALL[i])) bits.set(i);
            Integer c = cats.get(bits);
            if (c == null) { c = cats.size(); cats.put(bits, c); }
            r = new Rule(d.ordinal(), c);
        }
        rules.put(p, r);
        return r;
    }

    // ---------- главное ----------
    public static void main(String[] args) throws Exception {
        Path out = Path.of(args[args.length - 1]);
        Files.createDirectories(out);
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        tags();
        world();
        CTX = BlockPlaceContext.class.getDeclaredConstructor(Level.class, Player.class, InteractionHand.class, ItemStack.class, BlockHitResult.class);
        CTX.setAccessible(true);
        STATE = BlockItem.class.getDeclaredMethod("getPlacementState", BlockPlaceContext.class);
        STATE.setAccessible(true);
        PLACE = BlockItem.class.getDeclaredMethod("placeBlock", BlockPlaceContext.class, BlockState.class);
        PLACE.setAccessible(true);
        ALL = new BlockState[Block.BLOCK_STATE_REGISTRY.size()];
        for (int i = 0; i < ALL.length; i++) ALL[i] = Block.BLOCK_STATE_REGISTRY.byId(i);
        SAMPLE = new ArrayList<>();
        for (var b : List.of(Blocks.STONE, Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.SAND, Blocks.WATER, Blocks.OAK_LOG, Blocks.FARMLAND,
                Blocks.SOUL_SAND, Blocks.GLASS, Blocks.OAK_LEAVES, Blocks.JUNGLE_LOG, Blocks.MOSS_BLOCK, Blocks.MUD, Blocks.CLAY, Blocks.GRAVEL,
                Blocks.NETHERRACK, Blocks.END_STONE, Blocks.MYCELIUM, Blocks.OAK_FENCE, Blocks.ICE, Blocks.SNOW_BLOCK, Blocks.CRIMSON_NYLIUM,
                Blocks.OAK_SLAB, Blocks.HOPPER, Blocks.SOUL_SOIL, Blocks.POINTED_DRIPSTONE, Blocks.CHORUS_PLANT, Blocks.BAMBOO, Blocks.CACTUS,
                Blocks.SUGAR_CANE, Blocks.REDSTONE_BLOCK, Blocks.TARGET, Blocks.SCAFFOLDING, Blocks.LAVA))
            SAMPLE.add(b.defaultBlockState());
        SAMPLE.add(Blocks.OAK_SLAB.defaultBlockState().setValue(BlockStateProperties.SLAB_TYPE, net.minecraft.world.level.block.state.properties.SlabType.TOP));
        long t0 = System.currentTimeMillis();
        List<BlockItem> items = new ArrayList<>();
        String only = System.getProperty("placing.only");
        for (var it : BuiltInRegistries.ITEM) if (it instanceof BlockItem b && (only == null || BuiltInRegistries.ITEM.getKey(it).getPath().equals(only))) items.add(b);
        writePlacing(out.resolve("placing26.txt"), items);
        System.out.println("placing26.txt: предметов " + items.size() + ", правил опоры " + rules.size() + ", наборов " + cats.size()
            + " (" + (System.currentTimeMillis() - t0) / 1000 + " с)");
        writeStates(out.resolve("states26.txt"));
        writeNeighbors(out.resolve("neighbors26.txt"));
        writeTests(out.resolve("placing26_test.txt"), items);
        System.out.println("готово за " + (System.currentTimeMillis() - t0) / 1000 + " с → " + out.toAbsolutePath());
        System.exit(0);
    }

    static PrintWriter file(Path p) throws IOException {
        return new PrintWriter(Files.newBufferedWriter(p, StandardCharsets.UTF_8));
    }

    static final Direction[] FACES = Direction.values(); // вниз, вверх, север, юг, запад, восток (номера протокола)

    static void writePlacing(Path path, List<BlockItem> items) throws Exception {
        Map<String, Integer> tables = new LinkedHashMap<>();
        List<String> lines = new ArrayList<>();
        Set<BlockState> placed = new LinkedHashSet<>();
        Map<String, BlockItem> extrasOf = new LinkedHashMap<>();
        for (var item : items) {
            StringBuilder t = new StringBuilder();
            String prev = null;
            int run = 0;
            for (int rep = 0; rep < 2; rep++)
            for (Direction face : FACES)
                for (int h = 0; h < 2; h++)
                    for (int y = 0; y < 32; y++)
                        for (int v = 0; v < 6; v++) {
                            yaw = y * 11.25f + 5.625f;
                            pitch = pitchFor(yaw, v);
                            List<BlockState> list = chain(item, face, hit(face, h == 0 ? 0.25 : 0.75), rep == 1);
                            StringBuilder e = new StringBuilder();
                            for (var c : list) {
                                if (e.length() > 0) e.append('/');
                                e.append(id(c));
                                if (placed.add(c)) extrasOf.put(id(c) + "", item);
                            }
                            String cur = list.isEmpty() ? "x" : e.toString();
                            if (cur.equals(prev)) run++;
                            else {
                                if (prev != null) t.append(run).append('*').append(prev).append(' ');
                                prev = cur;
                                run = 1;
                            }
                        }
            t.append(run).append('*').append(prev);
            Integer k = tables.get(t.toString());
            if (k == null) { k = tables.size(); tables.put(t.toString(), k); }
            lines.add("I " + BuiltInRegistries.ITEM.getKey(item) + " " + k);
            // достройка своего блока: этот же блок в клетке клика или в клетке установки
            Block block = item.getBlock();
            for (var s : block.getStateDefinition().getPossibleStates())
                for (Direction face : FACES)
                    for (int h = 0; h < 2; h++)
                        for (int self = 0; self < 2; self++) {
                            yaw = 5.625f;
                            pitch = 0;
                            cells.clear();
                            BlockPos target = self == 1 ? AT : AT.relative(face);
                            if (self == 0) cells.put(AT, STONE);
                            cells.put(target, s);
                            Vec3 hit = hit(face, h == 0 ? 0.25 : 0.75);
                            BlockPlaceContext c;
                            try {
                                c = item.updatePlacementContext(ctx(item, face, hit));
                            } catch (Throwable x) { continue; }
                            if (c == null) continue;
                            boolean rep = self == 1 ? c.replacingClickedOnBlock() : c.getClickedPos().equals(target) && s.canBeReplaced(c);
                            if (!rep) {
                                // своим предметом не заменить, хотя любым другим — можно (свет, трава…): «n»
                                if (generic(s)) lines.add("A " + BuiltInRegistries.ITEM.getKey(item) + " " + id(s) + " " + face.ordinal() + " " + h + " " + self + " n");
                                continue;
                            }
                            BlockState r;
                            try { r = ownPlacement(item) ? (BlockState) STATE.invoke(item, c) : block.getStateForPlacement(c); } catch (Throwable x) { r = null; }
                            if (r != null && r.getBlock() != block) continue;
                            lines.add("A " + BuiltInRegistries.ITEM.getKey(item) + " " + id(s) + " " + face.ordinal() + " " + h + " " + self + " "
                                + (r == null ? "x" : id(r)));
                            if (r != null && placed.add(r)) extrasOf.put(id(r) + "", item);
                        }
        }
        try (var w = file(path)) {
            w.println("# Снято с игры (loader26 Placing, --honoka-placing), руками не править. Номера — состояния 26.4.1.");
            w.println("# T номер: клик по траве(2: нет, да) × грань(6: вниз вверх север юг запад восток) × половина клика(2) × поворот(32 по 11.25°) × взгляд(6) —");
            w.println("#   «число*варианты»: состояния через «/» по порядку (следующее — если прежнее не устоит), x — не ставится");
            w.println("# I предмет таблица | A предмет было грань половина вклик(1 — клик по нему же) стало — достройка своего блока (n — своим не заменить)");
            w.println("# R состояние сторона набор — устоит, только если с этой стороны блок из набора; R состояние −2 — никогда, −3 — сложно (не снято)");
            w.println("# K набор номера (a-b — подряд) | E состояние dx,dy,dz=вторая клетка (дверь, кровать, высокое растение)");
            for (var e : tables.entrySet()) w.println("T " + e.getValue() + " " + e.getKey());
            for (var l : lines) w.println(l);
            for (var e : rules.entrySet()) if (e.getValue().dir() != -1)
                w.println("R " + id(e.getKey()) + " " + e.getValue().dir() + (e.getValue().cat() >= 0 ? " " + e.getValue().cat() : ""));
            for (var e : cats.entrySet()) w.println("K " + e.getValue() + " " + ranges(e.getKey()));
            for (var s : placed) {
                // вторые клетки — setPlacedBy игры (дверь, кровать, высокое растение)
                var item = extrasOf.get(id(s) + "");
                cells.clear();
                cells.put(AT.below(), STONE);
                // опора — из набора правила (растению — земля), иначе при первом же обновлении соседей блок исчезнет
                var r = rule(s);
                if (r.dir() >= 0) cells.put(AT.relative(FACES[r.dir()]), supporter(r.cat()));
                Map<BlockPos, BlockState> before = new HashMap<>(cells);
                before.put(AT, s);
                try {
                    // как BlockItem.place: placeBlock (высокий предмет ставит верх сам), потом setPlacedBy (дверь, кровать)
                    var c = CTX.newInstance(level, player, InteractionHand.MAIN_HAND, new ItemStack(item),
                        new BlockHitResult(new Vec3(0.5, AT.getY(), 0.5), Direction.UP, AT.below(), false));
                    if (item instanceof net.minecraft.world.item.DoubleHighBlockItem) PLACE.invoke(item, c, s);
                    else setBlock(AT, s, 11, 512);
                    s.getBlock().setPlacedBy(level, AT, s, player, new ItemStack(item));
                } catch (Throwable x) { if (DEBUG) x.printStackTrace(); continue; }
                StringBuilder e = new StringBuilder();
                for (var c : cells.entrySet()) if (before.get(c.getKey()) != c.getValue())
                    e.append(' ').append(rel(c.getKey(), AT)).append('=').append(id(c.getValue()));
                if (e.length() > 0) w.println("E " + id(s) + e);
            }
        }
    }

    /** Варианты по порядку игры: первый — с опорой только на блок клика (W1; не встал — камень со всех сторон, W0),
     *  следующий — когда опору прежнего закрыли блоком, который его не держит. replace — клик по траве (ставит в неё же). */
    static List<BlockState> chain(BlockItem item, Direction face, Vec3 hit, boolean replace) {
        BlockPos target = replace ? AT : AT.relative(face);
        BlockState clicked = replace ? Blocks.SHORT_GRASS.defaultBlockState() : STONE;
        List<BlockState> list = new ArrayList<>();
        Map<BlockPos, BlockState> blocked = new HashMap<>();
        cells.clear();
        cells.put(AT, clicked);
        BlockState s = candidate(item, face, hit);
        boolean around = false;
        if (s == null) {
            around = true;
            stoneAround(target, clicked, blocked);
            s = candidate(item, face, hit);
        }
        while (s != null && list.size() < 6 && !list.contains(s)) {
            list.add(s);
            var r = rule(s);
            if (r.dir() < 0) break;
            // опору прежнего варианта — блоком, который его не держит (и не заменяем), остальное — камень
            blocked.put(target.relative(FACES[r.dir()]), blocker(r.cat()));
            stoneAround(target, clicked, blocked);
            s = candidate(item, face, hit);
        }
        return list;
    }

    static void stoneAround(BlockPos target, BlockState clicked, Map<BlockPos, BlockState> blocked) {
        cells.clear();
        for (Direction q : FACES) cells.put(target.relative(q), blocked.getOrDefault(target.relative(q), STONE));
        if (target.equals(AT)) cells.put(AT, clicked);
    }

    static String rel(BlockPos p, BlockPos o) {
        return (p.getX() - o.getX()) + "," + (p.getY() - o.getY()) + "," + (p.getZ() - o.getZ());
    }

    static final Map<BlockState, Boolean> genericCache = new HashMap<>();
    /** Заменяемо ли любым предметом (камнем) — как бит 0 в states26.txt. */
    static boolean generic(BlockState s) {
        return genericCache.computeIfAbsent(s, x -> {
            var keep = new HashMap<>(cells);
            try {
                cells.clear();
                cells.put(AT, STONE);
                cells.put(AT.above(), x);
                return x.canBeReplaced(ctx((BlockItem) net.minecraft.world.item.Items.STONE, Direction.UP, new Vec3(0.5, AT.getY() + 1, 0.5)));
            } catch (Throwable t) {
                return false;
            } finally {
                cells.clear();
                cells.putAll(keep);
            }
        });
    }

    static String ranges(BitSet b) {
        StringBuilder s = new StringBuilder();
        for (int i = b.nextSetBit(0); i >= 0; ) {
            int j = b.nextClearBit(i);
            if (s.length() > 0) s.append(' ');
            s.append(j - 1 == i ? "" + i : i + "-" + (j - 1));
            i = b.nextSetBit(j);
        }
        return s.length() == 0 ? "-" : s.toString();
    }

    // ---------- свойства состояний ----------
    static final Direction[] HORIZ = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    static void writeStates(Path path) throws Exception {
        var fence = (FenceBlock) Blocks.OAK_FENCE;
        var nfence = (FenceBlock) Blocks.NETHER_BRICK_FENCE;
        var pane = (IronBarsBlock) Blocks.GLASS_PANE;
        var wall = (WallBlock) Blocks.COBBLESTONE_WALL;
        Method wallJoin = WallBlock.class.getDeclaredMethod("connectsTo", BlockState.class, boolean.class, Direction.class);
        wallJoin.setAccessible(true);
        Method covered = WallBlock.class.getDeclaredMethod("isCovered", VoxelShape.class, VoxelShape.class);
        covered.setAccessible(true);
        Field fp = WallBlock.class.getDeclaredField("TEST_SHAPE_POST"), fw = WallBlock.class.getDeclaredField("TEST_SHAPES_WALL");
        fp.setAccessible(true);
        fw.setAccessible(true);
        VoxelShape post = (VoxelShape) fp.get(null);
        @SuppressWarnings("unchecked") var sides = (Map<Direction, VoxelShape>) fw.get(null);
        var stone = (BlockItem) net.minecraft.world.item.Items.STONE;
        BlockPos at = AT.above();
        int n = 0;
        try (var w = file(path)) {
            w.println("# Снято с игры (loader26 Placing), руками не править. состояние флаги(hex), биты:");
            w.println("# 0 заменяемо (клик ставит в него) | 1-6 крепкая грань вниз,вверх,север,юг,запад,восток | 7 полный куб столкновений");
            w.println("# 8-11 к нему цепляется деревянный забор с севера,востока,юга,запада от забора | 12-15 — незерский забор");
            w.println("# 16-19 — стекло/решётка | 20-23 — стена | 24 стена со столбом (верх) | 25 над стеной: столб поднимается");
            w.println("# 26-29 над стеной: сторона севера,востока,юга,запада высокая | 30 снег (трава снежная) | 31 источник воды");
            w.println("# 32 деревянный забор | 33 забор | 34 стекло/решётка | 35 стена | 36 ступеньки | 37 тег стен (калитка в стене)");
            w.println("# 38 вода в клетке (любая: и текущая, и в блоке) — сухой бетон схватывается");
            w.println("# 40-44 инструмент нотного блока (номер в строке instruments) | 45 инструмент работает над нотным блоком (голова)");
            w.println("# 46-48 расстояние для листвы (0 — бревно, 7 — не держит)");
            StringBuilder ins = new StringBuilder("# instruments:");
            for (var i : net.minecraft.world.level.block.state.properties.NoteBlockInstrument.values()) ins.append(' ').append(i.getSerializedName());
            w.println(ins);
            for (int i = 0; i < ALL.length; i++) {
                BlockState s = ALL[i];
                long f = 0;
                cells.clear();
                cells.put(AT, STONE);
                cells.put(at, s);
                try {
                    var c = ctx(stone, Direction.UP, new Vec3(0.5, AT.getY() + 1, 0.5));
                    if (s.canBeReplaced(c)) f |= 1;
                } catch (Throwable t) {}
                cells.clear();
                cells.put(at, s);
                for (Direction d : FACES) if (s.isFaceSturdy(level, at, d)) f |= 1L << (1 + d.ordinal());
                if (s.isCollisionShapeFullBlock(level, at)) f |= 1L << 7;
                for (int k = 0; k < 4; k++) {
                    Direction opp = HORIZ[k].getOpposite(); // сосед с этой стороны от центра смотрит на центр гранью opp
                    boolean sturdy = s.isFaceSturdy(level, at, opp);
                    if (fence.connectsTo(s, sturdy, opp)) f |= 1L << (8 + k);
                    if (nfence.connectsTo(s, sturdy, opp)) f |= 1L << (12 + k);
                    if (pane.attachsTo(s, sturdy)) f |= 1L << (16 + k);
                    if ((Boolean) wallJoin.invoke(wall, s, sturdy, opp)) f |= 1L << (20 + k);
                }
                if (s.getBlock() instanceof WallBlock && s.getValue(WallBlock.UP)) f |= 1L << 24;
                VoxelShape top = s.getCollisionShape(level, at).getFaceShape(Direction.DOWN);
                if (s.is(BlockTags.WALL_POST_OVERRIDE) || (Boolean) covered.invoke(null, top, post)) f |= 1L << 25;
                for (int k = 0; k < 4; k++) if ((Boolean) covered.invoke(null, top, sides.get(HORIZ[k]))) f |= 1L << (26 + k);
                if (s.is(BlockTags.SNOW)) f |= 1L << 30;
                if (s.getFluidState().getType() == Fluids.WATER) f |= 1L << 31;
                if (s.is(BlockTags.WOODEN_FENCES)) f |= 1L << 32;
                if (s.getBlock() instanceof FenceBlock) f |= 1L << 33;
                if (s.getBlock() instanceof IronBarsBlock) f |= 1L << 34;
                if (s.getBlock() instanceof WallBlock) f |= 1L << 35;
                if (s.getBlock() instanceof StairBlock) f |= 1L << 36;
                if (s.is(BlockTags.WALLS)) f |= 1L << 37;
                if (s.getFluidState().is(net.minecraft.tags.FluidTags.WATER)) f |= 1L << 38;
                f |= (long) s.instrument().ordinal() << 40;
                if (s.instrument().worksAboveNoteBlock()) f |= 1L << 45;
                f |= (long) LeavesBlock.getOptionalDistanceAt(s).orElse(7) << 46;
                if (f != 0) { w.println(i + " " + Long.toHexString(f)); n++; }
            }
        }
        System.out.println("states26.txt: состояний " + ALL.length + ", с флагами " + n);
    }

    // ---------- случайные проверки ----------
    static boolean neighborKind(BlockState s) {
        var b = s.getBlock();
        return b instanceof FenceBlock || b instanceof IronBarsBlock || b instanceof WallBlock || b instanceof StairBlock
            || b instanceof ChestBlock || b instanceof FenceGateBlock || b instanceof NoteBlock || s.hasProperty(BlockStateProperties.SNOWY);
    }

    static BlockState any(Random r) { return ALL[r.nextInt(ALL.length)]; }

    static void writeNeighbors(Path path) throws Exception {
        List<BlockState> centers = new ArrayList<>();
        for (var s : ALL) if (neighborKind(s)) centers.add(s);
        var r = new Random(26);
        try (var w = file(path)) {
            w.println("# Снято с игры (loader26 Placing): updateShape середины по очереди со всех сторон (вниз, вверх, север, юг, запад, восток).");
            w.println("# середина | соседи по тем же сторонам | что стало — тест neighbors::tests::same_as_game");
            for (int i = 0; i < 4000; i++) {
                BlockState c = centers.get(r.nextInt(centers.size()));
                BlockState[] nb = new BlockState[6];
                for (int k = 0; k < 6; k++) {
                    int x = r.nextInt(8);
                    nb[k] = x < 3 ? any(r) : x < 5 ? centers.get(r.nextInt(centers.size()))
                        : x < 6 ? c.getBlock().getStateDefinition().getPossibleStates().get(r.nextInt(c.getBlock().getStateDefinition().getPossibleStates().size()))
                        : x < 7 ? AIR : STONE;
                }
                cells.clear();
                cells.put(AT, c);
                for (int k = 0; k < 6; k++) if (!nb[k].isAir()) cells.put(AT.relative(FACES[k]), nb[k]);
                BlockState s = c;
                try {
                    for (int k = 0; k < 6; k++) s = s.updateShape(level, level, AT, FACES[k], AT.relative(FACES[k]), nb[k], RANDOM);
                } catch (Throwable t) { continue; }
                StringBuilder l = new StringBuilder().append(id(c)).append(" |");
                for (var b : nb) l.append(' ').append(id(b));
                w.println(l.append(" | ").append(id(s)));
            }
        }
    }

    static List<BlockState> palette() {
        List<BlockState> p = new ArrayList<>();
        for (var b : List.of(Blocks.STONE, Blocks.STONE, Blocks.DIRT, Blocks.GRASS_BLOCK, Blocks.SAND, Blocks.GLASS, Blocks.OAK_PLANKS,
                Blocks.OAK_LOG, Blocks.WATER, Blocks.SHORT_GRASS, Blocks.OAK_LEAVES, Blocks.FARMLAND, Blocks.SNOW, Blocks.COBWEB,
                Blocks.TORCH, Blocks.POPPY, Blocks.OAK_SLAB, Blocks.CRAFTING_TABLE, Blocks.SOUL_SAND))
            p.add(b.defaultBlockState());
        for (var b : List.of(Blocks.OAK_FENCE, Blocks.NETHER_BRICK_FENCE, Blocks.COBBLESTONE_WALL, Blocks.GLASS_PANE, Blocks.IRON_BARS,
                Blocks.OAK_STAIRS, Blocks.STONE_BRICK_STAIRS, Blocks.CHEST, Blocks.OAK_FENCE_GATE, Blocks.WALL_TORCH, Blocks.OAK_SLAB,
                Blocks.GRASS_BLOCK, Blocks.LADDER, Blocks.STONE_BUTTON)) {
            var all = b.getStateDefinition().getPossibleStates();
            for (int i = 0; i < 4; i++) {
                var st = all.get((i * 7919) % all.size());
                // без включённых кнопок: редстоун сервер не считает (дверь, люк, калитка открылись бы от сигнала)
                if (b instanceof ButtonBlock) st = st.setValue(BlockStateProperties.POWERED, false);
                p.add(st);
            }
        }
        return p;
    }

    static void writeTests(Path path, List<BlockItem> items) throws Exception {
        var r = new Random(1891);
        var pal = palette();
        List<BlockState> reps = new ArrayList<>();
        for (var b : List.of(Blocks.SHORT_GRASS, Blocks.WATER, Blocks.SNOW, Blocks.FERN, Blocks.AIR)) reps.add(b.defaultBlockState());
        int made = 0, placedOk = 0;
        try (var w = file(path)) {
            w.println("# Снято с игры (loader26 Placing, BlockItem.place): предмет грань x y z(точка клика от угла клетки клика) поворот наклон |");
            w.println("# клетки x,y,z=состояние (от клетки клика, остальное — воздух) | что изменилось (- — ничего)");
            while (made < 4000) {
                var item = items.get(r.nextInt(items.size()));
                Direction face = FACES[r.nextInt(6)];
                BlockPos target = AT.relative(face);
                cells.clear();
                for (int x = -1; x <= 1; x++) for (int y = -1; y <= 2; y++) for (int z = -1; z <= 1; z++) {
                    BlockPos q = target.offset(x, y, z);
                    if (q.equals(target) || r.nextInt(3) > 0) continue;
                    cells.put(q, pal.get(r.nextInt(pal.size())));
                }
                var own = item.getBlock().getStateDefinition().getPossibleStates();
                int c = r.nextInt(10);
                cells.put(AT, c < 5 ? STONE : c < 8 ? pal.get(r.nextInt(pal.size())) : own.get(r.nextInt(own.size())));
                int t = r.nextInt(10);
                BlockState ts = t < 6 ? AIR : t < 8 ? reps.get(r.nextInt(reps.size())) : own.get(r.nextInt(own.size()));
                if (!ts.isAir()) cells.put(target, ts);
                // мир как в игре: что не держится — воздух (кроме клетки клика)
                for (int round = 0; round < 3; round++)
                    for (var e : new ArrayList<>(cells.entrySet()))
                        if (!e.getKey().equals(AT) && cells.containsKey(e.getKey()) && !e.getValue().canSurvive(level, e.getKey())) cells.remove(e.getKey());
                if (cells.get(AT) == null || cells.get(AT).isAir() || !cells.get(AT).canSurvive(level, AT)) cells.put(AT, STONE);
                // связи как в мире игры: updateShape каждой клетки со всех сторон (заборы, бетон у воды…)
                for (int round = 0; round < 2; round++)
                    for (var e : new ArrayList<>(cells.entrySet())) {
                        BlockState st = e.getValue();
                        try {
                            for (Direction q : FACES) st = st.updateShape(level, level, e.getKey(), q, e.getKey().relative(q), getBlockState(e.getKey().relative(q)), RANDOM);
                        } catch (Throwable x) { continue; }
                        if (st.isAir()) cells.remove(e.getKey()); else cells.put(e.getKey(), st);
                    }
                if (cells.get(AT) == null) cells.put(AT, STONE);
                yaw = r.nextFloat() * 360f - 180f;
                pitch = r.nextFloat() * 180f - 90f;
                double u = r.nextDouble(), v = r.nextDouble();
                double hx = face.getAxis() == Direction.Axis.X ? (face.getStepX() > 0 ? 1 : 0) : u;
                double hy = face.getAxis() == Direction.Axis.Y ? (face.getStepY() > 0 ? 1 : 0) : face.getAxis() == Direction.Axis.X ? u : v;
                double hz = face.getAxis() == Direction.Axis.Z ? (face.getStepZ() > 0 ? 1 : 0) : v;
                hx = Math.round(hx * 1000) / 1000.0; hy = Math.round(hy * 1000) / 1000.0; hz = Math.round(hz * 1000) / 1000.0;
                Map<BlockPos, BlockState> before = new HashMap<>(cells);
                StringBuilder l = new StringBuilder();
                l.append(BuiltInRegistries.ITEM.getKey(item)).append(' ').append(face.ordinal()).append(' ').append(hx).append(' ').append(hy)
                    .append(' ').append(hz).append(' ').append(yaw).append(' ').append(pitch).append(" |");
                for (var e : new TreeMap<>(before).entrySet()) l.append(' ').append(rel(e.getKey(), AT)).append('=').append(id(e.getValue()));
                touched = false;
                try {
                    item.place(ctx(item, face, new Vec3(AT.getX() + hx, AT.getY() + hy, AT.getZ() + hz)));
                } catch (Throwable x) {
                    if (!touched) continue; // упало до установки — без игры (окно таблички и т.п.)
                }
                Set<BlockPos> keys = new TreeSet<>(before.keySet());
                keys.addAll(cells.keySet());
                StringBuilder ch = new StringBuilder();
                for (var k : keys) {
                    var a = before.getOrDefault(k, AIR);
                    var b = cells.getOrDefault(k, AIR);
                    if (a != b) ch.append(ch.length() > 0 ? " " : "").append(rel(k, AT)).append('=').append(id(b));
                }
                if (ch.length() > 0) placedOk++;
                w.println(l.append(" | ").append(ch.length() == 0 ? "-" : ch));
                made++;
            }
        }
        System.out.println("placing26_test.txt: случаев " + made + ", из них поставилось " + placedOk);
    }
}
