package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.opengl.GlTextureView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.CaptureResourceKind;

@Mixin(value = GlTextureView.class, remap = false)
public abstract class MCVulkanRTGlTextureViewMixin {
    @Shadow private boolean closed;
    @Unique private boolean mcvulkanrt$closeReported;

    @Inject(method = "close", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$closed(CallbackInfo callback) {
        if (closed && !mcvulkanrt$closeReported) {
            mcvulkanrt$closeReported = true;
            BorrowedCaptureRuntime.get().resourceClosed(this, CaptureResourceKind.TEXTURE_VIEW);
        }
    }
}
