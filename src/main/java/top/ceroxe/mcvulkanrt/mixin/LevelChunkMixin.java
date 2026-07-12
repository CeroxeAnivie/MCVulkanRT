package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

import java.util.Map;
import java.util.function.Consumer;

@Mixin(value = LevelChunk.class, remap = false)
public abstract class LevelChunkMixin {
    @Unique
    private boolean mcvulkanrt$packetReplacementActive;

    @Inject(
            method = "setBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Lnet/minecraft/world/level/block/state/BlockState;",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterSetBlockState(
            BlockPos pos,
            BlockState state,
            int flags,
            CallbackInfoReturnable<BlockState> callbackInfo
    ) {
        if (mcvulkanrt$packetReplacementActive) {
            return;
        }
        LevelChunk chunk = (LevelChunk) (Object) this;
        if (chunk.getLevel() instanceof ClientLevel) {
            RenderObservationHooks.blockStateChanged(chunk, pos, callbackInfo.getReturnValue() != null);
        }
    }

    @Inject(
            method = "replaceWithPacketData(Lnet/minecraft/network/FriendlyByteBuf;Ljava/util/Map;Ljava/util/function/Consumer;)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beforeReplaceWithPacketData(
            FriendlyByteBuf buffer,
            Map<Heightmap.Types, long[]> heightmaps,
            Consumer<ClientboundLevelChunkPacketData.BlockEntityTagOutput> blockEntityTagConsumer,
            CallbackInfo callbackInfo
    ) {
        mcvulkanrt$packetReplacementActive = true;
    }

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
        mcvulkanrt$packetReplacementActive = false;
        LevelChunk chunk = (LevelChunk) (Object) this;
        if (chunk.getLevel() instanceof ClientLevel) {
            RenderObservationHooks.chunkPacketReplaced(chunk);
        }
    }
}
