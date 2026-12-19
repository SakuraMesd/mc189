package honoka.loader26;

import com.google.gson.*;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.util.*;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;

/**
 * Оснастка модели Blockbench с сервера (server26 lobby/rig.rs) — перенос loader/Rig.java 1.8.9: кости с точкой и поворотом,
 * треугольники в точках модели (16 = блок, Y вверх), анимации ключевыми кадрами (linear, catmullrom, step).
 * Кость = T(pivot + сдвиг)·Rz·Ry·Rx(поворот + анимация)·S·T(−pivot). Рисуется на конвейере 26 (SubmitNodeCollector,
 * entityCutout без отсечения граней, как glDisable(CULL_FACE) 1.8.9); текстуры — при первой отрисовке.
 */
final class Rig {
    static final class Bone {
        final String name;
        final int parent;
        final float[] o,r;
        final List<Bone> kids=new ArrayList<>();
        final List<List<float[]>> tris=new ArrayList<>(); // по текстурам
        int index;
        /** голова: доворачивается взглядом (имя head / голова) */
        final boolean head;
        Bone(String name,int parent,float[] o,float[] r){
            this.name=name;this.parent=parent;this.o=o;this.r=r;
            String n=name.toLowerCase(Locale.ROOT);
            head=n.equals("head") || n.equals("голова");
        }
    }

    static final class Anim {
        final String name;
        /** 0 — один раз, 1 — по кругу, 2 — держать последний кадр */
        final int loop;
        final float len;
        final int[] bone,kind;
        final float[][][] keys; // [канал][кадр] = {t, x, y, z, интерп}
        Anim(String name,int loop,float len,int[] bone,int[] kind,float[][][] keys){
            this.name=name;this.loop=loop;this.len=len;this.bone=bone;this.kind=kind;this.keys=keys;
        }
    }

    final List<Bone> bones=new ArrayList<>();
    final List<Bone> roots=new ArrayList<>();
    final List<Anim> anims=new ArrayList<>();
    final byte[][] png;
    final float[] lo=new float[3],hi=new float[3];
    int triangles;
    /** текстуры в игре (null — ещё не загружены) */
    Identifier[] tex;
    String sha="";
    private boolean failed;

    private Rig(int textures){png=new byte[textures][];}

    private static float[] vec(JsonElement e,int n){
        float[] v=new float[n];
        JsonArray a=e!=null && e.isJsonArray()?e.getAsJsonArray():new JsonArray();
        for(int i=0;i<n && i<a.size();i++)v[i]=a.get(i).getAsFloat();
        return v;
    }

    static Rig parse(String json){
        JsonObject root=JsonParser.parseString(json).getAsJsonObject();
        JsonArray tx=root.getAsJsonArray("tex");
        Rig r=new Rig(tx.size());
        for(int i=0;i<tx.size();i++)r.png[i]=Base64.getDecoder().decode(tx.get(i).getAsString());
        for(JsonElement e:root.getAsJsonArray("bones")){
            JsonObject b=e.getAsJsonObject();
            Bone bone=new Bone(b.get("n").getAsString(),b.get("p").getAsInt(),vec(b.get("o"),3),vec(b.get("r"),3));
            for(int t=0;t<tx.size();t++)bone.tris.add(new ArrayList<>());
            bone.index=r.bones.size();
            r.bones.add(bone);
        }
        for(Bone b:r.bones){
            if(b.parent>=0 && b.parent<r.bones.size())r.bones.get(b.parent).kids.add(b);
            else r.roots.add(b);
        }
        for(JsonElement e:root.getAsJsonArray("tris")){
            JsonArray a=e.getAsJsonArray();
            int bone=a.get(0).getAsInt(),t=a.get(1).getAsInt();
            if(bone<0 || bone>=r.bones.size() || t<0 || t>=tx.size())continue;
            float[] v=new float[18];
            for(int i=0;i<18;i++)v[i]=a.get(2+i).getAsFloat();
            r.bones.get(bone).tris.get(t).add(v);
            r.triangles++;
        }
        JsonArray an=root.has("anims")?root.getAsJsonArray("anims"):new JsonArray();
        for(JsonElement e:an){
            JsonObject a=e.getAsJsonObject();
            JsonArray ch=a.getAsJsonArray("ch");
            int[] bone=new int[ch.size()],kind=new int[ch.size()];
            float[][][] keys=new float[ch.size()][][];
            for(int c=0;c<ch.size();c++){
                JsonArray cc=ch.get(c).getAsJsonArray();
                bone[c]=cc.get(0).getAsInt();
                kind[c]=cc.get(1).getAsInt();
                JsonArray pts=cc.get(2).getAsJsonArray();
                keys[c]=new float[pts.size()][];
                for(int k=0;k<pts.size();k++)keys[c][k]=vec(pts.get(k),5);
            }
            r.anims.add(new Anim(a.get("n").getAsString(),a.get("loop").getAsInt(),a.get("len").getAsFloat(),bone,kind,keys));
        }
        System.arraycopy(vec(root.get("lo"),3),0,r.lo,0,3);
        System.arraycopy(vec(root.get("hi"),3),0,r.hi,0,3);
        return r;
    }

    /** Анимация по имени (без учёта регистра); нет — null. */
    Anim anim(String name){
        for(Anim a:anims)if(a.name.equalsIgnoreCase(name))return a;
        return null;
    }

    /** Обычная анимация НПС (Mc189Npc 1.8.9): названная, иначе idle, иначе первая по кругу. */
    Anim idle(String name){
        Anim an=name.isEmpty()?anim("idle"):anim(name);
        if(an==null)for(Anim a:anims)if(a.loop==1)return a;
        return an;
    }

    /** Поза: pose[кость] = {rx,ry,rz, px,py,pz, sx,sy,sz}; анимация a на время t (с), null — исходная поза. */
    float[][] pose(Anim a,float t){
        float[][] p=new float[bones.size()][];
        for(int i=0;i<p.length;i++)p[i]=new float[]{0,0,0,0,0,0,1,1,1};
        if(a==null)return p;
        if(a.len>0){
            if(a.loop==1){t%=a.len;if(t<0)t+=a.len;}
            else if(t>a.len)t=a.len;
        }
        float[] v=new float[3];
        for(int c=0;c<a.bone.length;c++){
            if(a.bone[c]<0 || a.bone[c]>=p.length)continue;
            eval(a.keys[c],t,v);
            float[] o=p[a.bone[c]];
            if(a.kind[c]==2){o[6]*=v[0];o[7]*=v[1];o[8]*=v[2];}
            else{int s=a.kind[c]*3;o[s]+=v[0];o[s+1]+=v[1];o[s+2]+=v[2];}
        }
        return p;
    }

    /** Значение канала на время t: linear, catmullrom (соседние кадры), step. */
    static void eval(float[][] k,float t,float[] out){
        if(k.length==0){out[0]=out[1]=out[2]=0;return;}
        if(t<=k[0][0] || k.length==1){System.arraycopy(k[0],1,out,0,3);return;}
        int i=0;
        while(i<k.length-1 && k[i+1][0]<t)i++;
        if(i>=k.length-1){System.arraycopy(k[k.length-1],1,out,0,3);return;}
        float[] a=k[i],b=k[i+1];
        float span=b[0]-a[0];
        float f=span<=0?1:(t-a[0])/span;
        int mode=(int)b[4];
        if((int)a[4]==2){System.arraycopy(a,1,out,0,3);return;}
        if(mode==1 || (int)a[4]==1){
            float[] p0=i>0?k[i-1]:a,p3=i+2<k.length?k[i+2]:b;
            float f2=f*f,f3=f2*f;
            for(int j=1;j<=3;j++)
                out[j-1]=0.5f*((2*a[j])+(-p0[j]+b[j])*f+(2*p0[j]-5*a[j]+4*b[j]-p3[j])*f2+(-p0[j]+3*a[j]-3*b[j]+p3[j])*f3);
            return;
        }
        for(int j=1;j<=3;j++)out[j-1]=a[j]+(b[j]-a[j])*f;
    }

    // ---------- рамка (Size.java модуля npc 1.8.9) ----------

    /** Сколько места модель занимает: по всем точкам за круг обычной анимации (16 шагов). {x0,y0,z0,x1,y1,z1} в точках модели. */
    double[] size(String anim){
        double[] box={1e9,1e9,1e9,-1e9,-1e9,-1e9};
        Anim a=idle(anim);
        int n=a==null || a.len<=0?1:16;
        for(int i=0;i<n;i++){
            float[][] pose=pose(a,n==1?0:a.len*i/n);
            double[][] m=new double[bones.size()][];
            for(int b=0;b<m.length;b++)matrix(b,pose,m);
            for(int b=0;b<m.length;b++)if(m[b].length>0)for(var ts:bones.get(b).tris)for(float[] t:ts)grow(box,m[b],t);
        }
        return box[3]>=box[0]?box:new double[]{lo[0],lo[1],lo[2],hi[0],hi[1],hi[2]};
    }
    private static void grow(double[] box,double[] m,float[] v){
        for(int k=0;k<15;k+=5)for(int i=0;i<3;i++){
            double q=m[i*4]*v[k]+m[i*4+1]*v[k+1]+m[i*4+2]*v[k+2]+m[i*4+3];
            box[i]=Math.min(box[i],q);box[i+3]=Math.max(box[i+3],q);
        }
    }
    /** Матрица кости 3×4 с родителями; пустая — кость спрятана (масштаб 0). */
    double[] matrix(int i,float[][] pose,double[][] done){
        if(done[i]!=null)return done[i];
        done[i]=new double[0]; // круг в родителях — не зависнуть
        Bone b=bones.get(i);
        double[] m={1,0,0,0,0,1,0,0,0,0,1,0};
        if(b.parent>=0 && b.parent<bones.size() && (m=matrix(b.parent,pose,done)).length==0)return m;
        float[] a=pose[i];
        if(a[6]==0 && a[7]==0 && a[8]==0)return done[i];
        m=move(m,b.o[0]+a[3],b.o[1]+a[4],b.o[2]+a[5]);
        m=turn(m,2,b.r[2]+a[2]);m=turn(m,1,b.r[1]+a[1]);m=turn(m,0,b.r[0]+a[0]);
        for(int k=0;k<3;k++)for(int c=0;c<3;c++)m[k*4+c]*=a[6+c];
        return done[i]=move(m,-b.o[0],-b.o[1],-b.o[2]);
    }
    private static double[] move(double[] m,double x,double y,double z){
        double[] q=m.clone();
        for(int k=0;k<3;k++)q[k*4+3]+=m[k*4]*x+m[k*4+1]*y+m[k*4+2]*z;
        return q;
    }
    /** Поворот вокруг оси, как glRotatef. */
    private static double[] turn(double[] m,int axis,double deg){
        if(deg==0)return m;
        double c=Math.cos(Math.toRadians(deg)),s=Math.sin(Math.toRadians(deg));
        int u=(axis+1)%3,v=(axis+2)%3;
        double[] q=m.clone();
        for(int k=0;k<3;k++){q[k*4+u]=m[k*4+u]*c+m[k*4+v]*s;q[k*4+v]=m[k*4+v]*c-m[k*4+u]*s;}
        return q;
    }

    // ---------- отрисовка ----------

    boolean failed(){return failed;}

    /** Текстуры — в TextureManager (поток игры). */
    private void upload(){
        tex=new Identifier[png.length];
        for(int i=0;i<png.length;i++){
            var id=Identifier.parse("honoka:npcmodel/"+sha.substring(0,Math.min(16,sha.length()))+"/"+i);
            try{Panels.upload(id,png[i],false);tex[i]=id;}
            catch(Exception e){Log.often("rigtex:"+id,"модель НПС: текстура "+i+": "+e);}
        }
    }
    void free(){
        if(tex==null)return;
        for(var id:tex)if(id!=null)Panels.release(id);
        tex=null;
    }

    /** В текущей позе (точки модели; масштаб ставит вызывающий). headYaw/headPitch — доворот головы, градусы. */
    void render(PoseStack ps,SubmitNodeCollector out,float[][] pose,float headYaw,float headPitch,int light){
        if(failed)return;
        try{
            if(tex==null)upload();
            for(Bone b:roots)render(b,ps,out,pose,headYaw,headPitch,light);
        }catch(RuntimeException e){
            failed=true;
            Log.error("модель НПС "+sha+": отрисовка",e);
        }
    }

    private void render(Bone b,PoseStack ps,SubmitNodeCollector out,float[][] pose,float hy,float hp,int light){
        float[] a=pose[b.index];
        if(a[6]==0 && a[7]==0 && a[8]==0)return;
        ps.pushPose();
        try{
            ps.translate(b.o[0]+a[3],b.o[1]+a[4],b.o[2]+a[5]);
            float rx=b.r[0]+a[0],ry=b.r[1]+a[1],rz=b.r[2]+a[2];
            if(b.head){rx+=hp;ry+=hy;}
            if(rz!=0)ps.rotateDegrees(Axis.ZP,rz);
            if(ry!=0)ps.rotateDegrees(Axis.YP,ry);
            if(rx!=0)ps.rotateDegrees(Axis.XP,rx);
            if(a[6]!=1 || a[7]!=1 || a[8]!=1)ps.scale(a[6],a[7],a[8]);
            ps.translate(-b.o[0],-b.o[1],-b.o[2]);
            for(int t=0;t<b.tris.size();t++){
                var ts=b.tris.get(t);
                if(ts.isEmpty() || tex[t]==null)continue;
                out.submitCustomGeometry(ps,RenderTypes.entityCutout(tex[t]),(pp,v)->{
                    // формат сущностей — четырёхугольники: треугольник = четыре вершины с повтором последней
                    for(float[] q:ts)for(int k=0;k<4;k++){
                        int i=Math.min(k,2)*5;
                        v.addVertex(pp,q[i],q[i+1],q[i+2]).setColor(-1).setUv(q[i+3],q[i+4])
                            .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pp,q[15],q[16],q[17]);
                    }
                });
            }
            for(Bone k:b.kids)render(k,ps,out,pose,hy,hp,light);
        }finally{ps.popPose();}
    }
}
