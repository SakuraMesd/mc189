package ink.hoka.client.api;

import net.fabricmc.fabric.api.event.Event;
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

    /**
     * Событие Fabric, метод которого ничего не возвращает: on(ClientPlayConnectionEvents.JOIN, ClientPlayConnectionEvents.Join.class, …).
     * Снимется вместе с модулем — в отличие от event.register: у Fabric отписаться нельзя.
     */
    <T> void on(Event<T> event, Class<T> type, T listener);

    /** Ответ {@link Before}: пусть метод работает дальше. */
    Object GO = new Object();

    interface Before {
        /** self — объект (null у static), args можно менять. Вернуть {@link #GO} — метод работает дальше, иначе метод вернёт это (void — null). */
        Object at(Object self, Object[] args) throws Throwable;
    }

    interface After {
        /** result — что метод возвращает (void — null); вернуть его или своё того же типа. */
        Object at(Object self, Object result) throws Throwable;
    }

    /** Можно ли править методы: лаунчер выпуска 42 и новее. */
    boolean canHook();

    /**
     * Свой код в начале любого метода игры, Fabric или нашего мода прямо во время игры — вместо Mixin:
     * before("net.minecraft.client.gui.Gui", "имя", "(описание)V", …). Снимется вместе с модулем. Не для методов, которые зовут тысячи
     * раз за кадр.
     */
    void before(String cls, String method, String desc, Before b);

    /** То же — перед каждым выходом из метода. */
    void after(String cls, String method, String desc, After a);

    interface Hud {
        void draw(GuiGraphicsExtractor g, DeltaTracker time);
    }
}
