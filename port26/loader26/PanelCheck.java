package honoka.loader26;

import java.io.*;
import java.util.Base64;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;

final class PanelCheck {
    public static void main(String[] args) throws Exception {
        // JOML без sun.misc.Unsafe: его предупреждение в stderr build.ps1 (PowerShell, Stop) счёл бы ошибкой
        System.setProperty("joml.nounsafe","true");
        // шрифт голограмм 1.8.9: в jar (honoka26/), иначе — из исходников loader/res
        if(System.getProperty("hoka26.font")==null)System.setProperty("hoka26.font","../../loader/res");
        var image=new BufferedImage(64,64,BufferedImage.TYPE_INT_ARGB);
        image.setRGB(1,1,0xff123456);
        var bytes=new ByteArrayOutputStream();
        var out=new DataOutputStream(bytes);
        out.writeShort(5);
        out.writeBytes("npc42");
        out.writeByte(1);
        byte[] png=PanelData.encode(image);
        out.write(png);
        var skin=PanelData.skin(bytes.toByteArray());
        if(!skin.name().equals("npc42") || !skin.slim() || PanelData.decode(skin.png(),64).getRGB(1,1)!=0xff123456)
            throw new AssertionError();
        try { PanelData.skin(new byte[]{0,5}); throw new AssertionError(); } catch(IOException expected){}
        System.out.println("Player skin: server layout OK (отправка и плащ — SkinCheck)");
        String show="""
            {"id":42,"x":1,"y":2,"z":3,"style":{"lines":["<gradient:#FF0000:#0000FF>MMMMMMMM</gradient>","&#00FF00MMMM"],
              "bg":{"image":"img","alpha":1,"color":"#000000"}},"images":{"img":"%s"}}
            """.formatted(Base64.getEncoder().encodeToString(png));
        var panel=PanelData.panel(show.getBytes(StandardCharsets.UTF_8));
        if(panel.id()!=42 || panel.z()!=3 || panel.look()==null || !panel.images().has("img") || !panel.style().has("lines"))
            throw new AssertionError("panel show");
        if(PanelData.panel("{\"op\":\"hide\",\"id\":42}".getBytes(StandardCharsets.UTF_8)).style()!=null)
            throw new AssertionError();
        // битая картинка — пакет отброшен целиком (как раньше)
        try{PanelData.panel(show.replace(Base64.getEncoder().encodeToString(png),"AAAA").getBytes(StandardCharsets.UTF_8));throw new AssertionError("bad png");}
        catch(IOException expected){}
        System.out.println("NPC skin, panel show/hide, PNG OK (рисунок — HoloTextCheck)");
        board();
        simple();
        world();
    }
    /** Холст (style.board) как шлёт модуль holograms: значения по умолчанию 1.8.9 (Board), страницы. */
    static void board() throws Exception {
        String show="""
            {"op":"show","id":7,"x":1,"y":2,"z":3,"style":{"board":{"h":100,"yaw":-135,"move":"pulse",
              "pages":[[{"type":"paint","src":"r.png","w":200,"h":100,"pixel":true}],[{"type":"text","text":"x"}]]},
              "online":true,"opacity":0,"pages":[[],["<img:r.png>"]],"page_time":1e9}}
            """;
        var p=PanelData.panel(show.getBytes(StandardCharsets.UTF_8));
        var board=p.board();
        if(board==null || board.pages()!=2 || !p.center() || Math.abs(board.bw()-3)>1e-9 || Math.abs(board.bh()-1)>1e-9 || board.yaw()!=-135
            || !board.look().equals("fixed") || !board.back().equals("read") || board.range()!=64 || board.pageTime()!=5 || board.alpha()!=1
            || board.ppb()!=100 || !board.move().equals("pulse"))
            throw new AssertionError("board defaults");
        var big=PanelData.panel("{\"id\":8,\"style\":{\"board\":{\"w\":2048,\"h\":512,\"ppb\":256,\"anchor\":\"bottom\"}}}".getBytes(StandardCharsets.UTF_8));
        if(big.center() || big.board().bw()!=8 || big.board().bh()!=2 || big.board().pages()!=1)throw new AssertionError("board anchor");
        System.out.println("Board: defaults 1.8.9, pages, anchor OK");
    }

    /** Простая панель как Holo.style 1.8.9: страницы, billboard, anim, see_through, якорь, opacity. */
    static void simple() throws Exception {
        String show="""
            {"id":5,"x":0,"y":64,"z":0,"style":{"pages":[["&aОнлайн: 7","<b>жир</b>"],["<u>x</u>"]],
              "billboard":"y","yaw":30,"pitch":-10,"see_through":true,"page_time":0.1,"size":2,"align":"left","opacity":0.5,
              "anim":[{"type":"bob","speed":2},{"type":"fade"}],"bg":{"padding":0.5,"border":0.1,"color":"#102030","alpha":1}}}""";
        var p=PanelData.panel(show.getBytes(StandardCharsets.UTF_8));
        var l=p.look();
        if(l==null || p.board()!=null || l.pages()!=2 || !l.billboard().equals("y") || l.yaw()!=30 || l.pitch()!=-10
            || !l.through() || l.pageTime()!=.5 || l.anims().length!=2 || !l.anims()[0].type().equals("bob") || l.anims()[0].speed()!=2
            || p.center() || p.size()!=2 || l.opacity()!=.5)throw new AssertionError("simple style "+l);
        var old=PanelData.panel("{\"id\":6,\"style\":{\"lines\":[\"a\"]}}".getBytes(StandardCharsets.UTF_8));
        if(old.look().pages()!=1 || !old.look().billboard().equals("full") || old.look().through() || old.look().pageTime()!=4 || old.look().opacity()!=1)
            throw new AssertionError("simple defaults");
        // страницы и анимации — Holo.draw
        var sp=PanelData.simplePage(3,4,8.15);
        if(sp[0]!=2 || Math.abs(sp[1]-.5)>1e-9 || PanelData.simplePage(1,4,9)[1]!=1)throw new AssertionError("simple page");
        var an=PanelData.anims(new PanelData.Anim[]{new PanelData.Anim("bob",1,1),new PanelData.Anim("spin",1,1),
            new PanelData.Anim("pulse",1,1),new PanelData.Anim("fade",1,1),new PanelData.Anim("sway",1,1)},.5,new java.util.Random(1));
        if(Math.abs(an[0]-.12)>1e-9 || Math.abs(an[1]-(45+20*Math.sin(Math.PI/4)))>1e-9 || Math.abs(an[2]-1.06)>1e-9 || Math.abs(an[3]-1)>1e-9)
            throw new AssertionError("simple anims");
        System.out.println("Simple panel: pages, billboard, anim, see_through, opacity OK");
    }

    // ---------- поза: сверка с GL-вызовами World.one / Holo.draw 1.8.9 ----------
    static double[] gl(){return new double[]{1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};}
    static double[] mul(double[] a,double[] b){
        var r=new double[16];
        for(int i=0;i<4;i++)for(int j=0;j<4;j++)for(int k=0;k<4;k++)r[i*4+j]+=a[i*4+k]*b[k*4+j];
        return r;
    }
    static double[] tr(double[] m,double x,double y,double z){var t=gl();t[3]=x;t[7]=y;t[11]=z;return mul(m,t);}
    static double[] sc(double[] m,double x,double y,double z){var t=gl();t[0]=x;t[5]=y;t[10]=z;return mul(m,t);}
    /** glRotated(deg, x, y, z) — ось единичная */
    static double[] rot(double[] m,double deg,double x,double y,double z){
        double a=Math.toRadians(deg),c=Math.cos(a),s=Math.sin(a),t=1-c;
        return mul(m,new double[]{t*x*x+c,t*x*y-s*z,t*x*z+s*y,0, t*x*y+s*z,t*y*y+c,t*y*z-s*x,0, t*x*z-s*y,t*y*z+s*x,t*z*z+c,0, 0,0,0,1});
    }
    static void same(double[] g,org.joml.Matrix4f m,double x,double y,String what){
        var v=m.transformPosition(new org.joml.Vector3f((float)x,(float)y,0));
        double gx=g[0]*x+g[1]*y+g[3],gy=g[4]*x+g[5]*y+g[7],gz=g[8]*x+g[9]*y+g[11];
        if(Math.abs(v.x-gx)>2e-3 || Math.abs(v.y-gy)>2e-3 || Math.abs(v.z-gz)>2e-3)
            throw new AssertionError(what+": "+v+" ≠ "+gx+" "+gy+" "+gz);
    }

    static void world() throws Exception {
        int n=0;
        var rnd=new java.util.Random(7);
        for(String look:new String[]{"fixed","y","full"})for(String back:new String[]{"read","mirror","none"})for(boolean center:new boolean[]{true,false})
        for(int i=0;i<12;i++){
            double yaw=rnd.nextInt(720)-360,pitch=rnd.nextInt(180)-90,roll=i%3==0?0:rnd.nextInt(360),spin=i%4==0?0:rnd.nextInt(400)-200;
            double dx=rnd.nextGaussian()*5,dy=rnd.nextGaussian()*3,dz=rnd.nextGaussian()*5,k=(1+rnd.nextDouble())/100;
            float cy=rnd.nextInt(720)-360,cp=rnd.nextInt(180)-90;
            var b=new PanelData.Board(1,3,1.6,100,look,yaw,pitch,roll,1,false,back,64,5,"fade","none",1,1);
            var m=PanelData.boardPose(b,center,dx,dy,dz,spin,k,cy,cp);
            // World.one 1.8.9 дословно
            var g=tr(gl(),dx,dy,dz);
            boolean behind;
            if(look.equals("fixed")){
                g=rot(g,-yaw-spin,0,1,0);g=rot(g,pitch,1,0,0);
                double y=Math.toRadians(yaw+spin),p=Math.toRadians(pitch);
                behind=-(dx*Math.cos(p)*Math.sin(y)+dy*Math.sin(p)+dz*-Math.cos(p)*Math.cos(y))<0;
            }else{
                g=rot(g,-cy+spin,0,1,0);
                if(look.equals("full"))g=rot(g,cp,1,0,0);
                behind=Math.cos(Math.toRadians(spin))<0;
            }
            if(behind && back.equals("none")){if(m!=null)throw new AssertionError("back none");continue;}
            if(roll!=0)g=rot(g,-roll,0,0,1);
            g=sc(g,behind && back.equals("read")?k:-k,-k,k);
            g=tr(g,-150,center?-80:-160,0);
            for(double[] c:new double[][]{{-10,-5},{310,-5},{-10,170},{310,170},{150,80}})same(g,m,c[0],c[1],"board "+look+" "+back);
            n++;
        }
        for(String bb:new String[]{"full","y","fixed"})for(int i=0;i<10;i++){
            double yaw=rnd.nextInt(720)-360,pitch=rnd.nextInt(180)-90,extra=i%2==0?0:rnd.nextInt(360);
            double dx=rnd.nextGaussian()*5,dy=rnd.nextGaussian()*3,dz=rnd.nextGaussian()*5,k=.25*(1+rnd.nextDouble())/36;
            float cy=rnd.nextInt(720)-360,cp=rnd.nextInt(180)-90;
            var l=new PanelData.Look(1,bb,yaw,pitch,false,new PanelData.Anim[0],4,1);
            var m=PanelData.simplePose(l,dx,dy,dz,extra,k,cy,cp);
            // Holo.draw 1.8.9 дословно
            var g=tr(gl(),dx,dy,dz);
            if(bb.equals("full")){g=rot(g,-cy,0,1,0);g=rot(g,cp,1,0,0);}
            else if(bb.equals("y"))g=rot(g,-cy,0,1,0);
            else{g=rot(g,-yaw,0,1,0);g=rot(g,pitch,1,0,0);}
            if(extra!=0)g=rot(g,extra,0,1,0);
            g=sc(g,-k,-k,k);
            for(double[] c:new double[][]{{-100,-80},{100,-80},{-100,10},{100,10}})same(g,m,c[0],c[1],"simple "+bb);
            n++;
        }
        // смысл: full при yaw 0 (взгляд на +z) — левый край холста слева (+x), верх — вверху; лицом к камере
        var b=new PanelData.Board(1,3,1.6,100,"full",0,0,0,1,false,"read",64,5,"fade","none",1,1);
        var m=PanelData.boardPose(b,true,0,0,5,0,.01,0,0);
        var lt=m.transformPosition(new org.joml.Vector3f(0,0,0));
        var rb=m.transformPosition(new org.joml.Vector3f(300,160,0));
        if(!(lt.x>rb.x && lt.y>rb.y && Math.abs(lt.z-5)<1e-4 && Math.abs(lt.x-1.5)<1e-4))throw new AssertionError("board facing "+lt+" "+rb);
        // страницы холста (Render.board): fade и slide
        var pb=new PanelData.Board(3,3,1.6,100,"fixed",0,0,0,1,false,"read",64,2,"slide","none",1,1);
        var pg=PanelData.boardPage(pb,4.1);
        double fk=.1/.35;
        if(pg[0]!=2 || Math.abs(pg[1]-fk)>1e-9 || Math.abs(pg[2]-(1-fk)*(1-fk)*300*.25)>1e-9)throw new AssertionError("board page "+java.util.Arrays.toString(pg));
        var mv=PanelData.move(new PanelData.Board(1,3,1.6,100,"fixed",0,0,0,1,false,"read",64,5,"fade","sway",1,2),1);
        if(Math.abs(mv[1]-40)>1e-9 || mv[0]!=0 || mv[2]!=1)throw new AssertionError("board move");
        // правка panelsWorld зовёт Panels.world(PoseStack, LevelRenderState, SubmitNodeCollector)
        try(var in=PanelCheck.class.getResourceAsStream("/honoka/loader26/Panels.class")){
            String cls=new String(in.readAllBytes(),StandardCharsets.ISO_8859_1);
            if(!cls.contains("(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/state/level/LevelRenderState;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V")
                || !cls.contains("textPolygonOffset") || !cls.contains("textSeeThrough") || cls.contains("GuiPipeline")
                || !cls.contains("core/position_tex_color") || !cls.contains("nonOitBuilder"))
                throw new AssertionError("Panels.world");
        }
        System.out.println("World pose: "+n+" поз холстов и панелей = GL 1.8.9 (look, back, anchor, roll, spin, billboard), страницы, движение OK");
    }
}
