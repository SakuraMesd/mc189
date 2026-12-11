package mc189.loader;

import net.minecraft.launchwrapper.Launch;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Скины и плащи из лаунчера (без Mojang). Лаунчер кладёт в <игра>/mc189/: skin.png, cape.png, skin_slim (метка «тонкие руки»).
 * При входе загрузчик шлёт их серверу (MC189|Skin), сервер рассылает всем: ник + то же самое.
 * Показ: в NetworkPlayerInfo (bdc) вшито — getLocationSkin/getLocationCape/getSkinType отдают наше, если оно есть.
 */
public final class Skins {
    static final class Entry {
        boolean slim;
        byte[] skin, cape;
        Object skinLoc, capeLoc; // ResourceLocation, создаются на потоке отрисовки
        boolean skinBad, capeBad;
    }

    static final Map<String, Entry> byName = new HashMap<String, Entry>();
    static int seq;

    /** Сообщение для сервера из файлов лаунчера; null — ничего не выбрано. */
    static byte[] mine() {
        try {
            File dir = new File(Launch.minecraftHome, "mc189");
            byte[] skin = read(new File(dir, "skin.png")), cape = read(new File(dir, "cape.png"));
            if (skin == null && cape == null) return null;
            if (skin == null) skin = new byte[0];
            if (cape == null) cape = new byte[0];
            if (skin.length + cape.length > 31000) {
                System.err.println("[skins] скин+плащ больше 31 КБ — не отправляю");
                return null;
            }
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            o.write(new File(dir, "skin_slim").exists() ? 1 : 0);
            o.write(skin.length >> 8); o.write(skin.length);
            o.write(skin);
            o.write(cape.length >> 8); o.write(cape.length);
            o.write(cape);
            return o.toByteArray();
        } catch (Throwable t) {
            System.err.println("[skins] свой скин: " + t);
            return null;
        }
    }

    static byte[] read(File f) throws Exception {
        if (!f.isFile()) return null;
        InputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        } finally {
            in.close();
        }
    }

    /** MC189|Skin от сервера: ник (строка MC), модель u8, скин u16+PNG, плащ u16+PNG. Главный поток. */
    static void onSkin(byte[] d) {
        int[] at = {0};
        int len = varint(d, at);
        String name = new String(d, at[0], len, java.nio.charset.Charset.forName("UTF-8"));
        at[0] += len;
        Entry e = new Entry();
        e.slim = d[at[0]++] == 1;
        int n = (d[at[0]] & 0xFF) << 8 | d[at[0] + 1] & 0xFF;
        at[0] += 2;
        e.skin = n > 0 ? java.util.Arrays.copyOfRange(d, at[0], at[0] + n) : null;
        at[0] += n;
        n = (d[at[0]] & 0xFF) << 8 | d[at[0] + 1] & 0xFF;
        at[0] += 2;
        e.cape = n > 0 ? java.util.Arrays.copyOfRange(d, at[0], at[0] + n) : null;
        Entry old = byName.put(name.toLowerCase(Locale.ROOT), e);
        if (old != null) {
            free(old.skinLoc);
            free(old.capeLoc);
        }
        System.out.println("[skins] " + name + ": скин " + (e.skin != null) + ", плащ " + (e.cape != null) + (e.slim ? ", тонкие руки" : ""));
    }

    static int varint(byte[] d, int[] at) {
        int v = 0, s = 0, b;
        do {
            b = d[at[0]++];
            v |= (b & 0x7F) << s;
            s += 7;
        } while ((b & 0x80) != 0);
        return v;
    }

    // ---------- вшито в NetworkPlayerInfo (перед каждым return) ----------

    public static Object skin(Object info, Object orig) {
        Entry e = entry(info);
        Object own = e == null ? null : Paint.liveSkin(e); // «Хамелеон»: себя в раскраске видно сразу, без сервера
        if (own != null) return own;
        if (e == null || e.skin == null || e.skinBad) return orig;
        if (e.skinLoc == null) {
            e.skinLoc = texture(e.skin, true);
            e.skinBad = e.skinLoc == null;
        }
        return e.skinLoc != null ? e.skinLoc : orig;
    }

    public static Object cape(Object info, Object orig) {
        Entry e = entry(info);
        if (e == null || e.cape == null || e.capeBad) return orig;
        if (e.capeLoc == null) {
            e.capeLoc = texture(e.cape, false);
            e.capeBad = e.capeLoc == null;
        }
        return e.capeLoc != null ? e.capeLoc : orig;
    }

    public static Object model(Object info, Object orig) {
        Entry e = entry(info);
        if (e == null || e.skin == null) return orig;
        return e.slim ? "slim" : "default";
    }

    static Method mProfile, mGetMc, mTexMgr, mDynLoc, mDelete, mParse;
    static Constructor<?> kDyn, kParser;

    static Entry entry(Object info) {
        if (byName.isEmpty()) return null;
        try {
            if (mProfile == null) mProfile = info.getClass().getMethod("a");
            Object profile = mProfile.invoke(info);
            String name = (String) profile.getClass().getMethod("getName").invoke(profile);
            return name == null ? null : byName.get(name.toLowerCase(Locale.ROOT));
        } catch (Throwable t) {
            return null;
        }
    }

    static Object texMgr() throws Exception {
        ClassLoader cl = Launch.classLoader;
        if (mGetMc == null) {
            Class<?> mc = Class.forName("ave", false, cl), tm = Class.forName("bmj", false, cl), dyn = Class.forName("blz", false, cl);
            mGetMc = mc.getMethod("A");
            mTexMgr = mc.getMethod("P");
            mDynLoc = tm.getMethod("a", String.class, dyn);
            mDelete = tm.getMethod("c", Class.forName("jy", false, cl));
            kDyn = dyn.getConstructor(BufferedImage.class);
            Class<?> parser = Class.forName("bfs", false, cl);
            kParser = parser.getDeclaredConstructor();
            kParser.setAccessible(true);
            mParse = parser.getMethod("a", BufferedImage.class);
        }
        return mTexMgr.invoke(mGetMc.invoke(null));
    }

    /** PNG → текстура игры. Скин 64×32 (старый) или 64×64 приводится к 64×64 так же, как у скинов Mojang. */
    static Object texture(byte[] png, boolean skin) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(png));
            if (img == null) throw new IllegalArgumentException("не PNG");
            Object tm = texMgr();
            if (skin) {
                if (img.getWidth() != 64 || (img.getHeight() != 64 && img.getHeight() != 32))
                    throw new IllegalArgumentException("скин должен быть 64×64 или 64×32, а не " + img.getWidth() + "×" + img.getHeight());
                img = (BufferedImage) mParse.invoke(kParser.newInstance(), img);
            }
            return mDynLoc.invoke(tm, "mc189_" + (skin ? "skin" : "cape") + "_" + (seq++), kDyn.newInstance(img));
        } catch (Throwable t) {
            System.err.println("[skins] текстура: " + t);
            return null;
        }
    }

    static void free(Object loc) {
        if (loc == null) return;
        try {
            mDelete.invoke(texMgr(), loc);
        } catch (Throwable ignored) {
        }
    }

    private Skins() {}
}
