package honoka.loader26;

import com.google.gson.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import honoka.loader26.kit.Kit;
import honoka.loader26.mods.holo.Holograms;
import honoka.loader26.mods.npc.Npcs;
import honoka.loader26.mods.regions.Regions;
import honoka.loader26.mods.roles.Roles;
import honoka.loader26.mods.stands.Stands;
import static honoka.loader26.Channels.*;

/**
 * Каналы администрирования: окна 1.8.9 (регионы /rg, роли /lp, стойки, НПС, голограммы, поиск голов), перенесённые
 * дословно в honoka.loader26.mods.* поверх kit.Kit. Здесь — только склейка кусков и раздача пакетов окнам.
 */
public final class Admin {
    static boolean building;
    static final Map<String,Parts> parts=new HashMap<>();
    static {
        Kit.out=Channels::send;
        Kit.logOut=Log::line;
        Kit.errOut=Log::error;
        Kit.notice=(title,text)->{toast=title+"   "+text;toastEnd=System.currentTimeMillis()+4500;};
    }
    static byte[] hello(){return new byte[]{1};}
    static void reset(){building=false;RegionMap.clear();parts.clear();}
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
    /** запрос голов, как Editor.heads стоек 1.8.9 (проверки каналов) */
    static JsonObject heads(String key,String q,int page){
        return obj("r",key,"q",q.trim(),"page",page,"n",45);
    }
    /** правка одного поля (прежний вид пакетов; сервер их понимает — проверка каналов) */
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
        try{
            switch(tag){
                case "regions" -> {
                    var o=decode(tag,b);
                    if(o==null)return true;
                    if(get(o,"op","").equals("map"))RegionMap.update(o);
                    else Regions.got(o);
                }
                case "roles" -> {var o=decode(tag,b);if(o!=null)Roles.got(o);}
                case "npced" -> Npcs.got(b);
                case "standed" -> Stands.got(json(new String(b,StandardCharsets.UTF_8)));
                case "headl" -> Stands.heads(json(new String(b,StandardCharsets.UTF_8)));
                case "holoed" -> Holograms.got(json(new String(b,StandardCharsets.UTF_8)));
                default -> {}
            }
        }catch(RuntimeException e){Log.error("окно "+tag+": пакет "+preview(b),e);}
        return true;
    }
}
