/**
 * Ресурс-пак домена mc189s (звуки блоков свежей версии, loader/tools/make_modern_sounds.py): sounds.json — из jar
 * загрузчика (loader/res/assets/mc189s), файлы .ogg — из папки MC189/modern/<версия>/assets/mc189s/sounds (её качает
 * лаунчер, она в classpath). Подключается вместе с паком предметов (Items.beforeRefresh → Blocks.addSoundPack).
 */
public class Mc189ModernPack implements bnk {
    public static final String DOMAIN = "mc189s";
    static final java.util.Set<String> DOMAINS = java.util.Collections.singleton(DOMAIN);

    static java.net.URL url(jy loc) {
        if (loc == null || !DOMAIN.equals(loc.b())) return null;
        String p = loc.a();
        if (p.contains("..")) return null;
        return Mc189ModernPack.class.getResource("/assets/" + DOMAIN + "/" + p);
    }

    public java.io.InputStream a(jy loc) throws java.io.IOException {
        java.net.URL u = url(loc);
        if (u == null) throw new java.io.FileNotFoundException(String.valueOf(loc));
        return u.openStream();
    }

    public boolean b(jy loc) {
        return url(loc) != null;
    }

    public java.util.Set<String> c() {
        return DOMAINS;
    }

    public bnw a(bny serializer, String section) throws java.io.IOException {
        return null;
    }

    public java.awt.image.BufferedImage a() throws java.io.IOException {
        return null;
    }

    public String b() {
        return "MC189 звуки 26.3";
    }
}
