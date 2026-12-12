package mc189.dual.fabric.mixin;

import mc189.dual.lw3.Hook26;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Рукопожатие: на сервер режима вместо адреса — одноразовый пропуск (docs/DUAL.md). */
@Mixin(targets = "net.minecraft.network.protocol.handshake.ClientIntentionPacket", priority = 1500) // выше других модов (Sodium тоже правит окно): при споре правок побеждает наша
public class IntentionMixin {
    @Shadow @Final @Mutable private String hostName;
    @Shadow @Final private int port;

    @Inject(method = "<init>(ILjava/lang/String;ILnet/minecraft/network/protocol/handshake/ClientIntent;)V", at = @At("RETURN"))
    private void honoka$ticket(CallbackInfo ci) {
        hostName = Hook26.host(hostName, port);
    }
}
