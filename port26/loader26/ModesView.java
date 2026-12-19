package honoka.loader26;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.texture.TextureResources;

/**
 * Меню выбора режима — перенос ModeSelect.java 1.8.9 (docs/MODES-MENU.md) построчно: окно из атласа
 * honoka26/modes_atlas (tools/cut_menu_atlas.py), небо со звёздами, карточки 80×96 с покачиванием и тряской,
 * прокрутка с инерцией и ползунком, «Закрыть». Клик по режиму — honoka:modesc (id режима).
 */
final class ModesView implements Win {
    static final ModesView INSTANCE=new ModesView();

    static final class Mode {
        String id="", name="", icon="soon", badge="", badgeText="", desc="";
        int color=-1, online=-1;
        boolean locked;
    }

    String title="Выбор режима";
    long currency=-1;
    int online=-1;
    final List<Mode> modes=new ArrayList<>();

    // ---------- атлас ----------
    static int texW=1, texH=1;
    static TextureSetup tex;
    static boolean texFailed, sprFailed;
    static final Map<String,int[]> SPR=new HashMap<>();

    /** Список кусков атласа (без текстуры — годится и для проверки без окна). */
    static boolean sprites(){
        if(!SPR.isEmpty())return true;
        if(sprFailed)return false;
        try(InputStream lst=ModesView.class.getResourceAsStream("/honoka26/modes_atlas.txt")){
            var r=new BufferedReader(new InputStreamReader(lst,StandardCharsets.UTF_8));
            for(String l;(l=r.readLine())!=null;){
                String[] p=l.trim().split("\\s+");
                if(p.length==5)SPR.put(p[0],new int[]{Integer.parseInt(p[1]),Integer.parseInt(p[2]),Integer.parseInt(p[3]),Integer.parseInt(p[4])});
            }
            return !SPR.isEmpty();
        }catch(Throwable t){sprFailed=true;Log.error("атлас меню режимов (список)",t);return false;}
    }
    static boolean atlas(){
        if(tex!=null)return true;
        if(Gfx.headless)return sprites(); // проверка без окна: без текстуры
        if(texFailed || !sprites())return false;
        try(InputStream in=ModesView.class.getResourceAsStream("/honoka26/modes_atlas.png");var img=NativeImage.read(in)){
            texW=img.getWidth();
            texH=img.getHeight();
            var t=TextureResources.from2dImage(()->"honoka modes atlas",img,Gfx.sampler(true));
            tex=Gfx.tex(t,true); // в 1.8.9 HoloText.upload(img, true) — линейная
            return true;
        }catch(Throwable t){texFailed=true;Log.error("атлас меню режимов",t);return false;}
    }
    static boolean has(String n){return SPR.containsKey(n);}

    /** Набор четвёрок атласа одним цветом (glBegin(GL_QUADS) … glEnd 1.8.9). */
    static final class Quads {
        float[] xy=new float[64], uv=new float[64];
        int n;
        /** Кусок атласа (точки атласа sx,sy,sw,sh) в прямоугольник экрана. */
        void quad(double sx,double sy,double sw,double sh,double x,double y,double w,double h){
            if(w<=0 || h<=0)return;
            if(n*8+8>xy.length){xy=Arrays.copyOf(xy,xy.length*2);uv=Arrays.copyOf(uv,uv.length*2);}
            float u0=(float)(sx/texW),v0=(float)(sy/texH),u1=(float)((sx+sw)/texW),v1=(float)((sy+sh)/texH);
            int k=n*8;
            xy[k]=(float)x;xy[k+1]=(float)y;xy[k+2]=(float)x;xy[k+3]=(float)(y+h);
            xy[k+4]=(float)(x+w);xy[k+5]=(float)(y+h);xy[k+6]=(float)(x+w);xy[k+7]=(float)y;
            uv[k]=u0;uv[k+1]=v0;uv[k+2]=u0;uv[k+3]=v1;uv[k+4]=u1;uv[k+5]=v1;uv[k+6]=u1;uv[k+7]=v0;
            n++;
        }
        void end(float r,float g,float b,float a){
            if(n==0 || tex==null && !Gfx.headless)return;
            int c=Math.round(Math.max(0,Math.min(1,a))*255)<<24|Math.round(r*255)<<16|Math.round(g*255)<<8|Math.round(b*255);
            Gfx.cur.tex(tex,Arrays.copyOf(xy,n*8),Arrays.copyOf(uv,n*8),c);
        }
    }

    static void spr(String n,double x,double y,double w,double h,float a){tinted(n,x,y,w,h,1f,1f,1f,a);}
    static void tinted(String n,double x,double y,double w,double h,float r,float g,float b,float a){
        int[] s=SPR.get(n);
        if(s==null || a<=0)return;
        var q=new Quads();
        q.quad(s[0],s[1],s[2],s[3],x,y,w,h);
        q.end(r,g,b,a);
    }
    /** Девять частей: углы как есть (cx, cy точек атласа → dx, dy на экране), края и середина тянутся. */
    static void nine(String n,double x,double y,double w,double h,int cx,int cy,double dx,double dy,float a){
        nine(n,x,y,w,h,cx,cy,dx,dy,a,true);
    }
    static void nine(String n,double x,double y,double w,double h,int cx,int cy,double dx,double dy,float a,boolean center){
        int[] s=SPR.get(n);
        if(s==null || a<=0)return;
        dx=Math.min(dx,w/2);
        dy=Math.min(dy,h/2);
        double[] sxs={s[0],s[0]+cx,s[0]+s[2]-cx,s[0]+s[2]};
        double[] sys={s[1],s[1]+cy,s[1]+s[3]-cy,s[1]+s[3]};
        double[] xs={x,x+dx,x+w-dx,x+w};
        double[] ys={y,y+dy,y+h-dy,y+h};
        var q=new Quads();
        for(int j=0;j<3;j++)
            for(int i=0;i<3;i++)
                if(center || i!=1 || j!=1)q.quad(sxs[i],sys[j],sxs[i+1]-sxs[i],sys[j+1]-sys[j],xs[i],ys[j],xs[i+1]-xs[i],ys[j+1]-ys[j]);
        q.end(1f,1f,1f,a);
    }
    /** Полоска (кнопка, заголовок, ярлык): концы по cap точек атласа. */
    static void strip(String n,double x,double y,double w,double h,int cap,float a){
        int[] s=SPR.get(n);
        if(s==null)return;
        double d=cap*h/s[3];
        nine(n,x,y,w,h,cap,0,d,0,a);
    }
    /** Вертикальный градиент (ARGB сверху и снизу). */
    static void vgrad(double x,double y,double w,double h,int top,int bot){
        Gfx.cur.quad(new double[]{x,y,x,y+h,x+w,y+h,x+w,y},new int[]{top,bot,bot,top});
    }
    /** Середина окна: тёмно-синий градиент и мелкие мерцающие звёзды. */
    static void sky(double x,double y,double w,double h,double t,float a){
        int al=(int)(255*a);
        vgrad(x,y,w,h,al<<24|0x0B1A5A,al<<24|0x060C2E);
        long seed=1189;
        for(int i=0;i<46;i++){
            seed=seed*6364136223846793005L+1442695040888963407L;
            double sx=((seed>>>33)%10000)/10000.0,sy=((seed>>>13)%10000)/10000.0;
            int big=(int)((seed>>>50)%5)==0?2:1;
            double tw=0.45+0.55*Math.abs(Math.sin(t*(0.6+(i%7)*0.17)+i));
            int sa=(int)(al*tw*(big==2?0.9:0.6));
            Ui.rect(Math.floor(x+3+sx*(w-6)),Math.floor(y+3+sy*(h-6)),big,big,sa<<24|(i%3==0?0x8ADEFF:0xFFFFFF));
        }
    }
    static double[] fit(String n,double bw,double bh){
        int[] s=SPR.get(n);
        if(s==null)return new double[]{bw,bh};
        double k=Math.min(bw/s[2],bh/s[3]);
        return new double[]{s[2]*k,s[3]*k};
    }

    // ---------- данные ----------
    void opened(){
        openedAt=System.currentTimeMillis();
        lastFrame=0;
        scroll=scrollTo=0;
        shake=-1;
        dragThumb=false;
    }
    void load(JsonObject o){
        // сначала всё разобрать, потом подменить: ошибка в середине не оставит окно полупустым
        String nt=str(o,"title","Выбор режима");
        long nc=o.has("currency")?o.get("currency").getAsLong():-1;
        int no=o.has("online")?o.get("online").getAsInt():-1;
        List<Mode> list=new ArrayList<>();
        JsonArray a=o.has("modes")?o.getAsJsonArray("modes"):new JsonArray();
        for(JsonElement e:a){
            if(!e.isJsonObject())continue;
            JsonObject j=e.getAsJsonObject();
            Mode m=new Mode();
            m.id=str(j,"id","");
            m.name=str(j,"name",m.id);
            m.icon=str(j,"icon","soon");
            m.badge=str(j,"badge","");
            m.badgeText=str(j,"badge_text","");
            m.desc=str(j,"desc","");
            m.color=j.has("color")?Ui.parseColor(str(j,"color",""),-1):-1;
            m.online=j.has("online")?j.get("online").getAsInt():-1;
            m.locked=j.has("locked") && j.get("locked").getAsBoolean();
            list.add(m);
        }
        title=nt;
        currency=nc;
        online=no;
        modes.clear();
        modes.addAll(list);
    }
    static String str(JsonObject o,String k,String def){
        JsonElement e=o.get(k);
        return e==null || e.isJsonNull()?def:e.getAsString();
    }
    /** C→S honoka:modesc; проверка без окна — в sink. */
    static List<byte[]> sink;
    void choose(Mode m){
        byte[] b=m.id.getBytes(StandardCharsets.UTF_8);
        if(sink!=null)sink.add(b);
        else Channels.send("modesc",b);
        ModuleScreen.closeWin(this);
    }

    // ---------- раскладка ----------
    static final int CW=80, CH=96, GAP=9, PAD=20, TOP=46, FOOT=60, SB=12;
    int w, h, sc=1, W, H;
    int px, py, pw, ph, gx, gy, gw, gh, cols, contentH;
    int bx, by, bw=84, bh=22;
    int tx0, ty0, tw0, th0;
    Object fr;
    int mx, my;
    long openedAt, lastFrame, shakeAt;
    int shake=-1;
    double scroll, scrollTo;
    boolean dragThumb;
    int dragY0;
    double dragS0;

    @Override public void size(int w,int h){
        this.w=w;
        this.h=h;
        sc=Ui.windowScale(h);
        W=w/sc;
        H=h/sc;
    }
    void layout(){
        cols=Math.max(2,Math.min(5,(W-2*PAD-SB-24+GAP)/(CW+GAP)));
        cols=Math.min(cols,Math.max(3,modes.size()));
        int rows=Math.max(1,(modes.size()+cols-1)/cols);
        contentH=rows*(CH+GAP)-GAP;
        gw=cols*(CW+GAP)-GAP;
        gh=Math.min(contentH,Math.max(CH,H-28-TOP-FOOT));
        pw=gw+2*PAD+SB;
        ph=TOP+gh+FOOT;
        px=(W-pw)/2;
        py=Math.max(14,(H-ph)/2+4);
        gx=px+PAD;
        gy=py+TOP;
        bx=px+(pw-bw)/2;
        by=py+ph-bh-12;
        tx0=gx+gw+6;
        ty0=gy;
        tw0=6;
        th0=gh;
        scrollTo=clampScroll(scrollTo);
        scroll=clampScroll(scroll);
    }
    double maxScroll(){return Math.max(0,contentH-gh);}
    double clampScroll(double s){return Math.max(0,Math.min(maxScroll(),s));}
    int[] cardPos(int i){return new int[]{gx+(i%cols)*(CW+GAP),gy+(i/cols)*(CH+GAP)-(int)Math.round(scroll)};}
    int cardAt(int x,int y){
        if(x<gx || x>=gx+gw || y<gy || y>=gy+gh)return -1;
        for(int i=0;i<modes.size();i++){
            int[] p=cardPos(i);
            if(x>=p[0] && x<p[0]+CW && y>=p[1] && y<p[1]+CH)return i;
        }
        return -1;
    }
    boolean overClose(int x,int y){return x>=bx && x<bx+bw && y>=by && y<by+bh;}
    int slide(long now){return Math.round((1-ease((now-openedAt)/1000.0/0.22))*10);}
    static float ease(double t){
        t=Math.max(0,Math.min(1,t));
        return (float)(1-Math.pow(1-t,3));
    }

    // ---------- рисование ----------
    @Override public void draw(int pmx,int pmy,float pt){
        Gfx.push();
        try{
            if(!atlas()){
                ModuleScreen.closeWin(this);
                return;
            }
            long now=System.currentTimeMillis();
            double dt=lastFrame==0?0:Math.min(0.1,(now-lastFrame)/1000.0);
            lastFrame=now;
            double t=(now-openedAt)/1000.0;
            mx=pmx/sc;
            my=pmy/sc;
            layout();
            scroll+=(scrollTo-scroll)*Math.min(1,dt*14);
            if(Math.abs(scrollTo-scroll)<0.05)scroll=scrollTo;
            Gfx.scale(sc,sc);
            float k=ease(t/0.22);
            int slide=slide(now);
            Gfx.translate(0,slide);

            // окно и заголовок
            sky(px+8,py+8,pw-16,ph-16,t,k);
            nine("window",px,py,pw,ph,16,16,12,12,k,false);
            String head=title.toUpperCase(Locale.ROOT);
            int hw=Ui.headerWidth(fr,head);
            int plW=Math.max(160,(int)(hw*1.5)+56),plH=28,plX=px+(pw-plW)/2,plY=py-12;
            strip("title",plX,plY,plW,plH,22,k);
            Gfx.push();
            try{
                Gfx.translate(plX+plW/2.0,plY+plH/2.0);
                Gfx.scale(1.5,1.5);
                shadowHeader(head,-hw/2.0,-4,0xFFFFFF);
            }finally{Gfx.pop();}
            // онлайн слева, кредиты справа
            if(online>=0){
                spr("ic_online",px+PAD,py+22,8,8.4,k);
                shadowText(online+" в игре",px+PAD+11,py+22,0xBFD8FF);
            }
            if(currency>=0){
                String c=String.valueOf(currency);
                int cw=Ui.width(fr,c);
                int ix=px+pw-PAD-SB-10;
                spr("ic_currency",ix,py+19,10,12,k);
                shadowText(c,ix-4-cw,py+21,0xFFFFFF);
            }

            // карточки (обрезка по видимой части сетки; glScissor 1.8.9 — в пикселях)
            int hover=dragThumb?-1:cardAt(mx,my-slide);
            Gfx.cur.clipPx((gx-6)*sc,(gy-12+slide)*sc,(gx+gw+6)*sc,(gy+gh+4+slide)*sc);
            for(int i=0;i<modes.size();i++){
                int[] p=cardPos(i);
                if(p[1]+CH<gy-8 || p[1]>gy+gh+8)continue;
                float ki=ease((t-0.06-i*0.04)/0.28);
                if(ki<=0)continue;
                double ox=0;
                if(i==shake){
                    double st=(now-shakeAt)/1000.0;
                    if(st<0.35)ox=Math.sin(st*60)*3*(1-st/0.35);
                    else shake=-1;
                }
                card(modes.get(i),p[0]+ox,p[1]+(1-ki)*10-(i==hover && !modes.get(i).locked?2:0),ki*k,i==hover,t);
            }
            Gfx.cur.unclip();
            // край прокрутки: карточки уходят под окно плавно
            if(scroll>0.5)vgrad(gx-6,gy-12,gw+12,12,(int)(255*k)<<24|0x0A1856,0x000A1856);
            if(scroll<maxScroll()-0.5)vgrad(gx-6,gy+gh-8,gw+12,12,0x00081040,(int)(255*k)<<24|0x081040);

            // прокрутка
            if(maxScroll()>0){
                nine("scroll_track",tx0,ty0,tw0,th0,0,8,0,4,k);
                double size=Math.max(18,(double)gh*gh/contentH);
                double ty=ty0+(th0-size)*scroll/maxScroll();
                nine("scroll_thumb",tx0,ty,tw0,size,0,8,0,4,k);
            }

            // описание и «Закрыть»
            String desc=hover>=0?modes.get(hover).desc:"";
            if(hover>=0 && modes.get(hover).locked && desc.isEmpty())desc="Скоро";
            if(desc.isEmpty())desc=modes.isEmpty()?"Режимов пока нет":"Выбери режим";
            desc=Ui.fit(fr,desc,pw-2*PAD);
            shadowText(desc,px+(pw-Ui.width(fr,desc))/2.0,by-16,hover>=0?0xDCE8FF:0x8FA6D8);
            boolean ch=overClose(mx,my-slide);
            strip("button_red",bx,by-(ch?1:0),bw,bh,20,k);
            if(ch)Ui.rect(bx+4,by+3-1,bw-8,bh-8,0x22FFFFFF);
            String cl="Закрыть";
            shadowText(cl,bx+(bw-Ui.width(fr,cl))/2.0,by+(bh-8)/2.0-(ch?1:0)-1,0xFFFFFF);
        }catch(RuntimeException e){
            if(Gfx.headless)throw e;
            Log.often("modes-draw","меню режимов: "+e);
        }finally{
            Gfx.cur.unclip();
            Gfx.pop();
        }
    }

    void card(Mode m,double x,double y,float a,boolean hov,double t){
        String base=m.locked?"card_locked":hov?"card_hover":"card";
        spr(base,x,y,CW,CH,a);
        // цвет режима — лёгкой подсветкой верхней части
        if(m.color>=0 && !m.locked){
            int al=(int)((hov?0x46:0x30)*a);
            Ui.rect(x+5,y+5,CW-10,CH*0.78-7,al<<24|(m.color&0xFFFFFF));
        }
        // значок
        String ic=has(m.icon)?m.icon:"soon";
        double[] s=fit(ic,CW*0.66,CH*0.5);
        double bob=hov && !m.locked?Math.sin(t*5)*1.6:0;
        double grow=hov && !m.locked?1.08:1;
        double iw=s[0]*grow,ih=s[1]*grow;
        double icx=x+CW/2.0,icy=y+CH*0.42+bob;
        float g=m.locked?0.5f:1f;
        tinted(ic,icx-iw/2,icy-ih/2,iw,ih,g,g,m.locked?0.58f:1f,a*(m.locked?0.8f:1f));
        // название в нижней полосе
        int na=Math.max(4,Math.min(255,(int)(a*255)))<<24;
        Ui.line(fr,m.name,x,y+CH*0.855-1,CW,0.5,CW-12,na|(m.locked?0x9AA3B8:0xFFFFFF),na|0x0A1238);
        // онлайн в правом верхнем углу
        if(m.online>=0 && !m.locked){
            String o=String.valueOf(m.online);
            int ow=Ui.width(fr,o);
            double ox=x+CW-7-ow;
            spr("ic_online",ox-8,y+7,6,6.3,a);
            shadowTextA(o,ox,y+6,0xE8F0FF,a);
        }
        // ярлык «Новинка» / «Популярно» / событие
        if(!m.badge.isEmpty() && has("badge_"+m.badge)){
            String bt=m.badgeText.isEmpty()?defaultBadge(m.badge):m.badgeText;
            bt=Ui.fit(fr,bt,CW+8);
            int bw=Ui.width(fr,bt)+18;
            strip("badge_"+m.badge,x-4,y-9,bw,14,26,a);
            shadowTextA(bt,x+2,y-6,0xFFFFFF,a);
        }
    }
    static String defaultBadge(String b){
        return b.equals("new")?"Новинка":b.equals("popular")?"Популярно":b.equals("event")?"Событие":b;
    }
    void shadowText(String s,double x,double y,int rgb){
        Ui.text(fr,s,x+1,y+1,0x0A1238);
        Ui.text(fr,s,x,y,rgb);
    }
    void shadowTextA(String s,double x,double y,int rgb,float a){
        int al=Math.max(4,Math.min(255,(int)(a*255)));
        Ui.textA(fr,s,x+1,y+1,al<<24|0x0A1238);
        Ui.textA(fr,s,x,y,al<<24|rgb);
    }
    void shadowHeader(String s,double x,double y,int rgb){
        Ui.header(fr,s,x+1,y+1,0x0A1238);
        Ui.header(fr,s,x,y,rgb);
    }

    // ---------- ввод ----------
    @Override public void click(int pmx,int pmy,int btn){
        if(btn!=0)return;
        layout();
        int x=pmx/sc,y=pmy/sc-slide(System.currentTimeMillis());
        if(overClose(x,y)){
            ModuleScreen.closeWin(this);
            return;
        }
        if(maxScroll()>0 && x>=tx0-3 && x<tx0+tw0+3 && y>=ty0 && y<ty0+th0){
            double size=Math.max(18,(double)gh*gh/contentH);
            double top=ty0+(th0-size)*scroll/maxScroll();
            if(y<top || y>top+size)scrollTo=scroll=clampScroll((y-ty0-size/2)/(th0-size)*maxScroll());
            dragThumb=true;
            dragY0=y;
            dragS0=scroll;
            return;
        }
        int i=cardAt(x,y);
        if(i<0)return;
        Mode m=modes.get(i);
        if(m.locked){
            shake=i;
            shakeAt=System.currentTimeMillis();
            return;
        }
        choose(m);
    }
    @Override public void drag(int pmx,int pmy){
        if(!dragThumb || maxScroll()<=0)return;
        double size=Math.max(18,(double)gh*gh/contentH);
        double s=dragS0+(pmy/sc-dragY0)*maxScroll()/Math.max(1,th0-size);
        scroll=scrollTo=clampScroll(s);
    }
    @Override public void release(int pmx,int pmy){dragThumb=false;}
    @Override public void wheel(int pmx,int pmy,int d){scrollTo=clampScroll(scrollTo-Math.signum(d)*(CH+GAP)*0.6);}
    @Override public void key(char c,int code){if(code==1)ModuleScreen.closeWin(this);}
    @Override public void close(){dragThumb=false;}
    @Override public String id(){return "modes";}
}
