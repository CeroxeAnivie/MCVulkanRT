package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

@Mixin(value = ClientChunkCache.class, remap = false)
public abstract class ClientChunkCacheMixin {
    @Inject(
            method = "drop(Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void mcvulkanrt$afterDrop(ChunkPos pos, CallbackInfo callbackInfo) {
        RenderObservationHooks.chunkDropped(pos);
    }
}
