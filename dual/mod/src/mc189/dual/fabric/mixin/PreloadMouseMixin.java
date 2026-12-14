package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.lwjgl.sdl.SDLMouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Загрузка 26.3 заранее: мышь в руках у 1.8.9 — не двигать и не отпускать. */
@Mixin(targets = "com.mojang.blaze3d.platform.InputConstants", priority = 1500) // выше других модов: при споре правок побеждает наша
public class PreloadMouseMixin {
    @Redirect(method = {"grabMouse", "releaseMouse"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLMouse;SDL_WarpMouseInWindow(JFF)V"))
    private static void honoka$quiet1(long a, float b, float c) {
        if (!Hook26.preloading()) SDLMouse.SDL_WarpMouseInWindow(a, b, c);
    }

    @Redirect(method = {"grabMouse", "releaseMouse"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLMouse;SDL_SetWindowRelativeMouseMode(JZ)Z"))
    private static boolean honoka$quiet2(long a, boolean b) {
        return Hook26.preloading() || SDLMouse.SDL_SetWindowRelativeMouseMode(a, b);
    }
}
