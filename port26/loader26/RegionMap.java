package honoka.loader26;

import com.google.gson.*;
import java.util.*;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;

final class RegionMap {
    record Outline(BlockPos lo,BlockPos hi,List<BlockPos> polygon,int color){}
    static List<Outline> regions=List.of();
    static List<BlockPos> points=List.of();
    static void clear(){regions=List.of();points=List.of();}
    static BlockPos pos(JsonElement e){
        var a=e.getAsJsonArray();
        return new BlockPos(a.get(0).getAsInt(),a.get(1).getAsInt(),a.get(2).getAsInt());
    }
    static void update(JsonObject o){
        var next=new ArrayList<Outline>();
        var vertices=new ArrayList<BlockPos>();
        for(var e:o.getAsJsonArray("points")){
            if(vertices.size()>=200)break;
            vertices.add(pos(e));
        }
        if(o.get("on").getAsBoolean())for(var e:o.getAsJsonArray("list")){
            if(next.size()>=2000)break;
            var a=e.getAsJsonArray();
            var poly=new ArrayList<BlockPos>();
            for(var p:a.get(4).getAsJsonArray()){
                if(poly.size()>=200)break;
                var xz=p.getAsJsonArray();
                poly.add(new BlockPos(xz.get(0).getAsInt(),0,xz.get(1).getAsInt()));
            }
            next.add(new Outline(pos(a.get(2)),pos(a.get(3)),poly,a.get(5).getAsInt()==1?0xff72f1b3:0xffffbc63));
        }
        regions=next;points=vertices;
    }
    static void draw(GuiGraphicsExtractor gui){
        if(regions.isEmpty() && points.isEmpty())return;
        EditView v=new EditView(gui);
        int budget=800;
        for(var r:regions){
            var a=r.lo;var b=r.hi;
            if(v.eye.x<a.getX()-96.0 || v.eye.x>b.getX()+96.0 || v.eye.z<a.getZ()-96.0 || v.eye.z>b.getZ()+96.0)continue;
            int y=(int)Math.floor(v.eye.y),low=Math.max(y-96,a.getY()),high=Math.min(y+96,b.getY());
            if(low>high)continue;
            if(r.polygon.isEmpty()){
                v.frame(new BlockPos(a.getX(),low,a.getZ()),b.getX()-a.getX()+1,high-low+1,b.getZ()-a.getZ()+1,r.color);
                budget-=4;
            }else{
                var prev=r.polygon.getLast();
                for(var p:r.polygon){
                    var base=v.project(p.getX()+.5,low,p.getZ()+.5);
                    var top=v.project(p.getX()+.5,high+1,p.getZ()+.5);
                    v.edge(base,top,r.color);
                    v.edge(base,v.project(prev.getX()+.5,low,prev.getZ()+.5),r.color);
                    v.edge(top,v.project(prev.getX()+.5,high+1,prev.getZ()+.5),r.color);
                    prev=p;
                }
                budget-=r.polygon.size();
            }
            if(budget<=0)break;
        }
        for(var p:points)v.frame(p,1,1,1,0xffff88ff);
    }
}
