package honoka.loader26;

import java.util.List;
import net.minecraft.resources.Identifier;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/**
 * Правки вида «как 1.8.9» (пакет W2-look): шрифт Monocraft, надпись кнопки, экран загрузки. Список — в Agent.patches
 * (Point.LOOK), вставка кода — здесь. Хотбар — спрайты honoka:hud/* (resources.py), подмена в HudCanvas.blitSprite.
 */
final class PatchesLook {
    private PatchesLook() {}

    static final String FONTS = "honoka/loader26/Fonts";
    static final String GUI_X = "net/minecraft/client/gui/GuiGraphicsExtractor";

    static List<Agent.Patch> patches() {
        return List.of(
            new Agent.Patch("lookFont", "net/minecraft/client/gui/font/FontManager", "createFontSet",
                "(Lnet/minecraft/resources/Identifier;Ljava/util/List;Ljava/util/Set;)Lnet/minecraft/client/gui/font/FontSet;",
                Agent.Point.LOOK, "", ""),
            new Agent.Patch("lookFontFilter", "net/minecraft/client/gui/font/FontTexture", "<init>",
                "(Lnet/minecraft/client/renderer/texture/TextureManager;Lnet/minecraft/resources/Identifier;Lnet/minecraft/client/gui/font/GlyphRenderTypes;Z)V",
                Agent.Point.LOOK, "", ""),
            new Agent.Patch("lookButton", "net/minecraft/client/gui/components/AbstractWidget", "extractScrollingStringOverContents",
                "(Lnet/minecraft/client/gui/ActiveTextCollector;Lnet/minecraft/network/chat/Component;I)V", Agent.Point.LOOK, "", ""),
            new Agent.Patch("splash", "net/minecraft/client/gui/Gui", "extractRenderState",
                "(Lnet/minecraft/client/DeltaTracker;ZZ)V", Agent.Point.LOOK, "", ""));
    }

    /** Вставить правку p в метод m; вернуть число вставок (0 — места не нашлось). */
    static int apply(Agent.Patch p, MethodNode m) {
        var code = new InsnList();
        switch (p.id()) {
            case "lookFont" -> {
                // providers = Fonts.providers(id, providers)
                code.add(new VarInsnNode(ALOAD, 1));
                code.add(new VarInsnNode(ALOAD, 2));
                code.add(new MethodInsnNode(INVOKESTATIC, FONTS, "providers",
                    "(Lnet/minecraft/resources/Identifier;Ljava/util/List;)Ljava/util/List;", false));
                code.add(new VarInsnNode(ASTORE, 2));
                m.instructions.insert(code);
                return 1;
            }
            case "lookFontFilter" -> {
                int n = 0;
                for (var insn : m.instructions.toArray()) {
                    if (!(insn instanceof FieldInsnNode f) || insn.getOpcode() != GETSTATIC || !f.name.equals("NEAREST")
                        || !f.owner.equals("com/mojang/renderpearl/api/textures/FilterMode")) continue;
                    var c = new InsnList();
                    c.add(new VarInsnNode(ALOAD, 2));
                    c.add(new MethodInsnNode(INVOKESTATIC, FONTS, "filter",
                        "(Lcom/mojang/renderpearl/api/textures/FilterMode;Lnet/minecraft/resources/Identifier;)Lcom/mojang/renderpearl/api/textures/FilterMode;", false));
                    m.instructions.insert(insn, c);
                    n++;
                }
                return n == 1 ? 1 : 0;
            }
            case "lookButton" -> {
                // if(Fonts.button(this, out, text, margin)) return;
                var go = new LabelNode();
                code.add(new VarInsnNode(ALOAD, 0));
                code.add(new VarInsnNode(ALOAD, 1));
                code.add(new VarInsnNode(ALOAD, 2));
                code.add(new VarInsnNode(ILOAD, 3));
                code.add(new MethodInsnNode(INVOKESTATIC, FONTS, "button",
                    "(Lnet/minecraft/client/gui/components/AbstractWidget;Lnet/minecraft/client/gui/ActiveTextCollector;Lnet/minecraft/network/chat/Component;I)Z", false));
                code.add(new JumpInsnNode(IFEQ, go));
                code.add(new InsnNode(RETURN));
                code.add(go);
                code.add(new FrameNode(F_SAME, 0, null, 0, null));
                m.instructions.insert(code);
                return 1;
            }
            case "splash" -> {
                // слот GuiGraphicsExtractor — ASTORE сразу после new GuiGraphicsExtractor(…)
                int slot = -1;
                for (var insn : m.instructions.toArray())
                    if (insn instanceof MethodInsnNode mi && mi.getOpcode() == INVOKESPECIAL && mi.owner.equals(GUI_X)
                        && mi.name.equals("<init>") && mi.getNext() instanceof VarInsnNode v && v.getOpcode() == ASTORE) { slot = v.var; break; }
                if (slot < 0) return 0;
                int n = 0;
                for (var insn : m.instructions.toArray()) {
                    if (insn.getOpcode() != RETURN) continue;
                    var c = new InsnList();
                    c.add(new VarInsnNode(ALOAD, 0));
                    c.add(new VarInsnNode(ALOAD, slot));
                    c.add(new MethodInsnNode(INVOKESTATIC, "honoka/loader26/Splash", "frame",
                        "(Lnet/minecraft/client/gui/Gui;L" + GUI_X + ";)V", false));
                    m.instructions.insertBefore(insn, c);
                    n++;
                }
                return n;
            }
            default -> throw new IllegalStateException("неизвестная правка вида " + p.id());
        }
    }

    /** Хотбар 1.8.9 (Mc189Hud.hotbar): свои спрайты вместо hud/hotbar и hud/hotbar_selection; -Dhonoka.hotbar=0 — как в игре. */
    static final class Hotbar {
    static final Identifier HOTBAR = Identifier.withDefaultNamespace("hud/hotbar"),
        SELECTION = Identifier.withDefaultNamespace("hud/hotbar_selection"),
        OWN_HOTBAR = Identifier.fromNamespaceAndPath("honoka", "hud/hotbar"),
        OWN_SELECTION = Identifier.fromNamespaceAndPath("honoka", "hud/hotbar_selection");
    static final boolean HOTBAR_ON = !"0".equals(System.getProperty("honoka.hotbar"));

    static Identifier sprite(Identifier id) {
        if (!HOTBAR_ON) return id;
        if (HOTBAR.equals(id)) return OWN_HOTBAR;
        if (SELECTION.equals(id)) return OWN_SELECTION;
        return id;
    }
    }
}
