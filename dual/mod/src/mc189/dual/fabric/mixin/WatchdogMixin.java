package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** После Main 26.3 запускает сторожа, который через время убил бы процесс, — а 1.8.9 живёт дальше. */
@Mixin(targets = "com.mojang.blaze3d.platform.ClientShutdownWatchdog", priority = 1500) // выше других модов (Sodium тоже правит окно): при споре правок побеждает наша
public class WatchdogMixin {
    @Inject(method = "startShutdownWatchdog", at = @At("HEAD"), cancellable = true)
    private static void honoka$skip(CallbackInfo ci) {
        if (Hook26.skipWatchdog()) ci.cancel();
    }
}
