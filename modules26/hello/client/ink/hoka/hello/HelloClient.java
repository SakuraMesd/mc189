package ink.hoka.hello;

import ink.hoka.client.api.ClientApi;
import ink.hoka.client.api.ClientModule;

import java.nio.charset.StandardCharsets;

/** Пример: надпись сверху экрана на пять секунд. */
public final class HelloClient implements ClientModule {
    private String text = "";
    private int left;

    @Override
    public void enable(ClientApi api) {
        api.onMessage(b -> {
            text = new String(b, StandardCharsets.UTF_8);
            left = 100;
            api.send(b);
        });
        api.onTick(() -> {
            if (left > 0) left--;
        });
        api.onHud((g, time) -> {
            if (left > 0) g.centeredText(api.game().font, text, g.guiWidth() / 2, 20, 0xFF8ADEFF);
        });
    }
}
