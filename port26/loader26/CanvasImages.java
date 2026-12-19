package honoka.loader26;

import com.mojang.blaze3d.platform.NativeImage;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.texture.TextureResources;

/**
 * Картинки холста по sha256 (как Assets + Canvas.texture 1.8.9): качаются кусками по honoka:canvasc GET / honoka:asset,
 * хранятся текстурой с размерами; выборка (smooth или по точкам) — при рисовании. Одна загрузка на хеш, до 4 сразу.
 */
final class CanvasImages {
    /** Картинка: текстура и её размеры в точках (для высоты по пропорциям, Canvas.image 1.8.9). */
    record Img(TextureResources tex,int w,int h,TextureSetup smooth,TextureSetup sharp){
        TextureSetup setup(boolean s){return s?smooth:sharp;}
    }
    static final int MAX=256,AT_ONCE=4;
    static final Map<String,ByteBuffer> loading=new HashMap<>();
    static final Map<String,Img> images=new HashMap<>();
    static final Set<String> failed=new HashSet<>();

    static void clear(){
        loading.clear();failed.clear();
        for(var i:images.values())try{i.tex().close();}catch(RuntimeException ignored){}
        images.clear();
    }
    static boolean valid(String hash){return hash!=null && hash.matches("[0-9a-f]{64}");}
    static byte[] request(String hash,int offset){
        return ByteBuffer.allocate(70).put((byte)1).put((byte)64)
            .put(hash.getBytes(StandardCharsets.US_ASCII)).putInt(offset).array();
    }
    /** Готовая картинка или null (тогда — запросить у сервера). */
    static Img get(String hash){
        var img=images.get(hash);
        if(img!=null || !valid(hash) || Gfx.headless)return img;
        // картинка черновика студии (Assets.keep 1.8.9) — без сервера, и после неудачной загрузки тоже
        if(fresh.remove(hash) && kept.containsKey(hash)){
            failed.remove(hash);loading.remove(hash);
            load(hash,kept.get(hash));
            return images.get(hash);
        }
        if(failed.contains(hash) || loading.containsKey(hash))return null;
        try{
            byte[] own=local(hash);
            if(own!=null){load(hash,own);return images.get(hash);}
        }catch(java.io.IOException e){Log.often("canvas-local","картинка "+hash+": "+e);}
        if(loading.size()<AT_ONCE && images.size()+failed.size()<MAX){
            loading.put(hash,ByteBuffer.allocate(0));
            Channels.send("canvasc",request(hash,0));
        }
        return null;
    }
    static void part(byte[] raw){
        if(raw.length<=74 || raw[0]!=2 || raw[1]!=64)return;
        String hash=new String(raw,2,64,StandardCharsets.US_ASCII);
        var buffer=loading.remove(hash);
        if(buffer==null)return;
        try{
            var b=ByteBuffer.wrap(raw,66,raw.length-66);
            int off=b.getInt(),total=b.getInt();
            if(off!=buffer.position() || total<1 || total>524288)throw new IllegalArgumentException("кусок "+off+"/"+total);
            if(off==0)buffer=ByteBuffer.allocate(total);
            if(buffer.capacity()!=total || buffer.remaining()<b.remaining())throw new IllegalArgumentException("размер");
            buffer.put(b);
            if(buffer.hasRemaining()){
                loading.put(hash,buffer);
                Channels.send("canvasc",request(hash,buffer.position()));
                return;
            }
            load(hash,buffer.array());
        }catch(Exception e){failed.add(hash);Log.error("картинка canvas "+hash,e);}
    }
    /** Байты PNG/JPG → текстура (главный поток); не вышло — в failed. */
    static void load(String hash,byte[] png){
        try{
            if(!sha(png).equals(hash))throw new IllegalArgumentException("sha256 не сошёлся");
            var decoded=PanelData.decode(png,1024);
            try(var img=NativeImage.read(PanelData.encode(decoded))){
                var tex=TextureResources.from2dImage(()->"honoka canvas "+hash.substring(0,12),img,Gfx.sampler(false));
                images.put(hash,new Img(tex,decoded.getWidth(),decoded.getHeight(),Gfx.tex(tex,true),Gfx.tex(tex,false)));
            }
            Log.line("картинка canvas "+hash.substring(0,12)+"… загружена, "+png.length+" байт, "+decoded.getWidth()+"×"+decoded.getHeight());
        }catch(Exception e){failed.add(hash);Log.error("картинка canvas "+hash,e);}
    }
    static String sha(byte[] d){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(d));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }

    // ---------- свои картинки студии (Assets.keep/local 1.8.9): <игра>/mc189/assets/<sha256> ----------
    /** картинки, добавленные студией в этой игре (Assets.ready 1.8.9) */
    static final Map<String,byte[]> kept=new java.util.concurrent.ConcurrentHashMap<>();
    /** добавлены заново — перечитать, даже если раньше не вышло */
    static final Set<String> fresh=java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** папка (проверка без игры задаёт свою) */
    static java.nio.file.Path dir;
    static java.nio.file.Path dir(){
        return dir!=null?dir:net.minecraft.client.Minecraft.getInstance().gameDirectory.toPath().resolve("mc189/assets");
    }
    /** Сохранить картинку студии (любой поток): sha256 — её имя. */
    static String keep(byte[] d) throws java.io.IOException {
        String h=sha(d);
        kept.put(h,d);
        fresh.add(h);
        java.nio.file.Files.createDirectories(dir());
        java.nio.file.Files.write(dir().resolve(h),d);
        return h;
    }
    /** Байты, которые уже есть здесь (без загрузки с сервера); null — нет. */
    static byte[] local(String hash) throws java.io.IOException {
        if(!valid(hash))return null;
        byte[] d=kept.get(hash);
        var f=dir().resolve(hash);
        return d!=null || !java.nio.file.Files.isRegularFile(f)?d:java.nio.file.Files.readAllBytes(f);
    }
}
