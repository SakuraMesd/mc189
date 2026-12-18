package honoka.loader26;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.server.packs.*;
import net.minecraft.resources.Identifier;

public class BootstrapCheck {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // второй шаг загрузки клиента (ClientBootstrap): клиентские реестры зовут freeze() ещё раз — свои блоки
        // не должны регистрироваться повторно (19 дек игра падала здесь при запуске)
        // (BuiltInClientRegistries.bootStrap здесь не поднять — нужны библиотеки окна): повторяем сам повторный вызов
        Own.register();
        System.out.println("second freeze OK (own blocks registered once)");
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
