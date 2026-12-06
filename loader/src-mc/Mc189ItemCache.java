import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * -Dmc189.bb.itemcache=1: модель-предмет Blockbench (Mc189BakedModel.itemCache) рисуется готовым списком отображения.
 * HookTransformer.patchItemCache вшивает в RenderItem.renderModel(IBakedModel, int, ItemStack) (bjh.a(boq, int, zx)):
 * в начало — {@code if (begin(this, model, color)) return;}, перед каждым return — {@link #end()}.
 * Первый вызов: begin открывает glNewList(GL_COMPILE), тело метода игры (Tessellator: те же квады, цвета, нормали —
 * у ванили и у OptiFine) записывается в список, end закрывает его и рисует. Дальше — один glCallList вместо сотни квадов
 * через Tessellator каждый кадр (рука, хотбар, выпавшие предметы, рамки). Картинка та же — те же вершины.
 * Мимо (как было): цвет не −1 (блеск зачарования), квады с оттенком, OptiFine с шейдерами / мультитекстурой /
 * проходом светящихся текстур — там тело метода делает больше, чем можно записать в список.
 */
public final class Mc189ItemCache {
    /** проверка Mc189RenderVerify: true — рисовать как без флага */
    public static boolean bypass;
    /** счётчики: вызовов списком, записано списков, мимо (OptiFine) */
    public static int hits, compiles, skips;

    static final List<Integer> lists = new ArrayList<Integer>();
    static int compiling;
    static Mc189BakedModel compilingModel;

    static boolean ofInit;
    static Method ofShaders, ofMulti;
    static Field ofEmissive;

    /** Начало renderModel: true — уже нарисовано списком, тело метода пропустить. */
    public static boolean begin(Object renderItem, Object model, int color) {
        if (compiling != 0) abort(); // прошлая запись не дошла до return (исключение) — выбросить
        if (bypass || color != -1 || !(model instanceof Mc189BakedModel)) return false;
        Mc189BakedModel m = (Mc189BakedModel) model;
        if (!m.itemCache || m.itemList < 0) return false;
        if (optifineBusy(renderItem)) {
            skips++;
            return false;
        }
        if (m.itemList > 0) {
            GL11.glCallList(m.itemList);
            hits++;
            return true;
        }
        if (tinted(m.quads)) { // цвет квадов с оттенком зависит от стопки — не записываем
            m.itemList = -1;
            return false;
        }
        int id = GL11.glGenLists(1);
        if (id == 0) {
            m.itemList = -1;
            return false;
        }
        GL11.glNewList(id, GL11.GL_COMPILE);
        compiling = id;
        compilingModel = m;
        return false;
    }

    /** Перед return из renderModel: запись закончена — закрыть список и нарисовать его. */
    public static void end() {
        if (compiling == 0) return;
        int id = compiling;
        GL11.glEndList();
        compilingModel.itemList = id;
        lists.add(id);
        compiling = 0;
        compilingModel = null;
        compiles++;
        GL11.glCallList(id);
    }

    static void abort() {
        GL11.glEndList();
        GL11.glDeleteLists(compiling, 1);
        if (compilingModel != null) compilingModel.itemList = -1;
        compiling = 0;
        compilingModel = null;
    }

    /** Реестр моделей собирается заново (BBModels.inject): списки старых моделей — удалить. */
    public static void reset() {
        for (int id : lists) GL11.glDeleteLists(id, 1);
        lists.clear();
    }

    static boolean tinted(List<bgg> quads) {
        if (quads == null) return false;
        for (bgg q : quads) if (q.b()) return true; // hasTintIndex
        return false;
    }

    /** OptiFine: шейдеры, мультитекстура (рисует по спрайтам со своими привязками текстур), проход светящихся текстур. */
    static boolean optifineBusy(Object renderItem) {
        if (!ofInit) {
            ofInit = true;
            try {
                ClassLoader cl = renderItem.getClass().getClassLoader();
                Class<?> cfg = Class.forName("Config", false, cl);
                ofShaders = cfg.getMethod("isShaders");
                ofMulti = cfg.getMethod("isMultiTexture");
            } catch (Throwable t) {
                ofShaders = ofMulti = null; // без OptiFine
            }
            try {
                ofEmissive = renderItem.getClass().getDeclaredField("renderModelEmissive");
                ofEmissive.setAccessible(true);
            } catch (Throwable t) {
                ofEmissive = null;
            }
        }
        try {
            if (ofEmissive != null && ofEmissive.getBoolean(renderItem)) return true;
            if (ofShaders != null && (Boolean) ofShaders.invoke(null)) return true;
            if (ofMulti != null && (Boolean) ofMulti.invoke(null)) return true;
        } catch (Throwable t) {
            return true; // не знаем, что сейчас у OptiFine — как без флага
        }
        return false;
    }

    private Mc189ItemCache() {}
}
