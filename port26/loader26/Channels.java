package honoka.loader26;

import com.google.gson.*;
import java.util.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.*;

public final class Channels {
    static final Set<String> IN=Set.of("hobuild","horeset","regions","roles","npced","standed","holoed","headl","ed","editsel","asset","npcbox","modes","modesopen","ui","canvas","toast","round","arena","pose","scale","paint","transfer","switchno","tpsoon");
    static final Set<String> OUT=Set.of("hohello","regions","roles","npced","standed","holoed","headq","ed","editsel","modesc","uic","canvasc","posec","paintc","modelc");
    static final Map<String,AABB> boxes=new HashMap<>();
    static final Map<String,Float> scales=new ConcurrentHashMap<>();
    static final Map<String,Integer> poses=new ConcurrentHashMap<>();
    static final Map<String,Float> angles=new ConcurrentHashMap<>();
    static final AtomicInteger pending=new AtomicInteger();
    static String toast="";
    static long toastEnd,paintEnd;
    static boolean arena;
    static JsonObject modes,canvasHud;
    static final int[] pixels=new int[4096];

    // Match modules/chameleon/src/paint.rs exactly, including the unpaintable outer layer.
    static void resetPaint(){
        Arrays.fill(pixels,0);
        for(int[] part:new int[][]{{0,0,8,8,8},{16,16,8,12,4},{40,16,4,12,4},
                {0,16,4,12,4},{16,48,4,12,4},{32,48,4,12,4}}){
            int u=part[0],v=part[1],w=part[2],h=part[3],d=part[4];
            for(int[] f:new int[][]{{u+d,v,w,d},{u+d+w,v,w,d},{u,v+d,d,h},
                    {u+d,v+d,w,h},{u+d+w,v+d,d,h},{u+2*d+w,v+d,w,h}}){
                for(int y=0;y<f[3];y++)for(int x=0;x<f[2];x++){
                    boolean edge=x==0 || y==0 || x==f[2]-1 || y==f[3]-1;
                    pixels[(f[1]+y)*64+f[0]+x]=edge?0xffd6d6d6:0xfff6f6f6;
                }
            }
        }
        pixels[12*64+10]=pixels[12*64+13]=0xffbcbcbc;
    }
    static byte[] stroke(int index,int rgb){
        int value=0xff000000|rgb;
        if(index<0 || index>=pixels.length || pixels[index]==0 || pixels[index]==value)return null;
        pixels[index]=value;
        return ByteBuffer.allocate(8).put((byte)1).putShort((short)1).putShort((short)index)
            .put((byte)(rgb>>16)).put((byte)(rgb>>8)).put((byte)rgb).array();
    }

    /** Привет загрузчика серверу: [1] (Admin.hello, строитель) + метка выпуска build26.txt — сервер сверяет её с
     *  client_build26.txt и старому клиенту отвечает «перезапусти лаунчер» (docs/CLIENT-UPDATES.md «Версия у сервера»). */
    static byte[] helloBody(){
        byte[] a=Admin.hello(), l=utf(build());
        byte[] r=Arrays.copyOf(a,a.length+l.length);
        System.arraycopy(l,0,r,a.length,l.length);
        return r;
    }
    static String build;
    /** Метка выпуска этого загрузчика (/build26.txt в jar, кладёт resources.py); нет — пусто. */
    static String build(){
        if(build==null){
            try(var in=Channels.class.getResourceAsStream("/build26.txt")){
                build=in==null?"":new String(in.readAllBytes(),StandardCharsets.UTF_8).trim();
            }catch(java.io.IOException e){build="";}
            if(build.length()>64)build=build.substring(0,64);
        }
        return build;
    }
    static boolean outgoing(String channel){return channel.equals("skin") || OUT.contains(channel);}
    record Raw(Identifier id,byte[] body) implements CustomPacketPayload {
        public Type<Raw> type(){return new Type<>(id);}
    }
    @SuppressWarnings({"rawtypes","unchecked"})
    public static StreamCodec codec(StreamCodec fallback,Identifier id){
        if(!"honoka".equals(id.getNamespace()) || !outgoing(id.getPath()))return fallback;
        return StreamCodec.<FriendlyByteBuf,CustomPacketPayload>of((buf,payload)->{
            if(payload instanceof Raw r && r.id.equals(id) && r.body.length<=32767)buf.writeBytes(r.body);
            else fallback.encode(buf,payload);
        },buf->(CustomPacketPayload)fallback.decode(buf));
    }
    static void send(String channel,byte[] body){
        var connection=Minecraft.getInstance().getConnection();
        if(connection!=null && outgoing(channel) && body.length<=32767){
            Log.often("out:"+channel,"-> honoka:"+channel+" "+body.length+" байт");
            connection.send(new ServerboundCustomPayloadPacket(new Raw(Identifier.parse("honoka:"+channel),body)));
        }else Log.often("drop:"+channel,"-> honoka:"+channel+" НЕ отправлен ("+(connection==null?"нет соединения":
            !outgoing(channel)?"канал не в списке OUT":"больше 32767 байт: "+body.length)+")");
    }
    static byte[] utf(String text){return text.getBytes(StandardCharsets.UTF_8);}
    static byte[] canvas(int op,String text){
        byte[] raw=utf(text);
        return ByteBuffer.allocate(1+raw.length).put((byte)op).put(raw).array();
    }
    static byte[] ui(int op,String... args){
        var b=new FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        try{
            b.writeByte(op);
            for(String s:args)b.writeUtf(s,30000);
            byte[] data=new byte[b.readableBytes()];
            b.readBytes(data);
            return data;
        }finally{b.release();}
    }

    static boolean receive(Identifier channel,FriendlyByteBuf buf){
        String tag=channel.getPath();
        if(!channel.getNamespace().equals("honoka") || !IN.contains(tag))return false;
        int n=buf.readableBytes();
        if(n>262144 || pending.get()>=(Admin.multipart(tag)?256:64)){
            Log.often("skip:"+tag,"<- honoka:"+tag+" "+n+" байт ПРОПУЩЕН ("+(n>262144?"больше 256 КиБ":"очередь полна: "+pending.get())+")");
            return true;
        }
        byte[] b=new byte[n];
        buf.getBytes(buf.readerIndex(),b);
        Log.often("in:"+tag,"<- honoka:"+tag+" "+n+" байт");
        pending.incrementAndGet();
        Minecraft.getInstance().execute(()->{
            // битый пакет модуля отбрасываем, но не молча
            try{handle(tag,b);}catch(Throwable e){Log.error("разбор honoka:"+tag+" ("+n+" байт: "+preview(b)+")",e);}
            finally{pending.decrementAndGet();}
        });
        return true;
    }
    /** Начало пакета для журнала: текст как есть, иначе hex. */
    static String preview(byte[] b){
        int n=Math.min(b.length,160);
        String t=new String(b,0,n,StandardCharsets.UTF_8);
        boolean text=t.chars().allMatch(c->c>=32 || c=='\n' || c=='\t');
        return (text?t:HexFormat.of().formatHex(b,0,Math.min(n,48)))+(b.length>n?"…":"");
    }
    static String get(JsonObject o,String k,String d){
        return o!=null && o.has(k) && o.get(k).isJsonPrimitive()?o.get(k).getAsString():d;
    }
    static double num(JsonObject o,String k,double d){
        try{double v=Double.parseDouble(get(o,k,""));return Double.isFinite(v)?Math.clamp(v,-10000,10000):d;}
        catch(NumberFormatException e){return d;}
    }
    static JsonObject json(String s){return JsonParser.parseString(s).getAsJsonObject();}
    static void clear(){
        Admin.reset();Editor.reset();
        CanvasImages.clear();boxes.clear();scales.clear();poses.clear();angles.clear();toastEnd=paintEnd=0;
        arena=false;modes=canvasHud=null;HudCanvas.set(null);Toasts.reset();resetPaint();
    }
    static void handle(String tag,byte[] b){
        long now=System.currentTimeMillis();
        if(Admin.handle(tag,b))return;
        if(Transfer.handle(tag,b))return; // переход между режимами, плавная смена мира
        if(tag.equals("ed") || tag.equals("editsel")){Editor.update(tag,b);return;}
        if(tag.equals("asset")){CanvasImages.part(b);return;}
        if(tag.equals("arena")){arena=b.length>0 && b[0]==1;return;}
        if(tag.equals("modesopen") && b.length==0){if(modes!=null)ModuleScreen.showModes(modes);return;}
        if(tag.equals("canvas") || tag.equals("ui")){
            if(b.length==0)return;
            int op=b[0]&255;
            String value;
            if(tag.equals("ui")){
                if(op!=1 && op!=2)return;
                var buf=new FriendlyByteBuf(io.netty.buffer.Unpooled.wrappedBuffer(b));
                try{buf.readByte();value=buf.readUtf(30000);}finally{buf.release();}
            }else{
                value=new String(b,1,b.length-1,StandardCharsets.UTF_8);
                if(op==5)hello();
                if(op==6){canvasHud=value.isBlank()?null:json(value);HudCanvas.set(canvasHud);}
            }
            // окна как в 1.8.9: холст — CanvasView, окно сервера — ListView (ModuleScreen их показывает)
            if(op==1){if(tag.equals("ui"))ModuleScreen.showUi(value);else ModuleScreen.showCanvas(value);}
            if(op==2){if(tag.equals("ui"))ModuleScreen.closeUi(value);else ModuleScreen.closeCanvas(value);}
            return;
        }
        // оповещения и раунд — как Notices 1.8.9 (Toasts)
        if(tag.equals("toast")){Toasts.onPayload(b);return;}
        if(tag.equals("round")){Toasts.onRound(b);return;}
        var o=json(new String(b,StandardCharsets.UTF_8));
        String name=get(o,"name","").toLowerCase(Locale.ROOT);
        switch(tag){
            case "npcbox" -> updateBoxes(o);
            case "modes","modesopen" -> {
                if(o.has("close")){modes=null;ModuleScreen.closeWin(ModesView.INSTANCE);}
                else {modes=o;ModuleScreen.showModes(o);}
            }
            case "paint" -> {
                if("open".equals(get(o,"op",""))){
                    paintEnd=now+1000L*(long)num(o,"secs",60); resetPaint();
                }else{paintEnd=0;ModuleScreen.close("paint");}
            }
            case "scale" -> {
                float s=(float)num(o,"scale",1);
                if(s==1)scales.remove(name);
                else if(s>.05 && s<=4 && scales.size()<512)scales.put(name,s);
            }
            case "pose" -> {
                int p=(int)num(o,"pose",0);
                if(p==0){poses.remove(name);angles.remove(name);}
                else if(p>0 && p<=4 && poses.size()<512){poses.put(name,p);angles.put(name,(float)num(o,"yaw",0));}
            }
        }
    }

    static void updateBoxes(JsonObject o){
        Map<String,AABB> next=new HashMap<>();
        Map<String,String> modes=new HashMap<>();
        Map<String,Float> rest=new HashMap<>();
        for(var e:o.getAsJsonObject("npcs").entrySet()){
            if(next.size()>=2048)break;
            if(!e.getKey().matches("[0-9]{1,16}"))continue;
            // поворот тела НПС с моделью (NpcTurner)
            if(e.getValue().isJsonObject() && e.getValue().getAsJsonObject().get("yaw") instanceof JsonPrimitive y && y.isNumber())
                rest.put("npc"+e.getKey(),y.getAsFloat());
            var raw=e.getValue().getAsJsonObject().get("hit");
            if(raw==null || !raw.isJsonObject())continue;
            var hit=raw.getAsJsonObject();
            String mode=get(hit,"mode","auto");
            modes.put("npc"+e.getKey(),mode);
            if(!mode.equals("own"))continue;
            double w=num(hit,"w",1),h=num(hit,"h",2),d=num(hit,"d",1);
            double x=num(hit,"x",0),y=num(hit,"y",0),z=num(hit,"z",0);
            if(w<=0||h<=0||d<=0||Math.max(w,Math.max(h,d))>64)continue;
            next.put("npc"+e.getKey(),new AABB(x-w/2,y,z-d/2,x+w/2,y+h,z+d/2));
        }
        boxes.clear();boxes.putAll(next);
        NpcBox.modes.clear();NpcBox.modes.putAll(modes);
        NpcTurner.rest.clear();NpcTurner.rest.putAll(rest);
    }
    public static void pick(float partial){
        if(boxes.isEmpty() && NpcModels.byEid.isEmpty())return;
        var mc=Minecraft.getInstance();
        if(mc.level==null || mc.player==null || mc.getCameraEntity()!=mc.player)return;
        var start=mc.player.getEyePosition(partial);
        double reach=mc.player.entityInteractionRange();
        var end=start.add(mc.player.getViewVector(partial).scale(reach));
        double best=reach*reach;
        if(mc.hitResult!=null && mc.hitResult.getType()!=HitResult.Type.MISS)
            best=Math.min(best,start.distanceToSqr(mc.hitResult.getLocation()));
        for(var npc:mc.level.players()){
            if(npc==mc.player || npc.isRemoved())continue;
            var offset=NpcBox.zone(npc); // own, auto по модели; null — обычная
            if(offset==null)continue;
            var zone=offset.move(npc.position());
            var hit=zone.contains(start)?start:zone.clip(start,end).orElse(null);
            if(hit==null || start.distanceToSqr(hit)>=best)continue;
            best=start.distanceToSqr(hit);
            mc.hitResult=new EntityHitResult(npc,hit);
            mc.crosshairPickEntity=npc;
        }
    }
    public static void hello(){Admin.reset();Editor.reset();send("hohello",helloBody());send("ed",new byte[]{0});send("canvasc",new byte[]{0,1});}
    public static void key(int action,KeyEvent e){
        if(action!=1)return;
        var mc=Minecraft.getInstance();
        if(mc.player==null || mc.gui.screen()!=null)return;
        if(Editor.open(e.key()))return;
        if(e.key()==90 && System.currentTimeMillis()<paintEnd)ModuleScreen.show("paint");
        if(e.key()==88 && arena)ModuleScreen.show("pose");
    }
    public static float scale(float original,LivingEntity entity){
        if(scales.isEmpty() || !(entity instanceof Player p) || p.getGameProfile()==null)return original;
        return scales.getOrDefault(p.getGameProfile().name().toLowerCase(Locale.ROOT),original);
    }
    public static void shadow(net.minecraft.client.renderer.entity.state.EntityRenderState state){
        if(arena && state instanceof AvatarRenderState){state.shadowPieces.clear();state.shadowRadius=0;}
    }
    public static void yaw(AvatarRenderState state){
        var level=Minecraft.getInstance().level;
        if(!angles.isEmpty() && level!=null && level.getEntity(state.id) instanceof Player player){
            Float yaw=angles.get(player.getGameProfile().name().toLowerCase(Locale.ROOT));
            if(yaw!=null){state.bodyRot=yaw;state.yRot=0;}
        }
    }
    public static void pose(PlayerModel model,AvatarRenderState state){
        if(poses.isEmpty())return;
        var level=Minecraft.getInstance().level;
        if(level==null || !(level.getEntity(state.id) instanceof Player player))return;
        int p=poses.getOrDefault(player.getGameProfile().name().toLowerCase(Locale.ROOT),0);
        if(p==0)return;
        var parts=List.of(model.head,model.body,model.rightArm,model.leftArm,model.rightLeg,model.leftLeg);
        float[][] positions=p==4?new float[][]{{0,22,0},{0,12,0},{-1,14,4},{1,14,4},{-2,12,-4},{2,12,-4}}:
            new float[][]{{0,0,0},{0,0,2},{-5,2,2},{5,2,2},{-1.9f,12,2},{1.9f,12,2}};
        for(int i=0;i<6;i++){
            var part=parts.get(i);var v=positions[i];
            part.setPos(v[0],p==3?20+v[2]:v[1],p==3?8-v[1]:v[2]);
            float angle=p==2?switch(i){case 2->2.2f;case 3->-2.2f;case 4->.35f;case 5->-.35f;default->0;}:0;
            part.setRotation(p==3?-1.5707964f:0,0,angle);
        }
    }
    static void hud(GuiGraphicsExtractor gui){
        long now=System.currentTimeMillis();
        if(Minecraft.getInstance().gui.screen()==null || Minecraft.getInstance().gui.screen() instanceof honoka.loader26.kit.WindowScreen)RegionMap.draw(gui); // границы видны и под окнами 1.8.9 (/rg)
        if(Editor.allowed && (Editor.a!=null || Editor.b!=null) && Minecraft.getInstance().gui.screen()==null)new EditView(gui).selection();
        // свой HUD: ошибка рисования не роняет игру — в журнал, HUD выключается до следующего от сервера
        try{HudCanvas.draw(gui);}catch(RuntimeException e){Log.error("HUD canvas",e);HudCanvas.set(null);}
        // сообщение модулей Admin (toast/toastEnd) — тем же оповещением
        if(toastEnd!=0){if(now<toastEnd && !toast.isBlank())Toasts.add("info",toast,"");toastEnd=0;}
        var open=ModuleScreen.current();
        Toasts.draw(gui,open!=null && open.kind.equals("paint"),arena);
    }
}
