package honoka.loader26;

import com.google.gson.*;
import java.util.*;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import honoka.loader26.mods.regions.Regions;

/**
 * Границы регионов — Borders 1.8.9 (op map канала regions). В проходе мира (правка panelsWorld, после сущностей):
 * прозрачные стены с сеткой шагом 8, толстые настоящие края, дальше 96 блоков не рисуем, у региона во всю высоту —
 * кусок ±80 вокруг камеры; свои зелёные, чужие оранжевые, выбранный в меню /rg — голубой; глубина проверяется,
 * сами стены её не пишут (glDepthMask false). Точки будущего многоугольника (/rg point) — жёлтая петля и столбики
 * по 2 блока сквозь стены. Строка «Регион: …» над игрой — в HUD ({@link #draw}), пока границы включены и меню закрыто.
 */
final class RegionMap {
    record Outline(String id,String title,boolean mine,BlockPos lo,BlockPos hi,List<BlockPos> polygon){}
    static final int SEL=0xff33e6ff,MINE=0xff59f280,OTHER=0xffff9933,WAY=0xffffd940;
    /** дальше этого не рисуем, блоков; шаг сетки */
    static final double FAR=96;
    static final int STEP=8;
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
        for(var e:o.getAsJsonArray("list")){ // как Borders.got: список целиком (сервер шлёт пустой, когда границы скрыты)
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
    /** HUD: только строка «Регион: …» (Borders.hud 1.8.9); стены — в мире ({@link #world}). */
    static void draw(GuiGraphicsExtractor gui){
        if(!on || Regions.menuOpen())return;
        var mc=Minecraft.getInstance();var cam=mc.gameRenderer.mainCamera().position();
        var font=mc.font;String t=here(cam.x,cam.y,cam.z);
        int tw=font.width(t),tx=gui.guiWidth()/2-tw/2;
        gui.fill(tx-5,3,tx+tw+5,16,0xa0060b22);
        gui.text(font,t,tx,6,0xffffffff,false);
    }

    // ---------- геометрия кадра (без игры: её проверяет RegionCheck) ----------

    /** Четырёхугольник стены: 4 точки от камеры (x,y,z…), цвет ARGB. */
    record Quad(float[] p,int color){}
    /** Отрезок от камеры; width — толщина в пикселях, как glLineWidth 1.8.9. */
    record Line(float x0,float y0,float z0,float x1,float y1,float z1,int color,float width){}
    /** Всё, что рисуется за кадр: стены, линии (сетка и края — с глубиной), путь точек (без глубины). */
    static final class Geo {
        final List<Quad> quads=new ArrayList<>();
        final List<Line> lines=new ArrayList<>(),way=new ArrayList<>();
        int edges; // толстые настоящие края среди lines
    }
    static int argb(int rgb,double a){return (int)Math.round(Math.clamp(a,0,1)*255)<<24|rgb&0xffffff;}

    /** Borders.draw 1.8.9: c — камера (высота — в мире, высокого мира в 26 нет). */
    static Geo build(List<Outline> list,List<BlockPos> way,boolean shown,double cx,double cy,double cz,String picked){
        Geo g=new Geo();
        if(!shown && way.isEmpty())return g;
        for(var r:list){
            boolean sel=r.id.equals(picked);
            if(cx<r.lo.getX()-FAR || cx>r.hi.getX()+FAR || cz<r.lo.getZ()-FAR || cz>r.hi.getZ()+FAR)continue;
            double ry0=r.lo.getY(),ry1=r.hi.getY()+1;
            double y0=Math.max(ry0,Math.floor((cy-80)/STEP)*STEP),y1=Math.min(ry1,Math.floor((cy+80)/STEP)*STEP);
            if(y0>=y1)continue;
            int rgb=(sel?SEL:r.mine?MINE:OTHER)&0xffffff;
            double[][] at;
            if(r.polygon.isEmpty())at=new double[][]{{r.lo.getX(),r.lo.getZ()},{r.hi.getX()+1,r.lo.getZ()},{r.hi.getX()+1,r.hi.getZ()+1},{r.lo.getX(),r.hi.getZ()+1}};
            else{ // вершина многоугольника — блок: линия идёт через середины блоков
                at=new double[r.polygon.size()][];
                for(int i=0;i<at.length;i++)at[i]=new double[]{r.polygon.get(i).getX()+.5,r.polygon.get(i).getZ()+.5};
            }
            for(int i=0;i<at.length;i++)wall(g,ry0,ry1,at[i],at[(i+1)%at.length],y0,y1,cx,cy,cz,rgb,sel);
        }
        // точки будущего многоугольника (/rg point): замкнутая линия по земле и столбики высотой 2
        for(int i=0,n=way.size();i<n && n>1;i++){
            var p=way.get(i);var q=way.get((i+1)%n);
            g.way.add(line(p.getX()+.5,p.getY()+.1,p.getZ()+.5,q.getX()+.5,q.getY()+.1,q.getZ()+.5,cx,cy,cz,WAY,3));
        }
        for(var p:way)g.way.add(line(p.getX()+.5,p.getY()+.1,p.getZ()+.5,p.getX()+.5,p.getY()+2.1,p.getZ()+.5,cx,cy,cz,WAY,3));
        return g;
    }

    /** Borders.wall 1.8.9: кусок стены рядом с камерой, сетка тонкая, настоящие края толстые. */
    static void wall(Geo g,double ry0,double ry1,double[] a,double[] b,double y0,double y1,double cx,double cy,double cz,int rgb,boolean sel){
        double dx=b[0]-a[0],dz=b[1]-a[1],len=Math.sqrt(dx*dx+dz*dz);
        if(len<1e-6)return;
        double t=((cx-a[0])*dx+(cz-a[1])*dz)/len,nx=a[0]+dx/len*t-cx,nz=a[1]+dz/len*t-cz,d2=nx*nx+nz*nz;
        if(d2>FAR*FAR)return;
        double half=Math.sqrt(FAR*FAR-d2),from=Math.max(0,t-half),to=Math.min(len,t+half);
        if(from>=to)return;
        double ux=dx/len,uz=dz/len;
        float[] q=new float[12];
        double[][] c={{from,y0},{to,y0},{to,y1},{from,y1}};
        for(int k=0;k<4;k++){
            q[k*3]=(float)(a[0]+ux*c[k][0]-cx);q[k*3+1]=(float)(c[k][1]-cy);q[k*3+2]=(float)(a[1]+uz*c[k][0]-cz);
        }
        g.quads.add(new Quad(q,argb(rgb,sel?.16:.09)));
        int grid=argb(rgb,.35),edge=argb(rgb,.95);
        for(double s=Math.ceil(from/STEP)*STEP;s<=to;s+=STEP)g.lines.add(seg(a,ux,uz,s,y0,s,y1,cx,cy,cz,grid,1));
        for(double y=Math.ceil(y0/STEP)*STEP;y<=y1;y+=STEP)g.lines.add(seg(a,ux,uz,from,y,to,y,cx,cy,cz,grid,1));
        float w=sel?3.5f:2.5f;
        int before=g.lines.size();
        if(from==0)g.lines.add(seg(a,ux,uz,0,y0,0,y1,cx,cy,cz,edge,w));
        if(to==len)g.lines.add(seg(a,ux,uz,len,y0,len,y1,cx,cy,cz,edge,w));
        if(y0==ry0)g.lines.add(seg(a,ux,uz,from,y0,to,y0,cx,cy,cz,edge,w));
        if(y1==ry1)g.lines.add(seg(a,ux,uz,from,y1,to,y1,cx,cy,cz,edge,w));
        g.edges+=g.lines.size()-before;
    }
    static Line seg(double[] a,double ux,double uz,double s0,double y0,double s1,double y1,double cx,double cy,double cz,int c,float w){
        return line(a[0]+ux*s0,y0,a[1]+uz*s0,a[0]+ux*s1,y1,a[1]+uz*s1,cx,cy,cz,c,w);
    }
    static Line line(double x0,double y0,double z0,double x1,double y1,double z1,double cx,double cy,double cz,int c,float w){
        return new Line((float)(x0-cx),(float)(y0-cy),(float)(z0-cz),(float)(x1-cx),(float)(y1-cy),(float)(z1-cz),c,w);
    }

    // ---------- проход мира ----------

    static final Identifier WHITE=Identifier.parse("honoka:regions/white");
    static boolean white;

    /** Из Panels.world (правка panelsWorld, LevelRenderer.submitEntities): поза от камеры, глубина — у конвейера. */
    static void world(PoseStack pose,LevelRenderState level,SubmitNodeCollector out){
        if(!on && points.isEmpty())return;
        var cam=level.cameraRenderState;
        if(cam==null || cam.pos==null)return;
        Geo g=build(regions,points,on,cam.pos.x,cam.pos.y,cam.pos.z,Regions.borders.picked);
        // стены: прозрачные, без отсечения граней, глубину проверяют и не пишут (debug_quads)
        if(!g.quads.isEmpty())out.submitCustomGeometry(pose,RenderTypes.debugQuads(),(pp,v)->{
            for(var q:g.quads)for(int k=0;k<4;k++)v.addVertex(pp,q.p()[k*3],q.p()[k*3+1],q.p()[k*3+2]).setColor(q.color());
        });
        // сетка и края: с проверкой глубины, без записи (как glDepthMask(false) 1.8.9)
        if(!g.lines.isEmpty())out.submitCustomGeometry(pose,RenderTypes.linesTranslucentNoDepthWrite(),(pp,v)->{
            for(var l:g.lines)line(v,pp,l);
        });
        // точки — сквозь стены (GL_DEPTH_TEST off): лентами к камере в конвейере без глубины
        if(!g.way.isEmpty())out.submitCustomGeometry(pose,RenderTypes.textSeeThrough(white()),(pp,v)->{
            for(var l:g.way)ribbon(v,pp,l);
        });
    }
    static void line(VertexConsumer v,PoseStack.Pose pp,Line l){
        float nx=l.x1()-l.x0(),ny=l.y1()-l.y0(),nz=l.z1()-l.z0(),n=(float)Math.sqrt(nx*nx+ny*ny+nz*nz);
        if(n<=0)return;
        v.addVertex(pp,l.x0(),l.y0(),l.z0()).setColor(l.color()).setNormal(pp,nx/n,ny/n,nz/n).setLineWidth(l.width());
        v.addVertex(pp,l.x1(),l.y1(),l.z1()).setColor(l.color()).setNormal(pp,nx/n,ny/n,nz/n).setLineWidth(l.width());
    }
    /** Отрезок лентой поперёк взгляда; ширина растёт с дальностью — на экране ~3 пикселя, как glLineWidth(3). */
    static void ribbon(VertexConsumer v,PoseStack.Pose pp,Line l){
        float[] s=side(l);
        if(s==null)return;
        float h0=half(l.x0(),l.y0(),l.z0()),h1=half(l.x1(),l.y1(),l.z1());
        float[][] p={{l.x0()-s[0]*h0,l.y0()-s[1]*h0,l.z0()-s[2]*h0},{l.x0()+s[0]*h0,l.y0()+s[1]*h0,l.z0()+s[2]*h0},
                     {l.x1()+s[0]*h1,l.y1()+s[1]*h1,l.z1()+s[2]*h1},{l.x1()-s[0]*h1,l.y1()-s[1]*h1,l.z1()-s[2]*h1}};
        int[] order={0,1,2,3,3,2,1,0}; // две обмотки: отсечение граней оставит ту, что к камере
        for(int i:order)v.addVertex(pp,p[i][0],p[i][1],p[i][2]).setColor(l.color()).setUv(i==1||i==2?1:0,i>=2?1:0).setLight(LightCoordsUtil.FULL_BRIGHT);
    }
    static float half(float x,float y,float z){return Math.max(.01f,(float)Math.sqrt(x*x+y*y+z*z)*.002f);}
    /** Направление ленты: поперёк отрезка и луча от камеры к его середине. */
    static float[] side(Line l){
        float dx=l.x1()-l.x0(),dy=l.y1()-l.y0(),dz=l.z1()-l.z0();
        float mx=(l.x0()+l.x1())/2,my=(l.y0()+l.y1())/2,mz=(l.z0()+l.z1())/2;
        float sx=dy*mz-dz*my,sy=dz*mx-dx*mz,sz=dx*my-dy*mx,n=(float)Math.sqrt(sx*sx+sy*sy+sz*sz);
        return n<1e-6f?null:new float[]{sx/n,sy/n,sz/n};
    }
    /** Белая картинка 2×2 для ленты точек (у конвейера без глубины есть только текстурный вид). */
    static Identifier white(){
        if(!white){
            try(var img=new NativeImage(2,2,false)){
                img.fillRect(0,0,2,2,-1);
                var tex=TextureResources.from2dImage(WHITE::toString,img);
                Minecraft.getInstance().getTextureManager().registerProvider(WHITE,new ExternalTextureProvider(tex));
            }
            white=true;
        }
        return WHITE;
    }
}
