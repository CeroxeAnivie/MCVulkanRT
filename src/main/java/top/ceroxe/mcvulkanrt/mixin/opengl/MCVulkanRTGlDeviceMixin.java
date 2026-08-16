package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.GpuQueryPool;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.CaptureResourceKind;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlDevice", remap = false)
public abstract class MCVulkanRTGlDeviceMixin {
    @Inject(method = "createSampler", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$samplerCreated(AddressMode addressModeU, AddressMode addressModeV,
            FilterMode minFilter, FilterMode magFilter, int maxAnisotropy, OptionalDouble maxLod,
            CallbackInfoReturnable<GpuSampler> callback) {
        BorrowedCaptureRuntime.get().samplerCreated(callback.getReturnValue(), addressModeU, addressModeV,
                minFilter, magFilter, maxAnisotropy, maxLod);
    }

    @Inject(
            method = "createTexture(Ljava/lang/String;ILcom/mojang/blaze3d/GpuFormat;IIII)Lcom/mojang/blaze3d/textures/GpuTexture;",
            at = @At("RETURN"),
            remap = false)
    private void mcvulkanrt$textureCreated(String label, int usage, GpuFormat format, int width, int height,
            int depthOrLayers, int mipLevels, CallbackInfoReturnable<GpuTexture> callback) {
        BorrowedCaptureRuntime.get().textureCreated(
                callback.getReturnValue(), usage, format, width, height, depthOrLayers, mipLevels);
    }

    @Inject(
            method = "createTextureView(Lcom/mojang/blaze3d/textures/GpuTexture;II)Lcom/mojang/blaze3d/textures/GpuTextureView;",
            at = @At("RETURN"),
            remap = false)
    private void mcvulkanrt$textureViewCreated(GpuTexture texture, int baseMipLevel, int mipLevels,
            CallbackInfoReturnable<GpuTextureView> callback) {
        BorrowedCaptureRuntime.get().textureViewCreated(
                callback.getReturnValue(), texture, baseMipLevel, mipLevels);
    }

    @Inject(
            method = "createBuffer(Ljava/util/function/Supplier;IJ)Lcom/mojang/blaze3d/buffers/GpuBuffer;",
            at = @At("RETURN"),
            remap = false)
    private void mcvulkanrt$emptyBufferCreated(Supplier<String> label, int usage, long size,
            CallbackInfoReturnable<GpuBuffer> callback) {
        BorrowedCaptureRuntime.get().bufferCreated(callback.getReturnValue(), usage, size, null);
    }

    @Inject(
            method = "createBuffer(Ljava/util/function/Supplier;ILjava/nio/ByteBuffer;)Lcom/mojang/blaze3d/buffers/GpuBuffer;",
            at = @At("RETURN"),
            remap = false)
    private void mcvulkanrt$initializedBufferCreated(Supplier<String> label, int usage, ByteBuffer data,
            CallbackInfoReturnable<GpuBuffer> callback) {
        BorrowedCaptureRuntime.get().bufferCreated(callback.getReturnValue(), usage, data.remaining(), data);
    }

    @Inject(method = "createTimestampQueryPool", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$queryPoolCreated(int size, CallbackInfoReturnable<GpuQueryPool> callback) {
        BorrowedCaptureRuntime.get().queryPoolCreated(callback.getReturnValue(), size);
    }

    @Inject(method = "close", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$deviceClosed(CallbackInfo callback) {
        BorrowedCaptureRuntime.get().resourceOwnerClosed(this, CaptureResourceKind.DEVICE);
    }
}
