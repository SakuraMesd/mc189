package mc189.loader;

import net.minecraft.launchwrapper.Launch;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Свой HUD поверх игры (docs/GPT-MENU.md, HUD): сервер (модуль canvas) присылает описание — какие части игры скрыть и
 * какие элементы нарисовать; плагин GPT показывает автору черновик сразу. Элементы — как у холста меню ({@link Canvas}),
 * плюс anchor (к какому краю экрана привязаны x, y), выражения в числах («-91+{slot}*20»), show_if и repeat ({i}).
 * Единицы — как у интерфейса игры (ScaledResolution). Рисуется в начале GuiIngame.renderGameOverlay — под игровым.
 */
public final class HudLayer {
    /** Скрывается и без описания с сервера — так HUD выглядит с выпуска 33 (сердца и опыт убрал Codex). */
    static final Set<String> DEFAULT_HIDE = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList("health", "xp")));
    static final Set<String> PARTS = new HashSet<String>(Arrays.asList("hotbar", "crosshair", "health", "armor", "food", "air", "mountHealth", "xp", "jump"));

    /** от сервера / черновик автора (главнее) */
    static volatile Canvas server, preview;
    static volatile Set<String> serverHide = DEFAULT_HIDE, previewHide;

    static Canvas doc() {
        Canvas p = preview;
        return p != null ? p : server;
    }

    /** Часть HUD игры рисовать? (из Mc189Hud) */
    public static boolean shown(String part) {
        Set<String> h = preview != null ? previewHide : serverHide;
        return h == null || !h.contains(part);
    }

    /** Описание HUD: {hide:[…], els:[…]}; пустая строка — как по умолчанию. */
    static Canvas parse(String json, Set<String>[] hide) {
        if (json == null || json.trim().isEmpty()) {
            hide[0] = DEFAULT_HIDE;
            return null;
        }
        com.google.gson.JsonObject o = new com.google.gson.JsonParser().parse(json).getAsJsonObject();
        Set<String> h = new HashSet<String>();
        if (o.has("hide") && o.get("hide").isJsonArray())
            for (com.google.gson.JsonElement e : o.getAsJsonArray("hide")) h.add(e.getAsString());
        else h.addAll(DEFAULT_HIDE);
        hide[0] = Collections.unmodifiableSet(h);
        Canvas c = Canvas.parse(json, false);
        c.hud = true;
        return c;
    }

    @SuppressWarnings("unchecked")
    static void fromServer(String json) {
        Set<String>[] h = new Set[1];
        try {
            Canvas c = parse(json, h);
            server = c;
            serverHide = h[0];
        } catch (RuntimeException e) {
            System.err.println("[hud] описание с сервера не разобралось: " + e);
        }
    }

    @SuppressWarnings("unchecked")
    static void preview(String json) {
        Set<String>[] h = new Set[1];
        Canvas c = parse(json, h);
        previewHide = h[0];
        preview = c == null ? new Canvas() : c;
        preview.hud = true;
    }

    static void closePreview() {
        preview = null;
        previewHide = null;
    }

    /** Новое подключение: HUD прошлого сервера не тянуть. */
    static void reset() {
        server = null;
        serverHide = DEFAULT_HIDE;
        preview = null;
        previewHide = null;
    }

    // ---------- данные игрока ----------

    static Constructor<?> kRes;
    static Method mResW, mResH, mResF, mHealth, mMaxHealth, mArmor, mAir, mFood, mFoodLevel, mSurvival;
    static Field fInv, fSlot, fLevel, fXp, fCtrl, fDispW, fDispH, fHideGui;
    static boolean failed;

    static void ensure() throws Exception {
        if (kRes != null) return;
        ClassLoader cl = Launch.classLoader;
        Class<?> res = Class.forName("avr", false, cl), mc = Class.forName("ave", false, cl), living = Class.forName("pr", false, cl);
        Class<?> player = Class.forName("wn", false, cl), ent = Class.forName("pk", false, cl);
        mResW = res.getMethod("a");
        mResH = res.getMethod("b");
        mResF = res.getMethod("e");
        mHealth = living.getMethod("bn");
        mMaxHealth = living.getMethod("bu");
        mArmor = living.getMethod("br");
        mAir = ent.getMethod("az");
        mFood = player.getMethod("cl");
        mFoodLevel = Class.forName("xg", false, cl).getMethod("a");
        fInv = player.getField("bi");
        fSlot = Class.forName("wm", false, cl).getField("c");
        fLevel = player.getField("bB");
        fXp = player.getField("bD");
        fCtrl = mc.getField("c");
        mSurvival = Class.forName("bda", false, cl).getMethod("b");
        fDispW = mc.getField("d");
        fDispH = mc.getField("e");
        fHideGui = Class.forName("avh", false, cl).getField("f");
        kRes = res.getConstructor(mc);
    }

    static final Map<String, Double> vars = new HashMap<String, Double>();

    static void read(Object mc, Object p) throws Exception {
        vars.put("health", (double) (Float) mHealth.invoke(p));
        vars.put("max_health", (double) (Float) mMaxHealth.invoke(p));
        vars.put("armor", (double) (Integer) mArmor.invoke(p));
        vars.put("air", (double) (Integer) mAir.invoke(p));
        vars.put("food", (double) (Integer) mFoodLevel.invoke(mFood.invoke(p)));
        vars.put("level", (double) fLevel.getInt(p));
        vars.put("xp", (double) fXp.getFloat(p));
        vars.put("slot", (double) fSlot.getInt(fInv.get(p)));
        Object ctrl = fCtrl.get(mc);
        vars.put("survival", ctrl != null && (Boolean) mSurvival.invoke(ctrl) ? 1.0 : 0.0);
    }

    // ---------- кадр ----------

    /** Начало renderGameOverlay (вшито HookTransformer.patchHud). */
    public static void draw() {
        Studio.tick();
        Canvas c = doc();
        if (c == null || c.els.isEmpty() || failed) return;
        int prevTex = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean begun = false;
        try {
            ensure();
            Object mc = Tall.fMcInst.get(null), p = Tall.fMcPlayer.get(mc);
            if (p == null) return;
            read(mc, p);
            Object res = kRes.newInstance(mc);
            int sw = (Integer) mResW.invoke(res), sh = (Integer) mResH.invoke(res), sf = (Integer) mResF.invoke(res);
            Ships.begin2d(fDispW.getInt(mc), fDispH.getInt(mc));
            begun = true;
            GL11.glScaled(sf, sf, 1);
            c.drawHud(Screens.font(), sw, sh, sf, vars);
        } catch (Throwable t) {
            failed = true; // один раз в журнал и больше не мешать кадру
            System.err.println("[hud] слой выключен: " + t);
            t.printStackTrace();
        } finally {
            if (begun) {
                Ships.end2d();
                Ships.restoreGs(prevTex);
            }
        }
    }

    /** Конец renderGameOverlay: снимок для плагина. */
    public static void after() {
        if (ClientMods.draws(true)) try { // модули с сервера (docs/CLIENT-MODULES.md)
            ensure();
            Object mc = Tall.fMcInst.get(null);
            ClientMods.draw(true, fDispW.getInt(mc), fDispH.getInt(mc), 0);
        } catch (Throwable t) {
            System.err.println("[hud] модули: " + t);
        }
        if (!Studio.wantsHudShot()) return;
        try {
            ensure();
            Object mc = Tall.fMcInst.get(null);
            Studio.afterHud(fDispW.getInt(mc), fDispH.getInt(mc));
        } catch (Throwable t) {
            System.err.println("[hud] снимок: " + t);
        }
    }

    private HudLayer() {}
}
