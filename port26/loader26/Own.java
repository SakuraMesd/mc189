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
import net.minecraft.world.level.block.sounds.BlockSoundSets;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

public final class Own {
    record Entry(String name, String kind, int first_state, Map<String,List<String>> properties) {}
    /** Свойства блока в 1.8.9 (mc189_blocks.txt → resources.py → own_look26.json): свечение, слой, материал. */
    record Look(int light, String layer, String mat, boolean old) {}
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
        // 1.8.9 Mc189Model: lightOpacity 0 — свет и небо проходят и сквозь модель во весь блок
        @Override protected boolean propagatesSkylightDown(BlockState s) { return true; }
    }
    /** Растение (1.8.9 Mc189Plant): рамка 0.15..0.85, высота 0.8, насквозь, свет не гасит. */
    static final class Plant extends Block {
        static final VoxelShape SHAPE=Shapes.box(0.15,0,0.15,0.85,0.8,0.85);
        Plant(Properties p) { super(p); }
        @Override protected VoxelShape getShape(BlockState s,BlockGetter w,BlockPos p,CollisionContext c) { return SHAPE; }
    }
    /** Полупрозрачный куб (1.8.9 слой translucent, криолёд): соседей не закрывает, свет и небо проходят
     *  (lightOpacity 0), но остаётся полным блоком — душит и закрывает обзор, как в 1.8.9. */
    static final class Clear extends Block {
        Clear(Properties p) { super(p); }
        @Override protected boolean propagatesSkylightDown(BlockState s) { return true; }
    }

    static Map<String,Look> looks() {
        try (var in = Own.class.getResourceAsStream("/own_look26.json")) {
            return new Gson().fromJson(new InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8),
                new com.google.gson.reflect.TypeToken<Map<String,Look>>(){}.getType());
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    /** Твёрдость и стойкость как в 1.8.9 (loader Blocks.java MATS): старые космические — 3/металл 5, стойкость 10;
     *  новые — по материалу, стойкость max(1, твёрдость×5). Стойкость 1.8.9 setResistance(r) = взрыву r×3/5. */
    static float hardness(Look l) {
        if (l.old()) return l.mat().equals("metal") ? 5f : 3f;
        return switch (l.mat()) { case "metal" -> 5f; case "plant" -> 0f; case "wood" -> 2f; case "glass" -> 0.3f; default -> 1.5f; };
    }
    static float resistance(Look l) {
        return (l.old() ? 10f : Math.max(1f, hardness(l) * 5f)) * 3f / 5f;
    }

    /** Звук блока по материалу, как 1.8.9 (loader Blocks.java MATS → SoundType игры): своих групп Mc189Sound у блоков
     *  mc189_* в mc189_blocks.txt нет (11-го поля), поэтому у них ванильный звук материала. */
    static net.minecraft.resources.ResourceKey<net.minecraft.world.level.block.sounds.BlockSoundSet> sound(String mat) {
        return switch (mat) {
            case "metal" -> BlockSoundSets.METAL;
            case "wood" -> BlockSoundSets.WOOD;
            case "leaves", "plant" -> BlockSoundSets.GRASS;
            case "glass" -> BlockSoundSets.GLASS;
            case "ground" -> BlockSoundSets.GRAVEL;
            case "cloth" -> BlockSoundSets.WOOL;
            default -> BlockSoundSets.STONE;
        };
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
        var looks=looks();
        for (var entry : entries()) {
            var id = Identifier.parse(entry.name());
            var key = ResourceKey.create(Registries.BLOCK, id);
            var look = looks.get(entry.name());
            var props = BlockBehaviour.Properties.of().setId(key)
                .strength(hardness(look), resistance(look))
                .sound(sound(look.mat()));
            int light = look.light();
            if (light > 0) props.lightLevel(s -> light);
            boolean clear = entry.kind().equals("cube") && look.layer().equals("translucent");
            Block b = switch (entry.kind()) {
                case "model" -> new Facing(props.noOcclusion(), gson.fromJson(boxes.get(id.getPath()),double[].class));
                case "plant" -> new Plant(props.noCollision().noOcclusion());
                default -> clear ? new Clear(props.noOcclusion()) : new Block(props);
            };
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
        registerTab();
    }

    /** Своя вкладка «Cadance» (1.8.9 Mc189Tab.BLOCKS): все свои блоки по порядку own26.json, иконка — железная обшивка
     *  (блок 1043). Место — верхний ряд, колонка 0 на 2-й странице (страницы — PatchesBlocks.creativeTab). */
    static final Identifier TAB=Identifier.parse("honoka:cadance");
    static final Identifier ICON=Identifier.parse("honoka:mc189_build_iron");
    static final List<Item> items=new ArrayList<>();
    /** Содержимое вкладки: CreativeModeTab.Output у игры protected — генератор собираем через Proxy, предметы кладём
     *  тем же Output.accept(ItemLike), что и вкладки игры (видны во вкладке и в поиске). */
    static CreativeModeTab.DisplayItemsGenerator generator(){
        return (CreativeModeTab.DisplayItemsGenerator)java.lang.reflect.Proxy.newProxyInstance(Own.class.getClassLoader(),
            new Class<?>[]{CreativeModeTab.DisplayItemsGenerator.class},(proxy,method,args)->{
                if(method.getDeclaringClass()==Object.class)return switch(method.getName()){
                    case "hashCode"->System.identityHashCode(proxy); case "equals"->proxy==args[0]; default->"Cadance items";};
                var out=args[1];
                var accept=Class.forName("net.minecraft.world.item.CreativeModeTab$Output").getMethod("accept",net.minecraft.world.level.ItemLike.class);
                accept.setAccessible(true);
                for(var item:items)accept.invoke(out,item);
                return null;
            });
    }
    static void registerTab(){
        var tab=CreativeModeTab.builder(CreativeModeTab.Row.TOP,0)
            .title(net.minecraft.network.chat.Component.literal("Cadance"))
            .icon(()->new ItemStack(BuiltInRegistries.ITEM.getValue(ICON)))
            .displayItems(generator())
            .build();
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB,ResourceKey.create(Registries.CREATIVE_MODE_TAB,TAB),tab);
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
