package honoka.loader26;

import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.ArrayList;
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
        honoka.loader26.kit.KitCheck.run(); // окна администрирования 1.8.9 без окна: рисование и пакеты кнопок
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
        if(slot.ex[0].eval(HudCanvas.vars)!=-30 || slot.y!=-21 || sep.repeat!=8 || sep.ex[0].eval(HudCanvas.vars)!=-10
            || sep.showIf.eval(HudCanvas.vars)!=0 || slot.alpha!=1 || slot.color!=Ui.SUB)throw new AssertionError("hud expr");
        if(!Expr.fill("{level} ур.",java.util.Map.of("level",5.0)).equals("5 ур."))throw new AssertionError("hud text");
        Channels.handle("canvas",Channels.canvas(6,"{\"els\":[]}"));
        if(HudCanvas.shown("health") || HudCanvas.shown("xp") || !HudCanvas.shown("hotbar"))throw new AssertionError("hud default hide");
        Channels.handle("canvas",Channels.canvas(6,""));
        if(HudCanvas.doc!=null || !HudCanvas.shown("health"))throw new AssertionError("hud off");
        System.out.println("HUD canvas: hide, anchors, {slot}/{i}, repeat, show_if, default hide, off OK");
    }
    /** Окна как в 1.8.9 (холст, меню режимов, окно сервера, оповещения, шрифт) — без окна игры. */
    static void windows(){
        Gfx.headless=true;
        try{
            Gfx.check();
            // шрифт Monocraft из атласа 1.8.9: шаг 6, строка 9, узкий пробел 3
            if(!Mono.init() || Mono.count<500 || Mono.width('A')!=6 || Mono.width("Режимы")!=36 || Mono.width(' ')!=6
                || Mono.width('\u2009')!=3 || Ui.headerWidth(null,"ab")!=13)throw new AssertionError("font "+Mono.count+" "+Mono.width('A'));
            if(Ui.windowScale(1080)!=3 || Ui.windowScale(720)!=2 || Ui.windowScale(1440)!=4)throw new AssertionError("windowScale");
            if(!Ui.wrap(null,"aaa bbb",20).equals(java.util.List.of("aaa","bbb")) || !Ui.fit(null,"абвгдежзик",30).endsWith("…"))
                throw new AssertionError("wrap/fit");
            // холст: масштаб 0.94 и четвертями, отступы до пикселя (Canvas.size 1.8.9)
            var sink=new java.util.ArrayList<byte[]>();
            CanvasView.sink=sink;
            var c=CanvasView.parse("""
                {"id":"modes","w":640,"h":360,"tab":"catalog","dim":"#A300030A","els":[
                 {"id":"glyph","type":"image","img":"e0a3f21ea71972570b6158b9e262b42a38e4b26d263711a1531f5937c54536ed","w":85.8,"x":102,"y":21.5,"smooth":false},
                 {"id":"veil","type":"button","action":"tab:catalog","tab":"prison","x":0,"y":0,"w":640,"h":360,"color":"#00000000"},
                 {"id":"panel","type":"button","action":"","tab":"prison","x":100,"y":50,"w":200,"h":200,"style":"pixel_hover","hover_color":"#28020712","radius":2},
                 {"id":"buy","type":"button","action":"buy","tab":"prison","x":120,"y":60,"w":50,"h":20},
                 {"id":"off","type":"button","action":"buy","enabled":false,"tab":"catalog","x":0,"y":300,"w":50,"h":20},
                 {"id":"card0","type":"button","action":"tab:prison","tab":"catalog","x":94,"y":147,"w":67,"h":94},
                 {"id":"t","type":"text","text":"§aРежимы","font":"pixel","size":14,"x":0,"y":0}]}
                """,false);
            c.size(1920,1080);
            if(c.sc!=2.75 || c.ox!=80 || c.oy!=45 || c.dim!=0xA300030A)throw new AssertionError("canvas size "+c.sc+" "+c.ox+" "+c.oy);
            var glyph=c.els.get(0);
            double[] gs=CanvasView.imageSize(glyph.w,glyph.h,60,7);
            if(Math.abs(gs[1]-10.01)>1e-9 || glyph.color!=0xFFFFFFFF || glyph.smooth)throw new AssertionError("image size "+gs[1]);
            if(!c.els.get(6).text.equals("aРежимы") || c.els.get(2).color!=Ui.SUB || !c.els.get(1).align.equals("center"))
                throw new AssertionError("canvas defaults");
            // клик: выключенная кнопка забирает клик молча; карточка — на вкладку prison
            int[] p={(int)(80+10*2.75),(int)(45+310*2.75)};
            if(c.press(p[0],p[1])!=c.els.get(4) || !sink.isEmpty())throw new AssertionError("disabled click");
            if(c.press((int)(80+100*2.75),(int)(45+160*2.75))!=c.els.get(5) || !c.tab.equals("prison"))throw new AssertionError("tab click");
            // панель с пустым action поверх подложки забирает клик (подложка не закрывает панель)
            if(c.press((int)(80+250*2.75),(int)(45+200*2.75))!=c.els.get(2) || !c.tab.equals("prison"))throw new AssertionError("panel blocks");
            if(c.press((int)(80+130*2.75),(int)(45+65*2.75))!=c.els.get(3) || sink.size()!=1
                || !new String(sink.get(0),java.nio.charset.StandardCharsets.UTF_8).equals("\u0002{\"menu\":\"modes\",\"el\":\"buy\"}"))
                throw new AssertionError("CLICK packet");
            if(c.press((int)(80+500*2.75),(int)(45+20*2.75))!=c.els.get(1) || !c.tab.equals("catalog"))throw new AssertionError("veil");
            // новое описание того же меню: вкладка остаётся; force_tab — нет
            var n=CanvasView.parse("{\"id\":\"modes\",\"tab\":\"x\",\"els\":[{\"type\":\"rect\",\"tab\":\"catalog\"}]}",false);
            c.update(n);
            if(!c.tab.equals("catalog"))throw new AssertionError("keep tab");
            c.key('\0',1);
            if(sink.size()!=2 || sink.get(1)[0]!=3)throw new AssertionError("Esc → CLOSED");
            // расширение панели: 260 мс клики не принимаются
            var e=CanvasView.parse("""
                {"id":"x","els":[{"id":"open","type":"button","action":"tab:p","x":0,"y":0,"w":10,"h":10},
                 {"id":"pan","type":"rect","tab":"p","anim":"expand","x":0,"y":0,"w":100,"h":100},
                 {"id":"in","type":"button","action":"go","tab":"p","x":0,"y":0,"w":100,"h":100}]}""",false);
            e.size(640,360);
            e.press((int)(e.ox+5*e.sc),(int)(e.oy+5*e.sc));
            if(!e.tab.equals("p") || e.press((int)(e.ox+50*e.sc),(int)(e.oy+50*e.sc))!=null)throw new AssertionError("expand blocks clicks");
            CanvasView.sink=null;

            // окно сервера: масштаб окон, выбор стрелкой, Esc → CLOSED
            ListView.sink=sink;sink.clear();
            var lv=new ListView(UiModel.parse("""
                {"id":"shop","title":"Магазин","items":[{"key":"a","title":"A"},{"key":"b","title":"B"}],"buttons":[{"id":"buy","label":"Купить","style":"primary"}]}"""));
            lv.size(1920,1080);
            lv.layout();
            if(lv.sc!=3 || lv.ww!=576 || lv.wh!=306)throw new AssertionError("list layout "+lv.ww+"×"+lv.wh);
            lv.key('\0',208);lv.key('\0',28);lv.key('\0',1);
            if(sink.size()!=3 || sink.get(0)[0]!=2 || sink.get(1)[0]!=3 || sink.get(2)[0]!=4)throw new AssertionError("list keys");
            if(!ListView.late("shop"))throw new AssertionError("late SHOW");
            ListView.sink=null;

            // меню режимов: атлас, раскладка, клик по карточке → modesc
            ModesView.sink=sink;sink.clear();
            if(!ModesView.sprites() || !ModesView.has("window") || !ModesView.has("card"))throw new AssertionError("modes atlas");
            var mv=new ModesView();
            mv.load(Channels.json("""
                {"title":"Режимы","online":3,"modes":[{"id":"sao","name":"SAO"},{"id":"x","locked":true},{"id":"y"}]}"""));
            mv.size(1920,1080);
            mv.opened();mv.openedAt=0;
            mv.layout();
            int[] cp=mv.cardPos(1);
            mv.click((cp[0]+5)*mv.sc,(cp[1]+5)*mv.sc,0);
            if(mv.shake!=1 || !sink.isEmpty())throw new AssertionError("locked shakes");
            cp=mv.cardPos(0);
            mv.click((cp[0]+5)*mv.sc,(cp[1]+5)*mv.sc,0);
            if(sink.size()!=1 || !new String(sink.get(0)).equals("sao"))throw new AssertionError("modes click");
            ModesView.sink=null;

            // оповещения: повтор — «×2», не больше 5
            Toasts.reset();
            Toasts.add("good","Готово","");Toasts.add("good","Готово","");
            for(int i=0;i<6;i++)Toasts.add("info","n"+i,"");
            if(Toasts.list.size()!=5 || Toasts.list.stream().anyMatch(t->t.title.equals("Готово")))throw new AssertionError("toasts");
            Toasts.reset();Toasts.add("good","Готово","");Toasts.add("good","Готово","");
            if(Toasts.list.size()!=1 || Toasts.list.get(0).times!=2)throw new AssertionError("toast ×2");
            Toasts.reset();
            frames();
        }finally{Gfx.headless=false;CanvasView.sink=null;ListView.sink=null;ModesView.sink=null;}
        System.out.println("windows: font Monocraft, canvas size/defaults/clicks/blocking/expand, list window, modes menu, toasts OK");
    }
    /** Высота четвёрки после матрицы (единицы интерфейса). */
    static double height(Gfx.Poly p){
        var a=p.pose().transformPosition(p.xy()[0],p.xy()[1],new org.joml.Vector2f());
        var b=p.pose().transformPosition(p.xy()[2],p.xy()[3],new org.joml.Vector2f());
        return b.y-a.y;
    }
    /** Кадры окон без окна игры: рисование доходит до конца, размеры как в 1.8.9 (масштаб интерфейса 3, окно 1920×1080). */
    static void frames(){
        String img="e0a3f21ea71972570b6158b9e262b42a38e4b26d263711a1531f5937c54536ed";
        CanvasImages.images.put(img,new CanvasImages.Img(null,60,7,null,null));
        try{
            var c=CanvasView.parse(("""
                {"id":"m","w":640,"h":360,"dim":"#A300030A","els":[
                 {"id":"g","type":"image","img":"IMG","w":85.8,"x":102,"y":21.5,"smooth":false,"color":"#9ADFFF"},
                 {"id":"r","type":"image","img":"IMG","w":60,"h":7,"radius":3,"x":0,"y":0},
                 {"id":"wait","type":"image","img":"%s","w":20,"h":20,"x":0,"y":0},
                 {"type":"rect","x":10,"y":10,"w":100,"h":40,"radius":6,"border":2,"glow":"#8000FFFF","color":"#203040","color2":"#405060","dir":"right"},
                 {"type":"text","text":"Привет мир, длинная строка","wrap":true,"w":80,"h":30,"x":20,"y":60,"shadow":true,"align":"center"},
                 {"type":"text","text":"SAO","font":"pixel","size":14,"x":300,"y":12,"h":29},
                 {"type":"icon","icon":"sword","x":5,"y":5,"size":16},{"type":"icon","icon":"heart","x":25,"y":5,"size":16},
                 {"type":"line","x":0,"y":0,"x2":100,"y2":50,"border":2},
                 {"type":"bar","x":0,"y":100,"w":100,"h":8,"value":30,"max":100,"border":1,"radius":3,"glow":"#80FF0000"},
                 {"type":"pixels","x":0,"y":200,"w":12,"rows":["ab","ba"],"pal":{"a":"#FF0000","b":"bad"}},
                 {"type":"button","text":"Играть","icon":"star","x":200,"y":200,"w":100,"h":24,"radius":4,"anim":"pulse"},
                 {"type":"button","style":"pixel_hover","radius":2,"hover_color":"#28020712","color":"#00000000","x":200,"y":240,"w":96,"h":18}]}
                """).replace("IMG",img).formatted("f".repeat(64)),false);
            var gx=new Gfx(null,true,3);
            try{c.size(1920,1080);c.draw((int)(80+250*2.75),(int)(45+250*2.75),0);}finally{gx.end();}
            var tex=gx.rec.stream().filter(p->p.pipeline()==net.minecraft.client.gui.GuiPipeline.TEXTURED && p.textureSetup()==null).toList();
            // надпись-картинка без h: высота по пропорциям 60×7 → 10.01 холста = 10.01·2.75/3 единиц интерфейса
            if(tex.isEmpty() || Math.abs(height(tex.get(0))-10.01*2.75/3)>1e-3 || tex.get(0).col()[0]!=0xFF9ADFFF)
                throw new AssertionError("glyph image "+(tex.isEmpty()?"нет":height(tex.get(0))));
            // фон dim на весь экран: 1920×1080 пикселей = 640×360 единиц
            var dim=gx.rec.get(0);
            if(dim.col()[0]!=0xA300030A || dim.bounds().width()!=640 || dim.bounds().height()!=360)throw new AssertionError("dim "+dim.bounds());
            if(gx.rec.size()<20)throw new AssertionError("canvas frame "+gx.rec.size());
            int n=gx.rec.size();

            var mv=new ModesView();
            mv.load(Channels.json("""
                {"title":"Режимы","online":3,"currency":120,"modes":[{"id":"sao","name":"SAO: Bullet Ascension","icon":"rifle","badge":"new","online":4,"desc":"РПГ"},
                 {"id":"x","locked":true,"icon":"nope"},{"id":"y","color":"#FF8800"}]}"""));
            var g2=new Gfx(null,true,3);
            try{mv.size(1920,1080);mv.opened();mv.draw(900,500,0);}finally{g2.end();}
            if(g2.rec.size()<15)throw new AssertionError("modes frame "+g2.rec.size());

            var lv=new ListView(UiModel.parse("""
                {"id":"shop","title":"Магазин","subtitle":"Всё за кредиты","hint":"Enter — купить","tabs":[{"id":"a","label":"Оружие","active":true},{"id":"b","label":"Броня"}],
                 "items":[{"key":"a","title":"Автомат","sub":"АК","right":"100","icon":"rifle","badge":"НОВОЕ"},{"key":"b","title":"B","dim":true}],
                 "selected":"a","detail":{"title":"Автомат","subtitle":"x","rows":[["Урон","10","#FF0000"]],"bars":[{"label":"Прочность","value":5,"max":10}],
                 "slots":[{"label":"Прицел","value":"нет"}],"text":"Длинное описание предмета, которое переносится по словам."},
                 "buttons":[{"id":"buy","label":"Купить","style":"primary"},{"id":"close","label":"Закрыть"},{"id":"off","label":"Нельзя","enabled":false}]}"""));
            var g3=new Gfx(null,true,3);
            try{lv.size(1920,1080);lv.draw(600,400,0);}finally{g3.end();}
            if(g3.rec.size()<40)throw new AssertionError("list frame "+g3.rec.size());

            Toasts.add("good","Готово","Режим загружен");Toasts.add("warn","Внимание","");
            Toasts.onRound(Channels.utf("{\"state\":\"hunt\",\"left\":7,\"total\":60,\"role\":\"hider\",\"hiders\":3,\"caught\":1}"));
            // уже выехали (иначе прозрачные): 1 с назад
            for(var t:Toasts.list)t.at-=1000;
            Toasts.lastState="hunt";Toasts.stateAt=System.currentTimeMillis()-1000;
            var g4=new Gfx(null,true,3);
            try{Toasts.draw2d(null,1920,1080,true);}catch(Exception e){throw new AssertionError(e);}finally{g4.end();}
            if(g4.rec.size()<20)throw new AssertionError("toasts frame "+g4.rec.size());
            Toasts.reset();

            HudCanvas.set(Channels.json("""
                {"els":[{"anchor":"bottom","type":"rect","w":20,"h":20,"x":"-90+20*{slot}","y":-21,"color":"#43295086"},
                 {"anchor":"bottom","type":"text","text":"{level} ур.","x":0,"y":-40,"align":"center"}]}"""));
            HudCanvas.vars.put("slot",2.0);HudCanvas.vars.put("level",5.0);
            var g5=new Gfx(null,false,3);
            try{HudCanvas.doc.view().drawHud(640,360,3,HudCanvas.vars);}finally{g5.end();}
            var slot=g5.rec.get(0).bounds();
            if(slot.left()!=320-90+40 || slot.top()!=360-21 || g5.rec.size()!=2)throw new AssertionError("hud frame "+slot);
            HudCanvas.set(null);
            System.out.println("frames: canvas "+n+", modes "+g2.rec.size()+", list "+g3.rec.size()+", toasts "+g4.rec.size()+", HUD "+g5.rec.size()+" elements OK");
        }finally{CanvasImages.images.clear();}
    }
    static void run(){
        Channels.clear();
        windows();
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
           Toasts.round==null || Toasts.round.get("left").getAsInt()!=75 || !Paint.allowed || !Move.hider) throw new AssertionError("round");
        // раскраска (W2-cham-ui, подробно — ChamUiCheck): маска как paint.rs, пачка «1 n (пиксель r g b)…»
        if(Arrays.stream(Paint.white()).filter(v->v!=0).count()!=1632)throw new AssertionError("skin UV");
        var sent=new ArrayList<byte[]>();var was=Paint.out;Paint.out=sent::add;
        try{
            var pt=Paint.INSTANCE;pt.ensureCanvas();pt.set(0,0xff123456);pt.set(8,0x123456);pt.set(8,0x123456);pt.flushNow();
            if(sent.size()!=1 || !Arrays.equals(sent.get(0),new byte[]{1,0,1,0,8,0x12,0x34,0x56}))throw new AssertionError("paint packet");
        }finally{Paint.out=was;}
        Channels.handle("paint",Channels.utf("{\"op\":\"close\"}"));
        if(Paint.allowed || Move.hider)throw new AssertionError("paint close");
        Paint.reset();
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
