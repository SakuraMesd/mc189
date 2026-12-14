package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_DisplayMode;
import org.lwjgl.sdl.SDL_Surface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Загрузка 26.3 заранее (docs/DUAL.md): в окне ещё 1.8.9 — размер, заголовок, экран не менять. */
@Mixin(targets = "com.mojang.blaze3d.platform.Window", priority = 1500) // выше других модов: при споре правок побеждает наша
public class PreloadWindowMixin {
    @Redirect(method = {"createWindow"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SetWindowMinimumSize(JII)Z"))
    private boolean honoka$quiet1(long a, int b, int c) {
        return Hook26.preloading() || SDLVideo.SDL_SetWindowMinimumSize(a, b, c);
    }

    @Redirect(method = {"setIcon(Ljava/util/List;)V"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SetWindowIcon(JLorg/lwjgl/sdl/SDL_Surface;)Z"))
    private boolean honoka$quiet2(long a, SDL_Surface b) {
        return Hook26.preloading() || SDLVideo.SDL_SetWindowIcon(a, b);
    }

    @Redirect(method = {"updateWindowMouseGrab"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SetWindowMouseGrab(JZ)Z"))
    private boolean honoka$quiet3(long a, boolean b) {
        return Hook26.preloading() || SDLVideo.SDL_SetWindowMouseGrab(a, b);
    }

    @Redirect(method = {"applyFullscreen", "applySdlBorderlessFullscreen", "applyWindowed", "applyBorderlessFullscreenWindow"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SetWindowFullscreen(JZ)Z"))
    private boolean honoka$quiet4(long a, boolean b) {
        return Hook26.preloading() || SDLVideo.SDL_SetWindowFullscreen(a, b);
    }

    @Redirect(method = {"leaveBorderlessFullscreenWindow", "applyBorderlessFullscreenWindow"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SetWindowBordered(JZ)Z"))
    private boolean honoka$quiet5(long a, boolean b) {
        return Hook26.preloading() || SDLVideo.SDL_SetWindowBordered(a, b);
    }

    @Redirect(method = {"applyExclusiveFullscreen", "applyBorderlessFullscreen"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SetWindowFullscreenMode(JLorg/lwjgl/sdl/SDL_DisplayMode;)Z"))
    private boolean honoka$quiet6(long a, SDL_DisplayMode b) {
        return Hook26.preloading() || SDLVideo.SDL_SetWindowFullscreenMode(a, b);
    }

    @Redirect(method = {"restoreWindow"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_RestoreWindow(J)Z"))
    private boolean honoka$quiet7(long a) {
        return Hook26.preloading() || SDLVideo.SDL_RestoreWindow(a);
    }

    @Redirect(method = {"syncWindow"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SyncWindow(J)Z"))
    private boolean honoka$quiet8(long a) {
        return Hook26.preloading() || SDLVideo.SDL_SyncWindow(a);
    }

    @Redirect(method = {"setWindowSizeAndPosition"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SetWindowSize(JII)Z"))
    private boolean honoka$quiet9(long a, int b, int c) {
        return Hook26.preloading() || SDLVideo.SDL_SetWindowSize(a, b, c);
    }

    @Redirect(method = {"setWindowSizeAndPosition"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SetWindowPosition(JII)Z"))
    private boolean honoka$quiet10(long a, int b, int c) {
        return Hook26.preloading() || SDLVideo.SDL_SetWindowPosition(a, b, c);
    }

    @Redirect(method = {"setTitle"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SetWindowTitle(JLjava/lang/CharSequence;)Z"))
    private boolean honoka$quiet11(long a, CharSequence b) {
        return Hook26.preloading() || SDLVideo.SDL_SetWindowTitle(a, b);
    }

    @Redirect(method = {"setWindowMaxSize"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLVideo;SDL_SetWindowMaximumSize(JII)Z"))
    private boolean honoka$quiet12(long a, int b, int c) {
        return Hook26.preloading() || SDLVideo.SDL_SetWindowMaximumSize(a, b, c);
    }
}
