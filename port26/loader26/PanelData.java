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
    /** Панель: простая (look — строки, как Holo 1.8.9) или холст (board — как World 1.8.9).
     *  png/width/height — первая страница; size, center — стиль. */
    record Panel(long id,double x,double y,double z,double size,boolean center,byte[] png,int width,int height,Board board,Look look) {}
    /** Страница простой панели: картинка w×h; точка панели — в (left, top) точках картинки; px — блоков на точку
     *  (при size 1 строка — 0,25 блока, как L в Holo.draw); smooth — сглаживание текстуры. */
    record Page(byte[] png,int w,int h,double left,double top,double px,boolean smooth) {}
    record Anim(String type,double speed,double amount) {}
    /** Как стоит простая панель (Holo.style 1.8.9): billboard full/y/fixed, yaw, pitch, see_through, anim, page_time. */
    record Look(Page[] pages,String billboard,double yaw,double pitch,boolean through,Anim[] anims,double pageTime) {}
    /** Холст голограммы (style.board, как Board 1.8.9 modules189/holograms): страницы уже собраны в PNG;
     *  bw, bh — размер холста в блоках (w/ppb, h/ppb); картинка покрывает точки холста left…right × top…bottom
     *  (без clip слои выходят за край — как в 1.8.9); smooth[i] — на странице есть слой без pixel. */
    record Board(byte[][] pages,boolean[] smooth,double bw,double bh,double ppb,double left,double top,double right,double bottom,
                 String look,double yaw,double pitch,double roll,double alpha,boolean through,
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

    // ---------- разметка текста (HoloText.parse 1.8.9) ----------

    static final int B=1,I=2,U=4,S=8;
    static final int[] MC={0x000000,0x0000AA,0x00AA00,0x00AAAA,0xAA0000,0xAA00AA,0xFFAA00,0xAAAAAA,
        0x555555,0x5555FF,0x55FF55,0x55FFFF,0xFF5555,0xFF55FF,0xFFFF55,0xFFFFFF};
    static final String[] NAMES={"black","dark_blue","dark_green","dark_aqua","dark_red","dark_purple","gold","gray",
        "dark_gray","blue","green","aqua","red","light_purple","yellow","white"};
    /** Знак строки: код, цвет RGB, b/i/u/s. */
    record Ch(int cp,int rgb,int fx) {}

    static int hex(String s){
        s=s.trim();
        if(s.startsWith("#"))s=s.substring(1);
        if(s.length()==3)s=""+s.charAt(0)+s.charAt(0)+s.charAt(1)+s.charAt(1)+s.charAt(2)+s.charAt(2);
        if(s.length()!=6)return -1;
        try{return Integer.parseInt(s,16);}catch(NumberFormatException e){return -1;}
    }
    static int named(String s){
        for(int i=0;i<NAMES.length;i++)if(NAMES[i].equals(s))return MC[i];
        return -1;
    }
    static int lerp(int a,int b,double t){
        int r=0;
        for(int s=0;s<24;s+=8)r|=(int)Math.round((a>>s&255)*(1-t)+(b>>s&255)*t)<<s;
        return r;
    }
    /** Как HoloText.parse: &x/§x, &#RRGGBB, <#hex>, <color:…>, имена, <gradient:…>, b/i/u/s, reset. Картинки, шрифты,
     *  rainbow, wave, shake, obf — разбираются, но не рисуются (знаки obf — как есть). */
    static List<Ch> parse(String s,int def){
        var out=new ArrayList<Ch>();
        var grads=new ArrayList<int[]>();
        var gi=new ArrayList<Integer>();
        int color=def,fx=0,grad=-1;
        for(int i=0;i<s.length();){
            char c=s.charAt(i);
            if((c=='&' || c=='§') && i+1<s.length()){
                char k=Character.toLowerCase(s.charAt(i+1));
                if(k=='#' && i+8<=s.length() && hex(s.substring(i+2,i+8))>=0){color=hex(s.substring(i+2,i+8));grad=-1;i+=8;continue;}
                int d="0123456789abcdef".indexOf(k);
                if(d>=0){color=MC[d];fx=0;grad=-1;i+=2;continue;}
                int f="lonmk".indexOf(k);
                if(f>=0){fx|=new int[]{B,I,U,S,0}[f];i+=2;continue;}
                if(k=='r'){color=def;fx=0;grad=-1;i+=2;continue;}
            }
            if(c=='<'){
                int e=s.indexOf('>',i);
                if(e>i){
                    String tag=s.substring(i+1,e),t=tag.toLowerCase(Locale.ROOT);
                    boolean ok=true;
                    if(t.startsWith("#") && hex(t)>=0){color=hex(t);grad=-1;}
                    else if((t.startsWith("color:") || t.startsWith("c:")) && hex(t.substring(t.indexOf(':')+1))>=0){color=hex(t.substring(t.indexOf(':')+1));grad=-1;}
                    else if(named(t)>=0){color=named(t);grad=-1;}
                    else if(t.startsWith("gradient")){
                        var cs=new ArrayList<Integer>();
                        for(String x:tag.split(":"))if(hex(x)>=0 && !x.equalsIgnoreCase("gradient"))cs.add(hex(x));
                        if(cs.size()<2){cs.clear();cs.add(0xFF5555);cs.add(0x5555FF);}
                        grads.add(cs.stream().mapToInt(Integer::intValue).toArray());
                        grad=grads.size()-1;
                    }
                    else if(t.startsWith("rainbow") || t.equals("obf") || t.equals("obfuscated") || t.equals("wave") || t.equals("shake")
                        || t.startsWith("font:") || t.startsWith("img:")){}
                    else if(t.equals("b") || t.equals("bold"))fx|=B;
                    else if(t.equals("i") || t.equals("italic"))fx|=I;
                    else if(t.equals("u") || t.equals("underline"))fx|=U;
                    else if(t.equals("s") || t.equals("st") || t.equals("strike"))fx|=S;
                    else if(t.equals("reset") || t.equals("r")){color=def;fx=0;grad=-1;}
                    else if(t.startsWith("/")){
                        String n=t.substring(1);
                        if(n.equals("gradient"))grad=-1;
                        else if(n.equals("b") || n.equals("bold"))fx&=~B;
                        else if(n.equals("i") || n.equals("italic"))fx&=~I;
                        else if(n.equals("u") || n.equals("underline"))fx&=~U;
                        else if(n.equals("s") || n.equals("st") || n.equals("strike"))fx&=~S;
                        else if(n.equals("color") || n.equals("c") || n.startsWith("#") || named(n)>=0)color=def;
                        else if(!(n.startsWith("rainbow") || n.startsWith("obf") || n.equals("wave") || n.equals("shake") || n.equals("font")))ok=false;
                    }else ok=false;
                    if(ok){i=e+1;continue;}
                }
            }
            int cp=s.codePointAt(i);
            i+=Character.charCount(cp);
            out.add(new Ch(cp,color,fx));
            gi.add(grad);
        }
        // градиент: цвет по месту знака в своей группе
        for(int g=0;g<grads.size();g++){
            int n=0,k=0;
            for(int x:gi)if(x==g)n++;
            int[] cs=grads.get(g);
            for(int j=0;j<out.size();j++){
                if(gi.get(j)!=g)continue;
                double t=n<=1?0:(double)k++/(n-1),seg=t*(cs.length-1);
                int a=Math.min(cs.length-2,(int)seg);
                out.set(j,new Ch(out.get(j).cp(),lerp(cs[a],cs[a+1],seg-a),out.get(j).fx()));
            }
        }
        return out;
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

    // ---------- простая панель (Holo.style/draw 1.8.9) ----------

    /** Стиль простой панели; величины — в строках (1 = высота строки), как в Holo 1.8.9. */
    static final class Style {
        double size=1,opacity=1,spacing=1,pad=.25,border,bgAlpha=.25,imageAlpha=1;
        int align,color=0xFFFFFF,bg=0,borderColor=0xFFFFFF;
        boolean center,shadow=true,bgOn=true;
        BufferedImage image;
    }

    static Panel panel(byte[] data) throws IOException {
        var msg=JsonParser.parseString(new String(data,StandardCharsets.UTF_8)).getAsJsonObject();
        long id=msg.get("id").getAsLong();
        if("hide".equals(str(msg,"op","show")))return new Panel(id,0,0,0,0,false,null,0,0,null,null);
        var style=msg.getAsJsonObject("style");
        if(style.has("board") && style.get("board").isJsonObject())return board(id,msg,style.getAsJsonObject("board"));
        // страницы: style.pages, без них — lines (Holo.style)
        var pages=new ArrayList<List<String>>();
        if(style.has("pages") && style.get("pages").isJsonArray())for(var pg:style.getAsJsonArray("pages"))pages.add(strings(pg));
        if(pages.isEmpty())pages.add(strings(style.get("lines")));
        if(pages.size()>BOARD_PAGES)throw new IOException("too many pages");
        var st=new Style();
        st.size=soft(style,"size",1,.05,20);
        st.opacity=soft(style,"opacity",1,0,1);
        st.spacing=soft(style,"line_spacing",1,.5,4);
        String al=text(style,"align","center");
        st.align=al.equals("left")?-1:al.equals("right")?1:0;
        st.color=Math.max(0,hex(text(style,"color","#ffffff")));
        st.center=text(style,"anchor","bottom").equals("center");
        st.shadow=flag(style,"shadow",true);
        var bg=style.has("bg") && style.get("bg").isJsonObject()?style.getAsJsonObject("bg"):new JsonObject();
        st.bgOn=flag(bg,"on",true);
        int c=hex(text(bg,"color","#000000"));
        st.bg=c>=0?c:0;
        st.bgAlpha=soft(bg,"alpha",.25,0,1);
        // padding в строках (1.8.9: 0…4); больше 4 — старый вид PANELS.md, в точках (40 на строку)
        double pad=soft(bg,"padding",.25,0,256);
        st.pad=pad>4?pad/40:pad;
        // картинка фона непрозрачная, если прозрачность не задана явно (Holo.style)
        st.imageAlpha=bg.has("image_alpha")?soft(bg,"image_alpha",1,0,1):bg.has("alpha")?st.bgAlpha:1;
        st.border=soft(bg,"border",0,0,1);
        int bc=hex(text(bg,"border_color","#ffffff"));
        st.borderColor=bc>=0?bc:0xFFFFFF;
        String key=text(bg,"image","");
        if(!key.isEmpty() && msg.has("images") && msg.getAsJsonObject("images").has(key))
            st.image=decode(Base64.getDecoder().decode(msg.getAsJsonObject("images").get(key).getAsString()),1024);
        var anims=new ArrayList<Anim>();
        var an=style.get("anim");
        var list=new ArrayList<JsonObject>();
        if(an!=null && an.isJsonObject())list.add(an.getAsJsonObject());
        if(an!=null && an.isJsonArray())for(var e:an.getAsJsonArray())if(e.isJsonObject())list.add(e.getAsJsonObject());
        for(var a:list){
            String type=text(a,"type","none");
            if(!type.equals("none") && anims.size()<8)anims.add(new Anim(type,soft(a,"speed",1,-100,100),soft(a,"amount",1,-100,100)));
        }
        var out=new Page[pages.size()];
        for(int i=0;i<out.length;i++)out[i]=bake(pages.get(i),st);
        var look=new Look(out,text(style,"billboard","full"),soft(style,"yaw",0,-36000,36000),soft(style,"pitch",0,-36000,36000),
            flag(style,"see_through",false),anims.toArray(Anim[]::new),Math.max(.5,soft(style,"page_time",4,.5,1e6)));
        return new Panel(id,number(msg,"x",0,-30000000,30000000),number(msg,"y",0,-4096,4096),
            number(msg,"z",0,-30000000,30000000),st.size,st.center,out[0].png(),out[0].w(),out[0].h(),null,look);
    }

    static int shade(int rgb){ return ((rgb>>16&255)/4)<<16 | ((rgb>>8&255)/4)<<8 | (rgb&255)/4; }

    /** Ширина знака в строках (с жирным +0,06 — как Holo.width). */
    static double adv(Atlas f,FontMetrics m,Ch c){
        double a;
        if(f!=null){var g=f.glyphs().getOrDefault(c.cp(),f.glyphs().get((int)'?'));a=g==null?.5:g[2]/f.line();}
        else a=m.charWidth(c.cp())/40.0;
        return a+((c.fx()&B)!=0?.06:0);
    }

    /** Страница простой панели одной картинкой — раскладка Holo.draw 1.8.9: фон x −W/2−pad…W/2+pad,
     *  y top−pad…top+total+pad (top = −total у anchor bottom, −total/2 у center), рамка снаружи, тень +0,08. */
    static Page bake(List<String> src,Style st) throws IOException {
        var f=atlas();
        var probe=new BufferedImage(1,1,BufferedImage.TYPE_INT_ARGB).createGraphics();
        FontMetrics fm;
        try{fm=probe.getFontMetrics(AWT);}finally{probe.dispose();}
        var lines=new ArrayList<List<Ch>>();
        for(String s:src)lines.add(parse(s,st.color));
        double W=0,total=0;
        double[] lw=new double[lines.size()];
        for(int i=0;i<lw.length;i++){
            for(var c:lines.get(i))lw[i]+=adv(f,fm,c);
            W=Math.max(W,lw[i]);
            total+=st.spacing;
        }
        double top=st.center?-total/2:-total,pad=st.pad,b=st.bgOn?st.border:0;
        double bw=W+2*pad+2*b,bh=total+2*pad+2*b,unit=f!=null?f.line():40;
        // больше 1024 точек — мельче картинка, размер в мире прежний
        double u=unit*Math.min(1,BOARD_MAX/(Math.max(bw,bh)*unit));
        int w=Math.max(1,(int)Math.ceil(bw*u)),h=Math.max(1,(int)Math.ceil(bh*u));
        double ox=(W/2+pad+b)*u,oy=(-top+pad+b)*u;
        var canvas=new BufferedImage(w,h,BufferedImage.TYPE_INT_ARGB);
        var g=canvas.createGraphics();
        try{
            // строки → точки картинки
            g.translate(ox,oy);
            g.scale(u,u);
            float op=(float)st.opacity;
            double x0=-W/2-pad,x1=W/2+pad,y0=top-pad,y1=top+total+pad;
            if(st.bgOn){
                if(st.image!=null){
                    g.setComposite(AlphaComposite.SrcOver.derive(op*(float)st.imageAlpha));
                    g.drawImage(st.image,new AffineTransform((x1-x0)/st.image.getWidth(),0,0,(y1-y0)/st.image.getHeight(),x0,y0),null);
                }else if(st.bgAlpha>0){
                    g.setComposite(AlphaComposite.SrcOver.derive(op*(float)st.bgAlpha));
                    g.setColor(new Color(st.bg));
                    g.fill(new java.awt.geom.Rectangle2D.Double(x0,y0,x1-x0,y1-y0));
                }
                if(b>0){
                    g.setComposite(AlphaComposite.SrcOver.derive(op));
                    g.setColor(new Color(st.borderColor));
                    g.fill(new java.awt.geom.Rectangle2D.Double(x0-b,y0-b,x1-x0+2*b,b));
                    g.fill(new java.awt.geom.Rectangle2D.Double(x0-b,y1,x1-x0+2*b,b));
                    g.fill(new java.awt.geom.Rectangle2D.Double(x0-b,y0,b,y1-y0));
                    g.fill(new java.awt.geom.Rectangle2D.Double(x1,y0,b,y1-y0));
                }
            }
            g.setComposite(AlphaComposite.SrcOver.derive(op));
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            var tinted=new HashMap<Long,BufferedImage>();
            double y=top;
            for(int i=0;i<lines.size();i++){
                var line=lines.get(i);
                double x=st.align<0?-W/2:st.align>0?W/2-lw[i]:-lw[i]/2,base=y;
                for(var c:line){
                    boolean bold=(c.fx()&B)!=0;
                    double a=adv(f,fm,c);
                    if(c.cp()!=' '){
                        if(st.shadow)glyph(g,f,tinted,c,x+.08,base+.08,shade(c.rgb()));
                        glyph(g,f,tinted,c,x,base,c.rgb());
                        if(bold && f!=null)glyph(g,f,tinted,c,x+.07,base,c.rgb()); // жирный атласа — второй раз со сдвигом
                    }
                    g.setColor(new Color(c.rgb()));
                    if((c.fx()&U)!=0)g.fill(new java.awt.geom.Rectangle2D.Double(x,base+.9,a,.07));
                    if((c.fx()&S)!=0)g.fill(new java.awt.geom.Rectangle2D.Double(x,base+.45,a,.07));
                    x+=a;
                }
                y+=st.spacing;
            }
        }finally{g.dispose();}
        return new Page(encode(canvas),w,h,ox,oy,.25*st.size/u,f==null || f.smooth());
    }

    /** Знак в (x, base) строк: атлас — ячейка с верхом на capTop выше строки (HoloText.AtlasFont), наклон i ±0,18. */
    static void glyph(Graphics2D g,Atlas f,Map<Long,BufferedImage> tinted,Ch c,double x,double base,int rgb){
        boolean it=(c.fx()&I)!=0;
        if(f==null){
            var t=g.getTransform();
            g.translate(x,base+31/40.0);
            g.scale(1/40.0,1/40.0);
            if(it)g.shear(-.18*40/30,0);
            g.setFont(AWT);
            g.setColor(new Color(rgb));
            g.drawString(new String(Character.toChars(c.cp())),0,0);
            g.setTransform(t);
            return;
        }
        var q=f.glyphs().getOrDefault(c.cp(),f.glyphs().get((int)'?'));
        if(q==null)return;
        int cw=(int)Math.ceil(q[2])+2;
        long key=(long)c.cp()<<24|rgb;
        var img=tinted.get(key);
        if(img==null){
            img=new BufferedImage(cw,f.cell(),BufferedImage.TYPE_INT_ARGB);
            for(int yy=0;yy<f.cell();yy++)for(int xx=0;xx<cw;xx++){
                int sx=(int)q[0]+xx,sy=(int)q[1]+yy;
                if(sx>=f.img().getWidth() || sy>=f.img().getHeight())continue;
                int p=f.img().getRGB(sx,sy);
                int r=(p>>16&255)*(rgb>>16&255)/255,gg=(p>>8&255)*(rgb>>8&255)/255,bb=(p&255)*(rgb&255)/255;
                img.setRGB(xx,yy,p&0xFF000000|r<<16|gg<<8|bb);
            }
            tinted.put(key,img);
        }
        double k=1/f.line(),gy=base-f.cap()*k,sk=it?.18:0;
        // верх ячейки сдвинут вправо на sk, низ — влево (Holo.glyph)
        var m=new AffineTransform(k,0,-2*sk/f.cell(),k,x+sk,gy);
        g.drawImage(img,m,null);
    }

    // ---------- холст (Board/Layer 1.8.9) ----------

    /** Холст: слои paint/image каждой страницы — в одну картинку (значения по умолчанию — как Board/Layer 1.8.9).
     *  Рисунки берутся из msg.images по имени src — тем же путём, что bg.image у обычной панели. */
    static Panel board(long id,JsonObject msg,JsonObject b) throws IOException {
        double w=number(b,"w",300,8,4000),h=number(b,"h",160,8,4000),ppb=number(b,"ppb",100,5,2000);
        var imgs=msg.has("images") && msg.get("images").isJsonObject()?msg.getAsJsonObject("images"):new JsonObject();
        var cache=new HashMap<String,BufferedImage>();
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
        boolean[] smooth=new boolean[n];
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
                    boolean pixel=flag(l,"pixel",false);
                    smooth[i]|=!pixel;
                    var t=g.getTransform();
                    var c=g.getComposite();
                    g.setComposite(AlphaComposite.SrcOver.derive((float)number(l,"alpha",1,0,1)));
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,pixel?
                        RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR:RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    // поворот вокруг середины слоя, отражение — как Layer 1.8.9
                    g.translate(x+lw/2,y+lh/2);
                    g.rotate(Math.toRadians(number(l,"rot",0,-36000,36000)));
                    g.scale(flag(l,"flipX",false)?-1:1,flag(l,"flipY",false)?-1:1);
                    g.drawImage(img,new AffineTransform(lw/img.getWidth(),0,0,lh/img.getHeight(),-lw/2,-lh/2),null);
                    g.setTransform(t);
                    g.setComposite(c);
                }
            }finally{g.dispose();}
            out[i]=encode(canvas);
        }
        var board=new Board(out,smooth,w/ppb,h/ppb,ppb,left,top,right,bottom,str(b,"look","fixed"),number(b,"yaw",0,-36000,36000),
            number(b,"pitch",0,-90,90),number(b,"roll",0,-36000,36000),number(b,"alpha",1,0,1),flag(b,"through",false),
            str(b,"back","read"),number(b,"range",64,2,64),number(b,"pageTime",5,.5,600),str(b,"pageFx","fade"),
            str(b,"move","none"),number(b,"moveSpeed",1,-100,100),number(b,"moveAmount",1,-100,100));
        // opacity панели (модуль шлёт 0) к холсту не применяется
        return new Panel(id,number(msg,"x",0,-30000000,30000000),number(msg,"y",0,-4096,4096),
            number(msg,"z",0,-30000000,30000000),160/ppb,!"bottom".equals(str(b,"anchor","center")),out[0],W,H,board,null);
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
        int n=b.pages().length;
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
