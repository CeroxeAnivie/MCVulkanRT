package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.resources.model.ModelManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Converts a successful vanilla model apply into G4's process-monotonic resource epoch.
 *
 * <p>The content gate needs an exact invalidation boundary, not G5's retained asset catalog.
 * Keeping this counter primitive and process-local makes a resource reload observable without
 * retaining vanilla resources or leaking a later-stage owner.</p>
 */
@Mixin(ModelManager.class)
abstract class G4AuthorityModelManagerMixin {
    private static final AtomicLong NEXT_RESOURCE_GENERATION = new AtomicLong();

    @Inject(method = "apply", at = @At("RETURN"))
    private void mcvulkanrt$afterModelReload(CallbackInfo callback) {
        long generation = NEXT_RESOURCE_GENERATION.incrementAndGet();
        if (generation <= 0L) {
            McAuthorityObservers.markInstallationFailure();
            return;
        }
        McAuthorityObservers.emit(
                McAuthorityEventType.MODEL_RESOURCES_RELOADED,
                0, 0L, 0L, generation,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED
        );
    }
}
