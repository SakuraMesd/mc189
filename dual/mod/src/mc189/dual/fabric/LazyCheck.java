package mc189.dual.fabric;

import net.minecraft.client.multiplayer.resolver.AddressCheck;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;

/**
 * Список запрещённых серверов Mojang — не при первом подключении к чему угодно, а когда он понадобился: игра качает его с
 * sessionserver.mojang.com и ждёт (у игрока с плохим DNS — 13 с). Для чужих серверов проверка прежняя.
 */
public final class LazyCheck implements AddressCheck {
    private AddressCheck real;

    private synchronized AddressCheck real() {
        if (real == null) real = AddressCheck.createFromService();
        return real;
    }

    @Override
    public boolean isAllowed(ResolvedServerAddress a) {
        return real().isAllowed(a);
    }

    @Override
    public boolean isAllowed(ServerAddress a) {
        return real().isAllowed(a);
    }
}
