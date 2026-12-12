package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Показ кадра: пока 26.3 грузится и входит на сервер — заставка Cadance вместо её кадров. */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlSurface", priority = 1500) // выше других модов (Sodium тоже правит окно): при споре правок побеждает наша
public class GlSurfaceMixin {
    @Redirect(method = "present", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_SwapWindow(J)Z"))
    private boolean honoka$swap(long win) {
        return Hook26.swap(win);
    }
}
