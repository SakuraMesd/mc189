package honoka.loader26;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import com.google.gson.Gson;
import net.minecraft.core.Registry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.phys.shapes.*;
import net.minecraft.core.registries.*;
import net.minecraft.resources.*;
import net.minecraft.server.packs.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

public final class Own {
    record Entry(String name, String kind, int first_state, Map<String,List<String>> properties) {}
    static final class Facing extends Block {
        final Map<Direction,VoxelShape> shapes;
        Facing(Properties p,double[] box) {
            super(p);
            shapes=Shapes.rotateHorizontal(Shapes.box(box[0],box[1],box[2],box[3],box[4],box[5]));
        }
        @Override protected VoxelShape getShape(BlockState state,BlockGetter world,BlockPos pos,CollisionContext ctx) {
            return shapes.get(state.getValue(BlockStateProperties.HORIZONTAL_FACING));
        }
        @Override protected VoxelShape getCollisionShape(BlockState state,BlockGetter world,BlockPos pos,CollisionContext ctx) {
            return getShape(state,world,pos,ctx);
        }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) {
            b.add(BlockStateProperties.HORIZONTAL_FACING);
        }
    }

    static Entry[] entries() {
        try (var in = Own.class.getResourceAsStream("/own26.json")) {
            return new Gson().fromJson(new InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8), Entry[].class);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    /** freeze() вызывается не один раз: общие реестры (Bootstrap), затем клиентские (BuiltInClientRegistries) — к тому
     *  времени реестр блоков уже заморожен, и повторная регистрация роняла игру при запуске («can't create intrusive
     *  holders», 19 дек). Регистрируем только при первом вызове, пока реестр блоков открыт. */
    private static boolean registered;
    public static synchronized void register() {
        if (registered) return;
        registered = true;
        com.google.gson.JsonObject boxes;
        Gson gson=new Gson();
        try(var in=Own.class.getResourceAsStream("/model_boxes.json")) {
            boxes=gson.fromJson(new InputStreamReader(in,java.nio.charset.StandardCharsets.UTF_8),com.google.gson.JsonObject.class);
        } catch(IOException e){throw new UncheckedIOException(e);}
        for (var entry : entries()) {
            var id = Identifier.parse(entry.name());
            var key = ResourceKey.create(Registries.BLOCK, id);
            var props = BlockBehaviour.Properties.of().setId(key);
            if (entry.kind().equals("plant")) props.noCollision().noOcclusion();
            Block b = entry.kind().equals("model") ? new Facing(props.noOcclusion(),
                gson.fromJson(boxes.get(id.getPath()),double[].class)) : new Block(props);
            Registry.register(BuiltInRegistries.BLOCK, key, b);
            for (var state : b.getStateDefinition().getPossibleStates()) {
                Block.BLOCK_STATE_REGISTRY.add(state);
                state.initCache();
            }
            var itemKey = ResourceKey.create(Registries.ITEM, id);
            var item = new BlockItem(b, new Item.Properties().setId(itemKey).useBlockDescriptionPrefix());
            Registry.register(BuiltInRegistries.ITEM, itemKey, item);
            item.registerBlocks(Item.BY_BLOCK, item);
            items.add(item);
        }
    }

    /** Вкладка, куда кладём свои блоки (тот же порядок, что own26.json). */
    static final Identifier TAB=Identifier.parse("minecraft:building_blocks");
    static final List<Item> items=new ArrayList<>();
    /** Конец CreativeModeTab.buildContents: дописать свои предметы в нужную вкладку и в её часть поиска
     *  (Output у вкладки protected — пишем в те же наборы, что собрал ItemDisplayBuilder; они изменяемые). */
    public static void tab(CreativeModeTab tab){
        if(items.isEmpty() || !TAB.equals(BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab)))return;
        for(var item:items){
            var stack=new ItemStack(item);
            if(!tab.getDisplayItems().contains(stack))tab.getDisplayItems().add(stack);
            if(!tab.getSearchTabDisplayItems().contains(stack))tab.getSearchTabDisplayItems().add(new ItemStack(item));
        }
    }

    static final class Assets {
        static Path root() {
            try {
                Path p = Paths.get(Own.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                return Files.isDirectory(p) ? p.resolve("assets") : FileSystems.newFileSystem(p).getPath("/assets");
            } catch (Exception e) { throw new IllegalStateException(e); }
        }
        static final Path ROOT = root();
    }

    public static VanillaPackResourcesBuilder assets(VanillaPackResourcesBuilder builder) {
        return builder.exposeNamespace("honoka").pushAssetPath(PackType.CLIENT_RESOURCES, Assets.ROOT);
    }
}
