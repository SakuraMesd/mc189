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
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.*;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import honoka.loader26.kit.GL11;
import honoka.loader26.mods.holo.InWorld;

public final class Panels {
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
        try{
            var body=Skins.mine(dir); // скин и плащ из лаунчера (W2-cape)
            if(body==null)return;
            Channels.send("skin",body);
            Log.line("свой скин и плащ отправлены: "+body.length+" байт");
        }catch(IOException|RuntimeException ex){
            Log.error("свой скин "+dir,ex);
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
                Object result=skin?Skins.parse(data):PanelData.panel(data);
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
            live.clear();
            InWorld.free();
            for(var id:kitIds.values())Minecraft.getInstance().getTextureManager().release(id);
            kitIds.clear();types.clear();
            Skins.clear();pngs.clear();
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

    /** что рисуется у панели (mods/holo InWorld: простая или холст) */
    static final Map<Long,Object> live=new HashMap<>();
    /** когда панель пришла — от этого считаются движение, анимации, видео и смена страниц */
    static final Map<Long,Long> born=new HashMap<>();
    static void accept(Object event) throws IOException {
        if(event instanceof Skins.Entry s){
            Skins.accept(s);
        }else if(event instanceof PanelData.Panel p){
            if(p.style()==null){panels.remove(p.id());live.remove(p.id());born.remove(p.id());Log.line("панель "+p.id()+" скрыта");return;}
            if(panels.size()>=32 && !panels.containsKey(p.id())){Log.line("панель "+p.id()+" не показана: уже 32");return;}
            live.put(p.id(),InWorld.make(p.style(),p.images()));
            panels.put(p.id(),p);
            born.putIfAbsent(p.id(),System.currentTimeMillis());
            Log.line("панель "+p.id()+(p.board()!=null?" (холст, страниц "+p.board().pages()+")":" (страниц "+p.look().pages()+")")
                +" в "+Math.round(p.x())+" "+Math.round(p.y())+" "+Math.round(p.z()));
        }
    }

    public static PlayerSkin skin(PlayerSkin fallback,PlayerInfo info){
        PlayerSkin s=Skins.apply(fallback,info.getProfile().name());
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
        int[] next={ORDER};
        for(int i=0;i<order.size();i++){
            var p=order.get(i);
            pose.pushPose();
            try{
                if(!live.containsKey(p.id()))continue;
                if(p.board()!=null)board(pose,out,p,cam,now,next);
                else if(p.look()!=null)simple(pose,out,p,cam,now,next);
            }catch(RuntimeException e){Log.often("panel:"+p.id(),"панель "+p.id()+": "+e);}
            finally{pose.popPose();} // перекос стека уронит игру в checkPoseStack
        }
    }

    /** Простая панель — Holo.draw 1.8.9: дальше 160 блоков нет, анимации, страницы, billboard full/y/fixed. */
    static void simple(PoseStack pose,SubmitNodeCollector out,PanelData.Panel p,CameraRenderState cam,long now,int[] order){
        var l=p.look();
        double dx=p.x()-cam.pos.x,dy=p.y()-cam.pos.y,dz=p.z()-cam.pos.z;
        if(dx*dx+dy*dy+dz*dz>160*160)return;
        double t=(now-born.getOrDefault(p.id(),now))/1000.0;
        double[] an=PanelData.anims(l.anims(),t,rnd),pg=PanelData.simplePage(l.pages(),l.pageTime(),t);
        double a=l.opacity()*an[3]*pg[1];
        if(a<=.004)return;
        double L=.25*p.size()*an[2]; // высота строки в блоках
        pose.mulPose(PanelData.simplePose(l,dx,dy+an[0],dz,an[1],L,cam.yRot,cam.xRot));
        submit(out,pose,InWorld.paint(live.get(p.id()),(int)pg[0],t,a,L),l.through(),order,SIMPLE_DEPTH_CUT);
    }

    /** Холст — World.one 1.8.9: дальность и таяние за последние 20 %, движение, look, back, roll; страницы — Render.board. */
    static void board(PoseStack pose,SubmitNodeCollector out,PanelData.Panel p,CameraRenderState cam,long now,int[] order){
        var b=p.board();
        double dx=p.x()-cam.pos.x,dy=p.y()-cam.pos.y,dz=p.z()-cam.pos.z,d=Math.sqrt(dx*dx+dy*dy+dz*dz);
        if(d>b.range())return;
        double a=b.alpha()*Math.min(1,(b.range()-d)/(b.range()*.2));
        if(a<=.004)return;
        double t=(now-born.getOrDefault(p.id(),now))/1000.0;
        double[] mv=PanelData.move(b,t);
        var m=PanelData.boardPose(b,p.center(),dx,dy+mv[0],dz,mv[1],mv[2]/b.ppb(),cam.yRot,cam.xRot);
        if(m==null)return; // сзади при back none
        pose.mulPose(m);
        submit(out,pose,InWorld.paint(live.get(p.id()),0,t,a,0),b.through(),order,BOARD_DEPTH_CUT);
    }

    // ---------- подача частей рисунка ----------

    /** картинки kit (шрифты, слои, видео) под своими именами для конвейера мира — живые: кадр видео подменяется на месте */
    static final Map<Integer,Identifier> kitIds=new HashMap<>();
    static Identifier kitTex(int id){
        return kitIds.computeIfAbsent(id,k->{
            var i=Identifier.parse("honoka:holo/"+k);
            Minecraft.getInstance().getTextureManager().registerProvider(i,new ExternalTextureProvider(GL11.handle(k),(x,y)->{}));
            return i;
        });
    }

    /**
     * Проходы {@link GL11#passes}: цвет без записи глубины, потом невидимый проход глубины (Holo/World 1.8.9). Части подряд с
     * одной картинкой — одной подачей; смена картинки — следующий порядок (order): внутри порядка подачи группируются по
     * типу и очерёдность фон → тень → буква терялась бы. Без сортировки при выгрузке — как glBegin 1.8.9.
     */
    static void submit(SubmitNodeCollector out,PoseStack pose,List<GL11.Part> parts,boolean through,int[] order,float depthCut){
        for(var run:GL11.passes(parts,through,depthCut)){
            // 20 дек: у юзера буквы «КЕЙС» в штриховку — невидимый проход глубины в 26.4.1 «дерётся» со слоями в той же
            // плоскости. Выключен; вернуть для проверки: -Dhonoka.holoDepth=true (облака/вода тогда не просвечивают).
            if(run.depth()&&!HOLO_DEPTH)continue;
            int t=run.tex()==0?GL11.white():run.tex();
            if(!GL11.ready(t))continue;
            var rt=type(kitTex(t),run.depth()?DEPTH:through?SEE:COLOR);
            if(rt==null)continue; // прохода глубины нет (запасной конвейер) — как раньше, без него
            var ps=run.parts();
            out.order(order[0]++).submitCustomGeometry(pose,rt,(pp,v)->{
                for(var q:ps)for(int k=0;k<q.n();k++)
                    v.addVertex(pp,q.v()[4*k],q.v()[4*k+1],0).setColor(q.c()[k]).setUv(q.v()[4*k+2],q.v()[4*k+3]).setLight(LIGHT);
            });
        }
    }

    /** глубина пишется холстом при alpha > 0,3 (World.paint 1.8.9), простой — фоном не прозрачнее 0,05 (Holo.draw) */
    static final float BOARD_DEPTH_CUT=.3f,SIMPLE_DEPTH_CUT=.05f;
    static final boolean HOLO_DEPTH=Boolean.getBoolean("honoka.holoDepth");
    static final int COLOR=0,SEE=1,DEPTH=2;

    /**
     * Свой конвейер (как GL 1.8.9 у Holo/World: без тумана, отбрасываются только совсем прозрачные точки — alpha 0, в 1.8.9
     * glAlphaFunc 0,004; без отсечения граней — обратная сторона видна): шейдер position_tex_color ванили. COLOR — цвет с
     * проверкой глубины со сдвигом к камере (glPolygonOffset 1.8.9), но БЕЗ записи глубины (glDepthMask false 1.8.9);
     * DEPTH — только глубина (glColorMask false); SEE — through, без глубины. Не вышло — текстовый ванили (без DEPTH).
     */
    static final Map<String,RenderType> types=new HashMap<>();
    static RenderPipeline[] pipes;
    static java.lang.reflect.Method create;
    static final String[] TYPE_NAMES={"honoka_holo","honoka_holo_see_through","honoka_holo_depth"};
    static RenderType type(Identifier tex,int kind){
        return types.computeIfAbsent(tex+"|"+kind,k->{
            try{
                if(pipes==null)pipes=new RenderPipeline[]{pipe(COLOR),pipe(SEE),pipe(DEPTH)};
                if(create==null){create=RenderType.class.getDeclaredMethod("create",String.class,RenderSetup.class);create.setAccessible(true);}
                var setup=RenderSetup.nonOitBuilder(pipes[kind]).withTexture("Sampler0",tex).createRenderSetup();
                return (RenderType)create.invoke(null,TYPE_NAMES[kind],setup);
            }catch(ReflectiveOperationException|RuntimeException e){
                Log.often("holo-pipe","свой конвейер голограмм: "+e+" — текстовый ванили");
                return kind==DEPTH?null:kind==SEE?RenderTypes.textSeeThrough(tex):RenderTypes.textPolygonOffset(tex);
            }
        });
    }
    static RenderPipeline pipe(int kind){
        return RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
            .withBindGroupLayout(BindGroupLayouts.PROJECTION).withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
            .withVertexShader("core/position_tex_color").withFragmentShader("core/position_tex_color")
            .withPrimitiveTopology(PrimitiveTopology.QUADS).withVertexBinding(0,DefaultVertexFormat.POSITION_TEX_COLOR)
            .withColorTargetState(kind==DEPTH?new ColorTargetState(Optional.empty(),ColorTargetState.WRITE_NONE):new ColorTargetState(BlendFunction.TRANSLUCENT))
            .withDepthStencilState(kind==SEE?Optional.empty():Optional.of(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL,kind==DEPTH,1f,10f)))
            .withCull(false)
            .withLocation(Identifier.parse("honoka:pipeline/"+(kind==SEE?"holo_see_through":kind==DEPTH?"holo_depth":"holo"))).build();
    }
}
