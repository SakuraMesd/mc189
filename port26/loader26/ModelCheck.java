package honoka.loader26;

import com.google.gson.*;
import com.mojang.serialization.JsonOps;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelDispatcher;
import net.minecraft.client.resources.model.cuboid.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.*;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3f;

final class ModelCheck {
    private static final double[][] CUBE={{0,0,0,1,1,1}};

    static double[][] boxes(VoxelShape shape){
        var list=shape.toAabbs();
        if(list.isEmpty())throw new AssertionError("empty model shape");
        double[][] out=new double[list.size()][];
        for(int i=0;i<list.size();i++){
            var b=list.get(i);
            out[i]=new double[]{b.minX,b.minY,b.minZ,b.maxX,b.maxY,b.maxZ};
            for(int axis=0;axis<3;axis++){
                double lo=out[i][axis],hi=out[i][axis+3];
                if(!(0<=lo && lo<hi && hi<=1))throw new AssertionError(b);
            }
        }
        return out;
    }

    // Export the actual registered collision shapes after all state IDs have been checked.
    static void serverShapes(Path path,boolean generate)throws IOException{
        var states=new TreeMap<Integer,BlockState>();
        for(var e:Own.entries())if(e.kind().equals("model")){
            var block=BuiltInRegistries.BLOCK.getValue(Identifier.parse(e.name()));
            for(var s:block.getStateDefinition().getPossibleStates()){
                if(states.put(Block.getId(s),s)!=null)throw new AssertionError(s);
            }
        }
        if(states.size()!=68)throw new AssertionError(states.size());
        var gson=new Gson();
        if(generate){
            var lines=new StringJoiner(",\n","{\n","\n}\n");
            states.forEach((id,s)->{
                var collision=boxes(s.getCollisionShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO));
                if(!Arrays.deepEquals(collision,CUBE))
                    lines.add("  \""+id+"\": "+gson.toJson(collision));
            });
            Files.writeString(path,lines.toString());
        }
        var file=JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        int entries=file.size();
        for(var entry:states.entrySet()){
            var state=entry.getValue();
            var value=file.remove(entry.getKey().toString());
            double[][] saved=value==null?CUBE:gson.fromJson(value,double[][].class);
            if(value!=null && Arrays.deepEquals(saved,CUBE))throw new AssertionError("explicit cube "+state);
            if(!Arrays.deepEquals(saved,boxes(state.getShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO))) ||
               !Arrays.deepEquals(saved,boxes(state.getCollisionShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO))))
                throw new AssertionError("server shape mismatch "+entry);
        }
        if(!file.isEmpty() || entries!=44)throw new AssertionError("unexpected shapes "+file);
        System.out.println("own_shapes26.json entries="+entries+" states="+states.size());
    }

    static Reader read(PackResources pack,String path)throws IOException{
        var resource=pack.getResource(PackType.CLIENT_RESOURCES,Identifier.parse("honoka:"+path+".json"));
        if(resource==null)throw new AssertionError(path);
        return new InputStreamReader(resource.get(),StandardCharsets.UTF_8);
    }
    static void same(AABB box,Vector3f lo,Vector3f hi,String name){
        if(Math.abs(box.minX-lo.x)>1e-5 || Math.abs(box.minY-lo.y)>1e-5 || Math.abs(box.minZ-lo.z)>1e-5 ||
           Math.abs(box.maxX-hi.x)>1e-5 || Math.abs(box.maxY-hi.y)>1e-5 || Math.abs(box.maxZ-hi.z)>1e-5)
            throw new AssertionError(name+" "+box+" expected "+lo+" / "+hi);
    }
    static void run(PackResources pack)throws IOException{
        int count=0,total=0,variants=0,smaller=0,big=0;
        for(var e:Own.entries()){
            if(!e.kind().equals("model"))continue;
            String name=Identifier.parse(e.name()).getPath();
            var block=BuiltInRegistries.BLOCK.getValue(Identifier.parse(e.name()));
            CuboidModel model;
            try(var in=read(pack,"models/block/"+name)){model=CuboidModel.fromStream(in);}
            if(!(model.geometry() instanceof UnbakedCuboidGeometry geometry) || geometry.elements().isEmpty())
                throw new AssertionError(name);
            JsonObject state,textures;
            try(var in=read(pack,"blockstates/"+name)){state=JsonParser.parseReader(in).getAsJsonObject();}
            try(var in=read(pack,"models/block/"+name)){textures=JsonParser.parseReader(in).getAsJsonObject().getAsJsonObject("textures");}
            var dispatcher=BlockStateModelDispatcher.CODEC.parse(JsonOps.INSTANCE,state).getOrThrow();
            var models=dispatcher.instantiate(block.getStateDefinition(),()->name);
            if(models.size()!=4)throw new AssertionError(name);
            for(var texture:textures.entrySet()){
                var id=Identifier.parse(texture.getValue().getAsString()).withPrefix("textures/").withSuffix(".png");
                var resource=pack.getResource(PackType.CLIENT_RESOURCES,id);
                if(resource==null)throw new AssertionError(id);
                try(var in=resource.get()){if(javax.imageio.ImageIO.read(in)==null)throw new AssertionError(id);}
            }
            for(var element:geometry.elements())for(var face:element.faces().values()){
                if(!face.texture().startsWith("#") || !textures.has(face.texture().substring(1)) || face.uvs()==null)
                    throw new AssertionError(name+" "+face);
            }
            for(var s:block.getStateDefinition().getPossibleStates()){
                String facing=s.getValue(BlockStateProperties.HORIZONTAL_FACING).getSerializedName();
                var variant=state.getAsJsonObject("variants").getAsJsonObject("facing="+facing);
                int turns=java.util.List.of("north","east","south","west").indexOf(facing);
                if(!models.containsKey(s) || variant.get("y").getAsInt()!=turns*90 ||
                   !variant.get("model").getAsString().equals("honoka:block/"+name))throw new AssertionError(s);
                // Rebuild bounds from the game's decoded transforms, independently of the Python generator.
                var lo=new Vector3f(1);var hi=new Vector3f(0);
                for(var element:geometry.elements())for(int i=0;i<8;i++){
                    var a=element.from();var b=element.to();
                    var v=new Vector3f((i&1)==0?a.x():b.x(),(i&2)==0?a.y():b.y(),(i&4)==0?a.z():b.z()).div(16);
                    if(element.rotation()!=null){
                        var r=element.rotation();
                        r.transform().transformPosition(v.sub(r.origin())).add(r.origin());
                    }
                    for(int t=0;t<turns;t++)v.set(1-v.z,v.y,v.x);
                    lo.min(v);hi.max(v);
                }
                // 1.8.9: модель в полный размер — шесть больших свисают дальше рамки, которую 26 разрешала (−1…2 блока)
                if(turns==0 && (lo.x<-1||lo.y<-1||lo.z<-1||hi.x>2||hi.y>2||hi.z>2))big++;
                lo.max(new Vector3f(0));hi.min(new Vector3f(1));
                var shape=s.getShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).bounds();
                same(shape,lo,hi,name+"/"+facing);
                same(s.getCollisionShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).bounds(),lo,hi,name+"/"+facing);
                if(shape.getXsize()*shape.getYsize()*shape.getZsize()<.999)smaller++;
                variants++;
            }
            count++;total+=geometry.elements().size();
        }
        if(count!=17 || variants!=68 || smaller!=44 || big!=6)throw new AssertionError(count+" "+variants+" "+smaller+" "+big);
        System.out.println("Blockbench models="+count+" elements="+total+" variants="+variants+" reduced shapes="+smaller+" full-size big="+big);
        look();
    }

    /** Свойства своих блоков — как в 1.8.9 (loader Blocks.java, Mc189Block/Plant/Model): свечение, гашение света,
     *  закрытие соседей, форма растений, твёрдость и звук по материалу. */
    static String n0(Own.Entry e){return e.name();}
    // В 1.8.9 afh.j — «stone» с громкостью 1 и высотой 1.5. В 26 это именно metal,
    // у stone те же записи dig/stone и step/stone, но тон 1.0.
    static void metalSound() {
        String key = Own.sound("metal").identifier().getPath();
        try (var stream = ModelCheck.class.getResourceAsStream("/data/minecraft/block_sound_set/" + key + ".json")) {
            if (stream == null) throw new AssertionError("Нет набора звуков " + key);
            var set = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            if (set.get("pitch").getAsFloat() != 1.5f || (set.has("volume") && set.get("volume").getAsFloat()!=1f))
                throw new AssertionError("Неверный тон или громкость металла");
            for (String action : List.of("break","hit","step","place","fall")) {
                if (!set.get(action + "_sound").getAsString().equals("minecraft:block.metal." + action))
                    throw new AssertionError("Звук металла " + action);
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    static void look(){
        metalSound();
        var looks=Own.looks();
        int lit=0,clear=0,plants=0;
        if(looks.size()!=Own.entries().length)throw new AssertionError("own_look26.json "+looks.size());
        for(var e:Own.entries()){
            var l=looks.get(e.name());
            var block=BuiltInRegistries.BLOCK.getValue(Identifier.parse(e.name()));
            // звук — по материалу 1.8.9 (Blocks.java MATS: metal → soundTypeMetal, plant → soundTypeGrass, rock → soundTypeStone)
            var sound=switch(l.mat()){case "metal"->"metal";case "plant"->"grass";case "rock"->"stone";default->throw new AssertionError(l.mat());};
            if(!Own.sound(l.mat()).identifier().getPath().equals(sound))throw new AssertionError(n0(e)+" sound table");
            for(var s:block.getStateDefinition().getPossibleStates()){
                String n=e.name()+" "+s;
                if(s.getLightEmission()!=l.light())throw new AssertionError(n+" light "+s.getLightEmission()+" want "+l.light());
                if(s.getSounds().isEmpty() || !s.getSounds().get().identifier().getPath().equals(sound))throw new AssertionError(n+" sound "+s.getSounds());
                if(s.getDestroySpeed(EmptyBlockGetter.INSTANCE,BlockPos.ZERO)!=Own.hardness(l))throw new AssertionError(n+" hardness");
                boolean translucent=e.kind().equals("cube") && l.layer().equals("translucent");
                if(e.kind().equals("cube") && !translucent){
                    // сплошной куб 1.8.9: isOpaqueCube, lightOpacity 255
                    if(!s.canOcclude() || !s.isSolidRender() || s.getLightDampening()!=15 || s.propagatesSkylightDown())throw new AssertionError(n+" cube");
                }else{
                    // модель, растение, полупрозрачный куб: соседей не закрывает, lightOpacity 0
                    if(s.canOcclude() || s.isSolidRender() || s.getLightDampening()!=0 || !s.propagatesSkylightDown())throw new AssertionError(n+" clear");
                }
                if(translucent){
                    // удушье в 26.x — по тегу causes_suffocation с сервера, здесь только форма
                    if(!Block.isShapeFullBlock(s.getShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO)) || s.getCollisionShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).isEmpty())
                        throw new AssertionError(n+" translucent cube must stay a full block");
                    clear++;
                }
                if(e.kind().equals("plant")){
                    same(s.getShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).bounds(),new Vector3f(.15f,0,.15f),new Vector3f(.85f,.8f,.85f),n);
                    if(!s.getCollisionShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).isEmpty())throw new AssertionError(n+" plant collision");
                    plants++;
                }
                if(l.light()>0)lit++;
            }
        }
        // сверка с mc189_blocks.txt 1.8.9 независимо от генератора: ядро ИИ светит 12, криолёд полупрозрачный
        var core=looks.get("honoka:mc189_ai_core");var ice=looks.get("honoka:mc189_cryo_ice");
        if(core.light()!=12 || !ice.layer().equals("translucent") || !looks.get("honoka:mc189_build_iron").mat().equals("metal"))
            throw new AssertionError("own_look26.json values");
        if(lit!=8 || clear!=1 || plants!=3)throw new AssertionError("lit="+lit+" clear="+clear+" plants="+plants);
        System.out.println("own blocks look as 1.8.9: lit="+lit+" translucent="+clear+" plants="+plants);
    }

    // ---------- модели НПС (W2-npc) ----------

    /**
     * Без окна: оснастки лобби SAO (server26 lobby/rig.rs, `MC26_RIG_OUT=<папка> cargo test lobby_models_convert`) разбираются
     * Rig 26, число треугольников/костей/анимаций и рамка auto (Rig.size) совпадают с 1.8.9 (Rig+Size, npc-expected-189.txt);
     * канал: DATA (zlib + SHA-256), BIND, PLAY (повтор не перезапускает), рамка зоны NpcBox.model; снимок каждой — PNG.
     * args: npcs &lt;папка оснасток&gt; &lt;ожидание&gt; &lt;папка снимков&gt;
     */
    public static void main(String[] a)throws Exception{
        if(a.length<4 || !a[0].equals("npcs"))throw new IllegalArgumentException("ModelCheck npcs <rigs> <expected> <shots>");
        Path dir=Path.of(a[1]),shots=Path.of(a[3]);
        if(!Files.isDirectory(dir))throw new AssertionError("нет оснасток "+dir+" (MC26_RIG_OUT=… cargo test lobby_models_convert)");
        Files.createDirectories(shots);
        int n=0;
        for(String line:Files.readAllLines(Path.of(a[2]))){
            if(line.isBlank())continue;
            String[] f=line.trim().split(" ");
            String name=f[0],anim=f[1].equals("-")?"":f[1];
            byte[] json=Files.readAllBytes(dir.resolve(name+".rig.json"));
            // канал как у сервера: zlib(JSON), хэш — SHA-256 JSON
            var def=new java.util.zip.Deflater(9);def.setInput(json);def.finish();
            var zo=new ByteArrayOutputStream();byte[] buf=new byte[65536];
            while(!def.finished())zo.write(buf,0,def.deflate(buf));
            String sha=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(json));
            Rig r=NpcModels.decode(sha,zo.toByteArray());
            if(r==null)throw new AssertionError(name+": DATA не разобрана");
            if(NpcModels.decode("0".repeat(64),zo.toByteArray())!=null)throw new AssertionError(name+": чужой хэш принят");
            if(r.triangles!=Integer.parseInt(f[2]) || r.bones.size()!=Integer.parseInt(f[3]) || r.anims.size()!=Integer.parseInt(f[4]))
                throw new AssertionError(name+": треугольников/костей/анимаций "+r.triangles+"/"+r.bones.size()+"/"+r.anims.size()+" против 1.8.9 "+f[2]+"/"+f[3]+"/"+f[4]);
            double[] box=r.size(anim);
            for(int i=0;i<6;i++)if(Math.abs(box[i]-Double.parseDouble(f[5+i]))>1e-4)
                throw new AssertionError(name+": рамка auto "+Arrays.toString(box)+" против 1.8.9 "+line);
            // анимация живая: поза меняется во времени (если есть анимация по кругу)
            var idle=r.idle(anim);
            if(idle!=null && idle.len>0 && Arrays.deepEquals(r.pose(idle,0),r.pose(idle,idle.len*0.37f)) && idle.keys.length>0 && idle.keys[0].length>1)
                throw new AssertionError(name+": анимация "+idle.name+" стоит на месте");
            NpcModels.rigs.put(sha,r);
            shot(r,anim,shots.resolve(name+".png"));
            n++;
        }
        // BIND и PLAY
        String sha=NpcModels.rigs.keySet().iterator().next();
        Rig r=NpcModels.rigs.get(sha);
        var o=new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        o.writeByte(3);o.writeInt(-5);o.writeUtf(sha);o.writeFloat(1.5f);o.writeUtf("idle");
        byte[] bind=new byte[o.readableBytes()];o.readBytes(bind);
        NpcModels.handle(bind);
        var b=NpcModels.bound(-5);
        if(b==null || !b.sha.equals(sha) || b.scale!=1.5f || !b.anim.equals("idle"))throw new AssertionError("BIND");
        if(!r.anims.isEmpty()){
            String an=r.anims.get(0).name;
            NpcModels.play(b,an,1000);
            long t0=b.onceT0;
            NpcModels.play(b,an,1000+(long)(r.anims.get(0).len*0.5e9));
            if(b.onceT0!=t0 && r.anims.get(0).len>0)throw new AssertionError("PLAY: идущая анимация перезапущена");
        }
        o.clear();o.writeByte(4);o.writeInt(-5);byte[] un=new byte[5];o.readBytes(un);o.release();
        NpcModels.handle(un);
        if(NpcModels.bound(-5)!=null)throw new AssertionError("UNBIND");
        // зона auto: тонкая модель — не тоньше 0,6, поворот 90° меняет x и z местами
        double[] z=NpcBox.model(new double[]{-1,0,-8,1,16,8},1,90);
        if(Math.abs(z[3]-z[0]-1)>1e-9 || Math.abs(z[5]-z[2]-0.6)>1e-9 || Math.abs(z[4]-1)>1e-9)throw new AssertionError("NpcBox.model "+Arrays.toString(z));
        // поворот тела: за головой только дальше 50°
        float body=0;for(int i=0;i<200;i++)body=NpcTurner.step(body,0,30);
        if(Math.abs(body)>1e-3)throw new AssertionError("NpcTurner 30°: "+body);
        for(int i=0;i<200;i++)body=NpcTurner.step(body,0,120);
        if(Math.abs(body-70)>0.01)throw new AssertionError("NpcTurner 120°: "+body);
        System.out.println("модели НПС как 1.8.9: "+n+" (разбор, треугольники, рамка auto, анимация, BIND/PLAY/UNBIND), снимки в "+shots);
    }

    /** Снимок модели без окна (как RigShot 1.8.9): программный растр, поза idle на 0 с, вид спереди-сбоку, 256×256. */
    static void shot(Rig r,String anim,Path file)throws IOException{
        int W=256;
        var img=new java.awt.image.BufferedImage(W,W,java.awt.image.BufferedImage.TYPE_INT_ARGB);
        float[] depth=new float[W*W];Arrays.fill(depth,Float.NEGATIVE_INFINITY);
        var tex=new java.awt.image.BufferedImage[r.png.length];
        for(int i=0;i<tex.length;i++)tex[i]=javax.imageio.ImageIO.read(new ByteArrayInputStream(r.png[i]));
        float[][] pose=r.pose(r.idle(anim),0);
        double[][] m=new double[r.bones.size()][];
        for(int i=0;i<m.length;i++)r.matrix(i,pose,m);
        double[] box=r.size(anim);
        double cx=(box[0]+box[3])/2,cy=(box[1]+box[4])/2,cz=(box[2]+box[5])/2;
        double span=Math.max(box[3]-box[0],Math.max(box[4]-box[1],box[5]-box[2])),k=W*0.8/Math.max(span,1e-3);
        double ya=Math.toRadians(180+30),c=Math.cos(ya),s=Math.sin(ya); // лицо модели — на −Z: смотрим спереди, чуть сбоку
        for(int bi=0;bi<m.length;bi++){
            if(m[bi]==null || m[bi].length==0)continue;
            var bone=r.bones.get(bi);
            for(int t=0;t<bone.tris.size();t++){
                if(tex[t]==null)continue;
                for(float[] q:bone.tris.get(t)){
                    double[][] p=new double[3][];
                    for(int v=0;v<3;v++){
                        double[] w=new double[3];
                        for(int i=0;i<3;i++)w[i]=m[bi][i*4]*q[v*5]+m[bi][i*4+1]*q[v*5+1]+m[bi][i*4+2]*q[v*5+2]+m[bi][i*4+3];
                        double x=w[0]-cx,y=w[1]-cy,zz=w[2]-cz,rx=x*c+zz*s,rz=zz*c-x*s;
                        p[v]=new double[]{W/2.0-rx*k,W/2.0-y*k,-rz,q[v*5+3],q[v*5+4]};
                    }
                    double nz=Math.abs(q[15]*s+q[17]*c)*0.4+Math.max(0,q[16])*0.3+0.5; // свет по нормали
                    raster(img,depth,p,tex[t],Math.min(1,nz));
                }
            }
        }
        javax.imageio.ImageIO.write(img,"png",file.toFile());
    }
    private static void raster(java.awt.image.BufferedImage img,float[] depth,double[][] p,java.awt.image.BufferedImage tex,double shade){
        int W=img.getWidth();
        double area=(p[1][0]-p[0][0])*(p[2][1]-p[0][1])-(p[2][0]-p[0][0])*(p[1][1]-p[0][1]);
        if(Math.abs(area)<1e-9)return;
        int x0=(int)Math.max(0,Math.floor(Math.min(p[0][0],Math.min(p[1][0],p[2][0])))),x1=(int)Math.min(W-1,Math.ceil(Math.max(p[0][0],Math.max(p[1][0],p[2][0]))));
        int y0=(int)Math.max(0,Math.floor(Math.min(p[0][1],Math.min(p[1][1],p[2][1])))),y1=(int)Math.min(W-1,Math.ceil(Math.max(p[0][1],Math.max(p[1][1],p[2][1]))));
        for(int y=y0;y<=y1;y++)for(int x=x0;x<=x1;x++){
            double px=x+.5,py=y+.5;
            double w0=((p[1][0]-px)*(p[2][1]-py)-(p[2][0]-px)*(p[1][1]-py))/area,w1=((p[2][0]-px)*(p[0][1]-py)-(p[0][0]-px)*(p[2][1]-py))/area,w2=1-w0-w1;
            if(w0<0 || w1<0 || w2<0)continue;
            float z=(float)(w0*p[0][2]+w1*p[1][2]+w2*p[2][2]);
            if(z<=depth[y*W+x])continue;
            double u=w0*p[0][3]+w1*p[1][3]+w2*p[2][3],v=w0*p[0][4]+w1*p[1][4]+w2*p[2][4];
            int argb=tex.getRGB(Math.floorMod((int)Math.floor(u*tex.getWidth()),tex.getWidth()),Math.floorMod((int)Math.floor(v*tex.getHeight()),tex.getHeight()));
            if((argb>>>24)<26)continue; // вырез, как entityCutout
            depth[y*W+x]=z;
            int rr=(int)(((argb>>16)&255)*shade),gg=(int)(((argb>>8)&255)*shade),bb=(int)((argb&255)*shade);
            img.setRGB(x,y,0xFF000000|rr<<16|gg<<8|bb);
        }
    }
}
