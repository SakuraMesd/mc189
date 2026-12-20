package honoka.loader26;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.*;

/**
 * Свободный холст — перенос Canvas.java 1.8.9 (docs/GPT-MENU.md) построчно: те же разбор, значения по умолчанию,
 * масштаб (поле 0.94, четверти), фигуры (скругление, градиент, сглаженный край, рамка, свечение), текст Monocraft
 * (стиль pixel, тень, перенос), картинки (высота по пропорциям, оттенок, smooth), значки, pixels, line, bar,
 * кнопки (наведение, pixel_hover, glow_hover, выключенная ×0.45), появление 180 мс, расширение панели 260 мс,
 * float/blink/pulse; клик — верхняя кнопка под мышью забирает его, даже с пустым action.
 * Канал honoka:canvas: 1 SHOW json | 2 CLOSE id | 6 HUD json; ответ honoka:canvasc: 2 CLICK {menu, el} | 3 CLOSED id.
 */
final class CanvasView implements Win {
    static final int VERSION=1, MAX_JSON=200_000, MAX_ELS=500;

    /** Элемент холста. */
    static final class El {
        String id="", type="", text="", action="", tab="", icon="", img="", style="", align="left", font="main", anim="";
        double x, y, w, h, size=9, radius, border, glowSize, value, max, alpha=1, x2, y2;
        int color, color2, borderColor, glow, textColor, hover;
        boolean across, hasGlow, hasHover, shadow, wrap, smooth, on=true;
        String[] rows;
        Map<Character,Integer> pal;
        // HUD: привязка к краю экрана, выражения вместо чисел, условие показа, повтор ({i} — номер)
        String anchor="bottom", textRaw="";
        Expr[] ex;
        Expr showIf;
        int repeat=1;
    }

    /** числовые поля, где можно выражение */
    static final String[] EXPR={"x","y","w","h","x2","y2","value","max","alpha"};

    String id="", tab="";
    double w=640, h=360;
    int dim=0x66060810;
    boolean full, draft, silent, forceTab, hud;
    List<El> els=new ArrayList<>();
    /** когда элемент появился впервые (плавное появление) */
    final Map<String,Long> born=new HashMap<>();

    /** Вкладка с панелью anim:"expand" раскрывается от нажатой кнопки; все дети панели — одна матрица и одни часы. */
    static final class Expansion {
        final long start;
        final double x, y, dx, dy, initial;
        Expansion(El source,El panel,long now){
            start=now;
            x=panel.x+panel.w/2;
            y=panel.y+panel.h/2;
            dx=source.x+source.w/2-x;
            dy=source.y+source.h/2-y;
            initial=Math.min(1,Math.min(source.w/panel.w,source.h/panel.h));
        }
        double remaining(long now){
            double u=Math.max(0,1-(now-start)/260e6);
            return u*u*u;
        }
        void apply(double left){
            double scale=1-(1-initial)*left;
            Gfx.translate(x+dx*left,y+dy*left);
            Gfx.scale(scale,scale);
            Gfx.translate(-x,-y);
        }
    }
    private Expansion expansion;

    void switchTab(El source,long now){
        tab=source.action.substring(4);
        expansion=null;
        if(tab.isEmpty())return;
        for(El e:els){
            if(e.tab.equals(tab) && e.anim.equals("expand") && e.w>0 && e.h>0){
                expansion=new Expansion(source,e,now);
                for(El item:els)if(item.tab.equals(tab))born.put(item.id,now-180_000_000L);
                break;
            }
        }
    }

    int dw=1280, dh=720;
    double sc=1, ox, oy;
    /** прозрачность рисуемого сейчас элемента */
    private double al=1;

    // ---------- разбор ----------
    static String s(JsonObject o,String k,String def){
        JsonElement e=o.get(k);
        return e==null || !e.isJsonPrimitive()?def:e.getAsString();
    }
    static double n(JsonObject o,String k,double def){
        try{
            JsonElement e=o.get(k);
            double v=e==null || !e.isJsonPrimitive()?def:e.getAsDouble();
            return Double.isNaN(v) || Math.abs(v)>1e5?def:v;
        }catch(NumberFormatException x){return def;}
    }
    static boolean b(JsonObject o,String k,boolean def){
        JsonElement e=o.get(k);
        return e==null || !e.isJsonPrimitive()?def:e.getAsBoolean();
    }
    /** «#RRGGBB» или «#AARRGGBB» → ARGB. */
    static int argb(String s,int def){
        if(s==null)return def;
        String t=s.startsWith("#")?s.substring(1):s;
        try{
            if(t.length()==6)return 0xFF000000|Integer.parseInt(t,16);
            if(t.length()==8)return (int)Long.parseLong(t,16);
        }catch(NumberFormatException ignored){}
        return def;
    }

    static CanvasView parse(String json,boolean draft){return parse(json,draft,false);}
    /** lenient — HUD: битый элемент пропускается (в журнал), лишние сверх 500 отбрасываются. */
    static CanvasView parse(String json,boolean draft,boolean lenient){
        if(json.length()>MAX_JSON)throw new IllegalArgumentException("описание больше "+MAX_JSON/1000+" КБ");
        JsonObject o=JsonParser.parseString(json).getAsJsonObject();
        CanvasView c=new CanvasView();
        c.draft=draft;
        c.id=s(o,"id","menu");
        c.w=Math.max(40,Math.min(4000,n(o,"w",640)));
        c.h=Math.max(40,Math.min(4000,n(o,"h",360)));
        c.dim=argb(s(o,"dim",null),0x66060810);
        c.full=b(o,"full",false);
        c.tab=s(o,"tab","");
        c.forceTab=b(o,"force_tab",false);
        JsonElement l=o.get("els");
        if(l!=null && l.isJsonArray()){
            JsonArray a=l.getAsJsonArray();
            if(a.size()>MAX_ELS && !lenient)throw new IllegalArgumentException("элементов больше "+MAX_ELS);
            for(int i=0;i<Math.min(a.size(),MAX_ELS);i++){
                if(!a.get(i).isJsonObject())continue;
                if(!lenient){c.els.add(el(a.get(i).getAsJsonObject(),i));continue;}
                try{c.els.add(el(a.get(i).getAsJsonObject(),i));}
                catch(RuntimeException bad){Log.line("HUD: элемент "+s(a.get(i).getAsJsonObject(),"id","?")+" пропущен: "+bad.getMessage());}
            }
        }
        return c;
    }

    static El el(JsonObject o,int i){
        El e=new El();
        e.id=s(o,"id","el"+i);
        e.type=s(o,"type","rect");
        boolean btn=e.type.equals("button");
        e.x=n(o,"x",0);
        e.y=n(o,"y",0);
        e.w=n(o,"w",btn?100:0);
        e.h=n(o,"h",btn?24:0);
        e.x2=n(o,"x2",e.x);
        e.y2=n(o,"y2",e.y);
        e.text=s(o,"text","").replace("§","");
        e.size=Math.max(3,Math.min(200,n(o,"size",9)));
        e.radius=Math.max(0,n(o,"radius",0));
        e.border=Math.max(0,n(o,"border",0));
        e.alpha=Math.max(0,Math.min(1,n(o,"alpha",1)));
        e.value=n(o,"value",0);
        e.max=n(o,"max",100);
        e.style=s(o,"style","");
        e.align=s(o,"align",btn?"center":"left");
        e.font=s(o,"font","main");
        e.anim=s(o,"anim","");
        e.icon=s(o,"icon","");
        e.img=s(o,"img","");
        e.action=s(o,"action","");
        e.tab=s(o,"tab","");
        boolean light=e.type.equals("text") || e.type.equals("icon") || e.type.equals("image") || e.type.equals("line");
        e.color=argb(s(o,"color",null),light?0xFFFFFFFF:Ui.SUB);
        e.color2=argb(s(o,"color2",null),e.color);
        e.across="right".equals(s(o,"dir","down"));
        e.borderColor=argb(s(o,"border_color",null),Ui.EDGE);
        e.hasGlow=o.has("glow");
        e.glow=argb(s(o,"glow",null),0x80000000);
        e.glowSize=Math.max(0,Math.min(60,n(o,"glow_size",8)));
        e.textColor=argb(s(o,"text_color",null),0xFFFFFFFF);
        e.hasHover=o.has("hover_color");
        e.hover=argb(s(o,"hover_color",null),e.color);
        e.shadow=b(o,"shadow",false);
        e.wrap=b(o,"wrap",false);
        e.smooth=b(o,"smooth",true);
        e.on=b(o,"enabled",true);
        e.textRaw=e.text;
        e.anchor=s(o,"anchor","bottom");
        e.repeat=(int)Math.max(1,Math.min(64,n(o,"repeat",1)));
        for(int k=0;k<EXPR.length;k++){
            JsonElement v=o.get(EXPR[k]);
            if(v!=null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isString()){
                if(e.ex==null)e.ex=new Expr[EXPR.length];
                e.ex[k]=Expr.parse(v.getAsString());
            }
        }
        if(o.has("show_if"))e.showIf=Expr.parse(s(o,"show_if","1"));
        if(o.has("rows") && o.get("rows").isJsonArray()){
            JsonArray r=o.getAsJsonArray("rows");
            e.rows=new String[Math.min(64,r.size())];
            for(int k=0;k<e.rows.length;k++){
                String t=r.get(k).getAsString();
                e.rows[k]=t.length()>64?t.substring(0,64):t;
            }
            e.pal=new HashMap<>();
            if(o.has("pal") && o.get("pal").isJsonObject())
                for(Map.Entry<String,JsonElement> p:o.getAsJsonObject("pal").entrySet())
                    if(p.getKey().length()==1)e.pal.put(p.getKey().charAt(0),argb(p.getValue().getAsString(),0xFFFF00FF));
        }
        return e;
    }

    // ---------- HUD ----------
    /** Точка привязки на экране sw×sh. */
    static double[] anchor(String a,double sw,double sh){
        double x=a.endsWith("left")?0:a.endsWith("right")?sw:sw/2;
        double y=a.startsWith("top")?0:a.startsWith("bottom")?sh:sh/2;
        return new double[]{x,y};
    }
    private static double val(El e,int k,double now,Map<String,Double> v){
        return e.ex!=null && e.ex[k]!=null?e.ex[k].eval(v):now;
    }
    /** Кадр HUD: единицы — интерфейса игры (sw×sh), sf — пикселей в единице (сглаженный край — 1 пиксель). */
    void drawHud(double sw,double sh,double sf,Map<String,Double> v){
        sc=sf;
        v.put("screen_w",sw);
        v.put("screen_h",sh);
        for(El e:els){
            for(int i=0;i<e.repeat;i++){
                v.put("i",(double)i);
                if(e.showIf!=null && e.showIf.eval(v)==0)continue;
                if(e.ex!=null){
                    e.x=val(e,0,e.x,v);
                    e.y=val(e,1,e.y,v);
                    e.w=val(e,2,e.w,v);
                    e.h=val(e,3,e.h,v);
                    e.x2=val(e,4,e.x2,v);
                    e.y2=val(e,5,e.y2,v);
                    e.value=val(e,6,e.value,v);
                    e.max=val(e,7,e.max,v);
                    e.alpha=Math.max(0,Math.min(1,val(e,8,e.alpha,v)));
                }
                e.text=Expr.fill(e.textRaw,v);
                double[] a=anchor(e.anchor,sw,sh);
                al=e.alpha;
                Gfx.push();
                try{
                    Gfx.translate(a[0],a[1]);
                    anim(e,System.nanoTime());
                    one(e,false);
                }finally{Gfx.pop();}
            }
        }
        al=1;
        v.remove("i");
    }

    /** Новое описание того же меню: плавно появляются только новые элементы, выбранная вкладка остаётся. */
    void update(CanvasView n){
        boolean same=id.equals(n.id);
        if(!same)born.clear();
        if(same && !n.forceTab && hasTab(n,tab))n.tab=tab;
        id=n.id;
        w=n.w;
        h=n.h;
        dim=n.dim;
        full=n.full;
        expansion=null;
        tab=n.tab;
        els=n.els;
        draft=n.draft;
    }
    static boolean hasTab(CanvasView c,String t){
        for(El e:c.els)if(!t.isEmpty() && e.tab.equals(t))return true;
        return false;
    }

    // ---------- рисование ----------
    private int col(int argb){return (int)Math.round((argb>>>24)*al)<<24|argb&0xFFFFFF;}

    static int mix(int a,int b,double t){
        int r=0;
        for(int s=0;s<32;s+=8)r|=(int)Math.round((a>>>s&255)*(1-t)+(b>>>s&255)*t)<<s;
        return r;
    }

    private static final int SEG=6;

    /** Контур прямоугольника со скруглением r: точки по кругу, SEG+1 на угол. */
    static double[] outline(double x,double y,double w,double h,double r){
        r=Math.max(0,Math.min(r,Math.min(w,h)/2));
        double[] p=new double[(SEG+1)*8];
        double[] cx={x+w-r,x+r,x+r,x+w-r},cy={y+r,y+r,y+h-r,y+h-r};
        for(int c=0,i=0;c<4;c++)
            for(int k=0;k<=SEG;k++){
                double a=Math.PI/2*(c+(double)k/SEG);
                p[i++]=cx[c]+Math.cos(a)*r;
                p[i++]=cy[c]-Math.sin(a)*r;
            }
        return p;
    }

    /** Полоса между двумя контурами: цвет a у внутреннего, b у внешнего. */
    private void ring(double[] in,double[] out,int a,int b){Gfx.cur.ring(in,out,col(a),col(b));}

    /** Залитая фигура: градиент вниз (или вправо), скругление, сглаженный край, рамка, свечение. */
    private void shape(double x,double y,double w,double h,double r,int c1,int c2,boolean across,double bw,int bc,boolean glow,int gc,double gs){
        if(w<=0 || h<=0)return;
        double[] o=outline(x,y,w,h,r);
        double px=1/sc;
        if(glow && gs>0)ring(o,outline(x-gs,y-gs,w+2*gs,h+2*gs,r+gs),gc,gc&0xFFFFFF);
        if((c1>>>24)!=0 || (c2>>>24)!=0){
            int n=o.length/2;
            int[] oc=new int[n];
            for(int k=0;k<n;k++)oc[k]=col(mix(c1,c2,Math.max(0,Math.min(1,across?(o[2*k]-x)/w:(o[2*k+1]-y)/h))));
            Gfx.cur.fan(x+w/2,y+h/2,col(mix(c1,c2,0.5)),o,oc);
            if(r>0 && bw<=0 && c1==c2)ring(o,outline(x-px,y-px,w+2*px,h+2*px,r+px),c1,c1&0xFFFFFF);
        }
        if(bw>0){
            bw=Math.min(bw,Math.min(w,h)/2);
            ring(outline(x+bw,y+bw,w-2*bw,h-2*bw,Math.max(0,r-bw)),o,bc,bc);
            if(r>0)ring(o,outline(x-px,y-px,w+2*px,h+2*px,r+px),bc,bc&0xFFFFFF);
        }
    }

    /** Ширина строки в единицах холста. */
    private static double width(El e,String t){
        return (e.font.equals("pixel")?Ui.headerWidth(null,t):Ui.width(null,t))*e.size/Ui.LINE;
    }
    private void line(El e,String t,double x,double y,int c){
        if(t.isEmpty())return;
        double k=e.size/Ui.LINE;
        Gfx.push();
        Gfx.translate(x,y);
        Gfx.scale(k,k);
        if(e.shadow)put(e,t,1,(c>>>24)*2/3<<24);
        put(e,t,0,c);
        Gfx.pop();
    }
    private void put(El e,String t,double d,int c){
        int a=col(c);
        if((a>>>24)<4)return;
        if(!e.font.equals("pixel")){
            Ui.textA(null,t,d,d,a);
            return;
        }
        double x=d;
        for(char q:t.toUpperCase(Locale.ROOT).toCharArray()){
            Ui.textA(null,String.valueOf(q),x,d,a);
            x+=Ui.width(null,String.valueOf(q))+1;
        }
    }
    private void text(El e,double x,double y,double w,double h,int c){
        List<String> ls=new ArrayList<>();
        if(e.wrap && w>0)ls=Ui.wrap(null,e.text,(int)(w*Ui.LINE/e.size));
        else ls.addAll(Arrays.asList(e.text.split("\n")));
        double step=e.size*1.2,ty=y;
        if(h>0)ty=y+(h-step*(ls.size()-1)-e.size*8/9)/2;
        for(String q:ls){
            double tw=width(e,q),tx=x;
            if(e.align.equals("center"))tx=w>0?x+(w-tw)/2:x-tw/2;
            else if(e.align.equals("right"))tx=w>0?x+w-tw:x-tw;
            line(e,q,tx,ty,c);
            ty+=step;
        }
    }

    /** Высота/ширина картинки по пропорциям (Canvas.image 1.8.9): {w, h}. */
    static double[] imageSize(double w,double h,int tw,int th){
        if(w<=0)w=h>0?h*tw/th:tw;
        if(h<=0)h=w*th/tw;
        return new double[]{w,h};
    }
    private void image(El e,double x,double y,double w,double h){
        var t=CanvasImages.get(e.img);
        if(t==null){ // ещё качается: заглушка
            shape(x,y,w,h,e.radius,0x40222838,0x40222838,false,1,0x60FFFFFF,false,0,0);
            return;
        }
        double[] s=imageSize(w,h,t.w(),t.h());
        w=s[0];h=s[1];
        var setup=t.setup(e.smooth);
        if(e.radius<=0)Gfx.cur.image(setup,x,y,w,h,col(e.color));
        else Gfx.cur.texFan(setup,x,y,w,h,outline(x,y,w,h,e.radius),col(e.color));
    }

    /** Цветные значки из атласа меню режимов. */
    static final Set<String> COLORED=Set.of("farm","sword","bed","crafting","cubes","party","pistol","tnt","pickaxe","island","rifle","soon","ic_currency","ic_online");

    /** Значок: цветной из атласа меню режимов (rifle, sword, bed…) или пиксельный 8×8 цветом. */
    private void icon(String name,double x,double y,double size,int c){
        if(COLORED.contains(name) && ModesView.atlas()){
            int[] s=ModesView.SPR.get(name);
            if(s!=null){
                double k=size/Math.max(s[2],s[3]),iw=s[2]*k,ih=s[3]*k;
                ModesView.spr(name,x+(size-iw)/2,y+(size-ih)/2,iw,ih,(float)al);
                return;
            }
        }
        Gfx.push();
        Gfx.translate(x,y);
        Gfx.scale(size/8,size/8);
        Ui.icon(Ui.iconByName(name),0,0,col(c));
        Gfx.pop();
    }

    /** Рисунок из символов: rows — строки, pal — символ → цвет, прочее прозрачно. */
    private void pixels(El e){
        if(e.rows==null || e.rows.length==0)return;
        int cols=1;
        for(String r:e.rows)cols=Math.max(cols,r.length());
        double p=e.w>0?e.w/cols:1;
        for(int r=0;r<e.rows.length;r++){
            String q=e.rows[r];
            for(int i=0;i<q.length();){
                int j=i+1;
                while(j<q.length() && q.charAt(j)==q.charAt(i))j++;
                Integer c=e.pal.get(q.charAt(i));
                if(c!=null)Ui.rect(e.x+i*p,e.y+r*p,(j-i)*p,p,col(c));
                i=j;
            }
        }
    }

    boolean visible(El e){return e.tab.isEmpty() || e.tab.equals(tab);}
    static boolean over(El e,double mx,double my){return mx>=e.x && mx<e.x+e.w && my>=e.y && my<e.y+e.h;}

    @Override public void size(int w,int h){
        dw=w;
        dh=h;
        double part=full?1:0.94;
        sc=Math.min(dw*part/this.w,dh*part/this.h);
        if(!full && sc>1)sc=Math.floor(sc*4)/4; // четвертями — ровнее пиксели
        ox=Math.round((dw-this.w*sc)/2);
        oy=Math.round((dh-this.h*sc)/2);
    }
    @Override public boolean dims(){return false;}

    @Override public void draw(int mx,int my,float pt){
        size(dw,dh);
        al=1;
        Ui.rect(0,0,dw,dh,dim);
        Gfx.push();
        try{
            Gfx.translate(ox,oy);
            Gfx.scale(sc,sc);
            double cx=(mx-ox)/sc,cy=(my-oy)/sc;
            long now=System.nanoTime();
            double left=expansion==null?0:expansion.remaining(now);
            if(left==0)expansion=null;
            int fresh=0;
            for(El e:els){
                if(!visible(e))continue;
                Long t=born.get(e.id);
                // черновик рисуется на глазах: новые элементы выходят по очереди
                if(t==null)born.put(e.id,t=now+(draft?Math.min(40,fresh++)*45_000_000L:0));
                double a=Gfx.headless?1:Math.max(0,Math.min(1,(now-t)/180e6));
                if(a<=0)continue;
                al=a*e.alpha;
                Gfx.push();
                try{
                    anim(e,now);
                    if(expansion!=null && !e.tab.isEmpty()){
                        if(e.anim.equals("veil"))al*=1-left;
                        else expansion.apply(left);
                    }
                    one(e,expansion==null && e.on && e.type.equals("button") && over(e,cx,cy));
                }finally{Gfx.pop();}
            }
            al=1;
            if(draft){
                El t=new El();
                t.size=7;
                t.shadow=true;
                line(t,"Черновик — видите только вы",4,h+3,0xB0FFFFFF);
            }
        }catch(RuntimeException x){
            if(Gfx.headless)throw x;
            Log.often("canvas-draw","холст "+id+": "+x);
        }finally{Gfx.pop();}
    }

    private void anim(El e,long now){
        if(e.anim.isEmpty() || Gfx.headless)return;
        double t=now/1e9;
        if(e.anim.equals("float"))Gfx.translate(0,Math.sin(t*2)*2);
        else if(e.anim.equals("blink"))al*=0.65+0.35*Math.sin(t*4);
        else if(e.anim.equals("pulse")){
            double k=1+Math.sin(t*3)*0.03,px=e.x+e.w/2,py=e.y+e.h/2;
            Gfx.translate(px,py);
            Gfx.scale(k,k);
            Gfx.translate(-px,-py);
        }
    }

    private void one(El e,boolean hover){
        String t=e.type;
        if(t.equals("rect")){
            shape(e.x,e.y,e.w,e.h,e.radius,e.color,e.color2,e.across,e.border,e.borderColor,e.hasGlow,e.glow,e.glowSize);
        }else if(t.equals("text")){
            text(e,e.x,e.y,e.w,e.h,e.color);
        }else if(t.equals("image")){
            image(e,e.x,e.y,e.w,e.h);
        }else if(t.equals("icon")){
            icon(e.icon,e.x,e.y,e.w>0?e.w:e.size,e.color);
        }else if(t.equals("pixels")){
            pixels(e);
        }else if(t.equals("line")){
            double lw=e.border>0?e.border:1,len=Math.max(1e-6,Math.hypot(e.x2-e.x,e.y2-e.y));
            double nx=-(e.y2-e.y)/len*lw/2,ny=(e.x2-e.x)/len*lw/2;
            int c=col(e.color);
            Gfx.cur.quad(new double[]{e.x+nx,e.y+ny,e.x2+nx,e.y2+ny,e.x2-nx,e.y2-ny,e.x-nx,e.y-ny},new int[]{c,c,c,c});
        }else if(t.equals("bar")){
            shape(e.x,e.y,e.w,e.h,e.radius,0xFF10131A,0xFF10131A,false,0,0,false,0,0);
            double f=e.max>0?Math.max(0,Math.min(1,e.value/e.max)):0;
            shape(e.x,e.y,e.w*f,e.h,e.radius,e.color,e.color2,true,0,0,e.hasGlow,e.glow,e.glowSize);
            if(e.border>0)shape(e.x,e.y,e.w,e.h,e.radius,0,0,false,e.border,e.borderColor,false,0,0);
        }else if(t.equals("button")){
            button(e,hover || e.action.startsWith("tab:") && e.action.substring(4).equals(tab));
        }
    }

    private void button(El e,boolean lit){
        int c1=e.color,c2=e.color2,bc=e.borderColor;
        if(lit){
            c1=e.hasHover?e.hover:mix(c1,c1&0xFF000000|0xFFFFFF,0.16);
            c2=e.hasHover?e.hover:mix(c2,c2&0xFF000000|0xFFFFFF,0.16);
            bc=mix(bc,0xFFFFFFFF,0.3);
        }
        if(!e.on)al*=0.45;
        if(e.style.equals("pixel_hover")){
            // те же три прямоугольника, что у ступенчатой плитки меню: в покое прозрачно, при наведении — заливка
            if(lit){
                double step=Math.min(e.radius,Math.min(e.w,e.h)/2);
                Ui.rect(e.x,e.y+step,e.w,e.h-2*step,col(c1));
                Ui.rect(e.x+step,e.y,e.w-2*step,step,col(c1));
                Ui.rect(e.x+step,e.y+e.h-step,e.w-2*step,step,col(c1));
            }
        }else{
            shape(e.x,e.y,e.w,e.h,e.radius,c1,c2,e.across,e.border,bc,e.hasGlow && (lit || !e.style.equals("glow_hover")),e.glow,e.glowSize);
        }
        double tx=e.x+4,tw=e.w-8;
        if(!e.icon.isEmpty()){
            double is=Math.max(4,Math.min(e.h-6,e.text.isEmpty()?e.h-6:e.size*1.6));
            if(e.text.isEmpty()){
                icon(e.icon,e.x+(e.w-is)/2,e.y+(e.h-is)/2,is,e.textColor);
            }else{
                icon(e.icon,tx+2,e.y+(e.h-is)/2,is,e.textColor);
                tx+=is+6;
                tw-=is+6;
            }
        }
        text(e,tx,e.y,tw,e.h,e.textColor);
    }

    // ---------- ввод ----------
    /** Что сделал клик: null — мимо; иначе кнопка, забравшая его (действие уже выполнено). */
    El press(int mx,int my){
        long now=System.nanoTime();
        if(expansion!=null && expansion.remaining(now)>0)return null;
        double cx=(mx-ox)/sc,cy=(my-oy)/sc;
        for(int i=els.size()-1;i>=0;i--){
            El e=els.get(i);
            if(!e.type.equals("button") || !visible(e) || !over(e,cx,cy))continue;
            if(!e.on || e.action.isEmpty())return e; // выключенная или пустая — забирает клик, ничего не делая
            if(e.action.startsWith("tab:")){
                switchTab(e,now);
            }else if(e.action.equals("close")){
                ModuleScreen.closeWin(this);
            }else if(draft){
                Studio.note("«"+e.text+"» → "+e.action);
            }else{
                JsonObject o=new JsonObject();
                o.addProperty("menu",id);
                o.addProperty("el",e.id);
                if(!MiniInput.send(id,e.id))send(2,o.toString());
            }
            return e;
        }
        return null;
    }
    @Override public void click(int mx,int my,int btn){
        if(btn!=0)return;
        press(mx,my);
    }
    @Override public void drag(int mx,int my){}
    @Override public void release(int mx,int my){}
    @Override public void wheel(int mx,int my,int d){}
    @Override public void key(char c,int code){if(code==1)ModuleScreen.closeWin(this);}
    @Override public void close(){if(!draft && !silent && !MiniInput.send(id,"close"))send(3,id);}
    @Override public String id(){return "canvas:"+id;}

    /** C→S honoka:canvasc: op + UTF-8. Проверка без окна — в sink. */
    static List<byte[]> sink;
    static void send(int op,String text){
        byte[] b=Channels.canvas(op,text);
        if(sink!=null){sink.add(b);return;}
        Channels.send("canvasc",b);
    }
    /** C→S honoka:canvasc: op + байты (студия: 4 REQ, 6 снимок; Canvas.send 1.8.9). */
    static void sendRaw(int op,byte[] d){
        byte[] b=new byte[1+d.length];
        b[0]=(byte)op;
        System.arraycopy(d,0,b,1,d.length);
        var s=sink;
        if(s!=null){synchronized(s){s.add(b);}return;}
        Channels.send("canvasc",b);
    }
}
