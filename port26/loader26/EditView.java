package honoka.loader26;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/** Project the selection in HUD space. Clip each edge at the camera plane before division. */
final class EditView {
    final GuiGraphicsExtractor g;
    final Matrix4f matrix;
    final Vec3 eye;
    final int w,h;
    EditView(GuiGraphicsExtractor gui){
        g=gui;w=g.guiWidth();h=g.guiHeight();
        var cam=Minecraft.getInstance().gameRenderer.mainCamera();
        matrix=cam.getViewRotationProjectionMatrix(new Matrix4f());eye=cam.position();
    }
    BlockHitResult pick(double x,double y){
        var mc=Minecraft.getInstance();
        var ray=new Matrix4f(matrix).invert().transform(new Vector4f((float)(2*x/w-1),(float)(1-2*y/h),.5f,1));
        Vec3 dir=new Vec3(ray.x,ray.y,ray.z).normalize();
        return mc.level.clip(new ClipContext(eye,eye.add(dir.scale(128)),ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,mc.player));
    }
    Vector4f project(double x,double y,double z){
        return matrix.transform(new Vector4f((float)(x-eye.x),(float)(y-eye.y),(float)(z-eye.z),1));
    }
    void edge(Vector4f a,Vector4f b,int color){
        if(a.w<.04f && b.w<.04f)return;
        if(a.w<.04f)a=new Vector4f(a).lerp(b,(.04f-a.w)/(b.w-a.w));
        if(b.w<.04f)b=new Vector4f(b).lerp(a,(.04f-b.w)/(a.w-b.w));
        float x=(1+a.x/a.w)*w/2,y=(1-a.y/a.w)*h/2;
        float dx=(1+b.x/b.w)*w/2-x,dy=(1-b.y/b.w)*h/2-y;
        g.pose().pushMatrix().translate(x,y).rotate((float)Math.atan2(dy,dx));
        g.fill(0,0,(int)Math.ceil(Math.hypot(dx,dy)),1,color);
        g.pose().popMatrix();
    }
    void frame(BlockPos origin,int sx,int sy,int sz,int color){
        var v=new Vector4f[8];
        for(int i=0;i<8;i++)v[i]=project(origin.getX()+(i&1)*sx,origin.getY()+((i>>1)&1)*sy,origin.getZ()+((i>>2)&1)*sz);
        for(int i=0;i<8;i++)for(int mask=1;mask<=4;mask*=2)if((i&mask)==0)edge(v[i],v[i|mask],color);
    }
    void preview(BlockPos origin,Clip c,boolean skipAir){
        frame(origin,c.w,c.h,c.l,0xff85f4a6);
        for(int i=0;i<c.d.length;i+=Math.max(1,c.d.length/1200)){
            int state=c.d[i];
            if(state==Clip.NONE || (state==0 && skipAir))continue;
            var p=project(origin.getX()+i%c.w+.5,origin.getY()+i/(c.w*c.l)+.5,origin.getZ()+i/c.w%c.l+.5);
            if(p.w<.04f || Math.abs(p.x)>p.w || Math.abs(p.y)>p.w)continue;
            int x=(int)((1+p.x/p.w)*w/2),y=(int)((1-p.y/p.w)*h/2);
            g.fill(x-1,y-1,x+2,y+2,state==0?0xc0ff8066:0xc074f7cd);
        }
    }
    void selection(){
        var a=Editor.a;var b=Editor.b;
        if(a!=null)frame(a,1,1,1,0xffffbf58);
        if(b!=null)frame(b,1,1,1,0xffef88ff);
        if(a!=null && b!=null)frame(BlockPos.min(a,b),Math.abs(a.getX()-b.getX())+1,
            Math.abs(a.getY()-b.getY())+1,Math.abs(a.getZ()-b.getZ())+1,0xff65dffc);
    }
}
