package honoka.loader26;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;

/**
 * Поворот тела НПС с моделью — Turner модуля npc 1.8.9: тело стоит как настроено (yaw из npcbox, иначе поворот при
 * появлении), а когда голова смотрит дальше 50° вбок — доворачивается за ней; шаг раз в тик, 0,3 остатка. Голову ставит сервер
 * (look: RotateHead к игроку), её игра сглаживает сама.
 */
final class NpcTurner {
    /** eid → {было, стало, тик мира} */
    private static final Map<Integer,float[]> state=new ConcurrentHashMap<>();
    private static final Map<Integer,Long> ticks=new ConcurrentHashMap<>();
    /** настроенный поворот по нику НПС (npcbox: npcs.<handle>.yaw) */
    static final Map<String,Float> rest=new ConcurrentHashMap<>();

    static void clear(){state.clear();ticks.clear();}

    static float body(LivingEntity e,float head,float pt){
        float[] s=state.computeIfAbsent(e.getId(),k->{float y=e.getYRot();return new float[]{y,y,y};});
        if(e instanceof net.minecraft.world.entity.player.Player p && p.getGameProfile()!=null){
            Float r=rest.get(p.getGameProfile().name());
            if(r!=null)s[2]=r;
        }
        long now=e.level().getGameTime();
        Long was=ticks.put(e.getId(),now);
        if(was!=null && now>was){
            // догоняем пропущенные тики (не больше 20)
            for(long i=0;i<Math.min(20,now-was);i++){s[0]=s[1];s[1]=step(s[1],s[2],head);}
        }
        return s[0]+(s[1]-s[0])*pt;
    }

    /** Следующий поворот тела: как настроено, а дальше 50° головы — за ней. Через 360° не сбрасывается. */
    static float step(float was,float rest,float head){
        float side=Mth.wrapDegrees(head-rest),goal=rest+(Math.abs(side)<=50?0:side-Math.signum(side)*50);
        float d=Mth.wrapDegrees(goal-was);
        return Math.abs(d)<0.5f?was+d:was+d*0.3f;
    }

    private NpcTurner(){}
}
