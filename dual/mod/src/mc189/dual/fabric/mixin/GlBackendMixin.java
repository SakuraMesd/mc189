package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Окно 26.3 — наше общее (SDL), а не новое; библиотеку OpenGL не выгружать — она нужна и 1.8.9. */
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlBackend", priority = 1500) // выше других модов (Sodium тоже правит окно): при споре правок побеждает наша
public class GlBackendMixin {
    @Redirect(method = "createWindow", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_CreateWindow(Ljava/lang/CharSequence;IIJ)J"))
    private long honoka$window(CharSequence title, int w, int h, long flags) {
        return Hook26.createWindow(title, w, h, flags);
    }

    /** Библиотеку OpenGL SDL уже загрузил для нашего окна (другим путём к файлу) — второй раз не грузить. */
    @Redirect(method = "loadLibrary", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_LoadLibrary(Ljava/lang/CharSequence;)Z"))
    private boolean honoka$load(CharSequence path) {
        return Hook26.loadLibrary(path);
    }

    @Redirect(method = "unloadLibrary", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_GL_UnloadLibrary()V"))
    private void honoka$unload() {
        Hook26.unloadLibrary();
    }
}
