package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** G2-only successful entity-renderer reload observation. */
@Mixin(EntityRenderDispatcher.class)
abstract class G2AuthorityEntityRenderDispatcherMixin {
    @Inject(method = "onResourceManagerReload", at = @At("RETURN"))
    private void mcvulkanrt$afterRendererReload(ResourceManager resources, CallbackInfo callback) {
        emit(McAuthorityEventType.ENTITY_RENDERERS_RELOADED);
    }

    private static void emit(McAuthorityEventType type) {
        McAuthorityObservers.emit(
                type, 0, 0L, 0L,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }
}
