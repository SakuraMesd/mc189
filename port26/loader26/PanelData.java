package honoka.loader26;

import com.google.gson.*;
import java.awt.*;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.regex.*;
import javax.imageio.ImageIO;
import org.joml.Matrix4f;

final class PanelData {
    record Skin(String name,boolean slim,byte[] png) {}
    /** Панель: простая (look — строки, как Holo 1.8.9) или холст (board — как World 1.8.9). style — стиль как пришёл
     *  (рисует mods/holo InWorld: разметка, шрифты, картинки, видео, слои), images — PNG base64 по имени; null — hide. */
    record Panel(long id,double x,double y,double z,double size,boolean center,JsonObject style,JsonObject images,Board board,Look look) {}
    record Anim(String type,double speed,double amount) {}
    /** Как стоит простая панель (Holo.style 1.8.9): страниц, billboard full/y/fixed, yaw, pitch, see_through, anim, page_time, opacity. */
    record Look(int pages,String billboard,double yaw,double pitch,boolean through,Anim[] anims,double pageTime,double opacity) {}
    /** Холст голограммы (style.board, как Board 1.8.9 modules189/holograms): bw, bh — размер в блоках (w/ppb, h/ppb). */
    record Board(int pages,double bw,double bh,double ppb,String look,double yaw,double pitch,double roll,double alpha,boolean through,
                 String back,double range,double pageTime,String pageFx,String move,double moveSpeed,double moveAmount) {}
    static final int BOARD_PAGES=12,BOARD_LAYERS=120,BOARD_MAX=1024,LINES=12;

    static BufferedImage decode(byte[] bytes,int max) throws IOException {
        if(bytes.length<33 || bytes.length>524288) throw new IOException("PNG size");
        ByteBuffer b=ByteBuffer.wrap(bytes);
        if(b.getLong()!=0x89504e470d0a1a0aL || b.getInt()!=13 || b.getInt()!=0x49484452) throw new IOException("PNG header");
        int w=b.getInt(),h=b.getInt();
        if(w<1 || h<1 || w>max || h>max) throw new IOException("PNG bounds");
        var img=ImageIO.read(new ByteArrayInputStream(bytes));
        if(img==null || img.getWidth()!=w || img.getHeight()!=h) throw new IOException("PNG");
        return img;
    }

    static byte[] encode(BufferedImage image) throws IOException {
        var stream=new ByteArrayOutputStream();
        ImageIO.write(image,"png",stream);
        return stream.toByteArray();
    }

    static Skin skin(byte[] data) throws IOException {
        var in=new DataInputStream(new ByteArrayInputStream(data));
        int n=in.readUnsignedShort();
        if(n<1 || n>16) throw new IOException("player name");
        String name=new String(in.readNBytes(n),StandardCharsets.US_ASCII);
        int slim=in.readUnsignedByte();
        if(!name.matches("[a-zA-Z0-9_]{1,16}") || slim>1) throw new IOException("player skin");
        BufferedImage img=decode(in.readAllBytes(),256);
        if(img.getWidth()!=img.getHeight() || img.getWidth()%64!=0) throw new IOException("skin dimensions");
        return new Skin(name,slim==1,encode(img));
    }

    static String str(JsonObject o,String key,String fallback){ return o.has(key)?o.get(key).getAsString():fallback; }
    static double number(JsonObject o,String key,double def,double min,double max){
        double v=o.has(key)?o.get(key).getAsDouble():def;
        if(!Double.isFinite(v)) throw new IllegalArgumentException();
        return Math.clamp(v,min,max);
    }
    /** Число стиля простой панели: не число — по умолчанию (как Holo.f 1.8.9). */
    static double soft(JsonObject o,String key,double def,double min,double max){
        try{
            double v=o.has(key)?o.get(key).getAsDouble():def;
            return Math.clamp(Double.isFinite(v)?v:def,min,max);
        }catch(RuntimeException e){return Math.clamp(def,min,max);}
    }
    static String text(JsonObject o,String key,String def){
        try{return o.has(key) && !o.get(key).isJsonNull()?o.get(key).getAsString():def;}catch(RuntimeException e){return def;}
    }
    static boolean flag(JsonObject o,String key,boolean def){
        try{return o.has(key) && o.get(key).isJsonPrimitive()?o.get(key).getAsBoolean():def;}catch(RuntimeException e){return def;}
    }
    static List<String> strings(JsonElement e) throws IOException {
        var l=new ArrayList<String>();
        if(e!=null && e.isJsonArray())for(var x:e.getAsJsonArray()){
            String s=x.isJsonNull()?"":x.getAsString();
            if(s.length()>512)throw new IOException("line length");
            l.add(s);
        }
        if(l.size()>LINES)throw new IOException("too many lines");
        return l;
    }

    // ---------- шрифт (атлас mc189_font 1.8.9, иначе системный) ----------

    /** Атлас HoloText.AtlasFont: заголовок «высота_ячейки масштаб верх_букв ширина высота гладкий», строки «код x y шаг». */
    record Atlas(BufferedImage img,Map<Integer,float[]> glyphs,int cell,int cap,double line,boolean smooth) {}
    static Atlas atlas;
    static boolean atlasTried;
    static final Font AWT=new Font(Font.SANS_SERIF,Font.BOLD,30);

    /** Тот же атлас, что у окон (Mono, resources.py кладёт в honoka26/ jar), для проверок — в папке -Dhoka26.font (loader/res). */
    static synchronized Atlas atlas(){
        if(atlasTried)return atlas;
        atlasTried=true;
        try{
            byte[] txt,png;
            try(var a=PanelData.class.getResourceAsStream("/honoka26/mc189_font.txt");
                var b=PanelData.class.getResourceAsStream("/honoka26/mc189_font.png")){
                txt=a==null?null:a.readAllBytes();png=b==null?null:b.readAllBytes();
            }
            String dir=System.getProperty("hoka26.font");
            if((txt==null || png==null) && dir!=null){
                var d=Path.of(dir);
                var p=Files.isRegularFile(d.resolve("mc189_font.png"))?d.resolve("mc189_font.png"):d.resolve("assets/minecraft/textures/font/mc189_font.png");
                txt=Files.readAllBytes(d.resolve("mc189_font.txt"));png=Files.readAllBytes(p);
            }
            if(txt==null || png==null){Log.line("шрифт голограмм 1.8.9 не найден — системный");return null;}
            var lines=new String(txt,StandardCharsets.UTF_8).split("\\R");
            String[] h=lines[0].trim().split(" ");
            int cell=Integer.parseInt(h[0]),cap=Integer.parseInt(h[2]);
            double line=9/Double.parseDouble(h[1]); // строка игры — 9 единиц интерфейса
            var map=new HashMap<Integer,float[]>();
            for(int i=1;i<lines.length;i++){
                String[] p=lines[i].trim().split(" ");
                if(p.length<4)continue;
                map.put(Integer.parseInt(p[0]),new float[]{Integer.parseInt(p[1]),Integer.parseInt(p[2]),Float.parseFloat(p[3])});
            }
            var img=ImageIO.read(new ByteArrayInputStream(png));
            if(img==null || map.isEmpty())throw new IOException("атлас");
            atlas=new Atlas(img,map,cell,cap,line,h.length>5 && h[5].equals("1"));
            Log.line("шрифт голограмм 1.8.9: "+map.size()+" знаков");
        }catch(IOException|RuntimeException e){Log.error("шрифт голограмм",e);}
        return atlas;
    }

    // ---------- пакет honoka:panel ----------

    static JsonObject images(JsonObject msg){
        return msg.has("images") && msg.get("images").isJsonObject()?msg.getAsJsonObject("images"):new JsonObject();
    }

    /** Разбор show/hide. Картинки проверяются здесь (PNG до 1024², как раньше), рисует InWorld на потоке игры. */
    static Panel panel(byte[] data) throws IOException {
        var msg=JsonParser.parseString(new String(data,StandardCharsets.UTF_8)).getAsJsonObject();
        long id=msg.get("id").getAsLong();
        if("hide".equals(str(msg,"op","show")))return new Panel(id,0,0,0,0,false,null,null,null,null);
        var style=msg.getAsJsonObject("style");
        var imgs=images(msg);
        for(var e:imgs.entrySet())decode(Base64.getDecoder().decode(e.getValue().getAsString()),BOARD_MAX);
        double x=number(msg,"x",0,-30000000,30000000),y=number(msg,"y",0,-4096,4096),z=number(msg,"z",0,-30000000,30000000);
        if(style.has("board") && style.get("board").isJsonObject()){
            var b=style.getAsJsonObject("board");
            double ppb=number(b,"ppb",100,5,2000);
            int n=b.has("pages") && b.get("pages").isJsonArray()?Math.max(1,Math.min(BOARD_PAGES,b.getAsJsonArray("pages").size())):1;
            var board=new Board(n,number(b,"w",300,8,4000)/ppb,number(b,"h",160,8,4000)/ppb,ppb,str(b,"look","fixed"),
                number(b,"yaw",0,-36000,36000),number(b,"pitch",0,-90,90),number(b,"roll",0,-36000,36000),number(b,"alpha",1,0,1),
                flag(b,"through",false),str(b,"back","read"),number(b,"range",64,2,64),number(b,"pageTime",5,.5,600),str(b,"pageFx","fade"),
                str(b,"move","none"),number(b,"moveSpeed",1,-100,100),number(b,"moveAmount",1,-100,100));
            // opacity панели (модуль шлёт 0) к холсту не применяется
            return new Panel(id,x,y,z,160/ppb,!"bottom".equals(str(b,"anchor","center")),style,imgs,board,null);
        }
        // страницы: style.pages, без них — lines (Holo.style)
        var pages=new ArrayList<List<String>>();
        if(style.has("pages") && style.get("pages").isJsonArray())for(var pg:style.getAsJsonArray("pages"))pages.add(strings(pg));
        if(pages.isEmpty())pages.add(strings(style.get("lines")));
        if(pages.size()>BOARD_PAGES)throw new IOException("too many pages");
        var anims=new ArrayList<Anim>();
        var an=style.get("anim");
        var list=new ArrayList<JsonObject>();
        if(an!=null && an.isJsonObject())list.add(an.getAsJsonObject());
        if(an!=null && an.isJsonArray())for(var e:an.getAsJsonArray())if(e.isJsonObject())list.add(e.getAsJsonObject());
        for(var a:list){
            String type=text(a,"type","none");
            if(!type.equals("none") && anims.size()<8)anims.add(new Anim(type,soft(a,"speed",1,-100,100),soft(a,"amount",1,-100,100)));
        }
        var look=new Look(pages.size(),text(style,"billboard","full"),soft(style,"yaw",0,-36000,36000),soft(style,"pitch",0,-36000,36000),
            flag(style,"see_through",false),anims.toArray(Anim[]::new),Math.max(.5,soft(style,"page_time",4,.5,1e6)),soft(style,"opacity",1,0,1));
        return new Panel(id,x,y,z,soft(style,"size",1,.05,20),text(style,"anchor","bottom").equals("center"),style,imgs,null,look);
    }

    // ---------- в мире: движение, страницы, поза (чистые функции — их же проверяет PanelCheck) ----------

    /** Движение холста (World.one): {прибавка к y, spin в градусах, множитель масштаба}. */
    static double[] move(Board b,double t){
        double q=t*b.moveSpeed(),dy=0,spin=0,k=1;
        switch(b.move()){
            case "bob" -> dy=Math.sin(q*Math.PI)*.12*b.moveAmount();
            case "spin" -> spin=q*90;
            case "sway" -> spin=Math.sin(q*Math.PI*.5)*20*b.moveAmount();
            case "pulse" -> k=1+Math.sin(q*Math.PI)*.06*b.moveAmount();
            default -> {}
        }
        return new double[]{dy,spin,k};
    }

    /** Страница холста (Render.board): {номер, множитель прозрачности, сдвиг slide в точках холста}. */
    static double[] boardPage(Board b,double t){
        int n=b.pages();
        if(n<=1)return new double[]{0,1,0};
        double T=b.pageTime(),c=t/T,f=(c-Math.floor(c))*T,k=1,slide=0;
        int at=(int)Math.floorMod((long)Math.floor(c),n);
        if(!b.pageFx().equals("none"))k=Math.min(1,Math.min(f,T-f)/Math.min(.35,T/4));
        if(b.pageFx().equals("slide"))slide=(f<T/2?1:-1)*(1-k)*(1-k)*b.bw()*b.ppb()*.25;
        return new double[]{at,k,slide};
    }

    /** Анимации простой панели (Holo.draw): {bob, доп. yaw, масштаб, множитель прозрачности}. */
    static double[] anims(Anim[] list,double t,Random rnd){
        double alpha=1,scale=1,yaw=0,bob=0;
        for(var a:list){
            double w=t*a.speed();
            switch(a.type()){
                case "bob" -> bob+=Math.sin(w*Math.PI)*.12*a.amount();
                case "spin" -> yaw+=w*90;
                case "sway" -> yaw+=Math.sin(w*Math.PI*.5)*20*a.amount();
                case "pulse" -> scale*=1+Math.sin(w*Math.PI)*.06*a.amount();
                case "fade" -> alpha*=.6+.4*Math.sin(w*Math.PI);
                case "flicker" -> alpha*=rnd.nextFloat()<.04*a.amount()?.3:1;
                default -> {}
            }
        }
        return new double[]{bob,yaw,scale,alpha};
    }

    /** Страница простой панели: смена с затуханием 0,3 с (Holo.draw). {номер, множитель прозрачности}. */
    static double[] simplePage(int n,double T,double t){
        if(n<=1)return new double[]{0,1};
        double cyc=t/T,fr=(cyc-Math.floor(cyc))*T;
        return new double[]{(int)cyc%n,Math.min(1,Math.min(fr/.3,(T-fr)/.3))};
    }

    /** Поза холста (World.one): точки холста → мир от камеры. null — сзади при back none. */
    static Matrix4f boardPose(Board b,boolean center,double dx,double dy,double dz,double spin,double k,float camYaw,float camPitch){
        var m=new Matrix4f().translate((float)dx,(float)dy,(float)dz);
        boolean behind;
        if(b.look().equals("fixed")){
            m.rotateY((float)Math.toRadians(-b.yaw()-spin));
            m.rotateX((float)Math.toRadians(b.pitch()));
            double y=Math.toRadians(b.yaw()+spin),p=Math.toRadians(b.pitch());
            behind=-(dx*Math.cos(p)*Math.sin(y)+dy*Math.sin(p)-dz*Math.cos(p)*Math.cos(y))<0;
        }else{
            m.rotateY((float)Math.toRadians(-camYaw+spin));
            if(b.look().equals("full"))m.rotateX((float)Math.toRadians(camPitch));
            behind=Math.cos(Math.toRadians(spin))<0;
        }
        if(behind && b.back().equals("none"))return null;
        if(b.roll()!=0)m.rotateZ((float)Math.toRadians(-b.roll()));
        m.scale((float)(behind && b.back().equals("read")?k:-k),(float)-k,(float)k);
        double w=b.bw()*b.ppb(),h=b.bh()*b.ppb();
        return m.translate((float)(-w/2),(float)(center?-h/2:-h),0);
    }

    /** Поза простой панели (Holo.draw): точки картинки → мир от камеры; dy уже с bob, k — блоков на точку. */
    static Matrix4f simplePose(Look l,double dx,double dy,double dz,double yaw,double k,float camYaw,float camPitch){
        var m=new Matrix4f().translate((float)dx,(float)dy,(float)dz);
        switch(l.billboard()){
            case "full" -> m.rotateY((float)Math.toRadians(-camYaw)).rotateX((float)Math.toRadians(camPitch));
            case "y" -> m.rotateY((float)Math.toRadians(-camYaw));
            default -> m.rotateY((float)Math.toRadians(-l.yaw())).rotateX((float)Math.toRadians(l.pitch()));
        }
        if(yaw!=0)m.rotateY((float)Math.toRadians(yaw));
        return m.scale((float)-k,(float)-k,(float)k);
    }
}
