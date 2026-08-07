package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** G2-only successful block-entity-renderer reload observation. */
@Mixin(BlockEntityRenderDispatcher.class)
abstract class G2AuthorityBlockEntityRenderDispatcherMixin {
    @Inject(method = "onResourceManagerReload", at = @At("RETURN"))
    private void mcvulkanrt$afterRendererReload(ResourceManager resources, CallbackInfo callback) {
        McAuthorityObservers.emit(
                McAuthorityEventType.BLOCK_ENTITY_RENDERERS_RELOADED,
                0, 0L, 0L,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }
}
