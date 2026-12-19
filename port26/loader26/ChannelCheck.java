package honoka.loader26;

import io.netty.buffer.Unpooled;
import java.util.Arrays;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

final class ChannelCheck {
    static void wire(String channel,com.google.gson.JsonObject packet,String expected){
        if(!Channels.OUT.contains(channel) || !Arrays.equals(Channels.utf(packet.toString()),Channels.utf(expected)))
            throw new AssertionError(channel+" "+packet);
    }
    static void admin(){
        if(!Arrays.equals(Admin.hello(),new byte[]{1}) || !Channels.OUT.contains("hohello") ||
           Channels.outgoing("horeset"))throw new AssertionError("HoHello");
        Channels.handle("hobuild",new byte[]{1});
        Channels.handle("hobuild",new byte[]{2});
        if(!Admin.building)throw new AssertionError("HoBuild");
        Channels.handle("horeset",new byte[0]);
        if(Admin.building || Admin.delay(4)!=4 || Admin.reach(5,null)!=5 || Admin.flight(false,null))
            throw new AssertionError("HoReset");
        for(String tag:new String[]{"regions","roles"}){
            String expected="{\"op\":\"open\",\"id\":\"тест\"}";
            byte[] data=Channels.utf(expected);
            int split=data.length-7;
            byte[] first=new byte[split+2],last=new byte[data.length-split+2];
            first[1]=last[1]=2;last[0]=1;
            System.arraycopy(data,0,first,2,split);
            System.arraycopy(data,split,last,2,data.length-split);
            if(Admin.decode(tag,last)!=null || Admin.decode(tag,first)!=null ||
                !expected.equals(Admin.decode(tag,last).toString()) || Admin.parts.containsKey(tag))
                throw new AssertionError(tag);
        }
        wire("regions",Admin.obj("op","do","cmd","pos1"),"{\"op\":\"do\",\"cmd\":\"pos1\"}");
        wire("roles",Admin.obj("op","sel","kind","group","id","vip"),
             "{\"op\":\"sel\",\"kind\":\"group\",\"id\":\"vip\"}");
        RegionMap.update(Channels.json("""
            {"on":true,"list":[["a","A",[-1,0,1],[9,9,9],[],1]],"points":[[2,3,4]]}
            """));
        if(RegionMap.regions.getFirst().lo().getX()!=-1 || RegionMap.points.getFirst().getY()!=3)
            throw new AssertionError("map");
        wire("npced",Admin.change("npced","n","hit",Admin.obj("mode","off")),
            "{\"op\":\"hit\",\"id\":\"n\",\"hit\":{\"mode\":\"off\"}}");
        wire("npced",Admin.change("npced","n","look",new com.google.gson.JsonPrimitive(true)),
            "{\"op\":\"save\",\"id\":\"n\",\"npc\":{\"look\":true}}");
        wire("standed",Admin.change("standed","42","name",new com.google.gson.JsonPrimitive("Ёж")),
            "{\"op\":\"set\",\"id\":42,\"g\":0,\"stand\":{\"name\":\"Ёж\"}}");
        wire("holoed",Admin.change("holoed","h","board",Admin.obj("board",Admin.obj("x",1))),
            "{\"op\":\"save\",\"id\":\"h\",\"style\":{\"board\":{\"x\":1}}}");
        wire("headq",Admin.heads("key"," кот ",2),"{\"r\":\"key\",\"q\":\"кот\",\"page\":2,\"n\":45}");
        var list=Admin.decode("headl",Channels.utf("{\"r\":\"key\",\"heads\":[[\"abc\",\"Кот\"]]}"));
        if(!list.getAsJsonArray("heads").get(0).getAsJsonArray().get(1).getAsString().equals("Кот"))
            throw new AssertionError("HeadL");
        var board=Channels.json("""
            {"pages":[[{"text":"old","size":20}]],"w":300}
            """);
        var edited=AdminScreen.replace(board,java.util.List.of("pages","0","0","text"),new com.google.gson.JsonPrimitive("new"));
        if(!edited.equals(Channels.json("""
            {"pages":[[{"text":"new","size":20}]],"w":300}
            """)) || !board.toString().contains("old"))throw new AssertionError("layer patch");
        Admin.reset();
        if(!RegionMap.regions.isEmpty())throw new AssertionError("map reset");
        System.out.println("HoHello, HoBuild, HoReset, Regions, Roles, NpcEd, StandEd, HoloEd, HeadQ, HeadL OK");
    }
    /** HUD canvas: hide, якорь, выражения {slot}/{i}, repeat, show_if — без окна (рисование не проверить). */
    static void hud(){
        String json="""
            {"hide":["hotbar","crosshair"],"els":[
              {"anchor":"bottom","id":"active_slot","type":"rect","w":20,"x":"-90+20*{slot}","y":-21},
              {"anchor":"bottom","id":"sep","repeat":8,"type":"rect","w":1,"x":"-70+20*{i}","y":-20,"show_if":"{i} != 3"},
              {"anchor":"top_right","id":"bad","x":"-(","y":0}]}
            """;
        Channels.handle("canvas",Channels.canvas(6,json));
        var d=HudCanvas.doc;
        if(d==null || d.els().size()!=2 || HudCanvas.shown("hotbar") || HudCanvas.shown("crosshair") || !HudCanvas.shown("health"))
            throw new AssertionError("hud hide");
        var a=HudCanvas.anchor("bottom",400,300);
        var tr=HudCanvas.anchor("top_right",400,300);
        var c=HudCanvas.anchor("center",400,300);
        var bl=HudCanvas.anchor("bottom_left",400,300);
        if(a[0]!=200 || a[1]!=300 || tr[0]!=400 || tr[1]!=0 || c[1]!=150 || bl[0]!=0 || bl[1]!=300)throw new AssertionError("hud anchor");
        HudCanvas.vars.put("slot",3.0);
        HudCanvas.vars.put("i",3.0);
        var slot=d.els().get(0);var sep=d.els().get(1);
        if(slot.ex()[0].eval(HudCanvas.vars)!=-30 || slot.num()[1]!=-21 || sep.repeat()!=8 || sep.ex()[0].eval(HudCanvas.vars)!=-10
            || sep.showIf().eval(HudCanvas.vars)!=0 || slot.num()[8]!=1)throw new AssertionError("hud expr");
        if(!Expr.fill("{level} ур.",java.util.Map.of("level",5.0)).equals("5 ур."))throw new AssertionError("hud text");
        Channels.handle("canvas",Channels.canvas(6,"{\"els\":[]}"));
        if(HudCanvas.shown("health") || HudCanvas.shown("xp") || !HudCanvas.shown("hotbar"))throw new AssertionError("hud default hide");
        Channels.handle("canvas",Channels.canvas(6,""));
        if(HudCanvas.doc!=null || !HudCanvas.shown("health"))throw new AssertionError("hud off");
        System.out.println("HUD canvas: hide, anchors, {slot}/{i}, repeat, show_if, default hide, off OK");
    }
    static void run(){
        Channels.clear();
        hud();
        admin();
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
