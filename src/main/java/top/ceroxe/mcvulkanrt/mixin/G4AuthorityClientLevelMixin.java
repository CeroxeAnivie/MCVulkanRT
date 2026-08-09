package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/**
 * Establishes the only G4 light commit boundary after vanilla completes its queued light work.
 *
 * <p>A staged ticket is deliberately not ready. This hook is separated from production's
 * ClientLevel mixin so the G4 profile cannot accidentally install actor or transient inputs.</p>
 */
@Mixin(ClientLevel.class)
abstract class G4AuthorityClientLevelMixin {
    @Inject(method = "update", at = @At("RETURN"))
    private void mcvulkanrt$afterLightCommitBoundary(CallbackInfo callback) {
        McAuthorityObservers.emit(
                McAuthorityEventType.LIGHT_COMMIT_BOUNDARY,
                0, 0L, 0L,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }
}
