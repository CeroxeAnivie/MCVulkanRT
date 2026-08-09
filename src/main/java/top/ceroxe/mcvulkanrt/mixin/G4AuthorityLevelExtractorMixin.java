package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityEventType;
import top.ceroxe.mcvulkanrt.integration.authority.McAuthorityObservers;

/** G4's exact world and render-config inputs; frame-environment capture remains a later owner. */
@Mixin(LevelExtractor.class)
abstract class G4AuthorityLevelExtractorMixin {
    @Shadow
    private ClientLevel level;

    @Inject(
            method = "setLevel",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;level:Lnet/minecraft/client/multiplayer/ClientLevel;",
                    opcode = Opcodes.PUTFIELD,
                    shift = At.Shift.AFTER
            )
    )
    private void mcvulkanrt$afterLevelAssignment(ClientLevel newLevel, CallbackInfo callback) {
        McAuthorityObservers.emitLevelChanged(newLevel == null ? 0 : 1);
    }

    @Inject(method = "allChanged", at = @At("RETURN"))
    private void mcvulkanrt$afterRenderConfigInvalidation(CallbackInfo callback) {
        if (level == null) return;
        McAuthorityObservers.emit(
                McAuthorityEventType.RENDER_CONFIG_INVALIDATED,
                0, 0L, 0L,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED,
                McAuthorityObservers.UNUSED, McAuthorityObservers.UNUSED
        );
    }
}
