package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

@Mixin(value = ClientChunkCache.class, remap = false)
public abstract class ClientChunkCacheMixin {
    @Shadow
    @Final
    private ClientLevel level;

    @Inject(
            method = "drop(Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterDrop(ChunkPos pos, CallbackInfo callbackInfo) {
        RenderObservationHooks.chunkDropped(pos);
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
