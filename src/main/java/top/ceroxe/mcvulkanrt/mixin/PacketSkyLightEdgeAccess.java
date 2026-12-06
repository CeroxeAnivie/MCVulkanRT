package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import top.ceroxe.mcvulkanrt.lighting.PacketSkyLightSurface;

@Mixin(ChunkSkyLightSources.class)
public interface PacketSkyLightEdgeAccess extends PacketSkyLightSurface.Destination {
    @Override @Invoker("set") void mcvulkanrt$setSkyEdge(int index, int edgeY);

    @Invoker("isEdgeOccluded") static boolean mcvulkanrt$edgeOccluded(BlockState above, BlockState below) {
        throw new AssertionError();
    }
}
