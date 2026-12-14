package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Показ кадра: пока 26.3 грузится и входит на сервер — заставка Cadance вместо её кадров. */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlSurface", priority = 1500) // выше других модов (Sodium тоже правит окно): при споре правок побеждает наша
public class GlSurfaceMixin {
    @Redirect(method = "present", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_SwapWindow(J)Z"))
    private boolean honoka$swap(long win) {
        return Hook26.swap(win);
    }

    /** Загрузка заранее: в окне рисует 1.8.9 — кадр 26.3 туда не класть. */
    @Inject(method = "blitFromTexture", at = @At("HEAD"), cancellable = true)
    private void honoka$blit(CallbackInfo ci) {
        if (Hook26.preloading()) ci.cancel();
    }

    @Redirect(method = "configure", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_SetSwapInterval(I)Z"))
    private boolean honoka$interval(int i) {
        return Hook26.swapInterval(i);
    }
}
