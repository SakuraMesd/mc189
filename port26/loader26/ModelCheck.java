package honoka.loader26;

import com.google.gson.*;
import com.mojang.serialization.JsonOps;
import java.io.*;
import java.nio.charset.StandardCharsets;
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
    }
}
