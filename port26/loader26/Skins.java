package honoka.loader26;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;

/**
 * Скины и плащи из лаунчера (как loader Skins.java 1.8.9). Лаунчер кладёт в game/mc189/: skin.png, cape.png, skin_slim.
 * При входе шлём их своему серверу (honoka:skin, тело MC189|Skin: модель u8, скин u16+PNG, плащ u16+PNG), сервер
 * рассылает всем: прежнее тело (ник, тонкие руки, PNG скина) или с плащом — версия 2 (ник, 2+тонкие руки, u16+PNG скина,
 * PNG плаща до конца). Показ: PlayerInfo.getSkin (Panels.skin) отдаёт наш скин, модель и плащ, если они есть.
 */
final class Skins {
    /** разобранное тело от сервера; skin или cape может быть null (только плащ — скин остаётся обычным) */
    record Entry(String name,boolean slim,byte[] skin,byte[] cape) {}
    /** что показывать: текстуры загружены (null — своего нет, берём обычное) */
    record Shown(Identifier skin,Identifier cape,boolean slim) {}

    static final Map<String,Shown> shown=new ConcurrentHashMap<>();
    static final int MAX_SEND=31000;

    /** Тело для сервера из файлов лаунчера; null — ничего не выбрано или больше 31 000 (как mine() 1.8.9). */
    static byte[] mine(Path dir) throws IOException {
        byte[] skin=read(dir.resolve("skin.png")),cape=read(dir.resolve("cape.png"));
        if(skin!=null){
            try{
                var img=PanelData.decode(skin,64);
                if(img.getWidth()!=64 || img.getHeight()!=64)throw new IOException("скин не 64×64");
            }catch(IOException e){Log.line("свой скин пропущен: "+e.getMessage());skin=null;}
        }
        if(cape!=null){
            try{PanelData.decode(cape,512);}catch(IOException e){Log.line("свой плащ пропущен: "+e.getMessage());cape=null;}
        }
        return body(skin,cape,Files.isRegularFile(dir.resolve("skin_slim"),LinkOption.NOFOLLOW_LINKS));
    }

    static byte[] body(byte[] skin,byte[] cape,boolean slim){
        if(skin==null && cape==null)return null;
        if(skin==null)skin=new byte[0];
        if(cape==null)cape=new byte[0];
        if(skin.length+cape.length>MAX_SEND){Log.line("скин+плащ больше 31 КБ — не отправляю");return null;}
        var o=new ByteArrayOutputStream();
        var out=new DataOutputStream(o);
        try{
            out.writeByte(slim?1:0);
            out.writeShort(skin.length);out.write(skin);
            out.writeShort(cape.length);out.write(cape);
        }catch(IOException e){throw new UncheckedIOException(e);}
        return o.toByteArray();
    }

    static byte[] read(Path f) throws IOException {
        if(!Files.isRegularFile(f,LinkOption.NOFOLLOW_LINKS))return null;
        try(var in=Files.newInputStream(f,LinkOption.NOFOLLOW_LINKS)){
            byte[] b=in.readNBytes(MAX_SEND+1);
            return b.length==0?null:b;
        }
    }

    /** honoka:skin от сервера: прежнее тело или версия 2 (с плащом). Поток разбора картинок. */
    static Entry parse(byte[] data) throws IOException {
        var in=new DataInputStream(new ByteArrayInputStream(data));
        int n=in.readUnsignedShort();
        if(n<1 || n>16) throw new IOException("player name");
        String name=new String(in.readNBytes(n),StandardCharsets.US_ASCII);
        int kind=in.readUnsignedByte();
        if(!name.matches("[a-zA-Z0-9_]{1,16}") || kind>3) throw new IOException("player skin");
        byte[] skin,cape=null;
        if(kind<2)skin=in.readAllBytes();
        else{
            skin=in.readNBytes(in.readUnsignedShort());
            cape=in.readAllBytes();
            if(cape.length==0)throw new IOException("cape");
            cape=PanelData.encode(PanelData.decode(cape,512));
        }
        if(skin.length>0){
            var img=PanelData.decode(skin,256);
            if(img.getWidth()!=img.getHeight() || img.getWidth()%64!=0) throw new IOException("skin dimensions");
            skin=PanelData.encode(img);
        }else if(kind<2)throw new IOException("skin");
        else skin=null;
        return new Entry(name,(kind&1)==1,skin,cape);
    }

    static Identifier skinId(String name){return Identifier.parse("honoka:skin/"+name.toLowerCase(Locale.ROOT));}
    static Identifier capeId(String name){return Identifier.parse("honoka:cape/"+name.toLowerCase(Locale.ROOT));}

    /** Поток игры: текстуры скина и плаща (прежние — освободить, как free() 1.8.9). */
    static void accept(Entry e) throws IOException {
        if(shown.size()>=256 && !shown.containsKey(e.name()))return;
        String low=e.name().toLowerCase(Locale.ROOT);
        Identifier skin=null,cape=null;
        if(e.skin()!=null){skin=skinId(e.name());Panels.upload(skin,e.skin());Panels.pngs.put(low,e.skin());}
        else{Panels.release(skinId(e.name()));Panels.pngs.remove(low);}
        if(e.cape()!=null){cape=capeId(e.name());Panels.upload(cape,e.cape());}
        else Panels.release(capeId(e.name()));
        shown.put(e.name(),new Shown(skin,cape,e.slim()));
        Log.line("скин "+e.name()+": скин "+(skin!=null)+", плащ "+(cape!=null)+(e.slim()?", тонкие руки":""));
    }

    /** PlayerInfo.getSkin: наш скин/модель/плащ поверх обычного (у кого нет своего — как было). */
    static PlayerSkin apply(PlayerSkin fallback,String name){
        var s=shown.get(name);
        return s==null?fallback:apply(fallback,s);
    }

    static PlayerSkin apply(PlayerSkin fallback,Shown s){
        var body=s.skin()!=null?new ClientAsset.ResourceTexture(s.skin(),s.skin()):fallback==null?null:fallback.body();
        if(body==null)return fallback;
        var cape=s.cape()!=null?new ClientAsset.ResourceTexture(s.cape(),s.cape()):fallback==null?null:fallback.cape();
        var elytra=s.cape()!=null||fallback==null?null:fallback.elytra(); // своё элитры нет — у ванили тогда рисуется плащ
        var model=s.skin()!=null?(s.slim()?PlayerModelType.SLIM:PlayerModelType.WIDE):fallback==null?PlayerModelType.WIDE:fallback.model();
        return PlayerSkin.insecure(body,cape,elytra,model);
    }

    static void clear(){
        for(var s:shown.values()){
            if(s.skin()!=null)Panels.release(s.skin());
            if(s.cape()!=null)Panels.release(s.cape());
        }
        shown.clear();
    }

    private Skins(){}
}
