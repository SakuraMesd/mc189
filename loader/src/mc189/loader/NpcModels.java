package mc189.loader;

import net.minecraft.launchwrapper.Launch;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.Charset;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.Inflater;

/**
 * Модели Blockbench у НПС (docs/LOBBY.md §7): сервер шлёт оснастку (server/src/rig.rs) по хэшу, клиент хранит её в
 * &lt;игра&gt;/mc189/models/&lt;sha256&gt;.rig (zlib) и рисует вместо игрока у сущностей, к которым её привязали.
 *
 * S→C MC189|Model: 1 DEF sha — есть такая модель (нет в кэше — попросить); 2 DATA sha, zlib(JSON); 3 BIND i32 eid, sha,
 * f32 масштаб, анимация. C→S MC189|ModelC: 1 GET sha. Строки — varint-длина + UTF-8.
 */
public final class NpcModels {
    public static final class Bind {
        public final String sha, anim;
        public final float scale;
        public final long t0 = System.nanoTime();
        /** анимация по клику (MC189|Model 5 PLAY): проигрывается один раз поверх обычной, null — нет */
        public volatile String once;
        public volatile long onceT0;

        Bind(String sha, float scale, String anim) {
            this.sha = sha;
            this.scale = scale;
            this.anim = anim;
        }
    }

    static final Map<String, Rig> rigs = new ConcurrentHashMap<String, Rig>();
    static final Set<String> asked = ConcurrentHashMap.newKeySet();
    /** сколько раз модель перезагружали после сбоя отрисовки */
    static final Map<String, Integer> retries = new ConcurrentHashMap<String, Integer>();
    static final Map<Integer, Bind> byEid = new ConcurrentHashMap<Integer, Bind>();
    static final Charset UTF8 = Charset.forName("UTF-8");

    static File dir() {
        return new File(Launch.minecraftHome, "mc189/models");
    }

    /** Новое подключение: привязки прошлого мира не нужны (модели в памяти остаются). */
    public static void reset() {
        byEid.clear();
        asked.clear();
    }

    static java.lang.reflect.Field fWorld, fNoCull;
    static java.lang.reflect.Method mById;

    /**
     * Игра решает «рисовать ли» по рамке игрока 0.6×1.8: у модели больше (коса, крылья) края пропадали бы, когда
     * рамка уходит из кадра. Сущности с моделью — ignoreFrustumCheck (pk.ah).
     */
    static void wholeView(int eid) {
        try {
            Object mc = Ships.mc();
            if (fWorld == null) {
                fWorld = mc.getClass().getDeclaredField("f");
                fWorld.setAccessible(true);
                ClassLoader cl = Launch.classLoader;
                mById = Class.forName("adm", false, cl).getDeclaredMethod("a", int.class);
                mById.setAccessible(true);
                fNoCull = Class.forName("pk", false, cl).getDeclaredField("ah");
                fNoCull.setAccessible(true);
            }
            Object w = fWorld.get(mc);
            Object e = w == null ? null : mById.invoke(w, eid);
            if (e != null) fNoCull.setBoolean(e, true);
        } catch (Throwable t) {
            System.err.println("[npc] отсечение: " + t);
        }
    }

    public static Bind bound(int eid) {
        return byEid.get(eid);
    }

    public static Rig rig(String sha) {
        return rigs.get(sha);
    }

    private static int varint(byte[] d, int[] p) {
        int v = 0, s = 0;
        while (true) {
            int b = d[p[0]++] & 255;
            v |= (b & 0x7F) << s;
            if ((b & 0x80) == 0) return v;
            s += 7;
            if (s > 28) throw new IllegalArgumentException("varint");
        }
    }

    private static String str(byte[] d, int[] p) {
        int n = varint(d, p);
        String s = new String(d, p[0], n, UTF8);
        p[0] += n;
        return s;
    }

    private static int i32(byte[] d, int[] p) {
        int v = (d[p[0]] & 255) << 24 | (d[p[0] + 1] & 255) << 16 | (d[p[0] + 2] & 255) << 8 | (d[p[0] + 3] & 255);
        p[0] += 4;
        return v;
    }

    static boolean validSha(String s) {
        return s.length() == 64 && s.matches("[0-9a-f]+");
    }

    /** Из кэша на диске; false — нет или испорчен. */
    static boolean load(String sha, byte[] z) {
        try {
            Inflater inf = new Inflater();
            inf.setInput(z);
            ByteArrayOutputStream o = new ByteArrayOutputStream(z.length * 4);
            byte[] b = new byte[65536];
            while (!inf.finished()) {
                int n = inf.inflate(b);
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                o.write(b, 0, n);
                if (o.size() > 32 << 20) throw new IllegalArgumentException("больше 32 МБ");
            }
            inf.end();
            byte[] json = o.toByteArray();
            String got = hex(java.security.MessageDigest.getInstance("SHA-256").digest(json));
            if (!got.equals(sha)) {
                System.err.println("[npc] модель " + sha + ": хэш не сошёлся (" + got + ")");
                return false;
            }
            Rig r = Rig.parse(new String(json, UTF8));
            rigs.put(sha, r);
            System.out.println("[npc] модель " + sha.substring(0, 8) + ": костей " + r.bones.size() + ", треугольников " + r.triangles + ", анимаций " + r.anims.size());
            return true;
        } catch (Throwable t) {
            System.err.println("[npc] модель " + sha + ": " + t);
            return false;
        }
    }

    static String hex(byte[] h) {
        StringBuilder s = new StringBuilder();
        for (byte x : h) s.append(String.format("%02x", x & 255));
        return s.toString();
    }

    public static void onPayload(Object handler, byte[] d) throws Exception {
        int[] p = {1};
        switch (d[0]) {
            case 1: { // DEF
                String sha = str(d, p);
                if (!validSha(sha)) return;
                Rig have = rigs.get(sha);
                if (have != null && !have.failed()) return;
                if (have != null) {
                    // не рисовалась — освободить её текстуры и загрузить заново (не больше двух попыток за запуск игры)
                    int n = retries.merge(sha, 1, Integer::sum);
                    if (n > 2) return;
                    rigs.remove(sha);
                    have.free();
                    asked.remove(sha);
                }
                File f = new File(dir(), sha + ".rig");
                if (f.isFile() && load(sha, java.nio.file.Files.readAllBytes(f.toPath()))) return;
                if (asked.add(sha)) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    o.write(1);
                    byte[] s = sha.getBytes(UTF8);
                    o.write(s.length);
                    o.write(s);
                    Tall.sendBytes(handler, "MC189|ModelC", o.toByteArray());
                }
                return;
            }
            case 2: { // DATA
                String sha = str(d, p);
                if (!validSha(sha)) return;
                byte[] z = java.util.Arrays.copyOfRange(d, p[0], d.length);
                if (!load(sha, z)) {
                    asked.remove(sha); // испорчена — при следующем DEF попросим снова
                    return;
                }
                {
                    try {
                        File dir = dir();
                        dir.mkdirs();
                        File tmp = new File(dir, sha + ".tmp");
                        java.nio.file.Files.write(tmp.toPath(), z);
                        java.nio.file.Files.move(tmp.toPath(), new File(dir, sha + ".rig").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } catch (Throwable t) {
                        System.err.println("[npc] кэш модели: " + t);
                    }
                }
                return;
            }
            case 3: { // BIND
                int eid = i32(d, p);
                String sha = str(d, p);
                float scale = Float.intBitsToFloat(i32(d, p));
                String anim = p[0] < d.length ? str(d, p) : "";
                if (!(scale > 0.01f && scale < 64f)) scale = 1f;
                byEid.put(eid, new Bind(sha, scale, anim));
                wholeView(eid);
                return;
            }
            case 5: { // PLAY: анимация по клику — один раз с начала, потом снова обычная
                Bind b = byEid.get(i32(d, p));
                String anim = str(d, p);
                // та же анимация ещё идёт (повторный клик) — не перезапускаем: длину знает клиент по модели
                Rig r = b == null ? null : rigs.get(b.sha);
                Rig.Anim cur = r == null || b.once == null ? null : r.anim(b.once);
                boolean running = cur != null && anim.equals(b.once) && (System.nanoTime() - b.onceT0) / 1e9f < cur.len;
                if (b != null && anim.length() <= 64 && !running) {
                    b.onceT0 = System.nanoTime();
                    b.once = anim;
                }
                return;
            }
            case 4: { // UNBIND: у НПС модель убрали — снова обычный игрок
                byEid.remove(i32(d, p));
                return;
            }
            default:
        }
    }
}
