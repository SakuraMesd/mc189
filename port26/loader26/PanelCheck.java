package honoka.loader26;

import java.io.*;
import java.util.Base64;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;

final class PanelCheck {
    public static void main(String[] args) throws Exception {
        var image=new BufferedImage(64,64,BufferedImage.TYPE_INT_ARGB);
        image.setRGB(1,1,0xff123456);
        var bytes=new ByteArrayOutputStream();
        var out=new DataOutputStream(bytes);
        out.writeShort(5);
        out.writeBytes("npc42");
        out.writeByte(1);
        byte[] png=PanelData.encode(image);
        out.write(png);
        var skin=PanelData.skin(bytes.toByteArray());
        if(!skin.name().equals("npc42") || !skin.slim() || PanelData.decode(skin.png(),64).getRGB(1,1)!=0xff123456)
            throw new AssertionError();
        try { PanelData.skin(new byte[]{0,5}); throw new AssertionError(); } catch(IOException expected){}
        for(boolean slim:new boolean[]{false,true}){
            byte[] body=PanelData.uploadBody(png,slim);
            var input=new DataInputStream(new ByteArrayInputStream(body));
            if(body.length>32000 || input.readUnsignedByte()!=(slim?1:0)
                || !java.util.Arrays.equals(input.readNBytes(input.readUnsignedShort()),png)
                || input.readUnsignedShort()!=0 || input.available()!=0)throw new AssertionError("skin body");
            var converted=new ByteArrayOutputStream();
            var data=new DataOutputStream(converted);
            data.writeUTF("Test_Player");data.writeByte(body[0]);data.write(png);
            var player=PanelData.skin(converted.toByteArray());
            if(!player.name().equals("Test_Player") || player.slim()!=slim)throw new AssertionError("player skin");
        }
        try{PanelData.uploadBody(new byte[31996],false);throw new AssertionError();}catch(IOException expected){}
        try{PanelData.uploadBody(PanelData.encode(new BufferedImage(64,32,2)),true);throw new AssertionError();}catch(IOException expected){}
        System.out.println("Player skin: classic, slim, server layout and limits OK");
        String show="""
            {"id":42,"x":1,"y":2,"z":3,"style":{"lines":["<gradient:#FF0000:#0000FF>MMMMMMMM</gradient>","&#00FF00MMMM"],
              "bg":{"image":"img","alpha":1,"color":"#000000"}},"images":{"img":"%s"}}
            """.formatted(Base64.getEncoder().encodeToString(png));
        var panel=PanelData.panel(show.getBytes(StandardCharsets.UTF_8));
        var pixels=PanelData.decode(panel.png(),1024);
        boolean red=false,green=false,blue=false;
        for(int x=0;x<pixels.getWidth();x++)for(int y=0;y<pixels.getHeight();y++){
            var c=new java.awt.Color(pixels.getRGB(x,y));
            red|=c.getRed()>190;
            green|=c.getGreen()>190;
            blue|=c.getBlue()>190;
        }
        if(!red || !green || !blue || panel.id()!=42 || panel.z()!=3 || !java.util.stream.IntStream.range(0,10).anyMatch(x->pixels.getRGB(x,2)==0xff123456))
            throw new AssertionError("colors or image");
        if(PanelData.panel("{\"op\":\"hide\",\"id\":42}".getBytes(StandardCharsets.UTF_8)).png()!=null)
            throw new AssertionError();
        System.out.println("NPC skin, HEX, gradient, PNG, panel show/hide OK");
    }
}
