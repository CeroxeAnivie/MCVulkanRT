package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.platform.NativeImage;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;

/**
 * Captures BitmapProvider's one-time native memCopy into its staging buffer.
 * The original call has no command-encoder callback and leaves the mapped
 * ByteBuffer cursor untouched, so the generic close hook cannot infer it.
 */
@Mixin(targets = "net.minecraft.client.gui.font.providers.BitmapProvider$ImageDataHolder", remap = false)
public abstract class MCVulkanRTBitmapImageDataMixin {
    @Shadow private NativeImage image;
    @Unique private boolean mcvulkanrt$initializedReported;

    @Inject(method = "gpuData", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$gpuDataReturned(CallbackInfoReturnable<GpuBuffer> callback) {
        if (mcvulkanrt$initializedReported) return;
        GpuBuffer buffer = callback.getReturnValue();
        if (buffer == null) return;
        mcvulkanrt$initializedReported = true;
        ByteBuffer pixels = image.getPixelBytes();
        BorrowedCaptureRuntime.get().mappedBufferInitialized(buffer, pixels);
    }
}

