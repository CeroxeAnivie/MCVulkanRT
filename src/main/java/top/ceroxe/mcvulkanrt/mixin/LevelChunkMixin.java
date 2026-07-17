package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

import java.util.Map;
import java.util.function.Consumer;

@Mixin(value = LevelChunk.class, remap = false)
public abstract class LevelChunkMixin {
    @Inject(
            method = "replaceWithPacketData(Lnet/minecraft/network/FriendlyByteBuf;Ljava/util/Map;Ljava/util/function/Consumer;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterReplaceWithPacketData(
            FriendlyByteBuf buffer,
            Map<Heightmap.Types, long[]> heightmaps,
            Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> blockEntityTagConsumer,
            CallbackInfo callbackInfo
    ) {
        LevelChunk chunk = (LevelChunk) (Object) this;
        RenderObservationHooks.chunkPacketReplaced(chunk);
    }
}
