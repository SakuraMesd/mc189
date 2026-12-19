package honoka.loader26;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import net.minecraft.resources.Identifier;
import net.minecraft.client.gui.*;

/** One in-flight download per hash. Only serve references present in the current connection. */
final class CanvasImages {
    static final Map<String,ByteBuffer> loading=new HashMap<>();
    static final Map<String,Identifier> images=new HashMap<>();
    static final Set<String> failed=new HashSet<>();
    static void clear(){loading.clear();images.clear();failed.clear();}
    static byte[] request(String hash,int offset){
        return ByteBuffer.allocate(70).put((byte)1).put((byte)64)
            .put(hash.getBytes(StandardCharsets.US_ASCII)).putInt(offset).array();
    }
    static void draw(GuiGraphicsExtractor gui,String hash,int x,int y,int w,int h){
        var id=images.get(hash);
        if(id!=null){
            gui.blit(GuiPipeline.TEXTURED,id,x,y,0,0,w,h,1,1,1,1);
        }else if(loading.size()<4 && images.size()+failed.size()<48 && !failed.contains(hash) &&
                 !loading.containsKey(hash) && hash.matches("[0-9a-f]{64}")){
            loading.put(hash,ByteBuffer.allocate(0));
            Channels.send("canvasc",request(hash,0));
        }
    }
    static void part(byte[] raw){
        if(raw.length<=74 || raw[0]!=2 || raw[1]!=64)return;
        String hash=new String(raw,2,64,StandardCharsets.US_ASCII);
        var buffer=loading.remove(hash);
        if(buffer==null)return;
        try{
            var b=ByteBuffer.wrap(raw,66,raw.length-66);
            int off=b.getInt(),total=b.getInt();
            if(off!=buffer.position() || total<1 || total>524288)throw new IllegalArgumentException();
            if(off==0)buffer=ByteBuffer.allocate(total);
            if(buffer.capacity()!=total || buffer.remaining()<b.remaining())throw new IllegalArgumentException();
            buffer.put(b);
            if(buffer.hasRemaining()){
                loading.put(hash,buffer);
                Channels.send("canvasc",request(hash,buffer.position()));
                return;
            }
            byte[] png=buffer.array();
            if(!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(png)).equals(hash))
                throw new IllegalArgumentException();
            var id=Identifier.parse("honoka:canvas/"+hash);
            Panels.upload(id,PanelData.encode(PanelData.decode(png,1024)));
            images.put(hash,id);
            Log.line("картинка canvas "+hash.substring(0,12)+"… загружена, "+png.length+" байт");
        }catch(Exception e){failed.add(hash);Log.error("картинка canvas "+hash,e);}
    }
}
