package mc189.loader;

import mc189.loader.gun.Anim;
import mc189.loader.gun.Geo;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Оружие TACZ, клиент (docs/TACZ-CLIENT.md): протокол, состояние, модель и анимации. Без классов игры — их держит
 * loader/src-mc/Mc189Gun.java (отрисовка, ввод, HUD), который читает отсюда состояние.
 *  - C→S MC189|Gun: 1 байт действия (0 отпущена ЛКМ, 1 огонь, 2 перезарядка, 3 режим, 4/5 прицел, 6 HELLO).
 *  - S→C MC189|GunFx: 1 SHOT, 2 BULLET, 3 STATE, 4 HIT, 5 DRY (числа big-endian).
 *  - Ассеты — loader/res/assets/tacz189 (кладёт серверный агент); домен tacz189 подключён ресурс-паком Mc189TaczPack.
 */
public final class Guns {
    public static final int GUN = 5200, AMMO = 5201;
    public static final byte FIRE_UP = 0, FIRE = 1, RELOAD = 2, MODE = 3, AIM_ON = 4, AIM_OFF = 5, HELLO = 6;

    // ---------- состояние (главный поток) ----------

    /** режим огня (0 auto, 1 semi), перезарядка (0 нет, 1 тактическая, 2 пустая), прицел по серверу */
    public static volatile int mode, reload;
    public static volatile boolean aimServer;
    /** перезарядка: когда началась (нс), сколько всего (мс) — по первому STATE с перезарядкой */
    public static volatile long reloadStartNs;
    public static volatile int reloadTotalMs, reloadLeftMs;
    /** последний свой выстрел, DRY, попадание (нс; 0 — не было) */
    public static volatile long shotNs, dryNs, hitNs;
    public static volatile boolean hitHead, hitKill;
    /** выстрелы других игроков: eid → время (нс) — вспышка и отдача в 3-м лице */
    public static final Map<Integer, Long> shots = new ConcurrentHashMap<Integer, Long>();
    /** счётчики принятого (проверка) */
    public static volatile int nShot, nBullet, nState, nHit, nDry, nBad;
    /** наш eid (Mc189Gun ставит каждый тик) */
    public static volatile int myEid = Integer.MIN_VALUE;
    /** было MC189|Hello в этом подключении — HELLO повторяем после смены мира */
    public static volatile boolean connected;
    /** сколько раз отправлен HELLO (проверка) */
    public static volatile int helloSent;
    /** проверка без окна: не отправлять */
    static boolean noSend;
    /** последнее отправленное действие (проверка) */
    public static volatile int lastSent = -1;
    /** звук попадания (Mc189Gun играет при отрисовке HUD): "hit" / "headshot" / "kill" или null */
    public static volatile String pendingSound;

    /** пули: id → след */
    public static final Map<Integer, Bullet> bullets = new LinkedHashMap<Integer, Bullet>();

    public static final class Bullet {
        public final int id, eid;
        /** точки пути (клиентские координаты, как прислал сервер) и время прихода отрезков */
        public final List<double[]> pts = new ArrayList<double[]>();
        public final List<Long> at = new ArrayList<Long>();
        public boolean ended;
        public int flags;
        /** своя пуля: смещение начала к дулу на экране (мир) */
        public double[] muzzleOff;
        public long lastNs;

        Bullet(int id, int eid) {
            this.id = id;
            this.eid = eid;
        }
    }

    public static void reset() {
        mode = 0;
        reload = 0;
        aimServer = false;
        reloadTotalMs = reloadLeftMs = 0;
        shotNs = dryNs = hitNs = 0;
        shots.clear();
        synchronized (bullets) {
            bullets.clear();
        }
    }

    // ---------- приём ----------

    static int i32(byte[] d, int at) {
        return (d[at] & 255) << 24 | (d[at + 1] & 255) << 16 | (d[at + 2] & 255) << 8 | (d[at + 3] & 255);
    }

    static double f64(byte[] d, int at) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = v << 8 | (d[at + i] & 255);
        return Double.longBitsToDouble(v);
    }

    /** MC189|GunFx (главный поток). */
    public static void onFx(byte[] d) {
        try {
            if (d.length < 1) return;
            long now = System.nanoTime();
            switch (d[0]) {
                case 1: { // SHOT
                    if (d.length < 6) break;
                    int eid = i32(d, 1);
                    nShot++;
                    if (eid == myEid) shotNs = now;
                    else shots.put(eid, now);
                    break;
                }
                case 2: { // BULLET
                    if (d.length < 1 + 4 + 4 + 48 + 1) break;
                    int eid = i32(d, 1), id = i32(d, 5);
                    // координаты уже клиентские (сервер снял сдвиг высокого мира)
                    double[] a = {f64(d, 9), f64(d, 17), f64(d, 25)}, b = {f64(d, 33), f64(d, 41), f64(d, 49)};
                    int fl = d[57] & 255;
                    nBullet++;
                    synchronized (bullets) {
                        Bullet bl = bullets.get(id);
                        if (bl == null) {
                            bl = new Bullet(id, eid);
                            bl.pts.add(a);
                            bl.at.add(now - 50_000_000L); // первая точка «уже прошла»
                            if (eid == myEid && muzzle != null) {
                                double[] m = muzzle;
                                bl.muzzleOff = new double[] {m[0] - a[0], m[1] - a[1], m[2] - a[2]};
                            }
                            bullets.put(id, bl);
                        }
                        bl.pts.add(b);
                        bl.at.add(now);
                        bl.flags |= fl;
                        bl.lastNs = now;
                        if ((fl & 1) != 0) bl.ended = true;
                        while (bullets.size() > 256) {
                            Iterator<Integer> it = bullets.keySet().iterator();
                            it.next();
                            it.remove();
                        }
                    }
                    break;
                }
                case 3: { // STATE
                    if (d.length < 8) break;
                    nState++;
                    mode = d[1] & 255;
                    int r = d[2] & 255, left = i32(d, 3);
                    aimServer = d[7] != 0;
                    if (r != 0 && (reload != r || reloadTotalMs <= 0 || left > reloadLeftMs + 100)) {
                        reloadStartNs = now;
                        reloadTotalMs = Math.max(1, left);
                    }
                    reload = r;
                    reloadLeftMs = left;
                    if (r == 0) reloadTotalMs = 0;
                    break;
                }
                case 4: { // HIT
                    if (d.length < 3) break;
                    nHit++;
                    hitNs = now;
                    hitHead = d[1] != 0;
                    hitKill = d[2] != 0;
                    pendingSound = hitKill ? "kill" : hitHead ? "headshot" : "hit";
                    break;
                }
                case 5: // DRY
                    nDry++;
                    dryNs = now;
                    break;
                default:
                    nBad++;
            }
        } catch (Throwable t) {
            nBad++;
            System.err.println("[guns] GunFx: " + t);
        }
    }

    /** позиция дула на экране в мире (клиентские координаты) — Mc189Gun ставит при отрисовке 1-го лица */
    public static volatile double[] muzzle;

    /** доля перезарядки 0..1 (−1 — нет) */
    public static float reloadProgress() {
        if (reload == 0 || reloadTotalMs <= 0) return -1;
        float p = (System.nanoTime() - reloadStartNs) / 1e6f / reloadTotalMs;
        return Math.max(0, Math.min(1, p));
    }

    // ---------- отправка ----------

    /** На MC189|Hello: новое подключение — HELLO. */
    static void hello(Object handler) {
        reset();
        connected = true;
        try {
            Tall.sendBytes(handler, "MC189|Gun", new byte[] {HELLO});
            helloSent++;
            lastSent = HELLO;
        } catch (Throwable t) {
            System.err.println("[guns] HELLO: " + t);
        }
    }

    public static void send(int action) {
        lastSent = action;
        if (action == HELLO) helloSent++;
        if (noSend) return;
        try {
            Object h = Ships.handler();
            if (h != null) Tall.sendBytes(h, "MC189|Gun", new byte[] {(byte) action});
        } catch (Throwable t) {
            System.err.println("[guns] отправка " + action + ": " + t);
        }
    }

    // ---------- модель и анимации ----------

    public static volatile Geo geo;
    public static volatile GunModel model;
    public static final Map<String, Anim> anims = new HashMap<String, Anim>();
    public static volatile String loadError;
    static boolean loadTried;

    /** Модель АК и анимации из ресурсов загрузчика (один раз). */
    public static synchronized boolean load() {
        if (loadTried) return model != null;
        loadTried = true;
        try {
            geo = Geo.load(res("geo/ak47_geo.json"));
            Map<String, Anim> all = new HashMap<String, Anim>();
            // как TACZ use_default_animation "rifle": чего нет в ak47 — из rifle_default
            Reader def = resOpt("animations/rifle_default.animation.json");
            if (def != null) all.putAll(Anim.load(def));
            all.putAll(Anim.load(res("animations/ak47.animation.json")));
            anims.clear();
            anims.putAll(all);
            model = new GunModel(geo);
            System.out.println("[guns] модель АК: костей " + geo.bones.size() + ", анимаций " + anims.size());
            return true;
        } catch (Throwable t) {
            loadError = String.valueOf(t);
            System.err.println("[guns] модель АК не загружена: " + t);
            return false;
        }
    }

    static Reader res(String path) throws Exception {
        Reader r = resOpt(path);
        if (r == null) throw new java.io.FileNotFoundException("assets/tacz189/" + path);
        return r;
    }

    static Reader resOpt(String path) throws Exception {
        InputStream in = Guns.class.getResourceAsStream("/assets/tacz189/" + path);
        return in == null ? null : new InputStreamReader(in, "UTF-8");
    }

    /** есть ли файл в домене tacz189 (из jar загрузчика) */
    public static boolean has(String path) {
        return Guns.class.getResource("/assets/tacz189/" + path) != null;
    }

    // ---------- ресурс-пак домена tacz189 ----------

    static Object pack;

    /** Подключить Mc189TaczPack к defaultResourcePacks (из Items.beforeRefresh). */
    static void addPack(List<Object> packs) {
        try {
            if (pack == null) pack = Class.forName("Mc189TaczPack", true, Items.cl()).getConstructor().newInstance();
            if (packs != null && !packs.contains(pack)) packs.add(pack);
        } catch (Throwable t) {
            System.err.println("[guns] пак tacz189 не подключён: " + t);
        }
    }

    static Object pack() throws Exception {
        if (pack == null) pack = Class.forName("Mc189TaczPack", true, Items.cl()).getConstructor().newInstance();
        return pack;
    }

    private Guns() {}
}
