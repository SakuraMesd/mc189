package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDL_Rect;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Загрузка 26.3 заранее: ввод текста нужен чату 1.8.9. */
@Mixin(targets = "com.mojang.blaze3d.platform.TextInputManager", priority = 1500) // выше других модов: при споре правок побеждает наша
public class PreloadTextMixin {
    @Redirect(method = {"startTextInput"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLKeyboard;SDL_StartTextInput(J)Z"))
    private boolean honoka$quiet1(long a) {
        return Hook26.preloading() || SDLKeyboard.SDL_StartTextInput(a);
    }

    @Redirect(method = {"stopTextInput()V"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLKeyboard;SDL_StopTextInput(J)Z"))
    private boolean honoka$quiet2(long a) {
        return Hook26.preloading() || SDLKeyboard.SDL_StopTextInput(a);
    }

    @Redirect(method = {"startTextInput"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLKeyboard;SDL_ClearComposition(J)Z"))
    private boolean honoka$quiet3(long a) {
        return Hook26.preloading() || SDLKeyboard.SDL_ClearComposition(a);
    }

    @Redirect(method = {"applyTextInputArea"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLKeyboard;SDL_SetTextInputArea(JLorg/lwjgl/sdl/SDL_Rect$Buffer;I)Z"))
    private boolean honoka$quiet4(long a, SDL_Rect.Buffer b, int c) {
        return Hook26.preloading() || SDLKeyboard.SDL_SetTextInputArea(a, b, c);
    }
}
