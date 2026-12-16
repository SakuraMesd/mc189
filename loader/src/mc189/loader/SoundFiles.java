package mc189.loader;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

/**
 * Быстрый старт (docs/FAST-START.md, раунд 2): SoundHandler игры на старте открывает каждый из ~2700 звуковых файлов, только
 * чтобы узнать, что он есть. После включения ПК это 6–9 с (диск и антивирус), потом ~0,5 с. Спрашиваем у паков «есть ли?»
 * без открытия: для звуков игры это поиск в списке файлов (целы ли они, проверяет лаунчер), для паков игрока — в zip или папке.
 */
public final class SoundFiles {
    static Field fDomains, fPacks;
    static Method mHas, mDomain;

    /** Вместо getResource(файл).getInputStream() в SoundHandler (HookTransformer.patchSounds); нет файла — как у игры. */
    public static void check(Object manager, Object loc) throws IOException {
        try {
            if (mHas == null) init(manager, loc);
            Object domain = ((Map<?, ?>) fDomains.get(manager)).get(mDomain.invoke(loc));
            if (domain != null) {
                List<?> packs = (List<?>) fPacks.get(domain);
                for (int i = packs.size() - 1; i >= 0; i--) if ((Boolean) mHas.invoke(packs.get(i), loc)) return;
            }
        } catch (ReflectiveOperationException e) {
            throw new IOException(e);
        }
        throw new FileNotFoundException(String.valueOf(loc));
    }

    private static void init(Object manager, Object loc) throws ReflectiveOperationException {
        ClassLoader cl = manager.getClass().getClassLoader();
        Class<?> fall = Class.forName("bnb", false, cl);
        for (Field f : manager.getClass().getDeclaredFields()) if (f.getType() == Map.class) fDomains = f;
        for (Field f : fall.getDeclaredFields()) if (f.getType() == List.class) fPacks = f;
        fDomains.setAccessible(true);
        fPacks.setAccessible(true);
        mDomain = loc.getClass().getMethod("b");
        mHas = Class.forName("bnk", false, cl).getMethod("b", loc.getClass());
    }

    private SoundFiles() {}
}
