package honoka.loader26;

import com.google.gson.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.*;
import javax.imageio.ImageIO;

final class PanelData {
    record Skin(String name,boolean slim,byte[] png) {}
    record Panel(long id,double x,double y,double z,double size,boolean center,byte[] png,int width,int height,Board board) {
        Panel(long id,double x,double y,double z,double size,boolean center,byte[] png,int width,int height){
            this(id,x,y,z,size,center,png,width,height,null);
        }
    }
    /** Холст голограммы (style.board, как Board 1.8.9 modules189/holograms): страницы уже собраны в PNG;
     *  bw, bh — размер холста в блоках (w/ppb, h/ppb); картинка покрывает точки холста left…right × top…bottom
     *  (без clip слои выходят за край — как в 1.8.9); width/height у Panel — размер картинки в пикселях. */
    record Board(byte[][] pages,double bw,double bh,double ppb,double left,double top,double right,double bottom,
                 String look,double yaw,double pitch,double roll,double alpha,
                 String back,double range,double pageTime,String move,double moveSpeed,double moveAmount) {}
    static final int BOARD_PAGES=12,BOARD_LAYERS=120,BOARD_MAX=1024;
    static final Pattern MARK = Pattern.compile("(?i)&#([0-9a-f]{6})|<(?:color:)?#([0-9a-f]{6})>|<gradient:#([0-9a-f]{6}):#([0-9a-f]{6})>|</gradient>|<reset>|&r");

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

    static byte[] uploadBody(byte[] png,boolean slim) throws IOException {
        if(png.length>31995)throw new IOException("skin too large");
        BufferedImage image=decode(png,64);
        if(image.getWidth()!=64 || image.getHeight()!=64)throw new IOException("skin dimensions");
        // The server currently discards capes. Always include a zero-length cape field.
        return ByteBuffer.allocate(5+png.length).put((byte)(slim?1:0)).putShort((short)png.length)
            .put(png).putShort((short)0).array();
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

    static Color color(String s) { return new Color(Integer.parseInt(s.replace("#",""),16)); }
    static String str(JsonObject o,String key,String fallback){ return o.has(key)?o.get(key).getAsString():fallback; }
    static double number(JsonObject o,String key,double def,double min,double max){
        double v=o.has(key)?o.get(key).getAsDouble():def;
        if(!Double.isFinite(v)) throw new IllegalArgumentException();
        return Math.clamp(v,min,max);
    }

    static void line(Graphics2D g,String s,int x,int y,Color base){
        var m=MARK.matcher(s);
        int start=0;
        Color ink=base, end=null;
        while(true){
            boolean more=m.find();
            String piece=s.substring(start,more?m.start():s.length());
            int width=g.getFontMetrics().stringWidth(piece);
            g.setPaint(end==null || width==0?ink:new GradientPaint(x,y,ink,x+width,y,end));
            g.drawString(piece,x,y);
            x+=width;
            if(!more)break;
            start=m.end();
            end=null;
            if(m.group(3)!=null){ink=color(m.group(3));end=color(m.group(4));}
            else if(m.group(1)!=null) ink=color(m.group(1));
            else if(m.group(2)!=null) ink=color(m.group(2));
            else ink=base;
        }
    }

    static Panel panel(byte[] data) throws IOException {
        var msg=JsonParser.parseString(new String(data,StandardCharsets.UTF_8)).getAsJsonObject();
        long id=msg.get("id").getAsLong();
        if("hide".equals(str(msg,"op","show")))return new Panel(id,0,0,0,0,false,null,0,0);
        var style=msg.getAsJsonObject("style");
        if(style.has("board") && style.get("board").isJsonObject())return board(id,msg,style.getAsJsonObject("board"));
        var lines=style.has("lines")?style.getAsJsonArray("lines"):new JsonArray();
        if(lines.size()>12) throw new IOException("too many lines");
        var bg=style.has("bg")?style.getAsJsonObject("bg"):new JsonObject();
        BufferedImage image=null;
        String key=str(bg,"image","");
        if(!key.isEmpty())image=decode(Base64.getDecoder().decode(msg.getAsJsonObject("images").get(key).getAsString()),1024);
        int padding=(int)number(bg,"padding",8,0,64);
        int step;
        step=(int)(40*number(style,"line_spacing",1,.5,2));
        int w=image==null?1:image.getWidth(),h=Math.max(40,step*lines.size()+padding*2);
        if(image!=null)h=Math.max(h,image.getHeight());
        Font font=new Font(Font.SANS_SERIF,Font.BOLD,30);
        var temp=new BufferedImage(1,1,2).createGraphics();
        try {
            for(var l:lines){
                String s=l.getAsString();
                if(s.length()>512)throw new IOException("line length");
                w=Math.max(w,temp.getFontMetrics(font).stringWidth(MARK.matcher(s).replaceAll(""))+2*padding);
            }
        }finally{temp.dispose();}
        w=Math.min(w,1024);
        BufferedImage canvas=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);
        Graphics2D g=canvas.createGraphics();
        try{
            float opacity=(float)number(style,"opacity",1,0,1);
            if(!bg.has("on") || bg.get("on").getAsBoolean()){
                g.setComposite(AlphaComposite.SrcOver.derive(opacity*(float)number(bg,"alpha",.25,0,1)));
                g.setColor(color(str(bg,"color","#000000")));
                g.fillRect(0,0,w,h);
                if(image!=null)g.drawImage(image,0,0,w,h,null);
            }
            g.setComposite(AlphaComposite.SrcOver.derive(opacity));
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setFont(font);
            int y=padding+31;
            for(var l:lines){
                String s=l.getAsString();
                int width=g.getFontMetrics().stringWidth(MARK.matcher(s).replaceAll(""));
                int x=switch(str(style,"align","center")){case "left"->padding;case "right"->w-padding-width;default->(w-width)/2;};
                line(g,s,x,y,color(str(style,"color","#ffffff")));
                y+=step;
            }
        }finally{g.dispose();}
        return new Panel(id,number(msg,"x",0,-30000000,30000000),number(msg,"y",0,-4096,4096),
            number(msg,"z",0,-30000000,30000000),number(style,"size",1,.1,10),
            "center".equals(str(style,"anchor","bottom")),encode(canvas),w,h);
    }

    static boolean flag(JsonObject o,String key,boolean def){
        return o.has(key) && o.get(key).isJsonPrimitive()?o.get(key).getAsBoolean():def;
    }
    /** Холст: слои paint/image каждой страницы — в одну картинку (значения по умолчанию — как Board/Layer 1.8.9).
     *  Рисунки берутся из msg.images по имени src — тем же путём, что bg.image у обычной панели. */
    static Panel board(long id,JsonObject msg,JsonObject b) throws IOException {
        double w=number(b,"w",300,8,4000),h=number(b,"h",160,8,4000),ppb=number(b,"ppb",100,5,2000);
        var imgs=msg.has("images") && msg.get("images").isJsonObject()?msg.getAsJsonObject("images"):new JsonObject();
        var cache=new java.util.HashMap<String,BufferedImage>();
        var pages=b.has("pages") && b.get("pages").isJsonArray()?b.getAsJsonArray("pages"):new JsonArray();
        int n=Math.max(1,Math.min(BOARD_PAGES,pages.size()));
        // без clip слои могут выходить за холст (holo3: слой 438 при w 300) — картинка берёт и их, до 4000 точек
        double left=0,top=0,right=w,bottom=h;
        if(!flag(b,"clip",false))for(int i=0;i<n && i<pages.size();i++){
            if(!pages.get(i).isJsonArray())continue;
            for(var e:pages.get(i).getAsJsonArray()){
                if(!e.isJsonObject())continue;
                var l=e.getAsJsonObject();
                String type=str(l,"type","shape");
                if(flag(l,"hide",false) || !(type.equals("paint") || type.equals("image")))continue;
                double x=number(l,"x",0,-8000,8000),y=number(l,"y",0,-8000,8000);
                double lw=number(l,"w",100,-8000,8000),lh=number(l,"h",40,-8000,8000);
                // повёрнутый слой — по описанной окружности
                double r=number(l,"rot",0,-36000,36000)%360==0?0:Math.hypot(lw,lh)/2;
                double cx=x+lw/2,cy=y+lh/2,hx=r>0?r:Math.abs(lw)/2,hy=r>0?r:Math.abs(lh)/2;
                left=Math.min(left,cx-hx);right=Math.max(right,cx+hx);top=Math.min(top,cy-hy);bottom=Math.max(bottom,cy+hy);
            }
        }
        left=Math.max(left,w/2-2000);right=Math.min(right,w/2+2000);top=Math.max(top,h/2-2000);bottom=Math.min(bottom,h/2+2000);
        // больше 1024 пикселей — уменьшаем картинку, размер в мире прежний
        double sc=Math.min(1,BOARD_MAX/Math.max(right-left,bottom-top));
        int W=Math.max(1,(int)Math.round((right-left)*sc)),H=Math.max(1,(int)Math.round((bottom-top)*sc));
        byte[][] out=new byte[n][];
        for(int i=0;i<n;i++){
            var canvas=new BufferedImage(W,H,BufferedImage.TYPE_INT_ARGB);
            var g=canvas.createGraphics();
            try{
                g.scale(sc,sc);
                g.translate(-left,-top);
                var page=i<pages.size() && pages.get(i).isJsonArray()?pages.get(i).getAsJsonArray():new JsonArray();
                int count=0;
                for(var e:page){
                    if(!e.isJsonObject() || count++>=BOARD_LAYERS)continue;
                    var l=e.getAsJsonObject();
                    String type=str(l,"type","shape"),src=str(l,"src","");
                    if(flag(l,"hide",false) || !(type.equals("paint") || type.equals("image")))continue;
                    if(src.isEmpty() || !imgs.has(src)){Log.line("панель "+id+": нет рисунка «"+src+"» в images");continue;}
                    var img=cache.get(src);
                    if(img==null){
                        img=decode(Base64.getDecoder().decode(imgs.get(src).getAsString()),BOARD_MAX);
                        cache.put(src,img);
                    }
                    double x=number(l,"x",0,-8000,8000),y=number(l,"y",0,-8000,8000);
                    double lw=number(l,"w",100,-8000,8000),lh=number(l,"h",40,-8000,8000);
                    var t=g.getTransform();
                    var c=g.getComposite();
                    g.setComposite(AlphaComposite.SrcOver.derive((float)number(l,"alpha",1,0,1)));
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,flag(l,"pixel",false)?
                        RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR:RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    // поворот вокруг середины слоя, отражение — как Layer 1.8.9
                    g.translate(x+lw/2,y+lh/2);
                    g.rotate(Math.toRadians(number(l,"rot",0,-36000,36000)));
                    g.scale(flag(l,"flipX",false)?-1:1,flag(l,"flipY",false)?-1:1);
                    g.drawImage(img,new java.awt.geom.AffineTransform(lw/img.getWidth(),0,0,lh/img.getHeight(),-lw/2,-lh/2),null);
                    g.setTransform(t);
                    g.setComposite(c);
                }
            }finally{g.dispose();}
            out[i]=encode(canvas);
        }
        var board=new Board(out,w/ppb,h/ppb,ppb,left,top,right,bottom,str(b,"look","fixed"),number(b,"yaw",0,-36000,36000),
            number(b,"pitch",0,-90,90),number(b,"roll",0,-36000,36000),number(b,"alpha",1,0,1),str(b,"back","read"),
            number(b,"range",64,2,64),number(b,"pageTime",5,.5,600),str(b,"move","none"),
            number(b,"moveSpeed",1,-100,100),number(b,"moveAmount",1,-100,100));
        // opacity панели (модуль шлёт 0) к холсту не применяется
        return new Panel(id,number(msg,"x",0,-30000000,30000000),number(msg,"y",0,-4096,4096),
            number(msg,"z",0,-30000000,30000000),160/ppb,!"bottom".equals(str(b,"anchor","center")),out[0],W,H,board);
    }
}

