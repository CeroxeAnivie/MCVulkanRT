package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.textures.GpuTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;

/**
 * Captures the high-level NativeImage upload after CommandEncoder validation and
 * immediately before it forwards the same pixels to the backend ByteBuffer path.
 *
 * <p>The backend hook remains responsible for direct ByteBuffer callers. The
 * runtime's one-shot forwarding marker prevents this NativeImage call from
 * being recorded twice when the validated forwarding call reaches GL.</p>
 */
@Mixin(targets = "com.mojang.blaze3d.systems.CommandEncoder", remap = false)
public abstract class MCVulkanRTCommandEncoderMixin {
    @Inject(
            method = "writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;IIII)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/CommandEncoder;writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Ljava/nio/ByteBuffer;IIIIII)V",
                    shift = At.Shift.BEFORE,
                    remap = false),
            remap = false)
    private void mcvulkanrt$nativeImageTextureWrite(GpuTexture destination, NativeImage source, int mipLevel,
            int depthOrLayer, int destinationX, int destinationY, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().nativeImageTextureWritten(
                destination, source, mipLevel, depthOrLayer, destinationX, destinationY);
    }

    @Inject(
            method = "writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;IIII)V",
            at = @At("RETURN"),
            remap = false)
    private void mcvulkanrt$nativeImageTextureWriteFinished(GpuTexture destination, NativeImage source,
            int mipLevel, int depthOrLayer, int destinationX, int destinationY, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().nativeImageTextureWriteFinished();
    }
}
