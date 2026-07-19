package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

@Mixin(value = ClientChunkCache.class, remap = false)
public abstract class ClientChunkCacheMixin {
    @Unique
    private boolean mcvulkanrt$dropHadLoadedChunk;

    @Shadow
    @Final
    private ClientLevel level;

    @Inject(
            method = "drop(Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At("HEAD"),
            remap = false
    )
    private void mcvulkanrt$beforeDrop(ChunkPos pos, CallbackInfo callbackInfo) {
        ClientChunkCache cache = (ClientChunkCache) (Object) this;
        mcvulkanrt$dropHadLoadedChunk = pos != null
                && cache.getChunk(pos.x(), pos.z(), ChunkStatus.FULL, false) != null;
    }

    @Inject(
            method = "drop(Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterDrop(ChunkPos pos, CallbackInfo callbackInfo) {
        ClientChunkCache cache = (ClientChunkCache) (Object) this;
        boolean stillLoaded = pos != null
                && cache.getChunk(pos.x(), pos.z(), ChunkStatus.FULL, false) != null;
        /*
         * ClientChunkCache.drop is intentionally a no-op for positions outside
         * its current storage range. Treating every return as a real unload
         * would retire a renderer source that Minecraft never removed.
         */
        if (mcvulkanrt$dropHadLoadedChunk && !stillLoaded) {
            RenderObservationHooks.chunkDropped(pos);
        }
        mcvulkanrt$dropHadLoadedChunk = false;
    }

    @Inject(method = "updateViewCenter(II)V", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$afterViewCenterUpdate(int chunkX, int chunkZ, CallbackInfo callbackInfo) {
        RenderObservationHooks.clientChunkCacheCenterUpdated(chunkX, chunkZ);
    }

    @Inject(method = "updateViewRadius(I)V", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$afterViewRadiusUpdate(int radius, CallbackInfo callbackInfo) {
        RenderObservationHooks.clientChunkCacheRadiusUpdated(radius);
    }

    @Inject(
            method = "onLightUpdate(Lnet/minecraft/world/level/LightLayer;Lnet/minecraft/core/SectionPos;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterLightUpdate(LightLayer layer, SectionPos pos, CallbackInfo callbackInfo) {
        if (pos == null) {
            return;
        }
        /*
         * Vanilla routes light packets through LevelExtractor.setSectionDirty,
         * not ClientLevel.setSectionDirtyWithNeighbors. Observing that exact
         * source keeps RT light/material records synchronized after packet-driven
         * relights without forcing every light section into a 27-section rebuild.
         */
        RenderObservationHooks.sectionDirty(level, pos.x(), pos.y(), pos.z());
    }
}
