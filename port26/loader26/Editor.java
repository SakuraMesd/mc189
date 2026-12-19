package honoka.loader26;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import static honoka.loader26.Channels.*;

final class Editor {
    static boolean allowed;
    static int limit,serial,waiting,undo,redo;
    static long timeout;
    static BlockPos a,b;
    static String message="",material="minecraft:stone";
    static Clip clipboard;
    static void reset(){
        allowed=false;limit=undo=redo=waiting=0;
        a=b=null;clipboard=null;message="";
    }
    // Only UI actions publish a selection. Server updates below never echo.
    static void selectLocal(BlockPos first,BlockPos second){
        if(!allowed)return;
        a=first;b=second;
        send("editsel",EditWire.selection(a,b));
    }
    static void update(String tag,byte[] body){
        if(tag.equals("editsel")){
            var pair=EditWire.selection(body);a=pair[0];b=pair[1];return;
        }
        if(body.length==0)return;
        switch(body[0]){
            case 0 -> {
                allowed=false;
                var h=json(new String(body,1,body.length-1,StandardCharsets.UTF_8));
                limit=Math.clamp((int)number(h,"max",4000000),1,4000000);
                allowed="true".equals(get(h,"can","false"));
                if(!allowed)reset();
            }
            case 1 -> {
                if(body.length<9)return;
                var input=ByteBuffer.wrap(body,1,body.length-1);
                if(input.getInt()!=waiting)return;
                waiting=0;
                message=body.length>9?new String(body,9,body.length-9,StandardCharsets.UTF_8):
                    "Изменено блоков: "+input.getInt();
            }
            case 2 -> {
                var history=json(new String(body,1,body.length-1,StandardCharsets.UTF_8));
                undo=history.getAsJsonArray("undo").size();redo=history.getAsJsonArray("redo").size();
            }
            case 6 -> {if(body.length>1)message=new String(body,2,body.length-2,StandardCharsets.UTF_8);}
        }
    }
    private static double number(com.google.gson.JsonObject h,String key,int fallback){
        try{return Integer.parseInt(get(h,key,""));}catch(NumberFormatException e){return fallback;}
    }
    static boolean open(int key){
        if(!allowed || (key!=com.mojang.blaze3d.platform.InputConstants.KEY_RSHIFT && key!=com.mojang.blaze3d.platform.InputConstants.KEY_LALT && key!=com.mojang.blaze3d.platform.InputConstants.KEY_RALT))return false; // скан-коды SDL
        Minecraft.getInstance().gui.setScreen(new EditorScreen(key!=com.mojang.blaze3d.platform.InputConstants.KEY_RSHIFT));return true;
    }
    static void history(boolean back){
        if(allowed && !busy())send("ed",new byte[]{(byte)(back?2:3),1});
    }
    static boolean busy(){
        if(waiting!=0 && System.currentTimeMillis()>timeout){
            waiting=0;message="Нет ответа. Проверьте мир перед повтором.";
        }
        return waiting!=0;
    }
    static void submit(BlockPos origin,Clip clip,boolean skipAir,String label){
        if(!allowed || busy())return;
        var level=Minecraft.getInstance().level;
        if(level==null || !level.isInsideBuildHeight(origin.getY()) || !level.isInsideBuildHeight(origin.getY()+clip.h-1)){
            message="Выход за высоту мира";return;
        }
        int id=++serial,maximum=limit;
        waiting=id;timeout=System.currentTimeMillis()+60000;message="Подготовка правки…";
        java.util.concurrent.CompletableFuture.supplyAsync(()->{
            try{return EditWire.parts(EditWire.encode(label,0,origin,clip,skipAir,maximum),id);}
            catch(java.io.IOException e){throw new java.util.concurrent.CompletionException(e);}
        }).whenComplete((parts,error)->Minecraft.getInstance().execute(()->{
            if(waiting!=id || !allowed || Minecraft.getInstance().level!=level)return;
            if(error!=null){waiting=0;message=String.valueOf(error.getCause().getMessage());return;}
            for(var part:parts)send("ed",part);
            message="Ожидание сервера…";
        }));
    }

    static Clip selection(boolean copy){
        if(a==null || b==null)throw new IllegalArgumentException("Задайте обе точки");
        var lo=BlockPos.min(a,b);var hi=BlockPos.max(a,b);
        Clip c=new Clip(hi.getX()-lo.getX()+1,hi.getY()-lo.getY()+1,hi.getZ()-lo.getZ()+1);
        if(!copy)return c;
        var level=Minecraft.getInstance().level;
        if(level==null || !level.isInsideBuildHeight(lo) || !level.isInsideBuildHeight(hi))
            throw new IllegalArgumentException("Выделение вне мира");
        for(int x=lo.getX()>>4;x<=hi.getX()>>4;x++)for(int z=lo.getZ()>>4;z<=hi.getZ()>>4;z++)
            if(!level.hasChunk(x,z))throw new IllegalArgumentException("Загрузите все чанки выделения");
        var pos=new BlockPos.MutableBlockPos();
        for(int y=0;y<c.h;y++)for(int z=0;z<c.l;z++)for(int x=0;x<c.w;x++)
            c.set(x,y,z,Block.getId(level.getBlockState(pos.set(lo.getX()+x,lo.getY()+y,lo.getZ()+z))));
        return c;
    }
    static Clip shape(int w,int h,int l,int state,int kind){
        Clip c=new Clip(w,h,l);
        if(kind==0){Arrays.fill(c.d,(char)state);return c;}
        for(int y=0;y<h;y++)for(int z=0;z<l;z++)for(int x=0;x<w;x++){
            double dx=(2.0*x+1-w)/w, dy=(2.0*y+1-h)/h, dz=(2.0*z+1-l)/l;
            boolean fill=switch(kind){
                case 1 -> x==0||x==w-1||y==0||y==h-1||z==0||z==l-1;
                case 2 -> dx*dx+dy*dy+dz*dz<=1.000001;
                case 3 -> dx*dx+dz*dz<=1.000001;
                default -> false;
            };
            if(fill)c.set(x,y,z,state);
        }
        return c;
    }
}
