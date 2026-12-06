package top.ceroxe.mcvulkanrt.mixin;

import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.List;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.terrain.LocalChunkPacing;

@Mixin(PlayerChunkSender.class)
abstract class LocalChunkSenderMixin {
    @Shadow @Final private boolean memoryConnection;
    @Shadow @Final private LongSet pendingChunks;
    @Shadow private float batchQuota;
    @Shadow private int unacknowledgedBatches;

    @Inject(method = "sendNextChunks", at = @At("HEAD"), cancellable = true)
    private void mcvulkanrt$waitForClientApply(ServerPlayer player, CallbackInfo ci) {
        // Leave new work as keys, not serialized packets, while the local client is catching up.
        if (memoryConnection && unacknowledgedBatches > 0) ci.cancel();
    }

    @Inject(method = "collectChunksToSend", at = @At("HEAD"), cancellable = true)
    private void mcvulkanrt$selectLocalBatch(ChunkMap chunks, ChunkPos center,
            CallbackInfoReturnable<List<LevelChunk>> cir) {
        if (!memoryConnection) return;
        int limit = LocalChunkPacing.sendLimit(pendingChunks.size(), batchQuota);
        cir.setReturnValue(LocalChunkPacing.takeNearest(pendingChunks, limit, chunks::getChunkToSend,
                chunk -> center.distanceSquared(chunk.getPos()), chunk -> chunk.getPos().pack()));
    }
}
