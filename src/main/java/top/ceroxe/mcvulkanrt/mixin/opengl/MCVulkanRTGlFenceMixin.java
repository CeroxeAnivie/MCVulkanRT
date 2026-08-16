package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.opengl.GlFence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.CaptureResourceKind;

@Mixin(value = GlFence.class, remap = false)
public abstract class MCVulkanRTGlFenceMixin {
    @Unique private boolean mcvulkanrt$closeReported;

    @Inject(method = "close", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$closed(CallbackInfo callback) {
        if (!mcvulkanrt$closeReported) {
            mcvulkanrt$closeReported = true;
            BorrowedCaptureRuntime.get().resourceClosed(this, CaptureResourceKind.FENCE);
        }
    }
}
