package honoka.loader26;

import com.mojang.blaze3d.platform.InputConstants;
import java.nio.file.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.*;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.HitResult;
import static honoka.loader26.Editor.*;

final class EditorScreen extends Screen {
    record Action(int x,int y,int width,Runnable task){}
    final List<Action> actions=new ArrayList<>();
    EditBox input;
    EditView view;
    BlockPos anchor;
    Clip preview;
    String label;
    boolean skipAir=true,brush,loading;
    int radius=2,side;
    EditorScreen(boolean builder){
        super(Component.literal("Honoka · Редактор"));
        brush=builder;
    }
    @Override public boolean isPauseScreen(){return false;}
    @Override public void extractBackground(GuiGraphicsExtractor gui){}
    @Override protected void init(){
        side=Math.min(186,width/2);
        input=addRenderableWidget(new EditBox(font,7,23,side-14,15,Component.literal("Блок")));
        input.setMaxLength(512);input.setValue(material);input.setResponder(s->material=s);
    }
    @Override public void tick(){
        if(!allowed || Minecraft.getInstance().level==null)onClose();
    }
    static String pos(BlockPos p){return p==null?"—":p.toShortString();}
    void prepare(Clip c,BlockPos origin,String name){
        if(origin==null)throw new IllegalArgumentException("ЛКМ задаёт точку вставки");
        anchor=origin;preview=c;label=name;
        message=name+"  "+c.w+"×"+c.h+"×"+c.l+" · Проверьте рамку";
    }
    void fill(int kind){
        var c=selection(false);
        prepare(shape(c.w,c.h,c.l,kind==4?0:Clip.parse(material),kind==4?0:kind),BlockPos.min(a,b),
                new String[]{"Заливка","Оболочка","Эллипсоид","Цилиндр","Очистка"}[kind]);
    }
    void paste(){
        if(clipboard==null)throw new IllegalArgumentException("Сначала копируйте или перетащите файл");
        prepare(clipboard,a,"Вставка");
    }
    void run(Runnable task){
        if(!allowed || busy() || loading)return;
        try{task.run();}catch(RuntimeException e){message=String.valueOf(e.getMessage());}
    }
    void apply(){
        if(preview==null)throw new IllegalArgumentException("Сначала выберите инструмент");
        submit(anchor,preview,skipAir && label.equals("Вставка"),label);
        if(busy())preview=null;
    }
    void transform(boolean rotate){
        if(preview==null)paste();
        prepare(preview.transform(rotate),anchor,label);
    }
    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice){
        if(super.mouseClicked(e,twice))return true;
        if(!allowed || busy() || loading)return false;
        setFocused(null);
        int btn=ModuleScreen.button(e.button()); // кнопка SDL → 0 левая, 1 правая, 2 средняя
        for(Action t:actions)if(btn==0 && e.x()>=t.x && e.x()<t.x+t.width && e.y()>=t.y && e.y()<t.y+15){
            run(t.task);return true;
        }
        if(e.x()<=side || view==null || e.y()>height-22)return false;
        run(()->{
            if(!brush && preview==null && e.hasShiftDown() && (btn==0 || btn==1)){
                selectLocal(btn==0?null:a,btn==1?null:b);
                message="A "+pos(a)+"     B "+pos(b);
                return;
            }
            var hit=view.pick(e.x(),e.y());
            if(hit.getType()==HitResult.Type.MISS){message="Наведите на блок";return;}
            var at=hit.getBlockPos();
            if(btn==2){
                input.setValue(Clip.name(net.minecraft.world.level.block.Block.getId(Minecraft.getInstance().level.getBlockState(at))));
            }else if(brush){
                int n=radius*2+1;
                prepare(shape(n,n,n,btn==1?0:Clip.parse(material),2),at.offset(-radius,-radius,-radius),"Кисть");
            }else if(preview!=null && label.equals("Вставка")){
                anchor=at.relative(hit.getDirection());message="Вставка · "+pos(anchor);
            }else{
                preview=null;
                if(btn==0)selectLocal(at,b);else if(btn==1)selectLocal(a,at);
                message="A "+pos(a)+"     B "+pos(b);
            }
        });
        return true;
    }
    @Override public boolean keyPressed(KeyEvent event){
        if(input.isFocused())return super.keyPressed(event);
        int k=event.key();
        if(event.hasControlDown()){ // скан-коды SDL (26.4.1)
            switch(k){
                case InputConstants.KEY_C -> run(this::copy);
                case InputConstants.KEY_V -> run(this::paste);
                case InputConstants.KEY_Z -> run(()->history(!event.hasShiftDown()));
                case InputConstants.KEY_Y -> run(()->history(false));
                default -> {return super.keyPressed(event);}
            }
            return true;
        }
        if(k==InputConstants.KEY_RETURN || k==InputConstants.KEY_NUMPADENTER){run(this::apply);return true;}
        if(k==InputConstants.KEY_ESCAPE && preview!=null){preview=null;message="Предпросмотр отменён";return true;}
        return super.keyPressed(event);
    }
    void copy(){clipboard=selection(true);preview=null;message="Скопировано: "+clipboard.d.length;}
    @Override public void onFilesDrop(List<Path> files){
        if(!allowed || files.size()!=1 || busy() || loading)return;
        Path file=files.getFirst();
        if(!file.getFileName().toString().toLowerCase(Locale.ROOT).matches(".+\\.(schem|litematic|nbt)")){
            message="Поддерживаются .schem, .litematic и .nbt";return;
        }
        loading=true;preview=null;message="Чтение файла…";
        var connection=Minecraft.getInstance().getConnection();
        java.util.concurrent.CompletableFuture.supplyAsync(()->{
            try{
                if(!Files.isRegularFile(file) || Files.size(file)>32L<<20)throw new java.io.IOException("Максимум 32 МиБ");
                try(var in=Files.newInputStream(file)){
                    byte[] data=in.readNBytes((32<<20)+1);
                    if(data.length>(32<<20))throw new java.io.IOException("Максимум 32 МиБ");
                    return Schem.read(data);
                }
            }catch(java.io.IOException e){throw new java.util.concurrent.CompletionException(e);}
        }).whenComplete((c,error)->Minecraft.getInstance().execute(()->{
            loading=false;
            if(!allowed || Minecraft.getInstance().gui.screen()!=this || connection!=Minecraft.getInstance().getConnection())return;
            if(error!=null){message="Ошибка импорта: "+error.getCause().getMessage();return;}
            clipboard=c;brush=false;
            if(a!=null)paste();else message="Загружено · выберите A и нажмите «Вставка»";
        }));
    }
    void button(GuiGraphicsExtractor g,int col,int row,String text,Runnable task){
        int w=(side-14)/2,x=6+col*(w+2),y=43+row*17;
        boolean hover=g.mouseX()>=x && g.mouseX()<x+w && g.mouseY()>=y && g.mouseY()<y+15;
        g.fill(x,y,x+w,y+15,hover?0xff396579:row==6 && col==0?0xff146653:0xff25354c);
        g.centeredText(font,font.plainSubstrByWidth(text,w-2),x+w/2,y+3,0xffeef8ff);
        actions.add(new Action(x,y,w,task));
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g){
        if(!allowed || Minecraft.getInstance().level==null)return;
        actions.clear();
        view=new EditView(g);
        view.selection();
        if(preview!=null)view.preview(anchor,preview,skipAir && label.equals("Вставка"));
        g.fill(0,0,side,height,0xed111a2b);
        g.text(font,brush?"КИСТЬ   /   "+radius:"РЕДАКТОР   /   26",7,8,0xff82eeda);
        button(g,0,0,"Выделение",()->{brush=false;preview=null;});
        button(g,1,0,"Кисть "+radius,()->{brush=true;preview=null;});
        if(brush){
            button(g,0,1,"Радиус −",()->radius=Math.max(0,radius-1));
            button(g,1,1,"Радиус +",()->radius=Math.min(24,radius+1));
        }else{
            button(g,0,1,"Заливка",()->fill(0));
            button(g,1,1,"Оболочка",()->fill(1));
        }
        button(g,0,2,"Эллипсоид",()->fill(2));button(g,1,2,"Цилиндр",()->fill(3));
        button(g,0,3,"Копировать",this::copy);button(g,1,3,"Вставка",this::paste);
        button(g,0,4,"Поворот 90°",()->transform(true));button(g,1,4,"Зеркало X",()->transform(false));
        button(g,0,5,"Очистка",()->fill(4));button(g,1,5,skipAir?"Без воздуха":"С воздухом",()->skipAir=!skipAir);
        button(g,0,6,"Применить",this::apply);button(g,1,6,"Сброс",()->{preview=null;selectLocal(null,null);message="";});
        button(g,0,7,"Отмена "+undo,()->history(true));button(g,1,7,"Повтор "+redo,()->history(false));
        if(height>225){
            g.text(font,"A  "+pos(a),7,186,0xffffbf58);g.text(font,"B  "+pos(b),7,197,0xffef88ff);
        }
        g.fill(0,height-20,width,height,0xee0b1421);
        String status=busy() || !message.isBlank()?message:"ЛКМ / ПКМ — точки · СКМ — блок · Перетащите файл сюда";
        g.text(font,font.plainSubstrByWidth(status,width-12),6,height-14,0xffd5ecff);
        super.extractRenderState(g);
    }
}
