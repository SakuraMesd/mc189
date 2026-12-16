package ink.hoka.check;

import mc189.loader.ClientModule;
import mc189.loader.Kit;

/**
 * Проверка правок на ходу у живого игрока (docs/CLIENT-MODULES.md): к названиям панелей загрузчика дописывает «•», в журнал — что
 * обе правки (загрузчик и игра) сработали. Положить на сервер, посмотреть, убрать.
 */
public final class Check implements ClientModule {
    private boolean panel, tick;

    @Override
    public void enable(Kit kit) {
        if (!kit.canHook()) {
            kit.log("права на правки нет — старый лаунчер");
            return;
        }
        kit.before("mc189/loader/Look", "panel", "(Ljava/lang/Object;Ljava/lang/String;IIII)V", (self, a) -> {
            if (!panel) kit.log("правка загрузчика сработала");
            panel = true;
            a[1] = a[1] + " •";
            return Kit.GO;
        });
        kit.after("ave", "s", "()V", (self, r) -> { // Minecraft.runTick
            if (!tick) kit.log("правка игры сработала");
            tick = true;
            return r;
        });
        kit.log("правки поставлены");
    }

    @Override
    public void disable() {
    }
}
