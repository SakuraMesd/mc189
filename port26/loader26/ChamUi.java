package honoka.loader26;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;

/**
 * Вход вставок окон «Хамелеона» (PatchesChamUi, W2-cham-ui): камера раскраски, мышь меню поз, матрица своего тела.
 * Ошибка вставки не роняет игру — в журнал, дальше как в игре.
 */
public final class ChamUi {
    private ChamUi() {}

    static void fail(String where, Throwable t) {
        Log.often("chamui:" + where, "[cham-ui] " + where + ": " + t);
    }

    /** Конец Camera.alignWithEntity. */
    public static void camera(Camera c, float pt) {
        try {
            PaintCam.camera(c, pt);
        } catch (Throwable t) {
            fail("camera", t);
        }
    }

    /** Начало MouseHandler.turnPlayer: true — не поворачивать (мышь у меню поз). */
    public static boolean turn(MouseHandler m) {
        try {
            return PoseWheel.turn(m);
        } catch (Throwable t) {
            fail("turn", t);
            return false;
        }
    }

    /** Начало MouseHandler.onButton: true — нажатие забрало меню поз. */
    public static boolean button(MouseButtonInfo info, int action) {
        try {
            return PoseWheel.button(ModuleScreen.button(info.button()), action); // кнопка SDL → 0/1/2
        } catch (Throwable t) {
            fail("button", t);
            return false;
        }
    }

    /** Конец AvatarRenderer.scale. */
    public static void body(AvatarRenderState s, PoseStack ps) {
        try {
            PaintCam.body(s, ps);
        } catch (Throwable t) {
            fail("body", t);
        }
    }
}
