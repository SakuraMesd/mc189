package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.lwjgl.sdl.SDLMouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Загрузка 26.3 заранее: курсор 1.8.9 не менять. */
@Mixin(targets = "com.mojang.blaze3d.platform.cursor.CursorType", priority = 1500) // выше других модов: при споре правок побеждает наша
public class PreloadCursorMixin {
    @Redirect(method = {"select"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLMouse;SDL_SetCursor(J)Z"))
    private boolean honoka$quiet1(long a) {
        return Hook26.preloading() || SDLMouse.SDL_SetCursor(a);
    }
}
