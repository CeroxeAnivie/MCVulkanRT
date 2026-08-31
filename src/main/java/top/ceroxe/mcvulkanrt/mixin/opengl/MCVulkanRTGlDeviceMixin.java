package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlRenderPipeline;
import com.mojang.blaze3d.opengl.GlShaderModule;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import com.mojang.blaze3d.shaders.ShaderSource;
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
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.CaptureResourceKind;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlDevice", remap = false)
public abstract class MCVulkanRTGlDeviceMixin {
    @Inject(method = "compileShader", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$shaderExecutablePrepared(@Coerce Object key, ShaderSource shaderSource,
            CallbackInfoReturnable<GlShaderModule> callback) {
        MCVulkanRTShaderCompilationKeyAccessor shaderKey = (MCVulkanRTShaderCompilationKeyAccessor)key;
        String source = shaderSource.get(shaderKey.mcvulkanrt$id(), shaderKey.mcvulkanrt$type());
        if (source == null) return;
        // compileShader is the sole call path that creates a GL shader cache
        // entry. Recording here therefore matches glShaderSource even when a
        // later pipeline bind arrives through another equal Java object.
        BorrowedCaptureRuntime.get().shaderExecutablePrepared(shaderKey.mcvulkanrt$id(), shaderKey.mcvulkanrt$type(),
                shaderKey.mcvulkanrt$defines(), GlslPreprocessor.injectDefines(source, shaderKey.mcvulkanrt$defines()));
    }

    @Inject(method = "compilePipeline", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$pipelineExecutablePrepared(RenderPipeline pipeline, ShaderSource shaderSource,
            CallbackInfoReturnable<GlRenderPipeline> callback) {
        if (callback.getReturnValue().isValid()) {
            GlRenderPipeline compiled = callback.getReturnValue();
            if (compiled.program() == null || compiled.program().getProgramId() <= 0) {
                throw new IllegalStateException("valid GL pipeline did not expose a linked program id");
            }
            BorrowedCaptureRuntime.get().pipelineExecutablePrepared(pipeline,
                    compiled.program().getProgramId());
        }
    }

    @Inject(method = "clearPipelineCache", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$pipelineCacheCleared(CallbackInfo callback) {
        BorrowedCaptureRuntime.get().pipelineCacheCleared();
    }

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
            at = @At("HEAD"),
            remap = false)
    private void mcvulkanrt$initializedBufferCreateStarted(Supplier<String> label, int usage, ByteBuffer data,
            CallbackInfoReturnable<GpuBuffer> callback) {
        BorrowedCaptureRuntime.get().bufferCreationStarted(data);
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
        top.ceroxe.mcvulkanrt.renderer.G3PackageRuntime.current().close();
        // The device close is part of the terminal ownership interval and
        // must be visible in the final aggregate before it is flushed.
        BorrowedCaptureRuntime.get().flushTerminalSummary();
    }
}
