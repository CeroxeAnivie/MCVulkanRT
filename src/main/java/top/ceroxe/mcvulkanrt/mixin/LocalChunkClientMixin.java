package top.ceroxe.mcvulkanrt.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.terrain.LocalChunkPacing;

@Mixin(ClientPacketListener.class)
abstract class LocalChunkClientMixin implements LocalChunkPacing.Client {
    @Shadow public abstract Connection getConnection();
    @Unique private final LocalChunkPacing mcvulkanrt$pacing = new LocalChunkPacing();

    @Override public LocalChunkPacing mcvulkanrt$localChunkPacing() { return mcvulkanrt$pacing; }

    @WrapOperation(method = "handleLevelChunkWithLight", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/multiplayer/ClientPacketListener;updateLevelChunk(IILnet/minecraft/network/protocol/game/ClientboundLevelChunkPacketData;)V"))
    private void mcvulkanrt$timeLocalLoad(ClientPacketListener listener, int x, int z,
            ClientboundLevelChunkPacketData data, Operation<Void> original) {
        if (!getConnection().isMemoryConnection()) {
            original.call(listener, x, z, data);
            return;
        }
        long start = System.nanoTime();
        original.call(listener, x, z, data);
        mcvulkanrt$pacing.applied(LocalChunkPacing.Work.LOAD, System.nanoTime() - start);
    }

    @WrapOperation(method = "handleForgetLevelChunk", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/multiplayer/ClientChunkCache;drop(Lnet/minecraft/world/level/ChunkPos;)V"))
    private void mcvulkanrt$timeLocalUnload(ClientChunkCache cache, ChunkPos pos, Operation<Void> original) {
        if (!getConnection().isMemoryConnection()) {
            original.call(cache, pos);
            return;
        }
        long start = System.nanoTime();
        original.call(cache, pos);
        mcvulkanrt$pacing.applied(LocalChunkPacing.Work.UNLOAD, System.nanoTime() - start);
    }

    @Inject(method = "handleChunkBatchFinished", at = @At("HEAD"))
    private void mcvulkanrt$ackAfterLocalApply(ClientboundChunkBatchFinishedPacket packet, CallbackInfo ci) {
        // Vanilla handles this marker on Netty. Queue it behind its chunks before acknowledging.
        if (getConnection().isMemoryConnection()) PacketUtils.ensureRunningOnSameThread(packet,
                (ClientPacketListener) (Object) this, Minecraft.getInstance().packetProcessor());
    }

    @ModifyArg(method = "handleLevelChunkWithLight", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/multiplayer/ClientLevel;queueLightUpdate(Ljava/lang/Runnable;)V"), index = 0)
    private Runnable mcvulkanrt$measureLoadLighting(Runnable update) {
        return getConnection().isMemoryConnection() ? mcvulkanrt$pacing.timeLightWork(LocalChunkPacing.Work.LOAD, update) : update;
    }

    @ModifyArg(method = "queueLightRemoval", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/multiplayer/ClientLevel;queueLightUpdate(Ljava/lang/Runnable;)V"), index = 0)
    private Runnable mcvulkanrt$measureUnloadLighting(Runnable update) {
        return getConnection().isMemoryConnection() ? mcvulkanrt$pacing.timeLightWork(LocalChunkPacing.Work.UNLOAD, update) : update;
    }

    @ModifyExpressionValue(method = "handleChunkBatchFinished", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/multiplayer/ChunkBatchSizeCalculator;getDesiredChunksPerTick()F"))
    private float mcvulkanrt$requestFromLocalCost(float vanilla) {
        return getConnection().isMemoryConnection() ? mcvulkanrt$pacing.requestedBatch() : vanilla;
    }
}
