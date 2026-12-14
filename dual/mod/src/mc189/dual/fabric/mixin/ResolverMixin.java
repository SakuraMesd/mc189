package mc189.dual.fabric.mixin;

import mc189.dual.fabric.LazyCheck;
import mc189.dual.lw3.Hook26;
import net.minecraft.client.multiplayer.resolver.AddressCheck;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.net.InetSocketAddress;
import java.util.Optional;

/** Вход на наш сервер режима — сразу: без списка Mojang, SRV и лишнего DNS (docs/DUAL.md «Скорость входа»). */
@Mixin(targets = "net.minecraft.client.multiplayer.resolver.ServerNameResolver", priority = 1500)
public class ResolverMixin {
    @Redirect(method = "<clinit>", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/resolver/AddressCheck;createFromService()Lnet/minecraft/client/multiplayer/resolver/AddressCheck;"))
    private static AddressCheck honoka$lazy() {
        return new LazyCheck();
    }

    @Inject(method = "resolveAddress", at = @At("HEAD"), cancellable = true)
    private void honoka$ours(ServerAddress a, CallbackInfoReturnable<Optional<ResolvedServerAddress>> ci) {
        InetSocketAddress known = Hook26.address(a.getHost(), a.getPort());
        if (known != null) ci.setReturnValue(Optional.of(ResolvedServerAddress.from(known)));
    }
}
