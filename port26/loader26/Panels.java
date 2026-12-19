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
import net.minecraft.world.phys.Vec3;

public final class Panels {
    static final Map<String,PlayerSkin> skins = new ConcurrentHashMap<>();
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
        if(listener==null || !(listener.getConnection().getRemoteAddress() instanceof InetSocketAddress peer)
            || peer.isUnresolved() || !peer.getAddress().getHostAddress().equals(System.getenv("HOKA26_IP"))
            || !Integer.toString(peer.getPort()).equals(System.getenv("HOKA26_PORT")))return;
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
            panels.clear();
            born.clear();
            skins.clear();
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

    static Identifier panelId(long id){return Identifier.parse("honoka:panel/"+Long.toUnsignedString(id));}
    /** страница холста: 0 — тот же id, что у обычной панели */
    static Identifier panelId(long id,int page){return page==0?panelId(id):Identifier.parse("honoka:panel/"+Long.toUnsignedString(id)+"/"+page);}
    static void releasePanel(long id){
        var old=panels.remove(id);
        int n=old!=null && old.board()!=null?old.board().pages().length:1;
        for(int i=0;i<n;i++)release(panelId(id,i));
    }
    /** когда панель пришла — от этого считаются движение и смена страниц */
    static final Map<Long,Long> born=new HashMap<>();
    static void accept(Object event) throws IOException {
        if(event instanceof PanelData.Skin s){
            if(skins.size()>=256 && !skins.containsKey(s.name()))return;
            var id=Identifier.parse("honoka:skin/"+s.name().toLowerCase(Locale.ROOT));
            upload(id,s.png());
            Log.line("скин "+s.name()+(s.slim()?" (slim)":"")+" загружен");
            skins.put(s.name(),PlayerSkin.insecure(new ClientAsset.ResourceTexture(id,id),null,null,
                s.slim()?PlayerModelType.SLIM:PlayerModelType.WIDE));
        }else if(event instanceof PanelData.Panel p){
            if(p.png()==null){releasePanel(p.id());born.remove(p.id());Log.line("панель "+p.id()+" скрыта");return;}
            if(panels.size()>=32 && !panels.containsKey(p.id())){Log.line("панель "+p.id()+" не показана: уже 32");return;}
            releasePanel(p.id());
            if(p.board()!=null)for(int i=0;i<p.board().pages().length;i++)upload(panelId(p.id(),i),p.board().pages()[i]);
            else upload(panelId(p.id()),p.png());
            panels.put(p.id(),p);
            born.putIfAbsent(p.id(),System.currentTimeMillis());
            Log.line("панель "+p.id()+(p.board()!=null?" (холст, страниц "+p.board().pages().length+")":"")
                +" "+p.width()+"×"+p.height()+" в "+Math.round(p.x())+" "+Math.round(p.y())+" "+Math.round(p.z()));
        }
    }

    public static PlayerSkin skin(PlayerSkin fallback,PlayerInfo info){
        return skins.getOrDefault(info.getProfile().name(),fallback);
    }

    public static void draw(GuiGraphicsExtractor gui){
        for(int i=0;i<4;i++){
            Object event=ready.poll();
            if(event==null)break;
            try{accept(event);}catch(Throwable e){Log.error("текстура "+event.getClass().getSimpleName(),e);}
        }
        // F1: очередь выше разбираем всегда (скины грузятся), а сами панели и HUD не рисуем
        var mc=Minecraft.getInstance();
        if(mc.gui.hud.isHidden())return;
        Channels.hud(gui);
        if(panels.isEmpty())return;
        var renderer=mc.gameRenderer;
        var camera=renderer.mainCamera();
        var projection=camera.getViewRotationProjectionMatrix(new org.joml.Matrix4f());
        // дальние раньше ближних: ближняя панель ложится сверху
        var order=new ArrayList<>(panels.values());
        var cam=camera.position();
        order.sort(Comparator.comparingDouble(p->-cam.distanceToSqr(p.x(),p.y(),p.z())));
        for(var p:order){
            if(p.board()!=null){
                try{board(gui,p,camera,projection);}catch(RuntimeException e){Log.often("board:"+p.id(),"холст "+p.id()+": "+e);}
                continue;
            }
            Vec3 delta=new Vec3(p.x(),p.y(),p.z()).subtract(camera.position());
            if(delta.lengthSqr()>128*128)continue;
            var point=projection.transform(new org.joml.Vector4f(delta.toVector3f(),1));
            if(point.w<.15f)continue;
            double pixels=gui.guiHeight()*projection.getRow(1,new org.joml.Vector4f()).length()*.5/point.w*p.size()/160;
            int w=(int)Math.round(p.width()*pixels), h=(int)Math.round(p.height()*pixels);
            if(w<1 || h<1)continue;
            int x=(int)((1+point.x/point.w)*gui.guiWidth()/2)-w/2;
            int y=(int)((1-point.y/point.w)*gui.guiHeight()/2)-(p.center()?h/2:h);
            gui.blit(GuiPipeline.TEXTURED,panelId(p.id()),x,y,0,0,w,h,p.width(),p.height(),p.width(),p.height());
        }
    }

    /** Холст в мире: углы проецируются на экран, картинка рисуется кусками (сетка до 8×8) с аффинным
     *  переносом каждого — так перспектива почти верна. Как World.one 1.8.9: yaw/pitch/roll, look, back, move, range. */
    static void board(GuiGraphicsExtractor gui,PanelData.Panel p,net.minecraft.client.Camera camera,org.joml.Matrix4f projection){
        var b=p.board();
        var cam=camera.position();
        double dx=p.x()-cam.x,dy=p.y()-cam.y,dz=p.z()-cam.z,d=Math.sqrt(dx*dx+dy*dy+dz*dz);
        if(d>b.range())return;
        double a=b.alpha()*Math.min(1,(b.range()-d)/(b.range()*.2));
        double t=(System.currentTimeMillis()-born.getOrDefault(p.id(),0L))/1000.0,q=t*b.moveSpeed(),spin=0,k=1;
        switch(b.move()){
            case "bob" -> dy+=Math.sin(q*Math.PI)*.12*b.moveAmount();
            case "spin" -> spin=q*90;
            case "sway" -> spin=Math.sin(q*Math.PI*.5)*20*b.moveAmount();
            case "pulse" -> k=1+Math.sin(q*Math.PI)*.06*b.moveAmount();
            default -> {}
        }
        // страницы: по pageTime, со смягчением на стыке (fade)
        int n=b.pages().length,page=0;
        if(n>1){
            double c=t/b.pageTime(),f=(c-Math.floor(c))*b.pageTime();
            page=(int)Math.floorMod((long)Math.floor(c),n);
            a*=Math.min(1,Math.min(f,b.pageTime()-f)/Math.min(.35,b.pageTime()/4));
        }
        if(a<=.004)return;
        double yaw,pitch;
        boolean behind;
        if(b.look().equals("fixed")){
            yaw=b.yaw()+spin;pitch=b.pitch();
            double y=Math.toRadians(yaw),pr=Math.toRadians(pitch);
            behind=-(dx*Math.cos(pr)*Math.sin(y)+dy*Math.sin(pr)-dz*Math.cos(pr)*Math.cos(y))<0;
        }else{
            yaw=camera.yRot()-spin;pitch=b.look().equals("full")?camera.xRot():0;
            behind=Math.cos(Math.toRadians(spin))<0;
        }
        if(behind && b.back().equals("none"))return;
        double y=Math.toRadians(yaw),pr=Math.toRadians(pitch),roll=Math.toRadians(-b.roll());
        // оси холста в мире: вправо (x) и вверх (y), как glRotated(-yaw,Y)·glRotated(pitch,X) в 1.8.9
        double rx=Math.cos(y),rz=Math.sin(y);
        double ux=-Math.sin(y)*Math.sin(pr),uy=Math.cos(pr),uz=Math.cos(y)*Math.sin(pr);
        double sx=(behind && b.back().equals("read")?1:-1)*k,sy=k;
        // точка голограммы — середина холста по x, по y — середина или низ (anchor)
        double cx=b.bw()/2,cy=p.center()?b.bh()/2:b.bh(),ppb=b.ppb();
        // узел картинки (доли 0..1) → точка на экране {x, y, w}; w — глубина (до камеры по взгляду)
        final double fsx=sx,fsy=sy,fdx=dx,fdy=dy,fdz=dz,fcx=cx,fcy=cy;
        java.util.function.BiFunction<Double,Double,float[]> at=(fu,fv)->{
            double cu=b.left()+(b.right()-b.left())*fu,cv=b.top()+(b.bottom()-b.top())*fv;
            double lx=(cu/ppb-fcx)*fsx,ly=(fcy-cv/ppb)*fsy;
            double px=lx*Math.cos(roll)-ly*Math.sin(roll),py=lx*Math.sin(roll)+ly*Math.cos(roll);
            var v=projection.transform(new org.joml.Vector4f((float)(fdx+px*rx+py*ux),(float)(fdy+py*uy),(float)(fdz+px*rz+py*uz),1));
            return new float[]{(1+v.x/v.w)*gui.guiWidth()/2f,(1-v.y/v.w)*gui.guiHeight()/2f,v.w};
        };
        int grid=d<3?8:d<8?6:d<20?4:2;
        int tw=p.width(),th=p.height(),color=((int)Math.round(a*255)<<24)|0xffffff;
        var id=panelId(p.id(),page);
        for(int j=0;j<grid;j++)for(int i=0;i<grid;i++)
            piece(gui,id,at,tw,th,color,(double)i/grid,(double)(i+1)/grid,(double)j/grid,(double)(j+1)/grid,0);
    }

    /** Ближе к камере, чем NEAR (по взгляду), кусок не рисуется: его проекция уходит в бесконечность. */
    static final float NEAR=.1f;

    /** Кусок холста [u0,u1]×[v0,v1] (доли картинки): плоский параллелограмм верен, только пока углы на близкой глубине —
     *  иначе (край панели у самой камеры) он вытягивается в полосу через весь экран. Тогда — делим на 4, до 5 раз. */
    static void piece(GuiGraphicsExtractor gui,net.minecraft.resources.Identifier id,java.util.function.BiFunction<Double,Double,float[]> at,
                      int tw,int th,int color,double u0,double u1,double v0,double v1,int depth){
        float[] tl=at.apply(u0,v0),tr=at.apply(u1,v0),bl=at.apply(u0,v1),br=at.apply(u1,v1);
        float wmin=Math.min(Math.min(tl[2],tr[2]),Math.min(bl[2],br[2])),wmax=Math.max(Math.max(tl[2],tr[2]),Math.max(bl[2],br[2]));
        if(wmax<NEAR)return; // весь позади камеры
        int pu0=(int)Math.round(tw*u0),pu1=(int)Math.round(tw*u1),pv0=(int)Math.round(th*v0),pv1=(int)Math.round(th*v1);
        boolean split=wmin<NEAR || wmax>wmin*1.25f;
        if(split && depth<5 && (pu1-pu0>=2 || pv1-pv0>=2)){
            double um=(u0+u1)/2,vm=(v0+v1)/2;
            piece(gui,id,at,tw,th,color,u0,um,v0,vm,depth+1);piece(gui,id,at,tw,th,color,um,u1,v0,vm,depth+1);
            piece(gui,id,at,tw,th,color,u0,um,vm,v1,depth+1);piece(gui,id,at,tw,th,color,um,u1,vm,v1,depth+1);
            return;
        }
        if(wmin<NEAR)return; // мелкий кусок, пересекающий плоскость камеры, — не рисовать
        // страховка: кусок, раздутый далеко за экран, — не рисовать (полоса хуже дырки)
        float lim=4f*Math.max(gui.guiWidth(),gui.guiHeight());
        for(float[] c:new float[][]{tl,tr,bl,br})if(Math.abs(c[0])>lim || Math.abs(c[1])>lim)return;
        int cw=pu1-pu0,ch=pv1-pv0;
        if(cw<1 || ch<1)return;
        // оси куска — средние противоположных рёбер, середина — средняя четырёх углов: швы между кусками меньше
        float ax=(tr[0]-tl[0]+br[0]-bl[0])/2/cw,ay=(tr[1]-tl[1]+br[1]-bl[1])/2/cw;
        float bx=(bl[0]-tl[0]+br[0]-tr[0])/2/ch,by=(bl[1]-tl[1]+br[1]-tr[1])/2/ch;
        float ox=(tl[0]+tr[0]+bl[0]+br[0])/4-(ax*cw+bx*ch)/2,oy=(tl[1]+tr[1]+bl[1]+br[1])/4-(ay*cw+by*ch)/2;
        gui.pose().pushMatrix();
        gui.pose().mul(new org.joml.Matrix3x2f(ax,ay,bx,by,ox,oy));
        gui.blit(GuiPipeline.TEXTURED,id,0,0,pu0,pv0,cw,ch,cw,ch,tw,th,color);
        gui.pose().popMatrix();
    }
}
