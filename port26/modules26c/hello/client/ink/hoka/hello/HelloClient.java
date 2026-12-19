package ink.hoka.hello;

import honoka.loader26.kit.ClientModule;
import honoka.loader26.kit.ModKit;

import java.nio.charset.StandardCharsets;

/**
 * Пример (modules26/hello на ModKit): сервер шлёт по honoka:hello надпись — она пять секунд сверху экрана, клиент отвечает ею же.
 */
public final class HelloClient implements ClientModule {
    static final String CH = "honoka:hello";
    private String text = "";
    private int left;

    @Override
    public void enable(ModKit kit) {
        kit.listen(CH, b -> {
            text = new String(b, StandardCharsets.UTF_8);
            left = 100;
            kit.send(CH, b);
        });
        kit.every(() -> {
            if (left > 0) left--;
        });
        kit.hud((w, h, pt) -> {
            if (left <= 0) return;
            int s = kit.scale(h);
            kit.begin(s);
            kit.text(text, (w / (double) s - kit.width(text)) / 2, 20, 0x8ADEFF);
            kit.end();
        });
    }

    @Override
    public void disable() {
    }
}
