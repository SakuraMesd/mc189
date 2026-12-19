package honoka.loader26;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.texture.TextureResources;

/**
 * Шрифт окон — тот же, что в 1.8.9 (Fonts.java): атлас Monocraft (tools/make_font.py, honoka26/mc189_font.*),
 * линейная выборка, шаг с дробью, верх заглавной — на y строки, высота строки 9. Чего нет в атласе — шрифтом игры.
 * Рисует только окна загрузчика (холст, меню режимов, окна сервера, оповещения); чат и предметы — шрифт игры.
 */
final class Mono {
    static final int MAX=0x10000;
    static final short[] X=new short[MAX],Y=new short[MAX];
    static final float[] ADV=new float[MAX];
    static final boolean[] HAS=new boolean[MAX];
    static int cellH,capTop,texW,texH,count;
    static float scale;
    static boolean ready,failed;
    static TextureSetup tex;
    static boolean texFailed;

    static InputStream res(String name){return Mono.class.getResourceAsStream("/honoka26/"+name);}

    static boolean init(){
        if(ready)return true;
        if(failed)return false;
        try(InputStream in=res("mc189_font.txt")){
            if(in==null)throw new IllegalStateException("нет honoka26/mc189_font.txt в jar");
            var r=new BufferedReader(new InputStreamReader(in,StandardCharsets.UTF_8));
            String[] h=r.readLine().trim().split(" ");
            cellH=Integer.parseInt(h[0]);scale=Float.parseFloat(h[1]);capTop=Integer.parseInt(h[2]);
            texW=Integer.parseInt(h[3]);texH=Integer.parseInt(h[4]);
            for(String l;(l=r.readLine())!=null;){
                String[] p=l.trim().split(" ");
                if(p.length<4)continue;
                int c=Integer.parseInt(p[0]);
                if(c<0 || c>=MAX)continue;
                X[c]=(short)Integer.parseInt(p[1]);Y[c]=(short)Integer.parseInt(p[2]);
                ADV[c]=Float.parseFloat(p[3]);HAS[c]=true;count++;
            }
            ready=true;
            Log.line("шрифт окон Monocraft: "+count+" символов");
        }catch(Throwable t){failed=true;Log.error("шрифт окон (остаётся шрифт игры)",t);}
        return ready;
    }
    static boolean ours(char c){return init() && HAS[c];}

    /** Текстура атласа (линейная, как Fonts.mipmaps 1.8.9); только главный поток. */
    static TextureSetup texture(){
        if(tex!=null || texFailed || Gfx.headless)return tex;
        try(InputStream in=res("mc189_font.png");var img=NativeImage.read(in)){
            var t=TextureResources.from2dImage(()->"honoka mono font",img,Gfx.sampler(true));
            tex=Gfx.tex(t,true);
        }catch(Throwable t){texFailed=true;Log.error("атлас шрифта окон",t);}
        return tex;
    }

    /** getCharWidth 1.8.9: целая ширина символа в точках строки (строка — 9). */
    static int width(char c){
        if(ours(c))return Math.max(1,Math.round(ADV[c]*scale));
        if(Gfx.headless)return 6;
        var mc=Minecraft.getInstance();
        return mc!=null && mc.font!=null?mc.font.width(String.valueOf(c)):6;
    }
    /** getStringWidth 1.8.9. */
    static int width(String s){
        int w=0;
        for(int i=0;i<s.length();i++)w+=width(s.charAt(i));
        return w;
    }

    /** drawString 1.8.9 без тени: argb (альфа уже не меньше 4), координаты дробные. */
    static void draw(Gfx g,String s,double x,double y,int argb){
        if(s.isEmpty())return;
        var t=init()?texture():null;
        boolean glyphs=t!=null || Gfx.headless && ready; // проверка без окна: буквы — четвёрками без текстуры
        float[] xy=new float[s.length()*8],uv=new float[s.length()*8];
        int n=0;
        double px=x;
        for(int i=0;i<s.length();i++){
            char c=s.charAt(i);
            if(!glyphs || !HAS[c]){ // нет в атласе — шрифтом игры, тем же местом строки
                var mc=Gfx.headless?null:Minecraft.getInstance();
                if(mc!=null && mc.font!=null){
                    String one=String.valueOf(c);
                    Gfx.push();Gfx.translate(px,y);
                    g.g.text(mc.font,one,0,0,argb,false);
                    Gfx.pop();
                    px+=mc.font.width(one);
                }else px+=6;
                continue;
            }
            float adv=ADV[c]*scale;
            if(c!=' '){
                float gx=(float)px,gy=(float)(y-capTop*scale);
                float cw=(float)Math.ceil(ADV[c])+2;
                float w=cw*scale,h=cellH*scale;
                float u0=X[c]/(float)texW,v0=Y[c]/(float)texH,u1=(X[c]+cw)/texW,v1=(Y[c]+cellH)/(float)texH;
                int k=n*8;
                xy[k]=gx;xy[k+1]=gy;xy[k+2]=gx;xy[k+3]=gy+h;xy[k+4]=gx+w;xy[k+5]=gy+h;xy[k+6]=gx+w;xy[k+7]=gy;
                uv[k]=u0;uv[k+1]=v0;uv[k+2]=u0;uv[k+3]=v1;uv[k+4]=u1;uv[k+5]=v1;uv[k+6]=u1;uv[k+7]=v0;
                n++;
            }
            px+=adv;
        }
        if(n>0)g.tex(t,java.util.Arrays.copyOf(xy,n*8),java.util.Arrays.copyOf(uv,n*8),argb);
    }
}
