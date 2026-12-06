/**
 * Ресурс-пак домена tacz189 (IResourcePack, bnk): файлы assets/tacz189/** из jar загрузчика (кладёт серверный агент,
 * loader/res/assets/tacz189). Ванильный DefaultResourcePack знает только minecraft/realms — без этого пака игра не
 * нашла бы текстуры tacz189:... и sounds.json домена (SoundHandler читает sounds.json каждого домена менеджера ресурсов).
 * Подключается в defaultResourcePacks вместе с паком предметов (mc189.loader.Items.beforeRefresh → Guns.addPack).
 * Имена 1.8.9 — как в Mc189ItemPack.
 */
public class Mc189TaczPack implements bnk {
    public static final String DOMAIN = "tacz189";
    static final java.util.Set<String> DOMAINS = java.util.Collections.singleton(DOMAIN);

    static java.net.URL url(jy loc) {
        if (loc == null || !DOMAIN.equals(loc.b())) return null;
        String p = loc.a();
        if (p.contains("..")) return null;
        return Mc189TaczPack.class.getResource("/assets/" + DOMAIN + "/" + p);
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
        return "MC189 tacz189";
    }
}
