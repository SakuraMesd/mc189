package honoka.loader26;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import com.google.gson.Gson;
import net.minecraft.core.Registry;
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
        Facing(Properties p) { super(p); }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) {
            b.add(BlockStateProperties.HORIZONTAL_FACING);
        }
    }

    static Entry[] entries() {
        try (var in = Own.class.getResourceAsStream("/own26.json")) {
            return new Gson().fromJson(new InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8), Entry[].class);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    public static void register() {
        for (var entry : entries()) {
            var id = Identifier.parse(entry.name());
            var key = ResourceKey.create(Registries.BLOCK, id);
            var props = BlockBehaviour.Properties.of().setId(key);
            if (entry.kind().equals("plant")) props.noCollision().noOcclusion();
            Block b = entry.kind().equals("model") ? new Facing(props.noOcclusion()) : new Block(props);
            Registry.register(BuiltInRegistries.BLOCK, key, b);
            for (var state : b.getStateDefinition().getPossibleStates()) {
                Block.BLOCK_STATE_REGISTRY.add(state);
                state.initCache();
            }
            var itemKey = ResourceKey.create(Registries.ITEM, id);
            var item = new BlockItem(b, new Item.Properties().setId(itemKey).useBlockDescriptionPrefix());
            Registry.register(BuiltInRegistries.ITEM, itemKey, item);
            item.registerBlocks(Item.BY_BLOCK, item);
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
