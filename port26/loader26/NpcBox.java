package honoka.loader26;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/**
 * Зона нажатия НПС (docs/NPC-HITBOX.md, Npcs 1.8.9): own — своя рамка из npcbox (Channels.boxes), off — обычная игрока,
 * auto (по умолчанию) — рамка модели за круг анимации (Rig.size), повёрнутая с телом, не тоньше 0,6, не больше ±24.
 * Рамки в мире для окна НПС — outline(ник, вкл).
 */
public final class NpcBox {
    /** ник НПС → режим (own/off/auto), из npcbox */
    static final Map<String,String> modes=new ConcurrentHashMap<>();
    static volatile boolean outline;
    static volatile String selected="";

    /** Показать/спрятать рамки зон всех НПС (выбранная — ярче). Для окна НПС. */
    public static void outline(String npc,boolean on){selected=npc==null?"":npc;outline=on;}

    /** Зона от ног НПС {x0,y0,z0,x1,y1,z1}; null — обычная зона игрока. */
    static AABB zone(Player npc){
        String name=npc.getGameProfile().name();
        AABB own=Channels.boxes.get(name);
        if(own!=null)return own;
        if(!modes.getOrDefault(name,"auto").equals("auto"))return null;
        var b=NpcModels.bound(npc.getId());
        Rig r=b==null?null:NpcModels.rig(b.sha);
        if(r==null || r.failed())return null;
        float head=Mth.rotLerp(1,npc.yHeadRotO,npc.yHeadRot);
        double[] a=model(NpcModels.size(r,b),b.scale,NpcTurner.body(npc,head,1));
        return new AABB(a[0],a[1],a[2],a[3],a[4],a[5]);
    }

    /** Рамка модели, повёрнутой с НПС: как её рисует загрузчик (поворот 180° − тело, 16 точек в блоке). */
    static double[] model(double[] size,double scale,double yaw){
        double a=Math.toRadians(180-yaw),c=Math.cos(a),s=Math.sin(a),k=scale/16;
        double[] r={1e9,size[1]*k,1e9,-1e9,size[4]*k,-1e9};
        for(int i=0;i<4;i++){
            double x=size[(i&1)==0?0:3]*k,z=size[(i&2)==0?2:5]*k,qx=x*c+z*s,qz=z*c-x*s;
            r[0]=Math.min(r[0],qx);r[2]=Math.min(r[2],qz);r[3]=Math.max(r[3],qx);r[5]=Math.max(r[5],qz);
        }
        for(int i=0;i<3;i++){
            double m=0.3-(r[i+3]-r[i])/2; // тонкую модель всё равно легко нажать
            if(m>0){r[i]-=m;r[i+3]+=m;}
            r[i]=Math.max(-24,Math.min(24,r[i]));r[i+3]=Math.max(-24,Math.min(24,r[i+3]));
        }
        return r;
    }

    /** Рамки в мире (проход мира, после сущностей), пока окно НПС их включило. */
    public static void world(PoseStack pose,LevelRenderState level,SubmitNodeCollector out){
        if(!outline)return;
        var mc=Minecraft.getInstance();
        var cam=level.cameraRenderState;
        if(mc.level==null || cam==null || cam.pos==null)return;
        float pt=mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        for(var p:mc.level.players()){
            String name=p.getGameProfile().name();
            if(!name.startsWith("npc") || p==mc.player)continue;
            AABB z=zone(p);
            if(z==null)z=new AABB(-.3,0,-.3,.3,1.8,.3);
            var at=p.getPosition(pt);
            int c=name.equals(selected)?0xFFFFD84A:0xB0FFFFFF;
            final AABB box=z.move(at.x-cam.pos.x,at.y-cam.pos.y,at.z-cam.pos.z);
            out.submitCustomGeometry(pose,RenderTypes.lines(),(pp,v)->edges(v,pp,box,c));
        }
    }

    static void edges(com.mojang.blaze3d.vertex.VertexConsumer v,PoseStack.Pose pp,AABB b,int c){
        double[] x={b.minX,b.maxX},y={b.minY,b.maxY},z={b.minZ,b.maxZ};
        for(int i=0;i<2;i++)for(int j=0;j<2;j++){
            line(v,pp,x[0],y[i],z[j],x[1],y[i],z[j],c);
            line(v,pp,x[i],y[0],z[j],x[i],y[1],z[j],c);
            line(v,pp,x[i],y[j],z[0],x[i],y[j],z[1],c);
        }
    }
    static void line(com.mojang.blaze3d.vertex.VertexConsumer v,PoseStack.Pose pp,double x0,double y0,double z0,double x1,double y1,double z1,int c){
        float nx=(float)(x1-x0),ny=(float)(y1-y0),nz=(float)(z1-z0),l=(float)Math.sqrt(nx*nx+ny*ny+nz*nz);
        if(l<=0)return;
        v.addVertex(pp,(float)x0,(float)y0,(float)z0).setColor(c).setNormal(pp,nx/l,ny/l,nz/l).setLineWidth(2f);
        v.addVertex(pp,(float)x1,(float)y1,(float)z1).setColor(c).setNormal(pp,nx/l,ny/l,nz/l).setLineWidth(2f);
    }

    private NpcBox(){}
}
