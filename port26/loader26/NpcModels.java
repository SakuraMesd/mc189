package honoka.loader26;

import com.mojang.blaze3d.vertex.PoseStack;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.Inflater;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;

/**
 * Модели Blockbench у НПС — перенос NpcModels/Mc189Npc 1.8.9 (docs/LOBBY.md §7). Канал honoka:model (тело MC189|Model):
 * 1 DEF sha — есть такая (нет в кэше — попросить honoka:modelc 1 GET sha); 2 DATA sha, zlib(JSON); 3 BIND i32 eid, sha,
 * f32 масштаб, анимация; 4 UNBIND i32 eid; 5 PLAY i32 eid, анимация — один раз поверх обычной. Кэш — &lt;игра&gt;/mc189/models26/&lt;sha&gt;.rig.
 * Рисуется в проходе мира после сущностей (правка npcModels): тело по повороту NpcTurner, голова за взглядом, idle по кругу.
 */
public final class NpcModels {
    static final class Bind {
        final String sha,anim;
        final float scale;
        final long t0=System.nanoTime();
        /** анимация по клику (5 PLAY): один раз поверх обычной, null — нет */
        volatile String once;
        volatile long onceT0;
        Bind(String sha,float scale,String anim){this.sha=sha;this.scale=scale;this.anim=anim;}
    }

    static final Map<String,Rig> rigs=new ConcurrentHashMap<>();
    static final Set<String> asked=ConcurrentHashMap.newKeySet();
    static final Map<String,Integer> retries=new ConcurrentHashMap<>();
    static final Map<Integer,Bind> byEid=new ConcurrentHashMap<>();
    /** рамки моделей (Size) по sha/анимация — считаются один раз */
    static final Map<String,double[]> sizes=new ConcurrentHashMap<>();
    static final ExecutorService loader=Executors.newSingleThreadExecutor(r->{var t=new Thread(r,"Honoka models");t.setDaemon(true);return t;});

    static Path dir(){return Minecraft.getInstance().gameDirectory.toPath().resolve("mc189/models26");}

    /** Новое подключение: привязки прошлого мира не нужны (модели в памяти остаются). */
    public static void reset(){byEid.clear();asked.clear();NpcTurner.clear();}

    static Bind bound(int eid){return byEid.get(eid);}
    static Rig rig(String sha){return rigs.get(sha);}

    static boolean validSha(String s){return s.length()==64 && s.matches("[0-9a-f]+");}

    /** Разобрать zlib(JSON) и сверить хэш; null — испорчена. */
    static Rig decode(String sha,byte[] z){
        try{
            var inf=new Inflater();
            inf.setInput(z);
            var o=new ByteArrayOutputStream(z.length*4);
            byte[] b=new byte[65536];
            while(!inf.finished()){
                int n=inf.inflate(b);
                if(n==0 && (inf.needsInput() || inf.needsDictionary()))break;
                o.write(b,0,n);
                if(o.size()>32<<20)throw new IllegalArgumentException("больше 32 МБ");
            }
            inf.end();
            byte[] json=o.toByteArray();
            String got=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json));
            if(!got.equals(sha)){Log.line("модель НПС "+sha+": хэш не сошёлся ("+got+")");return null;}
            Rig r=Rig.parse(new String(json,StandardCharsets.UTF_8));
            r.sha=sha;
            Log.line("модель НПС "+sha.substring(0,8)+": костей "+r.bones.size()+", треугольников "+r.triangles+", анимаций "+r.anims.size());
            return r;
        }catch(Exception|StackOverflowError e){
            Log.error("модель НПС "+sha,e);
            return null;
        }
    }

    /** Из Panels.receive (поток сети): копия тела, разбор — в своём потоке, привязки — на потоке игры. */
    static void receive(FriendlyByteBuf buf){
        int n=buf.readableBytes();
        if(n<2 || n>1_100_000)return;
        byte[] d=new byte[n];
        buf.getBytes(buf.readerIndex(),d);
        Log.often("in:model","<- honoka:model op "+d[0]+", "+n+" байт");
        loader.execute(()->{
            try{handle(d);}catch(Exception e){Log.error("разбор honoka:model ("+n+" байт: "+Channels.preview(d)+")",e);}
        });
    }

    static void handle(byte[] d){
        var in=new FriendlyByteBuf(io.netty.buffer.Unpooled.wrappedBuffer(d));
        try{
            int op=in.readByte();
            switch(op){
                case 1->{ // DEF
                    String sha=in.readUtf(64);
                    if(!validSha(sha))return;
                    Rig have=rigs.get(sha);
                    if(have!=null && !have.failed())return;
                    if(have!=null){
                        // не рисовалась — заново (не больше двух раз за запуск)
                        if(retries.merge(sha,1,Integer::sum)>2)return;
                        rigs.remove(sha);
                        Minecraft.getInstance().execute(have::free);
                        asked.remove(sha);
                    }
                    var f=dir().resolve(sha+".rig");
                    if(Files.isRegularFile(f)){
                        try{Rig r=decode(sha,Files.readAllBytes(f));if(r!=null){rigs.put(sha,r);return;}}
                        catch(java.io.IOException e){Log.line("кэш модели "+f+": "+e);}
                    }
                    if(asked.add(sha)){
                        var o=new FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
                        try{
                            o.writeByte(1);o.writeUtf(sha);
                            byte[] b=new byte[o.readableBytes()];o.readBytes(b);
                            Minecraft.getInstance().execute(()->Channels.send("modelc",b));
                        }finally{o.release();}
                    }
                }
                case 2->{ // DATA
                    String sha=in.readUtf(64);
                    if(!validSha(sha))return;
                    byte[] z=new byte[in.readableBytes()];
                    in.readBytes(z);
                    Rig r=decode(sha,z);
                    if(r==null){asked.remove(sha);return;} // испорчена — при следующем DEF попросим снова
                    rigs.put(sha,r);
                    try{
                        Files.createDirectories(dir());
                        var tmp=dir().resolve(sha+".tmp");
                        Files.write(tmp,z);
                        Files.move(tmp,dir().resolve(sha+".rig"),StandardCopyOption.REPLACE_EXISTING);
                    }catch(java.io.IOException e){Log.line("кэш модели: "+e);}
                }
                case 3->{ // BIND
                    int eid=in.readInt();
                    String sha=in.readUtf(64);
                    float scale=in.readFloat();
                    String anim=in.readableBytes()>0?in.readUtf(64):"";
                    if(!(scale>0.01f && scale<64f))scale=1f;
                    byEid.put(eid,new Bind(sha,scale,anim));
                }
                case 4->byEid.remove(in.readInt()); // UNBIND: снова обычный игрок
                case 5->{ // PLAY: анимация по клику; та же ещё идёт — не перезапускать
                    Bind b=byEid.get(in.readInt());
                    String anim=in.readUtf(64);
                    play(b,anim,System.nanoTime());
                }
                default->{}
            }
        }finally{in.release();}
    }

    static void play(Bind b,String anim,long now){
        if(b==null)return;
        Rig r=rigs.get(b.sha);
        Rig.Anim cur=r==null || b.once==null?null:r.anim(b.once);
        boolean running=cur!=null && anim.equals(b.once) && (now-b.onceT0)/1e9f<cur.len;
        if(!running){b.onceT0=now;b.once=anim;}
    }

    /** Анимация и время сейчас (Mc189Npc 1.8.9): по клику — пока идёт, потом снова обычная. */
    static float[][] pose(Rig rig,Bind b,long now){
        Rig.Anim an=rig.idle(b.anim);
        float t=(now-b.t0)/1e9f;
        String once=b.once;
        if(once!=null){
            Rig.Anim oa=rig.anim(once);
            float ot=(now-b.onceT0)/1e9f;
            if(oa!=null && ot<oa.len){an=oa;t=ot;}
            else b.once=null;
        }
        return rig.pose(an,t);
    }

    /** Рамка модели в точках модели (без поворота и масштаба). */
    static double[] size(Rig r,Bind b){return sizes.computeIfAbsent(b.sha+"/"+b.anim,k->r.size(b.anim));}

    /** Проход мира после сущностей (LevelRenderer.submitEntities): все НПС с моделью; отсечение — по дальности, не по кадру. */
    public static void world(PoseStack pose,LevelRenderState level,SubmitNodeCollector out){
        NpcBox.world(pose,level,out);
        if(byEid.isEmpty())return;
        var mc=Minecraft.getInstance();
        var cam=level.cameraRenderState;
        if(mc.level==null || cam==null || cam.pos==null)return;
        float pt=mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        long now=System.nanoTime();
        for(var e:byEid.entrySet()){
            Bind b=e.getValue();
            Rig rig=rigs.get(b.sha);
            if(rig==null || rig.failed() || !(mc.level.getEntity(e.getKey()) instanceof LivingEntity npc))continue;
            if(npc==mc.getCameraEntity() || !npc.shouldRender(cam.pos.x,cam.pos.y,cam.pos.z))continue;
            var at=npc.getPosition(pt);
            float head=Mth.rotLerp(pt,npc.yHeadRotO,npc.yHeadRot);
            float body=NpcTurner.body(npc,head,pt);
            float dy=Mth.wrapDegrees(head-body);
            pose.pushPose();
            try{
                pose.translate(at.x-cam.pos.x,at.y-cam.pos.y,at.z-cam.pos.z);
                pose.rotateDegrees(com.mojang.math.Axis.YP,180f-body); // лицо модели — на север (−Z), как в Blockbench
                float s=b.scale/16f;
                pose.scale(s,s,s);
                int light=mc.getEntityRenderDispatcher().getPackedLightCoords(npc,pt);
                rig.render(pose,out,pose(rig,b,now),-Math.max(-75f,Math.min(75f,dy)),-npc.getXRot(pt),light);
            }finally{pose.popPose();}
        }
    }

    private NpcModels(){}
}
