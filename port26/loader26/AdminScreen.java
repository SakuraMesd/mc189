package honoka.loader26;

import com.google.gson.*;
import java.util.*;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import static honoka.loader26.Channels.*;
import static honoka.loader26.Admin.*;

final class AdminScreen extends Screen {
    record Row(String label,Runnable action){}
    final String tag;
    final List<Row> left=new ArrayList<>(),right=new ArrayList<>();
    final int[] scroll={0,0};
    JsonObject data=new JsonObject(),extra,results;
    String id="",kind="",status="",query="",request="",field="";
    int page,serial;
    EditBox input;
    Runnable submit;
    AdminScreen(String channel,JsonObject o){
        super(Component.literal(switch(channel){
            case "roles" -> "Роли · /lp";
            case "regions" -> "Регионы · /rg";
            case "standed" -> "Стойки";
            case "npced" -> "НПС";
            default -> "Голограммы";
        }));
        tag=channel;update(channel,o);
    }
    boolean stand(){return tag.equals("standed");}
    boolean rg(){return tag.equals("regions");}
    boolean roles(){return tag.equals("roles");}
    @Override public boolean isPauseScreen(){return false;}
    @Override protected void init(){
        String old=input==null?"":input.getValue();
        input=addRenderableWidget(new EditBox(font,10,height-27,width-102,18,Component.literal("Значение")));
        input.setMaxLength(32767);input.setValue(old);
    }
    @Override public void onClose(){
        if(multipart(tag))post(obj("op","close"));
        super.onClose();
    }
    static JsonArray array(JsonObject o,String key){
        return o!=null && o.has(key) && o.get(key).isJsonArray()?o.getAsJsonArray(key):new JsonArray();
    }
    static JsonObject object(JsonObject o,String key){
        return o!=null && o.has(key) && o.get(key).isJsonObject()?o.getAsJsonObject(key):new JsonObject();
    }
    void update(String channel,JsonObject o){
        String op=get(o,"op","");
        if(channel.equals("headl")){
            if(request.isEmpty() || !request.equals(get(o,"r","")))return;
            results=o;page=(int)num(o,"page",0);status=get(o,"err","Найдено "+get(o,"total","0"));
            scroll[1]=0;rebuild();return;
        }
        status=get(o,"msg",status);
        if(op.equals("log") || op.equals("here")){
            if(op.equals("here"))data.add("here",o.get("here"));
            else {extra=o;scroll[1]=0;}
        }else if(Set.of("state","open","style","npc").contains(op)){
            if(op.equals("open") || op.equals("state"))data=o;
            else for(var e:o.entrySet())data.add(e.getKey(),e.getValue());
            var selected=multipart(tag)?object(data,"sel"):data;
            String next=get(selected,"id","");
            if(!next.equals(id) || op.equals("open"))scroll[1]=0;
            id=next;kind=get(selected,"kind","");
            extra=results=null;request="";submit=null;field="";
            if(input!=null)input.setValue("");
        }
        rebuild();
    }
    void post(JsonObject o){
        byte[] body=utf(o.toString());
        if(body.length>32767){status="Изменение больше 32 КБ";return;}
        send(tag,body);
    }
    void command(String cmd){post(obj("op","do","cmd",cmd));}
    void operation(String op){
        post(stand()?obj("op",op,"id",id.isEmpty()?0:Integer.parseInt(id)):
            id.isEmpty()?obj("op",op):obj("op",op,"id",id));
    }
    void prompt(String label,String value,Runnable save){
        if(value.length()>32767){status="Поле слишком большое";return;}
        field=label;submit=save;input.setValue(value);setFocused(input);input.setFocused(true);
    }
    void run(){
        try{
            if(submit!=null)submit.run();
            else if(multipart(tag) && !input.getValue().isBlank())command(input.getValue().trim());
        }catch(RuntimeException invalid){status="Проверьте значение и формат поля";}
    }
    void add(String label,Runnable action){right.add(new Row(label,action));}
    void template(String label,String prefix){
        add(label,()->prompt("Команда",prefix,()->command(input.getValue().trim())));
    }
    void search(int at){
        query=input.getValue().trim();request=Integer.toString(++serial);
        send("headq",utf(heads(request,query,at).toString()));
    }
    void headList(){
        add("‹ Вернуться к стойке",()->{results=null;request="";submit=null;field="";input.setValue("");scroll[1]=0;rebuild();});
        if(page>0)add("‹ Назад",()->search(page-1));
        if(page+1<num(results,"pages",1))add("Дальше ›",()->search(page+1));
        for(var e:array(results,"heads")){
            if(!e.isJsonArray() || e.getAsJsonArray().size()<2)continue;
            var a=e.getAsJsonArray();
            String hash=a.get(0).getAsString(),name=a.get(1).getAsString();
            add("Надеть · "+name,()->{
                var item=obj("id",397,"damage",3,"glint",false,"head",hash,"label",name);
                var old=object(object(object(data,"stand"),"wear"),"helmet");
                if(old.has("fit"))item.add("fit",old.get("fit"));
                post(change(tag,id,"wear",obj("helmet",item)));
            });
        }
    }
    void selectRole(String type,String key){
        left.add(new Row((type.equals("group")?"Группа · ":"Игрок · ")+key,
            ()->post(obj("op","sel","kind",type,"id",key))));
    }
    void menus(){
        if(rg()){
            for(var e:array(data,"list")){
                var r=e.getAsJsonObject();String key=get(r,"id","");
                left.add(new Row(key+"  "+get(r,"t",""),()->post(obj("op","sel","id",key))));
            }
            add("Топорик для выделения",()->command("wand"));
            add("Первый угол здесь",()->command("pos1"));
            add("Второй угол здесь",()->command("pos2"));
            add("Точка многоугольника",()->command("point"));
            template("Создать по выделению","define ");
            add("Показать границы",()->command("show"));
            if(!id.isEmpty()){
                add("Выделить "+id,()->command("select "+id));
                template("Флаг региона","flag "+id+" ");
                template("Добавить участника","addmember "+id+" ");
            }
            describe("Выделение",data.get("pick"),0);
            describe("Здесь",data.get("here"),0);
        }else{
            for(String key:object(data,"groups").keySet())selectRole("group",key);
            Set<String> names=new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for(var e:array(data,"online"))names.add(e.getAsString());
            for(var e:array(data,"users"))names.add(get(e.getAsJsonObject(),"id",""));
            for(String name:names)selectRole("user",name);
            template("Создать группу","creategroup ");
            add("Журнал",()->post(obj("op","log")));
            if(!id.isEmpty()){
                String who=kind+" "+id+" ";
                template("Задать право",who+"permission set ");
                template("Снять право",who+"permission unset ");
                template("Добавить группу",who+"parent add ");
                template("Убрать группу",who+"parent remove ");
            }
        }
        if(catalogs.containsKey(tag))add(rg()?"Справочник флагов":"Каталог прав",()->{
            extra=catalogs.get(tag);scroll[1]=0;rebuild();
        });
        describe("Свойства",data.get("sel"),0);
    }
    void describe(String key,JsonElement value,int depth){
        if(value==null || value.isJsonNull() || depth>10 || right.size()>8000)return;
        String prefix="  ".repeat(depth)+key;
        if(value.isJsonPrimitive()){add(prefix+"  "+value.getAsString(),null);return;}
        add(prefix,null);
        if(value.isJsonArray()){
            int i=0;
            for(var e:value.getAsJsonArray())describe(""+(++i),e,depth+1);
        }else for(var e:value.getAsJsonObject().entrySet())describe(e.getKey(),e.getValue(),depth+1);
    }
    // Replace just the chosen leaf. The hologram server expects the whole style,
    // the other editors accept a patch of the corresponding top-level property.
    static JsonElement replace(JsonElement root,List<String> path,JsonElement value){
        if(path.isEmpty())return value;
        JsonElement copy=root.deepCopy(),node=copy;
        for(int i=0;i<path.size()-1;i++){
            String k=path.get(i);
            node=node.isJsonArray()?node.getAsJsonArray().get(Integer.parseInt(k)):node.getAsJsonObject().get(k);
        }
        String k=path.getLast();
        if(node.isJsonArray())node.getAsJsonArray().set(Integer.parseInt(k),value);
        else node.getAsJsonObject().add(k,value);
        return copy;
    }
    void edit(JsonObject model,String key,JsonElement old,List<String> path){
        if(path.size()>10 || right.size()>5000 || old.isJsonNull())return;
        boolean text=old.isJsonPrimitive() && old.getAsJsonPrimitive().isString();
        String label=key+(path.isEmpty()?"":"."+String.join(".",path));
        String value=text?old.getAsString():old.toString();
        add(label+"   "+(old.isJsonPrimitive()?value:"[ JSON ]"),()->prompt(label+(text?"":" · JSON"),value,()->{
            JsonElement v=text?new JsonPrimitive(input.getValue()):JsonParser.parseString(input.getValue());
            if(v.isJsonNull() || v.isJsonArray()!=old.isJsonArray() || v.isJsonObject()!=old.isJsonObject()
                || old.isJsonPrimitive() && (old.getAsJsonPrimitive().isNumber()!=v.getAsJsonPrimitive().isNumber()
                || old.getAsJsonPrimitive().isBoolean()!=v.getAsJsonPrimitive().isBoolean()))
                throw new IllegalArgumentException();
            var property=replace(model.get(key),path,v);
            JsonObject updated=model.deepCopy();updated.add(key,property);
            var packet=change(tag,id,key,tag.equals("holoed")?updated:property);
            if(utf(packet.toString()).length>32767){status="Изменение больше 32 КБ";return;}
            post(packet);status="Отправлено · "+label;
            if(!stand())operation("get");
        }));
        if(old.isJsonObject())for(var e:old.getAsJsonObject().entrySet()){
            var child=new ArrayList<>(path);child.add(e.getKey());
            edit(model,key,e.getValue(),child);
        }
        if(old.isJsonArray()){
            int i=0;
            for(var e:old.getAsJsonArray()){
                var child=new ArrayList<>(path);child.add(Integer.toString(i++));
                edit(model,key,e,child);
            }
        }
    }
    void editor(){
        if(stand()){
            for(var e:array(data,"near")){
                var s=e.getAsJsonObject();int key=s.get("id").getAsInt();
                left.add(new Row("#"+key+"  "+get(s,"name","")+" "+get(s,"far","")+" м",()->post(obj("op","pick","id",key))));
            }
        }else for(var e:array(data,"ids")){
            String key=e.getAsString();
            left.add(new Row(key,()->post(obj("op","get","id",key))));
        }
        if(results!=null){headList();return;}
        add("Создать",()->operation("create"));
        if(stand()){
            add("Отменить",()->operation("undo"));
            add("Повторить",()->operation("redo"));
        }
        if(id.isEmpty())return;
        add("Перенести ко мне",()->operation(stand()?"here":"movehere"));
        add("Повернуть ко мне",()->operation("face"));
        if(stand()){
            add("Поиск голов",()->{prompt("Название головы",query,()->search(0));search(0);});
            add("Поставить на землю",()->operation("ground"));
            add("По центру блока",()->operation("center"));
        }
        var model=object(data,stand()?"stand":tag.equals("npced")?"npc":"style");
        for(var e:model.entrySet()){
            String key=e.getKey();
            if(e.getValue().isJsonNull() || key.equals("world") || tag.equals("npced") &&
                Set.of("x","y","z","yaw","hand").contains(key))continue;
            edit(model,key,e.getValue(),List.of());
        }
    }
    void rebuild(){
        left.clear();right.clear();
        if(extra!=null){
            add("‹ Назад",()->{extra=null;scroll[1]=0;rebuild();});
            describe("Сведения",extra,0);
        }else if(multipart(tag))menus();
        else editor();
    }
    int visible(){return Math.max(1,(height-78)/17);}
    int split(){return width*2/5;}
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        int c=x<split()?0:1;scroll[c]=Math.max(0,scroll[c]-3*(int)Math.signum(dy));return true;
    }
    @Override public boolean mouseClicked(MouseButtonEvent e,boolean twice){
        if(super.mouseClicked(e,twice))return true;
        if(e.button()!=0)return false;
        if(e.y()>=height-27 && e.y()<height-9 && e.x()>=width-87){run();return true;}
        if(e.y()<25 || e.y()>=25+visible()*17)return false;
        int c=e.x()<split()?0:1,index=scroll[c]+((int)e.y()-25)/17;
        var rows=c==0?left:right;
        if(index<rows.size() && rows.get(index).action()!=null){rows.get(index).action().run();return true;}
        return false;
    }
    @Override public void extractRenderState(GuiGraphicsExtractor g){
        g.fill(4,4,width-4,height-4,0xf0121929);
        g.text(font,font.plainSubstrByWidth(title.getString()+"   "+id+"    "+status,width-20),10,11,0xffffbf63);
        for(int c=0;c<2;c++){
            var rows=c==0?left:right;
            int x=c==0?9:split(),w=(c==0?split():width-4)-x-5;
            scroll[c]=Math.clamp(scroll[c],0,Math.max(0,rows.size()-visible()));
            for(int i=0;i<visible() && scroll[c]+i<rows.size();i++){
                Row r=rows.get(scroll[c]+i);int y=25+17*i;
                g.fill(x,y,x+w,y+16,r.action()==null?0xff1a2336:c==0?0xff27324a:0xff215c67);
                g.text(font,font.plainSubstrByWidth(r.label(),w-6),x+3,y+4,r.action()==null?0xffb6cadd:0xffffffff);
            }
            if(rows.size()>visible()){
                int h=17*visible(),top=25+h*scroll[c]/rows.size();
                g.fill(x+w,top,x+w+2,top+Math.max(2,h*visible()/rows.size()),0xffffbf63);
            }
        }
        String hint=field.isEmpty()?(rg()?"Команда без /rg":roles()?"Команда без /lp":"Выберите свойство справа"):field;
        g.text(font,font.plainSubstrByWidth(hint,width-20),10,height-40,0xffb6cadd);
        g.fill(width-87,height-27,width-9,height-9,0xff215c67);
        g.text(font,request.isEmpty()?"Применить":"Найти",width-80,height-22,0xffffffff);
        super.extractRenderState(g);
    }
}
