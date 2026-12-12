package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.lwjgl.sdl.SDL_Event;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** После каждого опроса событий: вход на сервер, заставка, отключение (назад в 1.8.9); закрытие окна — знать и 1.8.9. */
@Mixin(targets = "com.mojang.blaze3d.platform.SDLEventHandler", priority = 1500) // выше других модов (Sodium тоже правит окно): при споре правок побеждает наша
public class SdlEventsMixin {
    @Redirect(method = "pollEvents", at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLEvents;SDL_PollEvent(Lorg/lwjgl/sdl/SDL_Event;)Z"))
    private boolean honoka$poll(SDL_Event e) {
        return Hook26.poll(e);
    }

    @Inject(method = "pollEvents", at = @At("RETURN"))
    private void honoka$polled(CallbackInfo ci) {
        Hook26.polled();
    }
}
