package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** Captures the successful vanilla dirty fanout after a light section update. */
@Mixin(ClientChunkCache.class)
abstract class ClientChunkCacheMixin {
    @Inject(method = "onLightUpdate", at = @At("RETURN"))
    private void mcvulkanrt$afterLightDirty(LightLayer layer, SectionPos pos, CallbackInfo callback) {
        McAuthorityObservers.emit(
                McAuthorityEventType.SECTION_LIGHT_DIRTY,
                0,
                pos.asLong(),
                layer.ordinal(),
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }
}
