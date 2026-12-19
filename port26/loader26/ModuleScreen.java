package honoka.loader26;

import com.google.gson.*;
import java.util.*;
import java.nio.ByteBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import static honoka.loader26.Channels.*;

/**
 * Экран игры для окон загрузчика — как Mc189Screen + Screens.Host 1.8.9: показывает одно окно {@link Win}
 * (холст, меню режимов, окно сервера) в ПИКСЕЛЯХ окна игры; под окнами, кроме холста, — затемнение 0x66060810,
 * без размытия 26.4.1. Закрытие экрана (Esc, другой экран, смерть) — win.close() (CLOSED серверу).
 * Раскраска «Хамелеона» и позы (paint, pose) — свои простые экраны.
 */
final class ModuleScreen extends Screen {
    private static final int LIGHT=0xfff1f5ff, MUTED=0xffa4afc8, ACTIVE=0xff215c67;
    private static final int[] COLORS={0xffffff,0x151515,0x9e9e9e,0x754d31,0xcfa373,0x42762c,0x95c163,0x2789ab,0x495597,0x8c4eb4,0xc74438,0xe29d37};
    final String kind;
    final Win win;
    private boolean closed;
    int color=0x42762c;
    record Button(int x,int y,int w,int h,Runnable run){}
    final List<Button> targets=new ArrayList<>();

    ModuleScreen(Win win){
        super(Component.literal("Honoka"));
        this.win=win;
        kind=win instanceof CanvasView?"canvas":win instanceof ModesView?"modes":"ui";
    }
    ModuleScreen(String kind){
        super(Component.literal("Honoka"));
        this.kind=kind;win=null;
    }

    // ---------- открыть / закрыть (Screens 1.8.9) ----------
    static ModuleScreen current(){
        if(Gfx.headless)return null;
        var mc=Minecraft.getInstance();
        return mc!=null && mc.gui.screen() instanceof ModuleScreen m?m:null;
    }
    static Win currentWin(){
        var m=current();
        return m==null?null:m.win;
    }
    /** Открыт чужой экран игры (чат, инвентарь, смерть, загрузка…), не наш. */
    static boolean otherScreen(){
        if(Gfx.headless)return false;
        var mc=Minecraft.getInstance();
        return mc!=null && mc.gui.screen()!=null && !(mc.gui.screen() instanceof ModuleScreen);
    }
    /** Показать окно (прошлое закрывается — серверному уходит CLOSED). */
    static void open(Win w){
        if(Gfx.headless)return;
        var mc=Minecraft.getInstance();
        if(mc==null)return;
        if(currentWin()==w)return;
        mc.gui.setScreen(new ModuleScreen(w));
    }
    /** Закрыть окно w, если оно открыто. */
    static void closeWin(Win w){
        if(Gfx.headless){w.close();return;} // проверка без окна
        var m=current();
        if(m!=null && m.win==w)Minecraft.getInstance().gui.setScreen(null);
    }
    @Override public void removed(){
        if(win!=null && !closed){closed=true;win.close();}
        super.removed();
    }

    // ---------- окна с сервера ----------
    /** honoka:canvas SHOW (Canvas.onPayload op 1, 1.8.9). */
    static void showCanvas(String json){
        CanvasView c;
        try{
            c=CanvasView.parse(json,false);
            c.draft=JsonParser.parseString(json).getAsJsonObject().has("draft");
        }catch(RuntimeException e){
            Log.line("холст не разобрался: "+e);
            return;
        }
        Win w=currentWin();
        if(c.draft){
            if(w instanceof CanvasView old && !old.draft)closeWin(old);
            showCanvas(c);
            return;
        }
        if(otherScreen()){
            CanvasView.send(3,c.id);
            return;
        }
        showCanvas(c);
    }
    /** Холст уже открыт — обновить на месте. */
    static void showCanvas(CanvasView c){
        if(currentWin() instanceof CanvasView old)old.update(c);
        else open(c);
    }
    /** honoka:canvas CLOSE id (пусто — любой). */
    static void closeCanvas(String id){
        if(currentWin() instanceof CanvasView c && !c.draft && (id.isEmpty() || c.id.equals(id))){
            c.silent=true;
            closeWin(c);
        }
    }
    /** honoka:ui SHOW: то же окно — обновить, иначе открыть новое (Screens.show 1.8.9). */
    static void showUi(String json){
        UiModel m;
        try{m=UiModel.parse(json);}
        catch(RuntimeException e){Log.line("окно сервера: JSON не разобрался: "+e);return;}
        if(!"list".equals(m.type)){Log.line("окно сервера: тип «"+m.type+"» не знаю");return;}
        Win c=currentWin();
        if(c instanceof ListView l && l.id().equals(m.id)){l.setModel(m);return;}
        if(otherScreen() || ListView.late(m.id)){
            ListView.send(ListView.C_CLOSED,m.id);
            return;
        }
        open(new ListView(m));
    }
    static void closeUi(String id){
        Win w=currentWin();
        if(w!=null && w.id().equals(id)){
            if(w instanceof ListView l)l.silent=true;
            closeWin(w);
        }
    }
    /** honoka:modes (ModeSelect.onPayload 1.8.9): обновить, открыть, если не перебивает чужой экран. */
    static void showModes(JsonObject o){
        var m=ModesView.INSTANCE;
        try{m.load(o);}catch(RuntimeException e){Log.line("меню режимов не разобралось: "+e);return;}
        if(currentWin()==m || otherScreen())return;
        m.opened();
        open(m);
    }
    /** Раскраска и позы (без окна Win). */
    static void show(String kind){
        var gui=Minecraft.getInstance().gui;
        if(gui.screen() instanceof ModuleScreen old && old.kind.equals(kind))return;
        if(gui.screen()==null || gui.screen() instanceof ModuleScreen)gui.setScreen(new ModuleScreen(kind));
    }
    static void close(String kind){
        var gui=Minecraft.getInstance().gui;
        if(gui.screen() instanceof ModuleScreen m && m.kind.equals(kind))gui.setScreen(null);
    }

    // ---------- ввод: в пиксели окна, клавиши — коды LWJGL 2 ----------
    @Override public boolean isPauseScreen(){return false;}
    static double px(double guiX){
        var w=Minecraft.getInstance().getWindow();
        return guiX*w.getWidth()/Math.max(1,w.getGuiScaledWidth());
    }
    static double py(double guiY){
        var w=Minecraft.getInstance().getWindow();
        return guiY*w.getHeight()/Math.max(1,w.getGuiScaledHeight());
    }
    void sized(){var w=Minecraft.getInstance().getWindow();win.size(w.getWidth(),w.getHeight());}
    /** GLFW → LWJGL 2 (коды клавиш окон 1.8.9). */
    static int lwjgl(int glfw){
        return switch(glfw){
            case 256 -> 1; case 265 -> 200; case 264 -> 208; case 266 -> 201; case 267 -> 209;
            case 268 -> 199; case 269 -> 207; case 257 -> 28; case 335 -> 156; case 258 -> 15;
            case 72 -> 35; case 75 -> 37;
            default -> 0;
        };
    }
    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice){
        if(win!=null){
            try{sized();win.click((int)px(e.x()),(int)py(e.y()),e.button());}
            catch(RuntimeException x){Log.often("win-click","окно "+win.id()+": "+x);}
            return true;
        }
        if(e.button()!=0)return false;
        if(kind.equals("paint") && paint(e.x(),e.y()))return true;
        for(int i=targets.size()-1;i>=0;i--){
            Button b=targets.get(i);
            if(e.x()>=b.x && e.x()<b.x+b.w && e.y()>=b.y && e.y()<b.y+b.h){b.run.run();return true;}
        }
        return false;
    }
    @Override public boolean mouseDragged(MouseButtonEvent e,double dx,double dy){
        if(win!=null){
            try{sized();win.drag((int)px(e.x()),(int)py(e.y()));}catch(RuntimeException x){Log.often("win-drag","окно "+win.id()+": "+x);}
            return true;
        }
        return kind.equals("paint") && e.button()==0 && paint(e.x(),e.y());
    }
    @Override public boolean mouseReleased(MouseButtonEvent e){
        if(win!=null){
            try{sized();win.release((int)px(e.x()),(int)py(e.y()));}catch(RuntimeException x){Log.often("win-up","окно "+win.id()+": "+x);}
            return true;
        }
        return super.mouseReleased(e);
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        if(win!=null && dy!=0){
            try{sized();win.wheel((int)px(x),(int)py(y),(int)Math.signum(dy)*120);}catch(RuntimeException e){Log.often("win-wheel","окно "+win.id()+": "+e);}
        }
        return true;
    }
    @Override public boolean keyPressed(KeyEvent e){
        if(win==null)return super.keyPressed(e);
        int code=lwjgl(e.key());
        if(code!=0)try{win.key('\0',code);}catch(RuntimeException x){Log.often("win-key","окно "+win.id()+": "+x);}
        return true;
    }

    // ---------- кадр ----------
    /** Окнам — без размытия и фона меню 26.4.1 (в 1.8.9 их не было). */
    @Override public void extractBackground(GuiGraphicsExtractor g){
        if(win==null)super.extractBackground(g);
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g){
        if(win==null){plain(g);return;}
        var mc=Minecraft.getInstance();
        var w=mc.getWindow();
        int dw=w.getWidth(),dh=w.getHeight();
        int mx=(int)px(mc.mouseHandler.getScaledXPos(w)),my=(int)py(mc.mouseHandler.getScaledYPos(w));
        var gx=new Gfx(g,true);
        try{
            if(win.dims())Ui.rect(0,0,dw,dh,0x66060810);
            win.size(dw,dh);
            win.draw(mx,my,g.partialTicks());
        }catch(RuntimeException e){
            Log.often("win-draw","окно "+win.id()+": "+e);
        }finally{gx.end();}
    }

    // ---------- раскраска и позы ----------
    void button(GuiGraphicsExtractor g,int x,int y,int w,String label,boolean active,Runnable click){
        if(w<6)return;
        g.fill(x,y,x+w,y+17,active?ACTIVE:0xff27324a);
        g.text(font,font.plainSubstrByWidth(label,w-6),x+3,y+4,click==null?MUTED:LIGHT);
        if(click!=null)targets.add(new Button(x,y,w,17,click));
    }
    int cell(){return Math.max(1,Math.min(width-16,height-64)/64);}
    boolean paint(double mx,double my){
        if(System.currentTimeMillis()>=paintEnd)return false;
        int cell=cell(),x=(int)Math.floor((mx-(width/2-32*cell))/cell),y=(int)Math.floor((my-22)/cell);
        if(x<0 || y<0 || x>=64 || y>=64)return false;
        byte[] stroke=Channels.stroke(x+y*64,color);
        if(stroke!=null)send("paintc",stroke);
        return true;
    }
    void paintScreen(GuiGraphicsExtractor g){
        int c=cell(),x=width/2-32*c;
        g.centeredText(font,"Хамелеон   "+Math.max(0,(paintEnd-System.currentTimeMillis())/1000)+" с",width/2,6,LIGHT);
        for(int y=0;y<64;y++)for(int i=0;i<64;){
            int end=i+1;
            while(end<64 && pixels[y*64+i]==pixels[y*64+end])end++;
            if(pixels[y*64+i]!=0)g.fill(x+i*c,22+y*c,x+end*c,22+(y+1)*c,pixels[y*64+i]);
            i=end;
        }
        int sw=Math.min(16,(width-65)/COLORS.length);
        for(int i=0;i<COLORS.length;i++){
            int ink=COLORS[i],xx=6+i*sw;
            if(ink==color)g.fill(xx-1,height-27,xx+sw,height-9,0xff55eeee);
            g.fill(xx,height-26,xx+sw-1,height-10,0xff000000|ink);
            targets.add(new Button(xx,height-26,sw,16,()->color=ink));
        }
        button(g,width-55,height-27,50,"Сброс",false,()->{resetPaint();send("paintc",new byte[]{2});});
    }
    void plain(GuiGraphicsExtractor g){
        targets.clear();g.fill(0,0,width,height,0xa0081020);
        if(kind.equals("paint")){paintScreen(g);return;}
        String[] labels={"Встать","Стойка","Звезда","Лечь","Куб"};
        for(int i=0;i<labels.length;i++){
            int p=i;
            button(g,width/2-70,height/2-50+20*i,140,labels[i],false,()->{
                var player=Minecraft.getInstance().player;
                if(player!=null){
                    send("posec",ByteBuffer.allocate(5).put((byte)p).putFloat(player.getYRot()).array());
                    String name=player.getGameProfile().name().toLowerCase(Locale.ROOT);
                    if(p==0){poses.remove(name);angles.remove(name);}
                    else {poses.put(name,p);angles.put(name,player.getYRot());}
                }
                onClose();
            });
        }
    }
}
