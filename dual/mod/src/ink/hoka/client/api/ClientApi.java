package ink.hoka.client.api;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;

import java.nio.file.Path;
import java.util.function.Consumer;

/** Что клиент даёт модулю. Все вызовы — в главном потоке игры. */
public interface ClientApi {
    String id();

    void log(String text);

    /** Папка модуля для своих файлов. */
    Path dataDir();

    Minecraft game();

    /** Сообщение серверной части этого же модуля (до 30 КБ). */
    void send(byte[] data);

    void onMessage(Consumer<byte[]> handler);

    /** 20 раз в секунду. */
    void onTick(Runnable run);

    /** Рисовать поверх игры каждый кадр. */
    void onHud(Hud hud);

    interface Hud {
        void draw(GuiGraphicsExtractor g, DeltaTracker time);
    }
}
