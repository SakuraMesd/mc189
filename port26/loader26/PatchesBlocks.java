package honoka.loader26;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import honoka.loader26.PatchesCham.Kind;
import honoka.loader26.PatchesCham.Patch;

/**
 * Правки ASM своих блоков (пакет W2-blocks), как в 1.8.9:
 * <ul>
 * <li>modelBounds — элементы модели блока до −64…80 (у игры −16…32): большие модели Blockbench в полный размер,
 *     свисающее за клетку рисуется в сетке чанка, как Mc189BakedModel 1.8.9 (bb26.py больше не уменьшает их);</li>
 * <li>creativeTab — своя вкладка «Cadance» (Own.TAB) и страницы вкладок, как Mc189Tab + Mc189Creative 1.8.9 (как в Forge):
 *     на странице 1 — вкладки игры, на странице 2 — свои; поиск и инвентарь — на всех. validate проверяет места
 *     по страницам; кнопки «<» «>» над окном и надпись «2/2»; листание выбранную вкладку не меняет.</li>
 * </ul>
 * Движок вставок — PatchesCham.apply; свои виды: замена константы (LDC) и вызова (CALL). Выключить: -Dhoka26.off=&lt;id&gt;.
 */
public final class PatchesBlocks implements ClassFileTransformer {
    static final String HOOK = "honoka/loader26/PatchesBlocks";
    static final String MC = "net/minecraft/";
    static final String SCREEN = MC + "client/gui/screens/inventory/CreativeModeInventoryScreen";
    static final String GG = "L" + MC + "client/gui/GuiGraphicsExtractor;";
    /** рамка элементов модели блока (пиксели, 16 — клетка): ниже −16 и выше 32 игра отказывала */
    public static final float MIN = -64f, MAX = 80f;

    static final List<Patch> PATCHES = List.of(
        new Patch("modelBounds", MC + "client/resources/model/cuboid/CuboidModelElement$Deserializer", "getPosition",
            "(Lcom/google/gson/JsonObject;Ljava/lang/String;)Lorg/joml/Vector3f;", Kind.ENTRY, "", "", new int[] {}, "LDC"),
        new Patch("creativeTab", MC + "world/item/CreativeModeTabs", "validate", "()V", Kind.GUARD, "validate", "()Z",
            new int[] {}, ""),
        new Patch("creativePages", SCREEN, "init", "()V", Kind.ENTRY, "pageTabs", "()Ljava/util/List;", new int[] {},
            "CALL " + MC + "world/item/CreativeModeTabs.tabs"),
        new Patch("creativeButtons", SCREEN, "init", "()V", Kind.EXIT, "buttons", "(L" + SCREEN + ";)V", new int[] {0}, ""),
        new Patch("creativePageText", SCREEN, "extractRenderState", "(" + GG + ")V", Kind.EXIT, "pageText",
            "(L" + SCREEN + ";" + GG + ")V", new int[] {0, 1}, ""));

    final Set<String> off = ConcurrentHashMap.newKeySet();
    final Set<String> applied = ConcurrentHashMap.newKeySet();
    final boolean logging;
    static PatchesBlocks installed;

    PatchesBlocks(Set<String> off, boolean logging) {
        if (off != null) this.off.addAll(off);
        this.off.addAll(Arrays.asList(System.getProperty("hoka26.off", "").split(",")));
        this.off.remove("");
        this.logging = logging;
    }

    /** Из Agent.premain. */
    static void install(Instrumentation inst, Set<String> off) {
        var t = new PatchesBlocks(off, true);
        installed = t;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (var p : PATCHES) if (!t.applied.contains(p.id()) && !t.off.contains(p.id()))
                Log.line("правка " + p.id() + " НЕ применена: класс " + p.owner() + " не загружался");
        }, "Honoka blocks log"));
        inst.addTransformer(t);
    }

    static int apply(Patch p, MethodNode m) {
        int n = 0;
        if (p.match().equals("LDC")) {
            for (var in : m.instructions.toArray()) {
                if (!(in instanceof LdcInsnNode l) || !(l.cst instanceof Float f)) continue;
                if (f == -16f) l.cst = MIN;
                else if (f == 32f) l.cst = MAX;
                else continue;
                n++;
            }
            if (n != 6) throw new IllegalStateException("рамка модели: констант " + n);
            return n;
        }
        if (p.match().startsWith("CALL ")) {
            String target = p.match().substring(5);
            int dot = target.lastIndexOf('.');
            for (var in : m.instructions.toArray()) {
                if (!(in instanceof MethodInsnNode c) || c.getOpcode() != INVOKESTATIC || !c.owner.equals(target.substring(0, dot))
                    || !c.name.equals(target.substring(dot + 1)) || !c.desc.equals(p.hookDesc())) continue;
                m.instructions.set(in, new MethodInsnNode(INVOKESTATIC, HOOK, p.hook(), p.hookDesc(), false));
                n++;
            }
            return n;
        }
        return PatchesCham.apply(p, m, HOOK);
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> cls, java.security.ProtectionDomain domain, byte[] bytes) {
        if (name == null) return null;
        byte[] result = null;
        for (Patch p : PATCHES) {
            if (!p.owner().equals(name) || off.contains(p.id())) continue;
            try {
                ClassNode node = new ClassNode();
                new ClassReader(result == null ? bytes : result).accept(node, 0);
                MethodNode m = node.methods.stream().filter(x -> x.name.equals(p.method()) && x.desc.equals(p.desc())).findFirst()
                    .orElseThrow(() -> new IllegalStateException("нет метода " + p.method() + p.desc()));
                int n = apply(p, m);
                if (n == 0) throw new IllegalStateException("нет места вставки");
                ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                node.accept(w);
                result = w.toByteArray();
                applied.add(p.id());
                if (logging) Log.line("правка " + p.id() + " → " + name + "." + p.method() + ", вставок " + n);
            } catch (Throwable e) {
                off.add(p.id());
                System.err.println("Disabled " + p.id() + ": " + e);
                if (logging) Log.error("правка " + p.id() + " выключена (" + name + ")", e);
            }
        }
        return result;
    }

    // ---------- вкладки и страницы (Mc189Tab + Mc189Creative 1.8.9) ----------

    /** текущая страница (с 0), общая для всех окон — как выбранная вкладка у игры */
    public static int page;
    /** листаем кнопкой: окно собирается заново, страницу не сбрасывать на выбранную вкладку */
    static boolean paging;
    /** счётчики для проверки без окна */
    public static int inits, draws;

    /** поиск и инвентарь видны на всех страницах (колонка справа) */
    static boolean always(CreativeModeTab t) {
        return t.getType() == CreativeModeTab.Type.SEARCH || t.getType() == CreativeModeTab.Type.INVENTORY;
    }

    /** страница вкладки: свои (пространство имён honoka) — 2-я, игры — 1-я */
    public static int pageOf(CreativeModeTab t) {
        var key = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(t);
        return key != null && key.getNamespace().equals("honoka") ? 1 : 0;
    }

    public static int pages() {
        int n = 0;
        for (var t : BuiltInRegistries.CREATIVE_MODE_TAB) n = Math.max(n, pageOf(t));
        return n + 1;
    }

    /** CreativeModeTabs.validate: места (ряд, колонка) не повторяются в пределах страницы; поиск и инвентарь — на каждой. */
    public static boolean validate() {
        Map<List<Object>, String> seen = new HashMap<>();
        int last = pages() - 1;
        for (var t : BuiltInRegistries.CREATIVE_MODE_TAB) {
            String name = t.getDisplayName().getString();
            for (int pg = always(t) ? 0 : pageOf(t); pg <= (always(t) ? last : pageOf(t)); pg++) {
                String was = seen.put(List.of(pg, t.row(), t.column()), name);
                if (was != null) throw new IllegalArgumentException("Duplicate position: " + name + " vs. " + was);
            }
        }
        return true;
    }

    /** Вкладки окна (вместо CreativeModeTabs.tabs() в init): текущей страницы плюс поиск и инвентарь. */
    public static List<CreativeModeTab> pageTabs() {
        if (!paging) sync();
        if (page < 0 || page >= pages()) page = 0;
        List<CreativeModeTab> out = new ArrayList<>();
        for (var t : CreativeModeTabs.tabs()) if (always(t) || pageOf(t) == page) out.add(t);
        return out;
    }

    /** страница — та, где выбранная вкладка (поиск и инвентарь страницу не меняют) */
    static void sync() {
        try {
            var t = (CreativeModeTab) Access.SELECTED.get();
            if (t != null && !always(t)) page = pageOf(t);
        } catch (Throwable e) {
            System.err.println("[creative] выбранная вкладка: " + e);
        }
    }

    static final class Access {
        static final VarHandle SELECTED, LEFT, TOP, WIDTH;
        static final MethodHandle ADD;
        static {
            try {
                var l = MethodHandles.privateLookupIn(CreativeModeInventoryScreen.class, MethodHandles.lookup());
                SELECTED = l.findStaticVarHandle(CreativeModeInventoryScreen.class, "selectedTab", CreativeModeTab.class);
                var ac = MethodHandles.privateLookupIn(net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class, MethodHandles.lookup());
                var cls = net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class;
                LEFT = ac.findVarHandle(cls, "leftPos", int.class);
                TOP = ac.findVarHandle(cls, "topPos", int.class);
                WIDTH = ac.findVarHandle(cls, "imageWidth", int.class);
                var sc = MethodHandles.privateLookupIn(net.minecraft.client.gui.screens.Screen.class, MethodHandles.lookup());
                ADD = sc.findVirtual(net.minecraft.client.gui.screens.Screen.class, "addRenderableWidget",
                    java.lang.invoke.MethodType.methodType(net.minecraft.client.gui.components.events.GuiEventListener.class,
                        net.minecraft.client.gui.components.events.GuiEventListener.class));
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    static final Map<CreativeModeInventoryScreen, Button[]> BUTTONS = Collections.synchronizedMap(new WeakHashMap<>());

    /** Конец init: кнопки «<» «>» над окном (1.8.9: guiLeft, guiTop − 50, 20×20), только в творческом и если страниц больше одной. */
    public static void buttons(CreativeModeInventoryScreen s) {
        try {
            var mc = Minecraft.getInstance();
            BUTTONS.remove(s);
            if (mc.player == null || !mc.player.hasInfiniteMaterials() || pages() < 2) return;
            int left = (int) Access.LEFT.get(s), top = (int) Access.TOP.get(s), w = (int) Access.WIDTH.get(s);
            var prev = Button.builder(Component.literal("<"), b -> flip(s, -1)).bounds(left, top - 50, 20, 20).build();
            var next = Button.builder(Component.literal(">"), b -> flip(s, 1)).bounds(left + w - 20, top - 50, 20, 20).build();
            Access.ADD.invoke(s, prev);
            Access.ADD.invoke(s, next);
            BUTTONS.put(s, new Button[] {prev, next});
            update(s);
            inits++;
        } catch (Throwable e) {
            System.err.println("[creative] страницы вкладок: " + e);
        }
    }

    static void update(CreativeModeInventoryScreen s) {
        var b = BUTTONS.get(s);
        if (b == null) return;
        b[0].active = page > 0;
        b[1].active = page < pages() - 1;
    }

    /** Листание: страница ±1, окно собирается заново (после обработки клика — в очереди игры). */
    static void flip(CreativeModeInventoryScreen s, int d) {
        page = Math.max(0, Math.min(pages() - 1, page + d));
        Minecraft.getInstance().schedule(() -> {
            paging = true;
            try {
                s.resize(s.width, s.height);
            } finally {
                paging = false;
            }
        });
    }

    /** После отрисовки окна: «2/2» между кнопками (1.8.9: по центру, guiTop − 44, белым). */
    public static void pageText(CreativeModeInventoryScreen s, GuiGraphicsExtractor g) {
        if (!BUTTONS.containsKey(s)) return;
        try {
            var font = Minecraft.getInstance().font;
            String t = (page + 1) + "/" + pages();
            int left = (int) Access.LEFT.get(s), top = (int) Access.TOP.get(s), w = (int) Access.WIDTH.get(s);
            g.text(font, t, left + w / 2 - font.width(t) / 2, top - 44, 0xFFFFFFFF);
            draws++;
        } catch (Throwable e) {
            System.err.println("[creative] надпись страницы: " + e);
        }
    }
}
