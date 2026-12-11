import org.lwjgl.opengl.GL11;

/**
 * Проверка 3-го лица оружия НАСТОЯЩИМ путём игры (mc189.loader.VerifyGun.real): мир WorldClient без сети, свой
 * EntityPlayerSP и чужой EntityOtherPlayerMP с АК (5200) в руке, RenderManager.renderEntityWithPosYaw → RenderPlayer
 * (с OptiFine — его RendererLivingEntity/ModelPlayer) → setRotationAngles (вставка поза рук) → слои (LayerHeldItem — модель).
 * Имена 1.8.9: bdb(bcy, adp, dim, oj, nt) WorldClient, bew(ave, adm, bcy, nb) EntityPlayerSP, bex(adm, GameProfile),
 * biu(bmj, bjh) RenderManager: a(adm, avn, pk, pk, avh, F) cacheActiveRenderInfo, a(pk, DDDFF) renderEntityWithPosYaw,
 * a(pk) getEntityRenderObject; ave поля: S экземпляр, t настройки, h игрок, f мир, R TextureManager, aa RenderManager,
 * ab RenderItem, ay ResourceManager; pr aI/aJ renderYawOffset/prev, aK/aL rotationYawHead/prev.
 */
public class Mc189GunReal {
    static bew self;
    static bex other;
    static bdb world;
    static biu rm;
    /** что было с моделью после последнего doRender: углы правой/левой руки (X, Y), вызовов pose, вызовов held3p */
    public static String last = "";

    static void set(Object o, Class<?> c, String f, Object v) throws Exception {
        java.lang.reflect.Field fl = c.getDeclaredField(f);
        fl.setAccessible(true);
        fl.set(o, v);
    }

    /** UUID с нужной ванильной моделью (DefaultPlayerSkin: hashCode нечётный — тонкие руки «Алекс») */
    static java.util.UUID uuid(boolean slim, long seed) {
        for (long i = seed; ; i++) {
            java.util.UUID u = new java.util.UUID(0x1234L, i);
            if (((u.hashCode() & 1) == 1) == slim) return u;
        }
    }

    /** TextureManager и RenderItem без выпечки моделей (с OptiFine выпечь без окна нельзя; для игрока она не нужна) */
    public static Object[] renderer(Object res) {
        try {
            bqs.a(); // initializeTextures (без окна не вызывался): иначе индекс текстурного блока −GL_TEXTURE0
        } catch (Throwable t) {
            System.out.println("VERIFY: оружие: OpenGlHelper.initializeTextures: " + t);
        }
        bmj tm = new bmj((bni) res);
        bou mm = new bou(new bmh("textures"));
        try { // пустой реестр моделей (OptiFine ItemModelMesher читает его уже в конструкторе RenderItem)
            set(mm, bou.class, "a", new db<bov, boq>() {
                final java.util.Map<bov, boq> m = new java.util.HashMap<bov, boq>();
                public boq a(bov k) { return m.get(k); }
                public void a(bov k, boq v) { m.put(k, v); }
                public java.util.Iterator<boq> iterator() { return m.values().iterator(); }
            });
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return new Object[] {new bjh(tm, mm), mm, tm};
    }

    /** Мир, свой игрок (тонкие руки — slim), чужой игрок (широкие), у обоих АК в руке. */
    public static String setup(Object resO, Object tmO, Object riO, Object frO, boolean slim) throws Exception {
        ave mc = ave.A();
        if (mc == null) {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            mc = (ave) uc.getMethod("allocateInstance", Class.class).invoke(uf.get(null), ave.class);
            set(null, ave.class, "S", mc);
        }
        if (mc.t == null) mc.t = new avh();
        try { // OptiFine читает настройки игры
            java.lang.reflect.Field gs = Class.forName("Config").getDeclaredField("gameSettings");
            gs.setAccessible(true);
            if (gs.get(null) == null) gs.set(null, mc.t);
        } catch (ClassNotFoundException noOptiFine) {
        }
        bmj tm = (bmj) tmO;
        set(mc, ave.class, "R", tm);
        set(mc, ave.class, "ay", resO);
        set(mc, ave.class, "ab", riO);
        // authlib нет в пути сборки src-mc — GameProfile и конструкторы с ним через рефлексию
        Class<?> gpc = Class.forName("com.mojang.authlib.GameProfile");
        Object gp = gpc.getConstructor(java.util.UUID.class, String.class).newInstance(uuid(slim, 1), "GunTest");
        bcy nh = (bcy) bcy.class.getConstructor(ave.class, axu.class, ek.class, gpc).newInstance(mc, null, null, gp);
        world = new bdb(nh, new adp(0L, adp.a.b, false, false, adr.b), 0, oj.b, new nt()) {
            public void a(double x, double y, double z, String n, float v, float p, boolean far) {} // звука тут нет
        };
        mc.f = world;
        self = new bew(mc, world, nh, null);
        mc.h = self;
        other = (bex) bex.class.getConstructor(adm.class, gpc).newInstance(world, gpc.getConstructor(java.util.UUID.class, String.class).newInstance(uuid(!slim, 100), "Other"));
        for (wn p : new wn[] {self, other}) {
            p.bi.a[0] = new zx(zw.b(mc189.loader.Guns.GUN), 1, 30);
            p.bi.c = 0;
            p.b(0, 64, 0);
            p.H().b(10, Byte.valueOf((byte) 127)); // все части скина («одежда» рук и т.п.)
        }
        rm = new biu(tm, (bjh) riO);
        set(mc, ave.class, "aa", rm);
        return "своя модель " + self.l() + " (" + rm.a((pk) self).getClass().getName() + "), чужой " + other.l()
                + ", в руке " + (Mc189Gun.isGun(self.bA()) && Mc189Gun.isGun(other.bA()));
    }

    /**
     * Проверка раскраски «Хамелеона» (VerifyGun): свой игрок с текстурой-разметкой ids (цвет пикселя = его номер на
     * развёртке), без света, как в игре — через RenderManager. Возвращает номер под точкой (−1 — не игрок) на сетке
     * step пикселей (нижняя строка картинки — последняя, как экран).
     */
    public static int[] paintFrame(Object tmO, Object frO, java.awt.image.BufferedImage ids, int W, int H, float camYaw, float camPitch, float body, float headPitch, int step) throws Exception {
        ave mc = ave.A();
        self.bi.a[0] = null;
        self.y = self.A = self.aI = self.aJ = body;
        self.aK = self.aL = body + 20;
        self.z = self.B = headPitch;
        ((bmj) tmO).a(self.i(), (bmk) new blz(ids));
        GL11.glViewport(0, 0, W, H);
        GL11.glClearColor(0, 0, 0, 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        double f = 1 / Math.tan(Math.toRadians(70) / 2), n = 0.02, ym = n / f, asp = W / (double) H;
        GL11.glFrustum(-ym * asp, ym * asp, -ym, ym, n, 100);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        GL11.glTranslatef(0, 0, -1.2f);
        GL11.glRotatef(camPitch, 1, 0, 0);
        GL11.glRotatef(camYaw + 180, 0, 1, 0);
        GL11.glTranslatef(0, -0.31f, 0);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glColor4f(1, 1, 1, 1);
        rm.a(world, (avn) frO, self, null, mc.t, 1f);
        rm.a((pk) self, 0, 0, 0, 0f, 1f);
        java.nio.ByteBuffer b = org.lwjgl.BufferUtils.createByteBuffer(W * H * 4);
        GL11.glReadPixels(0, 0, W, H, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, b);
        int cw = W / step, ch = H / step;
        int[] out = new int[cw * ch];
        for (int y = 0; y < ch; y++)
            for (int x = 0; x < cw; x++) {
                int i = ((H - 1 - y * step) * W + x * step) * 4;
                out[y * cw + x] = (b.get(i + 2) & 255) != 128 ? -1 : (b.get(i + 1) & 255) / 4 * 64 + (b.get(i) & 255) / 4;
            }
        return out;
    }

    static void tick(double x, double y, double z, Runnable pump) {
        self.p = self.s;
        self.q = self.t;
        self.r = self.u;
        self.d(x, y, z);
        pump.run();
    }

    /** Лабиринт из блоков разной формы: ходит как попало, встаёт в позы, прижимается — тело ни разу не в блоке. */
    static String fuzz(Runnable pump, java.util.function.IntConsumer pose) throws Exception {
        java.util.Random r = new java.util.Random(11);
        int bad = 0, steps = 0;
        String first = "";
        for (int cx = 94; cx <= 95; cx++) for (int cz = -1; cz <= 0; cz++) world.b(cx, cz, true);
        afh[] kinds = {afi.b, afi.b, afi.b, afh.b("fence"), afh.b("glass_pane"), afh.b("stone_slab"), afh.b("oak_stairs"), afh.b("cobblestone_wall")};
        for (int map = 0; map < 30; map++) {
            for (int x = 1505; x < 1519; x++) for (int z = -7; z < 7; z++) {
                world.a(new cj(x, 63, z), afi.b.Q(), 2);
                boolean edge = x == 1505 || x == 1518 || z == -7 || z == 6, full = r.nextInt(100) < 28;
                afh k = kinds[r.nextInt(kinds.length)];
                for (int y = 64; y < 68; y++) world.a(new cj(x, y, z), edge || full ? (edge ? afi.b : k).Q() : afi.a.Q(), 2);
            }
            for (int go = 0; go < 25; go++) {
                pose.accept(0);
                self.b.a = self.b.b = 0;
                boolean free = false;
                for (int k = 0; k < 60 && !free; k++) {
                    self.b(1506 + r.nextDouble() * 12, 64, -6 + r.nextDouble() * 12);
                    pump.run();
                    free = world.a((pk) self, ((pk) self).aR()).isEmpty();
                }
                if (!free) continue;
                self.C = true;
                StringBuilder log = new StringBuilder();
                boolean out = false;
                for (int op = 0; op < 25 && !out; op++) {
                    int what = r.nextInt(4), ps = r.nextInt(5);
                    if (what == 0) {
                        pose.accept(ps + 10 * r.nextInt(10));
                        log.append(" поза" + ps);
                        pump.run();
                    }
                    double ang = r.nextDouble() * 7, sp = r.nextDouble() * 0.13, dx = Math.cos(ang) * sp, dz = Math.sin(ang) * sp;
                    self.b.b = what == 1 || what == 2 ? 1 : 0;
                    log.append(self.b.b == 0 ? " стоит" : " идёт");
                    for (int k = 0, m = 1 + r.nextInt(12); k < m && !out; k++) {
                        for (int f = r.nextInt(3); f > 0; f--) pump.run();
                        tick(self.b.b == 0 ? 0 : dx, -0.0784, self.b.b == 0 ? 0 : dz, pump);
                        steps++;
                        java.util.List<aug> in = world.a((pk) self, ((pk) self).aR());
                        if (!in.isEmpty()) {
                            out = true;
                            bad++;
                            if (first.isEmpty()) first = log + " | тело " + ((pk) self).aR() + " место " + self.s + " " + self.u + " в " + in;
                        }
                    }
                }
            }
        }
        for (int x = 1505; x < 1519; x++) for (int z = -7; z < 7; z++) for (int y = 64; y < 68; y++) world.a(new cj(x, y, z), afi.a.Q(), 2);
        self.b.a = self.b.b = 0;
        return bad + " из " + steps + first;
    }

    /** Проверка движения «Хамелеона»: пол, стена x ≥ 1481 (высотой 6); ответ кончается «верно», если всё так. */
    public static String moves(Runnable pump, java.util.function.IntConsumer pose) throws Exception {
        for (int cx = 92; cx <= 93; cx++) for (int cz = -1; cz <= 0; cz++) world.b(cx, cz, true);
        for (int x = 1476; x <= 1483; x++)
            for (int z = -5; z <= 5; z++) {
                world.a(new cj(x, 63, z), afi.b.Q(), 2);
                if (x >= 1481) for (int y = 64; y < 70; y++) world.a(new cj(x, y, z), afi.b.Q(), 2);
            }
        set(ave.A(), ave.class, "ad", self); // вид от игрока
        self.b = new beu();
        java.util.Random rnd = new java.util.Random(5);
        int through = 0, magnet = 0, n = 400;
        for (int i = 0; i < n; i++) {
            pose.accept(0);
            self.b(1479.3 + rnd.nextDouble(), 64, rnd.nextDouble() * 6 - 3);
            self.C = true;
            pump.run();
            pose.accept(1 + rnd.nextInt(4) + 10 * rnd.nextInt(10));
            for (int k = 0; k < 4; k++) tick(0, -0.0784, 0, pump);
            for (int round = 0; round < 3; round++) {
                self.b.b = 1; // идёт в стену
                for (int k = 0; k < 14; k++) tick(0.03 + rnd.nextDouble() * 0.1, -0.0784, (rnd.nextDouble() - 0.5) * 0.1, pump);
                if (round == 1) pose.accept(1 + rnd.nextInt(4));
                self.b.b = 0;
                for (int k = 0; k < 3; k++) tick(0, -0.0784, 0, pump);
            }
            double gap = 1481 - ((pk) self).aR().d;
            if (gap < -1e-6) through++;
            if (gap > 0.0005 && gap < 0.002) magnet++;
        }
        String mess = fuzz(pump, pose);
        // прилипание: падает вдоль стены и давит в неё — повис; Shift — слез
        pose.accept(0);
        self.b(1480.5, 67, 0.5);
        self.C = false;
        pump.run();
        self.b.b = 1;
        for (int k = 0; k < 8; k++) tick(0.2, -0.08, 0, pump);
        double y0 = self.t;
        for (int k = 0; k < 20; k++) tick(0.2, -0.3, 0, pump);
        boolean stick = y0 > 66 && self.t == y0;
        self.b.d = true;
        tick(0, -0.3, 0, pump);
        self.b.d = false;
        tick(0, -0.3, 0, pump);
        boolean off = self.t < y0 - 0.5;
        // двойной прыжок: в воздухе раз, второй раз — нет, после земли — снова
        self.b.b = 0;
        self.b(1478, 67, 0.5);
        self.C = false;
        self.w = -0.3;
        self.b.c = true;
        tick(0, -0.3, 0, pump);
        boolean jump = self.w > 0.4;
        self.w = -0.3;
        self.b.c = false;
        tick(0, -0.1, 0, pump);
        self.b.c = true;
        tick(0, -0.1, 0, pump);
        jump &= self.w < 0;
        self.b.c = false;
        for (int k = 0; k < 60; k++) tick(0, -0.2, 0, pump);
        jump &= self.C;
        tick(0, 0.3, 0, pump);
        self.b.c = true;
        tick(0, 0.1, 0, pump);
        jump &= self.w > 0.4;
        self.b.c = false;
        self.b(0, 64, 0);
        boolean ok = through == 0 && magnet > n * 0.9 && stick && off && jump;
        return "сквозь стену " + through + " из " + n + ", вплотную " + magnet + ", прилип " + stick + ", слез " + off + ", прыжок " + jump + ", лабиринт: " + mess + (ok && mess.startsWith("0 ") ? " — верно" : " — НЕВЕРНО");
    }

    /** Для проверки: свой игрок. */
    public static Object self() {
        return self;
    }

    /**
     * Кадр W×H (в текущем GL-контексте, область x0): камера на расстоянии 3.4 блока под углом camYaw вокруг игрока
     * (0 — спереди, 180 — сзади, 90 — сбоку), смотрит на грудь; рисуется свой (other=false) или чужой игрок.
     */
    public static void frame(Object frO, int W, int H, float camYaw, boolean otherPlayer, float headPitch) throws Exception {
        ave mc = ave.A();
        wn e = otherPlayer ? other : self;
        for (pr p : new pr[] {self, other}) {
            p.y = p.A = 0;
            p.aI = p.aJ = 0;
            p.aK = p.aL = 0;
            p.z = p.B = headPitch;
        }
        GL11.glViewport(0, 0, W, H);
        GL11.glClearColor(0.55f, 0.72f, 0.95f, 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        double f = 1 / Math.tan(Math.toRadians(45) / 2), n = 0.05, ym = n / f, asp = W / (double) H;
        GL11.glFrustum(-ym * asp, ym * asp, -ym, ym, n, 100);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        GL11.glTranslatef(0, -1.15f, -3.4f);
        GL11.glRotatef(8, 1, 0, 0);
        GL11.glRotatef(-camYaw, 0, 1, 0); // игрок смотрит на +Z; camYaw 0 — камера перед ним (как F5 спереди)
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_TEXTURE_2D); // земля
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glColor4f(0.36f, 0.55f, 0.26f, 1);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex3f(-3, 0, 3);
        GL11.glVertex3f(3, 0, 3);
        GL11.glVertex3f(3, 0, -3);
        GL11.glVertex3f(-3, 0, -3);
        GL11.glEnd();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1, 1, 1, 1);
        avc.b();
        // как RenderGlobal.renderEntities: кэш взгляда (наблюдатель — свой игрок, как в F5)
        rm.a(world, (avn) frO, self, null, mc.t, 1f);
        int pose0 = Mc189Gun.nPose, held0 = Mc189Gun.n3p;
        rm.a((pk) e, 0, 0, 0, 0f, 1f);
        avc.a();
        bbr m = ((bln) (Object) rm.a((pk) e)).g();
        double[] gp = Mc189Gun.gaps(m, 0, false);
        last = String.format(java.util.Locale.ROOT, "правая рука X %.2f Y %.2f, левая X %.2f Y %.2f (одежда правой X %.2f), поза %d, модель в руке %d, "
                + "кисти до автомата: правая %.1f px, левая %.1f px", m.h.f, m.h.g, m.i.f, m.i.g, m.b.f, Mc189Gun.nPose - pose0, Mc189Gun.n3p - held0, gp[0], gp[1]);
    }
}
