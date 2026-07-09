package top.ceroxe.mcvulkanrt.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.bridge.RenderObservationHooks;

@Mixin(value = ClientLevel.class, remap = false)
public abstract class ClientLevelMixin {
    @Inject(method = "setSectionDirtyWithNeighbors(III)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$onSectionDirtyWithNeighbors(int sectionX, int sectionY, int sectionZ, CallbackInfo callbackInfo) {
        RenderObservationHooks.sectionDirtyWithNeighbors((ClientLevel) (Object) this, sectionX, sectionY, sectionZ);
    }

    @Inject(method = "setSectionRangeDirty(IIIIII)V", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$onSectionRangeDirty(
            int sectionMinX,
            int sectionMinY,
            int sectionMinZ,
            int sectionMaxX,
            int sectionMaxY,
            int sectionMaxZ,
            CallbackInfo callbackInfo
    ) {
        RenderObservationHooks.sectionRangeDirty(
                (ClientLevel) (Object) this,
                sectionMinX,
                sectionMinY,
                sectionMinZ,
                sectionMaxX,
                sectionMaxY,
                sectionMaxZ
        );
    }
}
