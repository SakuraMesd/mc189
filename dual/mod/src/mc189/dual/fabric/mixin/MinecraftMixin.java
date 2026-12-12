package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Выход из игры (конец Main): вместо закрытия — сон, следующий вход в режим продолжит тот же экземпляр. */
@Mixin(targets = "net.minecraft.client.Minecraft", priority = 1500) // выше других модов (Sodium тоже правит окно): при споре правок побеждает наша
public class MinecraftMixin {
    @Inject(method = "exitWorldAndClose", at = @At("HEAD"), cancellable = true)
    private void honoka$suspend(CallbackInfo ci) {
        if (Hook26.suspend(this)) ci.cancel();
    }
}
