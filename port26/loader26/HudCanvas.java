package honoka.loader26;

import com.google.gson.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.contextualbar.ContextualBar;
import net.minecraft.client.gui.contextualbar.ExperienceBar;
import net.minecraft.resources.Identifier;

/** Свой HUD модуля canvas (hud.json, канал honoka:canvas op 6) — как HudLayer/Canvas.drawHud 1.8.9:
 *  координаты в точках интерфейса от якоря (top_left…bottom_right, center), выражения {slot}/{i}/{health}…,
 *  repeat 1…64, show_if, alpha; рисует CanvasView (как Canvas.drawHud). hide — какие части HUD игры не рисовать (правки hud* в Agent). */
public final class HudCanvas {
    static final Set<String> PARTS=Set.of("hotbar","crosshair","health","armor","food","air","xp");
    /** hide не задан — как 1.8.9 (DEFAULT_HIDE) */
    static final Set<String> DEFAULT_HIDE=Set.of("health","xp");

    /** Описание: элементы — холст 1.8.9 ({@link CanvasView}, тот же разбор и рисование), hide — части игры. */
    record Doc(JsonObject src,CanvasView view,Set<String> hide) {
        List<CanvasView.El> els(){return view.els;}
    }
    static volatile Doc doc;
    /** черновик HUD от студии (Studio op hud, canvas op 8): видит только автор, поверх HUD сервера (HudLayer.preview 1.8.9) */
    static volatile Doc preview;
    static Doc current(){var p=preview;return p!=null?p:doc;}
    static final Map<String,Double> vars=new HashMap<>();

    /** Новый HUD от сервера; null — свой HUD убран, части игры снова видны. */
    static void set(JsonObject o){
        if(o==null){doc=null;return;}
        // битый элемент пропускается (в журнал), остальные рисуются
        var d=build(o,true);
        doc=d;
        Log.line("HUD: элементов "+d.els().size()+", скрыты части игры "+new TreeSet<>(d.hide()));
    }
    static Doc build(JsonObject o,boolean lenient){
        var view=CanvasView.parse(o.toString(),false,lenient);
        view.hud=true;
        Set<String> hide=new HashSet<>();
        if(o.has("hide") && o.get("hide").isJsonArray()){
            for(var e:o.getAsJsonArray("hide"))if(e.isJsonPrimitive())hide.add(e.getAsString());
        }else hide.addAll(DEFAULT_HIDE);
        return new Doc(o,view,Set.copyOf(hide));
    }
    /** Черновик HUD (HudLayer.preview 1.8.9): пусто — пустой HUD с частями по умолчанию; ошибка разбора — автору. */
    static void preview(String json){
        preview=build(json==null || json.isBlank()?new JsonObject():Channels.json(json),false);
    }
    static void closePreview(){preview=null;}

    /** Часть HUD игры рисовать? (из правок hud* — вызывается каждый кадр) */
    public static boolean shown(String part){
        var d=current();
        return d==null || !d.hide().contains(part);
    }
    // вызовы в Hud.extractItemHotbar (фон хотбара, выделение, индикатор удара; сами предметы остаются)
    public static void blitSprite(GuiGraphicsExtractor g,GuiPipeline p,Identifier id,int x,int y,int w,int h,String part){
        if(shown(part))g.blitSprite(p,PatchesLook.Hotbar.sprite(id),x,y,w,h); // хотбар 1.8.9 (W2-look)
    }
    public static void blitSprite(GuiGraphicsExtractor g,GuiPipeline p,Identifier id,int tw,int th,int u,int v,int x,int y,int w,int h,String part){
        if(shown(part))g.blitSprite(p,id,tw,th,u,v,x,y,w,h);
    }
    // полоса опыта в Hud.extractHotbarAndDecorations: прячем только ExperienceBar (прыжок лошади, локатор — нет)
    public static void extractBackground(ContextualBar bar,GuiGraphicsExtractor g,String part){
        if(!(bar instanceof ExperienceBar) || shown(part))bar.extractBackground(g);
    }
    public static void extractRenderState(ContextualBar bar,GuiGraphicsExtractor g,String part){
        if(!(bar instanceof ExperienceBar) || shown(part))bar.extractRenderState(g);
    }
    public static void extractExperienceLevel(GuiGraphicsExtractor g,Font f,int level,String part){
        if(shown(part))ContextualBar.extractExperienceLevel(g,f,level);
    }

    static void read(Minecraft mc){
        var p=mc.player;
        if(p==null)return;
        vars.put("health",(double)p.getHealth());
        vars.put("max_health",(double)p.getMaxHealth());
        vars.put("armor",(double)p.getArmorValue());
        vars.put("air",(double)p.getAirSupply());
        vars.put("food",(double)p.getFoodData().getFoodLevel());
        vars.put("level",(double)p.experienceLevel);
        vars.put("xp",(double)p.experienceProgress);
        vars.put("slot",(double)p.getInventory().getSelectedSlot());
        vars.put("survival",mc.gameMode!=null && mc.gameMode.canHurtPlayer()?1.0:0.0);
    }
    /** Точка привязки на экране sw×sh (как Canvas.anchor 1.8.9). */
    static double[] anchor(String a,double sw,double sh){return CanvasView.anchor(a,sw,sh);}

    /** Кадр HUD (как HudLayer.draw 1.8.9): единицы интерфейса игры, сглаженный край — 1 пиксель окна. */
    static void draw(GuiGraphicsExtractor g){
        var d=current();
        if(d==null || d.els().isEmpty())return;
        var mc=Minecraft.getInstance();
        if(mc.player==null)return;
        read(mc);
        var gx=new Gfx(g,false);
        try{d.view().drawHud(g.guiWidth(),g.guiHeight(),gx.gs,vars);}
        finally{gx.end();}
    }
}
