package honoka.loader26;

import com.google.gson.*;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * Границы регионов (W2-regions) без игры: сетка и куски стен {@link RegionMap#build} для образца регионов сервера
 * (sao-test/module/regions/regions.json) и своих примеров — число квадов и рёбер, срез по дальности 96 и высоте ±80,
 * цвета своих/чужих/выбранного, путь точек; предела 800 рёбер больше нет. Снимок кадра — программной перспективой в PNG.
 *   java -cp "loader26.jar;client.jar;libs" honoka.loader26.RegionCheck <regions.json> <снимок.png>
 */
final class RegionCheck {
    static int fails;
    static void ok(boolean c,String what){
        System.out.println((c?"  да   ":"  НЕТ  ")+what);
        if(!c)fails++;
    }
    static RegionMap.Outline box(String id,boolean mine,int x0,int y0,int z0,int x1,int y1,int z1){
        return new RegionMap.Outline(id,id,mine,new BlockPos(x0,y0,z0),new BlockPos(x1,y1,z1),List.of());
    }
    static String count(RegionMap.Geo g){return "квадов "+g.quads.size()+", линий "+g.lines.size()+" (краёв "+g.edges+"), точек "+g.way.size();}

    public static void main(String[] a) throws Exception {
        // образец сервера: регионы мира 0 так, как их шлёт op map (id, title, min, max, points, свой)
        var root=JsonParser.parseString(Files.readString(Path.of(a[0]))).getAsJsonObject().getAsJsonObject("regions");
        var list=new JsonArray();
        for(var e:root.entrySet()){
            var r=e.getValue().getAsJsonObject();
            if(r.get("world").getAsInt()!=0 || e.getKey().endsWith("/__global__"))continue;
            var row=new JsonArray();
            row.add(e.getKey().substring(e.getKey().indexOf('/')+1));row.add(r.get("title"));row.add(r.get("min"));row.add(r.get("max"));
            row.add(r.has("points")?r.get("points"):new JsonArray());row.add(0);
            list.add(row);
        }
        var map=new JsonObject();map.addProperty("on",true);map.add("list",list);map.add("points",new JsonArray());
        RegionMap.update(map);
        ok(!RegionMap.regions.isEmpty(),"образец: регионов "+RegionMap.regions.size()+" ("+RegionMap.regions.getFirst().title()+")");
        var spawn=RegionMap.regions.getFirst();
        double cx=(spawn.lo().getX()+spawn.hi().getX())/2.0+.5,cz=(spawn.lo().getZ()+spawn.hi().getZ())/2.0+.5,cy=spawn.lo().getY()+40;
        var g=RegionMap.build(RegionMap.regions,List.of(),true,cx,cy,cz,"");
        System.out.println("  spawn из середины: "+count(g));
        ok(g.quads.size()==4 && g.edges>=8,"spawn: 4 стены, низ и верх — настоящие края");
        ok(g.quads.stream().allMatch(q->q.color()>>>24==Math.round(.09*255) && (q.color()&0xffffff)==(RegionMap.OTHER&0xffffff)),"чужой — оранжевый, стена 9 %");
        ok(RegionMap.here(cx,cy,cz).equals("§7Регион: §6spawn"),"строка: "+RegionMap.here(cx,cy,cz));
        ok(RegionMap.here(cx+500,cy,cz).equals("§7Регионов здесь нет"),"строка снаружи: Регионов здесь нет");
        var sel=RegionMap.build(RegionMap.regions,List.of(),true,cx,cy,cz,spawn.id());
        ok(sel.quads.getFirst().color()>>>24==Math.round(.16*255) && (sel.quads.getFirst().color()&0xffffff)==(RegionMap.SEL&0xffffff)
            && sel.lines.stream().anyMatch(l->l.width()==3.5f),"выбранный в /rg: голубой, 16 %, край 3.5");
        ok(RegionMap.build(RegionMap.regions,List.of(),true,cx+400,cy,cz,"").quads.isEmpty(),"дальше 96 блоков — ничего");
        ok(RegionMap.build(RegionMap.regions,List.of(),false,cx,cy,cz,"").quads.isEmpty(),"границы скрыты — ничего");

        // во всю высоту и длинная стена: кусок вокруг камеры
        var tall=List.of(box("tall",true,0,-64,0,20000,319,30));
        var t=RegionMap.build(tall,List.of(),true,100.5,100,15,"");
        float ylo=Float.MAX_VALUE,yhi=-Float.MAX_VALUE,wide=0;
        for(var q:t.quads)for(int k=0;k<4;k++){ylo=Math.min(ylo,q.p()[k*3+1]);yhi=Math.max(yhi,q.p()[k*3+1]);wide=Math.max(wide,Math.abs(q.p()[k*3]));}
        System.out.println("  высокий 20000×384: "+count(t)+", по высоте "+(ylo+100)+"…"+(yhi+100)+", по x до ±"+wide);
        ok(ylo+100>=16 && yhi+100<=176 && wide<=96.01f && t.quads.size()==2,"во всю высоту: кусок ±80 шагом 8 и ±96 по длине");
        ok(t.lines.stream().noneMatch(l->Math.abs(l.y0()-l.y1())<1e-4 && (l.y0()+100==-64 || l.y0()+100==320)),"у куска нет ложных краёв низа/верха");
        // многоугольник: вершины — середины блоков, свой — зелёный
        var poly=new RegionMap.Outline("p","Поле",true,new BlockPos(0,60,0),new BlockPos(20,70,20),
            List.of(new BlockPos(0,0,0),new BlockPos(20,0,0),new BlockPos(10,0,20)));
        var p=RegionMap.build(List.of(poly),List.of(),true,10,65,8,"");
        ok(p.quads.size()==3 && p.quads.getFirst().p()[0]==-9.5f && (p.quads.getFirst().color()&0xffffff)==(RegionMap.MINE&0xffffff)
            && p.edges==12,"многоугольник 3 вершины: "+count(p));
        // много регионов рядом — все (в HUD было не больше 800 рёбер)
        var many=new ArrayList<RegionMap.Outline>();
        for(int i=0;i<20;i++)for(int j=0;j<20;j++)many.add(box("m"+i+"_"+j,false,i*5-50,60,j*5-50,i*5-47,63,j*5-47));
        var m=RegionMap.build(many,List.of(),true,0,62,0,"");
        System.out.println("  400 регионов 4×4 рядом: "+count(m));
        ok(m.quads.size()==1600 && m.edges==1600*4,"400 регионов: все стены и края (предела 800 рёбер нет)");
        // точки /rg point: петля и столбики по 2, видны и при скрытых границах
        var way=List.of(new BlockPos(0,64,0),new BlockPos(6,64,0),new BlockPos(3,65,5));
        var w=RegionMap.build(List.of(),way,false,0,66,-4,"");
        ok(w.way.size()==6 && w.way.get(3).y1()-w.way.get(3).y0()==2f && w.way.get(0).color()==RegionMap.WAY,"путь 3 точек: 3 отрезка петли + 3 столбика по 2");
        ok(RegionMap.side(w.way.get(0))!=null && RegionMap.half(0,0,50)>.09f,"лента точек поперёк взгляда, толще с дальностью");

        // снимок: spawn с точками, камера у южной стены изнутри
        var shotWay=List.of(new BlockPos((int)cx-6,(int)cy,(int)cz+20),new BlockPos((int)cx+6,(int)cy,(int)cz+20),new BlockPos((int)cx,(int)cy,(int)cz+30));
        var shot=new ArrayList<>(RegionMap.regions);shot.add(new RegionMap.Outline("own","Дом",true,new BlockPos((int)cx-10,(int)cy-5,(int)cz+40),
            new BlockPos((int)cx+10,(int)cy+10,(int)cz+55),List.of()));
        var sg=RegionMap.build(shot,shotWay,true,cx,cy+1.6,cz,"own");
        render(sg,Path.of(a[1]),0,-15);
        System.out.println("  снимок "+a[1]+": "+count(sg));
        ok(Files.size(Path.of(a[1]))>1000,"снимок записан");
        RegionMap.clear();
        if(fails>0)throw new AssertionError("RegionCheck: провалов "+fails);
        System.out.println("Regions OK");
    }

    /** Кадр 960×540, обзор 70°: стены, сетка и края с порядком по глубине (художник), точки поверх всего. */
    static void render(RegionMap.Geo g,Path out,double yawDeg,double pitchDeg) throws Exception {
        int W=960,H=540;
        var img=new BufferedImage(W,H,BufferedImage.TYPE_INT_RGB);
        var gr=img.createGraphics();
        gr.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        gr.setPaint(new GradientPaint(0,0,new Color(0x7fa9ff),0,H/2f,new Color(0xc4d8ff)));gr.fillRect(0,0,W,H/2);
        gr.setColor(new Color(0x5d8a3a));gr.fillRect(0,H/2,W,H/2);
        double yaw=Math.toRadians(yawDeg),pitch=Math.toRadians(pitchDeg),f=H/2.0/Math.tan(Math.toRadians(35));
        // камера смотрит на +z (юг): x вправо на экране — это −x мира, как в игре
        java.util.function.Function<float[],double[]> cam=v->{
            double x=v[0]*Math.cos(yaw)+v[2]*Math.sin(yaw),z=-v[0]*Math.sin(yaw)+v[2]*Math.cos(yaw),y=v[1];
            double y2=y*Math.cos(pitch)-z*Math.sin(pitch),z2=y*Math.sin(pitch)+z*Math.cos(pitch);
            return new double[]{-x,y2,z2};
        };
        record Item(double depth,Runnable draw){}
        var items=new ArrayList<Item>();
        for(var q:g.quads){
            var pts=new double[4][];
            for(int k=0;k<4;k++)pts[k]=cam.apply(new float[]{q.p()[k*3],q.p()[k*3+1],q.p()[k*3+2]});
            var poly=clip(pts);
            if(poly.size()<3)continue;
            double d=0;for(var c:pts)d+=c[2];
            items.add(new Item(d/4,()->{
                var path=new Path2D.Double();
                for(int i=0;i<poly.size();i++){double[] s=screen(poly.get(i),f,W,H);if(i==0)path.moveTo(s[0],s[1]);else path.lineTo(s[0],s[1]);}
                path.closePath();gr.setColor(new Color(q.color(),true));gr.fill(path);
            }));
        }
        for(var l:g.lines){
            double[] a=cam.apply(new float[]{l.x0(),l.y0(),l.z0()}),b=cam.apply(new float[]{l.x1(),l.y1(),l.z1()});
            items.add(new Item((a[2]+b[2])/2-.01,()->seg(gr,a,b,f,W,H,l.color(),l.width())));
        }
        items.sort(Comparator.comparingDouble(i->-i.depth()));
        for(var i:items)i.draw().run();
        for(var l:g.way)seg(gr,cam.apply(new float[]{l.x0(),l.y0(),l.z0()}),cam.apply(new float[]{l.x1(),l.y1(),l.z1()}),f,W,H,l.color(),l.width());
        gr.dispose();
        Files.createDirectories(out.toAbsolutePath().getParent());
        javax.imageio.ImageIO.write(img,"png",out.toFile());
    }
    static final double NEAR=.05;
    static List<double[]> clip(double[][] in){
        var out=new ArrayList<double[]>();
        for(int i=0;i<in.length;i++){
            double[] a=in[i],b=in[(i+1)%in.length];
            if(a[2]>=NEAR)out.add(a);
            if((a[2]>=NEAR)!=(b[2]>=NEAR)){double t=(NEAR-a[2])/(b[2]-a[2]);out.add(new double[]{a[0]+(b[0]-a[0])*t,a[1]+(b[1]-a[1])*t,NEAR});}
        }
        return out;
    }
    static double[] screen(double[] c,double f,int W,int H){return new double[]{W/2.0+c[0]/c[2]*f,H/2.0-c[1]/c[2]*f};}
    static void seg(Graphics2D gr,double[] a,double[] b,double f,int W,int H,int color,float width){
        if(a[2]<NEAR && b[2]<NEAR)return;
        if(a[2]<NEAR){double t=(NEAR-a[2])/(b[2]-a[2]);a=new double[]{a[0]+(b[0]-a[0])*t,a[1]+(b[1]-a[1])*t,NEAR};}
        if(b[2]<NEAR){double t=(NEAR-b[2])/(a[2]-b[2]);b=new double[]{b[0]+(a[0]-b[0])*t,b[1]+(a[1]-b[1])*t,NEAR};}
        double[] s=screen(a,f,W,H),e=screen(b,f,W,H);
        gr.setColor(new Color(color,true));gr.setStroke(new BasicStroke(width));
        gr.draw(new java.awt.geom.Line2D.Double(s[0],s[1],e[0],e[1]));
    }
}
