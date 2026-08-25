package top.ceroxe.mcvulkanrt.mixin.opengl;

import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.GpuFence;
import com.mojang.blaze3d.systems.GpuQueryPool;
import com.mojang.blaze3d.systems.RenderPassBackend;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import org.joml.Vector4fc;
import org.lwjgl.PointerBuffer;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import top.ceroxe.mcvulkanrt.capture.BorrowedCaptureRuntime;
import top.ceroxe.mcvulkanrt.capture.CaptureResourceKind;
import top.ceroxe.mcvulkanrt.renderer.RendererApiRuntime;
import top.ceroxe.mcvulkanrt.renderer.RtCaptureCoordinator;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlCommandEncoder", remap = false)
public abstract class MCVulkanRTGlCommandEncoderMixin {
    @Shadow private long currentSubmitIndex;

    /**
     * executeDraw reaches drawFromBuffers synchronously, while executeDrawMultiple calls
     * drawFromBuffers directly.  Both are physical CFR draw boundaries; this marker prevents
     * the former from being observed twice without losing the latter.
     */
    private static final ThreadLocal<Boolean> MCVULKANRT_DIRECT_DRAW_ALREADY_OBSERVED =
            ThreadLocal.withInitial(() -> Boolean.FALSE);

    @Inject(method = "createRenderPass", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$renderPassCreated(RenderPassDescriptor descriptor,
            CallbackInfoReturnable<RenderPassBackend> callback) {
        BorrowedCaptureRuntime.get().renderPassCreated(descriptor, callback.getReturnValue());
    }

    @Inject(method = "clearColorTexture", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$clearColor(GpuTexture texture, Vector4fc color, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().clearColor(texture, color);
    }

    @Inject(
            method = "clearColorAndDepthTextures(Lcom/mojang/blaze3d/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/blaze3d/textures/GpuTexture;D)V",
            at = @At("HEAD"),
            remap = false)
    private void mcvulkanrt$clearColorAndDepth(GpuTexture colorTexture, Vector4fc color,
            GpuTexture depthTexture, double depth, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().clearColorAndDepth(
                colorTexture, color, depthTexture, depth, false, 0, 0, 0, 0);
    }

    @Inject(
            method = "clearColorAndDepthTextures(Lcom/mojang/blaze3d/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/blaze3d/textures/GpuTexture;DIIII)V",
            at = @At("HEAD"),
            remap = false)
    private void mcvulkanrt$clearColorAndDepthRegion(GpuTexture colorTexture, Vector4fc color,
            GpuTexture depthTexture, double depth, int x, int y, int width, int height, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().clearColorAndDepth(
                colorTexture, color, depthTexture, depth, true, x, y, width, height);
    }

    @Inject(method = "clearDepthTexture", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$clearDepth(GpuTexture texture, double depth, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().clearDepth(texture, depth);
    }

    @Inject(method = "writeToBuffer", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$writeBuffer(GpuBufferSlice destination, ByteBuffer source, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().physicalCommand("gl-command-encoder", "writeToBuffer", null, destination,
                source == null ? -1 : source.remaining(), null);
        BorrowedCaptureRuntime.get().bufferWritten(destination, source);
    }

    @Inject(method = "copyToBuffer", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$copyBuffer(GpuBufferSlice source, GpuBufferSlice destination, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().physicalCommand("gl-command-encoder", "copyToBuffer", source, destination,
                source == null ? -1 : (int)Math.min(Integer.MAX_VALUE, source.length()), null);
        BorrowedCaptureRuntime.get().bufferCopied(source, destination);
    }

    @Inject(method = "writeToTexture", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$writeTexture(GpuTexture destination, ByteBuffer source, int mipLevel,
            int depthOrLayer, int destinationX, int destinationY, int width, int height, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().textureWritten(
                destination, source, mipLevel, depthOrLayer, destinationX, destinationY, width, height);
    }

    @Inject(method = "copyBufferToTexture", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$copyBufferToTexture(GpuBufferSlice source, int sourceX, int sourceY,
            int sourceWidth, int sourceHeight, GpuTexture destination, int destinationX, int destinationY,
            int copyWidth, int copyHeight, int mipLevel, int arrayLayer, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().bufferCopiedToTexture(source, sourceX, sourceY, sourceWidth, sourceHeight,
                destination, destinationX, destinationY, copyWidth, copyHeight, mipLevel, arrayLayer);
    }

    @Inject(
            method = "copyTextureToBuffer(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/buffers/GpuBuffer;JLjava/lang/Runnable;IIIII)V",
            at = @At("HEAD"),
            remap = false)
    private void mcvulkanrt$copyTextureToBuffer(GpuTexture source, GpuBuffer destination, long offset,
            Runnable completion, int mipLevel, int x, int y, int width, int height, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().textureCopiedToBuffer(
                source, destination, offset, completion, mipLevel, x, y, width, height);
    }

    @Inject(method = "copyTextureToTexture", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$copyTexture(GpuTexture source, GpuTexture destination, int mipLevel,
            int destinationX, int destinationY, int sourceX, int sourceY, int width, int height,
            CallbackInfo callback) {
        BorrowedCaptureRuntime.get().textureCopied(
                source, destination, mipLevel, destinationX, destinationY, sourceX, sourceY, width, height);
    }

    @Inject(method = "presentTexture", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$present(GpuTextureView textureView, int swapchainWidth, int swapchainHeight,
            CallbackInfo callback) {
        BorrowedCaptureRuntime.get().presented(textureView, swapchainWidth, swapchainHeight);
    }

    @Inject(
            method = "executeDraw",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/opengl/GlCommandEncoder;validateDraw(Lcom/mojang/blaze3d/opengl/GlRenderPass;Lcom/mojang/blaze3d/IndexType;)V",
                    shift = At.Shift.AFTER,
                    remap = false),
            remap = false)
    private void mcvulkanrt$directDraw(@Coerce Object pass, int baseVertex, int firstIndex, int count,
            IndexType indexType, int instanceCount, int firstInstance, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().directDraw(
                pass, ((top.ceroxe.mcvulkanrt.capture.BorrowedRenderPassView)pass)
                        .mcvulkanrt$compiledPipeline(), baseVertex, firstIndex, count, indexType,
                instanceCount, firstInstance);
        MCVULKANRT_DIRECT_DRAW_ALREADY_OBSERVED.set(Boolean.TRUE);
    }

    @Inject(method = "drawFromBuffers", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$drawFromBuffers(@Coerce Object pass, int baseVertex, int firstIndex, int count,
            IndexType indexType, @Coerce Object pipeline, int instanceCount, int firstInstance,
            CallbackInfo callback) {
        if (MCVULKANRT_DIRECT_DRAW_ALREADY_OBSERVED.get()) {
            MCVULKANRT_DIRECT_DRAW_ALREADY_OBSERVED.set(Boolean.FALSE);
            return;
        }
        BorrowedCaptureRuntime.get().directDraw(
                pass, pipeline, baseVertex, firstIndex, count, indexType, instanceCount, firstInstance);
    }

    @Inject(
            method = "executeDraws",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/opengl/GlCommandEncoder;validateDraw(Lcom/mojang/blaze3d/opengl/GlRenderPass;Lcom/mojang/blaze3d/IndexType;)V",
                    shift = At.Shift.AFTER,
                    remap = false),
            remap = false)
    private void mcvulkanrt$multiDraw(@Coerce Object pass, IndexType indexType,
            PointerBuffer firstIndexOffsets, IntBuffer counts, IntBuffer vertexOffsets, int drawCount,
            CallbackInfo callback) {
        BorrowedCaptureRuntime.get().multiDraw(
                pass, indexType, firstIndexOffsets, counts, vertexOffsets, drawCount);
    }

    @Inject(
            method = "executeDrawIndirect",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/opengl/GlCommandEncoder;validateDraw(Lcom/mojang/blaze3d/opengl/GlRenderPass;Lcom/mojang/blaze3d/IndexType;)V",
                    shift = At.Shift.AFTER,
                    remap = false),
            remap = false)
    private void mcvulkanrt$indirectDraw(@Coerce Object pass, IndexType indexType,
            com.mojang.blaze3d.opengl.GlBuffer commands,
            long offset, int drawCount, CallbackInfo callback) {
        BorrowedCaptureRuntime.get().indirectDraw(pass, indexType, commands, offset, drawCount);
    }

    @Inject(method = "lambda$executeDrawMultiple$0", at = @At("HEAD"), remap = false)
    private static void mcvulkanrt$dynamicUniform(@Coerce Object pass, String name, GpuBufferSlice value,
            CallbackInfo callback) {
        BorrowedCaptureRuntime.get().dynamicUniformBound(pass, name, value);
    }

    @Inject(method = "submitRenderPass", at = @At("HEAD"), remap = false)
    private void mcvulkanrt$endRenderPass(CallbackInfo callback) {
        BorrowedCaptureRuntime.get().renderPassEnded();
    }

    @Inject(method = "createFence", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$fenceCreated(CallbackInfoReturnable<GpuFence> callback) {
        BorrowedCaptureRuntime.get().fenceCreated(callback.getReturnValue());
    }

    @Inject(method = "awaitSubmit", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$fenceAwaited(long submitIndex, long timeoutNanos,
            CallbackInfoReturnable<Boolean> callback) {
        BorrowedCaptureRuntime.get().fenceAwaited(submitIndex, timeoutNanos, callback.getReturnValue());
    }

    @Inject(method = "submit", at = @At("RETURN"), remap = false)
    private void mcvulkanrt$submitted(CallbackInfo callback) {
        BorrowedCaptureRuntime.get().submitted(currentSubmitIndex - 1L);
        // The capture fan-out publishes the exact resource transaction above.  RT may only read
        // it after this native terminal submit has closed; doing so at renderLevel return races
        // every upload and permanently produces ACCEPTED instead of GPU_READY evidence.
        RendererApiRuntime.current().terminalCommandsSubmitted();
        // G3 is intentionally isolated during the G2 audit. Consume the sealed package at the
        // real terminal boundary without constructing any RT provider or acceleration structure.
        if (RendererApiRuntime.g3Isolated()) {
            RtCaptureCoordinator.get().consumeLatestSemanticFramePackageForG2Audit();
        }
    }

    @Inject(method = "close", at = @At("TAIL"), remap = false)
    private void mcvulkanrt$encoderClosed(CallbackInfo callback) {
        BorrowedCaptureRuntime.get().flushTerminalSummary();
        BorrowedCaptureRuntime.get().resourceOwnerClosed(this, CaptureResourceKind.ENCODER);
    }
}
