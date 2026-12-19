package honoka.loader26;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.texture.TextureResources;
import org.joml.Matrix3x2f;
import org.joml.Vector2f;

/**
 * 2D как GL11 в 1.8.9 (Ui.rect, GL_TRIANGLE_FAN/STRIP, glTranslate/glScale) поверх GuiGraphicsExtractor 26.4.1:
 * дробные координаты, свой цвет у каждой вершины, своя выборка текстур (как glTexParameteri). Окна рисуют в ПИКСЕЛЯХ
 * окна игры (как Ships.begin2d в 1.8.9), HUD — в единицах интерфейса. Кадр: new Gfx(…) … end(); текущий — {@link #cur}
 * (рисование только в главном потоке). Порядок наложения в 26.4.1 держится на bounds() — он честный, по всем вершинам.
 */
final class Gfx {
    static Gfx cur;
    /** проверка без окна (ChannelCheck): без Minecraft, без анимаций (Screens.headless 1.8.9) */
    static boolean headless;
    final GuiGraphicsExtractor g;
    final org.joml.Matrix3x2fStack pose;
    /** пикселей окна в единице интерфейса */
    final double gs;
    private final Gfx prev;
    private int pushes, clips;
    /** проверка без окна: элементы кадра (g == null) */
    final java.util.List<Poly> rec=new java.util.ArrayList<>();

    Gfx(GuiGraphicsExtractor g,boolean pixels){
        this(g,pixels,Math.max(1,Minecraft.getInstance().getWindow().getGuiScale()));
    }
    /** g == null — проверка без окна: элементы копятся в rec. */
    Gfx(GuiGraphicsExtractor g,boolean pixels,double gs){
        this.g=g;this.gs=gs;
        pose=g!=null?g.pose():new org.joml.Matrix3x2fStack(16);
        prev=cur;cur=this;
        pose.pushMatrix();pushes=1;
        if(pixels)pose.scale((float)(1/gs));
    }
    /** Конец кадра: снять всё, что окно не сняло само (исключение посреди рисования). */
    void end(){
        while(clips>0){if(g!=null)g.disableScissor();clips--;}
        while(pushes>0){pose.popMatrix();pushes--;}
        cur=prev;
    }

    // ---------- матрица (glPushMatrix/glTranslated/glScaled) ----------
    static void push(){cur.pose.pushMatrix();cur.pushes++;}
    static void pop(){if(cur.pushes>1){cur.pose.popMatrix();cur.pushes--;}}
    static void translate(double x,double y){cur.pose.translate((float)x,(float)y);}
    static void scale(double k){scale(k,k);}
    static void scale(double x,double y){cur.pose.scale((float)x,(float)y);}

    // ---------- обрезка (glScissor) ----------
    /** Прямоугольник в ПИКСЕЛЯХ окна (верх-лево, как glScissor после пересчёта); 26.4.1 режет по единицам интерфейса. */
    void clipPx(double x0,double y0,double x1,double y1){
        clips++;
        if(g==null)return;
        var p=g.pose();
        p.pushMatrix();p.identity();
        g.enableScissor((int)Math.round(x0/gs),(int)Math.round(y0/gs),(int)Math.round(x1/gs),(int)Math.round(y1/gs));
        p.popMatrix();
    }
    void unclip(){if(clips>0){if(g!=null)g.disableScissor();clips--;}}

    // ---------- закрытое в GuiGraphicsExtractor (проверяется в ChannelCheck: check()) ----------
    static final Field STATE,SCISSOR;
    static final Method PEEK;
    static final Throwable BROKEN;
    static{
        Field s=null,c=null;Method p=null;Throwable bad=null;
        try{
            s=GuiGraphicsExtractor.class.getDeclaredField("guiRenderState");s.setAccessible(true);
            c=GuiGraphicsExtractor.class.getDeclaredField("scissorStack");c.setAccessible(true);
            p=c.getType().getDeclaredMethod("peek");p.setAccessible(true);
        }catch(Throwable t){bad=t;}
        STATE=s;SCISSOR=c;PEEK=p;BROKEN=bad;
    }
    static void check(){
        if(BROKEN!=null)throw new AssertionError("Gfx: закрытые поля GuiGraphicsExtractor не найдены: "+BROKEN);
        if(STATE.getType()!=GuiRenderState.class || PEEK.getReturnType()!=ScreenRectangle.class)throw new AssertionError("Gfx: типы");
    }
    ScreenRectangle scissor(){
        if(g==null)return null;
        try{return (ScreenRectangle)PEEK.invoke(SCISSOR.get(g));}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
    }
    GuiRenderState state(){
        try{return (GuiRenderState)STATE.get(g);}catch(ReflectiveOperationException e){throw new IllegalStateException(e);}
    }

    /** Свой элемент GUI: четвёрки вершин (QUADS), цвет у каждой, текстура по желанию. */
    record Poly(GuiPipeline pipeline,TextureSetup textureSetup,Matrix3x2f pose,float[] xy,float[] uv,int[] col,
                ScreenRectangle scissorArea,ScreenRectangle bounds) implements GuiElementRenderState {
        public void buildVertices(VertexConsumer vc){
            for(int i=0;i<col.length;i++){
                var v=vc.addVertexWith2DPose(pose,xy[2*i],xy[2*i+1]);
                if(uv!=null)v=v.setUv(uv[2*i],uv[2*i+1]);
                v.setColor(col[i]);
            }
        }
    }
    /** n вершин (кратно 4). bounds — прямоугольник вокруг всех вершин после матрицы, ∩ обрезка. */
    void add(GuiPipeline pipe,TextureSetup tex,float[] xy,float[] uv,int[] col){
        if(col.length<4)return;
        var pose=new Matrix3x2f(this.pose);
        float x0=Float.MAX_VALUE,y0=Float.MAX_VALUE,x1=-Float.MAX_VALUE,y1=-Float.MAX_VALUE;
        var v=new Vector2f();
        for(int i=0;i<col.length;i++){
            pose.transformPosition(xy[2*i],xy[2*i+1],v);
            x0=Math.min(x0,v.x);y0=Math.min(y0,v.y);x1=Math.max(x1,v.x);y1=Math.max(y1,v.y);
        }
        if(!(x1>x0 && y1>y0) || !Float.isFinite(x0+y0+x1+y1))return;
        int bx=(int)Math.floor(x0),by=(int)Math.floor(y0);
        var b=new ScreenRectangle(bx,by,Math.max(1,(int)Math.ceil(x1)-bx),Math.max(1,(int)Math.ceil(y1)-by));
        var sc=scissor();
        if(sc!=null){b=sc.intersection(b);if(b==null)return;}
        var poly=new Poly(pipe,tex,pose,xy,uv,col,sc,b);
        if(g==null)rec.add(poly);
        else state().addGuiElement(poly);
    }

    // ---------- примитивы ----------
    static boolean seen(int argb){return (argb>>>24)!=0;}

    /** Ui.rect 1.8.9: прямоугольник ARGB, дробный. */
    void rect(double x,double y,double w,double h,int argb){
        if(w<=0 || h<=0 || !seen(argb))return;
        add(GuiPipeline.DEFAULT,TextureSetup.noTexture(),
            new float[]{(float)x,(float)y,(float)x,(float)(y+h),(float)(x+w),(float)(y+h),(float)(x+w),(float)y},null,
            new int[]{argb,argb,argb,argb});
    }
    /** Четырёхугольник с цветом у каждой вершины (вертикальный градиент, линия). */
    void quad(double[] p,int[] c){
        if(!seen(c[0]) && !seen(c[1]) && !seen(c[2]) && !seen(c[3]))return;
        float[] xy=new float[8];
        for(int i=0;i<8;i++)xy[i]=(float)p[i];
        add(GuiPipeline.DEFAULT,TextureSetup.noTexture(),xy,null,c.clone());
    }
    /** GL_TRIANGLE_FAN из середины (cx, cy) по замкнутому контуру o: треугольники как четвёрки (c, a, b, b). */
    void fan(double cx,double cy,int cc,double[] o,int[] oc){
        int n=o.length/2;
        float[] xy=new float[n*8];int[] col=new int[n*4];
        for(int k=0;k<n;k++){
            int j=(k+1)%n;
            put(xy,col,k*4,cx,cy,cc);put(xy,col,k*4+1,o[2*k],o[2*k+1],oc[k]);
            put(xy,col,k*4+2,o[2*j],o[2*j+1],oc[j]);put(xy,col,k*4+3,o[2*j],o[2*j+1],oc[j]);
        }
        add(GuiPipeline.DEFAULT,TextureSetup.noTexture(),xy,null,col);
    }
    /** GL_TRIANGLE_STRIP между контурами: цвет a у внутреннего, b у внешнего. */
    void ring(double[] in,double[] out,int a,int b){
        if(!seen(a) && !seen(b))return;
        int n=in.length/2;
        float[] xy=new float[n*8];int[] col=new int[n*4];
        for(int k=0;k<n;k++){
            int j=(k+1)%n;
            put(xy,col,k*4,in[2*k],in[2*k+1],a);put(xy,col,k*4+1,out[2*k],out[2*k+1],b);
            put(xy,col,k*4+2,out[2*j],out[2*j+1],b);put(xy,col,k*4+3,in[2*j],in[2*j+1],a);
        }
        add(GuiPipeline.DEFAULT,TextureSetup.noTexture(),xy,null,col);
    }
    private static void put(float[] xy,int[] col,int i,double x,double y,int c){xy[2*i]=(float)x;xy[2*i+1]=(float)y;col[i]=c;}

    /** Выборка как glTexParameteri 1.8.9: smooth — линейная, иначе по точкам; края не повторяются. */
    static GpuSampler sampler(boolean smooth){
        return RenderSystem.getSamplerCache().getClampToEdge(smooth?FilterMode.LINEAR:FilterMode.NEAREST);
    }
    static TextureSetup tex(TextureResources t,boolean smooth){return TextureSetup.singleTexture(t.textureView(),sampler(smooth));}

    /** Текстурированные четвёрки: xy и uv по 8 чисел на четвёрку, один цвет (оттенок). */
    void tex(TextureSetup t,float[] xy,float[] uv,int argb){
        if(!seen(argb) || xy.length<8 || t==null && g!=null)return;
        int[] col=new int[xy.length/2];
        java.util.Arrays.fill(col,argb);
        add(GuiPipeline.TEXTURED,t,xy,uv,col);
    }
    /** Картинка целиком в прямоугольник. */
    void image(TextureSetup t,double x,double y,double w,double h,int argb){
        if(w<=0 || h<=0)return;
        tex(t,new float[]{(float)x,(float)y,(float)x,(float)(y+h),(float)(x+w),(float)(y+h),(float)(x+w),(float)y},
            new float[]{0,0,0,1,1,1,1,0},argb);
    }
    /** Текстурированный веер (картинка со скруглением): uv считаются как в 1.8.9 — доля от x, y. */
    void texFan(TextureSetup t,double x,double y,double w,double h,double[] o,int argb){
        int n=o.length/2;
        float[] xy=new float[n*8],uv=new float[n*8];
        float cu=.5f,cv=.5f;
        for(int k=0;k<n;k++){
            int j=(k+1)%n,i=k*8;
            float[] q={(float)(x+w/2),(float)(y+h/2),(float)o[2*k],(float)o[2*k+1],(float)o[2*j],(float)o[2*j+1],(float)o[2*j],(float)o[2*j+1]};
            System.arraycopy(q,0,xy,i,8);
            uv[i]=cu;uv[i+1]=cv;
            for(int m=1;m<4;m++){uv[i+2*m]=(float)((q[2*m]-x)/w);uv[i+2*m+1]=(float)((q[2*m+1]-y)/h);}
        }
        tex(t,xy,uv,argb);
    }
}
