/**
 * Ресурс-пак предметов с сервера (IResourcePack, bnk): текстуры из кэша mc189-cache/items и модели-описания
 * models/item/mc189_item_<id>.json (их ссылки на текстуры кладут текстуры в атлас). Содержимое кладёт загрузчик
 * (mc189.loader.Items) в files: путь внутри assets/minecraft/ → байты. Имена по таблицам MCP 1.8.9:
 *   a(jy) getInputStream, b(jy) resourceExists, c() getResourceDomains, a(bny,String) getPackMetadata,
 *   a() getPackImage, b() getPackName; jy: a() getResourcePath, b() getResourceDomain.
 */
public class Mc189ItemPack implements bnk {
    public static volatile java.util.Map<String, byte[]> files = new java.util.HashMap<String, byte[]>();
    static final java.util.Set<String> DOMAINS = java.util.Collections.singleton("minecraft");

    static byte[] get(jy loc) {
        if (loc == null || !"minecraft".equals(loc.b())) return null;
        byte[] data = files.get(loc.a());
        return data != null ? data : Mc189Hud.texture(loc.a());
    }

    public java.io.InputStream a(jy loc) throws java.io.IOException {
        byte[] b = get(loc);
        if (b == null) throw new java.io.FileNotFoundException(String.valueOf(loc));
        return new java.io.ByteArrayInputStream(b);
    }

    public boolean b(jy loc) {
        return get(loc) != null;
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
        return "MC189 items";
    }
}
