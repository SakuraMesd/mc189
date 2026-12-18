package honoka.loader26;

import com.google.gson.*;
import java.util.*;
import java.nio.ByteBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import static honoka.loader26.Channels.*;

final class ModuleScreen extends Screen {
    private static final int LIGHT=0xfff1f5ff, MUTED=0xffa4afc8, ACTIVE=0xff215c67, BG=0xff121929;
    private static final int[] COLORS={0xffffff,0x151515,0x9e9e9e,0x754d31,0xcfa373,0x42762c,0x95c163,0x2789ab,0x495597,0x8c4eb4,0xc74438,0xe29d37};
    final String kind,id;
    JsonObject data;
    String selected,tab;
    int offset,color=0x42762c;
    record Button(int x,int y,int w,int h,Runnable run){}
    final List<Button> targets=new ArrayList<>();

    ModuleScreen(String kind,JsonObject data){
        super(Component.literal(get(data,"title","Honoka")));
        this.kind=kind;this.data=data;id=get(data,"id",kind.equals("canvas")?"menu":kind);
        tab=get(data,"tab","");selected=get(data,"selected","");
    }
    static void show(String kind,JsonObject data){
        var gui=Minecraft.getInstance().gui;
        if(gui.screen() instanceof ModuleScreen old && old.kind.equals(kind) && old.id.equals(get(data,"id",kind.equals("canvas")?"menu":kind))){
            old.data=data;old.selected=get(data,"selected",old.selected);
            if(get(data,"force_tab","false").equals("true"))old.tab=get(data,"tab","");
        }else if(gui.screen()==null || gui.screen() instanceof ModuleScreen)gui.setScreen(new ModuleScreen(kind,data));
    }
    static void close(String kind,String id){
        var gui=Minecraft.getInstance().gui;
        if(gui.screen() instanceof ModuleScreen m && m.kind.equals(kind) && (id.isEmpty() || id.equals(m.id)))gui.setScreen(null);
    }
    @Override public boolean isPauseScreen(){return false;}
    @Override public void onClose(){
        if(kind.equals("ui"))send("uic",ui(4,id));
        if(kind.equals("canvas"))send("canvasc",Channels.canvas(3,id));
        super.onClose();
    }
    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice){
        if(e.button()!=0)return false;
        if(kind.equals("paint") && paint(e.x(),e.y()))return true;
        for(int i=targets.size()-1;i>=0;i--){
            Button b=targets.get(i);
            if(e.x()>=b.x && e.x()<b.x+b.w && e.y()>=b.y && e.y()<b.y+b.h){b.run.run();return true;}
        }
        return false;
    }
    @Override public boolean mouseDragged(MouseButtonEvent e,double dx,double dy){
        return kind.equals("paint") && e.button()==0 && paint(e.x(),e.y());
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        offset=Math.max(0,offset-(int)Math.signum(dy));return true;
    }
    static int argb(String hex,int fallback){
        try{
            String s=hex.replace("#","");
            return (int)Long.parseLong(s,16) | (s.length()==6?0xff000000:0);
        }catch(NumberFormatException e){return fallback;}
    }
    static List<JsonObject> objects(JsonObject o,String key){
        List<JsonObject> list=new ArrayList<>();
        if(o.has(key) && o.get(key).isJsonArray())for(var e:o.getAsJsonArray(key)){
            if(e.isJsonObject())list.add(e.getAsJsonObject());
            if(list.size()==500)break;
        }
        return list;
    }
    void button(GuiGraphicsExtractor g,int x,int y,int w,String label,boolean active,Runnable click){
        if(w<6)return;
        g.fill(x,y,x+w,y+17,active?ACTIVE:0xff27324a);
        g.text(font,font.plainSubstrByWidth(label,w-6),x+3,y+4,click==null?MUTED:LIGHT);
        if(click!=null)targets.add(new Button(x,y,w,17,click));
    }
    void list(GuiGraphicsExtractor g){
        boolean mode=kind.equals("modes");
        int w=Math.min(width-20,450),x=(width-w)/2,y=15;
        g.fill(x-5,8,x+w+5,height-8,BG);
        g.text(font,get(data,"title",mode?"Режимы":"Honoka"),x,y,LIGHT);
        String meta=get(data,"subtitle","");
        if(mode)meta="В сети  "+get(data,"online","—")+(data.has("currency")?"      Баланс  "+get(data,"currency",""):"");
        g.text(font,font.plainSubstrByWidth(meta,w),x,y+12,MUTED);
        y+=27;
        var tabs=objects(data,"tabs");
        if(!tabs.isEmpty()){
            int tw=w/tabs.size(),tx=x;
            for(var t:tabs){
                button(g,tx,y,tw-2,get(t,"label",""),flag(t,"active",false),()->send("uic",ui(3,id,"tab:"+get(t,"id",""),selected)));
                tx+=tw;
            }
            y+=20;
        }
        var rows=objects(data,mode?"modes":"items");
        int step=mode?32:20;
        int visible=Math.max(1,(height-38-y)/step);
        offset=Math.clamp(offset,0,Math.max(0,rows.size()-visible));
        int rw=mode?w:w/2;
        if(rows.isEmpty())g.text(font,get(data,"empty","—"),x,y,MUTED);
        for(int i=offset;i<Math.min(rows.size(),offset+visible);i++){
            var r=rows.get(i);
            String key=get(r,mode?"id":"key","");
            int top=y+step*(i-offset);
            if(mode){
                boolean locked=flag(r,"locked",false);
                int accent=locked?MUTED:argb(get(r,"color",""),0xff71ddcd);
                String badge=get(r,"badge_text",get(r,"badge",""));
                String right=(locked?"Закрыто  ":"")+badge+"  "+get(r,"online","");
                right=font.plainSubstrByWidth(right,w/2);
                int rightX=x+w-7-font.width(right);
                g.fill(x,top,x+w,top+29,locked?0xff1a2030:0xff23314a);
                g.fill(x,top,x+2,top+29,accent);
                g.text(font,font.plainSubstrByWidth(get(r,"name",key),Math.max(1,rightX-x-12)),x+7,top+4,locked?MUTED:LIGHT);
                g.text(font,right,rightX,top+4,accent);
                g.text(font,font.plainSubstrByWidth(get(r,"desc",""),w-14),x+7,top+16,MUTED);
                if(!locked && !key.isBlank())targets.add(new Button(x,top,w,29,()->{send("modesc",utf(key));close(kind,id);}));
            }else{
                String label=get(r,"title",key)+"  "+get(r,"right","")+" "+get(r,"sub","");
                button(g,x,top,rw-2,label,selected.equals(key),()->{selected=key;send("uic",ui(2,id,key));});
            }
        }
        if(!mode && data.has("detail") && data.get("detail").isJsonObject()){
            var d=data.getAsJsonObject("detail");
            List<String> info=new ArrayList<>(List.of(get(d,"title",""),get(d,"subtitle","")));
            if(d.has("rows") && d.get("rows").isJsonArray())for(var e:d.getAsJsonArray("rows")){
                if(!e.isJsonArray())continue;
                var r=e.getAsJsonArray();
                if(r.size()>=2 && r.get(0).isJsonPrimitive() && r.get(1).isJsonPrimitive())
                    info.add(r.get(0).getAsString()+"  "+r.get(1).getAsString());
            }
            for(var b:objects(d,"bars"))info.add(get(b,"label","")+" "+get(b,"value","")+"/"+get(b,"max",""));
            for(var s:objects(d,"slots"))info.add(get(s,"label","")+" "+get(s,"value",""));
            info.add(get(d,"text",""));
            for(String line:info){
                if(y>height-50)break;
                g.text(font,font.plainSubstrByWidth(line,rw-8),x+rw+4,y,LIGHT);y+=12;
            }
        }
        var actions=objects(data,"buttons");
        for(var a:actions){
            String key=get(a,"id","");
            int bw=w/actions.size();
            button(g,x,height-31,bw-2,get(a,"label",key),get(a,"style","").equals("primary"),
                !flag(a,"enabled",true)?null:()->{if(key.equals("close"))onClose();else send("uic",ui(3,id,key,selected));});
            x+=bw;
        }
    }
    static boolean flag(JsonObject o,String key,boolean def){return Boolean.parseBoolean(get(o,key,""+def));}
    static void pixelArt(GuiGraphicsExtractor g,JsonObject e,int x,int y,int width){
        if(!e.has("rows") || !e.get("rows").isJsonArray() || !e.has("pal") || !e.get("pal").isJsonObject())return;
        var pal=e.getAsJsonObject("pal");
        var rows=e.getAsJsonArray("rows");
        int cols=1;
        for(int i=0;i<Math.min(64,rows.size());i++)if(rows.get(i).isJsonPrimitive())
            cols=Math.max(cols,Math.min(64,rows.get(i).getAsString().length()));
        float pitch=width>0?(float)width/cols:1;
        for(int i=0;i<Math.min(64,rows.size());i++){
            if(!rows.get(i).isJsonPrimitive())continue;
            String row=rows.get(i).getAsString();
            for(int a=0;a<Math.min(64,row.length());){
                int b=a+1;
                while(b<Math.min(64,row.length()) && row.charAt(a)==row.charAt(b))b++;
                int color=argb(get(pal,String.valueOf(row.charAt(a)),""),0);
                if(color!=0)g.fill(x+Math.round(pitch*a),y+Math.round(pitch*i),
                    x+Math.round(pitch*b),y+Math.round(pitch*(i+1)),color);
                a=b;
            }
        }
    }
    static void canvas(GuiGraphicsExtractor g,JsonObject o,String tab,ModuleScreen screen){
        var font=Minecraft.getInstance().font;
        double w=Math.max(40,num(o,"w",640)),h=Math.max(40,num(o,"h",360));
        double k=Math.min(g.guiWidth()/w,g.guiHeight()/h);
        int left=(int)((g.guiWidth()-w*k)/2),top=(int)((g.guiHeight()-h*k)/2);
        int index=0,artCount=0;
        for(var e:objects(o,"els")){
            String el=get(e,"id","el"+index++),group=get(e,"tab","");
            if(!group.isEmpty() && !group.equals(tab))continue;
            int x=left+(int)(num(e,"x",0)*k),y=top+(int)(num(e,"y",0)*k);
            int a=(int)(num(e,"w",0)*k),b=(int)(num(e,"h",0)*k);
            int color=argb(get(e,"color",""),0xff304566);
            String type=get(e,"type","rect"),action=get(e,"action",""),text=get(e,"text","");
            if(type.equals("pixels")){
                if(artCount++<16)pixelArt(g,e,x,y,a);
                continue;
            }
            if(type.equals("image"))CanvasImages.draw(g,get(e,"img",""),x,y,a,b);
            else if(type.equals("line")){
                float dx=(float)((num(e,"x2",0)-num(e,"x",0))*k),dy=(float)((num(e,"y2",0)-num(e,"y",0))*k);
                g.pose().pushMatrix().translate(x,y).rotate((float)Math.atan2(dy,dx));
                g.fill(0,0,(int)Math.hypot(dx,dy),Math.max(1,(int)(num(e,"border",1)*k)),color);
                g.pose().popMatrix();
            }else if(!type.equals("text") && a>0 && b>0)g.fill(x,y,x+a,y+b,type.equals("bar")?0xff10131a:color);
            if(type.equals("bar")){
                double ratio=Math.clamp(num(e,"value",0)/Math.max(1,num(e,"max",1)),0,1);
                g.fill(x,y,x+(int)(ratio*a),y+b,color);
            }
            if(!text.isEmpty()){
                float scale=(float)Math.clamp(num(e,"size",9)*k/9,.4,6);
                int textWidth=(int)(font.width(text)*scale);
                int tx=switch(get(e,"align",type.equals("button")?"center":"left")){
                    case "center"->x+(a-textWidth)/2;case "right"->x+a-textWidth;default->x;};
                g.pose().pushMatrix().translate(tx,y+Math.max(0,(b-9*scale)/2)).scale(scale);
                g.text(font,text,0,0,argb(get(e,"text_color",""),type.equals("text")?argb(get(e,"color",""),LIGHT):LIGHT));
                g.pose().popMatrix();
            }
            if(screen!=null && !action.isEmpty() && flag(e,"enabled",true))
                screen.targets.add(new Button(x,y,a,b,()->{
                    if(action.startsWith("tab:"))screen.tab=action.substring(4);
                    else if(action.equals("close"))screen.onClose();
                    else{
                        JsonObject click=new JsonObject();click.addProperty("menu",screen.id);click.addProperty("el",el);
                        send("canvasc",Channels.canvas(2,click.toString()));
                    }
                }));
        }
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
    @Override public void extractRenderState(GuiGraphicsExtractor g){
        targets.clear();g.fill(0,0,width,height,0xa0081020);
        switch(kind){
            case "canvas"->canvas(g,data,tab,this);
            case "paint"->paintScreen(g);
            case "pose"->{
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
            default->list(g);
        }
    }
}
