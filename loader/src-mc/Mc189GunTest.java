import mc189.loader.Guns;
import org.lwjgl.opengl.GL11;

import java.util.Map;

/**
 * Проверка оружия без окна (mc189.loader.VerifyGun): ресурсы пака tacz189 и картинки настоящей отрисовкой
 * (Mc189Gun.renderFP/render3p/drawHud/drawCrosshair/tracers) в невидимый GL-контекст. Руки и игрок — ModelPlayer
 * со скином Стива (из client.jar).
 */
public class Mc189GunTest {
    static final jy STEVE = new jy("textures/entity/steve.png");

    public static Object pack() {
        return new Mc189TaczPack();
    }

    /** есть ли файл в паке (через IResourcePack.resourceExists) */
    public static boolean has(Object pack, String path) {
        return ((Mc189TaczPack) pack).b(new jy("tacz189", path));
    }

    public static java.io.InputStream open(Object pack, String path) throws java.io.IOException {
        return ((Mc189TaczPack) pack).a(new jy("tacz189", path));
    }

    /** Через менеджер ресурсов игры (SimpleReloadableResourceManager): домены и ресурс. */
    public static String viaManager(Object rm, String path) throws Exception {
        bni m = (bni) rm;
        boolean dom = m.a().contains("tacz189");
        bnh r = m.a(new jy("tacz189", path));
        java.io.InputStream in = r.b();
        int n = 0;
        while (in.read() >= 0) n++;
        in.close();
        return (dom ? "домен tacz189 в менеджере" : "НЕТ домена") + ", " + path + " " + n + " байт";
    }

    /** клавиши в массиве настроек (avh() — тот же конструктор, что у игры) */
    public static String keys() {
        avh gs = new avh();
        int n = 0;
        for (avb k : gs.ax) if (k == Mc189Gun.keyReload || k == Mc189Gun.keyMode) n++;
        return n == 2 ? "«" + Mc189Gun.keyReload.g() + "» " + org.lwjgl.input.Keyboard.getKeyName(Mc189Gun.keyReload.i()) + ", «"
                + Mc189Gun.keyMode.g() + "» " + org.lwjgl.input.Keyboard.getKeyName(Mc189Gun.keyMode.i()) + " в настройках управления"
                : "клавиш в настройках " + n + "/2";
    }

    /**
     * 1-е лицо, панель (W×H) в текущем контексте: фон-небо и земля, модель с руками, трассер, прицел, HUD.
     * state: 0 — покой, 1 — прицел, 2 — перезарядка (40 %), 3 — выстрел (вспышка).
     */
    public static void fp(Object tmO, Object frO, int x0, int W, int H, int state) {
        bmj tm = (bmj) tmO;
        avn fr = (avn) frO;
        GL11.glViewport(x0, 0, W, H);
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(x0, 0, W, H);
        GL11.glClearColor(0.55f, 0.72f, 0.95f, 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        // земля: нижняя часть кадра
        ortho(W, H);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glColor4f(0.36f, 0.55f, 0.26f, 1);
        GL11.glVertex2f(0, H * 0.55f);
        GL11.glVertex2f(0, H);
        GL11.glVertex2f(W, H);
        GL11.glVertex2f(W, H * 0.55f);
        GL11.glEnd();
        GL11.glColor4f(1, 1, 1, 1);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
        long now = System.nanoTime();
        boolean dbg = (state & 16) != 0;
        state &= 15;
        float aim = state == 1 ? 1 : 0;
        Map<String, float[]> pose = Mc189Gun.pose(now, aim, 0, 0, 0, 0, state == 2 ? 1 : 0, state == 2 ? 0.4f : -1, 0,
                state == 3 ? now - 15_000_000L : 0);
        bbr arms = new bbr(0, false);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        GL11.glPushMatrix();
        GL11.glRotatef(10, 1, 0, 0);
        GL11.glRotatef(30, 0, 1, 0);
        avc.b();
        GL11.glPopMatrix();
        double[] eye = Mc189Gun.renderFP(tm, pose, aim, STEVE, arms, state == 2 ? 12 : 30, state == 2, state == 3, W, H);
        avc.a();
        lastEye = eye;
        if (state == 0 && !dbg) { // трассер чужой пули мимо камеры (камера в 0,0,0, взгляд −Z)
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glLoadIdentity();
            double f = 1 / Math.tan(Math.toRadians(70) / 2), n = 0.05, ym = n / f, asp = W / (double) H;
            GL11.glFrustum(-ym * asp, ym * asp, -ym, ym, n, 200);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glLoadIdentity();
            Mc189Gun.tracers(0, 0, 0, tracerAt);
        }
        if (dbg) return;
        // интерфейс (масштаб 2)
        int gw = W / 2, gh = H / 2;
        ortho(gw, gh);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1, 1, 1, 1);
        Mc189Gun.drawCrosshair(tm, gw, gh, aim);
        Mc189Gun.drawHud(tm, fr, gw, gh, state == 2 ? 12 : state == 3 ? 29 : 30, state == 1 ? -1 : 120, state == 1 ? 1 : 0,
                state == 2 ? 0.4f : -1, 1e9f, state == 3 ? 0.05f : 1e9f, state == 3, false);
        GL11.glColor4f(1, 1, 1, 1);
    }

    /** сборка 1-го лица со стороны (отладка поз рук): yaw — поворот вокруг вертикали, dist — отъезд, state как у fp */
    public static void rig(Object tmO, int W, int H, float yaw, int state) {
        double[] v = mc189.loader.GunModel.trans(0, 0, -2.4);
        v = mc189.loader.GunModel.mul(v, mc189.loader.GunModel.rot(1, yaw));
        v = mc189.loader.GunModel.mul(v, mc189.loader.GunModel.rot(2, 180)); // модель у fp уже под Rz(180) — для вида снаружи вернуть «верх»
        v = mc189.loader.GunModel.mul(v, mc189.loader.GunModel.trans(0, 0.7, -0.6));
        Mc189Gun.debugView = v;
        try {
            fp(tmO, null, 0, W, H, state | 16);
        } finally {
            Mc189Gun.debugView = null;
        }
    }

    /** время, на которое рисовать трассер (ставит проверка после поддельного BULLET) */
    public static long tracerAt;
    public static double[] lastEye;

    static void ortho(int w, int h) {
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        GL11.glOrtho(0, w, h, 0, -1000, 1000);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
    }

    /** 3-е лицо: Стив с АК (поза rifle), вид под углом yaw, панель W×H. */
    public static void tp(Object tmO, int x0, int W, int H, float yaw, boolean flash) {
        bmj tm = (bmj) tmO;
        GL11.glViewport(x0, 0, W, H);
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        GL11.glScissor(x0, 0, W, H);
        GL11.glClearColor(0.55f, 0.72f, 0.95f, 1);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glLoadIdentity();
        double f = 1 / Math.tan(Math.toRadians(40) / 2), n = 0.05, ym = n / f, asp = W / (double) H;
        GL11.glFrustum(-ym * asp, ym * asp, -ym, ym, n, 100);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glLoadIdentity();
        GL11.glTranslatef(0, -1.0f, -4.2f);
        GL11.glRotatef(12, 1, 0, 0);
        GL11.glRotatef(yaw, 0, 1, 0);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.1f);
        GL11.glEnable(GL11.GL_CULL_FACE);
        // земля
        GL11.glDisable(GL11.GL_TEXTURE_2D);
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
        GL11.glEnable(0x803A); // GL_RESCALE_NORMAL
        // как RendererLivingEntity: лицом к +Z мира, scale(−1,−1,1), модель от 1.5 блока
        GL11.glPushMatrix();
        GL11.glRotatef(180, 0, 1, 0);
        GL11.glScalef(-1, -1, 1);
        GL11.glTranslatef(0, -1.5f, 0);
        bbr m = new bbr(0, false);
        m.e.f = (float) Math.toRadians(-5);
        Mc189Gun.poseArms(m, flash ? 0.08f : 0, false);
        bbj.a(m.h, m.b);
        bbj.a(m.i, m.a);
        tm.a(STEVE);
        float s = 0.0625f;
        for (bct p : new bct[] {m.e, m.f, m.g, m.h, m.i, m.j, m.k, m.a, m.b, m.c, m.d, m.v}) p.a(s);
        GL11.glPushMatrix();
        m.a(s);
        GL11.glTranslatef(-0.0625f, 0.4375f, 0.0625f);
        Mc189Gun.render3p(tm, flash);
        GL11.glPopMatrix();
        GL11.glPopMatrix();
        avc.a();
    }
}
