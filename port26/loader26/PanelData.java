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
    record Panel(long id,double x,double y,double z,double size,boolean center,byte[] png,int width,int height) {}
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
}

