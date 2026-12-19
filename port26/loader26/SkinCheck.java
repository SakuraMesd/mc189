package honoka.loader26;

import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.Arrays;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;

/** Проверка без клиента (W2-cape): тело для сервера со скином/плащом и без, разбор ответа сервера обеих версий, подстановка в PlayerSkin. */
final class SkinCheck {
    static void check(boolean ok,String what){if(!ok)throw new AssertionError(what);}

    /** как server26 skins::convert: без плаща — прежнее тело, с плащом — версия 2 */
    static byte[] server(String name,byte[] body) throws IOException {
        var in=new DataInputStream(new ByteArrayInputStream(body));
        int model=in.readUnsignedByte();
        byte[] skin=in.readNBytes(in.readUnsignedShort()),cape=in.readNBytes(in.readUnsignedShort());
        check(in.available()==0,"лишние байты");
        var o=new ByteArrayOutputStream();
        var out=new DataOutputStream(o);
        out.writeShort(name.length());out.writeBytes(name);
        if(cape.length==0){out.writeByte(model);out.write(skin);}
        else{out.writeByte(2|model);out.writeShort(skin.length);out.write(skin);out.write(cape);}
        return o.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("joml.nounsafe","true");
        var si=new BufferedImage(64,64,BufferedImage.TYPE_INT_ARGB);si.setRGB(1,1,0xff123456);
        var ci=new BufferedImage(64,32,BufferedImage.TYPE_INT_ARGB);ci.setRGB(2,3,0xffabcdef);
        byte[] skin=PanelData.encode(si),cape=PanelData.encode(ci);

        // тело для сервера: как mine() 1.8.9 — модель, u16+скин, u16+плащ
        for(boolean slim:new boolean[]{false,true}){
            byte[] b=Skins.body(skin,cape,slim);
            var in=new DataInputStream(new ByteArrayInputStream(b));
            check(in.readUnsignedByte()==(slim?1:0) && Arrays.equals(in.readNBytes(in.readUnsignedShort()),skin)
                && Arrays.equals(in.readNBytes(in.readUnsignedShort()),cape) && in.available()==0,"тело со скином и плащом");
            var e=Skins.parse(server("Cape_Man",b));
            check(e.name().equals("Cape_Man") && e.slim()==slim && PanelData.decode(e.skin(),64).getRGB(1,1)==0xff123456
                && PanelData.decode(e.cape(),512).getRGB(2,3)==0xffabcdef,"разбор с плащом");
        }
        // без плаща — прежнее тело сервера (как у НПС), разбор как раньше
        byte[] noCape=Skins.body(skin,null,true);
        check(noCape.length==5+skin.length && noCape[noCape.length-1]==0 && noCape[noCape.length-2]==0,"тело без плаща");
        var e=Skins.parse(server("Plain",noCape));
        check(e.slim() && e.skin()!=null && e.cape()==null && server("Plain",noCape)[7]==1,"разбор без плаща");
        // только плащ (скин не выбран)
        e=Skins.parse(server("OnlyCape",Skins.body(null,cape,false)));
        check(e.skin()==null && e.cape()!=null,"только плащ");
        check(Skins.body(null,null,false)==null,"пусто — не шлём");
        check(Skins.body(new byte[20000],new byte[11001],false)==null,"больше 31 000 — не шлём");
        check(Skins.body(new byte[20000],new byte[11000],false)!=null,"31 000 — шлём");
        // плохое
        for(byte[] bad:new byte[][]{{0,5},{0,1,'A',4,0},{0,1,'A',2,0,0},{0,1,'A',2,0,0,1,2,3}}){
            try{Skins.parse(bad);throw new AssertionError("плохое тело принято: "+Arrays.toString(bad));}catch(IOException expected){}
        }

        // файлы лаунчера: game/mc189/skin.png, cape.png, skin_slim
        Path dir=Files.createTempDirectory("skincheck");
        try{
            check(Skins.mine(dir)==null,"без файлов — ничего");
            Files.write(dir.resolve("cape.png"),cape);
            check(Arrays.equals(Skins.mine(dir),Skins.body(null,cape,false)),"только cape.png");
            Files.write(dir.resolve("skin.png"),skin);Files.write(dir.resolve("skin_slim"),new byte[0]);
            check(Arrays.equals(Skins.mine(dir),Skins.body(skin,cape,true)),"skin.png+cape.png+skin_slim");
            Files.write(dir.resolve("skin.png"),PanelData.encode(new BufferedImage(64,32,2)));
            check(Arrays.equals(Skins.mine(dir),Skins.body(null,cape,true)),"скин не 64×64 пропущен, плащ остаётся");
        }finally{
            try(var w=Files.list(dir)){for(var f:w.toList())Files.delete(f);}
            Files.delete(dir);
        }

        // показ: PlayerInfo.getSkin → наш скин/модель/плащ поверх обычного
        var def=Identifier.parse("minecraft:entity/player/wide/steve");
        var fallback=PlayerSkin.insecure(new ClientAsset.ResourceTexture(def,def),null,null,PlayerModelType.WIDE);
        var full=Skins.apply(fallback,new Skins.Shown(Skins.skinId("Cape_Man"),Skins.capeId("Cape_Man"),true));
        check(full.body().id().equals(Skins.skinId("Cape_Man")) && full.cape()!=null && full.cape().id().equals(Skins.capeId("Cape_Man"))
            && full.model()==PlayerModelType.SLIM && full.elytra()==null,"скин+плащ в PlayerSkin");
        var only=Skins.apply(fallback,new Skins.Shown(null,Skins.capeId("OnlyCape"),true));
        check(only.body().id().equals(def) && only.model()==PlayerModelType.WIDE && only.cape().id().equals(Skins.capeId("OnlyCape")),"только плащ в PlayerSkin");
        var plain=Skins.apply(fallback,new Skins.Shown(Skins.skinId("Plain"),null,false));
        check(plain.cape()==null && plain.body().id().equals(Skins.skinId("Plain")),"без плаща");
        check(Skins.apply(fallback,"Nobody")==fallback,"чужой без своего — как было");
        System.out.println("Skins: тело с плащом и без, разбор обеих версий, файлы лаунчера, PlayerSkin — OK");
    }
}
