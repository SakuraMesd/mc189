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
        }catch(IOException|RuntimeException ex){
            System.err.println("Honoka: invalid or unavailable local skin");
        }
    }

    public static void receive(Identifier channel,FriendlyByteBuf buf){
        if(Channels.receive(channel,buf))return;
        boolean skin=channel.toString().equals("honoka:skin");
        if(!skin && !channel.toString().equals("honoka:panel"))return;
        int n=buf.readableBytes();
        if(n<1 || n>524288)return;
        long gen=generation;
        byte[] data=new byte[n];
        buf.getBytes(buf.readerIndex(),data);
        decoder.execute(()->{
            try {
                Object result=skin?PanelData.skin(data):PanelData.panel(data);
                synchronized(ready){if(gen==generation)ready.offer(result);}
            } catch(IOException|RuntimeException ignored){ /* Invalid server data. */ }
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
    static void accept(Object event) throws IOException {
        if(event instanceof PanelData.Skin s){
            if(skins.size()>=256 && !skins.containsKey(s.name()))return;
            var id=Identifier.parse("honoka:skin/"+s.name().toLowerCase(Locale.ROOT));
            upload(id,s.png());
            skins.put(s.name(),PlayerSkin.insecure(new ClientAsset.ResourceTexture(id,id),null,null,
                s.slim()?PlayerModelType.SLIM:PlayerModelType.WIDE));
        }else if(event instanceof PanelData.Panel p){
            var id=panelId(p.id());
            if(p.png()==null){panels.remove(p.id());release(id);return;}
            if(panels.size()>=32 && !panels.containsKey(p.id()))return;
            upload(id,p.png());
            panels.put(p.id(),p);
        }
    }

    public static PlayerSkin skin(PlayerSkin fallback,PlayerInfo info){
        return skins.getOrDefault(info.getProfile().name(),fallback);
    }

    public static void draw(GuiGraphicsExtractor gui){
        for(int i=0;i<4;i++){
            Object event=ready.poll();
            if(event==null)break;
            try{accept(event);}catch(IOException|RuntimeException e){System.err.println("Honoka texture: "+e.getClass().getSimpleName());}
        }
        Channels.hud(gui);
        if(panels.isEmpty())return;
        var renderer=Minecraft.getInstance().gameRenderer;
        var camera=renderer.mainCamera();
        var projection=camera.getViewRotationProjectionMatrix(new org.joml.Matrix4f());
        for(var p:panels.values()){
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
}
