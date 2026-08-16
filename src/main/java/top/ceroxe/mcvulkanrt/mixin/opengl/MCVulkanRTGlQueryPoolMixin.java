package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.opengl.GlQueryPool;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.CaptureResourceKind;

@Mixin(value = GlQueryPool.class, remap = false)
public abstract class MCVulkanRTGlQueryPoolMixin {
    @Shadow private boolean closed;
    @Unique private boolean mcvulkanrt$closeReported;

    @Inject(method = "writeTimestamp", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$timestampWritten(int index, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().timestampWritten((GlQueryPool)(Object)this, index);
    }

    @Inject(method = "close", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$closed(CallbackInfo callback) {
        if (closed && !mcvulkanrt$closeReported) {
            mcvulkanrt$closeReported = true;
            BorrowedCaptureRuntime.get().resourceClosed(this, CaptureResourceKind.QUERY_POOL);
        }
    }
}
