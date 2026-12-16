package ink.hoka.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

/** Вход мода: модули нужны только вместе с Fabric API (он в сборке; игрок мог убрать) — без него игра работает как раньше. */
public final class ClientStart implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        for (String m : new String[] {"fabric-networking-api-v1", "fabric-rendering-v1", "fabric-lifecycle-events-v1"})
            if (!FabricLoader.getInstance().isModLoaded(m)) {
                System.out.println("[модули] нет " + m + " — модули режима выключены");
                return;
            }
        try {
            Modules.init();
        } catch (Throwable t) {
            System.err.println("[модули] не включились: " + t);
        }
    }
}
