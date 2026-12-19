package honoka.loader26;

import java.util.*;
import java.util.concurrent.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.net.InetSocketAddress;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.*;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.texture.*;
import net.minecraft.core.ClientAsset;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.*;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.util.LightCoordsUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.textures.FilterMode;

public final class Panels {
    static final Map<String,PlayerSkin> skins = new ConcurrentHashMap<>();
    /** PNG скинов по имени (строчными) — холст раскраски «Хамелеона» берёт свой (Paint.ensureCanvas) */
    static final Map<String,byte[]> pngs = new ConcurrentHashMap<>();
    static final Map<Long,PanelData.Panel> panels = new LinkedHashMap<>();
    static final Map<Identifier,TextureResources> textures = new HashMap<>();
    static final ThreadPoolExecutor decoder = new ThreadPoolExecutor(1,1,15,TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(32),r -> {Thread t=new Thread(r,"Honoka images");t.setDaemon(true);return t;},
        new ThreadPoolExecutor.DiscardPolicy());
    static volatile long generation;
    static final Queue<Object> ready = new ArrayBlockingQueue<>(32);

    /** Login is once per connection. Respawns retain the server-side skin. */
    public static void sendSkin(){
        var mc=Minecraft.getInstance();
        var listener=mc.getConnection();
        // свой сервер (Auth.trusted): тот же хост на любом порту, список лаунчера, цели Transfer — иначе после перехода скин пропадал
        if(listener==null || !Auth.trusted(listener.getConnection().getRemoteAddress(),System.getenv()))return;
        var dir=mc.gameDirectory.toPath().resolve("mc189");
        var file=dir.resolve("skin.png");
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))return;
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){
            var body=PanelData.uploadBody(in.readNBytes(31996),Files.isRegularFile(dir.resolve("skin_slim")));
            Channels.send("skin",body);
            Log.line("свой скин отправлен: "+body.length+" байт");
        }catch(IOException|RuntimeException ex){
            Log.error("свой скин "+file,ex);
        }
    }

    public static void receive(Identifier channel,FriendlyByteBuf buf){
        if(Channels.receive(channel,buf))return;
        if(channel.toString().equals("honoka:model")){NpcModels.receive(buf);return;}
        boolean skin=channel.toString().equals("honoka:skin");
        if(!skin && !channel.toString().equals("honoka:panel"))return;
        int n=buf.readableBytes();
        Log.often("in:"+channel.getPath(),"<- "+channel+" "+n+" байт");
        if(n<1 || n>524288){Log.line("<- "+channel+" "+n+" байт ОТБРОШЕН (размер)");return;}
        long gen=generation;
        byte[] data=new byte[n];
        buf.getBytes(buf.readerIndex(),data);
        decoder.execute(()->{
            try {
                Object result=skin?PanelData.skin(data):PanelData.panel(data);
                synchronized(ready){if(gen==generation)ready.offer(result);}
            } catch(Throwable e){ Log.error("разбор "+channel+" ("+n+" байт: "+Channels.preview(data)+")",e); }
        });
    }

    static void release(Identifier id){
        var old=textures.remove(id);
        if(old!=null){
            Minecraft.getInstance().getTextureManager().release(id);
            old.close();
        }
    }

    public static void clear(){
        synchronized(ready){generation++;ready.clear();decoder.getQueue().clear();}
        Minecraft.getInstance().execute(()->{
            Channels.clear();
            NpcModels.reset();
            panels.clear();
            born.clear();
            skins.clear();pngs.clear();
            for(var id:List.copyOf(textures.keySet()))release(id);
        });
    }

    static void upload(Identifier id,byte[] png) throws IOException {
        release(id);
        try(var img=NativeImage.read(png)){
            var tex=TextureResources.from2dImage(id::toString,img);
            textures.put(id,tex);
            Minecraft.getInstance().getTextureManager().registerProvider(id,new ExternalTextureProvider(tex));
        }
    }

    /** smooth — LINEAR (сглаженные слои и шрифт, как в 1.8.9), иначе NEAREST; край — по краю, без повтора */
    static void upload(Identifier id,byte[] png,boolean smooth) throws IOException {
        release(id);
        try(var img=NativeImage.read(png)){
            var tex=TextureResources.from2dImage(id::toString,img,
                RenderSystem.getSamplerCache().getClampToEdge(smooth?FilterMode.LINEAR:FilterMode.NEAREST));
            textures.put(id,tex);
            Minecraft.getInstance().getTextureManager().registerProvider(id,new ExternalTextureProvider(tex));
        }
    }

    static Identifier panelId(long id){return Identifier.parse("honoka:panel/"+Long.toUnsignedString(id));}
    /** страница холста: 0 — тот же id, что у обычной панели */
    static Identifier panelId(long id,int page){return page==0?panelId(id):Identifier.parse("honoka:panel/"+Long.toUnsignedString(id)+"/"+page);}
    static void releasePanel(long id){
        var old=panels.remove(id);
        int n=old==null?1:old.board()!=null?old.board().pages().length:old.look()!=null?old.look().pages().length:1;
        for(int i=0;i<n;i++)release(panelId(id,i));
    }
    /** когда панель пришла — от этого считаются движение и смена страниц */
    static final Map<Long,Long> born=new HashMap<>();
    static void accept(Object event) throws IOException {
        if(event instanceof PanelData.Skin s){
            if(skins.size()>=256 && !skins.containsKey(s.name()))return;
            var id=Identifier.parse("honoka:skin/"+s.name().toLowerCase(Locale.ROOT));
            upload(id,s.png());
            pngs.put(s.name().toLowerCase(Locale.ROOT),s.png());
            Log.line("скин "+s.name()+(s.slim()?" (slim)":"")+" загружен");
            skins.put(s.name(),PlayerSkin.insecure(new ClientAsset.ResourceTexture(id,id),null,null,
                s.slim()?PlayerModelType.SLIM:PlayerModelType.WIDE));
        }else if(event instanceof PanelData.Panel p){
            if(p.png()==null){releasePanel(p.id());born.remove(p.id());Log.line("панель "+p.id()+" скрыта");return;}
            if(panels.size()>=32 && !panels.containsKey(p.id())){Log.line("панель "+p.id()+" не показана: уже 32");return;}
            releasePanel(p.id());
            try{
                if(p.board()!=null)for(int i=0;i<p.board().pages().length;i++)upload(panelId(p.id(),i),p.board().pages()[i],p.board().smooth()[i]);
                else for(int i=0;i<p.look().pages().length;i++)upload(panelId(p.id(),i),p.look().pages()[i].png(),p.look().pages()[i].smooth());
            }catch(IOException|RuntimeException e){
                for(int i=0;i<PanelData.BOARD_PAGES;i++)release(panelId(p.id(),i)); // недогруженные страницы не копятся
                throw e;
            }
            panels.put(p.id(),p);
            born.putIfAbsent(p.id(),System.currentTimeMillis());
            Log.line("панель "+p.id()+(p.board()!=null?" (холст, страниц "+p.board().pages().length+")":" (страниц "+p.look().pages().length+")")
                +" "+p.width()+"×"+p.height()+" в "+Math.round(p.x())+" "+Math.round(p.y())+" "+Math.round(p.z()));
        }
    }

    public static PlayerSkin skin(PlayerSkin fallback,PlayerInfo info){
        PlayerSkin s=skins.getOrDefault(info.getProfile().name(),fallback);
        PlayerSkin live=Paint.liveSkin(info,s); // раскраска «Хамелеона»: себя видно сразу (W2-cham-ui)
        return live!=null?live:s;
    }

    /** Очередь картинок и HUD canvas — в слое интерфейса; сами голограммы — в мире ({@link #world}). */
    public static void draw(GuiGraphicsExtractor gui){
        for(int i=0;i<4;i++){
            Object event=ready.poll();
            if(event==null)break;
            try{accept(event);}catch(Throwable e){Log.error("текстура "+event.getClass().getSimpleName(),e);}
        }
        // F1: очередь выше разбираем всегда (скины грузятся), HUD не рисуем; голограммы в мире видны, как в 1.8.9
        if(Minecraft.getInstance().gui.hud.isHidden())return;
        Channels.hud(gui);
    }

    /** свой порядок подачи на каждую голограмму (у ванили заняты 0 и 1): дальние раньше ближних — внутри одного
     *  порядка прозрачные подачи группируются по текстуре и порядок теряется */
    static final int ORDER=100;
    /** светятся сами — как с выключенной картой освещения в 1.8.9 */
    static final int LIGHT=LightCoordsUtil.FULL_BRIGHT;
    static final Random rnd=new Random();

    /** Голограммы в проходе мира, после сущностей (правка panelsWorld, LevelRenderer.submitEntities) — как
     *  Holo.render и World.draw 1.8.9 в конце renderEntities: глубина проверяется (стены закрывают), руку игра рисует
     *  позже поверх очищенной глубины. Поза — от камеры, поворот вида добавляет конвейер. */
    public static void world(PoseStack pose,LevelRenderState level,SubmitNodeCollector out){
        try{RegionMap.world(pose,level,out);}catch(RuntimeException e){Log.often("regions","границы регионов: "+e);} // Borders 1.8.9 — тот же проход
        if(panels.isEmpty())return;
        var cam=level.cameraRenderState;
        if(cam==null || cam.pos==null)return;
        var at=cam.pos;
        var order=new ArrayList<>(panels.values());
        order.sort(Comparator.comparingDouble(p->-at.distanceToSqr(p.x(),p.y(),p.z())));
        long now=System.currentTimeMillis();
        for(int i=0;i<order.size();i++){
            var p=order.get(i);
            pose.pushPose();
            try{
                var to=out.order(ORDER+i);
                if(p.board()!=null)board(pose,to,p,cam,now);
                else if(p.look()!=null)simple(pose,to,p,cam,now);
            }catch(RuntimeException e){Log.often("panel:"+p.id(),"панель "+p.id()+": "+e);}
            finally{pose.popPose();} // перекос стека уронит игру в checkPoseStack
        }
    }

    /** Простая панель — Holo.draw 1.8.9: дальше 160 блоков нет, анимации, страницы, billboard full/y/fixed. */
    static void simple(PoseStack pose,OrderedSubmitNodeCollector out,PanelData.Panel p,CameraRenderState cam,long now){
        var l=p.look();
        double dx=p.x()-cam.pos.x,dy=p.y()-cam.pos.y,dz=p.z()-cam.pos.z;
        if(dx*dx+dy*dy+dz*dz>160*160)return;
        double t=(now-born.getOrDefault(p.id(),now))/1000.0;
        double[] an=PanelData.anims(l.anims(),t,rnd),pg=PanelData.simplePage(l.pages().length,l.pageTime(),t);
        double a=an[3]*pg[1]; // opacity уже в картинке
        if(a<=.004)return;
        int at=(int)pg[0];
        var page=l.pages()[at];
        pose.mulPose(PanelData.simplePose(l,dx,dy+an[0],dz,an[1],page.px()*an[2],cam.yRot,cam.xRot));
        quad(out,pose,panelId(p.id(),at),(float)-page.left(),(float)-page.top(),(float)(page.w()-page.left()),
            (float)(page.h()-page.top()),a,l.through());
    }

    /** Холст — World.one 1.8.9: дальность и таяние за последние 20 %, движение, страницы, look, back, roll. */
    static void board(PoseStack pose,OrderedSubmitNodeCollector out,PanelData.Panel p,CameraRenderState cam,long now){
        var b=p.board();
        double dx=p.x()-cam.pos.x,dy=p.y()-cam.pos.y,dz=p.z()-cam.pos.z,d=Math.sqrt(dx*dx+dy*dy+dz*dz);
        if(d>b.range())return;
        double a=b.alpha()*Math.min(1,(b.range()-d)/(b.range()*.2));
        double t=(now-born.getOrDefault(p.id(),now))/1000.0;
        double[] mv=PanelData.move(b,t),pg=PanelData.boardPage(b,t);
        a*=pg[1];
        if(a<=.004)return;
        var m=PanelData.boardPose(b,p.center(),dx,dy+mv[0],dz,mv[1],mv[2]/b.ppb(),cam.yRot,cam.xRot);
        if(m==null)return; // сзади при back none
        pose.mulPose(m);
        // картинка страницы покрывает точки холста left…right × top…bottom — один квадрат, без нарезки
        float s=(float)pg[2];
        quad(out,pose,panelId(p.id(),(int)pg[0]),(float)b.left()+s,(float)b.top(),(float)b.right()+s,(float)b.bottom(),a,b.through());
    }

    /** Квадрат с картинкой: текстовый конвейер ванили (как карта в рамке) — с глубиной и сдвигом к камере
     *  (glPolygonOffset 1.8.9), through — без глубины. Две обмотки: отсечение граней оставит ту, что к камере
     *  (в 1.8.9 GL_CULL_FACE выключен — обратная сторона видна). */
    static void quad(OrderedSubmitNodeCollector out,PoseStack pose,Identifier tex,float x0,float y0,float x1,float y1,double a,boolean through){
        int c=(int)Math.round(Math.clamp(a,0,1)*255)<<24|0xFFFFFF;
        out.submitCustomGeometry(pose,through?RenderTypes.textSeeThrough(tex):RenderTypes.textPolygonOffset(tex),(pp,v)->{
            vertex(v,pp,x0,y0,0,0,c);vertex(v,pp,x0,y1,0,1,c);vertex(v,pp,x1,y1,1,1,c);vertex(v,pp,x1,y0,1,0,c);
            vertex(v,pp,x1,y0,1,0,c);vertex(v,pp,x1,y1,1,1,c);vertex(v,pp,x0,y1,0,1,c);vertex(v,pp,x0,y0,0,0,c);
        });
    }
    static void vertex(VertexConsumer v,PoseStack.Pose pp,float x,float y,float u,float w,int c){
        v.addVertex(pp,x,y,0).setColor(c).setUv(u,w).setLight(LIGHT);
    }
}
