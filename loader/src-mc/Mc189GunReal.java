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
        world = new bdb(nh, new adp(0L, adp.a.b, false, false, adr.b), 0, oj.b, new nt());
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
