package honoka.loader26;

import com.google.gson.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import honoka.loader26.mods.regions.Regions;

/**
 * Границы регионов (Borders 1.8.9, op map канала regions): края стен — зелёные свои, оранжевые чужие, голубой —
 * выбранный в меню /rg; точки будущего многоугольника — жёлтой петлёй. Строка «Регион: …» над игрой, пока
 * границы включены и меню закрыто. Рисуется в HUD (EditView) — без проверки глубины, только контуры.
 */
final class RegionMap {
    record Outline(String id,String title,boolean mine,BlockPos lo,BlockPos hi,List<BlockPos> polygon){}
    static final int SEL=0xff33e6ff,MINE=0xff59f280,OTHER=0xffff9933,WAY=0xffffd940;
    static List<Outline> regions=List.of();
    static List<BlockPos> points=List.of();
    static boolean on;
    static void clear(){regions=List.of();points=List.of();on=false;}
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
        boolean show=o.get("on").getAsBoolean();
        if(show)for(var e:o.getAsJsonArray("list")){
            if(next.size()>=2000)break;
            var a=e.getAsJsonArray();
            var poly=new ArrayList<BlockPos>();
            for(var p:a.get(4).getAsJsonArray()){
                if(poly.size()>=200)break;
                var xz=p.getAsJsonArray();
                poly.add(new BlockPos(xz.get(0).getAsInt(),0,xz.get(1).getAsInt()));
            }
            next.add(new Outline(a.get(0).getAsString(),a.get(1).getAsString(),a.get(5).getAsInt()!=0,pos(a.get(2)),pos(a.get(3)),poly));
        }
        regions=next;points=vertices;on=show;
    }
    /** Как Borders.inside 1.8.9 (сервер — data.rs in_poly). */
    static boolean inside(List<BlockPos> p,int x,int z){
        boolean in=false;
        for(int i=0,n=p.size();i<n;i++){
            long ax=p.get(i).getX(),az=p.get(i).getZ(),bx=p.get((i+1)%n).getX(),bz=p.get((i+1)%n).getZ();
            long c=(bx-ax)*(z-az)-(bz-az)*(x-ax);
            if(c==0 && x>=Math.min(ax,bx) && x<=Math.max(ax,bx) && z>=Math.min(az,bz) && z<=Math.max(az,bz))return true;
            if(az>z!=bz>z){
                long d=bz-az,l=(x-ax)*d,r=(bx-ax)*(z-az);
                if(d>0?l<r:l>r)in=!in;
            }
        }
        return in;
    }
    static boolean has(Outline r,int x,int y,int z){
        if(x<r.lo.getX() || x>r.hi.getX() || y<r.lo.getY() || y>r.hi.getY() || z<r.lo.getZ() || z>r.hi.getZ())return false;
        return r.polygon.isEmpty() || inside(r.polygon,x,z);
    }
    /** Строка над игрой: где я (Borders.hud 1.8.9). */
    static String here(double x,double y,double z){
        int bx=(int)Math.floor(x),by=(int)Math.floor(y),bz=(int)Math.floor(z);
        var b=new StringBuilder();
        for(var r:regions)if(has(r,bx,by,bz))b.append(b.length()==0?"":"§7, ").append(r.mine?"§a":"§6").append(r.title);
        return b.length()==0?"§7Регионов здесь нет":"§7Регион: "+b;
    }
    static void draw(GuiGraphicsExtractor gui){
        if(on && !Regions.menuOpen()){
            var mc=Minecraft.getInstance();var cam=mc.gameRenderer.mainCamera().position();
            var font=mc.font;String t=here(cam.x,cam.y,cam.z);
            int tw=font.width(t),tx=gui.guiWidth()/2-tw/2;
            gui.fill(tx-5,3,tx+tw+5,16,0xa0060b22);
            gui.text(font,t,tx,6,0xffffffff,false);
        }
        if(regions.isEmpty() && points.isEmpty())return;
        EditView v=new EditView(gui);
        String picked=Regions.borders.picked;
        int budget=800;
        for(var r:regions){
            var a=r.lo;var b=r.hi;
            int color=r.id.equals(picked)?SEL:r.mine?MINE:OTHER;
            if(v.eye.x<a.getX()-96.0 || v.eye.x>b.getX()+96.0 || v.eye.z<a.getZ()-96.0 || v.eye.z>b.getZ()+96.0)continue;
            int y=(int)Math.floor(v.eye.y),low=Math.max(y-96,a.getY()),high=Math.min(y+96,b.getY());
            if(low>high)continue;
            if(r.polygon.isEmpty()){
                v.frame(new BlockPos(a.getX(),low,a.getZ()),b.getX()-a.getX()+1,high-low+1,b.getZ()-a.getZ()+1,color);
                budget-=4;
            }else{
                var prev=r.polygon.getLast();
                for(var p:r.polygon){
                    var base=v.project(p.getX()+.5,low,p.getZ()+.5);
                    var top=v.project(p.getX()+.5,high+1,p.getZ()+.5);
                    v.edge(base,top,color);
                    v.edge(base,v.project(prev.getX()+.5,low,prev.getZ()+.5),color);
                    v.edge(top,v.project(prev.getX()+.5,high+1,prev.getZ()+.5),color);
                    prev=p;
                }
                budget-=r.polygon.size();
            }
            if(budget<=0)break;
        }
        // точки будущего многоугольника (/rg point): петля по земле и столбики по 2 блока
        if(!points.isEmpty()){
            var prev=points.getLast();
            for(var p:points){
                var at=v.project(p.getX()+.5,p.getY()+.1,p.getZ()+.5);
                v.edge(at,v.project(prev.getX()+.5,prev.getY()+.1,prev.getZ()+.5),WAY);
                v.edge(at,v.project(p.getX()+.5,p.getY()+2.1,p.getZ()+.5),WAY);
                prev=p;
            }
        }
    }
}
