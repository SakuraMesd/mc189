package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Контекст OpenGL 26.3 — на нашем окне; окно и контекст не уничтожать (после выхода игра спит). */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlDevice", priority = 1500) // выше других модов (Sodium тоже правит окно): при споре правок побеждает наша
public class GlDeviceMixin {
    @Redirect(method = "<init>", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_CreateContext(J)J"))
    private long honoka$context(long win) {
        return Hook26.createContext(win);
    }

    @Redirect(method = "makeCurrent", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_MakeCurrent(JJ)Z"))
    private boolean honoka$current(long win, long ctx) {
        return Hook26.makeCurrent(win, ctx);
    }

    @Redirect(method = {"<init>", "close"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_DestroyWindow(J)V"), require = 1, allow = 8)
    private void honoka$destroyWindow(long win) {
        Hook26.destroyWindow(win);
    }

    @Redirect(method = {"<init>", "close"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_DestroyContext(J)Z"), require = 1, allow = 8)
    private boolean honoka$destroyContext(long ctx) {
        return Hook26.destroyContext(ctx);
    }
}
