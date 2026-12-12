package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Окно общее: 26.3 его не закрывает. */
@Mixin(targets = "com.mojang.blaze3d.platform.Window")
public class WindowMixin {
    @Redirect(method = "close", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_DestroyWindow(J)V"), require = 0)
    private void honoka$destroy(long win) {
        Hook26.destroyWindow(win);
    }
}
