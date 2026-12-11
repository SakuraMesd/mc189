import mc189.loader.GunModel;
import mc189.loader.Guns;
import mc189.loader.Offhand;
import mc189.loader.Ships;
import mc189.loader.gun.Anim;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Оружие TACZ в руке (docs/TACZ-CLIENT.md), сторона игры: отрисовка 1-го/3-го лица, ввод, HUD, прицел, трассеры.
 * Состояние и протокол — mc189.loader.Guns, модель — mc189.loader.GunModel. Вставки (mc189.loader.HookTransformer.patchGuns):
 *   bfn.a(F)V renderItemInFirstPerson      — «if (firstPerson(pt)) return;» — своя модель с руками вместо ванильной
 *   bfk.a(FZ)F getFOVModifier             — перед return: fov(значение, useFOVSetting) — меньше FOV при прицеливании
 *   bfk.f(F)V orientCamera                — в начало camera(pt): поворот камеры по кости camera анимации
 *   bfk.a(FJ)V updateCameraAndRender      — в начало frame(pt): плавный прицел, отдача камеры
 *   pk.c(FF)V setAngles                   — sens(this, dx/dy): ниже чувствительность при прицеливании
 *   ave.aw()V/ax()V/b(Z)V                 — ЛКМ огонь, ПКМ съедается, ломание блока подавлено
 *   bew.t_()V onUpdate                    — tick(): отпускание ЛКМ, прицел, R/B, HELLO после смены мира, взятие в руку
 *   bfr.a(pk,bia,F)V renderEntities       — в конце world(pt): трассеры
 *   bbj.a(FFFFFFpk)V setRotationAngles    — перед return pose(this, entity): поза «rifle» обеими руками
 *   bky.a(pr,FFFFFFF)V LayerHeldItem      — «if (held3p(renderer, entity)) return;» — модель в правой руке
 *   avo.b()Z showCrosshair                — свой прицел TACZ (при прицеливании скрыт), ванильный скрыт
 *   avo.a(F)V renderGameOverlay           — перед return hud(pt): патроны, режим, перезарядка, хит-маркер
 *   avh.<init> keyBindings                — + «Перезарядка» (R) и «Режим огня» (B) в настройках управления
 * Имена 1.8.9: ave.A() getMinecraft, .h thePlayer, .f theWorld, .t gameSettings, .m currentScreen, .k fontRenderer,
 * .d/.e displayWidth/Height, .P() textureManager, .W() soundHandler, .af() renderManager, .ac() renderViewEntity;
 * avh.ai attack, .ag useItem, .aB thirdPersonView; avb.d() isKeyDown, .f() isPressed; pk.s/t/u pos, P/Q/R lastTickPos,
 * y/z yaw/pitch, A/B prevYaw/prevPitch, F() id, C onGround, av() sneaking, aw() sprinting, aS() eyeHeight;
 * pr.bA() heldItem; wn.bi inventory (wm.a main, .c slot), wn.bA capabilities (wl.d creative); zx.b() item, .b size,
 * .i() damage; bew.i/g renderArmPitch, .h/f renderArmYaw; bbj.e head, .h/.i right/left arm, .n sneak; bct.f/g/h angles;
 * bbr.a()/b() renderRight/LeftArm; bln.g() model; bfl E/F push/pop, b(FFFF) rotate, b(FFF) translate, a(FFF) scale,
 * B/C rescaleNormal on/off, i(I) bindTexture; avc.b/a standard item lighting on/off; bqs.a(bqs.r,u,v) lightmap.
 */
public class Mc189Gun {
    static final jy TEX = new jy("tacz189", "textures/gun/ak47.png");
    static final jy HUD = new jy("tacz189", "textures/hud/ak47.png");
    static final jy CROSS = new jy("tacz189", "textures/crosshair/normal/cross_1.png");
    static final jy HIT = new jy("tacz189", "textures/crosshair/hit/hit_marker.png");

    /** модель в руке (TACZ ak47_display.json): FOV рук 60, при прицеливании 45; увеличение прицела 1.33; 3-е лицо ×0.6 */
    static final float MODEL_FOV = 60, ZOOM_MODEL_FOV = 45, IRON_ZOOM = 1.33f, SCALE_3P = 0.6f;
    /** отдача камеры: вверх, вбок (градусы), доля возврата */
    static final float RECOIL_UP = 0.9f, RECOIL_SIDE = 0.3f, RECOIL_BACK = 0.8f;
    /** кости, которых у АК по умолчанию нет (обвесы TACZ): не рисуются */
    static final String[] HIDDEN = {"mag_extended_1", "mag_extended_2", "mag_extended_3", "ar_stock_adapter", "mount",
            "oem_stock_light", "oem_stock_tactical"};

    public static avb keyReload, keyMode, keyOffhand;
    public static boolean aiming, firing;
    /** плавный прицел 0..1 */
    public static float aimP;
    static long drawNs, lastFrameNs, startNs = System.nanoTime();
    static float walkW, runW, walkT;
    static Object lastWorld;
    static int lastSlot = -1;
    static boolean wasGun;
    /** поворот камеры по кости camera (градусы x,y,z) — с прошлого кадра */
    static float[] camRot;
    static float lastWorldFov = 70;
    static boolean failed;
    static int errors;
    /** счётчики (проверка): кадров 1-го лица, слоя 3-го лица, поз, HUD, прицела, трассеров */
    public static int nFp, n3p, nPose, nHud, nCross, nTracers;

    static void err(String where, Throwable t) {
        if (errors++ < 5) {
            System.err.println("[guns] " + where + ": " + t);
            t.printStackTrace();
        }
        if (errors > 50) failed = true;
    }

    public static boolean isGun(zx s) {
        return s != null && s.b() != null && zw.b(s.b()) == Guns.GUN;
    }

    public static boolean holding() {
        ave mc = ave.A();
        return mc != null && mc.h != null && isGun(mc.h.bA());
    }

    // ---------- клавиши ----------

    /** avh.<init>: перед записью keyBindings — свои клавиши в конец массива (один раз). */
    public static avb[] keys(avb[] a) {
        try {
            if (keyReload == null) {
                keyReload = new avb("Перезарядка (оружие)", Keyboard.KEY_R, "key.categories.gameplay");
                keyMode = new avb("Режим огня (оружие)", Keyboard.KEY_B, "key.categories.gameplay");
                keyOffhand = new avb("Обмен предмета с другой рукой", Keyboard.KEY_F, "key.categories.gameplay");
            }
            for (avb k : a) if (k == keyReload) return a;
            avb[] r = java.util.Arrays.copyOf(a, a.length + 3);
            r[a.length] = keyReload;
            r[a.length + 1] = keyMode;
            r[a.length + 2] = keyOffhand;
            return r;
        } catch (Throwable t) {
            err("клавиши", t);
            return a;
        }
    }

    // ---------- ввод ----------

    /** Minecraft.clickMouse: с оружием — огонь, удар не идёт. */
    public static boolean leftClick() {
        if (Ships.isPiloting()) return false; // в корабле ЛКМ — бур корабля (mc189.loader.Ships)
        if (!holding()) return false;
        if (ave.A().m != null) return true;
        if (!firing) {
            Guns.send(Guns.FIRE);
            firing = true;
        }
        return true;
    }

    /** Minecraft.rightClickMouse: с оружием съедается (прицел — по зажатию в tick, use-пакет не идёт). */
    public static boolean rightClick() {
        return holding();
    }

    /** Minecraft.sendClickBlockToController: с оружием блок не ломается. */
    public static boolean blockClick(boolean held) {
        if (Ships.isPiloting()) return held; // решает Ships.blockClick (в корабле — false)
        return held && !holding();
    }

    /** EntityPlayerSP.onUpdate (начало): клавиши и состояние, раз в тик. */
    public static void tick() {
        try {
            ave mc = ave.A();
            bew p = mc.h;
            if (p == null) return;
            Guns.myEid = p.F();
            if (mc.f != lastWorld) { // новый мир: перезаход, смерть, смена измерения
                if (lastWorld != null && Guns.connected) Guns.send(Guns.HELLO);
                lastWorld = mc.f;
                firing = aiming = false;
                synchronized (Guns.bullets) {
                    Guns.bullets.clear();
                }
            }
            zx held = p.bA();
            boolean gun = isGun(held);
            int slot = p.bi.c;
            if (gun && (!wasGun || slot != lastSlot)) drawNs = System.nanoTime();
            boolean free = mc.m == null;
            if (firing && (!gun || !free || !mc.t.ai.d())) {
                Guns.send(Guns.FIRE_UP);
                firing = false;
            }
            boolean wantAim = gun && free && mc.t.ag.d() && Guns.reload == 0;
            if (wantAim != aiming) {
                Guns.send(wantAim ? Guns.AIM_ON : Guns.AIM_OFF);
                aiming = wantAim;
            }
            if (keyReload != null) {
                while (keyReload.f()) if (gun && free) Guns.send(Guns.RELOAD);
                while (keyMode.f()) if (gun && free) Guns.send(Guns.MODE);
                while (keyOffhand.f()) if (free) Offhand.swap();
            }
            wasGun = gun;
            lastSlot = slot;
        } catch (Throwable t) {
            err("тик", t);
        }
    }

    /** Entity.setAngles(dx, dy): при прицеливании мышь медленнее. */
    public static float sens(pk e, float v) {
        if (aimP <= 0) return v;
        ave mc = ave.A();
        return mc != null && e == mc.h ? v * (1 - 0.3f * aimP) : v;
    }

    /** EntityRenderer.getFOVModifier: при прицеливании — FOV / 1.33 (плавно). */
    public static float fov(float v, boolean setting) {
        if (setting) {
            if (aimP > 0 && holding()) v /= 1 + (IRON_ZOOM - 1) * ease(aimP);
            lastWorldFov = v;
        }
        return v;
    }

    static float ease(float t) {
        return t * t * (3 - 2 * t);
    }

    // ---------- кадр: прицел, отдача ----------

    static final List<double[]> kicks = new ArrayList<double[]>();
    static double appliedP, appliedY, bakedP, bakedY;
    static long lastShotSeen;
    static final Random rnd = new Random();

    /** EntityRenderer.updateCameraAndRender (начало кадра). */
    public static void frame(float pt) {
        try {
            long now = System.nanoTime();
            float dt = lastFrameNs == 0 ? 0.016f : Math.min(0.1f, (now - lastFrameNs) / 1e9f);
            lastFrameNs = now;
            ave mc = ave.A();
            bew p = mc.h;
            boolean gun = p != null && isGun(p.bA());
            aimP = Math.max(0, Math.min(1, aimP + (aiming && gun ? dt : -dt) / 0.2f));
            if (!gun) aimP = 0;
            if (p == null) return;
            // ходьба/бег — для анимаций
            double sp = Math.sqrt((p.s - p.P) * (p.s - p.P) + (p.u - p.R) * (p.u - p.R));
            boolean moving = sp > 0.03 && p.C, sprint = moving && p.aw();
            walkW += ((moving && !sprint ? 1 : 0) - walkW) * Math.min(1, dt * 8);
            runW += ((sprint && !aiming ? 1 : 0) - runW) * Math.min(1, dt * 8);
            walkT += dt * (float) Math.min(1.6, Math.max(0.6, sp / 0.21));
            // отдача: свой выстрел — рывок вверх и вбок, затем плавный возврат
            long shot = Guns.shotNs;
            if (shot != 0 && shot != lastShotSeen) {
                lastShotSeen = shot;
                if (gun) kicks.add(new double[] {shot, rnd.nextFloat() * 2 - 1, aimP > 0.5f ? 0.7 : 1});
            }
            double up = bakedP, side = bakedY;
            for (int i = kicks.size() - 1; i >= 0; i--) {
                double[] k = kicks.get(i);
                double t = (now - (long) k[0]) / 1e9;
                double f = kick(t) * k[2];
                if (t > 0.5) {
                    bakedP += RECOIL_UP * f;
                    bakedY += RECOIL_SIDE * k[1] * f;
                    kicks.remove(i);
                }
                up += RECOIL_UP * f;
                side += RECOIL_SIDE * k[1] * f;
            }
            double dp = up - appliedP, dy = side - appliedY;
            appliedP = up;
            appliedY = side;
            if (dp != 0 || dy != 0) {
                p.z = (float) Math.max(-90, Math.min(90, p.z - dp));
                p.B = (float) Math.max(-90, Math.min(90, p.B - dp));
                p.y += (float) dy;
                p.A += (float) dy;
            }
        } catch (Throwable t) {
            err("кадр", t);
        }
    }

    /** кривая отдачи (доля рывка): 45 мс вверх, потом возврат RECOIL_BACK за 0.35 с */
    static double kick(double t) {
        if (t <= 0) return 0;
        double a = Math.min(1, t / 0.045);
        a = a * a * (3 - 2 * a);
        double b = Math.max(0, Math.min(1, (t - 0.06) / 0.35));
        b = b * b * (3 - 2 * b);
        return a - RECOIL_BACK * b;
    }

    /** EntityRenderer.orientCamera (начало): поворот камеры по кости camera анимации (как TACZ). */
    public static void camera(float pt) {
        float[] c = camRot;
        if (c == null || !holding() || ave.A().t.aB != 0) return;
        if (c[2] != 0) GL11.glRotatef(c[2], 0, 0, 1);
        if (c[0] != 0) GL11.glRotatef(c[0], 1, 0, 0);
        if (c[1] != 0) GL11.glRotatef(c[1], 0, 1, 0);
    }

    // ---------- анимации ----------

    static Map<String, float[]> pose(long now, float aim, float walk, float run, float wt, int mode, int reload, float reloadP,
                                     long drawAt, long shotAt) {
        Map<String, Anim> A = Guns.anims;
        Map<String, float[]> pose = new HashMap<String, float[]>();
        Anim st = A.get("static_idle");
        if (st != null) st.sample(0, pose);
        Anim md = A.get(mode == 1 ? "static_semi" : "static_auto");
        if (md != null) md.sample(0, pose);
        Set<String> fixed = new HashSet<String>(pose.keySet()); // руки, предохранитель, constraint — «рабочая» поза
        float t = (now - startNs) / 1e9f;
        Anim idle = A.get("idle");
        if (idle != null && idle.length > 0) add(pose, idle, t % idle.length, 1 - aim * 0.7f, null);
        if (walk > 0.01f) {
            add(pose, A.get("walk_forward"), wt, walk * (1 - aim), null);
            add(pose, A.get("walk_aiming"), wt, walk * aim, null);
        }
        if (run > 0.01f) add(pose, A.get("run"), t, run, null);
        Anim main = null;
        float mt = 0;
        if (reload != 0) {
            main = A.get(reload == 2 ? "reload_empty" : "reload_tactical");
            if (main != null) mt = Math.max(0, reloadP) * main.length;
        } else if (drawAt != 0) {
            Anim d = A.get("draw");
            float dt = (now - drawAt) / 1e9f;
            if (d != null && dt < d.length) {
                main = d;
                mt = dt;
            }
        }
        if (main != null) add(pose, main, mt, 1, fixed);
        if (shotAt != 0) {
            Anim s = A.get("shoot");
            float dt = (now - shotAt) / 1e9f;
            if (s != null && dt < s.length) add(pose, s, dt, 1 - aim * 0.5f, null);
        }
        return pose;
    }

    /** добавить анимацию с весом; replace — кости, которые она задаёт целиком (поза рук основной дорожки, как TACZ) */
    static void add(Map<String, float[]> pose, Anim a, float t, float w, Set<String> replace) {
        if (a == null || w <= 0) return;
        Map<String, float[]> tmp = new HashMap<String, float[]>();
        a.sample(t, tmp);
        for (Map.Entry<String, float[]> e : tmp.entrySet()) {
            float[] v = e.getValue(), o = pose.get(e.getKey());
            if (o == null || (replace != null && replace.contains(e.getKey()))) {
                o = new float[] {0, 0, 0, 0, 0, 0, 1, 1, 1};
                pose.put(e.getKey(), o);
            }
            for (int i = 0; i < 6; i++) o[i] += v[i] * w;
            for (int i = 6; i < 9; i++) o[i] *= 1 + (v[i] - 1) * w;
        }
    }

    /** покачивание при повороте (TACZ onRenderHand): сдвиг и поворот корня модели */
    static void sway(Map<String, float[]> pose, float dPitch, float dYaw) {
        float xr = (float) Math.tanh(dPitch / 25) * 25, yr = (float) Math.tanh(dYaw / 25) * 25;
        float[] r = pose.get("root");
        if (r == null) pose.put("root", r = new float[] {0, 0, 0, 0, 0, 0, 1, 1, 1});
        r[3] += yr * 0.1f / 3;
        r[4] += xr * 0.1f / 3;
        r[0] += xr * 0.05f;
        r[1] += yr * 0.05f;
    }

    // ---------- 1-е лицо ----------

    static double[] idleInv, aimInv;
    /** проверка: свой вид на всю сборку 1-го лица вместо idle/iron_view (Mc189GunTest) */
    public static double[] debugView;

    /** ItemRenderer.renderItemInFirstPerson: true — нарисовали своё (АК с руками), ванильное не рисуется. */
    public static boolean firstPerson(float pt) {
        if (failed) return false;
        ave mc = ave.A();
        bew p = mc.h;
        if (p == null || !isGun(p.bA()) || !Guns.load()) return false;
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            float pitch = p.B + (p.z - p.B) * pt, yaw = p.A + (p.y - p.A) * pt;
            bfl.E();
            bfl.b(pitch, 1, 0, 0);
            bfl.b(yaw, 0, 1, 0);
            avc.b();
            bfl.F();
            int light = mc.f.b(new cj(p.s, p.t + p.aS(), p.u), 0);
            bqs.a(bqs.r, (float) (light & 65535), (float) (light >> 16));
            float armP = p.i + (p.g - p.i) * pt, armY = p.h + (p.f - p.h) * pt;
            long now = System.nanoTime();
            float rp = Guns.reloadProgress();
            Map<String, float[]> pose = pose(now, aimP, walkW, runW, walkT, Guns.mode, Guns.reload, rp, drawNs, Guns.shotNs);
            sway(pose, pitch - armP, yaw - armY);
            camRot = pose.get("camera");
            bbr arms = null;
            try {
                Object r = mc.af().a((pk) p);
                if (r instanceof bln) {
                    arms = ((bln) r).g();
                    arms.p = 0;
                    arms.n = false;
                    arms.a(0, 0, 0, 0, 0, 0.0625f, p);
                }
            } catch (Throwable t) {
                err("руки", t);
            }
            boolean flash = Guns.shotNs != 0 && now - Guns.shotNs < 55_000_000L;
            double[] eye = renderFP(mc.P(), pose, aimP, p.i(), arms, p.bA().i(), Guns.reload != 0, flash, mc.d, mc.e);
            if (eye != null) Guns.muzzle = toWorld(eye, p, pt, pitch, yaw, mc.d / (float) Math.max(1, mc.e));
            nFp++;
        } catch (Throwable t) {
            err("1-е лицо", t);
        } finally {
            avc.a();
            bfl.i(prevTex);
        }
        return true;
    }

    /**
     * Модель в руках от 1-го лица (как TACZ FirstPersonRenderGunEvent): своя проекция (FOV рук 60 → 45),
     * T(0,1.5,0)·Rz(180)·[T(0,1.5,0)·lerp(idle_view⁻¹, iron_view⁻¹)·T(0,−1.5,0)]·модель. Руки игрока — в костях
     * lefthand_pos/righthand_pos (ванильная рука, повёрнутая на 180° по Z, ровно на месте заглушки модели).
     * Возвращает точку дула в пространстве глаза (для трассеров) — x, y, z и f проекции рук.
     */
    static double[] renderFP(bmj tm, Map<String, float[]> pose, float aim, final jy skin, final bbr arms, int ammo, boolean reloading,
                             final boolean flash, int w, int h) {
        final GunModel m = Guns.model;
        if (idleInv == null) {
            idleInv = m.viewInverse("idle_view");
            aimInv = m.byName.containsKey("iron_view") ? m.viewInverse("iron_view") : idleInv;
        }
        setHidden(m, ammo, reloading);
        float a = ease(aim);
        float fov = MODEL_FOV + (ZOOM_MODEL_FOV - MODEL_FOV) * a;
        double f = 1 / Math.tan(Math.toRadians(fov) / 2);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        double near = 0.05, ymax = near / f, asp = w / (double) Math.max(1, h);
        GL11.glFrustum(-ymax * asp, ymax * asp, -ymax, ymax, near, 100);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        final double[][] muzzle = new double[1][];
        final bmj tex = tm;
        bfl.E();
        try {
            bfl.B();
            bfl.c(1, 1, 1, 1);
            GL11.glTranslatef(0, 1.5f, 0);
            GL11.glRotatef(180, 0, 0, 1);
            GL11.glTranslatef(0, 1.5f, 0);
            GunModel.glMult(debugView != null ? debugView : GunModel.lerp(idleInv, aimInv, a));
            GL11.glTranslatef(0, -1.5f, 0);
            tex.a(TEX);
            m.render(pose, new GunModel.Hook() {
                public boolean at(GunModel.Node n) {
                    String b = n.name;
                    if (b.equals("righthand_pos") || b.equals("lefthand_pos")) {
                        if (arms != null && skin != null) arm(tex, skin, arms, b.startsWith("right"));
                        return true;
                    }
                    if (b.equals("muzzle_pos")) muzzle[0] = eyePoint();
                    if (b.equals("additional_magazine") && m.hidden.contains("additional_magazine") == false && reloadingNow) {
                        GunModel.Node mag = m.byName.get("magazine");
                        if (mag != null) {
                            GL11.glPushMatrix();
                            GL11.glTranslatef(-mag.x / 16f, -mag.y / 16f, -mag.z / 16f); // точка магазина = точка этой кости
                            m.render(mag, null, null);
                            GL11.glPopMatrix();
                        }
                    }
                    if (b.equals("muzzle_flash") && flash) flash(1.6f);
                    return false;
                }
            });
        } finally {
            bfl.C();
            bfl.F();
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
        }
        if (muzzle[0] == null) return null;
        return new double[] {muzzle[0][0], muzzle[0][1], muzzle[0][2], f};
    }

    /** перезарядка идёт — показать второй магазин (кость additional_magazine) */
    static boolean reloadingNow;

    static void setHidden(GunModel m, int ammo, boolean reloading) {
        m.hidden.clear();
        for (String s : HIDDEN) m.hidden.add(s);
        if (ammo <= 0) {
            m.hidden.add("bullet_in_barrel");
            m.hidden.add("bullet");
        }
        reloadingNow = reloading;
    }

    static final java.nio.FloatBuffer MV = org.lwjgl.BufferUtils.createFloatBuffer(16);

    /** начало текущей матрицы в пространстве глаза */
    static double[] eyePoint() {
        MV.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MV);
        return new double[] {MV.get(12), MV.get(13), MV.get(14)};
    }

    /** Рука игрока со скином в кости-заглушке (как TACZ renderFirstPersonArm): Rz(180) и ванильная рука ModelPlayer. */
    static void arm(bmj tm, jy skin, bbr m, boolean right) {
        GL11.glPushMatrix();
        try {
            GL11.glRotatef(180, 0, 0, 1);
            tm.a(skin);
            bfl.c(1, 1, 1, 1);
            bct a = right ? m.h : m.i, wear = right ? m.b : m.a;
            a.f = a.g = a.h = 0;
            wear.f = wear.g = wear.h = 0;
            if (right) m.a();
            else m.b();
        } finally {
            GL11.glPopMatrix();
            tm.a(TEX);
        }
    }

    /** Вспышка у дула (аддитивно, без света): звезда из пересечённых четырёхугольников поперёк ствола (−Z). */
    static float flashSpin;

    static void flash(float size) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_CURRENT_BIT);
        GL11.glPushMatrix();
        try {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
            GL11.glDepthMask(false);
            GL11.glShadeModel(GL11.GL_SMOOTH);
            float s = size * 0.25f;
            GL11.glRotatef(flashSpin, 0, 0, 1);
            GL11.glBegin(GL11.GL_TRIANGLES);
            for (int i = 0; i < 6; i++) { // лучи поперёк ствола
                double an = Math.PI * 2 * i / 6, an2 = an + 0.35, an3 = an - 0.35;
                float len = s * (i % 2 == 0 ? 1f : 0.6f);
                GL11.glColor4f(1f, 0.95f, 0.75f, 1f);
                GL11.glVertex3f(0, 0, 0);
                GL11.glColor4f(1f, 0.55f, 0.15f, 0f);
                GL11.glVertex3f((float) Math.cos(an2) * len * 0.35f, (float) Math.sin(an2) * len * 0.35f, -s * 0.2f);
                GL11.glVertex3f((float) Math.cos(an) * len, (float) Math.sin(an) * len, -s * 0.4f);
                GL11.glColor4f(1f, 0.95f, 0.75f, 1f);
                GL11.glVertex3f(0, 0, 0);
                GL11.glColor4f(1f, 0.55f, 0.15f, 0f);
                GL11.glVertex3f((float) Math.cos(an) * len, (float) Math.sin(an) * len, -s * 0.4f);
                GL11.glVertex3f((float) Math.cos(an3) * len * 0.35f, (float) Math.sin(an3) * len * 0.35f, -s * 0.2f);
            }
            for (int i = 0; i < 4; i++) { // язык пламени вперёд по стволу
                double an = Math.PI * i / 2 + 0.4;
                float r = s * 0.28f;
                GL11.glColor4f(1f, 0.9f, 0.6f, 0.9f);
                GL11.glVertex3f(0, 0, 0);
                GL11.glColor4f(1f, 0.5f, 0.1f, 0f);
                GL11.glVertex3f((float) Math.cos(an) * r, (float) Math.sin(an) * r, -s * 1.1f);
                GL11.glVertex3f(0, 0, -s * 2.2f);
            }
            GL11.glEnd();
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }

    /** Точка в пространстве глаза (проекция рук) → мир: та же точка на экране в проекции мира, на той же глубине. */
    static double[] toWorld(double[] e, pk p, float pt, float pitch, float yaw, float asp) {
        double depth = Math.max(0.2, -e[2]);
        double fh = e[3], fw = 1 / Math.tan(Math.toRadians(lastWorldFov) / 2);
        double nx = e[0] / depth * fh, ny = e[1] / depth * fh; // ndc*aspect для x — множитель общий, он сокращается
        double vx = nx / fw * depth, vy = ny / fw * depth, vz = depth;
        double yr = Math.toRadians(yaw), pr = Math.toRadians(pitch);
        double[] fwd = {-Math.sin(yr) * Math.cos(pr), -Math.sin(pr), Math.cos(yr) * Math.cos(pr)};
        double[] right = {-Math.cos(yr), 0, -Math.sin(yr)};
        double[] up = {right[1] * fwd[2] - right[2] * fwd[1], right[2] * fwd[0] - right[0] * fwd[2], right[0] * fwd[1] - right[1] * fwd[0]};
        double ex = p.P + (p.s - p.P) * pt, ey = p.Q + (p.t - p.Q) * pt + p.aS(), ez = p.R + (p.u - p.R) * pt;
        return new double[] {ex + right[0] * vx + up[0] * vy + fwd[0] * vz, ey + right[1] * vx + up[1] * vy + fwd[1] * vz,
                ez + right[2] * vx + up[2] * vy + fwd[2] * vz};
    }

    // ---------- 3-е лицо ----------

    /** ModelBiped.setRotationAngles (конец): с оружием обе руки вперёд по взгляду (поза TACZ «rifle»). */
    public static void pose(bbj m, pk e) {
        try {
            if (!(e instanceof wn) || !isGun(((wn) e).bA())) return;
            ave mc = ave.A();
            boolean self = mc != null && e == mc.h;
            poseArms(m, kickOf(self ? Guns.shotNs : shotOf(e.F())), self && aimP > 0.5f);
            nPose++;
        } catch (Throwable t) {
            err("поза", t);
        }
    }

    /**
     * Поза «rifle» как у TACZ: автомат лежит по направлению взгляда (поворот головы), рукоятка — у правой кисти
     * впереди-снизу правого плеча, руки наведены на точки автомата (правая — на рукоятку, левая — на цевьё), а не
     * просто «вперёд». Пространство модели: Y вниз, вперёд −Z, правая рука на x = −5 (пиксели).
     */
    public static void poseArms(bbj m, float kick, boolean aim) {
        double[][] r = rig(m.e.f - kick, m.e.g, aim);
        arm(m.h, r[1]);
        arm(m.i, r[2]);
    }

    /** точка плеча правой/левой руки ModelBiped (пиксели) и длина руки до середины кисти */
    static final double[] SHOULDER_R = {-5, 2, 0}, SHOULDER_L = {5, 2, 0};
    static final double ARM = 10;
    /** рукоятка относительно правого плеча в системе головы (пиксели): к середине груди, ниже, вперёд; при прицеливании — выше.
     *  Руки Minecraft не гнутся (10 px от плеча до кисти): так левая кисть ближе всего к цевью (не достаёт ~4.5 px). */
    static final double[] GRIP = {4.0, 1.5, -6.0}, GRIP_AIM = {4.0, 0.3, -6.3};
    /** точка под задней частью цевья АК (bedrock, пиксели) — на неё наведена левая рука */
    static final double[] HANDGUARD = {0, 7.6, -4.0};

    /**
     * {матрица автомата в пространстве модели (блоки, ×0.6, точка thirdperson_hand — в начале), направление правой
     * руки, направление левой руки}. Матрица уже включает сдвиг модели −1.5 по Y — дальше сразу GunModel.render.
     */
    static double[][] rig(float hx, float hy, boolean aim) {
        hx = Math.max(-1.3f, Math.min(1.1f, hx));
        double[] R = GunModel.mul(GunModel.rot(1, Math.toDegrees(hy)), GunModel.rot(0, Math.toDegrees(hx)));
        double[] g = GunModel.apply(R, aim ? GRIP_AIM[0] : GRIP[0], aim ? GRIP_AIM[1] : GRIP[1], aim ? GRIP_AIM[2] : GRIP[2]);
        double gl = Math.sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2]);
        double[] dr = {g[0] / gl, g[1] / gl, g[2] / gl};
        double[] hand = {SHOULDER_R[0] + dr[0] * ARM, SHOULDER_R[1] + dr[1] * ARM, SHOULDER_R[2] + dr[2] * ARM};
        GunModel gm = Guns.model;
        double tx = 0, ty = 0, tz = 0;
        GunModel.Node tp = gm == null ? null : gm.byName.get("thirdperson_hand");
        if (tp != null) { // точка bedrock (x, y, z) → в модели (x, −y, z)/16
            tx = tp.bone.pivot[0] / 16;
            ty = -tp.bone.pivot[1] / 16;
            tz = tp.bone.pivot[2] / 16;
        }
        double[] M = GunModel.trans(hand[0] / 16, hand[1] / 16, hand[2] / 16);
        M = GunModel.mul(M, R);
        double[] sc = GunModel.ident();
        sc[0] = sc[5] = sc[10] = SCALE_3P;
        M = GunModel.mul(M, sc);
        M = GunModel.mul(M, GunModel.trans(-tx, -ty, -tz));
        double[] lh = GunModel.apply(M, HANDGUARD[0] / 16, -HANDGUARD[1] / 16, HANDGUARD[2] / 16);
        double[] dl = {lh[0] * 16 - SHOULDER_L[0], lh[1] * 16 - SHOULDER_L[1], lh[2] * 16 - SHOULDER_L[2]};
        double ll = Math.sqrt(dl[0] * dl[0] + dl[1] * dl[1] + dl[2] * dl[2]);
        for (int i = 0; i < 3; i++) dl[i] /= ll;
        M = GunModel.mul(M, GunModel.trans(0, -1.5, 0));
        return new double[][] {M, dr, dl};
    }

    /**
     * Проверка: насколько кисти (по настоящим углам рук модели) не достают до автомата, пиксели: {правая до
     * thirdperson_hand, левая до цевья}.
     */
    public static double[] gaps(bbj m, float kick, boolean aim) {
        double[][] r = rig(m.e.f - kick, m.e.g, aim);
        double[] M = GunModel.mul(r[0], GunModel.trans(0, 1.5, 0));
        double[] grip = GunModel.apply(M, Guns.model.byName.get("thirdperson_hand").bone.pivot[0] / 16,
                -Guns.model.byName.get("thirdperson_hand").bone.pivot[1] / 16, Guns.model.byName.get("thirdperson_hand").bone.pivot[2] / 16);
        double[] hg = GunModel.apply(M, HANDGUARD[0] / 16, -HANDGUARD[1] / 16, HANDGUARD[2] / 16);
        return new double[] {gap(m.h, SHOULDER_R, grip), gap(m.i, SHOULDER_L, hg)};
    }

    static double gap(bct a, double[] sh, double[] p) {
        double sf = Math.sin(a.f), cf = Math.cos(a.f);
        double[] d = {sf * Math.sin(a.g), cf, sf * Math.cos(a.g)};
        double x = sh[0] + d[0] * ARM - p[0] * 16, y = sh[1] + d[1] * ARM - p[1] * 16, z = sh[2] + d[2] * ARM - p[2] * 16;
        return Math.sqrt(x * x + y * y + z * z);
    }

    /** углы руки ModelRenderer (Z·Y·X, Z = 0), чтобы рука (покой — вниз, +Y) смотрела по направлению d */
    static void arm(bct a, double[] d) {
        double f = -Math.acos(Math.max(-1, Math.min(1, d[1])));
        double s = Math.sin(f);
        a.f = (float) f;
        a.g = Math.abs(s) < 1e-6 ? 0 : (float) Math.atan2(d[0] / s, d[2] / s);
        a.h = 0;
    }

    static long shotOf(int eid) {
        Long t = Guns.shots.get(eid);
        return t == null ? 0 : t;
    }

    /** отдача рук в 3-м лице: рывок ~0.12 рад и возврат за 0.15 с */
    static float kickOf(long shot) {
        if (shot == 0) return 0;
        float t = (System.nanoTime() - shot) / 1e9f;
        if (t < 0 || t > 0.15f) return 0;
        return 0.12f * (1 - t / 0.15f);
    }

    /** LayerHeldItem: оружие — своя модель в правой руке (точка thirdperson_hand у кисти, ×0.6, ствол по руке). */
    public static boolean held3p(bjl r, pr e) {
        if (failed || e == null || !isGun(e.bA())) return false;
        if (!Guns.load()) return false;
        try {
            bbo mo = r.b();
            if (!(mo instanceof bbj)) return false;
            ave mc = ave.A();
            boolean self = e == mc.h;
            long shot = self ? Guns.shotNs : shotOf(e.F());
            bfl.E();
            try {
                if (e.av()) bfl.b(0, 0.2f, 0);
                renderHeld((bbj) mo, mc.P(), shot != 0 && System.nanoTime() - shot < 60_000_000L, kickOf(shot), self && aimP > 0.5f);
            } finally {
                bfl.F();
            }
            n3p++;
        } catch (Throwable t) {
            err("3-е лицо", t);
        }
        return true;
    }

    /** автомат в руках модели (кадр — пространство модели, как у слоёв RendererLivingEntity) */
    public static void renderHeld(bbj mo, bmj tm, final boolean flash, float kick, boolean aim) {
        GunModel m = Guns.model;
        setHidden(m, 1, false);
        double[][] r = rig(mo.e.f - kick, mo.e.g, aim);
        GL11.glPushMatrix();
        try {
            GunModel.glMult(r[0]);
            bfl.B();
            bfl.c(1, 1, 1, 1);
            tm.a(TEX);
            m.render(null, new GunModel.Hook() {
                public boolean at(GunModel.Node n) {
                    if (n.name.equals("righthand_pos") || n.name.equals("lefthand_pos")) return true;
                    if (flash && n.name.equals("muzzle_flash")) flash(1f);
                    return false;
                }
            });
        } finally {
            GL11.glPopMatrix();
        }
    }

    // ---------- трассеры ----------

    /** RenderGlobal.renderEntities (конец): трассеры пуль (после террейна, аддитивно, без света). */
    public static void world(float pt) {
        if (Guns.bullets.isEmpty()) return;
        try {
            ave mc = ave.A();
            pk v = mc.ac();
            if (v == null) return;
            double cx = v.P + (v.s - v.P) * pt, cy = v.Q + (v.t - v.Q) * pt, cz = v.R + (v.u - v.R) * pt;
            tracers(cx, cy, cz, System.nanoTime());
        } catch (Throwable t) {
            err("трассеры", t);
        }
    }

    static final long TICK = 50_000_000L;
    static final double TRACER_LEN = 2.6;

    /** все пули относительно камеры (cx, cy, cz) — матрица вида уже стоит */
    static void tracers(double cx, double cy, double cz, long now) {
        List<double[][]> segs = new ArrayList<double[][]>();
        synchronized (Guns.bullets) {
            java.util.Iterator<Guns.Bullet> it = Guns.bullets.values().iterator();
            while (it.hasNext()) {
                Guns.Bullet b = it.next();
                long last = b.at.get(b.at.size() - 1);
                if (b.ended ? now - TICK > last + 20_000_000L : now - b.lastNs > 400_000_000L) {
                    it.remove();
                    continue;
                }
                double[][] s = tracer(b, now - TICK);
                if (s != null) segs.add(s);
            }
        }
        if (segs.isEmpty()) return;
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        int unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        boolean tex1 = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        try {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glShadeModel(GL11.GL_SMOOTH);
            GL11.glBegin(GL11.GL_QUADS);
            for (double[][] s : segs) {
                ribbon(s[0], s[1], cx, cy, cz, 0.05, new float[] {1f, 0.45f, 0.45f, 0.55f}); // красноватое свечение (#FF8888)
                ribbon(s[0], s[1], cx, cy, cz, 0.016, new float[] {1f, 0.95f, 0.9f, 1f}); // яркая сердцевина
                nTracers++;
            }
            GL11.glEnd();
        } finally {
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            if (tex1) GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL13.glActiveTexture(unit);
            GL11.glPopAttrib();
        }
    }

    /** хвост и голова трассера на время T (путь из отрезков за тик; точка k пройдена ко времени at[k]) */
    static double[][] tracer(Guns.Bullet b, long T) {
        int n = b.pts.size();
        if (n < 2) return null;
        double[] cum = new double[n];
        for (int i = 1; i < n; i++) cum[i] = cum[i - 1] + dist(b.pts.get(i - 1), b.pts.get(i));
        double sHead;
        if (T <= b.at.get(0)) return null;
        if (T >= b.at.get(n - 1)) sHead = cum[n - 1];
        else {
            int k = 1;
            while (k < n - 1 && b.at.get(k) < T) k++;
            double f = (T - b.at.get(k - 1)) / (double) Math.max(1, b.at.get(k) - b.at.get(k - 1));
            sHead = cum[k - 1] + (cum[k] - cum[k - 1]) * Math.max(0, Math.min(1, f));
        }
        double sTail = Math.max(0, sHead - TRACER_LEN);
        if (sHead - sTail < 0.05) return null;
        return new double[][] {at(b, cum, sTail), at(b, cum, sHead)};
    }

    static double[] at(Guns.Bullet b, double[] cum, double s) {
        int n = cum.length, k = 1;
        while (k < n - 1 && cum[k] < s) k++;
        double[] a = b.pts.get(k - 1), c = b.pts.get(k);
        double len = cum[k] - cum[k - 1], f = len < 1e-9 ? 0 : (s - cum[k - 1]) / len;
        double[] p = {a[0] + (c[0] - a[0]) * f, a[1] + (c[1] - a[1]) * f, a[2] + (c[2] - a[2]) * f};
        if (b.muzzleOff != null) { // своя пуля: первые блоки — от дула на экране
            double w = Math.max(0, 1 - s / 10);
            for (int i = 0; i < 3; i++) p[i] += b.muzzleOff[i] * w;
        }
        return p;
    }

    static double dist(double[] a, double[] b) {
        double x = a[0] - b[0], y = a[1] - b[1], z = a[2] - b[2];
        return Math.sqrt(x * x + y * y + z * z);
    }

    /** лента от a (хвост, прозрачный) к b (голова) лицом к камере */
    static void ribbon(double[] a, double[] b, double cx, double cy, double cz, double w, float[] col) {
        double dx = b[0] - a[0], dy = b[1] - a[1], dz = b[2] - a[2];
        double mx = (a[0] + b[0]) / 2 - cx, my = (a[1] + b[1]) / 2 - cy, mz = (a[2] + b[2]) / 2 - cz;
        double sx = dy * mz - dz * my, sy = dz * mx - dx * mz, sz = dx * my - dy * mx;
        double sl = Math.sqrt(sx * sx + sy * sy + sz * sz);
        if (sl < 1e-9) return;
        double dm = Math.sqrt(mx * mx + my * my + mz * mz);
        double ww = w * Math.max(1, dm / 12); // вдали чуть толще — видно
        sx *= ww / sl;
        sy *= ww / sl;
        sz *= ww / sl;
        GL11.glColor4f(col[0], col[1], col[2], 0f);
        GL11.glVertex3d(a[0] - cx - sx, a[1] - cy - sy, a[2] - cz - sz);
        GL11.glVertex3d(a[0] - cx + sx, a[1] - cy + sy, a[2] - cz + sz);
        GL11.glColor4f(col[0], col[1], col[2], col[3]);
        GL11.glVertex3d(b[0] - cx + sx, b[1] - cy + sy, b[2] - cz + sz);
        GL11.glVertex3d(b[0] - cx - sx, b[1] - cy - sy, b[2] - cz - sz);
    }

    // ---------- прицел и HUD ----------

    /** GuiIngame.showCrosshair: с оружием свой прицел TACZ (при прицеливании скрыт); true — ванильный не рисовать. */
    public static boolean crosshair() {
        mc189.loader.Notices.draw(); // оповещения и панель раунда: эта вставка — первая, с оружием в руке дальше не идёт
        if (!holding()) return false;
        ave mc = ave.A();
        if (mc.t.aB != 0) return true;
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try {
            avr sr = new avr(mc);
            drawCrosshair(mc.P(), sr.a(), sr.b(), aimP);
            nCross++;
        } catch (Throwable t) {
            err("прицел", t);
        } finally {
            bfl.i(prevTex);
        }
        return true;
    }

    static void drawCrosshair(bmj tm, int w, int h, float aim) {
        float alpha = 0.9f * (1 - Math.min(1, aim * 2.5f));
        if (alpha <= 0.01f) return;
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_CURRENT_BIT);
        try {
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_LIGHTING);
            tm.a(CROSS);
            GL11.glColor4f(1, 1, 1, alpha);
            float s = 16, x = w / 2f - s / 2, y = h / 2f - s / 2;
            rect(x, y, s, s);
        } finally {
            GL11.glPopAttrib();
        }
    }

    static void rect(float x, float y, float w, float h) {
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0, 0);
        GL11.glVertex2f(x, y);
        GL11.glTexCoord2f(0, 1);
        GL11.glVertex2f(x, y + h);
        GL11.glTexCoord2f(1, 1);
        GL11.glVertex2f(x + w, y + h);
        GL11.glTexCoord2f(1, 0);
        GL11.glVertex2f(x + w, y);
        GL11.glEnd();
    }

    /** GuiIngame.renderGameOverlay (конец): HUD оружия справа внизу и хит-маркер. */
    public static void hud(float pt) {
        try {
            ave mc = ave.A();
            String snd = Guns.pendingSound;
            if (snd != null) {
                Guns.pendingSound = null;
                mc.W().a(bpf.a(new jy("tacz189", snd), 1.0f));
            }
            bew p = mc.h;
            Mc189Offhand.hud();
            if (p == null || !isGun(p.bA())) return;
            int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            try {
                avr sr = new avr(mc);
                int total = 0;
                for (zx s : p.bi.a) if (s != null && s.b() != null && zw.b(s.b()) == Guns.AMMO) total += s.b;
                long now = System.nanoTime();
                drawHud(mc.P(), mc.k, sr.a(), sr.b(), p.bA().i(), p.bA.d ? -1 : total, Guns.mode, Guns.reloadProgress(),
                        Guns.dryNs == 0 ? 1e9f : (now - Guns.dryNs) / 1e9f, Guns.hitNs == 0 ? 1e9f : (now - Guns.hitNs) / 1e9f,
                        Guns.hitHead, Guns.hitKill);
                nHud++;
            } finally {
                bfl.i(prevTex);
                bfl.c(1, 1, 1, 1);
            }
        } catch (Throwable t) {
            err("HUD", t);
        }
    }

    /**
     * HUD как у TACZ (GunHudOverlay): справа внизу картинка оружия, крупно патроны в магазине (0 — красным), «/ всего»
     * (∞ в творческом, total < 0), режим огня AUTO/SEMI, при перезарядке — полоска; по DRY — мигание; по центру хит-маркер.
     */
    static void drawHud(bmj tm, avn fr, int w, int h, int ammo, int total, int mode, float reloadP, float dryAge, float hitAge,
                        boolean head, boolean kill) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_CURRENT_BIT);
        GL11.glPushMatrix();
        try {
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            String big = String.valueOf(ammo), tot = "/" + (total < 0 ? "∞" : String.valueOf(total));
            String md = mode == 1 ? "SEMI" : "AUTO";
            float R = w - 10, B = h - 10;
            boolean dry = dryAge < 0.6f && ((int) (dryAge * 10)) % 2 == 0;
            int bigCol = ammo <= 0 || dry ? 0xFF5555 : 0xFFFFFF;
            int tw = fr.a(tot), bw = fr.a(big) * 2;
            float xTot = R - tw, xBig = xTot - 2 - bw, yBig = B - 18;
            // крупные патроны (×2)
            GL11.glPushMatrix();
            GL11.glTranslatef(xBig, yBig, 0);
            GL11.glScalef(2, 2, 1);
            fr.a(big, 0, 0, bigCol, true);
            GL11.glPopMatrix();
            fr.a(tot, xTot, B - 9, 0xBBBBBB, true);
            // режим огня над «/всего»
            GL11.glPushMatrix();
            GL11.glTranslatef(R - fr.a(md) * 0.75f, yBig - 1, 0);
            GL11.glScalef(0.75f, 0.75f, 1);
            fr.a(md, 0, 0, 0xFFD27F, true);
            GL11.glPopMatrix();
            // черта и картинка оружия
            float xs = xBig - 6;
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glColor4f(1, 1, 1, 0.85f);
            rect(xs, yBig, 1, 18);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            tm.a(HUD);
            float iw = 54, ih = 18;
            if (dry) GL11.glColor4f(1, 0.35f, 0.35f, 0.95f);
            else GL11.glColor4f(1, 1, 1, 0.95f);
            rect(xs - 5 - iw, yBig, iw, ih);
            // перезарядка — полоска под всем
            if (reloadP >= 0) {
                float x0 = xs - 5 - iw, x1 = R, y = B + 3;
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL11.glColor4f(0, 0, 0, 0.5f);
                rect(x0, y, x1 - x0, 2);
                GL11.glColor4f(1f, 0.82f, 0.45f, 0.95f);
                rect(x0, y, (x1 - x0) * reloadP, 2);
                GL11.glEnable(GL11.GL_TEXTURE_2D);
            }
            // хит-маркер
            if (hitAge < 0.35f) {
                float a = 1 - hitAge / 0.35f, s = kill ? 14 : 11;
                tm.a(HIT);
                if (head || kill) GL11.glColor4f(1f, 0.2f, 0.2f, a);
                else GL11.glColor4f(1, 1, 1, a);
                rect(w / 2f - s / 2, h / 2f - s / 2, s, s);
            }
        } finally {
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }
}
