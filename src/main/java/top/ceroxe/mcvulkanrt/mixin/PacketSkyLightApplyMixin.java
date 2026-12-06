package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import top.ceroxe.mcvulkanrt.lighting.PacketSkyLightSurface;

@Mixin(LevelChunk.class)
abstract class PacketSkyLightApplyMixin {
    @WrapOperation(method = "replaceWithPacketData", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/chunk/LevelChunk;initializeLightSources()V"))
    private void mcvulkanrt$fillFromLocalSurface(LevelChunk chunk, Operation<Void> original,
            FriendlyByteBuf buffer, Map<Heightmap.Types, long[]> heightmaps) {
        var client = Minecraft.getInstance();
        var listener = client.getConnection();
        boolean local = client.hasSingleplayerServer() && listener != null && listener.getLevel() == chunk.getLevel()
                && listener.getConnection().isMemoryConnection();
        if (!PacketSkyLightSurface.tryFill(local, chunk, heightmaps.get(Heightmap.Types.WORLD_SURFACE),
                (PacketSkyLightSurface.Destination) chunk.getSkyLightSources(), PacketSkyLightEdgeAccess::mcvulkanrt$edgeOccluded)) {
            original.call(chunk);
        }
    }
}
