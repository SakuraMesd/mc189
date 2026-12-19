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
        board();
    }
    /** Холст (style.board) как шлёт модуль holograms: opacity 0, слои paint по PNG из images. */
    static void board() throws Exception {
        var red=new BufferedImage(4,2,BufferedImage.TYPE_INT_ARGB);
        for(int x=0;x<4;x++)for(int y=0;y<2;y++)red.setRGB(x,y,x<2?0xffff0000:0xff00ff00);
        var blue=new BufferedImage(1,1,BufferedImage.TYPE_INT_ARGB);
        blue.setRGB(0,0,0xff0000ff);
        String r=Base64.getEncoder().encodeToString(PanelData.encode(red)),b=Base64.getEncoder().encodeToString(PanelData.encode(blue));
        // как holo3: w и anchor не заданы — значения 1.8.9 (w 300, h 160, ppb 100, anchor center)
        String show="""
            {"op":"show","id":7,"x":1,"y":2,"z":3,"style":{"board":{"h":100,"yaw":-135,"move":"pulse",
              "pages":[[{"type":"paint","src":"r.png","w":200,"h":100,"pixel":true},{"type":"paint","src":"b.png","x":250,"y":10},
                        {"type":"text","text":"пока не рисуется"}],[{"type":"image","src":"b.png","w":300,"h":100}]]},
              "online":true,"opacity":0,"pages":[[],["<img:r.png>"]],"page_time":1e9},
             "images":{"r.png":"%s","b.png":"%s"}}
            """.formatted(r,b);
        var p=PanelData.panel(show.getBytes(StandardCharsets.UTF_8));
        var board=p.board();
        if(board==null || board.pages().length!=2 || p.width()!=350 || p.height()!=100 || !p.center()
            || Math.abs(board.bw()-3)>1e-9 || Math.abs(board.bh()-1)>1e-9 || board.yaw()!=-135 || !board.look().equals("fixed")
            || !board.back().equals("read") || board.range()!=64 || board.pageTime()!=5 || board.alpha()!=1)
            throw new AssertionError("board defaults");
        var page=PanelData.decode(board.pages()[0],1024);
        // pixel: левая половина красная, правая зелёная, без сглаживания; синий слой 100×40 с (250,10); opacity 0 не гасит
        if(page.getRGB(10,50)!=0xffff0000 || page.getRGB(99,50)!=0xffff0000 || page.getRGB(100,50)!=0xff00ff00
            || page.getRGB(199,99)!=0xff00ff00 || page.getRGB(255,20)!=0xff0000ff || page.getRGB(299,45)!=0xff0000ff
            || page.getRGB(340,30)!=0xff0000ff || page.getRGB(255,60)!=0 || page.getRGB(220,5)!=0)throw new AssertionError("board layers");
        if(PanelData.decode(board.pages()[1],1024).getRGB(150,50)!=0xff0000ff)throw new AssertionError("board page 2");
        if(board.left()!=0 || board.top()!=0 || board.right()!=350 || board.bottom()!=100 || board.ppb()!=100)
            throw new AssertionError("board bounds "+board);
        if(!java.util.Arrays.equals(p.png(),board.pages()[0]))throw new AssertionError("board png");
        var clipped=PanelData.panel(show.replace("\"h\":100,\"yaw\"","\"h\":100,\"clip\":true,\"yaw\"").getBytes(StandardCharsets.UTF_8));
        if(clipped.width()!=300 || clipped.board().right()!=300)throw new AssertionError("board clip");
        // anchor bottom, ppb и размер больше 1024 — картинка уменьшается, размер в мире прежний
        var big=PanelData.panel(("""
            {"id":8,"style":{"board":{"w":2048,"h":512,"ppb":256,"anchor":"bottom","pages":[[{"type":"paint","src":"b.png","w":2048,"h":512}]]}},
             "images":{"b.png":"%s"}}""").formatted(b).getBytes(StandardCharsets.UTF_8));
        if(big.width()!=1024 || big.height()!=256 || big.center() || big.board().bw()!=8 || big.board().bh()!=2
            || PanelData.decode(big.png(),1024).getRGB(1000,250)!=0xff0000ff)throw new AssertionError("board scale");
        // нет рисунка — слой пропущен, холст всё равно есть
        var empty=PanelData.panel("{\"id\":9,\"style\":{\"board\":{\"pages\":[[{\"type\":\"paint\",\"src\":\"x.png\"}]]}}}"
            .getBytes(StandardCharsets.UTF_8));
        if(empty.board()==null || empty.width()!=300 || empty.height()!=160)throw new AssertionError("board missing image");
        System.out.println("Board: defaults 1.8.9, paint layers, pixel, pages, anchor, scale >1024, missing image OK");
    }
}
