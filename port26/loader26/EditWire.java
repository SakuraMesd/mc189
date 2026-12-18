package honoka.loader26;

import java.io.*;
import java.util.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.DeflaterOutputStream;
import net.minecraft.core.BlockPos;

final class EditWire {
    static final int PART=30_000;
    static final int MAX_BYTES=24<<20;
    static final int MARKER=-26;
    static void string(DataOutputStream out,String s)throws IOException{
        var bytes=s.getBytes(StandardCharsets.UTF_8);
        int n=bytes.length;
        while(n>127){out.writeByte((n&127)|128);n>>>=7;}
        out.writeByte(n);out.write(bytes);
    }
    static byte[] encode(String label,int group,BlockPos origin,Clip clip,boolean skipAir,int limit)throws IOException{
        int[] palette=new int[65536];Arrays.fill(palette,-1);
        int size=0,count=0;
        for(char b:clip.d){
            if(b==Clip.NONE || (skipAir && b==0))continue;
            if(++count>limit)throw new IOException("Превышен лимит блоков");
            if(palette[b]<0)palette[b]=size++;
        }
        if(count==0)throw new IOException("Нет изменений");
        int x0=origin.getX(), y0=origin.getY(), z0=origin.getZ();
        int x1=x0+clip.w-1,y1=y0+clip.h-1,z1=z0+clip.l-1;
        if(x0< -29999984 || x1>=29999984 || z0< -29999984 || z1>=29999984 ||
                (long)((x1>>4)-(x0>>4)+1)*((y1>>4)-(y0>>4)+1)*((z1>>4)-(z0>>4)+1)>200000)
            throw new IOException("Область слишком велика");
        String[] names=new String[size];
        for(int i=0;i<palette.length;i++)if(palette[i]>=0)names[palette[i]]=Clip.name(i);
        var cells=new ByteArrayOutputStream();
        var out=new DataOutputStream(cells);
        var section=ByteBuffer.allocate(4096*4);
        int sections=0;
        for(int cy=y0>>4;cy<=y1>>4;cy++)for(int cz=z0>>4;cz<=z1>>4;cz++)for(int cx=x0>>4;cx<=x1>>4;cx++){
            section.clear();
            for(int y=Math.max(y0,cy*16);y<=Math.min(y1,cy*16+15);y++)
            for(int z=Math.max(z0,cz*16);z<=Math.min(z1,cz*16+15);z++)
            for(int x=Math.max(x0,cx*16);x<=Math.min(x1,cx*16+15);x++){
                int state=clip.get(x-x0,y-y0,z-z0);
                if(state<0 || palette[state]<0)continue;
                section.putShort((short)((x&15)|((z&15)<<4)|((y&15)<<8))).putShort((short)palette[state]);
            }
            if(section.position()==0)continue;
            sections++;
            out.writeInt(cx);out.writeInt(cy);out.writeInt(cz);out.writeShort(section.position()/4);
            out.write(section.array(),0,section.position());
        }
        var result=new ByteArrayOutputStream();
        try(var stream=new DataOutputStream(new DeflaterOutputStream(result))){
            string(stream,label);stream.writeInt(group);stream.writeInt(MARKER);
            stream.writeInt(size);
            for(String name:names)string(stream,name);
            stream.writeInt(sections);cells.writeTo(stream);
        }
        if(result.size()>MAX_BYTES)throw new IOException("Пакет больше 24 МиБ");
        return result.toByteArray();
    }
    static List<byte[]> parts(byte[] compressed,int id){
        int n=(compressed.length+PART-1)/PART;
        List<byte[]> list=new ArrayList<>(n);
        for(int i=0;i<n;i++){
            int len=Math.min(PART,compressed.length-i*PART);
            list.add(ByteBuffer.allocate(9+len).put((byte)1).putInt(id).putShort((short)i)
                .putShort((short)n).put(compressed,i*PART,len).array());
        }
        return list;
    }
    static byte[] selection(BlockPos a,BlockPos b){
        var out=ByteBuffer.allocate(2+(a==null?0:12)+(b==null?0:12));
        for(var p:new BlockPos[]{a,b}){
            out.put((byte)(p==null?0:1));
            if(p!=null)out.putInt(p.getX()).putInt(p.getY()).putInt(p.getZ());
        }
        return out.array();
    }
    static BlockPos[] selection(byte[] packet){
        var b=ByteBuffer.wrap(packet);
        BlockPos[] points=new BlockPos[2];
        for(int i=0;i<2;i++)if(b.get()!=0)points[i]=new BlockPos(b.getInt(),b.getInt(),b.getInt());
        if(b.hasRemaining())throw new IllegalArgumentException();
        return points;
    }
}
