package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import java.nio.ByteBuffer;
import com.mojang.blaze3d.textures.GpuTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;

/**
 * Captures the high-level NativeImage upload at the physical overload entry before
 * CommandEncoder forwards the same pixels to the backend ByteBuffer path.
 *
 * <p>The backend hook remains responsible for direct ByteBuffer callers. The
 * runtime's one-shot forwarding marker prevents this NativeImage call from
 * being recorded twice when the validated forwarding call reaches GL.</p>
 */
@Mixin(targets = "com.mojang.blaze3d.systems.CommandEncoder", remap = false)
public abstract class MCVulkanRTCommandEncoderMixin {
    @Inject(method = "writeToBuffer", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$physicalBufferWrite(GpuBufferSlice destination, ByteBuffer source, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().physicalCommand("command-encoder", "writeToBuffer", null, destination,
                source == null ? -1 : source.remaining(), null);
    }

    @Inject(method = "copyToBuffer", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$physicalBufferCopy(GpuBufferSlice source, GpuBufferSlice destination,
            CallbackInfo callback) {
        BorrowedCaptureRuntime.get().physicalCommand("command-encoder", "copyToBuffer", source, destination,
                source == null ? -1 : (int)Math.min(Integer.MAX_VALUE, source.length()), null);
    }

    @Inject(
            method = "writeToTexture(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;IIII)V",
            at = @At("HEAD"),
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
