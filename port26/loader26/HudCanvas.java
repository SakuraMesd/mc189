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
 *  repeat 1…64, show_if, alpha; hide — какие части HUD игры не рисовать (правки hud* в Agent). */
public final class HudCanvas {
    static final Set<String> PARTS=Set.of("hotbar","crosshair","health","armor","food","air","xp");
    /** hide не задан — как 1.8.9 (DEFAULT_HIDE) */
    static final Set<String> DEFAULT_HIDE=Set.of("health","xp");
    static final String[] EXPR={"x","y","w","h","x2","y2","value","max","alpha"};
    static final int MAX_ELS=256;

    record El(JsonObject o,String type,String anchor,int repeat,Expr[] ex,double[] num,Expr showIf,String text) {}
    record Doc(JsonObject src,List<El> els,Set<String> hide) {}
    static volatile Doc doc;
    static final Map<String,Double> vars=new HashMap<>();

    /** Новый HUD от сервера; null — свой HUD убран, части игры снова видны. */
    static void set(JsonObject o){
        if(o==null){doc=null;return;}
        var els=new ArrayList<El>();
        for(var e:ModuleScreen.objects(o,"els")){
            if(els.size()>=MAX_ELS)break;
            try{els.add(el(e));}
            catch(RuntimeException bad){Log.line("HUD: элемент "+Channels.get(e,"id","?")+" пропущен: "+bad.getMessage());}
        }
        Set<String> hide=new HashSet<>();
        if(o.has("hide") && o.get("hide").isJsonArray()){
            for(var e:o.getAsJsonArray("hide"))if(e.isJsonPrimitive())hide.add(e.getAsString());
        }else hide.addAll(DEFAULT_HIDE);
        doc=new Doc(o,els,Set.copyOf(hide));
        Log.line("HUD: элементов "+els.size()+", скрыты части игры "+new TreeSet<>(hide));
    }
    static El el(JsonObject o){
        Expr[] ex=new Expr[EXPR.length];
        double[] num=new double[EXPR.length];
        double[] def={0,0,0,0,0,0,0,1,1};
        for(int k=0;k<EXPR.length;k++){
            var v=o.get(EXPR[k]);
            num[k]=def[k];
            if(v==null || !v.isJsonPrimitive())continue;
            if(v.getAsJsonPrimitive().isNumber())num[k]=v.getAsDouble();
            else ex[k]=Expr.parse(v.getAsString());
        }
        return new El(o,Channels.get(o,"type","rect"),Channels.get(o,"anchor","bottom"),
            (int)Math.clamp(Channels.num(o,"repeat",1),1,64),ex,num,
            o.has("show_if")?Expr.parse(Channels.get(o,"show_if","1")):null,Channels.get(o,"text",""));
    }

    /** Часть HUD игры рисовать? (из правок hud* — вызывается каждый кадр) */
    public static boolean shown(String part){
        var d=doc;
        return d==null || !d.hide().contains(part);
    }
    // вызовы в Hud.extractItemHotbar (фон хотбара, выделение, индикатор удара; сами предметы остаются)
    public static void blitSprite(GuiGraphicsExtractor g,GuiPipeline p,Identifier id,int x,int y,int w,int h,String part){
        if(shown(part))g.blitSprite(p,id,x,y,w,h);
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
    static double[] anchor(String a,double sw,double sh){
        double x=a.endsWith("left")?0:a.endsWith("right")?sw:sw/2;
        double y=a.startsWith("top")?0:a.startsWith("bottom")?sh:sh/2;
        return new double[]{x,y};
    }
    static int alpha(int argb,double a){return (int)Math.round((argb>>>24)*a)<<24 | argb&0xffffff;}

    static void draw(GuiGraphicsExtractor g){
        var d=doc;
        if(d==null)return;
        var mc=Minecraft.getInstance();
        read(mc);
        draw(g,d,mc.font);
    }
    static void draw(GuiGraphicsExtractor g,Doc d,Font font){
        double sw=g.guiWidth(),sh=g.guiHeight();
        vars.put("screen_w",sw);vars.put("screen_h",sh);
        double[] v=new double[EXPR.length];
        int art=0;
        for(var e:d.els()){
            for(int i=0;i<e.repeat();i++){
                vars.put("i",(double)i);
                if(e.showIf()!=null && e.showIf().eval(vars)==0)continue;
                for(int k=0;k<v.length;k++)v[k]=e.ex()[k]!=null?e.ex()[k].eval(vars):e.num()[k];
                double a=Math.clamp(v[8],0,1);
                if(a<=0)continue;
                double[] at=anchor(e.anchor(),sw,sh);
                int x=(int)Math.round(at[0]+v[0]),y=(int)Math.round(at[1]+v[1]),w=(int)Math.round(v[2]),h=(int)Math.round(v[3]);
                int color=alpha(ModuleScreen.argb(Channels.get(e.o(),"color",""),0xff304566),a);
                switch(e.type()){
                    case "pixels" -> {if(art++<64)ModuleScreen.pixelArt(g,e.o(),x,y,w);}
                    case "image" -> CanvasImages.draw(g,Channels.get(e.o(),"img",""),x,y,w,h);
                    case "line" -> {
                        float dx=(float)(v[4]-v[0]),dy=(float)(v[5]-v[1]);
                        g.pose().pushMatrix().translate(x,y).rotate((float)Math.atan2(dy,dx));
                        g.fill(0,0,(int)Math.hypot(dx,dy),Math.max(1,(int)Channels.num(e.o(),"border",1)),color);
                        g.pose().popMatrix();
                    }
                    case "bar" -> {
                        g.fill(x,y,x+w,y+h,alpha(ModuleScreen.argb(Channels.get(e.o(),"bg",""),0xff10131a),a));
                        double r=Math.clamp(v[6]/Math.max(1e-9,v[7]),0,1);
                        g.fill(x,y,x+(int)(r*w),y+h,color);
                    }
                    case "text" -> {}
                    default -> {if(w>0 && h>0)g.fill(x,y,x+w,y+h,color);}
                }
                if(!e.text().isEmpty()){
                    String text=Expr.fill(e.text(),vars);
                    float scale=(float)Math.clamp(Channels.num(e.o(),"size",9)/9,.4,6);
                    int tw=(int)(font.width(text)*scale);
                    int tx=switch(Channels.get(e.o(),"align","left")){case "center"->x+(w-tw)/2;case "right"->x+w-tw;default->x;};
                    int ink=ModuleScreen.argb(Channels.get(e.o(),"text_color",""),
                        e.type().equals("text")?ModuleScreen.argb(Channels.get(e.o(),"color",""),0xffffffff):0xffffffff);
                    g.pose().pushMatrix().translate(tx,y+Math.max(0,(h-9*scale)/2)).scale(scale);
                    g.text(font,text,0,0,alpha(ink,a));
                    g.pose().popMatrix();
                }
            }
        }
        vars.remove("i");
    }
}
