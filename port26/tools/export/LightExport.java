import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

import java.io.PrintWriter;

/**
 * Свет блоков 26.x у самой игры (docs/PORT-26.md): для каждого состояния — «номер свечение гашение небоВниз».
 * Запускает port26/tools/gen_data26.py с серверным jar Mojang в classpath; итог — data26/light.txt (вне git).
 */
public class LightExport {
    public static void main(String[] a) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        int n = 0;
        try (PrintWriter w = new PrintWriter(a[0], "UTF-8")) {
            for (BlockState s : Block.BLOCK_STATE_REGISTRY) {
                int id = Block.BLOCK_STATE_REGISTRY.getId(s);
                w.println(id + " " + s.getLightEmission() + " " + s.getLightDampening() + " " + (s.propagatesSkylightDown() ? 1 : 0));
                n++;
            }
        }
        System.out.println("light: " + n);
        System.exit(0);
    }
}
