package honoka.loader26;

import io.netty.buffer.Unpooled;
import java.util.Arrays;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

final class ChannelCheck {
    static void run(){
        Channels.clear();
        byte[] request=CanvasImages.request("a".repeat(64),42);
        if(request.length!=70 || request[0]!=1 || request[1]!=64 || request[69]!=42)throw new AssertionError("GET");
        Channels.handle("npcbox",Channels.utf("""
          {"npcs":{"12":{"hit":{"mode":"own","w":4,"h":3,"d":2,"x":1}},"5":{"hit":{"mode":"off"}}}}
          """));
        var box=Channels.boxes.get("npc12");
        if(box==null || Channels.boxes.size()!=1 || !box.contains(new Vec3(2,2,0)) ||
            box.clip(new Vec3(2,1,-5),new Vec3(2,1,3)).orElseThrow().z!=-1)throw new AssertionError("boxes");
        Channels.handle("scale",Channels.utf("{\"name\":\"Bob\",\"scale\":0.5}"));
        Channels.handle("pose",Channels.utf("{\"name\":\"Bob\",\"pose\":2}"));
        Channels.handle("arena",new byte[]{1});
        Channels.handle("round",Channels.utf("{\"left\":75,\"state\":\"hide\"}"));
        Channels.handle("paint",Channels.utf("{\"op\":\"open\",\"secs\":10}"));
        if(!Channels.arena || Channels.poses.get("bob")!=2 || Channels.scales.get("bob")!=.5f ||
           !Channels.round.contains("01:15") || Channels.paintEnd==0) throw new AssertionError("round");
        if(Arrays.stream(Channels.pixels).filter(v->v!=0).count()!=1632)throw new AssertionError("skin UV");
        if(Channels.stroke(0,0)!=null || !Arrays.equals(Channels.stroke(8,0x123456),
                new byte[]{1,0,1,0,8,0x12,0x34,0x56}) || Channels.stroke(8,0x123456)!=null)
            throw new AssertionError("paint packet");
        Channels.resetPaint();
        if(Channels.pixels[8]!=0xffd6d6d6)throw new AssertionError("paint reset");
        var buf=new FriendlyByteBuf(Unpooled.buffer());
        try{
            for(String ch:Channels.OUT){
                var id=Identifier.parse("honoka:"+ch);
                byte[] data=Channels.utf("test");
                buf.clear();
                ServerboundCustomPayloadPacket.STREAM_CODEC.encode(buf,
                    new ServerboundCustomPayloadPacket(new Channels.Raw(id,data)));
                if(!id.equals(buf.readIdentifier()) || buf.readableBytes()!=data.length)throw new AssertionError(ch);
                byte[] out=new byte[data.length];
                buf.readBytes(out);
                if(!Arrays.equals(data,out))throw new AssertionError(ch);
            }
            buf.clear().writeBytes(Channels.ui(3,"menu","ok","key"));
            if(buf.readByte()!=3 || !buf.readUtf().equals("menu") || !buf.readUtf().equals("ok") ||
                !buf.readUtf().equals("key") || buf.isReadable())throw new AssertionError("ui");
            if(!Arrays.equals(Channels.canvas(2,"ab"),new byte[]{2,97,98}))throw new AssertionError("canvas");
        }finally{buf.release();Channels.clear();}
        if(!Channels.boxes.isEmpty() || Channels.arena)throw new AssertionError("clear");
        System.out.println("NPC ray, module codecs, UI, canvas, arena, round, pose, scale, paint OK");
    }
}
