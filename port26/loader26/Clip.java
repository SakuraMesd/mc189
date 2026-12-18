package honoka.loader26;

import java.util.Arrays;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.*;

final class Clip {
    static final char NONE=65535;
    final int w,h,l;
    final char[] d;
    Clip(int w,int h,int l){
        if(w<1 || h<1 || l<1 || w>65535 || h>65535 || l>65535 || (long)w*h*l>4_000_000)
            throw new IllegalArgumentException("Недопустимый размер выделения");
        this.w=w;this.h=h;this.l=l;
        d=new char[w*h*l];Arrays.fill(d,NONE);
    }
    static int parse(String name){
        if(name==null || name.length()>512)throw new IllegalArgumentException("Некорректный блок");
        try {
            var reader=new StringReader(name.trim());
            var state=BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK,reader,false).blockState();
            int id=Block.getId(state);
            if(reader.canRead() || id<0 || id>=NONE)throw new IllegalArgumentException(name);
            return id;
        }catch(CommandSyntaxException e){throw new IllegalArgumentException("Неизвестный блок: "+name);}
    }
    static String name(int state){return BlockStateParser.serialize(Block.stateById(state));}
    int get(int x,int y,int z){
        char b=d[(y*l+z)*w+x];return b==NONE?-1:b;
    }
    void set(int x,int y,int z,int state){d[(y*l+z)*w+x]=state<0?NONE:(char)state;}
    Clip transform(boolean rotate){
        Clip out=rotate?new Clip(l,h,w):new Clip(w,h,l);
        int[] cache=new int[65536];Arrays.fill(cache,-1);
        for(int y=0;y<h;y++)for(int z=0;z<l;z++)for(int x=0;x<w;x++){
            int id=get(x,y,z);
            if(id<0)continue;
            if(cache[id]<0){
                var b=Block.stateById(id);
                cache[id]=Block.getId(rotate?b.rotate(Rotation.CLOCKWISE_90):b.mirror(Mirror.FRONT_BACK));
            }
            out.set(rotate?l-1-z:w-1-x,y,rotate?x:z,cache[id]);
        }
        return out;
    }
}
