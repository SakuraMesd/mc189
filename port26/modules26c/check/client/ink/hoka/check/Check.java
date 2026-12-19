package ink.hoka.check;

import honoka.loader26.kit.ClientModule;
import honoka.loader26.kit.ModKit;

/**
 * Проверка правок на ходу у живого игрока (modules189/check 1.8.9): к названиям панелей загрузчика дописывает «•», в журнал —
 * что обе правки (загрузчик и игра) сработали. Положить на сервер (client-mods26/), посмотреть, убрать.
 */
public final class Check implements ClientModule {
    private boolean panel, tick;

    @Override
    public void enable(ModKit kit) {
        if (!kit.canHook()) {
            kit.log("права на правки нет — загрузчик без retransform");
            return;
        }
        kit.before("honoka/loader26/kit/Look", "panel", "(Ljava/lang/Object;Ljava/lang/String;IIII)V", (self, a) -> {
            if (!panel) kit.log("правка загрузчика сработала");
            panel = true;
            a[1] = a[1] + " •";
            return ModKit.GO;
        });
        kit.after("net/minecraft/client/Minecraft", "tick", "()V", (self, r) -> {
            if (!tick) kit.log("правка игры сработала");
            tick = true;
            return r;
        });
        kit.log("правки поставлены");
    }

    @Override
    public void disable() {
    }

    /** Новая версия на ходу: уже сработавшее не повторять в журнале. */
    @Override
    public String save() {
        return (panel ? "p" : "") + (tick ? "t" : "");
    }

    @Override
    public void restore(String state) {
        panel = state.contains("p");
        tick = state.contains("t");
    }
}
