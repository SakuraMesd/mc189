package honoka.loader26;

import java.io.*;
import java.util.zip.InflaterInputStream;
import java.nio.ByteBuffer;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.*;

final class EditorCheck {
    static void run()throws Exception{
        int state=Clip.parse("minecraft:oak_stairs[facing=east]");
        String name=Clip.name(state);
        String palette="[{Name:'minecraft:oak_stairs',Properties:{facing:'east'}}]";
        for(String example:new String[]{
            "{Schematic:{Width:1,Height:1,Length:1,Blocks:{Palette:{'minecraft:oak_stairs[facing=east]':0},Data:[B;0b]}}}",
            "{Regions:{part:{Size:{x:-1,y:1,z:1},BlockStatePalette:"+palette+",BlockStates:[L;0L]}}}",
            "{size:[1,1,1],palette:"+palette+",blocks:[{pos:[0,0,0],state:0}]}"
        }){
            var bytes=new ByteArrayOutputStream();
            NbtIo.writeCompressed(TagParser.parseCompoundFully(example),bytes);
            Clip c=Schem.read(bytes.toByteArray());
            if(c.get(0,0,0)!=state || !Clip.name(c.transform(true).get(0,0,0)).contains("facing=south"))
                throw new AssertionError("import "+example);
        }
        for(String invalid:new String[]{
            "{Width:1,Height:1,Length:1,Palette:{stone:0,dirt:0},BlockData:[B;0b]}",
            "{Width:1,Height:1,Length:1,Palette:{stone:1},BlockData:[B;0b]}",
            "{Width:1,Height:1,Length:1,Palette:{stone:0},BlockData:[B;-128b,-128b,-128b,-128b,16b]}",
            "{Regions:{part:{Position:{x:-2147483648},Size:{x:-2,y:1,z:1},BlockStatePalette:"+palette+",BlockStates:[L;0L]}}}"
        }){
            var bytes=new ByteArrayOutputStream();
            NbtIo.writeCompressed(TagParser.parseCompoundFully(invalid),bytes);
            try{Schem.read(bytes.toByteArray());throw new AssertionError(invalid);}
            catch(IOException expected){}
        }
        try{Clip.parse("minecraft:missing_block_999");throw new AssertionError();}catch(IllegalArgumentException expected){}
        var c=Editor.shape(3,3,3,state,1);
        if(c.get(1,1,1)!=-1 || c.get(0,0,0)!=state)throw new AssertionError("shell");
        var raw=EditWire.encode("A",7,new BlockPos(-1,32,15),Editor.shape(2,1,1,state,0),false,2);
        try(var in=new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(raw)))){
            if(in.readByte()!=1 || in.readByte()!=65 || in.readInt()!=7 || in.readInt()!=-26 || in.readInt()!=1 ||
                !new String(in.readNBytes(in.readUnsignedByte()),java.nio.charset.StandardCharsets.UTF_8).equals(name) ||
                in.readInt()!=2)throw new AssertionError("palette");
            for(int x=-1;x<=0;x++){
                if(in.readInt()!=x || in.readInt()!=2 || in.readInt()!=0 || in.readShort()!=1 ||
                   in.readShort()!=(240+(x&15)) || in.readShort()!=0)throw new AssertionError("cell");
            }
            if(in.read()!=-1)throw new AssertionError("trailing bytes");
        }
        var packets=EditWire.parts(new byte[30001],123);
        if(packets.size()!=2 || packets.getFirst().length!=30009 || packets.getLast().length!=10)throw new AssertionError();
        Editor.reset();
        var a=new BlockPos(-7,55,0);
        var b=new BlockPos(0x1020304,-64,123);
        Editor.selectLocal(a,b);
        if(Editor.a!=null || Editor.b!=null || !Channels.outgoing("editsel"))throw new AssertionError("selection permission");
        for(int mask=0;mask<4;mask++){
            var first=(mask&1)==0?null:a;
            var second=(mask&2)==0?null:b;
            var actual=EditWire.selection(first,second);
            var expected=new ByteArrayOutputStream();
            try(var out=new DataOutputStream(expected)){
                out.writeBoolean(first!=null);
                if(first!=null){out.writeInt(-7);out.writeInt(55);out.writeInt(0);}
                out.writeBoolean(second!=null);
                if(second!=null){out.writeInt(0x1020304);out.writeInt(-64);out.writeInt(123);}
            }
            if(!java.util.Arrays.equals(actual,expected.toByteArray()) ||
                !java.util.Arrays.equals(EditWire.selection(actual),new BlockPos[]{first,second}))
                throw new AssertionError("editsel mask "+mask);
        }
        Editor.update("ed",Channels.canvas(0,"{\"can\":true,\"max\":4000000}"));
        Editor.update("editsel",ByteBuffer.allocate(14).put((byte)1).putInt(-7).putInt(55).putInt(0).put((byte)0).array());
        if(!Editor.allowed || Editor.a.getX()!=-7 || Editor.b!=null)throw new AssertionError();
        Editor.update("ed",Channels.canvas(0,"{\"can\":false}"));
        Editor.selectLocal(a,b);
        if(Editor.allowed || Editor.a!=null || Editor.b!=null)throw new AssertionError("selection revoked");
        Editor.reset();
        System.out.println("Editor: editsel x4, permissions, imports x3, rotation, selection, palette, zlib, chunks OK");
    }
}
