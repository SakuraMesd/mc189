package honoka.loader26;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.server.packs.*;
import net.minecraft.resources.Identifier;

public class BootstrapCheck {
    /** Как при открытии творческого инвентаря: validate (все 14 мест вкладок заняты — своей вкладки нет) и сборка
     *  вкладки «Строительные блоки» (поиск без окна не собрать — теги не привязаны; его часть от вкладки проверяем):
     *  свои блоки — в конце вкладки и в её доле поиска, ровно по разу; соседняя вкладка без них. */
    static void creative(){
        net.minecraft.world.item.CreativeModeTabs.validate();
        var lookup=net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
        // компоненты предметов игра привязывает при загрузке данных; здесь — тем же DATA_COMPONENT_INITIALIZERS
        BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(lookup).forEach(c->c.apply());
        var params=new net.minecraft.world.item.CreativeModeTab.ItemDisplayParameters(
            net.minecraft.world.flag.FeatureFlags.VANILLA_SET,false,lookup);
        var tab=BuiltInRegistries.CREATIVE_MODE_TAB.getValue(Own.TAB);
        tab.buildContents(params);
        var shown=tab.getDisplayItems().stream().map(net.minecraft.world.item.ItemStack::getItem).toList();
        var search=tab.getSearchTabDisplayItems().stream().map(net.minecraft.world.item.ItemStack::getItem).toList();
        var own=Own.items;
        if(own.size()!=Own.entries().length || own.isEmpty() || !shown.subList(shown.size()-own.size(),shown.size()).equals(own))
            throw new AssertionError("creative: own items not at the end of "+Own.TAB);
        for(var item:own)if(java.util.Collections.frequency(search,item)!=1 || java.util.Collections.frequency(shown,item)!=1)
            throw new AssertionError("creative twice "+item);
        tab.buildContents(params);
        if(tab.getDisplayItems().size()!=shown.size())throw new AssertionError("creative rebuild");
        var other=BuiltInRegistries.CREATIVE_MODE_TAB.getValue(Identifier.parse("minecraft:colored_blocks"));
        other.buildContents(params);
        if(other.getDisplayItems().stream().anyMatch(st->own.contains(st.getItem())))throw new AssertionError("other tab");
        System.out.println("creative: validate OK, "+own.size()+" own items at the end of "+Own.TAB+" ("+shown.size()+") and in search");
    }
    /** Классы с правками интерфейса грузятся только в игре; здесь — загрузить и связать их (проверка байткода
     *  JVM: StackMapTable у SKIP, дескрипторы у GATE). Ошибка инициализации без окна — не наша, VerifyError — наша. */
    static void hudLinks() throws Exception {
        var agent=Agent.installed;
        if(agent==null)throw new AssertionError("run with -javaagent");
        for(String name:new String[]{"net.minecraft.client.gui.Hud"}){
            try{Class.forName(name,true,BootstrapCheck.class.getClassLoader());}
            catch(VerifyError|ClassFormatError e){throw e;}
            catch(ExceptionInInitializerError|NoClassDefFoundError e){System.out.println(name+": init without window: "+e);}
        }
        for(var p:Agent.patches)if(p.id().startsWith("hud") && !agent.applied.contains(p.id()))throw new AssertionError("not applied "+p.id());
        // каждый вызов HudCanvas из правленого Hud должен найтись (иначе NoSuchMethodError посреди кадра)
        byte[] raw;
        try(var in=ClassLoader.getSystemResourceAsStream("net/minecraft/client/gui/Hud.class")){raw=in.readAllBytes();}
        var node=new org.objectweb.asm.tree.ClassNode();
        new org.objectweb.asm.ClassReader(new Agent().transform(null,"net/minecraft/client/gui/Hud",null,null,raw)).accept(node,0);
        int calls=0;
        var lookup=java.lang.invoke.MethodHandles.lookup();
        for(var m:node.methods)for(var insn:m.instructions)
            if(insn instanceof org.objectweb.asm.tree.MethodInsnNode call && call.owner.equals(Agent.HUDC)){
                lookup.findStatic(HudCanvas.class,call.name,java.lang.invoke.MethodType.fromMethodDescriptorString(call.desc,null));
                calls++;
            }
        if(calls<5+6+3)throw new AssertionError("hud calls "+calls);
        System.out.println("HUD patches: Hud loaded and verified by JVM, hud* applied, "+calls+" HudCanvas calls resolve");
    }
    /** Вид как 1.8.9 (W2-look): правленые классы шрифта, кнопки и Gui проходят проверку JVM, вызовы Fonts/Splash находятся. */
    static void lookLinks() throws Exception {
        var agent=Agent.installed;
        String[] names={"net/minecraft/client/gui/font/FontManager","net/minecraft/client/gui/font/FontTexture",
            "net/minecraft/client/gui/components/AbstractWidget","net/minecraft/client/gui/Gui"};
        for(String name:names){
            try{Class.forName(name.replace('/','.'),true,BootstrapCheck.class.getClassLoader());}
            catch(VerifyError|ClassFormatError e){throw e;}
            catch(ExceptionInInitializerError|NoClassDefFoundError e){System.out.println(name+": init without window: "+e);}
        }
        for(var p:PatchesLook.patches())if(!agent.applied.contains(p.id()))throw new AssertionError("not applied "+p.id());
        var lookup=java.lang.invoke.MethodHandles.lookup();
        int calls=0;
        for(String name:names){
            byte[] raw;
            try(var in=ClassLoader.getSystemResourceAsStream(name+".class")){raw=in.readAllBytes();}
            var node=new org.objectweb.asm.tree.ClassNode();
            new org.objectweb.asm.ClassReader(new Agent().transform(null,name,null,null,raw)).accept(node,0);
            for(var m:node.methods)for(var insn:m.instructions)
                if(insn instanceof org.objectweb.asm.tree.MethodInsnNode call && (call.owner.equals(PatchesLook.FONTS) || call.owner.equals("honoka/loader26/Splash"))){
                    lookup.findStatic(call.owner.endsWith("Splash")?Splash.class:Fonts.class,call.name,java.lang.invoke.MethodType.fromMethodDescriptorString(call.desc,null));
                    calls++;
                }
        }
        if(calls!=4)throw new AssertionError("look calls "+calls);
        System.out.println("look patches: FontManager, FontTexture, AbstractWidget, Gui verified by JVM, "+calls+" Fonts/Splash calls resolve");
    }
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // второй шаг загрузки клиента (ClientBootstrap): клиентские реестры зовут freeze() ещё раз — свои блоки
        // не должны регистрироваться повторно (19 дек игра падала здесь при запуске)
        // (BuiltInClientRegistries.bootStrap здесь не поднять — нужны библиотеки окна): повторяем сам повторный вызов
        Own.register();
        System.out.println("second freeze OK (own blocks registered once)");
        creative();
        hudLinks();
        lookLinks();
        BenchCheck.run();
        AuthCheck.run();
        ChannelCheck.run(); EditorCheck.run();
        var pack = new VanillaPackResourcesBuilder().pushJarResources().build(new PackLocationInfo(
            "test", net.minecraft.network.chat.Component.literal("test"),
            net.minecraft.server.packs.repository.PackSource.BUILT_IN, java.util.Optional.empty())).fullResources();
        if (!pack.getNamespaces(PackType.CLIENT_RESOURCES).contains("honoka")) throw new AssertionError("namespace");
        ModelCheck.run(pack);
        int n = 37840;
        for (var e : Own.entries()) {
            if (e.first_state() != n) throw new AssertionError(e);
            var id = net.minecraft.resources.Identifier.parse(e.name());
            var block = BuiltInRegistries.BLOCK.getValue(id);
            if (BuiltInRegistries.ITEM.getValue(id) != block.asItem() || block.asItem() == net.minecraft.world.item.Items.AIR)
                throw new AssertionError("item " + id);
            for (var state : block.getStateDefinition().getPossibleStates()) {
                if (Block.getId(state) != n) throw new AssertionError(id+" expected "+n+" got "+Block.getId(state));
                if (e.kind().equals("model") && !state.getValue(BlockStateProperties.HORIZONTAL_FACING).getSerializedName()
                        .equals(e.properties().get("facing").get(n-e.first_state()))) throw new AssertionError(state);
                n++;
            }
            for (String folder : new String[]{"blockstates","models/block","items"})
                if (pack.getResource(PackType.CLIENT_RESOURCES, Identifier.parse("honoka:"+folder+"/"+id.getPath()+".json")) == null) throw new AssertionError(id);
        }
        if (Block.BLOCK_STATE_REGISTRY.size()!=n) throw new AssertionError(n);
        if(args.length>0)ModelCheck.serverShapes(java.nio.file.Path.of(args[0]),args.length==2 && args[1].equals("--generate"));
        System.out.println("first="+Own.entries()[0].first_state()+" total="+n+" items="+Own.entries().length);
    }
}
