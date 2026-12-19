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
        if(!file.isEmpty() || entries!=64)throw new AssertionError("unexpected shapes "+file);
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
        int count=0,total=0,variants=0,smaller=0;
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
                lo.max(new Vector3f(0));hi.min(new Vector3f(1));
                var shape=s.getShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).bounds();
                same(shape,lo,hi,name+"/"+facing);
                same(s.getCollisionShape(EmptyBlockGetter.INSTANCE,BlockPos.ZERO).bounds(),lo,hi,name+"/"+facing);
                if(shape.getXsize()*shape.getYsize()*shape.getZsize()<.999)smaller++;
                variants++;
            }
            count++;total+=geometry.elements().size();
        }
        if(count!=17 || variants!=68 || smaller!=64)throw new AssertionError(count+" "+variants+" "+smaller);
        System.out.println("Blockbench models="+count+" elements="+total+" variants="+variants+" reduced shapes="+smaller);
        look();
    }

    /** Свойства своих блоков — как в 1.8.9 (loader Blocks.java, Mc189Block/Plant/Model): свечение, гашение света,
     *  закрытие соседей, форма растений, твёрдость и звук по материалу. */
    static void look(){
        var looks=Own.looks();
        int lit=0,clear=0,plants=0;
        if(looks.size()!=Own.entries().length)throw new AssertionError("own_look26.json "+looks.size());
        for(var e:Own.entries()){
            var l=looks.get(e.name());
            var block=BuiltInRegistries.BLOCK.getValue(Identifier.parse(e.name()));
            var sound=switch(l.mat()){case "metal"->"metal";case "plant"->"grass";default->"stone";};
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
}
