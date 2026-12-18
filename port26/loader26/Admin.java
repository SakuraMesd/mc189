package honoka.loader26;

import com.google.gson.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import static honoka.loader26.Channels.*;

public final class Admin {
    static boolean building;
    static final Map<String,Parts> parts=new HashMap<>();
    static final Map<String,JsonObject> catalogs=new HashMap<>();
    static byte[] hello(){return new byte[]{1};}
    static void reset(){building=false;RegionMap.clear();parts.clear();catalogs.clear();}
    static boolean local(Player p){return building && p!=null && p==Minecraft.getInstance().player && p.isCreative();}
    public static double reach(double original,Player p){return local(p)?100:original;}
    public static int delay(int original){return building && local(Minecraft.getInstance().player)?0:original;}
    public static boolean flight(boolean original,Player p){return original || local(p) && p.getAbilities().flying;}

    static boolean multipart(String tag){return tag.equals("regions") || tag.equals("roles");}
    static final class Parts {
        int next,count;
        final ByteArrayOutputStream out=new ByteArrayOutputStream();
    }
    static JsonObject decode(String tag,byte[] b){
        if(multipart(tag)){
            if(b.length<3 || b.length>32767){parts.remove(tag);return null;}
            int i=b[0]&255,n=b[1]&255;
            if(i==0){var p=new Parts();p.count=n;parts.put(tag,p);}
            var p=parts.get(tag);
            if(p==null || n>(tag.equals("roles")?120:200) || n!=p.count || i>=n || i!=p.next++){
                parts.remove(tag);return null;
            }
            p.out.write(b,2,b.length-2);
            if(i+1<n)return null;
            parts.remove(tag);b=p.out.toByteArray();
        }
        return json(new String(b,StandardCharsets.UTF_8));
    }
    static JsonObject obj(Object... fields){
        var o=new JsonObject();
        for(int i=0;i<fields.length;i+=2){
            String key=(String)fields[i];Object v=fields[i+1];
            if(v instanceof JsonElement e)o.add(key,e);
            else if(v instanceof Number n)o.addProperty(key,n);
            else if(v instanceof Boolean b)o.addProperty(key,b);
            else o.addProperty(key,(String)v);
        }
        return o;
    }
    static JsonObject heads(String key,String q,int page){
        return obj("r",key,"q",q.trim(),"page",page,"n",45);
    }
    static JsonObject change(String tag,String id,String key,JsonElement value){
        return switch(tag){
            case "standed" -> obj("op","set","id",Integer.parseInt(id),"g",0,"stand",obj(key,value));
            case "npced" -> key.equals("hit")?obj("op","hit","id",id,"hit",value):
                obj("op","save","id",id,"npc",obj(key,value));
            case "holoed" -> obj("op","save","id",id,"style",value);
            default -> throw new IllegalArgumentException(tag);
        };
    }
    static boolean handle(String tag,byte[] b){
        switch(tag){
            case "horeset" -> {if(b.length==0)building=false;return true;}
            case "hobuild" -> {if(b.length==1 && (b[0]==0 || b[0]==1))building=b[0]==1;return true;}
            case "roles","regions","npced","holoed","standed","headl" -> {}
            default -> {return false;}
        }
        var o=decode(tag,b);
        if(o==null)return true;
        String op=get(o,"op","");
        if(tag.equals("regions") && op.equals("map")){RegionMap.update(o);return true;}
        if(op.equals("defs") || op.equals("catalog")){catalogs.put(tag,o);return true;}
        var gui=Minecraft.getInstance().gui;
        if(gui.screen() instanceof AdminScreen a && (a.tag.equals(tag) || tag.equals("headl") && a.stand()))
            a.update(tag,o);
        else if(op.equals("open") && !tag.equals("headl") && (gui.screen()==null || gui.screen() instanceof AdminScreen))
            gui.setScreen(new AdminScreen(tag,o));
        else if(o.has("msg")){toast=get(o,"msg","");toastEnd=System.currentTimeMillis()+4500;}
        return true;
    }
}
