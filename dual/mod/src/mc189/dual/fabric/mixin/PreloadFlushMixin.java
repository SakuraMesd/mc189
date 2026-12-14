package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.lwjgl.sdl.SDLEvents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Загрузка 26.3 заранее: нажатия — 1.8.9, из очереди не выбрасывать. */
@Mixin(targets = "com.mojang.blaze3d.platform.SDLEventHandler", priority = 1500) // выше других модов: при споре правок побеждает наша
public class PreloadFlushMixin {
    @Redirect(method = {"flushInputEvents"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLEvents;SDL_PumpEvents()V"))
    private void honoka$quiet1() {
        if (!Hook26.preloading()) SDLEvents.SDL_PumpEvents();
    }

    @Redirect(method = {"flushInputEvents"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLEvents;SDL_FlushEvents(II)V"))
    private void honoka$quiet2(int a, int b) {
        if (!Hook26.preloading()) SDLEvents.SDL_FlushEvents(a, b);
    }
}
